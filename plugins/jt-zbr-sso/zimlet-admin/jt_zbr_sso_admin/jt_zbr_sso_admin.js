/*
 * jt-zbr-sso: page in the Zimbra Administration Console (global administrators only).
 * Copyright (C) Jason Cheng. AGPL-3.0.
 *
 * Adds "jt-zbr-sso" under Home > Configure: state of the server, the identity provider of each mail domain,
 * and the links between accounts and people at the provider. It talks only to /service/extension/jt-zbr-sso-admin on the admin port; the
 * server checks again that the caller is a global administrator. All text is inserted with textContent.
 */
if (window.ZaSettings && ZaSettings.EnabledZimlet && ZaSettings.EnabledZimlet["jt_zbr_sso_admin"]) {
(function () {
    var M = window.jt_zbr_sso_admin || {};
    var URL_ = "/service/extension/jt-zbr-sso-admin";

    function t(key, a) {
        var s = M[key] || key;
        return a === undefined ? s : s.replace("{0}", String(a));
    }

    /* the Administration Console does not load zimlet CSS files: the style is embedded at build time */
    function injectCss() {
        if (document.getElementById("jtss-css")) { return; }
        var st = document.createElement("style");
        st.id = "jtss-css";
        st.textContent = __CSS__;
        document.getElementsByTagName("head")[0].appendChild(st);
    }

    function isGlobalAdmin() {
        try { return ZaZimbraAdmin.isGlobalAdmin(); } catch (e) { return false; }
    }

    function call(body, cb) {
        var x = new XMLHttpRequest();
        x.open("POST", URL_, true);
        x.setRequestHeader("Content-Type", "application/json");
        x.setRequestHeader("X-JtZbrSso", "1");
        if (window.csrfToken) { x.setRequestHeader("X-Zimbra-Csrf-Token", window.csrfToken); }
        x.onreadystatechange = function () {
            if (x.readyState !== 4) { return; }
            var r = null;
            try { r = JSON.parse(x.responseText); } catch (e) { r = { error: "http_" + x.status }; }
            cb(x.status, r || {});
        };
        x.send(JSON.stringify(body));
    }

    function el(tag, attrs, kids) {
        var e = document.createElement(tag), k, ev;
        for (k in attrs || {}) {
            if (k === "text") { e.textContent = attrs[k]; }
            else if (k === "cls") { e.className = attrs[k]; }
            else if (k === "on") { for (ev in attrs.on) { e.addEventListener(ev, attrs.on[ev]); } }
            else { e.setAttribute(k, attrs[k]); }
        }
        (kids || []).forEach(function (c) { if (c) { e.appendChild(c); } });
        return e;
    }

    function errorText(r) {
        var k = "err_" + r.error;
        return M[k] ? t(k) : t("err_generic", r.error || "?");
    }

    function Page(root) {
        this.root = root;
        this.open = null;   // the domain whose settings are shown
        this.load();
    }

    Page.prototype.load = function (message, bad) {
        var self = this;
        if (!this.data) {
            this.root.textContent = "";
            this.root.appendChild(el("div", { text: t("loading") }));
        }
        call({ action: "status" }, function (st, r) {
            if (st !== 200) {
                self.data = null;
                self.root.textContent = "";
                self.root.appendChild(el("div", { cls: "jtss-err", text: errorText(r) }));
                return;
            }
            self.render(r, message, bad);
        });
    };

    Page.prototype.say = function (where, msg, bad) {
        where.textContent = msg || "";
        where.className = "jtss-status " + (bad ? "jtss-err" : "jtss-ok");
    };

    function problemText(p) {
        var i = p.indexOf(":"), key = i < 0 ? p : p.substring(0, i), domain = i < 0 ? "" : p.substring(i + 1);
        return (domain ? domain + ": " : "") + (M["problem_" + key] ? t("problem_" + key) : key);
    }

    Page.prototype.render = function (d, message, bad) {
        var self = this, root = this.root;
        this.data = d;
        root.textContent = "";
        root.appendChild(el("div", {}, [el("h1", { text: "jt-zbr-sso" }), el("span", { cls: "jtss-ver", text: "v" + d.version }),
            el("p", { cls: "jtss-intro", text: t("intro") })]));
        var state = el("div", { cls: "jtss-section" }, [el("h2", { text: t("state") })]);
        d.problems.forEach(function (p) { state.appendChild(el("div", { cls: "jtss-warn", text: problemText(p) })); });
        if (!d.problems.length) { state.appendChild(el("div", { cls: "jtss-good", text: t("all_good") })); }
        if (d.servers > 1) { state.appendChild(el("div", { cls: "jtss-hint", text: t("several_servers", d.server) })); }
        root.appendChild(state);

        var table = el("table", { cls: "jtss-table" }, [el("tr", {}, [el("th", { text: t("domain") }), el("th", { text: t("mode") }), el("th", { text: t("provider") }), el("th")])]);
        this.status = el("div", { cls: "jtss-status" });
        d.domains.forEach(function (x) { table.appendChild(self.domainRow(x)); });
        root.appendChild(el("div", { cls: "jtss-section" }, [el("h2", { text: t("domains") }), el("div", { cls: "jtss-hint", text: t("domains_hint") }), table, this.status]));
        if (message) { this.say(this.status, message, bad); }

        this.detail = el("div");
        root.appendChild(this.detail);
        d.domains.forEach(function (x) { if (x.name === self.open && !x.gone) { self.renderDomain(x); } });
    };

    /* after a change: the server sends the whole new state */
    Page.prototype.changed = function (st, r, message) {
        if (st === 200) { this.render(r, r.page_fresh === false ? message + " " + t("page_old") : message); }
        else { this.say(this.status, errorText(r), true); }
        return st === 200;
    };

    Page.prototype.domainRow = function (x) {
        var self = this, cell;
        if (x.gone) {   // the domain was deleted or has a new name
            return el("tr", {}, [el("td", { text: x.name }), el("td", {}, [el("span", { cls: "jtss-hint", text: t("domain_gone") })]), el("td"),
                el("td", {}, [el("button", { type: "button", cls: "jtss-danger", text: t("delete_settings"), "aria-label": t("delete_settings") + ": " + x.name, on: { click: function () {
                    if (window.confirm(t("confirm_delete", x.name))) {
                        call({ action: "remove", domain: x.name }, function (st, r) { self.changed(st, r, t("saved")); });
                    }
                } } })])]);
        }
        if (x.settings) {
            cell = el("select", { "aria-label": x.name + ": " + t("mode") });
            ["off", "optional", "required"].forEach(function (m) {
                var o = el("option", { value: m, text: t("mode_" + m) });
                if (m === x.mode) { o.selected = true; }
                if (m !== "off" && m !== x.mode && !x.tested) { o.disabled = true; }
                cell.appendChild(o);
            });
            cell.addEventListener("change", function () {
                var m = cell.value;
                if ((m === "required" || x.mode === "required") && !window.confirm(t(m === "required" ? "confirm_required" : "confirm_leave", x.name))) {
                    cell.value = x.mode;
                    return;
                }
                self.say(self.status, t("saving"));
                call({ action: "mode", domain: x.name, mode: m }, function (st, r) {
                    if (!self.changed(st, r, t("saved"))) { cell.value = x.mode; }
                });
            });
        } else {
            cell = el("span", { cls: "jtss-hint", text: t("not_set_up") });
        }
        return el("tr", x.name === this.open ? { cls: "jtss-on" } : {}, [el("td", { text: x.name }), el("td", {}, [cell, x.settings && (x.draft || !x.tested) ? el("div", { cls: "jtss-hint", text: t(x.draft ? "draft" : "test_first") }) : null]),
            el("td", { text: x.settings ? x.settings.issuer : "" }),
            el("td", {}, [el("button", { type: "button", text: t(x.settings ? "edit" : "set_up"), "aria-label": t(x.settings ? "edit" : "set_up") + ": " + x.name, on: { click: function () {
                self.open = self.open === x.name ? null : x.name;
                self.render(self.data);
            } } })])]);
    };

    var DEFAULTS = { issuer: "", client_id: "", base_url: "", subject_claim: "sub", first_link: "email", codes_days: 30, old_password_until: 0, local: [], ca: "",
        protocol: "oidc", saml_url: "", saml_certs: "", mail_attribute: "", logout_url: "", saml_signed: false };
    /* fields that belong to one protocol only */
    var OIDC = ["client_id", "client_secret", "ca"], SAML = ["metadata", "saml_url", "saml_certs", "mail_attribute", "logout_url", "saml_signed"];

    function pad(n) { return (n < 10 ? "0" : "") + n; }

    Page.prototype.renderDomain = function (x) {
        var self = this, s = x.settings || DEFAULTS, inputs = {}, form = el("div", { cls: "jtss-form" });
        var rows = {}, saml = s.protocol === "saml";
        function add(key, input) {
            var id = "jtss-" + key, n = form.childNodes.length;
            input.id = id;
            inputs[key] = input;
            form.appendChild(el("label", { "for": id, text: t("f_" + key) }));
            form.appendChild(el("div", {}, [input, M["h_" + key] ? el("div", { cls: "jtss-hint", text: t("h_" + key) }) : null]));
            rows[key] = [form.childNodes[n], form.childNodes[n + 1]];
        }
        /* label and hint of a field that both protocols have */
        function name(key, as) {
            var h = rows[key][1].getElementsByTagName("div")[0];
            rows[key][0].textContent = t("f_" + as);
            if (h) { h.textContent = M["h_" + as] ? t("h_" + as) : ""; }
        }
        function text(key, value, type) { add(key, el("input", { type: type || "text", value: value, autocomplete: type === "password" ? "new-password" : "off" })); }
        function choice(key, value, list) {
            var c = el("select");
            list.forEach(function (v) { var o = el("option", { value: v, text: t(key + "_" + v) }); if (v === value) { o.selected = true; } c.appendChild(o); });
            add(key, c);
        }
        function area(key, value, rows) { var a = el("textarea", { rows: String(rows), spellcheck: "false" }); a.value = value; add(key, a); }
        choice("protocol", s.protocol, ["oidc", "saml"]);
        area("metadata", "", 3);
        text("issuer", s.issuer);
        text("saml_url", s.saml_url);
        area("saml_certs", s.saml_certs, 4);
        choice("saml_signed", s.saml_signed ? "yes" : "no", ["no", "yes"]);
        text("client_id", s.client_id);
        text("client_secret", "", "password");
        if (x.settings) { inputs.client_secret.setAttribute("placeholder", t("secret_kept")); }
        text("base_url", s.base_url || (x.host ? "https://" + x.host : ""));
        choice("subject_claim", saml ? "sub" : s.subject_claim, ["sub", "oid"]);
        text("saml_subject", saml ? s.subject_claim : "nameid");
        choice("first_link", s.first_link, ["off", "email", "upn"]);
        text("mail_attribute", s.mail_attribute);
        text("codes_days", String(s.codes_days));
        area("local", s.local.join("\n"), 3);
        var until = new Date(s.old_password_until);
        text("old_password_until", s.old_password_until > new Date().getTime() ? until.getFullYear() + "-" + pad(until.getMonth() + 1) + "-" + pad(until.getDate()) : "");
        area("ca", s.ca, 4);
        text("logout_url", s.logout_url);
        function fit() {
            saml = inputs.protocol.value === "saml";
            function show(keys, on) { keys.forEach(function (k) { rows[k][0].style.display = rows[k][1].style.display = on ? "" : "none"; }); }
            show(OIDC, !saml);
            show(SAML, saml);
            show(["subject_claim"], !saml);
            show(["saml_subject"], saml);
            name("issuer", saml ? "saml_issuer" : "issuer");
            var o = inputs.first_link.options;
            o[1].textContent = t(saml ? "first_link_saml" : "first_link_email");
            o[2].disabled = saml;
            if (saml && inputs.first_link.value === "upn") { inputs.first_link.value = "off"; }
        }
        inputs.protocol.addEventListener("change", fit);
        fit();

        var status = this.formStatus = el("div", { cls: "jtss-status" });
        function save() {
            var v = {}, k, day = /^(\d{4})-(\d\d)-(\d\d)$/.exec(inputs.old_password_until.value.trim());
            for (k in inputs) { v[k] = inputs[k].value; inputs[k].className = ""; }
            v.subject_claim = saml ? v.saml_subject : v.subject_claim;
            delete v.saml_subject;
            v.saml_signed = v.saml_signed === "yes";
            if (!saml) { delete v.metadata; }
            v.local = v.local.split(/[\s,;]+/).filter(function (a) { return a; });
            v.codes_days = /^\d{1,4}$/.test(v.codes_days.trim()) ? parseInt(v.codes_days, 10) : -1;
            v.old_password_until = day ? new Date(+day[1], day[2] - 1, +day[3], 23, 59, 59).getTime() : v.old_password_until.trim() ? -1 : 0;
            self.say(status, t("saving"));
            call({ action: "save", domain: x.name, settings: v }, function (st, r) {
                var field = /^field_(.*)$/.exec(r.error || "");
                field = field ? saml && field[1] === "subject_claim" ? "saml_subject" : field[1] : "";
                if (st !== 200 && inputs[field]) {
                    inputs[field].className = "jtss-bad";
                    inputs[field].focus();
                    self.say(status, t("err_field", rows[field][0].textContent), true);
                } else if (st !== 200) {
                    self.say(status, errorText(r), true);
                } else {
                    var waits = r.domains.some(function (d) { return d.name === x.name && d.draft; });
                    self.changed(st, r, t(waits ? "draft" : "saved"));
                    self.say(self.formStatus, self.status.textContent);   // next to the button that was pressed
                }
            });
        }
        function test() {
            var w = window.open("", "_blank");   // in the click, or the browser blocks it
            call({ action: "test", domain: x.name }, function (st, r) {
                if (st !== 200) { if (w) { w.close(); } self.say(status, errorText(r), true); return; }
                if (!w) { self.say(status, t("blocked"), true); return; }
                w.opener = null;
                w.location.href = r.address;
                self.say(status, t("test_running"));
            });
        }
        var bar = el("div", { cls: "jtss-bar" }, [el("button", { type: "button", text: t("save"), on: { click: save } })]);
        if (x.settings) {
            bar.appendChild(el("button", { type: "button", text: t("test"), on: { click: test } }));
            bar.appendChild(el("button", { type: "button", text: t("reload"), on: { click: function () { self.load(); } } }));
            if (x.draft) {
                bar.appendChild(el("button", { type: "button", text: t("discard"), on: { click: function () {
                    call({ action: "discard", domain: x.name }, function (st, r) { self.changed(st, r, t("saved")); });
                } } }));
            }
            if (x.mode !== "required") {
                bar.appendChild(el("button", { type: "button", cls: "jtss-danger", text: t("delete_settings"), on: { click: function () {
                    if (window.confirm(t("confirm_delete", x.name))) {
                        call({ action: "remove", domain: x.name }, function (st, r) { self.open = st === 200 ? null : self.open; self.changed(st, r, t("saved")); });
                    }
                } } }));
            }
        }
        this.detail.textContent = "";
        this.detail.appendChild(el("div", { cls: "jtss-section" }, [el("h2", { text: t("provider") + " - " + x.name }),
            x.settings && s.protocol === "saml" ? el("div", {}, [el("div", { cls: "jtss-hint", text: t("register_entity") }), el("div", {}, [el("code", { text: x.entity })]),
                el("div", { cls: "jtss-hint", text: t("register_answer") }), el("div", {}, [el("code", { text: x.answer })])]) :
                x.settings ? el("div", {}, [el("div", { cls: "jtss-hint", text: t("register") }), el("div", {}, [el("code", { text: x.callback })]),
                el("div", { cls: "jtss-hint", text: t("register_bye") }), el("div", {}, [el("code", { text: x.bye })]),
                el("div", { cls: "jtss-hint", text: t("register_logout") }), el("div", {}, [el("code", { text: x.backchannel })])]) : el("div", { cls: "jtss-hint", text: t("steps") }),
            form, bar, status]));
        if (x.settings) { this.renderUsers(x); }
    };

    Page.prototype.renderUsers = function (x) {
        var self = this, q = el("input", { type: "text", maxlength: "100", "aria-label": t("search"), placeholder: t("search") });
        var status = el("div", { cls: "jtss-status" }), box = el("div");
        function search() {
            self.say(status, t("loading"));
            call({ action: "users", domain: x.name, q: q.value }, function (st, r) {
                box.textContent = "";
                if (st !== 200) { self.say(status, errorText(r), true); return; }
                self.say(status, r.tooMany ? t("too_many") : r.users.length ? "" : t("no_users"), r.tooMany);
                if (!r.users.length) { return; }
                var table = el("table", { cls: "jtss-table" }, [el("tr", {}, [el("th", { text: t("account") }), el("th", { text: t("link") }), el("th", { cls: "jtss-num", text: t("days") }),
                    el("th", { cls: "jtss-num", text: t("codes") }), el("th")])]);
                r.users.forEach(function (u) { table.appendChild(self.userRow(u, status)); });
                box.appendChild(table);
            });
        }
        q.addEventListener("keydown", function (e) { if (e.keyCode === 13) { search(); } });
        this.detail.appendChild(el("div", { cls: "jtss-section" }, [el("h2", { text: t("users") + " - " + x.name }), el("div", { cls: "jtss-hint", text: t("users_hint") }),
            el("div", { cls: "jtss-search" }, [q, el("button", { type: "button", text: t("search_button"), on: { click: search } }),
                el("button", { type: "button", cls: "jtss-danger", text: t("release"), on: { click: function () {
                    if (window.confirm(t("confirm_release", x.name))) {
                        call({ action: "release", domain: x.name }, function (st, r) { self.changed(st, r, t("released", r.released)); });
                    }
                } } })]), status, box]));
        search();
    };

    Page.prototype.userRow = function (u, status) {
        var self = this, row, acts = el("td", { cls: "jtss-acts" });
        function act(body, msg) {
            body.id = u.id;
            call(body, function (st, r) {
                if (st === 200) { row.parentNode.replaceChild(self.userRow(r, status), row); }
                self.say(status, st === 200 ? msg : errorText(r), st !== 200);
            });
        }
        function button(key, danger, f) {
            acts.appendChild(el("button", { type: "button", cls: danger ? "jtss-danger" : "", text: t(key), "aria-label": t(key) + ": " + u.name, on: { click: f } }));
            acts.appendChild(document.createTextNode(" "));
        }
        if (!u.admin) {
            button("link_now", false, function () {
                var id = window.prompt(t("ask_subject", u.name), "");
                if (id && id.trim()) { act({ action: "link", subject: id.trim() }, t("linked_done", u.name)); }
            });
            if (u.linked || u.blocked || u.codes) {
                button("unlink", true, function () { if (window.confirm(t("confirm_unlink", u.name))) { act({ action: "unlink" }, t("unlink_done", u.name)); } });
            }
            if (!u.blocked) {
                button("block", true, function () { if (window.confirm(t("confirm_block", u.name))) { act({ action: "block" }, t("block_done", u.name)); } });
            }
        }
        row = el("tr", {}, [el("td", { text: u.name + (u.display ? " (" + u.display + ")" : "") }),
            el("td", { text: u.admin ? t("is_admin") : u.blocked ? t("is_blocked") : u.linked ? t("yes") : u.local ? t("is_local") : t("no") }),
            el("td", { cls: "jtss-num", text: u.days < 0 ? "-" : String(u.days) }), el("td", { cls: "jtss-num", text: String(u.codes) }), acts]);
        return row;
    };

    /* ------------------------------------------------------------ Administration Console view */

    function JtZbrSsoView(parent) {
        if (arguments.length === 0) { return; }
        ZaTabView.call(this, { parent: parent, iKeyName: "JtZbrSsoView", contextId: "JtZbrSsoView" });
        this.setScrollStyle(Dwt.SCROLL);
        var root = document.createElement("div");
        root.className = "jtss-page";
        injectCss();
        this.getHtmlElement().appendChild(root);
        this.page = new Page(root);
    }
    JtZbrSsoView.prototype = new ZaTabView();
    JtZbrSsoView.prototype.constructor = JtZbrSsoView;
    ZaTabView.XFormModifiers["JtZbrSsoView"] = [];
    JtZbrSsoView.prototype.getTabIcon = function () { return "Configure"; };
    JtZbrSsoView.prototype.getTabTitle = function () { return "jt-zbr-sso"; };
    JtZbrSsoView.prototype.getTitle = function () { return "jt-zbr-sso"; };

    function JtZbrSsoController(appCtxt, container) {
        ZaController.call(this, appCtxt, container, "JtZbrSsoController");
        this.tabConstructor = JtZbrSsoView;
    }
    JtZbrSsoController.prototype = new ZaController();
    JtZbrSsoController.prototype.constructor = JtZbrSsoController;
    ZaController.initToolbarMethods["JtZbrSsoController"] = [];
    ZaController.setViewMethods["JtZbrSsoController"] = [];
    JtZbrSsoController.prototype.show = function () {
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

    ZaZimbraAdmin._JT_ZBR_SSO_VIEW = ZaZimbraAdmin.VIEW_INDEX++;
    ZaApp.prototype.getJtZbrSsoController = function () {
        if (this._controllers[ZaZimbraAdmin._JT_ZBR_SSO_VIEW] == null) {
            this._controllers[ZaZimbraAdmin._JT_ZBR_SSO_VIEW] = new JtZbrSsoController(this._appCtxt, this._container);
        }
        return this._controllers[ZaZimbraAdmin._JT_ZBR_SSO_VIEW];
    };

    function treeListener() {
        var c = ZaApp.getInstance().getJtZbrSsoController();
        if (ZaApp.getInstance().getCurrentController()) {
            ZaApp.getInstance().getCurrentController().switchToNextView(c, JtZbrSsoController.prototype.show, []);
        } else {
            c.show();
        }
    }

    function treeModifier(tree) {
        if (!isGlobalAdmin()) { return; }   // the server enforces this too
        if (window.appNewUI === false) { return; }
        tree.addTreeItemData(new ZaTreeItemData({
            parent: ZaTree.getPathByArray([ZaMsg.OVP_home, ZaMsg.OVP_configure]),
            id: ZaId.getTreeItemId(ZaId.PANEL_APP, "adminHV", null, "JtZbrSsoHV"),
            text: "jt-zbr-sso",
            mappingId: ZaZimbraAdmin._JT_ZBR_SSO_VIEW
        }));
        if (ZaOverviewPanelController.overviewTreeListeners) {
            ZaOverviewPanelController.overviewTreeListeners[ZaZimbraAdmin._JT_ZBR_SSO_VIEW] = treeListener;
        }
    }
    if (ZaOverviewPanelController.treeModifiers) {
        ZaOverviewPanelController.treeModifiers.push(treeModifier);
    }
})();
}
