/*
 * jt-zbr-pmg: Proxmox Mail Gateway page in the Zimbra Administration Console (global administrators only).
 * Copyright (C) Jason Cheng. AGPL-3.0.
 *
 * Adds "jt-zbr-pmg" under Home > Configure. The page talks only to /service/extension/jt-zbr-pmg-admin on the admin
 * port (X-Zimbra-Csrf-Token + X-JtZbrPmg marker); the server re-checks that the caller is a global administrator and
 * validates every value again (the checks here only give quicker feedback).
 * Everything is inserted with textContent / value (never innerHTML): account names, sender addresses, host names and
 * values coming from PMG shown here can come from other people.
 * PMG's own security settings are shown read only: they are changed on PMG with the jt-zbr-pmg command.
 * ES3 syntax (Zimbra compiles admin zimlets on the server with an old parser), pure ASCII.
 */
if (window.ZaSettings && ZaSettings.EnabledZimlet && ZaSettings.EnabledZimlet["jt_zbr_pmg_admin"]) {
(function () {
    var M = window.jt_zbr_pmg_admin || {};
    var URL_ = "/service/extension/jt-zbr-pmg-admin";
    var VERSION = "__VERSION__";
    /* key, kind of check; the order of the form */
    var FIELDS = [
        ["pmg.api.url", "url", "/api/v1"], ["pmg.rest.url", "url", "/api2/json"], ["sso.baseUrl", "url", "/sso"],
        ["pmg.timeoutMs", "num", 1000, 60000], ["client.validityDays", "num", 30, 825], ["client.rotateDaysBefore", "num", 7, 180],
        ["pmg.relays", "hosts", true], ["zimbra.hosts", "hosts", false],
        ["zimbra.relays", "hosts", true], ["zimbra.amavisPorts", "ports"]
    ];
    var LOCAL = { "zimbra.relays": 1, "zimbra.amavisPorts": 1 };
    /* PMG settings shown read only, with the command that changes them on PMG */
    var PMG_CONF = ["api_allow", "sso_allow", "redirect_url", "rate_ticket", "rate_sso", "rate_refused", "rate_rotate", "rotate_overlap",
        "max_cert_days", "code_ttl", "user_lookup", "ldap_profiles", "domain_sync", "legacy_all_domains", "allowed_domains",
        "api_port", "sso_port"];
    var LEVELS = { ok: 1, warn: 1, fail: 1, info: 1 };

    function t(key) { return M.hasOwnProperty(key) ? M[key] : key; }
    function tf(key, args) {
        return t(key).replace(/\{(\d+)\}/g, function (m, i) { return args[i] !== undefined && args[i] !== null ? String(args[i]) : m; });
    }
    /* translated text for a code from the server, else the generic text with the code */
    function tc(prefix, code) {
        var k = prefix + code, m = /^http_(\d{3})$/.exec(String(code));
        if (!M.hasOwnProperty(k) && m && M.hasOwnProperty(prefix + "http")) { return M[prefix + "http"] + " (" + m[1] + ")"; }
        return M.hasOwnProperty(k) ? M[k] : String(code);
    }

    /* the Administration Console does not load zimlet CSS files: the style is embedded at build time */
    function injectCss() {
        if (document.getElementById("jtpmg-css")) { return; }
        var st = document.createElement("style");
        st.id = "jtpmg-css";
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
        x.setRequestHeader("X-JtZbrPmg", "1");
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
        var e = document.createElement(tag), k, i;
        if (attrs) {
            for (k in attrs) {
                if (!attrs.hasOwnProperty(k)) { continue; }
                if (k === "text") { e.textContent = attrs[k]; }
                else if (k === "cls") { e.className = attrs[k]; }
                else if (k === "on") { for (var ev in attrs.on) { if (attrs.on.hasOwnProperty(ev)) { e.addEventListener(ev, attrs.on[ev]); } } }
                else { e.setAttribute(k, attrs[k]); }
            }
        }
        kids = kids || [];
        for (i = 0; i < kids.length; i++) {
            if (kids[i]) { e.appendChild(typeof kids[i] === "string" ? document.createTextNode(kids[i]) : kids[i]); }
        }
        return e;
    }
    function field(label, ctl, hint) {
        return el("div", { cls: "jtpmg-field" }, [el("label", { text: label }), ctl, hint ? el("div", { cls: "jtpmg-hint", text: hint }) : null]);
    }
    function input(value, attrs) {
        var i = el("input", attrs || {});
        i.type = "text";
        i.value = value === null || value === undefined ? "" : String(value);
        return i;
    }
    function splitList(s) {
        var a = String(s || "").split(/[\s,;]+/), out = [], i;
        for (i = 0; i < a.length; i++) { if (a[i] && out.indexOf(a[i]) < 0) { out.push(a[i]); } }
        return out;
    }
    function pad(n) { return (n < 10 ? "0" : "") + n; }
    function stamp(ms) {
        var d = new Date(typeof ms === "number" ? ms : parseInt(ms, 10));
        if (!ms || isNaN(d.getTime())) { return "-"; }
        return d.getFullYear() + "-" + pad(d.getMonth() + 1) + "-" + pad(d.getDate()) + " " + pad(d.getHours()) + ":" + pad(d.getMinutes());
    }
    function day(ms) { return stamp(ms).slice(0, 10); }

    /* ------------------------------------------------------------ input checks (the server checks again) */

    function ipv4Ok(s) {
        var p = s.split("."), i;
        if (p.length !== 4) { return false; }
        for (i = 0; i < 4; i++) { if (!/^(0|[1-9]\d{0,2})$/.test(p[i]) || parseInt(p[i], 10) > 255) { return false; } }
        return true;
    }
    function ipv6Ok(s) {
        if (!/^[0-9a-f:.]{2,45}$/.test(s) || s.indexOf(":") < 0 || (s.match(/::/g) || []).length > 1) { return false; }
        var g = s.split(":");
        return g.length >= 3 && g.length <= 8;
    }
    /* DNS host name (also a single label, not all digits); IPv4 when ip */
    function hostOk(h, ip) {
        if (h.length > 253) { return false; }
        if (ipv4Ok(h)) { return !!ip; }
        if (/^[0-9.]+$/.test(h)) { return false; }
        var l = h.split("."), i;
        if (/^\d+$/.test(l[l.length - 1])) { return false; }
        for (i = 0; i < l.length; i++) { if (!/^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$/.test(l[i])) { return false; } }
        return true;
    }
    /* https://host[:port] + exactly the path PMG serves */
    function urlOk(u, path) {
        var m = /^https:\/\/([a-z0-9.-]{1,253})(?::(\d{1,5}))?(\/[a-z0-9\/]*)$/.exec(u);
        if (!m || !hostOk(m[1], true) || m[3] !== path) { return false; }
        return !m[2] || (!/^0/.test(m[2]) && parseInt(m[2], 10) >= 1 && parseInt(m[2], 10) <= 65535);
    }
    /* one value: the normalised text, or null when it is not valid */
    function checkValue(f, raw) {
        var v = String(raw || "").replace(/^\s+|\s+$/g, ""), i, l, out = [];
        if (f[1] === "url") {
            v = v.toLowerCase().replace(/\/+$/, "");
            return v.length <= 300 && urlOk(v, f[2]) ? v : null;
        }
        if (f[1] === "num") {
            if (!/^[1-9]\d{0,5}$/.test(v)) { return null; }
            return parseInt(v, 10) >= f[2] && parseInt(v, 10) <= f[3] ? String(parseInt(v, 10)) : null;
        }
        l = splitList(v.toLowerCase());
        if (l.length > 20) { return null; }
        for (i = 0; i < l.length; i++) {
            if (f[1] === "ports") {
                if (!/^[1-9]\d{0,4}$/.test(l[i]) || parseInt(l[i], 10) > 65535) { return null; }
            } else if (!hostOk(l[i], f[2]) && !(f[2] && ipv6Ok(l[i]))) {
                return null;
            }
            out.push(l[i]);
        }
        if (f[1] === "ports" && (out.length < 1 || out.length > 4)) { return null; }
        return out.join(",");
    }

    /* ------------------------------------------------------------ the page */

    function Page(root) {
        this.root = root;
        this.tab = "status";
        this.load();
    }

    Page.prototype.load = function () {
        var self = this;
        this.root.textContent = "";
        this.root.appendChild(el("div", { cls: "jtpmg-loading", text: t("loading") }));
        call({ action: "get" }, function (st, r) {
            if (st !== 200 || !r.values || typeof r.values !== "object") { self.fatal(errText(st, r)); return; }
            self.data = r;
            self.render();
        });
    };

    Page.prototype.fatal = function (text) {
        this.root.textContent = "";
        this.root.appendChild(el("div", { cls: "jtpmg-status jtpmg-err", text: text }));
    };

    Page.prototype.render = function () {
        var i, names = ["status", "settings", "activity", "anomalies"];
        this.root.textContent = "";
        this.root.appendChild(el("div", { cls: "jtpmg-head" }, [
            el("h1", { text: t("title") }),
            el("span", { cls: "jtpmg-ver", text: "jt-zbr-pmg v" + (typeof this.data.version === "string" ? this.data.version : VERSION) }),
            el("p", { cls: "jtpmg-intro", text: tf("intro", [this.data.server || ""]) })
        ]));
        this.panes = {};
        this.tabBtns = {};
        var bar = el("div", { cls: "jtpmg-tabs", role: "tablist" });
        for (i = 0; i < names.length; i++) {
            this.panes[names[i]] = el("div", { cls: "jtpmg-pane" });
            bar.appendChild(this.tabButton(names[i]));
        }
        this.root.appendChild(bar);
        for (i = 0; i < names.length; i++) { this.root.appendChild(this.panes[names[i]]); }
        this.renderSettings();
        this.loadAnomalyBadge();
        this.showTab(this.tab || "status");
    };

    Page.prototype.tabButton = function (k) {
        var self = this;
        this.tabBtns[k] = el("button", { type: "button", cls: "jtpmg-tab", role: "tab", text: t("tab_" + k), on: { click: function () { self.showTab(k); } } });
        return this.tabBtns[k];
    };

    Page.prototype.showTab = function (k) {
        this.tab = k;
        for (var n in this.panes) {
            if (!this.panes.hasOwnProperty(n)) { continue; }
            this.panes[n].style.display = n === k ? "" : "none";
            this.tabBtns[n].className = "jtpmg-tab" + (n === k ? " jtpmg-tab-on" : "");
            this.tabBtns[n].setAttribute("aria-selected", n === k ? "true" : "false");
        }
        if (k === "status") { this.loadStatus(); }
        else if (k === "activity") { this.loadActivity(); }
        else if (k === "anomalies") { this.loadAnomalies(this.anomalyDays || 7); }
    };

    /* ------------------------------------------------------------ status overview */

    Page.prototype.loadStatus = function () {
        var self = this, pane = this.panes.status;
        pane.textContent = "";
        pane.appendChild(el("div", { cls: "jtpmg-loading", text: t("st_loading") }));
        call({ action: "status" }, function (st, r) { self.renderStatus(st, r); });
    };

    /* text of one checklist item: ck_<id>_<level>[_<variant>] with its arguments, dates formatted */
    function itemText(it) {
        var a = it.args instanceof Array ? it.args.slice(0) : [], id = String(it.id || ""), lv = LEVELS[it.level] ? it.level : "info";
        var key = "ck_" + id + "_" + lv;
        if (id === "cert") { a[0] = day(a[0]); a[1] = day(a[1]); a[3] = a[3] ? stamp(a[3]) : t("never"); }
        if (id === "prev_key") { a[0] = stamp(a[0]); }
        if (id === "csp" && lv !== "ok") { a[1] = String(a[1]).replace("*", t("csp_global")); }
        if (id === "sync" && lv !== "fail") { a[2] = stamp(a[2]); }
        if (id === "sync" && lv === "fail" && M.hasOwnProperty(key + "_" + String(a[1]))) { key = key + "_" + String(a[1]); }
        if ((id === "api" || id === "rest" || id === "sso") && lv !== "ok") { a[1] = tc("code_", a[1]); }
        if ((id === "domains" && (a[0] === "legacy" || a[0] === "nolist")) || id === "header" || id === "tls") {
            if (M.hasOwnProperty(key + "_" + a[0])) { key = key + "_" + a[0]; }
            if (id === "tls") { a[0] = a[1]; a[1] = a[2]; }
        }
        return tf(key, a);
    }
    function itemFix(it) {
        var a = it.args instanceof Array ? it.args : [], id = String(it.id || "");
        var keys = ["fix_" + id + "_" + String(it.level) + "_" + String(a[0]), "fix_" + id + "_" + String(a[1]), "fix_" + id + "_" + String(it.level), "fix_" + id], i;
        for (i = 0; i < keys.length; i++) {
            if (M.hasOwnProperty(keys[i])) { return tf(keys[i], a); }
        }
        return "";
    }

    Page.prototype.renderStatus = function (st, r) {
        var self = this, pane = this.panes.status, i, k;
        pane.textContent = "";
        pane.appendChild(el("div", { cls: "jtpmg-filter" }, [
            el("button", { type: "button", text: t("refresh"), on: { click: function () { self.loadStatus(); } } }),
            el("span", { cls: "jtpmg-hint jtpmg-hint0", text: tf("st_hint", [r.server || this.data.server || ""]) })
        ]));
        if (st !== 200) { pane.appendChild(el("div", { cls: "jtpmg-err", text: errText(st, r) })); return; }
        var items = r.items instanceof Array ? r.items : [], bad = 0, warn = 0;
        var list = el("ul", { cls: "jtpmg-checks" });
        for (i = 0; i < items.length; i++) {
            var it = items[i] || {}, lv = LEVELS[it.level] ? it.level : "info";
            if (lv === "fail") { bad++; } else if (lv === "warn") { warn++; }
            var li = el("li", { cls: "jtpmg-ck jtpmg-ck-" + lv }, [
                el("span", { cls: "jtpmg-lv", text: t("lv_" + lv) }),
                el("span", { cls: "jtpmg-ck-text", text: itemText(it) })
            ]);
            var fix = lv === "ok" ? "" : itemFix(it);
            if (fix) { li.appendChild(el("div", { cls: "jtpmg-fix", text: fix })); }
            list.appendChild(li);
        }
        pane.appendChild(el("div", { cls: "jtpmg-summary jtpmg-" + (bad ? "err" : warn ? "warnc" : "ok"),
            text: bad ? tf("sum_bad", [bad, warn]) : warn ? tf("sum_warn", [warn]) : t("sum_ok") }));
        pane.appendChild(list);

        // PMG's own settings: read only
        var p = r.pmg && typeof r.pmg === "object" ? r.pmg : null;
        var box = el("div", { cls: "jtpmg-section" }, [el("h2", { text: t("pmg_title") }), el("p", { cls: "jtpmg-hint jtpmg-hint0", text: t("pmg_hint") })]);
        pane.appendChild(box);
        if (!p) { box.appendChild(el("div", { cls: "jtpmg-muted", text: t("pmg_none") })); return; }
        var conf = p.conf && typeof p.conf === "object" ? p.conf : {};
        var tb = el("tbody");
        for (i = 0; i < PMG_CONF.length; i++) {
            k = PMG_CONF[i];
            var v = conf.hasOwnProperty(k) ? String(conf[k]) : "";
            tb.appendChild(el("tr", {}, [el("td", { cls: "jtpmg-mono", text: k }), el("td", { cls: "jtpmg-wrap", text: v === "" ? t("pmg_empty") : v }),
                el("td", { cls: "jtpmg-wrap jtpmg-muted", text: tc("pmgcmd_", k) })]));
        }
        box.appendChild(el("table", { cls: "jtpmg-table" }, [el("thead", {}, [el("tr", {}, [el("th", { text: t("pmg_key") }), el("th", { text: t("pmg_value") }), el("th", { text: t("pmg_change") })])]), tb]));
        var name = typeof p.name === "string" ? p.name : "";
        var doms = p.domains instanceof Array ? p.domains : null;
        box.appendChild(field(t("pmg_domains"), el("span", { cls: "jtpmg-wrap", text: doms ? (doms.length ? doms.join(", ") : t("pmg_empty")) : t(p.noList === true ? "pmg_nolist" : "pmg_legacy") }),
            tf("pmg_domains_hint", [name])));
        box.appendChild(field(t("pmg_relay"), el("span", { text: String(typeof p.relayCount === "number" ? p.relayCount : "-") }), t("pmg_relay_hint")));
        var prof = p.ldapProfiles instanceof Array ? p.ldapProfiles : [];
        box.appendChild(field(t("pmg_ldap"), el("span", { text: prof.length ? prof.join(", ") : t("pmg_ldap_none") }), t("pmg_ldap_hint")));
        if (p.spam && typeof p.spam === "object") {
            var sp = [], s3 = ["mark", "quarantine", "block"];
            for (i = 0; i < s3.length; i++) { sp.push(t("spam_" + s3[i]) + " " + (typeof p.spam[s3[i]] === "number" ? p.spam[s3[i]] : "-")); }
            box.appendChild(field(t("pmg_spam"), el("span", { text: sp.join(", ") }), t("pmg_spam_hint")));
        }
        var keys = p.keys instanceof Array ? p.keys : [], ktb = el("tbody");
        for (i = 0; i < keys.length; i++) {
            var kk = keys[i] || {};
            ktb.appendChild(el("tr", {}, [el("td", { cls: "jtpmg-mono", text: String(kk.fp || "").slice(0, 16) }), el("td", { text: day(kk.notAfter) }),
                el("td", { text: kk.retire ? stamp(kk.retire) : "-" }), el("td", { text: kk.current ? t("yes") : "" })]));
        }
        box.appendChild(el("h3", { text: tf("pmg_keys", [name]) }));
        box.appendChild(el("table", { cls: "jtpmg-table" }, [el("thead", {}, [el("tr", {}, [el("th", { text: t("key_fp") }), el("th", { text: t("key_until") }),
            el("th", { text: t("key_retire") }), el("th", { text: t("key_current") })])]), ktb]));
        box.appendChild(el("p", { cls: "jtpmg-hint jtpmg-hint0", text: tf("pmg_keys_hint", [name]) }));
    };

    /* ------------------------------------------------------------ settings */

    Page.prototype.renderSettings = function () {
        var self = this, d = this.data, pane = this.panes.settings, i, f;
        pane.textContent = "";
        this.inputs = {};
        var c = d.console && typeof d.console === "object" ? d.console : null;
        if (!d.rejected) { pane.appendChild(el("p", { cls: "jtpmg-hint jtpmg-hint0", text: c ? tf("cfg_saved", [c.rev, c.by || "-", stamp(c.at)]) : t("cfg_never") })); }
        if (d.applied === false) { pane.appendChild(el("div", { cls: "jtpmg-warnc", text: t("cfg_pending") })); }
        if (d.rejected) { pane.appendChild(el("div", { cls: "jtpmg-err", text: tf(d.rejectedCode === "old" || d.rejectedCode === "malformed" ? "cfg_rejected_" + d.rejectedCode : "cfg_rejected", [String(d.rev)]) })); }
        if (d.consoleError) { pane.appendChild(el("div", { cls: "jtpmg-err", text: t("cfg_ldap_error") })); }
        var shared = el("div", { cls: "jtpmg-section" }, [el("h2", { text: t("cfg_shared") }),
            el("p", { cls: "jtpmg-hint jtpmg-hint0", text: tf("cfg_shared_hint", [(d.servers instanceof Array ? d.servers : []).join(", ")]) })]);
        var local = el("div", { cls: "jtpmg-section" }, [el("h2", { text: tf("cfg_local", [d.server || ""]) }),
            el("p", { cls: "jtpmg-hint jtpmg-hint0", text: t("cfg_local_hint") })]);
        for (i = 0; i < FIELDS.length; i++) {
            f = FIELDS[i];
            var v = d.values.hasOwnProperty(f[0]) ? d.values[f[0]] : "";
            this.inputs[f[0]] = input(v, { maxlength: 1000, spellcheck: "false" });
            var hint = tf("h_" + f[0], f[1] === "num" ? [f[2], f[3]] : []);
            (LOCAL[f[0]] ? local : shared).appendChild(field(t("f_" + f[0]) + " (" + f[0] + ")", this.inputs[f[0]], hint));
        }
        pane.appendChild(shared);
        pane.appendChild(local);
        pane.appendChild(el("div", { cls: "jtpmg-section" }, [el("h2", { text: t("cfg_pmgside") }), el("p", { cls: "jtpmg-hint jtpmg-hint0", text: t("cfg_pmgside_hint") })]));
        this.testEl = el("div", { cls: "jtpmg-test" });
        this.statusEl = el("div", { cls: "jtpmg-status" });
        this.forceBtn = el("button", { type: "button", cls: "jtpmg-danger", text: t("save_force"), on: { click: function () { self.save(true); } } });
        this.forceBtn.style.display = "none";
        pane.appendChild(el("div", { cls: "jtpmg-actions" }, [
            el("button", { type: "button", text: t("test"), on: { click: function () { self.test(); } } }),
            el("button", { type: "button", cls: "jtpmg-primary", text: t("save"), on: { click: function () { self.save(false); } } }),
            this.forceBtn, this.statusEl
        ]));
        pane.appendChild(this.testEl);
    };

    Page.prototype.status = function (msg, kind) {
        this.statusEl.textContent = msg || "";
        this.statusEl.className = "jtpmg-status" + (kind ? " jtpmg-" + kind : "");
    };

    Page.prototype.collect = function () {
        var out = {}, i, f, v;
        for (i = 0; i < FIELDS.length; i++) {
            f = FIELDS[i];
            v = checkValue(f, this.inputs[f[0]].value);
            if (v === null) { return { error: tf("v_bad", [t("f_" + f[0]), f[0]]), el: this.inputs[f[0]] }; }
            out[f[0]] = v;
        }
        if (parseInt(out["client.rotateDaysBefore"], 10) * 2 > parseInt(out["client.validityDays"], 10)) {
            return { error: t("v_rotate"), el: this.inputs["client.rotateDaysBefore"] };
        }
        return { values: out };
    };

    Page.prototype.showTest = function (r) {
        var box = this.testEl, parts = ["api", "rest", "sso"], i;
        box.textContent = "";
        if (!r || typeof r !== "object") { return; }
        for (i = 0; i < parts.length; i++) {
            var x = r[parts[i]] && typeof r[parts[i]] === "object" ? r[parts[i]] : { ok: false, code: "error" };
            var warnOnly = parts[i] === "sso";
            box.appendChild(el("div", { cls: x.ok ? "jtpmg-ok" : warnOnly ? "jtpmg-warnc" : "jtpmg-err",
                text: t("test_" + parts[i]) + t("colon") + (x.ok ? (x.code === "old_pmg" ? t("test_old") : t("test_ok")) : tc("code_", x.code || "error")) }));
        }
    };

    Page.prototype.test = function () {
        var self = this, c = this.collect();
        this.forceBtn.style.display = "none";
        if (c.error) { this.status(c.error, "err"); if (c.el && c.el.focus) { c.el.focus(); } return; }
        this.status(t("testing"));
        this.testEl.textContent = "";
        call({ action: "test", values: c.values }, function (st, r) {
            if (st === 200 && r.test) {
                self.showTest(r.test);
                self.status(r.ok ? t("test_passed") : t("test_failed"), r.ok ? "ok" : "err");
            } else {
                self.status(self.saveError(st, r), "err");
            }
        });
    };

    Page.prototype.saveError = function (st, r) {
        if (r && r.error === "invalid" && typeof r.field === "string") {
            var f = r.field.replace(/[^A-Za-z0-9.]/g, "_");
            if (f === "client.validityDays" && typeof r.max === "number") { return tf("v_validity_max", [r.max]); }
            return tf("v_bad", [t("f_" + f), f]);
        }
        return errText(st, r);
    };

    Page.prototype.save = function (force) {
        var self = this, c = this.collect();
        if (c.error) { this.status(c.error, "err"); if (c.el && c.el.focus) { c.el.focus(); } return; }
        if (force && !window.confirm(t("save_force_confirm"))) { return; }
        this.forceBtn.style.display = "none";
        this.status(t("saving"));
        var rev = this.data.console && typeof this.data.console.rev === "number" ? this.data.console.rev
            : (typeof this.data.rev === "number" ? this.data.rev : 0);
        call({ action: "save", values: c.values, rev: rev, force: !!force }, function (st, r) {
            if (st === 200 && r.saved === true && r.values) {
                self.data = r;
                self.renderSettings();
                self.showTest(r.test);
                var ch = r.changed instanceof Array ? r.changed : [];
                self.status(ch.length ? tf("saved", [ch.join(", ")]) : t("saved_nochange"), "ok");
            } else if (st === 200 && r.saved === false) {
                self.showTest(r.test);
                self.status(t("save_blocked"), "err");
                self.forceBtn.style.display = "";
            } else if (st === 409 && r.error === "stale") {
                self.status(t("err_stale"), "err");
            } else {
                self.status(self.saveError(st, r), "err");
            }
        });
    };

    /* ------------------------------------------------------------ recent activity */

    Page.prototype.loadActivity = function () {
        var self = this, pane = this.panes.activity;
        pane.textContent = "";
        pane.appendChild(el("div", { cls: "jtpmg-loading", text: t("loading") }));
        call({ action: "activity" }, function (st, r) { self.renderActivity(st, r); });
    };

    Page.prototype.renderActivity = function (st, r) {
        var self = this, pane = this.panes.activity, i, k;
        pane.textContent = "";
        pane.appendChild(el("div", { cls: "jtpmg-filter" }, [
            el("button", { type: "button", text: t("refresh"), on: { click: function () { self.loadActivity(); } } }),
            el("span", { cls: "jtpmg-hint jtpmg-hint0", text: tf("act_hint", [r.server || "", typeof r.keep === "number" ? r.keep : 200]) })
        ]));
        if (st !== 200) { pane.appendChild(el("div", { cls: "jtpmg-err", text: errText(st, r) })); return; }
        var list = r.entries instanceof Array ? r.entries : [];
        if (!list.length) { pane.appendChild(el("div", { cls: "jtpmg-muted", text: t("act_none") })); }
        else {
            var cols = ["act_time", "act_user", "act_action", "act_sender"], head = el("tr"), tb = el("tbody");
            for (i = 0; i < cols.length; i++) { head.appendChild(el("th", { text: t(cols[i]) })); }
            for (i = 0; i < list.length; i++) {
                var e = list[i] || {};
                var vals = [stamp(e.time), e.user || "-", e.action ? tc("act_a_", e.action) : "-", e.sender || "-"];
                var tr = el("tr");
                for (k = 0; k < vals.length; k++) { tr.appendChild(el("td", { cls: k === 3 ? "jtpmg-wrap" : "", text: String(vals[k]) })); }
                tb.appendChild(tr);
            }
            pane.appendChild(el("table", { cls: "jtpmg-table jtpmg-sessions" }, [el("thead", {}, [head]), tb]));
        }
        pane.appendChild(el("p", { cls: "jtpmg-hint jtpmg-hint0", text: t("act_note") }));
    };

    /* ------------------------------------------------------------ unusual use (same answer as jt-zbr-ai and jt-zbr-doc) */

    Page.prototype.loadAnomalyBadge = function () {
        var self = this;
        call({ action: "anomalies", days: 1 }, function (st, r) {
            var b = self.tabBtns.anomalies;
            b.textContent = t("tab_anomalies");
            if (st === 200 && typeof r.last24h === "number" && r.last24h > 0) {
                b.appendChild(el("span", { cls: "jtpmg-badge", text: String(r.last24h), title: t("an_badge") }));
            }
        });
    };

    Page.prototype.loadAnomalies = function (days) {
        var self = this, pane = this.panes.anomalies;
        this.anomalyDays = days;
        pane.textContent = "";
        pane.appendChild(el("div", { cls: "jtpmg-loading", text: t("loading") }));
        call({ action: "anomalies", days: days }, function (st, r) { self.renderAnomalies(st, r, days); });
    };

    Page.prototype.renderAnomalies = function (st, r, days) {
        var self = this, pane = this.panes.anomalies, i;
        pane.textContent = "";
        var sel = el("select", { on: { change: function () { self.loadAnomalies(parseInt(sel.value, 10)); } } });
        var choices = [1, 7, 30];
        for (i = 0; i < choices.length; i++) {
            var o = el("option", { value: String(choices[i]), text: tf("days", [choices[i]]) });
            if (choices[i] === days) { o.selected = true; }
            sel.appendChild(o);
        }
        pane.appendChild(el("div", { cls: "jtpmg-filter" }, [sel, el("span", { cls: "jtpmg-hint jtpmg-hint0", text: tf("an_hint", [r.server || ""]) })]));
        if (st !== 200) { pane.appendChild(el("div", { cls: "jtpmg-err", text: errText(st, r) })); return; }
        var list = r.entries instanceof Array ? r.entries : [];
        this.loadAnomalyBadge();
        if (!list.length) { pane.appendChild(el("div", { cls: "jtpmg-muted", text: t("an_none") })); return; }
        var cols = ["an_last", "an_sev", "an_type", "an_user", "an_ip", "an_count", "an_detail"];
        var head = el("tr");
        for (i = 0; i < cols.length; i++) { head.appendChild(el("th", { cls: cols[i] === "an_count" ? "jtpmg-num" : "", text: t(cols[i]) })); }
        var tb = el("tbody");
        for (i = 0; i < list.length; i++) {
            var e = list[i] || {};
            var sev = /^(high|warn|info)$/.test(e.severity) ? e.severity : "info";
            var vals = [stamp(e.last), tc("an_s_", sev), tc("an_t_", e.type || "-"), e.user || "-", e.ip || "-", String(e.count || 0), e.detail || ""];
            var tr = el("tr", { cls: "jtpmg-sev-" + sev });
            for (var k = 0; k < vals.length; k++) {
                tr.appendChild(el("td", { cls: k === 1 ? "jtpmg-sev" : k === 5 ? "jtpmg-num" : k === 6 ? "jtpmg-wrap" : "", text: String(vals[k]) }));
            }
            tb.appendChild(tr);
        }
        pane.appendChild(el("table", { cls: "jtpmg-table jtpmg-anomalies" }, [el("thead", {}, [head]), tb]));
        pane.appendChild(el("p", { cls: "jtpmg-hint jtpmg-hint0", text: t("an_note") }));
    };

    /* ------------------------------------------------------------ admin console wiring (same as jt-zbr-ai, jt-zbr-doc) */

    function JtZbrPmgView(parent) {
        if (arguments.length === 0) { return; }
        ZaTabView.call(this, parent, "JtZbrPmgView");
        this.setScrollStyle(Dwt.SCROLL);
        this._localXModel = new XModel({ items: [] });
        this._localXForm = new XForm({ items: [] }, this._localXModel, null, this);
        this._localXForm.setController(this);
        this._localXForm.draw();
        this._localXForm.setInstance({});
        this._drawn = true;
        var root = document.createElement("div");
        root.className = "jtpmg-page";
        injectCss();
        this.getHtmlElement().appendChild(root);
        this.page = new Page(root);
    }
    JtZbrPmgView.prototype = new ZaTabView();
    JtZbrPmgView.prototype.constructor = JtZbrPmgView;
    ZaTabView.XFormModifiers["JtZbrPmgView"] = [];
    JtZbrPmgView.prototype.getTabIcon = function () { return "Configure"; };
    JtZbrPmgView.prototype.getTabTitle = function () { return "jt-zbr-pmg"; };
    JtZbrPmgView.prototype.getTitle = function () { return "jt-zbr-pmg"; };

    function JtZbrPmgController(appCtxt, container) {
        ZaController.call(this, appCtxt, container, "JtZbrPmgController");
        this.tabConstructor = JtZbrPmgView;
    }
    JtZbrPmgController.prototype = new ZaController();
    JtZbrPmgController.prototype.constructor = JtZbrPmgController;
    ZaController.initToolbarMethods["JtZbrPmgController"] = [];
    ZaController.setViewMethods["JtZbrPmgController"] = [];
    JtZbrPmgController.prototype.show = function () {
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

    ZaZimbraAdmin._JT_ZBR_PMG_VIEW = ZaZimbraAdmin.VIEW_INDEX++;
    ZaApp.prototype.getJtZbrPmgController = function () {
        if (this._controllers[ZaZimbraAdmin._JT_ZBR_PMG_VIEW] == null) {
            this._controllers[ZaZimbraAdmin._JT_ZBR_PMG_VIEW] = new JtZbrPmgController(this._appCtxt, this._container);
        }
        return this._controllers[ZaZimbraAdmin._JT_ZBR_PMG_VIEW];
    };

    function treeListener() {
        var c = ZaApp.getInstance().getJtZbrPmgController();
        if (ZaApp.getInstance().getCurrentController()) {
            ZaApp.getInstance().getCurrentController().switchToNextView(c, JtZbrPmgController.prototype.show, []);
        } else {
            c.show();
        }
    }

    function treeModifier(tree) {
        if (!isGlobalAdmin()) { return; }   // the server enforces this too
        if (window.appNewUI === false) { return; }
        tree.addTreeItemData(new ZaTreeItemData({
            parent: ZaTree.getPathByArray([ZaMsg.OVP_home, ZaMsg.OVP_configure]),
            id: ZaId.getTreeItemId(ZaId.PANEL_APP, "adminHV", null, "JtZbrPmgHV"),
            text: "jt-zbr-pmg",
            mappingId: ZaZimbraAdmin._JT_ZBR_PMG_VIEW
        }));
        if (ZaOverviewPanelController.overviewTreeListeners) {
            ZaOverviewPanelController.overviewTreeListeners[ZaZimbraAdmin._JT_ZBR_PMG_VIEW] = treeListener;
        }
    }
    if (ZaOverviewPanelController.treeModifiers) {
        ZaOverviewPanelController.treeModifiers.push(treeModifier);
    }

    // offline tests (tests/admin_xss_test.js) set this flag before loading the script to reach the page and the checks
    if (window.__jtZbrPmgAdminTest) {
        window.__jtZbrPmgAdminTest = { Page: Page, urlOk: urlOk, hostOk: hostOk, checkValue: checkValue, FIELDS: FIELDS, itemText: itemText, itemFix: itemFix };
    }
})();
}
