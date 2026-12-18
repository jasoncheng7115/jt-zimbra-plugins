package filter

import (
	"strings"
	"testing"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ber"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldaptest"
)

// Thunderbird 153 sends, for the address book's quick search,
//   (|(cn=*%v*)(mail=*%v*)(givenName=*%v*)(sn=*%v*))
// and for mail autocomplete
//   (|(cn=*%v1*%v2-*)(mail=*%v*)(givenName=*%v1*)(sn=*%v*))
// (%v the whole typed text, %v1 its first word, %v2- the rest). The mail
// branch has only inner parts: it must count (by the local part) or the whole
// OR is refused as too short and Thunderbird finds nobody.

type tbEntry map[string][]string

func (e tbEntry) Folded(f string) []string {
	var out []string
	for _, v := range e[f] {
		out = append(out, Fold(v))
	}
	return out
}
func (e tbEntry) HasObjectClass(v string) bool {
	return v == "person" || v == "top" || v == "inetorgperson"
}

func tbParse(t *testing.T, raw []byte) (*Node, error) {
	t.Helper()
	p, err := ber.Parse(raw, ber.Limits{MaxDepth: 16, MaxElements: 256})
	if err != nil {
		t.Fatal(err)
	}
	return Parse(p, DefaultLimits, func(string) bool { return true })
}

func tbQuick(v string) []byte {
	return ldaptest.Or(ldaptest.Sub("cn", "", []string{v}, ""), ldaptest.Sub("mail", "", []string{v}, ""),
		ldaptest.Sub("givenName", "", []string{v}, ""), ldaptest.Sub("sn", "", []string{v}, ""))
}

func tbAuto(v string) []byte {
	w := strings.Fields(v)
	v1, rest := v, ""
	if len(w) > 0 {
		v1, rest = w[0], strings.Join(w[1:], " ")
	}
	return ldaptest.Or(ldaptest.Sub("cn", "", []string{v1, rest}, ""), ldaptest.Sub("mail", "", []string{v}, ""),
		ldaptest.Sub("givenName", "", []string{v1}, ""), ldaptest.Sub("sn", "", []string{v}, ""))
}

var tbPeople = map[string]tbEntry{
	"alex":  {"cn": {"Alex Morgan"}, "givenName": {"Alex"}, "sn": {"Morgan"}, "mail": {"alex.morgan@example.com"}},
	"chang": {"cn": {"張小明"}, "givenName": {"小明"}, "sn": {"張"}, "mail": {"ming@example.com"}},
	"cs":    {"cn": {"客服中心"}, "mail": {"service@example.com"}},
	"adt":   {"cn": {"ADT Team"}, "mail": {"adt-team@example.com"}},
	"bob":   {"cn": {"Bob Lin"}, "givenName": {"Bob"}, "sn": {"Lin"}, "mail": {"bob@example.org"}},
}

func tbHits(n *Node) []string {
	var out []string
	for _, k := range []string{"adt", "alex", "bob", "chang", "cs"} {
		if Match(n, tbPeople[k]) {
			out = append(out, k)
		}
	}
	return out
}

func TestThunderbirdFiltersAccepted(t *testing.T) {
	m := MinLen{Alnum: 2, CJK: 1}
	cases := []struct {
		typed string
		want  string // people found (comma separated)
	}{
		{"Alex", "alex"},
		{"alex", "alex"},
		{"張", "chang"},
		{"客服", "cs"},
		{"adt", "adt"},
		{"Ale Mor", "alex"},
		{"morgan", "alex"},
		{"ＡＬＥＸ", "alex"}, // full-width
		{"bob", "bob"},
	}
	for _, c := range cases {
		for name, f := range map[string][]byte{"quick": tbQuick(c.typed), "autocomplete": tbAuto(c.typed)} {
			n, err := tbParse(t, f)
			if err != nil {
				t.Fatalf("%s %q: %v", name, c.typed, err)
			}
			if r := Check(n, m); r != "" {
				t.Errorf("%s %q refused: %s", name, c.typed, r)
				continue
			}
			got := strings.Join(tbHits(n), ",")
			if name == "quick" && c.typed == "Ale Mor" {
				continue // quick search sends the whole text as one part: "ale mor" is in no value (Thunderbird's own rule)
			}
			if got != c.want {
				t.Errorf("%s %q: found %q, want %q", name, c.typed, got, c.want)
			}
		}
	}
}

