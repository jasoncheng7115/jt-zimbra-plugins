/*
 * jt-zbr-cal: week view and month view. Both show a summary of every day; the day that was picked is listed in full on
 * the right (_showDayList), so a day with many appointments stays readable.
 */

/* ---------- common ---------- */

JtCalUi.prototype._isGrid = function() {
	return this._prefs.view === "week" || this._prefs.view === "month";
};

/* the days on screen with their appointments; null while they are being loaded (never shown as free days) */
JtCalUi.prototype._gridDays = function(s) {
	var by, out = {}, k;
	if (!this._covered()) { return null; }
	by = JtCal.byDay(this._visible(), s.from, s.to);
	for (k = s.from; k <= s.to; k++) { out[k] = JtCal.day(by[k], k); }
	return out;
};

/* what both views begin with. Returns false when there is nothing to draw yet */
JtCalUi.prototype._gridStart = function(el) {
	this._shownMin = Math.floor(new Date().getTime() / 60000);
	JtCalUi.clear(el);
	this._spans = [];
	this._blocks = [];
	this._barMove = null;
	this._days = null;
	this._byKey = {};
	this._warnings(el);
	if (!this._ready) { return false; }
	this._days = this._gridDays(this._span());
	this._dayKeys();
	this._gridNote(el);
	return true;
};

/* a line above the days when they alone would be misunderstood */
JtCalUi.prototype._gridNote = function(el) {
	var key = null, k;
	if (!this._days) {
		key = this._loadErr ? null : "loading";
	} else if (!this._prefs.appts) {
		key = "apptsHidden";
	} else if (this._words.length) {
		key = this._tasksIn(this._span()) ? null : "nothingFound";
		for (k in this._days) {
			if (JtCal.has(this._days, k) && this._days[k].timed.length + this._days[k].allDay.length) { key = null; }
		}
	}
	if (key) { JtCalUi.add(el, JtCalUi.el("div", "JtCal-note", this._m(key))); }
};

JtCalUi.prototype._tasksIn = function(s) {
	var a = this._shownTasks(false), i, due;
	for (i = 0; i < a.length; i++) {
		due = JtCal.parseYmd(a[i].due);
		if (due !== null && due >= s.from && due <= s.to) { return true; }
	}
	return false;
};

/* the appointments that can be selected: those of the picked day */
JtCalUi.prototype._dayKeys = function() {
	var d = this._days && this._days[this._day], i;
	this._byKey = {};
	if (!d) { return; }
	for (i = 0; i < d.timed.length; i++) { this._byKey[d.timed[i].e.key] = d.timed[i].e; }
	for (i = 0; i < d.allDay.length; i++) { this._byKey[d.allDay[i].key] = d.allDay[i]; }
};

/* pick a day, and with key one of its appointments. The days are not drawn again: a double click needs the same element */
JtCalUi.prototype._pick = function(day, key) {
	var a = this._main.querySelectorAll("[data-day]"), i, on, seen = this._mon;
	this._editing = false;
	this._day = day;
	this._sel = key || null;
	for (i = 0; i < a.length; i++) {
		on = +a[i].getAttribute("data-day") === day;
		JtCalUi.toggle(a[i], "JtCal-sel", on);
		a[i].setAttribute("aria-pressed", on ? "true" : "false");
		a[i].tabIndex = on ? 0 : -1;
	}
	this._dayKeys();
	this._followMonth(day);
	if (seen !== this._mon && this._calsLoaded) { this._loadMarks(); }
	this._showSide();
	this._showPane();
	this._showSel();
	this._paneNear();
};

/* the details above the list took a part of its room: keep the selected row in sight */
JtCalUi.prototype._showSel = function() {
	var n = this._sel && this._isGrid() ? this._tks.querySelector(".JtCal-sel") : null;
	if (n) { n.scrollIntoView({ block: "nearest" }); }
};

/* narrow page: the list of the day is below the days; bring it into view when nothing of it can be seen */
JtCalUi.prototype._paneNear = function() {
	if (this._root.className.indexOf("JtCal-tiny") < 0) { return; }
	if (this._pane.getBoundingClientRect().top > this._root.getBoundingClientRect().bottom - 90) { this._pane.scrollIntoView(); }
};

JtCalUi.prototype._openDay = function(day) {
	this._day = day;
	this._sel = null;
	this._setView("day");
};

