/*
 * jt-zbr-ai - Classic UI zimlet: AI check, thread summary and reply draft; the "AI Search" tab is in jt_zbr_ai_search.js.
 *
 * Above each message body: the AI bar. Below it, one bar per extra result of that message: "t:" whole-thread check,
 * "s:" thread summary, "h:" correspondence history, "x:" translation, "r:" reply draft. In the compose window: "AI draft" ("c:" key) writes reply text into the mail.
 * Click -> POST /service/extension/jt-zbr-ai {action: submit} (Zimbra session + CSRF token) -> background job on the
 * mail server -> poll every second (live progress) -> result.
 * The AI server is set up by the administrator; this script never talks to it. Nothing is ever sent: a reply draft is
 * saved as a draft or put into the editor only when the user asks.
 * Everything from the server is put on the page as text (textContent / value), never as HTML.
 * Source: https://github.com/jasoncheng7115/jt-zimbra-plugins (AGPL-3.0).
 */

function jt_zbr_ai_HandlerObject() {
}
jt_zbr_ai_HandlerObject.prototype = new ZmZimletBase();
jt_zbr_ai_HandlerObject.prototype.constructor = jt_zbr_ai_HandlerObject;

var JtZbrAi = jt_zbr_ai_HandlerObject;

JtZbrAi.VERSION = "__VERSION__";   // set by build.py
JtZbrAi.ENDPOINT = "/service/extension/jt-zbr-ai";
JtZbrAi.SOURCE_URL = "https://github.com/jasoncheng7115/jt-zimbra-plugins/tree/main/plugins/jt-zbr-ai";
JtZbrAi.POLL_MS = 1000;   // live progress: the server updates it while the answer streams
JtZbrAi.LONG_WAIT_S = 60;
JtZbrAi.ITEM_ID = /^[1-9][0-9]{0,9}$/;
JtZbrAi.OP = "JT_ZBR_AI_VERDICT";
JtZbrAi.OP_COMPOSE = "JT_ZBR_AI_COMPOSE";
JtZbrAi.SUB = ["t", "h", "s", "x", "r"];   // order of the extra bars below a message (h: correspondence history, x: translation)

/* version a is newer than b ("0.1.3" > "0.1.2"); the server reports the installed package version, so a newer one means this page still runs the zimlet of an earlier release */
JtZbrAi.newer = function(a, b) {
	var x = String(a || "").split(/[.-]/), y = String(b || "").split(/[.-]/);
	for (var i = 0; i < 3; i++) {
		var p = parseInt(x[i], 10) || 0, q = parseInt(y[i], 10) || 0;
		if (p !== q) {
			return p > q;
		}
	}
	return false;
};

JtZbrAi.prototype.init = function() {
	this._info = null;      // {version, features: {verdict: bool, summary: bool, reply: bool}, remaining}
	this._state = {};       // key -> {phase: form|running|done|error|cancelled, job, view, result, error, status, hidden, form}
	this._waiting = [];      // message views shown before "info" came back
	this._ops = [];          // toolbar buttons and context menu items, hidden when no feature is on
	this._composeOps = [];   // "AI draft" buttons of compose windows
	JtZbrAi._live = this;   // found by a message window opened from this one (_peer)
	var me = this;
	if (window.addEventListener) {
		window.addEventListener("resize", JtZbrAi.fitSoon);
	}
	try {
		this._initSearch();   // the "AI Search" tab (jt_zbr_ai_search.js); a failure there leaves the AI bars working
	} catch (e) {
		this._searchApp = null;
	}
	this._api({ action: "info" }, function(status, data) {
		me._info = status === 200 && data ? data : { features: {} };
		me._applyAvailability();
		try {
			me._searchAvailability();
		} catch (e) {
			// the tab stays hidden
		}
		var w = me._waiting.splice(0);
		for (var i = 0; i < w.length; i++) {
			me._showBar(w[i].msg, w[i].view);
		}
	});
};

/* ---- keys ------------------------------------------------------------------------------------------------------- */

/* "123" verdict, "t:123" whole thread, "h:123" history, "s:123" summary, "x:123" translation, "r:123" reply draft, "c:123" draft in compose */
JtZbrAi.kind = function(key) {
	var m = /^([tsrcxh]):/.exec(key);
	return m ? m[1] : "v";
};

JtZbrAi.msgOf = function(key) {
	return key.replace(/^[tsrcxh]:/, "");
};

/* ---- server calls ----------------------------------------------------------------------------------------------- */

