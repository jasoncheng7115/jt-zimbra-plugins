/*
 * jt-zbr-kanban Classic: side panel. Edits are kept in the panel until Save is pressed (one save with every changed
 * field, plus a move when the list was changed); Cancel puts the fields back. Closing with unsaved changes asks
 * inside the panel. Adding a progress entry is its own immediate write. All writes of one panel run one after
 * another, so a save never races a progress entry (the core sends ms + rev, a parallel write would be refused as a
 * conflict). Delete asks inside the panel too (no browser confirm()). Task content is only added as text.
 */

JtKb.STATUSES = ["NEED", "INPR", "WAITING", "DEFERRED", "COMP"];
JtKb.PRIOS = ["high", "normal", "low"];
JtKb.STAMP_LINE = /^\[(\d{4}-\d{2}-\d{2} \d{2}:\d{2})\]\s?(.*)$/;

/* split plain notes into progress entries (newest first) and the remaining description:
   { entries: [{ line, stamp, text, nth }], lines, restStart, rest } */
JtKb.splitNotes = function(plain) {
	return JtKanban.splitNotes(plain);   // the core's split: the line numbers the panel sends are the core's
};

/* a key pressed while an input method (zh_TW, ja ...) is composing text belongs to the input method */
JtKb.composing = function(ev) {
	return !!(ev && (ev.isComposing || ev.keyCode === 229));
};

/* keep a key event from the handlers further up (the panel closes on Esc) */
JtKb.stopEvent = function(ev) {
	if (ev.stopPropagation) {
		ev.stopPropagation();
	} else {
		ev.cancelBubble = true;
	}
};

/* "---" (three or more dashes, spaces around allowed) */
JtKb.isDashLine = function(line) {
	var t = JtKb.trim(line);
	if (t.length < 3) {
		return false;
	}
	for (var i = 0; i < t.length; i++) {
		if (t.charAt(i) !== "-") {
			return false;
		}
	}
	return true;
};

JtKb.fmtSize = function(n) {
	n = +n || 0;
	if (n < 1024) {
		return n + " B";
	}
	if (n < 1048576) {
		return Math.round(n / 1024) + " KB";
	}
	return (Math.round(n / 104857.6) / 10) + " MB";
};

JtKb.prototype._openPanel = function(card) {
	if (this._panel && String(this._panel.card.id) === String(card.id)) {
		return;
	}
	if (this._panel) {
		var me0 = this;
		this._pGuard(function() {
			me0._openPanel(card);
		});
		return;
	}
	var col = this._cardColumn(card);
	var me = this;
	var p = this._panel = {
		card: card, col: col, pending: {}, queue: [], busy: false, fields: {}, detail: null,
		readOnly: !!this._lockReason(card, col) || !col || !this._can(col, card, "edit") ||
			!!(this._busy && this._busy[String(card.id)])   // being moved to another owner
	};
	var el = this._panelEl;
	JtKb.clear(el);
	el.className = "JtKb-panel JtKb-open" + (p.readOnly ? " JtKb-panelRo" : "");
	var tb = this._root.querySelector(".JtKb-bar");   // null when the toolbar sits in Zimbra's toolbar row
	el.style.top = (tb ? tb.offsetHeight : 0) + "px";
	el.setAttribute("aria-label", this._m("panelTitle"));

	var head = JtKb.add(el, JtKb.el("div", "JtKb-pHead"));
	JtKb.add(head, JtKb.el("span", "JtKb-pTitle", this._m("panelTitle")));
	var close = this._button(head, null, "JtKb-pClose", "JtKb-i-close", function() { me._pGuard(); });
	close.title = this._m("close");
	close.setAttribute("aria-label", this._m("close"));

	var body = p.body = JtKb.add(el, JtKb.el("div", "JtKb-pBody"));
	if (p.readOnly) {
		var why = this._lockReason(card, col) || this._m("readOnly");
		var lock = JtKb.add(body, JtKb.el("div", "JtKb-pLock"));
		this._icon(lock, "JtKb-i-lock");
		JtKb.add(lock, JtKb.el("span", null, why + " - " + this._m("panelReadOnly")));
	}
	if (card.owner && card.owner.zid) {
		var ow = JtKb.add(body, JtKb.el("div", "JtKb-pOwner"));
		JtKb.add(ow, this._ownerBadge(card.owner));
		JtKb.add(ow, JtKb.el("span", null, this._f("ownerOf", [this._ownerLabel(card.owner)])));
	}

	var f = p.fields;
	f.subject = this._pInput(body, "subject", this._m("subject"), "text");
	f.subject.maxLength = 255;
	f.location = this._pInput(body, "location", this._m("location"), "text");
	var row = JtKb.add(body, JtKb.el("div", "JtKb-pRow"));
	f.priority = this._pSelect(row, "priority", this._m("priority"), JtKb.PRIOS, "prio_");
	f.status = this._pSelect(row, "status", this._m("status"), JtKb.STATUSES, "status_");
	var pcts = [];
	for (var i = 0; i <= 100; i += 10) {
		pcts.push(String(i));
	}
	f.percent = this._pSelect(row, "percent", this._m("percent"), pcts, null);
	p.pbar = JtKb.add(body, JtKb.progressBar(0, "JtKb-panelBar"));   // follows the (unsaved) fields
	f.folder = this._pFolderSelect(body, card);
	row = JtKb.add(body, JtKb.el("div", "JtKb-pRow"));
	f.start = this._pInput(row, "start", this._m("start"), "date");
	f.due = this._pInput(row, "due", this._m("due"), "date");
	p.dateErr = JtKb.add(body, JtKb.el("div", "JtKb-fieldErr"));
	p.dateErr.setAttribute("role", "alert");

	// reminder: checkbox + date + time
	var al = JtKb.add(body, JtKb.el("div", "JtKb-pField JtKb-pAlarm"));
	var lab = JtKb.add(al, JtKb.el("label", "JtKb-pCheck"));
	f.alarmOn = JtKb.add(lab, document.createElement("input"));
	f.alarmOn.type = "checkbox";
	f.alarmOn.className = "JtKb-f-alarmOn";
	JtKb.add(lab, JtKb.el("span", null, this._m("alarm")));
	f.alarmDate = JtKb.add(al, document.createElement("input"));
	f.alarmDate.type = "date";
	f.alarmDate.className = "JtKb-f-alarmDate";
	f.alarmDate.setAttribute("aria-label", this._m("alarmDate"));
	f.alarmTime = JtKb.add(al, document.createElement("input"));
	f.alarmTime.type = "time";
	f.alarmTime.className = "JtKb-f-alarmTime";
	f.alarmTime.setAttribute("aria-label", this._m("alarmTime"));
	var alarmChange = function() {
		if (f.alarmOn.checked && !f.alarmDate.value) {
			f.alarmDate.value = f.due.value || me._today;
		}
		if (f.alarmOn.checked && !f.alarmTime.value) {
			f.alarmTime.value = "09:00";
		}
		f.alarmDate.disabled = f.alarmTime.disabled = p.readOnly || !f.alarmOn.checked;
		me._pChange("alarm", f.alarmOn.checked ? { date: f.alarmDate.value, time: f.alarmTime.value } : null);
	};
	f.alarmOn.onchange = f.alarmDate.onchange = f.alarmTime.onchange = alarmChange;
	p.alarmHint = JtKb.add(body, JtKb.el("div", "JtKb-hint"));

	// tags (own tasks only: tag ids belong to the owner's mailbox)
	p.tagsEl = JtKb.add(body, JtKb.el("div", "JtKb-pField JtKb-pTags"));
	JtKb.add(p.tagsEl, JtKb.el("span", "JtKb-pLabel", this._m("tags")));
	p.tagsBox = JtKb.add(p.tagsEl, JtKb.el("div", "JtKb-pTagList"));
	p.tagsEditable = !p.readOnly && !(card.owner && card.owner.zid);

	// progress log
	var prog = JtKb.add(body, JtKb.el("div", "JtKb-pSection"));
	JtKb.add(prog, JtKb.el("h3", null, this._m("progress")));
	if (!p.readOnly) {
		var pr = JtKb.add(prog, JtKb.el("div", "JtKb-pProgAdd"));
		var pin = p.progInput = JtKb.add(pr, document.createElement("input"));
		pin.type = "text";
		pin.className = "JtKb-progInput";
		pin.placeholder = this._m("progressPlaceholder");
		pin.setAttribute("aria-label", this._m("progressPlaceholder"));
		var addProg = function() {
			var line = JtKb.trim(pin.value);
			if (line) {
				pin.value = "";
				me._pAddProgress(line);
			}
		};
		pin.onkeydown = function(ev) {
			ev = ev || window.event;
			if (JtKb.composing(ev)) {
				return true;
			}
			if (ev.keyCode === 13) {
				addProg();
				return false;
			}
			return true;
		};
		this._button(pr, this._m("progressAdd"), "JtKb-btn JtKb-progBtn", null, addProg);
	}
	p.timeline = JtKb.add(prog, JtKb.el("ol", "JtKb-timeline"));

	// description
	var desc = JtKb.add(body, JtKb.el("div", "JtKb-pSection"));
	var dh = JtKb.add(desc, JtKb.el("h3", null, this._m("notes")));
	p.notesEditBtn = this._button(dh, this._m("notesEdit"), "JtKb-linkBtn JtKb-notesEdit", null, function() {
		me._pEditNotes();
	});
	p.notesEditBtn.style.display = "none";
	p.descEl = JtKb.add(desc, JtKb.el("div", "JtKb-desc", this._m("loading")));
	p.notesHint = JtKb.add(desc, JtKb.el("div", "JtKb-hint"));

	// attachments
	var att = p.attSection = JtKb.add(body, JtKb.el("div", "JtKb-pSection JtKb-attSection"));
	var ah = JtKb.add(att, JtKb.el("h3", null, this._m("attachments")));
	p.attEl = JtKb.add(att, JtKb.el("ul", "JtKb-attList"));
	if (!p.readOnly) {
		this._pAttachUi(att, ah);
	}

	// footer: Save / Cancel, result message, delete (asks inside the panel)
	var foot = p.foot = JtKb.add(el, JtKb.el("div", "JtKb-pFoot"));
	var btns = JtKb.add(foot, JtKb.el("div", "JtKb-pBtns"));
	if (!p.readOnly) {
		p.saveBtn = this._button(btns, this._m("save"), "JtKb-btn JtKb-primary JtKb-pSave", null, function() { me._pSave(); });
		p.cancelBtn = this._button(btns, this._m("cancel"), "JtKb-btn JtKb-pCancel", null, function() { me._pRevert(); });
	}
	p.statusEl = JtKb.add(btns, JtKb.el("span", "JtKb-saveState"));
	p.statusEl.setAttribute("role", "status");
	p.statusEl.setAttribute("aria-live", "polite");
	JtKb.add(btns, JtKb.el("span", "JtKb-filler"));
	if (!p.readOnly && col && this._can(col, card, "trash")) {
		this._button(btns, this._m("deleteTask"), "JtKb-btn JtKb-danger JtKb-delBtn", "JtKb-i-trash", function() {
			me._pConfirmDelete();
		});
	}
	el.onkeydown = function(ev) {
		ev = ev || window.event;
		if (ev.keyCode === 27 && !JtKb.composing(ev)) {
			me._pGuard();
			return false;
		}
		return true;
	};

	this._pFill(card);
	this._pSetEnabled(!p.readOnly);
	this._pRenderTags();
	this._pUpdateButtons();
	this._markPanelCard();
	this._pLoadDetail();
};

