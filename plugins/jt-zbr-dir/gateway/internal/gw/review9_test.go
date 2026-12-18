package gw

import (
	"fmt"
	"os"
	"sort"
	"sync"
	"testing"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/auth"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ber"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldap"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldaptest"
)

// Round 9 proof tests (reviewer, scratch copy only). Production timing:
// FailDelay stays 0; no artificial CPU load.

// burstBinds opens n connections from one wide network (IPv4 /24 or IPv6 /48,
// see hostIn; 3 per address, the unsigned caps), then sends one bind for name with a wrong password on all of them
// at once. It returns the answer times (sorted) and the result codes.
func burstBinds(t *testing.T, e *env, wide string, n int, name string, delays []time.Duration) ([]time.Duration, []int) {
	var cs []*ldaptest.Client
	for i := 0; i < n; i++ {
		c, err := dialFrom(t, e.ldapAddr, hostIn(wide, 1+i/3))
		if err != nil {
			t.Fatalf("dial %d: %v", i, err)
		}
		cs = append(cs, c)
	}
	ds := make([]time.Duration, n)
	codes := make([]int, n)
	var wg sync.WaitGroup
	for i, c := range cs {
		wg.Add(1)
		go func(i int, c *ldaptest.Client) {
			defer wg.Done()
			if delays != nil {
				time.Sleep(delays[i])
			}
			t0 := time.Now()
			code, err := c.Bind(name, "wrong-guess")
			ds[i] = time.Since(t0)
			codes[i] = int(code)
			if err != nil {
				codes[i] = -1
			}
		}(i, c)
	}
	wg.Wait()
	for _, c := range cs {
		c.Close()
	}
	idx := make([]int, n)
	for i := range idx {
		idx[i] = i
	}
	sort.Slice(idx, func(a, b int) bool { return ds[idx[a]] < ds[idx[b]] })
	sd := make([]time.Duration, n)
	sc := make([]int, n)
	for k, i := range idx {
		sd[k] = ds[i].Round(time.Millisecond)
		sc[k] = codes[i]
	}
	return sd, sc
}

// R9-1: the per-name hash lane (hashLane, key|/24) serialises binds for one
// name from one network, and a bind's wait for the lane counts toward its
// elapsed time from `start`, but the fixed failure time only covers
// hashWait + turnFloor. Ten parallel binds (the unsigned cap of a /24) for
// one name: the last one waits for nine turns of the others, so it answers at
// about 10 x (work of one turn). Unknown names: 10 dummy hashes; an account
// with three self-set passwords: 30 hashes. No load, no credentials needed.
func TestR9LaneChainShowsHashWork(t *testing.T) {
	if os.Getenv("JTZ_TIMING") == "" {
		t.Skip("timing test: run with JTZ_TIMING=1 (not under -race)")
	}
	e := r8env(t)
	t0 := time.Now()
	auth.Dummy([]byte("x"))
	h := time.Since(t0)
	t.Logf("idle hash %v, floor %v, hashWait %v", h, e.app.LDAP.FailFloorForTest(), e.app.LDAP.HashWaitForTest())
	var unk, acc []time.Duration
	for trial := 0; trial < 4; trial++ {
		du, cu := burstBinds(t, e, wide48(60<<8|trial), 10, fmt.Sprintf("ghost-r9-%d@example.com", trial), nil)
		da, ca := burstBinds(t, e, wide48(61<<8|trial), 10, fmt.Sprintf("user%02d@example.com", 10+trial), nil)
		t.Logf("trial %d unknown name : %v codes %v", trial, du, cu)
		t.Logf("trial %d 3-pw account : %v codes %v", trial, da, ca)
		unk = append(unk, du[len(du)-1])
		acc = append(acc, da[len(da)-1])
	}
	sort.Slice(unk, func(i, j int) bool { return unk[i] < unk[j] })
	sort.Slice(acc, func(i, j int) bool { return acc[i] < acc[j] })
	t.Logf("last answer: unknown %v | account %v", unk, acc)
	if acc[0] > unk[len(unk)-1]+300*time.Millisecond {
		t.Errorf("an account with three passwords is told apart from unknown names: slowest of 10 parallel binds %v vs %v", acc[0], unk[len(unk)-1])
	}
}

