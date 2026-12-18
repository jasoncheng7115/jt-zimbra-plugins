package ldap

import (
	"strings"
	"testing"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldaptest"
)

// Thunderbird 153 interop over the wire (uses the sign-in only test data:
// alice and bob published, two sign-in only accounts).

func tbQuickFilter(v string) []byte {
	return ldaptest.Or(ldaptest.Sub("cn", "", []string{v}, ""), ldaptest.Sub("mail", "", []string{v}, ""),
		ldaptest.Sub("givenName", "", []string{v}, ""), ldaptest.Sub("sn", "", []string{v}, ""))
}

func TestThunderbirdQuickSearch(t *testing.T) {
	_, addr, _ := soServer(t)
	c := soBound(t, addr, "bob@example.com")
	for typed, want := range map[string]int{"Alice": 1, "ali": 1, "wang": 1, "Bob": 1, "example": 0, "com": 0, "hidden": 0} {
		r := soSearch(t, c, ldaptest.SearchOp(soBase, 2, 0, tbQuickFilter(typed), "cn", "mail"))
		if r.code != Success || len(r.dns) != want {
			t.Errorf("quick search %q: %+v (want %d)", typed, r, want)
		}
	}
	// Harvesting through the mail branch stays refused or empty.
	for name, f := range map[string][]byte{
		"*@*":            ldaptest.Sub("mail", "", []string{"@"}, ""),
		"*@example.com":  ldaptest.Sub("mail", "", nil, "@example.com"),
		"*.com":          ldaptest.Sub("mail", "", nil, ".com"),
		"quick 1 letter": tbQuickFilter("a"),
	} {
		r := soSearch(t, c, ldaptest.SearchOp(soBase, 2, 0, f, "mail"))
		if len(r.dns) != 0 {
			t.Errorf("%s returned %v", name, r.dns)
		}
	}
}

// Thunderbird opens the connection (TLS) and then asks for the password: a
// user typing for more than 10 s must still be able to sign in.
func TestUnboundAfterTLSWaitsForSlowPassword(t *testing.T) {
	if testing.Short() {
		t.Skip("waits 12 s")
	}
	_, addr, _ := soServer(t)
	c, err := ldaptest.Dial(addr) // the TLS handshake is done here
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	time.Sleep(12 * time.Second)
	if code, err := c.Bind("bob@example.com", soPW); err != nil || code != Success {
		t.Fatalf("bind 12 s after the handshake: %d %v", code, err)
	}
}

// tbAttrs is the attribute list Thunderbird 153 sends with every address book
// search (its default attribute map, getAllCardAttributes): 107 names, more
// than the old limit of 32, which answered a protocol error and left
// Thunderbird "Searching..." for ever.
const tbAttrs = "BirthDay,birthday,BirthMonth,birthmonth,BirthYear,birthyear,CellularNumber,mobile,cellphone,carphone,Company,o,company," +
	"Custom1,mozillaCustom1,custom1,Custom2,mozillaCustom2,custom2,Custom3,mozillaCustom3,custom3,Custom4,mozillaCustom4,custom4," +
	"Department,ou,department,departmentnumber,orgunit,DisplayName,cn,commonname,FaxNumber,facsimiletelephonenumber,fax,FirstName," +
	"givenName,HomeAddress,mozillaHomeStreet,HomeAddress2,mozillaHomeStreet2,HomeCity,mozillaHomeLocalityName,HomeCountry," +
	"mozillaHomeCountryName,HomePhone,homePhone,HomeState,mozillaHomeState,HomeZipCode,mozillaHomePostalCode,JobTitle,title," +
	"LastModifiedDate,modifytimestamp,LastName,sn,surname,NickName,mozillaNickname,xmozillanickname,Notes,description,notes," +
	"PagerNumber,pager,pagerphone,PrimaryEmail,mail,SecondEmail,mozillaSecondEmail,xmozillasecondemail,WebPage1,mozillaWorkUrl," +
	"workurl,labeledURI,WebPage2,mozillaHomeUrl,homeurl,WorkAddress,street,streetaddress,postOfficeBox,WorkAddress2," +
	"mozillaWorkStreet2,WorkCity,l,locality,WorkCountry,c,countryname,WorkPhone,telephoneNumber,WorkState,st,region,WorkZipCode," +
	"postalCode,zip,_AimScreenName,nsAIMid,nscpaimscreenname"

