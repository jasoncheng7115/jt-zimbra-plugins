package ldap

import (
	"testing"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldaptest"
)

// Round 16 proof tests (reviewer, scratch copy only).

// R16-A: signed-in connections are never evicted. register() looks for a
// victim only among unsigned connections, so once len(conns) reaches
// MaxConns with signed-in connections every newcomer is refused
// (conn_limit_total), also from a network that signed in before (known).
// A signed-in connection stays as long as it sends one cheap operation (a
// root DSE read) per idle timeout, up to MaxOpsPerConn. The only per-holder
// cap is MaxConnsPerCred (10) per credential, 3 credentials per person: with
// the default max_conns 500, 50 credentials (17 accounts of one tenant, from
// 25 /32s in 7 /24s for the per-address caps) shut every tenant out.
// Here max_conns is 10 (the minimum), so one credential is enough.
func TestR16BoundConnsFillServer(t *testing.T) {
	defer realCapFloor()()
	s, addr := r13Server(t, 10, 4)
	if code, _, err := r13Bind(addr, "192.0.2.1", "user02@example.com", "Correct-Horse-1"); err != nil || code != 0 {
		t.Fatalf("victim first sign-in: %d %v", code, err)
	}
	var held []*ldaptest.Client
	for i := 0; i < 10; i++ {
		tc, nc, err := dial11(addr, hostIn(wide48(60<<8|i), 1), false)
		if err != nil {
			t.Fatalf("holder conn %d: %v", i, err)
		}
		c := &ldaptest.Client{C: tc, Max: 1 << 20}
		if code, err := c.Bind("user01@example.com", "Correct-Horse-1"); err != nil || code != 0 {
			if i < PersonConnCap(s.State().Config) {
				t.Fatalf("holder bind %d: %d %v", i, code, err)
			} // (since round 19: over the person cap the connection stays unsigned, so it can be evicted)
		}
		held = append(held, c)
		t.Cleanup(func() { nc.Close() })
	}
	time.Sleep(100 * time.Millisecond)
	ok := 0
	for k := 0; k < 5; k++ {
		code, _, err := r13Bind(addr, "192.0.2.1", "user02@example.com", "Correct-Horse-1")
		t.Logf("victim (known network) attempt %d: code=%d err=%v", k, code, err)
		if err == nil && code == 0 {
			ok++
		}
	}
	if ok == 0 {
		t.Errorf("R16-A: %d signed-in connections of ONE credential hold every slot; the owner of another account, from a network that signed in before, is refused 5/5 (no signed-in connection is ever evicted)", len(held))
	}
}
