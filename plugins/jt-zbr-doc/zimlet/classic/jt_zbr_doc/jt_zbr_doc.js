/*
 * jt-zbr-doc - Classic UI zimlet: "Online documents" (view and edit Office files on the document server that the
 * administrator set up).
 *
 * Mail attachments: "View online" and "Save to Briefcase and edit" next to each attachment whose file type the
 * server offers (ZmMailMsgView attachment link handlers).
 * Where our "View online" is offered, Zimbra's own attachment "Preview" link is left out, and the Briefcase reading
 * pane shows the file in our viewer instead of Zimbra's preview (PDF files in Zimbra's own PDF viewer). Older versions
 * of a document (rows #1, #2 ...) open read only.
 * Briefcase: "View online" / "Edit online" in the toolbar and the context menu, plus "Open in new browser tab" (or
 * "Open in a Zimbra tab" when the administrator made the browser tab the default).
 *
 * Opening: POST /service/extension/jt-zbr-doc {action: open} (Zimbra session + CSRF token + X-JtZbrDoc marker) ->
 * one-time ticket (60 s, single use) -> hidden form POST of the ticket to /service/extension/jt-zbr-doc/host, either
 * into a new browser tab or into an iframe inside a Zimbra app tab. Several documents can be open at once, each in
 * its own tab. The ticket never goes into a URL.
 * The server checks everything again (format, size, permission, view only); hiding a button here is only comfort.
 * Everything from the server or from a mail (file names) is put on the page as text, or HTML-escaped where Zimbra
 * wants HTML (attachment link handlers, dialogs, tab titles).
 * Pure ASCII, ES3 syntax (Zimbra compiles zimlets on the server with an old parser); top-level functions only, so
 * the server's compressor never sees long scope chains.
 * Source: https://github.com/jasoncheng7115/jt-zimbra-plugins (AGPL-3.0).
 */

function jt_zbr_doc_HandlerObject() {
}
jt_zbr_doc_HandlerObject.prototype = new ZmZimletBase();
jt_zbr_doc_HandlerObject.prototype.constructor = jt_zbr_doc_HandlerObject;

var JtZbrDoc = jt_zbr_doc_HandlerObject;

JtZbrDoc.VERSION = "__VERSION__";   // set by build.py
JtZbrDoc.ENDPOINT = "/service/extension/jt-zbr-doc";
JtZbrDoc.HOST_PATH = "/service/extension/jt-zbr-doc/host";
JtZbrDoc.OP_VIEW = "JT_ZBR_DOC_VIEW";
JtZbrDoc.OP_EDIT = "JT_ZBR_DOC_EDIT";
JtZbrDoc.OP_ALT = "JT_ZBR_DOC_ALT";          // context menu: the other opening place (submenu view / edit)
JtZbrDoc.OP_ALT_VIEW = "JT_ZBR_DOC_ALT_VIEW";
JtZbrDoc.OP_ALT_EDIT = "JT_ZBR_DOC_ALT_EDIT";
JtZbrDoc.OP_NEWTAB = "JT_ZBR_DOC_NEWTAB";    // toolbar of an open document: move it to a new browser tab
JtZbrDoc.OP_CLOSE = "JT_ZBR_DOC_CLOSE";      // toolbar of an open document: close its tab
JtZbrDoc.HANDLER_ID = "jt_zbr_doc";

JtZbrDoc.EXT_RE = /^[a-z0-9]{1,10}$/;
JtZbrDoc.ID_RE = /^(?:[0-9A-Za-z-]{1,64}:)?[0-9]{1,10}$/;            // "123" or "<owner zimbraId>:123"
JtZbrDoc.PART_RE = /^[0-9]{1,5}(?:\.[0-9]{1,5}){0,30}$/;              // "2", "2.3"
JtZbrDoc.TICKET_RE = /^[A-Za-z0-9_-]{20,200}$/;                       // base64url
JtZbrDoc.CODE_RE = /^[a-z][a-z0-9_]{0,31}$/;
JtZbrDoc.CONVERT_RE = /^(docx|xlsx|pptx)$/;
JtZbrDoc.JOB_RE = /^[A-Za-z0-9_-]{43}$/;
JtZbrDoc.CONVERT_POLL_MS = 1500;
JtZbrDoc.CONVERT_MAX_MS = 200000;
JtZbrDoc.TAB_TEXT_MAX = 24;
// sandbox of the in-app iframe: our own host page (same origin) and the document server inside it may run scripts,
// forms, pop-ups, downloads and dialogs, but cannot navigate the Zimbra page itself
JtZbrDoc.FRAME_SANDBOX = "allow-scripts allow-same-origin allow-forms allow-popups allow-downloads allow-modals";
JtZbrDoc.FRAME_ALLOW = "clipboard-read; clipboard-write; fullscreen";

// Attachment link handlers are registered per content type (ZmMailMsgView._attachmentHandlers[att.ct]); the link is
// shown only when the file extension is one the server offers (info.formats), so a broad list is harmless.
JtZbrDoc.CT = [
	"application/octet-stream", "application/x-msdownload", "application/vnd.ms-office",
	"application/msword", "application/x-msword", "application/rtf", "text/rtf", "text/plain", "text/csv",
	"application/vnd.openxmlformats-officedocument.wordprocessingml.document",
	"application/vnd.openxmlformats-officedocument.wordprocessingml.template",
	"application/vnd.ms-word.document.macroenabled.12", "application/vnd.ms-word.document.macroEnabled.12",
	"application/vnd.ms-excel", "application/x-msexcel", "application/x-excel",
	"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
	"application/vnd.openxmlformats-officedocument.spreadsheetml.template",
	"application/vnd.ms-excel.sheet.macroenabled.12", "application/vnd.ms-excel.sheet.macroEnabled.12",
	"application/vnd.ms-excel.sheet.binary.macroenabled.12", "application/vnd.ms-excel.sheet.binary.macroEnabled.12",
	"application/vnd.ms-powerpoint", "application/x-mspowerpoint",
	"application/vnd.openxmlformats-officedocument.presentationml.presentation",
	"application/vnd.openxmlformats-officedocument.presentationml.slideshow",
	"application/vnd.openxmlformats-officedocument.presentationml.template",
	"application/vnd.ms-powerpoint.presentation.macroenabled.12", "application/vnd.ms-powerpoint.presentation.macroEnabled.12",
	"application/vnd.oasis.opendocument.text", "application/vnd.oasis.opendocument.text-template",
	"application/vnd.oasis.opendocument.spreadsheet", "application/vnd.oasis.opendocument.spreadsheet-template",
	"application/vnd.oasis.opendocument.presentation", "application/vnd.oasis.opendocument.presentation-template",
	"application/vnd.oasis.opendocument.graphics", "application/vnd.oasis.opendocument.graphics-template",
	"application/vnd.visio", "application/vnd.ms-visio.drawing",
	"application/pdf"
];

JtZbrDoc._seq = 0;

/* ---- small helpers (no Zimbra state) ---------------------------------------------------------------------------- */

