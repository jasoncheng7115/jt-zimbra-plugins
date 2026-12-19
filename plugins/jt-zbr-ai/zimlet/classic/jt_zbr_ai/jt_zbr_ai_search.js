/*
 * jt-zbr-ai - Classic UI zimlet: the "AI Search" tab (1.1.0). Part of the jt_zbr_ai handler (JtZbrAi, jt_zbr_ai.js);
 * the criteria logic is shared with the Modern zimlet (search_core.js, JtAiSearchCore).
 *
 * 1. The user describes the mail -> POST {action: submit, feature: search, text, lang, tz} -> a background AI job on
 *    the mail server turns ONLY that sentence (with today's date and the time zone) into fixed search fields; no mail
 *    content goes to the AI. Poll every second (live progress), cancel at any time.
 * 2. The criteria are shown as chips: each can be changed or removed, more can be added. Every change searches again
 *    without the AI: POST {action: search, criteria, offset} -> the mail server validates the criteria, looks up names
 *    in the user's address books, builds the Zimbra query itself and searches the user's own mailbox (one page).
 * 3. A result opens the message; "Open in Mail" runs the server's query in Zimbra's normal mail list.
 * Everything from the server is put on the page as text (textContent / value), never as HTML.
 * Source: https://github.com/jasoncheng7115/jt-zimbra-plugins (AGPL-3.0).
 */

/* ---- tab ------------------------------------------------------------------------------------------------------- */

JtZbrAi.prototype._initSearch = function() {
	this._s = null;
	this._searchApp = null;
	if (appCtxt.isChildWindow || typeof JtAiSearchCore === "undefined" || typeof this.createApp !== "function") {
		return;
	}
	this._s = { phase: "idle", text: "", job: null, view: null, interp: null, criteria: null, page: null, error: null,
		status: 0, editing: null, bad: false, seq: 0 };
	try {
		this._searchApp = this.createApp(this._t("s_tab"), "JtZbrAiS-tabIcon", this._t("s_tabTip"));
	} catch (e) {
		this._searchApp = null;
		return;
	}
	this._searchTabVisible(false);   // shown once the server says the feature is on for this user
	this._searchHideLeftNav();
};

JtZbrAi.prototype._searchTabVisible = function(on) {
	try {
		var b = appCtxt.getAppChooser().getButton(this._searchApp);
		if (b) {
			b.setVisible(on);
		}
	} catch (e) {
		// no app chooser (yet): the tab stays as it is
	}
};

/* info came back: the tab only for users who may use AI search */
JtZbrAi.prototype._searchAvailability = function() {
	if (!this._searchApp) {
		return;
	}
	var on = this._feature("search");
	this._searchTabVisible(on);
	if (!on && this._sRoot) {
		this._sRoot.style.display = "none";
	}
};

/* the results need the width: Zimbra's left column is hidden for this tab only (as the Kanban zimlet does) */
JtZbrAi.prototype._searchHideLeftNav = function() {
	var app = appCtxt.getApp(this._searchApp);
	var ctlr = app && app.getController && app.getController();
	if (!ctlr || ctlr._jtZbrAiHooked) {
		return;
	}
	ctlr._jtZbrAiHooked = true;
	var origGetView = ctlr.getView;
	ctlr.getView = function() {
		var isNew = !this._view;
		var view = origGetView.apply(this, arguments);
		if (isNew) {
			appCtxt.getAppViewMgr().setHiddenComponents(this.getDefaultViewType(), ZmAppViewMgr.LEFT_NAV, true);
		}
		return view;
	};
};

JtZbrAi.prototype.appLaunch = function(appName) {
	if (!this._searchApp || appName !== this._searchApp) {
		return;
	}
	if (!this._sRoot) {
		this._sRender();
	}
	this._sFocus();
};

JtZbrAi.prototype.appActive = function(appName, active) {
	if (!this._searchApp || appName !== this._searchApp || !active || !this._sRoot) {
		return;
	}
	this._sFocus();
};

JtZbrAi.prototype._sFocus = function() {
	var input = this._sInput;
	if (input && !this._s.page) {
		window.setTimeout(function() {
			try {
				input.focus();
			} catch (e) {
				// not shown yet
			}
		}, 50);
	}
};

