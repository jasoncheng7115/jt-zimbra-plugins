package auth

import (
	"context"
	"fmt"
	"math/rand"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

// Stress: random accounts/lanes, timeouts and cancellations; afterwards the
// pool must be empty (no leaked busy count or queue entries), concurrency
// never above slots, and every caller gets an answer.
func TestZZPoolStress(t *testing.T) {
	p := NewPool(3)
	var cur, peak atomic.Int64
	var wg sync.WaitGroup
	for i := 0; i < 400; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			ctx, cancel := context.WithCancel(context.Background())
			defer cancel()
			if i%5 == 0 {
				go func() { time.Sleep(time.Duration(rand.Intn(20)) * time.Millisecond); cancel() }()
			}
			_ = p.Do(ctx, time.Duration(rand.Intn(40))*time.Millisecond, fmt.Sprint("a", i%7), fmt.Sprint("l", i%3), func() {
				n := cur.Add(1)
				for {
					o := peak.Load()
					if n <= o || peak.CompareAndSwap(o, n) {
						break
					}
				}
				time.Sleep(time.Millisecond)
				cur.Add(-1)
			})
		}(i)
	}
	wg.Wait()
	p.mu.Lock()
	defer p.mu.Unlock()
	for _, c := range p.cls {
		if p.busy != 0 || len(c.order) != 0 || len(c.accts) != 0 {
			t.Fatalf("leak: busy %d order %d accts %d", p.busy, len(c.order), len(c.accts))
		}
	}
	if peak.Load() > 3 {
		t.Fatalf("peak %d > slots", peak.Load())
	}
	t.Logf("peak %d", peak.Load())
}

// Fairness skew: removing a timed-out lane before a.next skips a lane.
func TestZZPoolRemoveSkew(t *testing.T) {
	p := NewPool(1)
	block := make(chan struct{})
	started := make(chan struct{})
	go p.Do(context.Background(), time.Second, "x", "busy", func() { close(started); <-block })
	<-started
	var order []string
	var mu sync.Mutex
	var wg sync.WaitGroup
	enq := func(lane string, wait time.Duration) {
		wg.Add(1)
		go func() {
			defer wg.Done()
			if p.Do(context.Background(), wait, "acct", lane, func() { mu.Lock(); order = append(order, lane); mu.Unlock() }) != nil {
				mu.Lock()
				order = append(order, lane+"(timeout)")
				mu.Unlock()
			}
		}()
		time.Sleep(10 * time.Millisecond)
	}
	enq("A", time.Second)
	enq("A", time.Second)
	enq("B", 50*time.Millisecond)
	enq("C", time.Second)
	enq("D", time.Second)
	p.mu.Lock()
	p.cls[1].accts["acct"].next = 2 // as after serving A and B in an earlier round
	p.mu.Unlock()
	time.Sleep(100 * time.Millisecond) // B times out and is removed (index 1 < next)
	close(block)
	wg.Wait()
	t.Logf("service order: %v", order)
}
