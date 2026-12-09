package io.github.jasoncheng7115.zbrdoc;

import java.util.HashMap;
import java.util.Map;

/**
 * WOPI locks, in memory on the mailbox server that holds the owner's mailbox (WOPI requests for a document always
 * end up there, see {@link Forward}). A lock expires after 30 minutes unless refreshed.
 */
final class Locks {

    static final long TTL_MS = 30 * 60_000L;
    static final int MAX_LOCK_LEN = 1024;
    private static final int MAX_ENTRIES = 100_000;
    private static final Map<String, String[]> LOCKS = new HashMap<>();   // fileId → {lock, expiry}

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

    /** LOCK: free → lock; same lock → refresh; other → conflict. */
    static synchronized Result lock(String fileId, String lock, long now) {
        String cur = current(fileId, now);
        if (cur == null || cur.equals(lock)) {
            if (cur == null && LOCKS.size() >= MAX_ENTRIES) {
                purge(now);
                if (LOCKS.size() >= MAX_ENTRIES) {
                    return new Result(false, "");
                }
            }
            LOCKS.put(fileId, new String[] { lock, String.valueOf(now + TTL_MS) });
            return new Result(true, lock);
        }
        return new Result(false, cur);
    }

    /** LOCK with X-WOPI-OldLock (UnlockAndRelock). */
    static synchronized Result relock(String fileId, String oldLock, String lock, long now) {
        String cur = current(fileId, now);
        if (cur != null && cur.equals(oldLock)) {
            LOCKS.put(fileId, new String[] { lock, String.valueOf(now + TTL_MS) });
            return new Result(true, lock);
        }
        return new Result(false, cur);
    }

    static synchronized Result refresh(String fileId, String lock, long now) {
        String cur = current(fileId, now);
        if (cur != null && cur.equals(lock)) {
            LOCKS.put(fileId, new String[] { lock, String.valueOf(now + TTL_MS) });
            return new Result(true, lock);
        }
        return new Result(false, cur);
    }

    static synchronized Result unlock(String fileId, String lock, long now) {
        String cur = current(fileId, now);
        if (cur != null && cur.equals(lock)) {
            LOCKS.remove(fileId);
            return new Result(true, "");
        }
        return new Result(false, cur);
    }

    static synchronized int size() {
        return LOCKS.size();
    }

    private static void purge(long now) {
        LOCKS.values().removeIf(l -> Long.parseLong(l[1]) < now);
    }
}