JtZbrAi.prototype._api = function(body, cb) {
	var xhr = new XMLHttpRequest();
	xhr.open("POST", JtZbrAi.ENDPOINT, true);
	xhr.setRequestHeader("Content-Type", "application/json");
	xhr.setRequestHeader("X-Zimbra-Csrf-Token", window.csrfToken || "");
	xhr.setRequestHeader("X-JtZbrAi", "1");
	xhr.timeout = 30000;
	xhr.onreadystatechange = function() {
		if (xhr.readyState !== 4) {
			return;
		}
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

JtZbrAi.prototype._lang = function() {
	var l = String((appCtxt.get(ZmSetting.LOCALE_NAME) || "en")).replace("-", "_").toLowerCase();
	if (/^zh/.test(l)) {
		return "zh_TW";
	}
	return /^ja/.test(l) ? "ja" : "en";
};

JtZbrAi.prototype._feature = function(name) {
	return !!(this._info && this._info.features && this._info.features[name]);
};

JtZbrAi.prototype._anyFeature = function() {
	return !this._info || this._feature("verdict") || this._feature("summary") || this._feature("reply") || this._feature("translate") || this._feature("history");   // unknown yet: shown
};

/* ---- message bars --------------------------------------------------------------------------------------------------- */

JtZbrAi.prototype.onMsgView = function(msg, oldMsg, msgView) {
	this._showBar(msg, msgView);
};

JtZbrAi.prototype.onMsgExpansion = function(msg, msgView) {
	this._showBar(msg, msgView);
};

JtZbrAi.prototype._showBar = function(msg, msgView) {
	if (!msg || !msgView) {
		return;
	}
	if (!this._info) {   // info not back yet: shown when it arrives
		this._waiting = this._waiting.filter(function(x) { return x.view !== msgView; });
		this._waiting.push({ msg: msg, view: msgView });
		return;
	}
	var barId = msgView._htmlElId + "_jtZbrAi";
	var old = document.getElementById(barId);
	while (old && old.nextSibling && old.nextSibling.getAttribute && /^[tsrxh]:/.test(old.nextSibling.getAttribute("data-msg") || "")) {
		old.parentNode.removeChild(old.nextSibling);
	}
	if (old) {
		old.parentNode.removeChild(old);
	}
	// own mailbox only: plain numeric ids (shared folders have "<account id>:<item id>"); no drafts
	var id = String(msg.id || "");
	if (!this._anyFeature() || !JtZbrAi.ITEM_ID.test(id) || msg.isDraft) {
		return;
	}
	var bar = document.createElement("div");
	bar.id = barId;
	bar.className = "JtZbrAi";
	bar.setAttribute("data-msg", id);
	bar.setAttribute("data-conv", String(JtZbrAi.convSize(msg)));
	this._borrow(id);
	this._render(bar, id);
	// right above the message body, below the jt-zbr-pmg verdict bar whichever zimlet draws first (main window and
	// separate window load the zimlets in a different order)
	var body = msgView._msgBodyDivId && document.getElementById(msgView._msgBodyDivId);
	if (body && body.parentNode) {
		body.parentNode.insertBefore(bar, body);
	} else {
		var el = msgView.getHtmlElement && msgView.getHtmlElement();
		if (el) {
			var at = el.firstChild;
			while (at && at.nodeType === 1 && /(^|\s)JtZbrPmgV(\s|$)/.test(at.className)) {
				at = at.nextSibling;
			}
			el.insertBefore(bar, at);
		}
	}
	for (var i = 0; i < JtZbrAi.SUB.length; i++) {
		if (this._state[JtZbrAi.SUB[i] + ":" + id]) {
			this._subBar(bar, JtZbrAi.SUB[i] + ":" + id);
		}
	}	JtZbrAi.fitSoon();
};

/*
 * Keep the bars inside the visible part of the reading pane. For some HTML mails Zimbra fixes the width of the message
 * box in pixels when it first shows it and does not shrink it when the window or the pane gets narrower; the bars would
 * then run off the right edge. Each bar gets a max-width up to the right edge of the nearest clipping ancestor,
 * recomputed whenever that ancestor is resized.
 */
/*
 * Whether editor HTML has any visible text outside its tags (&nbsp; counts as a space). Only answers yes / no: nothing
 * is removed from or added to the HTML. A "<" without its ">" hides the rest (the editor writes a typed "<" as &lt;).
 */
JtZbrAi.htmlHasText = function(html) {
	var s = String(html || ""), inTag = false;
	for (var i = 0; i < s.length; i++) {
		var c = s.charAt(i);
		if (inTag) {
			if (c === ">") {
				inTag = false;
			}
		} else if (c === "<") {
			inTag = true;
		} else if (c === "&" && s.substr(i, 6) === "&nbsp;") {
			i += 5;
		} else if (/\S/.test(c)) {
			return true;
		}
	}
	return false;
};

JtZbrAi.fitBars = function() {
	var bars = document.querySelectorAll(".JtZbrAi");
	for (var i = 0; i < bars.length; i++) {
		JtZbrAi.fitBar(bars[i]);
	}
};

JtZbrAi.fitBar = function(bar) {
	if (!bar.offsetParent || bar.getAttribute("data-dlg")) {
		return;
	}
	var right = Infinity, clip = null;
	for (var p = bar.parentElement; p && p !== document.body; p = p.parentElement) {
		var ov = window.getComputedStyle(p).overflowX;
		if (ov !== "visible" && p.clientWidth) {
			var r = p.getBoundingClientRect().left + p.clientLeft + p.clientWidth;
			if (r < right) {
				right = r;
				clip = p;
			}
		}
	}
	if (!clip) {
		bar.style.maxWidth = "";
		return;
	}
	var w = Math.floor(right - bar.getBoundingClientRect().left - 8);   // the 8px right margin (same as the jt-zbr-pmg bar)
	bar.style.maxWidth = w > 200 ? w + "px" : "";
	if (window.ResizeObserver && !clip.__jtZbrAiFit) {
		clip.__jtZbrAiFit = true;
		JtZbrAi._fitObserver = JtZbrAi._fitObserver || new ResizeObserver(function() { JtZbrAi.fitSoon(); });
		JtZbrAi._fitObserver.observe(clip);
	}
};

JtZbrAi.fitSoon = function() {
	if (JtZbrAi._fitPending) {
		return;
	}
	JtZbrAi._fitPending = true;
	(window.requestAnimationFrame || window.setTimeout)(function() {
		JtZbrAi._fitPending = false;
		JtZbrAi.fitBars();
	});
};

/* number of messages in the conversation of msg (1 when unknown) */
JtZbrAi.convSize = function(msg) {
	try {
		var c = msg && msg.cid && appCtxt.getById(msg.cid);
		return c && c.numMsgs ? c.numMsgs : 1;
	} catch (e) {
		return 1;
	}
};

/* the bar of an extra result (thread check, summary, reply) below the bar of its message, in a fixed order */
JtZbrAi.prototype._subBar = function(anchor, key) {
	var id = JtZbrAi.msgOf(key), mine = JtZbrAi.SUB.indexOf(JtZbrAi.kind(key));
	var after = anchor, n = anchor.nextSibling;
	while (n && n.getAttribute && /^[tsrxh]:/.test(n.getAttribute("data-msg") || "") && JtZbrAi.msgOf(n.getAttribute("data-msg")) === id) {
		if (n.getAttribute("data-msg") === key) {
			return n;
		}
		if (JtZbrAi.SUB.indexOf(JtZbrAi.kind(n.getAttribute("data-msg"))) < mine) {
			after = n;
		}
		n = n.nextSibling;
	}
	var sb = document.createElement("div");
	sb.className = "JtZbrAi";
	sb.setAttribute("data-msg", key);
	sb.setAttribute("data-conv", anchor.getAttribute("data-conv") || "");
	if (anchor.getAttribute("data-dlg")) {
		sb.setAttribute("data-dlg", "1");
	}
	anchor.parentNode.insertBefore(sb, after.nextSibling);
	this._render(sb, key);
	JtZbrAi.fitSoon();
	return sb;
};

/* ---- toolbar buttons and context menu ----------------------------------------------------------------------------- */

JtZbrAi.prototype._applyAvailability = function() {
	var on = this._anyFeature(), reply = !this._info || this._feature("reply");
	this._ops = this._ops.filter(function(o) { return o && !o.isDisposed(); });
	for (var i = 0; i < this._ops.length; i++) {
		this._ops[i].setVisible(on);
	}
	this._composeOps = this._composeOps.filter(function(o) { return o && !o.isDisposed(); });
	for (var k = 0; k < this._composeOps.length; k++) {
		this._composeOps[k].setVisible(reply);
	}
};

JtZbrAi.prototype.initializeToolbar = function(app, toolbar, controller, viewId) {
	if (!toolbar || !toolbar.createOp) {
		return;
	}
	if (window.ZmComposeController && controller instanceof ZmComposeController) {
		this._composeButton(toolbar, controller);
		return;
	}
	if (!window.ZmMailListController || !(controller instanceof ZmMailListController) || toolbar.getOp(JtZbrAi.OP)) {
		return;
	}
	var index = toolbar.opList ? toolbar.opList.length : 0;   // after "Spam" when there is one
	for (var i = 0; toolbar.opList && i < toolbar.opList.length; i++) {
		if (toolbar.opList[i] === ZmOperation.SPAM) {
			index = i + 1;
			break;
		}
	}
	// one "AI" button for the mail toolbars (message list, conversation list, conversation, message in a tab)
	var b = toolbar.createOp(JtZbrAi.OP, { text: this._t("btnToolbar"), tooltip: this._t("btnToolbarTip"),
		image: "JtZbrAi-icon", index: index });
	b.addSelectionListener(new AjxListener(this, this._opAction, [controller, "ask", b]));
	this._ops.push(b);
	b.setVisible(this._anyFeature());
};

/* "AI" submenu in the mail list / conversation context menu. */
JtZbrAi.prototype.onActionMenuInitialized = function(controller, menu) {
	if (!menu || !menu.createMenuItem || !window.ZmMailListController || !(controller instanceof ZmMailListController)) {
		return;
	}
	if (menu.getMenuItem && menu.getMenuItem(JtZbrAi.OP)) {
		return;
	}
	if (menu.createSeparator) {
		menu.createSeparator();
	}
	// the 3rd argument is the DOM id: unique per menu, or Dwt re-uses another menu's element
	var root = menu.createMenuItem(JtZbrAi.OP, { text: this._t("menuAi"), image: "JtZbrAi-icon" }, Dwt.getNextId("JtZbrAiMenu_"));
	var sub = new ZmPopupMenu(root);
	root.setMenu(sub);
	var items = [["msg", "chooseMsg"], ["thread", "menuThread"], ["history", "menuHistory"], ["summary", "menuSummary"], ["translate", "menuTranslate"],
		["reply", "chooseReply"]];
	for (var i = 0; i < items.length; i++) {
		var mi = sub.createMenuItem(JtZbrAi.OP + "_" + items[i][0].toUpperCase(), { text: this._t(items[i][1]), image: "JtZbrAi-icon" },
			Dwt.getNextId("JtZbrAiMenuItem_"));
		mi.addSelectionListener(new AjxListener(this, this._opAction, [controller, items[i][0]]));
		mi.setData("jtZbrAiFeature", items[i][0] === "msg" || items[i][0] === "thread" ? "verdict" : items[i][0]);
	}
	this._menus = (this._menus || []).concat([sub]);
	this._ops.push(root);
	root.setVisible(this._anyFeature());
	var me = this;
	if (sub.addPopupListener) sub.addPopupListener(new AjxListener(this, function() {   // only the features that are on
		var its = sub.getItems ? sub.getItems() : [];
		for (var k = 0; k < its.length; k++) {
			var f = its[k].getData && its[k].getData("jtZbrAiFeature");
			if (f) {
				its[k].setVisible(!me._info || me._feature(f));
			}
		}
	}));
};

/* scope: msg (check this message), thread (check the whole thread), summary, reply, or ask (toolbar: offer the choices) */
JtZbrAi.prototype._opAction = function(controller, scope, button) {
	var lv = controller.getListView && controller.getListView();
	var sel = lv && lv.getSelection ? lv.getSelection() : [];
	if (sel && sel.length > 1 && !(window.DwtMenu && DwtMenu.menuShowing())) {
		appCtxt.setStatusMsg(this._t("selectOne"), ZmStatusView.LEVEL_WARNING);
		return;
	}
	var msg = null;
	try {
		msg = controller.getMsg ? controller.getMsg() : null;   // conversation: its first matching message
	} catch (e) {
		msg = null;
	}
	var id = msg ? String(msg.id || "") : "";
	if (!id) {
		appCtxt.setStatusMsg(this._t("selectOne"), ZmStatusView.LEVEL_WARNING);
		return;
	}
	if (!JtZbrAi.ITEM_ID.test(id) || msg.isDraft) {   // shared folders ("<account>:<id>") and drafts
		appCtxt.setStatusMsg(this._t("notOwnMsg"), ZmStatusView.LEVEL_WARNING);
		return;
	}
	var item = sel && sel.length ? sel[0] : null;
	var isConv = !!(item && window.ZmItem && item.type === ZmItem.CONV);
	var convN = isConv && item.numMsgs ? item.numMsgs : JtZbrAi.convSize(msg);
	if (scope === "ask") {
		var choices = [];
		if (this._feature("verdict")) {
			choices.push(["msg", isConv && convN > 1 ? this._t("chooseMsgNewest") : this._t("chooseMsg")]);
			if (convN > 1) {
				choices.push(["thread", this._t("chooseThread", { 0: convN })]);
			}
		}
		if (this._feature("history")) {
			choices.push(["history", this._t("menuHistory")]);
		}
		if (this._feature("summary")) {
			choices.push(["summary", convN > 1 ? this._t("chooseSummary", { 0: convN }) : this._t("chooseSummaryOne")]);
		}
		if (this._feature("translate")) {
			choices.push(["translate", this._t("menuTranslate")]);
		}
		if (this._feature("reply")) {
			choices.push(["reply", this._t("chooseReply")]);
		}
		if (choices.length === 1) {
			scope = choices[0][0];
		} else if (choices.length > 1) {
			this._chooser(controller, button, choices);
			return;
		} else {
			return;
		}
	}
	var key = scope === "thread" ? "t:" + id : scope === "summary" ? "s:" + id : scope === "reply" ? "r:" + id
		: scope === "translate" ? "x:" + id : scope === "history" ? "h:" + id : id;
	var st = this._state[key];
	if (scope === "reply") {
		if (!st) {
			this._state[key] = { phase: "form", form: this._defaultForm() };
		}
	} else if (!st || (st.phase !== "running" && st.phase !== "done")) {
		this._start(key);
	}
	st = this._state[key];
	if (st && st.phase === "done" && st.hidden) {
		st.hidden = false;
		this._refresh(key);
	}
	// the message's bar is on screen (reading pane, conversation, tab): show the result there
	var bars = document.querySelectorAll(".JtZbrAi");
	for (var i = 0; i < bars.length; i++) {
		if (bars[i].getAttribute("data-msg") === id && bars[i].offsetParent && !bars[i].getAttribute("data-dlg")) {
			var target = key === id ? bars[i] : this._subBar(bars[i], key);
			if (target.scrollIntoView) {
				target.scrollIntoView({ block: "nearest" });
			}
			return;
		}
	}
	this._dialog(key, msg, convN);
};

/* toolbar: the AI features for the selection */
JtZbrAi.prototype._chooser = function(controller, button, choices) {
	var m = new ZmPopupMenu(appCtxt.getShell());
	for (var i = 0; i < choices.length; i++) {
		var it = m.createMenuItem(Dwt.getNextId("JtZbrAiCh_"), { text: choices[i][1], image: "JtZbrAi-icon" });
		it.addSelectionListener(new AjxListener(this, this._opAction, [controller, choices[i][0]]));
	}
	var x = 200, y = 120;
	try {
		var loc = Dwt.toWindow(button.getHtmlElement(), 0, 0);
		x = loc.x;
		y = loc.y + button.getSize().y;
	} catch (e) {
		// keep the default position
	}
	m.popup(0, x, y);
};

/* No bar on screen (reading pane off, or a conversation row): the same bar in a dialog. */
JtZbrAi.prototype._dialog = function(key, msg, convN, title) {
	var el = JtZbrAi.el;
	var d = new DwtDialog({ parent: appCtxt.getShell(), title: AjxStringUtil.htmlEncode(title || this._t("dlgTitle")),
		standardButtons: [DwtDialog.OK_BUTTON] });
	var holder = Dwt.getNextId("JtZbrAiDlg_");
	d.setContent("<div id='" + holder + "'></div>");
	var box = document.getElementById(holder);
	box.className = "JtZbrAi-dlg";
	if (msg && msg.subject) {
		box.appendChild(el("div", "JtZbrAi-dlgSubject", msg.subject));
	}
	var bar = document.createElement("div");
	bar.className = "JtZbrAi";
	bar.setAttribute("data-msg", key);
	bar.setAttribute("data-dlg", "1");
	bar.setAttribute("data-conv", String(convN || 1));
	box.appendChild(bar);
	this._render(bar, key);
	d.setButtonListener(DwtDialog.OK_BUTTON, new AjxListener(this, function() {
		d.popdown();
		if (bar.parentNode) {
			bar.parentNode.removeChild(bar);   // stops _refresh from updating a closed dialog
		}
		d.dispose();
	}));
	d.popup();
	return d;
};

/* ---- compose window: "AI draft" -------------------------------------------------------------------------------------- */

JtZbrAi.prototype._composeButton = function(toolbar, controller) {
	if (toolbar.getOp(JtZbrAi.OP_COMPOSE)) {
		return;
	}
	var b = toolbar.createOp(JtZbrAi.OP_COMPOSE, { text: this._t("btnCompose"), tooltip: this._t("btnComposeTip"),
		image: "JtZbrAi-icon" });
	b.addSelectionListener(new AjxListener(this, this._composeAction, [controller]));
	this._composeOps.push(b);
	b.setVisible(!this._info || this._feature("reply"));
};

JtZbrAi.prototype._composeAction = function(controller) {
	var cv = controller._composeView;
	// the message being replied to (_msg can be this reply's own auto-saved draft)
	var orig = (cv && cv._origMsg) || (cv && cv._msg) || controller._msg;
	var id = orig ? String(orig.id || "") : "";
	var action = cv && cv._action;
	var isReply = !window.ZmOperation || action === ZmOperation.REPLY || action === ZmOperation.REPLY_ALL;
	if (!id || !JtZbrAi.ITEM_ID.test(id) || orig.isDraft || !isReply) {
		appCtxt.setStatusMsg(this._t("replyOnly"), ZmStatusView.LEVEL_WARNING);
		return;
	}
	var key = "c:" + id;
	var st = this._state[key];
	if (!st || st.phase === "running") {
		st = st || { phase: "form", form: this._defaultForm() };
		this._state[key] = st;
	}
	st.controller = controller;
	this._dialog(key, orig, 1, this._t("btnCompose"));
};

/* ---- reply text in the format of the mail ------------------------------------------------------------------------- */

/*
 * The AI's text is untrusted: everything is escaped first, then only fixed tags are added for the little Markdown models
 * write (paragraphs, line breaks, `code`, **bold**, headings, lists). Links are never made. Same rules as the server's
 * ReplyFormat.java (the "save as draft" path of the Modern web client).
 */
JtZbrAi.esc = function(s) {
	return String(s).replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;").replace(/'/g, "&#39;");
};
JtZbrAi.MD_BULLET = /^[ \t]{0,6}(?:[-*+\u2022][ \t]+|\u30fb[ \t]*)(\S.*)$/;
JtZbrAi.MD_NUMBER = /^[ \t]{0,6}(\d{1,4})[.)\uff0e][ \t]+(\S.*)$/;
JtZbrAi.MD_HEADING = /^[ \t]{0,3}#{1,6}[ \t]+(.*?)[ \t#]*$/;
JtZbrAi.MD_P = '<p style="margin:0 0 1em 0">';

JtZbrAi.mdBold = function(escaped) {
	return escaped.replace(/\*\*([^*\s](?:[^*\n]{0,498}?[^*\s])?)\*\*/g, "<b>$1</b>");
};

/* one line: escaped, `code` and **bold** marked */
JtZbrAi.mdInline = function(line) {
	var out = "", at = 0, m, re = /`([^`\n]{1,500})`/g;
	while ((m = re.exec(line)) !== null) {
		out += JtZbrAi.mdBold(JtZbrAi.esc(line.substring(at, m.index))) + "<code>" + JtZbrAi.esc(m[1]) + "</code>";
		at = re.lastIndex;
	}
	return out + JtZbrAi.mdBold(JtZbrAi.esc(line.substring(at)));
};

/* the AI's text as an HTML fragment */
JtZbrAi.mdHtml = function(text) {
	var lines = String(text).replace(/\r/g, "").split("\n"), out = [], para = [], list = null;
	var flush = function() {
		if (para.length) {
			out.push(JtZbrAi.MD_P + para.join("<br>") + "</p>");
			para = [];
		}
	};
	var close = function() {
		if (list) {
			out.push("</" + list + ">");
		}
		list = null;
	};
	for (var i = 0; i < lines.length; i++) {
		var line = lines[i], hd = JtZbrAi.MD_HEADING.exec(line), b = JtZbrAi.MD_BULLET.exec(line), n = JtZbrAi.MD_NUMBER.exec(line);
		if (!/\S/.test(line)) {
			flush();
			close();
		} else if (hd) {
			flush();
			close();
			out.push(JtZbrAi.MD_P + "<b>" + JtZbrAi.mdInline(hd[1]) + "</b></p>");
		} else if (b || n) {
			flush();
			var want = b ? "ul" : "ol";
			if (want !== list) {
				close();
				out.push("<" + want + (n && n[1] !== "1" ? ' start="' + parseInt(n[1], 10) + '"' : "") + ' style="margin:0 0 1em 0">');
				list = want;
			}
			out.push("<li>" + JtZbrAi.mdInline(b ? b[1] : n[2]) + "</li>");
		} else {
			close();
			para.push(JtZbrAi.mdInline(line.replace(/^[ \t]+/, "")));
		}
	}
	flush();
	close();
	return out.join("");
};

/* the AI's text as plain text: Markdown marks a reader would see as noise removed */
JtZbrAi.mdText = function(text) {
	var lines = String(text).replace(/\r/g, "").split("\n");
	for (var i = 0; i < lines.length; i++) {
		var hd = JtZbrAi.MD_HEADING.exec(lines[i]);
		lines[i] = (hd ? hd[1] : lines[i]).replace(/`([^`\n]{1,500})`/g, "$1").replace(/\*\*([^*\s](?:[^*\n]{0,498}?[^*\s])?)\*\*/g, "$1");
	}
	return lines.join("\n").replace(/\n+$/, "");
};