JtKb.prototype._pField = function(parent, label, key) {
	var w = JtKb.add(parent, JtKb.el("label", "JtKb-pField JtKb-pf-" + key));
	JtKb.add(w, JtKb.el("span", "JtKb-pLabel", label));
	return w;
};

JtKb.prototype._pInput = function(parent, key, label, type) {
	var me = this, w = this._pField(parent, label, key);
	var input = JtKb.add(w, document.createElement("input"));
	input.type = type;
	input.className = "JtKb-f-" + key;
	if (type === "text") {
		input.oninput = function() {
			me._pChange(key, input.value);
		};
	} else {
		input.onchange = input.oninput = function() {
			me._pChange(key, input.value || null);
		};
	}
	return input;
};

JtKb.prototype._pSelect = function(parent, key, label, values, msgPrefix) {
	var me = this, w = this._pField(parent, label, key);
	var sel = JtKb.add(w, document.createElement("select"));
	sel.className = "JtKb-f-" + key;
	for (var i = 0; i < values.length; i++) {
		var o = JtKb.add(sel, JtKb.el("option", null, msgPrefix ? this._m(msgPrefix + values[i]) : values[i] + "%"));
		o.value = values[i];
	}
	sel.onchange = function() {
		me._pChange(key, key === "percent" ? +sel.value : sel.value);
	};
	return sel;
};

/* list = task folder; only lists of the same owner that accept the task (a move to another owner: drag on the board) */
JtKb.prototype._pFolderSelect = function(parent, card) {
	var me = this, w = this._pField(parent, this._m("list"), "folder");
	var sel = JtKb.add(w, document.createElement("select"));
	sel.className = "JtKb-f-folder";
	var cols = this._data.columns, cur = this._cardColumn(card);
	for (var i = 0; i < cols.length; i++) {
		var c = cols[i];
		var same = cur && String(c.id) === String(cur.id);
		if (!same) {
			if (c.broken || !cur || !this._can(c, card, "dragTo")) {
				continue;
			}
			var plan;
			try {
				plan = JtKanban.planMove(card, cur, c, this._prefs);
			} catch (e) {
				plan = null;
			}
			if (!plan || !plan.ok || plan.crossOwner) {   // another owner: drag on the board (it asks first)
				continue;
			}
		}
		var o = JtKb.add(sel, JtKb.el("option", null, c.name || ""));
		o.value = String(c.id);
	}
	if (!cur) {
		var o2 = JtKb.add(sel, JtKb.el("option", null, "-"));
		o2.value = "";
	}
	sel.onchange = function() {
		me._pChange("folder", sel.value);   // moved when Save is pressed
	};
	return sel;
};

/* put the card's values into the fields (fields being edited and fields with unsaved changes keep their value) */
JtKb.prototype._pFill = function(card) {
	var me = this, p = this._panel, f = p.fields, act = document.activeElement;
	var set = function(key, el, v) {
		if (el && el !== act && !p.pending.hasOwnProperty(key)) {
			el.value = v === null || v === undefined ? "" : String(v);
		}
	};
	set("subject", f.subject, card.subject);
	set("location", f.location, card.location);
	set("priority", f.priority, card.priority || "normal");
	set("status", f.status, card.status || "NEED");
	set("percent", f.percent, Math.round((card.percent || 0) / 10) * 10);
	set("start", f.start, card.start);
	window.setTimeout(function() { if (me._panel === p) { me._pUpdateBar(); } }, 0);
	if (p.tagsBox) {
		this._pRenderTags();
	}
	set("due", f.due, card.due);
	if (f.folder !== act && !p.pending.hasOwnProperty("folder")) {
		f.folder.value = String(card.folderId);
	}
	if (!p.pending.hasOwnProperty("alarm") && f.alarmOn !== act) {
		f.alarmOn.checked = !!card.alarm;
		var a = (p.detail && p.detail.alarm) || null;
		if (a && !a.relative) {
			f.alarmDate.value = a.date || "";
			f.alarmTime.value = a.time || "";
		}
		f.alarmDate.disabled = f.alarmTime.disabled = p.readOnly || !f.alarmOn.checked;
		var rel = !!(card.alarm && a && a.relative);
		p.alarmHint.style.display = rel ? "" : "none";
		JtKb.setText(p.alarmHint, rel ? this._m("alarmRelative") : "");
	}
};

/* the card in the panel is being moved to another owner: everything read-only (Trash too), only Close stays */
JtKb.prototype._pFreeze = function(id) {
	var p = this._panel;
	if (!p || String(p.card.id) !== String(id)) {
		return;
	}
	p.readOnly = true;
	p.frozen = true;
	this._pSetEnabled(false);
	var bs = this._panelEl.querySelectorAll("button");
	for (var i = 0; i < bs.length; i++) {
		if (!JtKb.hasClass(bs[i], "JtKb-pClose")) {
			bs[i].disabled = true;
		}
	}
	JtKb.toggleClass(this._panelEl, "JtKb-panelRo", true);
};

/* the move is over: the frozen panel of card id opens again on card (the moved task), or closes */
JtKb.prototype._pThaw = function(id, card) {
	var p = this._panel;
	if (!p || !p.frozen || String(p.card.id) !== String(id)) {
		return;
	}
	this._closePanel();
	if (card) {
		this._openPanel(card);
	}
};

JtKb.prototype._pSetEnabled = function(on) {
	var p = this._panel;
	var els = p.body.querySelectorAll("input, select, textarea");
	for (var i = 0; i < els.length; i++) {
		els[i].disabled = !on;
	}
	if (on) {
		p.fields.alarmDate.disabled = p.fields.alarmTime.disabled = !p.fields.alarmOn.checked;
	}
};

