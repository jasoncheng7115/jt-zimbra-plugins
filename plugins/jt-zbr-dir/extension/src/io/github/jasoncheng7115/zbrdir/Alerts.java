package io.github.jasoncheng7115.zbrdir;

import java.util.Arrays;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Current alerts for the admin console (SPEC 9.3), derived from the push server's state and the last gateway health.
 * Each alert: {"level": "crit"|"warning", "code", "since"?, "detail"?}. Event-based alerts (unauthorised pushes,
 * credentials used from many places, failure spikes) come from the event log of the last 24 hours.
 */
final class Alerts {

    private Alerts() {
    }

    private static void add(JSONArray a, String level, String code, long since, String detail) throws Exception {
        JSONObject o = new JSONObject().put("level", level).put("code", code);
        if (since > 0) {
            o.put("since", since);
        }
        if (detail != null && !detail.isEmpty()) {
            o.put("detail", Util.logSafe(detail));
        }
        a.put(o);
    }

    static JSONArray current(JSONObject s) throws Exception {
        JSONArray a = new JSONArray();
        long now = System.currentTimeMillis();
        Settings st = Settings.get();
        if (Creds.unreadableSince > 0) {
            add(a, "crit", "creds_unreadable", Creds.unreadableSince, "credentials.json");
        } else if (Sync.ownersBadSince > 0) {
            add(a, "crit", "creds_unreadable", Sync.ownersBadSince, "owners.json");
        }
        if (Creds.resetAt > now - 86_400_000L) {
            add(a, "crit", "creds_reset", Creds.resetAt, null);
        }
        if (Settings.badSince() > 0) {
            add(a, "crit", "settings_unreadable", Settings.badSince(), null);
        }
        if (s.optBoolean("state_unreadable", false)) {
            add(a, "crit", "state_unreadable", 0, null);
        }
        if (s.optLong("state_reset_at", 0) > now - 86_400_000L) {
            add(a, "crit", "state_reset", s.optLong("state_reset_at"), null);
        }
        if (st.gatewayUrl().isEmpty() || st.gatewayPin().isEmpty()) {
            add(a, "warning", "not_configured", 0, null);
            return a;
        }
        long pushFail = s.optLong("push_fail_since", 0);
        long pullFail = s.optLong("pull_fail_since", 0);
        if (pullFail > 0 && now - pullFail > 30 * 60_000L || pushFail > 0 && now - pushFail > 30 * 60_000L) {
            add(a, "crit", "gateway_unreachable", Math.max(pushFail, pullFail), s.optString("pull_error", s.optString("push_error")));
        }
        if (st.allowDownload() && s.optLong("dl_unsupported", 0) == 1) {
            // the gateway is older than 0.8.0 (no download_policy): mail programs cannot download the address book until it is upgraded
            add(a, "warning", "download_unsupported", 0, s.optString("dl_unsupported_ver", ""));
        }
        long pushOk = s.optLong("push_ok_at", 0);
        if (pushOk > 0 && now - pushOk > 6 * 3_600_000L) {
            add(a, "warning", "push_stale", pushOk, null);
        }
        JSONObject hold = s.optJSONObject("hold");
        if (hold != null) {
            add(a, "crit", "safety_valve", hold.optLong("at"), hold.optString("reason") + " " + hold.optLong("from") + " -> "
                + hold.optLong("to"));
        }
        if (Math.abs(s.optLong("skew_sec", 0)) > 120) {
            add(a, "warning", "clock_skew", 0, s.optLong("skew_sec") + " s");
        }
        if (s.optLong("pull_lag_ms", 0) > 15 * 60_000L) {
            add(a, "warning", "pull_lag", 0, s.optLong("pull_lag_ms") / 60000 + " min");
        }
        JSONObject h = s.optJSONObject("health");
        if (h != null) {
            long sec = now / 1000;
            for (String k : Arrays.asList("ldaps_not_after", "push_not_after")) {
                long na = h.optLong(k, 0);
                if (na > 0 && na < sec) {
                    add(a, "crit", "cert_expired", 0, k);
                } else if (na > 0 && na - sec < 21 * 86400) {
                    add(a, "warning", "cert_expiring", 0, k + " " + (na - sec) / 86400 + " d");
                }
            }
            if (h.optInt("proto", Gateway.PROTO) != Gateway.PROTO) {
                add(a, "warning", "version_mismatch", 0, "gateway protocol " + h.optInt("proto"));
            }
            if (h.optDouble("disk_free_pct", 100) < 10) {
                add(a, "warning", "gateway_disk", 0, String.format("%.1f%%", h.optDouble("disk_free_pct")));
            }
            if (h.optBoolean("emergency", false)) {
                add(a, "warning", "emergency_mode", 0, null);
            }
            JSONArray blocks = h.optJSONArray("blocks");
            if (blocks != null && blocks.length() >= 20) {
                add(a, "warning", "many_blocks", 0, String.valueOf(blocks.length()));
            }
            if (h.optString("csr", "").length() > 0 && !"zimbra".equals(h.optString("ldaps_source"))) {
                add(a, "warning", "cert_pending", 0, null); // (not while Zimbra's certificate is in use)
            }
        }
        certAlerts(a, st, s);
        if (Audit.storePaused()) {
            add(a, "warning", "event_store_paused", 0, null);
        }
        long snapAt = s.optLong("snap_at", 0);
        if (snapAt > 0 && now - snapAt > Math.max(3L * st.pushIntervalMin() * 60_000L, 3_600_000L)) {
            add(a, "warning", "directory_build_stale", snapAt, null);
        }
        // Each part on its own: one unreadable file never hides the other alerts (or answers 500).
        try {
            adAlerts(a, st, now);
        } catch (RuntimeException e) {
            add(a, "crit", "alert_data_unreadable", 0, "ad");
        }
        try {
            eventAlerts(a, now);
        } catch (RuntimeException e) {
            add(a, "crit", "alert_data_unreadable", 0, "events");
        }
        return a;
    }

