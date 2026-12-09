/*
 * jt-zbr-doc: "Online documents" settings page in the Zimbra Administration Console (global administrators only).
 * Copyright (C) Jason Cheng. AGPL-3.0.
 *
 * Adds "jt-zbr-doc" under Home > Configure. The page talks only to /service/extension/jt-zbr-doc-admin on the admin
 * port (X-Zimbra-Csrf-Token + X-JtZbrDoc marker); the server re-checks that the caller is a global administrator and
 * validates every value again (the checks here only give quicker feedback).
 * Everything is inserted with textContent / value (never innerHTML): server names, URLs, file names and user names
 * shown here can come from other people.
 * ES3 syntax (Zimbra compiles admin zimlets on the server with an old parser), pure ASCII.
 */
if (window.ZaSettings && ZaSettings.EnabledZimlet && ZaSettings.EnabledZimlet["jt_zbr_doc_admin"]) {
(function () {
    var M = window.jt_zbr_doc_admin || {};
    var URL_ = "/service/extension/jt-zbr-doc-admin";
    var VERSION = "__VERSION__";
    var ID_RE = /^[a-z0-9][a-z0-9-]{0,19}$/;
    var EXT_RE = /^[a-z0-9]{1,10}$/;
    var MAX_SERVERS = 10;
    var LIMITS = { maxSizeMB: [1, 1024], tokenTtlMin: [5, 1440] };

    function t(key) { return M.hasOwnProperty(key) ? M[key] : key; }
    function tf(key, args) {
        return t(key).replace(/\{(\d+)\}/g, function (m, i) { return args[i] !== undefined && args[i] !== null ? String(args[i]) : m; });
    }
    /* translated text for a code from the server, else the code itself */
    function tc(prefix, code) {
        var k = prefix + code;
        return M.hasOwnProperty(k) ? M[k] : String(code);
    }

    /* the Administration Console does not load zimlet CSS files: the style is embedded at build time */
    function injectCss() {
        if (document.getElementById("jtdoc-css")) { return; }
        var st = document.createElement("style");
        st.id = "jtdoc-css";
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
        x.setRequestHeader("X-JtZbrDoc", "1");
        x.setRequestHeader("X-Zimbra-Csrf-Token", window.csrfToken || "");
        x.timeout = 30000;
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
        return el("div", { cls: "jtdoc-field" }, [el("label", { text: label }), ctl, hint ? el("div", { cls: "jtdoc-hint", text: hint }) : null]);
    }
    function input(type, value, attrs) {
        var i = el("input", attrs || {});
        i.type = type;
        if (type === "checkbox" || type === "radio") { i.checked = !!value; } else { i.value = value === null || value === undefined ? "" : String(value); }
        return i;
    }
    function select(options, value) {
        var s = el("select");
        for (var i = 0; i < options.length; i++) {
            var o = el("option", { value: options[i][0], text: options[i][1] });
            if (options[i][0] === value) { o.selected = true; }
            s.appendChild(o);
        }
        return s;
    }
    function splitList(s) {
        return String(s || "").split(/[\s,;]+/).map(function (x) { return x.trim(); }).filter(function (x) { return x; });
    }
    function pad(n) { return (n < 10 ? "0" : "") + n; }
    function stamp(ms) {
        var d = new Date(typeof ms === "number" ? ms : Date.parse(ms));
        if (isNaN(d.getTime())) { return "-"; }
        return d.getFullYear() + "-" + pad(d.getMonth() + 1) + "-" + pad(d.getDate()) + " " + pad(d.getHours()) + ":" + pad(d.getMinutes()) + ":" + pad(d.getSeconds());
    }

    /* ------------------------------------------------------------ input checks (the server checks again) */

    /* http(s)://host[:port][/path], no user name or password, no query, no fragment */
    /* noPath: origin only (Zimbra URL); httpsOnly: document server URLs (the server refuses http as well) */
    function urlOk(u, noPath, httpsOnly) {
        if (httpsOnly && !/^https:\/\//.test(u)) { return false; }
        var m = /^https?:\/\/(\[[0-9A-Fa-f:.]+\]|[A-Za-z0-9.-]+)(:\d{1,5})?(\/[^\s?#]*)?$/.exec(u);
        if (!m || /\.\./.test(m[1])) { return false; }
        if (m[2] && (parseInt(m[2].slice(1), 10) < 1 || parseInt(m[2].slice(1), 10) > 65535)) { return false; }
        return !(noPath && m[3] && m[3] !== "/");
    }
    function ipv4Ok(s) {
        var p = s.split(".");
        if (p.length !== 4) { return false; }
        for (var i = 0; i < 4; i++) { if (!/^\d{1,3}$/.test(p[i]) || parseInt(p[i], 10) > 255) { return false; } }
        return true;
    }
    function ipv6Ok(s) {
        if (!/^[0-9A-Fa-f:.]{2,45}$/.test(s) || s.indexOf(":") < 0 || (s.match(/::/g) || []).length > 1) { return false; }
        var groups = s.split(":");
        return groups.length <= 8 && groups.length >= 3;
    }
    /* IPv4 / IPv6 address with an optional /prefix */
    function cidrOk(s) {
        var m = /^([^\/]+)(?:\/(\d{1,3}))?$/.exec(s);
        if (!m) { return false; }
        if (ipv4Ok(m[1])) { return m[2] === undefined || parseInt(m[2], 10) <= 32; }
        if (ipv6Ok(m[1])) { return m[2] === undefined || parseInt(m[2], 10) <= 128; }
        return false;
    }

    /* ------------------------------------------------------------ the page */

    function Page(root) {
        this.root = root;
        this.tab = "settings";
        this.load();
    }

    Page.prototype.status = function (msg, kind) {
        this.statusEl.textContent = msg || "";
        this.statusEl.className = "jtdoc-status" + (kind ? " jtdoc-" + kind : "");
    };

    Page.prototype.load = function () {
        var self = this;
        this.root.textContent = "";
        this.root.appendChild(el("div", { cls: "jtdoc-loading", text: t("loading") }));
        call({ action: "get" }, function (st, r) {
            if (st !== 200 || !r.settings || typeof r.settings !== "object") { self.fatal(errText(st, r)); return; }
            self.data = r.settings;
            self.version = typeof r.version === "string" ? r.version : "";
            self.disc = r.status || r.discovery || r.servers || null;
            self.render();
        });
    };

    Page.prototype.fatal = function (text) {
        this.root.textContent = "";
        this.root.appendChild(el("div", { cls: "jtdoc-status jtdoc-err", text: text }));
    };

    Page.prototype.render = function () {
        var self = this, d = this.data;
        this.root.textContent = "";
        this.root.appendChild(el("div", { cls: "jtdoc-head" }, [
            el("h1", { text: t("title") }),
            el("span", { cls: "jtdoc-ver", text: "jt-zbr-doc v" + (this.version || VERSION) }),
            el("p", { cls: "jtdoc-intro", text: t("intro") })
        ]));

        // --- tabs: settings / recent sessions / unusual use
        this.panes = { settings: el("div", { cls: "jtdoc-pane" }), sessions: el("div", { cls: "jtdoc-pane" }), anomalies: el("div", { cls: "jtdoc-pane" }) };
        this.tabBtns = {};
        var bar = el("div", { cls: "jtdoc-tabs", role: "tablist" });
        var names = ["settings", "sessions", "anomalies"];
        for (var i = 0; i < names.length; i++) {
            bar.appendChild(this.tabButton(names[i]));
        }
        this.root.appendChild(bar);
        for (i = 0; i < names.length; i++) { this.root.appendChild(this.panes[names[i]]); }
        this.loadAnomalyBadge();

        var pane = this.panes.settings;

        // --- document servers
        var srvBox = el("div", { cls: "jtdoc-section" }, [el("h2", { text: t("servers") }), el("p", { cls: "jtdoc-hint", text: t("servers_hint") })]);
        this.srvList = el("div");
        srvBox.appendChild(this.srvList);
        this.addBtn = el("button", { type: "button", text: t("add_server"), on: { click: function () { self.addServer(null); } } });
        srvBox.appendChild(this.addBtn);
        pane.appendChild(srvBox);
        this.serverRows = [];
        var servers = d.servers instanceof Array ? d.servers : [];
        for (i = 0; i < servers.length; i++) { this.addServer(servers[i]); }

        // --- format -> server
        var mapBox = el("div", { cls: "jtdoc-section" }, [el("h2", { text: t("formatmap") }), el("p", { cls: "jtdoc-hint", text: t("formatmap_hint") })]);
        this.mapBody = el("tbody");
        mapBox.appendChild(el("table", { cls: "jtdoc-table jtdoc-map" }, [
            el("thead", {}, [el("tr", {}, [el("th", { text: t("map_ext") }), el("th", { text: t("map_server") }), el("th")])]),
            this.mapBody
        ]));
        mapBox.appendChild(el("button", { type: "button", text: t("map_add"), on: { click: function () { self.addMapRow("", ""); } } }));
        pane.appendChild(mapBox);
        this.mapRows = [];
        var fm = d.formatMap && typeof d.formatMap === "object" ? d.formatMap : {};
        for (var ext in fm) { if (fm.hasOwnProperty(ext)) { this.addMapRow(ext, String(fm[ext])); } }

        // --- formats and limits
        this.f = {
            allowed: input("text", (d.allowedFormats instanceof Array ? d.allowedFormats : []).join(", "), { maxlength: 2000, placeholder: t("allowed_all") }),
            viewOnly: input("checkbox", d.viewOnly === true),
            maxSizeMB: input("number", typeof d.maxSizeMB === "number" ? d.maxSizeMB : 100, { min: LIMITS.maxSizeMB[0], max: LIMITS.maxSizeMB[1] }),
            tokenTtlMin: input("number", typeof d.tokenTtlMin === "number" ? d.tokenTtlMin : 600, { min: LIMITS.tokenTtlMin[0], max: LIMITS.tokenTtlMin[1] }),
            openIn: select([["tab", t("open_tab")], ["window", t("open_window")]], d.openIn === "window" ? "window" : "tab"),
            zimbraDocs: select([["offer", t("zdocs_offer")], ["yield", t("zdocs_yield")]], d.zimbraDocs === "yield" ? "yield" : "offer"),
            zimbraUrl: input("text", typeof d.zimbraUrl === "string" ? d.zimbraUrl : "", { maxlength: 300, placeholder: "https://mail.example.com" })
        };
        pane.appendChild(el("div", { cls: "jtdoc-section" }, [
            el("h2", { text: t("formats") }),
            field(t("allowed"), this.f.allowed, t("allowed_hint")),
            el("label", { cls: "jtdoc-check" }, [this.f.viewOnly, t("viewonly")]),
            el("div", { cls: "jtdoc-hint jtdoc-hint0", text: t("viewonly_hint") }),
            field(t("maxsize"), this.f.maxSizeMB, tf("maxsize_hint", [LIMITS.maxSizeMB[0], LIMITS.maxSizeMB[1]])),
            field(t("ttl"), this.f.tokenTtlMin, tf("ttl_hint", [LIMITS.tokenTtlMin[0], LIMITS.tokenTtlMin[1]]))
        ]));
        pane.appendChild(el("div", { cls: "jtdoc-section" }, [
            el("h2", { text: t("opening") }),
            field(t("openin"), this.f.openIn, t("openin_hint")),
            field(t("zdocs"), this.f.zimbraDocs, t("zdocs_hint"))
        ]));
        pane.appendChild(el("div", { cls: "jtdoc-section" }, [
            el("h2", { text: t("zurl") }),
            field(t("zurl_field"), this.f.zimbraUrl, t("zurl_hint"))
        ]));

        // --- access token key
        this.genEl = el("span", { cls: "jtdoc-mono", text: String(typeof d.generation === "number" ? d.generation : "-") });
        pane.appendChild(el("div", { cls: "jtdoc-section" }, [
            el("h2", { text: t("key") }),
            el("p", { cls: "jtdoc-hint", text: t("key_hint") }),
            el("div", { cls: "jtdoc-row" }, [t("key_generation") + " ", this.genEl, " ",
                el("button", { type: "button", cls: "jtdoc-danger", text: t("regen"), on: { click: function () { self.regenerate(); } } })]),
            this.regenEl = el("div", { cls: "jtdoc-test" })
        ]));

        // --- save
        this.statusEl = el("div", { cls: "jtdoc-status" });
        pane.appendChild(el("div", { cls: "jtdoc-actions" }, [
            el("button", { type: "button", cls: "jtdoc-primary", text: t("save"), on: { click: function () { self.save(); } } }),
            this.statusEl
        ]));
        this.refreshServerChoices();
        this.showTab(this.tab || "settings");
    };

    Page.prototype.tabButton = function (k) {
        var self = this;
        this.tabBtns[k] = el("button", { type: "button", cls: "jtdoc-tab", role: "tab", text: t("tab_" + k), on: { click: function () { self.showTab(k); } } });
        return this.tabBtns[k];
    };

    Page.prototype.showTab = function (k) {
        this.tab = k;
        for (var n in this.panes) {
            if (!this.panes.hasOwnProperty(n)) { continue; }
            this.panes[n].style.display = n === k ? "" : "none";
            this.tabBtns[n].className = "jtdoc-tab" + (n === k ? " jtdoc-tab-on" : "");
            this.tabBtns[n].setAttribute("aria-selected", n === k ? "true" : "false");
        }
        if (k === "sessions") { this.loadSessions(); }
        else if (k === "anomalies") { this.loadAnomalies(this.anomalyDays || 7); }
    };

    /* ------------------------------------------------------------ document servers */

    /* discovery state reported by "get" for one server: object keyed by id, or a list of {id, ...} */
    Page.prototype.discFor = function (id) {
        var d = this.disc, i;
        if (!d || !id) { return null; }
        if (d instanceof Array) {
            for (i = 0; i < d.length; i++) { if (d[i] && d[i].id === id) { return d[i]; } }
            return null;
        }
        return d.hasOwnProperty(id) && typeof d[id] === "object" ? d[id] : null;
    };

    Page.prototype.addServer = function (s) {
        var self = this;
        if (this.serverRows.length >= MAX_SERVERS) { return; }
        var isNew = !s;
        s = s || { id: "", name: "", type: "wopi", url: "https://", allowIps: [], "default": this.serverRows.length === 0 };
        var row = { saved: !isNew, origId: s.id || "" };
        row.id = input("text", s.id || "", { maxlength: 20, cls: "jtdoc-id", placeholder: "oxool1", pattern: "[a-z0-9][a-z0-9-]{0,19}" });
        if (!isNew) { row.id.readOnly = true; }   // the format table and open documents refer to the id
        row.name = input("text", s.name || "", { maxlength: 60, placeholder: "OxOOL" });
        row.type = select([["wopi", t("type_wopi")]], "wopi");
        row.url = input("text", s.url || "", { maxlength: 300, cls: "jtdoc-url", placeholder: "https://office.example.com" });
        row.ips = el("textarea", { rows: "2", cls: "jtdoc-ips", placeholder: "192.0.2.10/32" });
        row.ips.value = (s.allowIps instanceof Array ? s.allowIps : []).join("\n");
        row.def = input("radio", s["default"] === true, { name: "jtdoc-default" });
        row.result = el("div", { cls: "jtdoc-test" });
        row.stateEl = el("div", { cls: "jtdoc-test" });
        this.showDisc(row.stateEl, this.discFor(s.id), false);
        row.id.addEventListener("input", function () { self.refreshServerChoices(); });
        row.name.addEventListener("input", function () { self.refreshServerChoices(); });
        var testBtn = el("button", { type: "button", text: t("test"), on: { click: function () { self.test(row); } } });
        var delBtn = el("button", { type: "button", text: t("remove"), on: { click: function () { self.removeServer(row); } } });
        row.box = el("div", { cls: "jtdoc-server" }, [
            field(t("srv_id"), row.id, isNew ? t("srv_id_hint") : t("srv_id_fixed")),
            field(t("srv_name"), row.name),
            field(t("srv_type"), row.type, t("srv_type_hint")),
            field(t("srv_url"), row.url, t("srv_url_hint")),
            field(t("srv_ips"), row.ips, t("srv_ips_hint")),
            el("label", { cls: "jtdoc-check" }, [row.def, t("srv_default")]),
            row.stateEl,
            el("div", { cls: "jtdoc-row" }, [testBtn, delBtn]),
            row.result
        ]);
        this.serverRows.push(row);
        this.srvList.appendChild(row.box);
        this.addBtn.disabled = this.serverRows.length >= MAX_SERVERS;
        this.refreshServerChoices();
    };

    Page.prototype.removeServer = function (row) {
        var id = row.id.value.trim(), used = [];
        for (var i = 0; i < this.mapRows.length; i++) {
            if (this.mapRows[i].server.value === id && id) { used.push(this.mapRows[i].ext.value.trim()); }
        }
        if (used.length && !window.confirm(tf("remove_used", [id, used.join(", ")]))) { return; }
        this.serverRows.splice(this.serverRows.indexOf(row), 1);
        this.srvList.removeChild(row.box);
        if (row.def.checked && this.serverRows.length) { this.serverRows[0].def.checked = true; }
        this.addBtn.disabled = this.serverRows.length >= MAX_SERVERS;
        this.refreshServerChoices();
    };

    /* the server drop-downs of the format table follow the server list */
    Page.prototype.refreshServerChoices = function () {
        if (!this.mapRows) { return; }
        for (var i = 0; i < this.mapRows.length; i++) { this.fillServerSelect(this.mapRows[i]); }
    };

    Page.prototype.fillServerSelect = function (mr) {
        var cur = mr.server.value || mr.want || "", found = false;
        mr.server.textContent = "";
        for (var i = 0; i < this.serverRows.length; i++) {
            var id = this.serverRows[i].id.value.trim(), nm = this.serverRows[i].name.value.trim();
            if (!id) { continue; }
            mr.server.appendChild(el("option", { value: id, text: nm ? nm + " (" + id + ")" : id }));
            if (id === cur) { found = true; }
        }
        if (cur && !found) {   // a server that is gone: kept visible so the save reports it
            mr.server.appendChild(el("option", { value: cur, text: tf("map_missing", [cur]) }));
        }
        mr.server.value = cur;
    };

    Page.prototype.addMapRow = function (ext, server) {
        var self = this;
        var mr = { ext: input("text", ext, { maxlength: 10, cls: "jtdoc-ext", placeholder: "docx" }), server: el("select"), want: server };
        var del = el("button", { type: "button", text: t("remove"), on: { click: function () {
            self.mapRows.splice(self.mapRows.indexOf(mr), 1);
            self.mapBody.removeChild(mr.tr);
        } } });
        mr.tr = el("tr", {}, [el("td", {}, [mr.ext]), el("td", {}, [mr.server]), el("td", {}, [del])]);
        this.mapRows.push(mr);
        this.mapBody.appendChild(mr.tr);
        this.fillServerSelect(mr);
    };

    /* {view: [ext], edit: [ext]} from a test / status answer: formats {ext: {view, edit}} or lists view / edit */
    function formatLists(r) {
        var out = { view: [], edit: [] }, f = r && r.formats, k;
        if (f && typeof f === "object" && !(f instanceof Array)) {
            if (f.view instanceof Array || f.edit instanceof Array) {
                out.view = (f.view || []).slice();
                out.edit = (f.edit || []).slice();
            } else {
                for (k in f) {
                    if (!f.hasOwnProperty(k) || !f[k]) { continue; }
                    if (f[k].view || f[k].edit) { out.view.push(k); }
                    if (f[k].edit) { out.edit.push(k); }
                }
            }
        } else if (r) {
            out.view = r.view instanceof Array ? r.view.slice() : [];
            out.edit = r.edit instanceof Array ? r.edit.slice() : [];
        }
        out.view = out.view.filter(function (x) { return typeof x === "string" && EXT_RE.test(x); }).sort();
        out.edit = out.edit.filter(function (x) { return typeof x === "string" && EXT_RE.test(x); }).sort();
        return out;
    }

    function proofText(p) {
        if (p === true || p === "ok" || p === "present") { return t("proof_ok"); }
        if (p === false || p === "missing" || p === "none") { return t("proof_missing"); }
        return p === undefined || p === null ? "" : tc("proof_", p);
    }

    function countOf(x) {
        return x instanceof Array ? x.length : typeof x === "number" ? x : null;
    }

    /* one server's discovery state (from "get") or a test result, as text lines in box */
    Page.prototype.showDisc = function (box, r, isTest) {
        box.textContent = "";
        box.className = "jtdoc-test";
        if (!r) { return; }
        var failed = r.ok === false || (typeof r.error === "string" && r.error && !r.product);
        if (failed) {
            box.className = "jtdoc-test jtdoc-err";
            box.appendChild(el("div", { text: (isTest ? t("test_fail") : t("state_fail")) + t("colon") + tc("terr_", r.error || "unknown") }));
            if (!isTest && r.checked) { box.appendChild(el("div", { cls: "jtdoc-muted", text: tf("state_checked", [stamp(r.checked)]) })); }
            return;
        }
        if (isTest) { box.className = "jtdoc-test jtdoc-ok"; }
        var prod = [r.product, r.version].filter(function (x) { return typeof x === "string" && x; }).join(" ");
        var lists = formatLists(r);
        var nView = lists.view.length || countOf(r.viewCount) || countOf(r.view) || 0;
        var nEdit = lists.edit.length || countOf(r.editCount) || countOf(r.edit) || 0;
        box.appendChild(el("div", { text: (isTest ? t("test_ok") : t("state_ok")) + (prod ? t("colon") + prod : "") }));
        box.appendChild(el("div", { text: tf("formats_count", [nView, nEdit]) }));
        if (lists.view.length) { box.appendChild(el("div", { cls: "jtdoc-exts", text: t("can_view") + t("colon") + lists.view.join(" ") })); }
        if (lists.edit.length) { box.appendChild(el("div", { cls: "jtdoc-exts", text: t("can_edit") + t("colon") + lists.edit.join(" ") })); }
        var pk = proofText(r.proofKey !== undefined ? r.proofKey : r.proof);
        if (pk) { box.appendChild(el("div", { cls: r.proofKey === false || r.proof === false ? "jtdoc-err" : "", text: t("proof") + t("colon") + pk })); }
        if (!isTest && typeof r.lastError === "string" && r.lastError) {
            box.appendChild(el("div", { cls: "jtdoc-err", text: t("state_lasterr") + t("colon") + tc("terr_", r.lastError) }));
        }
        if (!isTest && r.checked) { box.appendChild(el("div", { cls: "jtdoc-muted", text: tf("state_checked", [stamp(r.checked)]) })); }
    };

    Page.prototype.serverPayload = function (row) {
        var o = { id: row.id.value.trim(), name: row.name.value.trim(), type: row.type.value, url: row.url.value.trim(),
            allowIps: splitList(row.ips.value) };
        o["default"] = row.def.checked;
        return o;
    };

    Page.prototype.test = function (row) {
        var s = this.serverPayload(row);
        if (!urlOk(s.url, false, true)) { row.result.className = "jtdoc-test jtdoc-err"; row.result.textContent = t("v_url"); return; }
        row.result.className = "jtdoc-test";
        row.result.textContent = t("testing");
        var self = this;
        call({ action: "test", server: s }, function (st, r) {
            if (st !== 200) { row.result.className = "jtdoc-test jtdoc-err"; row.result.textContent = errText(st, r); return; }
            self.showDisc(row.result, r, true);
        });
    };

    /* ------------------------------------------------------------ save */

    /* settings from the form, or {error: text, el: field} for the first problem found */
    Page.prototype.collect = function () {
        var out = { servers: [], formatMap: {}, allowedFormats: [] }, ids = {}, defs = 0, i, s, n;
        for (i = 0; i < this.serverRows.length; i++) {
            var row = this.serverRows[i];
            s = this.serverPayload(row);
            if (!ID_RE.test(s.id)) { return { error: t("v_id"), el: row.id }; }
            if (ids[s.id]) { return { error: tf("v_id_dup", [s.id]), el: row.id }; }
            ids[s.id] = true;
            if (!s.name) { return { error: t("v_name"), el: row.name }; }
            if (!urlOk(s.url, false, true)) { return { error: t("v_url"), el: row.url }; }
            if (!s.allowIps.length) { return { error: t("v_ips_empty"), el: row.ips }; }
            for (n = 0; n < s.allowIps.length; n++) {
                if (!cidrOk(s.allowIps[n])) { return { error: tf("v_ip", [s.allowIps[n]]), el: row.ips }; }
            }
            if (s["default"]) { defs++; }
            out.servers.push(s);
        }
        if (out.servers.length && defs !== 1) { return { error: t("v_default"), el: this.addBtn }; }
        for (i = 0; i < this.mapRows.length; i++) {
            var mr = this.mapRows[i], ext = mr.ext.value.trim().toLowerCase().replace(/^\./, "");
            if (!ext && !mr.server.value) { continue; }
            if (!EXT_RE.test(ext)) { return { error: tf("v_ext", [ext]), el: mr.ext }; }
            if (out.formatMap.hasOwnProperty(ext)) { return { error: tf("v_ext_dup", [ext]), el: mr.ext }; }
            if (!ids[mr.server.value]) { return { error: tf("v_map_server", [ext]), el: mr.server }; }
            out.formatMap[ext] = mr.server.value;
        }
        var allowed = splitList(this.f.allowed.value.toLowerCase());
        for (i = 0; i < allowed.length; i++) {
            var a = allowed[i].replace(/^\./, "");
            if (!EXT_RE.test(a)) { return { error: tf("v_ext", [a]), el: this.f.allowed }; }
            if (out.allowedFormats.indexOf(a) < 0) { out.allowedFormats.push(a); }
        }
        for (var lk in LIMITS) {
            if (!LIMITS.hasOwnProperty(lk)) { continue; }
            var v = this.f[lk].value.trim();
            if (!/^\d{1,6}$/.test(v) || parseInt(v, 10) < LIMITS[lk][0] || parseInt(v, 10) > LIMITS[lk][1]) {
                return { error: tf("v_range_" + lk, [LIMITS[lk][0], LIMITS[lk][1]]), el: this.f[lk] };
            }
            out[lk] = parseInt(v, 10);
        }
        var zu = this.f.zimbraUrl.value.trim().replace(/\/+$/, "");
        if (zu && !urlOk(zu, true, true)) { return { error: t("v_zurl"), el: this.f.zimbraUrl }; }
        out.zimbraUrl = zu;
        out.viewOnly = this.f.viewOnly.checked;
        out.openIn = this.f.openIn.value === "window" ? "window" : "tab";
        out.zimbraDocs = this.f.zimbraDocs.value === "yield" ? "yield" : "offer";
        if (typeof this.data.rev === "number") { out.rev = this.data.rev; }   // refused if someone saved meanwhile
        if (typeof this.data.generation === "number") { out.generation = this.data.generation; }
        return { settings: out };
    };

    Page.prototype.save = function () {
        var self = this, c = this.collect();
        if (c.error) {
            this.status(c.error, "err");
            if (c.el && c.el.focus) { c.el.focus(); }
            return;
        }
        this.status(t("saving"));
        call({ action: "save", settings: c.settings, rev: c.settings.rev }, function (st, r) {
            if (st === 200 && r.settings) {
                self.data = r.settings;
                if (typeof r.version === "string") { self.version = r.version; }
                self.disc = r.status || r.discovery || r.servers || self.disc;
                self.render();
                self.status(t("saved"), "ok");
            } else if (st === 409 || r.error === "stale") {
                self.status(t("err_stale"), "err");
            } else if (r.error === "invalid" && r.field) {
                self.status(t("err_invalid") + t("colon") + tc("field_", String(r.field).replace(/[^A-Za-z0-9_]/g, "_")), "err");
            } else {
                self.status(errText(st, r), "err");
            }
        });
    };

    /* new access-token key: every open document and every token stops working at once */
    Page.prototype.regenerate = function () {
        if (!window.confirm(t("regen_confirm"))) { return; }
        var self = this;
        this.regenEl.className = "jtdoc-test";
        this.regenEl.textContent = t("regen_running");
        call({ action: "regenerate" }, function (st, r) {
            if (st !== 200) { self.regenEl.className = "jtdoc-test jtdoc-err"; self.regenEl.textContent = errText(st, r); return; }
            var s = r.settings && typeof r.settings === "object" ? r.settings : r;
            if (typeof s.generation === "number") { self.data.generation = s.generation; self.genEl.textContent = String(s.generation); }
            if (typeof s.rev === "number") { self.data.rev = s.rev; }
            self.regenEl.className = "jtdoc-test jtdoc-ok";
            self.regenEl.textContent = t("regen_done");
        });
    };

    /* ------------------------------------------------------------ recent sessions */

    Page.prototype.loadSessions = function () {
        var self = this, pane = this.panes.sessions;
        pane.textContent = "";
        pane.appendChild(el("div", { cls: "jtdoc-loading", text: t("loading") }));
        call({ action: "sessions" }, function (st, r) { self.renderSessions(st, r); });
    };

    Page.prototype.renderSessions = function (st, r) {
        var self = this, pane = this.panes.sessions;
        pane.textContent = "";
        pane.appendChild(el("div", { cls: "jtdoc-filter" }, [
            el("button", { type: "button", text: t("refresh"), on: { click: function () { self.loadSessions(); } } }),
            el("span", { cls: "jtdoc-hint jtdoc-hint0", text: tf("sess_hint", [r.server || ""]) })
        ]));
        if (st !== 200) { pane.appendChild(el("div", { cls: "jtdoc-err", text: errText(st, r) })); return; }
        var list = r.sessions || r.entries || r.list || [];
        if (!(list instanceof Array) || !list.length) { pane.appendChild(el("div", { cls: "jtdoc-muted", text: t("sess_none") })); return; }
        var cols = ["sess_time", "sess_user", "sess_file", "sess_event", "sess_mode", "sess_server"];
        var tb = el("tbody");
        for (var i = 0; i < list.length; i++) {
            var e = list[i] || {};
            var ev = e.event || e.type || e.action || "";
            var vals = [stamp(e.time || e.ts || e.at), e.user || e.account || "-", e.file || e.name || "-",
                ev ? tc("ev_", ev) : "-", e.mode ? tc("mode_", e.mode) : "-", e.server || "-"];
            var tr = el("tr");
            for (var k = 0; k < vals.length; k++) { tr.appendChild(el("td", { cls: k === 2 ? "jtdoc-wrap" : "", text: String(vals[k]) })); }
            tb.appendChild(tr);
        }
        var head = el("tr");
        for (i = 0; i < cols.length; i++) { head.appendChild(el("th", { text: t(cols[i]) })); }
        pane.appendChild(el("table", { cls: "jtdoc-table jtdoc-sessions" }, [el("thead", {}, [head]), tb]));
        pane.appendChild(el("p", { cls: "jtdoc-hint jtdoc-hint0", text: t("sess_note") }));
    };

    /* ------------------------------------------------------------ unusual use (same answer as jt-zbr-ai) */

    Page.prototype.loadAnomalyBadge = function () {
        var self = this;
        call({ action: "anomalies", days: 1 }, function (st, r) {
            var b = self.tabBtns.anomalies;
            b.textContent = t("tab_anomalies");
            if (st === 200 && typeof r.last24h === "number" && r.last24h > 0) {
                b.appendChild(el("span", { cls: "jtdoc-badge", text: String(r.last24h), title: t("an_badge") }));
            }
        });
    };

    Page.prototype.loadAnomalies = function (days) {
        var self = this, pane = this.panes.anomalies;
        this.anomalyDays = days;
        pane.textContent = "";
        pane.appendChild(el("div", { cls: "jtdoc-loading", text: t("loading") }));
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
        pane.appendChild(el("div", { cls: "jtdoc-filter" }, [sel, el("span", { cls: "jtdoc-hint jtdoc-hint0", text: tf("an_hint", [r.server || ""]) })]));
        if (st !== 200) { pane.appendChild(el("div", { cls: "jtdoc-err", text: errText(st, r) })); return; }
        var list = r.entries instanceof Array ? r.entries : [];
        this.loadAnomalyBadge();
        if (!list.length) { pane.appendChild(el("div", { cls: "jtdoc-muted", text: t("an_none") })); return; }
        var cols = ["an_last", "an_sev", "an_type", "an_user", "an_ip", "an_count", "an_detail"];
        var head = el("tr");
        for (i = 0; i < cols.length; i++) { head.appendChild(el("th", { cls: cols[i] === "an_count" ? "jtdoc-num" : "", text: t(cols[i]) })); }
        var tb = el("tbody");
        for (i = 0; i < list.length; i++) {
            var e = list[i] || {};
            var sev = /^(high|warn|info)$/.test(e.severity) ? e.severity : "info";
            var vals = [stamp(e.last), tc("an_s_", sev), tc("an_t_", e.type || "-"), e.user || "-", e.ip || "-", String(e.count || 0), e.detail || ""];
            var tr = el("tr", { cls: "jtdoc-sev-" + sev });
            for (var k = 0; k < vals.length; k++) {
                tr.appendChild(el("td", { cls: k === 1 ? "jtdoc-sev" : k === 5 ? "jtdoc-num" : k === 6 ? "jtdoc-wrap" : "", text: String(vals[k]) }));
            }
            tb.appendChild(tr);
        }
        pane.appendChild(el("table", { cls: "jtdoc-table jtdoc-anomalies" }, [el("thead", {}, [head]), tb]));
        pane.appendChild(el("p", { cls: "jtdoc-hint jtdoc-hint0", text: t("an_note") }));
    };

    /* ------------------------------------------------------------ admin console wiring (same as jt-zbr-ai) */

    function JtZbrDocView(parent) {
        if (arguments.length === 0) { return; }
        ZaTabView.call(this, parent, "JtZbrDocView");
        this.setScrollStyle(Dwt.SCROLL);
        this._localXModel = new XModel({ items: [] });
        this._localXForm = new XForm({ items: [] }, this._localXModel, null, this);
        this._localXForm.setController(this);
        this._localXForm.draw();
        this._localXForm.setInstance({});
        this._drawn = true;
        var root = document.createElement("div");
        root.className = "jtdoc-page";
        injectCss();
        this.getHtmlElement().appendChild(root);
        this.page = new Page(root);
    }
    JtZbrDocView.prototype = new ZaTabView();
    JtZbrDocView.prototype.constructor = JtZbrDocView;
    ZaTabView.XFormModifiers["JtZbrDocView"] = [];
    JtZbrDocView.prototype.getTabIcon = function () { return "Configure"; };
    JtZbrDocView.prototype.getTabTitle = function () { return "jt-zbr-doc"; };
    JtZbrDocView.prototype.getTitle = function () { return "jt-zbr-doc"; };

    function JtZbrDocController(appCtxt, container) {
        ZaController.call(this, appCtxt, container, "JtZbrDocController");
        this.tabConstructor = JtZbrDocView;
    }
    JtZbrDocController.prototype = new ZaController();
    JtZbrDocController.prototype.constructor = JtZbrDocController;
    ZaController.initToolbarMethods["JtZbrDocController"] = [];
    ZaController.setViewMethods["JtZbrDocController"] = [];
    JtZbrDocController.prototype.show = function () {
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

    ZaZimbraAdmin._JT_ZBR_DOC_VIEW = ZaZimbraAdmin.VIEW_INDEX++;
    ZaApp.prototype.getJtZbrDocController = function () {
        if (this._controllers[ZaZimbraAdmin._JT_ZBR_DOC_VIEW] == null) {
            this._controllers[ZaZimbraAdmin._JT_ZBR_DOC_VIEW] = new JtZbrDocController(this._appCtxt, this._container);
        }
        return this._controllers[ZaZimbraAdmin._JT_ZBR_DOC_VIEW];
    };

    function treeListener() {
        var c = ZaApp.getInstance().getJtZbrDocController();
        if (ZaApp.getInstance().getCurrentController()) {
            ZaApp.getInstance().getCurrentController().switchToNextView(c, JtZbrDocController.prototype.show, []);
        } else {
            c.show();
        }
    }

    function treeModifier(tree) {
        if (!isGlobalAdmin()) { return; }   // the server enforces this too
        if (window.appNewUI === false) { return; }
        tree.addTreeItemData(new ZaTreeItemData({
            parent: ZaTree.getPathByArray([ZaMsg.OVP_home, ZaMsg.OVP_configure]),
            id: ZaId.getTreeItemId(ZaId.PANEL_APP, "adminHV", null, "JtZbrDocHV"),
            text: "jt-zbr-doc",
            mappingId: ZaZimbraAdmin._JT_ZBR_DOC_VIEW
        }));
        if (ZaOverviewPanelController.overviewTreeListeners) {
            ZaOverviewPanelController.overviewTreeListeners[ZaZimbraAdmin._JT_ZBR_DOC_VIEW] = treeListener;
        }
    }
    if (ZaOverviewPanelController.treeModifiers) {
        ZaOverviewPanelController.treeModifiers.push(treeModifier);
    }

    // offline tests (tests/admin_*.js) set this flag before loading the script to reach the page and the checks
    if (window.__jtZbrDocAdminTest) {
        window.__jtZbrDocAdminTest = { Page: Page, urlOk: urlOk, cidrOk: cidrOk, formatLists: formatLists };
    }
})();
}
