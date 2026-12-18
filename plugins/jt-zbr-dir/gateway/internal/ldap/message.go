// Package ldap decodes the read-only LDAPv3 subset the gateway serves and
// encodes its responses. Anything outside the subset is reported so the
// server can answer unwillingToPerform or drop the connection.
package ldap

import (
	"errors"
	"unicode/utf8"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ber"
)

// Result codes (RFC 4511 4.1.9) used by the gateway.
const (
	Success                      = 0
	OperationsError              = 1
	ProtocolError                = 2
	TimeLimitExceeded            = 3
	SizeLimitExceeded            = 4
	AuthMethodNotSupported       = 7
	AdminLimitExceeded           = 11
	UnavailableCriticalExtension = 12
	NoSuchObject                 = 32
	InvalidCredentials           = 49
	InsufficientAccessRights     = 50
	Busy                         = 51
	Unavailable                  = 52
	UnwillingToPerform           = 53
)

// Application tags of requests.
const (
	AppBindRequest     = 0
	AppBindResponse    = 1
	AppUnbindRequest   = 2
	AppSearchRequest   = 3
	AppSearchEntry     = 4
	AppSearchDone      = 5
	AppModifyRequest   = 6
	AppAddRequest      = 8
	AppDelRequest      = 10
	AppModDNRequest    = 12
	AppCompareRequest  = 14
	AppAbandonRequest  = 16
	AppExtendedRequest = 23
	AppExtendedResp    = 24
)

// Size limits for decoded fields.
const (
	MaxNameLen     = 512
	MaxPasswordLen = 256
	MaxAttrNameLen = 64
	MaxValueLen    = 256
	MaxAttrs       = 256 // requested attribute names: Thunderbird asks for about 110 (its whole attribute map) by default
	MaxControls    = 8
)

// OIDs.
const (
	OIDPagedResults = "1.2.840.113556.1.4.319"
	OIDStartTLS     = "1.3.6.1.4.1.1466.20037"
	OIDNoticeOfDisc = "1.3.6.1.4.1.1466.20036"
)

// ErrProtocol means the message is malformed; the connection is closed.
var ErrProtocol = errors.New("ldap: protocol error")

// Control is one request control.
type Control struct {
	OID      string
	Critical bool
	Value    []byte
}

// Message is a decoded LDAPMessage.
type Message struct {
	ID       int64
	App      int // application tag of the protocol op
	Bind     *BindRequest
	Search   *SearchRequest
	Extended *ExtendedRequest
	Abandon  int64
	Controls []Control
}

// BindRequest is a decoded bind.
type BindRequest struct {
	Version  int64
	Name     string
	Simple   bool
	Password []byte
}

// SearchRequest is a decoded search. Filter is left as BER for the filter
// package to validate.
type SearchRequest struct {
	Base      string
	Scope     int64
	SizeLimit int64
	TimeLimit int64
	TypesOnly bool
	Filter    *ber.Packet
	Attrs     []string
}

// ExtendedRequest carries only the request name.
type ExtendedRequest struct {
	Name string
}

func str(p *ber.Packet, max int) (string, error) {
	if p == nil || p.Constructed {
		return "", ErrProtocol
	}
	if len(p.Value) > max || !utf8.Valid(p.Value) {
		return "", ErrProtocol
	}
	return string(p.Value), nil
}