func TestThunderbirdAttributeList(t *testing.T) {
	_, addr, _ := soServer(t)
	c := soBound(t, addr, "bob@example.com")
	attrs := strings.Split(tbAttrs, ",")
	if len(attrs) <= 32 || len(attrs) > MaxAttrs {
		t.Fatalf("%d attributes", len(attrs))
	}
	es, code, err := c.Search(ldaptest.SearchOp(soBase, 2, 0, tbQuickFilter("Alice"), attrs...))
	if err != nil || code != Success || len(es) != 1 {
		t.Fatalf("Thunderbird search: %v %d %v", err, code, es)
	}
	got := map[string]int{} // attribute names are case-insensitive: the first requested spelling is returned
	for k, v := range es[0].Attrs {
		got[strings.ToLower(k)] += len(v)
	}
	if got["cn"] != 1 || got["mail"] != 1 || got["department"] != 1 || got["ou"] != 0 {
		t.Fatalf("attributes: %v", es[0].Attrs)
	}
	e := es[0]
	for k := range e.Attrs { // only published fields, each once
		if f := strings.ToLower(k); f != "cn" && f != "mail" && f != "sn" && f != "givenname" && f != "department" && f != "title" && f != "displayname" {
			t.Errorf("unexpected attribute %s", k)
		}
	}
	// Still bounded: more than MaxAttrs names is refused.
	many := make([]string, MaxAttrs+1)
	for i := range many {
		many[i] = "cn"
	}
	if _, code, err := c.Search(ldaptest.SearchOp(soBase, 2, 0, tbQuickFilter("Alice"), many...)); err == nil && code == Success {
		t.Fatal("more than MaxAttrs attributes accepted")
	}
}

// Thunderbird 153's Account Hub saves the address book URL without a scope,
// so its searches arrive as base scope on the base DN: a person search there
// is answered from the subtree; a container read still answers the container.
func TestThunderbirdBaseScopeSearch(t *testing.T) {
	_, addr, _ := soServer(t)
	c := soBound(t, addr, "bob@example.com")
	attrs := strings.Split(tbAttrs, ",")
	es, code, err := c.Search(ldaptest.SearchOp(soBase, 0, 0, tbQuickFilter("Alice"), attrs...))
	if err != nil || code != Success || len(es) != 1 || !strings.HasPrefix(es[0].DN, "uid=") {
		t.Fatalf("base scope person search: %v %d %v", err, code, es)
	}
	es, code, err = c.Search(ldaptest.SearchOp("ou=台北,"+soBase, 0, 0, ldaptest.Sub("cn", "ali", nil, ""), "cn"))
	if err != nil || code != Success || len(es) != 1 {
		t.Fatalf("base scope person search on an OU: %v %d %v", err, code, es)
	}
	for _, f := range [][]byte{ldaptest.Pres("objectClass"), ldaptest.Eq("objectClass", "organizationalUnit")} {
		es, code, err = c.Search(ldaptest.SearchOp(soBase, 0, 0, f, "objectClass"))
		if err != nil || code != Success || len(es) != 1 || es[0].DN != soBase {
			t.Fatalf("container read: %v %d %v", err, code, es)
		}
	}
	// Still a search: list-all refused, short terms answered empty, hidden accounts never.
	if r := soSearch(t, c, ldaptest.SearchOp(soBase, 0, 0, ldaptest.Sub("mail", "", nil, "@example.com"))); len(r.dns) != 1 || r.dns[0] != soBase {
		t.Fatalf("domain wildcard at base scope: %+v", r) // not restrictive: the container read
	}
	if r := soSearch(t, c, ldaptest.SearchOp(soBase, 0, 0, tbQuickFilter("hidden"))); len(r.dns) != 0 {
		t.Fatalf("sign-in only account found at base scope: %+v", r)
	}
}
