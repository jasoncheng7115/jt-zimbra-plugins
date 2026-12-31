/*
 * jt-zbr-dlp - Classic web client: the tab "Outgoing mail approval". ES3, ASCII only.
 * Server: POST /service/extension/jt-zbr-dlp with the session, its CSRF token and a marker header.
 * Source: https://github.com/jasoncheng7115/jt-zimbra-plugins (AGPL-3.0).
 */
function jt_zbr_dlp_HandlerObject() {
}
jt_zbr_dlp_HandlerObject.prototype = new ZmZimletBase();
jt_zbr_dlp_HandlerObject.prototype.constructor = jt_zbr_dlp_HandlerObject;

var JtZbrDlp = jt_zbr_dlp_HandlerObject;
JtZbrDlp.VERSION = "__VERSION__";
JtZbrDlp.URL = "/service/extension/jt-zbr-dlp";
JtZbrDlp.instance = null;

JtZbrDlp.prototype.init = function() {
	JtZbrDlp.instance = this;
	if (appCtxt.isChildWindow || typeof this.createApp !== "function") {
		return;
	}
	this._appName = this.createApp(this._text("label"), "JtZbrDlp-icon", this._text("tabTip"));
	this._wide();
	if (window.JtZbrTabs) { window.JtZbrTabs.start(); }   // tabs without room go into a menu (jt_tabs.js)
	this._count = 0;
	this._again(5 + Math.random() * 15);   // not everybody at once after a restart
};

/* ---- how many mails wait for this person: on the tab, which gets the colour Zimbra gives "Mail" for new mail ---- */
JtZbrDlp.prototype._again = function(seconds) {
	window.setTimeout(AjxCallback.simpleClosure(this._ask, this), seconds * 1000);
};

JtZbrDlp.prototype._ask = function() {
	this._post({ action: "count" }, AjxCallback.simpleClosure(this._counted, this));
};

JtZbrDlp.prototype._counted = function(status, a) {
	if (status === 401 || status === 403) {
		return;   // signed out: nothing more to ask
	}
	if (!status && typeof a.count === "number") {
		this._show(a.count);
	}
	this._again(Math.max(60, Math.min(3600, !status && Number(a.next) || 600)));
};

JtZbrDlp.prototype._show = function(n) {
	var tab = appCtxt.getAppChooser().getButton(this._appName), label = this._text("label");
	this._count = n;
	if (!tab) {
		return;
	}
	tab.setText(n > 0 ? label + " (" + (n > 99 ? "99+" : n) + ")" : label);
	tab.setToolTipContent(n > 0 ? this._text("tabWaits", { n: n }) : this._text("tabTip"), true);
	this._colour(appCtxt.getCurrentAppName() !== this._appName);
};

/* while the tab is open it has the look of the open tab */
JtZbrDlp.prototype._colour = function(away) {
	var tab = appCtxt.getAppChooser().getButton(this._appName);
	if (tab) {
		tab.showAlert(away && this._count > 0);
	}
};

/* this tab needs the full width: hides Zimbra's left column for it only */
JtZbrDlp.prototype._wide = function() {
	var app = appCtxt.getApp(this._appName), ctlr = app && app.getController(), orig;
	if (!ctlr || ctlr._jtDlpHooked) {
		return;
	}
	ctlr._jtDlpHooked = true;
	orig = ctlr.getView;
	ctlr.getView = function() {
		var isNew = !this._view, view = orig.apply(this, arguments);
		if (isNew) {
			appCtxt.getAppViewMgr().setHiddenComponents(this.getDefaultViewType(), ZmAppViewMgr.LEFT_NAV, true);
		}
		return view;
	};
};

JtZbrDlp.prototype.appLaunch = function(appName) {
	var id;
	if (appName !== this._appName) {
		return;
	}
	if (!this._host) {
		id = Dwt.getNextId("JtDlp_");
		appCtxt.getApp(appName).setContent("<div id='" + id + "' class='JtDlp-host'></div>");
		this._host = document.getElementById(id);
	}
	if (!this._page) {
		this._mount();
	}
};

/* back in this tab: what waits now; a mail that is open stays open */
JtZbrDlp.prototype.appActive = function(appName, active) {
	if (appName !== this._appName) {
		return;
	}
	this._colour(!active);
	if (active && this._page) {
		this._page.again();
	}
};

JtZbrDlp.prototype._leave = function() {
	if (this._page) {
		this._page.close();
		this._page = null;
	}
};

JtZbrDlp.prototype._text = function(key, values) {
	var s = "", k;
	try {
		s = this.getMessage(key);
	} catch (e) {
		s = "";
	}
	s = typeof s === "string" && s && s.indexOf("???") !== 0 ? s : key;
	for (k in values || {}) {
		if (values.hasOwnProperty(k)) {
			s = s.split("{" + k + "}").join(values[k]);
		}
	}
	return s;
};

