// Package store persists gateway state in SQLite (SPEC 4.2): pushed
// content, sequence numbers, the event buffer, hourly stats, blocks, quota
// counters and known networks per credential.
//
// Every statement is parameterised; no SQL text is ever built from input.
package store

import (
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"time"

	_ "modernc.org/sqlite" // pure-Go driver, no CGO

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/event"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/stats"
)

// Store wraps the database.
type Store struct {
	db *sql.DB
}

const schema = `
CREATE TABLE IF NOT EXISTS kv (k TEXT PRIMARY KEY, v BLOB NOT NULL);
CREATE TABLE IF NOT EXISTS events (id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL, data TEXT NOT NULL);
CREATE INDEX IF NOT EXISTS events_ts ON events(ts);
CREATE TABLE IF NOT EXISTS stats (hour INTEGER PRIMARY KEY, data TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS known (cred TEXT NOT NULL, net TEXT NOT NULL, first INTEGER NOT NULL, last INTEGER NOT NULL, PRIMARY KEY (cred, net));
CREATE INDEX IF NOT EXISTS known_net ON known(net, last);
CREATE TABLE IF NOT EXISTS quota (day INTEGER NOT NULL, k TEXT NOT NULL, n INTEGER NOT NULL, PRIMARY KEY (day, k));
`

// Open opens (and creates) the database in dir. The directory must be
// private (0700); the file is created 0600.
func Open(dir string) (*Store, error) {
	st, err := os.Stat(dir)
	if err != nil {
		return nil, err
	}
	if !st.IsDir() {
		return nil, errors.New("data dir is not a directory")
	}
	if st.Mode().Perm()&0o077 != 0 {
		return nil, fmt.Errorf("data dir %s must not be accessible by group or others (mode %o)", dir, st.Mode().Perm())
	}
	path := filepath.Join(dir, "gw.db")
	if _, err := os.Stat(path); errors.Is(err, os.ErrNotExist) {
		f, err := os.OpenFile(path, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0o600)
		if err != nil {
			return nil, err
		}
		f.Close()
	}
	db, err := sql.Open("sqlite", "file:"+path+"?_pragma=journal_mode(WAL)&_pragma=busy_timeout(5000)&_pragma=synchronous(NORMAL)&_pragma=secure_delete(ON)")
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(1)
	if _, err := db.Exec(schema); err != nil {
		db.Close()
		return nil, err
	}
	for _, suf := range []string{"", "-wal", "-shm"} {
		_ = os.Chmod(path+suf, 0o600)
	}
	return &Store{db: db}, nil
}

// Close closes the database.
func (s *Store) Close() error { return s.db.Close() }

// Put stores a value.
func (s *Store) Put(k string, v []byte) error {
	_, err := s.db.Exec(`INSERT INTO kv(k,v) VALUES(?,?) ON CONFLICT(k) DO UPDATE SET v=excluded.v`, k, v)
	return err
}

// PutMany stores several values in one transaction.
func (s *Store) PutMany(kv map[string][]byte) error {
	tx, err := s.db.Begin()
	if err != nil {
		return err
	}
	for k, v := range kv {
		if _, err := tx.Exec(`INSERT INTO kv(k,v) VALUES(?,?) ON CONFLICT(k) DO UPDATE SET v=excluded.v`, k, v); err != nil {
			tx.Rollback()
			return err
		}
	}
	return tx.Commit()
}

// Get loads a value; ok is false when missing.
func (s *Store) Get(k string) ([]byte, bool, error) {
	var v []byte
	err := s.db.QueryRow(`SELECT v FROM kv WHERE k=?`, k).Scan(&v)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, false, nil
	}
	return v, err == nil, err
}

// SaveEvents implements event.Sink.
func (s *Store) SaveEvents(es []*event.Event) error {
	tx, err := s.db.Begin()
	if err != nil {
		return err
	}
	for _, e := range es {
		b, _ := json.Marshal(e)
		r, err := tx.Exec(`INSERT INTO events(ts,data) VALUES(?,?)`, e.TS, string(b))
		if err != nil {
			tx.Rollback()
			return err
		}
		e.ID, _ = r.LastInsertId()
	}
	return tx.Commit()
}

// Events returns up to limit events with id > after.
func (s *Store) Events(after int64, limit int) ([]json.RawMessage, int64, error) {
	rows, err := s.db.Query(`SELECT id, data FROM events WHERE id > ? ORDER BY id LIMIT ?`, after, limit)
	if err != nil {
		return nil, after, err
	}
	defer rows.Close()
	var out []json.RawMessage
	last := after
	for rows.Next() {
		var id int64
		var d string
		if err := rows.Scan(&id, &d); err != nil {
			return nil, after, err
		}
		var e event.Event
		if json.Unmarshal([]byte(d), &e) != nil {
			continue
		}
		e.ID = id
		b, _ := json.Marshal(&e)
		out = append(out, b)
		last = id
	}
	return out, last, rows.Err()
}

// LastEventID returns the highest event id.
func (s *Store) LastEventID() int64 {
	var id sql.NullInt64
	_ = s.db.QueryRow(`SELECT MAX(id) FROM events`).Scan(&id)
	return id.Int64
}

