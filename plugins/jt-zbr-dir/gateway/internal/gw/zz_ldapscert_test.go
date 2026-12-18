package gw

// 0.1.2: the LDAPS certificate can be Zimbra's own certificate, pushed with its key (PROTOCOL 3.4). Offline tests of
// the checks, the hot swap (connections already open keep their certificate), refusals that keep the certificate in
// use, the switch back to the gateway's own certificate and restarts.

import (
	"bytes"
	"crypto"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/rsa"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/json"
	"encoding/pem"
	"math/big"
	"net"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

type testPKI struct {
	rootKey, interKey crypto.Signer
	root, inter       *x509.Certificate
}

func mkCert(t *testing.T, tmpl, parent *x509.Certificate, pub crypto.PublicKey, signer crypto.Signer) *x509.Certificate {
	t.Helper()
	der, err := x509.CreateCertificate(rand.Reader, tmpl, parent, pub, signer)
	if err != nil {
		t.Fatal(err)
	}
	c, err := x509.ParseCertificate(der)
	if err != nil {
		t.Fatal(err)
	}
	return c
}

var serialN int64 = 100

func serial() *big.Int { serialN++; return big.NewInt(serialN) }

func newPKI(t *testing.T) *testPKI {
	t.Helper()
	p := &testPKI{}
	rk, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	ik, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	p.rootKey, p.interKey = rk, ik
	now := time.Now()
	rt := &x509.Certificate{SerialNumber: serial(), Subject: pkix.Name{CommonName: "Test Root CA", Organization: []string{"jt-zbr-dir test"}},
		NotBefore: now.Add(-time.Hour), NotAfter: now.AddDate(5, 0, 0), IsCA: true, BasicConstraintsValid: true,
		KeyUsage: x509.KeyUsageCertSign | x509.KeyUsageCRLSign}
	p.root = mkCert(t, rt, rt, rk.Public(), rk)
	it := &x509.Certificate{SerialNumber: serial(), Subject: pkix.Name{CommonName: "Test Issuing CA"},
		NotBefore: now.Add(-time.Hour), NotAfter: now.AddDate(3, 0, 0), IsCA: true, BasicConstraintsValid: true,
		KeyUsage: x509.KeyUsageCertSign}
	p.inter = mkCert(t, it, p.root, ik.Public(), rk)
	return p
}

func (p *testPKI) leaf(t *testing.T, key crypto.Signer, cn string, nb, na time.Time) *x509.Certificate {
	tm := &x509.Certificate{SerialNumber: serial(), Subject: pkix.Name{CommonName: cn}, DNSNames: []string{cn, "*.example.com"},
		NotBefore: nb, NotAfter: na, KeyUsage: x509.KeyUsageDigitalSignature | x509.KeyUsageKeyEncipherment,
		ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}, BasicConstraintsValid: true}
	return mkCert(t, tm, p.inter, key.Public(), p.interKey)
}

func certsPEM(cs ...*x509.Certificate) string {
	var b bytes.Buffer
	for _, c := range cs {
		pem.Encode(&b, &pem.Block{Type: "CERTIFICATE", Bytes: c.Raw})
	}
	return b.String()
}

func keyPEM(t *testing.T, k crypto.Signer) string {
	der, err := x509.MarshalPKCS8PrivateKey(k)
	if err != nil {
		t.Fatal(err)
	}
	return string(pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: der}))
}

func rsaKey(t *testing.T, bits int) *rsa.PrivateKey {
	k, err := rsa.GenerateKey(rand.Reader, bits)
	if err != nil {
		t.Fatal(err)
	}
	return k
}

func wantReason(t *testing.T, err error, want string) {
	t.Helper()
	if err == nil || reasonOf(err) != want {
		t.Fatalf("want %s, got %v", want, err)
	}
}

