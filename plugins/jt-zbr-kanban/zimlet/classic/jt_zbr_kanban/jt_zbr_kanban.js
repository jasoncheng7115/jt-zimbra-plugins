/*
 * jt-zbr-kanban - Classic UI zimlet: a "Kanban" tab (board + Gantt chart) over the user's native Zimbra Tasks.
 *
 * Data and rules live in the shared core (kanban_core.js, global JtKanban); this file and the other
 * jt_zbr_kanban_*.js files are only the Classic user interface.
 *   jt_zbr_kanban.js           handler, tab, toolbar, loading, change notifications, helpers
 *   jt_zbr_kanban_board.js     board, cards, drag and drop, quick add
 *   jt_zbr_kanban_panel.js     side panel (auto-save, progress log, attachments, delete)
 *   jt_zbr_kanban_gantt.js     Gantt chart
 *   jt_zbr_kanban_settings.js  settings dialog (stored as a zimlet user property)
 *
 * Task content can come from other people (shared lists): it is only ever put in the page as text
 * (createTextNode / textContent), never as HTML.
 * ES3 only: Zimbra compiles Classic zimlet scripts with an old JavaScript parser.
 *
 * Used by the Modern build (zimlet/build.py packs these scripts into the Modern zimlet with a small shim that stubs
 * ZmZimletBase, appCtxt, AjxCallback and Dwt basics only): it wraps the methods below, so keep their names and
 * signatures (or leave a compatible alias) and prefer JtKb.* helpers over other Zimbra globals:
 *   _foldBar, _render, _renderBoard, _setView, _isCollapsed, _collapseButton, _pressMove, _beginDrag, _endDragUi, _gLeftW,
 *   _gOnNameEdge, _renderGantt, _showHover, _applyTheme, _startNoOp, _send, _isDarkSkin
 */

function jt_zbr_kanban_HandlerObject() {
}
jt_zbr_kanban_HandlerObject.prototype = new ZmZimletBase();
jt_zbr_kanban_HandlerObject.prototype.constructor = jt_zbr_kanban_HandlerObject;

var JtKb = jt_zbr_kanban_HandlerObject;

JtKb.VERSION = "__VERSION__";   // set by build.py
JtKb.SOURCE_URL = "https://github.com/jasoncheng7115/jt-zimbra-plugins/tree/main/plugins/jt-zbr-kanban";
JtKb.REFRESH_DELAY_MS = 1000;   // change notifications are merged for this long before reloading
JtKb.NOOP_MS = 30000;           // while the tab is shown: ask the server for pending notifications this often
JtKb.PREF_KEY = "prefs";
JtKb.COL_W_MIN = 200;
JtKb.COL_W_MAX = 600;
JtKb.COL_W_DEFAULT = 284;
JtKb.DONE_ID = "done";
JtKb.DEFAULT_PREFS = {
	order: [], hidden: [], enterStatus: {}, doneDays: 14, doneCollapsed: false,
	ganttScale: "week", ganttGroup: "list", ganttShowDone: false,
	dragEnabled: true,  // toolbar "Allow dragging": off = no card drags on the board, no date drags in the Gantt chart
	collapsedDefault: [],    // lists that start collapsed (Settings "Expanded by default" off); the done column: doneCollapsed
	tagCollapsedDefault: [], // the same for the Tags view (tag ids, "__none")
	tagOrder: [], tagHidden: [],   // Tags view column order / hidden tags
	doneHidden: false,       // the done column is not shown (its place: "done" in order)
	ganttLabels: true,       // text (subject + dates) to the right of Gantt bars / diamonds
	ganttNameWidth: 0,       // Gantt task-name column width in px (0 = default)
	view: "board",           // last view: board | gantt | tags
	colWidthMode: "fixed",   // board / Tags view column width: fixed (colWidth px) | fit (share the screen width)
	colWidth: 284,           // px, JtKb.COL_W_MIN..JtKb.COL_W_MAX
	progressStyle: "barNumber",  // percent complete on cards / Gantt: barNumber | bar | color | none
	cardTags: true,          // what a card shows (board and Tags view): tags,
	cardLocation: true,      // location,
	cardProgress: true,      // progress (percent in the style above, and the newest progress entry); missing = shown
	ganttTree: true,    // Gantt "group by list": nested lists as a tree (false = flat)
	ganttCollapsed: [], // collapsed Gantt groups (list ids, "owner:<zid>", "~none" = no dates)
	ganttRange: { preset: "current" }   // Gantt period: { preset: current|week|nextWeek|month|nextMonth|quarter|nextQuarter|year|all } or { from, to }
};
JtKb.PROGRESS_STYLES = ["barNumber", "bar", "color", "none"];

/* percent shown for a card (completed = 100) */
JtKb.pctOf = function(card) {
	return card.status === "COMP" ? 100 : Math.max(0, Math.min(100, +card.percent || 0));
};

/* thin progress bar element (role progressbar, title "NN%") */
JtKb.progressBar = function(pct, cls) {
	var b = JtKb.el("div", "JtKb-pbar" + (cls ? " " + cls : ""));
	b.setAttribute("role", "progressbar");
	b.setAttribute("aria-valuemin", "0");
	b.setAttribute("aria-valuemax", "100");
	b.setAttribute("aria-valuenow", String(pct));
	b.title = pct + "%";
	var f = JtKb.add(b, JtKb.el("div", "JtKb-pbarFill"));
	f.style.width = pct + "%";
	return b;
};

/* colour level of a percent chip in the "color" style */
JtKb.pctLevel = function(pct) {
	return pct >= 100 ? "full" : pct >= 70 ? "high" : pct >= 30 ? "mid" : "low";
};

/* ---------- small DOM and text helpers (data is only ever added as text) ---------- */

JtKb.el = function(tag, cls, text) {
	var e = document.createElement(tag);
	if (cls) {
		e.className = cls;
	}
	if (text !== null && text !== undefined) {
		e.appendChild(document.createTextNode(String(text)));
	}
	return e;
};

JtKb.add = function(parent, child) {
	parent.appendChild(child);
	return child;
};

JtKb.clear = function(e) {
	while (e && e.firstChild) {
		e.removeChild(e.firstChild);
	}
};

JtKb.setText = function(e, text) {
	JtKb.clear(e);
	e.appendChild(document.createTextNode(text === null || text === undefined ? "" : String(text)));
};

JtKb.hasClass = function(e, c) {
	return !!(e && e.className && (" " + e.className + " ").indexOf(" " + c + " ") >= 0);
};

JtKb.toggleClass = function(e, c, on) {
	if (!e) {
		return;
	}
	var has = JtKb.hasClass(e, c);
	if (on && !has) {
		e.className = (e.className ? e.className + " " : "") + c;
	} else if (!on && has) {
		e.className = JtKb.trim((" " + e.className + " ").replace(" " + c + " ", " "));
	}
};

/*
 * Whitespace trim in linear time. Task text comes from other people (shared lists): regular expressions such as
 * /^\s+|\s+$/ take quadratic time on long runs of whitespace and could freeze the page.
 */
JtKb.isSpace = function(c) {
	return c <= 32 || c === 0xa0 || c === 0x1680 || (c >= 0x2000 && c <= 0x200a) || c === 0x2028 || c === 0x2029 ||
		c === 0x202f || c === 0x205f || c === 0x3000 || c === 0xfeff;
};

JtKb.trim = function(s) {
	s = s === null || s === undefined ? "" : String(s);
	var a = 0, b = s.length, sp = JtKb.isSpace;
	while (a < b && sp(s.charCodeAt(a))) {
		a++;
	}
	while (b > a && sp(s.charCodeAt(b - 1))) {
		b--;
	}
	return a === 0 && b === s.length ? s : s.substring(a, b);
};

JtKb.closest = function(e, cls, stop) {
	while (e && e !== stop && e.nodeType === 1) {
		if (JtKb.hasClass(e, cls)) {
			return e;
		}
		e = e.parentNode;
	}
	return null;
};

/* Keeps text selection possible inside el: mousedown, selectstart and contextmenu stop bubbling here, so its text can
   be selected and copied (mouse or right-click menu). Listeners on the way down (capture) still run.
   Needed in the Classic web client, which blocks text selection outside input fields (the zimlet's view cancels
   mousedown, the page cancels selectstart and the browser's context menu). build.py compiles this script into the
   Modern zimlet as well and the panel calls it there too; the Modern client does not block selection, so there it is
   not needed and only stops these three events from bubbling out of el. */
JtKb.allowSelect = function(el) {
	var keep = function(ev) {
		ev = ev || window.event;
		if (ev.stopPropagation) {
			ev.stopPropagation();
		} else {
			ev.cancelBubble = true;
		}
	};
	el.addEventListener("mousedown", keep, false);
	el.addEventListener("selectstart", keep, false);
	el.addEventListener("contextmenu", keep, false);
};

JtKb.indexOf = function(arr, v) {
	for (var i = 0; arr && i < arr.length; i++) {
		if (arr[i] === v) {
			return i;
		}
	}
	return -1;
};

JtKb.copy = function(o) {
	return o ? JSON.parse(JSON.stringify(o)) : o;
};

JtKb.pad = function(n) {
	return (n < 10 ? "0" : "") + n;
};

