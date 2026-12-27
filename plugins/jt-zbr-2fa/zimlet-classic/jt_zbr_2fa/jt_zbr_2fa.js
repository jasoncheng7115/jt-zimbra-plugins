/*
 * jt-zbr-2fa - Classic UI zimlet: asks for a code when the server wants one for a change of the two-factor settings.
 *
 * Zimbra's own Preferences page sends these requests without a code. The server (extension jt-zbr-2fa) answers
 * account.TWO_FACTOR_AUTH_REQUIRED; this zimlet then shows a small dialog and sends the same request again with the
 * code. Everything else on the page is Zimbra's own. Without this zimlet the page only shows an error.
 * ES3, ASCII only; methods on the prototype (Zimbra's zimlet compressor).
 * Source: https://github.com/jasoncheng7115/jt-zimbra-plugins (AGPL-3.0).
 */

function jt_zbr_2fa_HandlerObject() {
}
jt_zbr_2fa_HandlerObject.prototype = new ZmZimletBase();
jt_zbr_2fa_HandlerObject.prototype.constructor = jt_zbr_2fa_HandlerObject;

var JtZbr2fa = jt_zbr_2fa_HandlerObject;

JtZbr2fa.VERSION = "@VERSION@";   // set by build.py from ../VERSION
JtZbr2fa.MANAGED = ["CreateAppSpecificPasswordRequest", "GenerateScratchCodesRequest"];   // through Zimbra's request manager
JtZbr2fa.DIRECT = ["DisableTwoFactorAuthRequest"];                                       // sent by the page itself
JtZbr2fa.NEED = "account.TWO_FACTOR_AUTH_REQUIRED";
JtZbr2fa.WRONG = "account.TWO_FACTOR_AUTH_FAILED";
JtZbr2fa.instance = null;

JtZbr2fa.prototype.init = function() {
	JtZbr2fa.instance = this;
	if (window.ZmRequestMgr && !ZmRequestMgr.prototype._jtZbr2faSend) {
		ZmRequestMgr.prototype._jtZbr2faSend = ZmRequestMgr.prototype.sendRequest;
		ZmRequestMgr.prototype.sendRequest = JtZbr2fa.sendRequest;
	}
	if (window.ZmCsfeCommand && !ZmCsfeCommand.prototype._jtZbr2faInvoke) {
		ZmCsfeCommand.prototype._jtZbr2faInvoke = ZmCsfeCommand.prototype.invoke;
		ZmCsfeCommand.prototype.invoke = JtZbr2fa.invoke;
	}
	if (window.ZMsg && !ZMsg[JtZbr2fa.NEED]) {
		ZMsg[JtZbr2fa.NEED] = this._text("needed");   // Zimbra has no text for it: "unknown error"
	}
};

/* the name of the request when it is one of these, or null */
JtZbr2fa.requestOf = function(params, names) {
	var i;
	if (params && params.jsonObj && params.asyncMode) {
		for (i = 0; i < names.length; i++) {
			if (params.jsonObj[names[i]]) {
				return names[i];
			}
		}
	}
	return null;
};

JtZbr2fa.copy = function(o) {
	var c = {}, k;
	for (k in o) {
		c[k] = o[k];
	}
	return c;
};

/* takes the place of ZmRequestMgr.prototype.sendRequest; "this" is the request manager */
JtZbr2fa.sendRequest = function(params) {
	var name = JtZbr2fa.requestOf(params, JtZbr2fa.MANAGED);
	var own;
	if (!name || !JtZbr2fa.instance) {
		return this._jtZbr2faSend(params);
	}
	own = JtZbr2fa.copy(params);
	own.errorCallback = new AjxCallback(null, JtZbr2fa.refused, [this, params, name]);
	return this._jtZbr2faSend(own);
};

/* the answer tells Zimbra whether the error was dealt with */
JtZbr2fa.refused = function(manager, params, name, ex) {
	var code = ex ? ex.code : null;
	if (code === JtZbr2fa.NEED || code === JtZbr2fa.WRONG) {
		JtZbr2fa.instance.ask({params: params, name: name, wrong: code === JtZbr2fa.WRONG,
			send: new AjxCallback(null, JtZbr2fa.sendAgain, [manager]),
			cancel: new AjxCallback(null, JtZbr2fa.giveUp, [params, ex])});
		return true;
	}
	return params.errorCallback ? JtZbr2fa.run(params.errorCallback, ex) : false;
};

JtZbr2fa.sendAgain = function(manager, params) {
	manager.sendRequest(params);
};

JtZbr2fa.giveUp = function(params, ex) {
	if (params.errorCallback) {
		JtZbr2fa.run(params.errorCallback, ex);
	}
};

