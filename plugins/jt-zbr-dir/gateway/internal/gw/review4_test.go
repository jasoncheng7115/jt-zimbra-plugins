package gw

import (
	"context"
	"crypto/ed25519"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"net"
	"net/netip"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"golang.org/x/crypto/argon2"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/config"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldap"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/push"
)

// Round 4 proof tests (reviewer). Each test FAILS on the current code.

// newEnvW is newEnvOpt with a configurable hash pool size.
func newEnvW(t *testing.T, proxy bool, workers int) *env {
	dd := t.TempDir()
	os.Chmod(dd, 0o700)
	k, _ := GenKey(filepath.Join(dd, PushKey))
	crt, _ := SelfSigned(k, "push", nil, []net.IP{net.ParseIP("127.0.0.1")}, 30)
	WriteFileAtomic(filepath.Join(dd, PushCert), crt)
	serverPin, _ := Pin(crt)
	lk, _ := GenKey(filepath.Join(dd, LDAPSKey))
	lcrt, _ := SelfSigned(lk, "ldap.example.com", []string{"ldap.example.com"}, nil, 30)
	WriteFileAtomic(filepath.Join(dd, LDAPSCrt), lcrt)
	cdir := t.TempDir()
	cc, pin := clientCert(t, cdir, "client")
	pub, priv, _ := ed25519.GenerateKey(rand.Reader)
	e := &env{t: t, ldapAddr: freePort(t), pushAddr: freePort(t), priv: priv, logs: &syncBuf{}, seq: time.Now().UnixMilli()}
	boot := &config.Bootstrap{LDAPSListen: []string{e.ldapAddr}, PushListen: e.pushAddr, PushAllow: []string{"127.0.0.1/32"}, DataDir: dd, HashWorkers: workers}
	if proxy {
		boot.ProxyFrom = []string{"127.0.0.1"}
	}
	b, _ := json.Marshal(boot)
	boot, err := config.Parse(b)
	if err != nil {
		t.Fatal(err)
	}
	a, err := New(boot, e.logs)
	if err != nil {
		t.Fatal(err)
	}
	a.LDAP.FailDelay = 50 * time.Millisecond
	if err := a.SetPairing(&push.Pairing{SignKeys: []string{base64.StdEncoding.EncodeToString(pub)}, ClientPins: []string{pin}}); err != nil {
		t.Fatal(err)
	}
	e.app = a
	e.client = pushClient(cc, serverPin)
	ctx, cancel := context.WithCancel(context.Background())
	e.cancel = cancel
	e.done = make(chan error, 1)
	go func() { e.done <- a.Run(ctx) }()
	for i := 0; i < 100; i++ {
		if c, err := net.Dial("tcp", e.ldapAddr); err == nil {
			c.Close()
			break
		}
		time.Sleep(20 * time.Millisecond)
	}
	t.Cleanup(func() {
		cancel()
		select {
		case <-e.done:
		case <-time.After(20 * time.Second):
			t.Error("shutdown timeout")
		}
	})
	return e
}

// R4-1: anonymous (and SASL) bind failures have a per-/24 log budget but no
// global one. Many /24s (or IPv6 /48s) together write without bound, and
// none of it ever counts toward a block.
func TestR4AnonymousLogFloodNoGlobalCap(t *testing.T) {
	e := newEnvOpt(t, true)
	e.seed()
	const nets, per = 40, 25
	for i := 0; i < nets; i++ {
		c, err := dialFrom(t, e.ldapAddr, hostIn(wide48(60<<8|i), 1))
		if err != nil {
			t.Fatal(err)
		}
		for j := 0; j < per; j++ {
			c.Bind("", "")
		}
		c.Close()
	}
	n := strings.Count(e.logs.String(), "event=auth_fail ")
	t.Logf("%d auth_fail lines in under a minute from %d /48s (global auth_fail budget is %d)", n, nets, ldap.FailLogAllPerMin)
	if n > ldap.FailLogAllPerMin {
		t.Errorf("anonymous binds wrote %d auth_fail lines in one minute, above the %d global budget", n, ldap.FailLogAllPerMin)
	}
	if b, _ := e.app.Limiter.Blocked(netip.MustParseAddr(hostIn(wide48(60<<8|1), 1))); !b {
		t.Log("and no source was blocked")
	}
}

