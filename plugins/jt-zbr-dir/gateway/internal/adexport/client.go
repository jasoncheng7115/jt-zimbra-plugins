// Package adexport reads the OU tree and people from Active Directory
// (read-only, LDAPS) and sends a signed snapshot to the Zimbra side
// (SPEC 3.1 source two, 3.1.1). Linux version of jt-zbr-dir-adexport.
package adexport

import (
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/hex"
	"errors"
	"fmt"
	"net"
	neturl "net/url"
	"strings"
	"time"
	"unicode"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ber"
)

// Conn is a minimal LDAP client: simple bind and paged search over TLS.
type Conn struct {
	c        net.Conn
	id       int64
	deadline time.Time // whole-run deadline (zero: none)
	bytes    int64     // response bytes read so far
}

// RunDeadline and MaxRunBytes bound one export run.
const (
	RunDeadline = 15 * time.Minute
	MaxRunBytes = 512 << 20
)

// MaxResponse caps one response message from the directory.
const MaxResponse = 4 << 20

// TLSConfig builds the client TLS settings: system or given CA, or a pinned
// certificate (SHA-256 of the leaf, hex) when the server uses a private CA.
func TLSConfig(host, caFile, pin string, caPEM []byte) (*tls.Config, error) {
	cfg := &tls.Config{MinVersion: tls.VersionTLS12, ServerName: host}
	if len(caPEM) > 0 {
		pool := x509.NewCertPool()
		if !pool.AppendCertsFromPEM(caPEM) {
			return nil, fmt.Errorf("no certificates in %s", caFile)
		}
		cfg.RootCAs = pool
	}
	if pin != "" {
		pin = strings.ToLower(strings.ReplaceAll(pin, ":", ""))
		cfg.InsecureSkipVerify = true //nolint:gosec // replaced by the pin check below
		cfg.VerifyConnection = func(cs tls.ConnectionState) error {
			if len(cs.PeerCertificates) == 0 {
				return errors.New("no server certificate")
			}
			h := sha256.Sum256(cs.PeerCertificates[0].Raw)
			if hex.EncodeToString(h[:]) != pin {
				return errors.New("server certificate does not match the pin")
			}
			return nil
		}
	}
	return cfg, nil
}

// MaxValueBytes is the most kept of one attribute value (the export later keeps at most 256 characters).
const MaxValueBytes = 2048

// MaxValuesPerEntry is the most attribute values kept of one entry.
const MaxValuesPerEntry = 64

// MaxDNBytes is the longest entry name kept; longer entries are left out.
const MaxDNBytes = 2048

// Dial connects to an ldaps:// URL. Plain ldap:// is refused.
func Dial(url string, cfg *tls.Config) (*Conn, error) {
	if !strings.HasPrefix(url, "ldaps://") {
		return nil, errors.New("only ldaps:// is supported")
	}
	u, err := neturl.Parse(url)
	if err != nil || u.Hostname() == "" {
		return nil, errors.New("bad ldap_url")
	}
	port := u.Port()
	if port == "" {
		port = "636"
	}
	hostport := net.JoinHostPort(u.Hostname(), port)
	c, err := tls.DialWithDialer(&net.Dialer{Timeout: 15 * time.Second}, "tcp", hostport, cfg)
	if err != nil {
		// The error can carry names from the server's certificate: never pass them on raw.
		return nil, errors.New(sanitize(err.Error()))
	}
	return &Conn{c: c, deadline: time.Now().Add(RunDeadline)}, nil
}

// Close ends the session.
func (c *Conn) Close() {
	c.id++
	_ = c.send(ber.Seq(ber.Integer(c.id), ber.Prim(0x42, nil)))
	c.c.Close()
}

func (c *Conn) send(b []byte) error {
	_ = c.c.SetWriteDeadline(time.Now().Add(30 * time.Second))
	_, err := c.c.Write(b)
	return err
}

func (c *Conn) read() (*ber.Packet, error) {
	dl := time.Now().Add(120 * time.Second)
	if !c.deadline.IsZero() && c.deadline.Before(dl) {
		dl = c.deadline
	}
	_ = c.c.SetReadDeadline(dl)
	raw, err := ber.ReadMessage(c.c, MaxResponse)
	if err != nil {
		return nil, err
	}
	c.bytes += int64(len(raw))
	if c.bytes > MaxRunBytes {
		return nil, errors.New("directory responses too large")
	}
	p, err := ber.Parse(raw, ber.Limits{MaxDepth: 16, MaxElements: 200000})
	if err != nil {
		return nil, err
	}
	if len(p.Children) < 2 {
		return nil, errors.New("bad response")
	}
	if id, err := ber.Int(p.Children[0]); err != nil || id != c.id || p.Children[1].Class != ber.ClassApplication {
		return nil, errors.New("unexpected response")
	}
	return p, nil
}

func resultCode(op *ber.Packet) (int64, string) {
	if len(op.Children) < 3 {
		return -1, ""
	}
	code, _ := ber.Int(op.Children[0])
	return code, string(op.Children[2].Value)
}

// Bind performs a simple bind.
func (c *Conn) Bind(dn, pw string) error {
	if pw == "" {
		return errors.New("empty password")
	}
	c.id++
	if err := c.send(ber.Seq(ber.Integer(c.id), ber.Cons(0x60, ber.Integer(3), ber.Octets(dn), ber.Prim(0x80, []byte(pw))))); err != nil {
		return err
	}
	p, err := c.read()
	if err != nil {
		return err
	}
	if code, msg := resultCode(p.Children[1]); code != 0 {
		return fmt.Errorf("bind failed: result %d %s", code, sanitize(msg))
	}
	return nil
}

