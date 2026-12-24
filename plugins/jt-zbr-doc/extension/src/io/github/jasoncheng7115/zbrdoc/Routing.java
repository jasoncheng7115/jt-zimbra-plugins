package io.github.jasoncheng7115.zbrdoc;

import java.util.HashMap;
import java.util.Map;

/**
 * Routing of one open on the mailbox server that holds the file owner's mailbox: binding lookup, {@link Router}
 * decision and the new binding under one per-file lock, so two people opening the same file at the same moment
 * cannot end up on two doc servers. Reachability from {@link Health}, formats from the cached discovery, open counts
 * from {@link Bindings}. Everything that may wait on the network (first health probe, a discovery fetch) happens
 * before the lock is taken; inside it only cached answers are used.
 */
final class Routing {

    private Routing() {
    }

    private static Connector.Formats peek(Settings.Server s) {
        Discovery.Info i = Discovery.peek(s);
        return WopiConnector.of(i == null ? Discovery.Info.failed("down") : i);
    }

    /**
     * Formats of a server, fetching discovery when needed (warm-up before the lock, the user zimlet's format list).
     * A server known to be down is not fetched (no 10-second wait on every open): its last discovery, if any. A failed
     * fetch marks the server down until its next health probe.
     */
    static Connector.Formats formats(Settings.Server s) {
        Connector c = Connectors.get(s.type);
        if (c == null) {
            return null;
        }
        if (Boolean.FALSE.equals(Health.known(s)) && "wopi".equals(s.type)) {
            return peek(s);
        }
        Connector.Formats f = c.formats(s);
        if (f == null || !f.ok()) {
            Health.markDown(s);
        }
        return f;
    }

    /** Formats from the cache only (inside the per-file lock); unknown or failed = not readable. */
    static Connector.Formats cachedFormats(Settings.Server s) {
        if (Connectors.get(s.type) == null) {
            return null;
        }
        return "wopi".equals(s.type) ? peek(s) : Connectors.get(s.type).formats(s);
    }

    static Map<String, Integer> maxDocs(Settings cfg) {
        Map<String, Integer> m = new HashMap<>();
        for (Settings.Server s : cfg.servers()) {
            m.put(s.id, s.maxDocs);
        }
        return m;
    }

    /** For decisions inside the lock: cached health and formats only. */
    static final Router.Env LIVE = new Router.Env() {
        @Override
        public Boolean up(Settings.Server s) {
            return Health.upCached(s);
        }

        @Override
        public Connector.Formats formats(Settings.Server s) {
            return cachedFormats(s);
        }

        @Override
        public Map<String, Integer> openCounts(Settings cfg) {
            return Bindings.openCounts(System.currentTimeMillis(), maxDocs(cfg));
        }
    };

    /** For the user zimlet's format list and opens decided without a binding: fetches discovery when needed. */
    static final Router.Env FETCHING = new Router.Env() {
        @Override
        public Boolean up(Settings.Server s) {
            return Health.upCached(s);
        }

        @Override
        public Connector.Formats formats(Settings.Server s) {
            return Routing.formats(s);
        }

        @Override
        public Map<String, Integer> openCounts(Settings cfg) {
            return Bindings.openCounts(System.currentTimeMillis(), maxDocs(cfg));
        }
    };

    /** The rejection a routing error code turns into for the user (zimlet message e_&lt;code&gt;). */
    static Http.Reject reject(String error) {
        switch (error) {
            case "format":
                return new Http.Reject(415, "format");
            case "no_server":
                return new Http.Reject(503, "no_server");
            case "rate":
                return new Http.Reject(429, "rate");
            case "size":
                return new Http.Reject(413, "size");
            case "view_only":
            case "perm":
                return new Http.Reject(403, error);
            default:   // busy, bound_down: "busy or unreachable, try again later"
                return new Http.Reject(503, "busy");
        }
    }

