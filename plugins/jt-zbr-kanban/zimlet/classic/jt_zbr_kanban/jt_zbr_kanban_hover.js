/*
 * jt-zbr-kanban Classic: hover card - pointing at a card, a Gantt bar or diamond, or a Gantt task name shows a small
 * floating card with the task's details after a short pause (also on keyboard focus). It replaces the browser's
 * title tooltips on those items. Hidden on leave, scroll, Esc and while dragging. Task content is only added as text.
 */

JtKb.HOVER_DELAY_MS = 150;
JtKb.HOVER_SELECTOR = ["JtKb-card", "JtKb-gBarEl", "JtKb-gMile", "JtKb-gTaskName"];

/* the hover target (an element with data-id) for an event target, or null */
JtKb.prototype._hoverTarget = function(t) {
	for (var i = 0; i < JtKb.HOVER_SELECTOR.length; i++) {
		var el = JtKb.closest(t, JtKb.HOVER_SELECTOR[i], this._root);
		if (el && el.getAttribute("data-id") && !JtKb.hasClass(el, "JtKb-ghost")) {
			return el;
		}
	}
	return null;
};

JtKb.prototype._initHover = function() {
	var me = this, root = this._root;
	// the board behind is dimmed while a card is shown, and an arrow points at the item it is about: the floating card
	// reads as a layer above the board, not as one more card on it (all three ignore the pointer)
	// the dimming lives in the board area (its own stacking layer): it never covers the toolbar, the side panel, menus,
	// dialogs or toasts, and the item lifted above it stays below those too
	this._hoverScrim = JtKb.add(this._main || root, JtKb.el("div", "JtKb-hvScrim"));
	this._hoverScrim.setAttribute("aria-hidden", "true");
	var hc = this._hoverEl = JtKb.add(root, JtKb.el("div", "JtKb-hover"));
	hc.setAttribute("role", "tooltip");
	this._hoverArrow = JtKb.add(root, JtKb.el("div", "JtKb-hvArrow"));
	this._hoverArrow.setAttribute("aria-hidden", "true");
	hc.id = Dwt.getNextId("JtKbHover_");
	var enter = function(ev) {
		ev = ev || window.event;
		var el = me._hoverTarget(ev.target || ev.srcElement);
		if (el === me._hoverOn) {
			return;
		}
		me._hideHover(true);
		if (!el || me._dragging || me._press) {
			return;
		}
		me._hoverOn = el;
		me._hoverTimer = window.setTimeout(function() {
			me._showHover(el);
		}, JtKb.HOVER_DELAY_MS);
	};
	root.addEventListener("mouseover", enter, false);
	root.addEventListener("focusin", enter, false);
	root.addEventListener("mouseout", function(ev) {
		var to = ev.relatedTarget;
		if (me._hoverOn && (!to || me._hoverTarget(to) !== me._hoverOn)) {
			me._hideHover(true);   // maybe on to the next item: keep the dimming a moment
		}
	}, false);
	root.addEventListener("focusout", function() {
		me._hideHover(true);
	}, false);
	root.addEventListener("scroll", function() {
		// a redraw restores scroll positions (scroll events): only scrolling by the user hides the card
		if (new Date().getTime() - (me._renderedAt || 0) > 400) {
			me._hideHover();
		}
	}, true);
	root.addEventListener("mousedown", function() {
		me._hideHover();
	}, true);
	document.addEventListener("keydown", function(ev) {
		if ((ev || window.event).keyCode === 27) {
			me._hideHover();
		}
	}, false);
};

/* moving: the pointer left the item (maybe on to the next one); otherwise (click, drag, Esc, scroll, view or tab
   switch) everything goes at once */
JtKb.prototype._hideHover = function(moving) {
	window.clearTimeout(this._hoverTimer);
	if (this._hoverOn) {
		this._hoverOn.removeAttribute("aria-describedby");
		JtKb.toggleClass(this._hoverOn, "JtKb-hoverSrc", false);
	}
	if (this._hoverRow) {
		JtKb.toggleClass(this._hoverRow, "JtKb-hoverRow", false);
		this._hoverRow = null;
	}
	this._hoverOn = null;
	if (this._hoverEl) {
		this._hoverEl.className = "JtKb-hover";
		this._hoverArrow.className = "JtKb-hvArrow";
		var scrim = this._hoverScrim;
		window.clearTimeout(this._scrimTimer);
		if (moving) {   // moving straight on to the next item keeps the board dimmed (no flicker)
			this._scrimTimer = window.setTimeout(function() {
				scrim.className = "JtKb-hvScrim";
			}, JtKb.HOVER_SCRIM_HOLD_MS);
		} else {
			scrim.className = "JtKb-hvScrim JtKb-hvScrimOff";   // no fade-out either
		}
	}
};
JtKb.HOVER_SCRIM_HOLD_MS = 250;

