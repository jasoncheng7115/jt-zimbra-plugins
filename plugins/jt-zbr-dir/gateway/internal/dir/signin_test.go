package dir

import (
	"strings"
	"testing"
	"time"
)

// Sign-in only accounts (accounts hidden in the GAL, PROTOCOL 3.2.1): they
// sign in and own credentials, and are never a search target, an entry, an
// OU member or a count.

func signinState(t *testing.T) *State {
	t.Helper()
	cfg := &Config{Domains: []string{"example.com", "example.org"}, Fields: []string{"department"}}
	if err := cfg.Normalize(); err != nil {
		t.Fatal(err)
	}
	es := []*Entry{
		{ID: id("1"), Type: "person", Domain: "example.com", UID: "jdoe", Mail: "jdoe@example.com", Attrs: map[string][]string{"cn": {"John Doe"}}, Path: []string{"台北", "業務部"}},
		{ID: id("2"), Type: "person", Domain: "example.org", UID: "amy", Mail: "amy@example.org", Attrs: map[string][]string{"cn": {"Amy"}}},
	}
	ss := []*SigninEntry{
		{ID: id("f1"), Domain: "example.com", Mail: "Hidden@Example.com"},
		{ID: id("f2"), Domain: "example.org", Mail: "jdoe@example.org"}, // same local part as a published person elsewhere
	}
	st, err := BuildWith(cfg, es, ss, []*Credential{cred(id("c1"), id("1"), "pw"), cred(id("c2"), id("f1"), "pw2")})
	if err != nil {
		t.Fatal(err)
	}
	return st
}

func TestSigninNotPublished(t *testing.T) {
	st := signinState(t)
	if st.Count() != 2 || st.SigninCount() != 2 || st.OUCount() != 2 {
		t.Fatalf("counts: entries %d signin %d ous %d", st.Count(), st.SigninCount(), st.OUCount())
	}
	for _, e := range st.Entries {
		if e.SigninOnly() || strings.Contains(e.Mail, "hidden") {
			t.Fatal("sign-in only account in Entries:", e.Mail)
		}
	}
	if st.Entry(id("f1")) != nil {
		t.Fatal("Entry() returns a sign-in only account")
	}
	if o := st.Owner(id("f1")); o == nil || !o.SigninOnly() || o.Mail != "hidden@example.com" {
		t.Fatal("Owner() must find the sign-in only account", o)
	}
	// Its DN, and every spelling of it, is unknown to Resolve (the same answer as a DN that never existed).
	for _, dn := range []string{
		"uid=" + id("f1") + ",ou=people,dc=directory",
		"UID=" + strings.ToUpper(id("f1")) + ", OU=People, DC=Directory",
		"uid=" + id("f1") + ",ou=業務部,ou=台北,ou=people,dc=directory",
		"mail=hidden@example.com,ou=people,dc=directory",
	} {
		if tgt, ok := st.Resolve(dn); ok || tgt.Entry != nil {
			t.Errorf("Resolve(%q) found a sign-in only account", dn)
		}
	}
	if _, ok := st.Resolve("uid=" + id("ee") + ",ou=people,dc=directory"); ok {
		t.Error("unknown DN resolved")
	}
	// The OU tree has only the published person's domain.
	tgt, ok := st.Resolve("ou=台北,ou=people,dc=directory")
	if !ok || len(tgt.Domains) != 1 || !tgt.Domains["example.com"] {
		t.Fatal("OU domains", tgt.Domains)
	}
	if got := st.AllSignin(); len(got) != 2 || got[0].ID != id("f1") || got[0].Mail != "hidden@example.com" {
		t.Fatal("AllSignin", got)
	}
}

func TestSigninLookup(t *testing.T) {
	st := signinState(t)
	// By address (folded) and by its own DN.
	for _, n := range []string{"hidden@example.com", "ＨＩＤＤＥＮ@EXAMPLE.COM", " Hidden@Example.com ",
		"mail=hidden@example.com,ou=people,dc=directory", "uid=" + id("f1") + ",ou=people,dc=directory"} {
		e, _, err := st.Lookup(n)
		if err != nil || e == nil || e.ID != id("f1") {
			t.Errorf("Lookup(%q) = %v, %v", n, e, err)
		}
	}
	// No bare-name login for sign-in only accounts: "jdoe" stays unambiguous for the published jdoe, so a
	// published user cannot learn that a hidden jdoe exists in another domain.
	if e, _, err := st.Lookup("jdoe"); err != nil || e == nil || e.ID != id("1") {
		t.Fatalf("bare name of the published person: %v %v", e, err)
	}
	if e, _, _ := st.Lookup("hidden"); e != nil {
		t.Fatal("bare name of a sign-in only account resolved")
	}
	if e, _, _ := st.Lookup("uid=hidden,ou=people,dc=directory"); e != nil {
		t.Fatal("uid=<name> of a sign-in only account resolved")
	}
	// The throttling key is the same whether the name is a sign-in only account or unknown.
	_, k1, _ := st.Lookup("uid=" + id("f1") + ",ou=people,dc=directory")
	_, k2, _ := st.Lookup(id("f1"))
	if k1 != k2 {
		t.Fatal("keys differ", k1, k2)
	}
	_, kh, _ := st.Lookup("hidden@example.com")
	_, ku, _ := st.Lookup("nobody@example.com")
	if !strings.HasPrefix(kh, "n:") || !strings.HasPrefix(ku, "n:") {
		t.Fatal("key forms", kh, ku)
	}
}