    /** LDAPS certificate (0.1.2): Zimbra's certificate chosen but not usable, a refused push, an older gateway. */
    private static void certAlerts(JSONArray a, Settings st, JSONObject s) throws Exception {
        JSONObject tried = s.optJSONObject("zcert_try");
        if (tried != null && tried.optBoolean("local")) {
            // a check that needs the key failed on the Zimbra side (nothing was sent)
            add(a, "warning", "zimbra_cert_unusable", tried.optLong("at"), tried.optString("error"));
        } else if (tried != null) {
            JSONObject h = s.optJSONObject("health");
            String why = h == null ? "" : h.optString("ldaps_zimbra_error", "");
            add(a, "crit", "cert_push_failed", tried.optLong("at"), tried.optString("error") + (why.isEmpty() ? "" : " (" + why + ")"));
        }
        JSONObject rep = s.optJSONObject("zcert_repeat");
        if (rep != null && rep.optInt("n") > Sync.CERT_REPEAT_ALERT && rep.optLong("day") == System.currentTimeMillis() / 86_400_000L) {
            add(a, "warning", "cert_push_repeated", 0, String.valueOf(rep.optInt("n")));
        }
        if (!"zimbra".equals(st.ldapsCert())) {
            return;
        }
        String p = s.optString("zcert_push", "");
        JSONObject z = s.optJSONObject("zcert");
        if ("zimbra_unusable".equals(p) && z != null && tried == null) {
            add(a, "warning", "zimbra_cert_unusable", 0, z.optString("error"));
        } else if ("name_mismatch".equals(p)) {
            add(a, "warning", "zimbra_cert_name", 0, st.ldapsHost());
        } else if ("gateway_too_old".equals(p)) {
            add(a, "warning", "cert_unsupported", 0, Sync.gatewayVersion());
        }
    }

    private static void adAlerts(JSONArray a, Settings st, long now) throws Exception {
        if (st.useAd()) {
            JSONObject ex = ImportHandler.exporters().optJSONObject("exporters");
            long lastImport = 0;
            int active = 0;
            for (java.util.Iterator<?> it = ex.keys(); it.hasNext();) {
                JSONObject e = ex.optJSONObject(String.valueOf(it.next()));
                if (e != null && !e.optBoolean("revoked")) {
                    active++;
                    lastImport = Math.max(lastImport, e.optLong("last_import"));
                }
            }
            if (active == 0) {
                add(a, "warning", "ad_no_exporter", 0, null);
            } else if (now - lastImport > 2 * 3_600_000L) {
                add(a, "warning", "ad_import_stale", lastImport, null);
            }
            JSONObject adHold = State.getObject("ad_hold");
            if (adHold != null) {
                add(a, "crit", "ad_safety_valve", adHold.optLong("at"), adHold.optLong("from") + " -> " + adHold.optLong("to"));
            }
        }
    }

    private static void eventAlerts(JSONArray a, long now) throws Exception {
        // Event-based alerts of the last 24 hours, from the last-seen table kept when events are stored (no file scan).
        // Our own events count only from us: a gateway cannot raise them by sending the same name.
        long day = now - 86_400_000L;
        for (String n : Audit.ALERT_GATEWAY) {
            long ts = Audit.lastSeen(n, "gateway", !"quota_reached".equals(n) && !"download_limit_reached".equals(n));
            if (ts > day) {
                add(a, "quota_reached".equals(n) || "download_limit_reached".equals(n) ? "warning" : "crit", n, ts, null);
            }
        }
        for (String n : Audit.ALERT_LOCAL) {
            long ts = Audit.lastSeen(n, "zimbra", "import_refused".equals(n) || "gateway_event_cap".equals(n));
            if (ts > day && !("settings_unreadable".equals(n) && Settings.badSince() > 0)) { // (shown above while it lasts)
                add(a, Arrays.asList("data_rejected", "gateway_out_of_sync", "cred_skipped", "mail_dropped", "notify_many_targets",
                    "smtp_tls_name").contains(n)
                    ? "warning" : "crit", n, ts, null);
            }
        }
    }
}
