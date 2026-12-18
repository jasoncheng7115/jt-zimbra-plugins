package gw

// The LDAPS certificate can be Zimbra's own certificate (0.1.2, PROTOCOL 3.4): the Zimbra extension reads the
// deployed commercial certificate with its key and pushes it on the authenticated push channel; the gateway checks
// it again, keeps it in its data directory (zimbra.pem, 0600) and swaps it in without a restart. Connections already
// open keep the certificate they started with (crypto/tls asks GetCertificate once per handshake).

import (
	"bytes"
	"crypto"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"errors"
	"os"
	"path/filepath"
	"io"
	"strings"
	"syscall"
	"time"
	"unicode/utf8"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/event"
)

// Files and limits of a certificate pushed from Zimbra.
const (
	ZimbraPEM     = "zimbra.pem" // the key block, then the chain (leaf first): one file, replaced atomically
	MaxChainPEM   = 64 << 10
	MaxKeyPEM     = 16 << 10
	MaxChainCerts = 8
	SourceGateway = "gateway"
	SourceZimbra  = "zimbra"
)

// certErr is a short reason code; it goes into events and replies as is (no key material, no parser text).
type certErr string

func (e certErr) Error() string { return string(e) }

const (
	errTooLarge     certErr = "too_large"
	errBadChain     certErr = "bad_chain"
	errBadKey       certErr = "bad_key"
	errWeakKey      certErr = "weak_key"
	errKeyMismatch  certErr = "key_mismatch"
	errExpired      certErr = "expired"
	errNotYetValid  certErr = "not_yet_valid"
	errChainOrder   certErr = "chain_order"
	errChainExpired certErr = "chain_expired"
	errSelfSigned   certErr = "self_signed"
	errLeafCA       certErr = "leaf_is_ca"
	errNotServer    certErr = "not_server_cert"
)

// zero overwrites b (key material in buffers this process owns).
func zero(b []byte) {
	for i := range b {
		b[i] = 0
	}
}

// onlySpace reports whether b holds nothing but PEM-legal whitespace.
func onlySpace(b []byte) bool {
	return len(bytes.Trim(b, " \t\r\n")) == 0
}

// parseChainStrict reads 1 to MaxChainCerts CERTIFICATE blocks without headers; anything else (other blocks, text
// between or after the blocks) is refused.
func parseChainStrict(chainPEM []byte) ([]*x509.Certificate, error) {
	if len(chainPEM) > MaxChainPEM {
		return nil, errTooLarge
	}
	rest := chainPEM
	var certs []*x509.Certificate
	for !onlySpace(rest) {
		blk, r := pem.Decode(rest)
		if blk == nil || blk.Type != "CERTIFICATE" || len(blk.Headers) > 0 {
			return nil, errBadChain
		}
		// pem.Decode skips text before a block: refuse it (the block must start the remaining input)
		if i := bytes.Index(rest, []byte("-----BEGIN")); i < 0 || !onlySpace(rest[:i]) {
			return nil, errBadChain
		}
		rest = r
		if len(certs) == MaxChainCerts {
			return nil, errTooLarge
		}
		c, err := x509.ParseCertificate(blk.Bytes)
		if err != nil {
			return nil, errBadChain
		}
		certs = append(certs, c)
	}
	if len(certs) == 0 {
		return nil, errBadChain
	}
	return certs, nil
}

