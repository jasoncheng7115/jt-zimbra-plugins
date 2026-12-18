package gw

import (
	"bytes"
	"crypto/tls"
	"fmt"
	"io"
	"net"
	"net/http"
	"strings"
	"testing"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/push"
)

// Regression tests for the third security review of the gateway (proof tests by the reviewer, kept as checks).

// R3-1: the per-account Gate never delays anything, because Gate() looks up
// "key|wide" while Fail() records failures under "key".
func TestR3GateIsNoop(t *testing.T) {
	e := newEnv(t)
	e.seed()
	code, m := e.post("/v1/push", "config", map[string]any{"domains": []string{"example.com", "example.org"}, "ip_fail_limit": 1000}, pushOpt{})
	mustOK(t, code, m)
	e.app.LDAP.FailDelay = 10 * time.Millisecond
	c := dial(t, e.ldapAddr)
	t0 := time.Now()
	for i := 0; i < 12; i++ {
		if code, err := c.Bind("user01@example.com", fmt.Sprint("guess-", i)); err != nil || code != 49 {
			break // the unsigned deadline closed the connection: fine, the delay worked
		}
	}
	el := time.Since(t0)
	st := e.app.State()
	_, key, _ := st.Lookup("user01@example.com")
	d := e.app.Limiter.AccountDelay(key, e.app.LDAP.Policy(st.Config))
	t.Logf("12 failed binds on one account took %v; limiter's own account delay is now %v", el, d)
	// With a working gate attempts 4..12 would be spaced 0.5+1+2+4+5... s
	// (and the later ones refused as throttled): well over 10 s.
	if el < 3*time.Second {
		t.Errorf("per-account delay not applied (12 attempts in %v, delay level %v)", el, d)
	}
	if strings.Contains(e.logs.String(), "reason=throttled") {
		t.Log("throttled seen")
	}
}

// R3-2: the unsigned pool can be filled with ONE connection per /24; then
// no network holds "most" and eviction never happens.
func TestR3EvictionTieLockout(t *testing.T) {
	e := newEnvOpt(t, true)
	e.seed()
	code, m := e.post("/v1/push", "config", map[string]any{"domains": []string{"example.com", "example.org"}, "max_conns": 20,
		"max_conns_per_ip": 100}, pushOpt{})
	mustOK(t, code, m)
	held := 0
	for i := 0; i < 10; i++ { // pool = 10; one connection from each of 10 wide networks (IPv6 /48s, the IPv4 /24 counterpart)
		c, err := dialFrom(t, e.ldapAddr, hostIn(wide48(50<<8|i), 1))
		if err == nil && alive(c) {
			held++
		}
	}
	if held != 10 {
		t.Fatalf("held %d", held)
	}
	time.Sleep(2200 * time.Millisecond) // holders older than MinUnboundAge can be evicted
	v, err := dialFrom(t, e.ldapAddr, "198.51.100.9")
	if err != nil {
		t.Errorf("newcomer from an unrelated network refused while 10 single-connection /48s hold the pool: %v", err)
		return
	}
	if code, _ := v.Bind("user01@example.com", "Correct-Horse-1"); code != 0 {
		t.Errorf("newcomer could not sign in: %d", code)
	}
}

// R3-2b: the attacker does not even need TLS: a bare TCP connection (plus
// the PROXY header here) holds an unsigned slot for the 10 s handshake time.
func TestR3EvictionTieNoTLS(t *testing.T) {
	e := newEnvOpt(t, true)
	e.seed()
	code, m := e.post("/v1/push", "config", map[string]any{"domains": []string{"example.com", "example.org"}, "max_conns": 20,
		"max_conns_per_ip": 100}, pushOpt{})
	mustOK(t, code, m)
	for i := 0; i < 10; i++ {
		nc, err := net.Dial("tcp", e.ldapAddr)
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { nc.Close() })
		nc.Write(proxyHeader(hostIn(wide48(51<<8|i), 1)))
	}
	time.Sleep(2200 * time.Millisecond)
	if _, err := dialFrom(t, e.ldapAddr, "198.51.100.9"); err != nil {
		t.Errorf("10 idle TCP sockets (no TLS) from 10 /48s lock out newcomers: %v", err)
	}
}

