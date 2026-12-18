package ldap

import (
	"testing"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ber"
)

func msg(op []byte) []byte { return ber.Seq(ber.Integer(7), op) }

func TestDecodeBind(t *testing.T) {
	m, err := Decode(msg(ber.Cons(0x60, ber.Integer(3), ber.Octets("a@b.c"), ber.Prim(0x80, []byte("pw")))))
	if err != nil || m.Bind == nil || !m.Bind.Simple || m.Bind.Name != "a@b.c" || string(m.Bind.Password) != "pw" || m.ID != 7 {
		t.Fatalf("%+v %v", m, err)
	}
	m, err = Decode(msg(ber.Cons(0x60, ber.Integer(3), ber.Octets(""), ber.Cons(0xa3, ber.Octets("PLAIN")))))
	if err != nil || m.Bind.Simple {
		t.Fatal("sasl", err)
	}
	// invalid utf-8 name
	if _, err := Decode(msg(ber.Cons(0x60, ber.Integer(3), ber.Prim(0x04, []byte{0xff}), ber.Prim(0x80, nil)))); err == nil {
		t.Fatal("bad utf8 accepted")
	}
	// over-long password
	if _, err := Decode(msg(ber.Cons(0x60, ber.Integer(3), ber.Octets("x"), ber.Prim(0x80, make([]byte, 300))))); err == nil {
		t.Fatal("long password accepted")
	}
}

func TestDecodeOthers(t *testing.T) {
	if m, err := Decode(msg(ber.Prim(0x42, nil))); err != nil || m.App != AppUnbindRequest {
		t.Fatal(err)
	}
	if m, err := Decode(msg(ber.Prim(0x4a, []byte("cn=x")))); err != nil || m.App != AppDelRequest {
		t.Fatal(err)
	}
	if _, err := Decode(msg(ber.Cons(0x7f-0x1f+0x1e, ber.Octets("x")))); err == nil { // app 30: unknown
		t.Fatal("unknown op accepted")
	}
	if m, err := Decode(msg(ber.Cons(0x77, ber.Prim(0x80, []byte(OIDStartTLS))))); err != nil || m.Extended.Name != OIDStartTLS {
		t.Fatal(err)
	}
	if _, err := Decode(ber.Seq(ber.Integer(-1), ber.Prim(0x42, nil))); err == nil {
		t.Fatal("negative id accepted")
	}
}

func FuzzDecode(f *testing.F) {
	f.Add(msg(ber.Cons(0x60, ber.Integer(3), ber.Octets("a"), ber.Prim(0x80, []byte("b")))))
	f.Add(msg(ber.Cons(0x63, ber.Octets(""), ber.Enum(0), ber.Enum(0), ber.Integer(0), ber.Integer(0), ber.Boolean(false), ber.Prim(0x87, []byte("objectClass")), ber.Seq())))
	f.Fuzz(func(t *testing.T, b []byte) {
		_, _ = Decode(b)
	})
}