/* HTML-escape for text and for attribute values in single or double quotes */
JtZbrDoc.esc = function(s) {
	return String(s === null || s === undefined ? "" : s).replace(/&/g, "&amp;").replace(/</g, "&lt;")
		.replace(/>/g, "&gt;").replace(/"/g, "&quot;").replace(/'/g, "&#39;");
};

/* lower-case extension of a file name, "" when there is none or it looks odd */
JtZbrDoc.extOf = function(name) {
	var m = /\.([A-Za-z0-9]{1,10})$/.exec(String(name || ""));
	return m ? m[1].toLowerCase() : "";
};

/* "Report.docx", 2 -> "Report (#2).docx" (same as the server's name for an older version) */
JtZbrDoc.withVersion = function(name, ver) {
	var n = String(name || ""), e = JtZbrDoc.extOf(n), tag = " (#" + ver + ")";
	return e ? n.substring(0, n.length - e.length - 1) + tag + n.substring(n.length - e.length - 1) : n + tag;
};

JtZbrDoc.clip = function(s, n) {
	s = String(s || "");
	return s.length > n ? s.substring(0, n - 1) + "\u2026" : s;
};

/* the "info" answer, checked and reduced to what this zimlet uses */
JtZbrDoc.normInfo = function(d) {
	var out = { enabled: false, viewOnly: true, openIn: "tab", hideZimbraDocs: false, maxSize: 0, formats: {}, count: 0, version: "" };
	if (!d || typeof d !== "object") {
		return out;
	}
	out.enabled = d.enabled === true;
	out.viewOnly = d.viewOnly === true;
	out.openIn = d.openIn === "window" ? "window" : "tab";
	out.hideZimbraDocs = d.hideZimbraDocs === true;   // 0.9.3: the server sends false with zimbraDocs "yield"
	out.maxSize = typeof d.maxSize === "number" && d.maxSize > 0 ? d.maxSize : 0;
	out.version = typeof d.version === "string" ? d.version : "";
	var f = d.formats;
	if (f && typeof f === "object") {
		for (var k in f) {
			if (f.hasOwnProperty(k) && JtZbrDoc.EXT_RE.test(k) && f[k] && typeof f[k] === "object" && (f[k].view === true || f[k].edit === true)) {
				out.formats[k] = { view: f[k].view === true || f[k].edit === true, edit: f[k].edit === true && !out.viewOnly };
				if (!out.formats[k].edit && !out.viewOnly && JtZbrDoc.CONVERT_RE.test(String(f[k].convert || ""))) {
					out.formats[k].convert = f[k].convert;   // 0.9.1: no server edits it, a copy in this format can be edited
				}
				out.count++;
			}
		}
	}
	return out;
};

JtZbrDoc.tabKey = function(req) {
	return req.src === "doc" ? "doc:" + req.id + (req.ver ? "#" + req.ver : "") + ":" + req.mode
		: "att:" + req.msgId + "/" + req.part + ":" + req.mode;
};

/*
 * The document to open for a Briefcase list item: {id, ver}. An older version row (#1, #2 ...: item.isRevision) is
 * its parent document with that version (ver 0 = the current one, also for the newest row); null when unusable.
 */
JtZbrDoc.docOf = function(item) {
	if (!item) {
		return null;
	}
	var id = item.isRevision ? (item.parent && item.parent.id) : item.id;
	if (!JtZbrDoc.ID_RE.test(String(id))) {
		return null;
	}
	var ver = 0;
	if (item.isRevision) {
		ver = parseInt(item.version, 10);
		if (!(ver > 0 && ver < 10000000)) {
			return null;
		}
		if (item.parent && parseInt(item.parent.version, 10) === ver) {
			ver = 0;   // the newest row is the current document
		}
	}
	return { id: String(id), ver: ver };
};

JtZbrDoc.hostUrl = function() {
	return window.location.protocol + "//" + window.location.host + JtZbrDoc.HOST_PATH;
};

/* folder reference for saveAttachment: own folder id, or "<owner zimbraId>:<id>" for a shared (mounted) folder */
JtZbrDoc.folderRef = function(folder) {
	if (!folder) {
		return null;
	}
	var id = folder.link && folder.zid && folder.rid ? folder.zid + ":" + folder.rid : String(folder.id);
	return JtZbrDoc.ID_RE.test(id) ? id : null;
};

/* dark content area? Walks up from el to the first opaque background (same idea as jt-zbr-kanban) */
JtZbrDoc.isDark = function(el) {
	for (var i = 0; el && el.nodeType === 1 && i < 30; i++, el = el.parentNode) {
		var bg = window.getComputedStyle ? (window.getComputedStyle(el).backgroundColor || "") : "";
		var m = /rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([\d.]+))?\)/.exec(bg);
		if (m && (m[4] === undefined || parseFloat(m[4]) >= 0.5)) {
			return (0.2126 * m[1] + 0.7152 * m[2] + 0.0722 * m[3]) / 255 < 0.5;
		}
	}
	return false;
};

JtZbrDoc.el = function(doc, tag, cls, text) {
	var e = doc.createElement(tag);
	if (cls) {
		e.className = cls;
	}
	if (text !== undefined && text !== null) {
		e.appendChild(doc.createTextNode(String(text)));
	}
	return e;
};

/* hidden form that POSTs the ticket; the ticket never goes into a URL */
/*
 * pane: the Briefcase reading-pane preview (the host page fits the page and trims the status bar for it).
 * Every post says whether the Zimbra page is light or dark, so the editor can follow it (Collabora Online).
 */
JtZbrDoc.submitForm = function(doc, target, ticket, pane) {
	var f = doc.createElement("form");
	f.method = "post";
	f.action = JtZbrDoc.hostUrl();
	f.target = target;
	// a new browser tab must never get a handle on this window; "noreferrer" only there, so the POST into our own
	// iframe or pre-opened tab keeps its normal Origin header
	f.setAttribute("rel", target === "_blank" ? "noopener noreferrer" : "noopener");
	f.style.display = "none";
	var i = doc.createElement("input");
	i.type = "hidden";
	i.name = "ticket";
	i.value = ticket;
	f.appendChild(i);
	JtZbrDoc.hiddenField(doc, f, "theme", JtZbrDoc.theme());
	if (pane) {
		JtZbrDoc.hiddenField(doc, f, "pane", "1");
	}
	(doc.body || doc.documentElement).appendChild(f);
	f.submit();
	return f;
};

JtZbrDoc.hiddenField = function(doc, form, name, value) {
	var i = doc.createElement("input");
	i.type = "hidden";
	i.name = name;
	i.value = value;
	form.appendChild(i);
};

/* "dark" when the Zimbra page (its main content area) is dark, else "light" */
JtZbrDoc.theme = function() {
	return JtZbrDoc.isDark(document.getElementById("skin_container_app_main") || document.body) ? "dark" : "light";
};

JtZbrDoc.removeLater = function(node) {
	window.setTimeout(function() {
		if (node && node.parentNode) {
			node.parentNode.removeChild(node);
		}
	}, 2000);
};

/*
 * Opens an empty browser tab right away, while the click still counts as a user action (pop-up blockers), and cuts
 * its link back to this page. The document is posted into it once the ticket is there. null when blocked.
 */
JtZbrDoc.preopen = function(text) {
	var w = null;
	try {
		w = window.open("", "_blank");
	} catch (e) {
		w = null;
	}
	if (!w) {
		return null;
	}
	try {
		w.opener = null;
	} catch (e2) {
		// ignore: the host page drops it too
	}
	try {
		var d = w.document;
		d.title = text;
		var p = JtZbrDoc.el(d, "p", null, text);
		p.style.cssText = "font: 14px sans-serif; color: #555; margin: 40px; text-align: center;";
		(d.body || d.documentElement).appendChild(p);
	} catch (e3) {
		// a browser that does not let us write into it still lets the form post into it
	}
	return w;
};

/* the controller of a document tab: a plain ZmController (created on first use, Zimbra's classes are loaded then) */
JtZbrDoc.controllerClass = function() {
	if (!JtZbrDoc._Ctl) {
		JtZbrDoc._Ctl = JtZbrDoc.makeController();
	}
	return JtZbrDoc._Ctl;
};

JtZbrDoc.makeController = function() {
	var C = function(container, app) {
		ZmController.call(this, container, app);
	};
	C.prototype = new ZmController();
	C.prototype.constructor = C;
	C.prototype.toString = function() {
		return "JtZbrDocController";
	};
	C.prototype.getDefaultViewType = function() {
		return "JTZBRDOC";
	};
	return C;
};

/* ---- start ------------------------------------------------------------------------------------------------------ */

JtZbrDoc.prototype.init = function() {
	this._info = null;        // JtZbrDoc.normInfo(...) once "info" came back
	this._tabs = {};          // tab key -> open document tab
	this._ops = [];           // toolbar buttons and menu items: [widget, "view" | "edit" | "alt"]
	this._pendingViews = [];  // message views drawn before "info" came back
	JtZbrDoc._live = this;
	this._registerAttHandlers();
	this._hookPreview();
	if (document.addEventListener) {
		document.addEventListener("click", AjxCallback.simpleClosure(this._docClick, this), true);
		if (window.addEventListener) {
			window.addEventListener("message", AjxCallback.simpleClosure(this._frameMessage, this), false);
		}
	}
	this._api({ action: "info" }, AjxCallback.simpleClosure(this._gotInfo, this));
};

JtZbrDoc.prototype._gotInfo = function(status, data) {
	this._info = JtZbrDoc.normInfo(status === 200 ? data : null);
	this._applyAvailability();
	var views = this._pendingViews.splice(0);
	for (var i = 0; i < views.length; i++) {
		this._redrawAttLinks(views[i]);
	}
};

/* ---- server calls ----------------------------------------------------------------------------------------------- */

JtZbrDoc.prototype._api = function(body, cb) {
	var xhr = new XMLHttpRequest();
	var done = false;
	xhr.open("POST", JtZbrDoc.ENDPOINT, true);
	xhr.setRequestHeader("Content-Type", "application/json");
	xhr.setRequestHeader("X-Zimbra-Csrf-Token", window.csrfToken || "");
	xhr.setRequestHeader("X-JtZbrDoc", "1");
	xhr.timeout = 60000;
	xhr.onreadystatechange = function() {
		if (xhr.readyState !== 4 || done) {
			return;
		}
		done = true;
		var data = null;
		try {
			data = JSON.parse(xhr.responseText);
		} catch (e) {
			data = null;
		}
		cb(xhr.status, data);
	};
	xhr.send(JSON.stringify(body));
};

