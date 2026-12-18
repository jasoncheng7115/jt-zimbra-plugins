// Package filter parses LDAP search filters into a small AST, enforces the
// anti-harvest rules (SPEC 6.2) and matches entries in memory.
//
// There is no query language underneath: matching is done on folded strings
// held in memory, so there is nothing to inject into.
package filter

import (
	"errors"
	"strings"
	"unicode"
	"unicode/utf8"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ber"
)

// Kind of a filter node.
type Kind int

// Node kinds.
const (
	And Kind = iota
	Or
	Equal
	Substr
	Present
)

// Node is one filter node. Attr is the canonical field key ("" when the
// attribute is unknown or not published; such terms match nothing).
type Node struct {
	Kind     Kind
	Attr     string
	RawAttr  string
	Value    string // folded (Equal)
	Initial  string // folded (Substr)
	Any      []string
	Final    string
	Children []*Node
}

// Rejection reasons, also used as event reason codes.
const (
	ReasonUnsupported = "unsupported_filter"
	ReasonTooComplex  = "too_complex"
	ReasonMalformed   = "malformed_filter"
	ReasonListAll     = "list_all"
	ReasonTooShort    = "too_short"
)

// Error carries a rejection reason.
type Error struct{ Reason string }

func (e *Error) Error() string { return "filter: " + e.Reason }

func reject(r string) error { return &Error{Reason: r} }

// Reason extracts the reason from an error returned by this package.
func Reason(err error) string {
	var fe *Error
	if errors.As(err, &fe) {
		return fe.Reason
	}
	return ReasonMalformed
}

// Limits for parsing.
type Limits struct {
	MaxDepth int // SPEC: 4
	MaxTerms int // SPEC: 16 (all nodes)
	MaxValue int // bytes per assertion value
}

// DefaultLimits follow SPEC 6.2.
var DefaultLimits = Limits{MaxDepth: 4, MaxTerms: 16, MaxValue: 256}

// ObjectClass is the canonical key for objectClass.
const ObjectClass = "objectclass"

var aliases = map[string]string{
	"cn": "cn", "commonname": "cn",
	"sn": "sn", "surname": "sn",
	"givenname": "givenName", "gn": "givenName",
	"displayname": "displayName",
	"mail":        "mail", "email": "mail", "emailaddress": "mail", "rfc822mailbox": "mail",
	"telephonenumber": "telephoneNumber",
	"mobile":          "mobile", "mobiletelephonenumber": "mobile",
	"title":      "title",
	"department": "department", "ou": "department", "departmentnumber": "department", "orgunit": "department",
	"company": "company", "o": "company", "organizationname": "company",
	"physicaldeliveryofficename": "physicalDeliveryOfficeName", "office": "physicalDeliveryOfficeName",
	"objectclass": ObjectClass,
}

// Canonical maps an LDAP attribute name to the gateway's field key, or "".
func Canonical(name string) string {
	return aliases[strings.ToLower(name)]
}

// Fold produces the comparison form of a string: full-width ASCII to ASCII,
// ideographic space to space, then lower case. Both sides of every
// comparison go through Fold.
func Fold(s string) string {
	var b strings.Builder
	b.Grow(len(s))
	for _, r := range s {
		switch {
		case r >= 0xFF01 && r <= 0xFF5E:
			r -= 0xFEE0
		case r == 0x3000:
			r = ' '
		}
		b.WriteRune(unicode.ToLower(r))
	}
	return b.String()
}

// BadRune reports runes never accepted in names or values: controls and
// format characters (bidi overrides, zero-width characters, BOM).
func BadRune(r rune) bool {
	if r == utf8.RuneError {
		return true
	}
	if unicode.IsControl(r) {
		return true
	}
	// Format characters (bidi overrides, zero-width), line and paragraph
	// separators (some viewers treat them as new lines) and private use.
	if unicode.In(r, unicode.Cf, unicode.Zl, unicode.Zp, unicode.Co, unicode.Cs) {
		return true
	}
	return r&0xFFFE == 0xFFFE || (r >= 0xFDD0 && r <= 0xFDEF) // noncharacters
}

