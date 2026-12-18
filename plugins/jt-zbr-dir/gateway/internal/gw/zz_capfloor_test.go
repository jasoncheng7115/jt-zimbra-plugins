package gw

import "github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldap"

// See internal/ldap/zz_capfloor_test.go.
func init() { ldap.PersonCapFloor = ldap.MaxConnsPerPerson }
