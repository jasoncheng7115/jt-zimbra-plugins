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
		status: 0, editing: null, bad: false, seq: 0, sel: -1, first: false };
	this._sPrefs = JtAiSearchCore.prefs(this.getUserProperty ? this.getUserProperty("searchPrefs") : null);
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
/* the list and the reading pane need the room: Zimbra's left column is hidden for this tab (the toolbar row holds our
   request field, see _sHostBar) */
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
	this._sSizeSoon();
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
	var top = root.appendChild(el("div", "JtZbrAiS-top"));
	var ask = el("div", "JtZbrAiS-ask JtZbrAiS-bar");
	var brand = ask.appendChild(el("span", "JtZbrAi-brand JtZbrAiS-brand"));
	brand.appendChild(el("span", "JtZbrAiS-tabIcon"));
	brand.appendChild(el("span", null, this._t("s_title")));
	brand.title = this._t("s_intro");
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
	if (!this._sHostBar(ask)) {
		top.appendChild(ask);   // no toolbar row: the request field stays at the top of the page
	}
	this._sStatus = top.appendChild(el("div", "JtZbrAiS-status"));
	this._sCrit = top.appendChild(el("div", "JtZbrAiS-crit"));
	this._sInfo = top.appendChild(el("div", "JtZbrAiS-info"));
	var main = this._sMain = root.appendChild(el("div", "JtZbrAiS-main"));
	var col = this._sCol = main.appendChild(el("div", "JtZbrAiS-listCol"));
	this._sList = col.appendChild(el("div", "JtZbrAiS-list"));
	this._sList.tabIndex = 0;
	this._sList.onkeydown = function(ev) {
		return me._sListKey(ev || window.event);
	};
	this._sPager = col.appendChild(el("div", "JtZbrAiS-pager"));
	var foot = this._sFoot = col.appendChild(el("div", "JtZbrAiS-foot"));
	this._sMeta = foot.appendChild(el("span", "JtZbrAi-muted JtZbrAiS-meta"));
	var src = foot.appendChild(el("a", "JtZbrAi-src", "AGPL-3.0"));
	src.href = JtZbrAi.SOURCE_URL;
	src.target = "_blank";
	src.rel = "noopener noreferrer";
	src.title = this._t("projectSite");
	this._sPaneLoc = this._sPaneLocation();
	if (this._sPaneLoc !== "off") {
		main.className = "JtZbrAiS-main JtZbrAiS-main-" + this._sPaneLoc;
		var sash = this._sSash = main.appendChild(el("div", "JtZbrAiS-sash"));
		sash.onmousedown = function(ev) {
			return me._sSashDown(ev || window.event);
		};
		var pane = this._sPane = main.appendChild(el("div", "JtZbrAiS-pane"));
		var bar = pane.appendChild(el("div", "JtZbrAiS-paneBar"));
		this._sPaneOpen = bar.appendChild(this._button("", this._t("s_openTip"), this._t("s_openDblTip"), function() { me._sOpenSelected(); }));
		this._sPaneOpen.style.display = "none";
		this._sPaneHost = pane.appendChild(el("div", "JtZbrAiS-paneHost"));
		this._sPaneEmpty = pane.appendChild(el("div", "JtZbrAi-muted JtZbrAiS-paneEmpty", this._t("s_paneEmpty")));
		this._sApplySash();
	}
	if (!JtZbrAi._sResizeHooked && window.addEventListener) {
		JtZbrAi._sResizeHooked = true;
		window.addEventListener("resize", function() {
			me._sSizeSoon();
		});
	}
	this._sUpdate();
};

/*
 * The request field goes into Zimbra's own toolbar row of this tab (the app's toolbar), as the Kanban zimlet does with
 * its toolbar: no empty row is left between the app tabs and the page. Zimbra sizes and shows that row with the tab.
 */
