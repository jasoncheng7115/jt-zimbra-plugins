/* jt-zbr-cal: day view and list view. The height of a row follows its text, not the length of the appointment. */

JtCalUi.prototype._visible = function() {
	var on = {}, i, decl = true;
	if (!this._prefs.appts) { return []; }
	for (i = 0; i < this._cals.length; i++) {
		if (this._calOn(this._cals[i])) { on[this._cals[i].key] = true; }
	}
	try {
		decl = appCtxt.get(ZmSetting.CAL_SHOW_DECLINED_MEETINGS) !== false;
	} catch (e) {
		// not available: show them
	}
	return JtCal.visibleEvents(this._events, function(k) { return JtCal.has(on, k); }, decl, this._words);
};

/* what cannot be read must be said: a missing calendar looks like free time */
JtCalUi.prototype._warnings = function(el) {
	var bad = this._prefs.appts ? this._unread() : [];
	if (this._loadErr) { this._warning(el, this._loadErr); }
	if (bad.length) { this._warning(el, this._f("cannotRead", { names: bad.join(this._m("listSep")) })); }
};

JtCalUi.prototype._warning = function(el, text) {
	var U = JtCalUi, w = U.add(el, U.el("div", "JtCal-warn")), me = this;
	w.setAttribute("role", "alert");
	U.add(w, U.el("span", null, text));
	U.iconButton(w, "refresh", this._m("retry"), "JtCal-btn", function() { me.refresh(); });
};

/* days that are not loaded yet are not free days. Returns true when that was said */
JtCalUi.prototype._waiting = function(el) {
	if (this._covered()) { return false; }
	if (!this._loadErr) { JtCalUi.add(el, JtCalUi.el("div", "JtCal-empty", this._m("loading"))); }
	return true;
};

/* ---------- day ---------- */

JtCalUi.prototype._showDay = function() {
	var U = JtCalUi, el = this._main, now = new Date().getTime(), d, sum, rows, i, evs;
	this._shownMin = Math.floor(now / 60000);
	U.clear(el);
	this._spans = [];      // rows of the day with their minutes, and the blocks of the time bar that belong to them
	this._blocks = [];
	this._barMove = null;
	this._warnings(el);
	if (!this._ready) { return; }
	evs = this._visible();
	d = JtCal.day(evs, this._day);
	this._byKey = {};
	for (i = 0; i < d.timed.length; i++) { this._byKey[d.timed[i].e.key] = d.timed[i].e; }
	for (i = 0; i < d.allDay.length; i++) { this._byKey[d.allDay[i].key] = d.allDay[i]; }
	if (this._prefs.appts) {
		sum = JtCal.summary(d, now, JtCal.workHours(this._workPref(), JtCal.parts(this._day).w));
		this._dayHead(el, d, sum, now);
	}
	if (d.allDay.length) { this._allDay(el, d.allDay); }
	rows = JtCal.rows(d, now);
	this._nextKey = null;
	for (i = 0; i < d.timed.length && d.day === this._today; i++) {
		if (d.timed[i].s >= now) {
			this._nextKey = d.timed[i].e.key;
			break;
		}
	}
	for (i = 0; i < rows.length; i++) { this._dayRow(el, rows[i], d, now); }
	if (!d.timed.length && !d.allDay.length && !this._waiting(el)) {
		U.add(el, U.el("div", "JtCal-empty", this._m(!this._prefs.appts ? "apptsHidden" : (this._words.length ? "nothingFound" : "noAppts"))));
	}
	// drawn again (every minute) under a resting pointer: its line stays
	if (typeof this._barAt === "number" && this._barMove) { this._barMove({ clientX: this._barAt }); }
};

JtCalUi.prototype._workPref = function() {
	try {
		return appCtxt.get(ZmSetting.CAL_WORKING_HOURS);
	} catch (e) {
		return "";
	}
};

