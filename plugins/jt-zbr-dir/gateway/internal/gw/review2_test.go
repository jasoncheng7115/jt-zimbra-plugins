package gw

import (
	"crypto/tls"
	"encoding/binary"
	"fmt"
	"net"
	"net/netip"
	"strings"
	"testing"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldap"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldaptest"
)

// Regression tests for the second security review of the gateway.

func proxyHeader(src string) []byte {
	a := netip.MustParseAddr(src)
	h := []byte{0x0D, 0x0A, 0x0D, 0x0A, 0x00, 0x0D, 0x0A, 0x51, 0x55, 0x49, 0x54, 0x0A, 0x21}
	var body []byte
	if a.Is4() {
		h = append(h, 0x11)
		b := a.As4()
		body = append(append(body, b[:]...), 127, 0, 0, 1, 0x30, 0x39, 0x02, 0x7c)
	} else {
		h = append(h, 0x21)
		b := a.As16()
		d := netip.MustParseAddr("::1").As16()
		body = append(append(append(body, b[:]...), d[:]...), 0x30, 0x39, 0x02, 0x7c)
	}
	l := make([]byte, 2)
	binary.BigEndian.PutUint16(l, uint16(len(body)))
	return append(append(h, l...), body...)
}

func dialFrom(t *testing.T, addr, src string) (*ldaptest.Client, error) {
	t.Helper()
	nc, err := net.DialTimeout("tcp", addr, 5*time.Second)
	if err != nil {
		return nil, err
	}
	if _, err := nc.Write(proxyHeader(src)); err != nil {
		nc.Close()
		return nil, err
	}
	tc := tls.Client(nc, &tls.Config{InsecureSkipVerify: true}) //nolint:gosec // test
	_ = nc.SetDeadline(time.Now().Add(5 * time.Second))
	if err := tc.Handshake(); err != nil {
		nc.Close()
		return nil, err
	}
	_ = nc.SetDeadline(time.Time{})
	c := &ldaptest.Client{C: tc, Max: 1 << 20}
	t.Cleanup(c.Close)
	return c, nil
}

// Test source addresses come only from the documentation ranges. IPv4 has three /24s (docNet24);
// a test that needs more wide networks uses IPv6 2001:db8::/32, where the /48 plays the part of an
// IPv4 /24 (auth.Net48) and the /64 the part of an IPv4 /32 (auth.Net).
var docNet24 = [3]string{"192.0.2", "198.51.100", "203.0.113"}

// wide48 returns the n-th test /48 ("2001:db8:<n hex>", n < 65536).
func wide48(n int) string { return fmt.Sprintf("2001:db8:%x", n) }

// hostIn returns host h of a test wide network: "<IPv4 /24>.h", or for an IPv6 /48 the h-th /64 of it.
func hostIn(wide string, h int) string {
	if strings.Contains(wide, ":") {
		return fmt.Sprintf("%s:%x::1", wide, h)
	}
	return fmt.Sprintf("%s.%d", wide, h)
}

// alive reports whether the server answers a root DSE read on c.
func alive(c *ldaptest.Client) bool {
	_, code, err := c.Search(ldaptest.SearchOp("", 0, 0, ldaptest.Pres("objectClass")))
	return err == nil && code == 0
}

// H1: a flood of unsigned connections from a few networks cannot keep a
// client from another network out.
func TestReview2UnboundEviction(t *testing.T) {
	e := newEnvOpt(t, true)
	e.seed()
	code, m := e.post("/v1/push", "config", map[string]any{"domains": []string{"example.com", "example.org"}, "max_conns": 20,
		"max_conns_per_ip": 100}, pushOpt{})
	mustOK(t, code, m)
	held := 0
	for i := 0; i < 12; i++ { // 192.0.2.0/24: at most 10 unsigned
		c, err := dialFrom(t, e.ldapAddr, fmt.Sprintf("192.0.2.%d", 1+i/3))
		if err == nil && alive(c) {
			held++
		}
	}
	if held != 10 {
		t.Fatalf("attacker held %d unsigned slots, want 10 (pool of 10 full)", held)
	}
	time.Sleep(ldap.MinUnboundAge + 200*time.Millisecond) // slot holders become evictable
	v, err := dialFrom(t, e.ldapAddr, "198.51.100.9")
	if err != nil {
		t.Fatal("newcomer refused:", err)
	}
	if code, _ := v.Bind("user01@example.com", "Correct-Horse-1"); code != 0 {
		t.Fatal("newcomer could not sign in while the pool was full:", code)
	}
}