JtZbrAi.prototype._sHostBar = function(bar) {
	try {
		var ctlr = appCtxt.getApp(this._searchApp).getController();
		var tb = ctlr.getToolbar && ctlr.getToolbar();
		var host = tb && tb.getHtmlElement && tb.getHtmlElement();
		if (!host) {
			return false;
		}
		host.appendChild(bar);
		bar.className += " JtZbrAiS-hosted";
		return true;
	} catch (e) {
		return false;
	}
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
		this._sSearch(0, true);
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
/* one page of results for the current criteria (no AI); first: the first search after the AI step */
JtZbrAi.prototype._sSearch = function(offset, first) {
	var s = this._s, me = this;
	var seq = ++s.seq;
	s.editing = null;
	s.bad = false;
	s.sel = -1;
	this._sClearPane();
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
	this._api(JtAiSearchCore.searchBody(s.criteria, offset, this._sTz(), first), function(status, d) {
		me._sSearched(seq, status, d);
	});
};

JtZbrAi.prototype._sSearched = function(seq, status, d) {
	var s = this._s;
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
	this._sUpdate();
};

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
	this._sSizeSoon();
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
	var info = head.appendChild(el("span", "ImgInformation JtZbrAiS-infoIcon"));
	info.title = this._t("s_scope") + " " + this._t("s_disclaimer") + " " + this._t("s_andNote");
	info.setAttribute("aria-label", info.title);
	head.appendChild(el("span", "JtZbrAiS-grow"));
	if (this._sPaneLoc !== "off") {
		var lab = head.appendChild(el("label", "JtZbrAiS-markRead"));
		var cb = lab.appendChild(document.createElement("input"));
		cb.type = "checkbox";
		cb.className = "JtZbrAiS-markReadBox";
		cb.checked = this._sMarkReadOn();
		cb.onclick = function() {
			me._sSetPref("markRead", !!cb.checked);
		};
		lab.appendChild(el("span", null, this._t("s_markRead")));
	}
	var open = head.appendChild(this._button("", this._t("s_btnOpenInMail"), this._t("s_btnOpenInMailTip"), function() { me._sOpenInMail(); }));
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
		var wrap = chips.appendChild(el("span", "JtZbrAiS-addWrap"));
		var sel = wrap.appendChild(document.createElement("select"));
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
	this._sRenderSyntax(box);
};

/* the exact query the server built and ran: text only, selectable, with Copy and a remembered open / closed state */
JtZbrAi.prototype._sRenderSyntax = function(box) {
	var s = this._s, el = JtZbrAi.el, me = this, q = s.page && s.page.query;
	if (!q) {
		return;
	}
	var open = this._sPrefs.syntax !== "closed";
	var wrap = box.appendChild(el("div", "JtZbrAiS-syntax"));
	var row = wrap.appendChild(el("div", "JtZbrAiS-syntaxHead"));
	var tog = row.appendChild(this._button("JtZbrAi-btn-quiet JtZbrAiS-syntaxToggle", this._t("s_syntax"), this._t(open ? "btnCollapse" : "btnExpand"),
		function() { me._sSetPref("syntax", open ? "closed" : "open"); me._sRenderCriteria(); me._sSizeSoon(); }, open ? "collapse" : "expand"));
	tog.setAttribute("aria-expanded", open ? "true" : "false");
	var copy = row.appendChild(this._button("JtZbrAiS-copy", this._t("btnCopy"), null, function() { me._sCopy(q, copy); }, "copy"));
	if (open) {
		wrap.appendChild(el("div", "JtZbrAiS-syntaxText", q));
	}
};

JtZbrAi.prototype._sCopy = function(text, btn) {
	var me = this, done = function() {
		btn.lastChild.textContent = me._t("copied");
		window.setTimeout(function() {
			btn.lastChild.textContent = me._t("btnCopy");
		}, 1500);
	};
	try {
		if (navigator.clipboard && navigator.clipboard.writeText) {
			navigator.clipboard.writeText(text).then(done, function() { me._sCopyOld(text, done); });
			return;
		}
	} catch (e) {
		// the older way below
	}
	this._sCopyOld(text, done);
};

JtZbrAi.prototype._sCopyOld = function(text, done) {
	var ta = document.createElement("textarea");
	ta.value = text;
	ta.style.position = "fixed";
	ta.style.left = "-1000px";
	document.body.appendChild(ta);
	ta.select();
	try {
		if (document.execCommand("copy")) {
			done();
		}
	} catch (e) {
		// not copied
	}
	document.body.removeChild(ta);
};

/* one criterion: its label (click to change) and a remove button; exclusions in red */
JtZbrAi.prototype._sChip = function(chip) {
	var s = this._s, el = JtZbrAi.el, me = this;
	if (s.editing && s.editing.field === chip.field && s.editing.index === chip.index) {
		return this._sEditor(chip);
	}
	var c = el("span", "JtZbrAiS-chip JtZbrAiS-chip-" + chip.field + (JtAiSearchCore.isExclusion(chip.field) ? " JtZbrAiS-chip-exclude" : ""));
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
	this._sRows = [];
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
			this._sRows.push(body.appendChild(this._sRow(p.results[i], i)));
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
	if (s.sel >= 0 && this._sRows[s.sel]) {
		this._sRows[s.sel].className += " JtZbrAiS-sel";
	}
};