// R4-2: the total connection cap refuses newcomers without evicting an
// unsigned connection, so when signed-in sessions hold half the slots, idle
// unsigned sockets from a few /24s lock every new client out.
func TestR4TotalCapNoEviction(t *testing.T) {
	e := newEnvOpt(t, true)
	e.seed()
	code, m := e.post("/v1/push", "config", map[string]any{"domains": []string{"example.com", "example.org"}, "max_conns": 20,
		"max_conns_per_ip": 100}, pushOpt{})
	mustOK(t, code, m)
	// 10 legitimate signed-in sessions (half the slots).
	for i := 0; i < 10; i++ {
		c, err := dialFrom(t, e.ldapAddr, hostIn(wide48(80<<8|i), 5))
		if err != nil {
			t.Fatal(err)
		}
		if code, _ := c.Bind("user01@example.com", "Correct-Horse-1"); code != 0 {
			t.Fatal("legit bind", code)
		}
	}
	// Attacker: one idle TCP socket from each of 10 /48s (no TLS needed).
	for i := 0; i < 10; i++ {
		nc, err := net.Dial("tcp", e.ldapAddr)
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { nc.Close() })
		nc.Write(proxyHeader(hostIn(wide48(61<<8|i), 1)))
	}
	time.Sleep(ldap.MinUnboundAge + 300*time.Millisecond) // all attacker sockets are now evictable
	v, err := dialFrom(t, e.ldapAddr, "198.51.100.9")
	if err != nil {
		t.Errorf("newcomer refused while 10 evictable unsigned sockets exist: %v", err)
		return
	}
	if code, _ := v.Bind("user02@example.com", "Battery-Staple-2"); code != 0 {
		t.Errorf("newcomer could not sign in: %d", code)
	}
}

func heavyArgon(id, owner, pw string) map[string]any {
	salt := make([]byte, 16)
	rand.Read(salt)
	h := argon2.IDKey([]byte(pw), salt, 3, 64*1024, 1, 32)
	return map[string]any{"id": id, "owner": owner, "device": "x", "algo": "argon2id", "m": 64 * 1024, "t": 3, "p": 1,
		"salt": base64.StdEncoding.EncodeToString(salt), "hash": base64.StdEncoding.EncodeToString(h), "rev": 1}
}

// R4-3a: successful binds and too_many_sessions failures are never
// throttled or counted: one valid password buys unlimited hashing, from
// any number of connections, with no block.
func TestR4ValidCredUnlimitedHashing(t *testing.T) {
	e := newEnvOpt(t, true)
	e.seed()
	code, m := e.post("/v1/push", "config", map[string]any{"domains": []string{"example.com", "example.org"}, "ip_fail_limit": 3,
		"max_conns_per_ip": 100}, pushOpt{})
	mustOK(t, code, m)
	e.app.LDAP.FailDelay = time.Millisecond
	// 10 bound sessions fill the credential's session cap.
	for i := 0; i < 10; i++ {
		c, _ := dialFrom(t, e.ldapAddr, "192.0.2.1")
		if code, _ := c.Bind("user01@example.com", "Correct-Horse-1"); code != 0 {
			t.Fatal("bind", code)
		}
	}
	// Every further bind from the same address hashes, fails with
	// too_many_sessions and is never counted toward a block.
	// (Since round 11 an unsigned connection is closed after MaxUnsignedOps
	// operations: the test then opens a new one.)
	c, _ := dialFrom(t, e.ldapAddr, "192.0.2.1")
	fails := 0
	for i := 0; i < 30; i++ {
		code, err := c.Bind("user01@example.com", "Correct-Horse-1")
		if err != nil {
			c.Close()
			c, _ = dialFrom(t, e.ldapAddr, "192.0.2.1")
			code, err = c.Bind("user01@example.com", "Correct-Horse-1")
		}
		// 49, or the "sign in first" notice (11) that closes the connection
		// (since round 20: over a session cap with the right password the answer is "busy")
		if code == ldap.InvalidCredentials || code == ldap.AdminLimitExceeded || code == ldap.Busy {
			fails++
		} else {
			t.Logf("bind %d: code %d err %v", i, code, err)
		}
	}
	blocked, _ := e.app.Limiter.Blocked(netip.MustParseAddr("192.0.2.1"))
	t.Logf("30 hashed binds -> %d too_many_sessions failures; ip_fail_limit=3; blocked=%v", fails, blocked)
	// Since round 5: these binds are refused before any hashing (all of the
	// credential's sessions are in use, or the account's sign-in rate is
	// reached), and such refusals are not counted against the network (a
	// client that leaks connections must not get its NAT blocked).
	if fails != 30 {
		t.Errorf("expected all 30 extra binds refused, got %d", fails)
	}
	_ = blocked
}