/* an element that stands for a day */
JtCalUi.prototype._dayBox = function(parent, cls, day, label) {
	var n = JtCalUi.add(parent, JtCalUi.el("div", cls)), on = day === this._day;
	n.setAttribute("role", "button");
	n.setAttribute("data-day", day);
	n.setAttribute("data-key", "D" + day);
	n.setAttribute("aria-label", label);
	n.setAttribute("aria-pressed", on ? "true" : "false");
	n.tabIndex = on ? 0 : -1;   // one stop for the Tab key; the arrow keys move between the days
	JtCalUi.toggle(n, "JtCal-sel", on);
	return n;
};

/* clicks on the days: one handler for all of them. An appointment in a day picks both */
JtCalUi.prototype._gridClicks = function(box) {
	var me = this;
	box.onclick = function(ev) {
		var at = JtCalUi.dayAt(ev.target, box);
		if (at) { me._pick(at.day, at.key); }
	};
	box.ondblclick = function(ev) {
		var at = JtCalUi.dayAt(ev.target, box), e = at && at.key ? me._byKey[at.key] : null;
		if (e) { me._openAppt(e); } else if (at) { me._openDay(at.day); }
	};
};

/* { day, key } of what was clicked, or null */
JtCalUi.dayAt = function(n, box) {
	var key = null;
	while (n && n !== box && n.getAttribute) {
		if (!key) { key = n.getAttribute("data-appt"); }
		if (n.getAttribute("data-day")) { return { day: +n.getAttribute("data-day"), key: key }; }
		n = n.parentNode;
	}
	return null;
};

/* keys on a day: arrows move, Enter or Space picks it, Enter on the picked one opens the day view */
JtCalUi.prototype._dayKey = function(ev, day) {
	var k = ev.keyCode, month = this._prefs.view === "month", by = 0;
	if (k === 13 || k === 32) {
		ev.preventDefault();
		ev.stopPropagation();
		if (k === 13 && day === this._day) { this._openDay(day); } else { this._pick(day, null); }
		return;
	}
	if (k === 38) { by = month ? -7 : -1; }
	if (k === 40) { by = month ? 7 : 1; }
	if (k === 37 && month) { by = -1; }
	if (k === 39 && month) { by = 1; }
	if (!by) { return; }
	ev.preventDefault();
	ev.stopPropagation();
	this._focusRow("D" + (day + by));
};

/* "20 appointments", "3 tasks due", ... of a day as texts: [{ text, cls }] */
JtCalUi.prototype._dayFacts = function(day, sum, due) {
	var out = [], x;
	if (sum && sum.count) {
		x = this._n("apptCount", sum.count);
		if (day === this._today && sum.left && sum.left < sum.count) { x += this._f("apptLeft", { n: sum.left }); }
		out.push({ text: x, cls: "JtCal-strong" });
		if (sum.busy) { out.push({ text: this._f("busyTime", { t: this._dur(sum.busy) }), cls: "" }); }
	}
	if (due) { out.push({ text: this._n(day < this._today ? "tasksLate" : "tasksDue", due), cls: day < this._today ? "JtCal-late" : "JtCal-taskText" }); }
	if (sum && sum.overlaps) { out.push({ text: this._n("overlapCount", sum.overlaps), cls: "JtCal-clashText" }); }
	return out;
};

JtCalUi.prototype._dayLabel = function(day, facts) {
	var a = [this._date("dateLong", day) + (day === this._today ? " " + this._m("today") : "")], i;
	for (i = 0; i < facts.length; i++) { a.push(facts[i].text); }
	return a.join(this._m("listSep"));
};

JtCalUi.prototype._daySum = function(d, now) {
	return JtCal.summary(d, now, JtCal.workHours(this._workPref(), JtCal.parts(d.day).w));
};

JtCalUi.prototype._isWorkday = function(day) {
	return !!JtCal.workHours(this._workPref(), JtCal.parts(day).w);
};

/* time in front of an appointment; one from the day before shows when it ends here */
JtCalUi.prototype._itemTime = function(x, d) {
	if (!x.fromBefore) { return JtCalUi.time(x.s); }
	return x.toNext || x.t >= d.to ? this._m("allDay") : this._f("untilTime", { t: JtCalUi.time(x.t) });
};

