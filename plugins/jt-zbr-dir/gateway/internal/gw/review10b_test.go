package gw

import (
	"fmt"
	"os"
	"sort"
	"strconv"
	"testing"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldaptest"
)

// evictProbe: connection A (older than MinUnboundAge) sends a wrong-password
// bind for name; two fresh connections fill the /32's unsigned cap (3).
// Then new connections from the same address are tried every 20 ms: the
// gateway refuses them (closed before TLS) while A is "binding" (queue and
// hashing), and evicts A to admit one as soon as A's hashing has ended and
// only the failure padding is left. The first admitted probe marks the end
// of A's turn; A never gets its answer. Probes are refused connections, not
// failed binds.
func evictProbe(t *testing.T, e *env, src, name string) (time.Duration, string) {
	a, err := dialFrom(t, e.ldapAddr, src)
	if err != nil {
		return 0, "dial A: " + err.Error()
	}
	defer a.Close()
	time.Sleep(2100 * time.Millisecond)
	req, _ := a.Msg(ldaptest.BindOp(name, "wrong-guess"))
	t0 := time.Now()
	if err := a.Send(req); err != nil {
		return 0, "send"
	}
	var keep []*ldaptest.Client
	defer func() {
		for _, c := range keep {
			c.Close()
		}
	}()
	for i := 0; i < 2; i++ {
		c, err := dialFrom(t, e.ldapAddr, src)
		if err != nil {
			return 0, "dial P: " + err.Error()
		}
		keep = append(keep, c)
	}
	for time.Since(t0) < 1900*time.Millisecond {
		c, err := dialFrom(t, e.ldapAddr, src)
		if err == nil {
			d := time.Since(t0)
			keep = append(keep, c)
			// A must now be closed without an answer.
			_ = a.C.SetReadDeadline(time.Now().Add(2 * time.Second))
			_, rerr := a.Read()
			return d, fmt.Sprintf("A read after admit: %v", rerr)
		}
		time.Sleep(20 * time.Millisecond)
	}
	return 0, "no admit within 1.9 s"
}

// R10-2: the failure floor is not a floor for an observer: the end of the
// hashing turn can be read off without waiting for the answer.
func TestR10EvictionRevealsTurnEnd(t *testing.T) {
	if os.Getenv("JTZ_TIMING") == "" {
		t.Skip("timing test: run with JTZ_TIMING=1 (not under -race)")
	}
	e := r10env(t)
	floor := e.app.LDAP.FailFloorForTest()
	n := 8
	if v := os.Getenv("R10_TRIALS"); v != "" {
		n, _ = strconv.Atoi(v)
	}
	var unk, acc []time.Duration
	for i := 0; i < n; i++ {
		du, nu := evictProbe(t, e, hostIn(wide48(120<<8|i), 1), fmt.Sprintf("ghost-r10e-%d@example.com", i))
		da, na := evictProbe(t, e, hostIn(wide48(121<<8|i), 1), fmt.Sprintf("user%02d@example.com", 20+i%10))
		t.Logf("trial %d: unknown turn end %v (%s) | 3x self-set %v (%s)", i, du.Round(time.Millisecond), nu, da.Round(time.Millisecond), na)
		if du > 0 {
			unk = append(unk, du)
		}
		if da > 0 {
			acc = append(acc, da)
		}
	}
	sort.Slice(unk, func(i, j int) bool { return unk[i] < unk[j] })
	sort.Slice(acc, func(i, j int) bool { return acc[i] < acc[j] })
	t.Logf("floor %v; turn end unknown %v | account %v", floor, unk, acc)
	// Since round 12 a connection may be evicted while it waits in the queue or pads after its turn (a flood must
	// not hold unsigned slots), so the moment of eviction is visible. What must not be visible is the account:
	// every failing turn makes the same Argon2 calls, so unknown names and accounts look the same.
	if len(unk) > 0 && len(acc) > 0 {
		d := unk[len(unk)/2] - acc[len(acc)/2]
		if d < 0 {
			d = -d
		}
		if d > 150*time.Millisecond {
			t.Errorf("eviction time differs between unknown names and accounts by %v", d)
		}
	}
}