/* HTML when the original is HTML or the user writes HTML (and HTML compose is allowed) */
JtZbrAi.prototype._wantHtml = function(orig) {
	if (!appCtxt.get(ZmSetting.HTML_COMPOSE_ENABLED)) {
		return false;
	}
	var isHtml = false;
	try {
		isHtml = !!(orig && orig.isHtmlMail && orig.isHtmlMail());
	} catch (e) {
		isHtml = false;
	}
	return isHtml || appCtxt.get(ZmSetting.COMPOSE_AS_FORMAT) === ZmSetting.COMPOSE_HTML;
};

/* quote again from the original (Zimbra's own include option), not keep what is in the editor */
JtZbrAi.incOp = function(controller) {
	var what = controller && controller._curIncOptions && controller._curIncOptions.what;
	return (window.ZmComposeController && ZmComposeController.INC_OP && ZmComposeController.INC_OP[what]) || ZmOperation.INC_BODY;
};

/*
 * The reply text into a reply window, through Zimbra's own compose view: the text becomes the first part of the body
 * and Zimbra lays out the rest as for any reply (the selected signature where the signature style puts it, the quoted
 * original as the user's settings say). An HTML original switches the window to HTML first, so the original is quoted
 * as HTML. Text the user already typed is kept below the AI text; a quote the user edited is kept as it is.
 */
JtZbrAi.prototype._insertIntoCompose = function(controller, text) {
	var cv = controller && controller._composeView;
	var ed = cv && cv.getHtmlEditor && cv.getHtmlEditor();
	if (!ed || !cv.resetBody) {
		return false;
	}
	var orig = cv._origMsg || cv._msg;
	var want = this._wantHtml(orig) ? Dwt.HTML : Dwt.TEXT;
	// what the user typed above the quote, read before a format switch (the editor fills in later after one)
	var user = cv.getUserText ? cv.getUserText() || "" : "";
	var switched = false;
	if (cv.getComposeMode() !== want) {
		var wasHtml = cv.getComposeMode() === Dwt.HTML;
		cv.setComposeMode(want);   // Zimbra's own switch (as the Format menu does)
		switched = cv.getComposeMode() === want;
		if (switched) {
			controller._composeMode = want;
			try {
				controller._setOptionsMenu(want);   // the Format menu shows the new format
			} catch (e) {
				// only the menu check mark
			}
			user = want === Dwt.HTML ? (wasHtml ? user : AjxStringUtil.convertToHtml(user)) : AjxStringUtil.convertHtml2Text(user);
		}
	}
	var htmlMode = cv.getComposeMode() === Dwt.HTML;
	var ai = htmlMode ? JtZbrAi.mdHtml(text) : JtZbrAi.mdText(text);
	if (htmlMode) {
		user = JtZbrAi.balanceDivs(user);   // what precedes the first part can start with the editor's open font container
	}
	var typed = htmlMode ? JtZbrAi.htmlHasText(user) : /\S/.test(user);
	var extra = typed ? ai + (htmlMode ? "<br>" : "\n\n") + user : ai;
	var requote = switched || !(cv.componentContentChanged && cv.componentContentChanged(ZmComposeView.BC_QUOTED_TEXT));
	cv.resetBody({ extraBodyText: extra, keepAttachments: true, op: requote ? JtZbrAi.incOp(controller) : null });
	cv._isDirty = true;
	return true;
};