JtKb.prototype._pLoadDetail = function() {
	var me = this, p = this._panel, id = p.card.id;
	this._getApi().getDetail(p.card, function(err, d) {
		if (me._panel !== p || String(p.card.id) !== String(id)) {
			return;
		}
		if (err) {
			JtKb.setText(p.descEl, me._errText(err));
			return;
		}
		p.detail = d || {};
		if (d && d.card && !p.busy && me._isEmpty(p.pending)) {
			p.card = d.card;
			me._pFill(d.card);
		} else {
			me._pFill(p.card);
		}
		me._pRenderNotes();
		me._pRenderAttachments();
	});
};

JtKb.prototype._isEmpty = function(o) {
	for (var k in o) {
		if (o.hasOwnProperty(k)) {
			return false;
		}
	}
	return true;
};

JtKb.prototype._pRenderNotes = function() {
	var p = this._panel, d = p.detail || {};
	if (p.notesEditing) {
		return;
	}
	var plain = d.notesPlain || "";
	var parts = JtKb.splitNotes(plain);
	var html = !!d.notesHtml, big = !!d.notesTruncated;
	var editable = !p.readOnly && !big;
	var ed = p.noteEdit, lis = [], hadFocus = !!(ed && ed.focused());   // before the old editor leaves the page
	p.noteEdit = null;
	JtKb.clear(p.timeline);
	for (var i = 0; i < parts.entries.length; i++) {
		lis.push(this._pRenderEntry(i, parts.entries[i], editable));
	}
	if (!parts.entries.length) {
		JtKb.add(p.timeline, JtKb.el("li", "JtKb-tlEmpty", this._m("progressNone")));
	}
	if (ed) {   // an entry was being edited: open it again (the same entry, nearest to where it was) with the typed text
		var best = -1;
		for (i = 0; i < parts.entries.length; i++) {
			// the same entry: same stamp and text, the same occurrence when it is still there, else the nearest
			if (parts.entries[i].stamp === ed.stamp && parts.entries[i].text === ed.text && (best < 0 ||
					(parts.entries[i].nth === ed.nth) > (parts.entries[best].nth === ed.nth) ||
					((parts.entries[i].nth === ed.nth) === (parts.entries[best].nth === ed.nth) && Math.abs(i - ed.index) < Math.abs(best - ed.index)))) {
				best = i;
			}
		}
		if (best >= 0 && editable) {
			this._pNoteEdit(best, parts.entries[best], lis[best], ed.ta.value, hadFocus);
		} else if (ed.ta.value !== ed.text) {
			this._toast(this._m("errNoteChanged"), { error: true });
		}
	}
	this._pRenderDesc(parts, editable && !html);
	p.notesEditBtn.style.display = !p.readOnly && !html && !big ? "" : "none";
	JtKb.setText(p.notesHint, p.readOnly ? "" : big ? this._m("errNotesTooLarge") : html ? this._m("notesHtmlHint") : "");
};

JtKb.prototype._pRenderAttachments = function() {
	var p = this._panel, list = (p.detail && p.detail.attachments) || [], me = this;
	p.attGen = (p.attGen || 0) + 1;   // a remove confirmed on an older list is not carried out
	JtKb.clear(p.attEl);
	var rm = function(a, li) {
		return function() {
			me._pConfirmRemoveAttach(a, li);
		};
	};
	for (var i = 0; i < list.length; i++) {
		var a = list[i], li = JtKb.add(p.attEl, JtKb.el("li"));
		var url = String(a.url || "");
		var local = /^\/[^\/\\]/.test(url);   // same-site path only: no "//host" or "/\\host"
		if (local && !/[?&]disp=/.test(url)) {
			url += (url.indexOf("?") >= 0 ? "&" : "?") + "disp=a";   // download, never shown inline
		}
		var link = JtKb.add(li, JtKb.el(local ? "a" : "span", "JtKb-attLink"));
		this._icon(link, "JtKb-i-clip");
		JtKb.add(link, document.createTextNode(a.name || ("part " + a.part)));
		if (link.tagName === "A") {
			link.href = url;
			link.target = "_blank";
			link.rel = "noopener noreferrer";
		}
		if (a.size) {
			JtKb.add(li, JtKb.el("span", "JtKb-attSize", JtKb.fmtSize(a.size)));
		}
		if (!p.readOnly && !a.inline) {
			var x = this._button(li, "\u00d7", "JtKb-attRemove", null, rm(a, li));
			x.title = this._m("attachRemove");
			x.setAttribute("aria-label", this._m("attachRemove") + ": " + (a.name || a.part));
		}
	}
	if (!list.length) {
		JtKb.add(p.attEl, JtKb.el("li", "JtKb-hint", this._m("attachNone")));
	}
};

/* ---------- attachments: add (file picker or drop), remove ---------- */

/* "Add attachment..." in the section header, a hidden file input, a drop target and a status line */
JtKb.prototype._pAttachUi = function(section, head) {
	var me = this, p = this._panel;
	var input = p.attInput = JtKb.add(section, document.createElement("input"));
	input.type = "file";
	input.multiple = true;
	input.className = "JtKb-attInput";
	input.tabIndex = -1;
	input.setAttribute("aria-hidden", "true");
	input.onchange = function() {
		var files = [], i;
		for (i = 0; input.files && i < input.files.length; i++) {
			files.push(input.files[i]);
		}
		input.value = "";
		me._pAddAttachments(files);
	};
	p.attAddBtn = this._button(head, this._m("attachAdd"), "JtKb-linkBtn JtKb-attAdd", null, function() {
		input.click();
	});
	p.attMsg = JtKb.add(section, JtKb.el("div", "JtKb-hint JtKb-attMsg", this._m("attachDrop")));
	p.attMsg.setAttribute("role", "status");
	var hasFiles = function(ev) {
		var t = ev.dataTransfer && ev.dataTransfer.types;
		if (!t) {
			return false;
		}
		for (var i = 0; i < t.length; i++) {
			if (t[i] === "Files") {
				return true;
			}
		}
		return false;
	};
	section.ondragover = function(ev) {
		ev = ev || window.event;
		if (!hasFiles(ev)) {
			return true;
		}
		ev.dataTransfer.dropEffect = "copy";
		JtKb.toggleClass(section, "JtKb-attOver", true);
		if (ev.preventDefault) {
			ev.preventDefault();
		}
		return false;
	};
	section.ondragleave = function(ev) {
		ev = ev || window.event;
		if (!ev.relatedTarget || !section.contains(ev.relatedTarget)) {
			JtKb.toggleClass(section, "JtKb-attOver", false);
		}
	};
	section.ondrop = function(ev) {
		ev = ev || window.event;
		JtKb.toggleClass(section, "JtKb-attOver", false);
		if (!hasFiles(ev)) {
			return true;
		}
		if (ev.preventDefault) {
			ev.preventDefault();
		}
		var files = [], f = ev.dataTransfer.files;
		for (var i = 0; f && i < f.length; i++) {
			files.push(f[i]);
		}
		me._pAddAttachments(files);
		return false;
	};
};

JtKb.prototype._pAttMsg = function(text, error) {
	var p = this._panel;
	if (p && p.attMsg) {
		JtKb.setText(p.attMsg, text || this._m("attachDrop"));
		JtKb.toggleClass(p.attMsg, "JtKb-fieldErr", !!error);
	}
};

/* CSRF token for /service/upload (Modern overrides this) */
JtKb.prototype._csrfToken = function() {
	var t = null;
	try {
		t = window.appCtxt && window.ZmSetting && appCtxt.get(ZmSetting.CSRF_TOKEN);
	} catch (e) {
		t = null;
	}
	return t || window.csrfToken || "";
};

/* the server's answer to /service/upload?fmt=raw,extended: "200,'null',[{"aid":"...","filename":"...",...}]" */
JtKb.parseUpload = function(txt) {
	var m = /^\s*(\d{3})\s*,\s*'[^']*'\s*(?:,([\s\S]*))?$/.exec(String(txt || ""));
	if (!m) {
		return { status: 0, aid: null };
	}
	var list = null;
	if (m[2]) {
		try {
			list = JSON.parse(m[2]);
		} catch (e) {
			list = null;
		}
	}
	var a = list && list.length ? list[0] : null;
	return { status: +m[1], aid: a && typeof a.aid === "string" ? a.aid : null };
};

/* file name for the upload's Content-Disposition: printable ASCII as is, everything else as &#N; per UTF-16 unit
   (the server turns each one back into a char, so a surrogate pair stays a pair); quotes and backslashes too */
