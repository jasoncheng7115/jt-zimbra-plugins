/*
 * jt-zbr-kanban Classic: Gantt chart. Coordinates come from JtKanban.gantt (pixels); this file draws them and turns
 * drags into date changes (JtKanban.ganttDrag), saved at once with a 10-second Undo.
 * Task content is only added as text.
 */

JtKb.GANTT_LEFT_W = 260;      // default width of the task-name column (prefs.ganttNameWidth: user's width)
JtKb.GANTT_LEFT_MIN = 140;
JtKb.GANTT_EDGE_GRAB = 6;     // px at the right edge of the name column that resize it
JtKb.GANTT_ROW_H = 30;
JtKb.UNDO_MS = 10000;

JtKb.prototype._renderGantt = function() {
	var me = this, g = this._ganttEl, prefs = this._prefs;
	var oldScroll = this._gScroll ? { left: this._gScroll.scrollLeft, top: this._gScroll.scrollTop, scale: this._gScale } : null;
	JtKb.clear(g);

	// controls
	var bar = JtKb.add(g, JtKb.el("div", "JtKb-gBar"));
	JtKb.add(bar, JtKb.el("span", "JtKb-gLabel", this._m("ganttScale")));
	var seg = JtKb.add(bar, JtKb.el("div", "JtKb-seg"));
	var scales = ["day", "week", "month"];
	for (var i = 0; i < scales.length; i++) {
		var b = this._button(seg, this._m("scale_" + scales[i]), "JtKb-segBtn" + (prefs.ganttScale === scales[i] ? " JtKb-on" : ""), null, (function(s) {
			return function() {
				me._prefs.ganttScale = s;
				me._savePrefs();
				me._renderGantt();
			};
		})(scales[i]));
		b.setAttribute("data-scale", scales[i]);
	}
	this._gRangeControls(bar);
	var gl = JtKb.add(bar, JtKb.el("label", "JtKb-gLabel"));
	JtKb.add(gl, JtKb.el("span", null, this._m("ganttGroup")));
	var gs = JtKb.add(gl, document.createElement("select"));
	gs.className = "JtKb-gGroup";
	var groups = ["list", "priority", "none"];
	for (i = 0; i < groups.length; i++) {
		var o = JtKb.add(gs, JtKb.el("option", null, this._m("group_" + groups[i])));
		o.value = groups[i];
	}
	gs.value = prefs.ganttGroup;
	gs.onchange = function() {
		me._prefs.ganttGroup = gs.value;
		me._savePrefs();
		me._renderGantt();
	};
	// lists: tree (nested lists under their parent) or flat
	var tseg = JtKb.add(bar, JtKb.el("div", "JtKb-seg JtKb-gTreeSeg"));
	var modes = [["tree", "ganttTree"], ["flat", "ganttFlat"]];
	for (i = 0; i < modes.length; i++) {
		var tb = this._button(tseg, this._m(modes[i][1]), "JtKb-segBtn" + ((prefs.ganttTree !== false) === (modes[i][0] === "tree") ? " JtKb-on" : ""),
			null, (function(tree) {
				return function() {
					me._prefs.ganttTree = tree;
					me._savePrefs();
					me._renderGantt();
				};
			})(modes[i][0] === "tree"));
		tb.setAttribute("data-tree", modes[i][0]);
		tb.disabled = prefs.ganttGroup !== "list";
	}
	// bar labels (subject + dates to the right of bars and diamonds) on / off
	var ll = JtKb.add(bar, JtKb.el("label", "JtKb-gLabel JtKb-pCheck"));
	var lc = JtKb.add(ll, document.createElement("input"));
	lc.type = "checkbox";
	lc.className = "JtKb-gLabelsCb";
	lc.checked = prefs.ganttLabels !== false;
	lc.onchange = function() {
		me._prefs.ganttLabels = lc.checked;
		me._savePrefs();
		me._renderGantt();
	};
	JtKb.add(ll, JtKb.el("span", null, this._m("ganttLabels")));
	var sl = JtKb.add(bar, JtKb.el("label", "JtKb-gLabel JtKb-pCheck"));
	var sd = JtKb.add(sl, document.createElement("input"));
	sd.type = "checkbox";
	sd.className = "JtKb-gShowDone";
	sd.checked = !!prefs.ganttShowDone;
	sd.onchange = function() {
		me._prefs.ganttShowDone = sd.checked;
		me._savePrefs();
		me._renderGantt();
	};
	JtKb.add(sl, JtKb.el("span", null, this._m("ganttShowDone")));
	this._button(bar, this._m("ganttToday"), "JtKb-btn JtKb-gTodayBtn", null, function() {
		me._gScrollToToday();
	});
	if (prefs.dragEnabled !== false) {   // the drag hint only while dragging is allowed
		JtKb.add(bar, JtKb.el("span", "JtKb-hint JtKb-gHelp", this._m("ganttHelp")));
	}

	// data
	var cards = this._filtered(this._data.cards.concat(prefs.ganttShowDone ? this._data.doneCards : []));
	var scroll = this._gScroll = JtKb.add(g, JtKb.el("div", "JtKb-gScroll"));
	var leftW = this._gLeftW();
	g.style.setProperty("--kb-gleft", leftW + "px");
	var trackW = Math.max(300, (g.clientWidth || this._main.clientWidth || 1000) - leftW - 20);
	var cols = this._visibleColumns();
	var range = this._gRange();
	var G = this._g = JtKanban.gantt(cards, { scale: prefs.ganttScale, group: prefs.ganttGroup, columns: cols,
		today: this._today, width: trackW, showDone: !!prefs.ganttShowDone, from: range ? range.from : null, to: range ? range.to : null });
	this._gScale = prefs.ganttScale;
	this._gCards = {};
	for (i = 0; i < cards.length; i++) {
		if (cards[i] && typeof cards[i] === "object") {
			this._gCards[String(cards[i].id)] = cards[i];
		}
	}
	var grid = JtKb.add(scroll, JtKb.el("div", "JtKb-gGrid"));
	grid.style.width = (leftW + G.width) + "px";

	// header: ticks
	var head = JtKb.add(grid, JtKb.el("div", "JtKb-gRow JtKb-gHeadRow"));
	JtKb.add(head, JtKb.el("div", "JtKb-gLeft JtKb-gCorner", this._m("ganttTask")));
	var ht = JtKb.add(head, JtKb.el("div", "JtKb-gTrack"));
	ht.style.width = G.width + "px";
	this._gHeader(ht, G, prefs.ganttScale);

	// body: background (weekends, today line) behind every row
	var bodyEl = JtKb.add(grid, JtKb.el("div", "JtKb-gBody"));
	var bg = JtKb.add(bodyEl, JtKb.el("div", "JtKb-gBg"));
	bg.style.left = leftW + "px";
	bg.style.width = G.width + "px";
	for (i = 0; i < G.weekends.length; i++) {
		var we = JtKb.add(bg, JtKb.el("div", "JtKb-gWeekend"));
		we.style.left = G.weekends[i].x + "px";
		we.style.width = G.weekends[i].w + "px";
	}
	if (prefs.ganttScale !== "day") {
		for (i = 0; i < G.ticks.length; i++) {
			var gl2 = JtKb.add(bg, JtKb.el("div", "JtKb-gGridLine"));
			gl2.style.left = G.ticks[i].x + "px";
		}
	}
	var today = JtKb.add(bg, JtKb.el("div", "JtKb-gToday"));
	today.style.left = (G.todayX + G.dayWidth / 2) + "px";
	today.title = this._m("dueToday") + " " + this._today;

	// rows: scheduled bars by group, unscheduled ones in their own group at the end
	var byGroup = {}, unscheduled = [];
	for (i = 0; i < G.bars.length; i++) {
		var br = G.bars[i];
		if (br.kind === "none") {
			unscheduled.push(br);
		} else {
			(byGroup[br.group] = byGroup[br.group] || []).push(br);
		}
	}
	var any = false;
	if (prefs.ganttGroup === "list" && prefs.ganttTree !== false) {
		any = this._gRenderTree(bodyEl, cols, byGroup);
	} else for (i = 0; i < G.groups.length; i++) {
		var grp = G.groups[i], list = byGroup[grp.id] || [];
		if (!list.length) {
			continue;
		}
		any = true;
		if (prefs.ganttGroup !== "none") {
			this._gGroupRow(bodyEl, this._groupName(grp, prefs.ganttGroup), list.length);
		}
		for (var j = 0; j < list.length; j++) {
			this._gTaskRow(bodyEl, list[j]);
		}
	}
	if (unscheduled.length) {
		any = true;
		// collapsible in every grouping; its key cannot clash with a list id or "owner:<zid>"
		var unColl = JtKb.indexOf(prefs.ganttCollapsed, JtKb.G_UNSCHEDULED) >= 0;
		this._gGroupRow(bodyEl, this._m("ganttUnscheduled"), unscheduled.length,
			this._prefs.dragEnabled !== false ? this._m("ganttUnscheduledHint") : null,
			{ key: JtKb.G_UNSCHEDULED, collapsed: unColl });
		for (i = 0; !unColl && i < unscheduled.length; i++) {
			this._gTaskRow(bodyEl, unscheduled[i]);
		}
	}
	if (!any) {
		JtKb.add(bodyEl, JtKb.el("div", "JtKb-empty JtKb-gEmpty", this._filterCount() ? this._m("noMatch") : this._m("noTasks")));
	}
	bg.style.height = Math.max(bodyEl.scrollHeight, 60) + "px";

	scroll.onmousedown = function(ev) {
		return me._gMouseDown(ev || window.event);
	};
	scroll.ondblclick = function(ev) {
		ev = ev || window.event;
		if (me._gOnNameEdge(ev.target || ev.srcElement, ev.clientX)) {
			me._prefs.ganttNameWidth = 0;   // back to the default width
			me._savePrefs();
			me._renderGantt();
		}
	};
	if (oldScroll && oldScroll.scale === prefs.ganttScale) {
		scroll.scrollLeft = oldScroll.left;
		scroll.scrollTop = oldScroll.top;
	} else {
		this._gScrollToToday();
	}
	this._markPanelCard();
	this._foldGantt(bar);
};