/* message for a failed call: error codes of PLAN.md 11.2 plus the session checks of the extension */
JtZbrDoc.prototype._errorText = function(status, data) {
	var code = data && typeof data.error === "string" && JtZbrDoc.CODE_RE.test(data.error) ? data.error : "";
	if (!status) {
		code = "network";
	} else if (!code) {
		code = status === 401 ? "session" : status === 403 ? "not_enabled" : status === 413 ? "size" : status === 429 ? "rate" : "internal";
	}
	var mb = this._info && this._info.maxSize ? Math.round(this._info.maxSize / 1048576) : "?";
	var msg = this._t("e_" + code, { 0: mb });
	if (msg === "e_" + code) {
		return this._t("e_internal") + " (" + code + (status ? ", HTTP " + status : "") + ")";
	}
	if (code === "internal") {
		msg += " (HTTP " + status + ")";
	}
	return msg;
};

JtZbrDoc.prototype._t = function(key, args) {
	var s = this.getMessage(key);
	if (!s || s === key) {
		s = key;
	}
	if (args) {
		s = s.replace(/\{([A-Za-z0-9_]+)\}/g, function(m, k) {
			return args[k] !== undefined && args[k] !== null ? String(args[k]) : m;
		});
	}
	return s;
};

JtZbrDoc.prototype._showError = function(text) {
	var dlg = appCtxt.getMsgDialog();
	dlg.reset();
	dlg.setMessage(JtZbrDoc.esc(text), DwtMessageDialog.WARNING_STYLE, this._t("label"));
	dlg.popup();
};

JtZbrDoc.prototype._status = function(text) {
	try {
		appCtxt.setStatusMsg({ msg: JtZbrDoc.esc(text), level: ZmStatusView.LEVEL_INFO });
	} catch (e) {
		// no status area (separate window): nothing to show
	}
};

/* ---- what may be offered ---------------------------------------------------------------------------------------- */

JtZbrDoc.prototype._on = function() {
	return !!(this._info && this._info.enabled && this._info.count);
};

JtZbrDoc.prototype.canView = function(name) {
	var f = this._on() && this._info.formats[JtZbrDoc.extOf(name)];
	return !!(f && f.view);
};

JtZbrDoc.prototype.canEdit = function(name) {
	var f = this._on() && !this._info.viewOnly && this._info.formats[JtZbrDoc.extOf(name)];
	return !!(f && f.edit);
};

/* 0.9.1: the target format ("docx" ...) when no server edits this file but a converted copy can be edited, else "" */
JtZbrDoc.prototype.canConvert = function(name) {
	var f = this._on() && !this._info.viewOnly && this._info.formats[JtZbrDoc.extOf(name)];
	return f && !f.edit && f.convert ? f.convert : "";
};

JtZbrDoc.prototype._tooBig = function(size) {
	return !!(this._info && this._info.maxSize && size > this._info.maxSize);
};

/* where a document opens: "tab" (Zimbra app tab) or "window" (new browser tab); a message window has no app tabs */
JtZbrDoc.prototype._where = function(where) {
	if (appCtxt.isChildWindow) {
		return "window";
	}
	if (where === "tab" || where === "window") {
		return where;
	}
	return this._info && this._info.openIn === "window" ? "window" : "tab";
};

/* the other place, offered in the context menu */
JtZbrDoc.prototype._altWhere = function() {
	return this._where() === "window" ? "tab" : "window";
};

/* ---- mail attachments ------------------------------------------------------------------------------------------- */

JtZbrDoc.prototype._registerAttHandlers = function() {
	try {
		AjxDispatcher.require("MailCore");
	} catch (e) {
		// mail not available (Briefcase-only account): no attachment links
	}
	if (!window.ZmMailMsgView || !ZmMailMsgView.prototype.addAttachmentLinkHandler) {
		return;
	}
	JtZbrDoc.hookAttInfo();
	for (var i = 0; i < JtZbrDoc.CT.length; i++) {
		ZmMailMsgView.prototype.addAttachmentLinkHandler(JtZbrDoc.CT[i], JtZbrDoc.HANDLER_ID, JtZbrDoc.attHandler);
		var lower = JtZbrDoc.CT[i].toLowerCase();
		if (lower !== JtZbrDoc.CT[i]) {
			ZmMailMsgView.prototype.addAttachmentLinkHandler(lower, JtZbrDoc.HANDLER_ID, JtZbrDoc.attHandler);
		}
	}
};

/*
 * Zimbra's own "Preview" link of an attachment (convert to HTML) is left out where our "View online" link is shown:
 * the attachment list is built from ZmMailMsg.getAttachmentInfo(), so links.html is cleared there for files the
 * document server can show. Everything else (PDF, images, other types, files over the size limit) keeps Zimbra's.
 */
JtZbrDoc.hookAttInfo = function() {
	if (!window.ZmMailMsg || !ZmMailMsg.prototype.getAttachmentInfo || ZmMailMsg.prototype._jtZbrDocAttHooked) {
		return;
	}
	var orig = ZmMailMsg.prototype.getAttachmentInfo;
	ZmMailMsg.prototype.getAttachmentInfo = function() {
		var list = orig.apply(this, arguments);
		try {
			JtZbrDoc.dropBuiltinPreview(list);
		} catch (e) {
			// never break the message view
		}
		return list;
	};
	ZmMailMsg.prototype._jtZbrDocAttHooked = true;
};

JtZbrDoc.dropBuiltinPreview = function(list) {
	var z = JtZbrDoc._live;
	if (!z || !z._on() || !list || !list.length) {
		return;
	}
	for (var i = 0; i < list.length; i++) {
		var a = list[i];
		if (a && a.links && a.links.html && a.part && !a.generated && z.canView(a.label) &&
			!z._tooBig(typeof a.sizeInBytes === "number" ? a.sizeInBytes : 0)) {
			a.links.html = false;
		}
	}
};

/* called by ZmMailMsgView for each attachment ("this" is the message view); returns HTML (escaped) or "" */
JtZbrDoc.attHandler = function(att) {
	var z = JtZbrDoc._live;
	if (!z) {
		return "";
	}
	try {
		return z._attLinksHtml(this, att);
	} catch (e) {
		return "";
	}
};

JtZbrDoc.prototype._attLinksHtml = function(view, att) {
	if (!att || !att.part || att.generated || !att.links || !att.links.download) {
		return "";
	}
	if (!this._info) {
		this._rememberView(view);
		return "";
	}
	if (appCtxt.get(ZmSetting.ATTACHMENTS_BLOCKED) || !this.canView(att.label)) {
		return "";
	}
	var msgId = String(att.mid || (view && view._msg && view._msg.id) || "");
	var part = String(att.part);
	if (!JtZbrDoc.ID_RE.test(msgId) || !JtZbrDoc.PART_RE.test(part)) {
		return "";
	}
	var size = typeof att.sizeInBytes === "number" ? att.sizeInBytes : 0;
	var html = [this._attLink("view", msgId, part, att.label, size, this._t("attView"), this._t("attViewTip"))];
	if (this.canEdit(att.label) && att.links.briefcase && appCtxt.get(ZmSetting.BRIEFCASE_ENABLED) && !appCtxt.isExternalAccount()) {
		html.push(this._attLink("edit", msgId, part, att.label, size, this._t("attEdit"), this._t("attEditTip")));
	}
	return html.join(" | ");
};

JtZbrDoc.prototype._attLink = function(kind, msgId, part, name, size, text, tip) {
	return "<a class='AttLink JtZbrDoc-att' style='text-decoration:underline' href='javascript:;' role='button'" +
		" data-jtzbrdoc='" + JtZbrDoc.esc(kind) + "' data-jtzbrdoc-msg='" + JtZbrDoc.esc(msgId) +
		"' data-jtzbrdoc-part='" + JtZbrDoc.esc(part) + "' data-jtzbrdoc-name='" + JtZbrDoc.esc(name) +
		"' data-jtzbrdoc-size='" + JtZbrDoc.esc(String(size)) + "' title='" + JtZbrDoc.esc(tip) + "'>" + JtZbrDoc.esc(text) + "</a>";
};

JtZbrDoc.prototype._rememberView = function(view) {
	for (var i = 0; i < this._pendingViews.length; i++) {
		if (this._pendingViews[i] === view) {
			return;
		}
	}
	this._pendingViews.push(view);
};

/* a message drawn before "info" came back: draw its attachment list again, now with our links */
JtZbrDoc.prototype._redrawAttLinks = function(view) {
	if (!this._on() || !view || !view._msg || !view._attLinksId || !view._setAttachmentLinks || (view.isDisposed && view.isDisposed())) {
		return;
	}
	try {
		var table = document.getElementById(view._attLinksId + "_table");
		if (!table || (table.querySelector && table.querySelector(".JtZbrDoc-att"))) {
			return;
		}
		table.parentNode.removeChild(table);
		view._setAttachmentLinks(appCtxt.get(ZmSetting.VIEW_AS_HTML));
	} catch (e) {
		// the list stays without our links until the message is opened again
	}
};