JtKb.uploadName = function(name) {
	var s = String(name || "file"), out = "", i, c, n = Math.min(s.length, 255);
	if (n < s.length && s.charCodeAt(n - 1) >= 0xd800 && s.charCodeAt(n - 1) <= 0xdbff) {
		n--;   // never cut a pair in half
	}
	for (i = 0; i < n; i++) {
		c = s.charCodeAt(i);
		out += c >= 32 && c < 127 && c !== 34 && c !== 92 && c !== 38 && c !== 59 ? s.charAt(i) : "&#" + c + ";";
	}
	return out;
};

JtKb.UPLOAD_TIMEOUT_MS = 300000;

/* upload one file: cb(err, aid) */
JtKb.prototype._uploadFile = function(file, cb) {
	var xhr, done = false;
	var finish = function(err, aid) {
		if (!done) {
			done = true;
			cb(err, aid);
		}
	};
	try {
		xhr = new XMLHttpRequest();
		xhr.open("POST", "/service/upload?fmt=raw,extended", true);
		xhr.timeout = JtKb.UPLOAD_TIMEOUT_MS;
		xhr.ontimeout = function() {
			finish({ code: "kanban.UPLOAD", message: "timeout" });
		};
		xhr.setRequestHeader("Content-Type", file.type || "application/octet-stream");
		xhr.setRequestHeader("Content-Disposition", "attachment; filename=\"" + JtKb.uploadName(file.name) + "\"");
		var tok = this._csrfToken();
		if (tok) {
			xhr.setRequestHeader("X-Zimbra-Csrf-Token", tok);
		}
		xhr.onreadystatechange = function() {
			if (xhr.readyState !== 4) {
				return;
			}
			var r = JtKb.parseUpload(xhr.responseText);
			if (xhr.status === 200 && r.status === 200 && r.aid) {
				finish(null, r.aid);
			} else if (xhr.status === 413 || r.status === 413) {
				finish({ code: "kanban.TOO_LARGE", message: "upload too large" });
			} else if (xhr.status === 0) {
				finish({ code: "kanban.NETWORK", message: "network" });
			} else {
				finish({ code: "kanban.UPLOAD", message: "HTTP " + xhr.status + " / " + r.status });
			}
		};
		xhr.send(file);
	} catch (e) {
		finish({ code: "kanban.UPLOAD", message: String(e && e.message || e) });
	}
};

/* attachments are written against the latest version of the task, so unsaved field edits (whose conflict check
   needs the version they started from) must be saved or cancelled first */
JtKb.prototype._pAttachBlocked = function() {
	var p = this._panel;
	if (!this._isEmpty(p.pending) || p.notesEditing) {
		this._pAttMsg(this._m("attachSaveFirst"), true);
		return true;
	}
	if (p.busy) {
		this._pAttMsg(this._m("attachBusy"), true);
		return true;
	}
	return false;
};

/* fields locked while an attachment is uploaded and written: an edit made meanwhile would be checked against the
   version after the attachment write, so a change by someone else in between could be overwritten unnoticed */
JtKb.prototype._pAttachLock = function(on) {
	var p = this._panel;
	if (!p) {
		return;
	}
	p.attaching = !!on;
	this._pSetEnabled(!on && !p.readOnly);
	if (p.notesEditBtn) {
		p.notesEditBtn.disabled = !!on;
	}
	if (p.attAddBtn) {
		p.attAddBtn.disabled = !!on;
	}
	JtKb.toggleClass(p.body, "JtKb-attaching", !!on);
};

/* an attachment write failed: conflicts and lost rights reload the panel like a failed Save */
JtKb.prototype._pAttachError = function(err) {
	var code = err && err.code;
	if (code === "mail.INVITE_OUT_OF_DATE" || code === "service.PERM_DENIED" || code === "mail.NO_SUCH_ITEM") {
		this._pSaveError(err, {});
	}
};

/* upload the files one after another, then add them to the task in one write */
JtKb.prototype._pAddAttachments = function(files) {
	var me = this, p = this._panel;
	if (!p || p.readOnly || !files || !files.length || this._pAttachBlocked()) {
		return;
	}
	this._pRun(function(done0) {
		var aids = [], i = 0;
		me._pAttachLock(true);
		var done = function() {
			if (me._panel === p) {
				me._pAttachLock(false);
			}
			done0();
		};
		var fail = function(err, name) {
			var code = err && err.code;
			me._pAttMsg(code === "kanban.TOO_LARGE" ? me._f("errUploadTooLarge", [name]) :
				code === "kanban.UPLOAD" || code === "kanban.NETWORK" ? me._f("errUpload", [name]) : me._errText(err), true);
			done();
		};
		var next = function() {
			if (me._panel !== p) {
				done();
				return;
			}
			if (i < files.length) {
				var f = files[i++];
				me._pAttMsg(me._f("attachUploading", [f.name, i, files.length]));
				me._uploadFile(f, function(err, aid) {
					if (err) {
						fail(err, f.name);
						return;
					}
					aids.push(aid);
					next();
				});
				return;
			}
			me._pState("saving");
			me._getApi().addAttachments(p.card, aids, function(err, newCard) {
				if (me._panel !== p) {
					done();
					return;
				}
				if (err) {
					me._pState(me._isEmpty(p.pending) ? "clean" : "dirty");
					fail(err, "");
					me._pAttachError(err);
					return;
				}
				me._pAttMsg(me._f("attachAdded", [files.length]));
				me._pAfterAttach(newCard, done);
			});
		};
		next();
	});
};

/* after an attachment write (fields were locked, nothing pending): the whole task again, as on the server now */
JtKb.prototype._pAfterAttach = function(newCard, done) {
	var me = this, p = this._panel;
	if (newCard) {
		this._pSaved(newCard, null);
	}
	this._getApi().getDetail(p.card, function(e2, d) {
		if (!e2 && d && me._panel === p) {
			p.detail = d;
			if (d.card && me._isEmpty(p.pending) && !p.notesEditing) {
				p.card = d.card;
				me._replaceCard(d.card);
				me._pFill(p.card);
				me._pRenderTags();
				me._pRenderNotes();
			}
			me._pRenderAttachments();
		}
		done();
	});
};

/* remove: asks inside the attachment row first */
JtKb.prototype._pConfirmRemoveAttach = function(a, li) {
	var me = this, p = this._panel;
	if (!p || p.readOnly || li.querySelector(".JtKb-confirm") || this._pAttachBlocked()) {
		return;
	}
	var gen = p.attGen;
	var box = JtKb.add(li, JtKb.el("div", "JtKb-confirm JtKb-attConfirm"));
	box.setAttribute("role", "alertdialog");
	JtKb.add(box, JtKb.el("span", "JtKb-confirmText", this._f("attachRemoveConfirm", [a.name || a.part])));
	var yes = this._button(box, this._m("attachRemoveYes"), "JtKb-btn JtKb-danger JtKb-attRemoveYes", null, function() {
		yes.disabled = true;
		if (me._pAttachBlocked()) {
			yes.disabled = false;
			return;
		}
		me._pRun(function(done0) {
			if (me._panel !== p || p.attGen !== gen) {   // the list changed since this was asked: ask again
				done0();
				return;
			}
			me._pAttachLock(true);
			var done = function() {
				if (me._panel === p) {
					me._pAttachLock(false);
				}
				done0();
			};
			me._pState("saving");
			me._getApi().removeAttachment(p.card, { part: a.part, name: a.name, size: a.size }, function(err, newCard) {
				if (me._panel !== p) {
					done();
					return;
				}
				if (err) {
					me._pState(me._isEmpty(p.pending) ? "clean" : "dirty");
					me._pAttMsg(me._errText(err), true);
					if (err.code === "service.PERM_DENIED" || err.code === "mail.NO_SUCH_ITEM") {
						done();   // unlock first: a deleted task stays locked by _pSaveError
						me._pAttachError(err);
						return;
					}
					me._pAfterAttach(null, done);   // show the task and its files as they are now
					return;
				}
				me._pAttMsg(me._m("attachRemoved"));
				me._pAfterAttach(newCard, done);
			});
		});
	});
	var no = this._button(box, this._m("cancel"), "JtKb-btn JtKb-attRemoveNo", null, function() {
		if (box.parentNode) {
			box.parentNode.removeChild(box);
		}
	});
	no.focus();
};

