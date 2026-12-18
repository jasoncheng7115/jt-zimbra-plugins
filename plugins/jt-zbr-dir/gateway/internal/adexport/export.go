package adexport

import (
	"bytes"
	"compress/gzip"
	"crypto"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"
)

// Config is /etc/jt-zbr-dir-adexport/adexport.json.
type Config struct {
	Name         string   `json:"name"`
	LDAPURL      string   `json:"ldap_url"`
	LDAPPin      string   `json:"ldap_pin,omitempty"`
	LDAPCAFile   string   `json:"ldap_ca_file,omitempty"`
	BindDN       string   `json:"bind_dn"`
	PasswordFile string   `json:"password_file"`
	BaseOUs      []string `json:"base_ous"`
	ExcludeOUs   []string `json:"exclude_ous,omitempty"`
	ZimbraURL    string   `json:"zimbra_url"`
	ZimbraPin    string   `json:"zimbra_pin,omitempty"`
	ZimbraCAFile string   `json:"zimbra_ca_file,omitempty"`
	DataDir      string   `json:"data_dir"`
	MaxPeople    int      `json:"max_people,omitempty"`
	// Directory is the kind of directory: "ad" (Windows AD and Samba AD, the default) or "ucs" (Univention
	// Corporate Server's own OpenLDAP; a UCS with the Samba AD component can also be read as "ad").
	Directory string `json:"directory,omitempty"`
}

var nameRe = regexp.MustCompile(`^[A-Za-z0-9._-]{1,64}$`)

// LoadConfig reads and validates the config (unknown keys are errors).
func LoadConfig(path string) (*Config, error) {
	b, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	d := json.NewDecoder(bytes.NewReader(b))
	d.DisallowUnknownFields()
	var c Config
	if err := d.Decode(&c); err != nil {
		return nil, fmt.Errorf("config: %w", err)
	}
	switch {
	case !nameRe.MatchString(c.Name):
		return nil, errors.New("config: name must be 1-64 of A-Z a-z 0-9 . _ -")
	case !strings.HasPrefix(c.LDAPURL, "ldaps://"):
		return nil, errors.New("config: ldap_url must be ldaps://")
	case !strings.HasPrefix(c.ZimbraURL, "https://"):
		return nil, errors.New("config: zimbra_url must be https://")
	case len(c.BaseOUs) == 0:
		return nil, errors.New("config: base_ous is required")
	case c.DataDir == "" || !filepath.IsAbs(c.DataDir):
		return nil, errors.New("config: data_dir must be absolute")
	}
	if c.MaxPeople == 0 {
		c.MaxPeople = 100000
	}
	switch c.Directory {
	case "":
		c.Directory = "ad"
	case "ad", "ucs":
	default:
		return nil, errors.New(`config: directory must be "ad" or "ucs"`)
	}
	for _, dn := range append(append([]string{}, c.BaseOUs...), c.ExcludeOUs...) {
		if _, ok := normDNok(dn); !ok {
			return nil, fmt.Errorf("config: cannot parse DN %q", dn)
		}
	}
	return &c, nil
}

// Files in the data directory.
const (
	KeyFile    = "exporter.key" // ECDSA P-256 private key (PKCS#8 PEM), 0600
	IDKeyFile  = "id.key"       // 32 random bytes: HMAC key for published ids
	SeqFile    = "seq"
	StatusFile = "last-run.json"
)

func writePrivate(path string, data []byte) error {
	f, err := os.CreateTemp(filepath.Dir(path), ".tmp-*")
	if err != nil {
		return err
	}
	defer os.Remove(f.Name())
	if _, err := f.Write(data); err != nil {
		f.Close()
		return err
	}
	if err := f.Close(); err != nil {
		return err
	}
	return os.Rename(f.Name(), path)
}

// NewKey makes a fresh exporter key for "enroll --new-key" (Zimbra refuses a revoked key for good).
func NewKey() (*ecdsa.PrivateKey, error) { return ecdsa.GenerateKey(elliptic.P256(), rand.Reader) }

