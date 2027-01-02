/* jt-zbr-cal: right side - the details of the appointment that was clicked, and the tasks below them */

JtCalUi.prototype._showPane = function() {
	var el = this._tks, top = el.scrollTop, key, act = document.activeElement, inside, grid = this._isGrid(), noTasks = !grid && (this._prefs.view === "list" || !this._prefs.tasks), sel = this._sel && this._byKey ? this._byKey[this._sel] : null;
	inside = act && el.contains(act);
	key = inside ? act.getAttribute("data-key") : null;
	this._pane.style.display = sel || !noTasks ? "" : "none";
	this._det.style.display = sel ? "" : "none";
	JtCalUi.toggle(this._pane, "JtCal-both", !!sel && !noTasks);
	if (!sel) {
		this._detailKey = null;
		JtCalUi.clear(this._det);
	} else if (this._detailKey !== sel.key || this._detailHit !== sel.hit) {   // else already shown and unchanged
		this._showDetail(sel);
	}
	if (this._editing) { return; }   // a date is being typed there
	JtCalUi.clear(el);
	el.style.display = noTasks ? "none" : "";
	if (noTasks) { return; }
	if (grid) { this._showDayList(el); } else if (this._tasksLoaded) { this._showTasks(el); }
	el.scrollTop = !grid || this._paneDay === this._day ? top : 0;   // another day starts at its top
	this._paneDay = this._day;
	// what had the focus may be gone (a completed task): keep it in this part, or Esc and the arrow keys would stop working
	if (inside && !(key && this._focusIn(el, key))) { el.focus({ preventScroll: true }); }
};

/* ---------- tasks ---------- */

JtCalUi.prototype._showTasks = function(el) {
	var s = JtCal.taskSections(this._shownTasks(false), this._today), names = ["late", "today", "next", "later", "none"], i, n = 0, done;
	for (i = 0; i < names.length; i++) {
		n += s[names[i]].length;
		this._taskSection(el, names[i], s[names[i]], names[i] === "late");
	}
	if (this._prefs.done) {
		done = this._shownTasks(true).sort(function(a, b) { return a.completed === b.completed ? JtCal.cmpTasks(a, b) : (String(a.completed) < String(b.completed) ? 1 : -1); });
		n += done.length;
		this._taskSection(el, "done", done, false);
	}
	if (!n) { JtCalUi.add(el, JtCalUi.el("div", "JtCal-empty", this._m(this._words.length ? "nothingFound" : "noTasks"))); }
};

/* long sections start short, so overdue tasks do not push today's out of sight; opened ones stay open */
JtCalUi.CUT = 5;
JtCalUi.prototype._cut = function(key, n) {
	return n <= JtCalUi.CUT + 1 || (this._openSecs && this._openSecs[key]) ? n : JtCalUi.CUT;
};

JtCalUi.prototype._more = function(el, key, n) {
	var me = this, cut = this._cut(key, n), open = this._openSecs && this._openSecs[key], b;
	if (cut >= n && !(open && n > JtCalUi.CUT + 1)) { return; }
	b = JtCalUi.button(el, open ? this._m("showFewer") : this._f("showAll", { n: n }), "JtCal-all", function() {
		me._openSecs = me._openSecs || {};
		me._openSecs[key] = !open;
		me._show(true);
	});
	b.setAttribute("aria-expanded", open ? "true" : "false");
	b.setAttribute("data-key", "all" + key);
};

JtCalUi.prototype._taskSection = function(el, key, list, late) {
	var U = JtCalUi, i, h;
	if (!list.length) { return; }
	h = U.add(el, U.el("h2", late ? "JtCal-late" : "", this._m("sec_" + key) + " "));
	U.add(h, U.el("em", null, list.length));
	for (i = 0; i < list.length && i < this._cut(key, list.length); i++) { this._taskRow(el, list[i], late); }
	this._more(el, key, list.length);
};

JtCalUi.prototype._listName = function(card) {
	var c = this._list(card.folderId);
	return c ? this._calName(c) : "";
};

JtCalUi.prototype._taskCircle = function(parent, card) {
	var me = this, b = JtCalUi.button(parent, null, "JtCal-rd" + (card.status === "COMP" ? " JtCal-done" : ""), function() { me._toggleTask(card); });
	b.setAttribute("role", "checkbox");
	b.setAttribute("aria-checked", card.status === "COMP" ? "true" : "false");
	b.setAttribute("aria-label", this._f("markDone", { name: card.subject }));
	b.setAttribute("data-key", "t" + card.id);
	b.disabled = card.readOnly || !!(this._busy && this._busy[card.id]);
	b.title = this._m(card.readOnly ? (card.recur ? "taskRecurs" : "taskReadOnly") : (card.status === "COMP" ? "markOpen" : "markDoneTip"));
};

