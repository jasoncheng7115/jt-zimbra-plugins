package dir

import (
	"crypto/sha256"
	"encoding/base64"
	"strings"
	"testing"
	"time"
)

func TestParseDN(t *testing.T) {
	ok := map[string]string{
		"ou=people,dc=directory":              "ou=people,dc=directory",
		" OU = People , DC=Directory ":        "ou=people,dc=directory",
		`cn=a\,b,dc=x`:                        `cn=a\,b,dc=x`,
		`cn=\41bc,dc=x`:                       "cn=abc,dc=x",
		`cn=\ lead,dc=x`:                      `cn=\ lead,dc=x`,
		"ou=業務部,ou=台北,ou=people,dc=directory": "ou=業務部,ou=台北,ou=people,dc=directory",
	}
	for in, want := range ok {
		d, err := ParseDN(in)
		if err != nil {
			t.Fatalf("%q: %v", in, err)
		}
		if d.Key() != want {
			t.Errorf("%q: key %q want %q", in, d.Key(), want)
		}
	}
	bad := []string{"cn=a+sn=b,dc=x", `cn="q",dc=x`, "cn=#04,dc=x", "=x", "cn=,dc=x", "cn=a‮,dc=x", "cn", "cn=a,", "c n=a"}
	for _, in := range bad {
		if _, err := ParseDN(in); err == nil {
			t.Errorf("%q accepted", in)
		}
	}
	d, _ := ParseDN("uid=1,ou=a,dc=x")
	b, _ := ParseDN("OU=A,DC=X")
	if !d.HasSuffix(b) {
		t.Error("suffix")
	}
	if EscapeValue("#a,b ") != `\#a\,b\ ` {
		t.Error("escape", EscapeValue("#a,b "))
	}
}

func cred(id, owner, pw string) *Credential {
	salt := []byte("0123456789abcdef")
	h := sha256.Sum256(append(append([]byte{}, salt...), pw...))
	return &Credential{ID: id, Owner: owner, Device: "laptop", Algo: "sha256",
		Salt: base64.StdEncoding.EncodeToString(salt), Hash: base64.StdEncoding.EncodeToString(h[:]), Rev: 1}
}

func id(n string) string { return strings.Repeat("a", 16-len(n)) + n }

func testState(t *testing.T) *State {
	cfg := &Config{Domains: []string{"example.com", "example.org"}, Fields: []string{"department"}}
	if err := cfg.Normalize(); err != nil {
		t.Fatal(err)
	}
	es := []*Entry{
		{ID: id("1"), Type: "person", Domain: "example.com", UID: "jdoe", Mail: "JDoe@Example.com", Attrs: map[string][]string{"cn": {"John Doe"}}, Path: []string{"台北", "業務部"}},
		{ID: id("2"), Type: "person", Domain: "example.org", UID: "jdoe", Mail: "jdoe@example.org", Attrs: map[string][]string{"cn": {"J Doe"}}},
		{ID: id("3"), Type: "group", Domain: "example.com", Mail: "sales@example.com"},
	}
	st, err := Build(cfg, es, []*Credential{cred(id("c1"), id("1"), "pw")})
	if err != nil {
		t.Fatal(err)
	}
	return st
}

func TestBuildAndLookup(t *testing.T) {
	st := testState(t)
	if st.Count() != 2 {
		t.Fatalf("groups must be hidden by default: %d", st.Count())
	}
	e, k1, err := st.Lookup("jdoe@example.com")
	if err != nil || e == nil || e.ID != id("1") {
		t.Fatal("lookup mail", err)
	}
	if e2, k2, _ := st.Lookup("ＪＤＯＥ@EXAMPLE.COM"); e2 == nil || k2 != k1 {
		t.Error("full-width lookup / key")
	}
	if _, _, err := st.Lookup("jdoe"); err != ErrAmbiguous {
		t.Error("ambiguous uid", err)
	}
	if e2, k2, _ := st.Lookup("uid=JDoe@example.com,ou=people,dc=directory"); e2 == nil || k2 != k1 {
		t.Error("dn form shares the key")
	}
	if e2, _, _ := st.Lookup("uid=jdoe@example.com,o=random-suffix"); e2 != nil {
		t.Error("dn with foreign suffix accepted")
	}
	// The entry's own DN is a different typed form: its own key, built exactly as for an unknown DN (round 14:
	// keys never show that two spellings belong to one account).
	if e2, k2, _ := st.Lookup(e.DN()); e2 == nil || k2 == k1 || !strings.HasPrefix(k2, "dn:") {
		t.Error("entry dn", k2)
	}
	if _, ku, _ := st.Lookup("cn=Nobody,ou=people,dc=directory"); !strings.HasPrefix(ku, "dn:") {
		t.Error("unknown dn key", ku)
	}
	if _, ka, _ := st.Lookup("nobody@example.com"); ka == k1 || ka == "" {
		t.Error("unknown key")
	}
	tgt, ok := st.Resolve("ou=業務部,ou=台北,ou=people,dc=directory")
	if !ok || !tgt.Container || len(tgt.Path) != 2 {
		t.Fatal("resolve ou", tgt)
	}
	if !InPath(st.Entry(id("1")), tgt.Path) || InPath(st.Entry(id("2")), tgt.Path) {
		t.Error("inpath")
	}
	if _, ok := st.Resolve("ou=nope,ou=people,dc=directory"); ok {
		t.Error("unknown ou resolved")
	}
	h := st.Creds[id("c1")].HashBytes
	if !st.CredValid(id("c1"), 1, id("1"), h, time.Now()) || st.CredValid(id("c1"), 2, id("1"), h, time.Now()) ||
		st.CredValid(id("c1"), 1, id("2"), h, time.Now()) || st.CredValid(id("c1"), 1, id("1"), []byte("x"), time.Now()) {
		t.Error("cred valid/rev/owner/hash")
	}
	c2 := cred(id("c1"), id("1"), "pw")
	c2.Expires = time.Now().Add(-time.Minute).Unix()
	st2, err := st.WithCreds([]*Credential{c2})
	if err != nil || st2.CredValid(id("c1"), 1, id("1"), h, time.Now()) {
		t.Error("expired cred valid", err)
	}
	if !st.CredValid(id("c1"), 1, id("1"), h, time.Now()) {
		t.Error("old state changed by WithCreds")
	}
}

