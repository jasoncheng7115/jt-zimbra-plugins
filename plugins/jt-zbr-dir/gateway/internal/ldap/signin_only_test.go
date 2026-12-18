package ldap

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"fmt"
	"io"
	"math/big"
	"net"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/auth"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ber"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/dir"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/event"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldaptest"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/stats"
)

// Sign-in only accounts (accounts hidden in the GAL, PROTOCOL 3.2.1) over the
// wire: they bind like everyone else and search others, and no search of
// anyone (themselves included) returns them, in any scope, with any filter.

const soPW = "Correct-Horse-1"

func soID(n int) string { return fmt.Sprintf("%032x", n) }

func soCred(n int, owner string) *dir.Credential {
	salt := make([]byte, 16)
	salt[0] = byte(n)
	h := sha256.Sum256(append(append([]byte{}, salt...), soPW...))
	return &dir.Credential{ID: soID(0x900 + n), Owner: owner, Device: "d", Algo: "sha256",
		Salt: base64.StdEncoding.EncodeToString(salt), Hash: base64.StdEncoding.EncodeToString(h[:]), Rev: 1}
}

// soData: alice (published, OU 台北 > 業務部), bob (published, at the base), hidden
// (sign-in only, example.com, a display-like local part that matches alice's
// searches too) and carol (sign-in only, example.org).
func soData(t *testing.T, withSignin bool) *dir.State {
	cfg := dir.DefaultConfig()
	cfg.Domains = []string{"example.com", "example.org"}
	cfg.Fields = []string{"department", "title"}
	cfg.MaxSearchPerSec = 100 // many searches per test (soSearch also waits out a "too many searches")
	if err := cfg.Normalize(); err != nil {
		t.Fatal(err)
	}
	es := []*dir.Entry{
		{ID: soID(1), Type: "person", Domain: "example.com", UID: "alice", Mail: "alice@example.com",
			Attrs: map[string][]string{"cn": {"Alice Wang"}, "sn": {"Wang"}, "displayName": {"Alice Wang"}, "department": {"業務部"}},
			Path:  []string{"台北", "業務部"}},
		{ID: soID(2), Type: "person", Domain: "example.com", UID: "bob", Mail: "bob@example.com",
			Attrs: map[string][]string{"cn": {"Bob Lin"}, "sn": {"Lin"}, "displayName": {"Bob Lin"}}},
	}
	var ss []*dir.SigninEntry
	if withSignin {
		ss = []*dir.SigninEntry{
			{ID: soID(3), Domain: "example.com", Mail: "alice.hidden@example.com"},
			{ID: soID(4), Domain: "example.org", Mail: "carol@example.org"},
		}
	}
	st, err := dir.BuildWith(cfg, es, ss, []*dir.Credential{soCred(1, soID(1)), soCred(2, soID(2)), soCred(3, soID(3)), soCred(4, soID(4))})
	if err != nil {
		t.Fatal(err)
	}
	return st
}

func soServer(t *testing.T) (*Server, string, *atomic.Pointer[dir.State]) {
	k, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	tpl := &x509.Certificate{SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: "t"}, NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(time.Hour)}
	der, _ := x509.CreateCertificate(rand.Reader, tpl, tpl, &k.PublicKey, k)
	cert := tls.Certificate{Certificate: [][]byte{der}, PrivateKey: k}
	cur := &atomic.Pointer[dir.State]{}
	cur.Store(soData(t, true))
	s := &Server{
		State: func() *dir.State { return cur.Load() }, Limiter: auth.NewLimiter(), Pool: auth.NewPool(2),
		Log: event.New(io.Discard, nil), Stats: stats.New(), Quota: memQuota{},
		TLS: TLSConfig(func(*tls.ClientHelloInfo) (*tls.Certificate, error) { return &cert, nil }), FailDelay: 10 * time.Millisecond,
	}
	s.Init()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	go s.Serve(ln)
	t.Cleanup(func() { ln.Close(); s.Shutdown() })
	return s, ln.Addr().String(), cur
}

func soBound(t *testing.T, addr, name string) *ldaptest.Client {
	t.Helper()
	c, err := ldaptest.Dial(addr)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(c.Close)
	if code, err := c.Bind(name, soPW); err != nil || code != Success {
		t.Fatalf("bind %s: %d %v", name, code, err)
	}
	return c
}

