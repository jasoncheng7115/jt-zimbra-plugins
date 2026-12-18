package ldap

import (
	"fmt"
	"net"
	"os"
	"strconv"
	"sync"
	"testing"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldaptest"
)

// Round 18 proof tests (reviewer, scratch copy only).

// r18Owner returns s.byOwner[id] under the lock.
func r18Owner(s *Server, id string) int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.byOwner[id]
}

// R18-1: an unsigned connection evicted while its bind waits (here: the
// account-delay queue, Limiter.Gate, which a stranger fills by failing three
// times on the name) keeps going: s.sleep returns at once on the cancelled
// context, the free pool grants the turn even though ctx is done, the right
// password attaches (byOwner++), the answer write fails on the closed socket
// and unregister skips the byOwner decrement because evictLocked marked the
// connection evicted. byOwner is never swept: every such eviction costs the
// person one of MaxConnsPerPerson for the life of the process; after 20 the
// person cannot sign in at all (too_many_sessions, answered 49).
func TestR18EvictedBindLeaksPersonCount(t *testing.T) {
	s, addr := r13Server(t, 20, 2) // max_conns 20: unsigned cap 10
	owner := fmt.Sprintf("%032x", 1)
	// A stranger fails 4 times on the owner's name (other addresses): account delay 1 s.
	var wg sync.WaitGroup
	for i := 0; i < 4; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			_, _, _ = r13Bind(addr, hostIn(wide48(40<<8|i), 1), "user01@example.com", "wrong")
		}(i)
	}
	wg.Wait()
	rounds := 3
	if v, err := strconv.Atoi(os.Getenv("R18_ROUNDS")); err == nil {
		rounds = v
	}
	for r := 0; r < rounds; r++ {
		src := hostIn(wide48(70<<8|r), 1) // the owner, from a network not yet known (new device / mobile IP)
		tb, nb, err := dial11(addr, src, false)
		if err != nil {
			t.Fatal(err)
		}
		ta, na, err := dial11(addr, src, false)
		if err != nil {
			t.Fatal(err)
		}
		ca := &ldaptest.Client{C: ta, Max: 1 << 20}
		if code, err := ca.Bind("user01@example.com", "Correct-Horse-1"); code != 0 {
			t.Errorf("R18-1: round %d: the owner's right password is refused (%d %v); byOwner[user01] = %d with no connection open: locked out until restart",
				r, code, err, r18Owner(s, owner))
			na.Close()
			nb.Close()
			return
		}
		na.Close() // the device's first connection is done (or another device signs in): B is the only one
		// B binds right after A from the same address: it waits ~1 s in the owner's Gate lane.
		cb := &ldaptest.Client{C: tb, Max: 1 << 20}
		m, _ := cb.Msg(ldaptest.BindOp("user01@example.com", "Correct-Horse-1"))
		_ = cb.Send(m)
		time.Sleep(600 * time.Millisecond) // B is now older than MinUnboundAge
		// Strangers (no password) fill the unsigned slots; the next newcomer evicts the oldest: B.
		var raw []net.Conn
		for i := 0; i < 11; i++ {
			_, nc, err := dial11(addr, hostIn(wide48((80+r)<<8|i), 9), false)
			if err == nil {
				raw = append(raw, nc)
			}
		}
		time.Sleep(1500 * time.Millisecond)
		for _, c := range raw {
			c.Close()
		}
		na.Close()
		nb.Close()
		deadline := time.Now().Add(5 * time.Second)
		for time.Now().Before(deadline) && s.ConnCount() != 0 {
			time.Sleep(50 * time.Millisecond)
		}
		t.Logf("round %d: connections open %d, byOwner[user01] = %d", r, s.ConnCount(), r18Owner(s, owner))
	}
	n0 := r18Owner(s, owner)
	code, _, _ := r13Bind(addr, "192.0.2.1", "user01@example.com", "Correct-Horse-1")
	time.Sleep(200 * time.Millisecond)
	if n0 >= MaxConnsPerPerson && code == 0 {
		t.Log("unexpected: sign-in still allowed")
	}
	t.Logf("after %d rounds: a fresh sign-in of user01 with the right password answers %d", rounds, code)
	if n := r18Owner(s, owner); n != 0 {
		t.Errorf("R18-1: no connection open, yet byOwner[user01] = %d (leaked: the person has %d of %d signed-in slots left until restart)",
			n, MaxConnsPerPerson-n, MaxConnsPerPerson)
	}
}

