/*
 * jt-zbr-dlp - Classic web client: the page "Outgoing mail approval" in Preferences. ES3, ASCII only.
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
JtZbrDlp.SECTION = "JT_ZBR_DLP";
JtZbrDlp.instance = null;

JtZbrDlp.prototype.init = function() {
	JtZbrDlp.instance = this;
	if (appCtxt.isChildWindow || !window.ZmPref || !ZmPref.registerPrefSection) {
		return;
	}
	ZmPref.registerPrefSection(JtZbrDlp.SECTION, {title: this._text("label"), icon: "JtZbrDlp-icon", priority: 25, manageChanges: true, prefs: [], createView: JtZbrDlp.view});
};

/* called by Preferences when it opens: its classes are loaded only then */
JtZbrDlp.view = function(parent, section, controller) {
	var page = new ZmPreferencesPage(parent, section, controller);
	page.showMe = JtZbrDlp.showMe;
	page.hideMe = JtZbrDlp.hideMe;
	page.hasResetButton = JtZbrDlp.no;
	return page;
};

JtZbrDlp.no = function() {
	return false;
};

/* these two take the place of the methods of the page; "this" is the page */
JtZbrDlp.showMe = function() {
	DwtTabViewPage.prototype.showMe.call(this);
	Dwt.setTitle(this._title);
	this._controller._resetOperations(this._controller._toolbar, this._section.id);
	this.hasRendered = true;
	JtZbrDlp.instance._host = this.getHtmlElement();
	JtZbrDlp.instance._open = true;
	JtZbrDlp.instance._mount();
};

JtZbrDlp.hideMe = function() {
	DwtTabViewPage.prototype.hideMe.call(this);
	JtZbrDlp.instance._open = false;
	JtZbrDlp.instance._leave();
};

/* another part of the web client is shown or Preferences again: Preferences does not tell its pages */
JtZbrDlp.prototype.onShowView = function(viewId) {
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
	var el = this._host, box = document.createElement("div"), root;
	this._leave();
	while (el.firstChild) {
		el.removeChild(el.firstChild);
	}
	el.style.overflow = "auto";
	box.className = "JtDlp JtDlp-classic" + (JtZbrDlp.isDark(el) ? " JtDlp-dark" : "");
	box.id = "JtZbrDlpPage";
	box.onkeydown = JtZbrDlp.keys;
	el.appendChild(box);
	JtZbrDlp.add(box, "h1", this._text("label"));
	JtZbrDlp.add(box, "p", this._text("intro"));
	root = JtZbrDlp.add(box, "div", "");
	this._page = new JtDlpUi.Page(root, {
		text: AjxCallback.simpleClosure(this._text, this),
		locale: String(appCtxt.get(ZmSetting.LOCALE_NAME) || window.appRequestLocaleId || "en"),
		post: AjxCallback.simpleClosure(this._post, this),
		file: AjxCallback.simpleClosure(this._file, this)
	});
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

/* Classic skins draw Preferences light; a dark custom skin gets the dark colours: measures what is behind the page */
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
