// Package stats aggregates counters per hour (SPEC 17.1). The Zimbra side
// pulls finished and current hours together with the events.
package stats

import (
	"sort"
	"sync"
	"time"
)

// Latency bucket upper bounds in milliseconds; the last bucket is open.
var Buckets = []int64{1, 2, 5, 10, 20, 50, 100, 200, 500, 1000, 2000, 5000}

// Hour is one hour of counters.
type Hour struct {
	Hour      int64            `json:"hour"` // unix seconds at the start of the hour (UTC)
	Counters  map[string]int64 `json:"counters"`
	Latency   []int64          `json:"latency"` // search latency histogram, len(Buckets)+1
	PeakConns int64            `json:"peak_conns"`
}

// Stats is the live aggregator.
type Stats struct {
	mu    sync.Mutex
	hours map[int64]*Hour
	now   func() time.Time
}

// New returns an empty aggregator.
func New() *Stats { return &Stats{hours: map[int64]*Hour{}, now: time.Now} }

func (s *Stats) cur() *Hour {
	h := s.now().UTC().Truncate(time.Hour).Unix()
	x := s.hours[h]
	if x == nil {
		x = &Hour{Hour: h, Counters: map[string]int64{}, Latency: make([]int64, len(Buckets)+1)}
		s.hours[h] = x
	}
	return x
}

// Inc adds n to a counter in the current hour.
func (s *Stats) Inc(name string, n int64) {
	s.mu.Lock()
	defer s.mu.Unlock()
	h := s.cur()
	if _, ok := h.Counters[name]; !ok && len(h.Counters) >= 256 {
		return
	}
	h.Counters[name] += n
}

// Latency records one search latency.
func (s *Stats) Latency(d time.Duration) {
	ms := d.Milliseconds()
	i := sort.Search(len(Buckets), func(i int) bool { return ms <= Buckets[i] })
	s.mu.Lock()
	defer s.mu.Unlock()
	s.cur().Latency[i]++
}

// Conns records the current connection count for the peak.
func (s *Stats) Conns(n int64) {
	s.mu.Lock()
	defer s.mu.Unlock()
	h := s.cur()
	if n > h.PeakConns {
		h.PeakConns = n
	}
}

// Snapshot returns copies of hours at or after since, oldest first, and
// drops hours older than keep.
func (s *Stats) Snapshot(since int64, keep time.Duration) []Hour {
	s.mu.Lock()
	defer s.mu.Unlock()
	cut := s.now().Add(-keep).Unix()
	var out []Hour
	for k, h := range s.hours {
		if k < cut {
			delete(s.hours, k)
			continue
		}
		if k >= since {
			c := Hour{Hour: h.Hour, Counters: map[string]int64{}, Latency: append([]int64(nil), h.Latency...), PeakConns: h.PeakConns}
			for n, v := range h.Counters {
				c.Counters[n] = v
			}
			out = append(out, c)
		}
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Hour < out[j].Hour })
	return out
}

// Restore loads persisted hours (after a restart).
func (s *Stats) Restore(hs []Hour) {
	s.mu.Lock()
	defer s.mu.Unlock()
	for i := range hs {
		h := hs[i]
		if h.Counters == nil {
			h.Counters = map[string]int64{}
		}
		if len(h.Latency) != len(Buckets)+1 {
			h.Latency = make([]int64, len(Buckets)+1)
		}
		s.hours[h.Hour] = &h
	}
}
