package gw

import (
	"context"
	"runtime"
	"testing"
	"time"
)

// Round 14 proof test (reviewer, scratch copy only).

// R14-B: knownBy (known network -> credential that made it known) is filled
// only in attach. LoadKnownNets restores the networks from the store without
// it, and the store keeps the rows of suspended credentials (DeleteCredKnown
// only drops credentials that are gone). After any restart, networks made
// known by a suspended credential are known again (emergency allow list,
// eviction priority), and revoking or suspending a credential no longer drops
// the networks it made known. Control: before the restart, suspension drops
// the network at once (emergency mode refuses it).
func TestR14KnownNetsSurviveRestart(t *testing.T) {
	e := newEnvOpt(t, true)
	e.seed()
	// The stolen credential c1 signs in from the attacker's network.
	c, err := dialFrom(t, e.ldapAddr, "192.0.2.1")
	if err != nil {
		t.Fatal(err)
	}
	if code, _ := c.Bind("user01@example.com", "Correct-Horse-1"); code != 0 {
		t.Fatalf("bind %d", code)
	}
	c.Close()
	// The admin suspends c1 and turns on emergency mode.
	e.push2("suspend", map[string]any{"creds": []string{hid("c1")}})
	e.push2("config", map[string]any{"domains": []string{"example.com", "example.org"}, "fields": []string{"department"}, "emergency": true})
	if _, err := dialFrom(t, e.ldapAddr, "192.0.2.1"); err == nil {
		t.Fatal("control: suspended credential's network still admitted in emergency mode before the restart")
	}
	if _, err := dialFrom(t, e.ldapAddr, "198.51.100.1"); err == nil {
		t.Fatal("control: unknown network admitted in emergency mode")
	}

	// Restart (same data dir).
	e.cancel()
	<-e.done
	a, err := New(e.app.Boot, e.logs)
	if err != nil {
		t.Fatal(err)
	}
	a.LDAP.FailDelay = 50 * time.Millisecond
	e.app = a
	ctx, cancel := context.WithCancel(context.Background())
	e.cancel = cancel
	e.done = make(chan error, 1)
	go func() { e.done <- a.Run(ctx) }()
	time.Sleep(300 * time.Millisecond)

	if _, err := dialFrom(t, e.ldapAddr, "198.51.100.1"); err == nil {
		t.Fatal("control after restart: unknown network admitted in emergency mode")
	}
	if _, err := dialFrom(t, e.ldapAddr, "192.0.2.1"); err == nil {
		t.Errorf("R14-B: after a restart the suspended credential's network is admitted in emergency mode again")
	}
	// Revoking c1 altogether does not drop it either (knownBy is empty after the load).
	e.push2("credentials", map[string]any{"creds": []any{
		argonCred(hid("c2"), hid("p2"), "Battery-Staple-2"),
		shaCred(hid("c3"), hid("other"), "Other-Domain-3", 1),
	}})
	if _, err := dialFrom(t, e.ldapAddr, "192.0.2.1"); err == nil {
		t.Errorf("R14-B: after a restart, revoking the credential does not drop its network either")
	}
	{ // stop the restarted app here: env cleanup only cancels the first one
		t0 := time.Now()
		e.cancel()
		select {
		case err := <-e.done:
			t.Logf("shutdown took %v err=%v", time.Since(t0), err)
		case <-time.After(8 * time.Second):
			buf := make([]byte, 1<<20)
			n := runtime.Stack(buf, true)
			t.Logf("shutdown stuck:\n%s", buf[:n])
		}
		e.done = make(chan error, 1)
		e.done <- nil
	}
}

func (e *env) push2(kind string, v any) {
	e.t.Helper()
	code, m := e.post("/v1/push", kind, v, pushOpt{})
	mustOK(e.t, code, m)
}