// Clean reports whether s is valid UTF-8 without bad runes.
func Clean(s string) bool {
	if !utf8.ValidString(s) {
		return false
	}
	for _, r := range s {
		if BadRune(r) {
			return false
		}
	}
	return true
}

type parser struct {
	lim   Limits
	terms int
}

// Parse converts a BER filter into a Node. allowed reports whether a
// canonical field may be used for matching (published fields only).
func Parse(p *ber.Packet, lim Limits, allowed func(string) bool) (*Node, error) {
	ps := &parser{lim: lim}
	return ps.parse(p, 1, allowed)
}

func (ps *parser) value(p *ber.Packet) (string, error) {
	if p == nil || p.Constructed || len(p.Value) > ps.lim.MaxValue {
		return "", reject(ReasonMalformed)
	}
	s := string(p.Value)
	if !Clean(s) {
		return "", reject(ReasonMalformed)
	}
	return s, nil
}

func (ps *parser) attr(p *ber.Packet, allowed func(string) bool) (canon, raw string, err error) {
	if p == nil || !p.Is(ber.ClassUniversal, false, ber.TagOctetString) || len(p.Value) == 0 || len(p.Value) > 64 {
		return "", "", reject(ReasonMalformed)
	}
	raw = string(p.Value)
	for _, r := range raw {
		if !(r == '-' || r == ';' || r == '.' || (r < 128 && (unicode.IsLetter(r) || unicode.IsDigit(r)))) {
			return "", "", reject(ReasonMalformed)
		}
	}
	base := raw
	if i := strings.IndexByte(base, ';'); i >= 0 { // attribute options such as ;lang-zh are ignored
		base = base[:i]
	}
	canon = Canonical(base)
	if canon != "" && canon != ObjectClass && !allowed(canon) {
		canon = "" // unpublished fields never match, so they cannot be probed
	}
	return canon, raw, nil
}

func (ps *parser) parse(p *ber.Packet, depth int, allowed func(string) bool) (*Node, error) {
	if depth > ps.lim.MaxDepth {
		return nil, reject(ReasonTooComplex)
	}
	ps.terms++
	if ps.terms > ps.lim.MaxTerms {
		return nil, reject(ReasonTooComplex)
	}
	if p == nil || p.Class != ber.ClassContext {
		return nil, reject(ReasonMalformed)
	}
	switch p.Tag {
	case 0, 1: // and, or
		// An empty set is valid LDAP (RFC 4526): "(&)" is absolute true (then list_all, not malformed), "(|)" absolute
		// false (matches nothing).
		if !p.Constructed {
			return nil, reject(ReasonMalformed)
		}
		n := &Node{Kind: And}
		if p.Tag == 1 {
			n.Kind = Or
		}
		for _, c := range p.Children {
			cn, err := ps.parse(c, depth+1, allowed)
			if err != nil {
				return nil, err
			}
			n.Children = append(n.Children, cn)
		}
		return n, nil
	case 2, 5, 6, 8, 9: // not, >=, <=, approx, extensible
		return nil, reject(ReasonUnsupported)
	case 3: // equalityMatch
		if !p.Constructed || len(p.Children) != 2 {
			return nil, reject(ReasonMalformed)
		}
		canon, raw, err := ps.attr(p.Children[0], allowed)
		if err != nil {
			return nil, err
		}
		if !p.Children[1].Is(ber.ClassUniversal, false, ber.TagOctetString) {
			return nil, reject(ReasonMalformed)
		}
		v, err := ps.value(p.Children[1])
		if err != nil {
			return nil, err
		}
		return &Node{Kind: Equal, Attr: canon, RawAttr: raw, Value: Fold(v)}, nil
	case 4: // substrings
		if !p.Constructed || len(p.Children) != 2 {
			return nil, reject(ReasonMalformed)
		}
		canon, raw, err := ps.attr(p.Children[0], allowed)
		if err != nil {
			return nil, err
		}
		subs := p.Children[1]
		if !subs.Is(ber.ClassUniversal, true, ber.TagSequence) || len(subs.Children) > 8 {
			return nil, reject(ReasonMalformed)
		}
		if len(subs.Children) == 0 {
			// "(cn=**)": Thunderbird's filter template with an empty search term ("%v1*%v2-*") encodes no parts at all.
			// RFC 4511 asks for at least one part, but it means "has the attribute": treated as presence (list_all).
			return &Node{Kind: Present, Attr: canon, RawAttr: raw}, nil
		}
		n := &Node{Kind: Substr, Attr: canon, RawAttr: raw}
		for i, s := range subs.Children {
			if s.Class != ber.ClassContext || s.Constructed || s.Tag > 2 {
				return nil, reject(ReasonMalformed)
			}
			v, err := ps.value(s)
			if err != nil {
				return nil, err
			}
			v = Fold(v)
			switch s.Tag {
			case 0:
				if i != 0 {
					return nil, reject(ReasonMalformed)
				}
				n.Initial = v
			case 1:
				n.Any = append(n.Any, v)
			case 2:
				if i != len(subs.Children)-1 {
					return nil, reject(ReasonMalformed)
				}
				n.Final = v
			}
		}
		if n.Initial == "" && n.Final == "" && allEmpty(n.Any) {
			return &Node{Kind: Present, Attr: canon, RawAttr: raw}, nil
		}
		return n, nil
	case 7: // present
		if p.Constructed {
			return nil, reject(ReasonMalformed)
		}
		if len(p.Value) == 0 || len(p.Value) > 64 {
			return nil, reject(ReasonMalformed)
		}
		canon, raw, err := ps.attr(&ber.Packet{Class: ber.ClassUniversal, Tag: ber.TagOctetString, Value: p.Value}, allowed)
		if err != nil {
			return nil, err
		}
		return &Node{Kind: Present, Attr: canon, RawAttr: raw}, nil
	}
	return nil, reject(ReasonUnsupported)
}