/* takes the place of ZmCsfeCommand.prototype.invoke; "this" is the command */
JtZbr2fa.invoke = function(params) {
	var name = JtZbr2fa.requestOf(params, JtZbr2fa.DIRECT);
	var own;
	if (!name || !params.callback || !JtZbr2fa.instance) {
		return this._jtZbr2faInvoke(params);
	}
	own = JtZbr2fa.copy(params);
	own.callback = new AjxCallback(null, JtZbr2fa.answered, [params, name]);
	return this._jtZbr2faInvoke(own);
};

JtZbr2fa.answered = function(params, name, result) {
	var ex = result && result.isException && result.isException() ? result.getException() : null;
	var code = ex ? ex.code : null;
	if (code === JtZbr2fa.NEED || code === JtZbr2fa.WRONG) {
		JtZbr2fa.instance.ask({params: params, name: name, wrong: code === JtZbr2fa.WRONG,
			send: new AjxCallback(null, JtZbr2fa.invokeAgain, []),
			cancel: new AjxCallback(null, JtZbr2fa.run, [params.callback, result])});
		return;
	}
	JtZbr2fa.run(params.callback, result);
};

JtZbr2fa.invokeAgain = function(params) {
	new ZmCsfeCommand().invoke(params);
};

/* the page gives a function or an AjxCallback */
JtZbr2fa.run = function(callback, result) {
	return callback.run ? callback.run(result) : callback(result);
};

JtZbr2fa.prototype._text = function(key) {
	var s = "";
	try {
		s = this.getMessage(key);
	} catch (e) {
		s = "";
	}
	return typeof s === "string" && s && s.indexOf("???") !== 0 ? s : key;
};

/* w: params and name of the request, wrong (a code was refused), send (gets the new params), cancel */
JtZbr2fa.prototype.ask = function(w) {
	var d;
	this._waiting = w;
	if (!this._dlg) {
		this._create();
	}
	d = this._dlg;
	this._error.style.display = w.wrong ? "" : "none";
	this._input.value = "";
	d.popup();
	this._input.focus();
};

JtZbr2fa.prototype._create = function() {
	var view = new DwtComposite({parent: appCtxt.getShell()});
	var el = view.getHtmlElement();
	var id = Dwt.getNextId("JtZbr2fa");
	var p = document.createElement("div");
	var label = document.createElement("label");
	var input = document.createElement("input");
	var error = document.createElement("div");
	el.style.width = "360px";
	p.style.marginBottom = "10px";
	p.appendChild(document.createTextNode(this._text("prompt")));
	label.setAttribute("for", id);
	label.appendChild(document.createTextNode(this._text("code")));
	label.style.display = "block";
	label.style.marginBottom = "4px";
	input.type = "text";
	input.id = id;
	input.setAttribute("autocomplete", "one-time-code");
	input.setAttribute("maxlength", "20");
	input.style.width = "180px";
	error.setAttribute("role", "alert");
	error.style.color = "#b3261e";
	error.style.marginTop = "8px";
	error.appendChild(document.createTextNode(this._text("wrong")));
	el.appendChild(p);
	el.appendChild(label);
	el.appendChild(input);
	el.appendChild(error);
	this._input = input;
	this._error = error;
	this._dlg = this._createDialog({title: this._text("title"), view: view,
		standardButtons: [DwtDialog.CANCEL_BUTTON, DwtDialog.OK_BUTTON], parent: appCtxt.getShell()});
	this._dlg.setButtonListener(DwtDialog.OK_BUTTON, new AjxListener(this, this._send));
	this._dlg.setButtonListener(DwtDialog.CANCEL_BUTTON, new AjxListener(this, this._cancel));
	this._dlg.setEnterListener(new AjxListener(this, this._send));
	this._dlg.addPopdownListener(new AjxListener(this, this._cancel));   // Esc
};

JtZbr2fa.prototype._send = function() {
	var w = this._waiting;
	var code = this._input.value.replace(/[\s-]/g, "");
	var body, again;
	if (!w || !code) {
		this._input.focus();
		return;
	}
	this._waiting = null;   // the popdown below is not a cancel
	this._dlg.popdown();
	again = JtZbr2fa.copy(w.params);
	body = JtZbr2fa.copy(w.params.jsonObj[w.name]);
	body.twoFactorCode = {_content: code};
	again.jsonObj = {};
	again.jsonObj[w.name] = body;
	w.send.run(again);
};

/* the page gets the server's first answer and shows it as an error */
JtZbr2fa.prototype._cancel = function() {
	var w = this._waiting;
	if (w) {
		this._waiting = null;
		if (this._dlg.isPoppedUp()) {
			this._dlg.popdown();
		}
		w.cancel.run();
	}
};
