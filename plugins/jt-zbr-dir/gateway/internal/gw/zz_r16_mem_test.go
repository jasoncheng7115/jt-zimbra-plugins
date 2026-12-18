package gw

import (
	"encoding/json"
	"fmt"
	"math"
	"os"
	"runtime"
	"runtime/debug"
	"testing"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/auth"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/dir"
)

func r16People(n int) []byte {
	es := make([]map[string]any, 0, n)
	for i := 0; i < n; i++ {
		es = append(es, map[string]any{
			"id": hid(fmt.Sprint("p", i)), "type": "person", "domain": "example.com", "uid": fmt.Sprintf("user%06d", i),
			"mail": fmt.Sprintf("firstname.lastname%06d@example.com", i),
			"attrs": map[string][]string{"cn": {fmt.Sprintf("Firstname Lastname %06d", i)}, "sn": {"Lastname"}, "givenName": {"Firstname"},
				"displayName": {fmt.Sprintf("Firstname Lastname %06d", i)}, "telephoneNumber": {"+886 2 1234 5678"}, "mobile": {"+886 912 345 678"},
				"title": {"Senior Engineer"}, "department": {"Research and Development"}, "company": {"Example Corporation Ltd"},
				"physicalDeliveryOfficeName": {"Taipei HQ 12F"}},
			"path": []string{"Taipei", "Research and Development", fmt.Sprintf("Team %d", i%50)},
		})
	}
	b, _ := json.Marshal(map[string]any{"entries": es})
	return b
}

func heap() uint64 {
	runtime.GC()
	runtime.GC()
	var m runtime.MemStats
	runtime.ReadMemStats(&m)
	return m.HeapAlloc
}

// R16 measurement: memory of one State at dir.MaxEntries, and the peak of a
// snapshot push (old state + body + first decode + build's decode + new state).
func TestR16SnapshotMemory(t *testing.T) {
	if os.Getenv("JTZ_MEM") == "" {
		t.Skip("JTZ_MEM=1")
	}
	n := dir.MaxEntries
	body := r16People(n)
	cfg := []byte(`{"domains":["example.com"],"fields":["telephoneNumber","mobile","title","department","company","physicalDeliveryOfficeName"]}`)
	h0 := heap()
	old, err := build(cfg, body, nil, false)
	if err != nil {
		t.Fatal(err)
	}
	h1 := heap()
	t.Logf("plain snapshot JSON %d MiB; one State with %d entries: %d MiB", len(body)>>20, old.Count(), (h1-h0)>>20)
	var s dir.Snapshot
	if err := strictJSON(body, &s); err != nil {
		t.Fatal(err)
	}
	st, err := build(cfg, body, nil, false)
	if err != nil {
		t.Fatal(err)
	}
	h2 := heap()
	t.Logf("live during apply(snapshot) (old state + body + safety-valve decode + new state), after GC: %d MiB", (h2-h0+uint64(len(body)))>>20)
	runtime.KeepAlive(old)
	runtime.KeepAlive(st)
	runtime.KeepAlive(s)
}

// R16-C: a snapshot push near the body limit (64 MiB plain JSON, about 115k
// entries of ordinary size) under the production memory limit (700 MiB,
// unit MemoryMax 1 GiB). Measures the heap peak of the second push (an old
// State is live).
func TestR16SnapshotPushPeak(t *testing.T) {
	if os.Getenv("JTZ_MEM") == "" {
		t.Skip("JTZ_MEM=1")
	}
	debug.SetMemoryLimit(700 << 20)
	defer debug.SetMemoryLimit(math.MaxInt64)
	e := newEnv(t)
	lc := *e.client
	lc.Timeout = 15 * time.Minute
	e.client = &lc
	code, m := e.post("/v1/push", "config", map[string]any{"domains": []string{"example.com"},
		"fields": []string{"telephoneNumber", "mobile", "title", "department", "company", "physicalDeliveryOfficeName"}}, pushOpt{})
	mustOK(t, code, m)
	n := dir.MaxEntries // (since the fix: the largest snapshot the gateway accepts)
	body := r16People(n)
	for len(body) > MaxPlainBody {
		n -= 2000
		body = r16People(n)
	}
	var raw map[string]any
	json.Unmarshal(body, &raw)
	t.Logf("%d entries, plain JSON %d MiB", n, len(body)>>20)
	code, m = e.post("/v1/push", "snapshot", raw, pushOpt{gzip: true})
	mustOK(t, code, m)
	raw = nil
	runtime.GC()
	var base runtime.MemStats
	runtime.ReadMemStats(&base)
	stop := make(chan struct{})
	var peak, peakSys uint64
	var gcs uint32
	done := make(chan struct{})
	go func() {
		defer close(done)
		for {
			select {
			case <-stop:
				return
			case <-time.After(5 * time.Millisecond):
			}
			var ms runtime.MemStats
			runtime.ReadMemStats(&ms)
			if ms.HeapAlloc > peak {
				peak = ms.HeapAlloc
			}
			if ms.Sys > peakSys {
				peakSys = ms.Sys
			}
			gcs = ms.NumGC
		}
	}()
	json.Unmarshal(body, &raw)
	// Failed binds from anyone keep the hash pool busy: 4 workers (the default) x 64 MiB Argon2.
	if os.Getenv("JTZ_ARGON") != "" {
		for w := 0; w < 4; w++ {
			go func() {
				for {
					select {
					case <-stop:
						return
					default:
						auth.Dummy([]byte("guess"))
					}
				}
			}()
		}
	}
	t0 := time.Now()
	code, m = e.post("/v1/push", "snapshot", raw, pushOpt{gzip: true})
	el := time.Since(t0)
	close(stop)
	<-done
	mustOK(t, code, m)
	t.Logf("idle heap with one State: %d MiB; second push took %v, heap peak %d MiB, Sys peak %d MiB, GCs during push %d",
		base.HeapAlloc>>20, el, peak>>20, peakSys>>20, gcs-base.NumGC)
	if peak > 1400<<20 {
		t.Errorf("R16-C: the largest accepted snapshot push needs a %d MiB heap, above the 1400 MiB memory limit (unit MemoryMax 2 GiB)", peak>>20)
	}
}