/* the user's time zone: the Zimbra preference, else the browser's */
JtZbrAi.prototype._sTz = function() {
	var z = "";
	try {
		z = String(appCtxt.get(ZmSetting.DEFAULT_TIMEZONE) || "");
	} catch (e) {
		z = "";
	}
	return /^[A-Za-z][A-Za-z0-9_+\-]*(\/[A-Za-z0-9_+\-]+){0,2}$/.test(z) ? z : JtAiSearchCore.timeZone();
};

/* ---- page skeleton --------------------------------------------------------------------------------------------- */

JtZbrAi.prototype._sRender = function() {
	var app = appCtxt.getApp(this._searchApp), el = JtZbrAi.el, me = this;
	var id = Dwt.getNextId("JtZbrAiS_");
	app.setContent("<div id='" + id + "' class='JtZbrAiS'></div>");
	var root = this._sRoot = document.getElementById(id);
	var head = root.appendChild(el("div", "JtZbrAiS-head"));
	var brand = head.appendChild(el("span", "JtZbrAi-brand"));
	brand.appendChild(el("span", "JtZbrAiS-tabIcon"));
	brand.appendChild(el("span", null, this._t("s_title")));
	head.appendChild(el("span", "JtZbrAi-muted JtZbrAiS-intro", this._t("s_intro")));
	var ask = root.appendChild(el("div", "JtZbrAiS-ask"));
	var input = this._sInput = ask.appendChild(document.createElement("input"));
	input.type = "text";
	input.className = "JtZbrAiS-input";
	input.maxLength = JtAiSearchCore.MAX_TEXT;
	input.placeholder = this._t("s_placeholder");
	input.setAttribute("aria-label", this._t("s_title"));
	input.onkeydown = function(ev) {
		ev = ev || window.event;
		if (ev.keyCode === 13) {
			me._sAsk();
			return false;
		}
		return true;
	};
	this._sGo = ask.appendChild(this._button("JtZbrAi-btn-main", this._t("s_btnSearch"), null, function() { me._sAsk(); }, "ai"));
	this._sStop = ask.appendChild(this._button("", this._t("s_btnCancel"), null, function() { me._sCancel(); }, "cancel"));
	this._sStatus = root.appendChild(el("div", "JtZbrAiS-status"));
	this._sCrit = root.appendChild(el("div", "JtZbrAiS-crit"));
	this._sInfo = root.appendChild(el("div", "JtZbrAiS-info"));
	this._sList = root.appendChild(el("div", "JtZbrAiS-list"));
	this._sPager = root.appendChild(el("div", "JtZbrAiS-pager"));
	var foot = this._sFoot = root.appendChild(el("div", "JtZbrAiS-foot"));
	foot.appendChild(el("div", "JtZbrAiS-meta"));
	foot.appendChild(el("div", "JtZbrAi-muted", this._t("s_scope")));
	var src = foot.appendChild(el("a", "JtZbrAi-src", "AGPL-3.0"));
	src.href = JtZbrAi.SOURCE_URL;
	src.target = "_blank";
	src.rel = "noopener noreferrer";
	src.title = this._t("projectSite");
	this._sUpdate();
};

/* ---- flow -------------------------------------------------------------------------------------------------------- */

JtZbrAi.prototype._sAsk = function() {
	var s = this._s, me = this;
	var text = JtAiSearchCore.trim(this._sInput.value);
	if (!text) {
		this._sInput.focus();
		return;
	}
	if (text.length > JtAiSearchCore.MAX_TEXT) {
		s.error = "text";
		this._sUpdate();
		return;
	}
	if (s.phase === "interpreting") {
		return;
	}
	var seq = ++s.seq;
	s.phase = "interpreting";
	s.text = text;
	s.error = null;
	s.status = 0;
	s.interp = null;
	s.page = null;
	s.criteria = null;
	s.editing = null;
	s.view = { progress: "queued", elapsed: 0 };
	this._sUpdate();
	this._api(JtAiSearchCore.interpretBody(text, this._lang(), this._sTz()), function(status, data) {
		if (s.seq !== seq) {
			return;
		}
		if (status === 202 && data && data.job) {
			s.job = data.job;
			me._sPoll(seq);
		} else {
			me._sFail(seq, data && data.error ? data.error : (status ? "internal" : "network"), 0);
		}
	});
};

JtZbrAi.prototype._sPoll = function(seq) {
	var me = this, s = this._s;
	window.setTimeout(function() {
		if (s.seq !== seq) {
			return;
		}
		me._api({ action: "poll", job: s.job }, function(status, d) {
			me._sPolled(seq, status, d);
		});
	}, JtZbrAi.POLL_MS);
};