func TestMailLocalPartOnly(t *testing.T) {
	m := MinLen{Alnum: 2, CJK: 1}
	// Harvesting attempts: refused (not restrictive), alone or inside Thunderbird's OR.
	harvest := map[string][]byte{
		"mail=*":             ldaptest.Pres("mail"),
		"mail=*@*":           ldaptest.Sub("mail", "", []string{"@"}, ""),
		"mail=*.com":         ldaptest.Sub("mail", "", nil, ".com"),
		"mail=*@example.com": ldaptest.Sub("mail", "", nil, "@example.com"),
		"mail=*xample.com":   ldaptest.Sub("mail", "", nil, "xample.com"),
		"mail=*a*":           ldaptest.Sub("mail", "", []string{"a"}, ""),
		"mail=a*":            ldaptest.Sub("mail", "a", nil, ""),
		"mail=*@ex*":         ldaptest.Sub("mail", "", []string{"@ex"}, ""),
		"quick single char":  tbQuick("a"),
		"quick @":            tbQuick("@"),
		"quick .":            tbQuick("."),
		"auto single char":   tbAuto("x"),
		"or with domain":     ldaptest.Or(ldaptest.Sub("cn", "", []string{"alex"}, ""), ldaptest.Sub("mail", "", nil, "@example.com")),
	}
	for name, f := range harvest {
		n, err := tbParse(t, f)
		if err != nil {
			continue // refused while parsing: fine
		}
		if r := Check(n, m); r == "" {
			t.Errorf("%s accepted", name)
		}
	}
	// Restrictive mail terms that only reach the domain match nothing; local-part ones match.
	match := []struct {
		name string
		f    []byte
		want string
	}{
		{"inner domain label", ldaptest.Sub("mail", "", []string{"example"}, ""), ""},
		{"inner tld", ldaptest.Sub("mail", "", []string{"com"}, ""), ""},
		{"inner part of a domain", ldaptest.Sub("mail", "", []string{"xampl"}, ""), ""},
		{"inner local", ldaptest.Sub("mail", "", []string{"morgan"}, ""), "alex"},
		{"inner across @", ldaptest.Sub("mail", "", []string{"morgan@exa"}, ""), "alex"},
		{"inner @ not at the end of the local part", ldaptest.Sub("mail", "", []string{"alex@"}, ""), ""},
		{"full address inner", ldaptest.Sub("mail", "", []string{"bob@example.org"}, ""), "bob"},
		{"final with @", ldaptest.Sub("mail", "", nil, "bob@example.org"), "bob"},
		{"prefix", ldaptest.Sub("mail", "alex", nil, ""), "alex"},
		{"prefix with domain", ldaptest.Sub("mail", "adt-team@exa", nil, ""), "adt"},
		{"prefix and inner local", ldaptest.Sub("mail", "al", []string{"morg"}, ""), "alex"},
		{"prefix past @ then inner", ldaptest.Sub("mail", "bob@", []string{"example"}, ""), "bob"},
		{"inner then final", ldaptest.Sub("mail", "", []string{"morgan"}, ".com"), "alex"},
		{"two inner, second in the domain", ldaptest.Sub("mail", "", []string{"alex", "example"}, ""), ""},
	}
	for _, c := range match {
		n, err := tbParse(t, c.f)
		if err != nil {
			t.Fatalf("%s: %v", c.name, err)
		}
		if r := Check(n, m); r != "" {
			t.Errorf("%s refused: %s", c.name, r)
		}
		if got := strings.Join(tbHits(n), ","); got != c.want {
			t.Errorf("%s: found %q, want %q", c.name, got, c.want)
		}
	}
	// Names still match anywhere in the value (unchanged).
	n, _ := tbParse(t, ldaptest.Sub("cn", "", nil, "gan"))
	if Check(n, m) != "" || strings.Join(tbHits(n), ",") != "alex" {
		t.Error("cn final part")
	}
}