// R18-3: when the server is full of signed-in connections, only a newcomer
// from a known network may evict one, at most one a second in all
// (boundEvictAt). That second's eviction goes to whichever known newcomer
// arrives first, and a password holder's newcomers are known too: a holder
// (here user02, one tenant's account, holding the server's signed-in slots
// and opening bare TCP connections from its own known addresses in a loop)
// takes every second's eviction and keeps the slot it frees with an unsigned
// connection younger than MinUnboundAge, which nobody can evict. A returning
// user of another account (known network, right password) stays locked out:
// the round-16 guarantee ("a few password holders cannot keep everyone else
// out") no longer holds. Control: the same holders without the loop.
func TestR18HolderTakesEvictionBudget(t *testing.T) {
	run := func(spam bool) (ok, tries int) {
		s, addr := r13Server(t, 10, 2)
		pw := "Correct-Horse-1"
		// The returning user signed in from 192.0.2.9 before.
		if code, _, err := r13Bind(addr, "192.0.2.9", "user01@example.com", pw); code != 0 {
			t.Fatalf("setup user01: %d %v", code, err)
		}
		// The holder's addresses are known (it signed in from each).
		for i := 0; i < 6; i++ {
			if code, _, err := r13Bind(addr, hostIn(wide48(60<<8|i), 1), "user02@example.com", pw); code != 0 {
				t.Fatalf("setup user02: %d %v", code, err)
			}
		}
		stop := make(chan struct{})
		var wg sync.WaitGroup
		// Holders: 10 signed-in connections, each reconnecting as soon as it is evicted.
		for h := 0; h < 10; h++ {
			wg.Add(1)
			go func(h int) {
				defer wg.Done()
				for {
					select {
					case <-stop:
						return
					default:
					}
					tc, nc, err := dial11(addr, hostIn(wide48(60<<8|h%2), 1), false)
					if err != nil {
						time.Sleep(5 * time.Millisecond)
						continue
					}
					c := &ldaptest.Client{C: tc, Max: 1 << 20}
					if code, err := c.Bind("user02@example.com", pw); err != nil || code != 0 {
						nc.Close()
						time.Sleep(5 * time.Millisecond)
						continue
					}
					go func() { <-stop; nc.Close() }()
					var b [1]byte
					_ = nc.SetReadDeadline(time.Time{})
					_, _ = nc.Read(b[:]) // until evicted
					nc.Close()
				}
			}(h)
		}
		time.Sleep(time.Second)
		if spam {
			// Bare connections from the holder's known addresses, one every 2 ms.
			wg.Add(1)
			go func() {
				defer wg.Done()
				k := 0
				for {
					select {
					case <-stop:
						return
					default:
					}
					nc, err := net.Dial("tcp", addr)
					if err == nil {
						_, _ = nc.Write(pp2(hostIn(wide48(60<<8|(2+k%4)), 1)))
						go func() { time.Sleep(700 * time.Millisecond); nc.Close() }()
					}
					k++
					time.Sleep(2 * time.Millisecond)
				}
			}()
			time.Sleep(time.Second)
		}
		for i := 0; i < 12; i++ {
			tries++
			code, _, err := r13Bind(addr, "192.0.2.9", "user01@example.com", pw)
			if err == nil && code == 0 {
				ok++
			}
			time.Sleep(700 * time.Millisecond)
		}
		close(stop)
		wg.Wait()
		_ = s
		return ok, tries
	}
	cOK, cN := run(false)
	aOK, aN := run(true)
	t.Logf("returning user01 (known network, right password) on a server full of user02's signed-in connections: control %d/%d signed in; with user02's bare-connection loop %d/%d",
		cOK, cN, aOK, aN)
	if aOK*2 < cOK {
		t.Errorf("R18-3: a password holder's newcomer loop takes the one-a-second eviction: the returning user signs in %d/%d times (control %d/%d)", aOK, aN, cOK, cN)
	}
}