JtZbrAi.prototype._sPolled = function(seq, status, d) {
	var s = this._s;
	if (s.seq !== seq) {
		return;
	}
	if (status !== 200 || !d) {
		this._sFail(seq, d && d.error ? d.error : (status ? "internal" : "network"), 0);
	} else if (d.state === "done" && d.result && d.result.criteria) {
		s.job = null;
		s.view = d;
		s.interp = d.result;
		s.criteria = JtAiSearchCore.copy(d.result.criteria);
		this._sSearch(0);
	} else if (d.state === "error") {
		this._sFail(seq, d.error || "internal", d.status);
	} else if (d.state === "cancelled") {
		s.job = null;
		s.phase = "idle";
		s.error = d.byAdmin ? "admin_cancelled" : null;
		this._sUpdate();
	} else {
		s.view = d;
		this._sUpdate();
		this._sPoll(seq);
	}
};

JtZbrAi.prototype._sFail = function(seq, code, status) {
	var s = this._s;
	if (s.seq !== seq) {
		return;
	}
	s.job = null;
	s.phase = "idle";
	s.error = String(code);
	s.status = status || 0;
	this._sUpdate();
};

JtZbrAi.prototype._sCancel = function() {
	var s = this._s;
	s.seq++;
	if (s.job) {
		this._api({ action: "cancel", job: s.job }, function() {});
	}
	s.job = null;
	s.phase = s.criteria ? "done" : "idle";
	this._sUpdate();
};

/* one page of results for the current criteria (no AI) */
JtZbrAi.prototype._sSearch = function(offset) {
	var s = this._s, me = this;
	var seq = ++s.seq;
	s.editing = null;
	s.bad = false;
	if (!s.criteria || JtAiSearchCore.isEmpty(s.criteria)) {
		s.phase = "done";
		s.page = null;
		this._sUpdate();
		return;
	}
	s.phase = "searching";
	s.error = null;
	s.status = 0;
	this._sUpdate();
	this._api(JtAiSearchCore.searchBody(s.criteria, offset, this._sTz()), function(status, d) {
		if (s.seq !== seq) {
			return;
		}
		s.phase = "done";
		if (status === 200 && d && d.results) {
			s.page = d;
			s.criteria = JtAiSearchCore.copy(d.criteria);
		} else {
			s.page = null;
			s.error = d && d.error ? d.error : (status ? "internal" : "network");
		}
		me._sUpdate();
	});
};

/* criteria changed by the user (chip edited, removed or added): search again */
JtZbrAi.prototype._sChange = function(c) {
	if (!c) {
		this._s.bad = true;
		return false;
	}
	this._s.criteria = c;
	this._sSearch(0);
	return true;
};

/* ---- rendering --------------------------------------------------------------------------------------------------- */

JtZbrAi.clear = function(e) {
	while (e.firstChild) {
		e.removeChild(e.firstChild);
	}
	return e;
};

JtZbrAi.prototype._sUpdate = function() {
	if (!this._sRoot) {
		return;
	}
	var s = this._s, busy = s.phase === "interpreting";
	this._sGo.disabled = busy;
	this._sStop.style.display = busy ? "" : "none";
	this._sRenderStatus();
	this._sRenderCriteria();
	this._sRenderInfo();
	this._sRenderList();
	this._sRenderFoot();
};

JtZbrAi.prototype._sRenderStatus = function() {
	var s = this._s, el = JtZbrAi.el, box = JtZbrAi.clear(this._sStatus), row;
	if (s.phase === "interpreting" || s.phase === "searching") {
		row = box.appendChild(el("div", "JtZbrAi-row"));
		row.appendChild(el("span", "JtZbrAi-spin"));
		row.appendChild(el("span", "JtZbrAi-hint", s.phase === "searching" ? this._t("s_searching")
			: (s.view && s.view.progress && s.view.progress !== "queued" ? this._stepText(s.view, "q") : this._t("s_interpreting"))));
		if (s.phase === "interpreting" && s.view && s.view.elapsed >= JtZbrAi.LONG_WAIT_S) {
			row.appendChild(el("span", "JtZbrAi-hint", this._t("stepWaitingLong")));
		}
	}
	if (s.error) {
		box.appendChild(el("div", "JtZbrAi-error", s.error === "admin_cancelled" ? this._t("cancelledByAdmin")
			: s.error === "text" ? this._t("e_text") : this._errorText({ error: s.error, status: s.status })));
		box.lastChild.setAttribute("role", "alert");
	}
	if (s.interp && s.interp.fallback) {
		var n = box.appendChild(el("div", "JtZbrAi-note", this._t("s_fallback") + " "));
		n.appendChild(document.createTextNode(this._t("s_fallbackWhy", { 0: this._errorText({ error: s.interp.fallback, status: s.interp.status }) })));
	}
};

