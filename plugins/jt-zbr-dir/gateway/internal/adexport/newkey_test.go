package adexport

import (
	"os"
	"path/filepath"
	"testing"
)

// enroll --new-key: the saved key replaces the old one, keeps mode 600 and is what EnsureKeys loads next;
// the id key (published ids) is left alone.
func TestSaveKeyReplacesExporterKey(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "data")
	k1, id1, err := EnsureKeys(dir)
	if err != nil {
		t.Fatal(err)
	}
	k2, err := NewKey()
	if err != nil {
		t.Fatal(err)
	}
	if k2.Equal(k1) {
		t.Fatal("NewKey returned the old key")
	}
	if err := SaveKey(dir, k2); err != nil {
		t.Fatal(err)
	}
	st, err := os.Stat(filepath.Join(dir, KeyFile))
	if err != nil || st.Mode().Perm() != 0o600 {
		t.Fatalf("key file mode %v %v", st.Mode().Perm(), err)
	}
	k3, id3, err := EnsureKeys(dir)
	if err != nil {
		t.Fatal(err)
	}
	if !k3.Equal(k2) || string(id3) != string(id1) {
		t.Fatalf("after SaveKey: key replaced %v, id key kept %v", k3.Equal(k2), string(id3) == string(id1))
	}
	if m, _ := filepath.Glob(filepath.Join(dir, ".tmp-*")); len(m) != 0 {
		t.Fatalf("temporary files left: %v", m)
	}
}