// soDone is one search's full answer: the entries' DNs and the final result (code, matched DN, message).
type soDone struct {
	dns     []string
	code    int64
	matched string
	diag    string
}

// soSearch runs one search; a refusal for the per-second search rate is waited out and retried, so every
// answer a test sees is the real one (never an empty "too many searches" that would hide a leak).
func soSearch(t *testing.T, c *ldaptest.Client, op []byte) soDone {
	t.Helper()
	for i := 0; ; i++ {
		r := soSearchOnce(t, c, op)
		if r.code != AdminLimitExceeded || r.diag != "too many searches" || i >= 5 {
			if r.code == AdminLimitExceeded {
				t.Fatalf("search refused: %+v", r)
			}
			return r
		}
		time.Sleep(time.Second)
	}
}

func soSearchOnce(t *testing.T, c *ldaptest.Client, op []byte) soDone {
	t.Helper()
	m, _ := c.Msg(op)
	if err := c.Send(m); err != nil {
		t.Fatal(err)
	}
	var out soDone
	for {
		p, err := c.Read()
		if err != nil {
			t.Fatal(err)
		}
		o := p.Children[1]
		switch o.Tag {
		case 4:
			out.dns = append(out.dns, string(o.Children[0].Value))
		case 5:
			v, _ := ber.Int(o.Children[0])
			out.code, out.matched, out.diag = v, string(o.Children[1].Value), string(o.Children[2].Value)
			return out
		default:
			t.Fatalf("unexpected op %d", o.Tag)
		}
	}
}

const soBase = "ou=people,dc=directory"

// soFilters: every way to name a sign-in only account (address, its parts,
// the DN id, uid, names, wildcards, OR / AND forms, attribute options).
func soFilters(local, mail string) map[string][]byte {
	return map[string][]byte{
		"mail eq":          ldaptest.Eq("mail", mail),
		"mail eq upper":    ldaptest.Eq("MAIL", strings.ToUpper(mail)),
		"mail initial":     ldaptest.Sub("mail", local[:3], nil, ""),
		"mail any":         ldaptest.Sub("mail", "", []string{local}, ""),
		"mail final":       ldaptest.Sub("mail", "", nil, mail[len(mail)-8:]),
		"mail option":      ldaptest.Eq("mail;lang-en", mail),
		"email alias":      ldaptest.Eq("email", mail),
		"uid eq":           ldaptest.Eq("uid", local),
		"uid id":           ldaptest.Eq("uid", soID(3)),
		"cn initial":       ldaptest.Sub("cn", local[:3], nil, ""),
		"displayName":      ldaptest.Sub("displayName", local[:3], nil, ""),
		"sn":               ldaptest.Sub("sn", local[:3], nil, ""),
		"anr-like or":      ldaptest.Or(ldaptest.Sub("cn", local[:3], nil, ""), ldaptest.Sub("mail", local[:3], nil, ""), ldaptest.Sub("sn", local[:3], nil, ""), ldaptest.Sub("givenName", local[:3], nil, "")),
		"and objectClass":  ldaptest.And(ldaptest.Eq("objectClass", "person"), ldaptest.Eq("mail", mail)),
		"and inetOrg":      ldaptest.And(ldaptest.Eq("objectClass", "inetOrgPerson"), ldaptest.Sub("mail", local[:3], nil, "")),
		"and present oc":   ldaptest.And(ldaptest.Pres("objectClass"), ldaptest.Sub("mail", "", []string{local[:3]}, "")),
		"domain wildcard":  ldaptest.Sub("mail", "", nil, "@"+mail[strings.IndexByte(mail, '@')+1:]),
		"cjk any":          ldaptest.Sub("department", "", []string{"業"}, ""),
		"objectClass list": ldaptest.Pres("objectClass"), // refused as list-all: still nothing
		"mail present":     ldaptest.Pres("mail"),
	}
}

