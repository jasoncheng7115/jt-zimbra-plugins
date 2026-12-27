/*
 * jt-zbr-sso - Classic UI zimlet: the user's application codes for mail programs and phones.
 *
 * When the server says that login through an identity provider is on for this user, the menu at the top right gets the
 * item "Application codes". It opens a dialog: codes with dates, remove, new code. For a new code the person logs in again
 * at the provider, in a small window. Users of other domains see nothing.
 * ES3, ASCII only; methods on the prototype (Zimbra's zimlet compressor).
 * Source: https://github.com/jasoncheng7115/jt-zimbra-plugins (AGPL-3.0).
 */

function jt_zbr_sso_HandlerObject() {
}
jt_zbr_sso_HandlerObject.prototype = new ZmZimletBase();
jt_zbr_sso_HandlerObject.prototype.constructor = jt_zbr_sso_HandlerObject;

var JtZbrSso = jt_zbr_sso_HandlerObject;

JtZbrSso.VERSION = "@VERSION@";   // set by build_zimlets.py from ../VERSION
JtZbrSso.ENDPOINT = "/service/extension/jt-zbr-sso";
JtZbrSso.TIMEOUT_MS = 60000;
JtZbrSso.ASK_EVERY_MS = 2000;
JtZbrSso.ASK_TIMES = 300;
JtZbrSso.KNOWN = {name: 1, name_used: 1, too_many: 1, password: 1, session: 1, csrf: 1, switched_off: 1, own_session_only: 1};

JtZbrSso.prototype.init = function() {
	if (!appCtxt.isChildWindow) {
		this._api({action: "status"}, new AjxCallback(this, this._begin));
	}
};

JtZbrSso.prototype._begin = function(status, data) {
	var app = appCtxt.getAppController();
	var menu = app && app._helpButton && app._helpButton.getMenu ? app._helpButton.getMenu() : null;
	var password, i, item;
	if (status !== 200 || !data || !menu) {
		return;
	}
	password = menu.getItemById ? menu.getItemById(ZmOperation.MENUITEM_ID, "changePassword") : null;
	i = menu.getItemCount() - (password ? 2 : 1);
	item = menu.createMenuItem("jtZbrSso", {text: this._text("menu"), index: i < 0 ? 0 : i});
	item.addSelectionListener(new AjxListener(this, this.open));
	if (password && !data.local) {
		password.setVisible(false);   // Zimbra's own password is not used any more
	}
};

JtZbrSso.prototype._text = function(key) {
	var s = "";
	try {
		s = this.getMessage(key);
	} catch (e) {
		s = "";
	}
	return typeof s === "string" && s && s.indexOf("???") !== 0 ? s : key;
};

/* cb gets the HTTP status and the parsed answer or null */
JtZbrSso.prototype._api = function(body, cb) {
	AjxRpc.invoke(JSON.stringify(body), JtZbrSso.ENDPOINT, {"Content-Type": "application/json",
		"X-Zimbra-Csrf-Token": window.csrfToken || "", "X-JtZbrSso": "1"},
		new AjxCallback(this, this._answer, [cb]), false, JtZbrSso.TIMEOUT_MS);
};

JtZbrSso.prototype._answer = function(cb, resp) {
	var data = null;
	if (resp && resp.text) {
		try {
			data = JSON.parse(resp.text);
		} catch (e) {
			data = null;
		}
	}
	cb.run(resp && resp.success ? 200 : (resp && resp.status ? resp.status : 0), data);
};

JtZbrSso.prototype.open = function() {
	if (!this._dlg) {
		this._create();
	}
	this._wait = 0;
	this._shown("");
	this._say("");
	this._input.value = "";
	this._password.value = "";
	this._dlg.popup();
	this._input.focus();
	this._api({action: "status"}, new AjxCallback(this, this._loaded));
};

/* tag, class or null, text or null, parent or null */
JtZbrSso.add = function(tag, css, text, parent) {
	var e = document.createElement(tag);
	if (css) {
		e.style.cssText = css;
	}
	if (text) {
		e.appendChild(document.createTextNode(text));
	}
	if (parent) {
		parent.appendChild(e);
	}
	return e;
};

JtZbrSso.empty = function(e) {
	while (e.firstChild) {
		e.removeChild(e.firstChild);
	}
};