/* HTML cut from the editor before its first marked part: open containers at the start are dropped, the rest closed */
JtZbrAi.balanceDivs = function(html) {
	var opens = (html.match(/<div\b/gi) || []).length, closes = (html.match(/<\/div\s*>/gi) || []).length;
	while (opens > closes && /^\s*<div\b[^>]*>/i.test(html)) {
		html = html.replace(/^\s*<div\b[^>]*>/i, "");
		opens--;
	}
	for (; opens > closes; closes++) {
		html += "</div>";
	}
	return html;
};

/* a word of the text (4+ letters or digits, else 2+): seen in the editor once Zimbra has put the body in */
JtZbrAi.probe = function(text) {
	var w = "[A-Za-z0-9\u00c0-\u024f\u3040-\u30ff\u3400-\u9fff\uac00-\ud7af]";
	var m = new RegExp(w + "{4,}").exec(String(text)) || new RegExp(w + "{2,}").exec(String(text));
	return m ? m[0].substring(0, 12) : "";
};

/*
 * "Save as draft" in the reading view: Zimbra's own reply window ("Reply" or "Reply all"), with the AI text as the
 * first part of the body, so the draft is a reply exactly as Zimbra writes one (format, signature, quoted original,
 * recipients); then saved as a draft. False when that is not possible here (a separate window, compose in a new
 * window, the message not loaded): the caller then has the server save it.
 */
JtZbrAi.prototype._saveDraftNative = function(key, text, all, done, fallback) {
	if (appCtxt.isChildWindow || !window.AjxDispatcher || !window.ZmOperation || !window.ZmMailMsg
		|| appCtxt.get(ZmSetting.NEW_WINDOW_COMPOSE)) {
		return false;
	}
	var me = this, orig = appCtxt.getById(JtZbrAi.msgOf(key));
	if (!(orig instanceof ZmMailMsg)) {
		orig = new ZmMailMsg(JtZbrAi.msgOf(key));
	}
	if (orig.isDraft) {
		return false;
	}
	if (!orig._loaded) {   // the list was refreshed meanwhile: load the message, then the same
		try {
			orig.load({ callback: new AjxCallback(this, function() {
				if (!orig._loaded || orig.isDraft || !me._nativeReply(orig, text, all, done)) {
					fallback();
				}
			}), errorCallback: new AjxCallback(this, function() { fallback(); return true; }) });
		} catch (e) {
			return false;
		}
		return true;
	}
	return this._nativeReply(orig, text, all, done);
};

/* Zimbra's own reply window for orig with the text in it, then saved as a draft; false when it cannot be opened */
JtZbrAi.prototype._nativeReply = function(orig, text, all, done) {
	var me = this, htmlMode = this._wantHtml(orig), probe = JtZbrAi.probe(htmlMode ? text : JtZbrAi.mdText(text));
	var cb = new AjxCallback(this, function(controller) {
		var tries = 0;
		var check = function() {
			var cv = controller && controller._composeView, ed = cv && cv.getHtmlEditor && cv.getHtmlEditor();
			var ready = false;
			try {
				ready = !!ed && (cv.getComposeMode() !== Dwt.HTML || ed.isHtmlModeInited()) && String(ed.getContent() || "").indexOf(probe) >= 0;
			} catch (e) {
				ready = false;
			}
			if (ready) {
				window.setTimeout(function() {
					controller.saveDraft(ZmComposeController.DRAFT_TYPE_MANUAL, null, null, new AjxCallback(me, function() { done(true); }));
				}, 300);
			} else if (++tries < 60) {
				window.setTimeout(check, 250);
			} else {
				done(false);   // the reply window is open with the text: the user saves it
			}
		};
		check();
	});
	try {
		AjxDispatcher.run("Compose", { action: all ? ZmOperation.REPLY_ALL : ZmOperation.REPLY, msg: orig,
			composeMode: htmlMode ? Dwt.HTML : Dwt.TEXT, extraBodyText: htmlMode ? JtZbrAi.mdHtml(text) : JtZbrAi.mdText(text),
			inNewWindow: false, callback: cb });
	} catch (e) {
		return false;
	}
	return true;
};

/* open a saved draft in the compose window */
JtZbrAi.prototype._openDraft = function(draftId) {
	try {
		var m = new ZmMailMsg(String(draftId));
		m.load({ callback: new AjxCallback(this, function() {
			AjxDispatcher.run("Compose", { action: ZmOperation.DRAFT, msg: m });
		}) });
	} catch (e) {
		// the draft is in the Drafts folder either way
	}
};

/* the addresses in the To, Cc and Bcc fields of a compose window, lower case, each once */
JtZbrAi.composeRecipients = function(controller) {
	var out = [], seen = {};
	try {
		var r = controller._composeView._recipients, types = [AjxEmailAddress.TO, AjxEmailAddress.CC, AjxEmailAddress.BCC];
		for (var i = 0; i < types.length; i++) {
			var list = AjxEmailAddress.parseEmailString(r.getAddrFieldValue(types[i]) || "", types[i], false).good.getArray();
			for (var k = 0; k < list.length; k++) {
				var a = String(list[k].getAddress() || "").toLowerCase();
				if (a && !seen["@" + a]) {
					seen["@" + a] = true;
					out.push(a);
				}
			}
		}
	} catch (e) {
		return [];   // not readable: the server then takes everybody "Reply all" would reach
	}
	return out;
};

/* recipients added since the draft was written (readers: the ones it was written for, without the user) */
JtZbrAi.newRecipients = function(now, readers, me) {
	var out = [], known = {}, i;
	for (i = 0; readers && i < readers.length; i++) {
		known["@" + String(readers[i]).toLowerCase()] = true;
	}
	for (i = 0; i < now.length; i++) {
		if (!known["@" + now[i]] && now[i] !== String(me || "").toLowerCase()) {
			out.push(now[i]);
		}
	}
	return out;
};

/* "a@b, c@d" or "a@b, c@d and 3 more" */
JtZbrAi.prototype._names = function(list, total) {
	var l = (list || []).slice(0, 3), n = Math.max(total || 0, (list || []).length) - l.length;
	return n > 0 ? this._t("replyAndMore", { 0: l.join(", "), 1: n }) : l.join(", ");
};

/* ---- jobs --------------------------------------------------------------------------------------------------------- */

JtZbrAi.prototype._defaultForm = function() {
	return { tone: "formal", replyLang: "auto", instruction: "" };
};

JtZbrAi.prototype._start = function(key, fresh) {
	var me = this, kind = JtZbrAi.kind(key), old = this._state[key];
	var st = { phase: "running", view: { progress: kind === "h" ? "searching" : "queued", elapsed: 0 }, form: old && old.form, controller: old && old.controller };
	this._state[key] = st;
	this._refresh(key);
	if (kind === "h") {   // a mailbox search on the mail server, answered directly (no AI job)
		this._api({ action: "history", msgId: JtZbrAi.msgOf(key) }, function(status, data) {
			if (me._state[key] !== st || st.phase !== "running") {
				return;
			}
			if (status === 200 && data && data.addresses) {
				st.phase = "done";
				st.result = data;
				me._refresh(key);
				me._share(key);
			} else {
				me._fail(key, data && data.error ? data.error : (status ? "internal" : "network"), 0);
			}
		});
		return;
	}
	var body = { action: "submit", msgId: JtZbrAi.msgOf(key), lang: this._lang() };
	if (kind === "v" || kind === "t") {
		body.feature = "verdict";
		body.scope = kind === "t" ? "thread" : "msg";
	} else if (kind === "s") {
		body.feature = "summary";
		if (fresh) {
			body.fresh = true;   // "Summarize again": a new summary, not the one the server kept
		}
	} else if (kind === "x") {
		body.feature = "translate";
		body.target = (st.form && st.form.target) || this._lang();
	} else {
		var f = st.form || this._defaultForm();
		body.feature = "reply";
		body.tone = f.tone;
		body.replyLang = f.replyLang;
		body.instruction = f.instruction;
		if (kind === "c") {   // who will read the reply: decides which earlier mail the AI may use
			body.recipients = JtZbrAi.composeRecipients(st.controller).slice(0, 1001);   // the server looks at 1000
		} else if (f.audience === "sender") {
			body.audience = "sender";
		}
	}
	this._api(body, function(status, data) {
		if (me._state[key] !== st || st.phase !== "running") {
			return;
		}
		if (status === 202 && data && data.job) {
			st.job = data.job;
			me._poll(key);
		} else {
			me._fail(key, data && data.error ? data.error : (status ? "internal" : "network"), 0);
		}
	});
};

JtZbrAi.prototype._poll = function(key) {
	var me = this;
	window.setTimeout(function() {
		var st = me._state[key];
		if (!st || st.phase !== "running" || !st.job) {
			return;
		}
		me._api({ action: "poll", job: st.job }, function(status, data) {
			var cur = me._state[key];
			if (cur !== st || st.phase !== "running") {
				return;   // cancelled or restarted meanwhile: this answer belongs to an old job
			}
			if (status !== 200 || !data) {
				me._fail(key, data && data.error ? data.error : (status ? "internal" : "network"), 0);
				return;
			}
			st.view = data;
			if (data.state === "done") {
				st.phase = "done";
				st.result = data.result;
				st.edited = null;
			} else if (data.state === "error") {
				me._fail(key, data.error || "internal", data.status || 0, data);
				return;
			} else if (data.state === "cancelled") {
				st.phase = "cancelled";
				st.byAdmin = !!data.byAdmin;
			} else {
				me._poll(key);
			}
			me._refresh(key);
			if (st.phase === "done") {
				me._share(key);
			}
		});
	}, JtZbrAi.POLL_MS);
};