/* clicks on our attachment links (one listener for all messages, capture phase) */
JtZbrDoc.prototype._docClick = function(ev) {
	var t = ev && ev.target;
	if (t && t.nodeType === 3) {
		t = t.parentNode;
	}
	if (!t || !t.getAttribute || !/\bJtZbrDoc-att\b/.test(t.className || "")) {
		return;
	}
	if (ev.preventDefault) {
		ev.preventDefault();
	}
	if (ev.stopPropagation) {
		ev.stopPropagation();
	}
	var kind = t.getAttribute("data-jtzbrdoc"), msgId = t.getAttribute("data-jtzbrdoc-msg") || "", part = t.getAttribute("data-jtzbrdoc-part") || "";
	var name = t.getAttribute("data-jtzbrdoc-name") || "", size = parseInt(t.getAttribute("data-jtzbrdoc-size"), 10) || 0;
	if (!JtZbrDoc.ID_RE.test(msgId) || !JtZbrDoc.PART_RE.test(part)) {
		return;
	}
	if (this._tooBig(size)) {
		this._showError(this._errorText(413, { error: "size" }));
		return;
	}
	if (kind === "view") {
		this._open({ src: "att", msgId: msgId, part: part, mode: "view" }, name, {});
	} else if (kind === "edit") {
		this._chooseFolder(msgId, part, name);
	}
};

/* "Save to Briefcase and edit": Zimbra's folder chooser, Briefcase folders only */
JtZbrDoc.prototype._chooseFolder = function(msgId, part, name) {
	var dlg = null;
	try {
		AjxDispatcher.require(["BriefcaseCore", "Briefcase"]);
		var ctx = appCtxt.isChildWindow && window.parentAppCtxt ? window.parentAppCtxt : appCtxt;
		var bApp = ctx.getApp(ZmApp.BRIEFCASE);
		if (bApp && bApp._createDeferredFolders) {
			bApp._createDeferredFolders();
		}
		dlg = appCtxt.getChooseFolderDialog(ZmApp.BRIEFCASE);
	} catch (e) {
		dlg = null;
	}
	if (!dlg) {
		this._showError(this._t("e_internal"));
		return;
	}
	var params = {
		treeIds: [ZmOrganizer.BRIEFCASE],
		overviewId: dlg.getOverviewId(ZmApp.BRIEFCASE),
		title: this._t("chooseTitle"),
		description: this._t("chooseDesc"),
		appName: ZmApp.BRIEFCASE,
		noRootSelect: true,
		omit: {}
	};
	params.omit[ZmFolder.ID_TRASH] = true;
	ZmController.showDialog(dlg, new AjxCallback(this, this._folderChosen, [dlg, msgId, part, name]), params);
};

JtZbrDoc.prototype._folderChosen = function(dlg, msgId, part, name, folder) {
	if (folder && folder.isReadOnly && folder.isReadOnly()) {
		this._showError(this._t("e_folder_ro"));
		return;
	}
	var fid = JtZbrDoc.folderRef(folder);
	if (dlg && dlg.popdown) {
		dlg.popdown();
	}
	if (!fid) {
		this._showError(this._t("e_not_found"));
		return;
	}
	var where = this._where();
	var opts = { where: where, win: where === "window" ? JtZbrDoc.preopen(this._t("saving")) : null };
	this._status(this._t("saving"));
	this._api({ action: "saveAttachment", msgId: msgId, part: part, folderId: fid, name: name },
		AjxCallback.simpleClosure(this._attSaved, this, name, opts));
};

JtZbrDoc.prototype._attSaved = function(name, opts, status, data) {
	if (status !== 200 || !data || !JtZbrDoc.ID_RE.test(String(data.id || ""))) {
		this._closeWin(opts.win);
		this._showError(this._errorText(status, data));
		return;
	}
	var saved = typeof data.name === "string" && data.name ? data.name : name;
	this._status(this._t("saved", { name: saved }));
	this._open({ src: "doc", id: String(data.id), mode: "edit" }, saved, opts);
};

/* ---- Briefcase reading pane ------------------------------------------------------------------------------------- */

/*
 * The reading pane (ZmPreviewView) shows files the document server can show in our viewer (read only) instead of
 * Zimbra's own preview. PDF (Zimbra's PDF viewer), images, folders, old versions, Zimbra web documents, files over
 * the size limit and anything that fails to open keep Zimbra's preview. Selecting files quickly opens only the last
 * one (short delay); the previous document is unloaded first, so the document server keeps one view per pane.
 */
JtZbrDoc.PREVIEW_DELAY_MS = 350;
JtZbrDoc._previewViews = [];   // reading panes that have our viewer frame

/*
 * Before a document opens for editing, a reading pane that shows the same file read only lets it go (the document
 * server keeps one document per file; a read-only view that is already open there could make the new edit session
 * read only). Selecting the file again shows it in the pane again.
 */
JtZbrDoc.prototype._releasePreviews = function(id) {
	var prefix = String(id) + "@";
	for (var i = 0; i < JtZbrDoc._previewViews.length; i++) {
		var v = JtZbrDoc._previewViews[i], p = v && v._jtzd;
		if (p && p.key && p.key.indexOf(prefix) === 0) {
			if (p.timer) {
				clearTimeout(p.timer);
				p.timer = null;
			}
			p.seq++;
			p.key = null;
			p.released = v._previewItem;   // shown again when the edit tab closes (_reshowReleased)
			v._previewItem = null;   // so that selecting the file again loads it again
			this._freshPreviewFrame(v);
		}
	}
};

/* an edit tab of document id closed: reading panes that let that document go show it again (new ticket) */
JtZbrDoc.prototype._reshowReleased = function(id) {
	var prefix = String(id) + "@";
	for (var i = 0; i < JtZbrDoc._previewViews.length; i++) {
		var v = JtZbrDoc._previewViews[i], p = v && v._jtzd, item = p && p.released;
		p = p || {};
		p.released = null;
		if (item && p.key === null && !v._previewItem && JtZbrDoc.previewKey(item).indexOf(prefix) === 0 && p.frame &&
			p.frame.style.display !== "none") {
			v._previewItem = item;
			this._previewOn(v, item);
		}
	}
};

JtZbrDoc.prototype._hookPreview = function() {
	if (!window.ZmPreviewView || !ZmPreviewView.prototype.set || ZmPreviewView.prototype._jtZbrDocHooked) {
		return;
	}
	var orig = ZmPreviewView.prototype.set, me = this;
	JtZbrDoc._origPreviewSet = orig;
	ZmPreviewView.prototype.set = function(item) {
		var mine = false;
		try {
			mine = me._previewable(this, item);
		} catch (e) {
			mine = false;
		}
		if (!mine) {
			me._previewOff(this);
			if (JtZbrDoc.pdfInPane(this, item)) {
				return undefined;
			}
			JtZbrDoc.restorePreviewOnload(this);
			return orig.apply(this, arguments);
		}
		try {
			this._oldItem = this._previewItem;
			this._previewItem = item;
			this.enablePreview(true);
			this._previewContent = false;
			this._setHeader(item);
			me._previewOn(this, item);
		} catch (e2) {
			me._previewOff(this);
			this._previewItem = null;
			return orig.apply(this, arguments);
		}
		return undefined;
	};
	ZmPreviewView.prototype._jtZbrDocHooked = true;
};

/*
 * PDF files (also older versions): Zimbra's own preview shows only "open it in a new window"; show the file in
 * Zimbra's built-in PDF viewer (pdf.js, same origin, the one that link opens) right in the pane instead. Only where
 * Zimbra has that viewer (appCtxt.createPdfViewerLink, ES6 browsers) and not for "Shared with me", where Zimbra first
 * looks up the owner's URL; everything else keeps Zimbra's own handling.
 */
JtZbrDoc.pdfInPane = function(view, item) {
	try {
		if (!item || item.isFolder || (item.isWebDoc && item.isWebDoc()) || JtZbrDoc.extOf(item.name) !== "pdf" ||
			!appCtxt.createPdfViewerLink || !AjxEnv.isES6supported || !view._iframePreview || !view._setHeader ||
			(window.ZmFolder && item.folderId == ZmFolder.ID_FILE_SHARED_WITH_ME)) {
			return false;
		}
		var url = appCtxt.createPdfViewerLink(AjxStringUtil.fixCrossDomainReference(item.getRestUrl()));
		if (!url) {
			return false;
		}
		if (item === view._previewItem) {
			return true;
		}
		view._oldItem = view._previewItem;
		view._previewItem = item;
		view.enablePreview(true);
		view._previewContent = false;
		view._setHeader(item);
		JtZbrDoc.restorePreviewOnload(view);
		view._iframePreview.setSrc(url);
		return true;
	} catch (e) {
		return false;
	}
};

