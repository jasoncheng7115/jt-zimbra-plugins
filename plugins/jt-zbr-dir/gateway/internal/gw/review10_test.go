package gw

import (
	"crypto/rand"
	"encoding/base64"
	"fmt"
	"os"
	"sort"
	"strconv"
	"testing"
	"time"

	"golang.org/x/crypto/argon2"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/auth"
)

// Round 10 proof tests (reviewer, scratch copy only). FailDelay = 0.

// argonProd is what the Zimbra extension pushes for a self-set password
// (Creds.java: Argon2id m = 64 MiB, t = 3, p = 1).
func argonProd(id, owner, pw string) map[string]any {
	salt := make([]byte, 16)
	rand.Read(salt)
	h := argon2.IDKey([]byte(pw), salt, 3, 64*1024, 1, 32)
	return map[string]any{"id": id, "owner": owner, "device": "Phone", "algo": "argon2id", "m": 64 * 1024, "t": 3, "p": 1,
		"salt": base64.StdEncoding.EncodeToString(salt), "hash": base64.StdEncoding.EncodeToString(h), "rev": 1}
}

// r10env: user20..29 have three production self-set passwords each,
// user30..39 one, user40..49 only a system (sha256) password.
func r10env(t *testing.T) *env {
	e := newEnvOpt(t, true)
	e.seed()
	e.app.LDAP.FailDelay = 0 // production timing
	var creds []any
	for i := 20; i < 30; i++ {
		for d := 0; d < 3; d++ {
			creds = append(creds, argonProd(hid(fmt.Sprint("q", i, d)), hid(fmt.Sprint("p", i)), fmt.Sprint("Pw-", i, d)))
		}
	}
	for i := 30; i < 40; i++ {
		creds = append(creds, argonProd(hid(fmt.Sprint("q", i)), hid(fmt.Sprint("p", i)), fmt.Sprint("Pw-", i)))
	}
	for i := 50; i < 60; i++ { // control: three passwords at exactly the dummy's parameters (no Fill)
		for d := 0; d < 3; d++ {
			creds = append(creds, argonMax(hid(fmt.Sprint("x", i, d)), hid(fmt.Sprint("p", i)), fmt.Sprint("Pw-", i, d)))
		}
	}
	for i := 10; i < 20; i++ { // two self-set passwords
		for d := 0; d < 2; d++ {
			creds = append(creds, argonProd(hid(fmt.Sprint("y", i, d)), hid(fmt.Sprint("p", i)), fmt.Sprint("Pw-", i, d)))
		}
	}
	for i := 40; i < 50; i++ {
		creds = append(creds, shaCred(hid(fmt.Sprint("s", i)), hid(fmt.Sprint("p", i)), fmt.Sprint("Sys-", i), 1))
	}
	code, m := e.post("/v1/push", "credentials", map[string]any{"creds": creds}, pushOpt{})
	mustOK(t, code, m)
	return e
}

// R10-1: the R9 lane chain (parallel binds for one name from one /24 or /48 queue
// on the per-name hash lane; the last is answered at about k turns) with the
// credentials the extension really pushes (m = 64 MiB, t = 3). auth.Cost
// counts each as 0.75 dummy and Fill tops up with a smaller-memory Argon2,
// but the real costs are not linear in m*t, so an account's failing turn is
// not equal to an unknown name's. The R9 test only checked "account slower";
// this one compares both directions.
func TestR10LaneChainProdParams(t *testing.T) {
	if os.Getenv("JTZ_TIMING") == "" {
		t.Skip("timing test: run with JTZ_TIMING=1 (not under -race)")
	}
	e := r10env(t)
	t.Logf("floor %v, hashWait %v", e.app.LDAP.FailFloorForTest(), e.app.LDAP.HashWaitForTest())
	k := 4
	if v := os.Getenv("R10_K"); v != "" {
		k, _ = strconv.Atoi(v)
	}
	trials := 6
	if v := os.Getenv("R10_TRIALS"); v != "" {
		trials, _ = strconv.Atoi(v)
	}
	kinds := []struct {
		label string
		name  func(int) string
	}{
		{"unknown", func(i int) string { return fmt.Sprintf("ghost-r10-%d@example.com", i) }},
		{"3x prod", func(i int) string { return fmt.Sprintf("user%02d@example.com", 20+i%10) }},
		{"2x prod", func(i int) string { return fmt.Sprintf("user%02d@example.com", 10+i%10) }},
		{"3x m64t4", func(i int) string { return fmt.Sprintf("user%02d@example.com", 50+i%10) }},
		{"unknownB", func(i int) string { return fmt.Sprintf("nobody-r10-%d@example.com", i) }},
	}
	if os.Getenv("R10_ALLKINDS") != "" {
		kinds = append(kinds, struct {
			label string
			name  func(int) string
		}{"1x prod", func(i int) string { return fmt.Sprintf("user%02d@example.com", 30+i%10) }}, struct {
			label string
			name  func(int) string
		}{"sha only", func(i int) string { return fmt.Sprintf("user%02d@example.com", 40+i%10) }})
	}
	last := make([][]time.Duration, len(kinds))
	net := 0
	for trial := 0; trial < trials; trial++ {
		for j := range kinds {
			ki := (j + trial) % len(kinds) // rotate the order: no kind is always first
			kd := kinds[ki]
			net++
			d, c := burstBinds(t, e, wide48(90<<8+net), k, kd.name(trial), nil)
			t.Logf("trial %d %-8s: %v codes %v", trial, kd.label, d, c)
			for _, x := range c {
				if x != 49 {
					t.Logf("  (non-49 answer present)")
				}
			}
			last[ki] = append(last[ki], d[len(d)-1])
		}
	}
	med := func(ds []time.Duration) time.Duration {
		s := append([]time.Duration{}, ds...)
		sort.Slice(s, func(i, j int) bool { return s[i] < s[j] })
		return s[len(s)/2]
	}
	for ki, kd := range kinds {
		s := append([]time.Duration{}, last[ki]...)
		sort.Slice(s, func(i, j int) bool { return s[i] < s[j] })
		t.Logf("%-8s last answer of %d: %v (median %v, vs unknown %+v)", kd.label, k, s, med(s), med(s)-med(last[0]))
	}
	// Mann-Whitney U of each kind against the pooled unknown names
	// (unknown + unknownB): the share of (kind, unknown) pairs in which the
	// kind's chain answered later. 0.5 = indistinguishable.
	var pool []time.Duration
	for ki, kd := range kinds {
		if kd.label == "unknown" || kd.label == "unknownB" {
			pool = append(pool, last[ki]...)
		}
	}
	for ki, kd := range kinds {
		later := 0.0
		for _, a := range last[ki] {
			for _, u := range pool {
				switch {
				case a > u:
					later++
				case a == u:
					later += 0.5
				}
			}
		}
		share := later / float64(len(last[ki])*len(pool))
		t.Logf("%-8s answered later than an unknown name in %.0f%% of pairs", kd.label, 100*share)
		if (kd.label == "3x prod" || kd.label == "2x prod") && share >= 0.75 {
			t.Errorf("%s: an account with self-set passwords (m=64 MiB, t=3) is told apart from unknown names (%.0f%% of pairs later)", kd.label, 100*share)
		}
	}
}

var _ = auth.Dummies
