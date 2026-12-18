package gw

import (
	"fmt"
	"net/netip"
	"sync"
	"testing"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldap"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldaptest"
)

// Round 5 proof tests (reviewer). Each test FAILS on the current code.

func awayFromMinuteEdge() {
	if s := time.Now().Second(); s > 40 {
		time.Sleep(time.Duration(61-s) * time.Second)
	}
}

// R5-1: the per-account-name hashing budget (BindsPerKeyPerMin, "h:"+key) is
// global. 30 wrong-password binds per minute on a victim's address, spread
// over enough sources to stay under every IP limit, make the owner's own
// correct bind fail (reason "throttled", answered 49). The owner's retries
// are then counted as failures of the owner's network, which gets blocked.
func TestR5OwnerLockedOutByAccountBudget(t *testing.T) {
	e := newEnvOpt(t, true)
	e.seed()
	code0, m0 := e.post("/v1/push", "config", map[string]any{"domains": []string{"example.com", "example.org"}, "ip_fail_limit": 3}, pushOpt{})
	mustOK(t, code0, m0)
	awayFromMinuteEdge()
	// Attacker: one wrong guess from each of 30 addresses in 30 /48s (one
	// failure per address: far below ip_fail_limit=10 and the /48 limit).
	var wg sync.WaitGroup
	for i := 0; i < ldap.BindsPerKeyPerMin; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			c, err := dialFrom(t, e.ldapAddr, hostIn(wide48(70<<8|i), 1))
			if err != nil {
				t.Error(err)
				return
			}
			c.Bind("user01@example.com", fmt.Sprintf("guess-%d", i))
		}(i)
	}
	wg.Wait()
	owner := "192.0.2.5"
	v, err := dialFrom(t, e.ldapAddr, owner)
	if err != nil {
		t.Fatal(err)
	}
	code, _ := v.Bind("user01@example.com", "Correct-Horse-1")
	t.Logf("owner's correct bind after 30 foreign guesses: code %d", code)
	if code != 0 {
		t.Errorf("owner's correct password refused (code %d) because strangers used up the account's budget", code)
	}
	// The owner's client retries on a new connection (ip_fail_limit is 3
	// here to keep the test short; with the default 10 it takes 10 retries).
	for i := 0; i < 2; i++ {
		c, err := dialFrom(t, e.ldapAddr, owner)
		if err != nil {
			t.Fatal(err)
		}
		c2, err := c.Bind("user01@example.com", "Correct-Horse-1")
		t.Logf("owner retry %d: %d %v", i, c2, err)
	}
	if b, _ := e.app.Limiter.Blocked(netip.MustParseAddr(owner)); b {
		t.Errorf("the owner's own network is now blocked after retrying the correct password")
	}
}

// R5-3: register() evicts for the total cap first and only then checks the
// per-network caps. A newcomer that is then refused (its own network already
// has UnboundPerNet young unsigned connections) has still closed someone
// else's connection. From one address, with three slots, every further
// connection attempt kills one more unsigned client of another network.
func TestR5RefusedNewcomerStillEvicts(t *testing.T) {
	e := newEnvOpt(t, true)
	e.seed()
	code, m := e.post("/v1/push", "config", map[string]any{"domains": []string{"example.com", "example.org"}, "max_conns": 10,
		"max_conns_per_ip": 100}, pushOpt{})
	mustOK(t, code, m)
	for i := 0; i < 5; i++ { // 5 signed-in sessions
		c, err := dialFrom(t, e.ldapAddr, hostIn(wide48(80<<8|i), 5))
		if err != nil {
			t.Fatal(err)
		}
		if code, _ := c.Bind("user01@example.com", "Correct-Horse-1"); code != 0 {
			t.Fatal("bind", code)
		}
	}
	var victims []*ldaptest.Client
	for i := 0; i < 5; i++ { // 5 clients that connected and are about to sign in
		c, err := dialFrom(t, e.ldapAddr, hostIn(wide48(81<<8|i), 5))
		if err != nil {
			t.Fatal(err)
		}
		victims = append(victims, c)
	}
	time.Sleep(ldap.MinUnboundAge + 300*time.Millisecond)
	refused := 0
	for i := 0; i < 8; i++ {
		if _, err := dialFrom(t, e.ldapAddr, "203.0.113.1"); err != nil {
			refused++
		}
		time.Sleep(50 * time.Millisecond)
	}
	n := 0
	for _, v := range victims {
		if alive(v) {
			n++
		}
	}
	t.Logf("attacker: 8 attempts from one address, %d refused; victims still connected: %d of 5", refused, n)
	if refused > 0 && 5-n > 8-refused {
		t.Errorf("%d refused connection attempts closed %d other clients' connections (only %d were admitted)", refused, 5-n, 8-refused)
	}
}