func TestSigninCredentials(t *testing.T) {
	st := signinState(t)
	cs := st.CredsOf(id("f1"))
	if len(cs) != 1 || st.Creds[id("c2")] == nil {
		t.Fatal("credential of a sign-in only account dropped")
	}
	c := cs[0]
	if !st.CredValid(c.ID, c.Rev, id("f1"), c.HashBytes, time.Now()) {
		t.Fatal("CredValid")
	}
	// The account stops qualifying (no longer in the snapshot): its credential is dropped and invalid.
	cfg := st.Config
	st2, err := BuildWith(cfg, []*Entry{{ID: id("1"), Type: "person", Domain: "example.com", Mail: "jdoe@example.com"}}, nil,
		[]*Credential{cred(id("c1"), id("1"), "pw"), cred(id("c2"), id("f1"), "pw2")})
	if err != nil {
		t.Fatal(err)
	}
	if st2.Creds[id("c2")] != nil || st2.CredValid(c.ID, c.Rev, id("f1"), c.HashBytes, time.Now()) {
		t.Fatal("credential of a removed sign-in only account still valid")
	}
	// WithCreds keeps the sign-in only accounts.
	st3, err := st.WithCreds([]*Credential{cred(id("c3"), id("f2"), "pw3")})
	if err != nil || st3.SigninCount() != 2 || len(st3.CredsOf(id("f2"))) != 1 {
		t.Fatal("WithCreds", err)
	}
}

func TestSigninValidation(t *testing.T) {
	cfg := &Config{Domains: []string{"example.com", "example.org"}}
	if err := cfg.Normalize(); err != nil {
		t.Fatal(err)
	}
	pub := []*Entry{{ID: id("1"), Type: "person", Domain: "example.com", UID: "jdoe", Mail: "jdoe@example.com"}}
	bad := map[string][]*SigninEntry{
		"null":            {nil},
		"bad id":          {{ID: "XYZ", Domain: "example.com", Mail: "h@example.com"}},
		"id of an entry":  {{ID: id("1"), Domain: "example.com", Mail: "h@example.com"}},
		"duplicate id":    {{ID: id("f"), Domain: "example.com", Mail: "h@example.com"}, {ID: id("f"), Domain: "example.com", Mail: "i@example.com"}},
		"foreign domain":  {{ID: id("f"), Domain: "evil.example", Mail: "h@evil.example"}},
		"mail elsewhere":  {{ID: id("f"), Domain: "example.com", Mail: "h@example.org"}},
		"mail of entry":   {{ID: id("f"), Domain: "example.com", Mail: "JDOE@example.com"}},
		"folded twin":     {{ID: id("f"), Domain: "example.com", Mail: "ｊdoe@example.com"}},
		"duplicate mail":  {{ID: id("f"), Domain: "example.com", Mail: "h@example.com"}, {ID: id("e"), Domain: "example.com", Mail: "H@example.com"}},
		"display form":    {{ID: id("f"), Domain: "example.com", Mail: "Hidden <h@example.com>"}},
		"control char":    {{ID: id("f"), Domain: "example.com", Mail: "h‮@example.com"}},
		"empty mail":      {{ID: id("f"), Domain: "example.com"}},
		"too many in all": make([]*SigninEntry, MaxEntries),
	}
	for name, ss := range bad {
		if _, err := BuildWith(cfg, pub, ss, nil); err == nil {
			t.Errorf("%s: accepted", name)
		}
	}
	// A published entry with the address of a sign-in only account is refused too (whatever the order).
	if _, err := BuildWith(cfg, []*Entry{{ID: id("2"), Type: "person", Domain: "example.com", Mail: "h@example.com"}},
		[]*SigninEntry{{ID: id("f"), Domain: "example.com", Mail: "h@example.com"}}, nil); err == nil {
		t.Error("entry with a sign-in only address accepted")
	}
	// A credential of a sign-in only account is a person's credential (not a group's).
	if _, err := BuildWith(cfg, pub, []*SigninEntry{{ID: id("f"), Domain: "example.com", Mail: "h@example.com"}},
		[]*Credential{cred(id("c"), id("f"), "pw")}); err != nil {
		t.Error("credential of a sign-in only account refused:", err)
	}
}
