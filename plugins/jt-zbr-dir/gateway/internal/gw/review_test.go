package gw

import (
	"net/netip"
	"sync"
	"testing"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldap"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldaptest"
)

// Regression tests for the 2026-12-16 security review of the gateway.

// Finding 1: a valid bind must not reset the network's failure counter.
func TestReviewSuccessKeepsIPCounter(t *testing.T) {
	e := newEnv(t)
	e.seed()
	code, m := e.post("/v1/push", "config", map[string]any{"domains": []string{"example.com", "example.org"}, "ip_fail_limit": 3}, pushOpt{})
	mustOK(t, code, m)
	c := dial(t, e.ldapAddr)
	for round := 0; round < 3; round++ {
		c.Bind("user01@example.com", "guess")
		c.Bind("jdoe@example.org", "Other-Domain-3")
	}
	if b, _ := e.app.Limiter.Blocked(netip.MustParseAddr("127.0.0.1")); !b {
		t.Fatal("interleaved successes kept the attacker unblocked")
	}
}

// Finding 3: DN forms must end with the base DN. Since round 14 every typed
// spelling has a throttle of its own, for real accounts exactly as for unknown
// names (a shared counter showed which spellings belong to one account); the
// IP and network blocks still count every failure.
func TestReviewNameSpellings(t *testing.T) {
	e := newEnv(t)
	e.seed()
	c := dial(t, e.ldapAddr)
	if code, _ := c.Bind("uid=user01,o=anything-random-123", "Correct-Horse-1"); code != ldap.InvalidCredentials {
		t.Error("foreign DN suffix accepted", code)
	}
	for _, n := range []string{"user01@example.com", "USER01", "uid=user01,ou=people,dc=directory", "mail=user01@example.com,ou=people,dc=directory"} {
		c.Bind(n, "wrong")
	}
	st := e.app.State()
	_, kReal, _ := st.Lookup("user01")
	_, kNone, _ := st.Lookup("nobody01")
	if kReal[:2] != kNone[:2] {
		t.Errorf("real and unknown names get keys of different kinds: %q vs %q", kReal, kNone)
	}
	_, kMail, _ := st.Lookup("user01@example.com")
	if kMail == kReal {
		t.Error("two spellings of a real account share a key (unknown names never do)")
	}
}

// Finding 4: parallel searches cannot overshoot the daily quota.
func TestReviewQuotaParallel(t *testing.T) {
	e := newEnv(t)
	e.seed()
	code, m := e.post("/v1/push", "config", map[string]any{"domains": []string{"example.com", "example.org"}, "daily_quota_account": 50,
		"daily_quota_ip": 1000000, "max_conns_per_ip": 100}, pushOpt{})
	mustOK(t, code, m)
	var cs []*ldaptest.Client
	for i := 0; i < 10; i++ {
		c := dial(t, e.ldapAddr)
		if code, _ := c.Bind("user01@example.com", "Correct-Horse-1"); code != 0 {
			t.Fatal("bind", code)
		}
		cs = append(cs, c)
	}
	var mu sync.Mutex
	total := 0
	var wg sync.WaitGroup
	start := make(chan struct{})
	for _, c := range cs {
		wg.Add(1)
		go func(c *ldaptest.Client) {
			defer wg.Done()
			<-start
			r, _, _ := c.Search(ldaptest.SearchOp("ou=people,dc=directory", 2, 0, ldaptest.Sub("cn", "Pe", nil, "")))
			mu.Lock()
			total += len(r)
			mu.Unlock()
		}(c)
	}
	close(start)
	wg.Wait()
	if total > 50 {
		t.Errorf("quota 50, returned %d", total)
	}
	// and an 11th connection for the same credential is refused
	c := dial(t, e.ldapAddr)
	if code, _ := c.Bind("user01@example.com", "Correct-Horse-1"); code != ldap.Busy { // (since round 20: "busy", the right password over the cap)
		t.Error("connections per credential not capped", code)
	}
}

// Finding 9: OUs of another tenant do not exist for this user.
func TestReviewCrossDomainOU(t *testing.T) {
	e := newEnv(t)
	e.seed()
	c := dial(t, e.ldapAddr)
	if code, _ := c.Bind("jdoe@example.org", "Other-Domain-3"); code != 0 {
		t.Fatal("bind", code)
	}
	_, rc, _ := c.Search(ldaptest.SearchOp("ou=業務部,ou=台北,ou=people,dc=directory", 0, 0, ldaptest.Pres("objectClass")))
	_, rc2, _ := c.Search(ldaptest.SearchOp("ou=不存在,ou=台北,ou=people,dc=directory", 0, 0, ldaptest.Pres("objectClass")))
	if rc != ldap.NoSuchObject || rc2 != ldap.NoSuchObject {
		t.Error("other tenant's OU visible", rc, rc2)
	}
}

// Finding 2: unauthenticated connections may use only half of the slots.
func TestReviewUnboundSlots(t *testing.T) {
	e := newEnv(t)
	e.seed()
	code, m := e.post("/v1/push", "config", map[string]any{"domains": []string{"example.com", "example.org"}, "max_conns": 10,
		"max_conns_per_ip": 100}, pushOpt{})
	mustOK(t, code, m)
	var open []*ldaptest.Client
	refused := 0
	for i := 0; i < 8; i++ {
		c, err := ldaptest.Dial(e.ldapAddr)
		if err != nil {
			refused++
			continue
		}
		// a root DSE read proves the connection is really served
		if _, _, err := c.Search(ldaptest.SearchOp("", 0, 0, ldaptest.Pres("objectClass"))); err != nil {
			refused++
			c.Close()
			continue
		}
		open = append(open, c)
	}
	for _, c := range open {
		defer c.Close()
	}
	if len(open) != 3 || refused != 5 {
		t.Errorf("unbound slots per address: open=%d refused=%d (want 3/5)", len(open), refused)
	}
	// a signed-in user still gets in once one unbound client binds
	if code, _ := open[0].Bind("user01@example.com", "Correct-Horse-1"); code != 0 {
		t.Fatal("bind", code)
	}
	c := dial(t, e.ldapAddr)
	if code, _ := c.Bind("user02@example.com", "Battery-Staple-2"); code != 0 {
		t.Error("slot freed by binding not reusable", code)
	}
}