/* plain-text notes (tasks without an HTML part): edit the whole text, saved like the other fields */
JtKb.prototype._pEditNotes = function() {
	var me = this, p = this._panel;
	if (p.notesEditing || p.readOnly || p.attaching) {
		return;
	}
	p.notesEditing = true;
	p.notesEditBtn.style.display = "none";
	var box = p.notesBox = JtKb.el("div", "JtKb-notesBox");
	var ta = JtKb.add(box, document.createElement("textarea"));
	var orig = (p.detail && p.detail.notesPlain) || "";
	ta.className = "JtKb-f-notes";
	ta.rows = 10;
	ta.value = orig;
	ta.setAttribute("aria-label", this._m("notes"));
	var btns = JtKb.add(box, JtKb.el("div", "JtKb-notesBtns"));
	this._button(btns, this._m("save"), "JtKb-btn JtKb-primary JtKb-notesSave", null, function() {
		me._pSave();
	});
	this._button(btns, this._m("cancel"), "JtKb-btn JtKb-notesCancel", null, function() {
		me._pCancelNotesEdit();
	});
	p.descEl.parentNode.replaceChild(box, p.descEl);
	p.notesArea = ta;
	ta.oninput = function() {
		me._pChange("notes", { plain: ta.value, html: null });
	};
	ta.onkeydown = function(ev) {
		ev = ev || window.event;
		if (ev.keyCode !== 27 || JtKb.composing(ev)) {
			return true;
		}
		JtKb.stopEvent(ev);   // not the panel's Esc (close)
		if (ta.value === orig) {
			me._pCancelNotesEdit();
		} else {
			me._pConfirmCancelNotes();
		}
		return false;
	};
	ta.focus();
};

/* Cancel of the notes editor: the notes go back to the saved text, other unsaved fields stay */
JtKb.prototype._pCancelNotesEdit = function() {
	var p = this._panel;
	if (!p || !p.notesEditing) {
		return;
	}
	delete p.pending.notes;
	this._pEndNotesEdit();
	this._pState(this._isEmpty(p.pending) ? "clean" : "dirty");
	this._pUpdateButtons();
	this._pUpdateBar();
};

/* Esc in the notes editor with changed text: ask under the editor */
JtKb.prototype._pConfirmCancelNotes = function() {
	var me = this, p = this._panel, box = p.notesBox;
	if (!box || box.querySelector(".JtKb-confirm")) {
		return;
	}
	var c = JtKb.add(box, JtKb.el("div", "JtKb-confirm JtKb-notesDiscard"));
	c.setAttribute("role", "alertdialog");
	JtKb.add(c, JtKb.el("span", "JtKb-confirmText", this._m("notesDiscardConfirm")));
	var yes = this._button(c, this._m("discardYes"), "JtKb-btn JtKb-danger JtKb-notesDiscardYes", null, function() {
		me._pCancelNotesEdit();
	});
	this._button(c, this._m("discardNo"), "JtKb-btn JtKb-notesDiscardNo", null, function() {
		if (c.parentNode) {
			c.parentNode.removeChild(c);
		}
		if (p.notesArea) {
			p.notesArea.focus();
		}
	});
	yes.focus();
};

/* back from the notes editor to the read view */
JtKb.prototype._pEndNotesEdit = function() {
	var p = this._panel;
	if (!p || !p.notesEditing) {
		return;
	}
	p.notesEditing = false;
	if (p.notesBox && p.notesBox.parentNode) {
		p.notesBox.parentNode.replaceChild(p.descEl, p.notesBox);
	}
	p.notesArea = null;
	p.notesBox = null;
	this._pRenderNotes();
};

/* tags of the panel: the unsaved choice (pending.tags = ids) or the card's */
JtKb.prototype._pTagIds = function() {
	var p = this._panel;
	if (p.pending.hasOwnProperty("tags")) {
		return p.pending.tags.slice(0);
	}
	var ids = [], ts = p.card.tags || [];
	for (var i = 0; i < ts.length; i++) {
		ids.push(String(ts[i].id));
	}
	return ids;
};

JtKb.prototype._tagById = function(id) {
	var all = (this._data.tags || []).concat(this._panel ? this._panel.card.tags || [] : []);
	for (var i = 0; i < all.length; i++) {
		if (String(all[i].id) === String(id)) {
			return all[i];
		}
	}
	return { id: id, name: id, color: null };
};

JtKb.prototype._pRenderTags = function() {
	var me = this, p = this._panel, box = p.tagsBox, ids = this._pTagIds(), i;
	JtKb.clear(box);
	for (i = 0; i < ids.length; i++) {
		var chip = JtKb.add(box, this._tagChip(this._tagById(ids[i]), "JtKb-pTagChip"));
		if (p.tagsEditable) {
			(function(id) {
				var x = me._button(chip, null, "JtKb-tagRemove", "JtKb-i-close", function() {
					var cur = me._pTagIds(), at = JtKb.indexOf(cur, id);
					if (at >= 0) {
						cur.splice(at, 1);
					}
					me._pChange("tags", cur);
					me._pRenderTags();
				});
				x.title = me._m("tagRemove");
				x.setAttribute("aria-label", me._m("tagRemove") + ": " + me._tagById(id).name);
			})(ids[i]);
		}
	}
	if (!ids.length) {
		JtKb.add(box, JtKb.el("span", "JtKb-hint", this._m("tagNone")));
	}
	if (p.tagsEditable) {
		var avail = [], all = this._data.tags || [];
		for (i = 0; i < all.length; i++) {
			if (JtKb.indexOf(ids, String(all[i].id)) < 0) {
				avail.push(all[i]);
			}
		}
		if (avail.length) {
			var addBtn = JtKb.add(box, JtKb.el("button", "JtKb-linkBtn JtKb-tagAdd", "+ " + this._m("tagAdd")));
			addBtn.type = "button";
			addBtn.setAttribute("aria-haspopup", "listbox");
			addBtn.setAttribute("aria-expanded", "false");
			addBtn.onclick = function() {
				if (me._menuOpenFor(addBtn)) {
					me._closeTagMenu();
					return;
				}
				me._openTagMenu(addBtn, { items: avail, label: me._m("tagAdd"), onPick: function(id) {
					var cur = me._pTagIds();
					cur.push(String(id));
					me._pChange("tags", cur);
					me._pRenderTags();
				} });
			};
		}
	}
};

/* panel progress bar: the percent the fields show now (status Completed = 100) */
JtKb.prototype._pUpdateBar = function() {
	var p = this._panel;
	if (!p || !p.pbar) {
		return;
	}
	var pct = p.fields.status.value === "COMP" ? 100 : +p.fields.percent.value || 0;
	p.pbar.setAttribute("aria-valuenow", String(pct));
	p.pbar.title = pct + "%";
	p.pbar.firstChild.style.width = pct + "%";
};

/* the saved value of a panel field, in the form the field reports it */
JtKb.prototype._pOrig = function(key) {
	var p = this._panel, c = p.card, d = p.detail || {};
	switch (key) {
		case "percent": return Math.round((c.percent || 0) / 10) * 10;
		case "folder": return String(c.folderId);
		case "start": return c.start || null;
		case "due": return c.due || null;
		case "alarm":
			if (!c.alarm) { return null; }
			return d.alarm && !d.alarm.relative ? { date: d.alarm.date, time: d.alarm.time } : "relative";
		case "notes": return { plain: d.notesPlain || "", html: null };
		case "tags":
			var ids = [], ts = c.tags || [];
			for (var i = 0; i < ts.length; i++) {
				ids.push(String(ts[i].id));
			}
			return ids;
		default: return c[key] === undefined || c[key] === null ? "" : c[key];
	}
};

/* a field changed: remember it until Save (a value put back to the saved one is no change) */
JtKb.prototype._pChange = function(key, value) {
	var p = this._panel;
	if (!p || p.readOnly) {
		return;
	}
	if (p.attaching) {   // fields are locked while an attachment is written (see _pAttachLock)
		this._pAttMsg(this._m("attachBusy"), true);
		return;
	}
	var same = key === "tags" ? JSON.stringify(value.slice(0).sort()) === JSON.stringify(this._pOrig(key).sort())
		: JSON.stringify(value) === JSON.stringify(this._pOrig(key));
	if (same) {
		delete p.pending[key];
	} else {
		p.pending[key] = value;
	}
	this._pState(this._isEmpty(p.pending) ? "clean" : "dirty");
	this._pUpdateButtons();
	this._pUpdateBar();
};

JtKb.prototype._pDirty = function() {
	var p = this._panel;
	return !!(p && (!this._isEmpty(p.pending) || (p.noteEdit && p.noteEdit.ta.value !== p.noteEdit.text)));
};

JtKb.prototype._pUpdateButtons = function() {
	var p = this._panel;
	if (p && p.saveBtn) {
		p.saveBtn.disabled = p.busy || this._isEmpty(p.pending);
		p.cancelBtn.disabled = p.busy || this._isEmpty(p.pending);
	}
};