// SaveKey replaces the exporter key (written whole, then renamed): called only after Zimbra accepted it.
func SaveKey(dir string, k *ecdsa.PrivateKey) error {
	der, err := x509.MarshalPKCS8PrivateKey(k)
	if err != nil {
		return err
	}
	return writePrivate(filepath.Join(dir, KeyFile), pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: der}))
}

// EnsureKeys creates the exporter key and id key on first use.
func EnsureKeys(dir string) (*ecdsa.PrivateKey, []byte, error) {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return nil, nil, err
	}
	kp := filepath.Join(dir, KeyFile)
	if st, err := os.Stat(dir); err != nil || st.Mode().Perm()&0o077 != 0 {
		return nil, nil, fmt.Errorf("data dir %s must exist with mode 700", dir)
	}
	for _, f := range []string{KeyFile, IDKeyFile} {
		if st, err := os.Stat(filepath.Join(dir, f)); err == nil && st.Mode().Perm()&0o077 != 0 {
			return nil, nil, fmt.Errorf("%s must be mode 600", f)
		}
	}
	if _, err := os.Stat(kp); os.IsNotExist(err) {
		k, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
		if err != nil {
			return nil, nil, err
		}
		der, _ := x509.MarshalPKCS8PrivateKey(k)
		if err := writePrivate(kp, pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: der})); err != nil {
			return nil, nil, err
		}
	}
	ip := filepath.Join(dir, IDKeyFile)
	if _, err := os.Stat(ip); os.IsNotExist(err) {
		b := make([]byte, 32)
		if _, err := rand.Read(b); err != nil {
			return nil, nil, err
		}
		if err := writePrivate(ip, b); err != nil {
			return nil, nil, err
		}
	}
	kb, err := os.ReadFile(kp)
	if err != nil {
		return nil, nil, err
	}
	blk, _ := pem.Decode(kb)
	if blk == nil {
		return nil, nil, errors.New("bad exporter key")
	}
	k, err := x509.ParsePKCS8PrivateKey(blk.Bytes)
	if err != nil {
		return nil, nil, err
	}
	ek, ok := k.(*ecdsa.PrivateKey)
	if !ok {
		return nil, nil, errors.New("exporter key is not ECDSA")
	}
	idk, err := os.ReadFile(ip)
	if err != nil || len(idk) < 32 {
		return nil, nil, errors.New("bad id key")
	}
	return ek, idk, nil
}

// Fields read from the directory (SPEC 3.1: whitelist; data minimisation at the source).
var personAttrs = []string{"objectGUID", "mail", "cn", "sn", "givenName", "displayName", "telephoneNumber", "mobile", "title",
	"department", "company", "physicalDeliveryOfficeName", "userAccountControl", "msExchHideFromAddressLists"}

var attrMap = map[string]string{
	"cn": "cn", "sn": "sn", "givenname": "givenName", "displayname": "displayName", "telephonenumber": "telephoneNumber",
	"mobile": "mobile", "title": "title", "department": "department", "company": "company",
	"physicaldeliveryofficename": "physicalDeliveryOfficeName",
}

// UCS (OpenLDAP, inetOrgPerson and Univention schema). The account state is read from the three attributes UCS sets
// when a user is deactivated (sambaAcctFlags "D", krb5KDCFlags 254, shadowExpire 1); an account past its
// expiry date (shadowExpire in days) counts as disabled too. Passwords and keys are never asked for.
var ucsPersonAttrs = []string{"entryUUID", "mailPrimaryAddress", "mail", "cn", "sn", "givenName", "displayName", "telephoneNumber",
	"mobile", "title", "departmentNumber", "o", "roomNumber", "sambaAcctFlags", "krb5KDCFlags", "shadowExpire"}

var ucsAttrMap = map[string]string{
	"cn": "cn", "sn": "sn", "givenname": "givenName", "displayname": "displayName", "telephonenumber": "telephoneNumber",
	"mobile": "mobile", "title": "title", "departmentnumber": "department", "o": "company",
	"roomnumber": "physicalDeliveryOfficeName",
}