// parseKeyStrict reads exactly one PKCS#8 "PRIVATE KEY" block: RSA of 2048 to 8192 bits, or ECDSA on P-256, P-384 or
// P-521. The decoded DER is zeroed after parsing; the caller zeroes keyPEM.
func parseKeyStrict(keyPEM []byte) (crypto.Signer, error) {
	if len(keyPEM) > MaxKeyPEM {
		return nil, errTooLarge
	}
	blk, rest := pem.Decode(keyPEM)
	if blk == nil {
		return nil, errBadKey
	}
	defer zero(blk.Bytes)
	if blk.Type != "PRIVATE KEY" || len(blk.Headers) > 0 || !onlySpace(rest) {
		return nil, errBadKey
	}
	if i := bytes.Index(keyPEM, []byte("-----BEGIN")); i < 0 || !onlySpace(keyPEM[:i]) {
		return nil, errBadKey
	}
	k, err := x509.ParsePKCS8PrivateKey(blk.Bytes)
	if err != nil {
		return nil, errBadKey
	}
	switch kk := k.(type) {
	case *rsa.PrivateKey:
		if n := kk.N.BitLen(); n < 2048 || n > 8192 {
			return nil, errWeakKey
		}
		return kk, nil
	case *ecdsa.PrivateKey:
		switch kk.Curve {
		case elliptic.P256(), elliptic.P384(), elliptic.P521():
			return kk, nil
		}
		return nil, errWeakKey
	}
	return nil, errBadKey
}

// checkLeaf holds the rules every LDAPS leaf certificate must meet (pushed for the gateway's own key or from Zimbra).
func checkLeaf(leaf *x509.Certificate, now time.Time) error {
	if now.Before(leaf.NotBefore) {
		return errNotYetValid
	}
	if now.After(leaf.NotAfter) {
		return errExpired
	}
	if leaf.IsCA {
		return errLeafCA
	}
	if len(leaf.ExtKeyUsage) > 0 {
		ok := false
		for _, u := range leaf.ExtKeyUsage {
			if u == x509.ExtKeyUsageServerAuth || u == x509.ExtKeyUsageAny {
				ok = true
			}
		}
		if !ok {
			return errNotServer
		}
	}
	if leaf.KeyUsage != 0 && leaf.KeyUsage&(x509.KeyUsageDigitalSignature|x509.KeyUsageKeyEncipherment) == 0 {
		return errNotServer
	}
	return nil
}

// selfSigned reports whether c is signed by its own key (CheckSignatureFrom would refuse a non-CA "parent").
func selfSigned(c *x509.Certificate) bool {
	return bytes.Equal(c.RawIssuer, c.RawSubject) && c.CheckSignature(c.SignatureAlgorithm, c.RawTBSCertificate, c.Signature) == nil
}

// keyMatches reports whether the leaf carries key's public key.
func keyMatches(key crypto.Signer, leaf *x509.Certificate) bool {
	pub, ok := key.Public().(interface{ Equal(crypto.PublicKey) bool })
	return ok && pub.Equal(leaf.PublicKey)
}

// checkOrder checks that every certificate is issued (and signed) by the next one, and that every one is valid now.
func checkOrder(certs []*x509.Certificate, now time.Time) error {
	for i := 0; i+1 < len(certs); i++ {
		c, up := certs[i], certs[i+1]
		if !bytes.Equal(c.RawIssuer, up.RawSubject) || !up.IsCA || c.CheckSignatureFrom(up) != nil {
			return errChainOrder
		}
	}
	for _, c := range certs[1:] {
		if now.Before(c.NotBefore) || now.After(c.NotAfter) {
			return errChainExpired
		}
	}
	return nil
}

// CheckZimbraPair checks a certificate chain and its key pushed from Zimbra and returns the TLS certificate to serve:
// the key matches the leaf, the leaf is a currently valid server certificate that is not self-signed, the chain is
// in order (leaf first, each one signed by the next), size caps hold.
func CheckZimbraPair(chainPEM, keyPEM []byte, now time.Time) (*tls.Certificate, error) {
	if len(chainPEM) > MaxChainPEM || len(keyPEM) > MaxKeyPEM {
		return nil, errTooLarge
	}
	certs, err := parseChainStrict(chainPEM)
	if err != nil {
		return nil, err
	}
	key, err := parseKeyStrict(keyPEM)
	if err != nil {
		return nil, err
	}
	leaf := certs[0]
	if !keyMatches(key, leaf) {
		return nil, errKeyMismatch
	}
	if err := checkLeaf(leaf, now); err != nil {
		return nil, err
	}
	if selfSigned(leaf) {
		return nil, errSelfSigned // Zimbra's own self-signed certificate is never pushed; this is not one to share
	}
	if err := checkOrder(certs, now); err != nil {
		return nil, err
	}
	c := &tls.Certificate{PrivateKey: key, Leaf: leaf}
	for _, x := range certs {
		c.Certificate = append(c.Certificate, x.Raw)
	}
	return c, nil
}