/*
 * The preview frame's onload belongs to Zimbra: ZmPreviewView._initialize sets it to _updatePreview (writes folder
 * previews, fixes image sources). Zimbra's own PDF preview (_handleIframeContent) replaces it with a handler that
 * writes its "open it in a new window" text and never puts it back, so every file previewed after a PDF that Zimbra
 * handled itself (e.g. one in "Shared with me") shows that PDF text. Put Zimbra's handler back before anything else
 * is previewed; for a PDF Zimbra replaces it again itself.
 */
JtZbrDoc.restorePreviewOnload = function(view) {
	try {
		if (view && view._iframePreview && view._iframePreview.getIframe && view._updatePreview) {
			var f = view._iframePreview.getIframe();
			if (f) {
				f.onload = AjxCallback.simpleClosure(view._updatePreview, view);
			}
		}
	} catch (e) {
		// nothing to restore
	}
};

JtZbrDoc.previewKey = function(item) {
	return String(item.id) + "@" + String(item.version || "");
};

JtZbrDoc.prototype._previewable = function(view, item) {
	if (!item || item.isFolder || (item.isWebDoc && item.isWebDoc()) || appCtxt.isChildWindow) {
		return false;
	}
	if (!JtZbrDoc.docOf(item) || JtZbrDoc.extOf(item.name) === "pdf" || !this.canView(item.name) ||
		this._tooBig(item.size) || !view._bodyEl || !view._iframePreview) {
		return false;
	}
	return !(view._jtzd && view._jtzd.failKey === JtZbrDoc.previewKey(item));
};

JtZbrDoc.prototype._previewFrame = function(view) {
	if (view._jtzd) {
		return view._jtzd;
	}
	view._jtzd = { frame: null, key: null, failKey: null, seq: 0, timer: null, released: null, reopenKey: null, reopens: 0 };
	JtZbrDoc._previewViews.push(view);
	this._freshPreviewFrame(view);
	return view._jtzd;
};

/*
 * Every document gets a new, never navigated frame (it replaces the previous one, which unloads that document).
 * Posting into a frame that still shows its initial blank page adds no browser history entry; re-using a frame did,
 * and going back in the history (Zimbra does when a tab closes) then landed on the old form post: Firefox showed
 * "Document Expired" in the pane.
 */
JtZbrDoc.prototype._freshPreviewFrame = function(view) {
	var p = view._jtzd;
	var frame = document.createElement("iframe");
	frame.name = "jtZbrDocPrev" + (++JtZbrDoc._seq);
	frame.className = "JtZbrDoc-prevFrame";
	frame.title = this._t("opView");
	frame.setAttribute("sandbox", JtZbrDoc.FRAME_SANDBOX);
	frame.setAttribute("allow", JtZbrDoc.FRAME_ALLOW);
	frame.setAttribute("referrerpolicy", "no-referrer");
	frame.onload = AjxCallback.simpleClosure(this._previewLoaded, this, view, frame);
	var old = p.frame;
	if (old) {
		frame.style.display = old.style.display;
		old.onload = null;
		if (old.parentNode) {
			old.parentNode.removeChild(old);
		}
	}
	view._bodyEl.appendChild(frame);
	p.frame = frame;
	return frame;
};

/*
 * A reading-pane frame finished loading. When it shows the host page's reload note (the browser reloaded it, or went
 * back to it in its history), open the document again with a new ticket, at most 3 times per document.
 */
JtZbrDoc.prototype._previewLoaded = function(view, frame) {
	var p = view._jtzd;
	if (!p || p.frame !== frame || JtZbrDoc.marker(frame) !== "reload") {
		return;
	}
	this._previewReopen(view);
};

JtZbrDoc.prototype._previewReopen = function(view) {
	var p = view._jtzd, item = view._previewItem || p.released;
	if (!p || !item || p.timer) {
		return;
	}
	var key = JtZbrDoc.previewKey(item);
	p.reopens = p.reopenKey === key ? p.reopens + 1 : 1;
	p.reopenKey = key;
	if (p.reopens > 3) {
		return;
	}
	p.released = null;
	p.key = null;
	view._previewItem = item;
	this._previewOn(view, item);
};

/* the host page's data-jtzbrdoc marker in a frame (same origin), or null */
JtZbrDoc.marker = function(frame) {
	try {
		var d = frame.contentDocument;
		return d && d.documentElement ? d.documentElement.getAttribute("data-jtzbrdoc") : null;
	} catch (e) {
		return null;
	}
};

/*
 * "jtzbrdoc-reopen" from a host page of ours (same origin): its editor frame was reloaded by the document server and
 * did not come back (Firefox does not post the form again: "Document Expired"). Open it again with a new ticket.
 */
JtZbrDoc.prototype._frameMessage = function(e) {
	var own = location.protocol + "//" + location.host;
	if (!e || e.origin !== own || e.data !== "jtzbrdoc-reopen" || !e.source) {
		return;
	}
	var i, k;
	for (i = 0; i < JtZbrDoc._previewViews.length; i++) {
		var v = JtZbrDoc._previewViews[i], p = v && v._jtzd;
		if (p && p.frame && p.frame.contentWindow === e.source) {
			this._previewReopen(v);
			return;
		}
	}
	for (k in this._tabs) {
		var tab = this._tabs[k];
		if (tab && tab.frame && tab.frame.contentWindow === e.source) {
			this._tabReopen(tab);
			return;
		}
	}
};

JtZbrDoc.prototype._previewOn = function(view, item) {
	var p = this._previewFrame(view);
	var zf = view._iframePreview.getHtmlElement();
	if (zf) {
		zf.style.display = "none";
	}
	p.frame.style.display = "block";
	var key = JtZbrDoc.previewKey(item);
	if (p.key === key) {
		return;
	}
	p.key = key;
	p.seq++;
	this._freshPreviewFrame(view);   // unloads the previous document now
	p.frame.title = item.name;
	if (p.timer) {
		clearTimeout(p.timer);
	}
	p.timer = setTimeout(AjxCallback.simpleClosure(this._previewOpen, this, view, item, p.seq), JtZbrDoc.PREVIEW_DELAY_MS);
};

JtZbrDoc.prototype._previewOpen = function(view, item, seq) {
	var p = view._jtzd;
	if (!p || p.seq !== seq) {
		return;   // a newer open replaced this one (and its timer)
	}
	p.timer = null;   // this timer has run: never leave a stale id behind (it would block _previewReopen)
	if (view._previewItem !== item) {
		return;
	}
	var d = JtZbrDoc.docOf(item);
	var body = { action: "open", src: "doc", id: d.id, mode: "view" };
	if (d.ver) {
		body.ver = d.ver;
	}
	this._api(body, AjxCallback.simpleClosure(this._previewOpened, this, view, item, seq));
};

JtZbrDoc.prototype._previewOpened = function(view, item, seq, status, data) {
	var p = view._jtzd;
	if (!p || p.seq !== seq || view._previewItem !== item) {
		return;   // another file was selected meanwhile: this ticket expires unused
	}
	if (status !== 200 || !data || !JtZbrDoc.TICKET_RE.test(String(data.ticket || ""))) {
		p.failKey = p.key;   // show Zimbra's preview of this file instead
		this._previewOff(view);
		view._previewItem = null;
		try {
			JtZbrDoc._origPreviewSet.call(view, item);
		} catch (e) {
			// nothing more to try
		}
		return;
	}
	JtZbrDoc.removeLater(JtZbrDoc.submitForm(document, p.frame.name, data.ticket, true));
};

JtZbrDoc.prototype._previewOff = function(view) {
	var p = view && view._jtzd;
	if (!p) {
		return;
	}
	if (p.timer) {
		clearTimeout(p.timer);
		p.timer = null;
	}
	p.seq++;
	p.released = null;
	if (p.key !== null) {
		p.key = null;
		this._freshPreviewFrame(view);
	}
	p.frame.style.display = "none";
	var zf = view._iframePreview && view._iframePreview.getHtmlElement();
	if (zf) {
		zf.style.display = "";
	}
};

/* ---- Briefcase toolbar and context menu ------------------------------------------------------------------------- */

JtZbrDoc.prototype.initializeToolbar = function(app, toolbar, controller, viewId) {
	if (!toolbar || !toolbar.createOp || !window.ZmBriefcaseController || !(controller instanceof ZmBriefcaseController)) {
		return;
	}
	this._hookPreview();   // the Briefcase package is loaded now
	if (toolbar.getOp(JtZbrDoc.OP_VIEW)) {
		return;
	}
	var index = toolbar.opList ? toolbar.opList.length : 0;
	for (var i = 0; toolbar.opList && i < toolbar.opList.length; i++) {
		if (toolbar.opList[i] === ZmOperation.EDIT_FILE) {
			index = i + 1;
			break;
		}
	}
	var v = toolbar.createOp(JtZbrDoc.OP_VIEW, { text: this._t("opView"), tooltip: this._t("opViewTip"), image: "JtZbrDoc-view", index: index });
	v.addSelectionListener(new AjxListener(this, this._briefcaseAction, [controller, "view", null]));
	var e = toolbar.createOp(JtZbrDoc.OP_EDIT, { text: this._t("opEdit"), tooltip: this._t("opEditTip"), image: "JtZbrDoc-edit", index: index + 1 });
	e.addSelectionListener(new AjxListener(this, this._briefcaseAction, [controller, "edit", null]));
	this._ops.push([v, "view"], [e, "edit"]);
	this._hookController(controller);
	this._applyAvailability();
};