JtCalUi.prototype._dayHead = function(el, d, sum, now) {
	var U = JtCalUi, h, p, x;
	if (!d.timed.length) { return; }
	h = U.add(el, U.el("div", "JtCal-head"));
	p = U.add(h, U.el("div", "JtCal-sum"));
	x = this._n("apptCount", sum.count);
	if (d.day === this._today && sum.left) { x += this._f("apptLeft", { n: sum.left }); }
	U.add(p, U.el("span", null, x));
	if (sum.busy) { U.add(p, U.el("span", null, this._f("busyTime", { t: this._dur(sum.busy) }))); }
	if (sum.overlaps) { U.add(p, U.el("span", "JtCal-clashText", this._n("overlapCount", sum.overlaps))); }
	if (sum.gap) { U.add(p, U.el("span", null, this._f("longestGap", { a: U.time(sum.gap.s), b: U.time(sum.gap.t) }))); }
	this._timeBar(h, d, now);
};

/* the day to scale: a picture of what the rows below say in words */
JtCalUi.prototype._timeBar = function(el, d, now) {
	var U = JtCalUi, r = JtCal.barRange(d), w = U.add(el, U.el("div", "JtCal-tbox")), b = U.add(w, U.el("div", "JtCal-tbar")), hrs = U.add(w, U.el("div", "JtCal-hrs"));
	this._barHours(hrs, r);
	this._blocks = this._barFill(b, d, r, now, true);
	this._barPointer(w, b, hrs, r);
};

/* the hours below or above a time bar */
JtCalUi.prototype._barHours = function(hrs, r) {
	var span = r.to - r.from, step = span > 960 ? 120 : 60, m;
	hrs.setAttribute("aria-hidden", "true");
	for (m = r.from + step; m < r.to; m += step) { JtCalUi.add(hrs, JtCalUi.el("span", null, m / 60)).style.left = (m - r.from) / span * 100 + "%"; }
};

/* appointments of a day as blocks, to scale; lines: also the hours and tooltips. Returns [{ el, key }] */
JtCalUi.prototype._barFill = function(b, d, r, now, lines) {
	var U = JtCalUi, blocks = JtCal.barBlocks(d, r), span = r.to - r.from, out = [], m, i, s, x;
	b.setAttribute("aria-hidden", "true");
	for (m = r.from + 60; lines && m < r.to; m += 60) { U.add(b, U.el("u")).style.left = (m - r.from) / span * 100 + "%"; }
	for (i = 0; i < blocks.length; i++) {
		x = blocks[i];
		s = U.add(b, U.el("i", x.x.e.busy ? "" : "JtCal-free"));
		s.style.left = x.left + "%";
		s.style.width = x.width + "%";
		s.style.top = lines ? x.lane / x.lanes * 100 + "%" : "0";   // in a cell of the month all have the full height
		s.style.height = lines ? 100 / x.lanes + "%" : "100%";
		s.style.setProperty("--c", this._color(x.x.e.cal));
		if (lines && this._isGrid()) {
			s.setAttribute("data-appt", x.x.e.key);
			s.title = this._itemTip(x.x.e, x.x, d);
		}
		out.push({ el: s, key: x.x.e.key });
	}
	if (now >= d.from && now < d.to) {
		m = JtCal.clockMin(now);
		if (m >= r.from && m <= r.to) { U.add(b, U.el("span", "JtCal-tnow")).style.left = (m - r.from) / span * 100 + "%"; }
	}
	return out;
};

JtCalUi.STEP = 5;   // minutes: how exactly the pointer on the time bar is read

/* pointer on the time bar: a line with its time, and the rows below that hold this time are marked; click = details */
JtCalUi.prototype._barPointer = function(w, b, hrs, r) {
	var U = JtCalUi, me = this, last = -1, line = null, chip = null;
	w.onmousemove = function(ev) {
		var box = b.getBoundingClientRect(), m, x;
		if (!box.width) { return; }
		me._barAt = ev.clientX;
		m = r.from + Math.round((ev.clientX - box.left) / box.width * (r.to - r.from) / U.STEP) * U.STEP;
		m = Math.max(r.from, Math.min(r.to - U.STEP, m));
		if (m === last && line) { return; }
		last = m;
		if (!line) {
			line = U.add(b, U.el("span", "JtCal-tline"));
			chip = U.add(hrs, U.el("b", "JtCal-tchip"));
		}
		x = (m - r.from) / (r.to - r.from) * 100;
		line.style.left = x + "%";
		chip.style.left = "clamp(8px, " + x + "%, calc(100% - 8px))";
		U.clear(chip);
		chip.appendChild(document.createTextNode(JtCal.pad(Math.floor(m / 60)) + ":" + JtCal.pad(m % 60)));
		me._markMin(m);
	};
	this._barMove = w.onmousemove;
	w.onmouseleave = function() {
		me._barAt = null;
		if (line) {
			b.removeChild(line);
			hrs.removeChild(chip);
			line = chip = null;
		}
		me._markMin(-1);
	};
	w.onclick = function() {
		var i, x;
		for (i = 0; i < me._spans.length; i++) {
			x = me._spans[i];
			if (x.e && JtCal.holdsMin(x, last, U.STEP)) {
				if (me._sel !== x.e.key) { me._select(x.e); }
				return;
			}
		}
	};
};

