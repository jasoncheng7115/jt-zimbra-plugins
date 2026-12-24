package io.github.jasoncheng7115.zbrdoc;

import java.util.HashMap;
import java.util.Map;

/**
 * The WOPI file-lock table (a WOPI LOCK means "someone is editing this file"; it is not a JVM lock: every method is a
 * short synchronized call that returns at once). WOPI locks, in memory on the mailbox server that holds the owner's mailbox (WOPI requests for a document always
 * end up there, see {@link Forward}). A lock expires after 30 minutes unless refreshed.
 *
 * A lock belongs to the document server whose editing session took it: the operations of another server do not match it,
 * even with the same lock id (NCODS derives its lock ids from the document, so two NCODS servers can use the same one).
 * An empty server name (tests, unknown holder) matches every server.
 */
final class Locks {

    static final long TTL_MS = 30 * 60_000L;
    /** a lock its server has left keeps other servers out this long */
    static final long LEFT_MS = 2 * 60_000L;
    static final int MAX_LOCK_LEN = 1024;
    /** at most this many files locked at once (a full table refuses new locks until some expire) */
    static final int MAX_ENTRIES = 20_000;

    private static final class Entry {
        String lock;
        long expiry;
        String server;
        /** the holder's server asked to release it with a read-only token, see {@link #leave} */
        boolean left;

        Entry(String lock, long now, String server) {
            this.lock = lock;
            this.expiry = now + TTL_MS;
            this.server = server;
        }

        boolean of(String s) {
            return server.isEmpty() || s.isEmpty() || server.equals(s);
        }
    }

    private static final Map<String, Entry> LOCKS = new HashMap<>();   // fileId -> its lock

    private Locks() {
    }

    /** Result of a lock operation: ok, or conflict with the current lock ("" when there is none). */
    static final class Result {
        final boolean ok;
        final String current;

        Result(boolean ok, String current) {
            this.ok = ok;
            this.current = current == null ? "" : current;
        }
    }

    static boolean validId(String lock) {
        return lock != null && !lock.isEmpty() && lock.length() <= MAX_LOCK_LEN && !lock.matches(".*[\\r\\n].*");
    }

    private static Entry entry(String fileId, long now) {
        Entry l = LOCKS.get(fileId);
        if (l != null && l.expiry < now) {
            LOCKS.remove(fileId);
            return null;
        }
        return l;
    }

    private static Result conflict(Entry l) {
        return new Result(false, l == null ? null : l.lock);
    }

    /** Current lock or null (expired locks are removed). */
    static synchronized String current(String fileId, long now) {
        Entry l = entry(fileId, now);
        return l == null ? null : l.lock;
    }

    static Result acquireWopiLock(String fileId, String lock, long now) {
        return acquireWopiLock(fileId, lock, now, "");
    }

    /**
     * LOCK: free: taken; the server's own lock again: refreshed; other: conflict. A lock its server has already
     * {@link #leave left} is replaced by that server's next one. server: the doc server whose session asks.
     */
    static synchronized Result acquireWopiLock(String fileId, String lock, long now, String server) {
        Entry l = entry(fileId, now);
        if (l != null && !(l.of(server) && (l.lock.equals(lock) || l.left))) {
            return conflict(l);
        }
        if (l == null && LOCKS.size() >= MAX_ENTRIES) {
            purge(now);
            if (LOCKS.size() >= MAX_ENTRIES) {
                return new Result(false, "");
            }
        }
        LOCKS.put(fileId, new Entry(lock, now, server));
        return new Result(true, lock);
    }

    static Result replaceWopiLock(String fileId, String oldLock, String lock, long now) {
        return replaceWopiLock(fileId, oldLock, lock, now, "");
    }

    /** LOCK with X-WOPI-OldLock (UnlockAndRelock). */
    static synchronized Result replaceWopiLock(String fileId, String oldLock, String lock, long now, String server) {
        Entry l = entry(fileId, now);
        if (l == null || !l.of(server) || !l.lock.equals(oldLock)) {
            return conflict(l);
        }
        LOCKS.put(fileId, new Entry(lock, now, server));
        return new Result(true, lock);
    }