/* result message next to the buttons: dirty (unsaved), saving, saved, failed */
JtKb.prototype._pState = function(state, text) {
	var p = this._panel;
	if (!p) {
		return;
	}
	var labels = { clean: "", dirty: this._m("stateUnsaved"), saving: this._m("stateSaving"), saved: this._m("stateSaved"),
		failed: this._m("stateFailed") };
	JtKb.clear(p.statusEl);
	p.statusEl.className = "JtKb-saveState JtKb-state-" + state;
	p.statusEl.setAttribute("data-state", state);
	JtKb.add(p.statusEl, JtKb.el("span", null, text || labels[state] || ""));
};

/* Cancel: put every field back to the saved values */
JtKb.prototype._pRevert = function() {
	var p = this._panel;
	if (!p) {
		return;
	}
	var act = document.activeElement;
	if (act && act.blur && p.body.contains(act)) {
		act.blur();
	}
	p.pending = {};
	JtKb.setText(p.dateErr, "");
	this._pEndNotesEdit();
	this._pFill(p.card);
	this._pRenderTags();
	this._pState("clean");
	this._pUpdateButtons();
};

/*
 * Leaving the panel (close, Esc, another card, other view): with unsaved changes ask inside the panel first.
 * then() runs after the panel is closed; without then() the panel just closes.
 */
JtKb.prototype._pGuard = function(then) {
	var me = this, p = this._panel;
	var go = function() {
		me._closePanel(true);
		if (then) {
			then();
		}
	};
	if (!p || !this._pDirty()) {
		go();
		return;
	}
	var old = p.foot.querySelector(".JtKb-discard");
	if (old) {
		old.parentNode.removeChild(old);
	}
	var box = JtKb.add(p.foot, JtKb.el("div", "JtKb-confirm JtKb-discard"));
	box.setAttribute("role", "alertdialog");
	JtKb.add(box, JtKb.el("span", "JtKb-confirmText", this._m("discardConfirm")));
	var yes = this._button(box, this._m("discardYes"), "JtKb-btn JtKb-danger JtKb-discardYes", null, go);
	this._button(box, this._m("discardNo"), "JtKb-btn JtKb-discardNo", null, function() {
		box.parentNode.removeChild(box);
	});
	yes.focus();
};

/* run panel writes one after another */
JtKb.prototype._pRun = function(job) {
	var p = this._panel, me = this;
	p.queue.push(job);
	var next = function() {
		if (p.busy || !p.queue.length) {
			return;
		}
		p.busy = true;
		me._pUpdateButtons();
		var j = p.queue.shift();
		j(function() {
			p.busy = false;
			if (me._panel === p) {
				me._pUpdateButtons();
			}
			next();
		});
	};
	next();
};

/* Save: one write with every changed field (the list change first, as a move), then the fields */
JtKb.prototype._pSave = function() {
	var p = this._panel, me = this;
	if (!p || this._isEmpty(p.pending) || p.busy) {
		return;
	}
	var changes = p.pending;
	// dates: start without due -> due = start (the core does it too); due before start -> not saved, shown
	var start = changes.hasOwnProperty("start") ? changes.start : p.card.start;
	var due = changes.hasOwnProperty("due") ? changes.due : p.card.due;
	if (start && due && due < start) {
		JtKb.setText(p.dateErr, this._m("errDueBeforeStart"));
		this._pState("failed", this._m("stateNotSaved"));
		return;
	}
	JtKb.setText(p.dateErr, "");
	// symbols Zimbra cannot store (most emoji): stop before sending, mark the field
	var bad = null, fieldEl = { subject: p.fields.subject, location: p.fields.location, notes: p.notesArea };
	for (var bk in fieldEl) {
		if (fieldEl.hasOwnProperty(bk) && fieldEl[bk]) {
			var v = changes.hasOwnProperty(bk) ? (bk === "notes" ? changes.notes && changes.notes.plain : changes[bk]) : null;
			var isBad = !!(JtKb.ASTRAL_BLOCKED[bk] && v && JtKb.hasAstral(v));
			JtKb.toggleClass(fieldEl[bk], "JtKb-invalid", isBad);
			fieldEl[bk].setAttribute("aria-invalid", isBad ? "true" : "false");
			if (isBad && !bad) {
				bad = fieldEl[bk];
			}
		}
	}
	if (bad) {
		JtKb.setText(p.dateErr, this._m("errAstral"));
		this._pState("failed", this._m("stateNotSaved"));
		bad.focus();
		return;
	}
	p.pending = {};
	this._pRun(function(done) {
		var fields = {}, any = false, toCol = null, tagIds = null;
		for (var k in changes) {
			if (changes.hasOwnProperty(k)) {
				if (k === "folder") {
					toCol = me._columnById(changes[k]);
				} else if (k === "tags") {
					tagIds = changes[k];
				} else {
					fields[k] = changes[k];
					any = true;
				}
			}
		}
		var finish = function(err, newCard, failedChanges) {
			if (me._panel !== p) {
				if (err) {
					me._toast(me._errText(err), { error: true });
				}
				me._scheduleRefresh(300);
				done();
				return;
			}
			if (err) {
				me._pSaveError(err, failedChanges);
			} else {
				me._pSaved(newCard, changes);
				if (toCol) {
					p.col = toCol;
					me._scheduleRefresh(300);
				}
			}
			done();
		};
		var saveTags = function(card) {
			if (!tagIds) {
				finish(null, card);
				return;
			}
			var had = [], add = [], rem = [], ts = card.tags || [], i;
			for (i = 0; i < ts.length; i++) {
				had.push(String(ts[i].id));
			}
			for (i = 0; i < tagIds.length; i++) {
				if (JtKb.indexOf(had, tagIds[i]) < 0) { add.push(tagIds[i]); }
			}
			for (i = 0; i < had.length; i++) {
				if (JtKb.indexOf(tagIds, had[i]) < 0) { rem.push(had[i]); }
			}
			if (!add.length && !rem.length) {
				finish(null, card);
				return;
			}
			me._getApi().setTags(card, add, rem, function(err, tagged) {
				if (err) {
					if (card !== p.card) {
						me._replaceCard(card);
						p.card = card;
					}
					finish(err, null, { tags: tagIds });
					return;
				}
				finish(null, tagged);
			});
		};
		var saveFields = function(card) {
			if (!any) {
				saveTags(card);
				return;
			}
			me._getApi().save(card, fields, function(err, newCard) {
				if (err) {
					if (toCol && card !== p.card) {
						me._replaceCard(card);   // the move went through
						p.card = card;
					}
					var left = fields;
					if (tagIds) {
						left.tags = tagIds;
					}
					finish(err, null, left);
					return;
				}
				saveTags(newCard);
			});
		};
		p.conflict = false;
		me._pState("saving");
		if (toCol && String(toCol.id) !== String(p.card.folderId)) {
			me._getApi().move(p.card, toCol, me._prefs, function(err, moved) {
				if (err) {
					finish(err, null, changes);
					return;
				}
				me._replaceCard(moved);
				saveFields(moved);
			});
		} else {
			toCol = null;
			saveFields(p.card);
		}
	});
};

JtKb.prototype._pSaved = function(newCard, changes) {
	var p = this._panel;
	if (newCard) {
		p.card = newCard;
		this._replaceCard(newCard);
		this._renderView();
	}
	if (changes && changes.hasOwnProperty("notes") && p.detail) {
		p.detail.notesPlain = changes.notes.plain;
		this._pEndNotesEdit();
	}
	if (changes && changes.hasOwnProperty("alarm") && p.detail) {
		p.detail.alarm = changes.alarm;
	}
	this._pFill(p.card);
	this._pRenderTags();
	this._pState(this._isEmpty(p.pending) ? "saved" : "dirty");
	this._pUpdateButtons();
};

JtKb.prototype._pSaveError = function(err, changes) {
	var p = this._panel, me = this;
	var code = err && err.code;
	if (code === "mail.INVITE_OUT_OF_DATE" || code === "service.PERM_DENIED" || code === "mail.NO_SUCH_ITEM") {
		// changed or removed elsewhere (or the share's rights changed): show the current state, let the user retry
		p.conflict = true;
		p.pending = {};
		this._pEndNotesEdit();
		this._pState("failed", this._errText(err));
		JtKb.toggleClass(p.statusEl, "JtKb-conflict", code === "mail.INVITE_OUT_OF_DATE");
		this._toast(this._errText(err), { error: true });
		this.refresh(true);
		if (code !== "mail.NO_SUCH_ITEM") {
			this._pReloadCard();   // the message stays in the corner until the next save
		}
		return;
	}
	for (var k in changes || {}) {
		if (changes.hasOwnProperty(k) && !p.pending.hasOwnProperty(k)) {
			p.pending[k] = changes[k];   // still unsaved: Save again
		}
	}
	this._pUpdateButtons();
	if (code === "kanban.DUE_BEFORE_START") {
		JtKb.setText(p.dateErr, this._m("errDueBeforeStart"));
		this._pState("failed", this._m("stateNotSaved"));
		return;
	}
	this._pState("failed", this._m("stateFailed") + ": " + this._errText(err));
};