// R3-3: ten unsigned connections from one /24 (or /48) lock every other
// address of that /24 out, with no failure and nothing to block.
func TestR3NeighbourLockout(t *testing.T) {
	e := newEnvOpt(t, true)
	e.seed()
	for i := 0; i < 10; i++ {
		nc, err := net.Dial("tcp", e.ldapAddr)
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { nc.Close() })
		nc.Write(proxyHeader(fmt.Sprintf("203.0.113.%d", 1+i/3))) // CGNAT-style shared /24
	}
	time.Sleep(2200 * time.Millisecond)
	v, err := dialFrom(t, e.ldapAddr, "203.0.113.200")
	if err != nil {
		t.Errorf("neighbour in the same /24 cannot even connect: %v", err)
		return
	}
	if code, _ := v.Bind("user01@example.com", "Correct-Horse-1"); code != 0 {
		t.Errorf("neighbour cannot sign in: %d", code)
	}
}

// R3-4: aggregated events are keyed by full IP for tls_fail, so one IPv6
// /64 produces one log line per source address per minute (up to 10000).
func TestR3AggregateFlood(t *testing.T) {
	e := newEnvOpt(t, true)
	e.seed()
	const n = 1500
	for i := 0; i < n; i++ {
		nc, err := net.Dial("tcp", e.ldapAddr)
		if err != nil {
			t.Fatal(err)
		}
		nc.Write(proxyHeader(fmt.Sprintf("2001:db8:77:1::%x", i+1)))
		nc.Write([]byte("GET / HTTP/1.0\r\n\r\n")) // not TLS
		nc.SetReadDeadline(time.Now().Add(5 * time.Second))
		io.Copy(io.Discard, nc)
		nc.Close()
	}
	before := strings.Count(e.logs.String(), "event=tls_fail ")
	e.app.LDAP.FlushAggregates()
	time.Sleep(300 * time.Millisecond)
	lines := strings.Count(e.logs.String(), "event=tls_fail ") - before
	t.Logf("%d tls_fail lines from one /64 after one flush", lines)
	if lines > 100 {
		t.Errorf("one /64 produced %d aggregated log lines in one minute", lines)
	}
}

// R3-5 (low): a push connection opened with a client certificate keeps
// working after its pin is removed, as long as it is kept alive.
func TestR3PinRemovalKeepAlive(t *testing.T) {
	e := newEnv(t)
	e.seed()
	// Keep one connection open (single idle conn, keep-alive).
	tr := e.client.Transport.(*http.Transport)
	tr.MaxIdleConnsPerHost = 1
	var dials int
	cfg := tr.TLSClientConfig.Clone()
	tr.DialTLS = func(network, addr string) (net.Conn, error) {
		dials++
		return tls.Dial(network, addr, cfg)
	}
	// Replace the pin with an unrelated one (the old client certificate is
	// "removed"); the signing key stays.
	dir := t.TempDir()
	_, otherPin := clientCert(t, dir, "other")
	p := e.app.pairing.Load()
	code, m := e.post("/v1/push", "pair", map[string]any{"sign_keys": p.SignKeys, "client_pins": []string{otherPin}}, pushOpt{})
	mustOK(t, code, m)
	dials = 0
	code, m = e.post("/v1/push", "unblock", map[string]any{"nets": []string{}}, pushOpt{})
	t.Logf("after pin removal: code %d, new dials %d", code, dials)
	if code == 200 {
		t.Errorf("request over a kept-alive connection with a removed pin accepted (code %d, dials %d)", code, dials)
	}
	_ = m
	_ = bytes.MinRead
	_ = push.Proto
}