JtZbrAi.prototype._sRenderCriteria = function() {
	var s = this._s, el = JtZbrAi.el, me = this, box = JtZbrAi.clear(this._sCrit);
	if (!s.criteria) {
		box.style.display = "none";
		return;
	}
	box.style.display = "";
	var head = box.appendChild(el("div", "JtZbrAiS-critHead"));
	head.appendChild(el("span", "JtZbrAi-h", this._t("s_criteria")));
	var open = head.appendChild(this._button("", this._t("s_btnOpenInMail"), this._t("s_btnOpenInMailTip"), function() { me._sOpenInMail(); }, "expand"));
	open.disabled = !(s.page && s.page.query);
	var chips = box.appendChild(el("div", "JtZbrAiS-chips"));
	var list = JtAiSearchCore.chips(s.criteria), i;
	for (i = 0; i < list.length; i++) {
		chips.appendChild(this._sChip(list[i]));
	}
	if (s.editing && s.editing.index < 0) {
		chips.appendChild(this._sEditor({ field: s.editing.field, index: -1, kind: JtAiSearchCore.kind(s.editing.field), value: "" }));
	}
	if (!list.length && !s.editing) {
		chips.appendChild(el("span", "JtZbrAi-muted", this._t("s_noCriteria")));
	}
	var add = JtAiSearchCore.addable(s.criteria);
	if (add.length && !s.editing) {
		var sel = chips.appendChild(document.createElement("select"));
		sel.className = "JtZbrAiS-add";
		sel.setAttribute("aria-label", this._t("s_add"));
		sel.appendChild(el("option", null, this._t("s_add"))).value = "";
		for (i = 0; i < add.length; i++) {
			sel.appendChild(el("option", null, this._t("s_f_" + add[i]))).value = add[i];
		}
		sel.onchange = function() {
			if (sel.value) {
				me._s.editing = { field: sel.value, index: -1 };
				me._sRenderCriteria();
			}
		};
	}
};

/* one criterion: its label (click to change) and a remove button */
JtZbrAi.prototype._sChip = function(chip) {
	var s = this._s, el = JtZbrAi.el, me = this;
	if (s.editing && s.editing.field === chip.field && s.editing.index === chip.index) {
		return this._sEditor(chip);
	}
	var c = el("span", "JtZbrAiS-chip JtZbrAiS-chip-" + chip.field);
	var label = c.appendChild(el("button", "JtZbrAiS-chipText", JtAiSearchCore.label(chip, function(k) { return me._t(k); })));
	label.type = "button";
	label.title = this._t("s_editTip");
	label.onclick = function() {
		me._s.editing = { field: chip.field, index: chip.index };
		me._sRenderCriteria();
	};
	var x = c.appendChild(el("button", "JtZbrAiS-chipX", "\u00d7"));
	x.type = "button";
	x.title = this._t("s_remove");
	x.setAttribute("aria-label", this._t("s_remove") + " " + label.textContent);
	x.onclick = function() {
		me._sChange(JtAiSearchCore.remove(me._s.criteria, chip.field, chip.index));
	};
	return c;
};