/* ---------- period filter ---------- */

JtKb.RANGE_PRESETS = ["current", "week", "nextWeek", "month", "nextMonth", "quarter", "nextQuarter", "year", "all", "custom"];
JtKb.RANGE_MAX_DAYS = 5 * 366;

/* first day of the month of a YYYY-MM-DD plus n months */
JtKb.monthStart = function(ymd, n) {
	var d = JtKb.parseYmd(ymd);
	return JtKb.ymd(new Date(Date.UTC(d.getUTCFullYear(), d.getUTCMonth() + (n || 0), 1)));
};

/* the period of a preset, relative to today: { from, to } or null (all) */
/* the period of a preset, relative to today: { from, to } or null (all). "current" (the default): 2 weeks back,
   3 months ahead, like common project-planning tools */
JtKb.presetRange = function(preset, today) {
	var d = JtKb.parseYmd(today);
	if (!d) {
		return null;
	}
	var mon = JtKb.addDays(today, -((d.getUTCDay() + 6) % 7));
	var q = JtKb.monthStart(today, -(d.getUTCMonth() % 3));
	switch (preset) {
		case "current":
			var e = new Date(Date.UTC(d.getUTCFullYear(), d.getUTCMonth() + 3, d.getUTCDate()));
			return { from: JtKb.addDays(today, -14), to: JtKb.ymd(e) };
		case "week": return { from: mon, to: JtKb.addDays(mon, 6) };
		case "nextWeek": return { from: JtKb.addDays(mon, 7), to: JtKb.addDays(mon, 13) };
		case "month": return { from: JtKb.monthStart(today, 0), to: JtKb.addDays(JtKb.monthStart(today, 1), -1) };
		case "nextMonth": return { from: JtKb.monthStart(today, 1), to: JtKb.addDays(JtKb.monthStart(today, 2), -1) };
		case "quarter": return { from: q, to: JtKb.addDays(JtKb.monthStart(q, 3), -1) };
		case "nextQuarter": return { from: JtKb.monthStart(q, 3), to: JtKb.addDays(JtKb.monthStart(q, 6), -1) };
		case "year": return { from: d.getUTCFullYear() + "-01-01", to: d.getUTCFullYear() + "-12-31" };
		default: return null;
	}
};