/* mark the rows and blocks at a minute of the day (-1: none) and bring the first row into view */
JtCalUi.prototype._markMin = function(min) {
	var i, x, on, first = null, keys = [];
	for (i = 0; i < this._spans.length; i++) {
		x = this._spans[i];
		on = min >= 0 && JtCal.holdsMin(x, min, JtCalUi.STEP);
		JtCalUi.toggle(x.el, "JtCal-hit", on);
		if (on && !first) { first = x.el; }
		if (on && x.e) { keys.push(x.e.key); }
	}
	this._light(keys);
	if (first) { this._intoView(first); }
};

/* the blocks of these appointments stand out in the time bar */
JtCalUi.prototype._light = function(keys) {
	var i, j, on, any = false, bar = null;
	for (i = 0; i < this._blocks.length; i++) {
		on = false;
		for (j = 0; j < keys.length; j++) { on = on || keys[j] === this._blocks[i].key; }
		any = any || on;
		JtCalUi.toggle(this._blocks[i].el, "JtCal-lit", on);
		bar = this._blocks[i].el.parentNode;
	}
	if (bar) { JtCalUi.toggle(bar, "JtCal-dim", any); }
};

/* scroll only when the row is outside the visible part below the time bar */
JtCalUi.prototype._intoView = function(n) {
	var m = this._main, head = m.querySelector(".JtCal-head"), a = m.getBoundingClientRect(), b = n.getBoundingClientRect(), top;
	if (this._root.className.indexOf("JtCal-tiny") >= 0) { return; }
	top = head ? head.getBoundingClientRect().bottom : a.top;
	if (b.top < top) {
		m.scrollTop -= top - b.top + 6;
	} else if (b.bottom > a.bottom) {
		m.scrollTop += b.bottom - a.bottom + 6;
	}
};

JtCalUi.prototype._rowSpan = function(n, s, t, d, e) {
	var x = JtCal.minSpan(s, t, d), me = this;
	x.el = n;
	x.e = e;
	this._spans.push(x);
	if (!e) { return; }
	n.onmouseenter = function() { me._light([e.key]); };
	n.onmouseleave = function() { me._light([]); };
};

/* own private appointments keep their subject; those of others come without one */
JtCalUi.prototype._name = function(e) {
	return e.name === null ? this._m("privateAppt") : (e.name || this._m("noSubject"));
};

JtCalUi.prototype._allDay = function(el, list) {
	var U = JtCalUi, box = U.add(el, U.el("div", "JtCal-allday")), i, b;
	U.add(box, U.el("span", "JtCal-m", this._m("allDay")));
	for (i = 0; i < list.length; i++) {
		b = U.add(box, U.el("div", "JtCal-pill", this._name(list[i])));
		b.style.setProperty("--c", this._color(list[i].cal));
		this._apptRow(b, list[i], this._m("allDay") + " " + this._name(list[i]));
	}
};