/* the editor of one criterion: a text or date field, or a list of fixed values */
JtZbrAi.prototype._sEditor = function(chip) {
	var el = JtZbrAi.el, me = this, box = el("span", "JtZbrAiS-chip JtZbrAiS-editing" + (this._s.bad ? " JtZbrAiS-bad" : ""));
	box.appendChild(el("span", "JtZbrAiS-editLabel", this._t("s_f_" + chip.field) + this._t("colon")));
	var opts = JtAiSearchCore.options(chip.field), input, i, done = false;
	var apply = function() {
		if (done) {
			return;
		}
		done = true;
		if (!me._sChange(JtAiSearchCore.set(me._s.criteria, chip.field, chip.index, input.value))) {
			done = false;
			box.className = "JtZbrAiS-chip JtZbrAiS-editing JtZbrAiS-bad";
		}
	};
	var cancel = function() {
		done = true;
		me._s.editing = null;
		me._s.bad = false;
		me._sRenderCriteria();
	};
	if (opts.length) {
		input = box.appendChild(document.createElement("select"));
		for (i = 0; i < opts.length; i++) {
			input.appendChild(el("option", null, JtAiSearchCore.optionLabel(chip.field, opts[i], function(k) { return me._t(k); }))).value = opts[i];
		}
		input.value = chip.value || opts[0];
		box.appendChild(this._button("JtZbrAi-btn-main", "OK", null, apply));
	} else {
		input = box.appendChild(document.createElement("input"));
		input.type = chip.kind === "date" ? "date" : "text";
		if (chip.kind !== "date") {
			input.maxLength = JtAiSearchCore.maxLen(chip.field);
		}
		input.value = chip.value || "";
		input.onblur = function() {
			window.setTimeout(function() {
				if (!done && input.value === (chip.value || "")) {
					cancel();
				} else if (!done) {
					apply();
				}
			}, 150);
		};
	}
	input.className = "JtZbrAiS-editInput";
	input.setAttribute("aria-label", this._t("s_f_" + chip.field));
	input.onkeydown = function(ev) {
		ev = ev || window.event;
		if (ev.keyCode === 13) {
			apply();
			return false;
		}
		if (ev.keyCode === 27) {
			cancel();
			return false;
		}
		return true;
	};
	var x = box.appendChild(el("button", "JtZbrAiS-chipX", "\u00d7"));
	x.type = "button";
	x.title = this._t("btnCancel");
	x.onmousedown = function() {
		done = true;   // before the field's blur
	};
	x.onclick = cancel;
	window.setTimeout(function() {
		try {
			input.focus();
		} catch (e) {
			// gone
		}
	}, 0);
	return box;
};

/* names found, the resolved dates, what the server changed */
JtZbrAi.prototype._sRenderInfo = function() {
	var s = this._s, el = JtZbrAi.el, box = JtZbrAi.clear(this._sInfo), p = s.page, i;
	if (!p) {
		return;
	}
	for (i = 0; p.names && i < p.names.length; i++) {
		if (p.names[i].addresses && p.names[i].addresses.length) {
			box.appendChild(el("div", "JtZbrAi-muted", this._t("s_names", { 0: p.names[i].name, 1: p.names[i].addresses.join(", ") })));
		}
	}
	if (p.dates && (p.dates.after || p.dates.before)) {
		box.appendChild(el("div", "JtZbrAi-muted", this._t("s_dates", { 0: p.dates.after || this._t("s_dateOpen"),
			1: p.dates.before || this._t("s_dateOpen"), 2: p.tz || "" })));
	}
	var keys = JtAiSearchCore.noteKeys((s.interp && s.interp.notes || []).concat(p.notes || []));
	for (i = 0; i < keys.length; i++) {
		box.appendChild(el("div", "JtZbrAi-hint", this._t(keys[i])));
	}
};

JtZbrAi.prototype._sRenderList = function() {
	var s = this._s, el = JtZbrAi.el, me = this, box = JtZbrAi.clear(this._sList), pager = JtZbrAi.clear(this._sPager), p = s.page, i;
	if (!p) {
		return;
	}
	if (!p.results.length) {
		box.appendChild(el("div", "JtZbrAiS-empty", this._t("s_noResults")));
	} else {
		var r = JtAiSearchCore.range(p);
		box.appendChild(el("div", "JtZbrAi-muted JtZbrAiS-count", this._t(p.more ? "s_resultsMore" : "s_results", { 0: r[0], 1: r[1] })));
		var table = box.appendChild(el("table", "JtZbrAiS-table"));
		var hr = table.appendChild(el("thead")).appendChild(el("tr"));
		hr.appendChild(el("th", "JtZbrAiS-cIcons"));
		hr.appendChild(el("th", "JtZbrAiS-cFrom", this._t("s_colFrom")));
		hr.appendChild(el("th", "JtZbrAiS-cSubject", this._t("s_colSubject")));
		hr.appendChild(el("th", "JtZbrAiS-cFolder", this._t("s_colFolder")));
		hr.appendChild(el("th", "JtZbrAiS-cDate", this._t("s_colDate")));
		var body = table.appendChild(el("tbody"));
		for (i = 0; i < p.results.length; i++) {
			body.appendChild(this._sRow(p.results[i]));
		}
	}
	if (p.capped) {
		box.appendChild(el("div", "JtZbrAi-hint", this._t("s_capped")));
	}
	if (JtAiSearchCore.canPrev(p) || JtAiSearchCore.canNext(p)) {
		var prev = pager.appendChild(this._button("", this._t("s_btnPrev"), null, function() { me._sSearch(Math.max(0, p.offset - JtAiSearchCore.PAGE)); }));
		prev.disabled = !JtAiSearchCore.canPrev(p);
		var next = pager.appendChild(this._button("", this._t("s_btnNext"), null, function() { me._sSearch(p.offset + JtAiSearchCore.PAGE); }));
		next.disabled = !JtAiSearchCore.canNext(p);
	}
};