/* everything about an appointment in one line, as tooltip. x: its part on the day, null for all-day ones */
JtCalUi.prototype._itemTip = function(e, x, d) {
	var t = (x ? JtCalUi.range(x, d).join(" \u2013 ") : this._m("allDay")) + "  " + this._name(e), more = [];
	if (e.loc) { more.push(e.loc); }
	if (e.cal) { more.push(this._calName(e.cal)); }
	return more.length ? t + "\n" + more.join(" \u00b7 ") : t;
};

/* ---------- week ---------- */

JtCalUi.prototype._showWeek = function() {
	var U = JtCalUi, el = this._main, now = new Date().getTime(), s = this._span(), box, r, k, list = [], hd;
	if (!this._gridStart(el)) { return; }
	if (this._today >= s.from && this._today <= s.to) { this._lateStrip(el); }
	box = U.add(el, U.el("div", "JtCal-week"));
	if (this._days) {
		for (k = s.from; k <= s.to; k++) { list.push(this._days[k]); }
	}
	r = JtCal.commonRange(list);
	hd = U.add(box, U.el("div", "JtCal-whd"));
	U.add(hd, U.el("div"));
	this._barHours(U.add(hd, U.el("div", "JtCal-hrs")), r);
	for (k = s.from; k <= s.to; k++) { this._weekRow(box, k, r, now); }
	this._gridClicks(box);
};

/* overdue tasks stand above the week: they belong to no day of it, and are not counted as today's */
JtCalUi.prototype._lateStrip = function(el) {
	var U = JtCalUi, late = JtCal.taskSections(this._shownTasks(false), this._today).late, box, list, i, n;
	if (!late.length) { return; }
	box = U.add(el, U.el("div", "JtCal-od"));
	U.add(box, U.el("b", "JtCal-late", this._m("overdue") + " " + late.length));
	list = U.add(box, U.el("div", "JtCal-odl"));
	for (i = 0; i < late.length && i < this._cut("late", late.length); i++) {
		n = U.add(list, U.el("span", "JtCal-odt"));
		this._taskCircle(n, late[i]);
		this._taskName(n, late[i]);
		U.add(n, U.el("span", "JtCal-m", this._date("dateShort", JtCal.parseYmd(late[i].due))));
	}
	this._more(list, "late", late.length);
};

JtCalUi.prototype._weekRow = function(box, day, r, now) {
	var U = JtCalUi, d = this._days ? this._days[day] : null, due = JtCal.tasksDue(this._shownTasks(false), day).length, sum = d ? this._daySum(d, now) : null, facts, n, h, c, b, i;
	facts = this._dayFacts(day, sum, due);
	n = this._dayBox(box, "JtCal-wr" + (this._isWorkday(day) ? "" : " JtCal-off") + (day === this._today ? " JtCal-isToday" : ""), day, this._dayLabel(day, facts));
	h = U.add(n, U.el("div", "JtCal-wd"));
	U.add(h, U.el("b", null, this._date("dateWeekday", day)));
	if (day === this._today) { U.add(h, U.el("em", null, this._m("today"))); }
	U.add(h, U.el("small", null, this._date("dateMonthDay", day)));
	c = U.add(n, U.el("div", "JtCal-wc"));
	b = U.add(c, U.el("div", "JtCal-tbar"));
	if (!d) { return; }
	this._barFill(b, d, r, now, true);
	c = U.add(c, U.el("div", "JtCal-wtext"));
	h = U.add(c, U.el("div", "JtCal-wl"));
	for (i = 0; i < facts.length; i++) { U.add(h, U.el("span", facts[i].cls, facts[i].text)); }
	if (sum.gap) { U.add(h, U.el("span", null, this._f("longestGap", { a: U.time(sum.gap.s), b: U.time(sum.gap.t) }))); }
	if (!sum.count && this._prefs.appts) { U.add(h, U.el("span", null, this._m("noApptsShort"))); }
	this._weekItems(c, d);
};

/* three by name: all-day ones (two at most) and the longest; all others are in the time bar above and in the list on the right */
JtCalUi.prototype._weekItems = function(c, d) {
	var U = JtCalUi, n = Math.min(d.allDay.length, d.timed.length ? 2 : 3), a = JtCal.longest(d, 3 - n), box, i;
	if (!a.length && !d.allDay.length) { return; }
	box = U.add(c, U.el("div", "JtCal-lg"));
	for (i = 0; i < n; i++) { this._weekItem(box, d.allDay[i], null, d); }
	for (i = 0; i < a.length; i++) { this._weekItem(box, a[i].e, a[i], d); }
};