/* problem with a custom period, or "" */
JtKb.prototype._rangeError = function(from, to) {
	var a = JtKb.parseYmd(from), b = JtKb.parseYmd(to);
	if (!a || !b) {
		return this._m("errRangeIncomplete");
	}
	if (b < a) {
		return this._m("errRangeOrder");
	}
	if ((b - a) / 86400000 > JtKb.RANGE_MAX_DAYS) {
		return this._m("errRangeSpan");
	}
	return "";
};

/* the period in force: { from, to } or null */
JtKb.prototype._gRange = function() {
	var r = this._prefs.ganttRange || {};
	if (r.from || r.to) {
		return this._rangeError(r.from, r.to) ? null : { from: r.from, to: r.to };
	}
	return JtKb.presetRange(r.preset || "current", this._today);
};

JtKb.prototype._gRangeControls = function(bar) {
	var me = this, r = this._prefs.ganttRange || { preset: "current" };
	var custom = !!(r.from || r.to);
	var wrap = JtKb.add(bar, JtKb.el("span", "JtKb-gRange"));
	var lab = JtKb.add(wrap, JtKb.el("label", "JtKb-gLabel"));
	JtKb.add(lab, JtKb.el("span", null, this._m("ganttRange")));
	var sel = JtKb.add(lab, document.createElement("select"));
	sel.className = "JtKb-gRangeSel";
	for (var i = 0; i < JtKb.RANGE_PRESETS.length; i++) {
		var o = JtKb.add(sel, JtKb.el("option", null, this._m("range_" + JtKb.RANGE_PRESETS[i])));
		o.value = JtKb.RANGE_PRESETS[i];
	}
	sel.value = custom ? "custom" : (JtKb.indexOf(JtKb.RANGE_PRESETS, r.preset) >= 0 ? r.preset : "current");
	var save = function(range) {
		me._prefs.ganttRange = range;
		me._savePrefs();
		me._renderGantt();
	};
	sel.onchange = function() {
		if (sel.value === "custom") {
			var cur = me._gRange() || JtKb.presetRange("month", me._today);
			save({ from: cur.from, to: cur.to });
		} else {
			save({ preset: sel.value });
		}
	};
	if (custom) {
		var f = JtKb.add(wrap, document.createElement("input"));
		f.type = "date";
		f.className = "JtKb-gRangeFrom";
		f.value = r.from || "";
		f.setAttribute("aria-label", this._m("rangeFrom"));
		JtKb.add(wrap, JtKb.el("span", "JtKb-gRangeDash", "-"));
		var t = JtKb.add(wrap, document.createElement("input"));
		t.type = "date";
		t.className = "JtKb-gRangeTo";
		t.value = r.to || "";
		t.setAttribute("aria-label", this._m("rangeTo"));
		var err = JtKb.add(wrap, JtKb.el("span", "JtKb-fieldErr JtKb-gRangeErr", this._rangeError(r.from, r.to)));
		err.setAttribute("role", "alert");
		var change = function() {
			var e = me._rangeError(f.value, t.value);
			JtKb.setText(err, e);
			if (!e) {
				save({ from: f.value, to: t.value });
			}
		};
		f.onchange = t.onchange = change;
	}
	if (custom || (r.preset && r.preset !== "current")) {   // x: back to the default period
		var clr = this._button(wrap, null, "JtKb-iconBtn JtKb-gRangeClear", "JtKb-i-close", function() {
			save({ preset: "current" });
		});
		clr.title = this._m("rangeClear");
		clr.setAttribute("aria-label", this._m("rangeClear"));
	}
};