// R4-3b: with the hash pool busy with one user's valid rebinds (3 heavy
// passwords, 10 sessions per password), another user's sign-in is refused.
func TestR4ValidCredStarvesPool(t *testing.T) {
	e := newEnvW(t, true, 1)
	e.seed()
	code, m := e.post("/v1/push", "config", map[string]any{"domains": []string{"example.com", "example.org"}, "max_conns_per_ip": 100}, pushOpt{})
	mustOK(t, code, m)
	code, m = e.post("/v1/push", "credentials", map[string]any{"creds": []any{
		shaCred(hid("c1"), hid("p1"), "Correct-Horse-1", 1),
		heavyArgon(hid("a1"), hid("p5"), "Attacker-Pass-1"),
		heavyArgon(hid("a2"), hid("p5"), "Attacker-Pass-2"),
		heavyArgon(hid("a3"), hid("p5"), "Attacker-Pass-3"),
	}}, pushOpt{})
	mustOK(t, code, m)
	t0 := time.Now()
	argon2.IDKey([]byte("x"), make([]byte, 16), 3, 64*1024, 1, 32)
	t.Logf("one heavy hash takes %v here", time.Since(t0))

	var stop atomic.Bool
	var wg sync.WaitGroup
	var ok atomic.Int64
	for i := 0; i < 12; i++ { // 12 addresses
		c, err := dialFrom(t, e.ldapAddr, hostIn(wide48(91<<8|i), 1))
		if err != nil {
			t.Fatal(err)
		}
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			pw := fmt.Sprintf("Attacker-Pass-%d", 1+i%3)
			for !stop.Load() {
				code, err := c.Bind("user05@example.com", pw)
				if err != nil {
					return
				}
				if code == 0 {
					ok.Add(1)
				}
			}
		}(i)
	}
	time.Sleep(1500 * time.Millisecond)
	busy, slow := 0, 0
	for k := 0; k < 6; k++ {
		v, err := dialFrom(t, e.ldapAddr, hostIn(wide48(9<<8|k), 9))
		if err != nil {
			busy++
			continue
		}
		t1 := time.Now()
		code2, _ := v.Bind("user01@example.com", "Correct-Horse-1")
		el := time.Since(t1)
		t.Logf("victim bind %d: code %d after %v", k, code2, el)
		if code2 != 0 {
			busy++
		}
		if el > 2*time.Second {
			slow++
		}
	}
	stop.Store(true)
	wg.Wait()
	t.Logf("attacker: %d successful binds; victim: %d of 6 refused, %d took over 2 s", ok.Load(), busy, slow)
	if busy > 0 {
		t.Errorf("victim sign-in refused %d of 6 times while another user rebinds with valid passwords", busy)
	}
}

var _ = sha256.Sum256
