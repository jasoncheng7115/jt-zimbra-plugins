/*
 * jt-zbr-kanban Classic: board view - columns (task lists + the virtual "done" column), cards, drag and drop
 * (mouse events, so it can be driven the same way everywhere), quick add.
 * Task content is only added as text.
 */

JtKb.prototype._can = function(col, card, action) {
	try {
		return !!JtKanban.can(col, card, action);
	} catch (e) {
		return false;
	}
};

/* the real column of a card (its task list), or null when that list is not on the board */
JtKb.prototype._cardColumn = function(card) {
	return card ? this._columnById(card.folderId) : null;
};

/* remove title attributes (tooltips) inside an element; aria-labels stay */
JtKb.stripTitles = function(el) {
	el.removeAttribute("title");
	var tt = el.querySelectorAll("[title]");
	for (var i = 0; i < tt.length; i++) {
		tt[i].removeAttribute("title");
	}
};

/*
 * Where the done column goes among the visible lists: its place in prefs.order ("done" counts like a list id;
 * the number of visible lists listed before it), else last.
 */
JtKb.prototype._donePosition = function(cols) {
	var order = this._prefs.order || [], at = JtKb.indexOf(order, JtKb.DONE_ID), n = 0, i, j;
	if (at < 0) {
		return cols.length;
	}
	for (i = 0; i < cols.length; i++) {
		for (j = 0; j < at; j++) {
			if (String(order[j]) === String(cols[i].id)) {
				n++;
				break;
			}
		}
	}
	return n;
};

/* folder colour: "#rrggbb" or a Zimbra colour number (1 blue ... 9 orange) */
JtKb.FOLDER_COLORS = [null, "#3c7bd1", "#1fa5b8", "#2e9e4f", "#7f51c1", "#d23b3b", "#c9a400", "#d84f9e", "#7d8790", "#e07b1a"];
JtKb.colorOf = function(c) {
	if (typeof c === "number") {
		return JtKb.FOLDER_COLORS[c] || null;
	}
	return /^#[0-9a-fA-F]{3}([0-9a-fA-F]{3})?$/.test(String(c || "")) ? String(c) : null;
};

JtKb.prototype._filtered = function(cards) {
	var out = JtKanban.filterCards(cards, this._query, this._quick, this._today), tag = this._tagFilter;
	if (!tag) {
		return out;
	}
	var kept = [];
	for (var i = 0; i < out.length; i++) {
		var ts = out[i].tags || [];
		for (var j = 0; j < ts.length; j++) {
			// foreign: a tag of a shared list's owner (its id is from the owner's mailbox) never matches the user's tags
			if (!ts[j].foreign && String(ts[j].id) === tag) {
				kept.push(out[i]);
				break;
			}
		}
	}
	return kept;
};

/* tag colour: "#rrggbb" or a Zimbra colour number; no colour = grey */
JtKb.tagRgb = function(c) {
	var hex = JtKb.colorOf(c) || "#7d8790";
	if (hex.length === 4) {
		hex = "#" + hex.charAt(1) + hex.charAt(1) + hex.charAt(2) + hex.charAt(2) + hex.charAt(3) + hex.charAt(3);
	}
	return [parseInt(hex.substr(1, 2), 16), parseInt(hex.substr(3, 2), 16), parseInt(hex.substr(5, 2), 16)];
};

/* a tag chip: a light tint of the tag colour, text and border in a shade of it that reads (contrast >= 4.5), and a dot
   in the tag's own colour (strong colours as a full background made dark text hard to read) */
JtKb.prototype._tagChip = function(tag, cls) {
	var c = JtKb.tagRgb(tag.color), dark = !!(this._root && /\bJtKb-dark\b/.test(this._root.className));
	var surface = dark ? [32, 34, 37] : [255, 255, 255];
	var bg = JtKb.mix(surface, c, dark ? 0.30 : 0.16), fg = c, toward = dark ? [255, 255, 255] : [0, 0, 0], n = 0;
	while (JtKb.contrast(fg, bg) < 4.5 && n++ < 40) {
		fg = JtKb.mix(fg, toward, 0.08);
	}
	var chip = JtKb.el("span", "JtKb-tagChip" + (cls ? " " + cls : ""));
	var dot = JtKb.add(chip, JtKb.el("span", "JtKb-tagDot"));
	dot.style.backgroundColor = JtKb.rgbStr(c);
	JtKb.add(chip, JtKb.el("span", "JtKb-tagName", tag.name || "?"));
	chip.style.backgroundColor = JtKb.rgbStr(bg);
	chip.style.color = JtKb.rgbStr(fg);
	chip.style.borderColor = JtKb.rgbStr(JtKb.mix(bg, c, 0.55));
	chip.title = this._m("tags") + ": " + (tag.name || "");
	chip.setAttribute("data-tag", String(tag.id || ""));
	return chip;
};

/* card: at most 2 tag chips, then "+N" (tooltip lists all) */
JtKb.prototype._cardTags = function(parent, tags) {
	if (!tags || !tags.length) {
		return;
	}
	for (var i = 0; i < tags.length && i < 2; i++) {
		JtKb.add(parent, this._tagChip(tags[i]));
	}
	if (tags.length > 2) {
		var names = [];
		for (i = 0; i < tags.length; i++) {
			names.push(tags[i].name);
		}
		var more = JtKb.add(parent, JtKb.el("span", "JtKb-tag JtKb-tagMore", "+" + (tags.length - 2)));
		more.title = this._m("tags") + ": " + names.join(", ");
	}
};

