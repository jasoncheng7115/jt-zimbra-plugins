// Package push implements the authentication of the internal push channel
// (SPEC 3.3): mutual TLS with pinned certificates, an Ed25519 signature over
// every request, strictly increasing sequence numbers and a time window.
//
// Request headers:
//
//	X-JtDir-Proto  protocol version (1)
//	X-JtDir-Kind   config | snapshot | credentials | cert | pair | unblock | suspend | pull
//	X-JtDir-Seq    decimal, strictly increasing per channel
//	X-JtDir-Time   unix seconds
//	X-JtDir-Key    key id: first 16 hex digits of SHA-256(public key)
//	X-JtDir-Sig    base64 Ed25519 signature over SigningString(...)
//
// The body is JSON, optionally gzip-compressed (Content-Encoding: gzip).
package push

import (
	"crypto/ed25519"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"fmt"
	"strconv"
	"strings"
)

// Proto is the current protocol version. The receiver accepts Proto and
// Proto-1 once a second version exists (SPEC 13).
const Proto = 1

// MaxSkewSec is the allowed clock difference (SPEC 3.3).
const MaxSkewSec = 600

// Pairing is the trust state: which signing keys and client certificates
// the gateway accepts. At most two of each, for rotation (SPEC 15).
type Pairing struct {
	SignKeys   []string `json:"sign_keys"`   // base64 Ed25519 public keys
	ClientPins []string `json:"client_pins"` // hex SHA-256 of client certificate DER
}

// Validate checks the pairing content.
func (p *Pairing) Validate() error {
	if len(p.SignKeys) < 1 || len(p.SignKeys) > 2 || len(p.ClientPins) < 1 || len(p.ClientPins) > 2 {
		return errors.New("pairing: need 1-2 signing keys and 1-2 client pins")
	}
	for _, k := range p.SignKeys {
		b, err := base64.StdEncoding.DecodeString(k)
		if err != nil || len(b) != ed25519.PublicKeySize {
			return errors.New("pairing: bad signing key")
		}
	}
	for i, pin := range p.ClientPins {
		pin = strings.ToLower(pin)
		b, err := hex.DecodeString(pin)
		if err != nil || len(b) != 32 {
			return errors.New("pairing: bad client pin")
		}
		p.ClientPins[i] = pin
	}
	return nil
}

// KeyID returns the id of a public key.
func KeyID(pub []byte) string {
	h := sha256.Sum256(pub)
	return hex.EncodeToString(h[:8])
}

// Key returns the public key with the given id, or nil.
func (p *Pairing) Key(id string) ed25519.PublicKey {
	for _, k := range p.SignKeys {
		b, err := base64.StdEncoding.DecodeString(k)
		if err != nil || len(b) != ed25519.PublicKeySize {
			continue
		}
		if KeyID(b) == id {
			return ed25519.PublicKey(b)
		}
	}
	return nil
}

// PinOK reports whether the client certificate is pinned.
func (p *Pairing) PinOK(cert *x509.Certificate) bool {
	h := sha256.Sum256(cert.Raw)
	got := hex.EncodeToString(h[:])
	for _, pin := range p.ClientPins {
		if pin == got {
			return true
		}
	}
	return false
}

// Header carries the parsed signed headers.
type Header struct {
	Proto int
	Kind  string
	Seq   int64
	Time  int64
	KeyID string
	Sig   []byte
}

// Kinds accepted on each path.
var pushKinds = map[string]bool{"config": true, "snapshot": true, "credentials": true, "cert": true, "pair": true, "unblock": true, "suspend": true}

// Channel returns the sequence channel of a kind.
func Channel(kind string) string {
	if kind == "pull" {
		return "pull"
	}
	return "push"
}

// ParseHeader reads the signed headers. get returns a header value.
func ParseHeader(get func(string) string, path string) (*Header, error) {
	h := &Header{}
	var err error
	if h.Proto, err = strconv.Atoi(get("X-JtDir-Proto")); err != nil {
		return nil, errors.New("bad_proto")
	}
	if h.Proto != Proto {
		return nil, errors.New("unsupported_proto")
	}
	h.Kind = get("X-JtDir-Kind")
	switch path {
	case "/v1/push":
		if !pushKinds[h.Kind] {
			return nil, errors.New("bad_kind")
		}
	case "/v1/pull":
		if h.Kind != "pull" {
			return nil, errors.New("bad_kind")
		}
	default:
		return nil, errors.New("bad_path")
	}
	if h.Seq, err = strconv.ParseInt(get("X-JtDir-Seq"), 10, 64); err != nil || h.Seq <= 0 {
		return nil, errors.New("bad_seq")
	}
	if h.Time, err = strconv.ParseInt(get("X-JtDir-Time"), 10, 64); err != nil {
		return nil, errors.New("bad_time")
	}
	h.KeyID = get("X-JtDir-Key")
	if len(h.KeyID) != 16 {
		return nil, errors.New("bad_key")
	}
	if h.Sig, err = base64.StdEncoding.DecodeString(get("X-JtDir-Sig")); err != nil || len(h.Sig) != ed25519.SignatureSize {
		return nil, errors.New("bad_signature")
	}
	return h, nil
}

// SigningString is the exact byte string that is signed.
func SigningString(method, path string, proto int, kind string, seq, ts int64, body []byte) []byte {
	sum := sha256.Sum256(body)
	return []byte(fmt.Sprintf("jt-zbr-dir/%d\n%s\n%s\n%s\n%d\n%d\n%s", proto, method, path, kind, seq, ts, hex.EncodeToString(sum[:])))
}

// VerifySig checks the signature of a request whose raw (wire) body is body.
func VerifySig(p *Pairing, h *Header, method, path string, body []byte) error {
	k := p.Key(h.KeyID)
	if k == nil {
		return errors.New("unknown_key")
	}
	if !ed25519.Verify(k, SigningString(method, path, h.Proto, h.Kind, h.Seq, h.Time, body), h.Sig) {
		return errors.New("bad_signature")
	}
	return nil
}

// Sign produces the headers for a request (used by tests and the test
// pusher; the Zimbra extension implements the same in Java).
func Sign(priv ed25519.PrivateKey, method, path, kind string, seq, ts int64, body []byte) map[string]string {
	pub := priv.Public().(ed25519.PublicKey)
	sig := ed25519.Sign(priv, SigningString(method, path, Proto, kind, seq, ts, body))
	return map[string]string{
		"X-JtDir-Proto": strconv.Itoa(Proto),
		"X-JtDir-Kind":  kind,
		"X-JtDir-Seq":   strconv.FormatInt(seq, 10),
		"X-JtDir-Time":  strconv.FormatInt(ts, 10),
		"X-JtDir-Key":   KeyID(pub),
		"X-JtDir-Sig":   base64.StdEncoding.EncodeToString(sig),
	}
}