// R9-2: the account delay (Limiter.Gate) is slept inside bind() after
// `start`, so a bind that waits at the gate longer than hashWait + turnFloor
// is answered at gate wait + its own turn, with no padding left: the turn's
// work (one dummy hash vs. one hash per credential) is visible directly.
// After 10 failures on a name the delay is AccountDelayMax (5 s by default);
// two simultaneous binds from a new network: the second waits 5 s at the gate.
func TestR9GateWaitShowsHashWork(t *testing.T) {
	if os.Getenv("JTZ_TIMING") == "" {
		t.Skip("timing test: run with JTZ_TIMING=1 (not under -race)")
	}
	e := r8env(t)
	var unk, acc []time.Duration
	for trial := 0; trial < 4; trial++ {
		names := []string{fmt.Sprintf("ghost-r9g-%d@example.com", trial), fmt.Sprintf("user%02d@example.com", 14+trial)}
		for k, name := range names {
			// 10 failures on the name (one burst, from a first /48).
			burstBinds(t, e, wide48(70<<8|(trial*2+k)), 10, name, nil)
			// Two binds at once from another /48 (its own lane: no queue).
			d, c := burstBinds(t, e, wide48(71<<8|(trial*2+k)), 2, name, []time.Duration{0, 30 * time.Millisecond})
			t.Logf("trial %d %-28s: %v codes %v", trial, name, d, c)
			if k == 0 {
				unk = append(unk, d[1])
			} else {
				acc = append(acc, d[1])
			}
		}
	}
	sort.Slice(unk, func(i, j int) bool { return unk[i] < unk[j] })
	sort.Slice(acc, func(i, j int) bool { return acc[i] < acc[j] })
	t.Logf("gated bind answer: unknown %v | account %v", unk, acc)
	if acc[0] > unk[len(unk)-1]+100*time.Millisecond {
		t.Errorf("gated bind: account with three passwords answered later than every unknown name (%v vs %v)", acc[0], unk[len(unk)-1])
	}
}

var _ = ldap.InvalidCredentials

// R9-3: under sustained heavy load the recorded turn is capped at
// MaxFailAnswer/2 (4.5 s), so failures about a name leave at
// hashWait + 4.5 s = 7.5 s. A dummy turn of k*h stays below that, but an
// account with three self-set passwords needs 3*k*h; once 3*k*h > 7.5 s its
// failure leaves later than every unknown name's. (Spinner load as in R8;
// the attacker's equivalent is a TLS handshake / bind flood.)
func TestR9CapUnderSustainedLoad(t *testing.T) {
	if os.Getenv("JTZ_TIMING") == "" {
		t.Skip("timing test: run with JTZ_TIMING=1 (not under -race)")
	}
	e := r8env(t)
	target := 3300 * time.Millisecond // a loaded dummy hash of about this long
	B := 0
	for B = 50; B <= 2000; B += 50 {
		stop := burn(B)
		t0 := time.Now()
		auth.Dummy([]byte("x"))
		d := time.Since(t0)
		stop()
		if d > target {
			break
		}
	}
	stop := burn(B)
	defer stop()
	t0 := time.Now()
	auth.Dummy([]byte("x"))
	t.Logf("%d spinners: loaded dummy hash %v", B, time.Since(t0))
	// Warm-up: one failure records a (capped) turn under this load.
	d, c, err := r8probe(t, e, hostIn(wide48(80<<8), 1), "warm@example.com")
	t.Logf("warm-up: %v code %d err %v", d, c, err)
	var unk, acc []time.Duration
	for trial := 0; trial < 3; trial++ {
		d1, c1, e1 := r8probe(t, e, hostIn(wide48(80<<8|(10+trial)), 1), fmt.Sprintf("ghost-r9c-%d@example.com", trial))
		d2, c2, e2 := r8probe(t, e, hostIn(wide48(80<<8|(20+trial)), 2), fmt.Sprintf("user%02d@example.com", 10+trial))
		t.Logf("trial %d: unknown %v code %d err %v | 3-pw account %v code %d err %v", trial, d1.Round(time.Millisecond), c1, e1, d2.Round(time.Millisecond), c2, e2)
		unk = append(unk, d1)
		acc = append(acc, d2)
	}
	sort.Slice(unk, func(i, j int) bool { return unk[i] < unk[j] })
	sort.Slice(acc, func(i, j int) bool { return acc[i] < acc[j] })
	if acc[1]-unk[1] > 500*time.Millisecond {
		t.Errorf("under sustained load the 3-password account answers %v later than unknown names (median %v vs %v)", acc[1]-unk[1], acc[1], unk[1])
	}
}

