package dir

import (
	"encoding/json"
	"testing"
)

// Whole address book downloads are off unless the Zimbra side pushes allow_download=true (0.8.0): the default
// configuration, a pushed configuration without the key, and an explicit false all keep them off.
func TestDownloadOffByDefault(t *testing.T) {
	if DefaultConfig().AllowDownload {
		t.Fatal("DefaultConfig allows downloads")
	}
	var c Config
	if err := json.Unmarshal([]byte(`{"base_dn":"ou=people,dc=directory","domains":["example.com"]}`), &c); err != nil {
		t.Fatal(err)
	}
	if err := c.Normalize(); err != nil {
		t.Fatal(err)
	}
	if c.AllowDownload {
		t.Fatal("a configuration without allow_download allows downloads")
	}
	// a policy stored by a 0.1.1 / 0.1.2 extension: allow_download true, no download_policy -> off
	old := Config{}
	if err := json.Unmarshal([]byte(`{"allow_download":true,"download_per_account":4}`), &old); err != nil || old.Normalize() != nil {
		t.Fatal("0.1.x policy does not load")
	}
	if old.AllowDownload {
		t.Fatal("a 0.1.x policy (no download_policy) allows downloads")
	}
	// normalised and stored again (the gateway stores what it normalised): still off, also after a restart
	b, _ := json.Marshal(&old)
	again := Config{}
	if err := json.Unmarshal(b, &again); err != nil || again.Normalize() != nil || again.AllowDownload {
		t.Fatal("stored 0.1.x policy allows downloads after a reload")
	}
	// the 0.8.0 extension: the administrator's choice is honoured
	c2 := Config{}
	if err := json.Unmarshal([]byte(`{"allow_download":true,"download_policy":2}`), &c2); err != nil || c2.Normalize() != nil || !c2.AllowDownload {
		t.Fatal("allow_download=true with download_policy 2 is not kept")
	}
	c3 := Config{}
	if err := json.Unmarshal([]byte(`{"allow_download":false,"download_policy":2}`), &c3); err != nil || c3.Normalize() != nil || c3.AllowDownload {
		t.Fatal("allow_download=false with download_policy 2 is not kept")
	}
}