func TestCheckZimbraPair(t *testing.T) {
	p := newPKI(t)
	now := time.Now()
	k := rsaKey(t, 2048)
	leaf := p.leaf(t, k, "mail.example.com", now.Add(-time.Hour), now.AddDate(0, 3, 0))
	chain := certsPEM(leaf, p.inter)
	kp := keyPEM(t, k)

	c, err := CheckZimbraPair([]byte(chain), []byte(kp), now)
	if err != nil {
		t.Fatal(err)
	}
	if len(c.Certificate) != 2 || c.Leaf.Subject.CommonName != "mail.example.com" {
		t.Fatalf("bad certificate %d", len(c.Certificate))
	}
	// with the root as well (some CAs hand it out): still in order
	if _, err := CheckZimbraPair([]byte(certsPEM(leaf, p.inter, p.root)), []byte(kp), now); err != nil {
		t.Fatal(err)
	}
	// an ECDSA key works too
	ek, _ := ecdsa.GenerateKey(elliptic.P384(), rand.Reader)
	el := p.leaf(t, ek, "mail.example.com", now.Add(-time.Hour), now.AddDate(0, 3, 0))
	if _, err := CheckZimbraPair([]byte(certsPEM(el, p.inter)), []byte(keyPEM(t, ek)), now); err != nil {
		t.Fatal(err)
	}

	// mismatched key
	other := rsaKey(t, 2048)
	_, err = CheckZimbraPair([]byte(chain), []byte(keyPEM(t, other)), now)
	wantReason(t, err, "key_mismatch")
	// bad keys: PKCS#1 block, encrypted, headers, garbage, two blocks, text before
	der := x509.MarshalPKCS1PrivateKey(k)
	_, err = CheckZimbraPair([]byte(chain), pem.EncodeToMemory(&pem.Block{Type: "RSA PRIVATE KEY", Bytes: der}), now)
	wantReason(t, err, "bad_key")
	_, err = CheckZimbraPair([]byte(chain), pem.EncodeToMemory(&pem.Block{Type: "ENCRYPTED PRIVATE KEY", Bytes: []byte{1, 2, 3}}), now)
	wantReason(t, err, "bad_key")
	_, err = CheckZimbraPair([]byte(chain), []byte(strings.Replace(kp, "-----\n", "-----\nProc-Type: 4,ENCRYPTED\n\n", 1)), now)
	wantReason(t, err, "bad_key")
	_, err = CheckZimbraPair([]byte(chain), []byte("not a key"), now)
	wantReason(t, err, "bad_key")
	_, err = CheckZimbraPair([]byte(chain), []byte(kp+kp), now)
	wantReason(t, err, "bad_key")
	_, err = CheckZimbraPair([]byte(chain), []byte("hello\n"+kp), now)
	wantReason(t, err, "bad_key")
	// weak keys
	wk := rsaKey(t, 1024)
	wl := p.leaf(t, wk, "mail.example.com", now.Add(-time.Hour), now.AddDate(0, 3, 0))
	_, err = CheckZimbraPair([]byte(certsPEM(wl, p.inter)), []byte(keyPEM(t, wk)), now)
	wantReason(t, err, "weak_key")

	// expired and not yet valid
	xl := p.leaf(t, k, "mail.example.com", now.AddDate(0, -3, 0), now.Add(-time.Minute))
	_, err = CheckZimbraPair([]byte(certsPEM(xl, p.inter)), []byte(kp), now)
	wantReason(t, err, "expired")
	fl := p.leaf(t, k, "mail.example.com", now.Add(time.Hour), now.AddDate(0, 3, 0))
	_, err = CheckZimbraPair([]byte(certsPEM(fl, p.inter)), []byte(kp), now)
	wantReason(t, err, "not_yet_valid")

	// chain order: intermediate first, a missing link, an unrelated certificate after the leaf
	_, err = CheckZimbraPair([]byte(certsPEM(p.inter, leaf)), []byte(kp), now)
	wantReason(t, err, "key_mismatch") // the first certificate must be the leaf
	_, err = CheckZimbraPair([]byte(certsPEM(leaf, p.root)), []byte(kp), now)
	wantReason(t, err, "chain_order")
	q := newPKI(t)
	_, err = CheckZimbraPair([]byte(certsPEM(leaf, q.inter)), []byte(kp), now)
	wantReason(t, err, "chain_order")
	_, err = CheckZimbraPair([]byte(certsPEM(leaf, p.inter, q.root)), []byte(kp), now)
	wantReason(t, err, "chain_order")

	// self-signed (Zimbra's own certificate is never shared)
	sk := rsaKey(t, 2048)
	st := &x509.Certificate{SerialNumber: serial(), Subject: pkix.Name{CommonName: "mail.example.com"}, NotBefore: now.Add(-time.Hour),
		NotAfter: now.AddDate(1, 0, 0), KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}}
	ss := mkCert(t, st, st, sk.Public(), sk)
	_, err = CheckZimbraPair([]byte(certsPEM(ss)), []byte(keyPEM(t, sk)), now)
	wantReason(t, err, "self_signed")
	// a CA certificate as leaf
	_, err = CheckZimbraPair([]byte(certsPEM(p.inter, p.root)), []byte(keyPEM(t, p.interKey)), now)
	wantReason(t, err, "leaf_is_ca")

	// oversized: chain, too many certificates, key
	_, err = CheckZimbraPair([]byte(chain+strings.Repeat(" ", MaxChainPEM)), []byte(kp), now)
	wantReason(t, err, "too_large")
	many := []*x509.Certificate{leaf}
	for i := 0; i < MaxChainCerts; i++ {
		many = append(many, p.inter)
	}
	_, err = CheckZimbraPair([]byte(certsPEM(many...)), []byte(kp), now)
	wantReason(t, err, "too_large")
	_, err = CheckZimbraPair([]byte(chain), []byte(kp+strings.Repeat("\n", MaxKeyPEM)), now)
	wantReason(t, err, "too_large")
	// other blocks or text in the chain
	_, err = CheckZimbraPair([]byte(chain+kp), []byte(kp), now)
	wantReason(t, err, "bad_chain")
	_, err = CheckZimbraPair([]byte("subject=foo\n"+chain), []byte(kp), now)
	wantReason(t, err, "bad_chain")
	_, err = CheckZimbraPair([]byte(chain+"trailing"), []byte(kp), now)
	wantReason(t, err, "bad_chain")
}

