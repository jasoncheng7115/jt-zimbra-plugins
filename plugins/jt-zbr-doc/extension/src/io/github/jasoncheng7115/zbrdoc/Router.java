package io.github.jasoncheng7115.zbrdoc;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Which doc server an open goes to (docs/ROUTING.md). Pure decision logic: reachability, supported formats and open
 * counts come from {@link Env}, so every strategy can be tested offline.
 *
 * Candidates: enabled servers, in list order, whose discovery supports the format (view, or edit for an edit open),
 * further limited by the strategy - "format": the server's formats (null = all) include the extension; "fixed": the
 * server is marked "use". Then
 *  - priority / format / fixed: the first candidate that is reachable and not busy;
 *  - balance: among reachable, not busy candidates the lowest load (open / maxDocs, or open when maxDocs is 0); ties
 *    by list order.
 * Busy: maxDocs &gt; 0 and open &gt;= maxDocs. With a single configured server the strategy, "use", "formats" and
 * maxDocs do not apply (the settings page greys them out): that server is used when it is enabled, supports the
 * format and is reachable.
 *
 * A file that is already open (bound) goes to its server whatever the strategy or load, as long as that server is
 * still enabled and supports the format; if it is unreachable the open is refused ("try again later"), never routed
 * elsewhere: two doc servers must never edit the same file. One exception: an edit open of a file bound to a server
 * that can only view that format, while nobody holds a WOPI lock on it (so nobody edits it): the binding is dropped
 * and the open routed again, so a reader cannot keep the owner from editing.
 */
final class Router {

    interface Env {
        /** reachable: TRUE, FALSE, or null when not known yet (its first probe has not answered) */
        Boolean up(Settings.Server s);

        Connector.Formats formats(Settings.Server s);

        /** open documents per server id (looked up once per decision) */
        Map<String, Integer> openCounts(Settings cfg);
    }

    /** The chosen server, or an error code: no_server, format, busy, bound_down. */
    static final class Pick {
        final Settings.Server server;
        final String error;
        /** the file's binding pointed to a server that is gone, disabled or cannot open the format: drop it */
        final boolean dropBinding;
        /** ... and that server is explicitly disabled: its sessions are refused, so a lock its session holds is void */
        boolean clearLock;

        private Pick(Settings.Server server, String error, boolean dropBinding) {
            this.server = server;
            this.error = error;
            this.dropBinding = dropBinding;
        }

        static Pick of(Settings.Server s, boolean drop) {
            return new Pick(s, null, drop);
        }

        static Pick fail(String error, boolean drop) {
            return new Pick(null, error, drop);
        }

        Pick clearingLock(boolean c) {
            clearLock = c;
            return this;
        }
    }

    private Router() {
    }

    static boolean supports(Connector.Formats f, String ext, boolean edit) {
        return f != null && f.ok() && (edit ? f.canEdit(ext) : f.canView(ext));
    }

    /** Servers the strategy may use for this format and mode (enabled, strategy filter, discovery), in list order. */
    static List<Settings.Server> candidates(Settings cfg, String ext, boolean edit, Env env) {
        return candidates(cfg, ext, edit, env, null);
    }

    /** unknown[0] is set when a server passed the settings filters but its formats could not be read (unreachable). */
    private static List<Settings.Server> candidates(Settings cfg, String ext, boolean edit, Env env, boolean[] unknown) {
        List<Settings.Server> out = new ArrayList<>();
        boolean single = cfg.servers().size() == 1;
        String st = cfg.strategy();
        for (Settings.Server s : cfg.servers()) {
            if (!s.enabled) {
                continue;
            }
            if (!single && st.equals("format") && s.formats != null && !s.formats.contains(ext)) {
                continue;
            }
            if (!single && st.equals("fixed") && !s.use) {
                continue;
            }
            Connector.Formats f = env.formats(s);
            if (!supports(f, ext, edit)) {
                if (unknown != null && (f == null || !f.ok())) {
                    unknown[0] = true;
                }
                continue;
            }
            out.add(s);
        }
        return out;
    }

    static Pick choose(Settings cfg, String ext, boolean edit, String boundServerId, Env env) {
        return choose(cfg, ext, edit, boundServerId, false, env);
    }