JtCalUi.prototype._weekItem = function(box, e, x, d) {
	var U = JtCalUi, n = U.add(box, U.el("span", "JtCal-lgi"));
	n.style.setProperty("--c", this._color(e.cal));
	n.setAttribute("data-appt", e.key);
	n.title = this._itemTip(e, x, d);
	U.add(n, U.el("span", "JtCal-m JtCal-num", x ? this._itemTime(x, d) : this._m("allDay")));
	U.add(n, U.el("span", e.status === "CANC" || e.ptst === "DE" ? "JtCal-canc" : "", " " + this._name(e)));
};

/* ---------- month ---------- */

JtCalUi.CELL_MIN = 92;    // pixels: lowest row of the month view
JtCalUi.CELL_LINE = 20;   // pixels: one line in a cell

JtCalUi.prototype._showMonth = function() {
	var U = JtCalUi, el = this._main, now = new Date().getTime(), s = this._span(), names, box, k, list = [], g = {}, i;
	if (!this._gridStart(el)) { return; }
	this._cellFit(g, (s.to - s.from + 1) / 7);
	this._monthFit = g.key;
	if (this._days) {
		for (k = s.from; k <= s.to; k++) { list.push(this._days[k]); }
	}
	g.range = JtCal.commonRange(list);
	g.now = now;
	g.tasks = this._shownTasks(false);
	box = U.add(el, U.el("div", "JtCal-mo" + (g.small ? " JtCal-moSmall" : "")));
	box.style.gridTemplateRows = "auto repeat(" + (s.to - s.from + 1) / 7 + ", minmax(" + (g.small ? 58 : U.CELL_MIN) + "px, 1fr))";
	names = this._names(g.wide ? "weekdays" : "weekdaysShort");
	for (i = 0; i < 7; i++) { U.add(box, U.el("div", "JtCal-mw", names[JtCal.parts(s.from + i).w])); }
	for (k = s.from; k <= s.to; k++) { this._cell(box, k, g); }
	this._gridClicks(box);
};

/* room in a cell: g.lines; g.wide: also a time in front of the subject; g.small: only the number */
JtCalUi.prototype._cellFit = function(g, weeks) {
	var el = this._main, h = el.clientHeight - 29, w = el.clientWidth / 7, i, high;
	for (i = 0; i < el.childNodes.length; i++) { h -= el.childNodes[i].offsetHeight; }
	high = Math.max(JtCalUi.CELL_MIN, this._root.className.indexOf("JtCal-tiny") >= 0 ? 0 : Math.floor(h / weeks));
	g.lines = Math.max(3, Math.floor((high - 31) / JtCalUi.CELL_LINE));
	g.small = w < 68;
	g.wide = w >= 100;
	g.key = g.lines + "|" + g.small + "|" + g.wide;
};

/* the window has another size: other things may fit */
JtCalUi.prototype._refit = function() {
	if (this._ready && this._isGrid() && this._main.firstChild) { this._show(true); }
};

JtCalUi.prototype._cell = function(box, day, g) {
	var U = JtCalUi, d = this._days ? this._days[day] : null, p = JtCal.parts(day), other = p.m !== this._vmon.m, due = JtCal.tasksDue(g.tasks, day), sum = d ? this._daySum(d, g.now) : null, facts, n, h, plan;
	facts = this._dayFacts(day, sum, due.length);
	n = this._dayBox(box, "JtCal-mc" + (other ? " JtCal-other" : ""), day, this._dayLabel(day, facts));
	h = U.add(n, U.el("div", "JtCal-mn"));
	U.add(h, U.el("b", day === this._today ? "JtCal-isToday" : "", other || p.d === 1 ? this._date("dateShort", day) : p.d));
	if (!d) { return; }
	if (g.small) {
		this._cellSmall(n, d, g, sum, due.length, day);
		return;
	}
	plan = JtCal.cellPlan(sum.count, due.length, g.lines);
	if (plan.many) {
		if (d.allDay.length) { this._cellItem(h, d.allDay[0], null, d, g); }
		this._cellMany(n, d, g, sum, due.length, facts);
		return;
	}
	this._cellItems(n, d, g, plan, sum);
	this._cellTasks(n, due, plan, day);
	if (sum.overlaps && plan.appts + (plan.more ? 1 : 0) + (plan.names ? due.length : (due.length ? 1 : 0)) < g.lines) {
		this._cellClash(n, sum.overlaps);
	}
};