func TestSecretPEMDecode(t *testing.T) {
	c, err := decodeCertPush([]byte(`{"source":"zimbra","cert_pem":"x","key_pem":"-----BEGIN\n\/x\r\n"}`))
	if err != nil || string(c.KeyPEM) != "-----BEGIN\n/x\r\n" {
		t.Fatalf("%v %q", err, c)
	}
	for _, b := range []string{
		`{"source":"zimbra","key_pem":"` + "\\" + `u0041"}`, // a \u escape
		`{"source":"zimbra","key_pem":"a\tb"}`,
		`{"source":"zimbra","key_pem":1}`,
		`{"source":"zimbra","other":1}`,
		`{"source":"zimbra","key_pem":"` + strings.Repeat("A", MaxKeyPEM+1) + `"}`,
		`[1]`,
	} {
		if _, err := decodeCertPush([]byte(b)); err == nil {
			t.Errorf("accepted %s", b[:min(len(b), 60)])
		}
	}
	// a body far beyond the caps is refused before it is parsed
	if _, err := decodeCertPush([]byte(`{"cert_pem":"` + strings.Repeat("A", 3*MaxChainPEM) + `"}`)); reasonOf(err) != "too_large" {
		t.Fatalf("huge body: %v", err)
	}
	// a repeated key: the first value is zeroed, the last one kept
	c, err = decodeCertPush([]byte(`{"key_pem":"AAAA","key_pem":"BB"}`))
	if err != nil || string(c.KeyPEM) != "BB" {
		t.Fatalf("%v", err)
	}
}