JtCalUi.prototype._dayRow = function(el, r, d, now) {
	var U = JtCalUi, box = el, i, n, x;
	if (r.type === "gap") {
		n = U.add(el, U.el("div", "JtCal-r JtCal-gap"));
		U.add(n, U.el("div", "JtCal-t", U.time(r.s) + " \u2013 " + (r.t >= d.to ? "24:00" : U.time(r.t))));
		U.add(n, U.el("div", "JtCal-e", this._f("gap", { t: this._dur(r.min) })));
		this._rowSpan(n, r.s, r.t, d, null);
		return;
	}
	if (r.type === "now") {
		this._nowLine(el, now, r.next);
		return;
	}
	if (r.group.overlap) {
		box = U.add(el, U.el("div", "JtCal-grp"));
		U.add(box, U.el("div", "JtCal-gh", this._f("overlapAt", { a: U.time(r.group.overlap.s), b: r.group.overlap.t >= d.to ? "24:00" : U.time(r.group.overlap.t) })));
	}
	for (i = 0; i < r.group.items.length; i++) {
		x = r.group.items[i];
		this._timedRow(box, x, d, now);
	}
};

JtCalUi.prototype._nowLine = function(el, now, next) {
	var U = JtCalUi, n = U.add(el, U.el("div", "JtCal-now")), t;
	U.add(n, U.el("span", null, this._f("nowAt", { t: U.time(now) })));
	t = U.add(n, U.el("div"));
	if (next !== null) { U.add(t, U.el("span", null, this._f("untilNext", { t: this._dur(next) }))); }
	U.add(t, U.el("i"));
};

JtCalUi.prototype._timedRow = function(box, x, d, now) {
	var U = JtCalUi, e = x.e, rg = U.range(x, d), past = x.t <= now, run = x.s <= now && now < x.t, n, t, c;
	n = U.add(box, U.el("div", "JtCal-r JtCal-ev" + (past ? " JtCal-past" : "") + (run || e.key === this._nextKey ? " JtCal-nx" : "")));
	n.style.setProperty("--c", this._color(e.cal));
	t = U.add(n, U.el("div", "JtCal-t", rg[0]));
	if (x.t > x.s) { U.add(t, U.el("small", null, " \u2013 " + rg[1])); }
	c = U.add(n, U.el("div", "JtCal-e"));
	this._apptText(c, e, false);
	if (x.fromBefore) { U.add(c, U.el("span", "JtCal-tag", this._m("fromBefore"))); }
	if (x.toNext) { U.add(c, U.el("span", "JtCal-tag", this._m("toNext"))); }
	if (run) { U.add(c, U.el("span", "JtCal-tag JtCal-run", this._f("runningLeft", { t: this._dur(Math.max(1, Math.ceil((x.t - now) / 60000))) }))); }
	U.add(n, U.el("div", "JtCal-d", x.t > x.s ? this._dur(Math.round((x.t - x.s) / 60000)) : ""));
	this._apptRow(n, e, rg.join(" - ") + " " + this._name(e) + (e.loc ? ", " + e.loc : ""));
	this._rowSpan(n, x.s, x.t, d, e);
};

/* subject, tags, place, marks */
JtCalUi.prototype._apptText = function(c, e, withCal) {
	var U = JtCalUi, i, more = [];
	U.add(c, U.el("span", "JtCal-s" + (e.status === "CANC" || e.ptst === "DE" ? " JtCal-canc" : ""), this._name(e)));
	for (i = 0; i < e.tagNames.length && i < 6; i++) { U.add(c, U.el("span", "JtCal-tag", e.tagNames[i])); }
	if (e.ptst === "NE") { U.add(c, U.el("span", "JtCal-tag", this._m("notAnswered"))); }
	if (e.ptst === "DE") { U.add(c, U.el("span", "JtCal-tag", this._m("declined"))); }
	if (e.ptst === "TE") { U.add(c, U.el("span", "JtCal-tag", this._m("tentative"))); }
	if (e.loc) { more.push(e.loc); }
	if (withCal && e.cal && e.cal.id !== "10") { more.push(this._calName(e.cal)); }
	if (more.length) { U.add(c, U.el("span", "JtCal-m JtCal-loc", more.join(" \u00b7 "))); }
	if (e.recur) { this._mark(c, "recur", "repeats"); }
	if (e.priv && e.name !== null) { this._mark(c, "lock", "isPrivate"); }
};

