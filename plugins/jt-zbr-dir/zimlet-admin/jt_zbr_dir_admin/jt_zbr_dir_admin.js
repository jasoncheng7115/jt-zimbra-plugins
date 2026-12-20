/*
 * jt-zbr-dir: address-book gateway page in the Zimbra Administration Console (global administrators only).
 * Copyright (C) Jason Cheng. AGPL-3.0.
 *
 * Adds "jt-zbr-dir" under Home > Configure with eight tabs: overview, charts, settings, users and passwords, browse the
 * published directory, directory export tools, logs, gateway health.
 * The page talks only to /service/extension/jt-zbr-dir-admin on the admin port (X-Zimbra-Csrf-Token + X-JtZbrDir
 * marker); the server re-checks that the caller is a global administrator and validates every value again (the checks
 * here only give quicker feedback).
 * Everything is inserted with textContent / value / createElementNS (never innerHTML): account names, device names,
 * IP addresses, search filters and alert details shown here come from other people.
 * Charts are plain SVG drawn here (no library, nothing loaded from other sites). Every chart has a legend for two or
 * more series, a tooltip with the exact values and time (mouse and keyboard), a table view and a CSV download.
 * ES3 syntax (Zimbra compiles admin zimlets on the server with an old parser), pure ASCII. Functions are kept at the
 * top level of this closure: Zimbra's compressor breaks functions nested deep inside long scope chains.
 */
