package auth

import (
	"context"
	"crypto/sha256"
	"fmt"
	"net/netip"
	"sync"
	"testing"
	"time"

	"golang.org/x/crypto/argon2"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/dir"
)

func TestVerify(t *testing.T) {
	salt := []byte("0123456789abcdef")
	h := sha256.Sum256(append(append([]byte{}, salt...), "secret"...))
	c := &dir.Credential{Algo: "sha256", SaltBytes: salt, HashBytes: h[:]}
	if !Verify(c, []byte("secret")) || Verify(c, []byte("Secret")) || Verify(c, nil) {
		t.Error("sha256")
	}
	a := &dir.Credential{Algo: "argon2id", SaltBytes: salt, M: 64 * 1024, T: 3, P: 1}
	a.HashBytes = argon2.IDKey([]byte("pw"), salt, 3, 64*1024, 1, 32)
	if !Verify(a, []byte("pw")) || Verify(a, []byte("pw2")) {
		t.Error("argon2id")
	}
	if Verify(&dir.Credential{Algo: "md5"}, []byte("x")) {
		t.Error("unknown algo")
	}
}

func TestNet(t *testing.T) {
	a := Net(netip.MustParseAddr("2001:db8:1:2:3:4:5:6"))
	b := Net(netip.MustParseAddr("2001:db8:1:2:ffff::1"))
	if a != b || a.Bits() != 64 {
		t.Error("ipv6 /64", a, b)
	}
	if Net(netip.MustParseAddr("::ffff:192.0.2.4")).String() != "192.0.2.4/32" {
		t.Error("mapped v4")
	}
}

func TestLimiter(t *testing.T) {
	now := time.Unix(1_000_000, 0)
	l := NewLimiter()
	l.now = func() time.Time { return now }
	p := Policy{FailLimit: 3, FailWindow: 10 * time.Minute, BlockFor: 30 * time.Minute, BlockMax: 24 * time.Hour, AccountMaxDly: 5 * time.Second}
	ip := netip.MustParseAddr("2001:db8::1")
	for i := 0; i < 2; i++ {
		if o := l.Fail(ip, "acct", p); len(o.Blocks) != 0 {
			t.Fatal("blocked early")
		}
	}
	// a success in between must not reset the network's counter
	l.Success("other")
	o := l.Fail(netip.MustParseAddr("2001:db8::2"), "acct", p) // same /64
	if len(o.Blocks) != 1 || o.Blocks[0].Until-now.Unix() != 1800 || o.Blocks[0].Level != 1 {
		t.Fatal("first block", o)
	}
	if b, _ := l.Blocked(netip.MustParseAddr("2001:db8::99")); !b {
		t.Fatal("/64 not blocked")
	}
	if b, _ := l.Blocked(netip.MustParseAddr("2001:db8:0:1::1")); b {
		t.Fatal("other /64 blocked")
	}
	now = now.Add(31 * time.Minute)
	if b, _ := l.Blocked(ip); b {
		t.Fatal("block did not expire")
	}
	if got := l.Expired(); len(got) != 1 {
		t.Fatal("expired list", got)
	}
	for i := 0; i < 3; i++ {
		o = l.Fail(ip, "acct", p)
	}
	if len(o.Blocks) != 1 || o.Blocks[0].Until-now.Unix() != 3600 || o.Blocks[0].Level != 2 {
		t.Fatal("doubling", o)
	}
	if d := l.AccountDelay("acct", p); d != 4*time.Second { // 6 failures: 0.5s << 3
		t.Fatal("account delay", d)
	}
	// the gate spaces attempts across connections
	w1, ok1 := l.Gate("acct", "acct|a", p, 10*time.Second)
	w2, ok2 := l.Gate("acct", "acct|a", p, 10*time.Second)
	w3, ok3 := l.Gate("acct", "acct|a", p, 6*time.Second) // queue is 8s long
	if w4, ok4 := l.Gate("acct", "acct|b", p, time.Second); !ok4 || w4 != 0 {
		t.Fatal("other lane queued behind lane a", w4, ok4)
	}
	if !ok1 || !ok2 || ok3 || w1 != 0 || w2 != 4*time.Second || w3 != 0 {
		t.Fatal("gate", w1, ok1, w2, ok2, w3, ok3)
	}
	if w, ok := l.Gate("other", "other|a", p, time.Second); !ok || w != 0 {
		t.Fatal("other account gated")
	}
	if !l.Unblock(Net(ip)) {
		t.Fatal("unblock")
	}
}

func TestWidePrefix(t *testing.T) {
	now := time.Unix(1_000_000, 0)
	l := NewLimiter()
	l.now = func() time.Time { return now }
	p := Policy{FailLimit: 3, FailWindow: 10 * time.Minute, BlockFor: 30 * time.Minute, BlockMax: 24 * time.Hour, WideFactor: 5, WideAlertHour: 10}
	var alert string
	blockedWide := false
	// 15 failures, each from a different /64 of one /48: no /64 reaches 3
	for i := 0; i < 15; i++ {
		a := netip.MustParseAddr(fmt.Sprintf("2001:db8:1:%x::1", i))
		o := l.Fail(a, "", p)
		if o.WideAlert != "" {
			alert = o.WideAlert
		}
		for _, b := range o.Blocks {
			if b.Net == "2001:db8:1::/48" {
				blockedWide = true
			}
		}
	}
	if !blockedWide || alert != "2001:db8:1::/48" {
		t.Fatal("wide block / alert", blockedWide, alert)
	}
	if b, _ := l.Blocked(netip.MustParseAddr("2001:db8:1:ffff::5")); !b {
		t.Fatal("address in blocked /48 allowed")
	}
}

func TestPoolFairness(t *testing.T) {
	p := NewPool(1)
	ctx := context.Background()
	var mu sync.Mutex
	var order []string
	block := make(chan struct{})
	var wg sync.WaitGroup
	// occupy the slot
	wg.Add(1)
	go func() { defer wg.Done(); _ = p.Do(ctx, time.Second, "x", "n0", func() { <-block }) }()
	time.Sleep(20 * time.Millisecond)
	// account A queues 6 from 3 networks, then B queues 1
	for i := 0; i < 6; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			_ = p.Do(ctx, 5*time.Second, "A", fmt.Sprint("n", i%3), func() { mu.Lock(); order = append(order, "A"); mu.Unlock() })
		}(i)
		time.Sleep(5 * time.Millisecond)
	}
	wg.Add(1)
	go func() {
		defer wg.Done()
		_ = p.Do(ctx, 5*time.Second, "B", "m", func() { mu.Lock(); order = append(order, "B"); mu.Unlock() })
	}()
	time.Sleep(20 * time.Millisecond)
	close(block)
	wg.Wait()
	pos := -1
	for i, x := range order {
		if x == "B" {
			pos = i
		}
	}
	if pos < 0 || pos > 1 {
		t.Fatalf("B served at position %d of %v (want within the first two)", pos, order)
	}
	// a waiter that times out leaves no trace
	p2 := NewPool(1)
	hold := make(chan struct{})
	go func() { _ = p2.Do(ctx, time.Second, "x", "n", func() { <-hold }) }()
	time.Sleep(10 * time.Millisecond)
	if err := p2.Do(ctx, 20*time.Millisecond, "y", "n", func() {}); err != ErrBusy {
		t.Fatal("expected busy", err)
	}
	close(hold)
	if err := p2.Do(ctx, time.Second, "y", "n", func() {}); err != nil {
		t.Fatal("pool stuck after a timeout", err)
	}
}