// Decode parses one LDAPMessage.
func Decode(raw []byte) (*Message, error) {
	p, err := ber.Parse(raw, ber.DefaultLimits)
	if err != nil {
		return nil, err
	}
	if !p.Is(ber.ClassUniversal, true, ber.TagSequence) || len(p.Children) < 2 || len(p.Children) > 3 {
		return nil, ErrProtocol
	}
	idp := p.Children[0]
	if !idp.Is(ber.ClassUniversal, false, ber.TagInteger) {
		return nil, ErrProtocol
	}
	id, err := ber.Int(idp)
	if err != nil || id < 0 || id > 2147483647 {
		return nil, ErrProtocol
	}
	m := &Message{ID: id}
	op := p.Children[1]
	if op.Class != ber.ClassApplication {
		return nil, ErrProtocol
	}
	m.App = op.Tag
	if len(p.Children) == 3 {
		cs := p.Children[2]
		if !cs.Is(ber.ClassContext, true, 0) || len(cs.Children) > MaxControls {
			return nil, ErrProtocol
		}
		for _, c := range cs.Children {
			ctl, err := decodeControl(c)
			if err != nil {
				return nil, err
			}
			m.Controls = append(m.Controls, ctl)
		}
	}
	switch op.Tag {
	case AppBindRequest:
		if !op.Constructed {
			return nil, ErrProtocol
		}
		b, err := decodeBind(op)
		if err != nil {
			return nil, err
		}
		m.Bind = b
	case AppUnbindRequest:
		if op.Constructed {
			return nil, ErrProtocol
		}
	case AppSearchRequest:
		if !op.Constructed {
			return nil, ErrProtocol
		}
		s, err := decodeSearch(op)
		if err != nil {
			return nil, err
		}
		m.Search = s
	case AppAbandonRequest:
		v, err := ber.Int(op)
		if err != nil {
			return nil, ErrProtocol
		}
		m.Abandon = v
	case AppExtendedRequest:
		if !op.Constructed || len(op.Children) < 1 || len(op.Children) > 2 || !op.Children[0].Is(ber.ClassContext, false, 0) {
			return nil, ErrProtocol
		}
		name, err := str(op.Children[0], 128)
		if err != nil {
			return nil, err
		}
		m.Extended = &ExtendedRequest{Name: name}
	case AppModifyRequest, AppAddRequest, AppDelRequest, AppModDNRequest, AppCompareRequest:
		// Write and compare operations are recognised only to be refused.
	default:
		return nil, ErrProtocol
	}
	return m, nil
}

func decodeControl(c *ber.Packet) (Control, error) {
	var ctl Control
	if !c.Is(ber.ClassUniversal, true, ber.TagSequence) || len(c.Children) < 1 || len(c.Children) > 3 {
		return ctl, ErrProtocol
	}
	oid, err := str(c.Children[0], 128)
	if err != nil || !c.Children[0].Is(ber.ClassUniversal, false, ber.TagOctetString) {
		return ctl, ErrProtocol
	}
	ctl.OID = oid
	for _, x := range c.Children[1:] {
		switch {
		case x.Is(ber.ClassUniversal, false, ber.TagBoolean):
			v, err := ber.Bool(x)
			if err != nil {
				return ctl, ErrProtocol
			}
			ctl.Critical = v
		case x.Is(ber.ClassUniversal, false, ber.TagOctetString):
			if len(x.Value) > 1024 {
				return ctl, ErrProtocol
			}
			ctl.Value = x.Value
		default:
			return ctl, ErrProtocol
		}
	}
	return ctl, nil
}

func decodeBind(op *ber.Packet) (*BindRequest, error) {
	if len(op.Children) != 3 {
		return nil, ErrProtocol
	}
	v, err := ber.Int(op.Children[0])
	if err != nil || !op.Children[0].Is(ber.ClassUniversal, false, ber.TagInteger) {
		return nil, ErrProtocol
	}
	if !op.Children[1].Is(ber.ClassUniversal, false, ber.TagOctetString) {
		return nil, ErrProtocol
	}
	name, err := str(op.Children[1], MaxNameLen)
	if err != nil {
		return nil, err
	}
	b := &BindRequest{Version: v, Name: name}
	auth := op.Children[2]
	switch {
	case auth.Is(ber.ClassContext, false, 0):
		if len(auth.Value) > MaxPasswordLen {
			return nil, ErrProtocol
		}
		b.Simple = true
		b.Password = auth.Value
	case auth.Class == ber.ClassContext && auth.Tag == 3:
		// SASL: recognised only to be refused.
	default:
		return nil, ErrProtocol
	}
	return b, nil
}

func decodeSearch(op *ber.Packet) (*SearchRequest, error) {
	c := op.Children
	if len(c) != 8 {
		return nil, ErrProtocol
	}
	if !c[0].Is(ber.ClassUniversal, false, ber.TagOctetString) {
		return nil, ErrProtocol
	}
	base, err := str(c[0], MaxNameLen)
	if err != nil {
		return nil, err
	}
	s := &SearchRequest{Base: base}
	if !c[1].Is(ber.ClassUniversal, false, ber.TagEnumerated) || !c[2].Is(ber.ClassUniversal, false, ber.TagEnumerated) {
		return nil, ErrProtocol
	}
	if s.Scope, err = ber.Int(c[1]); err != nil || s.Scope < 0 || s.Scope > 3 {
		return nil, ErrProtocol
	}
	if _, err = ber.Int(c[2]); err != nil {
		return nil, ErrProtocol
	}
	if !c[3].Is(ber.ClassUniversal, false, ber.TagInteger) || !c[4].Is(ber.ClassUniversal, false, ber.TagInteger) {
		return nil, ErrProtocol
	}
	if s.SizeLimit, err = ber.Int(c[3]); err != nil || s.SizeLimit < 0 {
		return nil, ErrProtocol
	}
	if s.TimeLimit, err = ber.Int(c[4]); err != nil || s.TimeLimit < 0 {
		return nil, ErrProtocol
	}
	if !c[5].Is(ber.ClassUniversal, false, ber.TagBoolean) {
		return nil, ErrProtocol
	}
	if s.TypesOnly, err = ber.Bool(c[5]); err != nil {
		return nil, ErrProtocol
	}
	s.Filter = c[6]
	if !c[7].Is(ber.ClassUniversal, true, ber.TagSequence) || len(c[7].Children) > MaxAttrs {
		return nil, ErrProtocol
	}
	for _, a := range c[7].Children {
		if !a.Is(ber.ClassUniversal, false, ber.TagOctetString) {
			return nil, ErrProtocol
		}
		n, err := str(a, MaxAttrNameLen)
		if err != nil {
			return nil, err
		}
		s.Attrs = append(s.Attrs, n)
	}
	return s, nil
}