// directory describes how one kind of directory is read.
type directory struct {
	ouFilter, personFilter []byte
	attrs                  []string
	attrMap                map[string]string
	mail                   func(e *Entry) string
	reason                 func(e *Entry, now time.Time) string // "disabled", "hidden" or ""
	id                     func(e *Entry) []byte                // stable id source, nil: use the DN
	// stateAttr must be readable on the people read; when no entry carries it, the bind account cannot see the
	// account state and the run stops instead of publishing deactivated people as active ("" = no such check).
	stateAttr string
}

func dirFor(kind string) directory {
	if kind == "ucs" {
		return directory{
			ouFilter:     FEq("objectClass", "organizationalUnit"),
			personFilter: FEq("univentionObjectType", "users/user"),
			attrs:        ucsPersonAttrs,
			attrMap:      ucsAttrMap,
			stateAttr:    "sambaacctflags",
			mail: func(e *Entry) string {
				if m := e.First("mailPrimaryAddress"); m != "" {
					return m
				}
				return e.First("mail")
			},
			reason: func(e *Entry, now time.Time) string {
				if strings.ContainsRune(strings.Trim(e.First("sambaAcctFlags"), "[] "), 'D') || e.First("krb5KDCFlags") == "254" {
					return "disabled"
				}
				if v := e.First("shadowExpire"); v != "" {
					if d, err := strconv.ParseInt(v, 10, 64); err == nil && d <= now.Unix()/86400 {
						return "disabled" // 1 = deactivated, or the account has expired
					}
				}
				return ""
			},
			id: func(e *Entry) []byte {
				if u := e.First("entryUUID"); len(u) == 36 {
					return []byte("uuid:" + strings.ToLower(u))
				}
				return nil
			},
		}
	}
	return directory{
		ouFilter:     FEq("objectClass", "organizationalUnit"),
		personFilter: FAnd(FEq("objectCategory", "person"), FEq("objectClass", "user")),
		attrs:        personAttrs,
		attrMap:      attrMap,
		mail:         func(e *Entry) string { return e.First("mail") },
		reason: func(e *Entry, _ time.Time) string {
			uac, _ := strconv.ParseInt(e.First("userAccountControl"), 10, 64)
			switch {
			case uac&2 != 0:
				return "disabled"
			case strings.EqualFold(e.First("msExchHideFromAddressLists"), "TRUE"):
				return "hidden"
			}
			return ""
		},
		id: func(e *Entry) []byte {
			if g := e.Attrs["objectguid"]; len(g) == 1 && len(g[0]) == 16 {
				return g[0] // stable across moves and renames
			}
			return nil
		},
	}
}

// OU is one tree node.
type OU struct {
	ID     string `json:"id"`
	Name   string `json:"name"`
	Parent string `json:"parent,omitempty"`
}

// Person is one exported person.
type Person struct {
	ID    string              `json:"id"`
	OU    string              `json:"ou"`
	Mail  string              `json:"mail"`
	Attrs map[string][]string `json:"attrs"`
}

// Snapshot is the message sent to Zimbra.
type Snapshot struct {
	Version   int      `json:"version"`
	Exporter  string   `json:"exporter"`
	Generated int64    `json:"generated"`
	OUs       []OU     `json:"ous"`
	People    []Person `json:"people"`
}

// Summary describes one run for logs.
type Summary struct {
	OUs, People, Excluded int
	Reasons               map[string]int
}

func hid(key []byte, kind string, v []byte) string {
	m := hmac.New(sha256.New, key)
	m.Write([]byte(kind + ":"))
	m.Write(v)
	return hex.EncodeToString(m.Sum(nil)[:16])
}

