package config

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func load(t *testing.T, body string) error {
	p := filepath.Join(t.TempDir(), "gw.json")
	if err := os.WriteFile(p, []byte(body), 0o600); err != nil {
		t.Fatal(err)
	}
	_, err := Load(p)
	return err
}

// The push channel never listens on all interfaces, whatever the spelling, and the address ranges trusted for
// pushes and PROXY headers cannot be wide open.
func TestPushListenAndRanges(t *testing.T) {
	base := `{"push_listen": %q, "push_allow": [%q], "data_dir": "/var/lib/x"}`
	ok := func(listen, allow string) error {
		return load(t, strings.Replace(strings.Replace(base, "%q", `"`+listen+`"`, 1), "%q", `"`+allow+`"`, 1))
	}
	for _, l := range []string{"0.0.0.0:8636", "[::]:8636", "[0::]:8636", "[::0:0]:8636", "[0000::]:8636", ":8636", "gw.example:8636"} {
		if err := ok(l, "192.0.2.10/32"); err == nil {
			t.Errorf("push_listen %q accepted", l)
		}
	}
	if err := ok("192.0.2.5:8636", "192.0.2.10/32"); err != nil {
		t.Errorf("a normal internal address refused: %v", err)
	}
	for _, a := range []string{"0.0.0.0/0", "192.0.2.0/7", "::/0", "2001:db8::/31"} {
		if err := ok("192.0.2.5:8636", a); err == nil {
			t.Errorf("push_allow %q accepted", a)
		}
	}
}

// 0.1.1: without ldaps_listen the gateway listens on 50636 (no CAP_NET_BIND_SERVICE needed); a listed port is kept.
func TestDefaultLDAPSPort(t *testing.T) {
	c, err := Parse([]byte(`{"push_listen": "192.0.2.5:8636", "push_allow": ["192.0.2.10/32"], "data_dir": "/var/lib/x"}`))
	if err != nil || len(c.LDAPSListen) != 1 || c.LDAPSListen[0] != ":50636" {
		t.Fatalf("default ldaps_listen %v %v", c, err)
	}
	c, err = Parse([]byte(`{"ldaps_listen": [":636"], "push_listen": "192.0.2.5:8636", "push_allow": ["192.0.2.10/32"], "data_dir": "/var/lib/x"}`))
	if err != nil || len(c.LDAPSListen) != 1 || c.LDAPSListen[0] != ":636" {
		t.Fatalf("listed ldaps_listen not kept %v %v", c, err)
	}
}
