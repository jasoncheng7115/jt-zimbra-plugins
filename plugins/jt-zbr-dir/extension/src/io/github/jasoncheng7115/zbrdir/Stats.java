package io.github.jasoncheng7115.zbrdir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Long-term statistics (SPEC 17.1), /opt/zimbra/conf/jt-zbr-dir/stats.json:
 *   hours: hourly counters from the gateway plus our own (prefix z_), kept 90 days
 *   days:  daily sums, kept 400 days (13 months)
 * Gateway hours are replaced as a whole on every pull (the current hour keeps growing); our own counters are added.
 */
final class Stats {

    static final Path PATH = Util.DIR.resolve("stats.json");
    static final long KEEP_HOURS = 90L * 24;
    static final long KEEP_DAYS = 400;

    private static JSONObject db;

    private Stats() {
    }

    private static synchronized JSONObject load() throws Exception { // callers hold the lock already
        if (db == null) {
            JSONObject j = Util.readJsonHistory(PATH); // an I/O error throws: never an empty table saved over it
            db = j != null ? j : new JSONObject();
            if (db.optJSONObject("hours") == null) {
                db.put("hours", new JSONObject());
            }
        }
        return db;
    }

    /**
     * Merges gateway hours (PROTOCOL 5) and returns the latest hour taken. Only whole hours of the last 14 days (and
     * the current one) are accepted, at most 256 counters each, never our own z_ counters.
     */
    static synchronized long mergeGateway(JSONArray hours) {
        long max = 0;
        try {
            JSONObject h = load().getJSONObject("hours");
            long nowS = System.currentTimeMillis() / 1000;
            java.util.Set<String> names = new java.util.HashSet<>();
            for (Iterator<?> it = h.keys(); it.hasNext();) {
                JSONObject x = h.optJSONObject(String.valueOf(it.next()));
                for (Iterator<?> it2 = x == null ? java.util.Collections.emptyIterator() : x.keys(); it2.hasNext();) {
                    names.add(String.valueOf(it2.next()));
                }
            }
            for (int i = 0; i < hours.length() && i < 400; i++) {
                JSONObject g = hours.optJSONObject(i);
                long hour = g == null ? -1 : g.optLong("hour", -1);
                if (hour % 3600 != 0 || hour < nowS - 14 * 86400 || hour > nowS + 3600) {
                    continue;
                }
                max = Math.max(max, hour);
                String key = String.valueOf(hour);
                JSONObject cur = h.optJSONObject(key);
                JSONObject n = new JSONObject();
                JSONObject c = g.optJSONObject("counters");
                if (c != null) {
                    for (Iterator<?> it = c.keys(); it.hasNext();) {
                        String k = String.valueOf(it.next());
                        if (n.length() < 64 && k.length() <= 40 && GW_COUNTER.matcher(k).matches()
                            && (names.contains(k) || names.size() < 120)) { // a small, known set of counter names
                            names.add(k);
                            n.put(k, Math.max(0, c.optLong(k)));
                        }
                    }
                }
                if (cur != null) { // keep our own counters
                    for (Iterator<?> it = cur.keys(); it.hasNext();) {
                        String k = String.valueOf(it.next());
                        if (k.startsWith("z_")) {
                            n.put(k, cur.get(k));
                        }
                    }
                }
                JSONArray lat = g.optJSONArray("latency");
                if (lat != null && lat.length() <= 32) {
                    JSONArray l = new JSONArray();
                    for (int j = 0; j < lat.length(); j++) {
                        l.put(Math.max(0, lat.optLong(j)));
                    }
                    n.put("_latency", l);
                }
                n.put("_peak_conns", Math.max(0, g.optLong("peak_conns")));
                h.put(key, n);
            }
            save();
        } catch (Exception e) {
            com.zimbra.common.util.ZimbraLog.extensions.warn("%s: stats merge failed: %s", JtZbrDirExtension.NAME, e.toString());
        }
        return max;
    }

    /** Adds to one of our own counters in the current hour. */
    static synchronized void inc(String name, long n) {
        try {
            long hour = System.currentTimeMillis() / 3_600_000L * 3600L;
            JSONObject h = load().getJSONObject("hours");
            JSONObject cur = h.optJSONObject(String.valueOf(hour));
            if (cur == null) {
                cur = new JSONObject();
                h.put(String.valueOf(hour), cur);
            }
            cur.put("z_" + name, cur.optLong("z_" + name) + n);
            dirty = true; // written by flush() once per sync cycle, not per event
        } catch (Exception e) {
            // best effort: a counter is never worth failing the request that counts it
            com.zimbra.common.util.ZimbraLog.extensions.debug("%s: stats counter not updated: %s", JtZbrDirExtension.NAME, e.toString());
        }
    }

    private static boolean dirty;

    /** Writes stats.json when something changed (called once per sync cycle). */
    static synchronized void flush() {
        if (!dirty || db == null) {
            return;
        }
        try {
            save();
            dirty = false;
        } catch (Exception e) {
            com.zimbra.common.util.ZimbraLog.extensions.warn("%s: stats save failed: %s", JtZbrDirExtension.NAME, e.toString());
        }
    }