func clean(s string, max int) string {
	if !utf8.ValidString(s) {
		return ""
	}
	var b strings.Builder
	n := 0
	for _, r := range s {
		// The same set Zimbra and the gateway refuse, so no record is dropped there.
		if r == utf8.RuneError || unicode.IsControl(r) || unicode.In(r, unicode.Cf, unicode.Zl, unicode.Zp, unicode.Co, unicode.Cs) ||
			r&0xFFFE == 0xFFFE || (r >= 0xFDD0 && r <= 0xFDEF) || !unicode.In(r, unicode.L, unicode.M, unicode.N, unicode.P, unicode.S, unicode.Zs) {
			continue
		}
		if n >= max {
			break
		}
		b.WriteRune(r)
		n++
	}
	return strings.TrimSpace(b.String())
}

// normDN puts a DN into one comparison form: RDNs split at unescaped
// commas, spaces around "=" and "," removed, escapes (\, and \2C) decoded and
// re-escaped one way, lower case. "OU=A B, DC=x" and "ou=a b,dc=x" compare
// equal. ok is false for a DN that cannot be parsed.
func normDNok(dn string) (string, bool) {
	var rdns []string
	var cur []byte
	flush := func() bool {
		r := strings.TrimSpace(string(cur))
		i := strings.IndexByte(r, '=')
		if i <= 0 {
			return false
		}
		rdns = append(rdns, strings.ToLower(strings.TrimSpace(r[:i]))+"="+strings.ToLower(strings.TrimSpace(r[i+1:])))
		cur = cur[:0]
		return true
	}
	for i := 0; i < len(dn); i++ {
		ch := dn[i]
		switch {
		case ch == '\\' && i+2 < len(dn) && isHex(dn[i+1]) && isHex(dn[i+2]):
			v, _ := strconv.ParseUint(dn[i+1:i+3], 16, 8)
			cur = append(cur, escapeByte(byte(v))...)
			i += 2
		case ch == '\\' && i+1 < len(dn):
			cur = append(cur, escapeByte(dn[i+1])...)
			i++
		case ch == ',':
			if !flush() {
				return "", false
			}
		default:
			cur = append(cur, ch)
		}
	}
	if !flush() {
		return "", false
	}
	return strings.Join(rdns, ","), true
}

func isHex(c byte) bool {
	return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F')
}

func escapeByte(b byte) []byte {
	switch b {
	case ',', '+', '"', '\\', '<', '>', ';', '=':
		return []byte{'\\', b}
	}
	return []byte{b}
}

func normDN(dn string) string {
	n, ok := normDNok(dn)
	if !ok {
		return strings.ToLower(strings.TrimSpace(dn))
	}
	return n
}

// parentDN removes the first RDN (handles escaped commas).
func parentDN(dn string) string {
	for i := 0; i < len(dn); i++ {
		switch dn[i] {
		case '\\':
			i++
		case ',':
			return dn[i+1:]
		}
	}
	return ""
}

// firstValue returns the value of the first RDN, unescaped for display.
func firstValue(dn string) string {
	end := len(dn)
	for i := 0; i < len(dn); i++ {
		if dn[i] == '\\' {
			i++
			continue
		}
		if dn[i] == ',' {
			end = i
			break
		}
	}
	rdn := dn[:end]
	if j := strings.IndexByte(rdn, '='); j >= 0 {
		rdn = rdn[j+1:]
	}
	var b strings.Builder
	for i := 0; i < len(rdn); i++ {
		if rdn[i] == '\\' && i+1 < len(rdn) {
			if i+2 < len(rdn) {
				if v, err := strconv.ParseUint(rdn[i+1:i+3], 16, 8); err == nil {
					b.WriteByte(byte(v))
					i += 2
					continue
				}
			}
			b.WriteByte(rdn[i+1])
			i++
			continue
		}
		b.WriteByte(rdn[i])
	}
	return b.String()
}

var mailRe = regexp.MustCompile(`^[a-z0-9._%+\-]{1,64}@[a-z0-9]([a-z0-9-]{0,62}[a-z0-9])?(\.[a-z0-9]([a-z0-9-]{0,62}[a-z0-9])?)+$`)

