package io.github.jasoncheng7115.zbrpmg;

import java.net.URL;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

import org.json.JSONArray;
import org.json.JSONObject;

import com.zimbra.cs.account.Cos;
import com.zimbra.cs.account.Domain;
import com.zimbra.cs.account.Provisioning;

/**
 * The Administration Console's status overview: a checklist of what this mailbox server sees (connection to PMG,
 * client key, domains, PMG's header rule, ...). Each item: {"id", "level": ok|warn|fail|info, "args": [...]}; the page
 * turns id + level into a sentence and, for warn / fail, the fix. Only read-only calls: PMG's /api/v1/status (mutual
 * TLS, this server's own data), GET of PMG's REST API and SSO port without credentials, the local key store and LDAP.
 */
final class Status {

    private Status() {
    }

    /**
     * Connection test with the given settings: the API (mutual TLS, /status, or /spamlevels on an older PMG side),
     * the REST API (GET /version: 200 or 401 means reachable and trusted) and the SSO port (GET /healthz).
     * {"api": {"ok", "code"?}, "rest": {...}, "sso": {...}, "pmg": status of PMG or absent}
     */
    static JSONObject test(Config cfg) throws Exception {
        JSONObject out = new JSONObject();
        JSONObject api = new JSONObject();
        try {
            JSONObject st = PmgClient.status(cfg);
            api.put("ok", true);
            out.put("pmg", st);
        } catch (Exception e) {
            String code = PmgClient.errorCode(e);
            if ("http_404".equals(code)) {   // PMG side before 1.1.0: no status, but is the API usable?
                try {
                    PmgClient.spamLevelsRaw(cfg);
                    api.put("ok", true).put("code", "old_pmg");
                } catch (Exception e2) {
                    api.put("ok", false).put("code", PmgClient.errorCode(e2));
                }
            } else {
                api.put("ok", false).put("code", code);
            }
        }
        out.put("api", api);
        out.put("rest", probe(cfg, cfg.restUrl + "/version", true));
        String sso = cfg.ssoBaseUrl;
        out.put("sso", probe(cfg, sso.endsWith("/sso") ? sso.substring(0, sso.length() - 4) + "/healthz" : sso, false));
        return out;
    }

    private static JSONObject probe(Config cfg, String url, boolean rest) throws org.json.JSONException {
        JSONObject r = new JSONObject();
        try {
            int st = PmgClient.probe(cfg, url);
            boolean ok = rest ? (st == 200 || st == 401) : st == 200;
            r.put("ok", ok);
            if (!ok) {
                r.put("code", "http_" + st);
            }
        } catch (Exception e) {
            r.put("ok", false).put("code", PmgClient.errorCode(e));
        }
        return r;
    }