/* re-read the task (fresh ms) and show it */
JtKb.prototype._pReloadCard = function(cb) {
	var me = this, p = this._panel;
	this._getApi().getDetail(p.card, function(err, d) {
		if (me._panel !== p) {
			return;
		}
		if (!err && d) {
			p.detail = d;
			if (d.card) {
				p.card = d.card;
			}
			var act = document.activeElement;
			if (act && act.blur && p.body.contains(act)) {
				act.blur();
			}
			p.pending = {};
			me._pFill(p.card);
			me._pRenderNotes();
			me._pRenderAttachments();
		}
		if (cb) {
			cb();
		}
	});
};

JtKb.prototype._pAddProgress = function(line) {
	var me = this, p = this._panel;
	this._pRun(function(done) {
		me._pState("saving");
		me._getApi().addProgress(p.card, line, new Date(), function(err, newCard) {
			if (me._panel !== p) {
				done();
				return;
			}
			if (err) {
				if (p.progInput && !p.progInput.value) {
					p.progInput.value = line;   // keep what was typed
				}
				me._pSaveError(err, {});
				done();
				return;
			}
			me._pSaved(newCard, null);
			me._getApi().getDetail(p.card, function(e2, d) {
				if (!e2 && d && me._panel === p) {
					p.detail = d;
					if (d.card && me._isEmpty(p.pending)) {
						p.card = d.card;
					}
					me._pRenderNotes();
				}
				done();
			});
		});
	});
};

/* ---------- progress entries: edit / delete; checklist lines of the notes ---------- */

/* one entry of the progress log; editable: edit and delete buttons */
JtKb.prototype._pRenderEntry = function(i, e, editable) {
	var me = this, p = this._panel;
	var li = JtKb.add(p.timeline, JtKb.el("li", "JtKb-tlItem"));
	var head = JtKb.add(li, JtKb.el("div", "JtKb-tlHead"));
	JtKb.add(head, JtKb.el("span", "JtKb-tlStamp", e.stamp));
	if (editable) {
		var acts = JtKb.add(head, JtKb.el("span", "JtKb-tlActs"));
		var eb = this._button(acts, null, "JtKb-tlBtn JtKb-tlEdit", "JtKb-i-edit", function() {
			me._pNoteEdit(i, e, li);
		});
		eb.title = this._m("noteEdit");
		eb.setAttribute("aria-label", this._m("noteEdit") + ": " + e.stamp);
		var db = this._button(acts, null, "JtKb-tlBtn JtKb-tlDel", "JtKb-i-trash", function() {
			me._pNoteConfirmDelete(i, e, li);
		});
		db.title = this._m("noteDelete");
		db.setAttribute("aria-label", this._m("noteDelete") + ": " + e.stamp);
	}
	JtKb.add(li, JtKb.el("span", "JtKb-tlText", e.text));
	return li;
};

/* progress entries and checklist boxes are written against the latest version of the task (like attachments), so
   unsaved field edits must be saved or cancelled first; one write at a time */
JtKb.prototype._pNoteBlocked = function() {
	var p = this._panel;
	if (!this._isEmpty(p.pending) || p.notesEditing) {
		this._toast(this._m("noteSaveFirst"), { error: true });
		return true;
	}
	if (p.busy || p.attaching) {
		this._toast(this._m("attachBusy"), { error: true });
		return true;
	}
	return false;
};

/* edit one entry in place: Enter or Save writes it, Esc or Cancel goes back; the timestamp stays */
JtKb.prototype._pNoteEdit = function(i, e, li, draft, focus) {
	var me = this, p = this._panel;
	if (!p || p.readOnly || !li) {
		return;
	}
	if (p.noteEdit) {
		if (p.noteEdit.ta.value !== p.noteEdit.text) {
			p.noteEdit.ta.focus();   // another entry is being edited and was changed: finish that first
			return;
		}
		this._pNoteClose();
		li = p.timeline.childNodes[i];
		if (!li) {
			return;
		}
	}
	if (draft === undefined && this._pNoteBlocked()) {
		return;
	}
	var text = li.querySelector(".JtKb-tlText");
	var box = JtKb.el("div", "JtKb-tlEditor");
	var ta = JtKb.add(box, document.createElement("textarea"));
	ta.className = "JtKb-tlInput";
	ta.rows = 2;
	ta.value = draft !== undefined ? draft : e.text;
	ta.setAttribute("aria-label", this._m("noteEdit") + ": " + e.stamp);
	var btns = JtKb.add(box, JtKb.el("div", "JtKb-tlEditBtns"));
	this._button(btns, this._m("save"), "JtKb-btn JtKb-primary JtKb-tlSave", null, function() {
		me._pNoteSave();
	});
	this._button(btns, this._m("cancel"), "JtKb-btn JtKb-tlCancel", null, function() {
		me._pNoteClose();
	});
	li.replaceChild(box, text);
	JtKb.toggleClass(li, "JtKb-tlEditing", true);
	p.noteEdit = { index: i, stamp: e.stamp, text: e.text, nth: e.nth, ta: ta, li: li,
		focused: function() { return document.activeElement === ta; } };
	ta.onkeydown = function(ev) {
		ev = ev || window.event;
		if (JtKb.composing(ev)) {
			return true;
		}
		if (ev.keyCode === 13) {
			me._pNoteSave();
			return false;
		}
		if (ev.keyCode === 27) {
			JtKb.stopEvent(ev);   // not the panel's Esc (close)
			if (JtKanban.noteLine(ta.value) === e.text) {
				me._pNoteClose();
			} else {
				me._pNoteConfirmDiscard();
			}
			return false;
		}
		return true;
	};
	if (focus !== false) {
		ta.focus();
		try {
			ta.setSelectionRange(ta.value.length, ta.value.length);
		} catch (x) {
			// not supported: the caret stays where the browser puts it
		}
	}
};

/* Esc in the entry editor with changed text: ask inside the entry */
JtKb.prototype._pNoteConfirmDiscard = function() {
	var me = this, p = this._panel, ed = p && p.noteEdit;
	if (!ed || ed.li.querySelector(".JtKb-confirm")) {
		return;
	}
	var c = JtKb.add(ed.li, JtKb.el("div", "JtKb-confirm JtKb-noteDiscard"));
	c.setAttribute("role", "alertdialog");
	JtKb.add(c, JtKb.el("span", "JtKb-confirmText", this._m("noteDiscardConfirm")));
	var yes = this._button(c, this._m("discardYes"), "JtKb-btn JtKb-danger JtKb-noteDiscardYes", null, function() {
		me._pNoteClose();
	});
	this._button(c, this._m("discardNo"), "JtKb-btn JtKb-noteDiscardNo", null, function() {
		if (c.parentNode) {
			c.parentNode.removeChild(c);
		}
		ed.ta.focus();
	});
	yes.focus();
};

/* back to the read view of the log (drops what was typed) */
JtKb.prototype._pNoteClose = function() {
	var p = this._panel;
	if (!p || !p.noteEdit) {
		return;
	}
	p.noteEdit = null;
	this._pRenderNotes();
};

JtKb.prototype._pNoteSave = function() {
	var p = this._panel, ed = p && p.noteEdit, me = this;
	if (!ed || p.noteWriting) {
		return;
	}
	var t = JtKanban.noteLine(ed.ta.value);   // as the core writes it
	if (!t) {
		this._toast(this._m("noteEmpty"), { error: true });
		return;
	}
	if (t === ed.text) {
		this._pNoteClose();
		return;
	}
	if (this._pNoteBlocked()) {
		return;
	}
	this._pNoteWrite(function(api, card, cb) {
		api.editProgress(card, { index: ed.index, stamp: ed.stamp, text: ed.text, nth: ed.nth }, ed.ta.value, cb);
	}, true);
};