// Read reads the configured OUs and people.
func Read(c *Conn, cfg *Config, idKey []byte) (*Snapshot, Summary, error) {
	dir := dirFor(cfg.Directory)
	now := time.Now()
	sum := Summary{Reasons: map[string]int{}}
	snap := &Snapshot{Version: 1, Exporter: cfg.Name, Generated: time.Now().Unix()}
	excluded := func(dn string) bool {
		n := normDN(dn)
		for _, x := range cfg.ExcludeOUs {
			x = normDN(x)
			if n == x || strings.HasSuffix(n, ","+x) {
				return true
			}
		}
		return false
	}
	ouIDs := map[string]string{} // normalised DN -> id
	for _, base := range cfg.BaseOUs {
		ous, err := c.Search(base, dir.ouFilter, []string{"ou"}, 100000)
		if err != nil {
			return nil, sum, err
		}
		// The base itself is always the top of its tree, also when it is a container and not an OU (AD's
		// CN=Users, UCS's cn=users): read it on its own.
		hasBase := false
		for _, o := range ous {
			if normDN(o.DN) == normDN(base) {
				hasBase = true
				break
			}
		}
		if !hasBase {
			b, err := c.SearchScope(base, ScopeBase, FPres("objectClass"), []string{"ou"}, 1)
			if err != nil {
				return nil, sum, err
			}
			if len(b) != 1 {
				return nil, sum, fmt.Errorf("base %s not found", sanitize(base))
			}
			ous = append(ous, b[0])
		}
		sort.Slice(ous, func(i, j int) bool { return len(ous[i].DN) < len(ous[j].DN) })
		for _, o := range ous {
			if excluded(o.DN) {
				continue
			}
			id := hid(idKey, "ou", []byte(normDN(o.DN)))
			name := clean(o.First("ou"), 64)
			if name == "" {
				name = clean(firstValue(o.DN), 64)
			}
			parent := ""
			if normDN(o.DN) != normDN(base) {
				parent = ouIDs[normDN(parentDN(o.DN))]
			}
			ouIDs[normDN(o.DN)] = id
			snap.OUs = append(snap.OUs, OU{ID: id, Name: name, Parent: parent})
		}
		people, err := c.Search(base, dir.personFilter, dir.attrs, cfg.MaxPeople)
		if err != nil {
			return nil, sum, err
		}
		if dir.stateAttr != "" && len(people) > 0 {
			seen := false
			for _, p := range people {
				if len(p.Attrs[dir.stateAttr]) > 0 {
					seen = true
					break
				}
			}
			if !seen {
				return nil, sum, fmt.Errorf("cannot read the account state (%s) of the people under %s: give the bind account read access to it", dir.stateAttr, sanitize(base))
			}
		}
		for _, p := range people {
			reason := ""
			mail := strings.ToLower(strings.TrimSpace(dir.mail(p)))
			state := dir.reason(p, now)
			switch {
			case excluded(p.DN):
				reason = "excluded_ou"
			case state != "":
				reason = state
			case mail == "":
				reason = "no_mail"
			case !mailRe.MatchString(mail):
				reason = "bad_mail"
			}
			ou := ouIDs[normDN(parentDN(p.DN))]
			if reason == "" && ou == "" {
				reason = "outside_tree"
			}
			if reason != "" {
				sum.Excluded++
				sum.Reasons[reason]++
				continue
			}
			key := []byte(normDN(p.DN))
			if k := dir.id(p); k != nil {
				key = k
			}
			per := Person{ID: hid(idKey, "person", key), OU: ou, Mail: mail, Attrs: map[string][]string{}}
			for k, vs := range p.Attrs {
				f, ok := dir.attrMap[k]
				if !ok {
					continue
				}
				for _, v := range vs {
					if cv := clean(string(v), 256); cv != "" && len(per.Attrs[f]) < 8 {
						per.Attrs[f] = append(per.Attrs[f], cv)
					}
				}
			}
			snap.People = append(snap.People, per)
		}
	}
	sum.OUs, sum.People = len(snap.OUs), len(snap.People)
	return snap, sum, nil
}

// ---- sending ----

// Path of the import endpoint on Zimbra.
const ImportPath = "/service/extension/jt-zbr-dir-import"