// ChainHash is hex SHA-256 over the DER certificates of the chain in order (PROTOCOL 3.4: the Zimbra side compares it
// with its own to push only a changed certificate). Public data only.
func ChainHash(c *tls.Certificate) string {
	h := sha256.New()
	for _, d := range c.Certificate {
		h.Write(d)
	}
	return hex.EncodeToString(h.Sum(nil))
}

// encodeZimbraPEM gives the file contents: the key as PKCS#8, then the chain. The caller zeroes the result.
func encodeZimbraPEM(c *tls.Certificate) ([]byte, error) {
	der, err := x509.MarshalPKCS8PrivateKey(c.PrivateKey)
	if err != nil {
		return nil, err
	}
	out := pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: der})
	zero(der)
	for _, d := range c.Certificate {
		out = append(out, pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: d})...)
	}
	return out, nil
}

// splitZimbraPEM separates the stored file into key and chain (both point into b).
func splitZimbraPEM(b []byte) (keyPEM, chainPEM []byte, err error) {
	end := []byte("-----END PRIVATE KEY-----")
	i := bytes.Index(b, end)
	if i < 0 {
		return nil, nil, errBadKey
	}
	i += len(end)
	return b[:i], b[i:], nil
}

// readPrivateFile reads a file of the data directory: a regular file (no link followed) of at most max bytes, into
// one buffer of its own (the caller zeroes it).
func readPrivateFile(path string, max int64) ([]byte, error) {
	f, err := os.OpenFile(path, os.O_RDONLY|syscall.O_NOFOLLOW|syscall.O_CLOEXEC, 0)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	st, err := f.Stat()
	if err != nil {
		return nil, err
	}
	if !st.Mode().IsRegular() || st.Size() > max {
		return nil, errTooLarge
	}
	b := make([]byte, max+1)
	n, err := io.ReadFull(f, b)
	if err != nil && err != io.ErrUnexpectedEOF && err != io.EOF {
		zero(b)
		return nil, err
	}
	if int64(n) > max {
		zero(b)
		return nil, errTooLarge
	}
	return b[:n], nil
}

// loadZimbraFile reads and checks zimbra.pem.
func (a *App) loadZimbraFile() (*tls.Certificate, error) {
	b, err := readPrivateFile(filepath.Join(a.Boot.DataDir, ZimbraPEM), MaxChainPEM+MaxKeyPEM)
	if err != nil {
		if os.IsNotExist(err) {
			return nil, errors.New("missing")
		}
		return nil, errBadKey
	}
	defer zero(b)
	k, ch, err := splitZimbraPEM(b)
	if err != nil {
		return nil, err
	}
	return CheckZimbraPair(ch, k, a.now())
}

// CertInfo describes the LDAPS certificate in use (health, PROTOCOL 5).
type CertInfo struct {
	Source      string
	Subject     string
	Issuer      string
	SANs        []string
	SHA256      string
	ChainSHA256 string // Zimbra's certificate only
	Trusted     bool   // verifies against this host's system roots (as a mail program with an ordinary trust store would)
	SelfSigned  bool
}

// clip keeps a display string printable and short.
func clip(s string, n int) string {
	s = strings.Map(func(r rune) rune {
		if r < 0x20 || r == 0x7f || r == utf8.RuneError {
			return -1
		}
		return r
	}, s)
	if len(s) > n {
		s = s[:n]
		for !utf8.ValidString(s) {
			s = s[:len(s)-1]
		}
	}
	return s
}