// handshake connects to the gateway's LDAPS port and returns the leaf it presents (and the open connection).
func handshake(t *testing.T, addr string) (*tls.Conn, *x509.Certificate) {
	t.Helper()
	var err error
	for i := 0; i < 50; i++ { // closed test connections leave the per-address count a moment later (at most 3 unbound)
		var c *tls.Conn
		c, err = tls.DialWithDialer(&net.Dialer{Timeout: 5 * time.Second}, "tcp", addr, &tls.Config{InsecureSkipVerify: true}) //nolint:gosec // test
		if err == nil {
			return c, c.ConnectionState().PeerCertificates[0]
		}
		time.Sleep(50 * time.Millisecond)
	}
	t.Fatal(err)
	return nil, nil
}

func (e *env) health() map[string]any {
	code, m := e.post("/v1/pull", "pull", map[string]any{"events_after": 1 << 40, "limit": 1}, pushOpt{})
	if code != 200 {
		e.t.Fatalf("pull %d %v", code, m)
	}
	return m["health"].(map[string]any)
}

func TestZimbraCertRotation(t *testing.T) {
	e := newEnv(t)
	p := newPKI(t)
	now := time.Now()
	dd := e.app.Boot.DataDir

	c0, own := handshake(t, e.ldapAddr)
	defer c0.Close()
	if own.Subject.CommonName != "ldap.example.com" {
		t.Fatalf("own certificate expected, got %s", own.Subject.CommonName)
	}
	h := e.health()
	if h["ldaps_source"] != "gateway" || h["ldaps_self_signed"] != true || h["ldaps_trusted"] != false {
		t.Fatalf("health %v", h)
	}

	// 1. Zimbra's certificate
	k1 := rsaKey(t, 2048)
	l1 := p.leaf(t, k1, "mail.example.com", now.Add(-time.Hour), now.AddDate(0, 3, 0))
	code, m := e.post("/v1/push", "cert", map[string]any{"source": "zimbra", "cert_pem": certsPEM(l1, p.inter), "key_pem": keyPEM(t, k1)}, pushOpt{gzip: true})
	mustOK(t, code, m)
	c1, got := handshake(t, e.ldapAddr)
	defer c1.Close()
	if !got.Equal(l1) {
		t.Fatal("Zimbra certificate not served")
	}
	if len(c1.ConnectionState().PeerCertificates) != 2 {
		t.Fatal("chain not served")
	}
	// the connection opened before keeps the certificate it started with
	if !c0.ConnectionState().PeerCertificates[0].Equal(own) {
		t.Fatal("old connection changed")
	}
	c0.Close()
	h = e.health()
	tc, _ := CheckZimbraPair([]byte(certsPEM(l1, p.inter)), []byte(keyPEM(t, k1)), now)
	if h["ldaps_source"] != "zimbra" || h["ldaps_chain_sha256"] != ChainHash(tc) || h["ldaps_subject"] != "mail.example.com" ||
		!strings.Contains(h["ldaps_issuer"].(string), "Test Issuing CA") || h["ldaps_self_signed"] != false || h["ldaps_trusted"] != false {
		t.Fatalf("health %v", h)
	}
	if sans, _ := h["ldaps_sans"].([]any); len(sans) != 2 || sans[1] != "*.example.com" {
		t.Fatalf("sans %v", h["ldaps_sans"])
	}
	st, err := os.Lstat(filepath.Join(dd, ZimbraPEM))
	if err != nil || st.Mode().Perm() != 0o600 {
		t.Fatalf("zimbra.pem: %v %v", err, st)
	}

	// 2. renewal (new key and certificate)
	k2, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	l2 := p.leaf(t, k2, "mail.example.com", now.Add(-time.Hour), now.AddDate(0, 6, 0))
	code, m = e.post("/v1/push", "cert", map[string]any{"source": "zimbra", "cert_pem": certsPEM(l2, p.inter), "key_pem": keyPEM(t, k2)}, pushOpt{gzip: true})
	mustOK(t, code, m)
	c2, got := handshake(t, e.ldapAddr)
	defer c2.Close()
	if !got.Equal(l2) || !c1.ConnectionState().PeerCertificates[0].Equal(l1) {
		t.Fatal("renewal not served, or the open connection changed")
	}
	c1.Close()

	// 3. refusals keep the certificate in use and say why
	k3 := rsaKey(t, 2048)
	bad := []map[string]any{
		{"source": "zimbra", "cert_pem": certsPEM(l1, p.inter), "key_pem": keyPEM(t, k3)},                                                               // mismatched key
		{"source": "zimbra", "cert_pem": certsPEM(p.leaf(t, k3, "x.example.com", now.AddDate(-1, 0, 0), now.Add(-time.Hour)), p.inter), "key_pem": keyPEM(t, k3)}, // expired
		{"source": "zimbra", "cert_pem": certsPEM(p.inter, l1), "key_pem": keyPEM(t, k1)},                                                               // order
		{"source": "zimbra", "cert_pem": certsPEM(l1, p.inter), "key_pem": "garbage"},                                                                   // bad key
		{"source": "zimbra", "cert_pem": certsPEM(l1, p.inter)},                                                                                         // no key
		{"source": "gateway", "cert_pem": certsPEM(l1, p.inter)},                                                                                        // combination
		{"source": "other"},
	}
	for i, b := range bad {
		code, m = e.post("/v1/push", "cert", b, pushOpt{gzip: true})
		if code != 422 || m["error"] != "bad_payload" {
			t.Fatalf("bad %d accepted: %d %v", i, code, m)
		}
		c, got := handshake(t, e.ldapAddr)
		c.Close()
		if !got.Equal(l2) {
			t.Fatalf("bad %d replaced the certificate", i)
		}
	}
	h = e.health()
	if h["ldaps_zimbra_error"] != "bad_key" || h["ldaps_source"] != "zimbra" {
		t.Fatalf("health after refusals %v", h)
	}
	if !strings.Contains(e.logs.String(), "event=cert_rejected") {
		t.Fatal("no cert_rejected event")
	}
	// the stored file never holds a refused key
	b, _ := os.ReadFile(filepath.Join(dd, ZimbraPEM))
	if !bytes.Contains(b, pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: l2.Raw})) {
		t.Fatal("zimbra.pem is not the accepted certificate")
	}
	// the key never reaches the event log
	if strings.Contains(e.logs.String(), "PRIVATE KEY") || strings.Contains(e.logs.String(), strings.Split(keyPEM(t, k2), "\n")[1]) {
		t.Fatal("key material in the log")
	}

	// 4. an administrator's certificate for the gateway's own key is kept, not used, while Zimbra's is chosen
	lk, _ := LoadKey(filepath.Join(dd, LDAPSKey))
	ownCA := p.leaf(t, lk, "ldap.example.com", now.Add(-time.Hour), now.AddDate(1, 0, 0))
	code, m = e.post("/v1/push", "cert", map[string]any{"cert_pem": certsPEM(ownCA, p.inter)}, pushOpt{gzip: true})
	mustOK(t, code, m)
	c, got := handshake(t, e.ldapAddr)
	c.Close()
	if !got.Equal(l2) {
		t.Fatal("own certificate upload replaced Zimbra's")
	}

	// 5. a restart loads Zimbra's certificate again
	e.app.LDAPS.Set(nil)
	if err := e.app.loadLDAPS(true); err != nil {
		t.Fatal(err)
	}
	c, got = handshake(t, e.ldapAddr)
	c.Close()
	if !got.Equal(l2) {
		t.Fatal("restart did not load Zimbra's certificate")
	}

	// 6. back to the gateway's own certificate (the uploaded CA-signed one): Zimbra's key is removed
	code, m = e.post("/v1/push", "cert", map[string]any{"source": "gateway"}, pushOpt{gzip: true})
	mustOK(t, code, m)
	c, got = handshake(t, e.ldapAddr)
	c.Close()
	if !got.Equal(ownCA) {
		t.Fatalf("own certificate not restored: %s", got.Subject.CommonName)
	}
	if _, err := os.Lstat(filepath.Join(dd, ZimbraPEM)); !os.IsNotExist(err) {
		t.Fatal("zimbra.pem not removed")
	}
	h = e.health()
	if h["ldaps_source"] != "gateway" || h["ldaps_chain_sha256"] != nil || h["ldaps_zimbra_error"] != nil {
		t.Fatalf("health %v", h)
	}
	if !c2.ConnectionState().PeerCertificates[0].Equal(l2) {
		t.Fatal("open connection changed on the switch back")
	}
}