    /** Gateway counter names that are kept (PROTOCOL 6); anything else from the gateway is dropped. */
    static final java.util.regex.Pattern GW_COUNTER = java.util.regex.Pattern.compile(
        "^(auth_ok|auth_fail|auth_fail_[a-z_]{1,24}|auth_busy|auth_rate|auth_cred_rate|search|search_entries|search_busy|search_unauth|"
        + "search_rejected|search_rejected_[a-z_]{1,24}|ip_blocked|quota_80|quota_reached|quota_exceeded|conn_blocked|conn_limit|"
        + "conn_emergency_refused|conn_revoked|tls_fail|proto_error|push_ok|push_rejected|push_unauthorized|cred_multi_location|"
        + "net_wide_alert|op_refused|download|download_entries|download_busy|download_refused|download_refused_[a-z_]{1,24}|"
        + "download_limit_reached)$");

    private static void save() throws Exception {
        JSONObject h = db.getJSONObject("hours");
        long cut = System.currentTimeMillis() / 1000 - KEEP_HOURS * 3600;
        List<String> old = new ArrayList<>();
        for (Iterator<?> it = h.keys(); it.hasNext();) {
            String k = String.valueOf(it.next());
            if (Long.parseLong(k) < cut) {
                old.add(k);
            }
        }
        if (!old.isEmpty()) {
            JSONObject d = db.optJSONObject("days");
            if (d == null) {
                d = new JSONObject();
                db.put("days", d);
            }
            for (String k : old) {
                JSONObject src = h.getJSONObject(k);
                String day = String.valueOf(Long.parseLong(k) / 86400 * 86400);
                JSONObject dst = d.optJSONObject(day);
                if (dst == null) {
                    dst = new JSONObject();
                    d.put(day, dst);
                }
                for (Iterator<?> it = src.keys(); it.hasNext();) {
                    String c = String.valueOf(it.next());
                    if ("_latency".equals(c)) { // histograms add up per bucket
                        JSONArray a = src.getJSONArray(c);
                        JSONArray acc = dst.optJSONArray(c);
                        if (acc == null) {
                            acc = new JSONArray();
                            for (int i = 0; i < a.length(); i++) {
                                acc.put(0L);
                            }
                            dst.put(c, acc);
                        }
                        for (int i = 0; i < a.length() && i < acc.length(); i++) {
                            acc.put(i, acc.optLong(i) + a.optLong(i));
                        }
                    } else if ("_peak_conns".equals(c)) {
                        dst.put(c, Math.max(dst.optLong(c), src.optLong(c)));
                    } else if (!c.startsWith("_")) {
                        dst.put(c, dst.optLong(c) + src.optLong(c));
                    }
                }
                h.remove(k);
            }
            long dcut = System.currentTimeMillis() / 1000 - KEEP_DAYS * 86400;
            List<String> oldDays = new ArrayList<>();
            for (Iterator<?> it = d.keys(); it.hasNext();) {
                String k = String.valueOf(it.next());
                if (Long.parseLong(k) < dcut) {
                    oldDays.add(k);
                }
            }
            for (String k : oldDays) {
                d.remove(k);
            }
        }
        Util.writeJson(PATH, db);
    }

    /**
     * A series for the admin console: bucket = "hour" or "day", from = unix seconds. Hours older than 90 days come from
     * the daily table. Returns [{"t": start, "c": {counters}}...] oldest first.
     */
    static synchronized JSONArray series(String bucket, long from) throws Exception {
        load();
        List<Long> keys = new ArrayList<>();
        JSONObject h = db.getJSONObject("hours");
        JSONObject out = new JSONObject();
        for (Iterator<?> it = h.keys(); it.hasNext();) {
            String k = String.valueOf(it.next());
            long t = Long.parseLong(k);
            if (t < from) {
                continue;
            }
            long b = "day".equals(bucket) ? t / 86400 * 86400 : t;
            JSONObject dst = out.optJSONObject(String.valueOf(b));
            if (dst == null) {
                dst = new JSONObject();
                out.put(String.valueOf(b), dst);
                keys.add(b);
            }
            JSONObject src = h.getJSONObject(k);
            for (Iterator<?> it2 = src.keys(); it2.hasNext();) {
                String c = String.valueOf(it2.next());
                if (c.equals("_latency")) {
                    JSONArray a = src.getJSONArray(c);
                    JSONArray acc = dst.optJSONArray(c);
                    if (acc == null) {
                        acc = new JSONArray();
                        for (int i = 0; i < a.length(); i++) {
                            acc.put(0L);
                        }
                        dst.put(c, acc);
                    }
                    for (int i = 0; i < a.length() && i < acc.length(); i++) {
                        acc.put(i, acc.optLong(i) + a.optLong(i));
                    }
                } else if (c.equals("_peak_conns")) {
                    dst.put(c, Math.max(dst.optLong(c), src.optLong(c)));
                } else {
                    dst.put(c, dst.optLong(c) + src.optLong(c));
                }
            }
        }
        JSONObject d = db.optJSONObject("days");
        if ("day".equals(bucket) && d != null) {
            for (Iterator<?> it = d.keys(); it.hasNext();) {
                String k = String.valueOf(it.next());
                long t = Long.parseLong(k);
                if (t < from || out.has(k)) {
                    continue;
                }
                out.put(k, d.getJSONObject(k));
                keys.add(t);
            }
        }
        Collections.sort(keys);
        JSONArray res = new JSONArray();
        for (Long k : keys) {
            res.put(new JSONObject().put("t", k).put("c", out.getJSONObject(String.valueOf(k))));
        }
        return res;
    }

    /** The last hour pulled, so the next pull asks only for what changed. */
    static synchronized long lastGatewayHour() {
        try {
            long max = 0;
            for (Iterator<?> it = load().getJSONObject("hours").keys(); it.hasNext();) {
                max = Math.max(max, Long.parseLong(String.valueOf(it.next())));
            }
            return max;
        } catch (Exception e) {
            return 0;
        }
    }
}
