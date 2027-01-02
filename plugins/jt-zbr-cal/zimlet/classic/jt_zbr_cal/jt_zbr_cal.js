/*
 * jt-zbr-cal - Classic UI zimlet: a "Planner" tab that shows the user's Zimbra appointments and tasks together.
 *
 *   cal_core.js              data for the views, no DOM (global JtCal)
 *   cal_tasks.js             task reading and writing: the core of jt-zbr-kanban, copied by build.py (global JtCalTasks)
 *   jt_zbr_cal.js            handler, tab, toolbar, preferences, helpers
 *   jt_zbr_cal_data.js       SOAP, loading, change notifications, opening Zimbra's own editors
 *   jt_zbr_cal_side.js       left: small months, calendars, task lists
 *   jt_zbr_cal_views.js      day view and list view
 *   jt_zbr_cal_grid.js       week view and month view, the picked day on the right
 *   jt_zbr_cal_pane.js       right: tasks, appointment details
 *
 * Appointments are only read here; creating and changing them is left to Zimbra's own editor.
 * Subjects, places and notes can come from other people: they only ever go into the page as text, never as HTML.
 * ES3 only: Zimbra compiles Classic zimlet scripts with an old JavaScript parser.
 */
function jt_zbr_cal_HandlerObject() {
}
jt_zbr_cal_HandlerObject.prototype = new ZmZimletBase();
jt_zbr_cal_HandlerObject.prototype.constructor = jt_zbr_cal_HandlerObject;

var JtCalUi = jt_zbr_cal_HandlerObject;

JtCalUi.VERSION = "__VERSION__";   // set by build.py
JtCalUi.PREF_KEY = "prefs";
JtCalUi.LIST_DAYS = 14;            // days the list view shows, and adds with "Show more"
JtCalUi.LIST_MAX = 98;
JtCalUi.NOOP_MS = 30000;           // while the tab is shown: ask the server for pending notifications this often
JtCalUi.IDLE_MS = 600000;          // no mouse or keyboard for this long: pause
JtCalUi.RELOAD_MS = 300000;        // shared calendars send no notifications: reload this often while shown
JtCalUi.VIEWS = ["day", "week", "month", "list"];

/* ---------- DOM and text helpers (data is only ever added as text) ---------- */

JtCalUi.el = function(tag, cls, text) {
	var e = document.createElement(tag);
	if (cls) { e.className = cls; }
	if (text !== null && text !== undefined) { e.appendChild(document.createTextNode(String(text))); }
	return e;
};

JtCalUi.add = function(parent, child) {
	parent.appendChild(child);
	return child;
};

JtCalUi.clear = function(e) {
	while (e && e.firstChild) { e.removeChild(e.firstChild); }
};

JtCalUi.toggle = function(e, c, on) {
	var has;
	if (!e) { return; }
	has = (" " + e.className + " ").indexOf(" " + c + " ") >= 0;
	if (on && !has) {
		e.className = (e.className ? e.className + " " : "") + c;
	} else if (!on && has) {
		e.className = (" " + e.className + " ").replace(" " + c + " ", " ").replace(/^ | $/g, "");
	}
};

/* a real button; onClick(event) */
JtCalUi.button = function(parent, label, cls, onClick) {
	var b = JtCalUi.add(parent, JtCalUi.el("button", cls || "JtCal-btn", label));
	b.type = "button";
	b.onclick = function(ev) { onClick(ev || window.event); };
	return b;
};

JtCalUi.icon = function(parent, name) {
	var s = JtCalUi.add(parent, JtCalUi.el("span", "JtCal-ico JtCal-i-" + name));
	s.setAttribute("aria-hidden", "true");
	return s;
};

/* a button with an icon in front of its text */
JtCalUi.iconButton = function(parent, icon, label, cls, onClick) {
	var b = JtCalUi.button(parent, null, cls + " JtCal-withIco", onClick);
	JtCalUi.icon(b, icon);
	JtCalUi.add(b, JtCalUi.el("span", null, label));
	b.title = label;
	b.setAttribute("aria-label", label);
	return b;
};

JtCalUi.prototype._m = function(key) {
	var s = this.getMessage(key);
	return s === undefined || s === null || /^\?\?\?/.test(String(s)) ? key : String(s);
};

