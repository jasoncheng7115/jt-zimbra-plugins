package gw

import (
	"fmt"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/auth"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldap"
)

// Round 12 proof tests (reviewer, scratch copy only). FailDelay = 0.

func r12probe(t *testing.T, e *env, src, name, pw string) (time.Duration, int64) {
	t.Helper()
	c, err := dialFrom(t, e.ldapAddr, src)
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	t0 := time.Now()
	code, _ := c.Bind(name, pw)
	return time.Since(t0), code
}

// R12-A: the pre-hash "too_many_sessions" check runs for anyone, without the
// password, and is answered at once (no padding). A stranger therefore sees
// an instant 49 for an account whose credentials are all at MaxConnsPerCred,
// and the failure floor for every other name: account existence (and "in use
// now") by timing.
func TestR12TooManySessionsOracle(t *testing.T) {
	e := newEnvOpt(t, true)
	e.seed()
	e.app.LDAP.FailDelay = 0 // production floor
	// The owner (or anyone holding the password) has 10 connections open.
	for i := 0; i < ldap.MaxConnsPerCred; i++ {
		c, err := dialFrom(t, e.ldapAddr, hostIn(wide48(60<<8|i), 1))
		if err != nil {
			t.Fatal(err)
		}
		if code, _ := c.Bind("user01@example.com", "Correct-Horse-1"); code != 0 {
			t.Fatalf("owner bind %d: %d", i, code)
		}
	}
	t.Logf("failure floor: %v", e.app.LDAP.FailFloorForTest())
	// A stranger from an unrelated network with a wrong password.
	for i, name := range []string{"user01@example.com", "user05@example.com", "nobody-xyz@example.com", "user01@example.com"} {
		d, code := r12probe(t, e, hostIn(wide48(80<<8|i), 9), name, "wrong-guess")
		t.Logf("%-24s code=%d  %v", name, code, d.Round(time.Millisecond))
	}
	d1, _ := r12probe(t, e, hostIn(wide48(81<<8), 9), "user01@example.com", "wrong-guess")
	d2, _ := r12probe(t, e, hostIn(wide48(81<<8|1), 9), "nobody-abc@example.com", "wrong-guess")
	if d1 < d2/3 {
		t.Errorf("account with full credentials answers in %v, unknown name in %v: existence visible without the password", d1, d2)
	}
}

// R12-B: the priority class is granted per (account, /24|/48), not per
// client. A stranger in the same /24 as the owner's earlier sign-in (an
// office, a CGNAT /24, a cloud /48) gets the first class for that account
// without the password. When the hash queue is contended (a flood of other
// names from other networks, whose "busy" answers cost the flooder no
// failures), the stranger's wrong-password bind for that account is hashed
// and answered 49 at the floor, while a bind for any other name (existing or
// not) gets 51 busy: the answer tells which accounts exist and were used
// from this network in the last 30 days.
func TestR12PriorityClassOracle(t *testing.T) {
	if testing.Short() {
		t.Skip("load")
	}
	e := newEnvOpt(t, true)
	e.seed()
	e.app.LDAP.FailDelay = 0
	e.app.LDAP.Pool = auth.NewPool(1)
	// The owner signed in once from the office (192.0.2.1).
	c, err := dialFrom(t, e.ldapAddr, "192.0.2.1")
	if err != nil {
		t.Fatal(err)
	}
	if code, _ := c.Bind("user01@example.com", "Correct-Horse-1"); code != 0 {
		t.Fatalf("owner sign-in %d", code)
	}
	c.Close()

	var stop atomic.Bool
	var wg sync.WaitGroup
	for i := 0; i < 12; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			for k := 1; !stop.Load(); k++ {
				x, err := dialFrom(t, e.ldapAddr, hostIn(wide48((100+i)<<8+k/40%250), k%40+1))
				if err != nil {
					continue
				}
				x.Bind(fmt.Sprintf("flood-%d-%d@example.com", i, k), "x")
				x.Close()
			}
		}(i)
	}
	time.Sleep(3 * time.Second)
	// The stranger: other addresses of the same /24, wrong passwords.
	res := map[string][2]int{}
	maxKnown, minOther := time.Duration(0), time.Hour
	hw := e.app.LDAP.HashWaitForTest()
	fastKnown, fastOther := 0, 0 // "49 before the pool wait": hashed in the first class
	names := []string{"user01@example.com", "user02@example.com", "nobody-q@example.com"}
	for round := 0; round < 3; round++ {
		for j, n := range names {
			d, code := r12probe(t, e, fmt.Sprintf("192.0.2.%d", 10+round*3+j), n, "wrong-guess")
			r := res[n]
			if code == ldap.InvalidCredentials {
				r[0]++
			} else if code == ldap.Busy {
				r[1]++
			}
			res[n] = r
			fast := code == ldap.InvalidCredentials && d < hw
			if j == 0 {
				if fast {
					fastKnown++
				}
				maxKnown = max(maxKnown, d)
			} else {
				if fast {
					fastOther++
				}
				minOther = min(minOther, d)
			}
			t.Logf("round %d %-22s code=%d %v", round, n, code, d.Round(time.Millisecond))
		}
	}
	stop.Store(true)
	wg.Wait()
	for _, n := range names {
		t.Logf("%-22s invalid=%d busy=%d", n, res[n][0], res[n][1])
	}
	t.Logf("owner's account: slowest %v; other names: fastest %v", maxKnown, minOther)
	t.Logf("pool wait %v; '49 before the pool wait': owner's account %d of 3, other names %d of 6", hw, fastKnown, fastOther)
	if maxKnown < minOther { // every probe of the owner's account answered before every other probe
		t.Errorf("same-/24 stranger tells the owner's account apart from every other name by timing (%v vs %v)", maxKnown, minOther)
	}
}