JtCalUi.prototype._taskName = function(parent, card) {
	var me = this, b = JtCalUi.button(parent, card.subject || this._m("noSubject"), "JtCal-tn" + (card.status === "COMP" ? " JtCal-canc" : ""), function() { me._openTask(card); });
	b.title = this._m("openTask");
	b.setAttribute("data-key", "n" + card.id);
	return b;
};

JtCalUi.prototype._taskRow = function(el, card, late) {
	var U = JtCalUi, n = U.add(el, U.el("div", "JtCal-tk")), box, m, me = this, b, day = JtCal.parseYmd(card.due), text;
	this._taskCircle(n, card);
	box = U.add(n, U.el("div"));
	this._taskName(box, card);
	if (card.priority === "high") { U.add(box, U.el("span", "JtCal-tag", this._m("high"))); }
	m = U.add(box, U.el("div", "JtCal-m"));
	text = card.status === "COMP" ? (card.completed ? this._f("completedOn", { date: this._date("dateShort", JtCal.parseYmd(card.completed)) }) : this._m("taskCompleted")) :
		(day === null ? this._m("setDue") : this._f("dueOn", { date: this._date("dateShort", day) }));
	if (card.readOnly || card.status === "COMP") {
		U.add(m, U.el("span", late ? "JtCal-late" : "", text));
	} else {
		b = U.button(m, text, "JtCal-due" + (late ? " JtCal-late" : ""), function() { me._editDue(m, card); });
		b.title = this._m("changeDue");
		b.setAttribute("data-key", "u" + card.id);
	}
	U.add(m, document.createTextNode(" \u00b7 " + this._listName(card)));
};

/* change the due date in place */
JtCalUi.prototype._editDue = function(m, card) {
	var U = JtCalUi, me = this, i, x, end;
	U.clear(m);
	this._editing = true;
	i = U.add(m, U.el("input", "JtCal-date"));
	i.type = "date";
	i.min = "1990-01-01";
	i.max = "2099-12-31";
	i.value = card.due || "";
	i.setAttribute("aria-label", this._m("changeDue"));
	end = function(due) {
		if (!me._editing) { return; }
		me._editing = false;
		if (due === undefined || due === (card.due || "")) {
			me._show(true);
			return;
		}
		me._saveTask(card, { due: due || null }, function() {
			me._toast(due ? me._f("dueSaved", { date: me._date("dateLong", JtCal.parseYmd(due)) }) : me._m("dueRemoved"));
		});
	};
	U.button(m, this._m("save"), "JtCal-btn JtCal-mini2", function() {
		if (i.value && (JtCal.parseYmd(i.value) === null || !i.checkValidity())) {
			i.focus();
			return;
		}
		if (!i.value && i.validity && i.validity.badInput) {
			i.focus();
			return;
		}
		end(i.value);
	});
	if (card.due) { U.button(m, this._m("removeDue"), "JtCal-btn JtCal-mini2", function() { end(""); }); }
	x = U.button(m, this._m("cancel"), "JtCal-btn JtCal-mini2", function() { end(); });
	m.onkeydown = function(ev) {
		ev = ev || window.event;
		if (ev.keyCode === 27) {
			ev.stopPropagation();
			end();
		} else if (ev.keyCode === 13 && ev.target === i) {
			ev.preventDefault();
			ev.stopPropagation();
			i.nextSibling.click();
		}
	};
	x.setAttribute("data-key", "x");
	i.focus();
};

/* ---------- appointment details ---------- */

JtCalUi.prototype._select = function(e) {
	var a = this._body.querySelectorAll("[role=button][data-key]"), i;
	if (this._editing) { this._editing = false; }
	this._sel = this._sel === e.key ? null : e.key;
	for (i = 0; i < a.length; i++) {
		if (!a[i].getAttribute("data-day")) { JtCalUi.toggle(a[i], "JtCal-sel", a[i].getAttribute("data-key") === this._sel); }
	}
	this._showPane();
	this._showSel();
	// narrow page: the details are below the list, so bring them into view
	if (this._sel && this._root.className.indexOf("JtCal-tiny") >= 0) { this._pane.scrollIntoView(); }
};

