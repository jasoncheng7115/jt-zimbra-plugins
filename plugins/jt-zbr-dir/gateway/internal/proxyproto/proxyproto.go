// Package proxyproto reads a PROXY protocol v2 header (binary form only).
// The server calls it only for connections from registered proxy addresses
// (SPEC 4.2); from anyone else a PROXY header simply fails the TLS
// handshake.
package proxyproto

import (
	"bytes"
	"encoding/binary"
	"errors"
	"io"
	"net/netip"
)

var sig = []byte{0x0D, 0x0A, 0x0D, 0x0A, 0x00, 0x0D, 0x0A, 0x51, 0x55, 0x49, 0x54, 0x0A}

// ErrBad is returned for any malformed header.
var ErrBad = errors.New("proxyproto: bad header")

// Read consumes the header from r and returns the original source address.
// ok is false for a LOCAL command (health checks), in which case the
// connection's own address should be used.
func Read(r io.Reader) (src netip.Addr, ok bool, err error) {
	var h [16]byte
	if _, err := io.ReadFull(r, h[:]); err != nil {
		return netip.Addr{}, false, err
	}
	if !bytes.Equal(h[:12], sig) {
		return netip.Addr{}, false, ErrBad
	}
	if h[12]>>4 != 2 {
		return netip.Addr{}, false, ErrBad
	}
	cmd := h[12] & 0x0f
	fam := h[13]
	n := int(binary.BigEndian.Uint16(h[14:16]))
	if n > 512 {
		return netip.Addr{}, false, ErrBad
	}
	body := make([]byte, n)
	if _, err := io.ReadFull(r, body); err != nil {
		return netip.Addr{}, false, err
	}
	switch cmd {
	case 0: // LOCAL
		return netip.Addr{}, false, nil
	case 1: // PROXY
	default:
		return netip.Addr{}, false, ErrBad
	}
	switch fam {
	case 0x11: // TCP over IPv4
		if n < 12 {
			return netip.Addr{}, false, ErrBad
		}
		a, _ := netip.AddrFromSlice(body[0:4])
		return a, true, nil
	case 0x21: // TCP over IPv6
		if n < 36 {
			return netip.Addr{}, false, ErrBad
		}
		a, _ := netip.AddrFromSlice(body[0:16])
		return a.Unmap(), true, nil
	}
	return netip.Addr{}, false, ErrBad
}