JtZbrDoc.prototype.onBriefcaseActionMenuInitialized = function(controller, menu) {
	if (!menu || !menu.createMenuItem || (menu.getMenuItem && menu.getMenuItem(JtZbrDoc.OP_VIEW))) {
		return;
	}
	if (menu.createSeparator) {
		menu.createSeparator();
	}
	// the 3rd argument is the DOM id: unique per menu, or Dwt re-uses another menu's element
	var v = menu.createMenuItem(JtZbrDoc.OP_VIEW, { text: this._t("opView"), image: "JtZbrDoc-view" }, Dwt.getNextId("JtZbrDocMenu_"));
	v.addSelectionListener(new AjxListener(this, this._briefcaseAction, [controller, "view", null]));
	var e = menu.createMenuItem(JtZbrDoc.OP_EDIT, { text: this._t("opEdit"), image: "JtZbrDoc-edit" }, Dwt.getNextId("JtZbrDocMenu_"));
	e.addSelectionListener(new AjxListener(this, this._briefcaseAction, [controller, "edit", null]));
	this._ops.push([v, "view"], [e, "edit"]);
	if (!appCtxt.isChildWindow) {
		var alt = menu.createMenuItem(JtZbrDoc.OP_ALT, { text: this._t(this._altWhere() === "window" ? "opAltWindow" : "opAltTab"), image: "JtZbrDoc-newtab" }, Dwt.getNextId("JtZbrDocMenu_"));
		var sub = new ZmPopupMenu(alt);
		alt.setMenu(sub);
		var av = sub.createMenuItem(JtZbrDoc.OP_ALT_VIEW, { text: this._t("opView"), image: "JtZbrDoc-view" }, Dwt.getNextId("JtZbrDocMenu_"));
		av.addSelectionListener(new AjxListener(this, this._briefcaseActionAlt, [controller, "view"]));
		var ae = sub.createMenuItem(JtZbrDoc.OP_ALT_EDIT, { text: this._t("opEdit"), image: "JtZbrDoc-edit" }, Dwt.getNextId("JtZbrDocMenu_"));
		ae.addSelectionListener(new AjxListener(this, this._briefcaseActionAlt, [controller, "edit"]));
		this._ops.push([alt, "alt"]);
		this._menus = (this._menus || []).concat([{ menu: menu, alt: alt, view: av, edit: ae }]);
	}
	this._hookController(controller);
	this._applyAvailability();
};

/* our buttons follow the selection: Zimbra calls _resetOperations for the toolbar and before the menu pops up */
JtZbrDoc.prototype._hookController = function(controller) {
	if (!controller || controller._jtZbrDocHooked || typeof controller._resetOperations !== "function") {
		return;
	}
	controller._jtZbrDocHooked = true;
	var orig = controller._resetOperations, me = this;
	controller._resetOperations = function(parent, num) {
		var r = orig.apply(this, arguments);
		me._resetOps(this, parent);
		return r;
	};
};

JtZbrDoc.prototype._resetOps = function(controller, parent) {
	if (!parent || !parent.getOp) {
		return;
	}
	try {
		var item = this._briefcaseItem(controller);
		var canV = !!(item && this.canView(item.name));
		var editable = !!(item && (this.canEdit(item.name) || this.canConvert(item.name)));
		var dv = item && JtZbrDoc.docOf(item);
		var canE = editable && !this._readOnly(item) && !(dv && dv.ver);   // older versions: view only
		var showEdit = this._on() && !this._info.viewOnly && (!item || editable || !canV);
		var v = parent.getOp(JtZbrDoc.OP_VIEW), e = parent.getOp(JtZbrDoc.OP_EDIT), alt = parent.getOp(JtZbrDoc.OP_ALT);
		// 0.9.3 "Hide Zimbra Docs": Zimbra's own "Edit" (web documents only, greyed for Office files) is hidden while a
		// file we open is selected. Zimbra's _resetOperations shows it again on every selection (setFileOperations), so
		// web documents, other files and the setting turned off all get Zimbra's own behaviour back.
		var zEdit = window.ZmOperation && ZmOperation.EDIT_FILE ? parent.getOp(ZmOperation.EDIT_FILE) : null;
		if (zEdit && canV && this._info.hideZimbraDocs) {
			zEdit.setVisible(false);
		}
		if (v) {
			v.setVisible(this._on());
			v.setEnabled(canV);
		}
		if (e) {
			e.setVisible(showEdit);
			e.setEnabled(canE);
		}
		if (alt) {
			alt.setVisible(this._on());
			alt.setEnabled(canV);
			alt.setText(JtZbrDoc.esc(this._t(this._altWhere() === "window" ? "opAltWindow" : "opAltTab")));
			var m = this._menuOf(alt);
			if (m) {
				m.view.setEnabled(canV);
				m.edit.setVisible(showEdit);
				m.edit.setEnabled(canE);
			}
		}
	} catch (ex) {
		// never break Zimbra's own menu
	}
};

JtZbrDoc.prototype._menuOf = function(alt) {
	var list = this._menus || [];
	for (var i = 0; i < list.length; i++) {
		if (list[i].alt === alt) {
			return list[i];
		}
	}
	return null;
};

/* the one selected Briefcase file, or null (folders, old versions, Zimbra web documents and multiple selection) */
JtZbrDoc.prototype._briefcaseItem = function(controller) {
	var sel = null;
	if (controller && controller._getSelectedItems) {
		sel = controller._getSelectedItems();
	} else if (controller && controller.getListView && controller.getListView()) {
		sel = controller.getListView().getSelection();
	}
	if (!sel || sel.length !== 1) {
		return null;
	}
	var it = sel[0];
	if (!it || it.isFolder || (it.isWebDoc && it.isWebDoc()) || !JtZbrDoc.docOf(it)) {
		return null;
	}
	return it;
};

JtZbrDoc.prototype._readOnly = function(item) {
	try {
		return !!(item.isReadOnly && item.isReadOnly());
	} catch (e) {
		return false;
	}
};

JtZbrDoc.prototype._briefcaseActionAlt = function(controller, mode, ev) {
	this._briefcaseAction(controller, mode, this._altWhere(), ev);
};

JtZbrDoc.prototype._briefcaseAction = function(controller, mode, where, ev) {
	var item = this._briefcaseItem(controller);
	if (!item) {
		this._showError(this._t("e_select"));
		return;
	}
	if (!this.canView(item.name)) {
		this._showError(this._t("e_format"));
		return;
	}
	if (mode === "edit" && !this.canEdit(item.name) && this.canConvert(item.name) && !JtZbrDoc.docOf(item).ver
		&& !this._tooBig(item.size)) {
		this._convertAsk(item, JtZbrDoc.docOf(item), this.canConvert(item.name), where);
		return;
	}
	if (mode === "edit" && !this.canEdit(item.name)) {
		this._showError(this._t(this._info && this._info.viewOnly ? "e_view_only" : "e_format"));
		return;
	}
	if (this._tooBig(item.size)) {
		this._showError(this._errorText(413, { error: "size" }));
		return;
	}
	var d = JtZbrDoc.docOf(item);
	if (mode === "edit" && d.ver) {
		this._showError(this._t("e_revision"));
		return;
	}
	var req = { src: "doc", id: d.id, mode: mode === "edit" ? "edit" : "view" };
	var name = item.name;
	if (d.ver) {
		req.ver = d.ver;
		name = JtZbrDoc.withVersion(item.name, d.ver);
	}
	this._open(req, name, { where: where });
};

/* ---- 0.9.1: convert, then edit ---------------------------------------------------------------------------------- */

/* "Create an editable copy?" (OK / Cancel); OK starts the conversion */
JtZbrDoc.prototype._convertAsk = function(item, d, target, where) {
	var dlg = appCtxt.getOkCancelMsgDialog();
	dlg.reset();
	var args = { name: item.name, target: "." + target };
	dlg.setMessage(JtZbrDoc.esc(this._t("cvAsk", args)), DwtMessageDialog.INFO_STYLE, this._t("cvTitle"));
	dlg.registerCallback(DwtDialog.OK_BUTTON, AjxCallback.simpleClosure(this._convertOk, this, dlg, item.name, d.id, target, where));
	dlg.popup();
};