/* message with {name} fields (no AjxMessageFormat: it treats quotes specially) */
JtCalUi.prototype._f = function(key, args) {
	return this._m(key).replace(/\{(\w+)\}/g, function(all, n) {
		return JtCal.has(args, n) && args[n] !== null && args[n] !== undefined ? String(args[n]) : "";
	});
};

/* message with a count: "<key>_one" when n is 1 */
JtCalUi.prototype._n = function(key, n) {
	return this._f(n === 1 ? key + "_one" : key, { n: n });
};

/* ---------- dates and times ---------- */

/* pattern: a message key such as dateLong, with {y} {m} {d} {mon} {w} {wd} */
JtCalUi.prototype._date = function(pattern, day) {
	var p = JtCal.parts(day);
	return this._f(pattern, { y: p.y, m: p.m, d: p.d, mon: this._names("monthNames")[p.m - 1], w: this._names("weekdays")[p.w], wd: this._names("weekdaysShort")[p.w] });
};

JtCalUi.prototype._names = function(key) {
	this._nameCache = this._nameCache || {};
	if (!this._nameCache[key]) { this._nameCache[key] = this._m(key).split(","); }
	return this._nameCache[key];
};

JtCalUi.time = function(ms) {
	var d = new Date(ms);
	return JtCal.pad(d.getHours()) + ":" + JtCal.pad(d.getMinutes());
};

JtCalUi.prototype._dur = function(min) {
	var h = Math.floor(min / 60), m = min % 60;
	if (!h) { return this._f("durMin", { m: m }); }
	return m ? this._f("durHourMin", { h: h, m: m }) : this._f("durHour", { h: h });
};

/* start and end of an appointment part on its day; an end at midnight reads 24:00 */
JtCalUi.range = function(x, d) {
	return [JtCalUi.time(x.s), x.t >= d.to ? "24:00" : JtCalUi.time(x.t)];
};

JtCalUi.today = function() {
	return JtCal.dayOfMs(new Date().getTime());
};

/* minutes east of UTC in the user's Zimbra time zone preference (task dates are all-day dates in it) */
JtCalUi.tzOffset = function(utcMs) {
	var tz, off;
	try {
		tz = appCtxt.get(ZmSetting.DEFAULT_TIMEZONE);
		off = tz ? AjxTimezone.getOffset(AjxTimezone.getClientId(tz), new Date(utcMs)) : NaN;
		if (typeof off === "number" && !isNaN(off)) { return off; }
	} catch (e) {
		// fall back to the browser's time zone
	}
	return -new Date(utcMs).getTimezoneOffset();
};

/* ---------- lifecycle ---------- */

JtCalUi.prototype.init = function() {
	if (appCtxt.isChildWindow || typeof JtCal === "undefined" || typeof JtCalTasks === "undefined") { return; }
	JtCalUi.instance = this;
	this._prefs = this._loadPrefs();
	this._today = JtCalUi.today();
	this._day = this._today;
	this._mon = JtCal.parts(this._day);
	this._vmon = this._mon;  // month of the month view
	this._listDays = JtCalUi.LIST_DAYS;
	this._words = [];
	this._cals = [];
	this._events = [];
	this._range = null;      // days that need no loading: { from, to }; null: load again
	this._have = null;       // days covered by _events, also while they are being loaded again
	this._loadErr = "";
	this._marks = {};        // days with appointments for the small months: { "20261228": true }
	this._calErr = {};
	this._tasks = { columns: [], cards: [], doneCards: [] };
	this._seq = 0;
	this._sel = null;        // key of the appointment shown on the right
	this._appName = this.createApp(this._m("tabLabel"), "JtCal-tabIcon", this._m("tabTooltip"));
	this._hideLeftNav();
	if (window.JtZbrTabs) { window.JtZbrTabs.start(); }   // tabs without room go into a menu (jt_tabs.js)
	try {
		this._hookNotify();
	} catch (e) {
		this._notifyHooked = false;
	}
};

/* this tab needs the full width: hide Zimbra's left column for it only */
JtCalUi.prototype._hideLeftNav = function() {
	var app = appCtxt.getApp(this._appName), ctlr = app && app.getController(), orig;
	if (!ctlr || ctlr._jtCalHooked) { return; }
	ctlr._jtCalHooked = true;
	orig = ctlr.getView;
	ctlr.getView = function() {
		var isNew = !this._view, view = orig.apply(this, arguments);
		if (isNew) { appCtxt.getAppViewMgr().setHiddenComponents(this.getDefaultViewType(), ZmAppViewMgr.LEFT_NAV, true); }
		return view;
	};
};

