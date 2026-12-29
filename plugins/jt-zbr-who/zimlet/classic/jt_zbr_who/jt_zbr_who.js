/*
 * jt-zbr-who - Classic web client: the page "Sign-in history" in Preferences. ES3, ASCII only.
 * Server: POST /service/extension/jt-zbr-who with the session, its CSRF token and a marker header.
 * Source: https://github.com/jasoncheng7115/jt-zimbra-plugins (AGPL-3.0).
 */
function jt_zbr_who_HandlerObject() {
}
jt_zbr_who_HandlerObject.prototype = new ZmZimletBase();
jt_zbr_who_HandlerObject.prototype.constructor = jt_zbr_who_HandlerObject;

var JtZbrWho = jt_zbr_who_HandlerObject;
JtZbrWho.VERSION = "__VERSION__";
JtZbrWho.URL = "/service/extension/jt-zbr-who";
JtZbrWho.SECTION = "JT_ZBR_WHO";
JtZbrWho.instance = null;

JtZbrWho.prototype.init = function() {
	JtZbrWho.instance = this;
	if (appCtxt.isChildWindow || !window.ZmPref || !ZmPref.registerPrefSection) {
		return;
	}
	ZmPref.registerPrefSection(JtZbrWho.SECTION, {title: this._text("label"), icon: "JtZbrWho-icon", priority: 25, manageChanges: true, prefs: [], createView: JtZbrWho.view});
	window.addEventListener("resize", JtZbrWho.resized);
};

/* called by Preferences when it opens: its classes are loaded only then */
JtZbrWho.view = function(parent, section, controller) {
	var page = new ZmPreferencesPage(parent, section, controller);
	page.showMe = JtZbrWho.showMe;
	page.hideMe = JtZbrWho.hideMe;
	page.hasResetButton = JtZbrWho.no;
	return page;
};

JtZbrWho.no = function() {
	return false;
};

/* these two take the place of the methods of the page; "this" is the page */
JtZbrWho.showMe = function() {
	DwtTabViewPage.prototype.showMe.call(this);
	Dwt.setTitle(this._title);
	this._controller._resetOperations(this._controller._toolbar, this._section.id);
	this.hasRendered = true;
	JtZbrWho.instance._host = this.getHtmlElement();
	JtZbrWho.instance._open = true;
	JtZbrWho.instance._mount();
};

JtZbrWho.hideMe = function() {
	DwtTabViewPage.prototype.hideMe.call(this);
	JtZbrWho.instance._open = false;
	JtZbrWho.instance._leave();
};

/* another part of the web client is shown or Preferences again: Preferences does not tell its pages */
JtZbrWho.prototype.onShowView = function(viewId) {
	if (!this._open) {
		return;
	}
	if (/^PREF/.test(String(viewId))) {
		if (!this._page) {
			this._mount();
		}
	} else {
		this._leave();
	}
};

JtZbrWho.prototype._leave = function() {
	if (this._page) {
		this._page.close();
		this._page = null;
	}
};

JtZbrWho.resized = function() {
	var me = JtZbrWho.instance;
	if (me._page) {
		me._page.resize();
	}
};