/* YYYY-MM-DD of a Date, read in UTC fields */
JtKb.ymd = function(d) {
	return d.getUTCFullYear() + "-" + JtKb.pad(d.getUTCMonth() + 1) + "-" + JtKb.pad(d.getUTCDate());
};

/* Date (UTC midnight) of a YYYY-MM-DD string */
JtKb.parseYmd = function(s) {
	var m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(s || "");
	return m ? new Date(Date.UTC(+m[1], +m[2] - 1, +m[3])) : null;
};

JtKb.addDays = function(s, n) {
	var d = JtKb.parseYmd(s);
	return d ? JtKb.ymd(new Date(d.getTime() + n * 86400000)) : s;
};

/* minutes east of UTC in the user's Zimbra time zone preference at utcMs (dates are all-day) */
JtKb.tzOffset = function(utcMs) {
	try {
		var tz = appCtxt.get(ZmSetting.DEFAULT_TIMEZONE);
		if (tz && window.AjxTimezone && AjxTimezone.getOffset) {
			var off = AjxTimezone.getOffset(AjxTimezone.getClientId(tz), new Date(utcMs));
			if (typeof off === "number" && !isNaN(off)) {
				return off;
			}
		}
	} catch (e) {
		// fall back to the browser's time zone
	}
	return -new Date(utcMs).getTimezoneOffset();
};

/* "today" (YYYY-MM-DD) in the user's Zimbra time zone */
JtKb.today = function() {
	return JtKanban.todayIn(JtKb.tzOffset);
};

/*
 * Characters outside the Basic Multilingual Plane (most emoji such as U+1F534) break Zimbra's save of folder names
 * ("system failure"); the fields listed here are checked before anything is sent. BMP symbols are fine.
 */
JtKb.ASTRAL_BLOCKED = { subject: false, location: false, notes: false, folderName: true };   // CT 249 test: only folder (list) names fail

JtKb.hasAstral = function(s) {
	s = String(s || "");
	for (var i = 0; i < s.length; i++) {
		var c = s.charCodeAt(i);
		if (c >= 0xd800 && c <= 0xdbff) {
			return true;
		}
	}
	return false;
};

/* ---------- strings ---------- */

JtKb.prototype._m = function(key) {
	var s = this.getMessage(key);
	return (s === undefined || s === null || /^\?\?\?/.test(String(s))) ? key : s;
};

/* message with {0}, {1} ... (no AjxMessageFormat: it treats quotes specially) */
JtKb.prototype._f = function(key, args) {
	var s = this._m(key);
	return s.replace(/\{(\d+)\}/g, function(all, n) {
		var v = args[+n];
		return v === undefined || v === null ? "" : String(v);
	});
};

/* message with a count: "<key>_one" when n is 1 (English needs it; zh_TW / ja carry the same keys) */
JtKb.prototype._fn = function(key, n, args) {
	return this._f(n === 1 ? key + "_one" : key, args || [n]);
};

/* ---------- lifecycle ---------- */

JtKb.prototype.init = function() {
	if (appCtxt.isChildWindow || typeof JtKanban === "undefined") {
		return;
	}
	JtKb.instance = this;
	this._prefs = this._loadPrefs();
	this._view = this._prefs.view || "board";
	this._collapsedNow = {};
	this._query = "";
	this._quick = "all";
	this._data = { columns: [], cards: [], doneCards: [], tags: [] };
	this._tagFilter = "";
	this._appName = this.createApp(this._m("tabLabel"), "JtKb-tabIcon", this._m("tabTooltip"));
	this._hideLeftNav();
	if (window.JtZbrTabs) { window.JtZbrTabs.start(); }   // tabs without room go into a menu (jt_tabs.js)
	try {
		this._hookNotify();
	} catch (e) {
		this._notifyHooked = false;
	}
	if (JtKb.isFullUrl(window.location.search) && !JtKb.isFramed()) {
		this._startFull();
	}
};

/* The board needs the full width: hide Zimbra's left column for this tab only (same as jt-zbr-pmg). */
JtKb.prototype._hideLeftNav = function() {
	var app = appCtxt.getApp(this._appName);
	var ctlr = app && app.getController();
	if (!ctlr || ctlr._jtKbHooked) {
		return;
	}
	ctlr._jtKbHooked = true;
	var origGetView = ctlr.getView;
	ctlr.getView = function() {
		var isNew = !this._view;
		var view = origGetView.apply(this, arguments);
		if (isNew) {
			appCtxt.getAppViewMgr().setHiddenComponents(this.getDefaultViewType(), ZmAppViewMgr.LEFT_NAV, true);
		}
		return view;
	};
};

JtKb.prototype.appLaunch = function(appName) {
	if (appName !== this._appName) {
		return;
	}
	this._active = true;
	this._collapsedNow = {};   // columns open as set in Settings each time the board is entered
	if (!this._rendered) {
		this._render();
	}
	this._applyFull();
	this._startNoOp();
	this.refresh();
};

/*
 * Zimbra Classic only gets change notifications with the responses to its own requests and with its mail polling
 * (every few minutes unless instant notification is on). While the board is shown and the user is around, send a
 * NoOp now and then so changes made elsewhere (other clients, MCP, shared-list owners) arrive; postNotify then
 * reloads the board. No NoOp while the browser tab is hidden or after IDLE_MS without mouse or keyboard input, so an
 * unattended board does not keep the session alive.
 */
JtKb.IDLE_MS = 600000;

JtKb.prototype._startNoOp = function() {
	var me = this, ctlr = appCtxt.getAppController();
	window.clearInterval(this._noopTimer);
	if (!ctlr || typeof ctlr.sendNoOp !== "function") {
		return;
	}
	var noop = function() {
		if (!ctlr._pollInstantNotifications) {   // instant notification keeps a request open anyway
			try {
				ctlr.sendNoOp();
			} catch (e) {
				// next time
			}
		}
	};
	if (!this._inputHooked) {
		this._inputHooked = true;
		this._lastInput = new Date().getTime();
		var seen = function() {
			var idle = new Date().getTime() - me._lastInput > JtKb.IDLE_MS;
			me._lastInput = new Date().getTime();
			if (idle && me._active && !document.hidden) {
				noop();   // back after a break: catch up at once
			}
		};
		document.addEventListener("mousemove", seen, true);
		document.addEventListener("keydown", seen, true);
		document.addEventListener("click", seen, true);
		document.addEventListener("visibilitychange", function() {
			if (!document.hidden && me._active) {
				me._lastInput = new Date().getTime();
				noop();
			}
		}, false);
	}
	this._noopTimer = window.setInterval(function() {
		if (!me._active) {
			window.clearInterval(me._noopTimer);
			return;
		}
		if (document.hidden || new Date().getTime() - me._lastInput > JtKb.IDLE_MS) {
			return;   // paused: resumes on input or when the tab is visible again
		}
		noop();
	}, JtKb.NOOP_MS);
};

JtKb.prototype.appActive = function(appName, active) {
	if (appName !== this._appName) {
		return;
	}
	this._active = !!active;
	this._applyFull();   // full window: Zimbra's header only while another tab is shown
	if (!active) {
		window.clearInterval(this._noopTimer);
		if (this._hideHover) {
			this._hideHover();   // left by a shortcut or Back while pointing at a card: no card or dimming on return
		}
	}
	if (active && this._rendered) {
		this._collapsedNow = {};
		this._renderView();
		this._startNoOp();
		this._checkDay();
		this._applyTheme();
		if (this._stale) {
			this._scheduleRefresh(50);
		}
	}
};

/*
 * ---------- "Open in new window": the board alone in a window of its own ----------
 * The toolbar button opens this web client again in a new window, with the marker below in the address (same session
 * cookie: no new sign-in). There the zimlet switches to the Kanban tab and, while the board is shown, hides Zimbra's
 * header rows (logo, search, user menu, app tabs) so the board and its own toolbar fill the window; a toolbar button
 * shows them again. The marker comes from the address bar and is not trusted: only this exact parameter counts, and it
 * only chooses the tab and hides the header - nothing else is read from the address. Not inside a frame of another
 * page (the header stays there).
 */
JtKb.FULL_PARAM = "jt_zbr_kanban=full";
JtKb.FULL_WINDOW = "jt_zbr_kanban_full";   // window name: a second click brings the same window to the front

JtKb.isFullUrl = function(search) {
	var parts = String(search || "").replace(/^\?/, "").split("&");
	for (var i = 0; i < parts.length; i++) {
		if (parts[i] === JtKb.FULL_PARAM) {
			return true;
		}
	}
	return false;
};

/* size of the new window: the whole screen */
JtKb.fullFeatures = function() {
	var s = window.screen || {};
	return "left=" + (s.availLeft || 0) + ",top=" + (s.availTop || 0) + ",width=" + (s.availWidth || 1280) +
		",height=" + (s.availHeight || 800) + ",resizable=yes,scrollbars=yes";
};

/* address of the full window: this web client (Classic) with the marker */
JtKb.prototype._fullUrl = function() {
	var l = window.location;
	return l.protocol + "//" + l.host + l.pathname + "?client=advanced&" + JtKb.FULL_PARAM;
};

JtKb.prototype._fullWindowClick = function() {
	if (this._full) {
		this._fullChrome = !this._fullChrome;
		this._applyFull();
	} else {
		this._openFullWindow();
	}
};