JtZbrDoc.prototype._convertOk = function(dlg, name, id, target, where) {
	dlg.popdown();
	where = this._where(where);
	var busy = this._t("cvBusy", { name: name, target: "." + target });
	// a browser tab must be opened now, while the click still counts as a user action (pop-up blockers)
	var win = where === "window" ? JtZbrDoc.preopen(busy) : null;
	this._status(busy);
	this._api({ action: "convert", id: id }, AjxCallback.simpleClosure(this._convertStarted, this, name, target, where, win, busy));
};

JtZbrDoc.prototype._convertStarted = function(name, target, where, win, busy, status, data) {
	if (status !== 200 || !data || !JtZbrDoc.JOB_RE.test(String(data.job || ""))) {
		this._closeWin(win);
		this._showError(this._errorText(status, data));
		return;
	}
	var st = { job: data.job, name: name, target: target, where: where, win: win, busy: busy, t0: new Date().getTime(), shown: 0 };
	this._convertPoll(st);
};

JtZbrDoc.prototype._convertPoll = function(st) {
	setTimeout(AjxCallback.simpleClosure(this._convertAskStatus, this, st), JtZbrDoc.CONVERT_POLL_MS);
};

JtZbrDoc.prototype._convertAskStatus = function(st) {
	this._api({ action: "convertStatus", job: st.job }, AjxCallback.simpleClosure(this._convertPolled, this, st));
};

JtZbrDoc.prototype._convertPolled = function(st, status, data) {
	var now = new Date().getTime();
	if (status === 200 && data && data.state === "running" && now - st.t0 < JtZbrDoc.CONVERT_MAX_MS) {
		if (now - st.shown > 6000) {
			st.shown = now;
			this._status(st.busy);
		}
		this._convertPoll(st);
		return;
	}
	if (status === 200 && data && data.state === "done" && typeof data.id === "string" && JtZbrDoc.ID_RE.test(data.id)
		&& typeof data.name === "string" && data.name) {
		this._status(this._t("cvDone", { name: data.name }));
		this._open({ src: "doc", id: String(data.id), mode: "edit" }, data.name, { where: st.where, win: st.win });
		return;
	}
	this._closeWin(st.win);
	if (status === 200 && data && data.state === "failed") {
		this._showError(this._errorText(400, { error: String(data.error || "convert_failed") }));
	} else if (status === 200 && data && data.state === "running") {
		this._showError(this._t("e_convert_timeout"));
	} else {
		this._showError(this._errorText(status, data));
	}
};

JtZbrDoc.prototype._applyAvailability = function() {
	var on = this._on(), edit = on && !this._info.viewOnly, keep = [];
	for (var i = 0; i < this._ops.length; i++) {
		var w = this._ops[i][0];
		if (!w || (w.isDisposed && w.isDisposed())) {
			continue;
		}
		keep.push(this._ops[i]);
		w.setVisible(this._ops[i][1] === "edit" ? edit : on);
	}
	this._ops = keep;
};

/* ---- opening ---------------------------------------------------------------------------------------------------- */

/*
 * req: {src: "doc", id, mode} or {src: "att", msgId, part, mode: "view"}; name: file name for the tab;
 * opts: {where: "tab" | "window" | null (administrator's default), win: a browser tab opened already, done: fn}
 */
JtZbrDoc.prototype._open = function(req, name, opts) {
	opts = opts || {};
	if (req.src === "doc" && req.mode === "edit") {
		this._releasePreviews(req.id);
	}
	var where = this._where(opts.where);
	var tab = null;
	if (where === "window") {
		if (!opts.win) {
			opts.win = JtZbrDoc.preopen(this._t("opening", { name: name }));
		}
	} else {
		var key = JtZbrDoc.tabKey(req);
		var open = this._tabs[key];
		if (open && !open.closed && !open.failed) {   // the same document in the same mode: show its tab again
			appCtxt.getAppViewMgr().pushView(open.viewId);
			return;
		}
		if (open && open.failed) {   // opening failed earlier: replace that tab
			this._closeTab(open.key, open.n);
		}
		tab = this._newTab(req, name);
		if (!tab) {
			where = "window";
			opts.win = opts.win || JtZbrDoc.preopen(this._t("opening", { name: name }));
		}
	}
	var body = req.src === "doc" ? { action: "open", src: "doc", id: req.id, mode: req.mode }
		: { action: "open", src: "att", msgId: req.msgId, part: req.part, mode: "view" };
	if (req.src === "doc" && req.ver) {
		body.ver = req.ver;   // an older version: always view
	}
	this._api(body, AjxCallback.simpleClosure(this._opened, this, req, name, where, opts, tab));
};

JtZbrDoc.prototype._opened = function(req, name, where, opts, tab, status, data) {
	if (status !== 200 || !data || !JtZbrDoc.TICKET_RE.test(String(data.ticket || ""))) {
		var msg = this._errorText(status, data);
		this._closeWin(opts.win);
		if (tab) {
			this._tabError(tab, msg);
		} else {
			this._showError(msg);
		}
		return;
	}
	var title = typeof data.name === "string" && data.name ? data.name : name;
	if (where === "window") {
		if (this._postToWindow(opts.win, data.ticket, title)) {
			if (opts.done) {
				opts.done();
			}
		} else {
			this._popupBlocked(data.ticket, opts.done);
		}
		return;
	}
	if (tab.closed) {
		return;   // the tab was closed while waiting: the ticket expires unused
	}
	tab.name = title;
	tab.mode = data.mode === "edit" ? "edit" : "view";
	this._setTabTitle(tab);
	this._postToFrame(tab, data.ticket);
};

JtZbrDoc.prototype._closeWin = function(win) {
	if (win) {
		try {
			win.close();
		} catch (e) {
			// already gone
		}
	}
};

JtZbrDoc.prototype._postToWindow = function(win, ticket, title) {
	if (!win || win.closed) {
		return false;
	}
	try {
		var d = win.document;
		d.title = title;
		JtZbrDoc.submitForm(d, "_self", ticket);
		return true;
	} catch (e) {
		// the browser does not let us reach into the new tab: fall back to posting from this page
		try {
			win.name = "jtZbrDocWin" + (++JtZbrDoc._seq);
			JtZbrDoc.removeLater(JtZbrDoc.submitForm(document, win.name, ticket));
			return true;
		} catch (e2) {
			return false;
		}
	}
};

/* the browser blocked the new tab: one more click (a real user action) opens it */
JtZbrDoc.prototype._popupBlocked = function(ticket, done) {
	var dlg = appCtxt.getOkCancelMsgDialog();
	dlg.reset();
	dlg.setMessage(JtZbrDoc.esc(this._t("e_popup")), DwtMessageDialog.INFO_STYLE, this._t("label"));
	dlg.registerCallback(DwtDialog.OK_BUTTON, AjxCallback.simpleClosure(this._popupOk, this, dlg, ticket, done));
	dlg.popup();
};

JtZbrDoc.prototype._popupOk = function(dlg, ticket, done) {
	dlg.popdown();
	JtZbrDoc.removeLater(JtZbrDoc.submitForm(document, "_blank", ticket));
	if (done) {
		done();
	}
};

/* ---- document tabs inside Zimbra -------------------------------------------------------------------------------- */

JtZbrDoc.prototype._newTab = function(req, name) {
	var avm = appCtxt.getAppViewMgr();
	if (!avm || !window.ZmController || !window.DwtComposite) {
		return null;
	}
	var n = ++JtZbrDoc._seq;
	var tab = { key: JtZbrDoc.tabKey(req), req: req, name: name, mode: req.mode, n: n, viewId: "JTZBRDOC" + n,
		tabId: "JtZbrDocTab" + n, frameName: "jtZbrDocFrame" + n, posted: false, closed: false };
	var appName = appCtxt.getCurrentAppName ? appCtxt.getCurrentAppName() : null;
	if (!appName || (ZmApp.SEARCH && appName === ZmApp.SEARCH)) {
		appName = ZmApp.MAIL;
	}
	try {
		var Ctl = JtZbrDoc.controllerClass();
		tab.ctl = new Ctl(null, appCtxt.getApp(appName));
		tab.comp = new DwtComposite({ parent: appCtxt.getShell(), className: "JtZbrDoc-view", posStyle: Dwt.ABSOLUTE_STYLE });
		this._buildStage(tab);
		tab.toolbar = this._tabToolbar(tab);
		var elements = {};
		elements[ZmAppViewMgr.C_APP_CONTENT] = tab.comp;
		if (tab.toolbar) {
			elements[ZmAppViewMgr.C_TOOLBAR_TOP] = tab.toolbar;
		}
		var callbacks = {};
		callbacks[ZmAppViewMgr.CB_POST_REMOVE] = new AjxCallback(this, this._tabRemoved, [tab.key, n]);
		callbacks[ZmAppViewMgr.CB_POST_SHOW] = new AjxCallback(this, this._tabShown, [tab.key, n]);
		avm.createView({ viewId: tab.viewId, viewType: tab.viewId, appName: appName, controller: tab.ctl, elements: elements,
			callbacks: callbacks, hide: ZmAppViewMgr.LEFT_NAV, tabParams: {
				id: tab.tabId, image: "CloseGray", hoverImage: "Close", style: DwtLabel.IMAGE_RIGHT, textPrecedence: 85,
				tooltip: JtZbrDoc.esc(name)
			} });
		this._tabs[tab.key] = tab;
		avm.pushView(tab.viewId);
		this._setTabTitle(tab);
	} catch (e) {
		delete this._tabs[tab.key];
		return null;
	}
	return tab;
};

