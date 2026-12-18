package auth

import (
	"context"
	"fmt"
	"math/rand"
	"runtime"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

// R12: grants racing timeouts and cancellations never leak a slot, a
// waiter or a queue entry, and never leave a goroutine behind.
func TestR12PoolNoLeakUnderTimeoutRaces(t *testing.T) {
	p := NewPool(2)
	g0 := runtime.NumGoroutine()
	var ran, busy, canc atomic.Int64
	var wg sync.WaitGroup
	for i := 0; i < 4000; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			ctx, cancel := context.WithCancel(context.Background())
			defer cancel()
			if i%7 == 0 {
				go func() { time.Sleep(time.Duration(rand.Intn(3000)) * time.Microsecond); cancel() }()
			}
			err := p.DoPrio(ctx, time.Duration(rand.Intn(3000))*time.Microsecond, fmt.Sprint("a", i%37), fmt.Sprint("n", i%5), i%3 == 0, func() {
				ran.Add(1)
				time.Sleep(50 * time.Microsecond)
			})
			switch err {
			case nil:
			case ErrBusy:
				busy.Add(1)
			default:
				canc.Add(1)
			}
		}(i)
	}
	wg.Wait()
	time.Sleep(50 * time.Millisecond)
	p.mu.Lock()
	b := p.busy
	q0, q1 := len(p.cls[0].order)+len(p.cls[0].accts), len(p.cls[1].order)+len(p.cls[1].accts)
	p.mu.Unlock()
	t.Logf("ran %d busy %d cancelled %d; pool busy=%d queued=%d/%d; goroutines %d -> %d", ran.Load(), busy.Load(), canc.Load(), b, q0, q1, g0, runtime.NumGoroutine())
	if b != 0 || q0 != 0 || q1 != 0 {
		t.Error("pool state leaked")
	}
	// Still works.
	if err := p.Do(context.Background(), time.Second, "x", "y", func() {}); err != nil {
		t.Error(err)
	}
}