if (window.ZaSettings && ZaSettings.EnabledZimlet && ZaSettings.EnabledZimlet["jt_zbr_dir_admin"]) {
(function () {
    var M = window.jt_zbr_dir_admin || {};
    var URL_ = "/service/extension/jt-zbr-dir-admin";
    var VERSION = "__VERSION__";
    var SVGNS = "http://www.w3.org/2000/svg";
    var ALWAYS = ["cn", "sn", "givenName", "displayName", "mail"];
    var OPTIONAL = ["telephoneNumber", "mobile", "title", "department", "company", "physicalDeliveryOfficeName"];
    /* search latency histogram: upper bounds in ms, the last bucket is open */
    var LAT = [1, 2, 5, 10, 20, 50, 100, 200, 500, 1000, 2000, 5000];
    var RANGES = ["24h", "7d", "30d", "13m"];
    var TABS = ["overview", "charts", "settings", "users", "browse", "ad", "logs", "health"];

    /* settings form: section, then [path, kind, ...] (bool: [path, "bool", default]); kinds: url pin host num dn bool select list domains groups fields cos */
    var FORM = [
        ["conn", [["gateway_url", "url"], ["gateway_pin", "pin"], ["push_server", "host"], ["push_interval_min", "num", 5, 1440]]],
        ["client", [["ldaps_host", "host"], ["ldaps_port", "num", 1, 65535], ["ldaps_cert", "select", ["gateway", "zimbra"]], ["base_dn", "dn"]]],
        ["data", [["domains", "domains"], ["extra_mail_domains", "list", "domain", 100], ["visibility_groups", "groups"],
            ["publish_groups", "bool"], ["cjk_name_order", "bool", true], ["tree_source", "select", ["none", "company_department", "ad_ou"]],
            ["sources", "select", ["gal", "ad", "both"]], ["import_allow", "list", "cidr", 20]]],
        ["fields", [["fields", "fields"]]],
        ["exclude", [["exclude_cos", "cos"], ["exclude_accounts", "list", "account", 5000]]],
        ["limits", [["limits.max_results", "num", 1, 500], ["limits.daily_quota_account", "num", 1, 1000000],
            ["limits.daily_quota_ip", "num", 1, 1000000], ["limits.min_alnum", "num", 1, 10], ["limits.min_cjk", "num", 1, 10]]],
        ["download", [["download.allow", "bool", false], ["download.per_account", "num", 1, 100], ["download.per_net", "num", 1, 10000],
            ["download.interval_min", "num", 1, 1440]]],
        ["security", [["security.ip_fail_limit", "num", 3, 1000], ["security.ip_block_sec", "num", 60, 86400],
            ["security.emergency", "bool"], ["security.multi_location_suspend", "bool"]]],
        ["password", [["password.min_length", "num", 12, 64], ["password.expiry_days", "num", 0, 3650],
            ["password.max_per_user", "num", 1, 3], ["password.allow_custom", "bool"], ["password.allow_hidden", "bool", true]]],
        ["safety", [["safety.drop_pct", "num", 1, 100], ["safety.add_max", "num", 1, 100000], ["safety.add_pct", "num", 1, 100]]],
        ["alerts", [["alert_recipients", "list", "account", 20], ["notify_users", "bool"], ["notify_from", "list", "account", 1]]]
    ];

    /*
     * charts: id, form (line | bar | stack), series [name, counters], unit. A series with counters "*<prefix>" takes every
     * counter with that prefix that no other series of the chart names ("other"). Special series: p50 / p95 from the
     * latency histogram, peak from _peak_conns (maximum, not a sum).
     */
    var CHARTS = [
        ["signins", "line", [["ok", ["auth_ok"]], ["fail", ["auth_fail"]]]],
        ["fails", "stack", [["bad_password", ["auth_fail_bad_password"]],
            ["no_account", ["auth_fail_no_account", "auth_fail_bad_name", "auth_fail_ambiguous_name"]],
            ["no_credential", ["auth_fail_no_credential"]], ["expired", ["auth_fail_expired"]],
            ["suspended", ["auth_fail_suspended"]],
            ["limited", ["auth_fail_ip_blocked", "auth_fail_throttled", "auth_fail_too_many_sessions"]],
            ["other", ["*auth_fail_"]]]],
        ["searches", "bar", [["search", ["search"]]]],
        ["entries", "bar", [["entries", ["search_entries"]]]],
        ["rejected", "stack", [["list_all", ["search_rejected_list_all"]], ["too_short", ["search_rejected_too_short"]],
            ["unsupported_filter", ["search_rejected_unsupported_filter"]], ["too_complex", ["search_rejected_too_complex"]],
            ["malformed_filter", ["search_rejected_malformed_filter"]], ["rate", ["search_rejected_rate"]],
            ["other", ["*search_rejected_"]]]],
        ["downloads", "stack", [["done", ["download"]], ["refused", ["download_refused"]]]],
        ["blocked", "line", [["blocked", ["ip_blocked"]]]],
        ["latency", "line", [["p50", ["#p50"]], ["p95", ["#p95"]]], "ms"],
        ["push", "stack", [["ok", ["z_push_ok"]], ["fail", ["z_push_fail"]], ["held", ["z_safety_valve"]]]],
        ["adimport", "bar", [["ad", ["z_ad_import"]]]],
        ["creds", "line", [["created", ["z_cred_created"]], ["revoked", ["z_cred_revoked"]]]],
        ["conns", "line", [["peak", ["#peak"]]]]
    ];

    /* event filter presets for the log tab (the server matches exact names) */
    var EVENT_SETS = {
        signin: ["auth_ok", "auth_fail", "auth_busy", "cred_new_ip", "cred_multi_location"],
        search: ["search", "search_rejected", "quota_80", "quota_reached", "quota_exceeded"],
        download: ["directory_downloaded", "directory_download_refused", "download_limit_reached", "directory_downloaded_aggregated",
            "directory_download_refused_aggregated"],
        block: ["ip_blocked", "ip_unblocked", "admin_ip_unblocked", "fail_rate_high", "conn_blocked"],
        cred: ["cred_created", "cred_revoked", "cred_complexity_failed", "reauth_failed", "reauth_locked", "conn_revoked",
            "admin_cred_revoked"],
        push: ["push_ok", "push_rejected", "push_failed", "push_unauthorized", "push_unauthorized_source", "safety_valve",
            "admin_safety_valve_confirmed", "data_rejected"],
        admin: ["admin_settings_saved", "admin_cred_revoked", "admin_safety_valve_confirmed", "admin_ip_unblocked", "admin_denied",
            "admin_cert_pushed", "admin_cert_sync", "admin_ad_accept_once", "exporter_code_created", "exporter_revoked"],
        ad: ["ad_import", "ad_import_refused", "ad_safety_valve", "admin_ad_accept_once", "exporter_code_created", "exporter_enrolled",
            "exporter_enroll_failed", "exporter_revoked", "import_refused"],
        service: ["service_start", "service_stop", "cert_loaded", "cert_updated", "cert_reload_failed", "cert_rejected",
            "cert_zimbra_pushed", "cert_gateway_restored", "cert_push_failed", "admin_cert_sync", "pairing_changed",
            "not_paired", "events_dropped", "store_error"]
    };

    function t(key) { return M.hasOwnProperty(key) ? M[key] : key; }
    function tf(key, args) {
        return t(key).replace(/\{(\d+)\}/g, function (m, i) { return args[i] !== undefined && args[i] !== null ? String(args[i]) : m; });
    }
    /* translated text for a code from the server, else the code itself */
    function tc(prefix, code) {
        var k = prefix + code, m = /^http_(\d{3})$/.exec(String(code));
        if (!M.hasOwnProperty(k) && m && M.hasOwnProperty(prefix + "http")) { return M[prefix + "http"] + " (" + m[1] + ")"; }
        return M.hasOwnProperty(k) ? M[k] : String(code);
    }

    /* the Administration Console does not load zimlet CSS files: the style is embedded at build time */
    function injectCss() {
        if (document.getElementById("jtdir-css")) { return; }
        var st = document.createElement("style");
        st.id = "jtdir-css";
        st.textContent = __CSS__;
        document.getElementsByTagName("head")[0].appendChild(st);
    }

    function isGlobalAdmin() {
        try { return ZaZimbraAdmin.isGlobalAdmin(); } catch (e) { return false; }
    }

    /* ------------------------------------------------------------ server calls */

    function call(body, cb) {
        var x = new XMLHttpRequest();
        x.open("POST", URL_, true);
        x.setRequestHeader("Content-Type", "application/json");
        x.setRequestHeader("X-JtZbrDir", "1");
        x.setRequestHeader("X-Zimbra-Csrf-Token", window.csrfToken || "");
        x.timeout = 90000;
        x.onreadystatechange = function () {
            if (x.readyState !== 4) { return; }
            var r = null;
            try { r = JSON.parse(x.responseText); } catch (e) { r = null; }
            if (!r || typeof r !== "object") { r = { error: x.status ? "http_" + x.status : "network" }; }
            cb(x.status, r);
        };
        x.send(JSON.stringify(body));
    }

    function errText(st, r) {
        var code = r && typeof r.error === "string" ? r.error : String(st);
        return M.hasOwnProperty("err_" + code) ? M["err_" + code] : t("err_generic") + " (" + code + ")";
    }

    /* ------------------------------------------------------------ DOM helpers */

    function el(tag, attrs, kids) {
        var e = document.createElement(tag), k, i, ev;
        if (attrs) {
            for (k in attrs) {
                if (!attrs.hasOwnProperty(k)) { continue; }
                if (k === "text") { e.textContent = attrs[k]; }
                else if (k === "cls") { e.className = attrs[k]; }
                else if (k === "on") { for (ev in attrs.on) { if (attrs.on.hasOwnProperty(ev)) { e.addEventListener(ev, attrs.on[ev]); } } }
                else { e.setAttribute(k, attrs[k]); }
            }
        }
        kids = kids || [];
        for (i = 0; i < kids.length; i++) {
            if (kids[i]) { e.appendChild(typeof kids[i] === "string" ? document.createTextNode(kids[i]) : kids[i]); }
        }
        return e;
    }
    function sv(tag, attrs) {
        var e = document.createElementNS(SVGNS, tag), k;
        for (k in attrs) { if (attrs.hasOwnProperty(k)) { e.setAttribute(k, String(attrs[k])); } }
        return e;
    }
    function btn(text, fn, cls) { return el("button", { type: "button", cls: cls || "", text: text, on: { click: fn } }); }
    function hint(text) { return el("p", { cls: "jtdir-hint", text: text }); }
    function msgBox(cls) { return el("div", { cls: "jtdir-msg " + (cls || "") }); }
    function setMsg(box, text, kind) {
        box.textContent = text || "";
        box.className = "jtdir-msg" + (kind ? " jtdir-" + kind : "");
    }
    function table(cols, rows, cls) {
        var head = el("tr"), tb = el("tbody"), i, k, tr;
        for (i = 0; i < cols.length; i++) { head.appendChild(el("th", { scope: "col", cls: cols[i].num ? "jtdir-num" : "", text: cols[i].text })); }
        for (i = 0; i < rows.length; i++) {
            tr = el("tr", { cls: rows[i].cls || "" });
            for (k = 0; k < cols.length; k++) {
                var v = rows[i].cells[k];
                tr.appendChild(v && v.nodeType ? el("td", { cls: cols[k].cls || "" }, [v])
                    : el("td", { cls: (cols[k].num ? "jtdir-num " : "") + (cols[k].cls || ""), text: v === null || v === undefined ? "" : String(v) }));
            }
            tb.appendChild(tr);
        }
        return el("table", { cls: "jtdir-table " + (cls || "") }, [el("thead", {}, [head]), tb]);
    }
    function pad(n) { return (n < 10 ? "0" : "") + n; }
    function stamp(ms) {
        var d = new Date(typeof ms === "number" ? ms : parseInt(ms, 10));
        if (!ms || isNaN(d.getTime())) { return "-"; }
        return d.getFullYear() + "-" + pad(d.getMonth() + 1) + "-" + pad(d.getDate()) + " " + pad(d.getHours()) + ":" + pad(d.getMinutes());
    }
    function stampSec(s) { return typeof s === "number" && s > 0 ? stamp(s * 1000) : "-"; }
    function fmtNum(n) {
        if (typeof n !== "number" || isNaN(n)) { return "-"; }
        var s = String(Math.round(n * 10) / 10), p = s.split(".");
        return p[0].replace(/\B(?=(\d{3})+(?!\d))/g, ",") + (p[1] ? "." + p[1] : "");
    }
    function isArr(v) { return Object.prototype.toString.call(v) === "[object Array]"; }
    function num(v) { return typeof v === "number" && !isNaN(v) ? v : 0; }
    function ago(ms, now) {
        if (!ms) { return t("never"); }
        var m = Math.round((now - ms) / 60000);
        if (m < 1) { return t("ago_now"); }
        if (m < 120) { return tf("ago_min", [m]); }
        if (m < 2880) { return tf("ago_h", [Math.round(m / 60)]); }
        return tf("ago_d", [Math.round(m / 1440)]);
    }
    function duration(sec) {
        sec = Math.max(0, Math.floor(num(sec)));
        return tf("dur", [Math.floor(sec / 86400), Math.floor(sec % 86400 / 3600), Math.floor(sec % 3600 / 60)]);
    }
    function splitList(s) {
        var a = String(s || "").toLowerCase().split(/[\s,;]+/), out = [], i;
        for (i = 0; i < a.length; i++) { if (a[i] && out.indexOf(a[i]) < 0) { out.push(a[i]); } }
        return out;
    }
    /* settings paths ("limits.max_results"): only own properties are read or written, and the keys that reach an
       object's prototype are skipped (the paths come from FORM, the values from the server). Each dynamic property
       access has its own explicit check right before it (the form code scanners recognise as a guard). */
    function getPath(o, p) {
        var a = p.split("."), i, k;
        for (i = 0; i < a.length; i++) {
            k = a[i];
            if (k === "__proto__" || k === "constructor" || k === "prototype") { return undefined; }
            if (!o || typeof o !== "object" || !Object.prototype.hasOwnProperty.call(o, k)) { return undefined; }
            o = o[k];
        }
        return o;
    }
    function setPath(o, p, v) {
        var a = p.split("."), i, k;
        for (i = 0; i < a.length; i++) {   /* a forbidden key anywhere: write nothing at all */
            k = a[i];
            if (k === "__proto__" || k === "constructor" || k === "prototype") { return; }
        }
        for (i = 0; i < a.length - 1; i++) {
            k = a[i];
            if (k === "__proto__" || k === "constructor" || k === "prototype") { return; }
            if (!Object.prototype.hasOwnProperty.call(o, k) || !o[k] || typeof o[k] !== "object") { o[k] = {}; }
            o = o[k];
        }
        k = a[a.length - 1];
        if (k === "__proto__" || k === "constructor" || k === "prototype") { return; }
        o[k] = v;
    }
    function fkey(p) { return p.replace(/\./g, "_"); }

    /* the page follows the console's own background (light or dark skin) */
    function isDarkBg(node) {
        var c, m, i;
        for (i = 0; node && node.nodeType === 1 && i < 40; i++, node = node.parentNode) {
            try { c = window.getComputedStyle(node, null).backgroundColor; } catch (e) { return false; }
            m = /rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([\d.]+))?\)/.exec(c || "");
            if (m && (m[4] === undefined || parseFloat(m[4]) > 0.5)) {
                return (0.2126 * m[1] + 0.7152 * m[2] + 0.0722 * m[3]) / 255 < 0.45;
            }
        }
        return false;
    }

    /* CSV: every cell quoted; cells that a spreadsheet would run as a formula get a leading apostrophe */
    function csvCell(v) {
        var s = v === null || v === undefined ? "" : String(v);
        if (/^[=+\-@\t\r\uFF1D\uFF0B\uFF0D\uFF20]/.test(s)) { s = "'" + s; } /* fullwidth forms too */
        return "\"" + s.replace(/"/g, "\"\"") + "\"";
    }
    function csvText(head, rows) {
        var out = [], i, k, line;
        for (i = -1; i < rows.length; i++) {
            line = [];
            var r = i < 0 ? head : rows[i];
            for (k = 0; k < r.length; k++) { line.push(csvCell(r[k])); }
            out.push(line.join(","));
        }
        return "\ufeff" + out.join("\r\n") + "\r\n";
    }
    function download(name, text) {
        var blob = new Blob([text], { type: "text/csv;charset=utf-8" });
        if (window.navigator && window.navigator.msSaveBlob) { window.navigator.msSaveBlob(blob, name); return; }
        var u = URL.createObjectURL(blob), a = el("a", { href: u, download: name });
        a.style.display = "none";
        document.body.appendChild(a);
        a.click();
        document.body.removeChild(a);
        setTimeout(function () { URL.revokeObjectURL(u); }, 5000);
    }
    function fileStamp() {
        var d = new Date();
        return d.getFullYear() + pad(d.getMonth() + 1) + pad(d.getDate()) + "-" + pad(d.getHours()) + pad(d.getMinutes());
    }
    function copyText(text, input, done) {
        var ok = false;
        try {
            if (input && input.select) { input.select(); }
            ok = document.execCommand("copy");
        } catch (e) { ok = false; }
        if (!ok && window.navigator && window.navigator.clipboard) {
            window.navigator.clipboard.writeText(text).then(function () { done(true); }, function () { done(false); });
            return;
        }
        done(ok);
    }

    /* ------------------------------------------------------------ input checks (the server checks again) */

    var RX = {
        domain: /^[a-z0-9]([a-z0-9-]{0,62}[a-z0-9])?(\.[a-z0-9]([a-z0-9-]{0,62}[a-z0-9])?)+$/,
        account: /^[a-z0-9._%+\-]{1,64}@[a-z0-9.\-]{1,190}$/,
        host: /^[a-z0-9]([a-z0-9-]{0,62})?(\.[a-z0-9]([a-z0-9-]{0,62})?)*$/,
        dn: /^([a-zA-Z]{1,16}=[A-Za-z0-9 _.\-]{1,64})(,[a-zA-Z]{1,16}=[A-Za-z0-9 _.\-]{1,64}){0,7}$/,
        url: /^https:\/\/([a-z0-9.\-]{1,253}|\[[0-9a-f:.]{2,45}\])(?::([1-9]\d{0,4}))?\/?$/,
        pin: /^[0-9a-f]{64}$/,
        net: /^[0-9a-fA-F:.]{2,39}\/[0-9]{1,3}$/,
        name: /^[a-z0-9_]{1,64}$/,
        cidr: /^[0-9a-f:.]{2,45}(\/\d{1,3})?$/
    };

    /* one value of the form: {v: normalised value} or {err: message key} */
    function checkField(f, raw) {
        var v = typeof raw === "string" ? raw.replace(/^\s+|\s+$/g, "") : raw, l, i, m;
        switch (f[1]) {
            case "url":
                v = v.toLowerCase();
                if (v === "") { return { v: "" }; }
                m = RX.url.exec(v);
                if (!m || (m[2] && parseInt(m[2], 10) > 65535)) { return { err: "v_url" }; }
                return { v: "https://" + m[1] + (m[2] ? ":" + m[2] : "") };
            case "pin":
                v = v.toLowerCase().replace(/:/g, "");
                return v === "" || RX.pin.test(v) ? { v: v } : { err: "v_pin" };
            case "host":
                v = v.toLowerCase();
                return v === "" || (v.length <= 253 && RX.host.test(v)) ? { v: v } : { err: "v_host" };
            case "dn":
                return RX.dn.test(v) ? { v: v } : { err: "v_dn" };
            case "num":
                if (!/^\d{1,7}$/.test(v)) { return { err: "v_num" }; }
                l = parseInt(v, 10);
                return l >= f[2] && l <= f[3] ? { v: l } : { err: "v_num" };
            case "list":
                l = splitList(v);
                if (l.length > f[3]) { return { err: "v_too_many" }; }
                for (i = 0; i < l.length; i++) {
                    if (!RX[f[2]].test(l[i]) || l[i].length > 253) { return { err: "v_" + f[2], item: l[i] }; }
                }
                return { v: l };
            default:
                return { v: v };
        }
    }

    /* visibility groups: one group per line, two or more domains each */
    function checkGroups(text) {
        var lines = String(text || "").split(/\n/), out = [], i, k, g;
        for (i = 0; i < lines.length; i++) {
            g = splitList(lines[i]);
            if (!g.length) { continue; }
            if (g.length < 2) { return { err: "v_group_small", item: g[0] }; }
            for (k = 0; k < g.length; k++) { if (!RX.domain.test(g[k])) { return { err: "v_domain", item: g[k] }; } }
            out.push(g);
        }
        return out.length > 100 ? { err: "v_too_many" } : { v: out };
    }

    /* ------------------------------------------------------------ statistics */

    function addCounters(dst, src) {
        var k, i;
        for (k in src) {
            if (!src.hasOwnProperty(k)) { continue; }
            if (k === "_latency" && isArr(src[k])) {
                if (!(isArr(dst._latency))) { dst._latency = []; }
                for (i = 0; i < src[k].length && i < 32; i++) { dst._latency[i] = num(dst._latency[i]) + num(src[k][i]); }
            } else if (k === "_peak_conns") {
                dst[k] = Math.max(num(dst[k]), num(src[k]));
            } else if (typeof src[k] === "number") {
                dst[k] = num(dst[k]) + src[k];
            }
        }
    }

    /* fixed buckets for a range: 24 or 168 hours, 30 UTC days, or 13-14 UTC months; empty ones are zero */
    function buckets(range, series, nowMs) {
        var out = [], idx = {}, i, s, k, d, b, unit;
        var now = Math.floor(nowMs / 1000);
        if (range === "13m") {
            d = new Date(nowMs);
            for (i = 13; i >= 0; i--) {
                var y = d.getUTCFullYear(), mo = d.getUTCMonth() - i;
                while (mo < 0) { mo += 12; y--; }
                b = Date.UTC(y, mo, 1) / 1000;
                idx[y + "-" + mo] = out.length;
                out.push({ t: b, c: {}, unit: "month" });
            }
            for (i = 0; i < series.length; i++) {
                s = series[i];
                if (!s || typeof s.t !== "number" || !s.c || typeof s.c !== "object") { continue; }
                d = new Date(s.t * 1000);
                k = idx[d.getUTCFullYear() + "-" + d.getUTCMonth()];
                if (k !== undefined) { addCounters(out[k].c, s.c); }
            }
            return out;
        }
        unit = range === "30d" ? 86400 : 3600;
        var n = range === "30d" ? 30 : range === "7d" ? 168 : 24, last = Math.floor(now / unit) * unit;
        for (i = n - 1; i >= 0; i--) {
            b = last - i * unit;
            idx[b] = out.length;
            out.push({ t: b, c: {}, unit: unit === 3600 ? "hour" : "day" });
        }
        for (i = 0; i < series.length; i++) {
            s = series[i];
            if (!s || typeof s.t !== "number" || !s.c || typeof s.c !== "object") { continue; }
            k = idx[Math.floor(s.t / unit) * unit];
            if (k !== undefined) { addCounters(out[k].c, s.c); }
        }
        return out;
    }

    /* percentile (0..1) from the latency histogram: the upper bound of the bucket it falls in; null without searches */
    function percentile(h, p) {
        var total = 0, i, run = 0, need;
        if (!(isArr(h))) { return null; }
        for (i = 0; i < h.length; i++) { total += num(h[i]); }
        if (!total) { return null; }
        need = Math.ceil(p * total);
        for (i = 0; i < h.length; i++) {
            run += num(h[i]);
            if (run >= need) { return i < LAT.length ? LAT[i] : LAT[LAT.length - 1] + 1; }
        }
        return LAT[LAT.length - 1] + 1;
    }

    /* the value of one series in one bucket */
    function seriesValue(def, si, c) {
        var names = def[2][si][1], v = 0, i, k, j, named;
        if (names[0] === "#p50") { return percentile(c._latency, 0.5); }
        if (names[0] === "#p95") { return percentile(c._latency, 0.95); }
        if (names[0] === "#peak") { return num(c._peak_conns); }
        if (names[0].charAt(0) === "*") {
            for (k in c) {
                if (!c.hasOwnProperty(k) || k.indexOf(names[0].substring(1)) !== 0 || typeof c[k] !== "number") { continue; }
                named = false;
                for (j = 0; j < def[2].length && !named; j++) { if (j !== si && def[2][j][1].indexOf(k) >= 0) { named = true; } }
                if (!named) { v += c[k]; }
            }
            return v;
        }
        for (i = 0; i < names.length; i++) { v += num(c[names[i]]); }
        return v;
    }

    function bucketLabel(b, full) {
        var d = new Date(b.t * 1000);
        if (b.unit === "month") { return d.getUTCFullYear() + "-" + pad(d.getUTCMonth() + 1); }
        if (b.unit === "day") {
            var s = d.getUTCFullYear() + "-" + pad(d.getUTCMonth() + 1) + "-" + pad(d.getUTCDate());
            return full ? tf("utc_day", [s]) : s.substring(5);
        }
        var e = new Date(b.t * 1000 + 3600000);
        if (!full) { return pad(d.getMonth() + 1) + "-" + pad(d.getDate()) + " " + pad(d.getHours()) + ":00"; }
        return stamp(b.t * 1000) + " - " + pad(e.getHours()) + ":" + pad(e.getMinutes());
    }

    /* axis: a step of 1, 2 or 5 times a power of ten (whole numbers for counts), about four steps up to the top */
    function niceScale(max) {
        var raw = Math.max(max, 1) / 4, p = Math.pow(10, Math.floor(Math.log(raw) / Math.LN10)), f = raw / p;
        var step = Math.max(1, (f <= 1 ? 1 : f <= 2 ? 2 : f <= 5 ? 5 : 10) * p);
        var n = Math.max(1, Math.ceil(max / step));
        if (!(max > 0)) { n = 4; }
        return { top: n * step, n: n };
    }
    function tickText(v) {
        if (v >= 1000000) { return Math.round(v / 100000) / 10 + "M"; }
        if (v >= 10000) { return Math.round(v / 100) / 10 + "K"; }
        return fmtNum(v);
    }

    /* ------------------------------------------------------------ one chart */

    function Chart(def, data, range) {
        this.def = def;
        this.range = range;
        this.data = data;
        this.n = def[2].length;
        this.vals = [];
        var i, k;
        for (k = 0; k < this.n; k++) {
            this.vals.push([]);
            for (i = 0; i < data.length; i++) { this.vals[k].push(seriesValue(def, k, data[i].c)); }
        }
        this.box = el("figure", { cls: "jtdir-chart" });
        this.build();
    }

    Chart.prototype.name = function (k) { return t("s_" + this.def[0] + "_" + this.def[2][k][0]); };
    Chart.prototype.fmt = function (v) {
        if (v === null || v === undefined) { return "-"; }
        if (this.def[3] === "ms") { return v > LAT[LAT.length - 1] ? tf("ms_over", [fmtNum(LAT[LAT.length - 1])]) : tf("ms_upto", [fmtNum(v)]); }
        return fmtNum(v);
    };
    Chart.prototype.total = function (i) {
        var s = 0, k;
        for (k = 0; k < this.n; k++) { s += num(this.vals[k][i]); }
        return s;
    };

    Chart.prototype.build = function () {
        var self = this, k, def = this.def;
        var tableBtn = btn(t("ch_table"), function () { self.toggleTable(tableBtn); }, "jtdir-small");
        tableBtn.setAttribute("aria-expanded", "false");
        this.box.appendChild(el("figcaption", {}, [
            el("span", { cls: "jtdir-ch-title", text: t("ch_" + def[0]) }),
            el("span", { cls: "jtdir-ch-tools" }, [tableBtn, btn(t("csv"), function () { self.csv(); }, "jtdir-small")])
        ]));
        this.box.appendChild(el("div", { cls: "jtdir-ch-sub", text: t("chs_" + def[0]) }));
        if (this.n > 1) {
            var lg = el("div", { cls: "jtdir-legend" });
            for (k = 0; k < this.n; k++) {
                lg.appendChild(el("span", { cls: "jtdir-lg" }, [
                    el("span", { cls: "jtdir-key jtdir-key-" + (def[1] === "line" ? "line" : "box") + " jtdir-bg" + (k + 1), "aria-hidden": "true" }),
                    el("span", { text: this.name(k) })
                ]));
            }
            this.box.appendChild(lg);
        }
        this.plot = el("div", { cls: "jtdir-plot" });
        this.tip = el("div", { cls: "jtdir-tip", role: "status" });
        this.tip.style.display = "none";
        this.plot.appendChild(this.tip);
        this.box.appendChild(this.plot);
        this.tableBox = el("div", { cls: "jtdir-ch-table" });
        this.tableBox.style.display = "none";
        this.box.appendChild(this.tableBox);
    };

    /* draws the SVG at the width the page has now */
    Chart.prototype.draw = function (width) {
        var self = this, def = this.def, n = this.data.length, i, k, v, max = 0, x, y, h;
        var W = Math.max(280, Math.floor(width || 600)), H = 200, L = 52, R = def[1] === "line" && this.n > 1 ? 84 : 16, T = 10, B = 30;
        var pw = W - L - R, ph = H - T - B, band = pw / Math.max(1, n);
        if (this.svg) { this.plot.removeChild(this.svg); }
        for (i = 0; i < n; i++) {
            if (def[1] === "stack") { max = Math.max(max, this.total(i)); }
            else { for (k = 0; k < this.n; k++) { max = Math.max(max, num(this.vals[k][i])); } }
        }
        var sc = niceScale(max), top = sc.top, svg = sv("svg", { width: W, height: H, viewBox: "0 0 " + W + " " + H, role: "img", tabindex: "0",
            "class": "jtdir-svg", focusable: "true" });
        svg.setAttribute("aria-label", t("ch_" + def[0]) + ". " + t("ch_keys"));
        this.svg = svg;
        this.geo = { L: L, T: T, pw: pw, ph: ph, band: band, top: top, W: W };
        // grid and y ticks
        for (i = 0; i <= sc.n; i++) {
            y = T + ph - ph * i / sc.n;
            svg.appendChild(sv("line", { x1: L, x2: L + pw, y1: y, y2: y, "class": i ? "jtdir-grid" : "jtdir-axis" }));
            var ty = sv("text", { x: L - 6, y: y + 4, "class": "jtdir-tick", "text-anchor": "end" });
            ty.textContent = def[3] === "ms" ? tickText(top * i / sc.n) + " ms" : tickText(top * i / sc.n);
            svg.appendChild(ty);
        }
        // x labels: about six, evenly spaced
        var step = Math.max(1, Math.ceil(n / Math.max(2, Math.floor(pw / 110))));
        for (i = n - 1; i >= 0; i -= step) {
            x = L + band * (i + 0.5);
            // the outermost labels are anchored inside the chart, so they are not cut at the card's edge
            var tx = sv("text", { x: x + 40 > W ? Math.min(W - 2, x + band / 2) : x, y: H - 10, "class": "jtdir-tick",
                "text-anchor": x + 40 > W ? "end" : x - 40 < 0 ? "start" : "middle" });
            tx.textContent = bucketLabel(this.data[i], false);
            svg.appendChild(tx);
        }
        this.hl = sv("rect", { x: 0, y: T, width: Math.max(1, band), height: ph, "class": "jtdir-hl" });
        this.hl.style.display = "none";
        svg.appendChild(this.hl);
        if (def[1] === "line") { this.drawLines(svg); } else { this.drawBars(svg); }
        if (!max && def[3] !== "ms") {
            var em = sv("text", { x: L + pw / 2, y: T + ph / 2, "class": "jtdir-empty", "text-anchor": "middle" });
            em.textContent = t("ch_empty");
            svg.appendChild(em);
        }
        // hit areas: one column per bucket, the whole plot height
        for (i = 0; i < n; i++) { svg.appendChild(this.hit(i)); }
        svg.addEventListener("mouseleave", function () { self.hide(); });
        svg.addEventListener("blur", function () { self.hide(); });
        svg.addEventListener("focus", function () { self.show(self.cur >= 0 && self.cur < n ? self.cur : self.lastData()); });
        svg.addEventListener("keydown", function (e) { self.key(e); });
        this.plot.insertBefore(svg, this.tip);
        h = this.tableBox.style.display;
        if (h !== "none") { this.fillTable(); }
    };

    Chart.prototype.hit = function (i) {
        var self = this, g = this.geo;
        var r = sv("rect", { x: g.L + g.band * i, y: g.T, width: Math.max(1, g.band), height: g.ph, "class": "jtdir-hit" });
        r.addEventListener("mouseenter", function () { self.show(i); });
        r.addEventListener("mousemove", function () { if (self.cur !== i) { self.show(i); } });
        return r;
    };

    Chart.prototype.yOf = function (v) { var g = this.geo; return g.T + g.ph - g.ph * Math.min(v, g.top) / g.top; };

    Chart.prototype.drawLines = function (svg) {
        var g = this.geo, k, i, d, v, x, pen, ends = [], lastX = 0;
        for (k = 0; k < this.n; k++) {
            d = "";
            pen = false;
            var lastY = null;
            for (i = 0; i < this.data.length; i++) {
                v = this.vals[k][i];
                x = g.L + g.band * (i + 0.5);
                if (v === null || v === undefined) { pen = false; continue; }
                d += (pen ? " L" : " M") + x.toFixed(1) + " " + this.yOf(v).toFixed(1);
                pen = true;
                lastY = this.yOf(v);
                lastX = x;
            }
            if (d) { svg.appendChild(sv("path", { d: d, "class": "jtdir-line jtdir-st" + (k + 1) })); }
            if (lastY !== null) {
                svg.appendChild(sv("circle", { cx: lastX, cy: lastY, r: 4, "class": "jtdir-dot jtdir-f" + (k + 1) }));
                ends.push([lastY, k, lastX]);
            }
        }
        // direct end labels only when they do not touch each other (else the legend and tooltip carry the names)
        if (this.n > 1 && ends.length === this.n) {
            ends.sort(function (a, b) { return a[0] - b[0]; });
            var clear = true;
            for (i = 1; i < ends.length; i++) { if (ends[i][0] - ends[i - 1][0] < 13) { clear = false; } }
            for (i = 0; clear && i < ends.length; i++) {
                var lb = sv("text", { x: ends[i][2] + 8, y: ends[i][0] + 4, "class": "jtdir-endlbl" });
                lb.textContent = this.name(ends[i][1]);
                svg.appendChild(lb);
            }
        }
        this.cross = sv("line", { x1: 0, x2: 0, y1: g.T, y2: g.T + g.ph, "class": "jtdir-cross" });
        this.cross.style.display = "none";
        svg.appendChild(this.cross);
    };

    /* a bar segment: square at the bottom, 4px rounded top when it is the top of its column */
    function barPath(x, y, w, h, round) {
        var r = round ? Math.min(4, w / 2, h) : 0;
        if (h <= 0) { return ""; }
        return "M" + x.toFixed(1) + " " + (y + h).toFixed(1) + " V" + (y + r).toFixed(1) +
            (r ? " Q" + x.toFixed(1) + " " + y.toFixed(1) + " " + (x + r).toFixed(1) + " " + y.toFixed(1) : "") +
            " H" + (x + w - r).toFixed(1) +
            (r ? " Q" + (x + w).toFixed(1) + " " + y.toFixed(1) + " " + (x + w).toFixed(1) + " " + (y + r).toFixed(1) : "") +
            " V" + (y + h).toFixed(1) + " Z";
    }

    Chart.prototype.drawBars = function (svg) {
        var g = this.geo, i, k, v, base, h, topK, gap;
        var w = Math.max(1, Math.min(24, g.band - (g.band > 6 ? 2 : 0.5)));
        for (i = 0; i < this.data.length; i++) {
            var x = g.L + g.band * (i + 0.5) - w / 2;
            base = g.T + g.ph;
            topK = -1;
            for (k = 0; k < this.n; k++) { if (num(this.vals[k][i]) > 0) { topK = k; } }
            for (k = 0; k < this.n; k++) {
                v = num(this.vals[k][i]);
                if (!v) { continue; }
                h = g.ph * Math.min(v, g.top) / g.top;
                gap = k > 0 && base < g.T + g.ph && h > 3 ? 2 : 0;   // 2px surface gap between stacked segments
                var d = barPath(x, base - h, w, h - gap, k === topK);
                if (d) { svg.appendChild(sv("path", { d: d, "class": "jtdir-bar jtdir-f" + (k + 1) })); }
                base -= h;
            }
        }
    };

    Chart.prototype.lastData = function () {
        var i;
        for (i = this.data.length - 1; i >= 0; i--) { if (this.total(i) > 0) { return i; } }
        return this.data.length - 1;
    };

    Chart.prototype.key = function (e) {
        var k = e.keyCode, n = this.data.length, i = this.cur >= 0 ? this.cur : this.lastData();
        if (k === 37) { i = Math.max(0, i - 1); }
        else if (k === 39) { i = Math.min(n - 1, i + 1); }
        else if (k === 36) { i = 0; }
        else if (k === 35) { i = n - 1; }
        else if (k === 27) { this.hide(); return; }
        else { return; }
        if (e.preventDefault) { e.preventDefault(); }
        this.show(i);
    };

    /* tooltip: time, then every series at that time (value first, then the name), and the total for stacks */
    Chart.prototype.show = function (i) {
        var g = this.geo, k, j, x = g.L + g.band * (i + 0.5), tip = this.tip, line = this.def[1] === "line";
        if (i < 0 || i >= this.data.length) { return; }
        this.cur = i;
        tip.textContent = "";
        tip.appendChild(el("div", { cls: "jtdir-tip-time", text: bucketLabel(this.data[i], true) }));
        // lines: in legend order; stacks: top segment first, as drawn
        for (j = 0; j < this.n; j++) {
            k = line ? j : this.n - 1 - j;
            tip.appendChild(el("div", { cls: "jtdir-tip-row" }, [
                el("span", { cls: "jtdir-key jtdir-key-line jtdir-bg" + (k + 1), "aria-hidden": "true" }),
                el("strong", { text: this.fmt(this.vals[k][i]) }),
                el("span", { text: this.name(k) })
            ]));
        }
        if (this.def[1] === "stack" && this.n > 1) {
            tip.appendChild(el("div", { cls: "jtdir-tip-row jtdir-tip-total" }, [el("strong", { text: fmtNum(this.total(i)) }), el("span", { text: t("ch_total") })]));
        }
        tip.style.display = "";
        tip.style.top = "6px";
        if (x > g.W / 2) { tip.style.left = ""; tip.style.right = Math.round(g.W - x + 14) + "px"; }
        else { tip.style.right = ""; tip.style.left = Math.round(x + 14) + "px"; }
        if (line) {
            this.cross.setAttribute("x1", x);
            this.cross.setAttribute("x2", x);
            this.cross.style.display = "";
        } else {
            this.hl.setAttribute("x", g.L + g.band * i);
            this.hl.style.display = "";
        }
    };

    Chart.prototype.hide = function () {
        this.tip.style.display = "none";
        if (this.cross) { this.cross.style.display = "none"; }
        if (this.hl) { this.hl.style.display = "none"; }
    };

    Chart.prototype.rows = function () {
        var out = [], i, k, r;
        for (i = this.data.length - 1; i >= 0; i--) {
            r = [bucketLabel(this.data[i], true)];
            for (k = 0; k < this.n; k++) { r.push(this.vals[k][i]); }
            if (this.def[1] === "stack" && this.n > 1) { r.push(this.total(i)); }
            out.push(r);
        }
        return out;
    };
    Chart.prototype.head = function () {
        var h = [t("ch_time")], k;
        for (k = 0; k < this.n; k++) { h.push(this.name(k) + (this.def[3] === "ms" ? " (ms)" : "")); }
        if (this.def[1] === "stack" && this.n > 1) { h.push(t("ch_total")); }
        return h;
    };

    Chart.prototype.fillTable = function () {
        var head = this.head(), rows = this.rows(), cols = [], out = [], i, k;
        for (k = 0; k < head.length; k++) { cols.push({ text: head[k], num: k > 0 }); }
        for (i = 0; i < rows.length; i++) {
            var cells = [rows[i][0]];
            for (k = 1; k < rows[i].length; k++) { cells.push(this.fmt(rows[i][k])); }
            out.push({ cells: cells });
        }
        this.tableBox.textContent = "";
        this.tableBox.appendChild(table(cols, out, "jtdir-compact"));
    };

    Chart.prototype.toggleTable = function (b) {
        var open = this.tableBox.style.display === "none";
        this.tableBox.style.display = open ? "" : "none";
        b.textContent = open ? t("ch_table_hide") : t("ch_table");
        b.setAttribute("aria-expanded", open ? "true" : "false");
        if (open) { this.fillTable(); }
    };

    Chart.prototype.csv = function () {
        download("jt-zbr-dir-" + this.def[0] + "-" + this.range + "-" + fileStamp() + ".csv", csvText(this.head(), this.rows()));
    };

    /* ------------------------------------------------------------ the page */

    function Page(root) {
        this.root = root;
        this.tab = "overview";
        this.range = "24h";
        this.load();
    }

    Page.prototype.load = function () {
        var self = this;
        this.root.textContent = "";
        this.root.appendChild(el("div", { cls: "jtdir-loading", text: t("loading") }));
        call({ action: "get" }, function (st, r) {
            if (st !== 200 || !r.values || typeof r.values !== "object") { self.fatal(errText(st, r)); return; }
            self.data = r;
            self.render();
        });
    };

    Page.prototype.fatal = function (text) {
        this.root.textContent = "";
        this.root.appendChild(el("div", { cls: "jtdir-msg jtdir-err", text: text }));
        this.root.appendChild(btn(t("retry"), (function (p) { return function () { p.load(); }; })(this)));
    };

    Page.prototype.render = function () {
        var i, names = TABS;
        this.root.className = "jtdir-page" + (isDarkBg(this.root.parentNode) ? " jtdir-dark" : "");
        this.root.textContent = "";
        this.root.appendChild(el("div", { cls: "jtdir-head" }, [
            el("h1", { text: t("title") }),
            el("span", { cls: "jtdir-ver", text: "jt-zbr-dir v" + (typeof this.data.version === "string" ? this.data.version : VERSION) }),
            el("p", { cls: "jtdir-intro", text: tf("intro", [typeof this.data.server === "string" ? this.data.server : ""]) })
        ]));
        this.panes = {};
        this.tabBtns = {};
        this.chartHead = this.credForm = this.logForm = this.adBox = this.bwBox = this.healthOut = null;   // the panes are new: build their forms again
        var bar = el("div", { cls: "jtdir-tabs", role: "tablist" });
        for (i = 0; i < names.length; i++) {
            this.panes[names[i]] = el("div", { cls: "jtdir-pane", role: "tabpanel" });
            bar.appendChild(this.tabButton(names[i]));
        }
        this.root.appendChild(bar);
        for (i = 0; i < names.length; i++) { this.root.appendChild(this.panes[names[i]]); }
        this.renderSettings();
        this.showTab(this.tab || "overview");
    };

    Page.prototype.tabButton = function (k) {
        var self = this;
        this.tabBtns[k] = el("button", { type: "button", cls: "jtdir-tab", role: "tab", text: t("tab_" + k), on: { click: function () { self.showTab(k); } } });
        return this.tabBtns[k];
    };

    Page.prototype.showTab = function (k) {
        var n;
        if (!this.panes.hasOwnProperty(k)) { k = k === "logs_health" ? "logs" : "overview"; }   /* unknown or older tab name */
        this.tab = k;
        /* the browse tab has three columns (tree, list, details): it may use more of a wide screen */
        this.root.className = this.root.className.replace(/\s*jtdir-wide\b/g, "") + (k === "browse" ? " jtdir-wide" : "");
        for (n in this.panes) {
            if (!this.panes.hasOwnProperty(n)) { continue; }
            this.panes[n].style.display = n === k ? "" : "none";
            this.tabBtns[n].className = "jtdir-tab" + (n === k ? " jtdir-tab-on" : "");
            this.tabBtns[n].setAttribute("aria-selected", n === k ? "true" : "false");
        }
        if (k === "overview") { this.loadOverview(); }
        else if (k === "charts") { this.loadCharts(this.range); }
        else if (k === "users") { this.loadCreds(this.credQ || ""); }
        else if (k === "browse") { this.loadBrowse(false); }
        else if (k === "ad") { this.loadAd(); }
        else if (k === "logs") { this.loadLogs(); }
        else if (k === "health") { this.loadHealthTab(); }
    };

    /* ------------------------------------------------------------ overview */

    Page.prototype.loadOverview = function () {
        var self = this, pane = this.panes.overview, got = 0, res = {};
        if (!pane.firstChild) { pane.appendChild(el("div", { cls: "jtdir-loading", text: t("loading") })); }
        else { pane.className = "jtdir-pane jtdir-stale"; }
        function done(k, st, r) {
            res[k] = [st, r];
            if (++got === 2) { pane.className = "jtdir-pane"; self.renderOverview(res.status[0], res.status[1], res.stats[0], res.stats[1]); }
        }
        call({ action: "status" }, function (st, r) { done("status", st, r); });
        call({ action: "stats", range: "24h" }, function (st, r) { done("stats", st, r); });
    };

    function tile(label, value, sub, state) {
        return el("div", { cls: "jtdir-tile" + (state ? " jtdir-tile-" + state : "") }, [
            el("div", { cls: "jtdir-tile-label", text: label }),
            el("div", { cls: "jtdir-tile-value", text: value }),
            sub ? el("div", { cls: "jtdir-tile-sub", text: sub }) : null
        ]);
    }

    /* a status light: symbol + word + text, never the color alone */
    var LIGHT_SYM = { ok: "\u2713", warn: "!", crit: "\u2715", off: "\u2013" };
    function light(level, name, text) {
        return el("li", { cls: "jtdir-light jtdir-light-" + level }, [
            el("span", { cls: "jtdir-sym", "aria-hidden": "true", text: LIGHT_SYM[level] }),
            el("span", { cls: "jtdir-light-name", text: name }),
            el("span", { cls: "jtdir-light-lv", text: t("lv_" + level) }),
            el("span", { cls: "jtdir-light-text", text: text })
        ]);
    }

    /* the four status lights from the status answer */
    function lights(r, now) {
        var out = [], h = r.health && typeof r.health === "object" ? r.health : null, v = r.vals || {};
        var configured = !!(v.gateway_url && v.gateway_pin);
        var pf = num(r.pull_fail_since), pk = num(r.pull_ok_at), ps = num(r.push_fail_since), po = num(r.push_ok_at);
        if (!configured) { out.push(["off", "gw", t("li_not_configured")]); }
        else if (pf) { out.push([now - pf > 1800000 ? "crit" : "warn", "gw", tf("li_gw_fail", [tc("gwerr_", r.pull_error || "unreachable"), ago(pf, now)])]); }
        else if (pk && now - pk < 600000) { out.push(["ok", "gw", tf("li_gw_ok", [ago(pk, now), typeof r.gateway_version === "string" ? r.gateway_version : "-"])]); }
        else { out.push(["warn", "gw", tf("li_gw_old", [ago(pk, now)])]); }
        if (!configured) { out.push(["off", "push", t("li_not_configured")]); }
        else if (ps) { out.push([now - ps > 1800000 ? "crit" : "warn", "push", tf("li_push_fail", [String(r.push_error || ""), ago(ps, now)])]); }
        else if (r.hold) { out.push(["crit", "push", t("li_push_held")]); }
        else if (po && now - po < 6 * 3600000) { out.push(["ok", "push", tf("li_push_ok", [ago(po, now)])]); }
        else { out.push(["warn", "push", tf("li_push_old", [ago(po, now)])]); }
        var lag = num(r.pull_lag_ms);
        if (!pk) { out.push(["off", "lag", t("li_lag_none")]); }
        else { out.push([lag > 900000 ? "warn" : "ok", "lag", tf("li_lag", [Math.round(lag / 60000)])]); }
        if (!h) { out.push(["off", "cert", t("li_cert_none")]); }
        else {
            var sec = Math.floor(now / 1000), worst = null, keys = ["ldaps_not_after", "push_not_after"], i, na, days;
            for (i = 0; i < keys.length; i++) {
                na = num(h[keys[i]]);
                if (!na) { continue; }
                days = Math.floor((na - sec) / 86400);
                if (!worst || days < worst[1]) { worst = [keys[i], days]; }
            }
            if (!worst) { out.push(["off", "cert", t("li_cert_none")]); }
            else {
                var lbl = worst[0] === "ldaps_not_after" && h.ldaps_source === "zimbra" ? t("cert_ldaps_zimbra") : t("cert_" + worst[0]);
                out.push([worst[1] < 0 ? "crit" : worst[1] < 21 ? "warn" : "ok", "cert", tf(worst[1] < 0 ? "li_cert_expired" : "li_cert_days", [lbl, worst[1]])]);
            }
        }
        return out;
    }

    Page.prototype.renderOverview = function (st, r, sst, sr) {
        var self = this, pane = this.panes.overview, now = new Date().getTime(), i, k;
        pane.textContent = "";
        pane.appendChild(el("div", { cls: "jtdir-filter" }, [btn(t("refresh"), function () { self.loadOverview(); }),
            el("span", { cls: "jtdir-hint0", text: tf("ov_hint", [stamp(now)]) })]));
        if (st !== 200) { pane.appendChild(el("div", { cls: "jtdir-msg jtdir-err", text: errText(st, r) })); return; }
        this.status = r;
        r.vals = this.data.values;
        if (r.push_server === false) { pane.appendChild(el("div", { cls: "jtdir-msg jtdir-warn", text: tf("ov_not_push", [this.data.values.push_server || "-"]) })); }
        var h = r.health && typeof r.health === "object" ? r.health : {}, c = r.creds && typeof r.creds === "object" ? r.creds : {};
        var alerts = isArr(r.alerts) ? r.alerts : [];
        // today's totals: local midnight to now, from the hourly statistics
        var midnight = new Date(now), sum = {};
        midnight.setHours(0, 0, 0, 0);
        var ser = sst === 200 && isArr(sr.series) ? sr.series : [];
        for (i = 0; i < ser.length; i++) {
            if (ser[i] && typeof ser[i].t === "number" && ser[i].t * 1000 >= midnight.getTime() && ser[i].c) { addCounters(sum, ser[i].c); }
        }
        var blocks = isArr(h.blocks) ? h.blocks.length : 0;
        var tiles = el("div", { cls: "jtdir-tiles" }, [
            tile(t("ti_creds"), fmtNum(num(c.active)), tf("ti_creds_sub", [fmtNum(num(c.users)), fmtNum(num(c.expiring))])),
            tile(t("ti_auth_ok"), sst === 200 ? fmtNum(num(sum.auth_ok)) : "-", t("ti_today")),
            tile(t("ti_auth_fail"), sst === 200 ? fmtNum(num(sum.auth_fail)) : "-", t("ti_today")),
            tile(t("ti_search"), sst === 200 ? fmtNum(num(sum.search)) : "-", tf("ti_search_sub", [fmtNum(num(sum.search_entries))])),
            tile(t("ti_blocked"), r.health ? fmtNum(blocks) : "-", t("ti_blocked_sub")),
            tile(t("ti_alerts"), fmtNum(alerts.length), alerts.length ? t("ti_alerts_sub") : t("ti_alerts_none"), alerts.length ? "alert" : ""),
            tile(t("ti_entries"), r.health ? fmtNum(num(h.entries)) : fmtNum(num(r.snap_count)), tf("ti_entries_sub", [r.health ? fmtNum(num(h.ous)) : "-"])),
            tile(t("ti_push"), r.push_ok_at ? ago(num(r.push_ok_at), now) : t("never"), r.push_ok_at ? stamp(r.push_ok_at) : ""),
            tile(t("ti_pull"), r.pull_ok_at ? ago(num(r.pull_ok_at), now) : t("never"), r.pull_ok_at ? stamp(r.pull_ok_at) : "")
        ]);
        pane.appendChild(el("h2", { text: t("ov_numbers") }));
        pane.appendChild(tiles);
        if (sst !== 200) { pane.appendChild(el("div", { cls: "jtdir-msg jtdir-warn", text: t("ov_stats_err") + " " + errText(sst, sr) })); }
        pane.appendChild(el("h2", { text: t("ov_lights") }));
        var ls = lights(r, now), ul = el("ul", { cls: "jtdir-lights" });
        for (i = 0; i < ls.length; i++) { ul.appendChild(light(ls[i][0], t("ln_" + ls[i][1]), ls[i][2])); }
        pane.appendChild(ul);
        pane.appendChild(el("h2", { text: t("ov_alerts") }));
        if (r.hold && typeof r.hold === "object") { pane.appendChild(this.holdBox(r.hold)); }
        if (!alerts.length) { pane.appendChild(el("div", { cls: "jtdir-muted", text: t("al_none") })); }
        else {
            var list = el("ul", { cls: "jtdir-alerts" });
            for (i = 0; i < alerts.length; i++) {
                var a = alerts[i] || {}, lv = a.level === "crit" ? "crit" : "warn";
                list.appendChild(el("li", { cls: "jtdir-alert jtdir-alert-" + lv }, [
                    el("span", { cls: "jtdir-sym", "aria-hidden": "true", text: LIGHT_SYM[lv] }),
                    el("span", { cls: "jtdir-alert-lv", text: t("al_lv_" + lv) }),
                    el("span", { cls: "jtdir-alert-text", text: tc("al_", String(a.code || "")) }),
                    a.since ? el("span", { cls: "jtdir-muted", text: tf("al_since", [stamp(a.since)]) }) : null,
                    typeof a.detail === "string" && a.detail ? el("div", { cls: "jtdir-alert-detail", text: a.detail }) : null
                ]));
            }
            pane.appendChild(list);
        }
        pane.appendChild(hint(t("al_note")));
    };

    /* safety-valve hold: reason, counts, and an explicit two-step confirmation */
    Page.prototype.holdBox = function (hold) {
        var self = this, from = num(hold.from), to = num(hold.to);
        var box = el("div", { cls: "jtdir-hold" });
        var check = el("input", { type: "checkbox", id: "jtdir-hold-ok" });
        var go = btn(t("hold_go"), function () { self.confirmHold(hold, check, go, msg); }, "jtdir-danger");
        var msg = msgBox();
        go.disabled = true;
        check.addEventListener("change", function () { go.disabled = !check.checked; });
        box.appendChild(el("h3", { text: t("hold_title") }));
        box.appendChild(el("p", { text: tf("hold_text", [tc("hold_r_", String(hold.reason || "")), fmtNum(from), fmtNum(to), stamp(hold.at)]) }));
        box.appendChild(el("p", { cls: "jtdir-hold-counts", text: tf("hold_counts", [fmtNum(from), fmtNum(to), (to >= from ? "+" : "") + fmtNum(to - from)]) }));
        box.appendChild(hint(t("hold_hint")));
        box.appendChild(el("label", { cls: "jtdir-check", "for": "jtdir-hold-ok" }, [check, el("span", { text: t("hold_check") })]));
        box.appendChild(el("div", { cls: "jtdir-actions" }, [go, msg]));
        return box;
    };

    Page.prototype.confirmHold = function (hold, check, go, msg) {
        var self = this;
        if (!check.checked) { return; }
        if (!window.confirm(tf("hold_confirm", [fmtNum(num(hold.from)), fmtNum(num(hold.to))]))) { return; }
        go.disabled = true;
        setMsg(msg, t("working"));
        call({ action: "confirm", hash: String(hold.hash || "") }, function (st, r) {
            if (st === 200 && r.ok) { setMsg(msg, t("hold_done"), "ok"); setTimeout(function () { self.loadOverview(); }, 3000); }
            else if (st === 409) { setMsg(msg, t("hold_gone"), "err"); }
            else { setMsg(msg, errText(st, r), "err"); go.disabled = !check.checked; }
        });
    };

    /* ------------------------------------------------------------ charts */

    Page.prototype.loadCharts = function (range) {
        var self = this, pane = this.panes.charts;
        this.range = range;
        if (!this.chartHead) {
            this.chartHead = el("div", { cls: "jtdir-filter", role: "group" });
            this.chartBody = el("div", { cls: "jtdir-charts" });
            pane.appendChild(this.chartHead);
            pane.appendChild(this.chartBody);
            pane.appendChild(hint(t("ch_note")));
        }
        this.renderRangeBar();
        this.chartBody.className = "jtdir-charts jtdir-stale";
        if (!this.chartBody.firstChild) { this.chartBody.appendChild(el("div", { cls: "jtdir-loading", text: t("loading") })); }
        call({ action: "stats", range: range }, function (st, r) {
            if (range !== self.range) { return; }
            self.renderCharts(st, r, range);
        });
    };

    Page.prototype.renderRangeBar = function () {
        var self = this, i, b;
        this.chartHead.textContent = "";
        this.chartHead.appendChild(el("span", { cls: "jtdir-hint0", text: t("ch_range") }));
        for (i = 0; i < RANGES.length; i++) {
            b = btn(t("range_" + RANGES[i]), this.rangeFn(RANGES[i]), "jtdir-seg" + (RANGES[i] === this.range ? " jtdir-seg-on" : ""));
            b.setAttribute("aria-pressed", RANGES[i] === this.range ? "true" : "false");
            this.chartHead.appendChild(b);
        }
        this.chartHead.appendChild(btn(t("refresh"), function () { self.loadCharts(self.range); }));
    };
    Page.prototype.rangeFn = function (r) { var self = this; return function () { self.loadCharts(r); }; };

    Page.prototype.renderCharts = function (st, r, range) {
        var body = this.chartBody, i, w, ch;
        body.className = "jtdir-charts";
        body.textContent = "";
        if (st !== 200 || !(isArr(r.series))) { body.appendChild(el("div", { cls: "jtdir-msg jtdir-err", text: errText(st, r) })); return; }
        var data = buckets(range, r.series, new Date().getTime());
        this.charts = [];
        for (i = 0; i < CHARTS.length; i++) {
            ch = new Chart(CHARTS[i], data, range);
            this.charts.push(ch);
            body.appendChild(ch.box);
        }
        for (i = 0; i < this.charts.length; i++) {
            w = this.charts[i].plot.clientWidth || (this.panes.charts.clientWidth ? Math.min(900, this.panes.charts.clientWidth - 24) : 640);
            this.charts[i].draw(w);
        }
        if (range === "13m") { body.appendChild(hint(t("ch_13m_note"))); }
    };

    /* ------------------------------------------------------------ settings */

    Page.prototype.renderSettings = function () {
        var self = this, d = this.data, pane = this.panes.settings, s, i, f;
        pane.textContent = "";
        this.inputs = {};
        this.rows = {};
        pane.appendChild(hint(tf("cfg_rev", [num(d.values.rev)])));
        for (s = 0; s < FORM.length; s++) {
            var sec = el("section", { cls: "jtdir-section" }, [el("h2", { text: t("sec_" + FORM[s][0]) }), hint(t("sech_" + FORM[s][0]))]);
            for (i = 0; i < FORM[s][1].length; i++) {
                f = FORM[s][1][i];
                sec.appendChild(this.fieldRow(f, getPath(d.values, f[0])));
            }
            if (FORM[s][0] === "fields") { sec.appendChild(this.previewBlock()); }
            if (FORM[s][0] === "client") { this.certWarnHook(); }
            if (FORM[s][0] === "conn") { sec.appendChild(this.pairingBlock()); }
            pane.appendChild(sec);
        }
        this.saveMsg = msgBox();
        this.reloadBtn = btn(t("reload"), function () { self.load(); });
        this.reloadBtn.style.display = "none";
        pane.appendChild(el("div", { cls: "jtdir-actions jtdir-sticky" }, [
            btn(t("save"), function () { self.save(); }, "jtdir-primary"), this.reloadBtn, this.saveMsg
        ]));
    };

    /* the gateway runs on this host (mode B): its address is 127.0.0.1 or ::1 (Settings.localGateway) */
    function localGateway(url) {
        return /^https:\/\/(127\.0\.0\.1|\[::1\])(:[0-9]{1,5})?\/?$/i.test(String(url || "").replace(/^\s+|\s+$/g, ""));
    }

    /* Zimbra's certificate for a gateway on another host (mode A): a clear warning under the choice, kept up to date */
    Page.prototype.certWarnHook = function () {
        var self = this, sel = this.inputs.ldaps_cert, url = this.inputs.gateway_url, row = this.rows.ldaps_cert, box;
        if (!sel || !row) { return; }
        box = el("div", { cls: "jtdir-msg jtdir-warn", role: "note" });
        row.appendChild(box);
        function upd() {
            var remote = sel.value === "zimbra" && !localGateway(url ? url.value : self.data.values.gateway_url);
            box.textContent = remote ? t("warn_ldaps_cert_remote") : "";
            box.style.display = remote ? "" : "none";
        }
        sel.addEventListener("change", upd);
        if (url) { url.addEventListener("input", upd); url.addEventListener("change", upd); }
        upd();
    };

    Page.prototype.fieldRow = function (f, v) {
        var k = fkey(f[0]), ctl, i, id = "jtdir-f-" + k, args = f[1] === "num" ? [fmtNum(f[2]), fmtNum(f[3])] : [];
        switch (f[1]) {
            case "bool":
                ctl = el("input", { type: "checkbox", id: id });
                ctl.checked = v === true || (v === undefined && f[2] === true); // f[2]: the default when the value is missing
                this.inputs[f[0]] = ctl;
                this.rows[f[0]] = el("div", { cls: "jtdir-field jtdir-field-bool" }, [
                    el("label", { cls: "jtdir-check", "for": id }, [ctl, el("span", { text: t("f_" + k) })]),
                    el("div", { cls: "jtdir-fhint", text: tf("h_" + k, args) })]);
                return this.rows[f[0]];
            case "select":
                ctl = el("select", { id: id });
                if (typeof v === "string" && f[2].indexOf(v) < 0) {
                    var keep = el("option", { text: v });
                    keep.value = v;
                    keep.selected = true;
                    ctl.appendChild(keep);
                }
                for (i = 0; i < f[2].length; i++) {
                    var o = el("option", { value: f[2][i], text: t("o_" + k + "_" + f[2][i]) });
                    if (f[2][i] === v) { o.selected = true; }
                    ctl.appendChild(o);
                }
                break;
            case "list":
            case "groups":
                ctl = el("textarea", { id: id, rows: f[1] === "groups" ? "3" : "3", spellcheck: "false" });
                ctl.value = f[1] === "groups" ? groupsText(v) : (isArr(v) ? v.join("\n") : "");
                break;
            case "domains":
            case "cos":
            case "fields":
                ctl = this.pickList(f, v, id);
                break;
            default:
                ctl = el("input", { type: f[1] === "num" ? "number" : "text", id: id, spellcheck: "false", maxlength: "300" });
                if (f[1] === "num") { ctl.setAttribute("min", String(f[2])); ctl.setAttribute("max", String(f[3])); }
                ctl.value = v === null || v === undefined ? "" : String(v);
        }
        this.inputs[f[0]] = ctl;
        this.rows[f[0]] = el("div", { cls: "jtdir-field" }, [
            el("label", { "for": id, text: t("f_" + k) }), ctl, el("div", { cls: "jtdir-fhint", text: tf("h_" + k, args) })]);
        return this.rows[f[0]];
    };

    function groupsText(v) {
        var out = [], i;
        if (!(isArr(v))) { return ""; }
        for (i = 0; i < v.length; i++) { if (isArr(v[i])) { out.push(v[i].join(", ")); } }
        return out.join("\n");
    }

    /* checkbox lists: published domains (Zimbra's), excluded COS, published fields */
    Page.prototype.pickList = function (f, v, id) {
        var box = el("div", { cls: "jtdir-picks", id: id, role: "group" }), items = [], i, cur = isArr(v) ? v : [], known = {};
        if (f[1] === "domains") {
            var zd = isArr(this.data.zimbra_domains) ? this.data.zimbra_domains : [];
            for (i = 0; i < zd.length; i++) { items.push([String(zd[i]), String(zd[i]), ""]); known[zd[i]] = 1; }
            for (i = 0; i < cur.length; i++) { if (!known[cur[i]]) { items.push([String(cur[i]), String(cur[i]), t("not_on_zimbra")]); } }
        } else if (f[1] === "cos") {
            var cl = isArr(this.data.cos) ? this.data.cos : [];
            for (i = 0; i < cl.length; i++) { if (cl[i] && cl[i].id) { items.push([String(cl[i].id), String(cl[i].name || cl[i].id), ""]); known[cl[i].id] = 1; } }
            for (i = 0; i < cur.length; i++) { if (!known[cur[i]]) { items.push([String(cur[i]), String(cur[i]), t("cos_unknown")]); } }
        } else {
            for (i = 0; i < ALWAYS.length; i++) { items.push([ALWAYS[i], t("fd_" + ALWAYS[i]) + " (" + ALWAYS[i] + ")", t("fd_always"), true]); }
            for (i = 0; i < OPTIONAL.length; i++) {
                items.push([OPTIONAL[i], t("fd_" + OPTIONAL[i]) + " (" + OPTIONAL[i] + ")", OPTIONAL[i] === "mobile" ? t("fd_mobile_note") : ""]);
            }
        }
        if (!items.length) { box.appendChild(el("span", { cls: "jtdir-muted", text: t("none_found") })); }
        for (i = 0; i < items.length; i++) {
            var c = el("input", { type: "checkbox" });
            c.value = items[i][0];
            c.checked = items[i][3] === true || cur.indexOf(items[i][0]) >= 0;
            if (items[i][3] === true) { c.disabled = true; c.setAttribute("data-always", "1"); }
            box.appendChild(el("label", { cls: "jtdir-pick" }, [c, el("span", { text: items[i][1] }),
                items[i][2] ? el("span", { cls: "jtdir-muted", text: " " + items[i][2] }) : null]));
        }
        return box;
    };

    function pickedValues(box) {
        var out = [], l = box.getElementsByTagName("input"), i;
        for (i = 0; i < l.length; i++) { if (l[i].checked && !l[i].getAttribute("data-always")) { out.push(l[i].value); } }
        return out;
    }

    Page.prototype.markField = function (path, bad) {
        var r = this.rows[path];
        if (r) { r.className = r.className.replace(/ jtdir-bad/g, "") + (bad ? " jtdir-bad" : ""); }
    };

    /* the whole settings object (the server replaces it as a whole), or the first problem */
    Page.prototype.collect = function () {
        var out = JSON.parse(JSON.stringify(this.data.values)), s, i, f, r, c;
        for (s = 0; s < FORM.length; s++) {
            for (i = 0; i < FORM[s][1].length; i++) {
                f = FORM[s][1][i];
                c = this.inputs[f[0]];
                this.markField(f[0], false);
                if (f[1] === "bool") { r = { v: !!c.checked }; }
                else if (f[1] === "domains" || f[1] === "cos" || f[1] === "fields") { r = { v: pickedValues(c) }; }
                else if (f[1] === "groups") { r = checkGroups(c.value); }
                else { r = checkField(f, c.value); }
                if (r.err) {
                    return { error: tf(r.err, [t("f_" + fkey(f[0])), r.item || "", f[2], f[3]]), path: f[0], el: c };
                }
                setPath(out, f[0], r.v);
            }
        }
        // a tree from company and department publishes both fields, so both must be ticked (Settings.java checks it too)
        if (out.tree_source === "company_department" && (out.fields.indexOf("company") < 0 || out.fields.indexOf("department") < 0)) {
            return { error: t("v_tree_fields"), path: "tree_source", el: this.inputs.tree_source };
        }
        if (out.gateway_url && !out.gateway_pin) { return { error: t("v_pin_needed"), path: "gateway_pin", el: this.inputs.gateway_pin }; }
        return { values: out };
    };

    Page.prototype.save = function () {
        var self = this, c = this.collect();
        this.reloadBtn.style.display = "none";
        if (c.error) {
            setMsg(this.saveMsg, c.error, "err");
            this.markField(c.path, true);
            if (c.el && c.el.focus) { c.el.focus(); }
            return;
        }
        if (c.values.security.emergency && !this.data.values.security.emergency && !window.confirm(t("emergency_confirm"))) { return; }
        var old = this.data.values, risky = [];
        if (String(c.values.gateway_url || "") !== String(old.gateway_url || "") || String(c.values.gateway_pin || "") !== String(old.gateway_pin || "")) { risky.push(t("risky_gateway")); }
        if (String(c.values.import_allow || "") !== String(old.import_allow || "")) { risky.push(t("risky_import")); }
        if (String(c.values.push_server || "") !== String(old.push_server || "")) { risky.push(t("risky_push_server")); }
        if (c.values.ldaps_cert === "zimbra" && !localGateway(c.values.gateway_url) &&
                (old.ldaps_cert !== "zimbra" || localGateway(old.gateway_url)) && !window.confirm(t("warn_ldaps_cert_remote"))) { return; }
        if (risky.length && !window.confirm(tf("risky_confirm", [risky.join(", ")]))) { return; }
        setMsg(this.saveMsg, t("saving"));
        call({ action: "save", values: c.values, rev: num(this.data.values.rev) }, function (st, r) { self.saved(st, r); });
    };

    Page.prototype.saved = function (st, r) {
        var self = this, path;
        if (st === 200 && r.ok) {
            call({ action: "get" }, function (gs, g) {
                if (gs === 200 && g.values) { self.data = g; self.renderSettings(); }
                setMsg(self.saveMsg, tf("saved", [num(r.rev)]), "ok");
            });
            return;
        }
        if (st === 409 && r.error === "stale") {
            setMsg(this.saveMsg, t("err_stale"), "err");
            this.reloadBtn.style.display = "";
            return;
        }
        if (st === 400 && r.error === "invalid" && typeof r.field === "string") {
            path = this.pathOf(r.field);
            this.markField(path, true);
            if (path && this.inputs[path] && this.inputs[path].focus) { this.inputs[path].focus(); }
            setMsg(this.saveMsg, tf("v_server", [path ? t("f_" + fkey(path)) : r.field.replace(/[^A-Za-z0-9._]/g, "_")]), "err");
            return;
        }
        setMsg(this.saveMsg, errText(st, r), "err");
    };

    /* the server names the bad field by its own key (for nested ones: the inner key) */
    Page.prototype.pathOf = function (field) {
        var s, i, p;
        for (s = 0; s < FORM.length; s++) {
            for (i = 0; i < FORM[s][1].length; i++) {
                p = FORM[s][1][i][0];
                if (p === field || p.substring(p.indexOf(".") + 1) === field) { return p; }
            }
        }
        return null;
    };

    /* pairing values for "jt-zbr-dir-gw pair" on the gateway, with copy buttons, and the connection test */
    Page.prototype.pairingBlock = function () {
        var self = this, p = this.data.pairing && typeof this.data.pairing === "object" ? this.data.pairing : {};
        var box = el("div", { cls: "jtdir-pairing" }, [el("h3", { text: t("pair_title") }), hint(t("pair_hint"))]), i;
        if (p.error) { box.appendChild(el("div", { cls: "jtdir-msg jtdir-err", text: tc("pair_err_", String(p.error)) })); }
        var vals = [["sign_key", p.sign_key], ["client_pin", p.client_pin], ["command", p.command]];
        for (i = 0; i < vals.length; i++) {
            if (typeof vals[i][1] !== "string" || !vals[i][1]) { continue; }
            box.appendChild(this.copyRow(vals[i][0], vals[i][1]));
        }
        this.testMsg = msgBox();
        this.testOut = el("div", { cls: "jtdir-test" });
        box.appendChild(el("div", { cls: "jtdir-actions" }, [btn(t("test"), function () { self.test(); }), this.testMsg]));
        box.appendChild(hint(t("test_hint")));
        box.appendChild(this.testOut);
        return box;
    };

    Page.prototype.copyRow = function (k, v, label) {
        var id = "jtdir-pair-" + k, inp = el("input", { type: "text", id: id, readonly: "readonly", spellcheck: "false" }), msg = el("span", { cls: "jtdir-copied" });
        inp.value = v;
        var b = btn(t("copy"), function () {
            copyText(v, inp, function (ok) { msg.textContent = ok ? t("copied") : t("copy_failed"); });
        }, "jtdir-small");
        return el("div", { cls: "jtdir-field jtdir-copyrow" + (/^(command|adlinux|adwin)$/.test(k) ? " jtdir-cmd" : "") }, [
            el("label", { "for": id, text: label || t("pair_" + k) }), inp, b, msg]);
    };

    /* the values on the page (not saved) for preview / test; null after showing the problem next to the button */
    Page.prototype.formValues = function (msg) {
        var c = this.collect();
        if (c.error) {
            setMsg(msg, c.error, "err");
            this.markField(c.path, true);
            if (c.el && c.el.focus) { c.el.focus(); }
            return null;
        }
        return c.values;
    };

    /* a 400 for unsaved values names the field: mark it */
    Page.prototype.fieldError = function (st, r) {
        if (st === 400 && r.error === "invalid" && typeof r.field === "string") {
            var path = this.pathOf(r.field);
            this.markField(path, true);
            return tf("v_server", [path ? t("f_" + fkey(path)) : r.field.replace(/[^A-Za-z0-9._]/g, "_")]);
        }
        return errText(st, r);
    };

    /* connection test with the gateway address and pin on the page; the server stores nothing */
    Page.prototype.test = function () {
        var self = this, v;
        this.testOut.textContent = "";
        v = this.formValues(this.testMsg);
        if (!v) { return; }
        setMsg(this.testMsg, t("testing"));
        call({ action: "test", values: v }, function (st, r) {
            if (st !== 200) { setMsg(self.testMsg, self.fieldError(st, r), "err"); return; }
            var h = r.health && typeof r.health === "object" ? r.health : null, code = String(r.error || "unreachable");
            if (r.ok === true) {
                setMsg(self.testMsg, t("test_ok"), "ok");
                if (h) {
                    self.testOut.appendChild(el("div", { text: tf("test_detail", [String(h.version || "-"), num(h.proto), fmtNum(num(h.entries)),
                        typeof h.time === "number" ? Math.round(h.time - new Date().getTime() / 1000) : "-"]) }));
                }
            } else {
                setMsg(self.testMsg, tf("test_fail", [tc("gwerr_", code)]), "err");
                if (M.hasOwnProperty("gwfix_" + code)) { self.testOut.appendChild(el("div", { cls: "jtdir-fix", text: M["gwfix_" + code] })); }
            }
        });
    };

    Page.prototype.previewBlock = function () {
        var self = this;
        this.previewOut = el("div", { cls: "jtdir-preview" });
        return el("div", { cls: "jtdir-preview-box" }, [
            el("h3", { text: t("pv_title") }), hint(t("pv_hint")),
            btn(t("pv_show"), function () { self.preview(); }), this.previewOut]);
    };

    /* preview of the values on the page (also before saving) */
    Page.prototype.preview = function () {
        var self = this, out = this.previewOut, msg = msgBox(), v;
        out.textContent = "";
        out.appendChild(msg);
        v = this.formValues(msg);
        if (!v) { return; }
        out.appendChild(el("div", { cls: "jtdir-loading", text: t("loading") }));
        call({ action: "preview", values: v }, function (st, r) { self.renderPreview(st, r, v.fields); });
    };

    Page.prototype.renderPreview = function (st, r, saved) {
        var out = this.previewOut, i, k, cols = [], rows = [], e, a, v;
        out.textContent = "";
        if (st !== 200) { out.appendChild(el("div", { cls: "jtdir-msg jtdir-err", text: this.fieldError(st, r) })); return; }
        out.appendChild(el("p", { text: tf("pv_count", [fmtNum(num(r.count))]) }));
        if (num(r.signin) > 0) { out.appendChild(el("p", { cls: "jtdir-muted", text: tf("pv_signin", [fmtNum(num(r.signin))]) })); }
        var shown = ALWAYS.concat(isArr(saved) ? saved : []);
        for (k = 0; k < shown.length; k++) { cols.push({ text: t("fd_" + shown[k]) }); }
        var first = isArr(r.first) ? r.first : [];
        for (i = 0; i < first.length && i < 5; i++) {
            e = first[i] || {};
            a = e.attrs && typeof e.attrs === "object" ? e.attrs : {};
            var cells = [];
            for (k = 0; k < shown.length; k++) {
                v = shown[k] === "mail" ? e.mail : a[shown[k]];
                cells.push(isArr(v) ? v.join("; ") : v === undefined || v === null ? "" : String(v));
            }
            rows.push({ cells: cells });
        }
        if (rows.length) { out.appendChild(el("div", { cls: "jtdir-scroll" }, [table(cols, rows, "jtdir-compact")])); }
        else { out.appendChild(el("div", { cls: "jtdir-muted", text: t("pv_empty") })); }
        leftOut(out, r);
    };

    /* what is left out of the directory and why: excluded counts, refused addresses, look-alike names (preview, browse) */
    function leftOut(out, r) {
        var i, k, ex = r.excluded && typeof r.excluded === "object" ? r.excluded : {}, exRows = [], part;
        for (k in ex) { if (ex.hasOwnProperty(k)) { exRows.push({ cells: [tc("ex_", k), fmtNum(num(ex[k]))] }); } }
        part = el("div", { cls: "jtdir-left-part" });
        part.appendChild(el("h4", { text: t("pv_excluded") }));
        part.appendChild(exRows.length ? table([{ text: t("pv_reason") }, { text: t("pv_number"), num: true }], exRows, "jtdir-compact")
            : el("div", { cls: "jtdir-muted", text: t("pv_none") }));
        out.appendChild(part);
        var rej = isArr(r.rejected) ? r.rejected : [], rejRows = [];
        for (i = 0; i < rej.length && i < 200; i++) {
            var m = /^(.*): ([a-z_]+)$/.exec(String(rej[i]));
            rejRows.push({ cells: m ? [m[1], tc("rj_", m[2])] : [String(rej[i]), ""] });
        }
        part = el("div", { cls: "jtdir-left-part" });
        part.appendChild(el("h4", { text: t("pv_rejected") }));
        part.appendChild(rejRows.length ? table([{ text: t("pv_address") }, { text: t("pv_reason") }], rejRows, "jtdir-compact")
            : el("div", { cls: "jtdir-muted", text: t("pv_none") }));
        out.appendChild(part);
        var lk = isArr(r.lookalikes) ? r.lookalikes : [], lkRows = [];
        for (i = 0; i < lk.length && i < 100; i++) {
            if (isArr(lk[i])) { lkRows.push({ cells: [String(lk[i][0] || ""), String(lk[i][1] || "")] }); }
        }
        part = el("div", { cls: "jtdir-left-part" });
        part.appendChild(el("h4", { text: t("pv_lookalikes") }));
        part.appendChild(hint(t("pv_lookalikes_hint")));
        part.appendChild(lkRows.length ? table([{ text: t("pv_existing") }, { text: t("pv_new") }], lkRows, "jtdir-compact")
            : el("div", { cls: "jtdir-muted", text: t("pv_none") }));
        out.appendChild(part);
    }

    /* ------------------------------------------------------------ users and passwords */

    Page.prototype.loadCreds = function (q) {
        var self = this, pane = this.panes.users;
        this.credQ = q;
        if (!this.credForm) { this.buildCredForm(); }
        this.credOut.className = "jtdir-stale";
        call({ action: "creds", q: q }, function (st, r) { self.renderCreds(st, r); });
    };

    Page.prototype.buildCredForm = function () {
        var self = this, pane = this.panes.users;
        var q = el("input", { type: "search", spellcheck: "false", maxlength: "200", "aria-label": t("us_search") });
        q.setAttribute("placeholder", t("us_placeholder"));
        q.value = this.credQ || "";
        q.addEventListener("keydown", function (e) { if (e.keyCode === 13) { self.loadCreds(q.value.replace(/^\s+|\s+$/g, "")); } });
        this.credForm = el("div", { cls: "jtdir-filter" }, [el("label", { text: t("us_search") }), q,
            btn(t("search"), function () { self.loadCreds(q.value.replace(/^\s+|\s+$/g, "")); })]);
        this.credMsg = msgBox();
        this.credOut = el("div");
        this.revokedOut = el("div");
        var typed = el("input", { type: "text", spellcheck: "false", autocomplete: "off", "aria-label": t("ra_type") });
        var all = btn(t("ra_go"), function () { self.revokeEverything(typed, all, allMsg); }, "jtdir-danger");
        var allMsg = msgBox();
        all.disabled = true;
        typed.addEventListener("input", function () { all.disabled = typed.value !== "REVOKE ALL"; });
        typed.addEventListener("keyup", function () { all.disabled = typed.value !== "REVOKE ALL"; });
        pane.appendChild(this.credForm);
        pane.appendChild(hint(t("us_hint")));
        pane.appendChild(this.credMsg);
        pane.appendChild(this.credOut);
        pane.appendChild(el("h2", { text: t("us_revoked") }));
        pane.appendChild(this.revokedOut);
        pane.appendChild(el("section", { cls: "jtdir-section jtdir-dangerzone" }, [
            el("h2", { text: t("ra_title") }), hint(tf("ra_hint", ["REVOKE ALL"])),
            el("div", { cls: "jtdir-actions" }, [el("label", { text: t("ra_type") }), typed, all]), allMsg]));
    };

    Page.prototype.renderCreds = function (st, r) {
        var self = this, out = this.credOut, i, c, rows = [], now = new Date().getTime() / 1000;
        out.className = "";
        out.textContent = "";
        if (st !== 200) { out.appendChild(el("div", { cls: "jtdir-msg jtdir-err", text: errText(st, r) })); return; }
        var list = isArr(r.creds) ? r.creds.slice(0) : [];
        list.sort(function (a, b) { return String(a.mail || "") < String(b.mail || "") ? -1 : String(a.mail || "") > String(b.mail || "") ? 1 : num(b.created) - num(a.created); });
        out.appendChild(el("p", { cls: "jtdir-hint0", text: tf(this.credQ ? "us_count_q" : "us_count", [list.length, this.credQ]) }));
        for (i = 0; i < list.length && i < 500; i++) {
            c = list[i] || {};
            var exp = num(c.expires);
            rows.push({
                cls: exp && exp <= now ? "jtdir-row-muted" : "",
                cells: [String(c.mail || ""), String(c.device || ""), t(c.algo === "sha256" ? "m_generated" : "m_custom"), stampSec(c.created),
                    exp ? stampSec(exp) + (exp <= now ? " (" + t("expired") + ")" : "") : t("no_expiry"),
                    c.last_used ? stampSec(c.last_used) : t("never"), String(c.last_ip || c.created_ip || ""),
                    el("span", { cls: "jtdir-rowbtns" }, [
                        btn(t("revoke"), this.revokeFn({ id: String(c.id || "") }, tf("rv_one_confirm", [String(c.device || ""), String(c.mail || "")])), "jtdir-small jtdir-danger"),
                        btn(t("revoke_user"), this.revokeFn({ account: String(c.mail || "") }, tf("rv_user_confirm", [String(c.mail || "")])), "jtdir-small")])]
            });
        }
        if (rows.length) {
            out.appendChild(el("div", { cls: "jtdir-scroll" }, [table([{ text: t("us_account") }, { text: t("us_device") }, { text: t("us_method") },
                { text: t("us_created") }, { text: t("us_expires") }, { text: t("us_last") }, { text: t("us_ip") }, { text: "" }], rows)]));
            if (list.length > 500) { out.appendChild(hint(tf("us_more", [list.length - 500]))); }
        } else {
            out.appendChild(el("div", { cls: "jtdir-muted", text: t("us_none") }));
        }
        this.renderRevoked(isArr(r.revoked) ? r.revoked : []);
    };

    Page.prototype.renderRevoked = function (rv) {
        var out = this.revokedOut, i, rows = [], list = rv.slice(0);
        out.textContent = "";
        list.sort(function (a, b) { return num(b && b.revoked) - num(a && a.revoked); });
        for (i = 0; i < list.length && i < 100; i++) {
            var x = list[i] || {};
            rows.push({ cells: [stampSec(x.revoked), String(x.mail || ""), String(x.device || ""), String(x.by || ""), tc("rr_", String(x.reason || ""))] });
        }
        out.appendChild(rows.length ? table([{ text: t("us_when") }, { text: t("us_account") }, { text: t("us_device") }, { text: t("us_by") },
            { text: t("us_reason") }], rows, "jtdir-compact") : el("div", { cls: "jtdir-muted", text: t("us_revoked_none") }));
    };

    Page.prototype.revokeFn = function (body, question) {
        var self = this;
        return function () {
            if (!window.confirm(question)) { return; }
            body.action = "revoke";
            setMsg(self.credMsg, t("working"));
            call(body, function (st, r) {
                if (st === 200 && r.ok) { setMsg(self.credMsg, tf(r.pushed === false ? "rv_done_late" : "rv_done", [num(r.count)]), r.pushed === false ? "warn" : "ok"); }
                else { setMsg(self.credMsg, errText(st, r), "err"); }
                self.loadCreds(self.credQ || "");
            });
        };
    };

    Page.prototype.revokeEverything = function (typed, b, msg) {
        var self = this;
        if (typed.value !== "REVOKE ALL" || !window.confirm(t("ra_confirm"))) { return; }
        b.disabled = true;
        setMsg(msg, t("working"));
        call({ action: "revoke", all: true, confirm: "REVOKE ALL" }, function (st, r) {
            typed.value = "";
            if (st === 200 && r.ok) { setMsg(msg, tf(r.pushed === false ? "rv_done_late" : "rv_done", [num(r.count)]), r.pushed === false ? "warn" : "ok"); }
            else { setMsg(msg, errText(st, r), "err"); }
            self.loadCreds(self.credQ || "");
        });
    };

    /* ------------------------------------------------------------ browse the published directory (saved settings) */

    /*
     * The server builds the directory exactly as the push does and answers with the tree (flat list, parents first,
     * at most 3000 nodes), one page of entries (at most 100) and what was left out. Nothing here walks the tree
     * recursively: nodes are placed in one loop because a parent always comes before its children.
     */
    var BW_MAX_NODES = 3000, BW_MAX_DEPTH = 17, BW_MIN_Q = 2, BW_MAX_Q = 64;

    Page.prototype.loadBrowse = function (fresh) {
        var self = this;
        if (!this.bwBox) { this.buildBrowse(); }
        this.bwBox.className = "jtdir-bw-box jtdir-stale";
        setMsg(this.bwMsg, t("loading"));
        call({ action: "browse", tree: true, fresh: fresh === true, node: this.bw.node, q: this.bw.q, page: this.bw.page },
            function (st, r) { self.renderBrowse(st, r); });
    };

    Page.prototype.buildBrowse = function () {
        var self = this, pane = this.panes.browse;
        this.bw = { node: null, q: "", page: 0, sel: -1 };
        this.bwNodes = [];
        this.bwExp = {};
        this.bwQ = el("input", { type: "search", spellcheck: "false", maxlength: String(BW_MAX_Q), "aria-label": t("bw_q"), cls: "jtdir-bw-q" });
        this.bwQ.setAttribute("placeholder", t("bw_q_ph"));
        this.bwQ.addEventListener("keydown", function (e) { if (e.keyCode === 13) { self.browseSearch(); } });
        this.bwMsg = msgBox();
        this.bwInfo = el("div", { cls: "jtdir-bw-info" });
        this.bwTree = el("div", { cls: "jtdir-bw-tree" });
        this.bwList = el("div", { cls: "jtdir-bw-list" });
        /* the details column (wide screens) stays in view beside the list; on narrow screens the stylesheet hides it and
           the details open as a row right under the clicked name (bwInline) */
        this.bwDetail = el("div", { cls: "jtdir-bw-detail", id: "jtdir-bw-detail", role: "region", "aria-label": t("bw_d_region") });
        this.bwInline = null;
        this.bwOpen = -1;
        /* what is left out: one collapsed section under the summary lines, its counts in the heading */
        this.bwLeftSum = el("summary", { cls: "jtdir-bw-leftsum", text: t("bw_left") });
        this.bwLeftBody = el("div", { cls: "jtdir-bw-leftbody" });
        this.bwLeft = el("details", { cls: "jtdir-bw-left" }, [this.bwLeftSum, this.bwLeftBody]);
        this.bwBox = el("div", { cls: "jtdir-bw-box" }, [
            el("div", { cls: "jtdir-filter jtdir-wrapf" }, [btn(t("refresh"), function () { self.loadBrowse(true); }), this.bwQ,
                btn(t("search"), function () { self.browseSearch(); }), btn(t("bw_clear"), function () { self.browseClear(); })]),
            this.bwMsg, hint(t("bw_intro")), this.bwInfo, this.bwLeft,
            el("div", { cls: "jtdir-bw-cols" }, [el("div", { cls: "jtdir-bw-side" }, [el("h3", { text: t("bw_tree") }), this.bwTree]),
                el("div", { cls: "jtdir-bw-main" }, [this.bwList]), this.bwDetail])]);
        this.detailPick();
        /* Escape closes the open details (one listener on the box, which is replaced together with the pane) */
        this.bwBox.addEventListener("keydown", function (e) { if (e.keyCode === 27 && self.bwOpen >= 0) { self.closeDetail(); } });
        pane.appendChild(this.bwBox);
    };

    Page.prototype.renderBrowse = function (st, r) {
        this.bwBox.className = "jtdir-bw-box";
        if (st !== 200) {
            setMsg(this.bwMsg, st === 409 && r.error === "not_push_server" ? t("bw_not_push") : errText(st, r), "err");
            return;
        }
        setMsg(this.bwMsg, "");
        this.renderBwInfo(r);
        this.renderTree(isArr(r.nodes) ? r.nodes : [], r.nodes_cut === true);
        this.renderLeft(r);
        this.renderList(r.list && typeof r.list === "object" ? r.list : {});
    };

    /* the left-out section: the heading counts excluded entries, refused addresses and look-alike names; the
       <details> element is built once, so it stays open or closed across refreshes */
    Page.prototype.renderLeft = function (r) {
        var ex = r.excluded && typeof r.excluded === "object" ? r.excluded : {}, k, n = 0;
        for (k in ex) { if (ex.hasOwnProperty(k)) { n += num(ex[k]); } }
        this.bwLeftSum.textContent = tf("bw_left_sum", [fmtNum(n), fmtNum(isArr(r.rejected) ? r.rejected.length : 0),
            fmtNum(isArr(r.lookalikes) ? r.lookalikes.length : 0)]);
        this.bwLeftBody.textContent = "";
        leftOut(this.bwLeftBody, r);
    };

    /* where the data comes from, so the administrator sees why export data is or is not there */
    Page.prototype.renderBwInfo = function (r) {
        var out = this.bwInfo, src = r.source && typeof r.source === "object" ? r.source : {}, c = r.counts && typeof r.counts === "object" ? r.counts : {};
        var p = r.push && typeof r.push === "object" ? r.push : {}, sources = String(src.sources || ""), tree = String(src.tree_source || "");
        var doms = isArr(src.domains) ? src.domains : [], exps = isArr(r.exporters) ? r.exporters : [], i, e, rows = [], imported = 0;
        out.textContent = "";
        this.bwExp = {};
        out.appendChild(el("p", { cls: "jtdir-hint0", text: tf("bw_built", [stamp(num(r.built_at)), fmtNum(num(r.count))]) }));
        out.appendChild(el("p", { text: tf("bw_source", [tc("o_sources_", sources), tc("o_tree_source_", tree), doms.length ? doms.join(", ") : t("bw_no_domains")]) }));
        out.appendChild(el("p", { text: tf("bw_counts", [fmtNum(num(c.gal)), fmtNum(num(c.ad)), fmtNum(num(c.merged)), fmtNum(num(c.group))]) }));
        if (num(c.signin) > 0) { out.appendChild(el("p", { text: tf("bw_signin", [fmtNum(num(c.signin))]) })); }
        for (i = 0; i < exps.length && i < 1000; i++) {
            e = exps[i] && typeof exps[i] === "object" ? exps[i] : {};
            if (/^[0-9a-f]{16}$/.test(String(e.id))) { this.bwExp[String(e.id)] = e; }
            if (!e.revoked && num(e.last_import) > 0) { imported++; }
            rows.push({ cls: e.revoked ? "jtdir-row-muted" : "", cells: [String(e.name || ""), String(e.host || ""),
                e.last_import ? stamp(num(e.last_import)) : t("never"), fmtNum(num(e.last_people)), fmtNum(num(e.published)),
                e.revoked ? t("bw_exp_revoked") : t("ad_active")] });
        }
        if (!doms.length) { out.appendChild(el("div", { cls: "jtdir-msg jtdir-warn", text: t("bw_w_no_domains") })); }
        if (sources === "gal" && imported) { out.appendChild(el("div", { cls: "jtdir-msg jtdir-warn", text: t("bw_w_gal_only") })); }
        if (sources !== "gal" && !imported) { out.appendChild(el("div", { cls: "jtdir-msg jtdir-warn", text: t("bw_w_no_import") })); }
        if (sources !== "gal" && imported && tree !== "ad_ou") { out.appendChild(hint(tf("bw_w_tree", [tc("o_tree_source_", tree)]))); }
        if (p.hold && typeof p.hold === "object") { out.appendChild(el("div", { cls: "jtdir-msg jtdir-warn", text: t("bw_w_hold") })); }
        if (typeof p.push_error === "string" && p.push_error) { out.appendChild(el("div", { cls: "jtdir-msg jtdir-warn", text: tf("bw_w_push", [p.push_error]) })); }
        out.appendChild(p.same === true ? el("div", { cls: "jtdir-msg jtdir-ok", text: tf("bw_same", [fmtNum(num(p.snap_count))]) })
            : el("div", { cls: "jtdir-msg jtdir-warn", text: tf("bw_differs", [fmtNum(num(p.snap_count))]) }));
        if (rows.length) {
            out.appendChild(el("h3", { text: t("bw_exporters") }));
            out.appendChild(el("div", { cls: "jtdir-scroll" }, [table([{ text: t("ad_name") }, { text: t("ad_host") }, { text: t("ad_last") },
                { text: t("bw_exp_last_people"), num: true }, { text: t("bw_exp_published"), num: true }, { text: t("ad_state") }], rows, "jtdir-compact")]));
        }
    };

    /* the tree: one pass over the flat list (each parent comes before its children). Every level starts open; a tree the
       server had to cut (more than it sends) starts with only the domains open, as the upper levels are all it shows. */
    Page.prototype.renderTree = function (nodes, cut) {
        var box = this.bwTree, i, n, p, depth, item, kids, top = el("ul", { cls: "jtdir-bw-ul", role: "tree" });
        var openAll = !cut && nodes.length <= BW_MAX_NODES;
        box.textContent = "";
        this.bwNodes = [];
        this.bw.sel = -1;
        for (i = 0; i < nodes.length && i < BW_MAX_NODES; i++) {
            n = nodes[i] && typeof nodes[i] === "object" ? nodes[i] : {};
            p = typeof n.p === "number" && n.p >= -1 && n.p < i ? n.p : -2;
            if (p === -2 || (p >= 0 && !this.bwNodes[p])) { this.bwNodes.push(null); continue; }   /* malformed: skipped with its subtree */
            depth = p < 0 ? 0 : this.bwNodes[p].depth + 1;
            if (depth >= BW_MAX_DEPTH) { this.bwNodes.push(null); continue; }
            item = { name: String(n.n === undefined || n.n === null ? "" : n.n), p: p, depth: depth, c: num(n.c), d: num(n.d), ul: null };
            item.tog = el("button", { type: "button", cls: "jtdir-bw-tog", text: "", "aria-label": t("bw_toggle") });
            item.tog.style.visibility = "hidden";
            item.tog.addEventListener("click", this.toggleFn(i));
            item.btn = el("button", { type: "button", cls: "jtdir-bw-node", text: item.name + " (" + fmtNum(item.c) + ")" });
            item.btn.addEventListener("click", this.nodeFn(i));
            item.li = el("li", { role: "treeitem", "aria-selected": "false" }, [item.tog, item.btn]);
            this.bwNodes.push(item);
            if (p < 0) { top.appendChild(item.li); continue; }
            kids = this.bwNodes[p];
            if (!kids.ul) {
                kids.ul = el("ul", { cls: "jtdir-bw-ul", role: "group" });
                kids.li.appendChild(kids.ul);
                kids.tog.style.visibility = "";
                this.setOpen(kids, openAll || kids.depth === 0);
            }
            kids.ul.appendChild(item.li);
        }
        box.appendChild(top.firstChild ? top : el("div", { cls: "jtdir-muted", text: t("bw_empty") }));
        if (cut || nodes.length > BW_MAX_NODES) { box.appendChild(el("div", { cls: "jtdir-msg jtdir-warn", text: t("bw_tree_cut") })); }
        this.markSelected();
    };

    Page.prototype.setOpen = function (item, open) {
        item.ul.style.display = open ? "" : "none";
        item.tog.textContent = open ? "-" : "+";
        item.tog.setAttribute("aria-expanded", open ? "true" : "false");
        item.li.setAttribute("aria-expanded", open ? "true" : "false");
    };

    Page.prototype.toggleFn = function (i) {
        var self = this;
        return function () { var it = self.bwNodes[i]; if (it && it.ul) { self.setOpen(it, it.ul.style.display === "none"); } };
    };

    Page.prototype.nodeFn = function (i) {
        var self = this;
        return function () {
            self.bw.node = self.nodePath(i);
            self.bw.q = "";
            self.bw.page = 0;
            self.bwQ.value = "";
            self.listBrowse();
        };
    };

    /* domain and OU names from the top down to node i (a loop with a step limit, never recursion) */
    Page.prototype.nodePath = function (i) {
        var out = [], steps = 0;
        while (i >= 0 && this.bwNodes[i] && steps < BW_MAX_DEPTH) {
            out.unshift(this.bwNodes[i].name);
            i = this.bwNodes[i].p;
            steps++;
        }
        return out;
    };

    /* the tree node shown in the list (exact path match), or none for a search */
    Page.prototype.markSelected = function () {
        var i, it, path, want = this.bw.node && !this.bw.q ? this.bw.node.join("\n").toLowerCase() : null;
        this.bw.sel = -1;
        for (i = 0; i < this.bwNodes.length; i++) {
            it = this.bwNodes[i];
            if (!it) { continue; }
            path = want === null ? null : this.nodePath(i).join("\n").toLowerCase();
            it.btn.className = "jtdir-bw-node" + (path !== null && path === want ? " jtdir-bw-on" : "");
            it.li.setAttribute("aria-selected", path !== null && path === want ? "true" : "false");
            if (path !== null && path === want) { this.bw.sel = i; }
        }
        this.openTo(this.bw.sel);
    };

    /* opens the levels above node i so the selected node is visible (a loop with a step limit) */
    Page.prototype.openTo = function (i) {
        var it = i >= 0 ? this.bwNodes[i] : null, steps = 0;
        while (it && it.p >= 0 && steps < BW_MAX_DEPTH) {
            it = this.bwNodes[it.p];
            if (it && it.ul) { this.setOpen(it, true); }
            steps++;
        }
    };

    Page.prototype.listBrowse = function () {
        var self = this;
        this.bwList.className = "jtdir-bw-list jtdir-stale";
        this.markSelected();
        call({ action: "browse", node: this.bw.node, q: this.bw.q, page: this.bw.page }, function (st, r) {
            self.bwList.className = "jtdir-bw-list";
            if (st !== 200) { setMsg(self.bwMsg, st === 409 && r.error === "not_push_server" ? t("bw_not_push") : errText(st, r), "err"); return; }
            setMsg(self.bwMsg, "");
            self.renderList(r.list && typeof r.list === "object" ? r.list : {});
        });
    };

    Page.prototype.browseSearch = function () {
        var q = this.bwQ.value.replace(/^\s+|\s+$/g, "");
        if (!q) { this.browseClear(); return; }
        if (q.length < BW_MIN_Q) { setMsg(this.bwMsg, tf("bw_q_short", [BW_MIN_Q]), "err"); return; }
        if (q.length > BW_MAX_Q) { setMsg(this.bwMsg, tf("bw_q_long", [BW_MAX_Q]), "err"); return; }
        this.bw.q = q;
        this.bw.node = null;   /* a search covers the whole directory */
        this.bw.page = 0;
        this.listBrowse();
    };

    Page.prototype.browseClear = function () {
        this.bwQ.value = "";
        this.bw.q = "";
        this.bw.page = 0;
        this.listBrowse();
    };

    Page.prototype.pageFn = function (page) {
        var self = this;
        return function () { self.bw.page = page; self.listBrowse(); };
    };

    function entryName(e) {
        var a = e.attrs && typeof e.attrs === "object" ? e.attrs : {};
        if (isArr(a.displayName) && a.displayName.length) { return String(a.displayName[0]); }
        if (isArr(a.cn) && a.cn.length) { return String(a.cn[0]); }
        return String(e.mail || "");
    }

    /* one page of entries; the name opens every published value of that entry */
    Page.prototype.renderList = function (l) {
        var out = this.bwList, items = isArr(l.items) ? l.items : [], total = num(l.total), size = num(l.page_size) || 100;
        var page = num(l.page), cap = num(l.max_offset) || 10000, i, e, b, rows = [], head, tbl, body;
        out.textContent = "";
        this.bwItems = [];
        this.bwBtns = [];
        this.bwTrs = [];
        this.bwInline = null;
        this.bwOpen = -1;
        this.detailPick();
        if (this.bw.q) { head = tf("bw_found", [this.bw.q, fmtNum(total)]); }
        else if (this.bw.node && this.bw.node.length) { head = tf("bw_in_node", [this.bw.node.join(" > "), fmtNum(total)]); }
        else { head = tf("bw_all", [fmtNum(total)]); }
        out.appendChild(el("h3", { text: head }));
        for (i = 0; i < items.length && i < size && i < 1000; i++) {
            e = items[i] && typeof items[i] === "object" ? items[i] : {};
            this.bwItems.push(e);
            b = btn(entryName(e), this.detailFn(i), "jtdir-small jtdir-bw-name");
            b.setAttribute("aria-expanded", "false");
            this.bwBtns.push(b);
            rows.push({ cells: [b, String(e.mail || ""), this.srcText(e, false), isArr(e.path) ? e.path.join(" > ") : ""] });
        }
        if (rows.length) {
            tbl = table([{ text: t("bw_name") }, { text: t("fd_mail") }, { text: t("bw_src") }, { text: t("bw_path") }], rows, "jtdir-compact jtdir-bw-table");
            body = tbl.childNodes[tbl.childNodes.length - 1];   /* table(): thead, then tbody with one row per entry */
            for (i = 0; i < rows.length; i++) { this.bwTrs.push(body.childNodes[i]); }
            out.appendChild(el("div", { cls: "jtdir-scroll" }, [tbl]));
        } else {
            out.appendChild(el("div", { cls: "jtdir-muted", text: t("bw_none") }));
        }
        if (total > rows.length) {
            var from = page * size + 1, to = page * size + rows.length;
            var prev = btn(t("bw_prev"), this.pageFn(page - 1), "jtdir-small"), next = btn(t("bw_next"), this.pageFn(page + 1), "jtdir-small");
            prev.disabled = page <= 0;
            next.disabled = (page + 1) * size >= total || (page + 1) * size >= cap;
            out.appendChild(el("div", { cls: "jtdir-bw-pager" }, [prev, el("span", { text: tf("bw_range", [fmtNum(from), fmtNum(to), fmtNum(total)]) }), next]));
        }
        if (total > cap) { out.appendChild(el("div", { cls: "jtdir-msg jtdir-warn", text: tf("bw_capped", [fmtNum(cap)]) })); }
    };

    /* where an entry came from; long form with the export tool name and its last import */
    Page.prototype.srcText = function (e, full) {
        var src = String(e.src || ""), x = this.bwExp[String(e.exporter || "")], s = tc("bw_src_", src);
        if (full && x) { s += " - " + tf("bw_src_exporter", [String(x.name || ""), String(x.host || ""), x.last_import ? stamp(num(x.last_import)) : t("never")]); }
        else if (x && (src === "ad" || src === "merged")) { s += " (" + String(x.name || "") + ")"; }
        return s;
    };

    Page.prototype.detailFn = function (i) {
        var self = this;
        return function () { self.showDetail(i); };
    };

    /* the details column with nothing chosen yet */
    Page.prototype.detailPick = function () {
        this.bwDetail.textContent = "";
        this.bwDetail.className = "jtdir-bw-detail jtdir-bw-detail-none";
        this.bwDetail.appendChild(el("p", { cls: "jtdir-muted", text: t("bw_d_pick") }));
    };

    /* true when the stylesheet shows the details column (wide enough); otherwise the details open under the row */
    Page.prototype.detailSide = function () {
        var d;
        try { d = window.getComputedStyle(this.bwDetail, null).display; } catch (x) { d = ""; }
        return d !== "none";
    };

    /* shows entry i of the page: beside the list (wide) or as a row right under it (narrow); clicking an open entry
       again closes it. Only one inline row exists at a time, so nothing piles up. */
    Page.prototype.showDetail = function (i) {
        var e = this.bwItems[i], tr = this.bwTrs[i], k, box, side = this.detailSide();
        if (!e || !tr) { return; }
        if (this.bwInline && this.bwInline.parentNode) { this.bwInline.parentNode.removeChild(this.bwInline); }
        this.bwInline = null;
        var again = this.bwOpen === i;
        for (k = 0; k < this.bwTrs.length; k++) {
            this.bwTrs[k].className = "";
            this.bwBtns[k].setAttribute("aria-expanded", "false");
            this.bwBtns[k].removeAttribute("aria-controls");
        }
        if (again && !side) { this.bwOpen = -1; this.detailPick(); return; }
        this.bwOpen = i;
        tr.className = "jtdir-bw-sel";
        this.bwBtns[i].setAttribute("aria-expanded", "true");
        if (side) {
            box = this.bwDetail;
            box.className = "jtdir-bw-detail";
            this.bwBtns[i].setAttribute("aria-controls", "jtdir-bw-detail");
        } else {
            this.detailPick();
            box = el("div", { cls: "jtdir-bw-detail-in", id: "jtdir-bw-inline", role: "region", "aria-label": t("bw_d_region") });
            this.bwInline = el("tr", { cls: "jtdir-bw-xrow" }, [el("td", { colspan: "4" }, [box])]);
            if (tr.nextSibling) { tr.parentNode.insertBefore(this.bwInline, tr.nextSibling); } else { tr.parentNode.appendChild(this.bwInline); }
            this.bwBtns[i].setAttribute("aria-controls", "jtdir-bw-inline");
        }
        this.renderDetail(box, e, i);
    };

    /* closes the details and gives the focus back to the entry's name */
    Page.prototype.closeDetail = function () {
        var i = this.bwOpen, k;
        if (this.bwInline && this.bwInline.parentNode) { this.bwInline.parentNode.removeChild(this.bwInline); }
        this.bwInline = null;
        this.bwOpen = -1;
        for (k = 0; k < this.bwTrs.length; k++) {
            this.bwTrs[k].className = "";
            this.bwBtns[k].setAttribute("aria-expanded", "false");
            this.bwBtns[k].removeAttribute("aria-controls");
        }
        this.detailPick();
        if (i >= 0 && this.bwBtns[i]) { try { this.bwBtns[i].focus(); } catch (x) { /* (not focusable any more) */ } }
    };

    Page.prototype.renderDetail = function (out, e, n) {
        var self = this, a = e.attrs && typeof e.attrs === "object" ? e.attrs : {}, rows = [], keys = ALWAYS.concat(OPTIONAL), k, i;
        out.textContent = "";
        for (k in a) { if (a.hasOwnProperty(k) && keys.indexOf(k) < 0 && keys.length < 200) { keys.push(k); } }
        rows.push({ cells: [t("bw_d_src"), this.srcText(e, true)] });
        rows.push({ cells: [t("bw_d_type"), tc("bw_type_", String(e.type || ""))] });
        rows.push({ cells: [t("fd_mail"), String(e.mail || "")] });
        rows.push({ cells: [t("bw_d_uid"), e.uid ? String(e.uid) : t("bw_d_no_uid")] });
        for (i = 0; i < keys.length; i++) {
            k = keys[i];
            if (k !== "mail" && a.hasOwnProperty(k) && isArr(a[k])) { rows.push({ cells: [tc("fd_", k) + " (" + k + ")", a[k].join("; ")] }); }
        }
        rows.push({ cells: [t("bw_d_domain"), String(e.domain || "")] });
        rows.push({ cells: [t("bw_path"), isArr(e.path) && e.path.length ? e.path.join(" > ") : "-"] });
        rows.push({ cells: [t("bw_d_dn"), String(e.dn || "")] });
        rows.push({ cells: [t("bw_d_id"), String(e.id || "")] });
        var close = btn(t("bw_d_close"), function () { self.closeDetail(); }, "jtdir-small jtdir-bw-close");
        out.appendChild(el("div", { cls: "jtdir-bw-dhead" }, [el("h3", { text: tf("bw_detail", [entryName(e)]) }), close]));
        out.appendChild(table([{ text: t("hl_item") }, { text: t("hl_value") }], rows, "jtdir-compact jtdir-kv jtdir-bw-kv"));
        out.appendChild(hint(t("bw_d_hint")));
        out.setAttribute("data-entry", String(n));
    };

    /* ------------------------------------------------------------ directory export tools (SPEC 3.1.1) */

    Page.prototype.loadAd = function () {
        var self = this;
        if (!this.adBox) {
            this.adBox = el("div");
            this.panes.ad.appendChild(this.adBox);
        }
        this.adBox.className = "jtdir-stale";
        call({ action: "exporters" }, function (st, r) { self.renderAd(st, r); });
    };

    Page.prototype.renderAd = function (st, r) {
        var self = this, box = this.adBox, v = this.data.values, i, rows = [], e, list, allow = isArr(v.import_allow) ? v.import_allow : [];
        box.className = "";
        box.textContent = "";
        box.appendChild(el("div", { cls: "jtdir-filter" }, [btn(t("refresh"), function () { self.loadAd(); }),
            el("span", { cls: "jtdir-hint0", text: tf("ad_source", [tc("o_sources_", String(v.sources || "gal"))]) })]));
        box.appendChild(hint(t("ad_intro")));
        if (st !== 200) { box.appendChild(el("div", { cls: "jtdir-msg jtdir-err", text: errText(st, r) })); return; }
        if (!v.sources || v.sources === "gal") { box.appendChild(el("div", { cls: "jtdir-msg jtdir-warn", text: t("ad_off") })); }
        box.appendChild(allow.length ? hint(tf("ad_allow", [allow.join(", "), String(r.import_path || "")]))
            : el("div", { cls: "jtdir-msg jtdir-warn", text: t("ad_closed") }));
        if (r.ad_hold && typeof r.ad_hold === "object") { box.appendChild(this.adHoldBox(r.ad_hold)); }
        box.appendChild(el("h2", { text: t("ad_list") }));
        this.adMsg = msgBox();
        box.appendChild(this.adMsg);
        list = isArr(r.exporters) ? r.exporters : [];
        for (i = 0; i < list.length; i++) {
            e = list[i] || {};
            rows.push({ cls: e.revoked ? "jtdir-row-muted" : "", cells: [String(e.name || ""), String(e.host || ""), String(e.last_ip || e.ip || ""),
                isArr(e.domains) ? e.domains.join(", ") : "", stamp(e.enrolled), e.last_import ? stamp(e.last_import) : t("never"),
                fmtNum(num(e.last_people)), fmtNum(num(e.last_ous)),
                e.revoked ? tf("ad_revoked", [stamp(e.revoked_at), String(e.revoked_by || "")]) : t("ad_active"),
                !e.revoked && /^[0-9a-f]{16}$/.test(String(e.id)) ? btn(t("revoke"), this.exporterRevokeFn(String(e.id), String(e.name || ""), String(e.host || "")), "jtdir-small jtdir-danger") : ""] });
        }
        box.appendChild(rows.length ? el("div", { cls: "jtdir-scroll" }, [table([{ text: t("ad_name") }, { text: t("ad_host") }, { text: t("ad_ip") },
            { text: t("ad_domains") }, { text: t("ad_enrolled") }, { text: t("ad_last") }, { text: t("ad_people"), num: true }, { text: t("ad_ous"), num: true },
            { text: t("ad_state") }, { text: "" }], rows, "jtdir-compact jtdir-adlist")]) : el("div", { cls: "jtdir-muted", text: t("ad_none") }));
        box.appendChild(this.enrolBlock(r));
    };

    /* a new enrolment code: the domains this export tool may send, then the code once with the commands */
    Page.prototype.enrolBlock = function (r) {
        var self = this, v = this.data.values, doms = [], i, picks = el("div", { cls: "jtdir-picks", role: "group" }), out = el("div"), msg = msgBox();
        var all = (isArr(v.domains) ? v.domains : []).concat(isArr(v.extra_mail_domains) ? v.extra_mail_domains : []);
        for (i = 0; i < all.length; i++) { if (doms.indexOf(all[i]) < 0) { doms.push(all[i]); } }
        for (i = 0; i < doms.length; i++) {
            var c = el("input", { type: "checkbox" });
            c.value = String(doms[i]);
            picks.appendChild(el("label", { cls: "jtdir-pick" }, [c, el("span", { text: String(doms[i]) })]));
        }
        if (!doms.length) { picks.appendChild(el("span", { cls: "jtdir-muted", text: t("ad_no_domains") })); }
        var sec = el("section", { cls: "jtdir-section" }, [el("h2", { text: t("ad_new") }), hint(t("ad_new_hint"))]);
        if (r.code_expires) { sec.appendChild(hint(tf("ad_code_pending", [stamp(r.code_expires)]))); }
        sec.appendChild(el("div", { cls: "jtdir-field" }, [el("label", { text: t("ad_domains") }), picks, el("div", { cls: "jtdir-fhint", text: t("ad_domains_hint") })]));
        sec.appendChild(el("div", { cls: "jtdir-actions" }, [btn(t("ad_code"), function () { self.newCode(picks, out, msg); }, "jtdir-primary"), msg]));
        sec.appendChild(out);
        return sec;
    };

    Page.prototype.newCode = function (picks, out, msg) {
        var self = this, d = pickedValues(picks);
        out.textContent = "";
        if (!d.length) { setMsg(msg, t("ad_pick_domain"), "err"); return; }
        if (!window.confirm(tf("ad_code_confirm", [d.join(", ")]))) { return; }
        setMsg(msg, t("working"));
        call({ action: "exporter_code", domains: d }, function (st, r) {
            var code = String(r.code || "");
            if (st !== 200 || !/^[A-Z0-9-]{8,64}$/.test(code)) { setMsg(msg, self.fieldError(st, r), "err"); return; }
            setMsg(msg, tf("ad_code_done", [stamp(new Date().getTime() + num(r.expires_in) * 1000)]), "ok");
            out.appendChild(self.copyRow("adcode", code, t("ad_code_label")));
            out.appendChild(el("h3", { text: t("ad_linux") }));
            out.appendChild(self.copyRow("adlinux", "runuser -u jtzbrdirad -- /opt/jt-zbr-dir-adexport/bin/jt-zbr-dir-adexport enroll -c /etc/jt-zbr-dir-adexport/adexport.json",
                t("ad_cmd")));
            out.appendChild(hint(t("ad_linux_hint")));
            out.appendChild(el("h3", { text: t("ad_windows") }));
            out.appendChild(self.copyRow("adwin", "& 'C:\\ProgramData\\jt-zbr-dir-adexport\\jt-zbr-dir-adexport.ps1' -Enroll " + code, t("ad_cmd")));
            out.appendChild(hint(t("ad_windows_hint")));
            out.appendChild(el("div", { cls: "jtdir-msg jtdir-warn", text: t("ad_code_once") }));
        });
    };

    Page.prototype.exporterRevokeFn = function (id, name, host) {
        var self = this;
        return function () {
            if (!window.confirm(tf("ad_revoke_confirm", [name, host]))) { return; }
            setMsg(self.adMsg, t("working"));
            call({ action: "exporter_revoke", id: id }, function (st, r) {
                if (st === 200 && r.ok) { self.loadAd(); }
                else { setMsg(self.adMsg, errText(st, r), "err"); }
            });
        };
    };

    /* an AD import held by the safety valve: let this export tool's next import through after an explicit confirmation */
    Page.prototype.adHoldBox = function (hold) {
        var self = this, from = num(hold.from), to = num(hold.to), box = el("div", { cls: "jtdir-hold" }), msg = msgBox();
        var check = el("input", { type: "checkbox", id: "jtdir-adhold-ok" });
        var go = btn(t("ad_hold_go"), function () {
            if (!check.checked || !window.confirm(tf("ad_hold_confirm", [String(hold.exporter || ""), fmtNum(from), fmtNum(to)]))) { return; }
            go.disabled = true;
            setMsg(msg, t("working"));
            call({ action: "ad_accept_once", key: String(hold.key || ""), at: num(hold.at) }, function (st, r) {
                if (st === 200 && r.ok) { setMsg(msg, t("ad_hold_done"), "ok"); }
                else { setMsg(msg, st === 409 ? t("hold_gone") : errText(st, r), "err"); go.disabled = !check.checked; }
            });
        }, "jtdir-danger");
        go.disabled = true;
        check.addEventListener("change", function () { go.disabled = !check.checked; });
        box.appendChild(el("h3", { text: t("ad_hold_title") }));
        box.appendChild(el("p", { text: tf("ad_hold_text", [String(hold.exporter || ""), fmtNum(from), fmtNum(to), stamp(hold.at)]) }));
        box.appendChild(el("p", { cls: "jtdir-hold-counts", text: tf("hold_counts", [fmtNum(from), fmtNum(to), (to >= from ? "+" : "") + fmtNum(to - from)]) }));
        if (hold.accepted === true) {
            box.appendChild(el("div", { cls: "jtdir-msg jtdir-ok", text: t("ad_hold_accepted") }));
            return box;
        }
        box.appendChild(hint(t("ad_hold_hint")));
        box.appendChild(el("label", { cls: "jtdir-check", "for": "jtdir-adhold-ok" }, [check, el("span", { text: t("ad_hold_check") })]));
        box.appendChild(el("div", { cls: "jtdir-actions" }, [go, msg]));
        return box;
    };

    /* ------------------------------------------------------------ logs and gateway health */

    Page.prototype.loadLogs = function () {
        if (!this.logForm) { this.buildLogForm(); }
        this.loadEvents();
    };

    Page.prototype.loadHealthTab = function () {
        if (!this.healthOut) {
            this.healthOut = el("div");
            this.panes.health.appendChild(el("h2", { text: t("hl_title") }));
            this.panes.health.appendChild(this.healthOut);
        }
        this.loadHealth();
    };

    Page.prototype.buildLogForm = function () {
        var self = this, pane = this.panes.logs, i, k, days = [1, 7, 30, 90, 180];
        this.logDays = el("select", { "aria-label": t("lg_days") });
        for (i = 0; i < days.length; i++) {
            var o = el("option", { value: String(days[i]), text: tf("days", [days[i]]) });
            if (days[i] === 1) { o.selected = true; }
            this.logDays.appendChild(o);
        }
        this.logSet = el("select", { "aria-label": t("lg_set") });
        this.logSet.appendChild(el("option", { value: "", text: t("lgs_all") }));
        for (k in EVENT_SETS) { if (EVENT_SETS.hasOwnProperty(k)) { this.logSet.appendChild(el("option", { value: k, text: t("lgs_" + k) })); } }
        this.logQ = el("input", { type: "search", spellcheck: "false", maxlength: "200", "aria-label": t("lg_q") });
        this.logQ.setAttribute("placeholder", t("lg_q_ph"));
        this.logNames = el("input", { type: "text", spellcheck: "false", maxlength: "1000", "aria-label": t("lg_names") });
        this.logNames.setAttribute("placeholder", t("lg_names_ph"));
        var go = function () { self.loadEvents(); };
        this.logQ.addEventListener("keydown", function (e) { if (e.keyCode === 13) { go(); } });
        this.logNames.addEventListener("keydown", function (e) { if (e.keyCode === 13) { go(); } });
        this.logMsg = msgBox();
        this.logOut = el("div");
        this.logForm = true;
        pane.appendChild(el("div", { cls: "jtdir-filter jtdir-wrapf" }, [
            el("label", { text: t("lg_days") }), this.logDays, el("label", { text: t("lg_set") }), this.logSet,
            this.logQ, this.logNames, btn(t("search"), go), btn(t("csv"), function () { self.eventsCsv(); })]));
        pane.appendChild(hint(t("lg_hint")));
        pane.appendChild(this.logMsg);
        pane.appendChild(this.logOut);
    };

    /* the request for the current filter, or an error text */
    Page.prototype.eventQuery = function () {
        var names = [], set = this.logSet.value, extra = splitList(this.logNames.value), i;
        if (set && EVENT_SETS.hasOwnProperty(set)) { names = EVENT_SETS[set].slice(0); }
        for (i = 0; i < extra.length; i++) {
            if (!RX.name.test(extra[i])) { return { error: tf("v_event_name", [extra[i]]) }; }
            if (names.indexOf(extra[i]) < 0) { names.push(extra[i]); }
        }
        if (names.length > 50) { return { error: t("v_too_many") }; }
        return { body: { action: "events", days: parseInt(this.logDays.value, 10) || 1, q: this.logQ.value.replace(/^\s+|\s+$/g, "").substring(0, 200), names: names } };
    };

    Page.prototype.loadEvents = function () {
        var self = this, q = this.eventQuery();
        if (q.error) { setMsg(this.logMsg, q.error, "err"); return; }
        setMsg(this.logMsg, t("loading"));
        this.logOut.className = "jtdir-stale";
        call(q.body, function (st, r) { self.renderEvents(st, r); });
    };

    /* one event as table cells: time, source, severity, event, account, ip, details */
    function eventCells(e) {
        var f = e.f && typeof e.f === "object" ? e.f : {}, det = [], k;
        for (k in f) {
            if (f.hasOwnProperty(k) && k !== "account" && k !== "ip" && k !== "admin") { det.push(k + "=" + String(f[k])); }
        }
        return [stamp(e.ts), tc("src_", String(e.src || "")), String(e.sev || ""), String(e.event || ""),
            String(f.account || f.admin || ""), String(f.ip || ""), det.join(" ")];
    }

    Page.prototype.renderEvents = function (st, r) {
        var out = this.logOut, i, rows = [], list;
        out.className = "";
        out.textContent = "";
        if (st !== 200) { setMsg(this.logMsg, errText(st, r), "err"); this.eventRows = []; return; }
        list = isArr(r.events) ? r.events.slice(0) : [];
        list.sort(function (a, b) { return num(b && b.ts) - num(a && a.ts); });
        this.eventRows = [];
        for (i = 0; i < list.length; i++) {
            var c = eventCells(list[i] || {}), sev = /^(crit|err|warning|notice|info)$/.test(c[2]) ? c[2] : "info";
            this.eventRows.push(c);
            rows.push({ cls: "jtdir-sev-" + sev, cells: c });
        }
        if (r.partial === true) {
            // The scan's time budget ran out: older days were not searched (never shown as a complete result).
            var od = String(r.oldest_day || "").replace(/[^0-9]/g, "").substring(0, 8);
            setMsg(this.logMsg, tf("lg_count_partial", [list.length, od.length === 8 ? od.substring(0, 4) + "-" + od.substring(4, 6) + "-" + od.substring(6, 8) : "?"]), "warn");
        } else {
            setMsg(this.logMsg, tf(r.truncated === true ? "lg_count_max" : "lg_count", [list.length]), r.truncated === true ? "warn" : "");
        }
        if (!rows.length) { out.appendChild(el("div", { cls: "jtdir-muted", text: t("lg_none") })); return; }
        out.appendChild(el("div", { cls: "jtdir-scroll jtdir-logs" }, [table(this.eventCols(), rows, "jtdir-compact jtdir-events")]));
    };

    Page.prototype.eventCols = function () {
        return [{ text: t("lg_time") }, { text: t("lg_src") }, { text: t("lg_sev"), cls: "jtdir-sev" }, { text: t("lg_event"), cls: "jtdir-mono" },
            { text: t("lg_account") }, { text: t("lg_ip") }, { text: t("lg_detail"), cls: "jtdir-wrap" }];
    };

    Page.prototype.eventsCsv = function () {
        var cols = this.eventCols(), head = [], i;
        if (!this.eventRows || !this.eventRows.length) { setMsg(this.logMsg, t("lg_none"), "warn"); return; }
        for (i = 0; i < cols.length; i++) { head.push(cols[i].text); }
        download("jt-zbr-dir-events-" + fileStamp() + ".csv", csvText(head, this.eventRows));
    };

    Page.prototype.loadHealth = function () {
        var self = this;
        this.healthOut.className = "jtdir-stale";
        call({ action: "status" }, function (st, r) { self.renderHealth(st, r); });
    };

    Page.prototype.renderHealth = function (st, r) {
        var self = this, out = this.healthOut, h, i, now = new Date().getTime();
        out.className = "";
        out.textContent = "";
        out.appendChild(el("div", { cls: "jtdir-filter" }, [btn(t("refresh"), function () { self.loadHealth(); })]));
        if (st !== 200) { out.appendChild(el("div", { cls: "jtdir-msg jtdir-err", text: errText(st, r) })); return; }
        h = r.health && typeof r.health === "object" ? r.health : null;
        if (!h) { out.appendChild(el("div", { cls: "jtdir-muted", text: t("hl_none") })); return; }
        var sec = Math.floor(now / 1000), lp = h.last_push && typeof h.last_push === "object" ? h.last_push : {}, lpText = [], k;
        for (k in lp) { if (lp.hasOwnProperty(k)) { lpText.push(k + " " + stampSec(num(lp[k]))); } }
        var rows = [
            [t("hl_version"), String(h.version || "-") + " (" + tf("hl_proto", [num(h.proto)]) + ")"],
            [t("hl_uptime"), duration(h.uptime_sec)],
            [t("hl_time"), stampSec(num(h.time)) + " (" + tf("hl_skew", [num(r.skew_sec)]) + ")"],
            [t("hl_conns"), fmtNum(num(h.conns))],
            [t("hl_entries"), tf("hl_entries_v", [fmtNum(num(h.entries)), fmtNum(num(h.ous)), fmtNum(num(h.creds))])],
            [t("hl_disk"), typeof h.disk_free_pct === "number" ? tf("hl_disk_v", [Math.round(h.disk_free_pct * 10) / 10]) : "-"],
            [t("hl_mem"), typeof h.mem_bytes === "number" ? tf("hl_mem_v", [fmtNum(Math.round(h.mem_bytes / 104857.6) / 10)]) : "-"],
            [h.ldaps_source === "zimbra" ? t("cert_ldaps_zimbra") : t("cert_ldaps_not_after"), certText(num(h.ldaps_not_after), sec)],
            [t("cert_push_not_after"), certText(num(h.push_not_after), sec)],
            [t("hl_emergency"), h.emergency ? t("yes") : t("no")],
            [t("hl_last_push"), lpText.length ? lpText.join(", ") : "-"],
            [t("hl_pull"), r.pull_ok_at ? stamp(r.pull_ok_at) + " (" + tf("hl_lag", [Math.round(num(r.pull_lag_ms) / 60000)]) + ")" : t("never")],
            [t("hl_suspended"), String(isArr(h.suspended) ? h.suspended.length : 0)]
        ], trs = [];
        for (i = 0; i < rows.length; i++) { trs.push({ cells: rows[i] }); }
        out.appendChild(table([{ text: t("hl_item") }, { text: t("hl_value") }], trs, "jtdir-compact jtdir-kv"));
        out.appendChild(this.certBlock(h, sec, r));
        out.appendChild(el("h3", { text: t("bl_title") }));
        this.blockMsg = msgBox();
        out.appendChild(this.blockMsg);
        var bl = isArr(h.blocks) ? h.blocks : [], brows = [];
        for (i = 0; i < bl.length; i++) {
            var b = bl[i] || {}, net = String(b.net || "");
            brows.push({ cells: [net, stampSec(num(b.until)), String(num(b.level)),
                RX.net.test(net) ? btn(t("unblock"), this.unblockFn(net), "jtdir-small") : ""] });
        }
        out.appendChild(brows.length ? table([{ text: t("bl_net") }, { text: t("bl_until") }, { text: t("bl_level"), num: true }, { text: "" }], brows, "jtdir-compact")
            : el("div", { cls: "jtdir-muted", text: t("bl_none") }));
    };

    /*
     * LDAPS certificate: the one in use (Zimbra's or the gateway's own, names, issuer, expiry, trusted or not), Zimbra's
     * certificate as found and "push now" (0.1.2); the gateway's request (CSR) to copy and the upload of the signed
     * certificate for the gateway's own key.
     */
    Page.prototype.certBlock = function (h, sec, r) {
        var self = this, z = r && r.zcert && typeof r.zcert === "object" ? r.zcert : {}, mode = r && r.ldaps_cert === "zimbra" ? "zimbra" : "gateway";
        var src = h.ldaps_source === "zimbra" ? "zimbra" : h.ldaps_source === "gateway" ? "gateway" : "";
        var box = el("div", { cls: "jtdir-pairing" }, [el("h3", { text: t("cert_title") })]);
        var sans = isArr(h.ldaps_sans) ? h.ldaps_sans.slice(0, 50).join(", ") : "", rows = [], trs = [], i;
        rows.push([t("cert_in_use"), src ? t("cert_src_" + src) : t("cert_src_unknown")]);
        if (src) {
            rows.push([t("cert_subject"), String(h.ldaps_subject || "-")]);
            rows.push([t("cert_sans"), sans || "-"]);
            rows.push([t("cert_issuer"), h.ldaps_self_signed === true ? t("cert_self_signed") : String(h.ldaps_issuer || "-")]);
            rows.push([t("cert_expiry"), certText(num(h.ldaps_not_after), sec)]);
            rows.push([t("cert_trusted"), h.ldaps_trusted === true ? t("cert_trusted_yes") : t("cert_trusted_no")]);
            if (typeof h.ldaps_sha256 === "string") { rows.push([t("cert_fp"), h.ldaps_sha256]); }
        } else {
            rows.push([t("cert_expiry"), certText(num(h.ldaps_not_after), sec)]);
        }
        rows.push([t("cert_choice"), t("o_ldaps_cert_" + mode)]);
        for (i = 0; i < rows.length; i++) { trs.push({ cells: rows[i] }); }
        box.appendChild(table([{ text: t("hl_item") }, { text: t("hl_value") }], trs, "jtdir-compact jtdir-kv"));
        if (!src) { box.appendChild(el("div", { cls: "jtdir-msg jtdir-warn", text: t("cert_gw_old") })); }
        if (mode === "zimbra") {
            if (r && r.gateway_local === false) { box.appendChild(el("div", { cls: "jtdir-msg jtdir-warn", text: t("warn_ldaps_cert_remote") })); }
            box.appendChild(this.zimbraCertBlock(z, h, r, sec));
        }
        if (src === "zimbra") {
            box.appendChild(hint(t("cert_own_kept")));
            return box;
        }
        if (typeof h.csr === "string" && /^-----BEGIN CERTIFICATE REQUEST-----/.test(h.csr)) {
            var csr = el("textarea", { id: "jtdir-csr", rows: "8", readonly: "readonly", spellcheck: "false", cls: "jtdir-pem" }), cm = el("span", { cls: "jtdir-copied" });
            csr.value = h.csr;
            box.appendChild(el("div", { cls: "jtdir-msg jtdir-warn", text: t("hl_csr") }));
            box.appendChild(el("label", { "for": "jtdir-csr", text: t("cert_csr") }));
            box.appendChild(csr);
            box.appendChild(el("div", {}, [btn(t("copy"), function () { copyText(h.csr, csr, function (ok) { cm.textContent = ok ? t("copied") : t("copy_failed"); }); }, "jtdir-small"), cm]));
        }
        var ta = el("textarea", { id: "jtdir-cert", rows: "8", spellcheck: "false", cls: "jtdir-pem" }), msg = msgBox();
        ta.setAttribute("placeholder", "-----BEGIN CERTIFICATE-----");
        box.appendChild(el("label", { "for": "jtdir-cert", text: t("cert_upload") }));
        box.appendChild(hint(t("cert_upload_hint")));
        box.appendChild(ta);
        box.appendChild(el("div", { cls: "jtdir-actions" }, [btn(t("cert_send"), function () { self.pushCert(ta, msg); }, "jtdir-primary"), msg]));
        return box;
    };

    /* Zimbra's certificate as the extension found it, the last push, and "push now" */
    Page.prototype.zimbraCertBlock = function (z, h, r, sec) {
        var self = this, out = el("div", { cls: "jtdir-zcert" }), st = String(z.status || ""), msg = msgBox(), rows = [], trs = [], i;
        out.appendChild(el("h4", { text: t("zc_title") }));
        if (st === "ok") {
            rows.push([t("zc_status"), t("zc_ok")]);
            rows.push([t("cert_subject"), String(z.subject || "-")]);
            rows.push([t("cert_sans"), isArr(z.sans) ? z.sans.slice(0, 50).join(", ") : "-"]);
            rows.push([t("cert_issuer"), String(z.issuer || "-")]);
            rows.push([t("cert_expiry"), certText(num(z.not_after), sec)]);
            rows.push([t("zc_chain"), tf(z.chain_complete === true ? "zc_chain_v" : "zc_chain_incomplete", [num(z.chain_length)])]);
        } else if (st === "self_signed") {
            rows.push([t("zc_status"), t("zc_self_signed")]);
        } else {
            rows.push([t("zc_status"), tf("zc_error", [tc("zce_", String(z.error || "invalid"))])]);
        }
        var p = String(r && r.zcert_push || "");
        if (p) { rows.push([t("zc_push"), tc("zcp_", p)]); }
        if (r && r.zcert_try && typeof r.zcert_try === "object" && r.zcert_try.local === true) {
            /* a check that needs the key failed here (nothing was sent) */
            rows.push([t("zc_key_check"), tf("zc_error", [tc("zce_", String(r.zcert_try.error || "invalid"))])]);
        } else if (r && r.zcert_try && typeof r.zcert_try === "object") {
            rows.push([t("zc_failed"), tf("zc_failed_v", [tc("gwerr_", String(r.zcert_try.error || "")), stamp(num(r.zcert_try.at))]) +
                (h.ldaps_zimbra_error ? " (" + tc("zce_", String(h.ldaps_zimbra_error)) + ")" : "")]);
        }
        for (i = 0; i < rows.length; i++) { trs.push({ cells: rows[i] }); }
        out.appendChild(table([{ text: t("hl_item") }, { text: t("hl_value") }], trs, "jtdir-compact jtdir-kv"));
        if (st === "self_signed") { out.appendChild(hint(t("zc_self_signed_hint"))); }
        out.appendChild(hint(t("zc_hint")));
        out.appendChild(el("div", { cls: "jtdir-actions" }, [btn(t("zc_push_now"), function () {
            setMsg(msg, t("working"));
            call({ action: "cert_sync" }, function (cs, cr) {
                if (cs === 200 && cr && typeof cr === "object") {
                    setMsg(msg, tc("zcp_", String(cr.cert_result || "")), cr.cert_result === "ok" ? "ok" : "warn");
                    setTimeout(function () { self.loadHealth(); }, 1500);
                } else { setMsg(msg, errText(cs, cr), "err"); }
            });
        }), msg]));
        return out;
    };

    Page.prototype.pushCert = function (ta, msg) {
        var self = this, pem = String(ta.value || "").replace(/^\s+|\s+$/g, "") + "\n";
        if (pem.indexOf("-----BEGIN CERTIFICATE-----") < 0 || pem.length > 65536) { setMsg(msg, t("err_cert"), "err"); return; }
        if (!window.confirm(t("cert_confirm"))) { return; }
        setMsg(msg, t("working"));
        call({ action: "push_cert", cert_pem: pem }, function (st, r) {
            if (st === 200 && r.ok) { setMsg(msg, t("cert_done"), "ok"); ta.value = ""; setTimeout(function () { self.loadHealth(); }, 3000); }
            else if (st === 502) { setMsg(msg, tf("cert_gw_err", [tc("gwerr_", String(r.error || ""))]), "err"); }
            else { setMsg(msg, errText(st, r), "err"); }
        });
    };

    function certText(na, sec) {
        if (!na) { return "-"; }
        var d = Math.floor((na - sec) / 86400);
        return stampSec(na) + " (" + (d < 0 ? t("cert_expired_short") : tf("cert_days_left", [d])) + ")";
    }

    Page.prototype.unblockFn = function (net) {
        var self = this;
        return function () {
            if (!window.confirm(tf("bl_confirm", [net]))) { return; }
            setMsg(self.blockMsg, t("working"));
            call({ action: "unblock", net: net }, function (st, r) {
                if (st === 200 && r.ok) { setMsg(self.blockMsg, tf("bl_done", [net]), "ok"); setTimeout(function () { self.loadHealth(); }, 1500); }
                else { setMsg(self.blockMsg, st === 502 ? tf("bl_gw_err", [tc("gwerr_", String(r.error || ""))]) : errText(st, r), "err"); }
            });
        };
    };

    /* ------------------------------------------------------------ admin console wiring (same as jt-zbr-pmg) */

    function JtZbrDirView(parent) {
        if (arguments.length === 0) { return; }
        ZaTabView.call(this, parent, "JtZbrDirView");
        this.setScrollStyle(Dwt.SCROLL);
        this._localXModel = new XModel({ items: [] });
        this._localXForm = new XForm({ items: [] }, this._localXModel, null, this);
        this._localXForm.setController(this);
        this._localXForm.draw();
        this._localXForm.setInstance({});
        this._drawn = true;
        var root = document.createElement("div");
        root.className = "jtdir-page";
        injectCss();
        this.getHtmlElement().appendChild(root);
        this.page = new Page(root);
    }
    JtZbrDirView.prototype = new ZaTabView();
    JtZbrDirView.prototype.constructor = JtZbrDirView;
    ZaTabView.XFormModifiers["JtZbrDirView"] = [];
    JtZbrDirView.prototype.getTabIcon = function () { return "Configure"; };
    JtZbrDirView.prototype.getTabTitle = function () { return "jt-zbr-dir"; };
    JtZbrDirView.prototype.getTitle = function () { return "jt-zbr-dir"; };

    function JtZbrDirController(appCtxt, container) {
        ZaController.call(this, appCtxt, container, "JtZbrDirController");
        this.tabConstructor = JtZbrDirView;
    }
    JtZbrDirController.prototype = new ZaController();
    JtZbrDirController.prototype.constructor = JtZbrDirController;
    ZaController.initToolbarMethods["JtZbrDirController"] = [];
    ZaController.setViewMethods["JtZbrDirController"] = [];
    JtZbrDirController.prototype.show = function () {
        if (!this._contentView) {
            var elements = {};
            this._contentView = new this.tabConstructor(this._container);
            elements[ZaAppViewMgr.C_APP_CONTENT] = this._contentView;
            ZaApp.getInstance().getAppViewMgr().createView(this.getContentViewId(), elements);
            this._UICreated = true;
            ZaApp.getInstance()._controllers[this.getContentViewId()] = this;
        } else {
            this._contentView.page.load();   // always show the stored state
        }
        ZaApp.getInstance().pushView(this.getContentViewId());
    };

    ZaZimbraAdmin._JT_ZBR_DIR_VIEW = ZaZimbraAdmin.VIEW_INDEX++;
    ZaApp.prototype.getJtZbrDirController = function () {
        if (this._controllers[ZaZimbraAdmin._JT_ZBR_DIR_VIEW] == null) {
            this._controllers[ZaZimbraAdmin._JT_ZBR_DIR_VIEW] = new JtZbrDirController(this._appCtxt, this._container);
        }
        return this._controllers[ZaZimbraAdmin._JT_ZBR_DIR_VIEW];
    };

    function treeListener() {
        var c = ZaApp.getInstance().getJtZbrDirController();
        if (ZaApp.getInstance().getCurrentController()) {
            ZaApp.getInstance().getCurrentController().switchToNextView(c, JtZbrDirController.prototype.show, []);
        } else {
            c.show();
        }
    }

    function treeModifier(tree) {
        if (!isGlobalAdmin()) { return; }   // the server enforces this too
        if (window.appNewUI === false) { return; }
        tree.addTreeItemData(new ZaTreeItemData({
            parent: ZaTree.getPathByArray([ZaMsg.OVP_home, ZaMsg.OVP_configure]),
            id: ZaId.getTreeItemId(ZaId.PANEL_APP, "adminHV", null, "JtZbrDirHV"),
            text: "jt-zbr-dir",
            mappingId: ZaZimbraAdmin._JT_ZBR_DIR_VIEW
        }));
        if (ZaOverviewPanelController.overviewTreeListeners) {
            ZaOverviewPanelController.overviewTreeListeners[ZaZimbraAdmin._JT_ZBR_DIR_VIEW] = treeListener;
        }
    }
    if (ZaOverviewPanelController.treeModifiers) {
        ZaOverviewPanelController.treeModifiers.push(treeModifier);
    }

    // offline tests (tests/admin/admin_xss_test.js) set this flag before loading the script to reach the page and the checks
    if (window.__jtZbrDirAdminTest) {
        window.__jtZbrDirAdminTest = { Page: Page, Chart: Chart, FORM: FORM, CHARTS: CHARTS, checkField: checkField, checkGroups: checkGroups,
            niceScale: niceScale, buckets: buckets, leftOut: leftOut, percentile: percentile, seriesValue: seriesValue, csvText: csvText, csvCell: csvCell, lights: lights, isDarkBg: isDarkBg,
            getPath: getPath, setPath: setPath };
    }
})();
}