JtCalUi.prototype._cellClash = function(n, count) {
	JtCalUi.add(n, JtCalUi.el("div", "JtCal-ml JtCal-clashText", this._n("overlapShort", count))).title = this._n("overlapCount", count);
};

/* number of tasks due, with the circle that marks a task */
JtCalUi.prototype._cellDue = function(n, count, late) {
	var U = JtCalUi, t = U.add(n, U.el("div", "JtCal-ml JtCal-mt " + (late ? "JtCal-late" : "JtCal-taskText")));
	U.add(t, U.el("i"));
	U.add(t, U.el("span", null, n.className === "JtCal-mn" ? count : this._f(late ? "cellLate" : "cellDue", { n: count })));
	t.title = this._n(late ? "tasksLate" : "tasksDue", count);
	return t;
};

JtCalUi.prototype._cellItems = function(n, d, g, plan, sum) {
	var i, left = plan.appts;
	for (i = 0; i < d.allDay.length && left > 0; i++, left--) { this._cellItem(n, d.allDay[i], null, d, g); }
	for (i = 0; i < d.timed.length && left > 0; i++, left--) { this._cellItem(n, d.timed[i].e, d.timed[i], d, g); }
	if (plan.more) { JtCalUi.add(n, JtCalUi.el("div", "JtCal-ml JtCal-mm", this._f("moreItems", { n: plan.more }))); }
};

JtCalUi.prototype._cellItem = function(n, e, x, d, g) {
	var U = JtCalUi, i = U.add(n, U.el("div", "JtCal-ml JtCal-mi" + (x ? "" : " JtCal-ma")));
	i.style.setProperty("--c", this._color(e.cal));
	i.setAttribute("data-appt", e.key);
	i.title = this._itemTip(e, x, d);
	if (x && g.wide) { U.add(i, U.el("span", "JtCal-num JtCal-soft", this._itemTime(x, d) + " ")); }
	U.add(i, U.el("span", e.status === "CANC" || e.ptst === "DE" ? "JtCal-canc" : "", this._name(e)));
};

/* tasks due on the day: by name when there is room, else their number */
JtCalUi.prototype._cellTasks = function(n, due, plan, day) {
	var U = JtCalUi, late = day < this._today, i, t;
	if (!due.length) { return; }
	if (!plan.names) {
		this._cellDue(n, due.length, late);
		return;
	}
	for (i = 0; i < due.length; i++) {
		t = U.add(n, U.el("div", "JtCal-ml JtCal-mt" + (late ? " JtCal-late" : "")));
		U.add(t, U.el("i"));
		U.add(t, U.el("span", null, due[i].subject || this._m("noSubject")));
		t.title = this._m(late ? "overdue" : "dueThisDay") + "  " + due[i].subject;
	}
};

/* a crowded day: how many, and when */
JtCalUi.prototype._cellMany = function(n, d, g, sum, due, facts) {
	var U = JtCalUi, h = U.add(n, U.el("div", "JtCal-big")), i, t = [], late = d.day < this._today;
	U.add(h, U.el("strong", null, sum.count));
	U.add(h, U.el("span", null, this._m("apptWord")));
	for (i = 0; i < facts.length; i++) { t.push(facts[i].text); }
	h.title = t.join("\n");
	this._barFill(U.add(n, U.el("div", "JtCal-tbar")), d, g.range, g.now, false);
	if (sum.overlaps) { this._cellClash(n, sum.overlaps); }
	if (due && sum.overlaps && g.lines < 4) {   // no line left: circle and number next to the date
		this._cellDue(n.firstChild, due, late);
	} else if (due) {
		this._cellDue(n, due, late);
	}
};