// rawBinds is burstBinds with a 40 s read deadline (ldaptest.Client.Read
// gives up after 10 s).
func rawBinds(t *testing.T, e *env, wide string, n int, name string, gap time.Duration) ([]time.Duration, []int) {
	var cs []*ldaptest.Client
	for i := 0; i < n; i++ {
		c, err := dialFrom(t, e.ldapAddr, hostIn(wide, 1+i/3))
		if err != nil {
			t.Fatalf("dial %d: %v", i, err)
		}
		cs = append(cs, c)
	}
	ds := make([]time.Duration, n)
	codes := make([]int, n)
	var wg sync.WaitGroup
	for i, c := range cs {
		wg.Add(1)
		go func(i int, c *ldaptest.Client) {
			defer wg.Done()
			time.Sleep(time.Duration(i) * gap)
			req, _ := c.Msg(ldaptest.BindOp(name, "wrong-guess"))
			t0 := time.Now()
			if c.Send(req) != nil {
				codes[i] = -2
				return
			}
			_ = c.C.SetReadDeadline(time.Now().Add(40 * time.Second))
			raw, err := ber.ReadMessage(c.C, 1<<20)
			ds[i] = time.Since(t0).Round(time.Millisecond)
			if err != nil {
				codes[i] = -1
				return
			}
			p, err := ber.Parse(raw, ber.Limits{MaxDepth: 32, MaxElements: 1 << 20})
			if err != nil {
				codes[i] = -3
				return
			}
			_, code, _ := ldaptest.Result(p)
			codes[i] = int(code)
		}(i, c)
	}
	wg.Wait()
	for _, c := range cs {
		c.Close()
	}
	return ds, codes
}

// R9-2b: as R9-2, with three binds from the new network: gate waits 0, d and
// 2d (d = AccountDelayMax = 5 s). The third sleeps at the gate until the
// sign-in deadline (~10 s after connect), then still hashes (free lane, free
// pool slot) and is answered at gate wait + its own turn, past the fixed time.
func TestR9GateWaitShowsHashWork3(t *testing.T) {
	if os.Getenv("JTZ_TIMING") == "" {
		t.Skip("timing test: run with JTZ_TIMING=1 (not under -race)")
	}
	e := r8env(t)
	t.Logf("floor %v, hashWait %v", e.app.LDAP.FailFloorForTest(), e.app.LDAP.HashWaitForTest())
	var unk, acc []time.Duration
	for trial := 0; trial < 4; trial++ {
		names := []string{fmt.Sprintf("ghost-r9h-%d@example.com", trial), fmt.Sprintf("user%02d@example.com", 10+trial)}
		for k, name := range names {
			rawBinds(t, e, wide48(72<<8|(trial*2+k)), 10, name, 0) // 10 failures: delay 5 s
			d, c := rawBinds(t, e, wide48(73<<8|(trial*2+k)), 3, name, 30*time.Millisecond)
			t.Logf("trial %d %-28s: %v codes %v", trial, name, d, c)
			if k == 0 {
				unk = append(unk, d[2])
			} else {
				acc = append(acc, d[2])
			}
		}
	}
	sort.Slice(unk, func(i, j int) bool { return unk[i] < unk[j] })
	sort.Slice(acc, func(i, j int) bool { return acc[i] < acc[j] })
	t.Logf("third (gated) bind: unknown %v | account %v", unk, acc)
	if acc[0] > unk[len(unk)-1]+100*time.Millisecond {
		t.Errorf("gated bind: account with three passwords answered later than every unknown name (%v vs %v)", acc[0], unk[len(unk)-1])
	}
}
