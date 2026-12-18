package gw

import (
	"crypto/rand"
	"encoding/base64"
	"fmt"
	"net/netip"
	"os"
	"sort"
	"strconv"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"golang.org/x/crypto/argon2"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/auth"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldap"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldaptest"
)

// Round 7 proof tests (reviewer, scratch copy only).

// argonMax is a self-set password at the costliest allowed parameters
// (the same as the dummy hash, SPEC 6.1 example m=64 MB).
func argonMax(id, owner, pw string) map[string]any {
	salt := make([]byte, 16)
	rand.Read(salt)
	h := argon2.IDKey([]byte(pw), salt, 3, 64*1024, 1, 32)
	return map[string]any{"id": id, "owner": owner, "device": "Phone", "algo": "argon2id", "m": 64 * 1024, "t": 3, "p": 1,
		"salt": base64.StdEncoding.EncodeToString(salt), "hash": base64.StdEncoding.EncodeToString(h), "rev": 1}
}

// R7-1: round 6 gave every bind one pool turn, but the work inside the turn
// still differs (unknown name: 1 dummy hash; account: one hash per
// credential) and the failure floor is counted from the start of the bind.
// Once the queue wait W exceeds floor - hash time, the answer leaves at
// start + W + work: accounts with three self-set passwords answer about two
// hash times later than unknown names, accounts with a system (sha256)
// password about one hash time earlier.
func TestR7HashWorkVisibleUnderLoad(t *testing.T) {
	if os.Getenv("JTZ_TIMING") == "" {
		t.Skip("long load-timing test: run with JTZ_TIMING=1 (not under -race)")
	}
	if testing.Short() {
		t.Skip("timing")
	}
	L := 5
	if v := os.Getenv("R7_LOAD"); v != "" {
		L, _ = strconv.Atoi(v)
	}
	e := newEnvOpt(t, true)
	e.seed()
	e.app.LDAP.FailDelay = 0 // production floor
	e.app.LDAP.Pool = auth.NewPool(1)
	creds := []any{shaCred(hid("c1"), hid("p1"), "Correct-Horse-1", 1)}
	for i := 10; i < 14; i++ { // three self-set passwords each
		for d := 0; d < 3; d++ {
			creds = append(creds, argonMax(hid(fmt.Sprint("m", i, d)), hid(fmt.Sprint("p", i)), fmt.Sprint("Pw-", i, d)))
		}
	}
	for i := 20; i < 24; i++ { // one system password each
		creds = append(creds, shaCred(hid(fmt.Sprint("s", i)), hid(fmt.Sprint("p", i)), fmt.Sprint("Sys-", i), 1))
	}
	code, m := e.post("/v1/push", "credentials", map[string]any{"creds": creds}, pushOpt{})
	mustOK(t, code, m)

	var stop atomic.Bool
	var wg sync.WaitGroup
	for i := 0; i < L; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			for k := 1; !stop.Load(); k++ {
				c, err := dialFrom(t, e.ldapAddr, hostIn(wide48(90<<8+i*10+k/40), k%40+1))
				if err != nil {
					continue
				}
				c.Bind(fmt.Sprintf("nobody-%d-%d@example.com", i, k), "x")
				c.Close()
			}
		}(i)
	}
	time.Sleep(3 * time.Second)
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
	var unk, multi, sys []time.Duration
	busy := [3]int{}
	n := 0
	for r := 0; r < 2; r++ {
		for i := 0; i < 4; i++ {
			n++
			d, c := probe(hostIn(wide48(91<<8|n), 1), fmt.Sprintf("ghost%02d-%d@example.com", i, r))
			if c == ldap.Busy {
				busy[0]++
			} else {
				unk = append(unk, d)
			}
			d, c = probe(hostIn(wide48(92<<8|n), 1), fmt.Sprintf("user%02d@example.com", 10+i))
			if c == ldap.Busy {
				busy[1]++
			} else {
				multi = append(multi, d)
			}
			d, c = probe(hostIn(wide48(93<<8|n), 1), fmt.Sprintf("user%02d@example.com", 20+i))
			if c == ldap.Busy {
				busy[2]++
			} else {
				sys = append(sys, d)
			}
		}
	}
	stop.Store(true)
	wg.Wait()
	med := func(x []time.Duration) time.Duration {
		if len(x) == 0 {
			return 0
		}
		y := append([]time.Duration{}, x...)
		sort.Slice(y, func(i, j int) bool { return y[i] < y[j] })
		return y[len(y)/2]
	}
	t.Logf("floor %v, hashWait %v", e.app.LDAP.FailFloorForTest(), e.app.LDAP.HashWaitForTest())
	t.Logf("unknown names        : %v median %v busy %d", unk, med(unk), busy[0])
	t.Logf("3 self-set passwords : %v median %v busy %d", multi, med(multi), busy[1])
	t.Logf("1 system password    : %v median %v busy %d", sys, med(sys), busy[2])
	gap := 300 * time.Millisecond
	if med(multi)-med(unk) > gap || med(unk)-med(sys) > gap {
		t.Errorf("answer time depends on the account's credentials under load (unknown %v, 3 argon2 %v, 1 sha256 %v)", med(unk), med(multi), med(sys))
	}
}