JtCalUi.prototype.appLaunch = function(appName) {
	if (appName !== this._appName) { return; }
	this._active = true;
	if (!this._root) { this._render(); }
	this._startTimers();
	this.refresh();
};

JtCalUi.prototype.appActive = function(appName, active) {
	if (appName !== this._appName) { return; }
	this._active = !!active;
	if (!active) {
		this._stopTimers();
	} else if (this._root) {
		this._startTimers();
		this._applyTheme();
		this._checkDay();
		// back from Zimbra's editor or another tab: show what changed there
		if (this._stale || new Date().getTime() - (this._loadedAt || 0) > 60000) { this._schedule(50); }
	}
};

/* ---------- preferences (zimlet user property "prefs", JSON) ---------- */

JtCalUi.prototype._loadPrefs = function() {
	var p = { view: "day", months: 1, appts: true, tasks: true, done: false, cals: {}, lists: {} }, s = null, k;
	try {
		s = JSON.parse(this.getUserProperty(JtCalUi.PREF_KEY) || "null");
	} catch (e) {
		// broken value: defaults
	}
	if (!s || typeof s !== "object") { return p; }
	for (k = 0; k < JtCalUi.VIEWS.length; k++) {
		if (s.view === JtCalUi.VIEWS[k]) { p.view = s.view; }
	}
	if (s.months === 2) { p.months = 2; }
	p.appts = s.appts !== false;
	p.tasks = s.tasks !== false || !p.appts;
	p.done = s.done === true;
	for (k in s.cals) {
		if (JtCal.has(s.cals, k)) { p.cals[k] = s.cals[k] ? 1 : 0; }
	}
	for (k in s.lists) {
		if (JtCal.has(s.lists, k)) { p.lists[k] = s.lists[k] ? 1 : 0; }
	}
	return p;
};

/* choices of calendars and lists that no longer exist are dropped, so the stored value stays small */
JtCalUi.prototype._savePrefs = function() {
	var p = this._prefs, known = {}, i, k;
	if (this._calsLoaded && this._tasksLoaded) {
		for (i = 0; i < this._cals.length; i++) { known[this._cals[i].id] = true; }
		for (k in p.cals) {
			if (JtCal.has(p.cals, k) && !JtCal.has(known, k)) { delete p.cals[k]; }
		}
		known = {};
		for (i = 0; i < this._tasks.columns.length; i++) { known[this._tasks.columns[i].id] = true; }
		for (k in p.lists) {
			if (JtCal.has(p.lists, k) && !JtCal.has(known, k)) { delete p.lists[k]; }
		}
	}
	this.setUserProperty(JtCalUi.PREF_KEY, JSON.stringify(p), true);
};

/* a calendar is shown as in Zimbra's own calendar until the user chooses here */
JtCalUi.prototype._calOn = function(cal) {
	return JtCal.has(this._prefs.cals, cal.id) ? !!this._prefs.cals[cal.id] : cal.checked;
};

JtCalUi.prototype._listOn = function(id) {
	return JtCal.has(this._prefs.lists, id) ? !!this._prefs.lists[id] : true;
};

/* ---------- theme: follows the Zimbra skin ---------- */

JtCalUi.rgb = function(s) {
	var m = /rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([\d.]+))?\)/.exec(String(s || "")), h;
	if (m) { return m[4] !== undefined && parseFloat(m[4]) < 0.5 ? null : [+m[1], +m[2], +m[3]]; }
	h = /^#([0-9a-f]{6})$/i.exec(String(s || ""));
	return h ? [parseInt(h[1].substring(0, 2), 16), parseInt(h[1].substring(2, 4), 16), parseInt(h[1].substring(4, 6), 16)] : null;
};

JtCalUi.lum = function(c) {
	var a = [], i, v;
	for (i = 0; i < 3; i++) {
		v = c[i] / 255;
		a.push(v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4));
	}
	return 0.2126 * a[0] + 0.7152 * a[1] + 0.0722 * a[2];
};

JtCalUi.contrast = function(a, b) {
	var x = JtCalUi.lum(a), y = JtCalUi.lum(b);
	return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05);
};

