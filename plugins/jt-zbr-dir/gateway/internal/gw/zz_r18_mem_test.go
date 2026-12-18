package gw

import (
	"bytes"
	"compress/gzip"
	"encoding/json"
	"fmt"
	"io"
	"math"
	"net/http"
	"os"
	"runtime"
	"runtime/debug"
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/auth"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/dir"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/push"
)

// Round 18 measurement (reviewer, scratch copy): worst-case snapshot shapes
// that the round-17 limits still accept, pushed twice (old state live),
// under the production soft limit (1400 MiB) with four Argon2 workers.

func r18w(b *bytes.Buffer, s string) { b.WriteString(s) }

// r18Values: n entries, 32 values each (cn, sn, givenName, displayName x 8),
// value length chosen so the plain JSON stays under MaxPlainBody.
func r18Values(n, vlen int) []byte {
	var b bytes.Buffer
	r18w(&b, `{"entries":[`)
	for i := 0; i < n; i++ {
		if i > 0 {
			b.WriteByte(',')
		}
		fmt.Fprintf(&b, `{"id":"%s","type":"person","domain":"example.com","uid":"u%d","mail":"u%d@example.com","attrs":{`, hid(fmt.Sprint("v", i)), i, i)
		for f, name := range []string{"cn", "sn", "givenName", "displayName"} {
			if f > 0 {
				b.WriteByte(',')
			}
			fmt.Fprintf(&b, `"%s":[`, name)
			for k := 0; k < 8; k++ {
				if k > 0 {
					b.WriteByte(',')
				}
				v := fmt.Sprintf("%d%c%d", i, 'a'+f, k)
				for len(v) < vlen {
					v += "x"
				}
				fmt.Fprintf(&b, `"%s"`, v)
			}
			b.WriteByte(']')
		}
		r18w(&b, `},"path":["T"]}`)
	}
	r18w(&b, `]}`)
	return b.Bytes()
}

// r18OUs: chains distinct entries, each with a distinct depth-16 path whose
// components are 256 four-byte runes (every prefix a new OU: 16 per entry,
// MaxOUs/16 entries), then filler entries (32 short values) up to the body
// limit and MaxEntries.
func r18OUs(budget int) []byte {
	chains := dir.MaxOUs / dir.MaxPathDepth
	if v, err := strconv.Atoi(os.Getenv("R18_CHAINS")); err == nil {
		chains = v
	}
	var b bytes.Buffer
	r18w(&b, `{"entries":[`)
	for i := 0; i < chains; i++ {
		if i > 0 {
			b.WriteByte(',')
		}
		fmt.Fprintf(&b, `{"id":"%s","type":"person","domain":"example.com","mail":"c%d@example.com","attrs":{"cn":["c"]},"path":[`, hid(fmt.Sprint("c", i)), i)
		for d := 0; d < dir.MaxPathDepth; d++ {
			if d > 0 {
				b.WriteByte(',')
			}
			var sb strings.Builder
			sb.WriteString(strconv.Itoa(i))
			for sb.Len()+4 <= dir.MaxPathBytes/dir.MaxPathDepth { // (since round 18: the largest path still accepted)
				sb.WriteRune(rune(0x20000 + (i*16+d)%40000))
			}
			r := []rune(sb.String())
			if len(r) > 256 {
				r = r[:256]
			}
			fmt.Fprintf(&b, `"%s"`, string(r))
		}
		r18w(&b, `]}`)
	}
	t := chains
	for b.Len() < budget-800 && t < dir.MaxEntries {
		fmt.Fprintf(&b, `,{"id":"%s","type":"person","domain":"example.com","mail":"f%d@example.com","attrs":{`, hid(fmt.Sprint("f", t)), t)
		for f, name := range []string{"cn", "sn", "givenName", "displayName"} {
			if f > 0 {
				b.WriteByte(',')
			}
			fmt.Fprintf(&b, `"%s":["%da","%db","%dc","%dd","%de","%df","%dg","%dh"]`, name, t, t, t, t, t, t, t, t)
		}
		r18w(&b, `}}`)
		t++
	}
	r18w(&b, `]}`)
	return b.Bytes()
}

