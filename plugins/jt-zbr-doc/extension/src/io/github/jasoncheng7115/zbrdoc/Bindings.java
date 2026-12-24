package io.github.jasoncheng7115.zbrdoc;

import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Which doc server a document is open on: file id -> server id, in memory on the mailbox server that holds the
 * owner's mailbox (the open is routed there, see {@link Routing}, and the doc server's WOPI requests end up there, see
 * {@link Forward}). While a binding is active every new open of that file goes to the same doc server, so people who
 * work on the same document meet on one server and never edit it on two.
 *
 * A binding is active while
 *  - the file has a WOPI lock ({@link Locks}: someone is editing), or
 *  - it saw WOPI activity in the last {@link #IDLE_MS} (CheckFileInfo, GetFile, lock refresh, PutFile), or
 *  - an open was routed to it less than {@link #PENDING_MS} ago and the doc server has not called yet.
 * IDLE_MS is 20 minutes: longer than the 15-minute lock refresh of OxOOL / Collabora, so an editing session never
 * falls out between two refreshes; a reader who keeps a document open without any WOPI request for longer is not
 * counted any more (reading needs no lock: a later editor may then be routed to another server, which is safe).
 *
 * Open documents per doc server (for "busy" and "balance") are counted from the bindings on this mailbox server only.
 * The binding itself lasts {@link #IDLE_MS} (stickiness), but a document counts as open only while
 *  - it has a WOPI lock (someone is editing: the doc server refreshes the lock every 15 minutes and releases it when
 *    the editor closes), or
 *  - the doc server used it in the last {@link #COUNT_MS} (it was just loaded or saved; a reader's session makes no
 *    further WOPI requests, so nothing tells this server when a reader closes).
 * Each counted document is charged to one of the accounts that loaded it (WOPI requests with their token) that still
 * has room: at most {@link #capFor} per account and server (a quarter of the server's limit, at most
 * {@link #PER_ACCOUNT_COUNTED}), so k accounts can make up at most k x cap of a server's count, also with shared
 * documents. A document opened but not loaded yet counts at most once per account and server. So accounts cannot make
 * the servers look busy without keeping real editor sessions open on them. One account may hold at most
 * {@link #PER_ACCOUNT_PENDING} bindings that no doc server has used yet, so it cannot fill the table with opens it
 * never loads; opening such a file again does not extend its 2 minutes. One account may have created at most
 * {@link #PER_ACCOUNT_BOUND} active bindings (opened or loaded first), and a full table ({@link #MAX}) makes room by
 * dropping the unlocked binding used longest ago, so a few accounts cannot fill the table and stop all opens.
 */
final class Bindings {

    static final long IDLE_MS = 20 * 60_000L;
    static final long PENDING_MS = 2 * 60_000L;
    /** a loaded document without a lock counts as open this long after the doc server's last request */
    static final long COUNT_MS = 5 * 60_000L;
    static final int PER_ACCOUNT_COUNTED = 10;
    static final int PER_ACCOUNT_PENDING = 30;
    /** active bindings one account may have created (opened or loaded first) */
    static final int PER_ACCOUNT_BOUND = 200;
    static final int MAX = 50_000;
    /** the table size actually used: MAX (smaller only in tests) */
    static int limit = MAX;
    /** an account at its counting limit on a server for this long is listed as unusual use */
    static final long CAP_ANOMALY_MS = 10 * 60_000L;
    /** counts not looked at for this long: whether an account dipped below its limit meanwhile is unknown, start over */
    static final long CAP_GAP_MS = 3 * 60_000L;
    private static long lastWatch;
    /** bindings removed to make room in a full table, and unlocked ones made under older routing settings (for tests) */
    static long evicted, stale;
    private static final int MAX_USERS = 50;

    /** Result of {@link #bind}. */
    enum Bound { OK, OTHER_SERVER, LIMIT }

    static final class B {
        final String server, creator;
        /** Settings.routingKey() when the binding was made (null: any) */
        String key;
        long last;
        boolean confirmed;
        /** accounts that opened it */
        final Set<String> users = new LinkedHashSet<>();
        /** accounts whose doc server session used it (WOPI requests with their token) */
        final Set<String> loaded = new LinkedHashSet<>();

        B(String server, String creator, long now, boolean confirmed) {
            this.server = server;
            this.creator = creator;
            this.last = now;
            this.confirmed = confirmed;
            users.add(creator);
            if (confirmed) {
                loaded.add(creator);
            }
        }
    }

    private static final LinkedHashMap<String, B> MAP = new LinkedHashMap<>();
    /** account|server -> since when at its counting limit; reported once an hour at most */
    private static final Map<String, Long> AT_CAP = new HashMap<>(), REPORTED = new HashMap<>();
    private static final java.util.List<String[]> CAP_EVENTS = new java.util.ArrayList<>();

    private Bindings() {
    }

    private static boolean active(String fileId, B b, long now) {
        if (now - b.last < (b.confirmed ? IDLE_MS : PENDING_MS) && now >= b.last - 60_000L) {
            return true;
        }
        return Locks.editing(fileId, now);
    }

    /** The server an open file is bound to, or null (inactive bindings are removed). */
    static synchronized String bound(String fileId, long now) {
        return bound(fileId, now, null);
    }

    /**
     * Like {@link #bound(String, long)}, for routing under the settings with this routing key: a binding made under
     * other routing settings (the administrator changed the strategy, order, enabled, "Use" or formats since) is
     * removed and not followed, unless the file has a WOPI lock (someone is editing: never a second server).
     */
    static synchronized String bound(String fileId, long now, String key) {
        B b = MAP.get(fileId);
        if (b == null) {
            return null;
        }
        if (!active(fileId, b, now)) {
            MAP.remove(fileId);
            return null;
        }
        if (key != null && b.key != null && !key.equals(b.key) && !Locks.editing(fileId, now)) {
            MAP.remove(fileId);
            stale++;
            return null;
        }
        return b.server;
    }

    /**
     * An open was routed to server: bind the file (or add the account to the existing binding of the same server).
     * OTHER_SERVER: the file is bound to another server meanwhile (a doc server's request came in between); LIMIT:
     * the account has too many opens that were never loaded or too many bindings, or the table is full of locked files.
     */
    static Bound bind(String fileId, String server, String accountId, long now) {
        return bind(fileId, server, accountId, now, null);
    }

    /** key: Settings.routingKey() of the settings the server was chosen with (see {@link #bound(String, long, String)}). */
    static synchronized Bound bind(String fileId, String server, String accountId, long now, String key) {
        B b = MAP.get(fileId);
        if (b != null && active(fileId, b, now)) {
            if (!b.server.equals(server)) {
                return Bound.OTHER_SERVER;   // never rebind an open file
            }
            if (!b.confirmed && !b.users.contains(accountId)) {
                b.last = now;   // someone else is opening it too; the same account opening it again does not extend it
            }
            if (b.users.size() < MAX_USERS) {
                b.users.add(accountId);
            }
            return Bound.OK;
        }
        if (b != null) {
            MAP.remove(fileId);
        }
        int pending = 0, all = 0;
        for (Map.Entry<String, B> e : MAP.entrySet()) {
            B o = e.getValue();
            if (o.creator.equals(accountId) && active(e.getKey(), o, now)) {
                if (++all >= PER_ACCOUNT_BOUND || (!o.confirmed && ++pending >= PER_ACCOUNT_PENDING)) {
                    return Bound.LIMIT;
                }
            }
        }
        if (!room(now)) {
            return Bound.LIMIT;
        }
        B nb = new B(server, accountId, now, false);
        nb.key = key;
        MAP.put(fileId, nb);
        return Bound.OK;
    }

    /** {@link #touch(String, String, String, long, boolean)} that may always take up a binding (for tests). */
    static boolean touch(String fileId, String server, String accountId, long now) {
        return touch(fileId, server, accountId, now, true, null);
    }

    static boolean touch(String fileId, String server, String accountId, long now, boolean mayBind) {
        return touch(fileId, server, accountId, now, mayBind, null);
    }

    /**
     * A WOPI request of server (named in the token) used the file: refresh its binding to that server. Without an
     * active binding, bind it to server only when mayBind (the current strategy would choose that server for the
     * format right now, see {@link Router#mayAdopt}) or when that server's session holds the file's WOPI lock;
     * otherwise the request goes on and the file stays unbound. The lock decides when the two disagree: a server that
     * holds the file's lock is the one where it is being edited, whatever the binding says.
     * False: the file is in use on another server (bound to it, or locked there).
     */
    static synchronized boolean touch(String fileId, String server, String accountId, long now, boolean mayBind, String key) {
        B b = MAP.get(fileId);
        String editor = Locks.editor(fileId, now);
        if (editor != null && !editor.isEmpty() && !editor.equals(server)) {
            return false;
        }
        if (b != null && active(fileId, b, now) && (b.server.equals(server) || !server.equals(editor))) {
            if (!b.server.equals(server)) {
                return false;
            }
            b.last = now;
            b.confirmed = true;
            if (b.users.size() < MAX_USERS) {
                b.users.add(accountId);
            }
            if (b.loaded.size() < MAX_USERS) {
                b.loaded.add(accountId);
            }
            return true;
        }
        if (b != null) {
            MAP.remove(fileId);
        }
        if (!mayBind && !server.equals(editor)) {
            return true;   // an old session on a server the strategy no longer uses (or a busy one): do not pin the file
        }
        int all = 0;
        for (Map.Entry<String, B> e : MAP.entrySet()) {
            B o = e.getValue();
            if (o.creator.equals(accountId) && active(e.getKey(), o, now) && ++all >= PER_ACCOUNT_BOUND) {
                return true;   // nothing to remember for this account; the request itself goes on
            }
        }
        if (!room(now)) {
            return true;
        }
        B nb = new B(server, accountId, now, true);
        nb.key = key;
        MAP.put(fileId, nb);
        return true;
    }

    /**
     * Makes room for one more binding: inactive ones go first; when the table is still full, the binding without a
     * WOPI lock that was used longest ago (stickiness only: its next open may go to another server, which is safe
     * without a lock). False only when every binding has a lock.
     */
    private static boolean room(long now) {
        if (MAP.size() < limit) {
            return true;
        }
        purge(now);
        if (MAP.size() < limit) {
            return true;
        }
        String oldest = null;
        long at = Long.MAX_VALUE;
        for (Map.Entry<String, B> e : MAP.entrySet()) {
            if (e.getValue().last < at && !Locks.editing(e.getKey(), now)) {
                oldest = e.getKey();
                at = e.getValue().last;
            }
        }
        if (oldest == null) {
            return false;
        }
        MAP.remove(oldest);
        evicted++;
        return true;
    }

    /** How many single-account documents one account counts for on a server with this limit (0 = no limit). */
    static int capFor(int maxDocs) {
        return maxDocs > 0 ? Math.max(1, Math.min(PER_ACCOUNT_COUNTED, maxDocs / 4)) : PER_ACCOUNT_COUNTED;
    }

    /** Open documents per server (see the class comment); maxDocs: server id -> its limit (absent = 0). */
    static synchronized Map<String, Integer> openCounts(long now, Map<String, Integer> maxDocs) {
        Map<String, Integer> out = new HashMap<>();
        Map<String, Integer> used = new HashMap<>(), pending = new HashMap<>();
        java.util.List<B> shared = new java.util.ArrayList<>();
        for (Iterator<Map.Entry<String, B>> it = MAP.entrySet().iterator(); it.hasNext();) {
            Map.Entry<String, B> e = it.next();
            B b = e.getValue();
            if (!active(e.getKey(), b, now)) {
                it.remove();
                continue;
            }
            if (b.loaded.isEmpty()) {
                if (pending.merge(b.creator + "|" + b.server, 1, Integer::sum) <= 1) {
                    out.merge(b.server, 1, Integer::sum);
                }
            } else if (Locks.editing(e.getKey(), now) || (now - b.last < COUNT_MS && now >= b.last - 60_000L)) {
                if (b.loaded.size() > 1) {
                    shared.add(b);   // after the single-loader ones, so they can use whichever loader has room left
                } else if (charge(b, used, maxDocs)) {
                    out.merge(b.server, 1, Integer::sum);
                }
            }
        }
        for (B b : shared) {
            if (charge(b, used, maxDocs)) {
                out.merge(b.server, 1, Integer::sum);
            }
        }
        watchCaps(used, maxDocs, now);
        return out;
    }

    /** Remembers accounts at their limit; one that stays there CAP_ANOMALY_MS becomes a cap event (drainCapEvents). */
    private static void watchCaps(Map<String, Integer> used, Map<String, Integer> maxDocs, long now) {
        if (lastWatch > 0 && (now - lastWatch > CAP_GAP_MS || now < lastWatch)) {
            AT_CAP.clear();
        }
        lastWatch = now;
        AT_CAP.keySet().removeIf(k -> {
            Integer u = used.get(k);
            return u == null || u < capFor(maxDocs.getOrDefault(k.substring(k.lastIndexOf('|') + 1), 0));
        });
        REPORTED.values().removeIf(t -> now - t > 3600_000L || now < t);
        for (Map.Entry<String, Integer> e : used.entrySet()) {
            String k = e.getKey();
            if (e.getValue() < capFor(maxDocs.getOrDefault(k.substring(k.lastIndexOf('|') + 1), 0))) {
                continue;
            }
            long since = AT_CAP.computeIfAbsent(k, x -> now);
            if (now - since >= CAP_ANOMALY_MS && !REPORTED.containsKey(k) && CAP_EVENTS.size() < 100) {
                REPORTED.put(k, now);
                int bar = k.lastIndexOf('|');
                CAP_EVENTS.add(new String[] { k.substring(0, bar), k.substring(bar + 1) });
            }
        }
    }

    /** Cap events since the last call: {account id, server id}. */
    static synchronized java.util.List<String[]> drainCapEvents() {
        java.util.List<String[]> out = new java.util.ArrayList<>(CAP_EVENTS);
        CAP_EVENTS.clear();
        return out;
    }

    /** Charges a document to the first of its loaders with room left on its server. */
    private static boolean charge(B b, Map<String, Integer> used, Map<String, Integer> maxDocs) {
        int cap = capFor(maxDocs.getOrDefault(b.server, 0));
        for (String who : b.loaded) {
            String k = who + "|" + b.server;
            if (used.getOrDefault(k, 0) < cap) {
                used.merge(k, 1, Integer::sum);
                return true;
            }
        }
        return false;
    }

    /** Active bindings per server, uncapped (for the console next to the counted number). */
    static synchronized Map<String, Integer> boundCounts(long now) {
        Map<String, Integer> out = new HashMap<>();
        for (Map.Entry<String, B> e : MAP.entrySet()) {
            if (active(e.getKey(), e.getValue(), now)) {
                out.merge(e.getValue().server, 1, Integer::sum);
            }
        }
        return out;
    }

    /** Forget a binding (its server was removed or disabled). */
    static synchronized void drop(String fileId) {
        MAP.remove(fileId);
    }

    static synchronized int size() {
        return MAP.size();
    }

    static synchronized void clear() {
        MAP.clear();
        AT_CAP.clear();
        REPORTED.clear();
        CAP_EVENTS.clear();
        lastWatch = 0;
        evicted = 0;
        stale = 0;
    }

    private static void purge(long now) {
        MAP.entrySet().removeIf(e -> !active(e.getKey(), e.getValue(), now));
    }

    private static final Object[] STRIPES = new Object[64];

    static {
        for (int i = 0; i < STRIPES.length; i++) {
            STRIPES[i] = new Object();
        }
    }

    /** Lock for "look up the binding, choose a server, bind" of one file, so two opens cannot pick two servers. */
    static Object lockFor(String fileId) {
        return STRIPES[Math.floorMod(fileId.hashCode(), STRIPES.length)];
    }
}