    /** The full overview for this mailbox server. */
    static JSONObject overview() throws Exception {
        JSONArray items = new JSONArray();
        Config cfg;
        try {
            cfg = Config.get();
            items.put(item("config", "ok"));
        } catch (Exception e) {
            items.put(item("config", "fail", Config.PATH));
            return new JSONObject().put("items", items);
        }
        JSONObject t = test(cfg);
        JSONObject api = t.getJSONObject("api"), rest = t.getJSONObject("rest"), sso = t.getJSONObject("sso");
        String host = hostOf(cfg.apiUrl);
        items.put(api.getBoolean("ok") ? item("api", "ok", cfg.apiUrl)
            : item("api", "fail", cfg.apiUrl, api.optString("code"), host, localName()));
        items.put(rest.getBoolean("ok") ? item("rest", "ok", cfg.restUrl) : item("rest", "fail", cfg.restUrl, rest.optString("code"), host));
        items.put(sso.getBoolean("ok") ? item("sso", "ok", cfg.ssoBaseUrl) : item("sso", "warn", cfg.ssoBaseUrl, sso.optString("code"), host));

        JSONObject pmg = t.optJSONObject("pmg");
        String mine = JtZbrPmgExtension.version();
        if (pmg != null) {
            String pv = pmg.optString("version", "");
            items.put(pv.equals(mine) ? item("pmg_version", "ok", pv) : item("pmg_version", "warn", pv, mine));
        } else if ("old_pmg".equals(api.optString("code"))) {
            items.put(item("pmg_version", "warn", "< 1.1.0", mine));
        }

        // client key: days left and the next automatic rotation
        try {
            X509Certificate c = PmgClient.clientCert(cfg);
            long now = System.currentTimeMillis(), na = c.getNotAfter().getTime();
            long days = (na - now) / 86_400_000L;
            long rotateAt = na - cfg.rotateDaysBefore * 86_400_000L;
            if (na <= now) {
                items.put(item("cert", "fail", na, rotateAt, days));
            } else if (rotateAt <= now) {
                items.put(item("cert", "warn", na, rotateAt, days, PmgClient.lastRotateAttempt()));
            } else {
                items.put(item("cert", "ok", na, rotateAt, days));
            }
            if (pmg != null) {
                int max = parseInt(pmg.optJSONObject("conf") == null ? "" : pmg.getJSONObject("conf").optString("max_cert_days"), 400);
                if (cfg.clientValidityDays > max) {
                    items.put(item("validity", "fail", cfg.clientValidityDays, max));
                }
                JSONArray keys = pmg.optJSONArray("keys");
                for (int i = 0; keys != null && i < keys.length(); i++) {
                    JSONObject k = keys.optJSONObject(i);
                    if (k != null && k.optLong("retire", 0) > 0) {
                        items.put(item("prev_key", "info", k.optLong("retire") * 1000L));
                    }
                }
            }
        } catch (Exception e) {
            items.put(item("cert", "fail", 0, 0, 0, 0, cfg.clientKeystore));
        }

        if (pmg != null) {
            // domains: Zimbra's domains that PMG does not sign in for this server
            Set<String> zd = zimbraDomains();
            Object dl = pmg.opt("domains");
            if (noList(pmg)) {
                items.put(item("domains", "fail", "nolist"));
            } else if (!(dl instanceof JSONArray)) {
                items.put(item("domains", "warn", "legacy"));
            } else {
                Set<String> bound = new TreeSet<>();
                JSONArray a = (JSONArray) dl;
                for (int i = 0; i < a.length(); i++) {
                    bound.add(a.optString(i, "").toLowerCase(Locale.ROOT));
                }
                List<String> missing = new ArrayList<>();
                for (String d : zd) {
                    if (!bound.contains(d)) {
                        missing.add(d);
                    }
                }
                items.put(missing.isEmpty() ? item("domains", "ok", bound.size(), join(bound, 12))
                    : item("domains", "warn", bound.size(), join(bound, 12), join(missing, 12)));
                JSONArray nr = pmg.optJSONArray("not_relay");
                if (nr != null && nr.length() > 0) {
                    List<String> l = new ArrayList<>();
                    for (int i = 0; i < nr.length(); i++) {
                        l.add(nr.optString(i));
                    }
                    items.put(item("not_relay", "warn", join(l, 12)));
                }
            }
            JSONObject h = pmg.optJSONObject("header");
            if (h == null) {
                items.put(item("header", "info"));
            } else if (h.optBoolean("spam_info")) {
                items.put(item("header", "ok"));
            } else if (h.optBoolean("spam_level")) {
                items.put(item("header", "warn", "level"));
            } else {
                items.put(item("header", "warn", "none"));
            }
            Object spf = pmg.opt("spf");
            if (Boolean.FALSE.equals(spf)) {
                items.put(item("spf", "warn"));
            } else if (Boolean.TRUE.equals(spf)) {
                items.put(item("spf", "ok"));
            }
            JSONObject tls = pmg.optJSONObject("tls");
            if (tls != null) {
                int d = tls.optInt("days", 0);
                if (tls.optBoolean("self_signed")) {
                    items.put(item("tls", "warn", "self", d));
                } else if (!tls.optBoolean("covers")) {
                    items.put(item("tls", "warn", "name", d, hostOf(pmg.optJSONObject("conf") == null ? ""
                        : pmg.getJSONObject("conf").optString("redirect_url"))));
                } else if (d <= 14) {
                    items.put(item("tls", "warn", "days", d));
                } else {
                    items.put(item("tls", "ok", "", d));
                }
            }
            if (pmg.optBoolean("lxc")) {
                JSONObject conf = pmg.optJSONObject("conf");
                items.put(item("lxc", "info", conf == null ? "8007" : conf.optString("sso_port"), conf == null ? "8008" : conf.optString("api_port")));
            }
        }

        // users: COS with the zimlet
        int cosOn = 0, cosAll = 0;
        try {
            for (Cos c : Provisioning.getInstance().getAllCos()) {
                cosAll++;
                for (String v : c.getMultiAttr(Provisioning.A_zimbraZimletAvailableZimlets)) {
                    if (v.equals(cfg.zimletName) || v.equals("+" + cfg.zimletName) || v.equals("!" + cfg.zimletName)) {
                        cosOn++;
                        break;
                    }
                }
            }
            items.put(item("cos", cosOn > 0 ? "ok" : "warn", cosOn, cosAll));
        } catch (Exception e) {
            // not essential
        }

        // the Modern web client's Content Security Policy
        try {
            JSONObject conf = pmg == null ? null : pmg.optJSONObject("conf");
            JSONObject it = ModernCsp.check(cfg, conf == null ? "" : conf.optString("redirect_url", ""));
            if (it != null) {
                items.put(it);
            }
        } catch (Exception e) {
            // not essential
        }

        // console settings: applied on this server?
        try {
            JSONObject st;
            try {
                st = Console.stored();
            } catch (Console.Malformed e) {
                st = null;
                items.put(item("sync", "fail", "-", "malformed"));
            }
            if (st != null) {
                String why = Console.rejection(st);
                if (why != null) {
                    items.put(item("sync", "fail", Console.rev(st), Console.rejectedCode(why)));   // signed by nobody: no "by", no time
                } else if (Console.rev(st) > 0) {
                    boolean same = Console.marker(st).equals(Console.appliedMarker());
                    items.put(item("sync", same ? "ok" : "warn", Console.rev(st), st.optString("by", ""), st.optLong("at", 0)));
                }
            }
        } catch (Exception e) {
            items.put(item("sync", "warn", 0, "", 0));
        }

        JSONObject out = new JSONObject().put("items", items).put("server", localName()).put("version", mine);
        if (pmg != null) {
            out.put("pmg", readOnly(pmg));
        }
        return out;
    }

