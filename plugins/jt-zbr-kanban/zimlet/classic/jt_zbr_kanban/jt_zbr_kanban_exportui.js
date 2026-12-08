/*
 * jt-zbr-kanban Classic: "Export" in the toolbar - builds the model of what is shown now (view, filters, search,
 * tag filter, Gantt period and grouping) and hands it to JtKbExport (jt_zbr_kanban_export.js).
 */

JtKb.EXPORT_FORMATS = ["xlsx", "ods", "csv"];

JtKb.prototype._exportControl = function(bar) {
	var me = this;
	// a button with the same popup menu as the tag picker (arrow keys, Enter, Esc, click outside)
	var b = this._button(bar, this._m("exportMenu"), "JtKb-btn JtKb-export", "JtKb-i-export", function() {
		if (me._menuOpenFor(b)) {
			me._closeTagMenu();
			return;
		}
		var items = [];
		for (var i = 0; i < JtKb.EXPORT_FORMATS.length; i++) {
			items.push({ id: JtKb.EXPORT_FORMATS[i], name: me._m("export_" + JtKb.EXPORT_FORMATS[i]), plain: true });
		}
		me._openTagMenu(b, { items: items, selected: null, label: me._m("exportTip"), onPick: function(fmt) {
			for (var k = 0; k < JtKb.EXPORT_FORMATS.length; k++) {
				if (JtKb.EXPORT_FORMATS[k] === fmt) {
					me.exportAs(fmt);
					return;
				}
			}
		} });
	});
	b.title = this._m("exportTip");
	b.setAttribute("aria-label", this._m("exportTip"));
	b.setAttribute("aria-haspopup", "listbox");
	b.setAttribute("aria-expanded", "false");
	return b;
};

JtKb.prototype._prioText = function(p) {
	return p === "high" ? "\u25b2 " + this._m("prio_high") : p === "low" ? "\u25bc " + this._m("prio_low") : this._m("prio_normal");
};