JtZbrWho.prototype._text = function(key, values) {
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

JtZbrWho.prototype._mount = function() {
	var el = this._host, box = document.createElement("div"), root;
	this._leave();
	while (el.firstChild) {
		el.removeChild(el.firstChild);
	}
	el.style.overflow = "auto";
	box.className = "JtWho JtWho-classic" + (JtZbrWho.isDark(el) ? " JtWho-dark" : "");
	box.id = "JtZbrWhoPage";
	box.onkeydown = JtZbrWho.keys;
	el.appendChild(box);
	JtZbrWho.add(box, "h1", this._text("label"));
	JtZbrWho.add(box, "p", this._text("intro"));
	this._ask = JtZbrWho.add(box, "div", "");
	root = JtZbrWho.add(box, "div", "");
	this._page = new JtWhoUi.Page(root, {
		text: AjxCallback.simpleClosure(this._text, this),
		locale: String(appCtxt.get(ZmSetting.LOCALE_NAME) || window.appRequestLocaleId || "en"),
		post: AjxCallback.simpleClosure(this._post, this),
		map: AjxCallback.simpleClosure(this._map, this),
		known: this._known(),
		onKnown: AjxCallback.simpleClosure(this._keep, this),
		onNotMe: AjxCallback.simpleClosure(this._notMe, this)
	});
};

JtZbrWho.add = function(parent, name, text) {
	var e = document.createElement(name);
	e.appendChild(document.createTextNode(text));
	parent.appendChild(e);
	return e;
};

/* keys for our own fields and buttons stay here: Zimbra's keyboard manager would take Tab, Enter and Space */
JtZbrWho.keys = function(ev) {
	ev = ev || window.event;
	if (ev.stopPropagation) {
		ev.stopPropagation();
	}
	return true;
};

JtZbrWho.prototype._post = function(body, done) {
	AjxRpc.invoke(JSON.stringify(body), JtZbrWho.URL, {"Content-Type": "application/json", "X-Zimbra-Csrf-Token": window.csrfToken || "", "X-JtZbrWho": "1"},
		new AjxCallback(this, this._answer, [done]), false, 60000);
};

JtZbrWho.prototype._map = function(file, done) {
	AjxRpc.invoke(null, JtZbrWho.URL + "/map/" + file + ".json?v=" + JtZbrWho.VERSION, null, new AjxCallback(this, this._outlines, [done]), true, 60000);
};

JtZbrWho.parse = function(resp) {
	try {
		return resp && resp.success ? JSON.parse(resp.text) : null;
	} catch (e) {
		return null;
	}
};

JtZbrWho.prototype._answer = function(done, resp) {
	var a = JtZbrWho.parse(resp);
	done(a ? 0 : (resp && resp.status) || 500, a);
};

JtZbrWho.prototype._outlines = function(done, resp) {
	done(JtZbrWho.parse(resp));
};

/* sources the user has confirmed: {address: time}, in the user's own properties of this zimlet */
JtZbrWho.prototype._known = function() {
	try {
		return JSON.parse(this.getUserProperty("known") || "{}") || {};
	} catch (e) {
		return {};
	}
};

JtZbrWho.prototype._keep = function(ip, time) {
	var all = this._known(), out = {}, now = new Date().getTime(), k;
	all[ip] = time;
	for (k in all) {
		if (all.hasOwnProperty(k) && now - all[k] < 8 * 86400000) {   // older ones are not marked as new any more
			out[k] = all[k];
		}
	}
	this.setUserProperty("known", JSON.stringify(out), true);
};

JtZbrWho.prototype._button = function(parent, key, method, primary) {
	var b = JtZbrWho.add(parent, "button", this._text(key));
	b.type = "button";
	b.className = "JtWho-btn" + (primary ? " JtWho-pri" : "");
	b.onclick = AjxCallback.simpleClosure(method, this);
	return b;
};

JtZbrWho.prototype._notMe = function() {
	var a = this._ask;
	this._closeAsk();
	a.className = "JtWho-ask";
	JtZbrWho.add(a, "b", this._text("notMeTitle"));
	JtZbrWho.add(a, "p", this._text("notMeText"));
	JtZbrWho.add(a, "p", this._text("notMeSessions"));
	if (appCtxt.get(ZmSetting.CHANGE_PASSWORD_ENABLED)) {
		this._button(a, "changePassword", this._password, true);
	}
	this._button(a, "signOutAll", this._signOutAll);
	this._button(a, "cancel", this._closeAsk);
	a.parentNode.parentNode.scrollTop = 0;
};

JtZbrWho.prototype._closeAsk = function() {
	this._ask.className = "";
	while (this._ask.firstChild) {
		this._ask.removeChild(this._ask.firstChild);
	}
};

JtZbrWho.prototype._password = function() {
	appCtxt.getChangePasswordWindow();
};

JtZbrWho.prototype._signOutAll = function() {
	appCtxt.getAppController().sendRequest({jsonObj: {EndSessionRequest: {_jsns: "urn:zimbraAccount", all: 1, excludeCurrent: 1}}, asyncMode: true, callback: new AjxCallback(this, this._signedOut)});
};

JtZbrWho.prototype._signedOut = function() {
	this._closeAsk();
	appCtxt.setStatusMsg(this._text("signedOut"));
};

/* Classic skins draw Preferences light; a dark custom skin gets the dark colours: measures what is behind the page */
JtZbrWho.isDark = function(el) {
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