func TestSigninOnlyBindAndSearchOthers(t *testing.T) {
	_, addr, _ := soServer(t)
	// By address, any case, and by its own DN.
	for _, n := range []string{"alice.hidden@example.com", "ALICE.HIDDEN@Example.COM", "uid=" + soID(3) + "," + soBase,
		"mail=alice.hidden@example.com," + soBase} {
		soBound(t, addr, n)
	}
	// No bare-name login, and a wrong password fails like any other.
	c, _ := ldaptest.Dial(addr)
	defer c.Close()
	for _, n := range []string{"alice.hidden", "uid=alice.hidden," + soBase} {
		if code, _ := c.Bind(n, soPW); code != InvalidCredentials {
			t.Errorf("bind %q: %d", n, code)
		}
	}
	if code, _ := c.Bind("alice.hidden@example.com", "wrong"); code != InvalidCredentials {
		t.Error("wrong password:", code)
	}
	// It finds published people of its own domain (and only of its own domain: carol of example.org sees nobody here).
	h := soBound(t, addr, "alice.hidden@example.com")
	if r := soSearch(t, h, ldaptest.SearchOp(soBase, 2, 0, ldaptest.Eq("mail", "alice@example.com"), "cn")); r.code != Success || len(r.dns) != 1 {
		t.Fatalf("hidden user searching alice: %+v", r)
	}
	if r := soSearch(t, h, ldaptest.SearchOp(soBase, 2, 0, ldaptest.Sub("cn", "bo", nil, ""), "cn")); r.code != Success || len(r.dns) != 1 {
		t.Fatalf("hidden user searching bob: %+v", r)
	}
	carol := soBound(t, addr, "carol@example.org")
	if r := soSearch(t, carol, ldaptest.SearchOp(soBase, 2, 0, ldaptest.Sub("cn", "al", nil, ""), "cn")); len(r.dns) != 0 {
		t.Fatalf("domain isolation for a sign-in only account: %+v", r)
	}
	// Its searches are checked like anyone's (list-all refused, too-short answered empty).
	if r := soSearch(t, h, ldaptest.SearchOp(soBase, 2, 0, ldaptest.Pres("objectClass"))); r.code != UnwillingToPerform {
		t.Fatalf("list-all from a sign-in only account: %+v", r)
	}
}

func TestSigninOnlyNeverReturned(t *testing.T) {
	_, addr, _ := soServer(t)
	type who struct{ name, local, mail string }
	searchers := []string{"alice@example.com", "alice.hidden@example.com", "carol@example.org"}
	targets := []who{{"hidden", "alice.hidden", "alice.hidden@example.com"}, {"carol", "carol", "carol@example.org"}}
	ownDN := map[string]string{"hidden": "uid=" + soID(3) + "," + soBase, "carol": "uid=" + soID(4) + "," + soBase}
	bases := []string{soBase, "ou=台北," + soBase, "ou=業務部,ou=台北," + soBase, "OU=People,DC=Directory"}
	for _, sname := range searchers {
		c := soBound(t, addr, sname)
		for _, tg := range targets {
			for fname, f := range soFilters(tg.local, tg.mail) {
				for _, base := range bases {
					for _, scope := range []int64{0, 1, 2} {
						r := soSearch(t, c, ldaptest.SearchOp(base, scope, 0, f, "*", "+", "mail", "uid"))
						switch r.code {
						case Success, UnwillingToPerform, NoSuchObject, SizeLimitExceeded:
						default:
							t.Fatalf("%s %q (base %q scope %d): unexpected answer %+v", sname, fname, base, scope, r)
						}
						for _, dn := range r.dns {
							if strings.Contains(strings.ToLower(dn), soID(3)) || strings.Contains(strings.ToLower(dn), soID(4)) {
								t.Fatalf("%s found %s with %q (base %q scope %d): %v", sname, tg.name, fname, base, scope, r.dns)
							}
						}
					}
				}
				// The account's DN as the search base, every scope: the answer of a DN that does not exist.
				if fname != "mail eq" && fname != "objectClass list" && fname != "anr-like or" {
					continue
				}
				for _, scope := range []int64{0, 1, 2} {
					r := soSearch(t, c, ldaptest.SearchOp(ownDN[tg.name], scope, 0, f))
					u := soSearch(t, c, ldaptest.SearchOp("uid="+soID(0x7777)+","+soBase, scope, 0, f))
					if len(r.dns) != 0 || r.code != NoSuchObject || r.code != u.code || r.matched != u.matched || r.diag != u.diag {
						t.Fatalf("%s reading %s's DN (scope %d, %s): %+v, unknown DN: %+v", sname, tg.name, scope, fname, r, u)
					}
				}
			}
		}
	}
}

