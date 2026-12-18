// Package ldaptest is a minimal LDAP client for tests: it builds raw
// requests (including malformed ones) and reads raw responses.
package ldaptest

import (
	"crypto/tls"
	"errors"
	"net"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ber"
)

// Client is one test connection.
type Client struct {
	C   net.Conn
	id  int64
	Max int
}

// Dial connects with TLS, skipping verification (test certificates).
func Dial(addr string) (*Client, error) {
	c, err := tls.DialWithDialer(&net.Dialer{Timeout: 5 * time.Second}, "tcp", addr, &tls.Config{InsecureSkipVerify: true}) //nolint:gosec // test only
	if err != nil {
		return nil, err
	}
	return &Client{C: c, Max: 1 << 20}, nil
}

// Close closes the connection.
func (c *Client) Close() { c.C.Close() }

func (c *Client) next() int64 { c.id++; return c.id }

// Send writes raw bytes.
func (c *Client) Send(b []byte) error {
	_ = c.C.SetWriteDeadline(time.Now().Add(5 * time.Second))
	_, err := c.C.Write(b)
	return err
}

// Read reads one response message.
func (c *Client) Read() (*ber.Packet, error) {
	_ = c.C.SetReadDeadline(time.Now().Add(10 * time.Second))
	raw, err := ber.ReadMessage(c.C, c.Max)
	if err != nil {
		return nil, err
	}
	return ber.Parse(raw, ber.Limits{MaxDepth: 32, MaxElements: 1 << 20})
}

// Msg wraps an op into an LDAPMessage with a new id.
func (c *Client) Msg(op []byte, controls ...[]byte) ([]byte, int64) {
	id := c.next()
	if len(controls) > 0 {
		return ber.Seq(ber.Integer(id), op, ber.Cons(0xa0, controls...)), id
	}
	return ber.Seq(ber.Integer(id), op), id
}

// BindOp builds a simple BindRequest.
func BindOp(name, pw string) []byte {
	return ber.Cons(0x60, ber.Integer(3), ber.Octets(name), ber.Prim(0x80, []byte(pw)))
}

// SASLBindOp builds a SASL BindRequest.
func SASLBindOp(name string) []byte {
	return ber.Cons(0x60, ber.Integer(3), ber.Octets(name), ber.Cons(0xa3, ber.Octets("PLAIN")))
}

// SearchOp builds a SearchRequest with an encoded filter.
func SearchOp(base string, scope int64, size int64, filter []byte, attrs ...string) []byte {
	as := make([][]byte, 0, len(attrs))
	for _, a := range attrs {
		as = append(as, ber.Octets(a))
	}
	return ber.Cons(0x63, ber.Octets(base), ber.Enum(scope), ber.Enum(0), ber.Integer(size), ber.Integer(0), ber.Boolean(false), filter, ber.Seq(as...))
}

// Filter helpers.
func Eq(attr, v string) []byte  { return ber.Cons(0xa3, ber.Octets(attr), ber.Octets(v)) }
func Pres(attr string) []byte   { return ber.Prim(0x87, []byte(attr)) }
func And(fs ...[]byte) []byte   { return ber.Cons(0xa0, fs...) }
func Or(fs ...[]byte) []byte    { return ber.Cons(0xa1, fs...) }
func Not(f []byte) []byte       { return ber.Cons(0xa2, f) }
func Approx(a, v string) []byte { return ber.Cons(0xa8, ber.Octets(a), ber.Octets(v)) }

// Sub builds a substring filter: initial*any...*final ("" parts omitted).
func Sub(attr, initial string, any []string, final string) []byte {
	var parts [][]byte
	if initial != "" {
		parts = append(parts, ber.Prim(0x80, []byte(initial)))
	}
	for _, a := range any {
		parts = append(parts, ber.Prim(0x81, []byte(a)))
	}
	if final != "" {
		parts = append(parts, ber.Prim(0x82, []byte(final)))
	}
	return ber.Cons(0xa4, ber.Octets(attr), ber.Seq(parts...))
}

// Result returns the result code of an LDAPResult-shaped response.
func Result(p *ber.Packet) (app int, code int64, err error) {
	if p == nil || len(p.Children) < 2 {
		return 0, 0, errors.New("bad response")
	}
	op := p.Children[1]
	if len(op.Children) < 1 {
		return op.Tag, 0, errors.New("no result")
	}
	v, err := ber.Int(op.Children[0])
	return op.Tag, v, err
}

// Bind sends a bind and returns the result code.
func (c *Client) Bind(name, pw string) (int64, error) {
	m, _ := c.Msg(BindOp(name, pw))
	if err := c.Send(m); err != nil {
		return 0, err
	}
	p, err := c.Read()
	if err != nil {
		return 0, err
	}
	_, code, err := Result(p)
	return code, err
}

// Entry is a decoded search entry.
type Entry struct {
	DN    string
	Attrs map[string][]string
}

// Search sends a search and collects entries until SearchResultDone.
func (c *Client) Search(op []byte, controls ...[]byte) ([]Entry, int64, error) {
	m, _ := c.Msg(op, controls...)
	if err := c.Send(m); err != nil {
		return nil, 0, err
	}
	var out []Entry
	for {
		p, err := c.Read()
		if err != nil {
			return out, 0, err
		}
		op := p.Children[1]
		switch op.Tag {
		case 4:
			e := Entry{DN: string(op.Children[0].Value), Attrs: map[string][]string{}}
			for _, a := range op.Children[1].Children {
				name := string(a.Children[0].Value)
				for _, v := range a.Children[1].Children {
					e.Attrs[name] = append(e.Attrs[name], string(v.Value))
				}
				if len(a.Children[1].Children) == 0 {
					e.Attrs[name] = nil
				}
			}
			out = append(out, e)
		case 5:
			v, err := ber.Int(op.Children[0])
			return out, v, err
		default:
			_, code, _ := Result(p)
			return out, code, errors.New("unexpected response")
		}
	}
}
