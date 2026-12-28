/*
 * jt-zbr-2fa: page in the Zimbra Administration Console (global administrators only).
 * Copyright (C) Jason Cheng. AGPL-3.0.
 *
 * Adds "jt-zbr-2fa" under Home > Configure: state of the server, switches per class of service, users with a second
 * step and the reset for a lost phone. It talks only to /service/extension/jt-zbr-2fa-admin on the admin port; the
 * server checks again that the caller is a global administrator. All text is inserted with textContent.
 */
if (window.ZaSettings && ZaSettings.EnabledZimlet && ZaSettings.EnabledZimlet["jt_zbr_2fa_admin"]) {
(function () {
    var M = window.jt_zbr_2fa_admin || {};
    var URL_ = "/service/extension/jt-zbr-2fa-admin";

    function t(key, a) {
        var s = M[key] || key;
        return a === undefined ? s : s.replace("{0}", String(a));
    }

    /* the Administration Console does not load zimlet CSS files: the style is embedded at build time */
    function injectCss() {
        if (document.getElementById("jt2f-css")) { return; }
        var st = document.createElement("style");
        st.id = "jt2f-css";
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
        x.setRequestHeader("X-JtZbr2fa", "1");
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
        this.load();
    }

    Page.prototype.load = function () {
        var self = this;
        this.root.textContent = "";
        this.root.appendChild(el("div", { text: t("loading") }));
        call({ action: "status" }, function (st, r) {
            if (st !== 200) {
                self.root.textContent = "";
                self.root.appendChild(el("div", { cls: "jt2f-err", text: errorText(r) }));
                return;
            }
            self.render(r);
            self.search();
        });
    };

    Page.prototype.say = function (where, msg, bad) {
        where.textContent = msg || "";
        where.className = "jt2f-status " + (bad ? "jt2f-err" : "jt2f-ok");
    };

    Page.prototype.render = function (d) {
        var self = this, root = this.root;
        root.textContent = "";
        root.appendChild(el("div", {}, [el("h1", { text: "jt-zbr-2fa" }), el("span", { cls: "jt2f-ver", text: "v" + d.version }),
            el("p", { cls: "jt2f-intro", text: t("intro") })]));
        var state = el("div", { cls: "jt2f-section" }, [el("h2", { text: t("state") })]);
        if (d.problems.length) {
            d.problems.forEach(function (p) {
                state.appendChild(el("div", { cls: "jt2f-warn", text: M["problem_" + p] ? t("problem_" + p) : p }));
            });
        } else {
            state.appendChild(el("div", { cls: "jt2f-good", text: t("all_good") }));
        }
        state.appendChild(el("div", { cls: "jt2f-hint", text: t("server_key").replace("{0}", d.server).replace("{1}", d.key || "-") }));
        if (d.servers > 1) { state.appendChild(el("div", { cls: "jt2f-hint", text: t("several_servers") })); }
        state.appendChild(el("div", { cls: "jt2f-hint", text: d.sync ? t("sync_on") : t("sync_off") }));
        root.appendChild(state);

        this.loginBox = el("div", { cls: "jt2f-section" });
        root.appendChild(this.loginBox);
        this.renderLogin(d);

        this.cosBox = el("div", { cls: "jt2f-section" });
        root.appendChild(this.cosBox);
        this.renderCos(d.cos);

        this.q = el("input", { type: "text", maxlength: "100", "aria-label": t("search"), placeholder: t("search") });
        this.q.addEventListener("keydown", function (e) { if (e.keyCode === 13) { self.search(); } });
        this.all = el("input", { type: "checkbox", id: "jt2f-all" });
        this.userStatus = el("div", { cls: "jt2f-status" });
        this.userBox = el("div");
        root.appendChild(el("div", { cls: "jt2f-section" }, [el("h2", { text: t("users") }), el("div", { cls: "jt2f-hint", text: t("users_hint") }),
            el("div", { cls: "jt2f-search" }, [this.q, el("span", {}, [this.all, el("label", { "for": "jt2f-all", text: " " + t("show_all") })]),
                el("button", { type: "button", text: t("search_button"), on: { click: function () { self.search(); } } })]),
            this.userStatus, this.userBox]));
    };

    function modeSelect(value, modes, label, change) {
        var s = el("select", { "aria-label": label });
        modes.forEach(function (m) {
            var o = el("option", { value: m, text: t("mode_" + m) });
            if (m === value) { o.selected = true; }
            s.appendChild(o);
        });
        s.addEventListener("change", function () { change(s.value); });
        return s;
    }

    /* our login page or Zimbra's, for all domains without an address of their own */
    Page.prototype.renderLogin = function (d, message, bad) {
        var self = this, box = this.loginBox, status = el("div", { cls: "jt2f-status" });
        var on = el("input", { type: "checkbox", id: "jt2f-login" });
        on.checked = d.login === "on";
        on.disabled = d.login === "other";
        on.addEventListener("change", function () {
            if (!on.checked && !window.confirm(t("confirm_login_off"))) { on.checked = true; return; }
            self.say(status, t("saving"));
            on.disabled = true;
            call({ action: "login", on: on.checked }, function (st, r) {
                self.renderLogin(st === 200 ? r : d, st === 200 ? t("saved") : errorText(r), st !== 200);
            });
        });
        box.textContent = "";
        box.appendChild(el("h2", { text: t("login") }));
        box.appendChild(el("div", {}, [on, el("label", { "for": "jt2f-login", text: " " + t("login_on") })]));
        box.appendChild(el("div", { cls: "jt2f-hint", text: t("login_hint") }));
        if (d.login === "other") { box.appendChild(el("div", { cls: "jt2f-warn", text: t("err_login_other") })); }
        if (d.loginOthers) { box.appendChild(el("div", { cls: "jt2f-hint", text: t("login_others", d.loginOthers) })); }
        box.appendChild(status);
        if (message) { this.say(status, message, bad); }
    };

    Page.prototype.renderCos = function (list, message, bad) {
        var self = this, box = this.cosBox;
        var status = el("div", { cls: "jt2f-status" });
        box.textContent = "";
        box.appendChild(el("h2", { text: t("cos") }));
        box.appendChild(el("div", { cls: "jt2f-hint", text: t("cos_hint") }));
        var table = el("table", { cls: "jt2f-table" }, [el("tr", {}, [el("th", { text: t("cos_name") }), el("th", { text: t("mode") }),
            el("th", { text: t("apps") }), el("th", { text: t("trust") })])]);
        list.forEach(function (c) { table.appendChild(self.cosRow(c, list, status)); });
        box.appendChild(table);
        box.appendChild(status);
        if (message) { this.say(status, message, bad); }
    };

    Page.prototype.cosRow = function (c, list, status) {
        var self = this;
        function save(change) {
            change.action = "cos";
            change.id = c.id;
            self.say(status, t("saving"));
            call(change, function (st, r) {
                self.renderCos(st === 200 ? r.cos : list, st === 200 ? t("saved") : errorText(r), st !== 200);
            });
        }
        function box(key) {
            var i = el("input", { type: "checkbox", "aria-label": c.name + ": " + t(key) });
            i.checked = c[key];
            i.addEventListener("change", function () { var o = {}; o[key] = i.checked; save(o); });
            return i;
        }
        return el("tr", {}, [el("td", { text: c.name }),
            el("td", {}, [modeSelect(c.mode, ["off", "allow", "require"], c.name + ": " + t("mode"), function (m) {
                if (m === "require" && !window.confirm(t("confirm_require", c.name))) { self.renderCos(list); return; }
                if (m === "off" && !window.confirm(t("confirm_off", c.name))) { self.renderCos(list); return; }
                save({ mode: m });
            })]),
            el("td", {}, [box("apps")]), el("td", {}, [box("trust")])]);
    };

    Page.prototype.search = function () {
        var self = this;
        this.say(this.userStatus, t("loading"));
        call({ action: "users", q: this.q.value, all: this.all.checked }, function (st, r) {
            self.userBox.textContent = "";
            if (st !== 200) { self.say(self.userStatus, errorText(r), true); return; }
            self.say(self.userStatus, r.tooMany ? t("too_many") : r.users.length ? "" : t("no_users"), r.tooMany);
            if (!r.users.length) { return; }
            var head = el("tr", {}, [el("th", { text: t("account") }), el("th", { text: t("mode") }), el("th", { text: t("set_up") })]);
            ["app_count", "backup_count", "trust_count"].forEach(function (k) { head.appendChild(el("th", { cls: "jt2f-num", text: t(k) })); });
            head.appendChild(el("th"));
            var table = el("table", { cls: "jt2f-table" }, [head]);
            r.users.forEach(function (u) { table.appendChild(self.userRow(u)); });
            self.userBox.appendChild(table);
        });
    };

    Page.prototype.userRow = function (u) {
        var self = this, row;
        function done(st, r, msg) {
            row.parentNode.replaceChild(self.userRow(st === 200 ? r : u), row);   // after an error: what is stored
            self.say(self.userStatus, st === 200 ? msg : errorText(r), st !== 200);
        }
        var reset = el("button", { type: "button", cls: "jt2f-danger", text: t("reset"), "aria-label": t("reset") + ": " + u.name, on: { click: function () {
            if (window.confirm(t("confirm_reset", u.name))) {
                call({ action: "reset", id: u.id }, function (st, r) { done(st, r, t("reset_done", u.name)); });
            }
        } } });
        if (!u.setUp && !u.apps && !u.trusted) { reset.disabled = true; }
        row = el("tr", {}, [el("td", { text: u.name + (u.display ? " (" + u.display + ")" : "") }),
            el("td", {}, [modeSelect(u.own ? u.mode : "inherit", ["inherit", "off", "allow", "require"], u.name + ": " + t("mode"), function (m) {
                call({ action: "user", id: u.id, mode: m }, function (st, r) { done(st, r, t("saved")); });
            })]),
            el("td", { text: u.setUp ? t("yes") : t("no") }), el("td", { cls: "jt2f-num", text: String(u.apps) }),
            el("td", { cls: "jt2f-num", text: String(u.backup) }), el("td", { cls: "jt2f-num", text: String(u.trusted) }), el("td", {}, [reset])]);
        return row;
    };

    /* ------------------------------------------------------------ Administration Console view */

    function JtZbr2faView(parent) {
        if (arguments.length === 0) { return; }
        ZaTabView.call(this, { parent: parent, iKeyName: "JtZbr2faView", contextId: "JtZbr2faView" });
        this.setScrollStyle(Dwt.SCROLL);
        var root = document.createElement("div");
        root.className = "jt2f-page";
        injectCss();
        this.getHtmlElement().appendChild(root);
        this.page = new Page(root);
    }
    JtZbr2faView.prototype = new ZaTabView();
    JtZbr2faView.prototype.constructor = JtZbr2faView;
    ZaTabView.XFormModifiers["JtZbr2faView"] = [];
    JtZbr2faView.prototype.getTabIcon = function () { return "Configure"; };
    JtZbr2faView.prototype.getTabTitle = function () { return "jt-zbr-2fa"; };
    JtZbr2faView.prototype.getTitle = function () { return "jt-zbr-2fa"; };

    function JtZbr2faController(appCtxt, container) {
        ZaController.call(this, appCtxt, container, "JtZbr2faController");
        this.tabConstructor = JtZbr2faView;
    }
    JtZbr2faController.prototype = new ZaController();
    JtZbr2faController.prototype.constructor = JtZbr2faController;
    ZaController.initToolbarMethods["JtZbr2faController"] = [];
    ZaController.setViewMethods["JtZbr2faController"] = [];
    JtZbr2faController.prototype.show = function () {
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

    ZaZimbraAdmin._JT_ZBR_2FA_VIEW = ZaZimbraAdmin.VIEW_INDEX++;
    ZaApp.prototype.getJtZbr2faController = function () {
        if (this._controllers[ZaZimbraAdmin._JT_ZBR_2FA_VIEW] == null) {
            this._controllers[ZaZimbraAdmin._JT_ZBR_2FA_VIEW] = new JtZbr2faController(this._appCtxt, this._container);
        }
        return this._controllers[ZaZimbraAdmin._JT_ZBR_2FA_VIEW];
    };

    function treeListener() {
        var c = ZaApp.getInstance().getJtZbr2faController();
        if (ZaApp.getInstance().getCurrentController()) {
            ZaApp.getInstance().getCurrentController().switchToNextView(c, JtZbr2faController.prototype.show, []);
        } else {
            c.show();
        }
    }

    function treeModifier(tree) {
        if (!isGlobalAdmin()) { return; }   // the server enforces this too
        if (window.appNewUI === false) { return; }
        tree.addTreeItemData(new ZaTreeItemData({
            parent: ZaTree.getPathByArray([ZaMsg.OVP_home, ZaMsg.OVP_configure]),
            id: ZaId.getTreeItemId(ZaId.PANEL_APP, "adminHV", null, "JtZbr2faHV"),
            text: "jt-zbr-2fa",
            mappingId: ZaZimbraAdmin._JT_ZBR_2FA_VIEW
        }));
        if (ZaOverviewPanelController.overviewTreeListeners) {
            ZaOverviewPanelController.overviewTreeListeners[ZaZimbraAdmin._JT_ZBR_2FA_VIEW] = treeListener;
        }
    }
    if (ZaOverviewPanelController.treeModifiers) {
        ZaOverviewPanelController.treeModifiers.push(treeModifier);
    }
})();
}