func TestSigninOnlyBaseReadEqualsUnknown(t *testing.T) {
	_, addr, _ := soServer(t)
	for _, sname := range []string{"alice@example.com", "alice.hidden@example.com"} {
		c := soBound(t, addr, sname)
		for _, dn := range []string{"uid=" + soID(3) + "," + soBase, "UID=" + soID(3) + ",OU=people,DC=directory",
			"uid=" + soID(3) + ",ou=台北," + soBase, "mail=alice.hidden@example.com," + soBase} {
			r := soSearch(t, c, ldaptest.SearchOp(dn, 0, 0, ldaptest.Pres("objectClass")))
			u := soSearch(t, c, ldaptest.SearchOp(strings.Replace(dn, soID(3), soID(0x7777), 1), 0, 0, ldaptest.Pres("objectClass")))
			if strings.HasPrefix(dn, "mail=") {
				u = soSearch(t, c, ldaptest.SearchOp("mail=nobody@example.com,"+soBase, 0, 0, ldaptest.Pres("objectClass")))
			}
			if r.code != NoSuchObject || fmt.Sprint(r) != fmt.Sprint(u) {
				t.Errorf("%s base read of %q: %+v, unknown: %+v", sname, dn, r, u)
			}
		}
		// The published person's DN is found (the base read works at all).
		r := soSearch(t, c, ldaptest.SearchOp("uid="+soID(2)+","+soBase, 0, 0, ldaptest.Pres("objectClass")))
		if r.code != Success || len(r.dns) != 1 {
			t.Errorf("%s base read of bob: %+v", sname, r)
		}
	}
}

func TestSigninOnlyRootDSEAndCounts(t *testing.T) {
	s, addr, cur := soServer(t)
	// The Root DSE is the same with or without sign-in only accounts (nothing about them, or any user, in it).
	read := func() soDone {
		c, _ := ldaptest.Dial(addr)
		defer c.Close()
		m, _ := c.Msg(ldaptest.SearchOp("", 0, 0, ldaptest.Pres("objectClass"), "*", "+"))
		c.Send(m)
		var out soDone
		for {
			p, err := c.Read()
			if err != nil {
				t.Fatal(err)
			}
			o := p.Children[1]
			if o.Tag == 5 {
				v, _ := ber.Int(o.Children[0])
				out.code = v
				return out
			}
			out.dns = append(out.dns, fmt.Sprintf("%x", o.Value)+fmt.Sprint(len(o.Children)))
			for _, ch := range o.Children {
				out.diag += fmt.Sprintf("%x|", ch.Value)
				for _, a := range ch.Children {
					out.diag += string(a.Children[0].Value) + ";"
				}
			}
		}
	}
	with := read()
	cur.Store(soData(t, false))
	without := read()
	if fmt.Sprint(with) != fmt.Sprint(without) {
		t.Fatalf("Root DSE differs: %+v vs %+v", with, without)
	}
	cur.Store(soData(t, true))
	st := s.State()
	if st.Count() != 2 || st.OUCount() != 2 || st.SigninCount() != 2 {
		t.Fatalf("counts %d %d %d", st.Count(), st.OUCount(), st.SigninCount())
	}
	// Extended operations (no "Who am I?"): refused for everyone alike.
	c := soBound(t, addr, "alice.hidden@example.com")
	m, _ := c.Msg(ber.Cons(0x77, ber.Prim(0x80, []byte("1.3.6.1.4.1.4203.1.11.3"))))
	c.Send(m)
	p, err := c.Read()
	if err != nil {
		t.Fatal(err)
	}
	if _, code, _ := ldaptest.Result(p); code != UnwillingToPerform {
		t.Fatal("whoami:", code)
	}
}

func TestSigninOnlyRevokedWhenGone(t *testing.T) {
	s, addr, cur := soServer(t)
	c := soBound(t, addr, "alice.hidden@example.com")
	// The administrator turns sign-in for hidden accounts off: the next snapshot has no sign-in only accounts.
	cur.Store(soData(t, false))
	s.Revalidate()
	m, _ := c.Msg(ldaptest.SearchOp(soBase, 2, 0, ldaptest.Eq("mail", "alice@example.com")))
	_ = c.Send(m)
	if _, err := c.Read(); err == nil {
		t.Fatal("connection of a removed sign-in only account still answered")
	}
	c2, _ := ldaptest.Dial(addr)
	defer c2.Close()
	if code, _ := c2.Bind("alice.hidden@example.com", soPW); code != InvalidCredentials {
		t.Fatal("bind after removal:", code)
	}
	// Turned on again: the same credential works again (it was never deleted on the Zimbra side).
	cur.Store(soData(t, true))
	s.Revalidate()
	soBound(t, addr, "alice.hidden@example.com")
}