JtKb.prototype._colPath = function(col) {
	return col ? (col.path ? String(col.path).replace(/\//g, " / ") : col.name) : "";
};

/* one table row for a card */
JtKb.prototype._exportCells = function(card) {
	var col = this._cardColumn(card), tags = [], ts = card.tags || [];
	for (var i = 0; i < ts.length; i++) {
		tags.push(ts[i].name);
	}
	return {
		list: this._colPath(col) || "", subject: card.subject || "", location: card.location || "",
		priority: this._prioText(card.priority), status: this._m("status_" + (card.status || "NEED")),
		percent: JtKb.pctOf(card), start: card.start || "", due: card.due || "", tags: tags.join(", "),
		owner: card.owner && card.owner.zid ? this._ownerLabel(card.owner) : "", completed: card.completed || ""
	};
};

/* the spreadsheet font of the language (i18n "exportFont"): a font name only, else Calibri */
JtKb.exportFont = function(name) {
	return /^[A-Za-z][A-Za-z0-9 \-]{0,40}$/.test(String(name || "")) ? String(name) : "Calibri";
};

/* groups and cards in the order of the current view: [{ group, depth, cards: [], depths: [] (Gantt: each task row's tree depth) }] */
JtKb.prototype._exportGroups = function() {
	var out = [], i, j, me = this;
	if (this._view === "gantt" && this._ganttEl) {
		// exactly what the Gantt shows: its group rows and task rows in order (collapsed groups stay collapsed)
		var rows = this._ganttEl.querySelectorAll(".JtKb-gGroupRow, .JtKb-gTaskRow"), cur = null;
		for (i = 0; i < rows.length; i++) {
			if (JtKb.hasClass(rows[i], "JtKb-gGroupRow")) {
				var nm = rows[i].querySelector(".JtKb-gGroupName");
				cur = { group: nm ? nm.textContent : "", depth: +(rows[i].getAttribute("data-depth") || 0), cards: [], depths: [] };
				out.push(cur);
			} else {
				var card = this._gCards && this._gCards[rows[i].getAttribute("data-id")];
				if (card) {
					if (!cur) {
						cur = { group: null, depth: 0, cards: [], depths: [] };
						out.push(cur);
					}
					cur.cards.push(card);
					cur.depths.push(+(rows[i].getAttribute("data-depth") || 0));
				}
			}
		}
		return out;
	}
	if (this._view === "tags") {
		var tcols = this._tagColumns(false), cards = this._filtered(this._data.cards), none = [];
		for (i = 0; i < tcols.length; i++) {
			var g = { group: tcols[i].name, depth: 0, cards: [] };
			for (j = 0; j < cards.length; j++) {
				var ts = cards[j].tags || [];
				for (var k = 0; k < ts.length; k++) {
					if (!ts[k].foreign && String(ts[k].id) === String(tcols[i].id)) {
						g.cards.push(cards[j]);
						break;
					}
				}
			}
			g.cards = JtKanban.sortCards(g.cards, this._today);
			out.push(g);
		}
		for (j = 0; j < cards.length; j++) {
			var own = 0, tj = cards[j].tags || [];
			for (k = 0; k < tj.length; k++) {
				if (!tj[k].foreign) {
					own++;
				}
			}
			if (!own) {
				none.push(cards[j]);
			}
		}
		out.push({ group: this._m("tagNone"), depth: 0, cards: JtKanban.sortCards(none, this._today) });
		return out;
	}
	var cols = this._visibleColumns(), open = this._filtered(this._data.cards);
	for (i = 0; i < cols.length; i++) {
		var list = [];
		for (j = 0; j < open.length; j++) {
			if (String(open[j].folderId) === String(cols[i].id)) {
				list.push(open[j]);
			}
		}
		out.push({ group: this._colPath(cols[i]), depth: 0, cards: JtKanban.sortCards(list, this._today) });
	}
	if (!this._prefs.doneHidden) {
		out.splice(Math.min(this._donePosition(cols), out.length), 0,
			{ group: this._m("doneColumn"), depth: 0, cards: this._filtered(this._data.doneCards) });
	}
	return out;
};

/* the filters in force, as one line for the title area */
JtKb.prototype._exportSummary = function() {
	var parts = [this._m(this._view === "gantt" ? "viewGantt" : this._view === "tags" ? "viewTags" : "viewBoard")];
	parts.push(this._m("quick_" + this._quick));
	if (this._query) {
		parts.push(this._m("searchPlaceholder").replace(/[,\uff0c\u3001].*$/, "") + ": " + this._query);
	}
	if (this._tagFilter) {
		parts.push(this._m("tags") + ": " + this._tagById(this._tagFilter).name);
	}
	if (this._view === "gantt") {
		var r = this._gRange();
		if (r) {
			parts.push(this._m("ganttRange") + ": " + r.from + " - " + r.to);
		}
	}
	return parts.join(" \u00b7 ");
};

JtKb.prototype._exportModel = function() {
	var groups = this._exportGroups(), rows = [], grows = [], i, j, c, ds, now = new Date();
	var stamp = JtKb.today() + " " + JtKb.pad(now.getHours()) + ":" + JtKb.pad(now.getMinutes());
	for (i = 0; i < groups.length; i++) {
		if (groups[i].group !== null) {
			rows.push({ group: groups[i].group, depth: groups[i].depth });
			grows.push({ group: groups[i].group, depth: groups[i].depth });
		}
		for (j = 0; j < groups[i].cards.length; j++) {
			c = groups[i].cards[j];
			var dp = groups[i].depths ? groups[i].depths[j] || 0 : 0;   // the Gantt's tree indent, kept in the sheets
			rows.push({ cells: this._exportCells(c), depth: dp });
			ds = JtKanban.dueState(c, this._today) || { state: "none" };
			grows.push({ name: c.subject || this._m("noSubject"), depth: dp, start: c.start, due: c.due,
				state: c.status === "COMP" ? "comp" : ds.state, milestone: !c.start && !!c.due });
		}
	}
	var range = this._gRange(), G = this._g, from = range ? range.from : (G ? G.from : JtKb.addDays(this._today, -14));
	var to = range ? range.to : (G ? G.to : JtKb.addDays(this._today, 60));
	var accent = this._accent ? this._accent.accent : JtKb.FALLBACK_ACCENT;
	var hex = "";
	for (i = 0; i < 3; i++) {
		hex += (accent[i] < 16 ? "0" : "") + accent[i].toString(16).toUpperCase();
	}
	return {
		title: this._m("exportTitle"), subtitle: stamp + " \u00b7 " + this._exportSummary(),
		sheetList: this._m("exportSheetList"), sheetGantt: this._m("exportSheetGantt"), accent: hex, font: JtKb.exportFont(this._m("exportFont")),
		columns: [
			{ key: "list", label: this._m("list"), width: 24 }, { key: "subject", label: this._m("subject"), width: 42, type: "wrap" },
			{ key: "location", label: this._m("location"), width: 18 }, { key: "priority", label: this._m("priority"), width: 10, type: "center" },
			{ key: "status", label: this._m("status"), width: 12, type: "center" }, { key: "percent", label: this._m("percent"), width: 10, type: "pct" },
			{ key: "start", label: this._m("start"), width: 12, type: "date" }, { key: "due", label: this._m("due"), width: 12, type: "date" },
			{ key: "tags", label: this._m("tags"), width: 18 }, { key: "owner", label: this._m("exportOwner"), width: 22 },
			{ key: "completed", label: this._m("exportCompleted"), width: 12, type: "date" }
		],
		rows: rows,
		gantt: { from: from, to: to, unit: this._prefs.ganttScale === "day" ? "day" : this._prefs.ganttScale === "month" ? "month" : "week",
			today: this._today, nameLabel: this._m("ganttTask"), monthFormat: this._m("monthLabel"),
			monthShortFormat: this._m("monthShort"), monthNames: this._m("monthsShort").split("|"), rows: grows }
	};
};

JtKb.prototype.exportAs = function(fmt) {
	var me = this;
	try {
		var model = this._exportModel();
		var result = JtKbExport.build(fmt, model);
		JtKbExport.download(result, "kanban-" + JtKb.today().replace(/-/g, "") + "." + result.ext);
		this._lastExport = { fmt: fmt, size: result.bytes.length };
		this._toast(this._f("exported", [result.ext.toUpperCase()]));
	} catch (e) {
		this._toast(this._m("exportFailed"), { error: true });
	}
};