func describeCert(c *tls.Certificate, source string, now time.Time) *CertInfo {
	leaf := c.Leaf
	if leaf == nil {
		return &CertInfo{Source: source}
	}
	sum := sha256.Sum256(leaf.Raw)
	in := &CertInfo{Source: source, SHA256: hex.EncodeToString(sum[:])}
	in.Subject = clip(leaf.Subject.CommonName, 256)
	if in.Subject == "" {
		in.Subject = clip(leaf.Subject.String(), 256)
	}
	in.Issuer = clip(leaf.Issuer.String(), 256)
	for _, n := range leaf.DNSNames {
		if len(in.SANs) == 50 {
			break
		}
		in.SANs = append(in.SANs, clip(n, 253))
	}
	for _, ip := range leaf.IPAddresses {
		if len(in.SANs) == 50 {
			break
		}
		in.SANs = append(in.SANs, ip.String())
	}
	in.SelfSigned = selfSigned(leaf)
	if source == SourceZimbra {
		in.ChainSHA256 = ChainHash(c)
	}
	inter := x509.NewCertPool()
	for _, d := range c.Certificate[1:] {
		if x, err := x509.ParseCertificate(d); err == nil {
			inter.AddCert(x)
		}
	}
	if !in.SelfSigned {
		_, err := leaf.Verify(x509.VerifyOptions{Intermediates: inter, CurrentTime: now,
			KeyUsages: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}})
		in.Trusted = err == nil
	}
	return in
}

// ldapsSource is the stored choice ("gateway" when none).
func (a *App) ldapsSource() string {
	if b, ok, _ := a.Store.Get("ldaps_source"); ok && string(b) == SourceZimbra {
		return SourceZimbra
	}
	return SourceGateway
}

// loadLDAPS puts the stored certificate in place: Zimbra's when that is the stored choice and it still checks out,
// else the gateway's own. At start a Zimbra certificate that fails falls back to the gateway's own one; on SIGHUP the
// certificate in use stays when the file cannot be used.
func (a *App) loadLDAPS(start bool) error {
	dd := a.Boot.DataDir
	if a.ldapsSource() == SourceZimbra {
		c, err := a.loadZimbraFile()
		if err == nil {
			a.LDAPS.Set(c)
			a.setLDAPSInfo(describeCert(c, SourceZimbra, a.now()), "")
			a.Log.Emit(event.Notice, "cert_loaded", "which", "ldaps", "source", SourceZimbra, "subject", c.Leaf.Subject.CommonName,
				"not_after", c.Leaf.NotAfter.UTC().Format(time.RFC3339))
			return nil
		}
		a.Log.Emit(event.Err, "cert_reload_failed", "which", "ldaps", "source", SourceZimbra, "error", reasonOf(err))
		if !start && a.LDAPS.Leaf() != nil {
			a.setLDAPSError(reasonOf(err))
			return nil
		}
		defer a.setLDAPSError(reasonOf(err))
	}
	leaf, err := a.LDAPS.Load(filepath.Join(dd, LDAPSCrt), filepath.Join(dd, LDAPSKey))
	if err != nil {
		if start {
			return err
		}
		a.Log.Emit(event.Err, "cert_reload_failed", "which", "ldaps", "source", SourceGateway, "error", "load")
		return nil
	}
	if c, _ := a.LDAPS.Get(nil); c != nil {
		a.setLDAPSInfo(describeCert(c, SourceGateway, a.now()), "")
	}
	a.Log.Emit(event.Notice, "cert_loaded", "which", "ldaps", "source", SourceGateway, "subject", leaf.Subject.CommonName,
		"not_after", leaf.NotAfter.UTC().Format(time.RFC3339))
	return nil
}

func reasonOf(err error) string {
	var ce certErr
	if errors.As(err, &ce) {
		return string(ce)
	}
	if err != nil && err.Error() == "missing" {
		return "missing"
	}
	return "invalid"
}

// setLDAPSInfo records the certificate in use; errCode is the last refusal of a Zimbra certificate ("" clears it).
func (a *App) setLDAPSInfo(in *CertInfo, errCode string) {
	a.ldapsInfo.Store(in)
	a.ldapsErr.Store(&errCode)
}

func (a *App) setLDAPSError(code string) {
	a.ldapsErr.Store(&code)
}

// ignoreJSON accepts any value without keeping it (used to list the keys of an object).
type ignoreJSON struct{}

