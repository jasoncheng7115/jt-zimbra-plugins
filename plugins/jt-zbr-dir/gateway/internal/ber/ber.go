// Package ber implements the strict subset of BER (X.690) that LDAPv3
// needs: definite lengths, low tag numbers, bounded nesting.
//
// The decoder is written for hostile input. Every length is checked against
// the remaining buffer, nesting is capped, and indefinite lengths, high tag
// numbers and over-long length fields are rejected.
package ber

import (
	"errors"
	"io"
)

// Tag classes.
const (
	ClassUniversal   = 0
	ClassApplication = 1
	ClassContext     = 2
	ClassPrivate     = 3
)

// Universal tags used by LDAP.
const (
	TagBoolean     = 1
	TagInteger     = 2
	TagOctetString = 4
	TagNull        = 5
	TagEnumerated  = 10
	TagSequence    = 16
	TagSet         = 17
)

// Errors returned by the decoder. Callers treat all of them as a protocol
// error and close the connection.
var (
	ErrTruncated  = errors.New("ber: truncated")
	ErrTooLarge   = errors.New("ber: element too large")
	ErrTooDeep    = errors.New("ber: nesting too deep")
	ErrBadLength  = errors.New("ber: bad length")
	ErrBadTag     = errors.New("ber: unsupported tag")
	ErrTrailing   = errors.New("ber: trailing data")
	ErrBadInteger = errors.New("ber: bad integer")
	ErrBadBoolean = errors.New("ber: bad boolean")
	ErrTooMany    = errors.New("ber: too many elements")
)

// Packet is one decoded TLV element.
type Packet struct {
	Class       int
	Constructed bool
	Tag         int
	Value       []byte    // content octets of a primitive element
	Children    []*Packet // decoded children of a constructed element
}

// Limits bound the work the decoder does on one message.
type Limits struct {
	MaxDepth    int // maximum nesting depth (root is depth 1)
	MaxElements int // maximum total number of elements
}

// DefaultLimits suit LDAP requests from untrusted clients.
var DefaultLimits = Limits{MaxDepth: 24, MaxElements: 4096}

// Is reports whether p has the given class, constructed flag and tag.
func (p *Packet) Is(class int, constructed bool, tag int) bool {
	return p != nil && p.Class == class && p.Constructed == constructed && p.Tag == tag
}

// Parse decodes exactly one element that must span all of b.
func Parse(b []byte, lim Limits) (*Packet, error) {
	count := 0
	p, n, err := parse(b, 1, lim, &count)
	if err != nil {
		return nil, err
	}
	if n != len(b) {
		return nil, ErrTrailing
	}
	return p, nil
}

func parseHeader(b []byte) (class int, constructed bool, tag int, length int, hdr int, err error) {
	if len(b) < 2 {
		return 0, false, 0, 0, 0, ErrTruncated
	}
	t := b[0]
	class = int(t >> 6)
	constructed = t&0x20 != 0
	tag = int(t & 0x1f)
	if tag == 0x1f {
		return 0, false, 0, 0, 0, ErrBadTag
	}
	l := b[1]
	hdr = 2
	switch {
	case l < 0x80:
		length = int(l)
	case l == 0x80:
		return 0, false, 0, 0, 0, ErrBadLength // indefinite length is not allowed
	default:
		nb := int(l & 0x7f)
		if nb > 4 {
			return 0, false, 0, 0, 0, ErrBadLength
		}
		if len(b) < 2+nb {
			return 0, false, 0, 0, 0, ErrTruncated
		}
		v := 0
		for i := 0; i < nb; i++ {
			v = v<<8 | int(b[2+i])
		}
		if v < 0 || v > 1<<30 {
			return 0, false, 0, 0, 0, ErrBadLength
		}
		length = v
		hdr = 2 + nb
	}
	return class, constructed, tag, length, hdr, nil
}

func parse(b []byte, depth int, lim Limits, count *int) (*Packet, int, error) {
	if depth > lim.MaxDepth {
		return nil, 0, ErrTooDeep
	}
	*count++
	if *count > lim.MaxElements {
		return nil, 0, ErrTooMany
	}
	class, constructed, tag, length, hdr, err := parseHeader(b)
	if err != nil {
		return nil, 0, err
	}
	if length > len(b)-hdr {
		return nil, 0, ErrTruncated
	}
	content := b[hdr : hdr+length]
	p := &Packet{Class: class, Constructed: constructed, Tag: tag}
	if !constructed {
		p.Value = content
		return p, hdr + length, nil
	}
	off := 0
	for off < len(content) {
		c, n, err := parse(content[off:], depth+1, lim, count)
		if err != nil {
			return nil, 0, err
		}
		p.Children = append(p.Children, c)
		off += n
	}
	return p, hdr + length, nil
}

