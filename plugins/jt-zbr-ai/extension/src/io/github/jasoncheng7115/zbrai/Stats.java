package io.github.jasoncheng7115.zbrai;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;

import com.zimbra.common.util.ZimbraLog;

/**
 * Usage statistics of this mailbox server, per day and feature: requests, outcome, verdicts, time, tokens,
 * errors, models and per-user counts. Counts only: never the mail, the prompt or the answer.
 * Kept in memory and written to /opt/zimbra/conf/jt-zbr-ai/stats.json (0600, at most every 30 s and when
 * the extension stops); 120 days are kept.
 *
 * File: {"days": {"2026-12-05": {"f": {"verdict": {...counters}}, "u": {"user@x": n}}}}
 */
final class Stats {

    static final Path FILE = Settings.BACKUP_DIR.resolve("stats.json");
    private static final int KEEP_DAYS = 120;
    private static final long WRITE_MS = 30_000;
    private static final int MAX_USERS_PER_DAY = 5000;

    private static JSONObject days;      // date → day
    private static boolean dirty;
    private static long lastWrite;

    private Stats() {
    }

    private static JSONObject days() {
        if (days == null) {
            days = new JSONObject();
            try {
                if (Files.isRegularFile(FILE) && Files.size(FILE) < 20_000_000) {
                    JSONObject j = new JSONObject(new String(Files.readAllBytes(FILE), StandardCharsets.UTF_8));
                    JSONObject d = j.optJSONObject("days");
                    if (d != null) {
                        days = d;
                    }
                }
            } catch (Exception e) {
                ZimbraLog.extensions.warn("%s: stats file unreadable, starting empty: %s", JtZbrAiExtension.NAME, e.toString());
            }
        }
        return days;
    }

    static synchronized void record(Jobs.Job j) {
        try {
            String date = Instant.ofEpochMilli(j.created).atZone(ZoneId.systemDefault()).toLocalDate().toString();
            JSONObject day = days().optJSONObject(date);
            if (day == null) {
                day = new JSONObject().put("f", new JSONObject()).put("u", new JSONObject());
                days.put(date, day);
            }
            JSONObject f = day.getJSONObject("f").optJSONObject(j.feature);
            if (f == null) {
                f = new JSONObject();
                day.getJSONObject("f").put(j.feature, f);
            }
            inc(f, "n", 1);
            inc(f, j.state.name(), 1);   // done, error, cancelled
            double secs = (j.finished - j.created) / 1000.0;
            if (j.state == Jobs.State.done) {
                f.put("secs", f.optDouble("secs", 0) + secs);
                f.put("secsMax", Math.max(f.optDouble("secsMax", 0), secs));
                JSONObject r = j.result;
                if (r != null && r.has("verdict")) {
                    inc(f, "v_" + r.optString("verdict", "?"), 1);
                    if (r.optBoolean("raisedByRules", false)) {
                        inc(f, "raised", 1);
                    }
                }
            }
            if (j.state == Jobs.State.error && j.error != null) {
                inc(sub(f, "errors"), j.error, 1);
            }
            if (j.killedBy != null) {
                inc(f, "killed", 1);
            }
            inc(f, "in", j.inTokens);
            inc(f, "out", j.outTokens);
            if (!j.model.isEmpty()) {
                inc(sub(f, "models"), j.model, 1);
            }
            JSONObject u = day.getJSONObject("u");
            if (u.has(j.user) || u.length() < MAX_USERS_PER_DAY) {
                inc(u, j.user, 1);
            }
            prune();
            dirty = true;
            if (System.currentTimeMillis() - lastWrite > WRITE_MS) {
                write();
            }
        } catch (Exception e) {
            ZimbraLog.extensions.warn("%s: stats not recorded: %s", JtZbrAiExtension.NAME, e.toString());
        }
    }

    /** 1.1.2: a search that found nothing and was answered after relaxation: counted per step that found the mails
     *  (feature "search", key relaxed_<step>); no user, no criteria */
    static synchronized void relaxed(String step) {
        try {
            String date = java.time.LocalDate.now(ZoneId.systemDefault()).toString();
            JSONObject day = days().optJSONObject(date);
            if (day == null) {
                day = new JSONObject().put("f", new JSONObject()).put("u", new JSONObject());
                days.put(date, day);
            }
            JSONObject f = day.getJSONObject("f").optJSONObject("search");
            if (f == null) {
                f = new JSONObject();
                day.getJSONObject("f").put("search", f);
            }
            inc(f, "relaxed_" + step, 1);
            prune();
            dirty = true;
        } catch (Exception e) {
            ZimbraLog.extensions.warn("%s: stats not recorded: %s", JtZbrAiExtension.NAME, e.toString());
        }
    }

    /** The last n days (oldest first, empty days included) and the top users of that range. */
    static synchronized JSONObject range(int n) throws org.json.JSONException {
        n = Math.max(1, Math.min(n, KEEP_DAYS));
        JSONArray out = new JSONArray();
        JSONObject users = new JSONObject();
        LocalDate today = LocalDate.now();
        for (int i = n - 1; i >= 0; i--) {
            String date = today.minusDays(i).toString();
            JSONObject day = days().optJSONObject(date);
            out.put(new JSONObject().put("date", date).put("f", day == null ? new JSONObject() : day.getJSONObject("f"))
                .put("users", day == null ? 0 : day.getJSONObject("u").length()));
            if (day != null) {
                JSONObject u = day.getJSONObject("u");
                for (Iterator<?> it = u.keys(); it.hasNext();) {
                    String k = (String) it.next();
                    inc(users, k, u.getInt(k));
                }
            }
        }
        List<String> names = new ArrayList<>();
        for (Iterator<?> it = users.keys(); it.hasNext();) {
            names.add((String) it.next());
        }
        final JSONObject us = users;
        names.sort((a, b) -> Integer.compare(us.optInt(b), us.optInt(a)));
        JSONArray top = new JSONArray();
        for (int i = 0; i < names.size() && i < 20; i++) {
            top.put(new JSONObject().put("user", names.get(i)).put("n", users.getInt(names.get(i))));
        }
        return new JSONObject().put("days", out).put("topUsers", top).put("distinctUsers", names.size());
    }

    static synchronized void flush() {
        if (dirty) {
            write();
        }
    }

    private static void prune() {
        String oldest = LocalDate.now().minusDays(KEEP_DAYS).toString();
        List<String> old = new ArrayList<>();
        for (Iterator<?> it = days.keys(); it.hasNext();) {
            String k = (String) it.next();
            if (k.compareTo(oldest) < 0) {
                old.add(k);
            }
        }
        for (String k : old) {
            days.remove(k);
        }
    }

    private static void write() {
        try {
            if (!Files.isDirectory(Settings.BACKUP_DIR)) {
                Files.createDirectories(Settings.BACKUP_DIR,
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            }
            Path tmp = Files.createTempFile(Settings.BACKUP_DIR, ".stats", ".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            Files.write(tmp, new JSONObject().put("days", days).toString().getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, FILE, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            dirty = false;
            lastWrite = System.currentTimeMillis();
        } catch (Exception e) {
            ZimbraLog.extensions.warn("%s: stats not written: %s", JtZbrAiExtension.NAME, e.toString());
        }
    }

    private static JSONObject sub(JSONObject o, String key) throws org.json.JSONException {
        JSONObject s = o.optJSONObject(key);
        if (s == null) {
            s = new JSONObject();
            o.put(key, s);
        }
        return s;
    }

    private static void inc(JSONObject o, String key, int by) throws org.json.JSONException {
        o.put(key, o.optInt(key, 0) + by);
    }
}