/* today about a quarter from the left of the visible timeline */
JtKb.prototype._gScrollToToday = function() {
	if (this._gScroll && this._g) {
		var vis = this._gScroll.clientWidth - this._gLeftW();
		this._gScroll.scrollLeft = Math.max(0, this._g.todayX - vis / 4);
	}
};

/* ISO 8601 week number of a YYYY-MM-DD */
JtKb.isoWeek = function(ymd) {
	var d = JtKb.parseYmd(ymd);
	var day = (d.getUTCDay() + 6) % 7;                     // Monday = 0
	var th = new Date(d.getTime() + (3 - day) * 86400000);  // the Thursday of that week decides the year
	var y0 = new Date(Date.UTC(th.getUTCFullYear(), 0, 4));
	return 1 + Math.round(((th - y0) / 86400000 - 3 + ((y0.getUTCDay() + 6) % 7)) / 7);
};

JtKb.prototype._monthName = function(year, month) {   // "2026 \u5e74 12 \u6708" / "Dec 2026" / "2026\u5e7412\u6708"
	return this._f("monthLabel", [year, month, this._m("monthsShort").split("|")[month - 1]]);
};

/*
 * Two header rows: day scale = month / day number; week scale = month (of the week's Monday) / Monday date + ISO
 * week; month scale = year / month. A week or month cut by the start of the period (the default period starts two
 * weeks back, mostly in the middle of a month) is labelled by its first visible day, so the current month always has
 * its cell. Small parts are left out when a cell is too narrow; a label that still does not fit is left out (tooltip).
 */
JtKb.prototype._gHeader = function(ht, G, scale) {
	var groups = [], i, tk, key, m, vis, cur = null, today = this._today, shortM = this._m("monthsShort").split("|");
	var cells = [];
	for (i = 0; i < G.ticks.length; i++) {
		tk = G.ticks[i];
		vis = tk.date < G.from ? G.from : tk.date;   // first visible day of the cell
		m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(vis);
		key = scale === "month" ? m[1] : m[1] + "-" + m[2];
		if (!cur || cur.key !== key) {
			cur = { key: key, x: tk.x, w: 0, label: scale === "month" ? m[1] : this._monthName(+m[1], +m[2]) };
			groups.push(cur);
		}
		cur.w += tk.w;
		var cls = "JtKb-gTick", text = "", small = "";
		var dd = JtKb.parseYmd(vis), wd = dd.getUTCDay();
		if (scale === "day") {
			text = String(+m[3]);
			if (wd === 0 || wd === 6) { cls += " JtKb-gTickWeekend"; }
			if (tk.date === today) { cls += " JtKb-gTickToday"; }
		} else if (scale === "week") {
			text = (+m[2]) + "/" + (+m[3]);
			small = "W" + JtKb.isoWeek(vis);
			if (today >= tk.date && today <= JtKb.addDays(tk.date, 6)) { cls += " JtKb-gTickToday"; }
		} else {
			text = this._f("monthShort", [+m[2], shortM[+m[2] - 1]]);
			if (today.substr(0, 7) === tk.date.substr(0, 7)) { cls += " JtKb-gTickToday"; }
		}
		var te = JtKb.add(ht, JtKb.el("div", cls));
		te.style.left = tk.x + "px";
		te.style.width = tk.w + "px";
		te.setAttribute("data-date", tk.date);
		JtKb.add(te, JtKb.el("span", "JtKb-gTickMain", text));
		if (small && tk.w >= 44) {   // only when the week cell has room for both
			JtKb.add(te, JtKb.el("span", "JtKb-gTickSmall", small));
		}
		cells.push({ el: te, label: small ? text + " " + small : text });
	}
	for (i = 0; i < groups.length; i++) {
		var ge = JtKb.add(ht, JtKb.el("div", "JtKb-gTickTop", groups[i].w >= 40 ? groups[i].label : ""));
		ge.style.left = groups[i].x + "px";
		ge.style.width = groups[i].w + "px";
		ge.setAttribute("data-group", groups[i].key);
		cells.push({ el: ge, label: groups[i].label });
	}
	// labels that do not fit (a narrow cut-off cell, a long month name): first drop the week number, then the label
	// (kept as tooltip). Sizes are read in one pass before anything changes (one layout per pass).
	var over = JtKb.gOverflowing(cells), again = [];
	for (i = 0; i < over.length; i++) {
		var sm = over[i].el.childNodes[1];
		if (sm) {
			over[i].el.removeChild(sm);
			again.push(over[i]);
		} else {
			JtKb.gClearLabel(over[i]);
		}
	}
	over = JtKb.gOverflowing(again);
	for (i = 0; i < over.length; i++) {
		JtKb.gClearLabel(over[i]);
	}
};

