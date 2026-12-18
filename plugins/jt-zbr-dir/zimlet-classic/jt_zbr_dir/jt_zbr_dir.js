/*
 * jt-zbr-dir - Classic UI zimlet: the user's own address-book passwords for Outlook and Thunderbird (SPEC 8.2).
 *
 * "Address book password" in the left Zimlets panel opens a dialog with the shared UI (jt_zbr_dir_ui.js): own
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
JtZbrDir.CLOSE_BUTTON = "JtZbrDirClose";

JtZbrDir.prototype.init = function() {
	JtZbrDir.instance = this;
};

/* the panel item: a click (or the context menu) opens the dialog */
JtZbrDir.prototype.singleClicked = function() {
	this.open();
};

JtZbrDir.prototype.doubleClicked = function() {
	this.open();
};

JtZbrDir.prototype.menuItemSelected = function(id) {
	if (id === "JTZBRDIR_OPEN") {
		this.open();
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

JtZbrDir.prototype.open = function() {
	if (!this._dlg) {
		this._createDialog();
	}
	if (this._dlg.isPoppedUp()) {
		return;
	}
	this._ui.mount(this._host);   // first: the dialog is centred for its full size when it pops up
	this._dlg.popup();
	this._ui.setDark(JtZbrDir.isDark(this._host));
};

JtZbrDir.prototype._createDialog = function() {
	// own Close button: its label comes from our texts (Zimbra's own "Close" is not translated in every language);
	// Esc still closes the dialog (DwtDialog pops down on Esc)
	var close = new DwtDialog_ButtonDescriptor(JtZbrDir.CLOSE_BUTTON, this._text("close"), DwtDialog.ALIGN_RIGHT,
		new AjxCallback(this, this._close));
	var dlg = new DwtDialog({ parent: appCtxt.getShell(), title: this._text("title"),
		standardButtons: DwtDialog.NO_BUTTONS, extraButtons: [close], id: "JtZbrDirDialog" });
	var view = new DwtComposite({ parent: dlg, className: "JtZbrDir-dlgview" });
	dlg.setView(view);
	this._host = view.getHtmlElement();
	// Tab / Shift-Tab between our own fields: Zimbra's keyboard manager (document keydown) would keep the focus in its
	// own tab group, so Tab stops here and the browser moves the focus (Esc still reaches the dialog and closes it)
	this._host.onkeydown = JtZbrDir._hostKey;
	this._dlg = dlg;
	this._ui = new JtZbrDirUI({
		t: AjxCallback.simpleClosure(this._text, this),
		api: AjxCallback.simpleClosure(this._api, this),
		version: JtZbrDir.VERSION,
		dark: false
	});
	// closing (Close button, Esc) drops everything the UI holds, passwords first
	dlg.addPopdownListener(new AjxListener(this, this._onPopdown));
};

JtZbrDir.prototype._close = function() {
	if (this._dlg) {
		this._dlg.popdown();
	}
};

JtZbrDir._hostKey = function(ev) {
	ev = ev || window.event;
	var t = ev && (ev.target || ev.srcElement);
	// Tab, and Enter / Space on one of our buttons (the set-up headings, Copy, tabs): handled by the browser, not by
	// Zimbra's keyboard manager, which would take Enter for the dialog and keep the button from being pressed
	if (ev && (ev.keyCode === 9 || ev.key === "Tab"
		|| ((ev.keyCode === 13 || ev.keyCode === 32) && t && t.tagName === "BUTTON"))) {
		if (ev.stopPropagation) {
			ev.stopPropagation();
		}
		ev.cancelBubble = true;
	}
	return true;
};

JtZbrDir.prototype._onPopdown = function() {
	if (this._ui) {
		this._ui.unmount();
	}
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
 * Light or dark: every Classic skin of Zimbra 10.1 draws dialogs light, so this measures what is actually drawn
 * behind the dialog's content (a dark custom skin then gets the dark colours).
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
