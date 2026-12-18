package filter

import "testing"

// R5-5: the "@domain does not count" rule is bypassed by leaving out the
// "@": (mail=*xample.com) or (mail=*.com) lists a whole domain.
func TestR5DomainSuffixWithoutAt(t *testing.T) {
	m := MinLen{Alnum: 2, CJK: 1}
	for _, fin := range []string{"@example.com", "example.com", ".com", "om"} {
		n := &Node{Kind: Substr, Attr: "mail", Final: fin}
		t.Logf("(mail=*%s) -> %q", fin, Check(n, m))
	}
	if Check(&Node{Kind: Substr, Attr: "mail", Final: "xample.com"}, m) == "" {
		t.Errorf("(mail=*xample.com) accepted although (mail=*@example.com) is refused")
	}
}