JtKb.gOverflowing = function(cells) {
	var res = [], i;
	for (i = 0; i < cells.length; i++) {
		if (cells[i].el.scrollWidth > cells[i].el.clientWidth + 1) {
			res.push(cells[i]);
		}
	}
	return res;
};

JtKb.gClearLabel = function(cell) {
	cell.el.title = cell.label;
	while (cell.el.firstChild) {
		cell.el.removeChild(cell.el.firstChild);
	}
};


JtKb.prototype._groupName = function(grp, mode) {
	if (mode === "priority") {
		return this._m("prio_" + grp.id);
	}
	if (mode === "list") {
		return grp.name || this._m("otherList");
	}
	return "";
};

JtKb.G_UNSCHEDULED = "~none";   // prefs.ganttCollapsed key of the "no dates" group

JtKb.prototype._gGroupRow = function(parent, name, count, hint, opt) {
	opt = opt || {};
	var me = this;
	var row = JtKb.add(parent, JtKb.el("div", "JtKb-gRow JtKb-gGroupRow" + (opt.depth ? " JtKb-gSub" : "")));
	if (opt.key) {
		row.setAttribute("data-group", opt.key);
		row.setAttribute("data-depth", String(opt.depth || 0));
	}
	var left = JtKb.add(row, JtKb.el("div", "JtKb-gLeft"));
	if (opt.depth) {
		left.style.paddingLeft = (10 + opt.depth * 16) + "px";
	}
	if (opt.key) {
		var tg = this._button(left, null, "JtKb-colAdd JtKb-gToggle", opt.collapsed ? "JtKb-i-expand" : "JtKb-i-collapse", function() {
			me._gToggleGroup(opt.key);
		});
		tg.title = this._m(opt.collapsed ? "expand" : "collapse");
		tg.setAttribute("aria-label", tg.title + ": " + name);
		tg.setAttribute("aria-expanded", opt.collapsed ? "false" : "true");
	}
	if (opt.owner) {
		JtKb.add(left, this._ownerBadge(opt.owner));
	}
	var gn = JtKb.add(left, JtKb.el("span", "JtKb-gGroupName", name));
	if (opt.title || hint) {
		gn.title = opt.title || hint;   // a header row is one plain band: hints go in the tooltip
		left.title = gn.title;
	}
	JtKb.add(left, JtKb.el("span", "JtKb-count", count));
	var tr = JtKb.add(row, JtKb.el("div", "JtKb-gTrack"));
	tr.style.width = this._g.width + "px";
};

/*
 * Gantt grouped by list, as a tree: sub-lists under their parent list (indented), shared lists under their owner,
 * every group collapsible (prefs.ganttCollapsed). Counts are the group's own tasks; the tooltip adds sub-lists.
 * Returns true when anything was drawn.
 */
JtKb.prototype._gRenderTree = function(bodyEl, cols, byGroup) {
	var me = this, visible = {}, kids = { "": [] }, i, done = {};
	for (i = 0; i < cols.length; i++) {
		visible[String(cols[i].id)] = cols[i];
	}
	var parentOf = function(col) {
		var pid = col.parentId, guard = 0;
		while (pid && guard++ < 50) {
			if (visible[String(pid)]) {
				return String(pid);
			}
			var pc = me._columnById(pid);
			pid = pc ? pc.parentId : null;
		}
		if (col.shared === "sharedIn" && col.owner && col.owner.zid) {
			return "owner:" + col.owner.zid;
		}
		return "";
	};
	var owners = {};
	for (i = 0; i < cols.length; i++) {
		var pkey = parentOf(cols[i]);
		if (pkey.indexOf("owner:") === 0 && !owners[pkey]) {
			owners[pkey] = { id: pkey, owner: cols[i].owner, isOwner: true };
			kids[""].push(owners[pkey]);
		}
		(kids[pkey] = kids[pkey] || []).push(cols[i]);
	}
	var total = function(node) {
		var id = String(node.id), n = (byGroup[id] || []).length, ch = kids[id] || [];
		for (var k = 0; k < ch.length; k++) {
			n += total(ch[k]);
		}
		return n;
	};
	var any = false;
	var draw = function(node, depth) {
		var id = String(node.id), own = byGroup[id] || [], all = total(node);
		done[id] = true;
		if (!all) {
			return;
		}
		any = true;
		var collapsed = JtKb.indexOf(me._prefs.ganttCollapsed, id) >= 0;
		var name = node.isOwner ? me._ownerLabel(node.owner) : (node.name || me._m("otherList"));
		me._gGroupRow(bodyEl, name, node.isOwner ? all : own.length, null, {
			key: id, depth: depth, collapsed: collapsed, owner: node.isOwner ? null : (node.shared === "sharedIn" && depth === 0 ? node.owner : null),
			title: (node.path || name) + "\n" + me._f("ganttTotal", [own.length, all])
		});
		if (collapsed) {
			return;
		}
		for (var j = 0; j < own.length; j++) {
			me._gTaskRow(bodyEl, own[j], depth + 1);
		}
		var ch = kids[id] || [];
		for (var k = 0; k < ch.length; k++) {
			draw(ch[k], depth + 1);
		}
	};
	var roots = kids[""];
	for (i = 0; i < roots.length; i++) {
		draw(roots[i], 0);
	}
	for (var g in byGroup) {   // tasks of lists not on the board
		if (byGroup.hasOwnProperty(g) && !done[g] && byGroup[g].length) {
			any = true;
			this._gGroupRow(bodyEl, this._m("otherList"), byGroup[g].length);
			for (i = 0; i < byGroup[g].length; i++) {
				this._gTaskRow(bodyEl, byGroup[g][i]);
			}
		}
	}
	return any;
};

