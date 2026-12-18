package ldap

import (
	"fmt"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldaptest"
)

// Round 15 proof tests (reviewer, scratch copy only).

// dnSpelling returns the k-th spelling of the DN "<attr>=<value>,ou=people,dc=directory":
// k spaces after the first comma. ParseDN ignores them (the same DN), but the
// throttling key "dn:"+Fold(typed text) differs for every k.
func dnSpelling(attr, value string, k int) string {
	return attr + "=" + value + "," + strings.Repeat(" ", k) + "ou=people,dc=directory"
}

// R15-A: dir.Lookup returns the throttling key "dn:"+Fold(typed text) when the
// name is an entry's own DN (uid=<entry id>,[ou=...,]<base>), not a key built
// from the parsed DN. ParseDN ignores spaces after a comma, accepts ';' for
// ',' and hex escapes, so a person's entry DN has an unbounded number of keys.
// Every per-account limit keys on this string: the account delay
// (Limiter.Gate), the hash budget (60 per minute and /24), the one-hash lane
// and the pool's per-account fairness. Anyone who knows the entry DN (the
// password holder; any colleague who can search the person) resets all of
// them by re-spelling it. Eight failed binds on user01's entry DN, each spelled
// differently and from its own /24, leave the account delay at zero; the same
// eight on the email form raise it to the cap.
// It is also a (weak) oracle: an unknown uid=<hex>,<base> falls through to
// the uid branch and gets one canonical key ("n:<hex>"), so for an unknown id
// the delay does build up across spellings, for a real one it does not.
func TestR15DNSpellingsSplitAccountKey(t *testing.T) {
	s, addr := r14Server(t, 4)
	st := s.State()
	p := s.Policy(st.Config)
	realDN := st.Entry(fmt.Sprintf("%032x", 1)).DN() // uid=<id>,ou=people,dc=directory
	realID := fmt.Sprintf("%032x", 1)
	fakeID := fmt.Sprintf("%032x", 0xabcdef)
	if realDN != "uid="+realID+",ou=people,dc=directory" {
		t.Fatalf("unexpected DN %q", realDN)
	}
	// Control: eight failures on the email form delay it.
	var wg sync.WaitGroup
	for i := 0; i < 8; i++ {
		wg.Add(1)
		go func(i int) { defer wg.Done(); r14Fail(t, addr, wide48(150<<8|i), "user02@example.com") }(i)
	}
	wg.Wait()
	_, kc, _ := st.Lookup("user02@example.com")
	if s.Limiter.AccountDelay(kc, p) == 0 {
		t.Fatal("control: eight failures on the email form left no delay")
	}
	delays := map[string][2]time.Duration{}
	for wi, id := range []string{realID, fakeID} {
		for i := 0; i < 8; i++ {
			wg.Add(1)
			go func(i int) {
				defer wg.Done()
				r14Fail(t, addr, wide48((160+wi)<<8|i), dnSpelling("uid", id, i))
			}(i)
		}
		wg.Wait()
		e, k0, _ := st.Lookup(dnSpelling("uid", id, 0))
		_, k9, _ := st.Lookup(dnSpelling("uid", id, 9))
		delays[id] = [2]time.Duration{s.Limiter.AccountDelay(k0, p), s.Limiter.AccountDelay(k9, p)}
		t.Logf("entry found=%v key0=%q key9=%q delay(spelling 0)=%v delay(new spelling)=%v", e != nil, k0, k9, delays[id][0], delays[id][1])
	}
	if delays[realID][1] == 0 {
		t.Errorf("R15-A: eight failures on user01's entry DN under eight spellings leave its account delay at zero: every per-account limit is reset by re-spelling the DN")
	}
	if (delays[realID][1] == 0) != (delays[fakeID][1] == 0) {
		t.Errorf("R15-A: the delay builds up across DN spellings for an unknown id (%v) but not for a real entry (%v): the key shows which entry DNs exist",
			delays[fakeID][1], delays[realID][1])
	}
}

// R15-B: a known unsigned connection is protected from unknown newcomers for
// its first KnownProtect (2 s) and during a bind. That is a per-connection
// window, so a holder of one valid password who opens a new connection from a
// known address every 100 ms (20 per 2 s, the test has 10 unsigned slots;
// production 250 slots needs about 125 per second from ~84 known /32s in 25
// /24s) keeps every unsigned slot protected: the holder's own newcomers evict
// its older connections, nobody else's. Newcomers from unknown networks
// (first-time users, users on a new address) are all refused; no failure is
// ever counted. R14-D used one connection per 250 ms (8 protected of 10
// slots), which is why it passes. Controls as in R14-D.
func TestR15HolderChurnKeepsSlots(t *testing.T) {
	_, addr := r13Server(t, 20, 4)
	login := func(src, name string) bool {
		tc, nc, err := dial11(addr, src, false)
		if err != nil {
			return false
		}
		defer nc.Close()
		c := &ldaptest.Client{C: tc, Max: 1 << 20}
		code, err := c.Bind(name, "Correct-Horse-1")
		return err == nil && code == 0
	}
	for i := 1; i <= 4; i++ {
		if !login(hostIn(docNet24[0], i), "user01@example.com") {
			t.Fatal("holder sign-in")
		}
	}
	ok := 0
	for k := 0; k < 5; k++ {
		if login(hostIn(wide48(97<<8|k), 1), "user02@example.com") {
			ok++
		}
	}
	t.Logf("control, no holder: newcomers from unknown networks signed in %d/5", ok)

	stop := make(chan struct{})
	var wg sync.WaitGroup
	var held, refusedOwn atomic.Int32
	wg.Add(1)
	go func() {
		defer wg.Done()
		for i := 0; ; i++ {
			select {
			case <-stop:
				return
			case <-time.After(100 * time.Millisecond):
			}
			go func(i int) {
				_, nc, err := dial11(addr, hostIn(docNet24[0], 1+i%4), false)
				if err != nil {
					refusedOwn.Add(1)
					return
				}
				held.Add(1)
				go func() { <-stop; nc.Close() }()
				buf := make([]byte, 64)
				for {
					if _, err := nc.Read(buf); err != nil {
						return
					}
				}
			}(i)
		}
	}()
	time.Sleep(3 * time.Second)
	newOK, newN := 0, 20
	for k := 0; k < newN; k++ {
		if login(hostIn(wide48(98<<8|k), 1), "user02@example.com") {
			newOK++
		}
		time.Sleep(200 * time.Millisecond)
	}
	close(stop)
	wg.Wait()
	t.Logf("holder: %d connections opened, %d refused; newcomers from unknown networks signed in %d/%d",
		held.Load(), refusedOwn.Load(), newOK, newN)
	if ok == 5 && newOK <= newN/4 {
		t.Errorf("R15-B: a password holder churning connections from 4 known addresses keeps newcomers from unknown networks out (%d/%d signed in)", newOK, newN)
	}
}
