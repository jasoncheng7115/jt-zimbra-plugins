package adexport

import (
	"net"
	"strings"
	"testing"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ber"
)

// fakeAD answers every search: OU searches (equality filter) with ous,
// person searches (AND filter) with people. Entries are {dn, attrs}.
type fakeEntry struct {
	dn    string
	attrs map[string][]string
}

func serveFake(t *testing.T, c net.Conn, ous, people []fakeEntry) {
	go func() {
		defer c.Close()
		for {
			raw, err := ber.ReadMessage(c, 1<<20)
			if err != nil {
				return
			}
			p, err := ber.Parse(raw, ber.DefaultLimits)
			if err != nil {
				return
			}
			id, _ := ber.Int(p.Children[0])
			op := p.Children[1]
			switch op.Tag {
			case 2: // unbind
				return
			case 3:
				list := ous
				if op.Children[6].Tag == 0 { // AND filter: people
					list = people
				}
				for _, e := range list {
					var as [][]byte
					for k, vs := range e.attrs {
						var vals [][]byte
						for _, v := range vs {
							vals = append(vals, ber.Octets(v))
						}
						as = append(as, ber.Seq(ber.Octets(k), ber.Set(vals...)))
					}
					c.Write(ber.Seq(ber.Integer(id), ber.Cons(0x64, ber.Octets(e.dn), ber.Seq(as...))))
				}
				c.Write(ber.Seq(ber.Integer(id), ber.Cons(0x65, ber.Enum(0), ber.Octets(""), ber.Octets(""))))
			}
		}
	}()
}

// R4-A1: exclude_ous is compared as a lower-cased string, not as a DN. An
// admin who writes the OU with the usual ", " spacing excludes nothing, and
// the people of that OU are published.
func TestR4ExcludeOUSpacing(t *testing.T) {
	a, b := net.Pipe()
	ous := []fakeEntry{
		{"OU=Staff,DC=corp,DC=local", map[string][]string{"ou": {"Staff"}}},
		{"OU=Hidden VIP,OU=Staff,DC=corp,DC=local", map[string][]string{"ou": {"Hidden VIP"}}},
	}
	people := []fakeEntry{
		{"CN=Alice,OU=Staff,DC=corp,DC=local", map[string][]string{"mail": {"alice@corp.example"}, "cn": {"Alice"}}},
		{"CN=Boss,OU=Hidden VIP,OU=Staff,DC=corp,DC=local", map[string][]string{"mail": {"boss@corp.example"}, "cn": {"Boss"}}},
	}
	serveFake(t, b, ous, people)
	cfg := &Config{Name: "t", BaseOUs: []string{"OU=Staff,DC=corp,DC=local"},
		ExcludeOUs: []string{"OU=Hidden VIP, OU=Staff, DC=corp, DC=local"}, MaxPeople: 100}
	snap, sum, err := Read(&Conn{c: a}, cfg, make([]byte, 32))
	if err != nil {
		t.Fatal(err)
	}
	for _, p := range snap.People {
		if p.Mail == "boss@corp.example" {
			t.Errorf("person in an excluded OU was exported (exclude_ous %q); summary %+v", cfg.ExcludeOUs[0], sum)
		}
	}
}

// R4-A2: every attribute the server sends is kept (not only the requested
// whitelist), and each value aliases the whole response buffer.
func TestR4EntryRetainsWholeMessage(t *testing.T) {
	a, b := net.Pipe()
	big := strings.Repeat("x", 512<<10)
	people := []fakeEntry{{"CN=Alice,OU=Staff,DC=corp,DC=local", map[string][]string{"mail": {"alice@corp.example"}, "junk": {big}}}}
	serveFake(t, b, nil, people)
	c := &Conn{c: a}
	es, err := c.Search("OU=Staff,DC=corp,DC=local", FAnd(FEq("objectCategory", "person")), []string{"mail"}, 10)
	if err != nil {
		t.Fatal(err)
	}
	t.Logf("unrequested attribute kept: %v (%d bytes)", es[0].Attrs["junk"] != nil, len(es[0].First("junk")))
	if es[0].Attrs["junk"] != nil {
		t.Errorf("entry keeps unrequested attributes (values are sub-slices of the response buffer)")
	}
}
