package auth

import (
	"context"
	"sync"
	"testing"
	"time"
)

// A flood of other names cannot keep a returning user (known network) out,
// and the known class cannot starve everyone else either.
func TestPoolKnownNetworksFirst(t *testing.T) {
	p := NewPool(1)
	hold := make(chan struct{})
	go p.Do(context.Background(), time.Second, "x", "n0", func() { <-hold }) // occupy the slot
	time.Sleep(20 * time.Millisecond)
	var mu sync.Mutex
	var order []string
	var wg sync.WaitGroup
	for i := 0; i < 20; i++ { // flood: 20 different names, queued first
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			_ = p.Do(context.Background(), 5*time.Second, string(rune('a'+i)), "flood", func() {
				mu.Lock()
				order = append(order, "flood")
				mu.Unlock()
			})
		}(i)
	}
	time.Sleep(20 * time.Millisecond)
	wg.Add(1)
	go func() {
		defer wg.Done()
		_ = p.DoPrio(context.Background(), 5*time.Second, "alice", "home", true, func() {
			mu.Lock()
			order = append(order, "alice")
			mu.Unlock()
		})
	}()
	time.Sleep(20 * time.Millisecond)
	close(hold)
	wg.Wait()
	if len(order) != 21 || order[0] != "alice" {
		t.Fatalf("known network not first: %v", order[:3])
	}
	// The other class still gets a turn after PrioRun known grants.
	p2 := NewPool(1)
	hold2 := make(chan struct{})
	go p2.Do(context.Background(), time.Second, "x", "n0", func() { <-hold2 })
	time.Sleep(20 * time.Millisecond)
	order = nil
	for i := 0; i < 8; i++ {
		wg.Add(2)
		go func(i int) {
			defer wg.Done()
			_ = p2.DoPrio(context.Background(), 5*time.Second, string(rune('k'+i)), "known", true, func() {
				mu.Lock()
				order = append(order, "k")
				mu.Unlock()
			})
		}(i)
		go func(i int) {
			defer wg.Done()
			_ = p2.Do(context.Background(), 5*time.Second, string(rune('A'+i)), "other", func() {
				mu.Lock()
				order = append(order, "o")
				mu.Unlock()
			})
		}(i)
	}
	time.Sleep(50 * time.Millisecond)
	close(hold2)
	wg.Wait()
	run := 0
	for _, x := range order[:8] {
		if x == "k" {
			run++
			if run > PrioRun {
				t.Fatalf("other class starved: %v", order)
			}
		} else {
			run = 0
		}
	}
	for _, c := range p2.cls {
		if len(c.order) != 0 || len(c.accts) != 0 {
			t.Fatal("leak")
		}
	}
}