// ReadMessage reads one complete top-level element from r. It reads the
// header first and refuses to allocate more than max bytes.
func ReadMessage(r io.Reader, max int) ([]byte, error) {
	var h [6]byte
	if _, err := io.ReadFull(r, h[:2]); err != nil {
		return nil, err
	}
	if h[0] != 0x30 { // LDAPMessage is always a universal constructed SEQUENCE
		return nil, ErrBadTag
	}
	hdr := 2
	length := 0
	l := h[1]
	switch {
	case l < 0x80:
		length = int(l)
	case l == 0x80:
		return nil, ErrBadLength
	default:
		nb := int(l & 0x7f)
		if nb > 4 {
			return nil, ErrBadLength
		}
		if _, err := io.ReadFull(r, h[2:2+nb]); err != nil {
			return nil, err
		}
		for i := 0; i < nb; i++ {
			length = length<<8 | int(h[2+i])
		}
		hdr = 2 + nb
	}
	if length < 0 || length > max-hdr {
		return nil, ErrTooLarge
	}
	buf := make([]byte, hdr+length)
	copy(buf, h[:hdr])
	if _, err := io.ReadFull(r, buf[hdr:]); err != nil {
		if err == io.EOF {
			err = io.ErrUnexpectedEOF
		}
		return nil, err
	}
	return buf, nil
}

// Int decodes an INTEGER or ENUMERATED content as int64.
func Int(p *Packet) (int64, error) {
	if p == nil || p.Constructed || len(p.Value) == 0 || len(p.Value) > 8 {
		return 0, ErrBadInteger
	}
	v := int64(int8(p.Value[0])) // sign extend
	for _, c := range p.Value[1:] {
		v = v<<8 | int64(c)
	}
	return v, nil
}

// Bool decodes a BOOLEAN content.
func Bool(p *Packet) (bool, error) {
	if p == nil || p.Constructed || len(p.Value) != 1 {
		return false, ErrBadBoolean
	}
	return p.Value[0] != 0, nil
}

// ---- encoding ----

func appendLength(dst []byte, n int) []byte {
	switch {
	case n < 0x80:
		return append(dst, byte(n))
	case n < 0x100:
		return append(dst, 0x81, byte(n))
	case n < 0x10000:
		return append(dst, 0x82, byte(n>>8), byte(n))
	case n < 0x1000000:
		return append(dst, 0x83, byte(n>>16), byte(n>>8), byte(n))
	default:
		return append(dst, 0x84, byte(n>>24), byte(n>>16), byte(n>>8), byte(n))
	}
}

// TagByte builds the identifier octet for a low tag number.
func TagByte(class int, constructed bool, tag int) byte {
	b := byte(class<<6) | byte(tag&0x1f)
	if constructed {
		b |= 0x20
	}
	return b
}

// Prim encodes a primitive element.
func Prim(tag byte, content []byte) []byte {
	out := make([]byte, 0, len(content)+6)
	out = append(out, tag)
	out = appendLength(out, len(content))
	return append(out, content...)
}

// Cons encodes a constructed element from already-encoded children.
func Cons(tag byte, children ...[]byte) []byte {
	n := 0
	for _, c := range children {
		n += len(c)
	}
	out := make([]byte, 0, n+6)
	out = append(out, tag)
	out = appendLength(out, n)
	for _, c := range children {
		out = append(out, c...)
	}
	return out
}

// IntBytes returns the minimal two's-complement content of v.
func IntBytes(v int64) []byte {
	var b [8]byte
	for i := 0; i < 8; i++ {
		b[7-i] = byte(v >> (8 * i))
	}
	i := 0
	for i < 7 {
		if (b[i] == 0x00 && b[i+1]&0x80 == 0) || (b[i] == 0xff && b[i+1]&0x80 != 0) {
			i++
			continue
		}
		break
	}
	return b[i:]
}

// Integer encodes a universal INTEGER.
func Integer(v int64) []byte { return Prim(0x02, IntBytes(v)) }

// Enum encodes a universal ENUMERATED.
func Enum(v int64) []byte { return Prim(0x0a, IntBytes(v)) }

// Octets encodes a universal OCTET STRING.
func Octets(s string) []byte { return Prim(0x04, []byte(s)) }

// Boolean encodes a universal BOOLEAN.
func Boolean(v bool) []byte {
	if v {
		return Prim(0x01, []byte{0xff})
	}
	return Prim(0x01, []byte{0x00})
}

// Seq encodes a universal SEQUENCE.
func Seq(children ...[]byte) []byte { return Cons(0x30, children...) }

// Set encodes a universal SET.
func Set(children ...[]byte) []byte { return Cons(0x31, children...) }