JtCalUi.prototype._closeDetail = function() {
	var key = this._sel;
	this._sel = null;
	this._show(true);
	this._focusRow(key);
};

/* one fact about the appointment: an icon (or the colour of the calendar) in front, its name as tooltip and for screen readers */
JtCalUi.prototype._fact = function(el, icon, key, text) {
	var U = JtCalUi, n, s, box;
	if (!text) { return null; }
	n = U.add(el, U.el("div", "JtCal-fact"));
	n.title = this._m(key);
	s = U.add(n, U.el("span", "JtCal-factIco"));
	s.setAttribute("role", "img");
	s.setAttribute("aria-label", n.title);
	if (icon) { U.icon(s, icon); } else { U.add(s, U.el("span", "JtCal-dot")); }
	box = U.add(n, U.el("div", "JtCal-factText"));
	if (text !== true) { U.linked(box, text); }
	return box;
};

JtCalUi.prototype._factCal = function(el, e) {
	var box = this._fact(el, null, "f_calendar", e.cal ? this._calName(e.cal) + (e.cal.owner ? " (" + e.cal.owner + ")" : "") : "");
	if (box) { box.parentNode.style.setProperty("--c", this._color(e.cal)); }
};

/* day on the first line, clock times and length on the second */
JtCalUi.prototype._factWhen = function(el, e) {
	var U = JtCalUi, box = this._fact(el, "clock", "f_when", true), same = !e.allDay && JtCal.dayOfMs(e.end) === e.day;
	if (!same) {
		U.add(box, U.el("div", "JtCal-strong", this._when(e)));
		return;
	}
	U.add(box, U.el("div", null, this._date("dateLong", e.day)));
	U.add(box, U.el("span", "JtCal-strong JtCal-num", U.time(e.start) + (e.end > e.start ? " \u2013 " + U.time(e.end) : "")));
	if (e.end > e.start) { U.add(box, U.el("span", "JtCal-m JtCal-len", this._dur(Math.round((e.end - e.start) / 60000)))); }
};

/* text with web addresses as links; everything else stays text */
JtCalUi.linked = function(el, text) {
	var U = JtCalUi, a = JtCal.links(text), i, n;
	for (i = 0; i < a.length; i++) {
		if (!a[i].href) {
			el.appendChild(document.createTextNode(a[i].text));
			continue;
		}
		n = U.add(el, U.el("a", "JtCal-link", a[i].text));
		n.href = a[i].href;
		n.target = "_blank";
		n.rel = "noopener noreferrer";
	}
};

/* the notes, line by line: names in front of a colon, list items and warnings are made visible, the words stay as they are */
JtCalUi.prototype._notes = function(el, text) {
	var U = JtCalUi, a = JtCal.noteLines(text), sec, box, i, n;
	if (!a.length) { return; }
	sec = U.add(el, U.el("div", "JtCal-sec"));
	U.add(sec, U.el("h2", null, this._m("f_notes")));
	box = U.add(sec, U.el("div", "JtCal-notes"));
	for (i = 0; i < a.length; i++) {
		n = U.add(box, U.el("div", "JtCal-nl JtCal-n-" + a[i].type + (a[i].gap ? " JtCal-nGap" : "")));
		if (a[i].mark) { U.add(n, U.el("span", "JtCal-nMark", a[i].mark)); }
		n = U.add(n, U.el("div"));
		if (a[i].name) { U.add(n, U.el("b", null, a[i].name)); }
		U.linked(n, a[i].text);
	}
};

JtCalUi.prototype._when = function(e) {
	var a = this._date("dateLong", e.day), b = this._date("dateLong", e.dayEnd);
	if (e.allDay) { return e.day === e.dayEnd ? a + " " + this._m("allDay") : a + " \u2013 " + b; }
	if (e.end <= e.start) { return a + " " + JtCalUi.time(e.start); }
	return a + " " + JtCalUi.time(e.start) + " \u2013 " + (JtCal.dayOfMs(e.end) === e.day ? "" : this._date("dateLong", JtCal.dayOfMs(e.end)) + " ") + JtCalUi.time(e.end);
};