JtZbrSso.prototype._field = function(parent, key, type) {
	var id = Dwt.getNextId("JtZbrSso");
	var box = JtZbrSso.add("div", "margin:0 0 10px", null, parent);
	var label = JtZbrSso.add("label", "display:block;margin:0 0 4px", this._text(key), box);
	var input = JtZbrSso.add("input", "width:260px", null, box);
	label.setAttribute("for", id);
	input.id = id;
	input.type = type;
	input.setAttribute("autocomplete", type === "password" ? "current-password" : "off");
	input.setAttribute("maxlength", type === "password" ? "200" : "60");
	return input;
};

JtZbrSso.prototype._create = function() {
	var view = new DwtComposite({parent: appCtxt.getShell()});
	var el = view.getHtmlElement();
	var row;
	el.style.width = "540px";
	JtZbrSso.add("div", "margin:0 0 12px;line-height:1.5", this._text("intro"), el);
	this._list = JtZbrSso.add("div", "margin:0 0 14px;max-height:220px;overflow:auto", null, el);
	this._form = JtZbrSso.add("div", null, null, el);
	this._input = this._field(this._form, "name", "text");
	this._password = this._field(this._form, "password", "password");
	row = JtZbrSso.add("div", null, null, this._form);
	this._button = new DwtButton({parent: view, parentElement: row});
	this._button.setText(this._text("create"));
	this._button.addSelectionListener(new AjxListener(this, this._new));
	this._code = JtZbrSso.add("div", "display:none;margin:12px 0 0;padding:10px 12px;border:1px solid #9bb8cc;background:#eef5fa;color:#1f2933", null, el);
	this._code.setAttribute("role", "status");
	this._msg = JtZbrSso.add("div", "margin:10px 0 0;min-height:1.5em", null, el);
	this._msg.setAttribute("role", "alert");
	this._days = JtZbrSso.add("div", "margin:4px 0 0;color:#5b6b7a", null, el);
	this._dlg = this._createDialog({title: this._text("menu"), view: view,
		standardButtons: [DwtDialog.DISMISS_BUTTON], parent: appCtxt.getShell()});
	this._dlg.setButtonListener(DwtDialog.DISMISS_BUTTON, new AjxListener(this, this._close));
	this._dlg.getButton(DwtDialog.DISMISS_BUTTON).setText(this._text("close"));   // Zimbra has no Chinese text for it
	this._dlg.setEnterListener(new AjxListener(this, this._new));
	this._dlg.addPopdownListener(new AjxListener(this, this._closed));
};

JtZbrSso.prototype._close = function() {
	this._dlg.popdown();
};

/* also after Esc: nothing secret stays in the page, and nobody waits any longer */
JtZbrSso.prototype._closed = function() {
	this._wait = 0;
	this._shown("");
	this._password.value = "";
	this._button.setEnabled(true);
};

JtZbrSso.prototype._say = function(key, good) {
	JtZbrSso.empty(this._msg);
	this._msg.style.color = good ? "inherit" : "#b3261e";
	if (key) {
		this._msg.appendChild(document.createTextNode(this._text(key)));
	}
};

JtZbrSso.prototype._fail = function(status, data) {
	var code = data && data.error;
	this._button.setEnabled(true);
	this._say("error_" + (JtZbrSso.KNOWN[code] ? code : "other"));
};

/* the new code, once */
JtZbrSso.prototype._shown = function(code) {
	var box = this._code;
	var b;
	JtZbrSso.empty(box);
	box.style.display = code ? "" : "none";
	if (code) {
		JtZbrSso.add("div", "margin:0 0 6px", this._text("shown_once"), box);
		b = JtZbrSso.add("div", "font:bold 18px monospace;letter-spacing:1px;-moz-user-select:all;-webkit-user-select:all;user-select:all",
			code.replace(/(.{4})(?=.)/g, "$1 "), box);
		b.id = "JtZbrSsoCode";
	}
};

JtZbrSso.date = function(ms) {
	return ms ? AjxDateUtil.simpleComputeDateStr(new Date(ms)) : "-";
};