JtKb.prototype._renderBoard = function() {
	var board = this._boardEl;
	// keep the scroll positions across re-renders
	var scroll = { left: board.scrollLeft, cols: {} };
	var bodies = board.querySelectorAll(".JtKb-colBody");
	for (var b = 0; b < bodies.length; b++) {
		scroll.cols[bodies[b].getAttribute("data-col")] = bodies[b].scrollTop;
	}
	var act = document.activeElement;
	this._qaHadFocus = !!(act && act.className === "JtKb-quickInput" && board.contains(act));
	JtKb.clear(board);

	var cols = this._visibleColumns();
	var cards = this._filtered(this._data.cards);
	var byCol = {};
	for (var i = 0; i < cards.length; i++) {
		var k = String(cards[i].folderId);
		(byCol[k] = byCol[k] || []).push(cards[i]);
	}
	var doneAt = this._donePosition(cols);
	for (var c = 0; c <= cols.length; c++) {
		if (c === doneAt && !this._prefs.doneHidden) {
			this._renderDoneColumn(board);
		}
		if (c < cols.length) {
			this._renderColumn(board, cols[c], JtKanban.sortCards(byCol[String(cols[c].id)] || [], this._today));
		}
	}
	if (!cols.length) {
		JtKb.add(board, JtKb.el("div", "JtKb-emptyBoard", this._m("noLists")));
	}

	board.scrollLeft = scroll.left;
	bodies = board.querySelectorAll(".JtKb-colBody");
	for (b = 0; b < bodies.length; b++) {
		var top = scroll.cols[bodies[b].getAttribute("data-col")];
		if (top) {
			bodies[b].scrollTop = top;
		}
	}
	if (this._quickAddCol) {
		this._showQuickAdd(this._quickAddCol, true);
	}
	this._markPanelCard();
};

JtKb.prototype._ownerBadge = function(owner, cls) {
	var name = this._ownerName(owner), label = this._ownerLabel(owner);
	var ini = JtKb.initials(name);
	var b = JtKb.el("span", "JtKb-badge" + (JtKb.CJK_RE.test(ini) ? " JtKb-badgeCjk" : "") + (cls ? " " + cls : ""), ini);
	b.title = label;
	b.setAttribute("aria-label", label);
	return b;
};

JtKb.prototype._icon = function(parent, cls, title) {
	var i = JtKb.add(parent, JtKb.el("span", "JtKb-ico " + cls));
	if (title) {
		i.title = title;
		i.setAttribute("aria-label", title);
		i.setAttribute("role", "img");
	}
	return i;
};

/* tooltip for "shared with others": who, and with which rights (if the core passes the grants) */
JtKb.prototype._sharedOutTitle = function(col) {
	var lines = [this._m("sharedOut")];
	var grants = col.grants || [];
	for (var i = 0; i < grants.length; i++) {
		var g = grants[i] || {};
		var kinds = { grp: this._m("granteeGroup"), dom: this._m("granteeDomain"), all: this._m("granteeAll"),
			pub: this._m("granteePublic"), guest: this._m("granteeGuest") };
		var who = g.name || kinds[g.type] || "?";
		if (g.type === "grp" && g.name) {
			who = kinds.grp + " " + g.name;
		}
		lines.push(who + ": " + this._permText(g.perm));
	}
	return lines.join("\n");
};

JtKb.prototype._permText = function(perm) {
	perm = String(perm || "");
	if (perm.indexOf("w") >= 0) {
		return this._m("permEdit");
	}
	return perm.indexOf("r") >= 0 ? this._m("permRead") : perm;
};

JtKb.prototype._renderColumn = function(board, col, cards) {
	var me = this;
	var cls = "JtKb-col";
	if (col.shared === "sharedIn") { cls += " JtKb-sharedIn"; }
	if (col.shared === "sharedOut") { cls += " JtKb-sharedOut"; }
	if (col.readOnly) { cls += " JtKb-ro"; }
	if (col.broken) { cls += " JtKb-broken"; }
	var collapsed = this._isCollapsed(String(col.id));
	if (collapsed) { cls += " JtKb-collapsed"; }
	var el = JtKb.add(board, JtKb.el("section", cls));
	el.setAttribute("data-col", String(col.id));
	el.setAttribute("aria-label", col.name || "");

	var head = JtKb.add(el, JtKb.el("div", "JtKb-colHead"));
	var title = JtKb.add(head, JtKb.el("div", "JtKb-colTitle"));
	var color = JtKb.colorOf(col.color);
	if (color) {
		var dot = JtKb.add(title, JtKb.el("span", "JtKb-colDot"));
		dot.style.backgroundColor = color;
	}
	var nm = JtKb.add(title, JtKb.el("span", "JtKb-colName", col.name || ""));
	nm.title = col.path || col.name || "";   // sub-lists: the parent path
	if (col.shared === "sharedOut") {
		this._icon(title, "JtKb-i-shared", this._sharedOutTitle(col));
	}
	if (col.shared === "sharedIn") {
		this._icon(title, "JtKb-i-sharedIn", this._f("sharedInTitle", [this._ownerLabel(col.owner)]));
	}
	if (col.readOnly && !col.broken) {
		this._icon(title, "JtKb-i-lock", this._m("readOnlyList"));
	}
	if (!col.broken) {
		JtKb.add(title, JtKb.el("span", "JtKb-count", cards.length));
	}
	this._collapseButton(title, el, collapsed, function() {
		me._toggleCollapsed(col.id);
	});
	if (!col.broken && this._can(col, null, "create")) {
		var add = this._button(title, null, "JtKb-colAdd", "JtKb-i-plus", function() {
			me._showQuickAdd(col.id);
		});
		add.title = this._m("quickAddTitle");
		add.setAttribute("aria-label", this._m("quickAddTitle"));
	}
	if (col.shared === "sharedIn") {
		var ow = JtKb.add(head, JtKb.el("div", "JtKb-colOwner"));
		JtKb.add(ow, this._ownerBadge(col.owner));
		var on = JtKb.add(ow, JtKb.el("span", "JtKb-colOwnerName", this._ownerName(col.owner)));
		on.title = this._ownerLabel(col.owner);
		if (col.readOnly && !col.broken) {
			JtKb.add(ow, JtKb.el("span", "JtKb-roTag", this._m("readOnly")));
		}
	}

	var qa = JtKb.add(el, JtKb.el("div", "JtKb-quickAdd"));
	qa.setAttribute("data-col", String(col.id));

	var body = JtKb.add(el, JtKb.el("div", "JtKb-colBody"));
	body.setAttribute("data-col", String(col.id));
	if (col.broken) {
		var bm = JtKb.add(body, JtKb.el("div", "JtKb-brokenMsg"));
		JtKb.add(bm, JtKb.el("strong", null, this._m("brokenTitle")));
		JtKb.add(bm, JtKb.el("p", null, this._m("brokenReason")));
		JtKb.add(bm, JtKb.el("p", "JtKb-hint", this._m("brokenHint")));
		return;
	}
	this._renderCards(body, col.id, cards, function(card) {
		return me._renderCard(card, col);
	});
	if (!cards.length) {
		JtKb.add(body, JtKb.el("div", "JtKb-empty", this._filterCount() ? this._m("noMatch") : this._m("noTasks")));
	}
};