/* open the full window, or bring the one already open to the front */
JtKb.prototype._openFullWindow = function() {
	var w = this._fullWin, url = this._fullUrl();
	if (!w || w.closed) {
		try {
			w = window.open("", JtKb.FULL_WINDOW, JtKb.fullFeatures());   // finds the window if it is open
		} catch (e) {
			w = null;
		}
		if (!w) {
			this._toast(this._m("fullWindowBlocked"), { error: true });
			return;
		}
		this._fullWin = w;
	}
	// every time: a window that is no longer the board (navigated elsewhere, another site, a new blank one) loads it again
	if (!JtKb.isFullWindowAt(w, url)) {
		w = this._fullWin = JtKb.loadFullWindow(w, url);
		if (!w) {
			this._toast(this._m("fullWindowBlocked"), { error: true });
			return;
		}
	}
	try {
		w.focus();
	} catch (e3) {
		// focus refused by the browser
	}
};

/*
 * load the board in window w; returns the window that shows it. A page of another origin in w (e.g. a blank page
 * opened from the address bar) may refuse to be navigated from here (Modern client: the zimlet runs in a sandbox
 * frame): then that window is closed and a new one opened under the same name.
 */
JtKb.loadFullWindow = function(w, url) {
	var n = null;
	try {
		w.opener = null;   // the new client does not reach back into this window
	} catch (e) {
		// not allowed: no matter
	}
	try {
		w.location.href = url;
		return w;
	} catch (e2) {
		// not allowed to navigate it
	}
	try {
		w.close();
	} catch (e3) {
		// not allowed: the name lookup below may find it again
	}
	try {
		n = window.open("", JtKb.FULL_WINDOW, JtKb.fullFeatures());
		if (n && n !== w) {
			n.opener = null;
			n.location.href = url;
			return n;
		}
	} catch (e4) {
		// still not allowed
	}
	return null;
};

/* does window w show the full board at url (same origin, same page, the marker)? Unreadable (another site): no */
JtKb.isFullWindowAt = function(w, url) {
	try {
		var l = w.location, base = String(url).split("?")[0];
		return l.protocol + "//" + l.host + l.pathname === base && JtKb.isFullUrl(l.search);
	} catch (e) {
		return false;
	}
};

/* this page is shown inside a frame of another page: no full window mode there (the header stays) */
JtKb.isFramed = function() {
	try {
		return window.top !== window.self;
	} catch (e) {
		return true;
	}
};

/* this page is the full window (init: the address carries the marker) */
JtKb.prototype._startFull = function() {
	var me = this;
	this._full = true;
	this._fullChrome = false;   // Zimbra's header hidden while the board is shown
	try {
		window.opener = null;   // a client of its own: Zimbra code here must not use the window that opened it
	} catch (e) {
		// read-only in this browser: no matter
	}
	window.setTimeout(function() {
		var c = appCtxt.getAppController();
		if (c && c.activateApp) {
			c.activateApp(me._appName);
		}
	}, 0);
};

/* full window: hide Zimbra's header while the board is shown (and not shown on request); Zimbra lays out again */
JtKb.prototype._applyFull = function() {
	var html = document.documentElement, hide = !!(this._full && this._active && !this._fullChrome);
	if (this._full && hide !== JtKb.hasClass(html, "JtKb-fullwin")) {
		JtKb.toggleClass(html, "JtKb-fullwin", hide);
		var avm = appCtxt.getAppViewMgr && appCtxt.getAppViewMgr();
		if (avm && avm.fitAll) {
			avm.fitAll();
		}
		this._fitBar();
	}
	this._fillFullBtn();
};

/* the toolbar button: "Open in new window" (icon); in the full window "Show Zimbra" / "Board only" (icon and text) */
JtKb.prototype._fillFullBtn = function() {
	var b = this._fullBtn;
	if (!b) {
		return;
	}
	var key = !this._full ? "fullWindowOpen" : this._fullChrome ? "fullWindowHide" : "fullWindowShow";
	var icon = !this._full ? "JtKb-i-newWindow" : this._fullChrome ? "JtKb-i-fullEnter" : "JtKb-i-fullExit";
	JtKb.clear(b);
	JtKb.add(b, JtKb.el("span", "JtKb-ico " + icon));
	if (this._full || this._folded) {
		JtKb.add(b, JtKb.el("span", "JtKb-btnText", this._m(key)));
	}
	b.className = "JtKb-btn JtKb-fullBtn" + (this._full || this._folded ? " JtKb-btnIcon" : " JtKb-iconOnly");
	b.title = this._m(key + "Tip");
	b.setAttribute("aria-label", this._m(key));
	b.setAttribute("data-full", !this._full ? "open" : this._fullChrome ? "hide" : "show");
	// full window: first in the toolbar, so a narrow window (toolbar cut off at the right) still has the way back
	if (this._full && b.parentNode && b.parentNode.firstChild !== b) {
		b.parentNode.insertBefore(b, b.parentNode.firstChild);
	}
};

/*
 * Zimbra calls this for every server notification (task created, changed, moved, deleted - also new mail).
 * Only the name arrives, no data: while the tab is open, reload after a short pause (several notifications in a
 * row give one reload); otherwise remember to reload when the tab is shown again.
 */
JtKb.prototype.runAppFunction = function(funcName) {
	if (funcName === "runRefresh") {
		// Zimbra's own refresh button (top right) calls runRefresh on every app and zimlet: reload the board (or
		// Gantt chart) only while this tab is the one shown; Zimbra's normal refresh runs anyway
		if (this._rendered && this._active) {
			this.refresh();
		}
		return;
	}
	if (funcName !== "postNotify" || !this._rendered || this._noAutoRefresh) {
		return;
	}
	if (this._notifyHooked) {
		if (!this._notifyRelevant) {
			return;   // e.g. new mail: nothing on the board changed
		}
		this._notifyRelevant = false;
	}
	if (!this._active) {
		this._stale = true;
		return;
	}
	// coalesce: one reload for a burst, and a minimum gap between reloads (longer when the notifications cannot be
	// told apart, so a mail flood does not drive reloads)
	if (this._refreshTimer && this._notifyPending) {
		return;
	}
	var gap = this._notifyHooked ? JtKb.NOTIFY_GAP_MS : JtKb.NOTIFY_THROTTLE_MS;
	var since = new Date().getTime() - (this._lastNotifyReload || 0);
	this._notifyPending = true;
	this._scheduleRefresh(Math.max(JtKb.REFRESH_DELAY_MS, gap - since));
};

JtKb.NOTIFY_GAP_MS = 3000;
JtKb.NOTIFY_THROTTLE_MS = 10000;

/*
 * See which notifications concern the board: wrap the request manager's notification handler (it gets the full
 * notify block, the zimlet hook only gets the name). Without it (other Zimbra version) postNotify is throttled.
 */
JtKb.prototype._hookNotify = function() {
	var me = this, rm = appCtxt.getRequestMgr && appCtxt.getRequestMgr();
	if (!rm || typeof rm._notifyHandler !== "function") {
		return;
	}
	if (!rm._jtKbOrigNotify) {
		rm._jtKbOrigNotify = rm._notifyHandler;
		rm._notifyHandler = function(notify) {
			try {
				if (JtKb.instance && JtKb.instance._isBoardNotify(notify)) {
					JtKb.instance._notifyRelevant = true;
				}
			} catch (e) {
				// never break Zimbra's own handling
			}
			return rm._jtKbOrigNotify.apply(this, arguments);
		};
	}
	this._notifyHooked = true;
};

JtKb.listOf = function(x) {
	return !x ? [] : (x instanceof Array ? x : [x]);
};

/* does a notify block touch tasks, task lists or anything on the board? */
JtKb.prototype._isBoardNotify = function(notify) {
	if (!notify) {
		return false;
	}
	var kinds = [notify.created, notify.modified], i, k, j, list, f;
	var colIds = {}, cols = this._data.columns;
	for (i = 0; i < cols.length; i++) {
		colIds[String(cols[i].id)] = true;
		if (cols[i].owner && cols[i].owner.zid) {
			colIds["zid:" + cols[i].owner.zid] = true;
		}
	}
	for (k = 0; k < kinds.length; k++) {
		if (!kinds[k]) {
			continue;
		}
		if (JtKb.listOf(kinds[k].task).length) {
			return true;
		}
		var folders = JtKb.listOf(kinds[k].folder).concat(JtKb.listOf(kinds[k].link));
		for (j = 0; j < folders.length; j++) {
			f = folders[j] || {};
			var fid = String(f.id || "");
			if (f.view === "task" || colIds[fid] || (fid.indexOf(":") > 0 && colIds["zid:" + fid.substring(0, fid.indexOf(":"))])) {
				return true;
			}
		}
	}
	if (notify.deleted && notify.deleted.id) {
		list = String(notify.deleted.id).split(",");
		for (i = 0; i < list.length; i++) {
			if (colIds[list[i]] || this._cardById(list[i])) {
				return true;
			}
		}
	}
	return false;
};

JtKb.prototype._scheduleRefresh = function(ms) {
	var me = this;
	window.clearTimeout(this._refreshTimer);
	this._refreshTimer = window.setTimeout(function() {
		me._refreshTimer = null;
		me._notifyPending = false;
		me._lastNotifyReload = new Date().getTime();
		me.refresh(true);
	}, ms);
};

/* ---------- SOAP ---------- */