    /**
     * Health probes and discovery of the enabled servers, outside any lock (at most a few seconds, usually cached):
     * servers never checked are probed now (waiting at most ~3.5 s); every other enabled server whose last answer is
     * older than Health.TTL_MS gets a background probe, also one that was found down (when a probe finds a down
     * server up again, its discovery is fetched again: {@link Health}).
     */
    static void warm(Settings cfg) {
        reportCapEvents();
        for (Settings.Server s : cfg.servers()) {
            if (s.enabled && Health.known(s) != null) {
                Health.upCached(s);   // starts a background probe when the answer is old
            }
        }
        Health.probeUnknown(cfg.servers());
        for (Settings.Server s : cfg.servers()) {
            if (s.enabled) {
                formats(s);
            }
        }
    }

    /** Accounts that have sat at their counting limit on a server for a while (see Bindings): unusual use entries. */
    static void reportCapEvents() {
        for (String[] e : Bindings.drainCapEvents()) {
            String who = e[0];
            try {
                com.zimbra.cs.account.Account a = com.zimbra.cs.account.Provisioning.getInstance().getAccountById(e[0]);
                if (a != null) {
                    who = a.getName();
                }
            } catch (Throwable t) {
                // keep the id
            }
            Anomalies.record("doc_server_share", Anomalies.WARN, who, "", "at its counting limit on doc server " + e[1]
                + " for more than 10 minutes", 1);
        }
    }

    /**
     * Chooses the doc server for an open of fileId and binds the file to it (here: call only on the owner's mailbox
     * server). Throws the rejection for the user when no server can take it; logs why.
     */
    static Settings.Server route(Settings cfg, String fileId, String ext, boolean edit, String accountId, String user,
        String fileName) throws Http.Reject {
        warm(cfg);
        for (int attempt = 0;; attempt++) {
            synchronized (Bindings.lockFor(fileId)) {
                long now = System.currentTimeMillis();
                String bound = Bindings.bound(fileId, now, cfg.routingKey());
                String h = Locks.editor(fileId, now);   // null also for a lock its server has left
                boolean locked = h != null;
                if (h != null && !h.isEmpty() && !h.equals(bound)) {
                    // locked by a session the file was not bound to (see Bindings.touch): that server is where it is
                    // being edited, so treat it as bound there
                    Bindings.drop(fileId);
                    bound = h;
                }
                Router.Pick p = Router.choose(cfg, ext, edit, bound, locked, LIVE);
                if (p.dropBinding) {
                    Bindings.drop(fileId);
                    if (p.clearLock && Locks.clearIfHeldBy(fileId, bound, now)) {
                        // held by a session of a disabled server (its requests are refused): void
                        Events.log("deny", "reason", "lock_of_disabled_server", "op", "lock_cleared", "user", user, "file", fileName,
                            "server", bound);
                    }
                }
                if (p.server == null) {
                    Events.log("deny", "reason", p.error, "op", edit ? "open_edit" : "open_view", "user", user, "file", fileName,
                        "server", bound == null ? "-" : bound);
                    throw reject(p.error);
                }
                Bindings.Bound b = Bindings.bind(fileId, p.server.id, accountId, now, cfg.routingKey());
                if (b == Bindings.Bound.OK) {
                    if (edit) {
                        Locks.dropLeft(fileId, p.server.id, now);
                    }
                    return p.server;
                }
                if (b == Bindings.Bound.LIMIT) {
                    Events.log("deny", "reason", "bindings_limit", "user", user, "file", fileName);
                    Anomalies.record("rate_limited", Anomalies.WARN, user, "", "documents opened but not loaded", 1);
                    throw new Http.Reject(429, "rate");
                }
                // OTHER_SERVER: a doc server's request bound the file between the lookup and now: decide once more
                if (attempt >= 1) {
                    Events.log("deny", "reason", "binding_race", "user", user, "file", fileName);
                    throw reject("busy");
                }
            }
        }
    }
}