JtZbrSso.prototype._loaded = function(status, data) {
	var table, row, i, c, b;
	if (status !== 200 || !data) {
		this._fail(status, data);
		return;
	}
	this._state = data;
	JtZbrSso.empty(this._list);
	if (!data.codes.length) {
		JtZbrSso.add("div", "color:#5b6b7a", this._text("none"), this._list);
	} else {
		table = JtZbrSso.add("table", "width:100%;border-collapse:collapse", null, this._list);
		row = table.insertRow(-1);
		for (i = 0; i < 4; i++) {
			JtZbrSso.add("th", "text-align:left;padding:4px 8px 4px 0;font-weight:bold", i < 3 ? this._text(["program", "made", "used"][i]) : "", row);
		}
		for (i = 0; i < data.codes.length; i++) {
			c = data.codes[i];
			row = table.insertRow(-1);
			JtZbrSso.add("td", "padding:4px 8px 4px 0;border-top:1px solid #d9dfe5;word-break:break-word", c.name, row);
			JtZbrSso.add("td", "padding:4px 8px 4px 0;border-top:1px solid #d9dfe5;white-space:nowrap", JtZbrSso.date(c.created), row);
			JtZbrSso.add("td", "padding:4px 8px 4px 0;border-top:1px solid #d9dfe5;white-space:nowrap", JtZbrSso.date(c.used), row);
			b = JtZbrSso.add("button", null, this._text("remove"), JtZbrSso.add("td", "border-top:1px solid #d9dfe5;text-align:right", null, row));
			b.type = "button";
			b.setAttribute("aria-label", this._text("remove") + ": " + c.name);
			b.onclick = AjxCallback.simpleClosure(this._remove, this, c.name);
		}
	}
	this._password.parentNode.style.display = data.local ? "" : "none";
	JtZbrSso.empty(this._days);
	if (data.days) {
		this._days.appendChild(document.createTextNode(AjxMessageFormat.format(this._text("days"), [String(data.days)])));
	}
};

JtZbrSso.prototype._remove = function(name) {
	var d = appCtxt.getOkCancelMsgDialog();
	d.reset();
	d.setMessage(AjxStringUtil.htmlEncode(AjxMessageFormat.format(this._text("remove_sure"), [name])), DwtMessageDialog.WARNING_STYLE);
	d.registerCallback(DwtDialog.OK_BUTTON, this._removeNow, this, [d, name]);
	d.popup();
};

JtZbrSso.prototype._removeNow = function(d, name) {
	d.popdown();
	this._shown("");
	this._say("");
	this._api({action: "revoke", name: name}, new AjxCallback(this, this._loaded));
};

JtZbrSso.prototype._new = function() {
	var name = AjxStringUtil.trim(this._input.value);
	var s = this._state;
	if (!s || !this._button.getEnabled()) {
		return;
	}
	if (!name || s.local && !this._password.value) {
		(name ? this._password : this._input).focus();
		return;
	}
	this._say("");
	this._shown("");
	if (!s.local && !s.confirmed) {
		// opened here, in the click: later the browser would block it
		if (!window.open(s.confirm, "JtZbrSsoConfirm", "width=520,height=720")) {
			this._say("blocked");
			return;
		}
		this._button.setEnabled(false);
		this._say("confirm", true);
		this._wait = JtZbrSso.ASK_TIMES;
		this._later();
		return;
	}
	this._make(name);
};

JtZbrSso.prototype._make = function(name) {
	this._button.setEnabled(false);
	this._api({action: "create", name: name, password: this._state.local ? this._password.value : ""}, new AjxCallback(this, this._made));
};

JtZbrSso.prototype._made = function(status, data) {
	if (status !== 200 || !data || !data.code) {
		if (data && data.error === "confirm") {   // the ten minutes are over
			this._state.confirmed = false;
			this._button.setEnabled(true);
			this._say("confirm_again");
			return;
		}
		this._fail(status, data);
		return;
	}
	this._button.setEnabled(true);
	this._input.value = "";
	this._password.value = "";
	this._say("");
	this._loaded(200, data);
	if (this._dlg.isPoppedUp()) {
		this._shown(data.code);
	}
};

JtZbrSso.prototype._later = function() {
	AjxTimedAction.scheduleAction(new AjxTimedAction(this, this._ask), JtZbrSso.ASK_EVERY_MS);
};

/* the small window has its own page; this one asks the server whether the person is confirmed */
JtZbrSso.prototype._ask = function() {
	if (this._wait > 0) {
		this._api({action: "status"}, new AjxCallback(this, this._asked));
	}
};

JtZbrSso.prototype._asked = function(status, data) {
	if (this._wait <= 0) {   // dialog closed meanwhile
		return;
	}
	if (status === 200 && data && data.confirmed) {
		this._wait = 0;
		this._state = data;
		this._make(AjxStringUtil.trim(this._input.value) || this._text("program"));
		return;
	}
	this._wait--;
	if (this._wait === 0 || status === 401 || status === 403) {
		this._wait = 0;
		this._button.setEnabled(true);
		this._say("confirm_again");
		return;
	}
	this._later();
};