// SaveStats upserts hours.
func (s *Store) SaveStats(hs []stats.Hour) error {
	tx, err := s.db.Begin()
	if err != nil {
		return err
	}
	for _, h := range hs {
		b, _ := json.Marshal(h)
		if _, err := tx.Exec(`INSERT INTO stats(hour,data) VALUES(?,?) ON CONFLICT(hour) DO UPDATE SET data=excluded.data`, h.Hour, string(b)); err != nil {
			tx.Rollback()
			return err
		}
	}
	return tx.Commit()
}

// LoadStats returns hours at or after since.
func (s *Store) LoadStats(since int64) ([]stats.Hour, error) {
	rows, err := s.db.Query(`SELECT data FROM stats WHERE hour >= ? ORDER BY hour`, since)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []stats.Hour
	for rows.Next() {
		var d string
		if err := rows.Scan(&d); err != nil {
			return nil, err
		}
		var h stats.Hour
		if json.Unmarshal([]byte(d), &h) == nil {
			out = append(out, h)
		}
	}
	return out, rows.Err()
}

// Known records that a credential was used from a network. It returns true
// when the pair is new (SPEC 7.4: first use from a new IP).
func (s *Store) Known(cred, net string, now time.Time) (bool, error) {
	r, err := s.db.Exec(`INSERT INTO known(cred,net,first,last) VALUES(?,?,?,?) ON CONFLICT(cred,net) DO NOTHING`, cred, net, now.Unix(), now.Unix())
	if err != nil {
		return false, err
	}
	n, _ := r.RowsAffected()
	if n == 0 {
		_, err = s.db.Exec(`UPDATE known SET last=? WHERE cred=? AND net=?`, now.Unix(), cred, net)
		return false, err
	}
	return true, nil
}

// KnownNets returns networks with a successful sign-in since t (latest time).
// KnownNetCreds returns, per network with a sign-in since t, the credential of its latest sign-in.
func (s *Store) KnownNetCreds(since time.Time) (map[string]string, error) {
	rows, err := s.db.Query(`SELECT net, cred, last FROM known WHERE last >= ? ORDER BY last`, since.Unix())
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[string]string{}
	for rows.Next() {
		var n, c string
		var t int64
		if rows.Scan(&n, &c, &t) == nil {
			out[n] = c // ordered by time: the latest wins
		}
	}
	return out, rows.Err()
}

func (s *Store) KnownNets(since time.Time) (map[string]int64, error) {
	rows, err := s.db.Query(`SELECT net, MAX(last) FROM known WHERE last >= ? GROUP BY net`, since.Unix())
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[string]int64{}
	for rows.Next() {
		var n string
		var t int64
		if rows.Scan(&n, &t) == nil {
			out[n] = t
		}
	}
	return out, rows.Err()
}

// NetSeen reports whether any credential logged in from net since t
// (emergency mode allow list, SPEC 6.1).
func (s *Store) NetSeen(net string, since time.Time) bool {
	var n int
	_ = s.db.QueryRow(`SELECT COUNT(*) FROM known WHERE net=? AND last>=?`, net, since.Unix()).Scan(&n)
	return n > 0
}

// AddQuota adds n to a daily counter and returns the new total.
func (s *Store) AddQuota(day int64, k string, n int64) (int64, error) {
	var total int64
	err := s.db.QueryRow(`INSERT INTO quota(day,k,n) VALUES(?,?,?) ON CONFLICT(day,k) DO UPDATE SET n=n+excluded.n RETURNING n`, day, k, n).Scan(&total)
	return total, err
}

// Quota returns the current daily counter.
func (s *Store) Quota(day int64, k string) int64 {
	var n int64
	_ = s.db.QueryRow(`SELECT n FROM quota WHERE day=? AND k=?`, day, k).Scan(&n)
	return n
}

// CapEvents deletes the oldest events beyond max rows.
func (s *Store) CapEvents(max int64) error {
	_, err := s.db.Exec(`DELETE FROM events WHERE id <= (SELECT MAX(id) FROM events) - ?`, max)
	return err
}

// Prune removes events, stats, quotas and known networks past retention.
func (s *Store) Prune(now time.Time, eventKeep, statsKeep, knownKeep time.Duration) error {
	if _, err := s.db.Exec(`DELETE FROM events WHERE ts < ?`, now.Add(-eventKeep).UnixMilli()); err != nil {
		return err
	}
	if _, err := s.db.Exec(`DELETE FROM stats WHERE hour < ?`, now.Add(-statsKeep).Unix()); err != nil {
		return err
	}
	if _, err := s.db.Exec(`DELETE FROM quota WHERE day < ?`, now.AddDate(0, 0, -2).Unix()/86400); err != nil {
		return err
	}
	_, err := s.db.Exec(`DELETE FROM known WHERE last < ?`, now.Add(-knownKeep).Unix())
	return err
}

// DeleteCredKnown forgets networks of credentials that no longer exist.
func (s *Store) DeleteCredKnown(keep map[string]bool) error {
	rows, err := s.db.Query(`SELECT DISTINCT cred FROM known`)
	if err != nil {
		return err
	}
	var gone []string
	for rows.Next() {
		var c string
		if rows.Scan(&c) == nil && !keep[c] {
			gone = append(gone, c)
		}
	}
	rows.Close()
	for _, c := range gone {
		if _, err := s.db.Exec(`DELETE FROM known WHERE cred=?`, c); err != nil {
			return err
		}
	}
	return nil
}
