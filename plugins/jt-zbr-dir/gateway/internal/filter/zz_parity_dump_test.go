package filter

import (
	"fmt"
	"os"
	"testing"
)

// TestDumpBadRunes writes every rune BadRune refuses (one hex code point per
// line) to $JTZ_BADRUNES, for tests/parity/badchar_parity_test.py, which
// checks that the Zimbra side (Util.badChar) refuses at least the same.
func TestDumpBadRunes(t *testing.T) {
	out := os.Getenv("JTZ_BADRUNES")
	if out == "" {
		t.Skip("set JTZ_BADRUNES")
	}
	f, err := os.Create(out)
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	for r := rune(0); r <= 0x10FFFF; r++ {
		if BadRune(r) {
			fmt.Fprintf(f, "%x\n", r)
		}
	}
}