/*
 * A message opened in a separate window runs its own copy of this zimlet, with its own results. Finished results are
 * handed between that window and the main window it was opened from, so a message checked in one is not sent to the
 * AI again in the other. Only copies cross (JSON), never objects of the other window; reply drafts in the compose
 * window ("c:") stay where they are.
 */
JtZbrAi.SHARED = ["", "t:", "h:", "s:", "x:", "r:"];

/* the zimlet of the main window, when this is a separate window opened from it */
JtZbrAi.prototype._peer = function() {
	try {
		var o = appCtxt.isChildWindow && window.opener;
		var p = o && !o.closed && o.JtZbrAi && o.JtZbrAi._live;
		return p && p !== this && p._state ? p : null;
	} catch (e) {
		return null;   // another site or a closed window
	}
};

JtZbrAi.doneCopy = function(st) {
	if (!st || st.phase !== "done" || !st.result) {
		return null;
	}
	return JSON.stringify({ phase: "done", result: st.result, view: st.view || null, hidden: !!st.hidden,
		form: st.form || null, edited: st.edited === undefined ? null : st.edited });
};

/* results the main window already has for this message */
JtZbrAi.prototype._borrow = function(id) {
	var peer = this._peer();
	for (var i = 0; peer && i < JtZbrAi.SHARED.length; i++) {
		var key = JtZbrAi.SHARED[i] + id;
		if (this._state[key]) {
			continue;
		}
		try {
			var c = JtZbrAi.doneCopy(peer._state[key]);
			if (c) {
				this._state[key] = JSON.parse(c);
			}
		} catch (e) {
			// the main window is closing: nothing borrowed
		}
	}
};

/* a result finished here: the main window gets a copy, unless it is working on the same thing itself */
JtZbrAi.prototype._share = function(key) {
	var peer = this._peer(), c = JtZbrAi.doneCopy(this._state[key]);
	if (!peer || !c || JtZbrAi.kind(key) === "c") {
		return;
	}
	try {
		peer._adopt(key, c);
	} catch (e) {
		// the main window is closing
	}
};

/* called by a separate window on the main window's zimlet: show the result there too. Nothing the user is working on
   here is replaced (a check running, a reply form being filled in or a reply being edited, a finished result). */
JtZbrAi.SHARED_KEY = /^(?:[thsxr]:)?[1-9][0-9]{0,9}$/;
JtZbrAi.prototype._adopt = function(key, json) {
	if (!JtZbrAi.SHARED_KEY.test(String(key))) {
		return;
	}
	var cur = this._state[key];
	if (cur && cur.phase !== "error" && cur.phase !== "cancelled" && cur.phase !== "idle") {
		return;
	}
	this._state[key] = JSON.parse(json);
	var id = JtZbrAi.msgOf(key);
	if (JtZbrAi.kind(key) !== "v") {
		var bars = document.querySelectorAll(".JtZbrAi");
		for (var i = 0; i < bars.length; i++) {
			if (bars[i].getAttribute("data-msg") === id && !bars[i].getAttribute("data-dlg")) {
				this._subBar(bars[i], key);   // renders the new bar and the message bar (its button goes)
			}
		}
	}
	this._refresh(key);
	this._refresh(id);
};

JtZbrAi.prototype._cancel = function(key) {
	var st = this._state[key];
	if (!st) {
		return;
	}
	var job = st.job;
	st.phase = "cancelled";
	this._refresh(key);
	if (job) {
		this._api({ action: "cancel", job: job }, function() { /* the result is "cancelled" either way */ });
	}
};

JtZbrAi.prototype._fail = function(key, code, status, view) {
	var st = this._state[key] || {};
	st.phase = "error";
	st.error = String(code);
	st.status = status;
	if (view) {
		st.view = view;
	}
	this._state[key] = st;
	this._refresh(key);
};

/* close an extra bar: its result is forgotten */
JtZbrAi.prototype._close = function(key) {
	var st = this._state[key];
	if (st && st.phase === "running") {
		this._cancel(key);
	}
	delete this._state[key];
	var bars = document.querySelectorAll(".JtZbrAi");
	for (var i = 0; i < bars.length; i++) {
		if (bars[i].getAttribute("data-msg") === key && !bars[i].getAttribute("data-dlg")) {
			bars[i].parentNode.removeChild(bars[i]);
		}
	}
	this._refresh(JtZbrAi.msgOf(key));   // its button comes back on the message bar
};

/* Re-render every bar that shows this key (reading pane, separate window, conversation, dialog). */
JtZbrAi.prototype._refresh = function(key) {
	var bars = document.querySelectorAll(".JtZbrAi");
	for (var i = 0; i < bars.length; i++) {
		if (bars[i].getAttribute("data-msg") === key) {
			this._render(bars[i], key);
		}
	}
};

/* ---- rendering (DOM + textContent only) ------------------------------------------------------------------------- */