JtCalUi.prototype._mark = function(c, icon, key) {
	var s = JtCalUi.add(c, JtCalUi.el("span", "JtCal-mk"));
	s.title = this._m(key);
	s.setAttribute("role", "img");
	s.setAttribute("aria-label", s.title);
	JtCalUi.icon(s, icon);
};

/* make a row act as an appointment: click = details, double click or Enter twice = Zimbra's editor */
JtCalUi.prototype._apptRow = function(n, e, label) {
	var me = this;
	n.tabIndex = 0;
	n.setAttribute("role", "button");
	n.setAttribute("data-key", e.key);
	n.setAttribute("aria-label", label);
	JtCalUi.toggle(n, "JtCal-sel", this._sel === e.key);
	n.onclick = function() { if (!JtCalUi.selecting()) { me._select(e); } };
	n.ondblclick = function() { me._openAppt(e); };
};

/* the click that ends selecting text is not a click on the row */
JtCalUi.selecting = function() {
	var s = window.getSelection ? window.getSelection() : null;
	return !!(s && s.type === "Range" && String(s).length > 1);
};

/* keys on a row in box (the middle or the right side) */
JtCalUi.prototype._rowKey = function(ev, box) {
	var t = ev.target, key = t && t.getAttribute ? t.getAttribute("data-key") : null, e, a, i;
	if (!key || t.getAttribute("role") !== "button") { return; }
	if (t.getAttribute("data-day")) {
		this._dayKey(ev, +t.getAttribute("data-day"));
		return;
	}
	if (ev.keyCode === 13 || ev.keyCode === 32) {
		e = this._byKey[key];
		ev.preventDefault();
		ev.stopPropagation();
		if (e && this._sel === key && ev.keyCode === 13) { this._openAppt(e); } else if (e) { this._select(e); }
	} else if (ev.keyCode === 38 || ev.keyCode === 40) {
		a = box.querySelectorAll("[role=button][data-key]");
		for (i = 0; i < a.length; i++) {
			if (a[i] === t && a[i + ev.keyCode - 39]) {
				ev.preventDefault();
				ev.stopPropagation();
				a[i + ev.keyCode - 39].focus();
				return;
			}
		}
	}
};

JtCalUi.prototype._focusRow = function(key) {
	if (!this._focusIn(this._main, key) && this._isGrid()) { this._focusIn(this._tks, key); }
};

/* today: bring the time line into view; other days: the top */
JtCalUi.prototype._scrollToNow = function() {
	var el = this._main, n = el.querySelector(".JtCal-now") || el.querySelector(".JtCal-nx"), y;
	if (this._isGrid()) {
		el.scrollTop = 0;
		n = el.querySelector(".JtCal-sel");
		if (n && n.getBoundingClientRect().bottom > el.getBoundingClientRect().bottom) { n.scrollIntoView({ block: "nearest" }); }
		return;
	}
	el.scrollTop = 0;
	if (!n || this._day !== this._today) { return; }
	y = n.getBoundingClientRect().top - el.getBoundingClientRect().top;
	if (y > el.clientHeight * 0.6) { el.scrollTop = y - el.clientHeight * 0.35; }
};

/* ---------- list ---------- */

JtCalUi.prototype._showList = function() {
	var U = JtCalUi, el = this._main, now = new Date().getTime(), evs, tasks, done, late, i, day, any = false, me = this, box;
	this._shownMin = Math.floor(now / 60000);
	U.clear(el);
	this._warnings(el);
	if (!this._ready) { return; }
	this._byKey = {};
	evs = this._visible();
	tasks = this._shownTasks(false);
	done = this._prefs.done ? this._shownTasks(true) : [];
	late = JtCal.taskSections(tasks, this._today).late;
	if (late.length && this._day <= this._today) {
		any = true;
		U.add(el, U.el("h2", "JtCal-dh JtCal-late", this._m("overdue"))).appendChild(U.el("small", null, this._n("taskCount", late.length)));
		for (i = 0; i < late.length && i < this._cut("late", late.length); i++) { this._listTask(el, late[i], true); }
		if (late.length > U.CUT + 1) { this._more(U.add(el, U.el("div", "JtCal-moreRow")), "late", late.length); }
	}
	for (i = 0; i < this._listDays; i++) {
		day = this._day + i;
		if (this._listDay(el, day, evs, tasks, done, now)) { any = true; }
	}
	if (!this._waiting(el) && !any) { U.add(el, U.el("div", "JtCal-empty", this._m(this._words.length ? "nothingFound" : "nothingInList"))); }
	box = U.add(el, U.el("div", "JtCal-moreBox"));
	U.add(box, U.el("span", "JtCal-m", this._f("listTo", { date: this._date("dateLong", this._day + this._listDays - 1) })));
	if (this._listDays < U.LIST_MAX) {
		U.button(box, this._f("moreDays", { n: U.LIST_DAYS }), "JtCal-btn", function() {
			me._listDays = Math.min(U.LIST_MAX, me._listDays + U.LIST_DAYS);
			me._load();
			me._show(true);
		});
	}
};

