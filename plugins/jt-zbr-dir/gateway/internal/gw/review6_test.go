package gw

import (
	"fmt"
	"os"
	"strconv"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/auth"
	"sort"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldap"
)

// Round 6 proof tests (reviewer, scratch copy only).

// R6-1: the pool slot is taken per hash. An account with three credentials
// needs three separate turns in the fair queue, an unknown name one. When
// other binds keep the pool busy (here: a few concurrent wrong guesses on
// throw-away names from other networks), each turn costs a full round of
// the queue, and the difference is far larger than the failure floor:
// a wrong-password bind on a multi-device account takes about three times
// as long as one on a name that does not exist (or answers "busy" more
// often). The floor only hides the hash cost, not the queue cost.
func TestR6MultiCredAccountsVisibleUnderLoad(t *testing.T) {
	workers, L := 1, 6
	if v := os.Getenv("R6_WORKERS"); v != "" {
		workers, _ = strconv.Atoi(v)
	}
	if v := os.Getenv("R6_LOAD"); v != "" {
		L, _ = strconv.Atoi(v)
	}
	if testing.Short() {
		t.Skip("timing")
	}
	e := newEnvOpt(t, true)
	e.seed()
	// The real floor, as in production (the test env sets 50 ms).
	e.app.LDAP.FailDelay = 0
	// hash_workers=1 (a 1-vCPU gateway; with the default min(NumCPU,4) the
	// same happens with about four times as many concurrent guesses).
	e.app.LDAP.Pool = auth.NewPool(workers)
	// Accounts user10..user15: three devices each (cheap sha256 creds: the
	// difference comes from queue turns, not hash cost).
	creds := []any{
		shaCred(hid("c1"), hid("p1"), "Correct-Horse-1", 1),
		argonCred(hid("c2"), hid("p2"), "Battery-Staple-2"),
		shaCred(hid("c3"), hid("other"), "Other-Domain-3", 1),
	}
	for i := 10; i < 16; i++ {
		for d := 0; d < 3; d++ {
			creds = append(creds, shaCred(hid(fmt.Sprint("m", i, d)), hid(fmt.Sprint("p", i)), fmt.Sprint("Pw-", i, d), 1))
		}
	}
	code, m := e.post("/v1/push", "credentials", map[string]any{"creds": creds}, pushOpt{})
	mustOK(t, code, m)

	// Load: L concurrent wrong guesses on throw-away names, every one from a
	// fresh address (one failure per /64, at most ~15 per /48: no block).
	var stop atomic.Bool
	var wg sync.WaitGroup
	var loadBinds atomic.Int64
	for i := 0; i < L; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			for k := 1; !stop.Load(); k++ {
				c, err := dialFrom(t, e.ldapAddr, hostIn(wide48(90<<8|i), k))
				if err != nil {
					continue
				}
				c.Bind(fmt.Sprintf("nobody-%d-%d@example.com", i, k), "x")
				c.Close()
				loadBinds.Add(1)
			}
		}(i)
	}
	time.Sleep(1500 * time.Millisecond)
	probe := func(src, name string) (time.Duration, int) {
		c, err := dialFrom(t, e.ldapAddr, src)
		if err != nil {
			t.Fatal(err)
		}
		defer c.Close()
		t0 := time.Now()
		code, _ := c.Bind(name, "wrong-guess")
		return time.Since(t0), int(code)
	}
	var unknown, multi []time.Duration
	busyU, busyM := 0, 0
	for i := 10; i < 16; i++ {
		d, code := probe(hostIn(wide48(91<<8|i), 1), fmt.Sprintf("ghost%02d@example.com", i))
		unknown = append(unknown, d)
		if code == ldap.Busy {
			busyU++
		}
		d, code = probe(hostIn(wide48(92<<8|i), 1), fmt.Sprintf("user%02d@example.com", i))
		multi = append(multi, d)
		if code == ldap.Busy {
			busyM++
		}
	}
	stop.Store(true)
	wg.Wait()
	med := func(x []time.Duration) time.Duration {
		y := append([]time.Duration{}, x...)
		sort.Slice(y, func(i, j int) bool { return y[i] < y[j] })
		return y[len(y)/2]
	}
	t.Logf("load binds: %d", loadBinds.Load())
	t.Logf("unknown names:            %v (median %v, busy %d)", unknown, med(unknown), busyU)
	t.Logf("accounts with 3 devices:  %v (median %v, busy %d)", multi, med(multi), busyM)
	// Every unknown-name probe faster than every multi-device probe = a
	// perfect existence oracle.
	maxU, minM := time.Duration(0), time.Hour
	for _, d := range unknown {
		maxU = max(maxU, d)
	}
	for _, d := range multi {
		minM = min(minM, d)
	}
	// (busy answers depend on the queue at that moment: a difference of one
	// or two in six probes is noise)
	if med(multi) > med(unknown)*3/2 || busyM > busyU+2 {
		t.Errorf("multi-device accounts are told apart from unknown names (slowest unknown %v, fastest multi %v)", maxU, minM)
	}
}

// R6-2: successful sign-ins are capped per person (all devices, all
// networks) at 20 a minute, and the refusal is answered 49 (invalid
// credentials) although the password is right. A client that binds per
// search (many address-book clients open a connection for each lookup) or
// any one device of the person (e.g. a phone that keeps rebinding) makes
// every other device of that person fail with "wrong password".
func TestR6SuccessCapAnswersWrongPassword(t *testing.T) {
	e := newEnvOpt(t, true)
	e.seed()
	code, m := e.post("/v1/push", "credentials", map[string]any{"creds": []any{
		shaCred(hid("c1"), hid("p1"), "Correct-Horse-1", 1),
		shaCred(hid("c1b"), hid("p1"), "Second-Device-1", 1),
	}}, pushOpt{})
	mustOK(t, code, m)
	awayFromMinuteEdge()
	for i := 0; i < ldap.SuccessPerMin; i++ { // device A: one bind per lookup
		c, err := dialFrom(t, e.ldapAddr, "192.0.2.1")
		if err != nil {
			t.Fatal(err)
		}
		if code, _ := c.Bind("user01@example.com", "Correct-Horse-1"); code != 0 {
			t.Fatalf("bind %d: %d", i, code)
		}
		c.Close()
	}
	c, err := dialFrom(t, e.ldapAddr, "198.51.100.1") // device B, elsewhere
	if err != nil {
		t.Fatal(err)
	}
	code2, _ := c.Bind("user01@example.com", "Second-Device-1")
	t.Logf("other device, correct password, after %d sign-ins of the first one: code %d", ldap.SuccessPerMin, code2)
	if code2 == 49 {
		t.Errorf("correct password answered 49 invalidCredentials (account_rate): clients will ask for / drop the stored password")
	}
}
