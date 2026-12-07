/*
 * jt-zbr-kanban Classic: "Tags" view - one column per Zimbra tag (in the user's tag order, adjustable in Settings)
 * plus "No tags". A task with several tags shows in each of its tag columns. Dragging a card from tag A to tag B
 * removes A and adds B (to "No tags": removes A; from "No tags": adds B), through JtKanban.Api.setTags.
 * Tasks of shared lists keep their owner's tags (read-only here). Task content is only added as text.
 */

JtKb.NO_TAG = "__none";

/* the tag columns to show, in order: prefs.tagOrder first, then new tags in Zimbra's order; hidden ones removed */
JtKb.prototype._tagColumns = function(includeHidden) {
	var tags = this._data.tags || [], order = this._prefs.tagOrder || [], hidden = this._prefs.tagHidden || [], out = [], used = {}, i, j;
	for (i = 0; i < order.length; i++) {
		for (j = 0; j < tags.length; j++) {
			if (String(tags[j].id) === String(order[i]) && !used[tags[j].id]) {
				used[tags[j].id] = true;
				out.push(tags[j]);
			}
		}
	}
	for (j = 0; j < tags.length; j++) {
		if (!used[tags[j].id]) {
			out.push(tags[j]);
		}
	}
	if (includeHidden) {
		return out;
	}
	var shown = [];
	for (i = 0; i < out.length; i++) {
		if (JtKb.indexOf(hidden, String(out[i].id)) < 0) {
			shown.push(out[i]);
		}
	}
	return shown;
};

JtKb.prototype._renderTagsView = function() {
	var board = this._tagsEl, me = this;
	var scroll = board.scrollLeft;
	JtKb.clear(board);
	var cards = this._filtered(this._data.cards), cols = this._tagColumns(false), byTag = {}, none = [], i, j;
	for (i = 0; i < cards.length; i++) {
		var ts = cards[i].tags || [], own = 0;
		for (j = 0; j < ts.length; j++) {
			if (ts[j].foreign) {
				continue;   // the share owner's tags: shown on the card as names, not grouped with the user's tags
			}
			own++;
			var k = String(ts[j].id);
			(byTag[k] = byTag[k] || []).push(cards[i]);
		}
		if (!own) {
			none.push(cards[i]);
		}
	}
	for (i = 0; i < cols.length; i++) {
		this._renderTagColumn(board, cols[i], JtKanban.sortCards(byTag[String(cols[i].id)] || [], this._today));
	}
	this._renderTagColumn(board, { id: JtKb.NO_TAG, name: this._m("tagNone"), color: null }, JtKanban.sortCards(none, this._today));
	if (!(this._data.tags || []).length) {
		var hint = JtKb.el("div", "JtKb-emptyBoard", this._m("tagsNoneDefined"));
		board.insertBefore(hint, board.firstChild);
	}
	board.scrollLeft = scroll;
	this._markPanelCard();
};

JtKb.prototype._renderTagColumn = function(board, tag, cards) {
	var me = this, id = String(tag.id);
	var collapsed = this._isCollapsed("tag:" + id);
	var el = JtKb.add(board, JtKb.el("section", "JtKb-col JtKb-tagCol" + (collapsed ? " JtKb-collapsed" : "") + (id === JtKb.NO_TAG ? " JtKb-noTagCol" : "")));
	el.setAttribute("data-col", "tag:" + id);
	el.setAttribute("aria-label", tag.name || "");
	var head = JtKb.add(el, JtKb.el("div", "JtKb-colHead"));
	var title = JtKb.add(head, JtKb.el("div", "JtKb-colTitle"));
	if (id !== JtKb.NO_TAG) {
		var dot = JtKb.add(title, JtKb.el("span", "JtKb-colDot"));
		dot.style.backgroundColor = JtKb.rgbStr(JtKb.tagRgb(tag.color));
		el.style.borderTopColor = JtKb.rgbStr(JtKb.tagRgb(tag.color));
	}
	var nm = JtKb.add(title, JtKb.el("span", "JtKb-colName", tag.name || ""));
	nm.title = tag.name || "";
	JtKb.add(title, JtKb.el("span", "JtKb-count", cards.length));
	this._collapseButton(title, el, collapsed, function() {
		me._toggleCollapsed("tag:" + id);
	});
	var body = JtKb.add(el, JtKb.el("div", "JtKb-colBody"));
	body.setAttribute("data-col", "tag:" + id);
	if (collapsed) {
		return;
	}
	this._renderCards(body, "tag:" + id, cards, function(card) {
		return me._renderCard(card, me._cardColumn(card), false, true);
	});
	if (!cards.length) {
		JtKb.add(body, JtKb.el("div", "JtKb-empty", this._query || this._quick !== "all" || this._tagFilter ? this._m("noMatch") : this._m("noTasks")));
	}
};

/* can a card's tags be changed by dragging in the Tags view? (own, editable, dragging allowed) */
JtKb.prototype._tagMovable = function(card) {
	var col = this._cardColumn(card);
	return this._prefs.dragEnabled !== false && !!col && !(card.owner && card.owner.zid) && !this._lockReason(card, col) &&
		this._can(col, card, "edit");
};

/* drop check in the Tags view: from tag column fromId ("tag:<id>") to toId */
JtKb.prototype._tagDropCheck = function(press, toId) {
	if (toId === press.fromId) {
		return { ok: false, same: true };
	}
	if (!/^tag:/.test(toId || "")) {
		return { ok: false };
	}
	var from = press.fromId.substring(4), to = toId.substring(4), add = [], rem = [], has = {}, ts = press.card.tags || [], i;
	for (i = 0; i < ts.length; i++) {
		has[String(ts[i].id)] = true;
	}
	if (from !== JtKb.NO_TAG && has[from]) {
		rem.push(from);
	}
	if (to !== JtKb.NO_TAG && !has[to]) {   // to "No tags": only the dragged tag goes, other tags stay
		add.push(to);
	}
	if (!add.length && !rem.length) {
		return { ok: false, text: this._m("tagAlready") };
	}
	return { ok: true, add: add, rem: rem };
};

JtKb.prototype._doTagMove = function(card, res, cardEl, toEl) {
	var me = this;
	if (cardEl && toEl) {
		var body = toEl.querySelector(".JtKb-colBody");
		if (body) {
			body.insertBefore(cardEl, body.firstChild);
			JtKb.toggleClass(cardEl, "JtKb-saving", true);
		}
	}
	this._getApi().setTags(card, res.add, res.rem, function(err, newCard) {
		if (err) {
			me._toast(me._errText(err), { error: true });
			me._renderView();
			me.refresh(true);
			return;
		}
		if (newCard) {
			me._replaceCard(newCard);
		}
		me._renderView();
		me._panelDataChanged(newCard);
		me._scheduleRefresh(300);
	});
};