func r18Gz(b []byte) []byte {
	var out bytes.Buffer
	w, _ := gzip.NewWriterLevel(&out, gzip.BestCompression)
	_, _ = w.Write(b)
	_ = w.Close()
	return out.Bytes()
}

func (e *env) r18Raw(kind string, gzBody []byte) (int, string) {
	e.seq++
	hdr := push.Sign(e.priv, "POST", "/v1/push", kind, e.seq, time.Now().Unix(), gzBody)
	req, _ := http.NewRequest("POST", "https://"+e.pushAddr+"/v1/push", bytes.NewReader(gzBody))
	for k, v := range hdr {
		req.Header.Set(k, v)
	}
	req.Header.Set("Content-Encoding", "gzip")
	c := *e.client
	c.Timeout = 15 * time.Minute
	resp, err := c.Do(req)
	if err != nil {
		return -1, err.Error()
	}
	defer resp.Body.Close()
	rb, _ := io.ReadAll(resp.Body)
	return resp.StatusCode, string(rb)
}

func r18RSS() (cur, hwm int64) {
	b, _ := os.ReadFile("/proc/self/status")
	for _, l := range strings.Split(string(b), "\n") {
		f := strings.Fields(l)
		if len(f) >= 2 && (f[0] == "VmRSS:" || f[0] == "VmHWM:") {
			v, _ := strconv.ParseInt(f[1], 10, 64)
			if f[0] == "VmRSS:" {
				cur = v >> 10
			} else {
				hwm = v >> 10
			}
		}
	}
	return
}

func TestR18WorstSnapshotMemory(t *testing.T) {
	if os.Getenv("JTZ_MEM") == "" {
		t.Skip("JTZ_MEM=1")
	}
	shape := os.Getenv("R18_SHAPE")
	var plain []byte
	switch shape {
	case "", "values":
		vlen := 8
		plain = r18Values(dir.MaxEntries, vlen)
		for {
			nb := r18Values(dir.MaxEntries, vlen+1)
			if len(nb) > MaxPlainBody {
				break
			}
			vlen++
			plain = nb
		}
		t.Logf("value length %d", vlen)
		shape = "values"
	case "long":
		n := (MaxPlainBody - 1024) / (32*259 + 160)
		plain = r18Values(n, 256)
		for len(plain) > MaxPlainBody {
			n -= 100
			plain = r18Values(n, 256)
		}
	case "commas", "commas0":
		plain = r19Commas(shape == "commas")
	case "ous":
		budget := MaxPlainBody
		if v, err := strconv.Atoi(os.Getenv("R18_BUDGET")); err == nil {
			budget = v
		}
		plain = r18OUs(budget)
	}
	if len(plain) > MaxPlainBody {
		t.Fatalf("plain body %d > %d", len(plain), MaxPlainBody)
	}
	var probe dir.Snapshot
	_ = json.Unmarshal(plain, &probe)
	n := len(probe.Entries)
	probe = dir.Snapshot{}
	z := r18Gz(plain)
	t.Logf("shape %s: %d entries, plain %d MiB, gzip %d MiB (wire limit %d MiB)", shape, n, len(plain)>>20, len(z)>>20, MaxWireBody>>20)
	if len(z) > MaxWireBody {
		t.Fatalf("gzip body over the wire limit")
	}
	plain = nil
	debug.SetMemoryLimit(1400 << 20)
	defer debug.SetMemoryLimit(math.MaxInt64)
	e := newEnv(t)
	cfgBody := r18Gz([]byte(`{"domains":["example.com"],"fields":["telephoneNumber","mobile","title","department","company","physicalDeliveryOfficeName"]}`))
	if code, m := e.r18Raw("config", cfgBody); code != 200 {
		t.Fatal(code, m)
	}
	t0 := time.Now()
	if code, m := e.r18Raw("snapshot", z); code != 200 {
		t.Fatal(code, m)
	}
	t.Logf("first push %v; state: %d entries, %d OUs", time.Since(t0), e.app.State().Count(), e.app.State().OUCount())
	runtime.GC()
	runtime.GC()
	var base runtime.MemStats
	runtime.ReadMemStats(&base)
	_ = os.WriteFile("/proc/self/clear_refs", []byte("5"), 0) // reset VmHWM
	stop := make(chan struct{})
	done := make(chan struct{})
	var peak, peakSys uint64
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
			peak = max(peak, ms.HeapAlloc)
			peakSys = max(peakSys, ms.Sys)
		}
	}()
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
	t1 := time.Now()
	code, m := e.r18Raw("snapshot", z)
	el := time.Since(t1)
	close(stop)
	<-done
	_, hwm := r18RSS()
	if code != 200 {
		t.Fatal(code, m)
	}
	t.Logf("idle heap with one State %d MiB; second push %v: heap peak %d MiB, Go Sys peak %d MiB, process peak RSS (VmHWM) %d MiB",
		base.HeapAlloc>>20, el, peak>>20, peakSys>>20, hwm)
	// Fails when the process comes within 10 % of MemoryMax (2 GiB: the kernel kills it once page cache and
	// the SQLite cache are added) or when the push outlasts the Zimbra side's 90 s request limit (it is then
	// retried, rebuilding again).
	if hwm > 1843 || el > 90*time.Second {
		t.Errorf("R18-2: shape %s accepted by every gateway limit: peak RSS %d MiB (MemoryMax 2048), heap peak %d MiB (soft limit 1400), push %v (Zimbra gives up at 90 s)",
			shape, hwm, peak>>20, el.Round(time.Second))
	}
}