// R12-C: a bind waiting in the hash queue keeps its connection "binding"
// (never evicted), and a bind that times out there is answered "busy"
// without counting a failure. A flood of distinct names therefore holds
// every unsigned slot with connections that cannot be evicted, at the cost
// of only the pool's throughput in counted failures; every new connection is
// refused, including a returning user from a network that signed in to the
// account before (the priority class never gets a chance).
func TestR12QueueWaitHoldsUnsignedSlots(t *testing.T) {
	if testing.Short() {
		t.Skip("load")
	}
	e := newEnvOpt(t, true)
	e.seed()
	code, m := e.post("/v1/push", "config", map[string]any{"domains": []string{"example.com", "example.org"}, "max_conns": 60}, pushOpt{})
	mustOK(t, code, m)
	e.app.LDAP.FailDelay = 0
	// The owner signed in once from home.
	c, err := dialFrom(t, e.ldapAddr, "192.0.2.1")
	if err != nil {
		t.Fatal(err)
	}
	if code, _ := c.Bind("user01@example.com", "Correct-Horse-1"); code != 0 {
		t.Fatalf("owner sign-in %d", code)
	}
	c.Close()
	t.Logf("pool wait %v, floor %v", e.app.LDAP.HashWaitForTest(), e.app.LDAP.FailFloorForTest())

	var stop atomic.Bool
	var wg sync.WaitGroup
	var busy, inval, refused atomic.Int64
	for i := 0; i < 40; i++ { // 8 /48s x 5 connections
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			for k := 0; !stop.Load(); k++ {
				src := hostIn(wide48((140+i%8)<<8|k%200), 1+i)
				x, err := dialFrom(t, e.ldapAddr, src)
				if err != nil {
					refused.Add(1)
					time.Sleep(50 * time.Millisecond)
					continue
				}
				code, _ := x.Bind(fmt.Sprintf("flood-%d-%d@example.com", i, k), "x")
				if code == ldap.Busy {
					busy.Add(1)
				} else {
					inval.Add(1)
				}
				x.Close()
			}
		}(i)
	}
	time.Sleep(6 * time.Second)
	ok, refusedHome, busyHome := 0, 0, 0
	for i := 0; i < 10; i++ {
		x, err := dialFrom(t, e.ldapAddr, "192.0.2.1")
		if err != nil {
			refusedHome++
		} else {
			code, err := x.Bind("user01@example.com", "Correct-Horse-1")
			switch {
			case err != nil:
				refusedHome++
			case code == 0:
				ok++
			case code == ldap.Busy:
				busyHome++
			}
			x.Close()
		}
		time.Sleep(500 * time.Millisecond)
	}
	stop.Store(true)
	wg.Wait()
	af := int64(0)
	for _, h := range e.app.Stats.Snapshot(0, 48*time.Hour) {
		af += h.Counters["auth_fail"]
	}
	t.Logf("flood: %d busy (free), %d hashed failures (auth_fail counter %d), %d refused connections", busy.Load(), inval.Load(), af, refused.Load())
	t.Logf("returning user from the known network: %d signed in, %d busy, %d connection refused", ok, busyHome, refusedHome)
	if refusedHome > ok {
		t.Errorf("queue-waiting flood binds hold every unsigned slot: returning user refused %d of 10 times", refusedHome)
	}
}