func (*ignoreJSON) UnmarshalJSON([]byte) error { return nil }

// secretPEM is a JSON string decoded into a buffer this process owns, so it can be zeroed after use. Only printable
// ASCII and the escapes \n \r \/ are accepted (a PEM key needs nothing else).
type secretPEM []byte

func (s *secretPEM) UnmarshalJSON(b []byte) error {
	if len(b) < 2 || b[0] != '"' || b[len(b)-1] != '"' || len(b) > 2*MaxKeyPEM {
		return errBadKey
	}
	zero(*s) // a repeated key: the earlier value is not left behind
	*s = nil
	out := make([]byte, 0, len(b))
	for i := 1; i < len(b)-1; i++ {
		c := b[i]
		if c == '\\' {
			if i+1 >= len(b)-1 {
				zero(out)
				return errBadKey
			}
			i++
			switch b[i] {
			case 'n':
				c = '\n'
			case 'r':
				c = '\r'
			case '/':
				c = '/'
			default:
				zero(out)
				return errBadKey
			}
		} else if c < 0x20 || c > 0x7e || c == '"' {
			zero(out)
			return errBadKey
		}
		out = append(out, c)
	}
	if len(out) > MaxKeyPEM {
		zero(out)
		return errTooLarge
	}
	*s = out
	return nil
}

// certPush is the body of the "cert" kind (PROTOCOL 3.4).
type certPush struct {
	Source  string    `json:"source"`
	CertPEM string    `json:"cert_pem"`
	KeyPEM  secretPEM `json:"key_pem"`
}

// decodeCertPush decodes without a json.Decoder (which would keep its own copy of the key in a buffer that cannot be
// zeroed): unknown keys are refused by listing the keys first. The caller zeroes c.KeyPEM.
func decodeCertPush(body []byte) (*certPush, error) {
	if len(body) > 2*(MaxChainPEM+MaxKeyPEM)+1024 { // (JSON escaping at most doubles the PEM text)
		return nil, errTooLarge
	}
	var keys map[string]*ignoreJSON
	if err := json.Unmarshal(body, &keys); err != nil {
		return nil, errors.New("json")
	}
	for k := range keys {
		if k != "source" && k != "cert_pem" && k != "key_pem" {
			return nil, errors.New("json")
		}
	}
	c := &certPush{}
	if err := json.Unmarshal(body, c); err != nil {
		zero(c.KeyPEM)
		var ce certErr
		if errors.As(err, &ce) {
			return nil, ce
		}
		return nil, errors.New("json")
	}
	if len(c.CertPEM) > MaxChainPEM {
		zero(c.KeyPEM)
		return nil, errTooLarge
	}
	return c, nil
}

