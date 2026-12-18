package dir

import (
	"errors"
	"strings"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/filter"
)

// RDN is one attribute=value pair with its value unescaped.
type RDN struct {
	Attr  string // lower case
	Value string // unescaped, original case
}

// DN is a parsed distinguished name, most specific RDN first.
type DN []RDN

var errDN = errors.New("bad dn")

func unhex(c byte) (byte, bool) {
	switch {
	case c >= '0' && c <= '9':
		return c - '0', true
	case c >= 'a' && c <= 'f':
		return c - 'a' + 10, true
	case c >= 'A' && c <= 'F':
		return c - 'A' + 10, true
	}
	return 0, false
}

// ParseDN parses a string DN (RFC 4514 subset: no multi-valued RDNs, no
// quoted values, no BER-encoded values). Unescaped leading and trailing
// spaces around attribute types and values are ignored.
func ParseDN(s string) (DN, error) {
	s = strings.TrimSpace(s)
	if s == "" {
		return DN{}, nil
	}
	if len(s) > 1024 || !filter.Clean(s) {
		return nil, errDN
	}
	var dn DN
	var attr []byte
	var val []byte
	var esc []bool // esc[i] reports whether val[i] came from an escape
	inValue := false
	flush := func() error {
		if !inValue {
			return errDN
		}
		lo, hi := 0, len(val)
		for lo < hi && val[lo] == ' ' && !esc[lo] {
			lo++
		}
		for hi > lo && val[hi-1] == ' ' && !esc[hi-1] {
			hi--
		}
		a := strings.ToLower(strings.TrimSpace(string(attr)))
		v := string(val[lo:hi])
		if a == "" || v == "" {
			return errDN
		}
		for _, r := range a {
			if !(r == '-' || r == '.' || (r >= 'a' && r <= 'z') || (r >= '0' && r <= '9')) {
				return errDN
			}
		}
		dn = append(dn, RDN{Attr: a, Value: v})
		attr, val, esc = attr[:0], val[:0], esc[:0]
		inValue = false
		return nil
	}
	for i := 0; i < len(s); i++ {
		c := s[i]
		if !inValue {
			switch c {
			case '=':
				inValue = true
				j := i + 1
				for j < len(s) && s[j] == ' ' {
					j++
				}
				if j < len(s) && (s[j] == '#' || s[j] == '"') {
					return nil, errDN
				}
			case ',', ';', '+', '\\', '"':
				return nil, errDN
			default:
				attr = append(attr, c)
			}
			continue
		}
		switch c {
		case '\\':
			if i+1 >= len(s) {
				return nil, errDN
			}
			n := s[i+1]
			if h1, ok := unhex(n); ok && i+2 < len(s) {
				if h2, ok2 := unhex(s[i+2]); ok2 {
					val = append(val, h1<<4|h2)
					esc = append(esc, true)
					i += 2
					continue
				}
			}
			val = append(val, n)
			esc = append(esc, true)
			i++
		case ',', ';':
			if err := flush(); err != nil {
				return nil, err
			}
		case '+', '"', '=', '<', '>':
			return nil, errDN
		default:
			val = append(val, c)
			esc = append(esc, false)
		}
	}
	if err := flush(); err != nil {
		return nil, err
	}
	for _, r := range dn {
		if !filter.Clean(r.Value) {
			return nil, errDN
		}
	}
	return dn, nil
}

// Key returns the comparison form of a DN.
func (d DN) Key() string {
	var b strings.Builder
	for i, r := range d {
		if i > 0 {
			b.WriteByte(',')
		}
		b.WriteString(r.Attr)
		b.WriteByte('=')
		b.WriteString(EscapeValue(filter.Fold(r.Value)))
	}
	return b.String()
}

// HasSuffix reports whether d ends with base.
func (d DN) HasSuffix(base DN) bool {
	if len(base) > len(d) {
		return false
	}
	off := len(d) - len(base)
	for i, r := range base {
		x := d[off+i]
		if x.Attr != r.Attr || filter.Fold(x.Value) != filter.Fold(r.Value) {
			return false
		}
	}
	return true
}

// EscapeValue escapes an attribute value for use in a DN string.
func EscapeValue(v string) string {
	var b strings.Builder
	for i := 0; i < len(v); i++ {
		c := v[i]
		switch {
		case c == ',' || c == '+' || c == '"' || c == '\\' || c == '<' || c == '>' || c == ';' || c == '=':
			b.WriteByte('\\')
			b.WriteByte(c)
		case c == '#' && i == 0:
			b.WriteString("\\#")
		case c == ' ' && (i == 0 || i == len(v)-1):
			b.WriteString("\\ ")
		case c < 0x20 || c == 0x7f:
			const hx = "0123456789abcdef"
			b.WriteByte('\\')
			b.WriteByte(hx[c>>4])
			b.WriteByte(hx[c&15])
		default:
			b.WriteByte(c)
		}
	}
	return b.String()
}

// String renders a DN.
func (d DN) String() string {
	var b strings.Builder
	for i, r := range d {
		if i > 0 {
			b.WriteByte(',')
		}
		b.WriteString(r.Attr)
		b.WriteByte('=')
		b.WriteString(EscapeValue(r.Value))
	}
	return b.String()
}