// r19Commas (round 19): MaxEntries entries sharing MaxOUs/16 depth-16 chains whose names are
// commas (one body byte each; two in the entry DN and two again in its byDN key), plus
// 32 one-character values per entry (withValues), the path as long as the body allows.
func r19Commas(withValues bool) []byte {
	chains := dir.MaxOUs / dir.MaxPathDepth
	mk := func(per int) []byte {
		var b bytes.Buffer
		r18w(&b, `{"entries":[`)
		for i := 0; i < dir.MaxEntries; i++ {
			if i > 0 {
				b.WriteByte(',')
			}
			fmt.Fprintf(&b, `{"id":"%s","type":"person","domain":"example.com","mail":"c%d@example.com","attrs":{`, hid(fmt.Sprint("m", i)), i)
			if withValues {
				for f, name := range []string{"cn", "sn", "givenName", "displayName"} {
					if f > 0 {
						b.WriteByte(',')
					}
					fmt.Fprintf(&b, `"%s":["a","b","c","d","e","f","g","h"]`, name)
				}
			} else {
				r18w(&b, `"cn":["c"]`)
			}
			r18w(&b, `},"path":[`)
			ch := i % chains
			for d := 0; d < dir.MaxPathDepth; d++ {
				if d > 0 {
					b.WriteByte(',')
				}
				c := strconv.Itoa(ch) + "-" + strconv.Itoa(d)
				for len(c) < per {
					c += ","
				}
				fmt.Fprintf(&b, `"%s"`, c)
			}
			r18w(&b, `]}`)
		}
		r18w(&b, `]}`)
		return b.Bytes()
	}
	per := 8
	out := mk(per)
	for per < dir.MaxPathBytes/dir.MaxPathDepth {
		nb := mk(per + 1)
		if len(nb) > MaxPlainBody {
			break
		}
		per++
		out = nb
	}
	fmt.Fprintf(os.Stderr, "r19Commas: %d bytes per OU name, %d per path\n", per, per*dir.MaxPathDepth)
	return out
}
