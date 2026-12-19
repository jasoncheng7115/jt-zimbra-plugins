package io.github.jasoncheng7115.zbrdoc;

import java.util.HashMap;
import java.util.Map;

/**
 * The WOPI file-lock table (a WOPI LOCK means "someone is editing this file"; it is not a JVM lock: every method is a
 * short synchronized call that returns at once). WOPI locks, in memory on the mailbox server that holds the owner's mailbox (WOPI requests for a document always
 * end up there, see {@link Forward}). A lock expires after 30 minutes unless refreshed.
 */
final class Locks {

    static final long TTL_MS = 30 * 60_000L;
    static final int MAX_LOCK_LEN = 1024;
    /** at most this many files locked at once (a full table refuses new locks until some expire) */
    static final int MAX_ENTRIES = 20_000;
    private static final Map<String, String[]> LOCKS = new HashMap<>();   // fileId → {lock, expiry, doc server id}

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

    /** Current lock or null (expired locks are removed). */
    static synchronized String current(String fileId, long now) {
        String[] l = LOCKS.get(fileId);
        if (l != null && Long.parseLong(l[1]) < now) {
            LOCKS.remove(fileId);
            return null;
        }
        return l == null ? null : l[0];
    }

    static Result acquireWopiLock(String fileId, String lock, long now) {
        return acquireWopiLock(fileId, lock, now, "");
    }

    /** LOCK: free → lock; same lock → refresh; other → conflict. server: the doc server whose session holds it. */
    static synchronized Result acquireWopiLock(String fileId, String lock, long now, String server) {
        String cur = current(fileId, now);
        if (cur == null || cur.equals(lock)) {
            if (cur == null && LOCKS.size() >= MAX_ENTRIES) {
                purge(now);
                if (LOCKS.size() >= MAX_ENTRIES) {
                    return new Result(false, "");
                }
            }
            LOCKS.put(fileId, new String[] { lock, String.valueOf(now + TTL_MS), server });
            return new Result(true, lock);
        }
        return new Result(false, cur);
    }

    static Result replaceWopiLock(String fileId, String oldLock, String lock, long now) {
        return replaceWopiLock(fileId, oldLock, lock, now, "");
    }

    /** LOCK with X-WOPI-OldLock (UnlockAndRelock). */
    static synchronized Result replaceWopiLock(String fileId, String oldLock, String lock, long now, String server) {
        String cur = current(fileId, now);
        if (cur != null && cur.equals(oldLock)) {
            LOCKS.put(fileId, new String[] { lock, String.valueOf(now + TTL_MS), server });
            return new Result(true, lock);
        }
        return new Result(false, cur);
    }

    static synchronized Result refreshWopiLock(String fileId, String lock, long now) {
        String cur = current(fileId, now);
        if (cur != null && cur.equals(lock)) {
            String[] l = LOCKS.get(fileId);
            LOCKS.put(fileId, new String[] { lock, String.valueOf(now + TTL_MS), l.length > 2 ? l[2] : "" });
            return new Result(true, lock);
        }
        return new Result(false, cur);
    }

    static synchronized Result releaseWopiLock(String fileId, String lock, long now) {
        String cur = current(fileId, now);
        if (cur != null && cur.equals(lock)) {
            LOCKS.remove(fileId);
            return new Result(true, "");
        }
        return new Result(false, cur);
    }

    /** The doc server whose session holds the file's lock ("" unknown), or null when not locked. */
    static synchronized String holder(String fileId, long now) {
        if (current(fileId, now) == null) {
            return null;
        }
        String[] l = LOCKS.get(fileId);
        return l.length > 2 ? l[2] : "";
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
        LOCKS.values().removeIf(l -> Long.parseLong(l[1]) < now);
    }
}