JtKb.prototype._renderDoneColumn = function(board) {
	var me = this, col = this._doneColumn();
	var collapsed = this._isCollapsed(JtKb.DONE_ID);
	var el = JtKb.add(board, JtKb.el("section", "JtKb-col JtKb-doneCol" + (collapsed ? " JtKb-collapsed" : "")));
	el.setAttribute("data-col", JtKb.DONE_ID);
	el.setAttribute("aria-label", col.name);
	var cards = this._filtered(this._data.doneCards).slice(0);
	cards.sort(function(a, b) {   // newest first, then by subject; consistent (0 for equal) as sort requires
		var x = a.completed || a.due || "", y = b.completed || b.due || "", s = a.subject || "", t = b.subject || "";
		return x < y ? 1 : x > y ? -1 : s < t ? -1 : s > t ? 1 : 0;
	});
	var head = JtKb.add(el, JtKb.el("div", "JtKb-colHead"));
	var title = JtKb.add(head, JtKb.el("div", "JtKb-colTitle"));
	this._icon(title, "JtKb-i-done");
	JtKb.add(title, JtKb.el("span", "JtKb-colName", col.name));
	JtKb.add(title, JtKb.el("span", "JtKb-count", cards.length));
	this._collapseButton(title, el, collapsed, function() {
		me._toggleCollapsed(JtKb.DONE_ID);
	});
	if (!collapsed) {
		JtKb.add(head, JtKb.el("div", "JtKb-colSub", this._fn("doneSub", this._prefs.doneDays)));
	}
	var body = JtKb.add(el, JtKb.el("div", "JtKb-colBody"));
	body.setAttribute("data-col", JtKb.DONE_ID);
	if (collapsed) {
		return;
	}
	this._renderCards(body, JtKb.DONE_ID, cards, function(card) {
		return me._renderCard(card, me._cardColumn(card) || col, true);
	});
	if (!cards.length) {
		JtKb.add(body, JtKb.el("div", "JtKb-empty", this._m(this._filterCount() ? "noMatch" : "noDone")));
	}
};

/*
 * Collapse button (left of "+"). A collapsed column is a narrow strip: name written vertically, count, icons, the
 * expand button; a click anywhere on the strip expands it. Cards can still be dropped on the strip.
 */
JtKb.prototype._collapseButton = function(title, colEl, collapsed, toggle) {
	var tg = this._button(title, null, "JtKb-colAdd JtKb-collapseBtn", collapsed ? "JtKb-i-expand" : "JtKb-i-collapse", function(ev) {
		if (ev && ev.stopPropagation) {
			ev.stopPropagation();
		}
		toggle();
	});
	tg.title = this._m(collapsed ? "expand" : "collapse");
	tg.setAttribute("aria-label", tg.title);
	tg.setAttribute("aria-expanded", collapsed ? "false" : "true");
	if (collapsed) {
		colEl.title = tg.title;
		colEl.onclick = function(ev) {
			ev = ev || window.event;
			if (!JtKb.closest(ev.target || ev.srcElement, "JtKb-colAdd", colEl)) {
				toggle();
			}
		};
	}
	return tg;
};

/*
 * Collapsed columns: Settings decide how each column starts ("Expanded by default"); the chevron only changes it for
 * this visit (back to the setting whenever the board is entered or the page loaded).
 * key: a list id, JtKb.DONE_ID, or "tag:<id>" in the Tags view
 */
JtKb.prototype._isCollapsed = function(key) {
	key = String(key);
	if (this._collapsedNow && this._collapsedNow.hasOwnProperty(key)) {
		return this._collapsedNow[key];
	}
	if (key === JtKb.DONE_ID) {
		return !!this._prefs.doneCollapsed;
	}
	if (key.indexOf("tag:") === 0) {
		return JtKb.indexOf(this._prefs.tagCollapsedDefault, key.substring(4)) >= 0;
	}
	return JtKb.indexOf(this._prefs.collapsedDefault, key) >= 0;
};

JtKb.prototype._toggleCollapsed = function(key) {
	this._collapsedNow = this._collapsedNow || {};
	this._collapsedNow[String(key)] = !this._isCollapsed(key);
	this._renderView();
};

