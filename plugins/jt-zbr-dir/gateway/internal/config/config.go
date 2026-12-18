// Package config reads the gateway's local bootstrap file. Everything else
// (policy, directory content, credentials) arrives through the push channel.
package config

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"os"
	"path/filepath"
	"strings"
)

// DefaultPath is where the installer writes the bootstrap file.
const DefaultPath = "/etc/jt-zbr-dir-gw/gw.json"

// Bootstrap is the local configuration.
type Bootstrap struct {
	LDAPSListen []string `json:"ldaps_listen"` // e.g. [":50636"] (the default)
	PushListen  string   `json:"push_listen"`  // e.g. "192.0.2.5:8636" or "127.0.0.1:8636"
	PushAllow   []string `json:"push_allow"`   // source prefixes allowed to reach the push listener
	DataDir     string   `json:"data_dir"`
	ProxyFrom   []string `json:"proxy_from,omitempty"` // proxies allowed to send PROXY v2
	HashWorkers int      `json:"hash_workers,omitempty"`

	PushAllowP []netip.Prefix `json:"-"`
	ProxyFromP []netip.Prefix `json:"-"`
}

func prefixes(xs []string) ([]netip.Prefix, error) {
	var out []netip.Prefix
	for _, x := range xs {
		p, err := netip.ParsePrefix(x)
		if err != nil {
			a, err2 := netip.ParseAddr(x)
			if err2 != nil {
				return nil, fmt.Errorf("bad address %q", x)
			}
			p = netip.PrefixFrom(a, a.BitLen())
		}
		// Very wide ranges would let almost anyone claim any source address
		// (PROXY header) or push: at least /8 for IPv4 and /32 for IPv6.
		if (p.Addr().Is4() && p.Bits() < 8) || (!p.Addr().Is4() && p.Bits() < 32) {
			return nil, fmt.Errorf("range %q is too wide", x)
		}
		out = append(out, p.Masked())
	}
	return out, nil
}

// Load reads and validates the bootstrap file. Unknown keys are errors so a
// typo never silently falls back to a default.
func Load(path string) (*Bootstrap, error) {
	b, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	return Parse(b)
}

// Parse validates bootstrap JSON.
func Parse(b []byte) (*Bootstrap, error) {
	d := json.NewDecoder(bytes.NewReader(b))
	d.DisallowUnknownFields()
	var c Bootstrap
	if err := d.Decode(&c); err != nil {
		return nil, fmt.Errorf("config: %w", err)
	}
	if len(c.LDAPSListen) == 0 {
		c.LDAPSListen = []string{":50636"} // 0.1.1: was ":636"; above 1024, so no CAP_NET_BIND_SERVICE is needed
	}
	if c.PushListen == "" {
		return nil, errors.New("config: push_listen is required (bind it to the internal side only)")
	}
	if h, _, err := net.SplitHostPort(c.PushListen); err != nil {
		return nil, fmt.Errorf("config: push_listen: %w", err)
	} else if a, err := netip.ParseAddr(strings.Trim(h, "[]")); err != nil || a.Unmap().IsUnspecified() {
		// Never all interfaces (in any spelling: 0.0.0.0, ::, [0::], ...): the push channel belongs on the internal side.
		return nil, errors.New("config: push_listen must be one internal address, not all interfaces or a name")
	}
	if c.DataDir == "" {
		c.DataDir = "/var/lib/jt-zbr-dir-gw"
	}
	if !filepath.IsAbs(c.DataDir) {
		return nil, errors.New("config: data_dir must be absolute")
	}
	var err error
	if c.PushAllowP, err = prefixes(c.PushAllow); err != nil {
		return nil, fmt.Errorf("config: push_allow: %w", err)
	}
	if len(c.PushAllowP) == 0 {
		return nil, errors.New("config: push_allow must list the Zimbra push server address")
	}
	if c.ProxyFromP, err = prefixes(c.ProxyFrom); err != nil {
		return nil, fmt.Errorf("config: proxy_from: %w", err)
	}
	if c.HashWorkers < 0 || c.HashWorkers > 64 {
		return nil, errors.New("config: hash_workers out of range")
	}
	return &c, nil
}