/* very narrow cells: number, time bar, a circle when tasks are due */
JtCalUi.prototype._cellSmall = function(n, d, g, sum, due, day) {
	var U = JtCalUi, h;
	if (due) { U.add(n.firstChild, U.el("i", "JtCal-ring" + (day < this._today ? " JtCal-late" : ""))); }
	if (!sum.count) { return; }
	h = U.add(n, U.el("div", "JtCal-big"));
	U.add(h, U.el("strong", null, sum.count));
	this._barFill(U.add(n, U.el("div", "JtCal-tbar")), d, g.range, g.now, false);
};

/* ---------- the picked day, listed in full on the right ---------- */

JtCalUi.prototype._showDayList = function(el) {
	var U = JtCalUi, day = this._day, d = this._days && this._days[day], due = JtCal.tasksDue(this._shownTasks(false), day), fin = this._prefs.done ? JtCal.tasksDue(this._shownTasks(true), day) : [], now = new Date().getTime(), facts, h, i, n, me = this;
	h = U.add(el, U.el("div", "JtCal-pdh"));
	U.add(h, U.el("h1", null, this._date("dateLong", day)));
	n = U.iconButton(h, "day", this._m("openDay"), "JtCal-btn", function() { me._openDay(me._day); });
	n.setAttribute("data-key", "openDay");
	if (!d) {
		U.add(el, U.el("div", "JtCal-empty", this._loadErr || !this._ready ? "" : this._m("loading")));
		return;
	}
	facts = this._dayFacts(day, this._daySum(d, now), due.length);
	n = U.add(el, U.el("div", "JtCal-m JtCal-pfacts"));
	for (i = 0; i < facts.length; i++) { U.add(n, U.el("span", facts[i].cls === "JtCal-strong" ? "" : facts[i].cls, facts[i].text)); }
	if (due.length + fin.length) {
		U.add(U.add(el, U.el("h2", day < this._today && due.length ? "JtCal-late" : "", this._m("dueOnDay") + " ")), U.el("em", null, due.length + fin.length));
		due = due.concat(fin);
		for (i = 0; i < due.length; i++) { this._taskRow(el, due[i], day < this._today && due[i].status !== "COMP"); }
	}
	if (this._prefs.appts) { this._dayAppts(el, d, now); }
	this._otherLate(el, day);
};

JtCalUi.prototype._dayAppts = function(el, d, now) {
	var U = JtCalUi, n = d.allDay.length + d.timed.length, i, x;
	if (!n) {
		U.add(el, U.el("div", "JtCal-empty", this._m(this._words.length ? "nothingFound" : "noAppts")));
		return;
	}
	U.add(U.add(el, U.el("h2", null, this._m("showAppts") + " ")), U.el("em", null, n));
	for (i = 0; i < d.allDay.length; i++) { this._dayAppt(el, d.allDay[i], this._m("allDay"), null, d, false); }
	for (i = 0; i < d.timed.length; i++) {
		x = d.timed[i];
		this._dayAppt(el, x.e, this._itemTime(x, d), x, d, x.t <= now);
	}
};

JtCalUi.prototype._dayAppt = function(el, e, time, x, d, past) {
	var U = JtCalUi, n = U.add(el, U.el("div", "JtCal-pi" + (past ? " JtCal-past" : ""))), t, c;
	n.style.setProperty("--c", this._color(e.cal));
	t = U.add(n, U.el("div", "JtCal-t", time));
	c = U.add(n, U.el("div", "JtCal-x"));
	if (x && x.t > x.s) { t.title = U.range(x, d).join(" \u2013 "); }
	this._apptText(c, e, true);
	if (x && x.clash) { U.add(c, U.el("span", "JtCal-tag JtCal-clash", this._m("overlaps"))); }
	if (x && x.toNext) { U.add(c, U.el("span", "JtCal-tag", this._m("toNext"))); }
	this._apptRow(n, e, (x ? U.range(x, d).join(" \u2013 ") : time) + " " + this._name(e) + (e.loc ? ", " + e.loc : ""));
};

/* month with today in it: overdue tasks may lie in an earlier month, so they are listed below the day */
JtCalUi.prototype._otherLate = function(el, day) {
	var s = this._span(), a, out = [], i, own = JtCal.ymd(day);
	if (this._prefs.view !== "month" || this._today < s.from || this._today > s.to) { return; }
	a = JtCal.taskSections(this._shownTasks(false), this._today).late;
	for (i = 0; i < a.length; i++) {
		if (a[i].due !== own) { out.push(a[i]); }
	}
	this._taskSection(el, "late", out, true);
};
