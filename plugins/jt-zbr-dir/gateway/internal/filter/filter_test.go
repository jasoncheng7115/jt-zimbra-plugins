package filter

import (
	"testing"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ber"
)

func eq(a, v string) []byte  { return ber.Cons(0xa3, ber.Octets(a), ber.Octets(v)) }
func pres(a string) []byte   { return ber.Prim(0x87, []byte(a)) }
func and(f ...[]byte) []byte { return ber.Cons(0xa0, f...) }
func or(f ...[]byte) []byte  { return ber.Cons(0xa1, f...) }
func sub(a, init string) []byte {
	return ber.Cons(0xa4, ber.Octets(a), ber.Seq(ber.Prim(0x80, []byte(init))))
}

var published = map[string]bool{"cn": true, "sn": true, "givenName": true, "displayName": true, "mail": true, "department": true}

func allowed(f string) bool { return published[f] }

func parse(t *testing.T, b []byte) (*Node, error) {
	t.Helper()
	p, err := ber.Parse(b, ber.DefaultLimits)
	if err != nil {
		t.Fatal(err)
	}
	return Parse(p, DefaultLimits, allowed)
}

var ml = MinLen{Alnum: 2, CJK: 1}

func TestCheck(t *testing.T) {
	cases := []struct {
		name string
		f    []byte
		want string
	}{
		{"objectClass=*", pres("objectClass"), ReasonListAll},
		{"mail=*", pres("mail"), ReasonListAll},
		{"cn=* as substring", ber.Cons(0xa4, ber.Octets("cn"), ber.Seq(ber.Prim(0x81, nil))), ReasonListAll},
		{"objectClass=person", eq("objectClass", "person"), ReasonListAll},
		{"cn=a*", sub("cn", "a"), ReasonTooShort},
		{"cn=ab*", sub("cn", "ab"), ""},
		{"cn=王*", sub("cn", "王"), ""},
		{"fullwidth ab", sub("cn", "ａｂ"), ""},
		{"and oc + cn", and(pres("objectClass"), sub("cn", "jo")), ""},
		{"and oc + mail=*", and(pres("objectClass"), pres("mail")), ReasonListAll},
		{"thunderbird or", or(sub("cn", "jo"), sub("mail", "jo"), sub("sn", "jo"), sub("givenName", "jo")), ""},
		{"or with one short", or(sub("cn", "jo"), sub("mail", "j")), ReasonTooShort},
		{"or with present", or(sub("cn", "jo"), pres("mail")), ReasonListAll},
		{"outlook and", and(pres("mail"), or(sub("cn", "jo"), sub("mail", "jo"))), ""},
		{"unknown attr", eq("homePostalAddress", "x"), ""},
		{"unpublished mobile", sub("mobile", "09"), ""},
	}
	for _, c := range cases {
		n, err := parse(t, c.f)
		if err != nil {
			t.Fatalf("%s: %v", c.name, err)
		}
		if got := Check(n, ml); got != c.want {
			t.Errorf("%s: got %q want %q", c.name, got, c.want)
		}
	}
}

func TestRejected(t *testing.T) {
	cases := map[string][]byte{
		"not":        ber.Cons(0xa2, eq("cn", "ab")),
		"approx":     ber.Cons(0xa8, ber.Octets("cn"), ber.Octets("ab")),
		"ge":         ber.Cons(0xa5, ber.Octets("cn"), ber.Octets("ab")),
		"extensible": ber.Cons(0xa9, ber.Prim(0x82, []byte("cn")), ber.Prim(0x83, []byte("x"))),
		"bidi":       eq("cn", "ab‮"),
		"zwsp":       eq("cn", "a​b"),
		"control":    eq("cn", "a\x00b"),
		"long":       eq("cn", string(make([]byte, 300))),
		"bad attr":   eq("c n", "ab"),
	}
	for name, b := range cases {
		if _, err := parse(t, b); err == nil {
			t.Errorf("%s accepted", name)
		}
	}
	// depth 5
	f := eq("cn", "ab")
	for i := 0; i < 4; i++ {
		f = and(f)
	}
	if _, err := parse(t, f); Reason(err) != ReasonTooComplex {
		t.Errorf("depth: %v", err)
	}
	// 17 terms
	var kids [][]byte
	for i := 0; i < 16; i++ {
		kids = append(kids, eq("cn", "ab"))
	}
	if _, err := parse(t, or(kids...)); Reason(err) != ReasonTooComplex {
		t.Errorf("terms: %v", err)
	}
}

type ent map[string][]string

func (e ent) Folded(f string) []string {
	var out []string
	for _, v := range e[f] {
		out = append(out, Fold(v))
	}
	return out
}
func (e ent) HasObjectClass(v string) bool { return v == "person" || v == "top" }

func TestMatch(t *testing.T) {
	e := ent{"cn": {"Jason Cheng"}, "mail": {"jason@example.com"}, "mobile": {"0912"}}
	m := func(b []byte) bool {
		n, err := parse(t, b)
		if err != nil {
			t.Fatal(err)
		}
		return Match(n, e)
	}
	if !m(sub("cn", "jas")) || !m(sub("CN", "JAS")) || !m(sub("cn", "ｊａｓ")) {
		t.Error("prefix match")
	}
	if !m(ber.Cons(0xa4, ber.Octets("cn"), ber.Seq(ber.Prim(0x81, []byte("son")), ber.Prim(0x82, []byte("eng"))))) {
		t.Error("any+final")
	}
	if m(ber.Cons(0xa4, ber.Octets("cn"), ber.Seq(ber.Prim(0x80, []byte("jason c")), ber.Prim(0x82, []byte("son cheng"))))) {
		t.Error("overlapping initial/final must not match")
	}
	if m(sub("mobile", "09")) {
		t.Error("unpublished field matched")
	}
	if !m(and(eq("objectClass", "person"), eq("mail", "JASON@example.com"))) {
		t.Error("eq")
	}
	if m(eq("objectClass", "group")) {
		t.Error("oc")
	}
}

func FuzzParse(f *testing.F) {
	f.Add(or(sub("cn", "jo"), sub("mail", "jo")))
	f.Add(and(pres("objectClass"), eq("cn", "x")))
	f.Fuzz(func(t *testing.T, b []byte) {
		p, err := ber.Parse(b, ber.DefaultLimits)
		if err != nil {
			return
		}
		n, err := Parse(p, DefaultLimits, allowed)
		if err != nil {
			return
		}
		_ = Check(n, ml)
		_ = Match(n, ent{"cn": {"abc"}})
		_ = Summary(n)
	})
}
