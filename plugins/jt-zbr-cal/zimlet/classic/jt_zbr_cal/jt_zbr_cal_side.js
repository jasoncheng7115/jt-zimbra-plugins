/* jt-zbr-cal: left side - one or two small months, calendars, task lists */

JtCalUi.prototype._showSide = function() {
	var U = JtCalUi, el = this._side, top = el.scrollTop, n = this._prefs.months, i, g, act = document.activeElement, focus = null;
	if (act && el.contains(act)) { focus = act.getAttribute("data-key"); }
	U.clear(el);
	for (i = 0; i < n; i++) { this._month(el, JtCal.addMonths(this._mon, i), i === 0, i === n - 1); }
	g = U.add(el, U.el("div", "JtCal-seg JtCal-months"));
	g.setAttribute("role", "group");
	g.setAttribute("aria-label", this._m("monthsShown"));
	this._monthsButton(g, 1);
	this._monthsButton(g, 2);
	if (this._prefs.appts) { this._calChecks(el); }
	if (this._prefs.tasks) { this._listChecks(el); }
	el.scrollTop = top;
	if (focus) { this._focusIn(el, focus); }
};

JtCalUi.prototype._monthsButton = function(g, n) {
	var me = this, b = JtCalUi.button(g, this._n("months", n), "", function() {
		var p = JtCal.parts(me._day);
		if (me._prefs.months === n) { return; }
		me._prefs.months = n;
		if (n === 1) { me._mon = { y: p.y, m: p.m }; }   // the month of the day shown stays
		me._savePrefs();
		if (me._calsLoaded) { me._loadMarks(); }
		me._show(true);
	});
	b.setAttribute("data-key", "months" + n);
	JtCalUi.press(b, this._prefs.months === n);
};

JtCalUi.prototype._month = function(parent, mon, first, last) {
	var U = JtCalUi, fdow = this._firstDay(), cells = JtCal.monthCells(mon, fdow), head = U.add(parent, U.el("div", "JtCal-mh")), grid, wd = this._names("weekdaysShort"), i, me = this;
	if (first) {
		this._monthArrow(head, -1, "prev", "prevMonth");
	} else {
		U.add(head, U.el("span"));
	}
	U.add(head, U.el("b", null, this._f("monthTitle", { y: mon.y, m: mon.m, mon: this._names("monthNames")[mon.m - 1] })));
	if (last) { this._monthArrow(head, 1, "next", "nextMonth"); }
	grid = U.add(parent, U.el("div", "JtCal-mini"));
	for (i = 0; i < 7; i++) { U.add(grid, U.el("i", null, wd[(i + fdow) % 7])); }
	for (i = 0; i < cells.length; i++) {
		if (cells[i] === null) { U.add(grid, U.el("span")); } else { this._monthDay(grid, cells[i]); }
	}
	grid.onclick = function(ev) {
		var t = (ev || window.event).target, d = t && t.getAttribute ? t.getAttribute("data-day") : null;
		if (d) { me._go(+d); }
	};
};

JtCalUi.prototype._monthArrow = function(head, n, icon, key) {
	var me = this, b = JtCalUi.button(head, null, "JtCal-mb", function() {
		me._mon = JtCal.addMonths(me._mon, n);
		if (me._calsLoaded) { me._loadMarks(); }
		me._show(true);
	});
	JtCalUi.icon(b, icon);
	b.title = this._m(key);
	b.setAttribute("aria-label", b.title);
	b.setAttribute("data-key", key);
};

JtCalUi.prototype._monthDay = function(grid, day) {
	var p = JtCal.parts(day), id = String(p.y) + JtCal.pad(p.m) + JtCal.pad(p.d), has = this._prefs.appts && JtCal.has(this._marks, id), b;
	b = JtCalUi.add(grid, JtCalUi.el("button", (day === this._today ? "JtCal-today" : "") + (day === this._day ? " JtCal-day" : "") + (has ? " JtCal-has" : ""), p.d));
	b.type = "button";
	b.setAttribute("data-day", day);
	b.setAttribute("data-key", "d" + day);
	b.setAttribute("aria-label", this._date("dateLong", day) + (has ? this._m("hasAppts") : ""));
	if (day === this._day) { b.setAttribute("aria-current", "date"); }
};

/* first day of the week from the Zimbra preference (0 = Sunday) */
JtCalUi.prototype._firstDay = function() {
	var n = 0;
	try {
		n = parseInt(appCtxt.get(ZmSetting.CAL_FIRST_DAY_OF_WEEK), 10);
	} catch (e) {
		// not available: Sunday
	}
	return n >= 0 && n < 7 ? n : 0;
};

JtCalUi.prototype._calChecks = function(el) {
	var i, c, bad;
	if (!this._cals.length) { return; }
	JtCalUi.add(el, JtCalUi.el("h2", null, this._m("calendars")));
	for (i = 0; i < this._cals.length; i++) {
		c = this._cals[i];
		bad = c.broken || JtCal.has(this._calErr, c.id);
		this._check(el, "c" + c.id, this._calName(c), this._calOn(c), this._color(c), c.owner, bad, this._calClick(c));
	}
};

JtCalUi.prototype._calClick = function(c) {
	var me = this;
	return function(on) {
		me._prefs.cals[c.id] = on ? 1 : 0;
		me._savePrefs();
		me._range = null;
		me._load();
		me._show(true);
	};
};

JtCalUi.prototype._listChecks = function(el) {
	var cols = this._tasks.columns, i, me = this;
	if (cols.length) {
		JtCalUi.add(el, JtCalUi.el("h2", null, this._m("taskLists")));
		for (i = 0; i < cols.length; i++) {
			this._check(el, "l" + cols[i].id, this._calName(cols[i]), this._listOn(cols[i].id), null, cols[i].owner && cols[i].owner.name, cols[i].broken, this._listClick(cols[i].id));
		}
	}
	JtCalUi.add(el, JtCalUi.el("h2", null, this._m("showMore")));
	this._check(el, "done", this._m("doneTasks"), this._prefs.done, null, null, false, function(on) {
		me._prefs.done = on;
		me._savePrefs();
		me._show(true);
	});
};

JtCalUi.prototype._listClick = function(id) {
	var me = this;
	return function(on) {
		me._prefs.lists[id] = on ? 1 : 0;
		me._savePrefs();
		me._show(true);
	};
};

/* a check box with its name; owner: shown as tooltip of a shared one */
JtCalUi.prototype._check = function(parent, key, name, on, color, owner, bad, onChange) {
	var U = JtCalUi, l = U.add(parent, U.el("label", "JtCal-ck")), c = U.add(l, U.el("input"));
	c.type = "checkbox";
	c.checked = on;
	c.setAttribute("data-key", key);
	if (color) { c.style.setProperty("--c", color); }
	c.onchange = function() { onChange(c.checked); };
	U.add(l, U.el("span", "", name));
	l.title = name + (owner ? " (" + owner + ")" : "") + (bad ? " - " + this._m("unreadable") : "");
	if (bad) { U.add(l, U.el("em", "", this._m("unreadable"))); }
};

JtCalUi.prototype._focusIn = function(el, key) {
	var a = el.querySelectorAll("[data-key]"), i;
	for (i = 0; i < a.length; i++) {
		if (a[i].getAttribute("data-key") === key) {
			a[i].focus({ preventScroll: true });
			return document.activeElement === a[i];   // a disabled button takes no focus
		}
	}
	return false;
};