JtKb.prototype._gToggleGroup = function(key) {
	var list = this._prefs.ganttCollapsed, at = JtKb.indexOf(list, key);
	if (at >= 0) {
		list.splice(at, 1);
	} else {
		list.push(key);
	}
	this._savePrefs();
	this._renderGantt();
};

/* one task row; a row that cannot be drawn is left out (counted in _gBadRows) instead of blanking the whole chart */
JtKb.prototype._gTaskRow = function(parent, bar, depth) {
	try {
		this._gTaskRowDraw(parent, bar, depth);
	} catch (e) {
		this._gBadRows = (this._gBadRows || 0) + 1;
	}
};

JtKb.prototype._gTaskRowDraw = function(parent, bar, depth) {
	var card = this._gCards[String(bar.id)];
	if (!card) {
		return;
	}
	var ds = JtKanban.dueState(card, this._today) || { state: "none" };
	var state = card.status === "COMP" ? "comp" : ds.state;
	var row = JtKb.add(parent, JtKb.el("div", "JtKb-gRow JtKb-gTaskRow"));
	row.setAttribute("data-id", String(card.id));
	row.setAttribute("data-depth", String(depth || 0));
	var left = JtKb.add(row, JtKb.el("div", "JtKb-gLeft JtKb-gTaskName"));
	left.setAttribute("data-id", String(card.id));
	if (depth) {
		left.style.paddingLeft = (10 + depth * 16) + "px";
	}
	left.setAttribute("tabindex", "0");
	if (card.priority === "high") {
		this._icon(left, "JtKb-prio JtKb-prioHigh", this._m("prio_high")).appendChild(document.createTextNode("\u25b2"));
	}
	JtKb.add(left, JtKb.el("span", "JtKb-gSubj", card.subject || this._m("noSubject")));
	for (var ti = 0; card.tags && ti < card.tags.length; ti++) {   // one coloured dot per tag
		var dot = JtKb.add(left, JtKb.el("span", "JtKb-gTagDot"));
		dot.style.backgroundColor = JtKb.rgbStr(JtKb.tagRgb(card.tags[ti].color));
		dot.title = this._m("tags") + ": " + card.tags[ti].name;
		dot.setAttribute("data-tag", String(card.tags[ti].id || ""));
	}
	if (card.location) {
		JtKb.add(left, JtKb.el("span", "JtKb-gLoc", card.location));
	}
	if (bar.locked) {
		this._icon(left, "JtKb-i-lock", this._lockReason(card, this._cardColumn(card)) || this._m("readOnly"));
	}

	var drag = this._prefs.dragEnabled !== false && !bar.locked;
	var tr = JtKb.add(row, JtKb.el("div", "JtKb-gTrack" + (bar.kind === "none" && drag ? " JtKb-gPlace" : "")));
	tr.style.width = this._g.width + "px";
	tr.setAttribute("data-id", String(card.id));
	if (bar.kind === "none") {
		JtKb.stripTitles(row);
		return;
	}
	var range = this._rangeText(bar.start, bar.due);
	var el;
	if (bar.kind === "bar") {
		el = JtKb.add(tr, JtKb.el("div", "JtKb-gBarEl JtKb-gs-" + state + (bar.locked ? " JtKb-gLocked" : !drag ? " JtKb-gNoDrag" : "") +
			(bar.clippedStart ? " JtKb-gClipL" : "") + (bar.clippedEnd ? " JtKb-gClipR" : "")));
		el.style.left = bar.x + "px";
		el.style.width = Math.max(4, bar.w) + "px";
		var gp = JtKb.pctOf(card);
		if (gp > 0 && this._prefs.progressStyle !== "none") {   // completed part, darker
			var fill = JtKb.add(el, JtKb.el("span", "JtKb-gFill"));
			fill.style.width = gp + "%";
			el.setAttribute("aria-valuenow", String(gp));
		}
		if (drag) {
			// resize handles reach 8px outside the bar, so even a short bar (week / month scale) can be resized;
			// on a bar narrower than 24px they are only outside, so the middle still moves the bar
			if (bar.w < 24) {
				el.className += " JtKb-gNarrow";
			}
			JtKb.add(el, JtKb.el("span", "JtKb-gHandle JtKb-gHandleL"));
			JtKb.add(el, JtKb.el("span", "JtKb-gHandle JtKb-gHandleR"));
		}
	} else {
		el = JtKb.add(tr, JtKb.el("div", "JtKb-gMile JtKb-gs-" + state + (bar.locked ? " JtKb-gLocked" : !drag ? " JtKb-gNoDrag" : "")));
		el.style.left = (bar.x - 8) + "px";
	}
	el.setAttribute("data-id", String(card.id));
	el.setAttribute("aria-label", (card.subject || "") + ", " + range);
	var arrows = (bar.clippedStart ? "\u25c0 " : "") + (bar.clippedEnd ? "\u25b6 " : "");   // reaches past the chart
	if (this._prefs.ganttLabels !== false) {   // off: the hover card still has the details
		var lbl = JtKb.add(tr, JtKb.el("span", "JtKb-gBarLabel", arrows + (card.subject || "") + "  " + range));
		lbl.style.left = (bar.kind === "bar" ? bar.x + Math.max(4, bar.w) + 6 : bar.x + 12) + "px";
	}
	if (bar.locked) {
		var lk = this._icon(tr, "JtKb-i-lock JtKb-gLockIco");
		lk.style.left = (bar.kind === "bar" ? bar.x + 3 : bar.x - 6) + "px";
	}
	JtKb.stripTitles(row);   // the hover card replaces the tooltips
};

