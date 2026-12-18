package gw

import (
	"fmt"
	"os"
	"sort"
	"sync"
	"testing"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldaptest"
)

// TestPerfScale checks SPEC 16.2 targets: 20000 people in 2000 OUs, snapshot
// push under a minute, search p95 under one second with concurrent clients.
// Run with JTDIR_PERF=1.
func TestPerfScale(t *testing.T) {
	if os.Getenv("JTDIR_PERF") == "" {
		t.Skip("set JTDIR_PERF=1")
	}
	e := newEnvOpt(t, true)
	code, m := e.post("/v1/push", "config", map[string]any{"domains": []string{"example.com", "example.org"}, "fields": []string{"department", "title", "telephoneNumber"},
		"daily_quota_account": 1000000, "daily_quota_ip": 1000000, "max_search_per_sec": 100, "max_conns_per_ip": 1000}, pushOpt{})
	mustOK(t, code, m)
	var es []map[string]any
	for i := 0; i < 20000; i++ {
		es = append(es, map[string]any{"id": hid(fmt.Sprint("p", i)), "type": "person", "domain": "example.com", "uid": fmt.Sprintf("u%05d", i),
			"mail": fmt.Sprintf("u%05d@example.com", i), "attrs": map[string][]string{"cn": {fmt.Sprintf("Name%05d Family%03d", i, i%997)},
				"sn": {fmt.Sprintf("Family%03d", i%997)}, "givenName": {fmt.Sprintf("Name%05d", i)}, "title": {"工程師"}, "department": {fmt.Sprintf("部門%04d", i%2000)}},
			"path": []string{fmt.Sprintf("區%02d", i%20), fmt.Sprintf("部門%04d", i%2000)}})
	}
	t0 := time.Now()
	code, m = e.post("/v1/push", "snapshot", map[string]any{"entries": es}, pushOpt{gzip: true})
	mustOK(t, code, m)
	push := time.Since(t0)
	var creds []any
	for w := 0; w < 20; w++ { // one credential per client (at most 10 connections per credential)
		creds = append(creds, shaCred(hid(fmt.Sprint("c", w)), hid(fmt.Sprint("p", w)), "Correct-Horse-1", 1))
	}
	code, m = e.post("/v1/push", "credentials", map[string]any{"creds": creds}, pushOpt{})
	mustOK(t, code, m)
	t.Logf("snapshot of 20000 people / 2000 OUs pushed in %v", push)
	if push > time.Minute {
		t.Errorf("snapshot push %v > 1 min", push)
	}
	var mu sync.Mutex
	var lat []time.Duration
	var wg sync.WaitGroup
	for w := 0; w < 20; w++ {
		wg.Add(1)
		go func(w int) {
			defer wg.Done()
			c, err := dialFrom(t, e.ldapAddr, hostIn(wide48(20<<8|w), 1))
			if err != nil {
				t.Error(err)
				return
			}
			if code, _ := c.Bind(fmt.Sprintf("u%05d@example.com", w), "Correct-Horse-1"); code != 0 {
				t.Error("bind", code)
				return
			}
			for i := 0; i < 25; i++ {
				q := fmt.Sprintf("Family%03d", (w*25+i)%997)
				f := ldaptest.Or(ldaptest.Sub("cn", q, nil, ""), ldaptest.Sub("mail", q, nil, ""), ldaptest.Sub("sn", q, nil, ""), ldaptest.Sub("givenName", q, nil, ""))
				s := time.Now()
				_, code, err := c.Search(ldaptest.SearchOp("ou=people,dc=directory", 2, 0, f))
				d := time.Since(s)
				if err != nil || (code != 0 && code != 4) {
					t.Error("search", code, err)
					return
				}
				mu.Lock()
				lat = append(lat, d)
				mu.Unlock()
			}
		}(w)
	}
	wg.Wait()
	sort.Slice(lat, func(i, j int) bool { return lat[i] < lat[j] })
	if len(lat) == 0 {
		t.Fatal("no searches")
	}
	p50, p95 := lat[len(lat)/2], lat[len(lat)*95/100]
	t.Logf("%d searches by 20 concurrent clients over 20000 people: p50 %v, p95 %v", len(lat), p50, p95)
	if p95 > time.Second {
		t.Errorf("p95 %v > 1 s", p95)
	}
}