// R7-2: a bind that is answered "busy" without hashing and without counting
// a failure (hashing budget used up, or success cap) still marks the
// connection as "binding" for the whole failure floor, and binding
// connections are never evicted. A holder of one valid password uses up the
// budget of its own account name from a network (60 binds, all successful,
// all within the success cap), then keeps unsigned connections busy with
// back-to-back binds that cost nothing (any password, no failure counted).
// Those connections are never chosen for eviction, so every new client is
// refused while the unsigned pool is full.
func TestR7BusyBindsHoldUnsignedSlots(t *testing.T) {
	e := newEnvOpt(t, true)
	e.seed()
	code, m := e.post("/v1/push", "config", map[string]any{"domains": []string{"example.com", "example.org"}, "max_conns": 20,
		"max_conns_per_ip": 100}, pushOpt{})
	mustOK(t, code, m)
	e.app.LDAP.FailDelay = 1500 * time.Millisecond // production floor (FailFloor)
	awayFromMinuteEdge()
	// 1. Use up the hashing budget of "user01" for 192.0.2.0/24: 60 correct binds.
	for i := 0; i < ldap.BindsPerKeyPerMin; i++ {
		c, err := dialFrom(t, e.ldapAddr, fmt.Sprintf("192.0.2.%d", 1+i%4))
		if err != nil {
			t.Fatal(err)
		}
		if code, _ := c.Bind("user01@example.com", "Correct-Horse-1"); code != 0 {
			t.Fatalf("setup bind %d: %d", i, code)
		}
		c.Close()
	}
	// 2. Hold the unsigned pool (max_conns/2 = 10) with 10 connections from
	// the same /24 that pipeline binds (wrong password: no failure counted).
	var stop atomic.Bool
	var wg sync.WaitGroup
	var busyAnswers, fails atomic.Int64
	for i := 0; i < 10; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			src := fmt.Sprintf("192.0.2.%d", 10+i/3) // 3 per address, 10 per /24
			for !stop.Load() {
				c, err := dialFrom(t, e.ldapAddr, src)
				if err != nil {
					time.Sleep(20 * time.Millisecond)
					continue
				}
				// Pipeline 8 binds so there is no gap between them.
				var batch []byte
				for k := 0; k < 8; k++ {
					req, _ := c.Msg(ldaptest.BindOp("user01@example.com", "nope"))
					batch = append(batch, req...)
				}
				if c.Send(batch) != nil {
					c.Close()
					continue
				}
				for k := 0; k < 8 && !stop.Load(); k++ {
					p, err := c.Read()
					if err != nil {
						break
					}
					_, code, _ := ldaptest.Result(p)
					if code == ldap.Busy {
						busyAnswers.Add(1)
					} else {
						fails.Add(1)
					}
				}
				c.Close()
			}
		}(i)
	}
	time.Sleep(ldap.MinUnboundAge + 500*time.Millisecond)
	ok, refused := 0, 0
	N := 15
	if v := os.Getenv("R7_N"); v != "" {
		N, _ = strconv.Atoi(v)
	}
	for i := 0; i < N; i++ {
		v, err := dialFrom(t, e.ldapAddr, hostIn(wide48(200<<8|i), 5))
		if err != nil || !alive(v) {
			refused++
		} else {
			ok++
			v.Close()
		}
		time.Sleep(300 * time.Millisecond)
	}
	stop.Store(true)
	wg.Wait()
	blocked, _ := e.app.Limiter.Blocked(netip.MustParseAddr("192.0.2.10"))
	t.Logf("holder: %d busy answers, %d other answers, holder network blocked: %v; newcomers admitted %d, refused %d",
		busyAnswers.Load(), fails.Load(), blocked, ok, refused)
	if refused > ok {
		t.Errorf("free busy binds keep unsigned slots from eviction: %d of %d new clients refused", refused, N)
	}
}

// R7-3: a signed-in connection older than the sign-in deadline that binds
// again (re-authentication on a pooled connection) gets no answer when that
// bind does not succeed: the connection is unsigned again during the bind, so
// the reply's write deadline is the long-past sign-in deadline. A wrong
// password closes the connection instead of answering 49; the success cap's
// "busy, try again" (51) never reaches the client either.
func TestR7RebindOnOldConnectionNoAnswer(t *testing.T) {
	if testing.Short() {
		t.Skip("slow")
	}
	e := newEnvOpt(t, true)
	e.seed()
	c, err := dialFrom(t, e.ldapAddr, "192.0.2.1")
	if err != nil {
		t.Fatal(err)
	}
	if code, _ := c.Bind("user01@example.com", "Correct-Horse-1"); code != 0 {
		t.Fatal(code)
	}
	time.Sleep(ldap.UnboundTimeout + 500*time.Millisecond)
	if !alive(c) {
		t.Fatal("bound connection died")
	}
	code, err := c.Bind("user01@example.com", "wrong")
	t.Logf("rebind with a wrong password on an 11 s old connection: code %d err %v", code, err)
	if err != nil {
		t.Errorf("no 49 answer on rebind (connection dropped): %v", err)
	}
}

var _ = ldaptest.Dial