    /** No domain list and not marked "legacy" on PMG: no domain at all (a PMG side that does not say is an older one). */
    static boolean noList(JSONObject pmg) {
        return !(pmg.opt("domains") instanceof JSONArray) && Boolean.FALSE.equals(pmg.opt("legacy"));
    }

    /** What the page shows of PMG's own settings: read only, change on PMG with the jt-zbr-pmg command. */
    private static JSONObject readOnly(JSONObject pmg) throws Exception {
        JSONObject o = new JSONObject();
        JSONObject conf = pmg.optJSONObject("conf");
        o.put("conf", conf == null ? new JSONObject() : conf);
        o.put("name", pmg.optString("name", ""));
        o.put("domains", pmg.opt("domains") instanceof JSONArray ? pmg.get("domains") : JSONObject.NULL);
        o.put("noList", noList(pmg));
        o.put("relayCount", pmg.optInt("relay_count", 0));
        o.put("ldapProfiles", pmg.optJSONArray("ldap_profiles") == null ? new JSONArray() : pmg.getJSONArray("ldap_profiles"));
        JSONArray keys = pmg.optJSONArray("keys");
        JSONArray k2 = new JSONArray();
        for (int i = 0; keys != null && i < keys.length(); i++) {
            JSONObject k = keys.optJSONObject(i);
            if (k != null) {
                k2.put(new JSONObject().put("fp", k.optString("fp", "")).put("notAfter", k.optLong("not_after", 0) * 1000L)
                    .put("retire", k.optLong("retire", 0) * 1000L).put("current", k.optBoolean("current")));
            }
        }
        o.put("keys", k2);
        if (pmg.optJSONObject("spam") != null) {
            o.put("spam", pmg.getJSONObject("spam"));
        }
        return o;
    }

    static Set<String> zimbraDomains() {
        Set<String> out = new TreeSet<>();
        try {
            for (Domain d : Provisioning.getInstance().getAllDomains()) {
                if (out.size() >= 5000) {
                    break;
                }
                out.add(d.getName().toLowerCase(Locale.ROOT));
            }
        } catch (Exception e) {
            // shown as no domains
        }
        return out;
    }

    static String localName() {
        try {
            return Provisioning.getInstance().getLocalServer().getName();
        } catch (Exception e) {
            return "";
        }
    }

    private static String join(java.util.Collection<String> l, int max) {
        List<String> a = new ArrayList<>(l);
        String s = String.join(", ", a.size() > max ? a.subList(0, max) : a);
        return a.size() > max ? s + ", ... (" + a.size() + ")" : s;
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return def;
        }
    }

    static String hostOf(String url) {
        try {
            return new URL(url).getHost();
        } catch (Exception e) {
            return "";
        }
    }

    static JSONObject item(String id, String level, Object... args) throws Exception {
        JSONArray a = new JSONArray();
        for (Object o : args) {
            a.put(o == null ? "" : o);
        }
        return new JSONObject().put("id", id).put("level", level).put("args", a);
    }
}