JtKb.prototype._fmtMd = function(ymd) {
	var m = /^\d{4}-(\d{2})-(\d{2})$/.exec(ymd || "");
	return m ? (+m[1]) + "/" + (+m[2]) : "";
};

JtKb.prototype._rangeText = function(start, due) {
	if (start && due && start !== due) {
		return this._f("rangeFmt", [this._fmtMd(start), this._fmtMd(due)]);
	}
	return this._fmtMd(due || start);
};

JtKb.prototype._gBarById = function(id) {
	var bars = this._g ? this._g.bars : [];
	for (var i = 0; i < bars.length; i++) {
		if (String(bars[i].id) === String(id)) {
			return bars[i];
		}
	}
	return null;
};

/* press on a bar / diamond / unscheduled row / task name */
/* width of the task-name column: the user's (prefs.ganttNameWidth) within 140 px .. 60 % of the chart */
JtKb.prototype._gLeftW = function() {
	var w = +this._prefs.ganttNameWidth || JtKb.GANTT_LEFT_W;
	var max = Math.max(JtKb.GANTT_LEFT_MIN, Math.round(((this._ganttEl && this._ganttEl.clientWidth) || 1000) * 0.6));
	return Math.max(JtKb.GANTT_LEFT_MIN, Math.min(max, Math.round(w)));
};

/* drag the right edge of the name column to resize it; a double click there puts the default width back */
JtKb.prototype._gResizeStart = function(ev) {
	var me = this, x0 = ev.clientX, w0 = this._gLeftW(), g = this._ganttEl;
	var max = Math.max(JtKb.GANTT_LEFT_MIN, Math.round(g.clientWidth * 0.6)), w = w0;
	JtKb.toggleClass(g, "JtKb-gResizing", true);
	var move = function(e) {
		w = Math.max(JtKb.GANTT_LEFT_MIN, Math.min(max, w0 + (e || window.event).clientX - x0));
		g.style.setProperty("--kb-gleft", w + "px");
	};
	var up = function() {
		document.removeEventListener("mousemove", move, true);
		document.removeEventListener("mouseup", up, true);
		JtKb.toggleClass(g, "JtKb-gResizing", false);
		if (w !== w0) {   // a plain click changes nothing (and keeps the element for a double click)
			me._prefs.ganttNameWidth = w;
			me._savePrefs();
			me._renderGantt();
		}
	};
	document.addEventListener("mousemove", move, true);
	document.addEventListener("mouseup", up, true);
};

JtKb.prototype._gOnNameEdge = function(t, x) {
	var left = JtKb.closest(t, "JtKb-gLeft", this._gScroll);
	if (!left) {
		return false;
	}
	var r = left.getBoundingClientRect();
	return x >= r.right - JtKb.GANTT_EDGE_GRAB && x <= r.right + 2;
};