func TestZimbraCertStartFallback(t *testing.T) {
	e := newEnv(t)
	p := newPKI(t)
	now := time.Now()
	dd := e.app.Boot.DataDir
	k := rsaKey(t, 2048)
	l := p.leaf(t, k, "mail.example.com", now.Add(-time.Hour), now.AddDate(0, 3, 0))
	code, m := e.post("/v1/push", "cert", map[string]any{"source": "zimbra", "cert_pem": certsPEM(l, p.inter), "key_pem": keyPEM(t, k)}, pushOpt{gzip: true})
	mustOK(t, code, m)

	// a damaged file: SIGHUP keeps the certificate in use
	if err := WriteFileAtomic(filepath.Join(dd, ZimbraPEM), []byte("broken")); err != nil {
		t.Fatal(err)
	}
	e.app.ReloadCerts()
	c, got := handshake(t, e.ldapAddr)
	c.Close()
	if !got.Equal(l) {
		t.Fatal("SIGHUP dropped the certificate in use")
	}
	// at start it falls back to the gateway's own certificate and says why
	e.app.LDAPS.Set(nil)
	if err := e.app.loadLDAPS(true); err != nil {
		t.Fatal(err)
	}
	c, got = handshake(t, e.ldapAddr)
	c.Close()
	if got.Subject.CommonName != "ldap.example.com" {
		t.Fatal("no fallback to the own certificate")
	}
	h := e.health()
	if h["ldaps_source"] != "gateway" || h["ldaps_zimbra_error"] != "bad_key" {
		t.Fatalf("health %v", h)
	}
	// a link instead of the file is not followed
	os.Remove(filepath.Join(dd, ZimbraPEM))
	os.Symlink("/etc/hostname", filepath.Join(dd, ZimbraPEM))
	if _, err := e.app.loadZimbraFile(); err == nil {
		t.Fatal("followed a link")
	}
	// the stored certificate expired while the gateway was down: own certificate at start
	os.Remove(filepath.Join(dd, ZimbraPEM))
	code, m = e.post("/v1/push", "cert", map[string]any{"source": "zimbra", "cert_pem": certsPEM(l, p.inter), "key_pem": keyPEM(t, k)}, pushOpt{gzip: true})
	mustOK(t, code, m)
	e.app.now = func() time.Time { return now.AddDate(0, 4, 0) }
	defer func() { e.app.now = time.Now }()
	e.app.LDAPS.Set(nil)
	if err := e.app.loadLDAPS(true); err != nil {
		t.Fatal(err)
	}
	if e.app.ldapsInfo.Load().Source != "gateway" || *e.app.ldapsErr.Load() != "expired" {
		t.Fatal("expired stored certificate used at start")
	}
}