/* send(requestName, body, callback) for the core: callback(err, response) with the inner response object. */
JtKb.prototype._send = function(name, body, cb) {
	body = body || {};
	if (!body._jsns) {
		body._jsns = name === "GetShareInfoRequest" ? "urn:zimbraAccount" : name === "BatchRequest" ? "urn:zimbra" : "urn:zimbraMail";
	}
	var jsonObj = {};
	jsonObj[name] = body;
	var respName = name.replace(/Request$/, "Response");
	var done = false;
	var finish = function(err, resp) {
		if (!done) {
			done = true;
			cb(err, resp);
		}
	};
	try {
		appCtxt.getAppController().sendRequest({
			jsonObj: jsonObj,
			asyncMode: true,
			noBusyOverlay: true,
			callback: new AjxCallback(this, function(result) {
				var r;
				try {
					r = result.getResponse();
				} catch (ex) {
					finish({ code: ex.code || "service.FAILURE", message: ex.msg || String(ex) });
					return;
				}
				finish(null, r && r[respName] !== undefined ? r[respName] : r);
			}),
			errorCallback: new AjxCallback(this, function(ex) {
				var code = (ex && ex.code) || "service.FAILURE";
				if (code === ZmCsfeException.SVC_AUTH_EXPIRED || code === ZmCsfeException.SVC_AUTH_REQUIRED) {
					return false;   // let Zimbra show its own sign-in prompt
				}
				finish({ code: code, message: (ex && ex.msg) || "" });
				return true;
			})
		});
	} catch (e) {
		finish({ code: "service.FAILURE", message: String(e && e.message || e) });
	}
};

JtKb.prototype._getApi = function() {
	if (!this._api) {
		var me = this;
		this._api = new JtKanban.Api(function(name, body, cb) {
			me._send(name, body, cb);
		}, { tzOffset: JtKb.tzOffset });
	}
	return this._api;
};

/* ---------- preferences (zimlet user property "prefs", JSON) ---------- */

JtKb.prototype._loadPrefs = function() {
	var p = JtKb.copy(JtKb.DEFAULT_PREFS), raw = null, saved = null;
	try {
		raw = this.getUserProperty(JtKb.PREF_KEY);
		saved = raw ? JSON.parse(raw) : null;
		if (saved && typeof saved === "object") {
			for (var k in p) {
				if (p.hasOwnProperty(k) && saved.hasOwnProperty(k) && saved[k] !== null) {
					p[k] = saved[k];
				}
			}
		}
	} catch (e) {
		// broken value: defaults
	}
	if (!(p.order instanceof Array)) { p.order = []; }
	if (!(p.hidden instanceof Array)) { p.hidden = []; }
	// earlier versions stored the collapsed columns themselves: they become the "start collapsed" setting (once)
	if (saved && saved.collapsed instanceof Array && !saved.hasOwnProperty("collapsedDefault")) { p.collapsedDefault = saved.collapsed; }
	var arrays = ["collapsedDefault", "tagCollapsedDefault", "tagOrder", "tagHidden"];
	for (var ai = 0; ai < arrays.length; ai++) {
		if (!(p[arrays[ai]] instanceof Array)) { p[arrays[ai]] = []; }
	}
	if (JtKb.indexOf(["board", "gantt", "tags"], p.view) < 0) { p.view = "board"; }
	if (!(p.ganttCollapsed instanceof Array)) { p.ganttCollapsed = []; }
	p.ganttTree = p.ganttTree !== false;
	if (!p.ganttRange || typeof p.ganttRange !== "object") { p.ganttRange = { preset: "current" }; }
	// presets of 0.1.2 that are gone: "next 3 months" is close to the new default "current"
	if (p.ganttRange.preset === "next3m") { p.ganttRange = { preset: "current" }; }
	if (saved && !saved.hasOwnProperty("progressStyle") && saved.hasOwnProperty("showProgress")) {
		p.progressStyle = saved.showProgress === false ? "none" : "barNumber";   // earlier test builds
	}
	if (JtKb.indexOf(JtKb.PROGRESS_STYLES, p.progressStyle) < 0) { p.progressStyle = "barNumber"; }
	if (!p.enterStatus || typeof p.enterStatus !== "object") { p.enterStatus = {}; }
	p.doneDays = Math.max(1, Math.min(365, parseInt(p.doneDays, 10) || 14));
	if (p.colWidthMode !== "fit") { p.colWidthMode = "fixed"; }
	p.colWidth = Math.max(JtKb.COL_W_MIN, Math.min(JtKb.COL_W_MAX, parseInt(p.colWidth, 10) || JtKb.COL_W_DEFAULT));
	if (JtKb.indexOf(["day", "week", "month"], p.ganttScale) < 0) { p.ganttScale = "week"; }
	if (JtKb.indexOf(["list", "priority", "none"], p.ganttGroup) < 0) { p.ganttGroup = "list"; }
	p.dragEnabled = p.dragEnabled !== false;
	// settings stored by a version without these: shown, as before
	p.cardTags = p.cardTags !== false;
	p.cardLocation = p.cardLocation !== false;
	p.cardProgress = p.cardProgress !== false;
	return p;
};

JtKb.prototype._savePrefs = function(cb) {
	var me = this;
	this.setUserProperty(JtKb.PREF_KEY, JSON.stringify(this._prefs), true, new AjxCallback(this, function() {
		if (cb) {
			cb.call(me);
		}
	}));
};

/* ---------- theme: follows the Zimbra skin (light or dark content area) ---------- */

JtKb.prototype._isDarkSkin = function() {
	var el = this._root && this._root.parentNode;
	for (; el && el.nodeType === 1; el = el.parentNode) {
		var bg = window.getComputedStyle(el).backgroundColor || "";
		var m = bg.match(/rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([\d.]+))?\)/);
		if (m && (m[4] === undefined || parseFloat(m[4]) >= 0.5)) {
			return (0.2126 * m[1] + 0.7152 * m[2] + 0.0722 * m[3]) / 255 < 0.5;
		}
	}
	return false;
};

/* ---------- accent colour: taken from the Zimbra skin (header colour), made readable ---------- */

JtKb.FALLBACK_ACCENT = [26, 102, 194];

JtKb.parseRgb = function(str) {
	var m = /rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([\d.]+))?\)/.exec(String(str || ""));
	if (!m || (m[4] !== undefined && parseFloat(m[4]) < 0.5)) {
		return null;
	}
	return [+m[1], +m[2], +m[3]];
};

JtKb.lum = function(c) {
	var a = [];
	for (var i = 0; i < 3; i++) {
		var v = c[i] / 255;
		a.push(v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4));
	}
	return 0.2126 * a[0] + 0.7152 * a[1] + 0.0722 * a[2];
};

JtKb.contrast = function(a, b) {
	var x = JtKb.lum(a), y = JtKb.lum(b);
	return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05);
};

/* t = 0 -> a, t = 1 -> b */
JtKb.mix = function(a, b, t) {
	return [Math.round(a[0] + (b[0] - a[0]) * t), Math.round(a[1] + (b[1] - a[1]) * t), Math.round(a[2] + (b[2] - a[2]) * t)];
};

JtKb.rgbStr = function(c) {
	return "rgb(" + c[0] + ", " + c[1] + ", " + c[2] + ")";
};

