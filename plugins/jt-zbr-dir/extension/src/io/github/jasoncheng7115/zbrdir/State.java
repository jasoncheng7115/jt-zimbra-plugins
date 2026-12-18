package io.github.jasoncheng7115.zbrdir;

import java.nio.file.Path;

import org.json.JSONObject;

/**
 * Runtime state of the push server, /opt/zimbra/conf/jt-zbr-dir/state.json: sequence number, what was last pushed,
 * a safety-valve hold, the event cursor and the last gateway health. Access is synchronised on the class.
 */
final class State {

    static final Path PATH = Util.DIR.resolve("state.json");

    private static JSONObject s;

    private State() {
    }

    private static synchronized JSONObject load() { // callers hold the lock already
        if (s == null) {
            // Empty only when there is no file: a read failure throws (retried later) instead of starting empty and
            // then writing that over the real state (snapshot count, event cursor, holds).
            JSONObject j;
            try {
                j = Util.readJsonStrict(PATH);
            } catch (Util.CorruptJson e) {
                // Damaged (it never gets better): a copy is kept as state.json.bad, and a fresh state that still has
                // the safety valve (the last pushed count from ids.json), shows a critical alert for a day and takes
                // the gateway's current event position instead of replaying its whole event history. A copy of the
                // damaged file is made first, then the fresh state is written at once, so a restart finds it.
                try {
                    java.nio.file.Files.copy(PATH, PATH.resolveSibling("state.json.bad"),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } catch (java.io.IOException ce) {
                    // the reset goes on: a damaged file has nothing to lose
                }
                com.zimbra.common.util.ZimbraLog.extensions.error("%s: state.json was damaged and has been started again "
                    + "(the damaged file is kept as state.json.bad)", JtZbrDirExtension.NAME);
                j = new JSONObject();
                try {
                    j.put("state_reset_at", System.currentTimeMillis());
                    j.put("event_adopt", true);
                    JSONObject ids = Util.readJsonStrict(Util.DIR.resolve("ids.json"));
                    if (ids != null && ids.optJSONArray("ids") != null && ids.optJSONArray("ids").length() > 0) {
                        j.put("snap_count", ids.optJSONArray("ids").length());
                    }
                } catch (java.io.IOException | org.json.JSONException x) {
                    // without ids.json the next snapshot counts as the first (as on a new install)
                }
                try {
                    Util.writeJson(PATH, j);
                } catch (Exception we) {
                    // still damaged on disk: a restart resets again (same result), the next put writes it
                }
            } catch (java.io.IOException e) {
                throw new IllegalStateException("state.json cannot be read now", e); // temporary: tried again later
            }
            s = j == null ? new JSONObject() : j;
        }
        return s;
    }

    /** A copy of the state; when it cannot be read now, {"state_unreadable": true} (an alert, never "all well"). */
    static synchronized JSONObject copy() {
        try {
            return new JSONObject(load().toString());
        } catch (Exception e) {
            return new JSONObject(java.util.Collections.singletonMap("state_unreadable", true));
        }
    }

    static synchronized void put(String k, Object v) {
        try {
            load().put(k, v);
            Util.writeJson(PATH, s);
        } catch (Exception e) {
            com.zimbra.common.util.ZimbraLog.extensions.warn("%s: cannot write state: %s", JtZbrDirExtension.NAME, e.toString());
        }
    }

    static synchronized void remove(String k) {
        try {
            load().remove(k);
            Util.writeJson(PATH, s);
        } catch (Exception e) {
            com.zimbra.common.util.ZimbraLog.extensions.warn("%s: cannot write state: %s", JtZbrDirExtension.NAME, e.toString());
        }
    }

    static synchronized long getLong(String k, long def) {
        return load().optLong(k, def);
    }

    static synchronized String getString(String k, String def) {
        return load().optString(k, def);
    }

    static synchronized JSONObject getObject(String k) {
        JSONObject o = load().optJSONObject(k);
        try {
            return o == null ? null : new JSONObject(o.toString());
        } catch (Exception e) {
            return null;
        }
    }

    /** Next push sequence number: max(last + 1, now in ms), persisted before it is used (PROTOCOL 2). */
    static synchronized long nextSeq() {
        long now = System.currentTimeMillis();
        long last = load().optLong("seq", 0);
        if (last > now + 3_600_000L) {
            last = now; // the clock was ahead once: start again from now, or every push would be refused for months
        }
        long n = Math.max(last + 1, now);
        put("seq", n);
        return n;
    }
}