/* at most CARD_PAGE cards per column at first (a huge shared list must not stall the page), then "show more" */
JtKb.CARD_PAGE = 200;

JtKb.prototype._renderCards = function(body, colId, cards, render) {
	var me = this;
	this._colLimit = this._colLimit || {};
	var limit = this._colLimit[colId] || JtKb.CARD_PAGE;
	for (var i = 0; i < cards.length && i < limit; i++) {
		JtKb.add(body, render(cards[i]));
	}
	if (cards.length > limit) {
		var more = this._button(body, this._f("showMore", [Math.min(JtKb.CARD_PAGE, cards.length - limit), cards.length - limit]),
			"JtKb-btn JtKb-showMore", null, function() {
				me._colLimit[colId] = limit + JtKb.CARD_PAGE;
				me._renderView();
			});
		more.setAttribute("data-col", String(colId));
	}
};

/* why a card is locked (text), or "" */
JtKb.prototype._lockReason = function(card, col) {
	if (card.recur) { return this._m("lockRecur"); }
	if (card.assignedToOther) { return this._m("lockAssigned"); }
	if (card.readOnly || (col && col.readOnly)) { return this._m("readOnlyList"); }
	if (col && col.id !== JtKb.DONE_ID && !this._can(col, card, "edit")) { return this._m("readOnly"); }
	return "";
};

JtKb.prototype._renderCard = function(card, col, inDone, inTags) {
	var ds = JtKanban.dueState(card, this._today) || { state: "none" };
	var lock = this._lockReason(card, col);
	var busy = !!(this._busy && this._busy[String(card.id)]);   // a move to another owner is running
	var movable = !busy && (inTags ? this._tagMovable(card) :
		this._prefs.dragEnabled !== false && !!col && col.id !== JtKb.DONE_ID && this._can(col, card, "move") && !lock);
	var cls = "JtKb-card JtKb-due-" + (card.status === "COMP" ? "none" : ds.state);
	if (busy) { cls += " JtKb-saving"; }
	if (card.status === "COMP") { cls += " JtKb-comp"; }
	if (lock) { cls += " JtKb-locked"; }
	if (card.readOnly || (col && col.readOnly)) { cls += " JtKb-roCard"; }
	if (movable) { cls += " JtKb-movable"; }
	if (card.owner && card.owner.zid) { cls += " JtKb-sharedCard"; }
	var el = JtKb.el("div", cls);
	el.setAttribute("data-id", String(card.id));
	el.setAttribute("tabindex", "0");
	el.setAttribute("role", "button");
	el.setAttribute("aria-label", card.subject || this._m("noSubject"));

	var top = JtKb.add(el, JtKb.el("div", "JtKb-cardTop"));
	if (card.priority === "high") {
		this._icon(top, "JtKb-prio JtKb-prioHigh", this._m("prio_high")).appendChild(document.createTextNode("\u25b2"));
	} else if (card.priority === "low") {
		this._icon(top, "JtKb-prio JtKb-prioLow", this._m("prio_low")).appendChild(document.createTextNode("\u25bc"));
	}
	JtKb.add(top, JtKb.el("div", "JtKb-subj", card.subject || this._m("noSubject")));

	var tags = JtKb.add(el, JtKb.el("div", "JtKb-tags"));
	var prefs = this._prefs, progress = prefs.cardProgress !== false;   // Settings "Cards show"
	if (card.location && prefs.cardLocation !== false) {
		var loc = JtKb.add(tags, JtKb.el("span", "JtKb-tag JtKb-loc", card.location));
		loc.title = this._m("location") + ": " + card.location;
	}
	var due = this._dueLabel(ds);
	if (card.due && card.status === "COMP") {
		due = ds.date || card.due;
	}
	if (due) {
		var dt = JtKb.add(tags, JtKb.el("span", "JtKb-tag JtKb-dueTag JtKb-dueTag-" + (card.status === "COMP" ? "none" : ds.state), due));
		dt.title = this._m("due") + ": " + card.due;
	}
	if (card.status === "WAITING" || card.status === "DEFERRED") {
		JtKb.add(tags, JtKb.el("span", "JtKb-tag JtKb-statusTag", this._m("status_" + card.status)));
	}
	var pct = progress ? JtKb.pctOf(card) : 0, pstyle = prefs.progressStyle || "barNumber";
	if (pct > 0 && (pstyle === "barNumber" || pstyle === "color")) {
		var chip = JtKb.add(tags, JtKb.el("span", "JtKb-tag JtKb-statusTag JtKb-pctTag" +
			(pstyle === "color" ? " JtKb-pct-" + JtKb.pctLevel(pct) : ""), pct + "%"));
		chip.title = this._m("percent") + ": " + pct + "%";
	}
	if (inDone && card.completed) {
		JtKb.add(tags, JtKb.el("span", "JtKb-tag JtKb-doneTag", this._f("completedOn", [card.completed.substr(5).replace("-", "/")])));
	}
	if (card.alarm) {
		this._icon(tags, "JtKb-i-bell", this._m("hasAlarm"));
	}
	if (card.hasAttach) {
		this._icon(tags, "JtKb-i-clip", this._m("hasAttach"));
	}
	if (prefs.cardTags !== false) {
		this._cardTags(tags, card.tags);
	}
	if (card.recur) {
		this._icon(tags, "JtKb-i-recur", this._m("lockRecur"));
	}
	if (lock) {
		this._icon(tags, "JtKb-i-lock", lock);
	}
	if (progress && card.firstProgress && card.firstProgress.text) {
		var p = JtKb.add(el, JtKb.el("div", "JtKb-prog"));
		var stamp = String(card.firstProgress.stamp || "").replace(/^\[|\]$/g, "");
		if (stamp) {
			JtKb.add(p, JtKb.el("span", "JtKb-progStamp", stamp.substr(5)));
		}
		JtKb.add(p, document.createTextNode(card.firstProgress.text));
		p.title = (stamp ? "[" + stamp + "] " : "") + card.firstProgress.text;
	}
	if (card.owner && card.owner.zid) {
		JtKb.add(el, this._ownerBadge(card.owner, "JtKb-cardOwner"));
	}
	if (pct > 0 && (pstyle === "barNumber" || pstyle === "bar")) {
		JtKb.add(el, JtKb.progressBar(pct, "JtKb-cardBar"));
	}
	JtKb.stripTitles(el);   // the hover card shows the details (no browser tooltips over it)
	return el;
};