/* one day of the list; days without anything are left out (except today) */
JtCalUi.prototype._listDay = function(el, day, evs, tasks, done, now) {
	var U = JtCalUi, d = JtCal.day(evs, day), due = JtCal.tasksDue(tasks, day), fin = JtCal.tasksDue(done, day), h, i, t, info = [], line;
	if (day < this._today) { due = []; }   // listed under "Overdue"
	due = due.concat(fin);
	if (!d.timed.length && !d.allDay.length && !due.length && day !== this._today) { return false; }
	h = U.add(el, U.el("h2", "JtCal-dh", this._date("dateLong", day) + (day === this._today ? " " + this._m("today") : "")));
	if (this._prefs.appts) { info.push(this._n("apptCount", d.timed.length + d.allDay.length)); }
	if (due.length) { info.push(this._n("taskCount", due.length)); }
	U.add(h, U.el("small", null, info.join(this._m("listSep"))));
	for (i = 0; i < due.length; i++) { this._listTask(el, due[i], false); }
	for (i = 0; i < d.allDay.length; i++) { this._listAppt(el, d.allDay[i], this._m("allDay"), "", false, false); }
	line = day === this._today && this._prefs.appts;
	for (i = 0; i < d.timed.length; i++) {
		t = d.timed[i];
		if (line && t.s > now) {
			this._nowLine(el, now, Math.max(1, Math.ceil((t.s - now) / 60000)));
			line = false;
		}
		this._listAppt(el, t.e, U.range(t, d).join(" \u2013 "), t.t > t.s ? this._dur(Math.round((t.t - t.s) / 60000)) : "", t.clash, t.t <= now);
	}
	if (line) { this._nowLine(el, now, null); }
	return true;
};

JtCalUi.prototype._listAppt = function(el, e, time, dur, clash, past) {
	var U = JtCalUi, n = U.add(el, U.el("div", "JtCal-li" + (past ? " JtCal-past" : ""))), c;
	n.style.setProperty("--c", this._color(e.cal));
	U.add(n, U.el("div", "JtCal-t", time));
	U.add(n, U.el("div", "JtCal-d", dur));
	c = U.add(n, U.el("div", "JtCal-x"));
	this._apptText(c, e, true);
	if (clash) { U.add(c, U.el("span", "JtCal-tag JtCal-clash", this._m("overlaps"))); }
	this._byKey[e.key] = e;
	this._apptRow(n, e, time + " " + this._name(e) + (e.loc ? ", " + e.loc : ""));
};

JtCalUi.prototype._listTask = function(el, card, late) {
	var U = JtCalUi, n = U.add(el, U.el("div", "JtCal-li")), x, t;
	t = U.add(n, U.el("div", "JtCal-t" + (late ? " JtCal-late" : "")));
	if (late) {
		U.add(t, U.el("span", null, this._f("dueOn", { date: this._date("dateShort", JtCal.parseYmd(card.due)) })));
	} else {
		U.add(t, U.el("span", null, this._m(card.status === "COMP" ? "taskCompleted" : "dueThisDay")));
	}
	U.add(n, U.el("div", "JtCal-d"));
	x = U.add(n, U.el("div", "JtCal-x JtCal-k"));
	this._taskCircle(x, card);
	this._taskName(x, card);
	U.add(x, U.el("span", "JtCal-m", this._listName(card)));
};