func TestChainHashStable(t *testing.T) {
	p := newPKI(t)
	k := rsaKey(t, 2048)
	now := time.Now()
	l := p.leaf(t, k, "mail.example.com", now.Add(-time.Hour), now.AddDate(0, 3, 0))
	a, _ := CheckZimbraPair([]byte(certsPEM(l, p.inter)), []byte(keyPEM(t, k)), now)
	// the same certificates with other PEM line breaks give the same hash
	pemCRLF := strings.ReplaceAll(certsPEM(l, p.inter), "\n", "\r\n")
	b, err := CheckZimbraPair([]byte(pemCRLF), []byte(keyPEM(t, k)), now)
	if err != nil {
		t.Fatal(err)
	}
	if ChainHash(a) != ChainHash(b) || len(ChainHash(a)) != 64 {
		t.Fatal("hash depends on PEM formatting")
	}
	j, _ := json.Marshal(ChainHash(a))
	_ = j
}

// M2 (review): the copy of Zimbra's key goes first when switching back, an error when it cannot be removed, removed
// even when the gateway's own certificate cannot be loaded; leftovers are cleaned at start.
func TestZimbraCertRemoval(t *testing.T) {
	e := newEnv(t)
	p := newPKI(t)
	now := time.Now()
	dd := e.app.Boot.DataDir
	k := rsaKey(t, 2048)
	l := p.leaf(t, k, "mail.example.com", now.Add(-time.Hour), now.AddDate(0, 3, 0))
	zim := map[string]any{"source": "zimbra", "cert_pem": certsPEM(l, p.inter), "key_pem": keyPEM(t, k)}
	code, m := e.post("/v1/push", "cert", zim, pushOpt{gzip: true})
	mustOK(t, code, m)

	// zimbra.pem cannot be removed (here: a non-empty directory in its place): 500, nothing switched
	os.Remove(filepath.Join(dd, ZimbraPEM))
	os.MkdirAll(filepath.Join(dd, ZimbraPEM, "x"), 0o700)
	code, m = e.post("/v1/push", "cert", map[string]any{"source": "gateway"}, pushOpt{gzip: true})
	if code != 500 || m["error"] != "store_error" || e.app.ldapsSource() != SourceZimbra {
		t.Fatalf("switch back with an unremovable copy: %d %v %s", code, m, e.app.ldapsSource())
	}
	os.RemoveAll(filepath.Join(dd, ZimbraPEM))
	code, m = e.post("/v1/push", "cert", zim, pushOpt{gzip: true})
	mustOK(t, code, m)

	// the gateway's own certificate cannot be loaded: an error, but the copy of Zimbra's key is gone
	os.Rename(filepath.Join(dd, LDAPSCrt), filepath.Join(dd, LDAPSCrt+".away"))
	code, m = e.post("/v1/push", "cert", map[string]any{"source": "gateway"}, pushOpt{gzip: true})
	if code != 500 || m["error"] != "key_error" {
		t.Fatalf("own certificate missing: %d %v", code, m)
	}
	if _, err := os.Lstat(filepath.Join(dd, ZimbraPEM)); !os.IsNotExist(err) {
		t.Fatal("zimbra.pem kept although the switch back was asked for")
	}
	os.Rename(filepath.Join(dd, LDAPSCrt+".away"), filepath.Join(dd, LDAPSCrt))

	// start: temporary files removed; zimbra.pem removed while the gateway's own certificate is the stored choice
	if err := e.app.Store.Put("ldaps_source", []byte(SourceGateway)); err != nil {
		t.Fatal(err)
	}
	os.WriteFile(filepath.Join(dd, ".tmp-123"), []byte("secret"), 0o600)
	os.WriteFile(filepath.Join(dd, ZimbraPEM), []byte("left over"), 0o600)
	e.app.CleanDataDir()
	for _, f := range []string{".tmp-123", ZimbraPEM} {
		if _, err := os.Lstat(filepath.Join(dd, f)); !os.IsNotExist(err) {
			t.Fatalf("%s left at start", f)
		}
	}
	// while Zimbra's certificate is the choice, zimbra.pem stays
	e.app.Store.Put("ldaps_source", []byte(SourceZimbra))
	os.WriteFile(filepath.Join(dd, ZimbraPEM), []byte("in use"), 0o600)
	e.app.CleanDataDir()
	if _, err := os.Lstat(filepath.Join(dd, ZimbraPEM)); err != nil {
		t.Fatal("zimbra.pem removed although it is the choice")
	}
}

// L9 (review): "trusted" is reported only while the certificate is valid.
func TestTrustedNotAfterExpiry(t *testing.T) {
	e := newEnv(t)
	e.app.ldapsInfo.Store(&CertInfo{Source: SourceGateway, Trusted: true})
	if h := e.app.health(); !h.LDAPSTrusted {
		t.Fatal("trusted not reported while valid")
	}
	e.app.now = func() time.Time { return time.Now().AddDate(0, 2, 0) } // past the 30-day test certificate
	defer func() { e.app.now = time.Now }()
	if h := e.app.health(); h.LDAPSTrusted {
		t.Fatal("trusted reported for an expired certificate")
	}
}