func allEmpty(xs []string) bool {
	for _, x := range xs {
		if x != "" {
			return false
		}
	}
	return true
}

// MinLen is the minimum-length rule: a value is long enough when it holds
// at least Alnum letters or digits, or at least CJK CJK characters.
type MinLen struct {
	Alnum int
	CJK   int
}

func isCJK(r rune) bool {
	return unicode.In(r, unicode.Han, unicode.Hiragana, unicode.Katakana, unicode.Hangul)
}

// LongEnough applies the rule to one string. Only the part before an "@"
// counts: "*@example.com" names a whole domain, not a person.
func (m MinLen) LongEnough(s string) bool {
	if i := strings.IndexByte(s, '@'); i >= 0 {
		s = s[:i]
	}
	a, c := 0, 0
	for _, r := range s {
		switch {
		case isCJK(r):
			c++
		case unicode.IsLetter(r) || unicode.IsDigit(r):
			a++
		}
	}
	return (m.Alnum > 0 && a >= m.Alnum) || (m.CJK > 0 && c >= m.CJK)
}

// Check enforces the anti-harvest rule on a parsed filter. A filter is
// accepted only when it is restrictive:
//
//   - equality or substring on a field, with a long-enough value: restrictive
//   - a term on an unknown or unpublished field: matches nothing, restrictive
//   - present, or any objectClass term: not restrictive
//   - AND: restrictive when at least one child is
//   - OR: restrictive when every child is
//
// It returns "" when accepted, otherwise ReasonListAll or ReasonTooShort.
func Check(n *Node, m MinLen) string {
	ok, short := restrictive(n, m)
	if ok {
		return ""
	}
	if short {
		return ReasonTooShort
	}
	return ReasonListAll
}