func sanitize(s string) string {
	var b strings.Builder
	for _, r := range s {
		if r < 0x20 || (r >= 0x7f && r <= 0x9f) || unicode.In(r, unicode.Cf, unicode.Zl, unicode.Zp) {
			continue
		}
		b.WriteRune(r)
		if b.Len() > 200 {
			break
		}
	}
	return b.String()
}

// Entry is one search result.
type Entry struct {
	DN    string
	Attrs map[string][][]byte // lower-case attribute names
}

// First returns the first value of an attribute as a string.
func (e *Entry) First(a string) string {
	v := e.Attrs[strings.ToLower(a)]
	if len(v) == 0 {
		return ""
	}
	return string(v[0])
}

// Filter helpers (BER encoded).
func FEq(attr, v string) []byte { return ber.Cons(0xa3, ber.Octets(attr), ber.Octets(v)) }
func FPres(attr string) []byte  { return ber.Prim(0x87, []byte(attr)) }
func FAnd(fs ...[]byte) []byte  { return ber.Cons(0xa0, fs...) }
func FOr(fs ...[]byte) []byte   { return ber.Cons(0xa1, fs...) }
func FNot(f []byte) []byte      { return ber.Cons(0xa2, f) }

// Search scopes.
const (
	ScopeBase    = 0
	ScopeSubtree = 2
)

const oidPaged = "1.2.840.113556.1.4.319"

// Search runs a subtree search with paged results.
func (c *Conn) Search(base string, filter []byte, attrs []string, max int) ([]*Entry, error) {
	return c.SearchScope(base, ScopeSubtree, filter, attrs, max)
}

// SearchScope runs a search with the given scope (ScopeBase or ScopeSubtree) and paged results.
func (c *Conn) SearchScope(base string, scope int64, filter []byte, attrs []string, max int) ([]*Entry, error) {
	var out []*Entry
	want := map[string]bool{}
	for _, a := range attrs {
		want[strings.ToLower(a)] = true
	}
	cookie := []byte{}
	as := make([][]byte, 0, len(attrs))
	for _, a := range attrs {
		as = append(as, ber.Octets(a))
	}
	for page := 0; page < 10000; page++ {
		c.id++
		ctl := ber.Seq(ber.Octets(oidPaged), ber.Boolean(true), ber.Prim(0x04, ber.Seq(ber.Integer(500), ber.Prim(0x04, cookie))))
		req := ber.Cons(0x63, ber.Octets(base), ber.Enum(scope), ber.Enum(0), ber.Integer(0), ber.Integer(0), ber.Boolean(false), filter, ber.Seq(as...))
		if err := c.send(ber.Seq(ber.Integer(c.id), req, ber.Cons(0xa0, ctl))); err != nil {
			return nil, err
		}
		cookie = nil
		for {
			p, err := c.read()
			if err != nil {
				return nil, err
			}
			op := p.Children[1]
			switch op.Tag {
			case 4: // entry
				if len(op.Children) != 2 {
					return nil, errors.New("bad entry")
				}
				if len(op.Children[0].Value) > MaxDNBytes {
					continue // a hostile directory cannot fill memory with huge names (the entry is left out)
				}
				e := &Entry{DN: string(op.Children[0].Value), Attrs: map[string][][]byte{}}
				nvals := 0 // all kept values of this entry (memory: per-value overhead, not only bytes)
				for _, a := range op.Children[1].Children {
					if len(a.Children) != 2 {
						continue
					}
					name := strings.ToLower(string(a.Children[0].Value))
					if !want[name] {
						continue // keep only what was asked for
					}
					for _, v := range a.Children[1].Children {
						if len(e.Attrs[name]) < 16 && nvals < MaxValuesPerEntry {
							nvals++
							val := v.Value
							if len(val) > MaxValueBytes {
								val = val[:MaxValueBytes] // a hostile directory cannot fill memory with huge values
							}
							e.Attrs[name] = append(e.Attrs[name], append([]byte(nil), val...)) // copy: do not pin the message
						}
					}
				}
				out = append(out, e)
				if len(out) > max {
					return nil, fmt.Errorf("more than %d results", max)
				}
			case 19: // referral: ignored (search the configured DC only)
			case 5: // done
				if code, msg := resultCode(op); code != 0 {
					return nil, fmt.Errorf("search %s failed: result %d %s", sanitize(base), code, sanitize(msg))
				}
				if len(p.Children) == 3 {
					for _, ctl := range p.Children[2].Children {
						if len(ctl.Children) >= 2 && string(ctl.Children[0].Value) == oidPaged {
							v := ctl.Children[len(ctl.Children)-1].Value
							if pp, err := ber.Parse(v, ber.Limits{MaxDepth: 3, MaxElements: 8}); err == nil && len(pp.Children) == 2 {
								cookie = pp.Children[1].Value
							}
						}
					}
				}
				if len(cookie) == 0 {
					return out, nil
				}
				goto next
			default:
				return nil, fmt.Errorf("unexpected response %d", op.Tag)
			}
		}
	next:
	}
	return nil, errors.New("too many pages")
}
