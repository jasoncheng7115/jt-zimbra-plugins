package gw

import (
	"fmt"
	"os"
	"sort"
	"strconv"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/auth"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldap"
)

// Round 8 proof tests (reviewer, scratch copy only).

func r8env(t *testing.T) *env {
	e := newEnvOpt(t, true)
	e.seed()
	e.app.LDAP.FailDelay = 0 // production timing
	creds := []any{shaCred(hid("c1"), hid("p1"), "Correct-Horse-1", 1)}
	for i := 10; i < 20; i++ { // three self-set passwords each
		for d := 0; d < 3; d++ {
			creds = append(creds, argonMax(hid(fmt.Sprint("m", i, d)), hid(fmt.Sprint("p", i)), fmt.Sprint("Pw-", i, d)))
		}
	}
	code, m := e.post("/v1/push", "credentials", map[string]any{"creds": creds}, pushOpt{})
	mustOK(t, code, m)
	return e
}

func r8probe(t *testing.T, e *env, src, name string) (time.Duration, int, error) {
	c, err := dialFrom(t, e.ldapAddr, src)
	if err != nil {
		return 0, -1, err
	}
	defer c.Close()
	t0 := time.Now()
	code, err := c.Bind(name, "wrong-guess")
	return time.Since(t0), int(code), err
}

func burn(n int) func() {
	var stop atomic.Bool
	var wg sync.WaitGroup
	for i := 0; i < n; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			x := 0
			for !stop.Load() {
				x++
			}
			_ = x
		}()
	}
	return func() { stop.Store(true); wg.Wait() }
}

// (Adapted after the fix: the control is the unknown name before or after the
// account, since load changes between sequential probes.)
// R8-1: the fixed failure time is start + hashWait + turnFloor, and
// turnFloor includes the bind's OWN turn (noteTurn runs before the answer
// time is computed). Under CPU load k (attacker-made: TLS handshakes,
// concurrent binds), a dummy turn takes k*h and an account with three
// self-set passwords 3*k*h. Whenever 3kh > max(base, recent turns) the
// account's answer leaves later than an unknown name's, by 3kh - max(...).
// The attacker lets turnMax decay (Sweep, ~10%/min) between probes.
func TestR8OwnTurnVisible(t *testing.T) {
	if os.Getenv("JTZ_TIMING") == "" {
		t.Skip("long load-timing test: run with JTZ_TIMING=1 (not under -race)")
	}
	if testing.Short() {
		t.Skip("timing")
	}
	e := r8env(t)
	floor := e.app.LDAP.FailFloorForTest()
	base := floor - 200*time.Millisecond
	// One hash, idle.
	t0 := time.Now()
	auth.Dummy([]byte("x"))
	h := time.Since(t0)
	// Spinner count giving a loaded single hash of about 0.55*base (the
	// attacker's load; calibrated, the host may carry other load too).
	B := 0
	if v := os.Getenv("R8_B"); v != "" {
		B, _ = strconv.Atoi(v)
	} else {
		for ; B < 400; B += 2 {
			stop := burn(B)
			t0 := time.Now()
			auth.Dummy([]byte("x"))
			d := time.Since(t0)
			stop()
			if d > base*55/100 {
				break
			}
		}
	}
	stop := burn(B)
	t0 = time.Now()
	auth.Dummy([]byte("x"))
	hl := time.Since(t0)
	stop()
	t.Logf("floor %v base %v hashWait %v; idle hash %v; with %d spinners hash %v (3 hashes ~ %v)", floor, base, e.app.LDAP.HashWaitForTest(), h, B, hl, 3*hl)
	type res struct {
		d    time.Duration
		code int
		err  error
	}
	show := func(r res) string {
		if r.err != nil {
			return fmt.Sprintf("%v NO ANSWER (%v)", r.d.Round(time.Millisecond), r.err)
		}
		return fmt.Sprintf("%v code %d", r.d.Round(time.Millisecond), r.code)
	}
	var du, dm, du2 []time.Duration
	answered := [4]int{}
	trials := 5
	for trial := 0; trial < trials; trial++ {
		for k := 0; k < 40; k++ { // the attacker waits ~40 minutes: turnMax decays
			e.app.LDAP.Sweep()
		}
		stop := burn(B)
		if nb := os.Getenv("R8_BINDERS"); nb != "" { // load from the attacker's own concurrent wrong binds instead
			n, _ := strconv.Atoi(nb)
			stop()
			stop = binders(t, e, n, trial)
		}
		time.Sleep(200 * time.Millisecond)
		var r [4]res
		names := []string{fmt.Sprintf("ghost%d@example.com", trial), fmt.Sprintf("ghostb%d@example.com", trial),
			fmt.Sprintf("user%02d@example.com", 10+trial), fmt.Sprintf("ghostc%d@example.com", trial)}
		for i, n := range names {
			d, c, err := r8probe(t, e, hostIn(wide48((81+i)<<8|trial), 1), n)
			r[i] = res{d, c, err}
			if err == nil && c == ldap.InvalidCredentials {
				answered[i]++
			}
		}
		stop()
		t.Logf("trial %d: unknown %s | unknown %s | 3-password account %s | unknown after %s", trial, show(r[0]), show(r[1]), show(r[2]), show(r[3]))
		du = append(du, r[1].d)
		dm = append(dm, r[2].d)
		du2 = append(du2, r[3].d)
	}
	t.Logf("answered 49: unknown %d/%d, unknown %d/%d, 3-password account %d/%d, unknown after %d/%d", answered[0], trials, answered[1], trials, answered[2], trials, answered[3], trials)
	med := func(x []time.Duration) time.Duration {
		if len(x) == 0 {
			return 0
		}
		y := append([]time.Duration{}, x...)
		sort.Slice(y, func(i, j int) bool { return y[i] < y[j] })
		return y[len(y)/2]
	}
	t.Logf("median unknown %v, 3-password account %v, next unknown %v", med(du), med(dm), med(du2))
	// The probes run one after the other while the load changes, and the
	// floor follows the slowest turn of the minute: compare the account with
	// the unknown names probed right before and right after it.
	if med(dm)-max(med(du), med(du2)) > 250*time.Millisecond || answered[2] < answered[1] {
		t.Errorf("existing account with three passwords answered %v later than an unknown name under load", med(dm)-med(du))
	}
}