JtZbrDlp.prototype._mount = function() {
	var el = this._host, box = document.createElement("div"), root, dark;
	this._leave();
	while (el.firstChild) {
		el.removeChild(el.firstChild);
	}
	dark = JtZbrDlp.isDark(el.parentNode);
	el.className = "JtDlp-host" + (dark ? " JtDlp-hostDark" : "");
	box.className = "JtDlp JtDlp-classic" + (dark ? " JtDlp-dark" : "");
	box.id = "JtZbrDlpPage";
	box.onkeydown = JtZbrDlp.keys;
	el.appendChild(box);
	this._head(box, dark);
	root = JtZbrDlp.add(box, "div", "");
	this._page = new JtDlpUi.Page(root, {
		text: AjxCallback.simpleClosure(this._text, this),
		locale: String(appCtxt.get(ZmSetting.LOCALE_NAME) || window.appRequestLocaleId || "en"),
		post: AjxCallback.simpleClosure(this._post, this),
		count: AjxCallback.simpleClosure(this._show, this),
		file: AjxCallback.simpleClosure(this._file, this)
	});
};

/* name and explanation: in Zimbra's own toolbar row of this tab, which is empty otherwise; else above the page */
JtZbrDlp.prototype._head = function(box, dark) {
	var head = document.createElement("div"), row = null;
	head.className = "JtDlp JtDlp-top" + (dark ? " JtDlp-dark" : "");
	JtZbrDlp.add(head, "h1", this._text("label"));
	JtZbrDlp.add(head, "p", this._text("intro"));
	try {
		row = appCtxt.getApp(this._appName).getController().getToolbar().getHtmlElement();
	} catch (e) {
		row = null;
	}
	(row || box).appendChild(head);
};

JtZbrDlp.add = function(parent, name, text) {
	var e = document.createElement(name);
	e.appendChild(document.createTextNode(text));
	parent.appendChild(e);
	return e;
};

/* keys for our own fields and buttons stay here: Zimbra's keyboard manager would take Tab, Enter and Space */
JtZbrDlp.keys = function(ev) {
	ev = ev || window.event;
	if (ev.stopPropagation) {
		ev.stopPropagation();
	}
	return true;
};

JtZbrDlp.prototype._post = function(body, done) {
	AjxRpc.invoke(JSON.stringify(body), JtZbrDlp.URL, {"Content-Type": "application/json", "X-Zimbra-Csrf-Token": window.csrfToken || "", "X-JtZbrDlp": "1"},
		new AjxCallback(this, this._answer, [done]), false, 60000);
};

JtZbrDlp.parse = function(resp) {
	try {
		return resp && resp.text ? JSON.parse(resp.text) : null;
	} catch (e) {
		return null;
	}
};

JtZbrDlp.prototype._answer = function(done, resp) {
	var a = JtZbrDlp.parse(resp);
	done(resp && resp.success && a ? 0 : (resp && resp.status) || 500, a);
};

/* an attachment: the server wants the CSRF token, so it cannot be a plain link */
JtZbrDlp.prototype._file = function(body, name, done) {
	var x = new XMLHttpRequest();
	x.open("POST", JtZbrDlp.URL, true);
	x.responseType = "blob";
	x.timeout = 120000;
	x.setRequestHeader("Content-Type", "application/json");
	x.setRequestHeader("X-Zimbra-Csrf-Token", window.csrfToken || "");
	x.setRequestHeader("X-JtZbrDlp", "1");
	x.onloadend = function() {
		var a, u;
		if (x.status !== 200) {
			done(false);
			return;
		}
		a = document.createElement("a");
		u = window.URL.createObjectURL(x.response);
		a.href = u;
		a.download = name;
		document.body.appendChild(a);
		a.click();
		document.body.removeChild(a);
		window.setTimeout(function() { window.URL.revokeObjectURL(u); }, 60000);
		done(true);
	};
	x.send(JSON.stringify(body));
};

/* Classic skins draw their pages light; a dark custom skin gets the dark colours: measures what is behind the page */
JtZbrDlp.isDark = function(el) {
	var e, bg, m;
	for (e = el; e && e.nodeType === 1; e = e.parentNode) {
		bg = window.getComputedStyle(e).backgroundColor || "";
		m = bg.match(/rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([\d.]+))?\)/);
		if (m && (m[4] === undefined || parseFloat(m[4]) >= 0.5)) {
			return (0.2126 * m[1] + 0.7152 * m[2] + 0.0722 * m[3]) / 255 < 0.5;
		}
	}
	return false;
};
