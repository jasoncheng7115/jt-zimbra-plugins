package gw

import (
	"fmt"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/auth"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldap"
)

// A flood of different names from many networks fills the hash queue; a
// person signing in again from a network that signed in to that account
// before still gets in (it queues first), while the same person from a new
// network may be told "busy".
func TestKnownNetworkQueuesFirstUnderFlood(t *testing.T) {
	if testing.Short() {
		t.Skip("load")
	}
	e := newEnvOpt(t, true)
	e.seed()
	e.app.LDAP.FailDelay = 0
	e.app.LDAP.Pool = auth.NewPool(1)
	home := "192.0.2.1"
	c, err := dialFrom(t, e.ldapAddr, home)
	if err != nil {
		t.Fatal(err)
	}
	if code, _ := c.Bind("user01@example.com", "Correct-Horse-1"); code != 0 {
		t.Fatalf("first sign-in %d", code)
	}
	c.Close()

	var stop atomic.Bool
	var wg sync.WaitGroup
	for i := 0; i < 12; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			for k := 1; !stop.Load(); k++ {
				x, err := dialFrom(t, e.ldapAddr, hostIn(wide48((100+i)<<8+k/40%250), k%40+1))
				if err != nil {
					continue
				}
				x.Bind(fmt.Sprintf("flood-%d-%d@example.com", i, k), "x")
				x.Close()
			}
		}(i)
	}
	time.Sleep(3 * time.Second)
	okHome, busyHome := 0, 0
	for i := 0; i < 5; i++ {
		x, err := dialFrom(t, e.ldapAddr, home)
		if err != nil {
			t.Fatal(err)
		}
		code, _ := x.Bind("user01@example.com", "Correct-Horse-1")
		x.Close()
		switch code {
		case 0:
			okHome++
		case ldap.Busy:
			busyHome++
		}
	}
	okNew, busyNew := 0, 0 // control: the same person from a network never used before
	for i := 0; i < 5; i++ {
		x, err := dialFrom(t, e.ldapAddr, hostIn(wide48(56<<8|i), 1))
		if err != nil {
			t.Fatal(err)
		}
		code, _ := x.Bind("user01@example.com", "Correct-Horse-1")
		x.Close()
		switch code {
		case 0:
			okNew++
		case ldap.Busy:
			busyNew++
		}
	}
	stop.Store(true)
	wg.Wait()
	t.Logf("returning user from the known network during the flood: %d signed in, %d busy", okHome, busyHome)
	t.Logf("control, same person from new networks: %d signed in, %d busy", okNew, busyNew)
	if okHome < 4 {
		t.Errorf("known network kept out by a flood of other names: %d of 5 signed in", okHome)
	}
}
