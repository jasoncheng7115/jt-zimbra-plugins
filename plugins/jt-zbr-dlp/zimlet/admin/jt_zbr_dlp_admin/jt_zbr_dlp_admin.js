/*
 * jt-zbr-dlp: page in the Zimbra Administration Console (global administrators only).
 * Adds "jt-zbr-dlp" under Home > Configure. It talks only to /service/extension/jt-zbr-dlp-admin on the admin port; the
 * server checks again that the caller is a global administrator.
 * Source: https://github.com/jasoncheng7115/jt-zimbra-plugins (AGPL-3.0).
 */
if (window.ZaSettings && ZaSettings.EnabledZimlet && ZaSettings.EnabledZimlet["jt_zbr_dlp_admin"]) {
(function () {
    __CORE__
    var TEXTS = window.jt_zbr_dlp_admin || {}, URL_ = "/service/extension/jt-zbr-dlp";

    function text(key, values) {
        var s = TEXTS[key] || key, k;
        for (k in values || {}) { if (values.hasOwnProperty(k)) { s = s.split("{" + k + "}").join(values[k]); } }
        return s;
    }

    /* the Administration Console does not load zimlet CSS files: the style is embedded at build time */
    function injectCss() {
        if (document.getElementById("JtDlpCss")) { return; }
        var st = document.createElement("style");
        st.id = "JtDlpCss";
        st.textContent = __CSS__;
        document.getElementsByTagName("head")[0].appendChild(st);
    }

    function isGlobalAdmin() {
        try { return ZaZimbraAdmin.isGlobalAdmin(); } catch (e) { return false; }
    }

    function send(method, url, body, done) {
        var x = new XMLHttpRequest();
        x.open(method, url, true);
        x.timeout = 120000;
        if (body) {
            x.setRequestHeader("Content-Type", "application/json");
            x.setRequestHeader("X-JtZbrDlp", "1");
            if (window.csrfToken) { x.setRequestHeader("X-Zimbra-Csrf-Token", window.csrfToken); }
        }
        x.onreadystatechange = function () {
            if (x.readyState !== 4) { return; }
            var a = null;
            try { a = JSON.parse(x.responseText); } catch (e) { a = null; }
            done(x.status === 200 && a ? 0 : x.status || 500, a);
        };
        x.send(body ? JSON.stringify(body) : null);
    }

    function View(parent) {
        if (arguments.length === 0) { return; }
        ZaTabView.call(this, { parent: parent, iKeyName: "JtZbrDlpView", contextId: "JtZbrDlpView" });
        this.setScrollStyle(Dwt.SCROLL);
        var root = document.createElement("div"), h = document.createElement("h1"), p = document.createElement("p"), box = document.createElement("div"), v = document.createElement("span"), me = this;
        injectCss();
        root.className = "JtDlp JtDlp-console";
        root.id = "JtZbrDlpAdmin";
        h.textContent = "jt-zbr-dlp ";
        v.textContent = "v__VERSION__";
        h.appendChild(v);
        p.textContent = text("adminIntro");
        root.appendChild(h);
        root.appendChild(p);
        root.appendChild(box);
        /* the console's keyboard manager would take Tab, Enter and Space */
        root.addEventListener("keydown", function (e) { e.stopPropagation(); });
        this.getHtmlElement().appendChild(root);
        this.pages = new JtDlpAdmin.Pages(box, {
            text: text,
            locale: text("locale"),
            file: function (body, name, done) { done(false); },
            post: function (body, done) { send("POST", URL_ + "-admin", body, done); }
        });
    }
    View.prototype = new ZaTabView();
    View.prototype.constructor = View;
    ZaTabView.XFormModifiers["JtZbrDlpView"] = [];
    View.prototype.getTabIcon = function () { return "Configure"; };
    View.prototype.getTabTitle = View.prototype.getTitle = function () { return "jt-zbr-dlp"; };

    function Controller(appCtxt, container) {
        ZaController.call(this, appCtxt, container, "JtZbrDlpController");
        this.tabConstructor = View;
    }
    Controller.prototype = new ZaController();
    Controller.prototype.constructor = Controller;
    ZaController.initToolbarMethods["JtZbrDlpController"] = [];
    ZaController.setViewMethods["JtZbrDlpController"] = [];
    Controller.prototype.show = function () {
        if (!this._contentView) {
            var elements = {};
            this._contentView = new this.tabConstructor(this._container);
            elements[ZaAppViewMgr.C_APP_CONTENT] = this._contentView;
            ZaApp.getInstance().getAppViewMgr().createView(this.getContentViewId(), elements);
            this._UICreated = true;
            ZaApp.getInstance()._controllers[this.getContentViewId()] = this;
        } else {
            if (!this._contentView.pages.dirty) { this._contentView.pages.load(); }
        }
        ZaApp.getInstance().pushView(this.getContentViewId());
    };

    ZaZimbraAdmin._JT_ZBR_DLP_VIEW = ZaZimbraAdmin.VIEW_INDEX++;
    ZaApp.prototype.getJtZbrDlpController = function () {
        if (this._controllers[ZaZimbraAdmin._JT_ZBR_DLP_VIEW] == null) {
            this._controllers[ZaZimbraAdmin._JT_ZBR_DLP_VIEW] = new Controller(this._appCtxt, this._container);
        }
        return this._controllers[ZaZimbraAdmin._JT_ZBR_DLP_VIEW];
    };

    function treeListener() {
        var c = ZaApp.getInstance().getJtZbrDlpController();
        if (ZaApp.getInstance().getCurrentController()) {
            ZaApp.getInstance().getCurrentController().switchToNextView(c, Controller.prototype.show, []);
        } else {
            c.show();
        }
    }

    function treeModifier(tree) {
        if (!isGlobalAdmin()) { return; }   // the server enforces this too
        if (window.appNewUI === false) { return; }
        tree.addTreeItemData(new ZaTreeItemData({
            parent: ZaTree.getPathByArray([ZaMsg.OVP_home, ZaMsg.OVP_configure]),
            id: ZaId.getTreeItemId(ZaId.PANEL_APP, "adminHV", null, "JtZbrDlpHV"),
            text: "jt-zbr-dlp",
            mappingId: ZaZimbraAdmin._JT_ZBR_DLP_VIEW
        }));
        if (ZaOverviewPanelController.overviewTreeListeners) {
            ZaOverviewPanelController.overviewTreeListeners[ZaZimbraAdmin._JT_ZBR_DLP_VIEW] = treeListener;
        }
    }
    if (ZaOverviewPanelController.treeModifiers) {
        ZaOverviewPanelController.treeModifiers.push(treeModifier);
    }
})();
}