JtKb.prototype._showHover = function(el) {
	var id = el.getAttribute("data-id");
	var card = this._cardById(id) || (this._gCards && this._gCards[id]);
	if (!card || !el.parentNode || this._dragging) {
		return;
	}
	var hc = this._hoverEl;
	JtKb.clear(hc);
	this._hoverContent(hc, card);
	hc.className = "JtKb-hover JtKb-show";
	window.clearTimeout(this._scrimTimer);
	this._hoverScrim.className = "JtKb-hvScrim JtKb-show";
	JtKb.toggleClass(el, "JtKb-hoverSrc", true);   // the item the card belongs to stands out too (above the dimming)
	// a Gantt item: its whole row is lifted above the dimming (the row is its own stacking layer)
	var row = JtKb.closest(el, "JtKb-gRow", this._root);
	if (row) {
		this._hoverRow = row;
		JtKb.toggleClass(row, "JtKb-hoverRow", true);
	}
	el.setAttribute("aria-describedby", hc.id);
	// beside the item (right, else left), kept inside the window
	var r = el.getBoundingClientRect(), w = hc.offsetWidth, h = hc.offsetHeight;
	var vw = window.innerWidth || document.documentElement.clientWidth, vh = window.innerHeight || document.documentElement.clientHeight;
	var gap = JtKb.HOVER_GAP, side = "right";
	var x = r.right + gap, y = r.top;
	if (x + w > vw - 8) {
		x = r.left - w - gap;
		side = "left";
	}
	if (x < 8) {   // no room on either side: below the item
		x = Math.min(Math.max(8, r.left), vw - w - 8);
		y = r.bottom + gap;
		side = "below";
	}
	if (y + h > vh - 8) {
		y = Math.max(8, vh - h - 8);
	}
	x = Math.round(x);
	y = Math.round(y);
	hc.style.left = x + "px";
	hc.style.top = y + "px";
	// the arrow: on the card's edge facing the item, at the item's first line (or its middle when short); it takes the
	// header colour where it meets the header
	var a = this._hoverArrow, head = hc.firstChild, headH = head ? head.offsetHeight : 0, ax, ay, onHead, half = 8;
	if (side === "below") {
		if (y < r.bottom) {   // pushed up over the item (short window): no arrow
			return;
		}
		ax = Math.min(Math.max(r.left + Math.min(r.width / 2, 24), x + 14), x + w - 14);
		ay = y;
		onHead = true;
	} else {
		ay = Math.min(Math.max(r.top + Math.min(r.height / 2, 20), y + 12), y + h - 12);
		ax = side === "right" ? x : x + w;
		// all of the arrow on the header or all of it on the body, never across their border
		if (ay - y + half > headH && ay - y - half < headH) {
			ay = ay - y < headH ? y + headH - half : y + headH + half;
		}
		onHead = ay - y < headH;
	}
	a.style.left = Math.round(ax) + "px";
	a.style.top = Math.round(ay) + "px";
	a.className = "JtKb-hvArrow JtKb-show JtKb-hvArrow-" + side + (onHead ? " JtKb-hvArrow-head" : "");
};
JtKb.HOVER_GAP = 10;

JtKb.prototype._hoverContent = function(hc, card) {
	var col = this._cardColumn(card), ds = JtKanban.dueState(card, this._today) || { state: "none" }, row, i;
	var head = JtKb.add(hc, JtKb.el("div", "JtKb-hvHead"));
	if (card.priority === "high") {
		JtKb.add(head, JtKb.el("span", "JtKb-prio JtKb-prioHigh", "\u25b2"));
	} else if (card.priority === "low") {
		JtKb.add(head, JtKb.el("span", "JtKb-prio JtKb-prioLow", "\u25bc"));
	}
	JtKb.add(head, JtKb.el("span", "JtKb-hvSubj", card.subject || this._m("noSubject")));
	var add = function(me, label, value, cls) {
		if (value === null || value === undefined || value === "") {
			return null;
		}
		var r = JtKb.add(hc, JtKb.el("div", "JtKb-hvRow" + (cls ? " " + cls : "")));
		JtKb.add(r, JtKb.el("span", "JtKb-hvLabel", label));
		var v = JtKb.add(r, JtKb.el("span", "JtKb-hvValue"));
		if (typeof value === "string") {
			JtKb.setText(v, value);
		} else {
			v.appendChild(value);
		}
		return v;
	};
	add(this, this._m("list"), this._colPath(col));
	if (card.owner && card.owner.zid) {
		add(this, this._m("exportOwner"), this._ownerLabel(card.owner));
	}
	add(this, this._m("priority"), this._m("prio_" + (card.priority || "normal")));
	add(this, this._m("status"), this._m("status_" + (card.status || "NEED")));
	var pct = JtKb.pctOf(card);
	var pw = JtKb.el("span", "JtKb-hvPct");
	JtKb.add(pw, JtKb.progressBar(pct, "JtKb-hvBar"));
	JtKb.add(pw, JtKb.el("span", null, pct + "%"));
	add(this, this._m("percent"), pw);
	if (card.start || card.due) {
		var dates = this._rangeText(card.start, card.due);
		var label = card.status === "COMP" ? "" : this._dueLabel(ds);
		var dv = JtKb.el("span", "JtKb-hvDates");
		JtKb.add(dv, document.createTextNode((card.start ? card.start + " - " : "") + (card.due || "")));
		if (label) {
			JtKb.add(dv, JtKb.el("span", "JtKb-tag JtKb-dueTag JtKb-dueTag-" + ds.state, label));
		}
		add(this, card.start ? this._m("ganttRange") : this._m("due"), dv);
		dates = null;
	}
	add(this, this._m("location"), card.location || "");
	if (card.tags && card.tags.length) {
		var tw = JtKb.el("span", "JtKb-hvTags");
		for (i = 0; i < card.tags.length; i++) {
			JtKb.add(tw, this._tagChip(card.tags[i]));
		}
		add(this, this._m("tags"), tw);
	}
	if (card.firstProgress && card.firstProgress.text) {
		row = JtKb.add(hc, JtKb.el("div", "JtKb-hvProg"));
		JtKb.add(row, JtKb.el("span", "JtKb-progStamp", String(card.firstProgress.stamp || "").replace(/^\[|\]$/g, "")));
		JtKb.add(row, document.createTextNode(" " + card.firstProgress.text));
	}
	var lock = this._lockReason(card, col);
	if (lock) {
		JtKb.add(hc, JtKb.el("div", "JtKb-hvLock", lock));
	}
};
