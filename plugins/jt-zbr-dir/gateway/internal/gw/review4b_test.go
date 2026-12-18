package gw

import (
	"net"
	"testing"
	"time"
)

// R4-5: pushLn.done is closed by two goroutines with an unsynchronised
// check-then-close (accept loop on error, and Close). Shutdown panics
// with "close of closed channel" now and then; here it is forced by
// repeating the shutdown sequence.
func TestR4PushListenerDoubleClose(t *testing.T) {
	a := &App{now: time.Now}
	for i := 0; i < 20000; i++ {
		l, err := net.Listen("tcp", "127.0.0.1:0")
		if err != nil {
			t.Fatal(err)
		}
		pl := a.pushListener(l)
		pl.Close()
	}
}
