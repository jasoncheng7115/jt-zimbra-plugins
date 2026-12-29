/*
 * jt-zbr-dir - Classic UI zimlet: the user's own address-book passwords for Outlook and Thunderbird (SPEC 8.2).
 *
 * A page of its own in Preferences ("LDAP address book password") with the shared UI (jt_zbr_dir_ui.js): own
 * passwords (create, revoke), set-up steps for Outlook and Thunderbird, own sign-ins of the last 30 days.
 * Server: POST /service/extension/jt-zbr-dir with the Zimbra session, its CSRF token and the X-JtZbrDir marker.
 * ES3, ASCII only; methods on the prototype (Zimbra's zimlet compressor, see jt_zbr_dir_ui.js).
 * Source: https://github.com/jasoncheng7115/jt-zimbra-plugins (AGPL-3.0).
 */

function jt_zbr_dir_HandlerObject() {
}
jt_zbr_dir_HandlerObject.prototype = new ZmZimletBase();
jt_zbr_dir_HandlerObject.prototype.constructor = jt_zbr_dir_HandlerObject;

var JtZbrDir = jt_zbr_dir_HandlerObject;

JtZbrDir.VERSION = "@VERSION@";   // set by build.py from ../VERSION
JtZbrDir.ENDPOINT = "/service/extension/jt-zbr-dir";
JtZbrDir.TIMEOUT_MS = 30000;
JtZbrDir.instance = null;
JtZbrDir.SECTION = "JT_ZBR_DIR";   // the page in Preferences

JtZbrDir.prototype.init = function() {
	JtZbrDir.instance = this;
	if (appCtxt.isChildWindow || !window.ZmPref || !ZmPref.registerPrefSection) {
		return;
	}
	ZmPref.registerPrefSection(JtZbrDir.SECTION, {title: this._text("title"), icon: "JtZbrDir-icon", priority: 26,
		manageChanges: true, prefs: [], createView: JtZbrDir.view});
};

/* called by Preferences when it opens: its classes are loaded only then */
JtZbrDir.view = function(parent, section, controller) {
	var page = new ZmPreferencesPage(parent, section, controller);
	page.showMe = JtZbrDir.showMe;
	page.hideMe = JtZbrDir.hideMe;
	page.hasResetButton = JtZbrDir.no;
	return page;
};

JtZbrDir.no = function() {
	return false;
};

/* these two take the place of the methods of the page; "this" is the page */
JtZbrDir.showMe = function() {
	DwtTabViewPage.prototype.showMe.call(this);
	Dwt.setTitle(this._title);
	this._controller._resetOperations(this._controller._toolbar, this._section.id);
	this.hasRendered = true;
	JtZbrDir.instance._showIn(this.getHtmlElement());
};

JtZbrDir.hideMe = function() {
	DwtTabViewPage.prototype.hideMe.call(this);
	JtZbrDir.instance._leave();
	JtZbrDir.instance._open = false;
};

/* another part of the web client is shown (Mail, Calendar, ...) or Preferences again: Preferences does not tell its pages */
JtZbrDir.prototype.onShowView = function(viewId) {
	if (!this._open) {
		return;
	}
	if (/^PREF/.test(String(viewId))) {
		if (!this._mounted) {
			this._mountUi();
		}
	} else {
		this._leave();
	}
};

/* the raw text of a key in the UI language (Zimbra loads the matching .properties); the key when unknown */
JtZbrDir.prototype._text = function(key) {
	var s = "";
	try {
		s = this.getMessage(key);
	} catch (e) {
		s = "";
	}
	return typeof s === "string" && s && s.indexOf("???") !== 0 ? s : key;
};

/* the passwords in the page of Preferences */
JtZbrDir.prototype._showIn = function(el) {
	if (!this._ui) {
		this._ui = new JtZbrDirUI({
			t: AjxCallback.simpleClosure(this._text, this),
			api: AjxCallback.simpleClosure(this._api, this),
			version: JtZbrDir.VERSION,
			dark: false
		});
	}
	this._leave();
	while (el.firstChild) {
		el.removeChild(el.firstChild);
	}
	el.style.overflow = "auto";
	this._host = document.createElement("div");
	this._host.className = "JtZbrDir-page";
	this._host.id = "JtZbrDirPage";
	// Tab / Shift-Tab between our own fields: Zimbra's keyboard manager (document keydown) would keep the focus in its
	// own tab group, so Tab stops here and the browser moves the focus
	this._host.onkeydown = JtZbrDir._hostKey;
	el.appendChild(this._host);
	this._open = true;
	this._mountUi();
};

JtZbrDir.prototype._mountUi = function() {
	this._ui.mount(this._host);
	this._mounted = true;
	this._ui.setDark(JtZbrDir.isDark(this._host));
};

/* drops everything the page holds, passwords first */
JtZbrDir.prototype._leave = function() {
	if (this._mounted) {
		this._mounted = false;
		this._ui.unmount();
	}
};

JtZbrDir._hostKey = function(ev) {
	ev = ev || window.event;
	var t = ev && (ev.target || ev.srcElement);
	// Tab, and Enter / Space on one of our buttons (the set-up headings, Copy, tabs): handled by the browser, not by
	// Zimbra's keyboard manager, which would keep the button from being pressed
	if (ev && (ev.keyCode === 9 || ev.key === "Tab"
		|| ((ev.keyCode === 13 || ev.keyCode === 32) && t && t.tagName === "BUTTON"))) {
		if (ev.stopPropagation) {
			ev.stopPropagation();
		}
		ev.cancelBubble = true;
	}
	return true;
};

/*
 * POST an action to the extension; cb(status, data), data = parsed JSON or null. Identity = the Zimbra session cookie.
 * Passwords are only in the body; nothing here logs a request or an answer.
 */
JtZbrDir.prototype._api = function(body, cb) {
	var headers = {
		"Content-Type": "application/json",
		"X-Zimbra-Csrf-Token": window.csrfToken || "",
		"X-JtZbrDir": "1"
	};
	AjxRpc.invoke(JSON.stringify(body || {}), JtZbrDir.ENDPOINT, headers,
		new AjxCallback(this, this._apiDone, [cb]), false, JtZbrDir.TIMEOUT_MS);
};

JtZbrDir.prototype._apiDone = function(cb, resp) {
	var data = null;
	if (resp && resp.text) {
		try {
			data = JSON.parse(resp.text);
		} catch (e) {
			data = null;
		}
	}
	var status = resp && resp.success ? 200 : (resp && resp.status ? resp.status : 0);
	cb(status, data);
};

/*
 * Light or dark: every Classic skin of Zimbra 10.1 draws Preferences light, so this measures what is actually drawn
 * behind the page (a dark custom skin then gets the dark colours).
 */
JtZbrDir.isDark = function(el) {
	for (var e = el; e && e.nodeType === 1; e = e.parentNode) {
		var bg = window.getComputedStyle ? window.getComputedStyle(e).backgroundColor || "" : "";
		var m = bg.match(/rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([\d.]+))?\)/);
		if (m && (m[4] === undefined || parseFloat(m[4]) >= 0.5)) {
			return (0.2126 * m[1] + 0.7152 * m[2] + 0.0722 * m[3]) / 255 < 0.5;
		}
	}
	return false;
};
