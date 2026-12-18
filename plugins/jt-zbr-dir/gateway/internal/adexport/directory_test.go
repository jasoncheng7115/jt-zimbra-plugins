package adexport

import (
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"
)

func entry(attrs map[string]string) *Entry {
	e := &Entry{DN: "uid=a,cn=users,dc=x,dc=y", Attrs: map[string][][]byte{}}
	for k, v := range attrs {
		e.Attrs[strings.ToLower(k)] = [][]byte{[]byte(v)}
	}
	return e
}

func TestUCSAccountState(t *testing.T) {
	d := dirFor("ucs")
	now := time.Date(2026, 12, 17, 12, 0, 0, 0, time.UTC)
	today := now.Unix() / 86400
	cases := []struct {
		attrs map[string]string
		want  string
	}{
		{map[string]string{"sambaAcctFlags": "[U          ]", "krb5KDCFlags": "126"}, ""},
		{map[string]string{"sambaAcctFlags": "[UD         ]"}, "disabled"},
		{map[string]string{"krb5KDCFlags": "254"}, "disabled"},
		{map[string]string{"shadowExpire": "1"}, "disabled"},
		{map[string]string{"shadowExpire": itoa(today)}, "disabled"},
		{map[string]string{"shadowExpire": itoa(today + 30)}, ""},
		{map[string]string{"shadowExpire": "not a number"}, ""},
	}
	for _, c := range cases {
		if got := d.reason(entry(c.attrs), now); got != c.want {
			t.Errorf("%v: got %q, want %q", c.attrs, got, c.want)
		}
	}
}

func itoa(v int64) string { return strconv.FormatInt(v, 10) }

func TestUCSMailAndID(t *testing.T) {
	d := dirFor("ucs")
	if m := d.mail(entry(map[string]string{"mailPrimaryAddress": "a@x.y", "mail": "b@x.y"})); m != "a@x.y" {
		t.Errorf("primary address first, got %q", m)
	}
	if m := d.mail(entry(map[string]string{"mail": "b@x.y"})); m != "b@x.y" {
		t.Errorf("mail as fallback, got %q", m)
	}
	id := d.id(entry(map[string]string{"entryUUID": "6F1C0D2E-1111-2222-3333-444455556666"}))
	if string(id) != "uuid:6f1c0d2e-1111-2222-3333-444455556666" {
		t.Errorf("entryUUID id: %q", id)
	}
	if d.id(entry(map[string]string{"entryUUID": "short"})) != nil {
		t.Error("malformed entryUUID must fall back to the DN")
	}
	for _, a := range d.attrs {
		switch strings.ToLower(a) {
		case "userpassword", "krb5key", "sambantpassword", "sambalmpassword", "pwhistory":
			t.Errorf("secret attribute %s is read", a)
		}
	}
}

func TestADStateUnchanged(t *testing.T) {
	d := dirFor("ad")
	if d.reason(entry(map[string]string{"userAccountControl": "514"}), time.Now()) != "disabled" {
		t.Error("AD disabled flag")
	}
	if d.reason(entry(map[string]string{"userAccountControl": "512", "msExchHideFromAddressLists": "TRUE"}), time.Now()) != "hidden" {
		t.Error("AD hidden flag")
	}
	if d.reason(entry(map[string]string{"userAccountControl": "512"}), time.Now()) != "" {
		t.Error("AD active account")
	}
}

func TestConfigDirectory(t *testing.T) {
	dir := t.TempDir()
	base := `{"name":"n","ldap_url":"ldaps://h","bind_dn":"x","password_file":"/p","base_ous":["cn=users,dc=x,dc=y"],"zimbra_url":"https://z","data_dir":"/d"`
	for _, c := range []struct {
		extra, want string
		ok          bool
	}{{"", "ad", true}, {`,"directory":"ucs"`, "ucs", true}, {`,"directory":"ad"`, "ad", true}, {`,"directory":"openldap"`, "", false}} {
		p := filepath.Join(dir, "c.json")
		if err := os.WriteFile(p, []byte(base+c.extra+"}"), 0o600); err != nil {
			t.Fatal(err)
		}
		cfg, err := LoadConfig(p)
		if (err == nil) != c.ok {
			t.Fatalf("%q: err %v", c.extra, err)
		}
		if err == nil && cfg.Directory != c.want {
			t.Errorf("%q: directory %q", c.extra, cfg.Directory)
		}
	}
}

func TestUCSStateAttrRequired(t *testing.T) {
	if dirFor("ucs").stateAttr != "sambaacctflags" || dirFor("ad").stateAttr != "" {
		t.Fatal("state attribute check: ucs must require sambaAcctFlags, ad none")
	}
}