// ---- responses ----

func envelope(id int64, op []byte, controls ...[]byte) []byte {
	if len(controls) > 0 {
		return ber.Seq(ber.Integer(id), op, ber.Cons(ber.TagByte(ber.ClassContext, true, 0), controls...))
	}
	return ber.Seq(ber.Integer(id), op)
}

func result(app int, code int, diag string) []byte {
	return ber.Cons(ber.TagByte(ber.ClassApplication, true, app),
		ber.Enum(int64(code)), ber.Octets(""), ber.Octets(diag))
}

// BindResponse encodes a BindResponse.
func BindResponse(id int64, code int, diag string) []byte {
	return envelope(id, result(AppBindResponse, code, diag))
}

// SearchDone encodes a SearchResultDone with optional controls.
func SearchDone(id int64, code int, diag string, controls ...[]byte) []byte {
	return envelope(id, result(AppSearchDone, code, diag), controls...)
}

// Result encodes a generic LDAPResult-shaped response for the given
// response application tag.
func Result(id int64, app int, code int, diag string) []byte {
	return envelope(id, result(app, code, diag))
}

// ResponseTag maps a request application tag to its response tag, or -1
// when the request has no response.
func ResponseTag(req int) int {
	switch req {
	case AppBindRequest:
		return AppBindResponse
	case AppSearchRequest:
		return AppSearchDone
	case AppModifyRequest:
		return 7
	case AppAddRequest:
		return 9
	case AppDelRequest:
		return 11
	case AppModDNRequest:
		return 13
	case AppCompareRequest:
		return 15
	case AppExtendedRequest:
		return AppExtendedResp
	}
	return -1
}

// Attribute is one attribute of a search entry.
type Attribute struct {
	Name   string
	Values []string
}

// SearchEntry encodes a SearchResultEntry.
func SearchEntry(id int64, dn string, attrs []Attribute, typesOnly bool) []byte {
	parts := make([][]byte, 0, len(attrs))
	for _, a := range attrs {
		vals := make([][]byte, 0, len(a.Values))
		if !typesOnly {
			for _, v := range a.Values {
				vals = append(vals, ber.Octets(v))
			}
		}
		parts = append(parts, ber.Seq(ber.Octets(a.Name), ber.Set(vals...)))
	}
	op := ber.Cons(ber.TagByte(ber.ClassApplication, true, AppSearchEntry), ber.Octets(dn), ber.Seq(parts...))
	return envelope(id, op)
}

// PagedControl encodes a paged-results response control with an empty
// cookie (no further pages are ever offered).
func PagedControl() []byte {
	val := ber.Seq(ber.Integer(0), ber.Octets(""))
	return ber.Seq(ber.Octets(OIDPagedResults), ber.Prim(0x04, val))
}

// ExtendedResponse encodes an ExtendedResponse without a response name.
func ExtendedResponse(id int64, code int, diag string) []byte {
	return envelope(id, result(AppExtendedResp, code, diag))
}

// NoticeOfDisconnection encodes the unsolicited notification sent before
// the server closes a connection (message ID 0).
func NoticeOfDisconnection(code int, diag string) []byte {
	op := ber.Cons(ber.TagByte(ber.ClassApplication, true, AppExtendedResp),
		ber.Enum(int64(code)), ber.Octets(""), ber.Octets(diag),
		ber.Prim(ber.TagByte(ber.ClassContext, false, 10), []byte(OIDNoticeOfDisc)))
	return envelope(0, op)
}