// SigningString is what the exporter signs (same layout as the gateway
// push protocol, PROTOCOL.md section 2).
func SigningString(path, kind string, seq, ts int64, body []byte) []byte {
	sum := sha256.Sum256(body)
	return []byte(fmt.Sprintf("jt-zbr-dir/1\nPOST\n%s\n%s\n%d\n%d\n%s", path, kind, seq, ts, hex.EncodeToString(sum[:])))
}

// KeyID of an exporter key: first 16 hex digits of SHA-256(SPKI DER).
func KeyID(k *ecdsa.PrivateKey) (string, []byte) {
	der, _ := x509.MarshalPKIXPublicKey(&k.PublicKey)
	h := sha256.Sum256(der)
	return hex.EncodeToString(h[:8]), der
}

func nextSeq(dir string) (int64, error) {
	p := filepath.Join(dir, SeqFile)
	last := int64(0)
	if b, err := os.ReadFile(p); err == nil {
		last, _ = strconv.ParseInt(strings.TrimSpace(string(b)), 10, 64)
	}
	n := max(last+1, time.Now().UnixMilli())
	return n, writePrivate(p, []byte(strconv.FormatInt(n, 10)))
}

// MaxSendBytes is the largest message sent to Zimbra (its import limit is 64 MB).
const MaxSendBytes = 60 << 20

// Send posts a signed message and returns the decoded JSON reply.
func Send(client *http.Client, cfg *Config, k *ecdsa.PrivateKey, kind string, payload any) (map[string]any, int, error) {
	// No HTML escaping (< > & would grow six-fold), and a hard cap on the size sent.
	var jb bytes.Buffer
	enc := json.NewEncoder(&jb)
	enc.SetEscapeHTML(false)
	if err := enc.Encode(payload); err != nil {
		return nil, 0, err
	}
	if jb.Len() > MaxSendBytes {
		return nil, 0, fmt.Errorf("export too large (%d MB)", jb.Len()>>20)
	}
	plain := jb.Bytes()
	var buf bytes.Buffer
	zw := gzip.NewWriter(&buf)
	_, _ = zw.Write(plain)
	_ = zw.Close()
	body := buf.Bytes()
	seq, err := nextSeq(cfg.DataDir)
	if err != nil {
		return nil, 0, err
	}
	ts := time.Now().Unix()
	digest := sha256.Sum256(SigningString(ImportPath, kind, seq, ts, body))
	sig, err := k.Sign(rand.Reader, digest[:], crypto.SHA256)
	if err != nil {
		return nil, 0, err
	}
	kid, _ := KeyID(k)
	u, err := url.Parse(strings.TrimSuffix(cfg.ZimbraURL, "/") + ImportPath)
	if err != nil {
		return nil, 0, err
	}
	req, _ := http.NewRequest("POST", u.String(), bytes.NewReader(body))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Content-Encoding", "gzip")
	req.Header.Set("X-JtDir-Proto", "1")
	req.Header.Set("X-JtDir-Kind", kind)
	req.Header.Set("X-JtDir-Seq", strconv.FormatInt(seq, 10))
	req.Header.Set("X-JtDir-Time", strconv.FormatInt(ts, 10))
	req.Header.Set("X-JtDir-Key", kid)
	req.Header.Set("X-JtDir-Sig", base64.StdEncoding.EncodeToString(sig))
	resp, err := client.Do(req)
	if err != nil {
		return nil, 0, err
	}
	defer resp.Body.Close()
	rb, _ := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	var m map[string]any
	_ = json.Unmarshal(rb, &m)
	if m == nil {
		m = map[string]any{}
	}
	return m, resp.StatusCode, nil
}

// EnrollPayload is the body of an enroll request.
func EnrollPayload(cfg *Config, k *ecdsa.PrivateKey, code string) map[string]any {
	_, der := KeyID(k)
	host, _ := os.Hostname()
	return map[string]any{"code": code, "name": cfg.Name, "host": clean(host, 64), "pubkey": base64.StdEncoding.EncodeToString(der)}
}
