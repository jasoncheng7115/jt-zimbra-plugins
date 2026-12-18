package gw

import (
	"fmt"
	"testing"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldap"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldaptest"
)

// Sign-in only accounts through the push channel (PROTOCOL 3.2.1): strict
// format, not counted by the safety valve, kept across a restart, dropped
// with their domain, and bindable but never found.

func signinList(n int) []map[string]any {
	var out []map[string]any
	for i := 0; i < n; i++ {
		out = append(out, map[string]any{"id": hid(fmt.Sprint("s", i)), "domain": "example.com", "mail": fmt.Sprintf("hidden%02d@example.com", i)})
	}
	out = append(out, map[string]any{"id": hid("sorg"), "domain": "example.org", "mail": "hidden@example.org"})
	return out
}

func TestSigninPushFormat(t *testing.T) {
	e := newEnv(t)
	e.seed()
	bad := map[string]map[string]any{
		"unknown field":  {"id": hid("x"), "domain": "example.com", "mail": "x@example.com", "attrs": map[string][]string{"cn": {"X"}}},
		"path":           {"id": hid("x"), "domain": "example.com", "mail": "x@example.com", "path": []string{"OU"}},
		"uid":            {"id": hid("x"), "domain": "example.com", "mail": "x@example.com", "uid": "x"},
		"type":           {"id": hid("x"), "domain": "example.com", "mail": "x@example.com", "type": "person"},
		"flag":           {"id": hid("x"), "domain": "example.com", "mail": "x@example.com", "signin_only": true},
		"published id":   {"id": hid("p1"), "domain": "example.com", "mail": "x@example.com"},
		"published mail": {"id": hid("x"), "domain": "example.com", "mail": "user01@example.com"},
		"foreign":        {"id": hid("x"), "domain": "evil.example", "mail": "x@evil.example"},
	}
	for name, s := range bad {
		code, m := e.post("/v1/push", "snapshot", map[string]any{"entries": people(60), "signin": []any{s}}, pushOpt{})
		if code != 422 || m["error"] != "bad_payload" {
			t.Errorf("%s: %d %v", name, code, m)
		}
	}
	// An unknown top-level key is refused too (an older gateway refuses "signin" the same way).
	if code, m := e.post("/v1/push", "snapshot", map[string]any{"entries": people(60), "hidden": []any{}}, pushOpt{}); code != 422 {
		t.Errorf("unknown snapshot key: %d %v", code, m)
	}
	if st := e.app.State(); st.Count() != 61 || st.SigninCount() != 0 {
		t.Fatalf("refused pushes changed the state: %d %d", st.Count(), st.SigninCount())
	}
}

func TestSigninPushValveAndRestore(t *testing.T) {
	e := newEnv(t)
	e.seed()
	// Many sign-in only accounts appear: accepted, published count unchanged.
	code, m := e.post("/v1/push", "snapshot", map[string]any{"entries": people(60), "signin": signinList(40)}, pushOpt{gzip: true})
	mustOK(t, code, m)
	if m["entries"] != float64(61) {
		t.Fatalf("reply counts sign-in only accounts: %v", m)
	}
	if h := e.app.health(); h.Entries != 61 || h.Signin != 41 {
		t.Fatalf("health: entries %d signin %d", h.Entries, h.Signin)
	}
	// All of them go (sign-in turned off): 41 of 102 would be a 40% drop if they were counted; the valve is not tripped.
	code, m = e.post("/v1/push", "snapshot", map[string]any{"entries": people(60)}, pushOpt{gzip: true})
	mustOK(t, code, m)
	// Published entries do trip it, whatever the sign-in only list holds.
	code, m = e.post("/v1/push", "snapshot", map[string]any{"entries": people(10), "signin": signinList(60)}, pushOpt{})
	if code != 409 || m["error"] != "safety_valve" {
		t.Fatalf("drop of published entries hidden behind sign-in only accounts: %d %v", code, m)
	}
	code, m = e.post("/v1/push", "snapshot", map[string]any{"entries": people(60), "signin": signinList(3)}, pushOpt{})
	mustOK(t, code, m)
	// Credentials of a sign-in only account are kept and work; it is never found.
	code, m = e.post("/v1/push", "credentials", map[string]any{"creds": []any{
		shaCred(hid("c1"), hid("p1"), "Correct-Horse-1", 1), shaCred(hid("cs"), hid("s1"), "Hidden-Pass-1", 1)}}, pushOpt{})
	mustOK(t, code, m)
	if m["creds"] != float64(2) {
		t.Fatalf("credential of a sign-in only account dropped: %v", m)
	}
	c := dial(t, e.ldapAddr)
	if code, _ := c.Bind("hidden01@example.com", "Hidden-Pass-1"); code != ldap.Success {
		t.Fatal("sign-in only bind:", code)
	}
	es, rc, _ := c.Search(ldaptest.SearchOp("ou=people,dc=directory", 2, 0, ldaptest.Sub("mail", "hidden", nil, ""), "mail"))
	if rc != ldap.Success || len(es) != 0 {
		t.Fatalf("sign-in only accounts found: %d %v", rc, es)
	}
	es, rc, _ = c.Search(ldaptest.SearchOp("ou=people,dc=directory", 2, 0, ldaptest.Eq("mail", "user01@example.com"), "mail"))
	if rc != ldap.Success || len(es) != 1 {
		t.Fatalf("sign-in only account cannot search: %d %v", rc, es)
	}
	// A restart restores them from the stored snapshot.
	cfg, snap, creds := e.app.persisted()
	st, err := build(cfg, snap, creds, true)
	if err != nil || st.SigninCount() != 4 || st.Count() != 61 || len(st.CredsOf(hid("s1"))) != 1 {
		t.Fatalf("restore: %v", err)
	}
	// A domain removed from the policy takes its sign-in only accounts with it.
	code, m = e.post("/v1/push", "config", map[string]any{"domains": []string{"example.com"}, "fields": []string{"department"}}, pushOpt{})
	mustOK(t, code, m)
	if st := e.app.State(); st.SigninCount() != 3 || st.Owner(hid("sorg")) != nil {
		t.Fatalf("sign-in only account of a removed domain kept: %d", st.SigninCount())
	}
}
