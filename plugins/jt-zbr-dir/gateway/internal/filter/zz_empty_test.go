package filter

import (
	"strings"
	"testing"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ber"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldaptest"
)

// 0.1.1: valid LDAP that Thunderbird can send is refused for the right reason, not as malformed_filter:
//
//	(cn=**)  an empty search term in the template "%v1*%v2-*": a substrings filter with no parts -> presence -> list_all
//	(&)      absolute true (RFC 4526) -> list_all;  (|) absolute false -> matches nothing (restrictive)
func TestEmptyFiltersNotMalformed(t *testing.T) {
	m := MinLen{Alnum: 2, CJK: 1}
	emptySub := ber.Cons(0xa4, ber.Octets("cn"), ber.Cons(0x30))
	cases := []struct {
		name string
		raw  []byte
		want string
	}{
		{"(cn=**)", emptySub, ReasonListAll},
		{"(|(cn=**)(mail=**)(sn=**))", ldaptest.Or(emptySub, ber.Cons(0xa4, ber.Octets("mail"), ber.Cons(0x30)), ber.Cons(0xa4, ber.Octets("sn"), ber.Cons(0x30))), ReasonListAll},
		{"(&)", ber.Cons(0xa0), ReasonListAll},
		{"(|)", ber.Cons(0xa1), ""},
		{"(&(objectclass=*)(|))", ldaptest.And(ldaptest.Pres("objectclass"), ber.Cons(0xa1)), ""},
	}
	for _, c := range cases {
		n, err := tbParse(t, c.raw)
		if err != nil {
			t.Fatalf("%s: %v", c.name, err)
		}
		if got := Check(n, m); got != c.want {
			t.Errorf("%s: Check %q, want %q", c.name, got, c.want)
		}
	}
	n, _ := tbParse(t, ber.Cons(0xa1))
	if Match(n, tbEntry{"cn": {"Anna Lee"}}) {
		t.Error("(|) matched an entry")
	}
}

// Shape names operators and attributes, never values; it stays short for deep or wide hostile filters.
func TestShape(t *testing.T) {
	p, err := ber.Parse(ldaptest.Or(ldaptest.Sub("cn", "secret", []string{"x"}, ""), ldaptest.Eq("mail", "hidden@example.com"),
		ldaptest.Approx("sn", "value"), ldaptest.Pres("objectClass"), ber.Cons(0xa9, ber.Octets("whatever"))), ber.Limits{MaxDepth: 16, MaxElements: 256})
	if err != nil {
		t.Fatal(err)
	}
	s := Shape(p)
	if s != "(|(cn=substr:ia)(mail=?)(sn~=?)(objectClass=*)(extensible))" {
		t.Errorf("shape %q", s)
	}
	for _, v := range []string{"secret", "hidden", "value", "whatever"} {
		if strings.Contains(s, v) {
			t.Errorf("value %q in the shape", v)
		}
	}
	// a 40-level chain and a 2,000-term OR: bounded output, no deep walk
	deep := ldaptest.Eq("cn", "x")
	for i := 0; i < 40; i++ {
		deep = ldaptest.Not(deep)
	}
	wide := make([][]byte, 2000)
	for i := range wide {
		wide[i] = ldaptest.Eq("averyveryveryveryveryveryverylongattributename<>", "v")
	}
	for _, raw := range [][]byte{deep, ldaptest.Or(wide...)} {
		p, err := ber.Parse(raw, ber.Limits{MaxDepth: 64, MaxElements: 10000})
		if err != nil {
			t.Fatal(err)
		}
		if s := Shape(p); len(s) > 130 || strings.ContainsAny(s, "<>") {
			t.Errorf("shape too long or unsafe (%d) %q", len(s), s)
		}
	}
	if Shape(nil) != "(...)" {
		t.Error("nil packet")
	}
}
