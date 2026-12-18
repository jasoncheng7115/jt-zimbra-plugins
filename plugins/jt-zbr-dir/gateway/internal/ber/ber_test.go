package ber

import (
	"bytes"
	"testing"
)

func TestRoundTrip(t *testing.T) {
	for _, v := range []int64{0, 1, 127, 128, 255, 256, -1, -128, -129, 2147483647, -2147483648} {
		p, err := Parse(Integer(v), DefaultLimits)
		if err != nil {
			t.Fatal(v, err)
		}
		got, err := Int(p)
		if err != nil || got != v {
			t.Fatalf("int %d -> %d %v", v, got, err)
		}
	}
	big := bytes.Repeat([]byte("x"), 70000)
	p, err := Parse(Seq(Octets(string(big)), Boolean(true)), DefaultLimits)
	if err != nil || len(p.Children) != 2 || len(p.Children[0].Value) != 70000 {
		t.Fatal("long form length", err)
	}
}

func TestRejects(t *testing.T) {
	cases := map[string][]byte{
		"indefinite":     {0x30, 0x80, 0x00, 0x00},
		"high tag":       {0x1f, 0x01, 0x00},
		"5 length bytes": {0x04, 0x85, 0, 0, 0, 0, 1, 0},
		"truncated":      {0x04, 0x05, 'a'},
		"trailing":       {0x04, 0x01, 'a', 0x00},
		"child overrun":  {0x30, 0x03, 0x04, 0x05, 'a'},
		"empty":          {},
		"one byte":       {0x30},
	}
	for name, b := range cases {
		if _, err := Parse(b, DefaultLimits); err == nil {
			t.Errorf("%s: accepted", name)
		}
	}
	// depth
	x := Octets("a")
	for i := 0; i < 30; i++ {
		x = Seq(x)
	}
	if _, err := Parse(x, DefaultLimits); err != ErrTooDeep {
		t.Errorf("depth: %v", err)
	}
	// element count
	var kids [][]byte
	for i := 0; i < 5000; i++ {
		kids = append(kids, Prim(0x05, nil))
	}
	if _, err := Parse(Seq(kids...), DefaultLimits); err != ErrTooMany {
		t.Errorf("count: %v", err)
	}
}

func TestReadMessage(t *testing.T) {
	m := Seq(Integer(1), Octets("hello"))
	got, err := ReadMessage(bytes.NewReader(m), 1024)
	if err != nil || !bytes.Equal(got, m) {
		t.Fatal(err)
	}
	if _, err := ReadMessage(bytes.NewReader(Seq(Octets(string(make([]byte, 2000))))), 1024); err != ErrTooLarge {
		t.Fatal("size limit", err)
	}
	if _, err := ReadMessage(bytes.NewReader([]byte{0x04, 0x01, 'a'}), 1024); err != ErrBadTag {
		t.Fatal("non-sequence", err)
	}
	// declared 1 GiB must not allocate
	if _, err := ReadMessage(bytes.NewReader([]byte{0x30, 0x84, 0x40, 0, 0, 0}), 65536); err != ErrTooLarge {
		t.Fatal("huge length", err)
	}
}

func FuzzParse(f *testing.F) {
	f.Add(Seq(Integer(1), Octets("x")))
	f.Add([]byte{0x30, 0x80})
	f.Fuzz(func(t *testing.T, b []byte) {
		p, err := Parse(b, DefaultLimits)
		if err == nil && p == nil {
			t.Fatal("nil packet without error")
		}
		_, _ = ReadMessage(bytes.NewReader(b), 65536)
	})
}