JtCalUi.prototype._showDetail = function(e) {
	var U = JtCalUi, el = this._det, me = this, h, b, i, facts, more, seq;
	this._detailKey = e.key;
	this._detailHit = e.hit;
	U.clear(el);
	el.scrollTop = 0;
	h = U.add(el, U.el("div", "JtCal-dtop"));
	U.add(h, U.el("h1", null, this._name(e))).style.setProperty("--c", this._color(e.cal));
	b = U.button(h, null, "JtCal-mb", function() { me._closeDetail(); });
	U.icon(b, "close");
	b.title = this._m("closeIt");
	b.setAttribute("aria-label", b.title);
	facts = U.add(el, U.el("div", "JtCal-facts"));
	if (e.name === null) {
		this._factWhen(facts, e);
		this._factCal(facts, e);
		return;
	}
	this._factWhen(facts, e);
	if (e.recur) { this._fact(facts, "recur", "f_repeat", this._m("repeats")); }
	this._fact(facts, "pin", "f_place", e.loc);
	this._factCal(facts, e);
	b = e.tagNames.length ? this._fact(facts, "tag", "f_tags", true) : null;
	for (i = 0; i < e.tagNames.length; i++) { U.add(b, U.el("span", "JtCal-tag", e.tagNames[i])); }
	U.iconButton(U.add(el, U.el("div", "JtCal-acts")), "open", this._m("openAppt"), "JtCal-btn JtCal-primary", function() { me._openAppt(e); });
	more = U.add(el, U.el("div", "JtCal-dmore", this._m("loading")));
	seq = this._detailSeq = (this._detailSeq || 0) + 1;
	this._send("GetMsgRequest", { m: { id: e.invId, html: 0, max: 100000 } }, function(err, resp) {
		if (seq !== me._detailSeq || me._detailKey !== e.key) { return; }
		U.clear(more);
		if (err) {
			U.add(more, U.el("div", "JtCal-late", me._errText(err)));
			return;
		}
		me._detailMore(more, JtCal.list(resp && resp.m)[0], e, facts);
		me._showSel();   // the details have grown
	});
};

JtCalUi.PTST = { AC: "p_yes", DE: "p_no", TE: "p_maybe", NE: "p_open" };

JtCalUi.prototype._detailMore = function(el, msg, e, facts) {
	var U = JtCalUi, inv = msg && JtCal.list(msg.inv)[0], c = inv && JtCal.list(inv.comp)[0], at, i, n, box, desc, files;
	if (!c) { return; }
	at = JtCal.list(c.at);
	if (c.or && at.length) { this._fact(facts, "person", "f_organizer", c.or.d || c.or.a); }
	if (at.length) {
		box = this._fact(facts, "people", "f_attendees", true);
		for (i = 0; i < at.length && i < 100; i++) {
			n = U.add(box, U.el("div", "JtCal-who"));
			U.add(n, U.el("span", null, at[i].d || at[i].a || ""));
			if (U.PTST[at[i].ptst]) { U.add(n, U.el("span", "JtCal-m", this._m(U.PTST[at[i].ptst]))); }
		}
		if (at.length > 100) { U.add(box, U.el("div", "JtCal-m", this._f("moreAttendees", { n: at.length - 100 }))); }
	}
	files = [];
	JtCalUi.files(msg, files, 0);
	if (files.length) {
		box = this._fact(facts, "clip", "f_files", true);
		for (i = 0; i < files.length && i < 50; i++) { this._file(box, e.invId, files[i]); }
	}
	desc = JtCal.list(c.desc)[0];
	desc = desc && (desc._content !== undefined ? desc._content : desc);
	if (typeof desc === "string") { this._notes(el, JtCalUi.tidy(desc)); }
};

/* Zimbra puts a block with the meeting's data before the notes of an invitation ("*~*~*~*") */
JtCalUi.tidy = function(s) {
	var i = s.lastIndexOf("*~*~*~*~*~*~*~*~*~*");
	if (i >= 0) { s = s.substring(i + 19); }
	return s.replace(/\r/g, "").replace(/^\n+/, "").replace(/\n{3,}/g, "\n\n").replace(/\n+$/, "");
};

JtCalUi.files = function(part, out, depth) {
	var mp = JtCal.list(part && part.mp), i;
	for (i = 0; i < mp.length && depth < 20; i++) {
		if (mp[i].filename && mp[i].part) { out.push({ name: String(mp[i].filename), part: String(mp[i].part), size: +mp[i].s || 0 }); }
		JtCalUi.files(mp[i], out, depth + 1);
	}
};

JtCalUi.prototype._file = function(box, invId, f) {
	var a = JtCalUi.add(box, JtCalUi.el("a", "JtCal-file", f.name));
	a.href = "/service/home/~/?auth=co&disp=a&id=" + encodeURIComponent(invId) + "&part=" + encodeURIComponent(f.part);
	a.target = "_blank";
	a.rel = "noopener noreferrer";
};