// H2: rotating /64s inside one /48 does not get past the log budget.
func TestReview2LogFloodBudget(t *testing.T) {
	e := newEnvOpt(t, true)
	e.seed()
	for i := 0; i < 40; i++ {
		c, err := dialFrom(t, e.ldapAddr, fmt.Sprintf("2001:db8:5:%x::1", i))
		if err != nil {
			continue
		}
		for j := 0; j < 5; j++ {
			c.Bind("", "")
		}
	}
	n := strings.Count(e.logs.String(), "event=auth_fail ")
	if n > 60 {
		t.Errorf("%d auth_fail lines from one /48 in a minute (budget 60)", n)
	}
}

// M1: an attacker hammering an account from one network does not keep the
// owner out when signing in from another network.
func TestReview2GateIsPerNetwork(t *testing.T) {
	e := newEnvOpt(t, true)
	e.seed()
	code, m := e.post("/v1/push", "config", map[string]any{"domains": []string{"example.com", "example.org"}, "ip_fail_limit": 1000,
		"max_conns_per_ip": 100}, pushOpt{})
	mustOK(t, code, m)
	e.app.LDAP.FailDelay = 10 * time.Millisecond
	a, _ := dialFrom(t, e.ldapAddr, "192.0.2.3")
	for i := 0; i < 8; i++ {
		a.Bind("user01@example.com", "guess")
	}
	v, _ := dialFrom(t, e.ldapAddr, "198.51.100.7")
	if code, _ := v.Bind("user01@example.com", "Correct-Horse-1"); code != 0 {
		t.Error("owner locked out by an attacker on another network:", code)
	}
}

// M3: one address cannot get its whole /24 blocked.
func TestReview2NoWideBlockFromOneAddress(t *testing.T) {
	e := newEnvOpt(t, true)
	e.seed()
	code, m := e.post("/v1/push", "config", map[string]any{"domains": []string{"example.com", "example.org"}, "ip_fail_limit": 3}, pushOpt{})
	mustOK(t, code, m)
	e.app.LDAP.FailDelay = 10 * time.Millisecond
	for k := 0; k < 3; k++ {
		c, err := dialFrom(t, e.ldapAddr, "192.0.2.4")
		if err != nil {
			continue
		}
		for i := 0; i < 10; i++ {
			c.Bind("user01@example.com", "")
		}
	}
	if b, _ := e.app.Limiter.Blocked(netip.MustParseAddr("192.0.2.77")); b {
		t.Error("a neighbour was blocked because of one address")
	}
	if b, _ := e.app.Limiter.Blocked(netip.MustParseAddr("192.0.2.4")); !b {
		t.Error("the failing address itself was not blocked")
	}
}

// M2: another tenant's OU looks exactly like a missing one, whatever the filter.
func TestReview2OUOracleFilter(t *testing.T) {
	e := newEnv(t)
	e.seed()
	c := dial(t, e.ldapAddr)
	if code, _ := c.Bind("jdoe@example.org", "Other-Domain-3"); code != 0 {
		t.Fatal("bind", code)
	}
	bad := ldaptest.Not(ldaptest.Eq("cn", "x"))
	_, rc1, _ := c.Search(ldaptest.SearchOp("ou=業務部,ou=台北,ou=people,dc=directory", 2, 0, bad))
	_, rc2, _ := c.Search(ldaptest.SearchOp("ou=不存在,ou=台北,ou=people,dc=directory", 2, 0, bad))
	if rc1 != ldap.NoSuchObject || rc2 != ldap.NoSuchObject {
		t.Error("foreign OU distinguishable:", rc1, rc2)
	}
}

// M5: rate-limited searches do not produce one log line each.
func TestReview2RejectedSearchBudget(t *testing.T) {
	e := newEnv(t)
	e.seed()
	c := dial(t, e.ldapAddr)
	c.Bind("user01@example.com", "Correct-Horse-1")
	for i := 0; i < 100; i++ {
		c.Search(ldaptest.SearchOp("ou=people,dc=directory", 2, 0, ldaptest.Eq("mail", "user03@example.com")))
	}
	if n := strings.Count(e.logs.String(), "event=search_rejected "); n > 20 {
		t.Errorf("%d search_rejected lines (budget 20 per credential and minute)", n)
	}
}