// applyCert handles a verified "cert" push (called with the push lock held). It returns a refusal reason (and the HTTP status), or "" when applied.
func (a *App) applyCert(body []byte) (int, string, string) {
	c, err := decodeCertPush(body)
	if err != nil {
		return 422, "bad_payload", err.Error()
	}
	defer zero(c.KeyPEM)
	dd := a.Boot.DataDir
	switch {
	case c.Source == "" && c.CertPEM != "" && len(c.KeyPEM) == 0:
		// The administrator's CA-signed certificate for the gateway's own key (CSR, 0.1.0). It is the one in use only
		// while the gateway's own certificate is chosen; otherwise it is kept for a switch back.
		key, err := LoadKey(filepath.Join(dd, LDAPSKey))
		if err != nil {
			return 500, "key_error", ""
		}
		leaf, err := CheckChain([]byte(c.CertPEM), key, a.now())
		if err != nil {
			return 422, "bad_payload", err.Error()
		}
		if err := WriteFileAtomic(filepath.Join(dd, LDAPSCrt), []byte(c.CertPEM)); err != nil {
			return 500, "store_error", ""
		}
		_ = os.Remove(filepath.Join(dd, LDAPSCSR))
		active := a.ldapsSource() == SourceGateway
		if active {
			_ = a.loadLDAPS(false) // (the push lock is held here)
		}
		a.Log.Emit(event.Notice, "cert_updated", "source", SourceGateway, "active", boolStr(active), "subject", leaf.Subject.CommonName,
			"not_after", leaf.NotAfter.UTC().Format(time.RFC3339))
		return 0, "", ""
	case c.Source == SourceZimbra && c.CertPEM != "" && len(c.KeyPEM) > 0:
		tc, err := CheckZimbraPair([]byte(c.CertPEM), c.KeyPEM, a.now())
		if err != nil {
			// The certificate in use stays; the refusal is an alert on the Zimbra side.
			a.setLDAPSError(reasonOf(err))
			a.Log.Emit(event.Warning, "cert_rejected", "source", SourceZimbra, "reason", reasonOf(err))
			return 422, "bad_payload", reasonOf(err)
		}
		file, err := encodeZimbraPEM(tc)
		if err != nil {
			return 500, "store_error", ""
		}
		err = WriteFileAtomic(filepath.Join(dd, ZimbraPEM), file)
		zero(file)
		if err != nil {
			return 500, "store_error", ""
		}
		if err := a.Store.Put("ldaps_source", []byte(SourceZimbra)); err != nil {
			return 500, "store_error", ""
		}
		a.LDAPS.Set(tc)
		a.setLDAPSInfo(describeCert(tc, SourceZimbra, a.now()), "")
		a.Log.Emit(event.Notice, "cert_updated", "source", SourceZimbra, "active", "true", "subject", tc.Leaf.Subject.CommonName,
			"not_after", tc.Leaf.NotAfter.UTC().Format(time.RFC3339))
		return 0, "", ""
	case c.Source == SourceGateway && c.CertPEM == "" && len(c.KeyPEM) == 0:
		// Back to the gateway's own certificate. The copy of Zimbra's key goes first: if it cannot be removed the
		// answer is an error (the Zimbra side then does not record the switch as done and tries again), and it is
		// removed even when the gateway's own certificate cannot be loaded.
		if err := removeZimbraPEM(dd); err != nil {
			a.Log.Emit(event.Err, "store_error", "file", ZimbraPEM)
			return 500, "store_error", ""
		}
		var h CertHolder
		leaf, err := h.Load(filepath.Join(dd, LDAPSCrt), filepath.Join(dd, LDAPSKey))
		if err != nil {
			return 500, "key_error", ""
		}
		if err := a.Store.Put("ldaps_source", []byte(SourceGateway)); err != nil {
			return 500, "store_error", ""
		}
		own, _ := h.Get(nil)
		a.LDAPS.Set(own)
		a.setLDAPSInfo(describeCert(own, SourceGateway, a.now()), "")
		a.Log.Emit(event.Notice, "cert_updated", "source", SourceGateway, "active", "true", "subject", leaf.Subject.CommonName,
			"not_after", leaf.NotAfter.UTC().Format(time.RFC3339))
		return 0, "", ""
	}
	return 422, "bad_payload", "combination"
}

// removeZimbraPEM removes the stored copy of Zimbra's certificate and key (nil when it is not there).
func removeZimbraPEM(dd string) error {
	if err := os.Remove(filepath.Join(dd, ZimbraPEM)); err != nil && !os.IsNotExist(err) {
		return err
	}
	return nil
}

// CleanDataDir runs at start: temporary files of an interrupted WriteFileAtomic (they may hold a copy of a key) are
// removed, and so is a copy of Zimbra's key while the gateway's own certificate is the stored choice.
func (a *App) CleanDataDir() {
	dd := a.Boot.DataDir
	if m, err := filepath.Glob(filepath.Join(dd, ".tmp-*")); err == nil {
		for _, f := range m {
			if st, err := os.Lstat(f); err == nil && st.Mode().IsRegular() {
				_ = os.Remove(f)
			}
		}
	}
	if a.ldapsSource() == SourceGateway {
		if err := removeZimbraPEM(dd); err != nil {
			a.Log.Emit(event.Err, "store_error", "file", ZimbraPEM)
		}
	}
}

func boolStr(b bool) string {
	if b {
		return "true"
	}
	return "false"
}
