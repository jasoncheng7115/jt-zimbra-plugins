package ldap

// Tests written before the per-person cap scaled with max_conns open more signed-in connections of one person on
// tiny servers; they get the full cap. TestR16BoundConnsFillServer and TestR19TenantCap use the real floor.
func init() { PersonCapFloor = MaxConnsPerPerson }

func realCapFloor() func() {
	PersonCapFloor = 2
	return func() { PersonCapFloor = MaxConnsPerPerson }
}