// R8-2: turnMax follows the longest turn seen (cap 10 s) and loses only 10%
// per minute. One short burst of CPU load during a single bind raises it for
// every later failure: failures are answered at start + hashWait + turnMax,
// beyond the 10 s sign-in deadline of a new connection, so for many minutes
// a wrong password on a new connection gets no answer at all (connection
// dropped), after the load is gone.
func TestR8TurnMaxInflation(t *testing.T) {
	if os.Getenv("JTZ_TIMING") == "" {
		t.Skip("long load-timing test: run with JTZ_TIMING=1 (not under -race)")
	}
	if testing.Short() {
		t.Skip("timing")
	}
	e := r8env(t)
	d0, c0, err0 := r8probe(t, e, hostIn(wide48(84<<8), 1), "nobody0@example.com")
	t.Logf("before: wrong password answered in %v code %d err %v", d0, c0, err0)
	B := 1500
	if v := os.Getenv("R8_BURST"); v != "" {
		B, _ = strconv.Atoi(v)
	}
	stop := burn(B)
	d1, c1, err1 := r8probe(t, e, hostIn(wide48(84<<8|1), 1), "nobody1@example.com")
	stop()
	t.Logf("during a %d-spinner burst: %v code %d err %v", B, d1, c1, err1)
	var dropped int
	for i := 0; i < 3; i++ {
		d, c, err := r8probe(t, e, hostIn(wide48(84<<8|(2+i)), 1), fmt.Sprintf("nobody%d@example.com", 2+i))
		t.Logf("after the burst, idle gateway: %v code %d err %v", d, c, err)
		if err != nil {
			dropped++
		}
	}
	for k := 0; k < 5; k++ {
		e.app.LDAP.Sweep() // five minutes later
	}
	d, c, err := r8probe(t, e, hostIn(wide48(84<<8|9), 1), "nobody9@example.com")
	t.Logf("five minutes later (5 sweeps): %v code %d err %v", d, c, err)
	if err != nil {
		dropped++
	}
	if dropped > 0 {
		t.Errorf("%d wrong-password binds on an idle gateway got no answer after one load burst", dropped)
	}
}

func binders(t *testing.T, e *env, n, trial int) func() {
	var stop atomic.Bool
	var wg sync.WaitGroup
	for i := 0; i < n; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			for k := 1; !stop.Load(); k++ {
				c, err := dialFrom(t, e.ldapAddr, hostIn(wide48((100+trial)<<8+i*10+k/40), k%40+1))
				if err != nil {
					continue
				}
				c.Bind(fmt.Sprintf("noise-%d-%d-%d@example.com", trial, i, k), "x")
				c.Close()
			}
		}(i)
	}
	return func() { stop.Store(true); wg.Wait() }
}