    /** locked: the file has a WOPI lock (someone is editing it right now). */
    static Pick choose(Settings cfg, String ext, boolean edit, String boundServerId, boolean locked, Env env) {
        boolean single = cfg.servers().size() == 1;
        boolean drop = false, gone = false;
        if (boundServerId != null) {
            Settings.Server b = cfg.server(boundServerId);
            if (b == null && locked) {
                // not in the settings, and someone holds a lock: never route a second editor elsewhere (the lock
                // expires on its own after 30 minutes when the server was really removed)
                return Pick.fail("bound_down", false);
            }
            gone = b != null && !b.enabled;   // explicitly disabled: its sessions are refused, its lock is void
            if (b != null && b.enabled) {
                Connector.Formats bf = env.formats(b);
                if (bf == null || !bf.ok()) {
                    return Pick.fail("bound_down", false);   // its formats cannot be read: unreachable, never move the file
                }
                if (supports(bf, ext, edit)) {   // unknown reachability: try it (a failed launch shows its own error)
                    return Boolean.FALSE.equals(env.up(b)) ? Pick.fail("bound_down", false) : Pick.of(b, false);
                }
                if (supports(bf, ext, false) && locked) {
                    // can only be read there, but someone holds a lock: never edit it on a second server
                    return Pick.fail("bound_down", false);
                }
            }
            drop = true;   // removed or disabled, no longer offers the format, or read-only there and nobody editing
        }
        boolean anyEnabled = false;
        for (Settings.Server s : cfg.servers()) {
            anyEnabled |= s.enabled;
        }
        if (!anyEnabled) {
            return Pick.fail("no_server", drop).clearingLock(drop && gone);
        }
        boolean[] unknown = new boolean[1];
        List<Settings.Server> cand = candidates(cfg, ext, edit, env, unknown);
        if (cand.isEmpty()) {
            // a server that might take it cannot be reached: "try again later", not "this type cannot be opened"
            return Pick.fail(unknown[0] ? "busy" : "format", drop).clearingLock(drop && gone);
        }
        Map<String, Integer> open = null;
        String st = single ? "priority" : cfg.strategy();
        // servers known to be reachable first; servers whose first probe has not answered yet only when none is
        for (Boolean want : new Boolean[] { Boolean.TRUE, null }) {
            if (st.equals("balance")) {
                Settings.Server best = null;
                double bestLoad = 0;
                if (open == null) {
                    open = env.openCounts(cfg);
                }
                for (Settings.Server s : cand) {
                    int n = open.getOrDefault(s.id, 0);
                    if (busy(s, n, single) || !java.util.Objects.equals(env.up(s), want)) {
                        continue;
                    }
                    double load = s.maxDocs > 0 ? (double) n / s.maxDocs : n;
                    if (best == null || load < bestLoad) {
                        best = s;
                        bestLoad = load;
                    }
                }
                if (best != null) {
                    return Pick.of(best, drop).clearingLock(drop && gone);
                }
                continue;
            }
            for (Settings.Server s : cand) {
                if (!single && s.maxDocs > 0) {
                    if (open == null) {
                        open = env.openCounts(cfg);
                    }
                    if (busy(s, open.getOrDefault(s.id, 0), single)) {
                        continue;
                    }
                }
                if (java.util.Objects.equals(env.up(s), want)) {
                    return Pick.of(s, drop).clearingLock(drop && gone);
                }
            }
        }
        return Pick.fail("busy", drop).clearingLock(drop && gone);
    }

    /**
     * May a WOPI request of server s take up the binding of a file that has none: s is one of the servers the
     * current strategy would use for viewing ext (enabled, strategy filter, discovery) and it is not busy.
     */
    static boolean mayAdopt(Settings cfg, String ext, Settings.Server s, Env env) {
        boolean found = false;
        for (Settings.Server c : candidates(cfg, ext, false, env)) {
            found |= c.id.equals(s.id);
        }
        if (!found) {
            return false;
        }
        boolean single = cfg.servers().size() == 1;
        return single || s.maxDocs <= 0 || !busy(s, env.openCounts(cfg).getOrDefault(s.id, 0), single);
    }

    private static boolean busy(Settings.Server s, int open, boolean single) {
        return !single && s.maxDocs > 0 && open >= s.maxDocs;
    }

    /**
     * Formats a user may open (for the zimlets): ext -> {view, edit} over all candidates, without reachability and
     * load (those are checked when a file is opened). viewOnly: edit is false everywhere.
     */
    static Map<String, boolean[]> offered(Settings cfg, Env env) {
        Map<String, boolean[]> out = new TreeMap<>();
        java.util.Set<String> exts = new java.util.TreeSet<>();
        for (Settings.Server s : cfg.servers()) {
            Connector.Formats f = s.enabled ? env.formats(s) : null;
            if (f != null && f.ok()) {
                exts.addAll(f.all());
            }
        }
        for (String ext : exts) {
            if (!cfg.formatAllowed(ext)) {
                continue;
            }
            boolean view = !candidates(cfg, ext, false, env).isEmpty();
            boolean edit = !cfg.viewOnly() && !candidates(cfg, ext, true, env).isEmpty();
            if (view || edit) {
                out.put(ext, new boolean[] { true, edit });
            }
        }
        return out;
    }
}