// restrictive returns whether n is restrictive and, when not, whether the
// cause was a too-short value (for a friendlier reason code).
func restrictive(n *Node, m MinLen) (bool, bool) {
	switch n.Kind {
	case Present:
		return false, false
	case Equal:
		if n.Attr == ObjectClass {
			return false, false
		}
		if n.Attr == "" {
			return true, false
		}
		if m.LongEnough(n.Value) {
			return true, false
		}
		return false, true
	case Substr:
		if n.Attr == ObjectClass {
			return false, false
		}
		if n.Attr == "" {
			return true, false
		}
		parts := append([]string{n.Initial, n.Final}, n.Any...)
		if n.Attr == "mail" {
			// In an address only the local part names a person: "*.com",
			// "*xample.com" or "*@example.com" name a whole domain. So a mail
			// term counts by its local-part text only (LongEnough stops at "@"):
			//   - the prefix;
			//   - an inner part ("*alex*", what Thunderbird sends): matched
			//     inside the local part only (mailMatch), so it can never pick
			//     out a domain;
			//   - a final part only when it holds the "@" (then its text before
			//     the "@" ends the local part); "*.com" counts for nothing.
			parts = append([]string{n.Initial}, n.Any...)
			if strings.IndexByte(n.Final, '@') >= 0 {
				parts = append(parts, n.Final)
			}
		}
		for _, p := range parts {
			if m.LongEnough(p) {
				return true, false
			}
		}
		return false, true
	case And:
		short := false
		for _, c := range n.Children {
			ok, s := restrictive(c, m)
			if ok {
				return true, false
			}
			short = short || s
		}
		return false, short
	case Or:
		for _, c := range n.Children {
			ok, s := restrictive(c, m)
			if !ok {
				return false, s
			}
		}
		return true, false
	}
	return false, false
}

// Entry is what the matcher needs from a directory entry.
type Entry interface {
	// Folded returns the folded values of a canonical field.
	Folded(field string) []string
	// HasObjectClass reports whether the folded objectClass value applies.
	HasObjectClass(v string) bool
}

// Match evaluates n against e.
func Match(n *Node, e Entry) bool {
	switch n.Kind {
	case And:
		for _, c := range n.Children {
			if !Match(c, e) {
				return false
			}
		}
		return true
	case Or:
		for _, c := range n.Children {
			if Match(c, e) {
				return true
			}
		}
		return false
	case Present:
		if n.Attr == ObjectClass {
			return true
		}
		if n.Attr == "" {
			return false
		}
		return len(e.Folded(n.Attr)) > 0
	case Equal:
		if n.Attr == ObjectClass {
			return e.HasObjectClass(n.Value)
		}
		if n.Attr == "" {
			return false
		}
		for _, v := range e.Folded(n.Attr) {
			if v == n.Value {
				return true
			}
		}
		return false
	case Substr:
		if n.Attr == "" || n.Attr == ObjectClass {
			return false
		}
		mailTerm := n.Attr == "mail"
		for _, v := range e.Folded(n.Attr) {
			if mailTerm && mailMatch(v, n) || !mailTerm && substrMatch(v, n) {
				return true
			}
		}
		return false
	}
	return false
}

// mailMatch is substrMatch for an address: inner parts without "@" must lie
// inside the local part (they never match in the domain, so "*example*"
// cannot list a whole domain), and an inner part with "@" must have its "@"
// on the address's "@" (its text before the "@" ends the local part). The
// prefix and the final part keep their usual meaning on the whole address.
// Once the prefix or a part has passed the "@", later parts match in the
// rest of the address (the person is already named before it).
func mailMatch(v string, n *Node) bool {
	at := strings.LastIndexByte(v, '@')
	if at < 0 || !strings.HasPrefix(v, n.Initial) {
		return false
	}
	pos := len(n.Initial)
	for _, a := range n.Any {
		if a == "" {
			continue
		}
		if k := strings.IndexByte(a, '@'); k >= 0 {
			start := at - k
			if start < pos || !strings.HasPrefix(v[start:], a) {
				return false
			}
			pos = start + len(a)
			continue
		}
		end := len(v)
		if pos <= at {
			end = at // still in the local part: the part must be found there
		}
		i := strings.Index(v[pos:end], a)
		if i < 0 {
			return false
		}
		pos += i + len(a)
	}
	return len(v)-pos >= len(n.Final) && strings.HasSuffix(v, n.Final)
}

func substrMatch(v string, n *Node) bool {
	if !strings.HasPrefix(v, n.Initial) {
		return false
	}
	v = v[len(n.Initial):]
	for _, a := range n.Any {
		if a == "" {
			continue
		}
		i := strings.Index(v, a)
		if i < 0 {
			return false
		}
		v = v[i+len(a):]
	}
	return strings.HasSuffix(v, n.Final)
}