JtZbrAi.prototype._sRow = function(m, index) {
	var el = JtZbrAi.el, me = this, tr = el("tr", "JtZbrAiS-row" + (m.unread ? " JtZbrAiS-unread" : ""));
	var id = JtAiSearchCore.itemId(m);
	var icons = tr.appendChild(el("td", "JtZbrAiS-cIcons"));
	var ic = icons.appendChild(el("span", "JtZbrAiS-ico " + (m.unread ? "ImgMsgUnread" : "JtZbrAiS-noIco")));
	if (m.unread) {
		ic.title = this._t("s_unreadTip");
		ic.setAttribute("aria-label", ic.title);
	}
	if (m.flagged) {
		var fl = icons.appendChild(el("span", "JtZbrAiS-ico ImgFlagRed"));
		fl.title = this._t("s_flaggedTip");
		fl.setAttribute("aria-label", fl.title);
	}
	if (m.attachment) {
		var at = icons.appendChild(el("span", "JtZbrAiS-ico ImgAttachment"));
		at.title = this._t("s_attachTip");
		at.setAttribute("aria-label", at.title);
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
	var today = this._s.page && this._s.page.today;
	var date = tr.appendChild(el("td", "JtZbrAiS-cDate", JtAiSearchCore.rowDate(m, today)));
	date.title = JtAiSearchCore.rowFullDate(m);
	if (id) {
		tr.title = this._t(this._sPaneLoc !== "off" ? "s_rowTip" : "s_openTip");
		tr.onclick = function() {
			me._sClickRow(index);
		};
		tr.ondblclick = function() {
			me._sOpen(id);
		};
	}
	return tr;
};

/* one footer bar under the list: model and time (tokens in the tooltip) on the left, the source link on the right */
JtZbrAi.prototype._sRenderFoot = function() {
	var s = this._s, meta = JtZbrAi.clear(this._sMeta), v = s.view || {}, r = s.interp;
	this._sFoot.style.display = s.page || s.criteria ? "" : "none";
	if (r && !r.fallback) {
		meta.textContent = this._t("s_metaShort", { 0: r.model || v.model || "?", 1: r.seconds || v.elapsed || 0 });
		meta.title = this._t("meta", { 0: r.model || v.model || "?", 1: r.seconds || v.elapsed || 0, 2: (v.inTokens || 0) + (v.outTokens || 0) });
	} else {
		meta.title = "";
	}
};

/* ---- reading pane: Zimbra's own message view (its HTML cleaning, image blocking, attachments) ----------------- */

/* the user's reading pane preference: "right", "bottom" or "off" */
JtZbrAi.prototype._sPaneLocation = function() {
	var v = "";
	try {
		v = String(appCtxt.get(ZmSetting.READING_PANE_LOCATION) || "");
	} catch (e) {
		v = "";
	}
	return v === "bottom" || v === "off" ? v : "right";
};

JtZbrAi.prototype._sClickRow = function(index) {
	var p = this._s.page, m = p && p.results[index], id = m && JtAiSearchCore.itemId(m);
	if (!id) {
		return;
	}
	if (this._sPaneLoc === "off") {
		this._sOpen(id);
		return;
	}
	this._sSelect(index);
	try {
		this._sList.focus();
	} catch (e) {
		// not shown
	}
};

JtZbrAi.prototype._sSelect = function(index) {
	var s = this._s, p = s.page, i;
	if (!p || index < 0 || index >= p.results.length) {
		return;
	}
	s.sel = index;
	for (i = 0; i < this._sRows.length; i++) {
		this._sRows[i].className = this._sRows[i].className.replace(/ JtZbrAiS-sel/g, "") + (i === index ? " JtZbrAiS-sel" : "");
	}
	if (this._sRows[index] && this._sRows[index].scrollIntoView) {
		var r = this._sRows[index].getBoundingClientRect(), b = this._sList.getBoundingClientRect();
		if (r.top < b.top + 30 || r.bottom > b.bottom) {
			this._sRows[index].scrollIntoView(false);
		}
	}
	this._sPreview(p.results[index]);
};

/* up / down: the previous / next result in the pane; Enter: open it in Mail */
JtZbrAi.prototype._sListKey = function(ev) {
	var s = this._s, p = s.page, k = ev.keyCode;
	if (!p || !p.results.length || (k !== 38 && k !== 40 && k !== 13)) {
		return true;
	}
	if (k === 13) {
		this._sOpenSelected();
	} else if (this._sPaneLoc !== "off") {
		this._sSelect(Math.max(0, Math.min(p.results.length - 1, s.sel < 0 ? 0 : s.sel + (k === 40 ? 1 : -1))));
	}
	if (ev.stopPropagation) {
		ev.stopPropagation();
	}
	if (ev.preventDefault) {
		ev.preventDefault();
	}
	return false;
};

JtZbrAi.prototype._sOpenSelected = function() {
	var p = this._s.page, m = p && p.results[this._s.sel], id = m && JtAiSearchCore.itemId(m);
	if (id) {
		this._sOpen(id);
	}
};

/* the message view, made once and moved into the pane */
JtZbrAi.prototype._sPaneView = function() {
	if (this._sView && !this._sView.isDisposed()) {
		return this._sView;
	}
	AjxDispatcher.require(["MailCore", "Mail"]);
	var ctlr = AjxDispatcher.run("GetMsgController", "jtzbraisearch");
	JtZbrAi.hookReadReceipt(ctlr);
	var v = new ZmMailMsgView({ parent: appCtxt.getShell(), posStyle: Dwt.ABSOLUTE_STYLE, mode: ZmId.VIEW_MSG, controller: ctlr,
		id: Dwt.getNextId("JtZbrAiS_msg_") });
	v.reparentHtmlElement(this._sPaneHost);
	this._sView = v;
	this._sSizePane();
	return v;
};

/*
 * Read receipts: Zimbra's message view asks its controller to send (or ask about) a read receipt as soon as it shows a
 * message. In the preview that happens only when we really mark the message read (_sMarkedRead), as in Mail.
 */
JtZbrAi.hookReadReceipt = function(ctlr) {
	if (!ctlr || ctlr._jtZbrAiReceipt || typeof ctlr.sendReadReceipt !== "function") {
		return;
	}
	ctlr._jtZbrAiReceipt = ctlr.sendReadReceipt;
	ctlr.sendReadReceipt = JtZbrAi.previewReceipt;
};

JtZbrAi.previewReceipt = function(msg) {
	if (msg && msg._jtZbrAiRead) {
		return this._jtZbrAiReceipt.apply(this, arguments);
	}
	return undefined;
};

/* loads the message without marking it read (markRead false); marking read is ours, see _sMarkLater */
JtZbrAi.prototype._sPreview = function(m) {
	var id = JtAiSearchCore.itemId(m);
	if (!id || !this._sPaneHost) {
		return;
	}
	var seq = this._sPaneSeq = (this._sPaneSeq || 0) + 1;
	window.clearTimeout(this._sMarkTimer);
	this._sPaneEmpty.style.display = "none";
	this._sPaneOpen.style.display = "";
	try {
		var view = this._sPaneView();
		var msg = new ZmMailMsg(id, new ZmMailList(ZmItem.MSG));   // a list: Zimbra's read-receipt flagging needs one
		msg.list.add(msg);
		msg.load({ markRead: false, getHtml: appCtxt.get(ZmSetting.VIEW_AS_HTML),
			callback: new AjxCallback(this, this._sPreviewLoaded, [msg, m, seq, view]),
			errorCallback: new AjxCallback(this, this._sPreviewFailed, [seq]) });
	} catch (e) {
		this._sPreviewFailed(seq);
	}
};

JtZbrAi.prototype._sPreviewLoaded = function(msg, m, seq, view) {
	if (seq !== this._sPaneSeq) {
		return;
	}
	this._sPaneMsg = msg;
	view.set(msg, true);
	this._sSizePane();
	if (m.unread && this._sMarkReadOn()) {
		this._sMarkLater(m, seq);
	}
};

JtZbrAi.prototype._sPreviewFailed = function(seq) {
	if (seq === this._sPaneSeq && this._sPaneEmpty) {
		this._sPaneEmpty.style.display = "";
		this._sPaneEmpty.textContent = this._t("e_message_not_found");
	}
	return true;
};

JtZbrAi.prototype._sClearPane = function() {
	this._sPaneSeq = (this._sPaneSeq || 0) + 1;
	window.clearTimeout(this._sMarkTimer);
	if (this._sView && !this._sView.isDisposed()) {
		try {
			this._sView.reset();
		} catch (e) {
			// empty already
		}
	}
	if (this._sPaneEmpty) {
		this._sPaneEmpty.style.display = "";
		this._sPaneEmpty.textContent = this._t("s_paneEmpty");
		this._sPaneOpen.style.display = "none";
	}
};

/* ---- mark as read when previewing: the user's choice (zimlet property), else Zimbra's mail preference ----------- */

JtZbrAi.prototype._sMarkReadOn = function() {
	if (this._sPrefs.markRead === true || this._sPrefs.markRead === false) {
		return this._sPrefs.markRead;
	}
	return JtAiSearchCore.markReadDefault(appCtxt.get(ZmSetting.MARK_MSG_READ)).on;
};

JtZbrAi.prototype._sMarkLater = function(m, seq) {
	var me = this, d = JtAiSearchCore.markReadDefault(appCtxt.get(ZmSetting.MARK_MSG_READ));
	window.clearTimeout(this._sMarkTimer);
	this._sMarkTimer = window.setTimeout(function() {
		if (seq === me._sPaneSeq && me._sMarkReadOn()) {
			me._sMarkRead(m);
		}
	}, d.on ? d.delay : 0);
};

JtZbrAi.prototype._sMarkRead = function(m) {
	var id = JtAiSearchCore.itemId(m);
	if (!id) {
		return;
	}
	appCtxt.getRequestMgr().sendRequest({ jsonObj: { MsgActionRequest: { _jsns: "urn:zimbraMail", action: { op: "read", id: id } } },
		asyncMode: true, callback: new AjxCallback(this, this._sMarkedRead, [m]) });
};

JtZbrAi.prototype._sMarkedRead = function(m) {
	var p = this._s.page, i, msg = this._sPaneMsg;
	m.unread = false;
	if (msg && String(msg.id) === JtAiSearchCore.itemId(m) && this._sView && this._sView._controller) {
		msg._jtZbrAiRead = true;   // now read: a read receipt is handled as in Mail (sent, asked or not, per the preference)
		try {
			this._sView._controller.sendReadReceipt(msg);
		} catch (e) {
			// no receipt
		}
	}
	for (i = 0; p && i < p.results.length; i++) {
		if (p.results[i] === m && this._sRows[i]) {
			this._sRows[i].className = this._sRows[i].className.replace(/ JtZbrAiS-unread/g, "");
			var ic = this._sRows[i].firstChild.firstChild;
			if (ic) {
				ic.className = "JtZbrAiS-ico JtZbrAiS-noIco";
				ic.title = "";
				ic.removeAttribute("aria-label");
			}
		}
	}
};

/* the per-user settings: zimlet user property "searchPrefs" (JSON), saved on the server */
JtZbrAi.prototype._sSetPref = function(key, value) {
	this._sPrefs[key] = value;
	try {
		this.setUserProperty("searchPrefs", JSON.stringify(this._sPrefs), true);
	} catch (e) {
		// kept for this session
	}
};

/* ---- sizes: list and pane share the tab; the splitter between them is draggable ------------------------------ */

JtZbrAi.prototype._sApplySash = function() {
	if (!this._sPane) {
		return;
	}
	var pct = this._sPrefs.sash || 50;
	this._sCol.style.flex = "0 0 " + pct + "%";
};

JtZbrAi.prototype._sSashDown = function(ev) {
	var me = this, main = this._sMain, right = this._sPaneLoc === "right";
	var move = function(e) {
		e = e || window.event;
		var b = main.getBoundingClientRect();
		var pct = right ? (e.clientX - b.left) / b.width * 100 : (e.clientY - b.top) / b.height * 100;
		me._sPrefs.sash = Math.max(20, Math.min(80, Math.round(pct)));
		me._sApplySash();
		me._sSizePane();
		return false;
	};
	var up = function() {
		document.removeEventListener("mousemove", move, true);
		document.removeEventListener("mouseup", up, true);
		me._sSetPref("sash", me._sPrefs.sash);
	};
	document.addEventListener("mousemove", move, true);
	document.addEventListener("mouseup", up, true);
	if (ev.preventDefault) {
		ev.preventDefault();
	}
	return false;
};

JtZbrAi.prototype._sSizeSoon = function() {
	var me = this;
	window.clearTimeout(this._sSizeTimer);
	this._sSizeTimer = window.setTimeout(function() {
		me._sSizePane();
	}, 50);
};

JtZbrAi.prototype._sSizePane = function() {
	if (!this._sView || this._sView.isDisposed() || !this._sPaneHost) {
		return;
	}
	var w = this._sPaneHost.clientWidth, h = this._sPaneHost.clientHeight;
	if (w > 0 && h > 0) {
		this._sView.setBounds(0, 0, w, h);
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