/* stage: the iframe and an overlay (spinner, then an error if opening fails); DOM only, never HTML strings */
JtZbrDoc.prototype._buildStage = function(tab) {
	var root = tab.comp.getHtmlElement();
	var stage = JtZbrDoc.el(document, "div", "JtZbrDoc-stage");
	var frame = document.createElement("iframe");
	frame.name = tab.frameName;
	frame.className = "JtZbrDoc-frame";
	frame.title = tab.name;
	frame.src = "about:blank";
	frame.setAttribute("sandbox", JtZbrDoc.FRAME_SANDBOX);
	frame.setAttribute("allow", JtZbrDoc.FRAME_ALLOW);
	frame.setAttribute("allowfullscreen", "true");
	frame.setAttribute("referrerpolicy", "no-referrer");
	frame.onload = AjxCallback.simpleClosure(this._frameLoaded, this, tab);
	var ov = JtZbrDoc.el(document, "div", "JtZbrDoc-overlay");
	ov.setAttribute("role", "status");
	ov.setAttribute("aria-live", "polite");
	ov.appendChild(JtZbrDoc.el(document, "div", "JtZbrDoc-spin"));
	var msg = JtZbrDoc.el(document, "div", "JtZbrDoc-msg", this._t("opening", { name: tab.name }));
	ov.appendChild(msg);
	stage.appendChild(frame);
	stage.appendChild(ov);
	root.appendChild(stage);
	tab.stage = stage;
	tab.frame = frame;
	tab.overlay = ov;
	tab.msgEl = msg;
};

JtZbrDoc.prototype._tabToolbar = function(tab) {
	if (!window.ZmButtonToolBar) {
		return null;
	}
	// "Open in new browser tab" on the left, "Close" at the far right; both with icon and text (Zimbra toolbars show
	// only the text unless showImageInToolbar is set)
	// (a filler in the buttons list is not drawn for an otherwise empty toolbar: add it between the two buttons, and
	// stretch the toolbar table to the full width with the JtZbrDoc-tb class, see jt_zbr_doc.css)
	var tb = new ZmButtonToolBar({ parent: appCtxt.getShell(), buttons: [], context: tab.viewId });
	Dwt.addClass(tb.getHtmlElement(), "JtZbrDoc-tb");
	var w = tb.createOp(JtZbrDoc.OP_NEWTAB, { text: this._t("tabToWindow"), tooltip: this._t("tabToWindowTip"), image: "JtZbrDoc-newtab",
		showImageInToolbar: true, showTextInToolbar: true });
	w.addSelectionListener(new AjxListener(this, this._tabToWindow, [tab.key, tab.n]));
	if (tb.addFiller) {
		tb.addFiller();
	}
	var c = tb.createOp(JtZbrDoc.OP_CLOSE, { text: this._t("tabClose"), tooltip: this._t("tabCloseTip"), image: "JtZbrDoc-close",
		showImageInToolbar: true, showTextInToolbar: true });
	c.addSelectionListener(new AjxListener(this, this._closeTab, [tab.key, tab.n]));
	return tb;
};

JtZbrDoc.prototype._tabByKey = function(key, n) {
	var tab = this._tabs[key];
	return tab && tab.n === n ? tab : null;
};

JtZbrDoc.prototype._setTabTitle = function(tab) {
	var text = JtZbrDoc.clip(tab.name, JtZbrDoc.TAB_TEXT_MAX);
	try {
		appCtxt.getAppViewMgr().setTabTitle(tab.viewId, text);   // Zimbra HTML-escapes the text
		var b = appCtxt.getAppChooser().getButton(tab.tabId);
		if (b) {
			b.setToolTipContent(JtZbrDoc.esc(tab.name + " - " + this._t(tab.mode === "edit" ? "modeEdit" : "modeView")), true);
		}
	} catch (e) {
		// cosmetic only
	}
	if (tab.frame) {
		tab.frame.title = tab.name;
	}
};

JtZbrDoc.prototype._postToFrame = function(tab, ticket) {
	tab.posted = true;
	JtZbrDoc.removeLater(JtZbrDoc.submitForm(document, tab.frameName, ticket));
};

JtZbrDoc.prototype._frameLoaded = function(tab) {
	if (tab.frame && JtZbrDoc.marker(tab.frame) === "reload") {
		this._tabReopen(tab);   // the browser reloaded the host page (see _previewLoaded)
		return;
	}
	if (tab.posted && !tab.failed && tab.overlay) {
		tab.overlay.style.display = "none";
	}
};

/* opens the tab's document again with a new ticket, in a new frame (at most 3 times per tab) */
JtZbrDoc.prototype._tabReopen = function(tab) {
	if (tab.closed || tab.failed || !tab.frame || (tab.reopens = (tab.reopens || 0) + 1) > 3) {
		return;
	}
	var old = tab.frame, frame = document.createElement("iframe");
	tab.frameName = "jtZbrDocFrame" + tab.n + "r" + tab.reopens;
	frame.name = tab.frameName;
	frame.className = old.className;
	frame.title = old.title;
	frame.setAttribute("sandbox", JtZbrDoc.FRAME_SANDBOX);
	frame.setAttribute("allow", JtZbrDoc.FRAME_ALLOW);
	frame.setAttribute("allowfullscreen", "true");
	frame.setAttribute("referrerpolicy", "no-referrer");
	frame.onload = AjxCallback.simpleClosure(this._frameLoaded, this, tab);
	old.onload = null;
	old.parentNode.replaceChild(frame, old);
	tab.frame = frame;
	tab.posted = false;
	var req = tab.req;
	var body = req.src === "doc" ? { action: "open", src: "doc", id: req.id, mode: tab.mode }
		: { action: "open", src: "att", msgId: req.msgId, part: req.part, mode: "view" };
	if (req.src === "doc" && req.ver) {
		body.ver = req.ver;
	}
	this._api(body, AjxCallback.simpleClosure(this._tabReopened, this, tab));
};

JtZbrDoc.prototype._tabReopened = function(tab, status, data) {
	if (tab.closed) {
		return;
	}
	if (status !== 200 || !data || !JtZbrDoc.TICKET_RE.test(String(data.ticket || ""))) {
		this._tabError(tab, this._errorText(status, data));
		return;
	}
	this._postToFrame(tab, data.ticket);
};

JtZbrDoc.prototype._tabError = function(tab, text) {
	if (tab.closed) {
		return;
	}
	tab.failed = true;
	tab.overlay.style.display = "";
	tab.overlay.className = "JtZbrDoc-overlay JtZbrDoc-failed";
	tab.msgEl.textContent = text;
};

JtZbrDoc.prototype._tabShown = function(key, n) {
	var tab = this._tabByKey(key, n);
	if (tab && tab.stage) {
		var dark = JtZbrDoc.isDark(tab.comp.getHtmlElement()) || JtZbrDoc.isDark(document.getElementById("skin_container_app_main"));
		tab.stage.className = "JtZbrDoc-stage" + (dark ? " JtZbrDoc-dark" : "");
	}
	return true;
};

JtZbrDoc.prototype._closeTab = function(key, n) {
	var tab = this._tabByKey(key, n);
	if (tab) {
		appCtxt.getAppViewMgr().popView(true, tab.viewId);
	}
};

/* the tab was closed (its close button or ours): unload the editor (the document server saves on disconnect) */
JtZbrDoc.prototype._tabRemoved = function(key, n) {
	var tab = this._tabByKey(key, n);
	if (!tab) {
		return true;
	}
	tab.closed = true;
	delete this._tabs[key];
	if (tab.frame && tab.frame.parentNode) {
		tab.frame.onload = null;
		tab.frame.parentNode.removeChild(tab.frame);
		tab.frame = null;
	}
	if (tab.mode === "edit" && tab.req && tab.req.src === "doc") {
		this._reshowReleased(tab.req.id);
	}
	if (tab.overlay) {
		tab.overlay.style.display = "";
		tab.overlay.className = "JtZbrDoc-overlay JtZbrDoc-closed";
		tab.msgEl.textContent = this._t("closed");
	}
	return true;
};

/* "Open in new browser tab" from a document tab: a new ticket for a browser tab, then this tab closes */
JtZbrDoc.prototype._tabToWindow = function(key, n) {
	var tab = this._tabByKey(key, n);
	if (!tab) {
		return;
	}
	this._open(tab.req, tab.name, { where: "window", done: AjxCallback.simpleClosure(this._closeTab, this, key, n) });
};