JtCalUi.mix = function(a, b, t) {
	return [Math.round(a[0] + (b[0] - a[0]) * t), Math.round(a[1] + (b[1] - a[1]) * t), Math.round(a[2] + (b[2] - a[2]) * t)];
};

/* colour c moved away from the page surface until it reaches the wanted contrast */
JtCalUi.readable = function(c, dark, ratio) {
	var surface = dark ? [24, 32, 38] : [255, 255, 255], toward = dark ? [255, 255, 255] : [0, 0, 0], n = 0;
	while (JtCalUi.contrast(c, surface) < ratio && n++ < 40) { c = JtCalUi.mix(c, toward, 0.06); }
	return c;
};

JtCalUi.css = function(c) {
	return "rgb(" + c[0] + ", " + c[1] + ", " + c[2] + ")";
};

/* the header colour of the Zimbra skin */
JtCalUi.skinColor = function() {
	var el = document.getElementById("skin_spacing_top_row") || document.getElementById("skin_container_logo"), i, cs, c;
	for (i = 0; el && el.nodeType === 1 && i < 6; i++, el = el.parentNode) {
		cs = window.getComputedStyle(el);
		c = JtCalUi.rgb(cs.backgroundColor) || JtCalUi.rgb((cs.backgroundImage || "").replace(/^[^(]*\(/, ""));
		if (c) { return c; }
	}
	return null;
};

JtCalUi.prototype._isDarkSkin = function() {
	var el = this._root && this._root.parentNode, c;
	for (; el && el.nodeType === 1; el = el.parentNode) {
		c = JtCalUi.rgb(window.getComputedStyle(el).backgroundColor);
		if (c) { return (0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2]) / 255 < 0.5; }
	}
	return false;
};

JtCalUi.prototype._applyTheme = function() {
	var dark, acc, on, els = [this._root, this._bar], i, was = this._dark;
	if (!this._root) { return; }
	dark = this._dark = this._isDarkSkin();
	acc = JtCalUi.readable(JtCalUi.skinColor() || [0, 103, 168], dark, 4.5);
	on = JtCalUi.contrast([255, 255, 255], acc) >= JtCalUi.contrast([13, 17, 23], acc) ? [255, 255, 255] : [13, 17, 23];
	for (i = 0; i < els.length; i++) {
		JtCalUi.toggle(els[i], "JtCal-dark", dark);
		els[i].style.setProperty("--jc-key", JtCalUi.css(acc));
		els[i].style.setProperty("--jc-on-key", JtCalUi.css(on));
		els[i].style.setProperty("--jc-on-sel", JtCalUi.css(JtCalUi.readable(acc, dark, 5.6)));   // on the tint of a button in use
		els[i].style.setProperty("--jc-sel", JtCalUi.css(JtCalUi.mix(dark ? [24, 32, 38] : [255, 255, 255], acc, dark ? 0.26 : 0.12)));
	}
	if (was !== undefined && was !== dark) { this._show(); }   // calendar colours depend on it
};

/* colour of a calendar (as in Zimbra), readable on the page */
JtCalUi.PALETTE = ["#4a90d9", "#2a78c8", "#1794a5", "#2f8a57", "#8a52b8", "#c8413a", "#b98900", "#c94f8a", "#6b7785", "#c76a15"];
JtCalUi.prototype._color = function(cal) {
	var c = null, f;
	if (!cal) { return JtCalUi.css(JtCalUi.readable([107, 119, 133], this._dark, 3)); }
	try {
		f = appCtxt.getById(cal.id);
		c = f && f.getColor ? JtCalUi.rgb(f.getColor()) : null;
	} catch (e) {
		// not known to the client: use what the server sent
	}
	c = c || JtCalUi.rgb(cal.rgb) || JtCalUi.rgb(JtCalUi.PALETTE[cal.color] || JtCalUi.PALETTE[1]);
	return JtCalUi.css(JtCalUi.readable(c, this._dark, 3));
};

/* ---------- page ---------- */

JtCalUi.prototype._render = function() {
	var app = appCtxt.getApp(this._appName), id = Dwt.getNextId("JtCal_"), U = JtCalUi, root, body, me = this;
	app.setContent("<div id='" + id + "' class='JtCal-root'></div>");
	root = this._root = document.getElementById(id);
	this._bar = U.add(root, U.el("div", "JtCal-bar"));
	this._renderBar(this._bar);
	body = this._body = U.add(root, U.el("div", "JtCal-body"));
	this._side = U.add(body, U.el("div", "JtCal-side"));
	this._main = U.add(body, U.el("div", "JtCal-main"));
	this._main.setAttribute("role", "main");
	this._pane = U.add(body, U.el("div", "JtCal-pane"));
	this._det = U.add(this._pane, U.el("div", "JtCal-det"));   // above: the appointment that was clicked
	this._tks = U.add(this._pane, U.el("div", "JtCal-tks"));   // below: the tasks, always
	this._tks.tabIndex = -1;
	this._det.style.display = "none";
	this._toastEl = U.add(root, U.el("div", "JtCal-toast"));
	this._toastEl.setAttribute("role", "status");
	this._toastEl.setAttribute("aria-live", "polite");
	U.allowSelect(this._main);
	U.allowSelect(this._pane);
	this._main.onkeydown = function(ev) { me._rowKey(ev || window.event, me._main); };
	this._tks.onkeydown = function(ev) { me._rowKey(ev || window.event, me._tks); };
	body.onkeydown = function(ev) {   // Esc closes the details (a date field in the tasks keeps its own Esc)
		if (ev.keyCode !== 27 || !me._sel || me._editing) { return; }
		ev.preventDefault();
		ev.stopPropagation();
		me._closeDetail();
	};
	this._main.onclick = function(ev) {   // so does a click beside the appointments
		var n = ev.target;
		if (!me._sel || JtCalUi.selecting()) { return; }
		while (n && n !== me._main) {
			if (/^(A|BUTTON|INPUT)$/.test(n.tagName) || n.getAttribute("role") === "button" || n.className === "JtCal-tbox") { return; }
			n = n.parentNode;
		}
		me._closeDetail();
	};
	this._hostBar();
	this._applyTheme();
	this._show();
	window.setTimeout(function() { me._applyTheme(); }, 300);   // skin styles may apply after the view is shown
};

/* Classic blocks selecting text outside input fields: keep these events inside el, so texts can be copied */
JtCalUi.allowSelect = function(el) {
	var keep = function(ev) { ev.stopPropagation(); };
	el.addEventListener("mousedown", keep, false);
	el.addEventListener("selectstart", keep, false);
	el.addEventListener("contextmenu", keep, false);
};

JtCalUi.prototype._renderBar = function(bar) {
	var U = JtCalUi, me = this, b, g, s, i, timer = null;
	U.iconButton(bar, "new", this._m("newAppt"), "JtCal-btn JtCal-primary", function() { me._newAppt(); });
	U.iconButton(bar, "today", this._m("today"), "JtCal-btn", function() { me._go(U.today(), true); });
	b = U.button(bar, null, "JtCal-btn JtCal-arrow", function() { me._step(-1); });
	U.icon(b, "prev");
	b.title = this._m("previous");
	b.setAttribute("aria-label", b.title);
	b = U.button(bar, null, "JtCal-btn JtCal-arrow", function() { me._step(1); });
	U.icon(b, "next");
	b.title = this._m("next");
	b.setAttribute("aria-label", b.title);
	this._title = U.add(bar, U.el("div", "JtCal-title"));
	this._title.setAttribute("role", "heading");
	this._title.setAttribute("aria-level", "1");
	this._status = U.add(bar, U.el("div", "JtCal-status"));
	this._status.setAttribute("role", "status");
	b = U.button(bar, null, "JtCal-btn JtCal-arrow JtCal-reload", function() { me.refresh(); });
	U.icon(b, "refresh");
	b.title = this._m("reload");
	b.setAttribute("aria-label", b.title);
	s = this._search = U.add(bar, U.el("input", "JtCal-search"));
	s.type = "search";
	s.placeholder = this._m("filterShort");
	s.title = this._m("filter");
	s.setAttribute("aria-label", this._m("filter"));
	s.oninput = function() {
		window.clearTimeout(timer);
		timer = window.setTimeout(function() {
			me._words = JtCal.words(s.value);
			me._show(true);
		}, 200);
	};
	g = U.add(bar, U.el("div", "JtCal-seg JtCal-show"));
	this._kindBtns = {};
	this._kindBtns.appts = U.button(g, this._m("showAppts"), "", function() { me._toggleKind("appts", "tasks"); });
	this._kindBtns.tasks = U.button(g, this._m("showTasks"), "", function() { me._toggleKind("tasks", "appts"); });
	g = U.add(bar, U.el("div", "JtCal-seg"));
	this._viewBtns = {};
	for (i = 0; i < U.VIEWS.length; i++) { this._viewButton(g, U.VIEWS[i]); }
};

JtCalUi.prototype._viewButton = function(g, v) {
	var me = this;
	this._viewBtns[v] = JtCalUi.button(g, this._m("view_" + v), "", function() { me._setView(v); });
};

/* appointments and tasks can be hidden, but not both */
JtCalUi.prototype._toggleKind = function(k, other) {
	this._prefs[k] = !this._prefs[k];
	if (!this._prefs[k]) { this._prefs[other] = true; }
	this._savePrefs();
	this._show(true);
};

JtCalUi.press = function(b, on) {
	JtCalUi.toggle(b, "JtCal-on", on);
	b.setAttribute("aria-pressed", on ? "true" : "false");
};

/* put the toolbar into Zimbra's own toolbar row of this tab, so no empty row is left above the page */
JtCalUi.prototype._hostBar = function() {
	var me = this, tb, el, timer = null;
	try {
		tb = appCtxt.getApp(this._appName).getController().getToolbar();
		el = tb && tb.getHtmlElement();
		if (el) {
			el.appendChild(this._bar);
			JtCalUi.toggle(this._bar, "JtCal-hosted", true);
		}
	} catch (e) {
		// other Zimbra version: the toolbar stays in the page
	}
	this._fit();
	window.addEventListener("resize", function() {
		window.clearTimeout(timer);
		timer = window.setTimeout(function() {
			me._fit();
			me._refit();
		}, 100);
	}, false);
};

JtCalUi.prototype._fit = function() {
	var w = this._root.clientWidth;
	if (!w) { return; }
	JtCalUi.toggle(this._root, "JtCal-narrow", w < 1080);
	JtCalUi.toggle(this._root, "JtCal-tiny", w < 760);
	JtCalUi.toggle(this._bar, "JtCal-tight", w < 1080);
	JtCalUi.toggle(this._bar, "JtCal-tiny", w < 760);
	JtCalUi.toggle(this._bar, "JtCal-phone", w < 480);
};

JtCalUi.prototype._setView = function(v) {
	this._prefs.view = v;
	this._vmon = JtCal.parts(this._day);
	this._savePrefs();
	this._listDays = JtCalUi.LIST_DAYS;
	this._scrollNow = true;
	this._load();
	this._show();
};

/* go to a day; the small months follow unless it is already in them */
JtCalUi.prototype._go = function(day, scroll) {
	this._day = day;
	this._vmon = JtCal.parts(day);
	this._sel = null;
	this._barAt = null;   // another day: the pointer line of the old one is gone
	this._listDays = JtCalUi.LIST_DAYS;
	this._followMonth(day);
	this._scrollNow = scroll !== false;
	this._load();
	this._show();
};

/* the small months move only when the day is in none of them */
JtCalUi.prototype._followMonth = function(day) {
	var p = JtCal.parts(day), i, m;
	for (i = 0; i < this._prefs.months; i++) {
		m = JtCal.addMonths(this._mon, i);
		if (m.y === p.y && m.m === p.m) { return; }
	}
	this._mon = { y: p.y, m: p.m };
};

JtCalUi.prototype._step = function(n) {
	var v = this._prefs.view;
	if (v === "month") {
		this._go(JtCal.dayInMonth(JtCal.addMonths(this._vmon, n), JtCal.parts(this._day).d));
		return;
	}
	this._go(this._day + n * (v === "day" ? 1 : 7));
};

/* the days on screen */
JtCalUi.prototype._span = function() {
	var v = this._prefs.view, a;
	if (v === "list") { return { from: this._day, to: this._day + this._listDays - 1 }; }
	if (v === "month") { return JtCal.monthSpan(this._vmon, this._firstDay()); }
	if (v === "day") { return { from: this._day, to: this._day }; }
	a = JtCal.weekStart(this._day, this._firstDay());
	return { from: a, to: a + 6 };
};

/* are the appointments of all days on screen loaded? */
JtCalUi.prototype._covered = function() {
	var s = this._span(), h = this._have;
	return !!h && s.from >= h.from && s.to <= h.to;
};

/* heading of the page; brief: for a narrow toolbar */
JtCalUi.prototype._titleText = function(brief) {
	var v = this._prefs.view, s, p = brief ? "dateShort" : "dateDay";
	if (v === "list") { return this._f("listFrom", { date: this._date("dateLong", this._day) }); }
	if (v === "day") { return this._date("dateLong", this._day); }
	if (v === "month") { return this._f("monthTitle", { y: this._vmon.y, m: this._vmon.m, mon: this._names("monthNames")[this._vmon.m - 1] }); }
	s = this._span();
	return this._date(p, s.from) + " \u2013 " + this._date(p, s.to);
};

/* draw everything from the loaded data. keep: stay at the same scroll position */
JtCalUi.prototype._show = function(keep) {
	var top, key, v, act = document.activeElement, view = this._prefs.view;
	if (!this._root) { return; }
	top = this._main.scrollTop;
	key = act && this._main.contains(act) ? act.getAttribute("data-key") : null;
	for (v in this._viewBtns) {
		if (JtCal.has(this._viewBtns, v)) { JtCalUi.press(this._viewBtns[v], v === this._prefs.view); }
	}
	JtCalUi.press(this._kindBtns.appts, this._prefs.appts);
	JtCalUi.press(this._kindBtns.tasks, this._prefs.tasks);
	JtCalUi.clear(this._title);
	this._title.appendChild(document.createTextNode(this._titleText(this._root.className.indexOf("JtCal-narrow") >= 0)));
	this._title.title = this._titleText(false);
	this._showSide();
	JtCalUi.toggle(this._main, "JtCal-fill", this._isGrid());
	if (this._isGrid()) { this._pane.style.display = ""; } else { this._days = null; }   // the cells are measured
	if (view === "list") { this._showList(); } else if (view === "week") { this._showWeek(); } else if (view === "month") { this._showMonth(); } else { this._showDay(); }
	this._showPane();
	if (keep) {
		this._main.scrollTop = top;
	} else if (this._scrollNow && this._ready) {
		this._scrollNow = false;
		this._scrollToNow();
	}
	if (key) { this._focusRow(key); }
};

/* day change: "today", overdue tasks and the time line depend on it */
JtCalUi.prototype._checkDay = function() {
	var t = JtCalUi.today();
	if (t !== this._today) {
		if (this._day === this._today) {
			this._day = t;
			this._vmon = JtCal.parts(t);
			this._load();
		}
		this._today = t;
		this._show();
	}
};

/* ---------- messages ---------- */

/* opts: { error, action, label, ms } */
JtCalUi.prototype._toast = function(text, opts) {
	var U = JtCalUi, t = this._toastEl, me = this, b;
	opts = opts || {};
	window.clearTimeout(this._toastTimer);
	U.clear(t);
	U.add(t, U.el("span", "", text));
	if (opts.action) {
		U.button(t, opts.label, "JtCal-toastBtn", function() {
			me._hideToast();
			opts.action();
		});
	}
	b = U.button(t, null, "JtCal-toastX", function() { me._hideToast(); });
	U.icon(b, "close");
	b.title = this._m("closeIt");
	b.setAttribute("aria-label", b.title);
	t.className = "JtCal-toast JtCal-show" + (opts.error ? " JtCal-toastErr" : "");
	this._toastTimer = window.setTimeout(function() { me._hideToast(); }, opts.ms || (opts.error ? 9000 : 6000));
};

JtCalUi.prototype._hideToast = function() {
	window.clearTimeout(this._toastTimer);
	this._toastEl.className = "JtCal-toast";
};

JtCalUi.prototype._setStatus = function(text, error) {
	if (!this._status) { return; }
	JtCalUi.clear(this._status);
	JtCalUi.toggle(this._status, "JtCal-err", !!error);
	this._status.appendChild(document.createTextNode(text || ""));
	this._status.title = text || "";
};

JtCalUi.prototype._errText = function(err) {
	var code = String(err && err.code || "");
	if (code === "mail.INVITE_OUT_OF_DATE") { return this._m("errChanged"); }
	if (/PERM_DENIED/.test(code)) { return this._m("errDenied"); }
	if (/NO_SUCH/.test(code)) { return this._m("errGone"); }
	return this._f("errOther", { code: code || "?" });
};
