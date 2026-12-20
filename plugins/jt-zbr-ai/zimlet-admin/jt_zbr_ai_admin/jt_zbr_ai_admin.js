/*
 * jt-zbr-ai: settings page in the Zimbra Administration Console (global administrators only).
 * Copyright (C) Jason Cheng. AGPL-3.0.
 *
 * Adds "jt-zbr-ai" under Home > Configure. The page talks only to
 * /service/extension/jt-zbr-ai-admin on the admin port; the server re-checks that the caller is a
 * global administrator. API keys are write-only: the page never receives them.
 * All text is inserted with textContent / value (never innerHTML).
 */
if (window.ZaSettings && ZaSettings.EnabledZimlet && ZaSettings.EnabledZimlet["jt_zbr_ai_admin"]) {
(function () {
    var M = window.jt_zbr_ai_admin || {};
    var URL_ = "/service/extension/jt-zbr-ai-admin";
    var FEATURES = ["verdict", "summary", "reply", "translate", "search"];
    var RELAX_STEPS = ["split", "any_word", "direction", "any_person"];   // AI search finds nothing: tried in this order
    var OTHER = "\u0001other";   // the "other (type a name)" choice; cannot be a model name

    function t(key) { return M[key] || key; }

    /* the Administration Console does not load zimlet CSS files: the style is embedded at build time */
    function injectCss() {
        if (document.getElementById("jtai-css")) { return; }
        var st = document.createElement("style");
        st.id = "jtai-css";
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
        x.setRequestHeader("X-JtZbrAi", "1");
        if (window.csrfToken) { x.setRequestHeader("X-Zimbra-Csrf-Token", window.csrfToken); }
        x.onreadystatechange = function () {
            if (x.readyState !== 4) { return; }
            var r = null;
            try { r = JSON.parse(x.responseText); } catch (e) { r = { error: "http_" + x.status }; }
            cb(x.status, r || {});
        };
        x.send(JSON.stringify(body));
    }

    /* ------------------------------------------------------------ DOM helpers */

    function el(tag, attrs, kids) {
        var e = document.createElement(tag);
        if (attrs) {
            for (var k in attrs) {
                if (!attrs.hasOwnProperty(k)) { continue; }
                if (k === "text") { e.textContent = attrs[k]; }
                else if (k === "cls") { e.className = attrs[k]; }
                else if (k === "on") { for (var ev in attrs.on) { e.addEventListener(ev, attrs.on[ev]); } }
                else { e.setAttribute(k, attrs[k]); }
            }
        }
        (kids || []).forEach(function (c) { if (c) { e.appendChild(typeof c === "string" ? document.createTextNode(c) : c); } });
        return e;
    }
    function field(label, input, hint) {
        return el("div", { cls: "jtai-field" }, [el("label", { text: label }), input, hint ? el("div", { cls: "jtai-hint", text: hint }) : null]);
    }
    function input(type, value, attrs) {
        var i = el("input", attrs || {});
        i.type = type;
        if (type === "checkbox") { i.checked = !!value; } else { i.value = value == null ? "" : String(value); }
        return i;
    }

    /* ------------------------------------------------------------ the page */

    function Page(root) {
        this.root = root;
        this.models = {};   // server id -> {state: "loading" | "ok" | "err", list: [model ids], error, req}
        this.load();
    }

    Page.prototype.status = function (msg, kind) {
        this.statusEl.textContent = msg || "";
        this.statusEl.className = "jtai-status" + (kind ? " jtai-" + kind : "");
    };

    Page.prototype.load = function () {
        var self = this;
        this.root.textContent = "";
        this.root.appendChild(el("div", { cls: "jtai-loading", text: t("loading") }));
        call({ action: "get" }, function (st, r) {
            if (st !== 200) { self.fatal(r.error); return; }
            self.data = r.settings;
            self.version = r.version;
            self.rejectedRev = r.rejected ? (typeof r.rejectedRev === "number" ? String(r.rejectedRev) : "") : null;
            self.rejectedCode = r.rejectedCode === "old" || r.rejectedCode === "malformed" ? r.rejectedCode : "sig";
            self.render();
        });
    };

    Page.prototype.fatal = function (code) {
        this.root.textContent = "";
        this.root.appendChild(el("div", { cls: "jtai-status jtai-err", text: t("err_" + code) !== "err_" + code ? t("err_" + code) : t("err_generic") + " (" + code + ")" }));
    };

    Page.prototype.render = function () {
        var self = this, d = this.data;
        this.featureRows = null;   // rows of an earlier render must not be refreshed while servers are added
        this.root.textContent = "";
        var head = el("div", { cls: "jtai-head" }, [
            el("h1", { text: "jt-zbr-ai" }),
            el("span", { cls: "jtai-ver", text: "v" + this.version }),
            el("p", { cls: "jtai-intro", text: t("intro") })
        ]);
        this.root.appendChild(head);
        if (this.rejectedRev !== null && this.rejectedRev !== undefined) {   // LDAP holds settings jt-zbr-ai did not sign
            this.root.appendChild(el("div", { cls: "jtai-warn", text: t("settings_rejected_" + this.rejectedCode).replace("{0}", this.rejectedRev) }));
        }

        // --- tabs: settings / running requests / statistics
        var pane = el("div", { cls: "jtai-pane" });
        this.panes = { settings: pane, jobs: el("div", { cls: "jtai-pane" }), stats: el("div", { cls: "jtai-pane" }),
            anomalies: el("div", { cls: "jtai-pane" }) };
        this.tabBtns = {};
        var bar = el("div", { cls: "jtai-tabs", role: "tablist" });
        ["settings", "jobs", "stats", "anomalies"].forEach(function (k) {
            self.tabBtns[k] = el("button", { type: "button", cls: "jtai-tab", role: "tab", text: t("tab_" + k),
                on: { click: function () { self.showTab(k); } } });
            bar.appendChild(self.tabBtns[k]);
        });
        this.root.appendChild(bar);
        this.root.appendChild(this.panes.settings);
        this.root.appendChild(this.panes.jobs);
        this.root.appendChild(this.panes.stats);
        this.root.appendChild(this.panes.anomalies);
        this.loadAnomalyBadge();

        // --- servers
        var srvBox = el("div", { cls: "jtai-section" }, [el("h2", { text: t("servers") }), el("p", { cls: "jtai-hint", text: t("servers_hint") })]);
        this.srvList = el("div");
        srvBox.appendChild(this.srvList);
        this.addBtn = el("button", { type: "button", text: t("add_server"), on: { click: function () { self.addServer(); } } });
        srvBox.appendChild(this.addBtn);
        pane.appendChild(srvBox);
        this.serverRows = [];
        d.servers.forEach(function (s) { self.addServer(s); });
        if (!d.servers.length) { this.addServer({ id: "local", name: "Ollama", url: "http://", hasKey: false }); }

        // --- external AI
        this.extCb = input("checkbox", d.allowExternal);
        this.extCb.addEventListener("change", function () {
            self.refreshExternal();
            // a list refused as external can be read now (or the other way round)
            self.serverRows.forEach(function (row) { if (self.models[row.id] && self.models[row.id].state === "err") { self.forgetModels(row); } });
        });
        var extBox = el("div", { cls: "jtai-section" }, [
            el("h2", { text: t("external") }),
            el("label", { cls: "jtai-check" }, [this.extCb, t("external_allow")]),
            this.extWarn = el("div", { cls: "jtai-warn", text: t("external_warn") })
        ]);
        pane.appendChild(extBox);

        // --- features
        var fBox = el("div", { cls: "jtai-section" }, [el("h2", { text: t("features") })]);
        this.featureRows = {};
        FEATURES.forEach(function (name) { fBox.appendChild(self.featureRow(name, d.features[name])); });
        fBox.appendChild(this.relaxRow(d.searchRelax));
        // correspondence history: no AI server, only on / off and the COS
        var H = d.history || { enabled: true, cos: [] };
        this.hist = { enabled: input("checkbox", H.enabled !== false), cos: input("text", (H.cos || []).join(", "), { placeholder: t("cos_all") }) };
        fBox.appendChild(el("div", { cls: "jtai-feature" }, [
            el("h3", {}, [el("label", { cls: "jtai-check" }, [this.hist.enabled, t("feat_history")])]),
            el("div", { cls: "jtai-hint", text: t("feat_history_hint") }),
            field(t("feat_cos"), this.hist.cos, t("feat_cos_hint"))
        ]));
        pane.appendChild(fBox);

        // --- limits
        var L = d.limits;
        this.lim = {
            perUserDaily: input("number", L.perUserDaily, { min: 1, max: 10000 }),
            maxConcurrent: input("number", L.maxConcurrent, { min: 1, max: 16 }),
            maxInputChars: input("number", L.maxInputChars, { min: 2000, max: 200000 }),
            threadMessages: input("number", L.threadMessages || 10, { min: 2, max: 50 })
        };
        pane.appendChild(el("div", { cls: "jtai-section" }, [
            el("h2", { text: t("limits") }),
            field(t("lim_daily"), this.lim.perUserDaily, t("lim_daily_hint")),
            field(t("lim_concurrent"), this.lim.maxConcurrent, t("lim_concurrent_hint")),
            field(t("lim_input"), this.lim.maxInputChars, t("lim_input_hint")),
            field(t("lim_thread"), this.lim.threadMessages, t("lim_thread_hint"))
        ]));

        // --- save
        this.statusEl = el("div", { cls: "jtai-status" });
        pane.appendChild(el("div", { cls: "jtai-actions" }, [
            el("button", { type: "button", cls: "jtai-primary", text: t("save"), on: { click: function () { self.save(); } } }),
            this.statusEl
        ]));
        this.refreshExternal();
        this.refreshServerChoices();
        this.showTab(this.tab || "settings");
    };

    Page.prototype.showTab = function (k) {
        this.tab = k;
        for (var n in this.panes) {
            this.panes[n].style.display = n === k ? "" : "none";
            this.tabBtns[n].className = "jtai-tab" + (n === k ? " jtai-tab-on" : "");
            this.tabBtns[n].setAttribute("aria-selected", n === k ? "true" : "false");
        }
        if (this.jobsTimer) { clearInterval(this.jobsTimer); this.jobsTimer = null; }
        if (k === "jobs") {
            var self = this;
            this.loadJobs();
            this.jobsTimer = setInterval(function () {
                // stop when the admin left the page (the view stays in memory)
                if (!document.body.contains(self.root) || self.root.offsetParent === null) { clearInterval(self.jobsTimer); self.jobsTimer = null; return; }
                self.loadJobs();
            }, 3000);
        } else if (k === "stats") {
            this.loadStats(this.statsDays || 30);
        } else if (k === "anomalies") {
            this.loadAnomalies(this.anomalyDays || 7);
        }
    };

    /* ------------------------------------------------------------ running requests */

    function fmtTime(ms) {
        var d = new Date(ms), p = function (n) { return (n < 10 ? "0" : "") + n; };
        return p(d.getHours()) + ":" + p(d.getMinutes()) + ":" + p(d.getSeconds());
    }

    Page.prototype.loadJobs = function () {
        var self = this, pane = this.panes.jobs;
        call({ action: "jobs" }, function (st, r) {
            pane.textContent = "";
            pane.appendChild(el("p", { cls: "jtai-hint", text: t("jobs_hint").replace("{0}", function () { return String(r.server || ""); }) }));
            if (st !== 200) { pane.appendChild(el("div", { cls: "jtai-err", text: t("err_generic") + " (" + (r.error || st) + ")" })); return; }
            var jobs = r.jobs || [];
            if (!jobs.length) { pane.appendChild(el("div", { cls: "jtai-muted", text: t("jobs_none") })); return; }
            var tb = el("tbody");
            jobs.forEach(function (j) {
                var active = j.state === "queued" || j.state === "running";
                var prog = active ? (t("prog_" + j.progress) !== "prog_" + j.progress ? t("prog_" + j.progress) : j.progress)
                    : (t("state_" + j.state) !== "state_" + j.state ? t("state_" + j.state) : j.state)
                      + (j.error && j.state !== "done" && !j.killedBy ? " (" + (t("jerr_" + j.error) !== "jerr_" + j.error ? t("jerr_" + j.error) : j.error) + ")" : "");
                var tokens = j.inTokens + j.outTokens > 0 ? j.inTokens + " / " + j.outTokens
                    : (j.think + j.answer > 0 ? "~" + (j.think + j.answer) : "");
                var act = el("td", { cls: "jtai-act" });
                if (active) {
                    act.appendChild(el("button", { type: "button", cls: "jtai-danger", text: t("jobs_kill"), on: { click: function (ev) {
                        if (!window.confirm(t("jobs_kill_confirm").replace("{0}", function () { return String(j.user); }))) { return; }
                        ev.target.disabled = true;
                        call({ action: "kill", job: j.job }, function () { self.loadJobs(); });
                    } } }));
                }
                tb.appendChild(el("tr", { cls: active ? "jtai-active" : "jtai-done" }, [
                    el("td", { text: j.user }),
                    el("td", { text: t("feat_" + j.feature) }),
                    el("td", { text: prog + (j.killedBy ? " - " + t("jobs_by").replace("{0}", function () { return String(j.killedBy); }) : "") }),
                    el("td", { cls: "jtai-num", text: fmtTime(j.started) }),
                    el("td", { cls: "jtai-num", text: String(j.elapsed) }),
                    el("td", { text: j.model || "" }),
                    el("td", { cls: "jtai-num", text: tokens }),
                    act
                ]));
            });
            pane.appendChild(el("table", { cls: "jtai-table jtai-jobs" }, [
                el("thead", {}, [el("tr", {}, ["jobs_user", "jobs_feature", "jobs_state", "jobs_started", "jobs_secs", "jobs_model", "jobs_tokens", ""]
                    .map(function (k) { return el("th", { cls: /started|secs|tokens/.test(k) ? "jtai-num" : "", text: k ? t(k) : "" }); }))]),
                tb
            ]));
        });
    };

    /* ------------------------------------------------------------ statistics */

    var SVGNS = "http://www.w3.org/2000/svg";
    function svg(tag, attrs) {
        var e = document.createElementNS(SVGNS, tag);
        for (var k in attrs) { if (attrs.hasOwnProperty(k)) { e.setAttribute(k, attrs[k]); } }
        return e;
    }
    // outcome of a request: status colors (fixed), each always paired with its label in the legend and tooltip
    var OUTCOMES = [
        { key: "v_safe", color: "#0aac23" },
        { key: "v_suspicious", color: "#fbb315" },
        { key: "v_malicious", color: "#dc3c3d" },
        { key: "other_done", color: "#257de0" },
        { key: "error", color: "#8a8a8a" },
        { key: "cancelled", color: "#c2c2c2" }
    ];

    function sumDay(day) {
        var o = { n: 0, done: 0, error: 0, cancelled: 0, v_safe: 0, v_suspicious: 0, v_malicious: 0, other_done: 0, secs: 0, inT: 0, outT: 0, raised: 0, killed: 0 };
        for (var f in day.f) {
            var x = day.f[f];
            o.n += x.n || 0; o.done += x.done || 0; o.error += x.error || 0; o.cancelled += x.cancelled || 0;
            o.v_safe += x.v_safe || 0; o.v_suspicious += x.v_suspicious || 0; o.v_malicious += x.v_malicious || 0;
            o.secs += x.secs || 0; o.inT += x["in"] || 0; o.outT += x.out || 0; o.raised += x.raised || 0; o.killed += x.killed || 0;
        }
        o.other_done = Math.max(0, o.done - o.v_safe - o.v_suspicious - o.v_malicious);   // summary / reply
        return o;
    }

    Page.prototype.loadStats = function (days) {
        var self = this, pane = this.panes.stats;
        this.statsDays = days;
        pane.textContent = "";
        pane.appendChild(el("div", { cls: "jtai-loading", text: t("loading") }));
        call({ action: "stats", days: days }, function (st, r) {
            if (st !== 200) { pane.textContent = ""; pane.appendChild(el("div", { cls: "jtai-err", text: t("err_generic") + " (" + (r.error || st) + ")" })); return; }
            self.renderStats(r, days);
        });
    };

    Page.prototype.renderStats = function (r, days) {
        var self = this, pane = this.panes.stats;
        pane.textContent = "";
        // range filter, one row above everything
        var sel = el("select", { on: { change: function () { self.loadStats(parseInt(sel.value, 10)); } } });
        [7, 30, 90].forEach(function (d) {
            var o = el("option", { value: String(d), text: t("stats_days").replace("{0}", function () { return String(d); }) });
            if (d === days) { o.selected = true; }
            sel.appendChild(o);
        });
        pane.appendChild(el("div", { cls: "jtai-filter" }, [sel, el("span", { cls: "jtai-hint", text: t("stats_hint").replace("{0}", function () { return String(r.server || ""); }) })]));

        var rows = (r.days || []).map(function (d) { var s = sumDay(d); s.date = d.date; s.users = d.users; return s; });
        var tot = rows.reduce(function (a, s) {
            for (var k in s) { if (typeof s[k] === "number") { a[k] = (a[k] || 0) + s[k]; } }
            return a;
        }, {});
        var fmt = function (n) { return String(Math.round(n)).replace(/\B(?=(\d{3})+(?!\d))/g, ","); };
        var finished = (tot.done || 0) + (tot.error || 0);
        var tiles = [
            [t("st_requests"), fmt(tot.n || 0)],
            [t("st_success"), finished ? Math.round(100 * (tot.done || 0) / finished) + "%" : "-"],
            [t("st_avg"), tot.done ? (tot.secs / tot.done).toFixed(1) + " " + t("st_sec") : "-"],
            [t("st_users"), fmt(r.distinctUsers || 0)],
            [t("st_flagged"), fmt((tot.v_malicious || 0) + (tot.v_suspicious || 0))],
            [t("st_tokens"), fmt((tot.inT || 0) + (tot.outT || 0))]
        ];
        pane.appendChild(el("div", { cls: "jtai-tiles" }, tiles.map(function (x) {
            return el("div", { cls: "jtai-tile" }, [el("div", { cls: "jtai-tile-v", text: x[1] }), el("div", { cls: "jtai-tile-k", text: x[0] })]);
        })));

        pane.appendChild(el("h3", { text: t("st_chart_daily") }));
        pane.appendChild(this.stackChart(rows));
        pane.appendChild(el("h3", { text: t("st_chart_secs") }));
        pane.appendChild(this.barChart(rows.map(function (s) { return { date: s.date, v: s.done ? s.secs / s.done : 0, n: s.done }; })));

        // breakdowns
        var errs = {}, models = {};
        (r.days || []).forEach(function (d) {
            for (var f in d.f) {
                var x = d.f[f];
                for (var e in (x.errors || {})) { errs[e] = (errs[e] || 0) + x.errors[e]; }
                for (var m in (x.models || {})) { models[m] = (models[m] || 0) + x.models[m]; }
            }
        });
        var kv = function (title, obj, label) {
            var keys = Object.keys(obj).sort(function (a, b) { return obj[b] - obj[a]; });
            var box = el("div", { cls: "jtai-break" }, [el("h3", { text: title })]);
            if (!keys.length) { box.appendChild(el("div", { cls: "jtai-muted", text: t("st_none") })); return box; }
            box.appendChild(el("table", { cls: "jtai-table" }, [el("tbody", {}, keys.slice(0, 20).map(function (k) {
                return el("tr", {}, [el("td", { text: label ? label(k) : k }), el("td", { cls: "jtai-num", text: fmt(obj[k]) })]);
            }))]));
            return box;
        };
        var users = {};
        (r.topUsers || []).forEach(function (u) { users[u.user] = u.n; });
        pane.appendChild(el("div", { cls: "jtai-breaks" }, [
            kv(t("st_errors"), errs, function (k) { return t("jerr_" + k) !== "jerr_" + k ? t("jerr_" + k) : k; }),
            kv(t("st_models"), models),
            kv(t("st_top_users"), users)
        ]));

        // the same numbers as a table
        var det = el("details", { cls: "jtai-details" }, [el("summary", { text: t("st_table") })]);
        var cols = ["date", "n", "v_safe", "v_suspicious", "v_malicious", "other_done", "error", "cancelled", "users"];
        var csvRows = [cols.map(function (c) { return t("col_" + c); })].concat(rows.map(function (s) {
            return cols.map(function (c) { return c === "date" ? s.date : String(s[c] || 0); });
        }));
        det.appendChild(el("div", { cls: "jtai-csvbar" }, [el("button", { type: "button", text: t("st_csv"), on: { click: function () {
            saveCsv("jt-zbr-ai-stats-" + (r.server || "server").replace(/[^A-Za-z0-9.-]/g, "_") + "-" + days + "d-" + todayStamp() + ".csv", csvRows);
        } } })]));
        det.appendChild(el("table", { cls: "jtai-table" }, [
            el("thead", {}, [el("tr", {}, cols.map(function (c) { return el("th", { text: t("col_" + c) }); }))]),
            el("tbody", {}, rows.slice().reverse().map(function (s) {
                return el("tr", {}, cols.map(function (c) { return el("td", { cls: c === "date" ? "" : "jtai-num", text: c === "date" ? s.date : String(s[c] || 0) }); }));
            }))
        ]));
        pane.appendChild(det);
    };

    /* CSV for Excel: UTF-8 with BOM, CRLF, every cell quoted; a cell that a spreadsheet would read as a formula gets a leading ' */
    function csvCell(v) {
        v = String(v == null ? "" : v);
        if (v.length > 1 && /^[=+\-@\t\r]/.test(v) && !/^-?\d+(\.\d+)?$/.test(v)) { v = "'" + v; }
        return '"' + v.replace(/"/g, '""') + '"';
    }
    function saveCsv(name, rows) {
        var text = "\ufeff" + rows.map(function (r) { return r.map(csvCell).join(","); }).join("\r\n") + "\r\n";
        var blob = new Blob([text], { type: "text/csv;charset=utf-8" });
        if (window.navigator && window.navigator.msSaveOrOpenBlob) { window.navigator.msSaveOrOpenBlob(blob, name); return; }
        var url = URL.createObjectURL(blob), a = el("a", { href: url });
        a.download = name;
        a.style.display = "none";
        document.body.appendChild(a);
        a.click();
        setTimeout(function () { document.body.removeChild(a); URL.revokeObjectURL(url); }, 1000);
    }
    function todayStamp() {
        var d = new Date(), p = function (n) { return (n < 10 ? "0" : "") + n; };
        return d.getFullYear() + p(d.getMonth() + 1) + p(d.getDate());
    }

    /* ------------------------------------------------------------ unusual use */

    /* number of warnings in the last 24 hours on the tab */
    Page.prototype.loadAnomalyBadge = function () {
        var self = this;
        call({ action: "anomalies", days: 1 }, function (st, r) {
            var b = self.tabBtns.anomalies;
            b.textContent = t("tab_anomalies");
            if (st === 200 && r.last24h > 0) {
                b.appendChild(el("span", { cls: "jtai-badge", text: String(r.last24h), title: t("an_badge") }));
            }
        });
    };

    Page.prototype.loadAnomalies = function (days) {
        var self = this, pane = this.panes.anomalies;
        this.anomalyDays = days;
        pane.textContent = "";
        pane.appendChild(el("div", { cls: "jtai-loading", text: t("loading") }));
        call({ action: "anomalies", days: days }, function (st, r) {
            pane.textContent = "";
            var sel = el("select", { on: { change: function () { self.loadAnomalies(parseInt(sel.value, 10)); } } });
            [1, 7, 30].forEach(function (d) {
                var o = el("option", { value: String(d), text: t("stats_days").replace("{0}", function () { return String(d); }) });
                if (d === days) { o.selected = true; }
                sel.appendChild(o);
            });
            pane.appendChild(el("div", { cls: "jtai-filter" }, [sel,
                el("span", { cls: "jtai-hint", text: t("an_hint").replace("{0}", function () { return String(r.server || ""); }) })]));
            if (st !== 200) { pane.appendChild(el("div", { cls: "jtai-err", text: t("err_generic") + " (" + (r.error || st) + ")" })); return; }
            var list = r.entries || [];
            self.loadAnomalyBadge();
            if (!list.length) { pane.appendChild(el("div", { cls: "jtai-muted", text: t("an_none") })); return; }
            var typeText = function (k) { return t("an_t_" + k) !== "an_t_" + k ? t("an_t_" + k) : k; };
            var sevText = function (k) { return t("an_s_" + k) !== "an_s_" + k ? t("an_s_" + k) : k; };
            var stamp = function (ms) {
                var d = new Date(ms), p = function (n) { return (n < 10 ? "0" : "") + n; };
                return d.getFullYear() + "-" + p(d.getMonth() + 1) + "-" + p(d.getDate()) + " " + p(d.getHours()) + ":" + p(d.getMinutes());
            };
            var cols = ["an_last", "an_sev", "an_type", "jobs_user", "an_ip", "an_count", "an_detail"];
            var rows = list.map(function (e) {
                return [stamp(e.last), sevText(e.severity), typeText(e.type), e.user || "-", e.ip || "-", String(e.count), e.detail || ""];
            });
            pane.appendChild(el("div", { cls: "jtai-csvbar" }, [el("button", { type: "button", text: t("st_csv"), on: { click: function () {
                saveCsv("jt-zbr-ai-unusual-" + String(r.server || "server").replace(/[^A-Za-z0-9.-]/g, "_") + "-" + days + "d-" + todayStamp() + ".csv",
                    [cols.map(function (c) { return t(c); })].concat(rows));
            } } })]));
            pane.appendChild(el("table", { cls: "jtai-table jtai-anomalies" }, [
                el("thead", {}, [el("tr", {}, cols.map(function (c) { return el("th", { cls: c === "an_count" ? "jtai-num" : "", text: t(c) }); }))]),
                el("tbody", {}, list.map(function (e, i) {
                    return el("tr", { cls: "jtai-sev-" + (/^(high|warn|info)$/.test(e.severity) ? e.severity : "info") }, rows[i].map(function (v, k) {
                        return el("td", { cls: k === 1 ? "jtai-sev" : k === 5 ? "jtai-num" : k === 6 ? "jtai-wrap" : "", text: v });
                    }));
                }))
            ]));
            pane.appendChild(el("p", { cls: "jtai-hint", text: t("an_note") }));
        });
    };

    /* tooltip shared by both charts */
    Page.prototype.tip = function (box, html, x, y) {
        if (!this.tipEl) { this.tipEl = el("div", { cls: "jtai-tip" }); }
        var tip = this.tipEl;
        if (tip.parentNode !== box) { box.appendChild(tip); }
        if (!html) { tip.style.display = "none"; return; }
        tip.textContent = "";
        html.forEach(function (line) { tip.appendChild(el("div", { cls: line.cls || "" }, line.kids || [line.text])); });
        tip.style.display = "block";
        var bw = box.clientWidth, tw = tip.offsetWidth;
        tip.style.left = Math.max(0, Math.min(x + 12, bw - tw - 4)) + "px";
        tip.style.top = Math.max(0, y - 10) + "px";
    };

    /* top of the axis: four gridline steps of 1, 2 or 5 x 10^n, so the labels are round numbers */
    function niceMax(v) {
        if (v <= 0) { return 4; }
        var step = v / 4, p = Math.pow(10, Math.floor(Math.log(step) / Math.LN10)), m = step / p;
        return (m <= 1 ? 1 : m <= 2 ? 2 : m <= 5 ? 5 : 10) * p * 4;
    }
    function shortDate(d) { return d.slice(5).replace("-", "/"); }

    /* plot frame: y gridlines + labels, x labels every few days; returns geometry */
    function frame(svgEl, n, max, W, H, fmtY) {
        var L = 44, R = 8, T = 8, B = 22, pw = W - L - R, ph = H - T - B;
        for (var i = 0; i <= 4; i++) {
            var v = max * i / 4, y = T + ph - ph * i / 4;
            svgEl.appendChild(svg("line", { x1: L, x2: W - R, y1: y, y2: y, stroke: i === 0 ? "#c2c2c2" : "#e7e7e7", "stroke-width": 1 }));
            var tx = svg("text", { x: L - 6, y: y + 4, "text-anchor": "end", "font-size": 11, fill: "#666" });
            tx.textContent = fmtY(v);
            svgEl.appendChild(tx);
        }
        return { L: L, T: T, pw: pw, ph: ph, step: pw / n, B: B };
    }
    function xLabels(svgEl, rows, g, H) {
        var every = rows.length <= 10 ? 1 : rows.length <= 31 ? 5 : 15;
        rows.forEach(function (s, i) {
            if (i % every !== 0 && i !== rows.length - 1) { return; }
            var tx = svg("text", { x: g.L + g.step * (i + 0.5), y: H - 6, "text-anchor": "middle", "font-size": 11, fill: "#666" });
            tx.textContent = shortDate(s.date);
            svgEl.appendChild(tx);
        });
    }
    /* bar from (x, yTop) down to yBottom; rounded top corners when top is true */
    function barPath(x, w, y0, y1, top) {
        var r = top ? Math.min(4, w / 2, (y1 - y0)) : 0;
        return "M" + x + "," + y1 + "V" + (y0 + r) + (r ? "Q" + x + "," + y0 + " " + (x + r) + "," + y0 : "") +
            "H" + (x + w - r) + (r ? "Q" + (x + w) + "," + y0 + " " + (x + w) + "," + (y0 + r) : "") + "V" + y1 + "Z";
    }

    Page.prototype.stackChart = function (rows) {
        var self = this, W = 820, H = 220;
        var box = el("div", { cls: "jtai-chart" });
        var legend = el("div", { cls: "jtai-legend" }, OUTCOMES.map(function (o) {
            var sw = el("span", { cls: "jtai-sw" });
            sw.style.background = o.color;
            return el("span", { cls: "jtai-lg" }, [sw, t("out_" + o.key)]);
        }));
        box.appendChild(legend);
        var s = svg("svg", { viewBox: "0 0 " + W + " " + H, width: "100%", role: "img", "aria-label": t("st_chart_daily") });
        var max = niceMax(Math.max.apply(null, rows.map(function (r) { return r.n; }).concat([1])));
        var g = frame(s, rows.length, max, W, H, function (v) { return String(Math.round(v)); });
        var bw = Math.max(2, Math.min(28, g.step - 2));
        rows.forEach(function (r, i) {
            var x = g.L + g.step * i + (g.step - bw) / 2, base = g.T + g.ph;
            var segs = OUTCOMES.filter(function (o) { return r[o.key] > 0; });
            segs.forEach(function (o, k) {
                var hgt = g.ph * r[o.key] / max;
                var y0 = base - hgt;
                var y1 = k > 0 ? base - 2 : base;   // 2px surface gap between stacked segments
                if (y1 - y0 < 1) { y0 = y1 - 1; }   // a tiny count stays visible
                s.appendChild(svg("path", { d: barPath(x, bw, y0, y1, k === segs.length - 1), fill: o.color }));
                base = y0;
            });
            // hit target: the whole column
            var hit = svg("rect", { x: g.L + g.step * i, y: g.T, width: g.step, height: g.ph, fill: "transparent" });
            hit.addEventListener("mousemove", function (ev) {
                var rc = box.getBoundingClientRect();
                var lines = [{ cls: "jtai-tip-h", text: r.date + "  " + t("col_n") + " " + r.n }];
                OUTCOMES.forEach(function (o) {
                    if (!r[o.key]) { return; }
                    var sw = el("span", { cls: "jtai-sw" });
                    sw.style.background = o.color;
                    lines.push({ kids: [sw, t("out_" + o.key) + " " + r[o.key]] });
                });
                self.tip(box, lines, ev.clientX - rc.left, ev.clientY - rc.top);
            });
            hit.addEventListener("mouseleave", function () { self.tip(box, null); });
            s.appendChild(hit);
        });
        xLabels(s, rows, g, H);
        box.appendChild(s);
        return box;
    };

    Page.prototype.barChart = function (pts) {
        var self = this, W = 820, H = 180;
        var box = el("div", { cls: "jtai-chart" });
        var s = svg("svg", { viewBox: "0 0 " + W + " " + H, width: "100%", role: "img", "aria-label": t("st_chart_secs") });
        var max = niceMax(Math.max.apply(null, pts.map(function (p) { return p.v; }).concat([1])));
        var g = frame(s, pts.length, max, W, H, function (v) { return v >= 10 ? String(Math.round(v)) : v.toFixed(1); });
        var bw = Math.max(2, Math.min(28, g.step - 2));
        pts.forEach(function (p, i) {
            var x = g.L + g.step * i + (g.step - bw) / 2, base = g.T + g.ph;
            if (p.v > 0) {
                s.appendChild(svg("path", { d: barPath(x, bw, base - g.ph * p.v / max, base, true), fill: "#257de0" }));
            }
            var hit = svg("rect", { x: g.L + g.step * i, y: g.T, width: g.step, height: g.ph, fill: "transparent" });
            hit.addEventListener("mousemove", function (ev) {
                var rc = box.getBoundingClientRect();
                self.tip(box, [{ cls: "jtai-tip-h", text: p.date }, { text: p.n ? t("st_avg") + " " + p.v.toFixed(1) + " " + t("st_sec") + " (" + p.n + ")" : t("st_none") }],
                    ev.clientX - rc.left, ev.clientY - rc.top);
            });
            hit.addEventListener("mouseleave", function () { self.tip(box, null); });
            s.appendChild(hit);
        });
        xLabels(s, pts, g, H);
        box.appendChild(s);
        return box;
    };

    Page.prototype.addServer = function (s) {
        var self = this;
        if (this.serverRows.length >= 5) { return; }
        s = s || { id: "s" + Math.random().toString(36).slice(2, 8), name: "", url: "http://", hasKey: false };
        var row = { id: s.id, hasKey: !!s.hasKey, origUrl: s.url || "" };
        row.name = input("text", s.name, { maxlength: 40, cls: "jtai-name" });
        row.url = input("text", s.url, { maxlength: 300, cls: "jtai-url", placeholder: "http://192.0.2.10:11434/v1" });
        row.key = input("password", "", { maxlength: 500, autocomplete: "new-password",
            placeholder: s.hasKey ? (s.keyUnreadable ? t("key_unreadable") : t("key_set")) : t("key_none") });
        row.clear = input("checkbox", false);
        row.result = el("div", { cls: "jtai-test" });
        // an API key over plain http:// travels unencrypted on the network
        row.plainWarn = el("div", { cls: "jtai-warn jtai-small", text: t("key_plain_http") });
        var checkPlain = function () {
            var plain = /^http:\/\//i.test(row.url.value.trim()) && (row.key.value || (row.hasKey && !row.clear.checked));
            row.plainWarn.style.display = plain ? "" : "none";
        };
        row.url.addEventListener("input", checkPlain);
        row.key.addEventListener("input", checkPlain);
        row.clear.addEventListener("change", checkPlain);
        var testBtn = el("button", { type: "button", text: t("test"), on: { click: function () { self.test(row); } } });
        var delBtn = el("button", { type: "button", text: t("remove"), on: { click: function () {
            self.serverRows.splice(self.serverRows.indexOf(row), 1);
            self.srvList.removeChild(row.box);
            self.refreshServerChoices();
        } } });
        row.name.addEventListener("input", function () { self.refreshServerChoices(); });
        // a new URL or key may mean other models: ask again when the field is left
        row.url.addEventListener("change", function () { self.forgetModels(row); });
        row.key.addEventListener("change", function () { self.forgetModels(row); });
        row.box = el("div", { cls: "jtai-server" }, [
            field(t("srv_name"), row.name),
            field(t("srv_url"), row.url, t("srv_url_hint")),
            field(t("srv_key"), row.key, t("srv_key_hint")),
            row.hasKey ? el("label", { cls: "jtai-check" }, [row.clear, t("key_clear")]) : null,
            row.plainWarn,
            el("div", { cls: "jtai-row" }, [testBtn, delBtn]),
            row.result
        ]);
        checkPlain();
        this.serverRows.push(row);
        this.srvList.appendChild(row.box);
        this.addBtn.disabled = this.serverRows.length >= 5;
        this.refreshServerChoices();
    };

    Page.prototype.featureRow = function (name, f) {
        var self = this, r = { name: name };
        r.enabled = input("checkbox", f.enabled);
        r.server = el("select");
        r.serverValue = f.server;
        // model: a drop-down filled from the chosen server's model list; "other" shows a text field
        r.modelValue = f.model || "";
        r.model = el("select", { cls: "jtai-model" });
        r.modelCustom = input("text", "", { maxlength: 100, cls: "jtai-model-custom", placeholder: t("model_custom_ph") });
        r.modelState = el("div", { cls: "jtai-hint" });
        r.model.addEventListener("change", function () {
            if (r.model.value === OTHER) {
                r.modelCustom.value = r.modelValue;
                r.modelCustom.style.display = "";
                r.modelCustom.focus();
            } else {
                r.modelValue = r.model.value;
                r.modelCustom.style.display = "none";
            }
        });
        r.modelCustom.addEventListener("input", function () { r.modelValue = r.modelCustom.value.trim(); });
        r.think = el("select");
        ["", "none", "low", "medium", "high"].forEach(function (v) {
            var o = el("option", { value: v, text: t("think_" + v) });
            if ((f.think || "") === v) { o.selected = true; }
            r.think.appendChild(o);
        });
        r.maxTokens = input("number", f.maxTokens, { min: 256, max: 16384 });
        r.timeoutSec = input("number", f.timeoutSec, { min: 10, max: 600 });
        r.external = input("checkbox", f.external);
        r.cos = input("text", (f.cos || []).join(", "), { placeholder: t("cos_all") });
        r.server.addEventListener("change", function () { self.fillModels(r); });
        r.extLine = el("label", { cls: "jtai-check" }, [r.external, t("feat_external")]);
        // AI search not set up yet ("auto"): it follows the mail features until one of its fields is changed here
        r.auto = !!f.auto;
        r.autoNote = el("div", { cls: "jtai-hint jtai-auto", text: r.auto ? t("feat_search_auto") : "" });
        if (r.auto) {
            var manual = function () { r.auto = false; r.autoNote.textContent = ""; };
            [r.enabled, r.server, r.model, r.modelCustom, r.think, r.maxTokens, r.timeoutSec, r.external, r.cos].forEach(function (x) {
                x.addEventListener("change", manual);
                x.addEventListener("input", manual);
            });
        }
        this.featureRows[name] = r;
        return el("div", { cls: "jtai-feature" }, [
            el("h3", {}, [el("label", { cls: "jtai-check" }, [r.enabled, t("feat_" + name)])]),
            el("div", { cls: "jtai-hint", text: t("feat_" + name + "_hint") }), r.autoNote,
            field(t("feat_server"), r.server),
            field(t("feat_model"), el("span", { cls: "jtai-model-box" }, [r.model, r.modelCustom]), t("feat_model_hint")), r.modelState,
            field(t("feat_think"), r.think, t("feat_think_hint")),
            field(t("feat_tokens"), r.maxTokens, t("feat_tokens_hint")),
            field(t("feat_timeout"), r.timeoutSec, t("feat_timeout_hint")),
            field(t("feat_cos"), r.cos, t("feat_cos_hint")),
            r.extLine
        ]);
    };

    /* AI search that finds nothing: at most N searches with relaxed criteria (0 = off), and which ways (settings before 1.1.2: all) */
    Page.prototype.relaxRow = function (R) {
        var self = this;
        R = R || {};
        var max = typeof R.max === "number" ? R.max : 4;
        var steps = R.steps instanceof Array ? R.steps : RELAX_STEPS;
        this.relax = { max: input("number", max, { min: 0, max: 4, step: 1, cls: "jtai-relax-max" }), steps: {} };
        var box = el("div", { cls: "jtai-relax-steps" });
        RELAX_STEPS.forEach(function (k) {
            var cb = input("checkbox", steps.indexOf(k) >= 0, { "data-step": k });
            self.relax.steps[k] = cb;
            box.appendChild(el("label", { cls: "jtai-check" }, [cb, t("relax_" + k)]));
            box.appendChild(el("div", { cls: "jtai-hint", text: t("relax_" + k + "_hint") }));
        });
        box.appendChild(el("div", { cls: "jtai-hint jtai-relax-note", text: t("relax_steps_hint") }));
        // 0 = off: the ways do not apply, but keep what is checked
        var off = function () {
            var none = self.relax.max.value.trim() === "0";
            RELAX_STEPS.forEach(function (k) { self.relax.steps[k].disabled = none; });
        };
        this.relax.max.addEventListener("input", off);
        this.relax.max.addEventListener("change", off);
        off();
        return el("div", { cls: "jtai-feature jtai-relax" }, [
            el("h3", { text: t("relax_title") }),
            el("div", { cls: "jtai-hint", text: t("relax_hint") }),
            field(t("relax_max"), this.relax.max, t("relax_max_hint")),
            el("div", { cls: "jtai-field" }, [el("label", { text: t("relax_steps") }), box])
        ]);
    };

    Page.prototype.refreshServerChoices = function () {
        var self = this;
        if (!this.featureRows) { return; }
        FEATURES.forEach(function (name) {
            var r = self.featureRows[name];
            if (!r) { return; }
            var keep = r.server.value || r.serverValue;
            r.server.textContent = "";
            r.server.appendChild(el("option", { value: "", text: "\u2014" }));
            self.serverRows.forEach(function (s) {
                var o = el("option", { value: s.id, text: s.name.value || s.id });
                if (s.id === keep) { o.selected = true; }
                r.server.appendChild(o);
            });
            self.fillModels(r);
        });
    };

    Page.prototype.serverRow = function (id) {
        for (var i = 0; i < this.serverRows.length; i++) { if (this.serverRows[i].id === id) { return this.serverRows[i]; } }
        return null;
    };

    function llmError(code) {
        return t("llm_" + code) !== "llm_" + code ? t("llm_" + code) : t("err_generic") + " (" + code + ")";
    }

    /* asks the server for its model list (once per server; again after its URL or key changed) */
    Page.prototype.loadModels = function (row) {
        var self = this, req = {};
        this.models[row.id] = { state: "loading", list: [], req: req };
        call({ action: "models", server: this.serverPayload(row, false), allowExternal: this.extCb.checked }, function (st, r) {
            if (self.models[row.id] && self.models[row.id].req !== req) { return; }   // stale answer
            self.models[row.id] = st === 200 && r.ok ? { state: "ok", list: r.models || [] }
                : { state: "err", list: [], error: st === 200 ? r.error : (r.error || "http_" + st) };
            self.refreshModels(row.id);
        });
    };

    Page.prototype.forgetModels = function (row) {
        delete this.models[row.id];
        this.refreshModels(row.id);
    };

    Page.prototype.refreshModels = function (serverId) {
        for (var n in this.featureRows) {
            if (this.featureRows[n].server.value === serverId) { this.fillModels(this.featureRows[n]); }
        }
    };

    Page.prototype.fillModels = function (r) {
        var srv = r.server.value, cur = r.modelValue, row = this.serverRow(srv);
        r.model.textContent = "";
        r.modelCustom.style.display = "none";
        if (!srv || !row) {
            r.model.appendChild(el("option", { value: "", text: t("model_pick_server") }));
            r.model.disabled = true;
            r.modelState.textContent = "";
            return;
        }
        r.model.disabled = false;
        var m = this.models[srv];
        if (!m) { this.loadModels(row); m = this.models[srv]; }
        var list = m.list.slice().sort();
        r.model.appendChild(el("option", { value: "", text: t("model_choose") }));
        list.forEach(function (x) { r.model.appendChild(el("option", { value: x, text: x })); });
        var listed = list.indexOf(cur) >= 0;
        if (cur && !listed && m.state !== "err") {
            r.model.appendChild(el("option", { value: cur, text: cur + (m.state === "ok" ? "  " + t("model_not_listed") : "") }));
            listed = true;
        }
        r.model.appendChild(el("option", { value: OTHER, text: t("model_other") }));
        if (cur && !listed) {
            r.model.value = OTHER;
            r.modelCustom.value = cur;
            r.modelCustom.style.display = "";
        } else {
            r.model.value = cur;
        }
        r.modelState.className = "jtai-hint" + (m.state === "err" ? " jtai-err" : "");
        r.modelState.textContent = m.state === "loading" ? t("model_loading")
            : m.state === "err" ? t("model_list_failed") + ": " + llmError(m.error)
            : t("model_count").replace("{0}", function () { return String(list.length); });
    };

    function modelOf(r) {
        return (r.model.value === OTHER ? r.modelCustom.value : r.model.value).trim();
    }

    Page.prototype.refreshExternal = function () {
        var on = this.extCb.checked;
        this.extWarn.style.display = on ? "" : "none";
        for (var n in this.featureRows) { this.featureRows[n].extLine.style.display = on ? "" : "none"; }
    };

    Page.prototype.serverPayload = function (row, forSave) {
        var o = { id: row.id, name: row.name.value.trim(), url: row.url.value.trim() };
        if (row.key.value) { o.key = row.key.value; }
        else if (forSave && row.clear.checked) { o.key = ""; }
        return o;
    };

    Page.prototype.test = function (row) {
        var self = this;
        var model = "";
        for (var n in this.featureRows) {
            var fr = this.featureRows[n];
            if (fr.server.value === row.id && modelOf(fr)) { model = modelOf(fr); break; }
        }
        row.result.className = "jtai-test";
        row.result.textContent = t("testing") + (model ? " (" + model + ")" : "");
        call({ action: "test", server: this.serverPayload(row, false), model: model, allowExternal: this.extCb.checked }, function (st, r) {
            if (st !== 200) { row.result.className = "jtai-test jtai-err"; row.result.textContent = t("err_generic") + " (" + (r.error || st) + ")"; return; }
            if (r.models) { self.models[row.id] = { state: "ok", list: r.models }; self.refreshModels(row.id); }
            if (!r.ok) {
                row.result.className = "jtai-test jtai-err";
                row.result.textContent = t("test_fail") + ": " + (t("llm_" + r.error) !== "llm_" + r.error ? t("llm_" + r.error) : r.error);
                return;
            }
            var lines = [t("test_models").replace("{0}", function () { return String(r.models ? r.models.length : 0); })];
            if (model) {
                lines.push(r.modelFound === false ? t("test_model_missing").replace("{0}", function () { return String(model); }) : t("test_json_ok").replace("{0}", function () { return String(r.model || model); }).replace("{1}", r.seconds).replace("{2}", r.schemaMode));
            } else {
                lines.push(t("test_no_model"));
            }
            if (r.external) { lines.push(t("test_external")); }
            row.result.className = "jtai-test " + (r.modelFound === false ? "jtai-err" : "jtai-ok");
            row.result.textContent = lines.join("  ");
        });
    };

    Page.prototype.collect = function () {
        var self = this;
        var out = { servers: [], allowExternal: this.extCb.checked, features: {}, limits: {} };
        if (typeof this.data.rev === "number") { out.rev = this.data.rev; }   // refused if someone saved meanwhile
        this.serverRows.forEach(function (row) { out.servers.push(self.serverPayload(row, true)); });
        FEATURES.forEach(function (name) {
            var r = self.featureRows[name];
            out.features[name] = {
                enabled: r.enabled.checked, server: r.server.value, model: r.server.value ? modelOf(r) : "",
                maxTokens: parseInt(r.maxTokens.value, 10), timeoutSec: parseInt(r.timeoutSec.value, 10), think: r.think.value,
                external: r.external.checked,
                cos: r.cos.value.split(",").map(function (s) { return s.trim(); }).filter(function (s) { return s; })
            };
            if (r.auto) { out.features[name].auto = true; }   // not changed here: the server keeps following the mail features
        });
        out.history = { enabled: this.hist.enabled.checked,
            cos: this.hist.cos.value.split(",").map(function (s) { return s.trim(); }).filter(function (s) { return s; }) };
        // a whole number only; anything else goes as null and the server names the field
        var rm = this.relax.max.value.trim();
        out.searchRelax = { max: /^[0-9]{1,2}$/.test(rm) ? parseInt(rm, 10) : null,
            steps: RELAX_STEPS.filter(function (k) { return self.relax.steps[k].checked; }) };
        for (var k in this.lim) { out.limits[k] = parseInt(this.lim[k].value, 10); }
        return out;
    };

    Page.prototype.save = function () {
        var self = this;
        this.status(t("saving"));
        call({ action: "save", settings: this.collect() }, function (st, r) {
            if (st === 200) {
                self.data = r.settings;
                self.version = r.version;
                self.rejectedRev = r.rejected ? (typeof r.rejectedRev === "number" ? String(r.rejectedRev) : "") : null;
                self.rejectedCode = r.rejectedCode === "old" || r.rejectedCode === "malformed" ? r.rejectedCode : "sig";
                var models = self.models;
                self.render();
                self.models = models;
                self.refreshServerChoices();
                self.status(t("saved"), "ok");
            } else if (st === 409 && r.error === "stale") {
                self.status(t("err_stale"), "err");
            } else if (r.field) {
                self.status(t("err_invalid") + ": " + (t("field_" + r.field.replace(/\./g, "_")) !== "field_" + r.field.replace(/\./g, "_") ? t("field_" + r.field.replace(/\./g, "_")) : r.field), "err");
            } else {
                self.status(t("err_generic") + " (" + (r.error || st) + ")", "err");
            }
        });
    };

    /* ------------------------------------------------------------ admin console wiring */

    function JtZbrAiView(parent) {
        if (arguments.length === 0) { return; }
        ZaTabView.call(this, parent, "JtZbrAiView");
        this.setScrollStyle(Dwt.SCROLL);
        this._localXModel = new XModel({ items: [] });
        this._localXForm = new XForm({ items: [] }, this._localXModel, null, this);
        this._localXForm.setController(this);
        this._localXForm.draw();
        this._localXForm.setInstance({});
        this._drawn = true;
        var root = document.createElement("div");
        root.className = "jtai-page";
        injectCss();
        this.getHtmlElement().appendChild(root);
        this.page = new Page(root);
    }
    JtZbrAiView.prototype = new ZaTabView();
    JtZbrAiView.prototype.constructor = JtZbrAiView;
    ZaTabView.XFormModifiers["JtZbrAiView"] = [];
    JtZbrAiView.prototype.getTabIcon = function () { return "Configure"; };
    JtZbrAiView.prototype.getTabTitle = function () { return "jt-zbr-ai"; };
    JtZbrAiView.prototype.getTitle = function () { return "jt-zbr-ai"; };

    function JtZbrAiController(appCtxt, container) {
        ZaController.call(this, appCtxt, container, "JtZbrAiController");
        this.tabConstructor = JtZbrAiView;
    }
    JtZbrAiController.prototype = new ZaController();
    JtZbrAiController.prototype.constructor = JtZbrAiController;
    ZaController.initToolbarMethods["JtZbrAiController"] = [];
    ZaController.setViewMethods["JtZbrAiController"] = [];
    JtZbrAiController.prototype.show = function () {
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

    ZaZimbraAdmin._JT_ZBR_AI_VIEW = ZaZimbraAdmin.VIEW_INDEX++;
    ZaApp.prototype.getJtZbrAiController = function () {
        if (this._controllers[ZaZimbraAdmin._JT_ZBR_AI_VIEW] == null) {
            this._controllers[ZaZimbraAdmin._JT_ZBR_AI_VIEW] = new JtZbrAiController(this._appCtxt, this._container);
        }
        return this._controllers[ZaZimbraAdmin._JT_ZBR_AI_VIEW];
    };

    function treeListener() {
        var c = ZaApp.getInstance().getJtZbrAiController();
        if (ZaApp.getInstance().getCurrentController()) {
            ZaApp.getInstance().getCurrentController().switchToNextView(c, JtZbrAiController.prototype.show, []);
        } else {
            c.show();
        }
    }

    function treeModifier(tree) {
        if (!isGlobalAdmin()) { return; }   // the server enforces this too
        if (window.appNewUI === false) { return; }
        tree.addTreeItemData(new ZaTreeItemData({
            parent: ZaTree.getPathByArray([ZaMsg.OVP_home, ZaMsg.OVP_configure]),
            id: ZaId.getTreeItemId(ZaId.PANEL_APP, "adminHV", null, "JtZbrAiHV"),
            text: "jt-zbr-ai",
            mappingId: ZaZimbraAdmin._JT_ZBR_AI_VIEW
        }));
        if (ZaOverviewPanelController.overviewTreeListeners) {
            ZaOverviewPanelController.overviewTreeListeners[ZaZimbraAdmin._JT_ZBR_AI_VIEW] = treeListener;
        }
    }
    if (ZaOverviewPanelController.treeModifiers) {
        ZaOverviewPanelController.treeModifiers.push(treeModifier);
    }
})();
}