/* the skin's own colour: the header band (every Classic skin colours it), else null */
JtKb.skinColor = function() {
	var el = document.getElementById("skin_spacing_top_row") || document.getElementById("skin_container_logo");
	for (var i = 0; el && el.nodeType === 1 && i < 6; i++, el = el.parentNode) {
		var cs = window.getComputedStyle(el);
		var c = JtKb.parseRgb(cs.backgroundColor) || JtKb.parseRgb((cs.backgroundImage || "").replace(/^[^(]*\(/, ""));
		if (c) {
			return c;
		}
	}
	return null;
};

/*
 * Accent tokens from the skin colour: the accent is darkened (light theme) or lightened (dark theme) until it
 * reaches 4.5:1 against the page surface, the text on accent buttons is white or near-black, whichever reads better.
 * Status colours (overdue, today ...) stay fixed.
 */
JtKb.accentTokens = function(base, dark) {
	var surface = dark ? [34, 39, 46] : [255, 255, 255];
	var toward = dark ? [255, 255, 255] : [0, 0, 0];
	var acc = base || JtKb.FALLBACK_ACCENT, n = 0;
	while (JtKb.contrast(acc, surface) < 4.5 && n++ < 40) {
		acc = JtKb.mix(acc, toward, 0.06);
	}
	var white = [255, 255, 255], ink = [13, 17, 23];
	var on = JtKb.contrast(white, acc) >= JtKb.contrast(ink, acc) ? white : ink;
	return { accent: acc, onAccent: on, accentBg: JtKb.mix(surface, acc, dark ? 0.28 : 0.12) };
};

JtKb.prototype._applyAccent = function(dark) {
	var t = JtKb.accentTokens(JtKb.skinColor(), dark);
	this._accent = t;
	var els = [this._root, this._bar];
	for (var i = 0; i < els.length; i++) {
		if (els[i] && els[i].style && els[i].style.setProperty) {
			els[i].style.setProperty("--kb-accent", JtKb.rgbStr(t.accent));
			els[i].style.setProperty("--kb-on-accent", JtKb.rgbStr(t.onAccent));
			els[i].style.setProperty("--kb-accent-bg", JtKb.rgbStr(t.accentBg));
			els[i].style.setProperty("--kb-prog", JtKb.rgbStr(t.accent));
		}
	}
};

/* theme: "auto" (follow the skin), "light" or "dark" */
JtKb.prototype._applyTheme = function(theme) {
	if (theme) {
		this._theme = theme;
	}
	if (!this._root) {
		return;
	}
	var t = this._theme || "auto";
	var dark = t === "dark" || (t === "auto" && this._isDarkSkin());
	JtKb.toggleClass(this._root, "JtKb-dark", dark);
	JtKb.toggleClass(this._bar, "JtKb-dark", dark);
	this._applyAccent(dark);
};

/* column width of the board and the Tags view (Settings): a fixed width in px, or all columns share the screen width */
JtKb.prototype._applyColWidth = function() {
	var fit = this._prefs.colWidthMode === "fit", els = [this._boardEl, this._tagsEl];
	var w = Math.max(JtKb.COL_W_MIN, Math.min(JtKb.COL_W_MAX, parseInt(this._prefs.colWidth, 10) || JtKb.COL_W_DEFAULT));
	for (var i = 0; i < els.length; i++) {
		if (els[i]) {
			JtKb.toggleClass(els[i], "JtKb-fit", fit);
			if (els[i].style.setProperty) {
				els[i].style.setProperty("--kb-colw", w + "px");
			}
		}
	}
};

/* ---------- page ---------- */

JtKb.prototype._render = function() {
	var app = appCtxt.getApp(this._appName);
	var id = Dwt.getNextId("JtKb_");
	app.setContent("<div id='" + id + "' class='JtKb-root'></div>");
	this._root = document.getElementById(id);
	this._rendered = true;
	var root = this._root, me = this;

	// toolbar
	var bar = this._bar = JtKb.add(root, JtKb.el("div", "JtKb-bar"));
	var search = JtKb.add(bar, document.createElement("input"));
	search.type = "search";
	search.className = "JtKb-search";
	search.placeholder = this._m("searchPlaceholder");
	search.setAttribute("aria-label", this._m("searchPlaceholder"));
	var searchTimer = null;
	search.onkeydown = function(ev) {
		if ((ev || window.event).keyCode === 13 && me._folded) {
			search.blur();   // phones: put the on-screen keyboard away
		}
	};
	search.oninput = function() {
		window.clearTimeout(searchTimer);
		searchTimer = window.setTimeout(function() {
			me._query = search.value;
			me._renderView();
		}, 200);
	};
	this._searchInput = search;

	var quick = this._quickSeg = JtKb.add(bar, JtKb.el("div", "JtKb-seg"));
	quick.setAttribute("role", "group");
	var qs = ["all", "todayOverdue", "week", "high"];
	this._quickBtns = {};
	for (var i = 0; i < qs.length; i++) {
		this._quickBtns[qs[i]] = this._button(quick, this._m("quick_" + qs[i]), "JtKb-segBtn", null, (function(q) {
			return function() {
				me._quick = q;
				me._updateQuick();
				me._renderView();
			};
		})(qs[i]));
		this._quickBtns[qs[i]].setAttribute("data-quick", qs[i]);
	}
	this._updateQuick();

	// tag filter (combined with search and the quick filters; not saved, like them)
	var tf = this._tagSel = JtKb.add(bar, document.createElement("button"));
	tf.type = "button";
	tf.className = "JtKb-btn JtKb-tagFilter";
	tf.title = this._m("tagFilter");
	tf.setAttribute("aria-haspopup", "listbox");
	tf.setAttribute("aria-expanded", "false");
	tf.onclick = function() {
		if (me._menuOpenFor(tf)) {
			me._closeTagMenu();
			return;
		}
		var items = [{ id: "", name: me._m("tagFilterAll"), plain: true }].concat(me._data.tags || []);
		me._openTagMenu(tf, { items: items, selected: me._tagFilter, label: me._m("tagFilter"), onPick: function(id) {
			me._tagFilter = String(id || "");
			me._fillTagFilter();
			me._renderView();
		} });
	};
	this._fillTagFilter();

	this._refreshBtn = this._button(bar, this._m("refresh"), "JtKb-btn JtKb-refresh", "JtKb-i-refresh", function() {
		me.refresh();
	});

	var views = this._viewSeg = JtKb.add(bar, JtKb.el("div", "JtKb-seg"));
	this._viewBtns = {
		board: this._button(views, this._m("viewBoard"), "JtKb-segBtn", "JtKb-i-board", function() { me._pickView("board"); }),
		gantt: this._button(views, this._m("viewGantt"), "JtKb-segBtn", "JtKb-i-gantt", function() { me._pickView("gantt"); }),
		tags: this._button(views, this._m("viewTags"), "JtKb-segBtn", "JtKb-i-tag", function() { me._pickView("tags"); })
	};
	this._viewBtns.board.setAttribute("data-view", "board");
	this._viewBtns.gantt.setAttribute("data-view", "gantt");
	this._viewBtns.tags.setAttribute("data-view", "tags");

	this._newBtn = this._button(bar, this._m("newTask"), "JtKb-btn JtKb-primary JtKb-new", "JtKb-i-plus", function() {
		me._openFold(false);   // the field for the new task is on the board
		me._newFromToolbar();
	});
	this._exportBtn = this._exportControl(bar);
	this._settingsBtn = this._button(bar, this._m("settings"), "JtKb-btn JtKb-settingsBtn", "JtKb-i-gear", function() {
		me._openFold(false, true);
		me._openSettings();
	});
	var dl = this._dragLabel = JtKb.add(bar, JtKb.el("label", "JtKb-dragToggle"));
	dl.title = this._m("allowDragTip");
	var dc = this._dragCb = JtKb.add(dl, document.createElement("input"));
	dc.type = "checkbox";
	dc.className = "JtKb-dragCb";
	dc.checked = this._prefs.dragEnabled !== false;
	JtKb.add(dl, JtKb.el("span", null, this._m("allowDrag")));
	dc.onchange = function() {
		me._prefs.dragEnabled = !!dc.checked;
		me._savePrefs();
		me._renderView();
	};
	this._status = JtKb.add(bar, JtKb.el("span", "JtKb-loadStatus"));
	this._status.setAttribute("role", "status");
	this._filler = JtKb.add(bar, JtKb.el("span", "JtKb-filler"));
	// "Open in new window"; in that window: show / hide Zimbra's header (logo, search, tabs)
	this._fullBtn = this._button(bar, null, "JtKb-btn JtKb-fullBtn", null, function() {
		me._fullWindowClick();
	});
	this._fillFullBtn();
	var ver = this._verEl = JtKb.add(bar, JtKb.el("a", "JtKb-version", "v" + JtKb.VERSION));
	ver.href = JtKb.SOURCE_URL;
	ver.target = "_blank";
	ver.rel = "noopener noreferrer";
	ver.title = this._m("sourceTooltip");
	this._barItems = [];   // the toolbar's own order, for the way back from the folded toolbar
	for (i = 0; i < bar.childNodes.length; i++) {
		this._barItems.push(bar.childNodes[i]);
	}

	// notice: the load stopped at the core's limit
	this._noticeEl = JtKb.add(root, JtKb.el("div", "JtKb-notice", this._m("truncatedNotice")));
	this._noticeEl.setAttribute("role", "status");
	this._noticeEl.style.display = "none";

	// main area
	this._main = JtKb.add(root, JtKb.el("div", "JtKb-main"));
	this._boardEl = JtKb.add(this._main, JtKb.el("div", "JtKb-board"));
	this._ganttEl = JtKb.add(this._main, JtKb.el("div", "JtKb-gantt"));
	this._tagsEl = JtKb.add(this._main, JtKb.el("div", "JtKb-board JtKb-tagsView"));
	this._panelEl = JtKb.add(root, JtKb.el("div", "JtKb-panel"));
	this._panelEl.setAttribute("role", "dialog");
	JtKb.allowSelect(this._panelEl);   // progress log and description can be copied
	this._toastEl = JtKb.add(root, JtKb.el("div", "JtKb-toast"));
	this._toastEl.setAttribute("role", "status");
	this._toastEl.setAttribute("aria-live", "polite");
	this._hostBar(bar);
	this._initBoardEvents(this._boardEl);
	this._initBoardEvents(this._tagsEl);
	this._initHover();
	this._setView(this._view);
	this._applyTheme();
	this._watchDay();
	var me2 = this;
	window.setTimeout(function() { me2._applyTheme(); }, 300);   // skin styles may apply after the view is shown
};

/*
 * Put the toolbar into Zimbra's own toolbar row for this tab (the app's ZmToolBar), so no empty row is left above
 * the board. Zimbra sizes and shows/hides that toolbar with the tab. Without it the toolbar stays in the page.
 */
JtKb.prototype._hostBar = function(bar) {
	var me = this;
	try {
		var ctlr = appCtxt.getApp(this._appName).getController();
		var tb = ctlr.getToolbar && ctlr.getToolbar();
		var el = tb && tb.getHtmlElement && tb.getHtmlElement();
		if (!el) {
			return;
		}
		el.appendChild(bar);
		JtKb.toggleClass(bar, "JtKb-hosted", true);
		this._barHosted = true;
	} catch (e) {
		return;
	}
	this._fitBar();
	window.addEventListener("resize", function() {
		window.clearTimeout(me._fitTimer);
		me._fitTimer = window.setTimeout(function() { me._fitBar(); }, 100);
	}, false);
};

/*
 * The toolbar row has a fixed height: drop button texts (icons and tooltips stay) when it is short of room. When even
 * the icons do not fit, fold the toolbar (_foldBar) instead of cutting its right end off.
 */
JtKb.prototype._fitBar = function() {
	var bar = this._bar, was = !!this._folded;
	if (!bar || !this._barHosted || (was && bar.clientWidth < this._barNeeds)) {
		return;   // (folded: stays so until the width it needs is there again)
	}
	this._foldBar(false);
	JtKb.toggleClass(bar, "JtKb-compact", false);
	if (bar.clientWidth && bar.scrollWidth > bar.clientWidth + 1) {
		JtKb.toggleClass(bar, "JtKb-compact", true);
		if (bar.scrollWidth > bar.clientWidth + 1) {
			this._barNeeds = bar.scrollWidth;
			this._foldBar(true);
		}
	}
	if (was !== !!this._folded && this._view === "gantt") {
		this._renderView();   // the chart's own controls move as well
	}
};

/*
 * ---------- folded toolbar (phones in the Modern client, very narrow windows in Classic) ----------
 * Only the essentials stay in the toolbar: a button with the current view, a mark with the number of filters in force,
 * "New" and "Refresh". The button opens and closes a part below the toolbar with everything else (views, search,
 * filters, the Gantt chart's controls, export, settings ...). The controls are the same elements, only moved, so their
 * state and handlers stay; unfolding puts them back in the toolbar's own order.
 */
JtKb.VIEW_ICONS = { board: "JtKb-i-board", gantt: "JtKb-i-gantt", tags: "JtKb-i-tag" };
JtKb.VIEW_NAMES = { board: "viewBoard", gantt: "viewGantt", tags: "viewTags" };

/* number of filters in force: search text, quick filter, tag */
JtKb.prototype._filterCount = function() {
	return (JtKb.trim(this._query) ? 1 : 0) + (this._quick !== "all" ? 1 : 0) + (this._tagFilter ? 1 : 0);
};

JtKb.prototype._clearFilters = function() {
	this._query = this._searchInput.value = "";
	this._quick = "all";
	this._tagFilter = "";
	this._updateQuick();
	this._fillTagFilter();
	this._renderView();
};

/* a view button: with the folded toolbar the choice also closes the open part */
JtKb.prototype._pickView = function(v) {
	this._openFold(false, true);
	this._setView(v);
};

JtKb.prototype._buildFold = function() {
	var me = this, id = this._root.id + "_fold";
	var b = this._foldBtn = this._button(this._bar, null, "JtKb-btn JtKb-foldBtn", null, function() {
		me._openFold(!me._foldOpen);
	});
	this._foldIcon = JtKb.add(b, JtKb.el("span", "JtKb-ico"));
	this._foldName = JtKb.add(b, JtKb.el("span", "JtKb-foldName"));
	this._foldArrow = JtKb.add(b, JtKb.el("span", "JtKb-ico JtKb-i-down"));
	b.setAttribute("aria-controls", id);
	var mark = this._foldMark = this._button(this._bar, null, "JtKb-btn JtKb-foldMark", "JtKb-i-filter", function() {
		me._openFold(true);
		me._foldClear.focus();
	});
	mark.setAttribute("aria-controls", id);
	this._foldNum = JtKb.add(mark, JtKb.el("span", "JtKb-foldNum"));
	var p = this._foldPanel = JtKb.el("div", "JtKb-foldPanel");
	p.id = id;
	p.setAttribute("role", "group");
	p.setAttribute("aria-label", this._m("foldPanel"));
	p.onkeydown = function(ev) {
		if ((ev || window.event).keyCode === 27) {
			me._openFold(false, true);
			return false;
		}
		return true;
	};
	this._root.insertBefore(p, this._root.firstChild);
	this._foldClear = this._button(p, this._m("filtersClear"), "JtKb-btn JtKb-foldClear", "JtKb-i-close", function() {
		me._clearFilters();
		me._foldBtn.focus();   // this button is hidden now
	});
	this._foldGanttEl = JtKb.add(p, JtKb.el("div", "JtKb-foldGantt"));
};

JtKb.prototype._foldBar = function(on) {
	var bar = this._bar, act = document.activeElement, i, list;
	on = !!on;
	if (!bar || on === !!this._folded) {
		return;
	}
	var had = !!act && act !== this._foldBtn && (bar.contains(act) || (!!this._foldPanel && this._foldPanel.contains(act)));
	this._closeTagMenu();
	this._folded = on;
	JtKb.toggleClass(bar, "JtKb-folded", on);
	JtKb.toggleClass(this._root, "JtKb-folded", on);
	if (on) {
		JtKb.toggleClass(bar, "JtKb-compact", false);
		if (!this._foldPanel) {
			this._buildFold();
		} else {
			this._root.insertBefore(this._foldPanel, bar.parentNode === this._root ? bar.nextSibling : this._root.firstChild);
		}
		// "Show Zimbra" (the full window's way back) stays in the toolbar; Refresh makes room for it
		list = [this._foldBtn, this._foldMark, this._status, this._filler, this._newBtn];
		list.push(this._full ? this._fullBtn : this._refreshBtn);
		for (i = 0; i < list.length; i++) {
			bar.appendChild(list[i]);
		}
		list = [this._viewSeg, this._searchInput, this._quickSeg, this._tagSel, this._foldClear, this._foldGanttEl, this._exportBtn,
			this._settingsBtn, this._full ? this._refreshBtn : this._fullBtn, this._dragLabel, this._verEl];
		for (i = 0; i < list.length; i++) {
			this._foldPanel.appendChild(list[i]);
		}
		if (bar.parentNode === this._root) {   // no toolbar row of Zimbra's: the open part comes after the toolbar
			this._root.insertBefore(this._foldPanel, bar.nextSibling);
		}
	} else {
		bar.removeChild(this._foldBtn);
		bar.removeChild(this._foldMark);
		for (i = 0; i < this._barItems.length; i++) {
			bar.appendChild(this._barItems[i]);
		}
		JtKb.clear(this._foldGanttEl);
		this._root.removeChild(this._foldPanel);
		JtKb.toggleClass(this._root, "JtKb-foldOpen", false);
	}
	this._fillFullBtn();
	this._foldOpen = false;
	this._openFold(had && !bar.contains(act));   // somebody is typing in the search field: keep it open
	this._updateFold();
	if (had) {
		act.focus();
	}
};

/* open or close the rest of the folded toolbar; toButton: the focus goes back to the button (it was in the part closed) */
JtKb.prototype._openFold = function(open, toButton) {
	if (!this._folded) {
		return;
	}
	this._foldOpen = !!open;
	this._foldPanel.style.display = open ? "" : "none";
	JtKb.toggleClass(this._root, "JtKb-foldOpen", !!open);
	this._foldBtn.setAttribute("aria-expanded", open ? "true" : "false");
	this._foldMark.setAttribute("aria-expanded", open ? "true" : "false");
	this._foldArrow.className = "JtKb-ico " + (open ? "JtKb-i-up" : "JtKb-i-down");
	if (!open) {
		this._closeTagMenu();
		if (toButton) {
			this._foldBtn.focus();
		}
	}
};

/* the current view on the button, and how many filters hide tasks (also seen while the rest is closed) */
JtKb.prototype._updateFold = function() {
	if (!this._folded) {
		return;
	}
	var n = this._filterCount(), name = this._m(JtKb.VIEW_NAMES[this._view]), text = this._fn("filtersOn", n);
	this._foldIcon.className = "JtKb-ico " + JtKb.VIEW_ICONS[this._view];
	JtKb.setText(this._foldName, name);
	this._foldBtn.title = this._m("foldPanel");
	this._foldBtn.setAttribute("aria-label", name + ": " + this._m("foldPanel"));
	JtKb.setText(this._foldNum, n);
	this._foldMark.title = text;
	this._foldMark.setAttribute("aria-label", text);
	this._foldMark.style.display = n ? "" : "none";
	this._foldClear.style.display = n ? "" : "none";
};

/* folded: the Gantt chart's own controls (drawn again with every change) go into the part below the toolbar */
JtKb.prototype._foldGantt = function(gbar) {
	if (!this._folded) {
		return;
	}
	var act = document.activeElement, old = this._foldGanttEl.querySelectorAll("button, select, input"), at = -1, i;
	for (i = 0; i < old.length; i++) {
		if (old[i] === act) {
			at = i;
		}
	}
	JtKb.clear(this._foldGanttEl);
	if (gbar) {
		this._foldGanttEl.appendChild(gbar);
		old = gbar.querySelectorAll("button, select, input");
		if (at >= 0 && old[at]) {
			old[at].focus();   // the control just used
		}
	}
};

/* button with an optional icon; onClick(event) */
JtKb.prototype._button = function(parent, label, cls, icon, onClick) {
	var b = JtKb.add(parent, document.createElement("button"));
	b.type = "button";
	b.className = cls || "JtKb-btn";
	if (icon) {
		JtKb.add(b, JtKb.el("span", "JtKb-ico " + icon));
	}
	if (label) {
		JtKb.add(b, JtKb.el("span", "JtKb-btnText", label));
	}
	if (icon && label) {
		b.className += " JtKb-btnIcon";   // text hidden when the toolbar is short of room
		b.title = label;
	}
	b.onclick = function(ev) {
		onClick(ev || window.event);
	};
	return b;
};

JtKb.prototype._updateQuick = function() {
	for (var q in this._quickBtns) {
		if (this._quickBtns.hasOwnProperty(q)) {
			JtKb.toggleClass(this._quickBtns[q], "JtKb-on", q === this._quick);
			this._quickBtns[q].setAttribute("aria-pressed", q === this._quick ? "true" : "false");
		}
	}
};

JtKb.prototype._setView = function(v) {
	if (this._panel && v !== this._view && this._pDirty()) {
		var me = this;
		this._pGuard(function() {
			me._setView(v);
		});
		return;
	}
	this._view = v;
	for (var k in this._viewBtns) {
		if (this._viewBtns.hasOwnProperty(k)) {
			JtKb.toggleClass(this._viewBtns[k], "JtKb-on", v === k);
			this._viewBtns[k].setAttribute("aria-pressed", v === k ? "true" : "false");
		}
	}
	this._boardEl.style.display = v === "board" ? "" : "none";
	this._ganttEl.style.display = v === "gantt" ? "" : "none";
	this._tagsEl.style.display = v === "tags" ? "" : "none";
	// views not shown keep no cards (nothing stale to find, less to hold)
	var views = { board: this._boardEl, gantt: this._ganttEl, tags: this._tagsEl };
	for (var vk in views) {
		if (views.hasOwnProperty(vk) && vk !== v) {
			JtKb.clear(views[vk]);
		}
	}
	if (v !== "gantt") {
		this._gScroll = null;
		this._foldGantt(null);
	}
	if (this._prefs.view !== v) {
		this._prefs.view = v;   // the view is remembered
		this._savePrefs();
	}
	this._hideHover();
	this._renderView();
};

JtKb.prototype._renderView = function() {
	this._updateFold();
	if (!this._loaded) {
		return;
	}
	// a hover card that is showing stays, moved to the redrawn item (background reloads redraw the view)
	var keep = null;
	if (this._hoverOn && this._hoverEl && JtKb.hasClass(this._hoverEl, "JtKb-show")) {
		for (var hi = 0; hi < JtKb.HOVER_SELECTOR.length; hi++) {
			if (JtKb.hasClass(this._hoverOn, JtKb.HOVER_SELECTOR[hi])) {
				keep = { id: this._hoverOn.getAttribute("data-id"), cls: JtKb.HOVER_SELECTOR[hi] };
				break;
			}
		}
	}
	this._hideHover(!!keep);   // shown again on the redrawn item below: keep the dimming (no flash)
	this._applyColWidth();
	if (this._view === "gantt") {
		this._renderGantt();
	} else if (this._view === "tags") {
		this._renderTagsView();
	} else {
		this._renderBoard();
	}
	this._renderedAt = new Date().getTime();
	if (keep && keep.id) {
		var els = this._root.querySelectorAll("." + keep.cls + "[data-id]");
		for (var ki = 0; ki < els.length; ki++) {
			if (els[ki].getAttribute("data-id") === keep.id && els[ki].offsetParent) {
				this._hoverOn = els[ki];
				this._showHover(els[ki]);
				break;
			}
		}
	}
};

JtKb.prototype._setLoadStatus = function(text, isError) {
	if (this._status) {
		JtKb.setText(this._status, text || "");
		JtKb.toggleClass(this._status, "JtKb-err", !!isError);
		JtKb.toggleClass(this._bar, "JtKb-busy", !!text && !isError);   // folded: the Refresh icon turns instead of the text
	}
};

/* (Re)load columns and cards. quiet: background reload after a change notification (no "loading" text). */
JtKb.prototype.refresh = function(quiet) {
	if (!this._rendered) {
		return;
	}
	if (this._loading) {
		this._reloadAgain = true;
		return;
	}
	this._stale = false;
	this._loading = true;
	this._busyExpire();
	this._today = JtKb.today();
	if (!quiet) {
		this._setLoadStatus(this._m("loading"));
	}
	var me = this, started = new Date().getTime();
	this._getApi().load(this._prefs, this._today, function(err, data) {
		me._loading = false;
		if (err) {
			me._setLoadStatus(me._errText(err), true);
		} else {
			me._data = { columns: data.columns || [], cards: data.cards || [], doneCards: data.doneCards || [], tags: data.tags || [] };
			me._fillTagFilter();
			me._localizeColumns();
			me._mergeRecent();
			var tr = data.truncated;   // { open, done } (or a boolean)
			me._truncated = !!(tr && (tr === true || tr.open || tr.done));
			me._loaded = true;
			me._loadMs = new Date().getTime() - started;
			me._loads = (me._loads || 0) + 1;
			me._setLoadStatus("");
			me._noticeEl.style.display = me._truncated ? "" : "none";
			me._renderView();
			me._panelDataChanged();
		}
		if (me._reloadAgain) {
			me._reloadAgain = false;
			me.refresh(true);
		}
	});
};

/*
 * Day change: due labels, colours and the sort order depend on "today". Check again just after midnight in the
 * user's Zimbra time zone, and whenever the page gets focus or becomes visible (a timer may have been delayed while
 * the computer slept); a new day re-renders from the loaded data, no reload needed.
 */
JtKb.prototype._checkDay = function() {
	var t = JtKb.today();
	if (this._loaded && t !== this._today) {
		this._today = t;
		this._renderView();
		if (this._panel) {
			this._pFill(this._panel.card);
		}
	}
};

JtKb.msToMidnight = function(nowMs) {
	var local = nowMs + JtKb.tzOffset(nowMs) * 60000;
	return 86400000 - (((local % 86400000) + 86400000) % 86400000);
};

JtKb.prototype._watchDay = function() {
	var me = this;
	var arm = function() {
		window.clearTimeout(me._dayTimer);
		me._dayTimer = window.setTimeout(function() {
			me._checkDay();
			arm();
		}, JtKb.msToMidnight(new Date().getTime()) + 2000);
	};
	arm();
	window.addEventListener("focus", function() {
		me._checkDay();
		arm();
	}, false);
	document.addEventListener("visibilitychange", function() {
		if (!document.hidden) {
			me._checkDay();
			arm();
		}
	}, false);
};

/*
 * System folders (id below 256, e.g. 15 "Tasks") come from the server with their internal English name; show
 * Zimbra's own localized name instead, as the native Tasks app does. Also remember the parent path of sub-lists for
 * the column tooltip. (Lists in the Trash never get here: the core skips the Trash and everything under it.)
 */
JtKb.prototype._localizeColumns = function() {
	var cols = this._data.columns;
	for (var i = 0; i < cols.length; i++) {
		var col = cols[i], id = String(col.id);
		var local = id.indexOf(":") > 0 ? id.substring(id.indexOf(":") + 1) : id;
		var num = /^\d+$/.test(local) ? +local : -1;
		if (num >= 0 && num < 256 && col.shared !== "sharedIn") {
			var name = null;
			try {
				var key = window.ZmFolder && ZmFolder.MSG_KEY && ZmFolder.MSG_KEY[num];
				name = key && window.ZmMsg && ZmMsg[key];
				if (!name) {
					var org = appCtxt.getById(id);
					name = org && org.getName && org.getName(false, null, true);
				}
			} catch (e) {
				name = null;
			}
			if (!name && num === 15) {
				name = this._m("tasksFolder");
			}
			if (name) {
				col.name = String(name);
			}
		}
		col.path = null;
		try {
			var o = appCtxt.getById(id);
			var path = o && o.getPath && o.getPath(false, false, null, true);
			if (path && String(path) !== col.name && String(path).indexOf(ZmFolder.SEP) >= 0) {
				col.path = String(path);
			}
		} catch (e2) {
			col.path = null;
		}
	}
};

/* tag filter options: all, then the user's tags (a filtered tag that disappeared falls back to all) */
JtKb.prototype._fillTagFilter = function() {
	var btn = this._tagSel;
	if (!btn) {
		return;
	}
	var tags = this._data.tags || [], cur = null;
	for (var i = 0; i < tags.length; i++) {
		if (String(tags[i].id) === this._tagFilter) {
			cur = tags[i];
		}
	}
	if (!cur) {
		this._tagFilter = "";   // the filtered tag is gone: all
	}
	JtKb.clear(btn);
	if (cur) {
		var dot = JtKb.add(btn, JtKb.el("span", "JtKb-tagDot"));
		dot.style.backgroundColor = JtKb.rgbStr(JtKb.tagRgb(cur.color));
	} else {
		JtKb.add(btn, JtKb.el("span", "JtKb-ico JtKb-i-tag"));
	}
	JtKb.add(btn, JtKb.el("span", "JtKb-btnText", cur ? cur.name : this._m("tagFilterAll")));
	btn.setAttribute("aria-label", this._m("tagFilter") + ": " + (cur ? cur.name : this._m("tagFilterAll")));
	btn.setAttribute("data-value", this._tagFilter);
	btn.style.display = tags.length ? "" : "none";
	JtKb.toggleClass(btn, "JtKb-on", !!this._tagFilter);
};

/* ---------- lookups ---------- */

JtKb.prototype._columnById = function(id) {
	var cols = this._data.columns;
	for (var i = 0; i < cols.length; i++) {
		if (String(cols[i].id) === String(id)) {
			return cols[i];
		}
	}
	return null;
};

JtKb.prototype._doneColumn = function() {
	return { id: JtKb.DONE_ID, name: this._m("doneColumn"), owner: { zid: null, name: null, email: null },
		perm: null, shared: "own", broken: false, readOnly: false, color: null };
};

JtKb.prototype._cardById = function(id) {
	var lists = [this._data.cards, this._data.doneCards];
	for (var l = 0; l < lists.length; l++) {
		for (var i = 0; i < lists[l].length; i++) {
			if (String(lists[l][i].id) === String(id)) {
				return lists[l][i];
			}
		}
	}
	return null;
};

/*
 * Zimbra indexes changes asynchronously: a search right after a save can still return the old state (or miss the
 * task). Cards written from this page are kept for a short while and win over older search results.
 */
JtKb.RECENT_MS = 30000;

JtKb.prototype._noteWrite = function(id, card) {
	this._recent = this._recent || {};
	this._recent[String(id)] = { card: card || null, t: new Date().getTime() };
};

JtKb.prototype._mergeRecent = function() {
	var now = new Date().getTime(), rec = this._recent || {};
	for (var id in rec) {
		if (!rec.hasOwnProperty(id)) {
			continue;
		}
		var r = rec[id];
		if (now - r.t > JtKb.RECENT_MS) {
			delete rec[id];
			continue;
		}
		var loaded = this._cardById(id);
		if (r.card && loaded && +loaded.ms >= +r.card.ms) {
			delete rec[id];   // the index has caught up
			continue;
		}
		this._removeCard(id, true);
		if (r.card && this._columnById(r.card.folderId)) {
			(r.card.status === "COMP" ? this._data.doneCards : this._data.cards).push(r.card);
		}
	}
};

/* replace a card in the loaded data (after a save); a card that is now complete moves to the done list */
JtKb.prototype._replaceCard = function(card) {
	this._noteWrite(card.id, card);
	var lists = [this._data.cards, this._data.doneCards];
	for (var l = 0; l < lists.length; l++) {
		for (var i = lists[l].length - 1; i >= 0; i--) {
			if (String(lists[l][i].id) === String(card.id)) {
				lists[l].splice(i, 1);
			}
		}
	}
	(card.status === "COMP" ? this._data.doneCards : this._data.cards).push(card);
};

JtKb.prototype._removeCard = function(id, internal) {
	if (!internal) {
		this._noteWrite(id, null);   // deleted here
	}
	var lists = [this._data.cards, this._data.doneCards];
	for (var l = 0; l < lists.length; l++) {
		for (var i = lists[l].length - 1; i >= 0; i--) {
			if (String(lists[l][i].id) === String(id)) {
				lists[l].splice(i, 1);
			}
		}
	}
};

/* the visible columns, in the user's order */
JtKb.prototype._visibleColumns = function() {
	return JtKanban.orderColumns(this._data.columns, this._prefs);
};

/* ---------- text for states and errors ---------- */

JtKb.prototype._dueLabel = function(ds) {
	switch (ds.state) {
		case "overdue": return this._fn("dueOverdue", ds.days < 0 ? -ds.days : ds.days);
		case "today": return this._m("dueToday");
		case "tomorrow": return this._m("dueTomorrow");
		case "week": return this._f("dueWeek", [this._m("wd" + ds.weekday), ds.date]);
		case "later": return ds.date;
		default: return "";
	}
};

JtKb.prototype._errText = function(err) {
	var code = (err && err.code) || "";
	var map = {
		"mail.INVITE_OUT_OF_DATE": "errConflict",
		"service.PERM_DENIED": "errPermDenied",
		"mail.NO_SUCH_ITEM": "errNoSuchItem",
		"mail.NO_SUCH_FOLDER": "errNoSuchItem",
		"kanban.DUE_BEFORE_START": "errDueBeforeStart",
		"kanban.NOTES_TOO_LARGE": "errNotesTooLarge",
		"kanban.NOTE_CHANGED": "errNoteChanged",
		"kanban.NOTE_HTML": "errNoteHtml",
		"kanban.locked": "errLocked",
		"kanban.private": "errPrivateMove",
		"kanban.crossNotConfirmed": "errCannotMove",
		"kanban.broken": "errBroken",
		"kanban.perm": "errNoAddHere",
		"service.PROXY_ERROR": "errNetwork",
		"service.FAILURE": "errGeneric"
	};
	if (map[code]) {
		return this._m(map[code]);
	}
	return this._m("errGeneric") + (code ? " (" + code + ")" : "");
};

/* reason code from planMove / can -> text */
JtKb.prototype._reasonText = function(reason) {
	var key = {
		locked: "errLocked", "private": "errPrivateMove", broken: "errBroken", perm: "errNoAddHere", same: ""
	}[reason];
	if (key === "") {
		return "";
	}
	return key ? this._m(key) : this._m("errCannotMove");
};

/* ---------- toast (bottom left): message with an optional action, e.g. Undo ---------- */

JtKb.prototype._toast = function(text, opts) {
	opts = opts || {};
	var t = this._toastEl, me = this;
	if (!t) {
		return;
	}
	window.clearTimeout(this._toastTimer);
	JtKb.clear(t);
	JtKb.add(t, JtKb.el("span", "JtKb-toastText", text));
	if (opts.action) {
		this._button(t, opts.actionLabel, "JtKb-toastBtn", null, function() {
			me._hideToast();
			opts.action();
		});
	}
	var close = this._button(t, null, "JtKb-toastClose", "JtKb-i-close", function() { me._hideToast(); });
	close.title = this._m("close");
	close.setAttribute("aria-label", this._m("close"));
	t.className = "JtKb-toast JtKb-show" + (opts.error ? " JtKb-toastErr" : "");
	this._toastTimer = window.setTimeout(function() { me._hideToast(); }, opts.ms || (opts.error ? 8000 : 4000));
};

JtKb.prototype._hideToast = function() {
	window.clearTimeout(this._toastTimer);
	if (this._toastEl) {
		this._toastEl.className = "JtKb-toast";
	}
};

/* initials for an owner badge: two letters for Latin names, one character for CJK names (two do not fit) */
// Hangul Jamo, CJK radicals, kana, bopomofo, ideographs (ext. A and the main block), Hangul syllables, compatibility
// ideographs, half-width katakana; CJK punctuation and enclosed symbols are left out
JtKb.CJK_RE = /^[\u1100-\u11ff\u2e80-\u2fdf\u3040-\u31ff\u3400-\u4dbf\u4e00-\u9fff\uac00-\ud7af\uf900-\ufaff\uff66-\uff9f]/;

JtKb.firstChar = function(s) {
	var c = s.charCodeAt(0);
	return c >= 0xd800 && c <= 0xdbff ? s.substr(0, 2) : s.charAt(0);   // keep a surrogate pair whole
};

JtKb.initials = function(name) {
	name = String(name || "?");
	if (name.indexOf("@") >= 0) {
		name = name.substring(0, name.indexOf("@"));
	}
	name = JtKb.trim(name.substr(0, 200));
	if (!name) {
		return "?";
	}
	var all = name.split(/[\s._-]+/), parts = [];
	for (var i = 0; i < all.length && parts.length < 2; i++) {
		if (all[i]) {
			parts.push(all[i]);
		}
	}
	if (!parts.length) {
		return "?";   // only separators
	}
	name = parts[0];
	var a = JtKb.firstChar(name);
	if (JtKb.CJK_RE.test(a)) {
		return a;
	}
	if (a.length > 1) {
		return a;   // emoji or another character outside the basic plane: one is enough
	}
	var s = parts.length > 1 ? a + JtKb.firstChar(parts[1]) : name.substr(0, 2);
	if (JtKb.CJK_RE.test(s.substr(1)) || s.charCodeAt(1) >= 0xd800 && s.charCodeAt(1) <= 0xdbff) {
		s = a;   // a Latin letter followed by a CJK character or an emoji
	}
	return s.toUpperCase().substr(0, 2);   // e.g. German sharp s becomes "SS"
};

JtKb.prototype._ownerName = function(owner) {
	return (owner && (owner.name || owner.email)) || this._m("unknownOwner");
};

/* the owner's e-mail address (cards only carry the zid: look it up in the columns) */
JtKb.prototype._ownerEmail = function(owner) {
	if (!owner) {
		return null;
	}
	if (owner.email) {
		return owner.email;
	}
	var cols = this._data.columns;
	for (var i = 0; owner.zid && i < cols.length; i++) {
		if (cols[i].owner && cols[i].owner.zid === owner.zid && cols[i].owner.email) {
			return cols[i].owner.email;
		}
	}
	return null;
};

/*
 * display name plus e-mail address (the display name is chosen by the sharer, the address is not); without a known
 * address the name is marked as not verified, so a chosen name never stands alone
 */
JtKb.prototype._ownerLabel = function(owner) {
	var name = this._ownerName(owner), mail = this._ownerEmail(owner);
	if (mail) {
		return mail !== name ? name + " <" + mail + ">" : mail;
	}
	return name + " (" + this._m("ownerUnverified") + ")";
};