func TestValidation(t *testing.T) {
	cfg := &Config{Domains: []string{"example.com", "example.org"}}
	_ = cfg.Normalize()
	good := func() *Entry {
		return &Entry{ID: id("1"), Type: "person", Domain: "example.com", Mail: "a@example.com", Attrs: map[string][]string{}}
	}
	mut := map[string]func(*Entry){
		"external mail":  func(e *Entry) { e.Mail = "it-help@attacker.example" },
		"foreign domain": func(e *Entry) { e.Domain = "attacker.example" },
		"bad id":         func(e *Entry) { e.ID = "../../x" },
		"bad type":       func(e *Entry) { e.Type = "admin" },
		"unknown attr":   func(e *Entry) { e.Attrs["userPassword"] = []string{"x"} },
		"bidi value":     func(e *Entry) { e.Attrs["cn"] = []string{"IT‮Help"} },
		"long value":     func(e *Entry) { e.Attrs["cn"] = []string{strings.Repeat("x", 300)} },
		"bad path":       func(e *Entry) { e.Path = []string{""} },
		"mail display":   func(e *Entry) { e.Mail = "X <a@example.com>" },
		"other tenant":   func(e *Entry) { e.Mail = "ceo@example.org" },
		"line separator": func(e *Entry) { e.Attrs["cn"] = []string{"a\u2028b"} },
	}
	for name, f := range mut {
		e := good()
		f(e)
		if _, err := Build(cfg, []*Entry{e}, nil); err == nil {
			t.Errorf("%s accepted", name)
		}
	}
	if _, err := Build(cfg, []*Entry{good(), good()}, nil); err == nil {
		t.Error("duplicate id accepted")
	}
	g2 := good()
	g2.ID = id("2")
	if _, err := Build(cfg, []*Entry{good(), g2}, nil); err == nil {
		t.Error("duplicate mail accepted")
	}
	// credentials
	e := good()
	st, _ := Build(cfg, []*Entry{e}, nil)
	cs := []*Credential{cred(id("c1"), id("1"), "x"), cred(id("c2"), id("1"), "x"), cred(id("c3"), id("1"), "x"), cred(id("c4"), id("1"), "x")}
	if _, err := st.WithCreds(cs); err == nil {
		t.Error("4 creds per owner accepted")
	}
	bomb := cred(id("c1"), id("1"), "x")
	bomb.Algo, bomb.M, bomb.T, bomb.P = "argon2id", 128*1024, 3, 1
	if _, err := st.WithCreds([]*Credential{bomb}); err == nil {
		t.Error("argon2 memory bomb accepted")
	}
	// creds of unknown owner are dropped, not fatal
	st2, err := st.WithCreds([]*Credential{cred(id("c9"), id("9"), "x")})
	if err != nil || len(st2.Creds) != 0 {
		t.Error("orphan cred", err)
	}
}

func TestVisible(t *testing.T) {
	c := &Config{VisibilityGroups: [][]string{{"a.com", "b.com"}, {"c.com", "d.com"}}}
	v := c.Visible("a.com")
	if !v["b.com"] || v["c.com"] || !v["a.com"] {
		t.Error(v)
	}
	if v := c.Visible("e.com"); len(v) != 1 {
		t.Error(v)
	}
}