    static Result refreshWopiLock(String fileId, String lock, long now) {
        return refreshWopiLock(fileId, lock, now, "");
    }

    static synchronized Result refreshWopiLock(String fileId, String lock, long now, String server) {
        Entry l = entry(fileId, now);
        if (l == null || !l.of(server) || !l.lock.equals(lock)) {
            return conflict(l);
        }
        LOCKS.put(fileId, new Entry(lock, now, l.server));
        return new Result(true, lock);
    }

    static Result releaseWopiLock(String fileId, String lock, long now) {
        return releaseWopiLock(fileId, lock, now, "");
    }

    static synchronized Result releaseWopiLock(String fileId, String lock, long now, String server) {
        Entry l = entry(fileId, now);
        if (l == null || !l.of(server) || !l.lock.equals(lock)) {
            return conflict(l);
        }
        LOCKS.remove(fileId);
        return new Result(true, "");
    }

    /**
     * UNLOCK with a read-only token from the server that holds the lock. OxOOL and Collabora send it when the last person
     * in a document is a reader (the editors left before): they release with that person's token. The token may not
     * release it, but the server has said that nobody edits there: from then on the lock only keeps other servers out,
     * for {@link #LEFT_MS} at most. On its own server it is as good as gone ({@link #forSave}, a new LOCK), and it does
     * not count as editing ({@link #editor}: bindings, open documents, routing). An editor who does still use it takes it
     * back ({@link #used}, refresh). True when the lock is that server's.
     */
    static synchronized boolean leave(String fileId, String lock, long now, String server) {
        Entry l = entry(fileId, now);
        if (l == null || !l.of(server) || !l.lock.equals(lock)) {
            return false;
        }
        if (!l.left) {
            l.left = true;
            l.expiry = Math.min(l.expiry, now + LEFT_MS);
        }
        return true;
    }

    /** The lock's own editor saved with it: when it was {@link #leave left}, it is in use after all. */
    static synchronized void used(String fileId, String lock, long now, String server) {
        Entry l = entry(fileId, now);
        if (l != null && l.left && l.of(server) && l.lock.equals(lock)) {
            l.left = false;
            l.expiry = now + TTL_MS;
        }
    }

    /** The lock a save of this server has to match: null when there is none, or only one this server has left. */
    static synchronized String forSave(String fileId, String lock, long now, String server) {
        Entry l = entry(fileId, now);
        return l == null || l.left && l.of(server) && !l.lock.equals(lock) ? null : l.lock;
    }

    /** The doc server on which the file is being edited ("" unknown): the holder of a lock that was not left; or null. */
    static synchronized String editor(String fileId, long now) {
        Entry l = entry(fileId, now);
        return l == null || l.left ? null : l.server;
    }

    static boolean editing(String fileId, long now) {
        return editor(fileId, now) != null;
    }

    /** An editor was just routed to this server: a lock that another one has left does not keep him out. */
    static synchronized void dropLeft(String fileId, String server, long now) {
        Entry l = entry(fileId, now);
        if (l != null && l.left && !l.of(server)) {
            LOCKS.remove(fileId);
        }
    }

    /** The doc server whose session holds the file's lock ("" unknown), or null when not locked. */
    static synchronized String holder(String fileId, long now) {
        Entry l = entry(fileId, now);
        return l == null ? null : l.server;
    }

    /** Does another doc server than this one hold the file's lock? */
    static synchronized boolean heldElsewhere(String fileId, String server, long now) {
        Entry l = entry(fileId, now);
        return l != null && !l.of(server);
    }

    /**
     * Drops a file's lock only when a session of that doc server holds it (the server was disabled: its sessions are
     * refused anyway, so the lock is void). true when one was dropped.
     */
    static synchronized boolean clearIfHeldBy(String fileId, String server, long now) {
        String h = holder(fileId, now);
        if (h != null && !server.isEmpty() && h.equals(server)) {
            LOCKS.remove(fileId);
            return true;
        }
        return false;
    }

    static synchronized int size() {
        return LOCKS.size();
    }

    private static void purge(long now) {
        LOCKS.values().removeIf(l -> l.expiry < now);
    }
}