// Summary renders a short, log-safe description of the filter (at most 64
// characters, SPEC 9.1).
func Summary(n *Node) string {
	var b strings.Builder
	summary(n, &b)
	s := b.String()
	if utf8.RuneCountInString(s) > 64 {
		r := []rune(s)
		s = string(r[:64])
	}
	return s
}

func summary(n *Node, b *strings.Builder) {
	if b.Len() > 256 {
		return
	}
	a := n.Attr
	if a == "" {
		a = "?"
	}
	switch n.Kind {
	case And, Or:
		if n.Kind == And {
			b.WriteString("(&")
		} else {
			b.WriteString("(|")
		}
		for _, c := range n.Children {
			summary(c, b)
		}
		b.WriteString(")")
	case Present:
		b.WriteString("(" + a + "=*)")
	case Equal:
		b.WriteString("(" + a + "=" + n.Value + ")")
	case Substr:
		b.WriteString("(" + a + "=" + n.Initial + "*")
		for _, x := range n.Any {
			b.WriteString(x + "*")
		}
		b.WriteString(n.Final + ")")
	}
}

// Shape describes a filter by its operators and attribute names only, never its values, for the log of a rejected
// filter: "(|(cn=*..*)(mail=*..*)(x-y=?))". Attribute names keep only [A-Za-z0-9;.-] (32 at most), the walk stops at
// depth 6 and 40 nodes and the result at about 128 bytes (the Zimbra side keeps 128), so a hostile filter cannot make a long or deep log line.
func Shape(p *ber.Packet) string {
	var b strings.Builder
	nodes := 0
	var walk func(p *ber.Packet, depth int)
	walk = func(p *ber.Packet, depth int) {
		nodes++
		if b.Len() > 120 {
			return
		}
		if p == nil || depth > 6 || nodes > 40 {
			b.WriteString("(...)")
			return
		}
		if p.Class != ber.ClassContext {
			b.WriteString("(?class)")
			return
		}
		name := func(q *ber.Packet) string {
			if q == nil {
				return "?"
			}
			var n strings.Builder
			for _, r := range string(q.Value) {
				if n.Len() >= 32 {
					n.WriteString("..")
					break
				}
				if r == '-' || r == ';' || r == '.' || (r < 128 && (unicode.IsLetter(r) || unicode.IsDigit(r))) {
					n.WriteRune(r)
				} else {
					n.WriteByte('_')
				}
			}
			if n.Len() == 0 {
				return "?"
			}
			return n.String()
		}
		child := func(i int) *ber.Packet {
			if i < len(p.Children) {
				return p.Children[i]
			}
			return nil
		}
		switch p.Tag {
		case 0, 1, 2:
			b.WriteString([]string{"(&", "(|", "(!"}[p.Tag])
			for _, c := range p.Children {
				walk(c, depth+1)
				if b.Len() > 120 || nodes > 40 {
					break
				}
			}
			b.WriteByte(')')
		case 3, 5, 6, 8:
			b.WriteString("(" + name(child(0)) + []string{"", "", "", "=", "", ">=", "<=", "", "~="}[p.Tag] + "?)")
		case 4:
			parts := ""
			if s := child(1); s != nil {
				for i, c := range s.Children {
					if i >= 8 {
						parts += "+"
						break
					}
					k := 3
					if c != nil && c.Tag >= 0 && c.Tag <= 2 {
						k = c.Tag
					}
					parts += []string{"i", "a", "f", "?"}[k]
				}
			}
			b.WriteString("(" + name(child(0)) + "=substr:" + parts + ")")
		case 7:
			b.WriteString("(" + name(&ber.Packet{Value: p.Value}) + "=*)")
		case 9:
			b.WriteString("(extensible)")
		default:
			b.WriteString("(?tag)")
		}
	}
	walk(p, 1)
	out := b.String()
	if len(out) > 124 {
		out = out[:124] + "..."
	}
	return out
}