JtZbrAi.prototype._sRow = function(m) {
	var el = JtZbrAi.el, me = this, tr = el("tr", "JtZbrAiS-row" + (m.unread ? " JtZbrAiS-unread" : ""));
	var id = JtAiSearchCore.itemId(m);
	var icons = tr.appendChild(el("td", "JtZbrAiS-cIcons"));
	if (m.unread) {
		icons.appendChild(el("span", "JtZbrAiS-dot")).title = this._t("s_unreadTip");
	}
	if (m.flagged) {
		icons.appendChild(el("span", "JtZbrAiS-flag", "\u2691")).title = this._t("s_flaggedTip");
	}
	if (m.attachment) {
		icons.appendChild(el("span", "JtZbrAiS-clip", "\ud83d\udcce")).title = this._t("s_attachTip");
	}
	var who = m.to ? this._t("s_toPrefix", { 0: m.to }) : (m.name || m.address || "");
	var from = tr.appendChild(el("td", "JtZbrAiS-cFrom", who));
	from.title = m.to ? m.to : (m.name ? m.name + " <" + m.address + ">" : m.address || "");
	var subj = tr.appendChild(el("td", "JtZbrAiS-cSubject"));
	subj.appendChild(el("span", "JtZbrAiS-subject", m.subject || this._t("histNoSubject")));
	if (m.snippet) {
		subj.appendChild(el("span", "JtZbrAiS-snippet", " - " + m.snippet));
	}
	tr.appendChild(el("td", "JtZbrAiS-cFolder", JtAiSearchCore.folderLabel(m, function(k) { return me._t(k); })));
	var date = tr.appendChild(el("td", "JtZbrAiS-cDate", JtAiSearchCore.shortDate(m.date)));
	date.title = JtAiSearchCore.fullDate(m.date);
	if (id) {
		tr.tabIndex = 0;
		tr.title = this._t("s_openTip");
		tr.onclick = function() {
			me._sOpen(id);
		};
		tr.onkeydown = function(ev) {
			ev = ev || window.event;
			if (ev.keyCode === 13) {
				me._sOpen(id);
				return false;
			}
			return true;
		};
	}
	return tr;
};

JtZbrAi.prototype._sRenderFoot = function() {
	var s = this._s, meta = JtZbrAi.clear(this._sFoot.firstChild), v = s.view || {}, r = s.interp;
	if (r && !r.fallback) {
		meta.appendChild(JtZbrAi.el("span", "JtZbrAi-muted", this._t("meta", { 0: r.model || v.model || "?", 1: r.seconds || v.elapsed || 0,
			2: (v.inTokens || 0) + (v.outTokens || 0) })));
		meta.appendChild(JtZbrAi.el("div", "JtZbrAi-muted", this._t("s_disclaimer")));
	}
};

/* ---- opening ----------------------------------------------------------------------------------------------------- */

/* a result: the message in Zimbra's own message view (its own tab in Mail) */
JtZbrAi.prototype._sOpen = function(id) {
	var me = this;
	try {
		AjxDispatcher.require(["MailCore", "Mail"]);
		var msg = new ZmMailMsg(id);
		msg.load({ callback: new AjxCallback(this, function() {
			try {
				AjxDispatcher.run("GetMsgController", msg.nId).show(msg, null, null, true, true);
			} catch (e) {
				me._sOpenByQuery("item:" + id);
			}
		}) });
	} catch (e) {
		this._sOpenByQuery("item:" + id);
	}
};

/* "Open in Mail": the query the server built, in the normal mail list */
JtZbrAi.prototype._sOpenInMail = function() {
	var p = this._s.page;
	if (p && p.query) {
		this._sOpenByQuery(p.query);
	}
};

JtZbrAi.prototype._sOpenByQuery = function(query) {
	try {
		appCtxt.getSearchController().search({ query: String(query), searchFor: ZmId.SEARCH_MAIL, userText: true });
	} catch (e) {
		// a convenience: the list here stays
	}
};