JtKb.prototype._gMouseDown = function(ev) {
	if (ev.button !== 0) {
		return true;
	}
	var me = this, t = ev.target || ev.srcElement;
	if (this._gOnNameEdge(t, ev.clientX)) {
		this._gResizeStart(ev);
		if (ev.preventDefault) {
			ev.preventDefault();
		}
		return false;
	}
	var nameEl = JtKb.closest(t, "JtKb-gTaskName", this._gScroll);
	if (nameEl) {
		var c0 = this._gCards[nameEl.getAttribute("data-id")];
		if (c0) {
			this._openPanel(c0);
		}
		return false;
	}
	var el = JtKb.closest(t, "JtKb-gBarEl", this._gScroll) || JtKb.closest(t, "JtKb-gMile", this._gScroll);
	var place = !el && JtKb.closest(t, "JtKb-gPlace", this._gScroll);
	if (!el && !place) {
		return true;
	}
	var id = (el || place).getAttribute("data-id");
	var bar = this._gBarById(id), card = this._gCards[id];
	if (!bar || !card) {
		return true;
	}
	var mode = "move";
	if (el && JtKb.hasClass(el, "JtKb-gBarEl")) {
		// the handle that was pressed decides (they reach outside the bar); no handles = only a move (drag off: a click)
		mode = JtKb.closest(t, "JtKb-gHandleL", el) ? "start" : JtKb.closest(t, "JtKb-gHandleR", el) ? "end" : "move";
	} else if (el) {
		mode = "end";   // diamond: due date only
	}
	var d = { x: ev.clientX, el: el, bar: bar, card: card, mode: mode, place: place, delta: 0, moved: false,
		origLeft: el ? parseFloat(el.style.left) : 0, origWidth: el ? parseFloat(el.style.width) || 0 : 0 };
	if (place) {
		var tr = place.getBoundingClientRect();
		d.placeDay = Math.floor((ev.clientX - tr.left) / this._g.dayWidth);
	}
	var move = function(e) {
		me._gDragMove(e || window.event, d);
	};
	var up = function(e) {
		document.removeEventListener("mousemove", move, true);
		document.removeEventListener("mouseup", up, true);
		me._gDragEnd(e || window.event, d);
	};
	document.addEventListener("mousemove", move, true);
	document.addEventListener("mouseup", up, true);
	if (ev.preventDefault) {
		ev.preventDefault();
	}
	return false;
};

JtKb.prototype._gDragMove = function(ev, d) {
	var dx = ev.clientX - d.x;
	if (!d.moved && Math.abs(dx) < JtKb.DRAG_THRESHOLD) {
		return;
	}
	if (d.bar.locked || this._prefs.dragEnabled === false) {
		return;   // no drag: the press stays a click (opens the side panel)
	}
	d.moved = true;
	var dw = this._g.dayWidth;
	d.delta = Math.round(dx / dw);
	if (d.place) {
		if (!d.ghost) {
			d.ghost = JtKb.add(d.place, JtKb.el("div", "JtKb-gMile JtKb-gs-none JtKb-gGhost"));
		}
		var day = d.placeDay + d.delta;
		d.ghost.style.left = (day * dw + dw / 2 - 8) + "px";
		return;
	}
	JtKb.toggleClass(d.el, "JtKb-gDragging", true);
	var off = d.delta * dw;
	if (d.mode === "move" || JtKb.hasClass(d.el, "JtKb-gMile")) {
		d.el.style.left = (d.origLeft + off) + "px";
	} else if (d.mode === "start") {
		d.el.style.left = Math.min(d.origLeft + off, d.origLeft + d.origWidth - dw) + "px";
		d.el.style.width = Math.max(dw, d.origWidth - off) + "px";
	} else {
		d.el.style.width = Math.max(dw, d.origWidth + off) + "px";
	}
};

JtKb.prototype._gDragEnd = function(ev, d) {
	if (!d.moved) {
		this._openPanel(d.card);
		return;
	}
	if (d.bar.locked) {
		return;
	}
	var changes;
	if (d.place) {
		if (d.ghost && d.ghost.parentNode) {
			d.ghost.parentNode.removeChild(d.ghost);
		}
		changes = { due: JtKb.addDays(this._g.from, d.placeDay + d.delta) };
	} else {
		changes = JtKanban.ganttDrag(d.bar, d.mode, d.delta);
	}
	if (this._isEmpty(changes)) {
		this._renderGantt();
		return;
	}
	this._gSaveDates(d.card, changes, true);
};

/* save new dates; with undo: show a toast that can put the old dates back for 10 seconds */
JtKb.prototype._gSaveDates = function(card, changes, undoable) {
	var me = this, old = {};
	for (var k in changes) {
		if (changes.hasOwnProperty(k)) {
			old[k] = card[k] || null;
		}
	}
	if (changes.hasOwnProperty("start") && !changes.hasOwnProperty("due")) {
		old.due = card.due || null;   // the core may move due along with start
	}
	this._getApi().save(card, changes, function(err, newCard) {
		if (err) {
			me._toast(me._errText(err), { error: true });
			me.refresh(true);
			return;
		}
		me._replaceCard(newCard);
		me._renderView();
		me._panelDataChanged(newCard);
		var text = me._f(undoable ? "ganttChanged" : "ganttRestored", [newCard.subject || me._m("noSubject"), me._rangeText(newCard.start, newCard.due)]);
		me._toast(text, undoable ? { action: function() {
			me._gSaveDates(newCard, old, false);
		}, actionLabel: me._m("undo"), ms: JtKb.UNDO_MS } : {});
	});
};