JtZbrAi.prototype._t = function(key, args) {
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

JtZbrAi.el = function(tag, cls, text) {
	var e = document.createElement(tag);
	if (cls) {
		e.className = cls;
	}
	if (text !== undefined && text !== null) {
		e.textContent = String(text);
	}
	return e;
};

/* inline Markdown that models put in plain-text answers: `code` and **bold**; a leading "- " or "# " is dropped.
   Returns [kind, text] pieces; kind "" | "code" | "b". Unpaired marks stay as they are. Never HTML. */
JtZbrAi.mdParts = function(text) {
	var s = String(text == null ? "" : text).replace(/^\s*(?:#{1,6}\s+|[-*\u2022]\s+)/, "");
	var out = [], re = /`([^`\n]+)`|\*\*([^*\n]+)\*\*/g, last = 0, m;
	while ((m = re.exec(s))) {
		if (m.index > last) {
			out.push(["", s.slice(last, m.index)]);
		}
		out.push(m[1] !== undefined ? ["code", m[1]] : ["b", m[2]]);
		last = re.lastIndex;
	}
	if (last < s.length) {
		out.push(["", s.slice(last)]);
	}
	return out;
};

/* element with the text of an AI answer, inline Markdown shown as <code> / <b> (DOM only) */
JtZbrAi.md = function(tag, cls, text) {
	var e = JtZbrAi.el(tag, cls);
	JtZbrAi.mdInto(e, text);
	return e;
};
JtZbrAi.mdInto = function(e, text) {
	JtZbrAi.mdParts(text).forEach(function(p) {
		e.appendChild(p[0] ? JtZbrAi.el(p[0] === "code" ? "code" : "b", p[0] === "code" ? "JtZbrAi-code" : null, p[1]) : document.createTextNode(p[1]));
	});
	return e;
};

/* bordered button with an icon (like the jt-zbr-pmg info bar) */
JtZbrAi.prototype._button = function(cls, label, title, onclick, icon) {
	var b = JtZbrAi.el("button", "JtZbrAi-btn " + cls);
	if (icon) {
		// "Img..." is one of Zimbra's own images (its sprite classes), else one of ours (img/*.svg)
		var ic = b.appendChild(JtZbrAi.el("span", /^Img[A-Za-z0-9]+$/.test(icon) ? icon + " JtZbrAi-zimg" : "JtZbrAi-ico JtZbrAi-ico-" + icon));
		ic.setAttribute("aria-hidden", "true");
	}
	b.appendChild(JtZbrAi.el("span", "JtZbrAi-btnText", label));
	b.type = "button";
	if (title) {
		b.title = title;
	}
	b.onclick = onclick;
	return b;
};

JtZbrAi.prototype._errorText = function(st) {
	var msg = this._t("e_" + st.error);
	if (msg === "e_" + st.error) {
		msg = this._t("e_internal");
	}
	return st.status ? msg + " " + this._t("e_status", { 0: st.status }) : msg;
};

JtZbrAi.prototype._stepText = function(v, kind) {
	var lv = v.live || {};
	if (v.progress === "part") {
		return this._t("stepPart", { 0: v.part || 1, 1: v.parts || 1, 2: v.elapsed || 0 });
	}
	if (v.progress === "searching") {
		return this._t("stepSearching");
	}
	return v.progress === "thinking" ? this._t("stepThinking", { 0: v.elapsed || 0, 1: lv.think || 0 })
		: v.progress === "writing" ? this._t("stepWriting", { 0: v.elapsed || 0, 1: (lv.think || 0) + (lv.answer || 0) })
		: v.progress === "waiting_model" ? this._t("stepWaitingModel", { 0: v.elapsed || 0 })
		: v.progress === "reading" ? this._t(kind === "s" || kind === "t" ? "stepReadingThread" : "stepReading")
		: v.progress === "checking" ? this._t("stepChecking")
		: v.progress === "running" ? this._t("stepRunning") : this._t("stepQueued");
};

JtZbrAi.prototype._render = function(bar, key) {
	var me = this, el = JtZbrAi.el, st = this._state[key], kind = JtZbrAi.kind(key), id = JtZbrAi.msgOf(key);
	while (bar.firstChild) {
		bar.removeChild(bar.firstChild);
	}
	var phase = st ? st.phase : "idle";
	var r = (st && st.result) || {};
	var convN = parseInt(bar.getAttribute("data-conv") || "1", 10) || 1;
	if (r.thread && r.thread.total) {
		convN = r.thread.total;
	}
	var verdictKind = kind === "v" || kind === "t";
	bar.className = "JtZbrAi JtZbrAi-" + phase + " JtZbrAi-k-" + kind + (kind === "t" ? " JtZbrAi-thread" : "")
		+ (verdictKind && r.verdict ? " JtZbrAi-r-" + r.verdict : "");

	var row = el("div", "JtZbrAi-row");
	var brand = el("span", "JtZbrAi-brand");
	brand.appendChild(el("span", "JtZbrAi-logo"));
	var title = kind === "t" ? this._t("barTitleThread", { 0: convN })
		: kind === "s" ? this._t(convN > 1 ? "barTitleSummary" : "barTitleSummaryOne", { 0: convN })
		: kind === "r" || kind === "c" ? this._t("barTitleReply") : kind === "x" ? this._t("barTitleTranslate")
		: kind === "h" ? this._t("barTitleHistory") : this._t("barTitle");
	brand.appendChild(document.createTextNode(title));
	row.appendChild(brand);
	var actions = el("span", "JtZbrAi-actions");   // buttons on the right, as in the jt-zbr-pmg info bar
	var model = function() {
		row.appendChild(el("span", "JtZbrAi-model", me._t("modelTag", { 0: r.model || (st.view || {}).model || "?" })));
	};
	var collapse = function() {
		actions.appendChild(me._button("", me._t("btnCollapse"), null, function() { st.hidden = true; me._refresh(key); }, "collapse"));
	};
	var expand = function() { st.hidden = false; me._refresh(key); };

	if (phase === "running") {
		row.appendChild(el("span", "JtZbrAi-spin"));
		var v = st.view || {};
		row.appendChild(el("span", "JtZbrAi-step", this._stepText(v, kind)));
		if (v.progress === "waiting_model" && (v.elapsed || 0) >= JtZbrAi.LONG_WAIT_S) {
			row.appendChild(el("span", "JtZbrAi-hint", this._t("stepWaitingLong")));
		}
		actions.appendChild(this._button("", this._t("btnCancel"), null, function() { me._cancel(key); }, "cancel"));
	} else if (phase === "done") {
		if (verdictKind) {
			if (st.hidden) {
				row.appendChild(this._button("JtZbrAi-pill JtZbrAi-pill-" + r.verdict, this._t("verdict_" + r.verdict), this._t("btnExpand"), expand));
			} else {
				row.appendChild(el("span", "JtZbrAi-pill JtZbrAi-pill-" + r.verdict, this._t("verdict_" + r.verdict)));
			}
		}
		if (kind !== "h") {
			model();
		}
		if (r.cached) {
			row.appendChild(el("span", "JtZbrAi-hint", this._t("cachedNote")));
		}
		if (st.notice) {
			row.appendChild(el("span", "JtZbrAi-ok", st.notice));
		}
		if (!st.hidden) {
			var again = kind === "s" ? "btnAgainSummary" : kind === "r" || kind === "c" ? "btnAgainReply" : kind === "x" ? "btnAgainTranslate"
				: kind === "h" ? "btnAgainHistory" : "btnAgain";
			actions.appendChild(this._button("", this._t(again), null, function() {
				if (kind === "r" || kind === "c") {
					st.phase = "form";   // change the options, then generate again
					me._refresh(key);
				} else {
					me._start(key, true);
				}
			}, "again"));
			collapse();
		} else {
			actions.appendChild(this._button("", this._t("btnExpand"), null, expand, "expand"));
		}
	} else if (verdictKind || kind === "s" || kind === "x" || kind === "h") {
		if (kind !== "v" || this._feature("verdict")) {
			var main = kind === "t" ? ["btnThread", "btnThreadTip"] : kind === "s" ? ["btnSummaryGo", "btnSummaryTip"]
				: kind === "x" ? ["btnTranslateGo", "btnTranslateTip"] : kind === "h" ? ["btnHistoryGo", "btnHistoryTip"]
				: ["btnVerdict", "btnVerdictTip"];
			actions.appendChild(this._button("JtZbrAi-btn-main", this._t(main[0], { 0: convN }), this._t(main[1]), function() { me._start(key); }, "ai"));
		}
	}
	if (phase === "cancelled") {
		row.appendChild(el("span", "JtZbrAi-hint", this._t(st.byAdmin ? "cancelledByAdmin" : "cancelled")));
	}
	if (phase === "error") {
		row.appendChild(el("span", "JtZbrAi-error", this._errorText(st)));
	}
	if (kind === "v" && this._info && JtZbrAi.newer(this._info.version, JtZbrAi.VERSION)) {
		row.appendChild(el("span", "JtZbrAi-hint", this._t("reload")));
	}
	// the message bar offers the other features; each result gets its own bar below
	if (kind === "v" && !bar.getAttribute("data-dlg")) {
		var open = function(k) {
			return function() {
				if (k === "r") {
					me._state["r:" + id] = { phase: "form", form: me._defaultForm() };
				}
				if (k === "x") {
					me._state["x:" + id] = { phase: "idle", form: { target: me._lang() } };
				}
				me._subBar(bar, k + ":" + id);
				if (k !== "r") {
					me._start(k + ":" + id);
				} else {
					me._refresh("r:" + id);
				}
				me._render(bar, key);
			};
		};
		if (this._feature("verdict") && convN > 1 && !this._state["t:" + id]) {
			actions.appendChild(this._button("", this._t("btnThread", { 0: convN }), this._t("btnThreadTip"), open("t"), "ai"));
		}
		if (this._feature("history") && !this._state["h:" + id]) {
			actions.appendChild(this._button("", this._t("btnHistory"), this._t("btnHistoryTip"), open("h"), "history"));
		}
		if (this._feature("summary") && !this._state["s:" + id]) {
			actions.appendChild(this._button("", this._t("btnSummary"), this._t("btnSummaryTip"), open("s"), "summary"));
		}
		if (this._feature("translate") && !this._state["x:" + id]) {
			actions.appendChild(this._button("", this._t("btnTranslate"), this._t("btnTranslateTip"), open("x"), "translate"));
		}
		if (this._feature("reply") && !this._state["r:" + id]) {
			actions.appendChild(this._button("", this._t("btnReply"), this._t("btnReplyTip"), open("r"), "reply"));
		}
	}
	if (kind !== "v" && !bar.getAttribute("data-dlg")) {
		actions.appendChild(this._button("", this._t("btnClose"), null, function() { me._close(key); }, "close"));
	}
	row.appendChild(actions);
	bar.appendChild(row);

	if (phase === "running" && st.view && st.view.live && st.view.live.preview) {
		var pv = el("div", "JtZbrAi-live");
		pv.appendChild(el("div", "JtZbrAi-liveLabel", this._t("liveLabel")));
		pv.appendChild(el("div", "JtZbrAi-liveText", st.view.live.preview));
		bar.appendChild(pv);
	}
	if ((kind === "r" || kind === "c") && (phase === "form" || phase === "error" || phase === "cancelled")) {
		bar.appendChild(this._replyForm(key, st));
	}
	if (kind === "x" && phase !== "running" && !(st && st.hidden)) {
		bar.appendChild(this._translateTarget(key, st));
	}
	if (phase === "done" && !st.hidden && st.result) {
		bar.appendChild(verdictKind ? this._resultBody(r, st.view || {}) : kind === "s" ? this._summaryBody(r, st.view || {})
			: kind === "x" ? this._translateBody(key, st) : kind === "h" ? this._historyBody(r) : this._replyBody(key, st));
	}
};

/* "#12 Name" for a point of a thread result; the full sender and date as tooltip */
JtZbrAi.prototype._msgChip = function(r, no, withName) {
	var m = null, list = (r.thread && r.thread.messages) || [];
	for (var i = 0; i < list.length; i++) {
		if (list[i].no === no) {
			m = list[i];
			break;
		}
	}
	var who = m ? (m.name || m.from || "") : "";
	var chip = JtZbrAi.el("span", "JtZbrAi-fmsg", this._t("msgNo", { 0: no }) + (withName && who ? " " + who : ""));
	if (m) {
		chip.title = (m.name ? m.name + " <" + m.from + ">" : m.from) + (m.date ? "  " + m.date : "");
	}
	return chip;
};

JtZbrAi.prototype._foot = function(r, view, disclaimerKey) {
	var el = JtZbrAi.el;
	var tokens = (view.inTokens || 0) + (view.outTokens || 0);
	var foot = el("div", "JtZbrAi-foot");
	foot.appendChild(el("span", "JtZbrAi-meta", this._t("meta", { 0: r.model || view.model || "?", 1: r.seconds || view.elapsed || 0, 2: tokens })));
	foot.appendChild(el("span", "JtZbrAi-disclaimer", this._t(disclaimerKey)));
	var src = el("a", "JtZbrAi-src", "AGPL-3.0");
	src.href = JtZbrAi.SOURCE_URL;
	src.target = "_blank";
	src.rel = "noopener noreferrer";
	src.title = this._t("projectSite");
	foot.appendChild(src);
	return foot;
};

JtZbrAi.prototype._resultBody = function(r, view) {
	var el = JtZbrAi.el, me = this;
	var box = el("div", "JtZbrAi-body");
	if (r.raisedByRules) {
		box.appendChild(el("div", "JtZbrAi-note", this._t("raisedByRules")));
	}
	// 1. fixed checks (program): one compact section; findings flow into two columns on wide screens
	var rules = el("div", "JtZbrAi-sec");
	var findings = r.findings || [];
	var rh = el("div", "JtZbrAi-hrow");
	rh.appendChild(el("span", "JtZbrAi-h", this._t("rulesTitle")));
	if (!findings.length) {
		rh.appendChild(el("span", "JtZbrAi-muted", this._t("rulesNone")));
	}
	rules.appendChild(rh);
	if (findings.length) {
		var ul = el("ul", "JtZbrAi-findings");
		var order = { high: 0, warn: 1, info: 2 };
		findings.slice().sort(function(a, b) { return (a.level in order ? order[a.level] : 3) - (b.level in order ? order[b.level] : 3); }).forEach(function(f) {
			var li = el("li", "JtZbrAi-f JtZbrAi-f-" + f.level);
			li.appendChild(el("span", "JtZbrAi-lvl JtZbrAi-lvl-" + f.level, me._t("lvl_" + f.level)));
			if (f.msg) {   // thread: which message
				li.appendChild(me._msgChip(r, f.msg, true));
			}
			var fkey = "f_" + f.id + (f.args && f.args.own === "*" ? "_hosted" : "");
			var text = me._t(fkey, f.args || {});
			text = (text === fkey ? f.id : text) + (f.args && f.args.quoted ? " " + me._t("inQuote") : "");
			li.appendChild(el("span", "JtZbrAi-ftext", text));
			ul.appendChild(li);
		});
		rules.appendChild(ul);
	}
	box.appendChild(rules);

	// 2. AI assessment, full width below
	var ai = r.ai || {};
	var col = el("div", "JtZbrAi-sec");
	var ah = el("div", "JtZbrAi-hrow");
	ah.appendChild(el("span", "JtZbrAi-h", this._t("aiTitle")));
	ah.appendChild(el("span", "JtZbrAi-aiv JtZbrAi-aiv-" + ai.verdict,
		this._t("aiVerdict", { 0: this._t("verdict_" + ai.verdict), 1: this._t("conf_" + ai.confidence) })));
	col.appendChild(ah);
	if (ai.reasons && ai.reasons.length) {
		var rl = el("ul", "JtZbrAi-reasons");
		ai.reasons.forEach(function(x) { rl.appendChild(JtZbrAi.md("li", null, x)); });
		col.appendChild(rl);
	}
	if (ai.advice) {
		var adv = el("div", "JtZbrAi-advice");
		adv.appendChild(el("b", null, this._t("aiAdvice") + " "));
		JtZbrAi.mdInto(adv, ai.advice);
		col.appendChild(adv);
	}
	if (ai.removed) {
		col.appendChild(el("div", "JtZbrAi-muted", this._t("aiRemoved", { 0: ai.removed })));
	}
	// what the AI read: the newly written part; quoted history only as an excerpt; the rules always check everything
	if (r.thread) {
		col.appendChild(el("div", "JtZbrAi-muted", this._t("coverThread", { 0: r.thread.total, 1: r.thread.aiRead })));
		if (r.thread.longer) {
			col.appendChild(el("div", "JtZbrAi-note", this._t("coverThreadLonger", { 0: r.thread.total })));
		}
	} else if (r.quotedChars) {
		col.appendChild(el("div", "JtZbrAi-muted", this._t("coverQuoted", { 0: r.quotedChars })));
	}
	if (r.textTruncated) {
		col.appendChild(el("div", "JtZbrAi-muted", this._t("coverTruncated", { 0: r.textSent, 1: r.textChars })));
	}
	if (r.linksTotal) {
		col.appendChild(el("div", "JtZbrAi-muted", this._t("coverLinks", { 0: r.linksTotal })));
	}
	box.appendChild(col);
	box.appendChild(this._foot(r, view, "disclaimer"));
	return box;
};

JtZbrAi.prototype._summaryBody = function(r, view) {
	var el = JtZbrAi.el, me = this, s = r.summary || {};
	var box = el("div", "JtZbrAi-body");
	if (s.overview) {
		box.appendChild(JtZbrAi.md("div", "JtZbrAi-overview", s.overview));
	}
	var sections = [["decisions", "sum_decisions"], ["open_questions", "sum_open_questions"], ["actions", "sum_actions"], ["deadlines", "sum_deadlines"]];
	var any = false;
	sections.forEach(function(sec) {
		var list = s[sec[0]] || [];
		if (!list.length) {
			return;
		}
		any = true;
		var part = el("div", "JtZbrAi-sec");
		part.appendChild(el("div", "JtZbrAi-h", me._t(sec[1])));
		var ul = el("ul", "JtZbrAi-points");
		list.forEach(function(it) {
			var li = el("li");
			var text = sec[0] === "actions" ? (it.who ? (it.who === "you" ? me._t("whoYou") : it.who) + me._t("colon") : "") + it.what + (it.due ? " " + me._t("dueTag", { 0: it.due }) : "")
				: sec[0] === "deadlines" ? (it.date ? it.date + me._t("colon") : "") + it.what : it.text;
			li.appendChild(JtZbrAi.md("span", null, text));
			(it.msgs || []).forEach(function(no) {
				li.appendChild(document.createTextNode(" "));
				li.appendChild(me._msgChip(r, no, false));
			});
			ul.appendChild(li);
		});
		part.appendChild(ul);
		box.appendChild(part);
	});
	if (!s.overview && !any) {
		box.appendChild(el("div", "JtZbrAi-muted", this._t("sum_none")));
	}
	var th = r.thread || {};
	var cover = el("div", "JtZbrAi-muted", this._t(th.total > 1 ? "coverSummary" : "coverSummaryOne", { 0: th.total || 1, 1: th.read || th.total || 1 }));
	box.appendChild(cover);
	if (th.parts > 1) {
		box.appendChild(el("div", "JtZbrAi-muted", this._t("coverParts", { 0: th.parts })));
	}
	if (r.removed) {
		box.appendChild(el("div", "JtZbrAi-muted", this._t("sumRemoved", { 0: r.removed })));
	}
	box.appendChild(this._foot(r, view, "sumDisclaimer"));
	return box;
};

JtZbrAi.TARGETS = ["zh_TW", "en", "ja", "ko", "zh_CN", "vi", "th", "id", "de", "fr", "es"];

/* correspondence history: per address, mail outside this conversation in the user's own mailbox */
JtZbrAi.ADDRESS = /^[a-z0-9._%+'=-]{1,64}@[a-z0-9-]{1,63}(\.[a-z0-9-]{1,63}){1,20}$/;

JtZbrAi.prototype._historyBody = function(r) {
	var me = this, el = JtZbrAi.el, box = el("div", "JtZbrAi-hist");
	var day = function(ms) {
		return ms ? new AjxDateFormat("yyyy-MM-dd").format(new Date(ms)) : "";
	};
	var list = r.addresses || [];
	if (r.authFailed && r.authFailed.length) {
		box.appendChild(el("div", "JtZbrAi-histNone", this._t("histAuthFail", { 0: r.authFailed.join(", ") })));
	}
	if (r.ownFromNotSent) {
		box.appendChild(el("div", "JtZbrAi-histNone", this._t("histOwnFrom")));
	}
	if (!list.length && !r.ownFromNotSent) {
		box.appendChild(el("div", "JtZbrAi-hint", this._t("histSelf")));
	}
	for (var i = 0; i < list.length; i++) {
		var a = list[i], sec = el("div", "JtZbrAi-histAddr");
		var head = el("div", "JtZbrAi-histHead");
		head.appendChild(el("span", "JtZbrAi-histRole", this._t("histRole_" + a.role)));
		head.appendChild(el("span", "JtZbrAi-code", a.address));
		if (a.ownDomain) {
			head.appendChild(el("span", "JtZbrAi-hint", this._t("histOwnDomain")));
		}
		sec.appendChild(head);
		var total = (a.received || 0) + (a.sent || 0);
		if (a.unsupported) {
			sec.appendChild(el("div", "JtZbrAi-hint", this._t("histUnsupported")));
		} else if (!total) {
			sec.appendChild(el("div", "JtZbrAi-histNone", this._t(a.role === "replyTo" ? "histNoneReplyTo" : "histNone")));
		} else {
			sec.appendChild(el("div", "JtZbrAi-histCount", this._t(a.capped ? "histCountMore" : "histCount", { 0: a.received || 0, 1: a.sent || 0 })));
			sec.appendChild(el("div", "JtZbrAi-hint", this._t("histDates", { 0: day(a.first), 1: day(a.last) })));
			var ul = el("ul", "JtZbrAi-histList");
			for (var k = 0; k < (a.recent || []).length; k++) {
				var m = a.recent[k], li = el("li");
				li.appendChild(el("span", "JtZbrAi-histDate", day(m.date)));
				li.appendChild(el("span", "JtZbrAi-histDir JtZbrAi-histDir-" + (m.dir === "out" ? "out" : "in"), this._t(m.dir === "out" ? "histOut" : "histIn")));
				li.appendChild(el("span", "JtZbrAi-histSubj", m.subject || this._t("histNoSubject")));
				ul.appendChild(li);
			}
			sec.appendChild(ul);
		}
		if (a.domain) {
			sec.appendChild(el("div", "JtZbrAi-hint", a.domain.messages
				? this._t("histDomain", { 0: a.domain.name, 1: a.domain.senders, 2: a.domain.messages })
				: this._t("histDomainNone", { 0: a.domain.name })));
		}
		if (total && JtZbrAi.ADDRESS.test(a.address) && !appCtxt.isChildWindow) {
			sec.appendChild(this._searchLink(a.address));
		}
		box.appendChild(sec);
	}
	var foot = el("div", "JtZbrAi-foot");
	foot.appendChild(el("span", "JtZbrAi-disclaimer", this._t("histNote")));
	box.appendChild(foot);
	return box;
};

/* "Search the mailbox" for one address: a normal Zimbra mail search, shown in the message list */
JtZbrAi.prototype._searchLink = function(addr) {
	var a = JtZbrAi.el("a", "JtZbrAi-histSearch", this._t("histSearch"));
	a.href = "#";
	a.onclick = function() {
		try {
			appCtxt.getSearchController().search({ query: "from:\"" + addr + "\" OR to:\"" + addr + "\" OR cc:\"" + addr + "\"",
				searchFor: ZmId.SEARCH_MAIL, userText: true });
		} catch (e) {
			// the search is a convenience; the numbers above stay
		}
		return false;
	};
	return a;
};

/* translation: the target language (changing it translates again) */
JtZbrAi.prototype._translateTarget = function(key, st) {
	var el = JtZbrAi.el, me = this;
	st = st || (this._state[key] = { phase: "idle" });
	var f = st.form = st.form || { target: this._lang() };
	var row = el("div", "JtZbrAi-formRow JtZbrAi-target");
	var l = el("label", "JtZbrAi-field");
	l.appendChild(el("span", null, this._t("translateTo")));
	var s = el("select");
	JtZbrAi.TARGETS.forEach(function(c) {
		var o = el("option", null, me._t("lang_" + c));
		o.value = c;
		if (c === f.target) {
			o.selected = true;
		}
		s.appendChild(o);
	});
	s.onchange = function() {
		f.target = s.value;
		if (st.phase === "done") {
			me._start(key);   // another language: translate again
		}
	};
	l.appendChild(s);
	row.appendChild(l);
	return row;
};

JtZbrAi.prototype._translateBody = function(key, st) {
	var el = JtZbrAi.el, me = this, r = st.result || {};
	var box = el("div", "JtZbrAi-body");
	if (r.subject) {
		box.appendChild(el("div", "JtZbrAi-trSubject", r.subject));
	}
	var text = el("div", "JtZbrAi-trText", r.text || "");
	box.appendChild(text);
	if (r.source) {
		box.appendChild(el("div", "JtZbrAi-muted", this._t("trSource", { 0: r.source })));
	}
	if (r.truncated) {
		box.appendChild(el("div", "JtZbrAi-muted", this._t("trTruncated")));
	}
	if (r.removed) {
		box.appendChild(el("div", "JtZbrAi-muted", this._t("trRemoved", { 0: r.removed })));
	}
	var row = el("div", "JtZbrAi-formRow");
	row.appendChild(this._button("", this._t("btnCopy"), null, function() {
		var v = (r.subject ? r.subject + "\n\n" : "") + (r.text || "");
		var done = function() { st.notice = me._t("copied"); me._refresh(key); };
		if (navigator.clipboard && navigator.clipboard.writeText) {
			navigator.clipboard.writeText(v).then(done, function() {});
		}
	}, "copy"));
	box.appendChild(row);
	box.appendChild(this._foot(r, st.view || {}, "trDisclaimer"));
	return box;
};

/* reply options: tone, language, the user's instruction */
JtZbrAi.prototype._replyForm = function(key, st) {
	var el = JtZbrAi.el, me = this;
	var f = st.form = st.form || this._defaultForm();
	var box = el("div", "JtZbrAi-body JtZbrAi-form");
	var line = el("div", "JtZbrAi-formRow");
	var sel = function(label, name, values) {
		var s = el("select");
		values.forEach(function(v) {
			var o = el("option", null, me._t(v[1]));
			o.value = v[0];
			if (f[name] === v[0]) {
				o.selected = true;
			}
			s.appendChild(o);
		});
		s.onchange = function() { f[name] = s.value; };
		var l = el("label", "JtZbrAi-field");
		l.appendChild(el("span", null, me._t(label)));
		l.appendChild(s);
		line.appendChild(l);
	};
	sel("tone", "tone", [["formal", "tone_formal"], ["friendly", "tone_friendly"], ["concise", "tone_concise"]]);
	sel("replyLang", "replyLang", [["auto", "rl_auto"], ["zh_TW", "rl_zh_TW"], ["en", "rl_en"], ["ja", "rl_ja"]]);
	box.appendChild(line);
	var ta = el("textarea", "JtZbrAi-instr");
	ta.maxLength = 500;
	ta.rows = 2;
	ta.placeholder = this._t("instructionPh");
	ta.value = f.instruction || "";
	ta.oninput = function() { f.instruction = ta.value; };
	var l2 = el("label", "JtZbrAi-field JtZbrAi-fieldWide");
	l2.appendChild(el("span", null, this._t("instruction")));
	l2.appendChild(ta);
	box.appendChild(l2);
	var go = el("div", "JtZbrAi-formRow");
	go.appendChild(this._button("JtZbrAi-btn-main", this._t("btnGenerate"), null, function() {
		f.instruction = ta.value;
		me._start(key);
	}, "ai"));
	box.appendChild(go);
	return box;
};

/* expanded or collapsed, remembered in this browser */
JtZbrAi.REF_KEY = "jtzbrai.replyReference";
JtZbrAi.refOpen = function(set) {
	try {
		if (set !== undefined) {
			window.localStorage.setItem(JtZbrAi.REF_KEY, set ? "1" : "0");
		}
		return window.localStorage.getItem(JtZbrAi.REF_KEY) !== "0";
	} catch (e) {
		return set === undefined ? true : set;
	}
};

/* the AI's translation of the draft into the user's language: shown as text, for reading only (never in the draft) */
JtZbrAi.prototype._referenceBox = function(text) {
	var el = JtZbrAi.el, open = JtZbrAi.refOpen();
	var wrap = el("div", "JtZbrAi-ref");
	var head = el("button", "JtZbrAi-refHead");
	head.type = "button";
	head.title = this._t("replyReferenceTip");
	var ico = el("span", "JtZbrAi-ico");
	head.appendChild(ico);
	head.appendChild(el("span", null, this._t("replyReference")));
	var body = el("div", "JtZbrAi-refText", text);
	var show = function() {
		ico.className = "JtZbrAi-ico JtZbrAi-ico-" + (open ? "collapse" : "expand");
		body.style.display = open ? "" : "none";
		head.setAttribute("aria-expanded", open ? "true" : "false");
	};
	head.onclick = function() {
		open = JtZbrAi.refOpen(!open);
		show();
	};
	show();
	wrap.appendChild(head);
	wrap.appendChild(body);
	return wrap;
};

/* the reply text, editable; then save as a draft (reading view) or put into the mail (compose window) */
JtZbrAi.prototype._replyBody = function(key, st) {
	var el = JtZbrAi.el, me = this, r = st.result || {};
	var box = el("div", "JtZbrAi-body");
	var ta = el("textarea", "JtZbrAi-draft");
	ta.rows = Math.min(18, Math.max(6, String(r.body || "").split("\n").length + 1));
	ta.value = st.edited !== null && st.edited !== undefined ? st.edited : (r.body || "");
	ta.oninput = function() { st.edited = ta.value; };
	box.appendChild(ta);
	if (r.reference) {
		box.appendChild(this._referenceBox(String(r.reference)));
	}
	if (r.removed) {
		box.appendChild(el("div", "JtZbrAi-muted", this._t("replyRemoved", { 0: r.removed })));
	}
	if (r.copiedEarlier) {
		box.appendChild(el("div", "JtZbrAi-note", this._t("replyCopied")));
	}
	if (r.replyTo) {
		box.appendChild(el("div", "JtZbrAi-note", this._t("replyToDiffers", { 0: r.replyTo, 1: r.sender || "?" })));
	}
	if (r.contextLimited) {
		box.appendChild(el("div", "JtZbrAi-muted", this._t("replyContextLimited",
			{ 0: r.contextLimited, 1: this._names(r.contextBecause, r.contextBecauseTotal) })));
	}
	if (JtZbrAi.kind(key) !== "c" && r.to && r.to.length) {
		box.appendChild(el("div", "JtZbrAi-muted", this._t("replyRecipients", { 0: r.to.join(", ") })));
	}
	if (JtZbrAi.kind(key) !== "c" && !r.senderOnly && r.toAll && r.to && r.toAll.length > r.to.length) {
		box.appendChild(el("div", "JtZbrAi-muted", this._t("replyRecipientsAll", { 0: r.toAll.join(", ") })));
	}
	var row = el("div", "JtZbrAi-formRow");
	var rewrite = function(audience) {   // for other recipients: other earlier mail may be used, so a new draft
		return function() {
			st.form = st.form || me._defaultForm();
			st.form.audience = audience;
			me._start(key);
		};
	};
	var notice = function(text) {
		st.notice = text;
		me._refresh(key);
	};
	if (JtZbrAi.kind(key) === "c") {
		row.appendChild(this._button("JtZbrAi-btn-main", this._t("btnInsert"), null, function() {
			var added = JtZbrAi.newRecipients(JtZbrAi.composeRecipients(st.controller), r.readers, appCtxt.getUsername && appCtxt.getUsername());
			if (r.readers && !r.readersCut && added.length) {
				appCtxt.setStatusMsg(me._t("replyNewRecipients", { 0: me._names(added) }), ZmStatusView.LEVEL_WARNING);
				return;
			}
			if (me._insertIntoCompose(st.controller, ta.value)) {
				notice(me._t("inserted"));
			}
		}, "reply"));
	} else {
		var save = function(all) {
			return function() {
				var text = ta.value;
				var onServer = function() {
					me._api({ action: "draft", msgId: JtZbrAi.msgOf(key), body: text, all: all, lang: me._lang() }, function(status, data) {
						if (status === 200 && data && data.draftId) {
							notice(me._t("savedDraft"));
							me._openDraft(data.draftId);
						} else {
							st.notice = null;
							appCtxt.setStatusMsg(me._t("e_" + ((data && data.error) || "internal")), ZmStatusView.LEVEL_WARNING);
						}
					});
				};
				var shown = function(saved) {
					if (saved) {
						notice(me._t("savedDraft"));
					} else {
						appCtxt.setStatusMsg(me._t("draftNotSaved"), ZmStatusView.LEVEL_WARNING);
					}
				};
				if (!me._saveDraftNative(key, text, all, shown, onServer)) {
					onServer();
				}
			};
		};
		row.appendChild(this._button("JtZbrAi-btn-main", this._t("btnSaveDraft"), this._t("btnSaveDraftTip"), save(false), "reply"));
		if (r.senderOnly) {
			row.appendChild(this._button("", this._t("btnForAll"), this._t("btnForAllTip"), rewrite(""), "again"));
		} else {
			row.appendChild(this._button("", this._t("btnSaveDraftAll"), this._t("btnSaveDraftAllTip"), save(true), "reply"));
			if (r.senderOnlyHelps) {
				row.appendChild(this._button("", this._t("btnSenderOnly"), this._t("btnSenderOnlyTip"), rewrite("sender"), "again"));
			}
		}
	}
	row.appendChild(this._button("", this._t("btnCopy"), null, function() {
		ta.focus();
		ta.select();
		try {
			if (document.execCommand("copy")) {
				notice(me._t("copied"));
			}
		} catch (e) {
			// selected: the user can copy it
		}
	}, "copy"));
	box.appendChild(row);
	box.appendChild(this._foot(r, st.view || {}, "replyDisclaimer"));
	return box;
};