/* delete: asks inside the entry first */
JtKb.prototype._pNoteConfirmDelete = function(i, e, li) {
	var me = this, p = this._panel;
	if (!p || p.readOnly || li.querySelector(".JtKb-confirm") || this._pNoteBlocked()) {
		return;
	}
	var box = JtKb.add(li, JtKb.el("div", "JtKb-confirm JtKb-noteConfirm"));
	box.setAttribute("role", "alertdialog");
	JtKb.add(box, JtKb.el("span", "JtKb-confirmText", this._m("noteDeleteConfirm")));
	var yes = this._button(box, this._m("noteDeleteYes"), "JtKb-btn JtKb-danger JtKb-noteDelYes", null, function() {
		yes.disabled = true;
		if (me._pNoteBlocked()) {
			yes.disabled = false;
			return;
		}
		me._pNoteWrite(function(api, card, cb) {
			api.editProgress(card, { index: i, stamp: e.stamp, text: e.text, nth: e.nth }, null, cb);
		}, false);
	});
	var no = this._button(box, this._m("cancel"), "JtKb-btn JtKb-noteDelNo", null, function() {
		if (box.parentNode) {
			box.parentNode.removeChild(box);
		}
	});
	no.focus();
};

/*
 * One write of the notes (an entry or a checklist box): fields locked meanwhile (see _pAttachLock), then the task as it
 * is now. A target that changed elsewhere (kanban.NOTE_CHANGED) is not written: the panel shows the current notes.
 * keepEditor: on other errors the entry editor stays open with the text.
 */
JtKb.prototype._pNoteWrite = function(call, keepEditor) {
	var me = this, p = this._panel;
	this._pRun(function(done0) {
		if (me._panel !== p) {
			done0();
			return;
		}
		p.noteWriting = true;
		me._pAttachLock(true);
		var done = function() {
			p.noteWriting = false;
			if (me._panel === p) {
				me._pAttachLock(false);
			}
			done0();
		};
		me._pState("saving");
		call(me._getApi(), p.card, function(err, newCard) {
			if (me._panel !== p) {
				done();
				return;
			}
			if (err) {
				var code = err.code;
				if (code === "mail.INVITE_OUT_OF_DATE" || code === "service.PERM_DENIED" || code === "mail.NO_SUCH_ITEM") {
					p.noteEdit = null;
					done();
					me._pSaveError(err, {});
					return;
				}
				me._pState("failed", me._errText(err));
				me._toast(me._errText(err), { error: true });
				if (code === "kanban.NOTE_CHANGED" || code === "kanban.NOTE_HTML" || !keepEditor) {
					p.noteEdit = null;
					me._pReloadCard(done);   // show the notes as they are now
					return;
				}
				done();
				return;
			}
			p.noteEdit = null;
			me._pSaved(newCard, null);
			me._getApi().getDetail(p.card, function(e2, d) {
				if (!e2 && d && me._panel === p) {
					p.detail = d;
					if (d.card && me._isEmpty(p.pending)) {
						p.card = d.card;
					}
				}
				if (me._panel === p) {
					me._pRenderNotes();
				}
				done();
			});
		});
	});
};

/*
 * The description (notes after the progress log): text as text; checklist lines ("- [ ] item", "- [x] item") as
 * check boxes that write the change right away (canCheck: plain-text notes the user may change).
 */
JtKb.prototype._pRenderDesc = function(parts, canCheck) {
	var p = this._panel, me = this, lines = parts.lines, a = parts.restStart, b = lines.length, text = [], i;
	JtKb.clear(p.descEl);
	while (a < b && JtKb.trim(lines[a]) === "") {
		a++;
	}
	while (b > a && JtKb.trim(lines[b - 1]) === "") {
		b--;
	}
	JtKb.toggleClass(p.descEl, "JtKb-descEmpty", a >= b);
	if (a >= b) {
		JtKb.setText(p.descEl, this._m("notesNone"));
		return;
	}
	var flush = function() {
		if (text.length) {
			JtKb.add(p.descEl, JtKb.el("div", "JtKb-descText", text.join("\n")));
			text = [];
		}
	};
	var box = function(line, raw, c, nth) {
		var row = JtKb.add(p.descEl, JtKb.el("label", "JtKb-check" + (c.checked ? " JtKb-checked" : "")));
		var ind = /^\s*/.exec(raw)[0].length;
		if (ind) {
			row.style.paddingLeft = Math.min(ind, 16) * 0.5 + "em";
		}
		var cb = JtKb.add(row, document.createElement("input"));
		cb.type = "checkbox";
		cb.checked = c.checked;
		cb.disabled = !canCheck;
		JtKb.add(row, JtKb.el("span", "JtKb-checkText", c.text));
		cb.onclick = function() {
			me._pToggleCheck(line, raw, nth, cb);
		};
	};
	var seen = {};   // identical lines before each line (the core checks this number too)
	for (i = 0; i < b; i++) {
		var raw = lines[i], k = "k" + raw;
		var nth = seen.hasOwnProperty(k) ? seen[k] : 0;
		seen[k] = nth + 1;
		if (i < a) {
			continue;
		}
		var c = JtKanban.checkLine(raw);
		if (c) {
			flush();
			box(i, raw, c, nth);
		} else {
			text.push(raw);
		}
	}
	flush();
};

/* a checklist box was clicked: write that one line, or put the box back */
JtKb.prototype._pToggleCheck = function(line, raw, nth, cb) {
	var p = this._panel, checked = cb.checked;
	if (!p || p.readOnly || p.noteWriting || this._pNoteBlocked()) {
		cb.checked = !checked;
		return;
	}
	cb.disabled = true;
	this._pNoteWrite(function(api, card, done) {
		api.setCheck(card, { line: line, text: raw, nth: nth }, checked, done);
	}, false);
};

JtKb.prototype._pConfirmDelete = function() {
	var me = this, p = this._panel, foot = p.foot;
	if (foot.querySelector(".JtKb-confirm")) {
		return;
	}
	var box = JtKb.add(foot, JtKb.el("div", "JtKb-confirm"));
	box.setAttribute("role", "alertdialog");
	JtKb.add(box, JtKb.el("span", "JtKb-confirmText", this._m("deleteConfirm")));
	var yes = this._button(box, this._m("deleteYes"), "JtKb-btn JtKb-danger JtKb-delYes", null, function() {
		yes.disabled = true;
		me._pRun(function(done) {
			me._getApi().trash(p.card, function(err) {
				done();
				if (err) {
					if (box.parentNode) {
						box.parentNode.removeChild(box);
					}
					me._toast(me._errText(err), { error: true });
					me.refresh(true);
					return;
				}
				var subject = p.card.subject;
				me._removeCard(p.card.id);
				me._closePanel();
				me._renderView();
				me._toast(me._f("deleted", [subject || me._m("noSubject")]));
				me._scheduleRefresh(300);
			});
		});
	});
	this._button(box, this._m("cancel"), "JtKb-btn JtKb-delNo", null, function() {
		box.parentNode.removeChild(box);
	});
	yes.focus();
};

/* close (unsaved changes are dropped: callers ask first through _pGuard) */
JtKb.prototype._closePanel = function() {
	var p = this._panel;
	if (!p) {
		return;
	}
	this._panel = null;
	JtKb.clear(this._panelEl);
	this._panelEl.className = "JtKb-panel";
	this._markPanelCard();
};

/* highlight the card shown in the panel */
JtKb.prototype._markPanelCard = function() {
	var id = this._panel ? String(this._panel.card.id) : null;
	var els = this._root ? this._root.querySelectorAll(".JtKb-selected") : [];
	for (var i = 0; i < els.length; i++) {
		JtKb.toggleClass(els[i], "JtKb-selected", false);
	}
	if (id && this._root) {
		var all = this._root.querySelectorAll("[data-id]");
		for (i = 0; i < all.length; i++) {
			if (all[i].getAttribute("data-id") === id) {
				JtKb.toggleClass(all[i], "JtKb-selected", true);
			}
		}
	}
};

/* the board was reloaded: show changes made elsewhere in the open panel (not while the user has unsaved edits) */
JtKb.prototype._panelDataChanged = function(card) {
	var p = this._panel;
	if (!p) {
		return;
	}
	var fresh = card && String(card.id) === String(p.card.id) ? card : this._cardById(p.card.id);
	if (!fresh) {
		if (!this._moving && !p.busy) {
			JtKb.toggleClass(this._panelEl, "JtKb-gone", true);
			this._pState("failed", this._m("errNoSuchItem"));
			this._pSetEnabled(false);
		}
		return;
	}
	if (p.busy || !this._isEmpty(p.pending) || p.notesEditing) {
		return;
	}
	if (String(fresh.ms) !== String(p.card.ms) || String(fresh.rev) !== String(p.card.rev)) {
		var notesChanged = (fresh.fragment !== p.card.fragment) ||
			JSON.stringify(fresh.firstProgress) !== JSON.stringify(p.card.firstProgress);
		p.card = fresh;
		p.col = this._cardColumn(fresh) || p.col;
		this._pFill(fresh);
		if (notesChanged || fresh.hasAttach !== !!(p.detail && p.detail.attachments && p.detail.attachments.length)) {
			this._pLoadDetail();
		}
	}
};
