// Package event writes structured key=value events to stdout (journald,
// syslog forwarding) and queues them for the store, from which the Zimbra
// side pulls them (SPEC 3.5, 9.1).
package event

import (
	"fmt"
	"io"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"
	"unicode"
	"unicode/utf8"
)

// Severities, mapped to sd-daemon priority prefixes.
const (
	Crit    = "crit"
	Err     = "err"
	Warning = "warning"
	Notice  = "notice"
	Info    = "info"
)

var prio = map[string]string{Crit: "<2>", Err: "<3>", Warning: "<4>", Notice: "<5>", Info: "<6>"}

// Event is one record.
type Event struct {
	ID   int64             `json:"id"`
	TS   int64             `json:"ts"` // unix milliseconds
	Name string            `json:"event"`
	Sev  string            `json:"sev"`
	F    map[string]string `json:"f,omitempty"`
}

// Sink persists events and assigns ids.
type Sink interface {
	SaveEvents([]*Event) error
}

// Log is the event writer.
type Log struct {
	mu      sync.Mutex
	out     io.Writer
	ch      chan *Event
	sink    Sink
	dropped atomic.Int64
	done    chan struct{}
	shut    sync.RWMutex // Close waits for every Emit in flight; Emit after Close is dropped (no panic)
	closed  bool
	now     func() time.Time
}

// New returns a Log writing lines to out and batches to sink (may be nil).
func New(out io.Writer, sink Sink) *Log {
	l := &Log{out: out, ch: make(chan *Event, 8192), sink: sink, done: make(chan struct{}), now: time.Now}
	go l.loop()
	return l
}

// MaxValue is the cap on one value after sanitising.
const MaxValue = 256

// Sanitize strips control and format characters and caps the length, so an
// attacker-supplied value cannot forge log lines (SPEC 3.5, 9.1).
func Sanitize(s string) string {
	if !utf8.ValidString(s) {
		s = strings.ToValidUTF8(s, "?")
	}
	var b strings.Builder
	n := 0
	for _, r := range s {
		if unicode.IsControl(r) || unicode.In(r, unicode.Cf, unicode.Zl, unicode.Zp) {
			r = '?'
		}
		if n >= MaxValue {
			b.WriteString("...")
			break
		}
		b.WriteRune(r)
		n++
	}
	return b.String()
}

func quote(v string) string {
	if v == "" {
		return `""`
	}
	if strings.ContainsAny(v, " =\";") {
		return `"` + strings.ReplaceAll(strings.ReplaceAll(v, `\`, `\\`), `"`, `\"`) + `"`
	}
	return v
}

// Emit records an event. kv is a flat list of key, value pairs; keys are
// fixed identifiers from the code, values are sanitised.
func (l *Log) Emit(sev, name string, kv ...string) {
	e := &Event{TS: l.now().UnixMilli(), Name: name, Sev: sev}
	if len(kv) > 0 {
		e.F = make(map[string]string, len(kv)/2)
		for i := 0; i+1 < len(kv); i += 2 {
			e.F[kv[i]] = Sanitize(kv[i+1])
		}
	}
	l.write(e)
	if l.sink == nil {
		return
	}
	l.shut.RLock()
	defer l.shut.RUnlock()
	if l.closed {
		return
	}
	select {
	case l.ch <- e:
	default:
		l.dropped.Add(1)
	}
}

func (l *Log) write(e *Event) {
	keys := make([]string, 0, len(e.F))
	for k := range e.F {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	var b strings.Builder
	b.WriteString(prio[e.Sev])
	fmt.Fprintf(&b, "jt-zbr-dir-gw ts=%s event=%s sev=%s", time.UnixMilli(e.TS).Format(time.RFC3339), e.Name, e.Sev)
	for _, k := range keys {
		b.WriteString(" ")
		b.WriteString(k)
		b.WriteString("=")
		b.WriteString(quote(e.F[k]))
	}
	b.WriteString("\n")
	l.mu.Lock()
	_, _ = io.WriteString(l.out, b.String())
	l.mu.Unlock()
}

func (l *Log) loop() {
	defer close(l.done)
	t := time.NewTicker(time.Second)
	defer t.Stop()
	var batch []*Event
	flush := func() {
		if d := l.dropped.Swap(0); d > 0 {
			e := &Event{TS: l.now().UnixMilli(), Name: "events_dropped", Sev: Warning, F: map[string]string{"count": fmt.Sprint(d)}}
			l.write(e)
			batch = append(batch, e)
		}
		if len(batch) == 0 || l.sink == nil {
			batch = batch[:0]
			return
		}
		if err := l.sink.SaveEvents(batch); err != nil {
			l.write(&Event{TS: l.now().UnixMilli(), Name: "store_error", Sev: Err, F: map[string]string{"error": Sanitize(err.Error())}})
		}
		batch = nil
	}
	for {
		select {
		case e, ok := <-l.ch:
			if !ok {
				flush()
				return
			}
			batch = append(batch, e)
			if len(batch) >= 500 {
				flush()
			}
		case <-t.C:
			flush()
		}
	}
}

// Close flushes pending events.
func (l *Log) Close() {
	l.shut.Lock()
	if !l.closed {
		l.closed = true
		close(l.ch)
	}
	l.shut.Unlock()
	<-l.done
}

// Aggregator counts noisy events per key and emits one summary per key per
// interval (protocol errors, TLS failures; SPEC 9.2).
type Aggregator struct {
	mu     sync.Mutex
	counts map[[2]string]int
}

// NewAggregator returns an empty aggregator.
func NewAggregator() *Aggregator { return &Aggregator{counts: map[[2]string]int{}} }

// Add counts one occurrence of (name, key). The map is capped so a flood of
// distinct keys cannot exhaust memory.
func (a *Aggregator) Add(name, key string) {
	a.mu.Lock()
	defer a.mu.Unlock()
	k := [2]string{name, key}
	if _, ok := a.counts[k]; !ok && len(a.counts) >= 10000 {
		k = [2]string{name, "other"}
	}
	a.counts[k]++
}

// MaxFlush is the most summary lines one flush writes per event name; the
// rest is summed into one "other" line per event name.
const MaxFlush = 100

// MaxFlushAll is the most summary lines one flush writes in all.
const MaxFlushAll = 300

// Flush emits and resets the counts, largest first.
func (a *Aggregator) Flush(l *Log, keyName string) {
	a.mu.Lock()
	c := a.counts
	a.counts = map[[2]string]int{}
	a.mu.Unlock()
	type kv struct {
		k [2]string
		n int
	}
	list := make([]kv, 0, len(c))
	for k, n := range c {
		list = append(list, kv{k, n})
	}
	sort.Slice(list, func(i, j int) bool { return list[i].n > list[j].n })
	rest := map[string][2]int{} // name -> {sources, count}
	per := map[string]int{}     // lines per name: a flood of one kind (failures per network) cannot crowd out another (per account)
	total := 0
	for _, x := range list {
		if per[x.k[0]] < MaxFlush && total < MaxFlushAll {
			total++
			per[x.k[0]]++
			l.Emit(Notice, x.k[0], keyName, x.k[1], "count", fmt.Sprint(x.n))
			continue
		}
		r := rest[x.k[0]]
		rest[x.k[0]] = [2]int{r[0] + 1, r[1] + x.n}
	}
	for name, r := range rest {
		l.Emit(Notice, name, keyName, "other", "sources", fmt.Sprint(r[0]), "count", fmt.Sprint(r[1]))
	}
}