/* ---------- quick add ---------- */

JtKb.prototype._showQuickAdd = function(colId, keep) {
	var box = this._boardEl.querySelector(".JtKb-quickAdd[data-col='" + String(colId).replace(/'/g, "") + "']");
	var qs = this._boardEl.querySelectorAll(".JtKb-quickAdd");
	for (var i = 0; i < qs.length; i++) {
		if (qs[i] !== box) {
			JtKb.clear(qs[i]);
			JtKb.toggleClass(qs[i], "JtKb-open", false);
		}
	}
	if (!box) {
		this._quickAddCol = null;
		return;
	}
	if (box.firstChild && !keep) {
		box.firstChild.focus();
		return;
	}
	var me = this, col = this._columnById(colId);
	var text = (keep && this._quickAddText) || "";
	JtKb.clear(box);
	JtKb.toggleClass(box, "JtKb-open", true);
	this._quickAddCol = colId;
	var input = JtKb.add(box, document.createElement("input"));
	input.type = "text";
	input.className = "JtKb-quickInput";
	input.placeholder = this._m("quickAddPlaceholder");
	input.setAttribute("aria-label", this._m("quickAddPlaceholder"));
	input.maxLength = 255;
	input.value = text;
	var hint = JtKb.add(box, JtKb.el("div", "JtKb-hint", this._m("quickAddHint")));
	hint.setAttribute("aria-hidden", "true");
	input.oninput = function() {
		me._quickAddText = input.value;
	};
	input.onkeydown = function(ev) {
		ev = ev || window.event;
		var key = ev.keyCode || ev.which;
		if (key === 13) {
			var subject = JtKb.trim(input.value);
			if (subject && JtKb.ASTRAL_BLOCKED.subject && JtKb.hasAstral(subject)) {
				JtKb.toggleClass(input, "JtKb-invalid", true);
				input.setAttribute("aria-invalid", "true");
				me._toast(me._m("errAstral"), { error: true });
				return false;
			}
			JtKb.toggleClass(input, "JtKb-invalid", false);
			if (subject && !input.disabled) {
				input.disabled = true;
				me._createTask(col, subject, input);
			}
			return false;
		}
		if (key === 27) {
			me._hideQuickAdd();
			return false;
		}
		return true;
	};
	if (!keep || this._qaHadFocus) {
		input.focus();
	}
};

JtKb.prototype._hideQuickAdd = function() {
	this._quickAddCol = null;
	this._quickAddText = "";
	var qs = this._boardEl.querySelectorAll(".JtKb-quickAdd");
	for (var i = 0; i < qs.length; i++) {
		JtKb.clear(qs[i]);
		JtKb.toggleClass(qs[i], "JtKb-open", false);
	}
};

JtKb.prototype._createTask = function(col, subject, input) {
	var me = this;
	this._getApi().create(col, subject, function(err, card) {
		if (err) {
			input.disabled = false;
			me._toast(me._errText(err), { error: true });
			return;
		}
		me._hideQuickAdd();
		if (card) {
			me._replaceCard(card);
			me._renderView();
			me._openPanel(card);
		}
		me._scheduleRefresh(300);
	});
};

/* toolbar "+ New": quick add in the first visible list where the user may add tasks */
JtKb.prototype._newFromToolbar = function() {
	if (this._view !== "board") {
		this._setView("board");
	}
	var cols = this._visibleColumns();
	for (var i = 0; i < cols.length; i++) {
		if (!cols[i].broken && this._can(cols[i], null, "create")) {
			this._showQuickAdd(cols[i].id);
			var c = this._boardEl.querySelector(".JtKb-col[data-col='" + String(cols[i].id).replace(/'/g, "") + "']");
			if (c && c.scrollIntoView) {
				c.scrollIntoView(false);
			}
			return;
		}
	}
	this._toast(this._m("noListToAdd"), { error: true });
};

/* ---------- mouse: click opens the side panel, press-and-move drags ---------- */

JtKb.DRAG_THRESHOLD = 5;

/* card clicks and drags; the same handlers serve the board and the Tags view */
JtKb.prototype._initBoardEvents = function(board) {
	var me = this;
	board.onmousedown = function(ev) {
		ev = ev || window.event;
		if (ev.button !== 0) {
			return true;
		}
		var t = ev.target || ev.srcElement;
		if (JtKb.closest(t, "JtKb-colAdd", board) || /^(INPUT|BUTTON|A|SELECT|TEXTAREA)$/.test(t.tagName)) {
			return true;
		}
		var cardEl = JtKb.closest(t, "JtKb-card", board);
		if (!cardEl) {
			return true;
		}
		me._startPress(ev, cardEl, board);
		if (ev.preventDefault) {
			ev.preventDefault();   // no text selection while dragging
		}
		return false;
	};
	board.onkeydown = function(ev) {
		ev = ev || window.event;
		var cardEl = JtKb.closest(ev.target || ev.srcElement, "JtKb-card", board);
		if (cardEl && (ev.keyCode === 13 || ev.keyCode === 32)) {
			var card = me._cardById(cardEl.getAttribute("data-id"));
			if (card) {
				me._openPanel(card);
			}
			return false;
		}
		return true;
	};
};

JtKb.prototype._startPress = function(ev, cardEl, root) {
	var me = this;
	var card = this._cardById(cardEl.getAttribute("data-id"));
	if (!card) {
		return;
	}
	root = root || this._boardEl;
	var tags = root === this._tagsEl;
	var colEl = JtKb.closest(cardEl, "JtKb-col", root);
	var fromId = colEl && colEl.getAttribute("data-col");
	var fromCol = tags ? null : fromId === JtKb.DONE_ID ? this._doneColumn() : this._columnById(fromId);
	var press = this._press = { x: ev.clientX, y: ev.clientY, cardEl: cardEl, card: card, fromCol: fromCol, fromId: fromId,
		root: root, tags: tags,
		movable: this._prefs.dragEnabled !== false && !(this._busy && this._busy[String(card.id)]) && (JtKb.hasClass(cardEl, "JtKb-movable") ||
			(!tags && fromId === JtKb.DONE_ID && this._doneCardMovable(card))), dragging: false };
	this._hideHover();
	var move = function(e) {
		me._pressMove(e || window.event, press);
	};
	var up = function(e) {
		document.removeEventListener("mousemove", move, true);
		document.removeEventListener("mouseup", up, true);
		document.removeEventListener("keydown", key, true);
		me._pressUp(e || window.event, press);
	};
	var key = function(e) {
		if ((e || window.event).keyCode === 27 && press.dragging) {
			press.cancelled = true;
			up(e);
		}
	};
	document.addEventListener("mousemove", move, true);
	document.addEventListener("mouseup", up, true);
	document.addEventListener("keydown", key, true);
};

/* a done card can be dragged back when its own list is on the board and editable */
JtKb.prototype._doneCardMovable = function(card) {
	var col = this._cardColumn(card);
	return !!col && !this._lockReason(card, col) && this._can(col, card, "move");
};

JtKb.prototype._pressMove = function(ev, press) {
	var dx = ev.clientX - press.x, dy = ev.clientY - press.y;
	if (!press.dragging) {
		if (Math.abs(dx) + Math.abs(dy) < JtKb.DRAG_THRESHOLD || !press.movable) {
			return;
		}
		this._beginDrag(press);
	}
	var g = press.ghost;
	g.style.left = (ev.clientX - press.offX) + "px";
	g.style.top = (ev.clientY - press.offY) + "px";
	// which column is under the pointer
	g.style.display = "none";
	var under = document.elementFromPoint(ev.clientX, ev.clientY);
	g.style.display = "";
	var colEl = JtKb.closest(under, "JtKb-col", press.root);
	if (press.overEl && press.overEl !== colEl) {
		JtKb.toggleClass(press.overEl, "JtKb-over", false);
	}
	press.overEl = colEl;
	if (colEl) {
		JtKb.toggleClass(colEl, "JtKb-over", true);
	}
	// scroll the board near its left and right edges
	var r = press.root.getBoundingClientRect();
	if (ev.clientX > r.right - 40) {
		press.root.scrollLeft += 20;
	} else if (ev.clientX < r.left + 40) {
		press.root.scrollLeft -= 20;
	}
};

/* drag starts: a floating copy of the card follows the pointer; every column shows whether it accepts the card */
JtKb.prototype._beginDrag = function(press) {
	press.dragging = true;
	var rect = press.cardEl.getBoundingClientRect();
	press.offX = press.x - rect.left;
	press.offY = press.y - rect.top;
	var g = press.ghost = press.cardEl.cloneNode(true);
	g.className += " JtKb-ghost";
	g.style.width = rect.width + "px";
	this._root.appendChild(g);
	JtKb.toggleClass(press.cardEl, "JtKb-dragSrc", true);
	JtKb.toggleClass(press.root, "JtKb-dragging", true);
	this._dragging = true;
	this._hideHover();
	press.targets = {};
	var cols = press.root.querySelectorAll(".JtKb-col");
	for (var i = 0; i < cols.length; i++) {
		var id = cols[i].getAttribute("data-col");
		var res = press.tags ? this._tagDropCheck(press, id) : this._dropCheck(press, id);
		press.targets[id] = res;
		if (res.same) {
			continue;
		}
		JtKb.toggleClass(cols[i], res.ok ? "JtKb-dropOk" : "JtKb-dropNo", true);
		if (!res.ok) {
			var why = JtKb.add(cols[i], JtKb.el("div", "JtKb-noDropMsg", this._m("cannotDropHere") + (res.text ? " - " + res.text : "")));
			why.setAttribute("aria-hidden", "true");
		}
	}
};

/* can the dragged card be dropped on column <id>? -> { ok, same, text, plan, toCol } */
JtKb.prototype._dropCheck = function(press, id) {
	var fromId = press.fromCol ? String(press.fromCol.id) : null;
	if (id === fromId) {
		return { ok: false, same: true };
	}
	var toCol = id === JtKb.DONE_ID ? this._doneColumn() : this._columnById(id);
	if (!toCol || toCol.broken) {
		return { ok: false, text: this._m("errBroken") };
	}
	var plan;
	try {
		plan = JtKanban.planMove(press.card, press.fromCol, toCol, this._prefs, this._cardColumn(press.card));
	} catch (e) {
		plan = { ok: false, reason: "error" };
	}
	if (!plan || !plan.ok) {
		return { ok: false, text: this._reasonText(plan && plan.reason), plan: plan };
	}
	if (id !== JtKb.DONE_ID && !this._can(toCol, press.card, "dragTo")) {
		return { ok: false, text: toCol.readOnly ? this._m("errReadOnly") : this._m("errNoAddHere") };
	}
	return { ok: true, plan: plan, toCol: toCol };
};

JtKb.prototype._endDragUi = function(press) {
	if (press.ghost && press.ghost.parentNode) {
		press.ghost.parentNode.removeChild(press.ghost);
	}
	JtKb.toggleClass(press.cardEl, "JtKb-dragSrc", false);
	JtKb.toggleClass(press.root, "JtKb-dragging", false);
	this._dragging = false;
	var cols = press.root.querySelectorAll(".JtKb-col");
	for (var i = 0; i < cols.length; i++) {
		JtKb.toggleClass(cols[i], "JtKb-dropOk", false);
		JtKb.toggleClass(cols[i], "JtKb-dropNo", false);
		JtKb.toggleClass(cols[i], "JtKb-over", false);
	}
	var msgs = press.root.querySelectorAll(".JtKb-noDropMsg");
	for (i = 0; i < msgs.length; i++) {
		msgs[i].parentNode.removeChild(msgs[i]);
	}
};

JtKb.prototype._pressUp = function(ev, press) {
	this._press = null;
	if (!press.dragging) {
		if (Math.abs(ev.clientX - press.x) + Math.abs(ev.clientY - press.y) < JtKb.DRAG_THRESHOLD) {
			this._openPanel(press.card);
		}
		return;
	}
	this._endDragUi(press);
	if (press.cancelled || !press.overEl) {
		return;
	}
	var id = press.overEl.getAttribute("data-col");
	var res = press.targets[id] || (press.tags ? this._tagDropCheck(press, id) : this._dropCheck(press, id));
	if (res.same) {
		return;
	}
	if (!res.ok) {
		if (res.text) {
			this._toast(this._m("cannotDropHere") + " - " + res.text, { error: true });
		}
		return;
	}
	if (press.tags) {
		this._doTagMove(press.card, res, press.cardEl, press.overEl);
		return;
	}
	if (res.plan && res.plan.crossOwner) {
		// another owner: the task moves into that mailbox (new id, the owner changes) - always ask first
		var me = this, card = press.card, fromCol = press.fromCol, toCol = res.toCol;
		if (this._crossBlocked(card)) {
			return;
		}
		this._confirmCrossMove(card, toCol, function() {
			me._crossConfirmed(card, fromCol, toCol);
		});
		return;
	}
	if (this._inflight && this._inflight[String(press.card.id)]) {   // its move to another owner is still running
		this._toast(this._m("crossMoveRunning"), { error: true });
		this._renderView();
		return;
	}
	this._doMove(press.card, press.fromCol, res.toCol, press.cardEl, press.overEl);
};

/*
 * Confirmation before a move to a list of another owner (in the page, like the settings dialog; Modern runs the same
 * code). onYes runs on "Move"; "Cancel", Escape or a click outside the box do nothing. Names only as text.
 */
JtKb.prototype._confirmCrossMove = function(card, toCol, onYes) {
	var me = this;
	this._closeCrossMove();
	var who = toCol && toCol.owner && toCol.owner.zid ? this._ownerLabel(toCol.owner) : null;
	var overlay = this._crossEl = JtKb.add(this._root, JtKb.el("div", "JtKb-overlay JtKb-crossOverlay"));
	var dlg = JtKb.add(overlay, JtKb.el("div", "JtKb-dialog JtKb-crossDlg"));
	dlg.setAttribute("role", "alertdialog");
	dlg.setAttribute("aria-modal", "true");
	dlg.setAttribute("aria-label", this._m("crossMoveTitle"));
	JtKb.add(dlg, JtKb.el("h2", null, this._m("crossMoveTitle")));
	var text = who ? this._f("crossMoveOther", [card.subject || "", who, toCol.name || ""]) :
		this._f("crossMoveOwn", [card.subject || "", toCol.name || ""]);
	var p = JtKb.add(dlg, JtKb.el("p", "JtKb-crossText", text));
	p.id = "JtKb-crossText";
	dlg.setAttribute("aria-describedby", p.id);
	JtKb.add(dlg, JtKb.el("p", "JtKb-hint", this._m("crossMoveNote")));
	var foot = JtKb.add(dlg, JtKb.el("div", "JtKb-dlgFoot"));
	JtKb.add(foot, JtKb.el("span", "JtKb-filler"));
	var cancel = this._button(foot, this._m("cancel"), "JtKb-btn JtKb-crossCancel", null, function() {
		me._closeCrossMove();
	});
	this._button(foot, this._m("crossMoveYes"), "JtKb-btn JtKb-primary JtKb-crossYes", null, function() {
		me._closeCrossMove();
		onYes();
	});
	overlay.onmousedown = function(ev) {
		var e = ev || window.event;
		if ((e.target || e.srcElement) === overlay) {
			me._closeCrossMove();
		}
	};
	overlay.onkeydown = function(ev) {
		if ((ev || window.event).keyCode === 27) {
			me._closeCrossMove();
			return false;
		}
		return true;
	};
	cancel.focus();   // the safe choice has the focus
};

/*
 * A card whose move to another owner is running (_busy: id -> start time): greyed, not draggable, its side panel
 * read-only. Cleared by the move's callback; a watchdog and refresh() clear it after BUSY_MS even if the callback never
 * comes (an exception somewhere in between), so a card never stays greyed until a reload. They only un-grey it: a new
 * move of that task stays blocked (_inflight) until the first move's callback has come.
 */
JtKb.BUSY_MS = 180000;

JtKb.prototype._busySet = function(id, on) {
	var me = this, key = String(id);
	this._busy = this._busy || {};
	if (on) {
		this._busy[key] = new Date().getTime();
		this._pFreeze(key);
		window.setTimeout(function() {
			if (me._busy && me._busy[key] && new Date().getTime() - me._busy[key] >= JtKb.BUSY_MS - 50) {
				me._busySet(key, false);
			}
		}, JtKb.BUSY_MS);
	} else {
		delete this._busy[key];
		this._pThaw(key, this._cardById(key));
	}
	this._renderView();
};

/* refresh(): un-grey cards whose move is not running any more, and any older than BUSY_MS (not the move counter) */
JtKb.prototype._busyExpire = function() {
	var now = new Date().getTime(), k;
	for (k in this._busy || {}) {
		if (this._busy.hasOwnProperty(k) && (!(this._inflight && this._inflight[k]) || now - this._busy[k] >= JtKb.BUSY_MS)) {
			delete this._busy[k];
			this._pThaw(k, this._cardById(k));
		}
	}
};

JtKb.prototype._closeCrossMove = function() {
	if (this._crossEl && this._crossEl.parentNode) {
		this._crossEl.parentNode.removeChild(this._crossEl);
	}
	this._crossEl = null;
};

/* move a card (drop): optimistic UI, then the core does the SOAP work; reload afterwards */
/*
 * No (second) move to another owner of this task now: its move is still running (_inflight: until that move's own
 * callback, even after the watchdog un-greyed the card), or its side panel is still writing a change.
 */
JtKb.prototype._crossBlocked = function(card) {
	var key = String(card.id), p = this._panel;
	if (this._inflight && this._inflight[key]) {
		this._toast(this._m("crossMoveRunning"), { error: true });
		return true;
	}
	if (p && String(p.card.id) === key && (p.busy || (p.queue && p.queue.length))) {
		this._toast(this._m("crossMoveSaving"), { error: true });
		return true;
	}
	return false;
};

/* "Move" in the confirmation */
JtKb.prototype._crossConfirmed = function(card, fromCol, toCol) {
	var me = this;
	if (this._crossBlocked(card)) {
		return;
	}
	// unsaved edits of this task in the side panel: save or discard first, like any other way of leaving it;
	// "keep editing" cancels the move
	if (this._panel && String(this._panel.card.id) === String(card.id) && this._pDirty()) {
		this._pGuard(function() {
			me._startCrossMove(card, fromCol, toCol);
		});
		return;
	}
	this._startCrossMove(card, fromCol, toCol);
};

/* the move itself: the card stays where it is, greyed and not draggable (its side panel read-only), until it is through */
JtKb.prototype._startCrossMove = function(card, fromCol, toCol) {
	var key = String(card.id);
	this._inflight = this._inflight || {};
	this._inflight[key] = true;
	this._busySet(key, true);
	try {
		this._doMove(card, fromCol, toCol, null, null, { allowCross: true });
	} catch (e) {   // _doMove has put its own counter back
		delete this._inflight[key];
		this._busySet(key, false);
		this._toast(this._m("errGeneric"), { error: true });
		this.refresh(true);
	}
};

JtKb.prototype._doMove = function(card, fromCol, toCol, cardEl, toEl, opts) {
	var me = this, counted = true;
	if (cardEl && toEl) {
		var body = toEl.querySelector(".JtKb-colBody");
		if (body) {
			var empty = body.querySelector(".JtKb-empty");
			if (empty) {
				body.removeChild(empty);
			}
			body.insertBefore(cardEl, body.firstChild);
			JtKb.toggleClass(cardEl, "JtKb-saving", true);
		}
	}
	this._moving = (this._moving || 0) + 1;
	var done = function() {   // the counter goes back exactly once (callback or exception)
		if (counted) {
			counted = false;
			me._moving--;
		}
	};
	try {
		this._doMoveApi(card, toCol, opts, done);
	} catch (e) {
		done();
		throw e;
	}
};

JtKb.prototype._doMoveApi = function(card, toCol, opts, done) {
	var me = this;
	this._getApi().move(card, toCol, this._prefs, function(err, newCard, info) {
		done();
		if (me._inflight) {
			delete me._inflight[String(card.id)];
		}
		if (me._busy) {
			delete me._busy[String(card.id)];
		}
		if (info && info.oldId && newCard) {
			me._pThaw(info.oldId, newCard);   // its side panel: now the moved task
		} else {
			me._pThaw(card.id, err ? card : null);
		}
		if (err) {
			// a copy may have been left in the target list (e.g. the right to delete was withdrawn meanwhile)
			me._toast(me._errText(err) + (info && info.copyId ? " " + me._m("crossMoveCopyLeft") : ""), { error: true });
			me._renderView();   // put the card back at once (the reload below may take a while)
			me.refresh(true);
			return;
		}
		if (info && info.oldId) {
			me._removeCard(info.oldId);   // moved to another owner: the task has a new id; the old card is gone
		}
		if (newCard) {
			me._replaceCard(newCard);
		}
		me._renderView();
		me._panelDataChanged(newCard);
		if (info && info.note) {
			// never "moved" when the new place is not confirmed
			me._toast(me._m(info.note === "kanban.MOVED_PARTIAL" ? "crossMovedPartial" : "crossMoveUnconfirmed"), { error: true, ms: 12000 });
		} else if (info && info.oldId) {
			me._toast(me._m("crossMoved"));
		}
		if (!newCard) {
			me.refresh(true);
			return;
		}
		me._scheduleRefresh(300);
	}, opts);
};
