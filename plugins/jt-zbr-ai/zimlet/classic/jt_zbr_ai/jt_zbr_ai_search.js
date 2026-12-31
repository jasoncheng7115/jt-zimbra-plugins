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
	this._s = { phase: "idle", text: "", inputText: null, job: null, view: null, interp: null, criteria: null, page: null, error: null,
		status: 0, editing: null, bad: false, seq: 0, sel: -1, first: false, relax: null,
		amount: null, base: null, baseSort: "", pending: false };
	this._sPrefs = JtAiSearchCore.prefs(this.getUserProperty ? this.getUserProperty("searchPrefs") : null);
	try {
		this._searchApp = this.createApp(this._t("s_tab"), "JtZbrAiS-tabIcon", this._t("s_tabTip"));
	} catch (e) {
		this._searchApp = null;
		return;
	}
	this._searchTabVisible(false);   // shown once the server says the feature is on for this user
	this._searchHideLeftNav();
	if (window.JtZbrTabs) { window.JtZbrTabs.start(); }   // tabs without room go into a menu (jt_tabs.js)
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
	var app = appCtxt.getApp(this._searchApp), el = JtZbrAi.el, me = this, s = this._s;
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
	// the sentence of the criteria shown stays in the field (also after the page is drawn again); what the user typed wins
	input.value = s.inputText !== null ? s.inputText : s.text || "";
	input.onkeydown = function(ev) {
		ev = ev || window.event;
		if (ev.keyCode === 13) {
			me._sAsk();
			return false;
		}
		return true;
	};
	input.oninput = function() {
		s.inputText = input.value;
	};
	this._sGo = ask.appendChild(this._button("JtZbrAi-btn-main", this._t("s_btnSearch"), null, function() { me._sAsk(); }, "ai"));
	this._sStop = ask.appendChild(this._button("", this._t("s_btnCancel"), null, function() { me._sCancel(); }, "cancel"));
	var help = this._sHelpBtn = ask.appendChild(this._button("JtZbrAiS-help", this._t("s_btnHelp"), this._t("s_helpTitle"), function() { me._sHelp(); }, "ImgHelp"));
	help.setAttribute("aria-label", this._t("s_btnHelp"));
	if (!this._sHostBar(ask)) {
		top.appendChild(ask);   // no toolbar row: the request field stays at the top of the page
	}
	this._sStatus = top.appendChild(el("div", "JtZbrAiS-status"));
	this._sCrit = top.appendChild(el("div", "JtZbrAiS-crit"));
	// 1.2.3: what the amount check found, with its buttons; the text is a live region, so it stays in the page
	this._sAmount = top.appendChild(el("div", "JtZbrAiS-amount"));
	this._sAmountSpin = this._sAmount.appendChild(el("span", "JtZbrAi-spin"));
	this._sAmountText = this._sAmount.appendChild(el("span", "JtZbrAiS-amountText"));
	this._sAmountText.setAttribute("role", "status");
	this._sAmountBtns = this._sAmount.appendChild(el("span", "JtZbrAiS-amountBtns"));
	this._sInfo = top.appendChild(el("div", "JtZbrAiS-info"));
	// 1.1.3: one toolbar row over the whole results area (list and pane): the count on the left, "Open the message" on
	// the right; the pane starts with the message itself
	this._sResBar = root.appendChild(el("div", "JtZbrAiS-resBar"));
	this._sCount = el("span", "JtZbrAi-muted JtZbrAiS-count");
	var main = this._sMain = root.appendChild(el("div", "JtZbrAiS-main"));
	var col = this._sCol = main.appendChild(el("div", "JtZbrAiS-listCol"));
	this._sNotice = col.appendChild(el("div", "JtZbrAiS-notice"));
	this._sDiag = col.appendChild(el("div", "JtZbrAiS-diag"));
	this._sList = col.appendChild(el("div", "JtZbrAiS-list"));
	this._sList.tabIndex = 0;
	this._sList.onkeydown = function(ev) {
		return me._sListKey(ev || window.event);
	};
	this._sPager = col.appendChild(el("div", "JtZbrAiS-pager"));
	var foot = this._sFoot = el("div", "JtZbrAiS-foot");
	this._sMeta = foot.appendChild(el("span", "JtZbrAi-muted JtZbrAiS-meta"));
	var src = foot.appendChild(el("a", "JtZbrAi-src", "AGPL-3.0"));
	src.href = JtZbrAi.SOURCE_URL;
	src.target = "_blank";
	src.rel = "noopener noreferrer";
	src.title = this._t("projectSite");
	this._sBuildPane(this._sPaneLocation());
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

JtZbrAi.prototype._sAsk = function(anyway) {
	var s = this._s, me = this;
	var text = anyway === true && s.text ? s.text : JtAiSearchCore.trim(this._sInput.value);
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
	s.inputText = null;
	s.error = null;
	s.status = 0;
	s.interp = null;
	s.page = null;
	s.criteria = null;
	s.editing = null;
	s.relax = null;
	s.hints = [];
	s.sigAll = false;
	s.companyText = false;
	s.companyCount = null;
	JtAiSearchCore.amountReset(s);
	if (anyway !== true) {
		s.sort = "dateDesc";   // 1.2.2: a new sentence starts newest first (this search only; the saved choice stays)
	}
	s.view = { progress: "queued", elapsed: 0 };
	s.sel = -1;
	this._sClearPane();   // 1.2.0: the message of the old result is no longer shown (and not marked as read)
	this._sUpdate();
	this._api(JtAiSearchCore.interpretBody(text, this._lang(), this._sTz(), anyway === true), function(status, data) {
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
		s.hints = JtAiSearchCore.hints(d.result.hints);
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
	if (!s.page) {
		s.sel = -1;
		this._sClearPane();
	}
	this._sUpdate();
};

/* one page of results for the current criteria (no AI) */
/* one page of results for the current criteria (no AI); first: the first search after the AI step; keepEdit: the search
   that follows an amount check (an editor the user opened meanwhile stays) */
JtZbrAi.prototype._sSearch = function(offset, first, keepSel, keepEdit) {
	var s = this._s, me = this, ids, body, sort = this._sSort();
	var seq = ++s.seq, selId = keepSel && s.page && s.sel >= 0 && s.page.results[s.sel] ? JtAiSearchCore.itemId(s.page.results[s.sel]) : null;
	if (!keepEdit) {
		s.editing = null;
		s.bad = false;
	}
	s.sel = -1;
	this._sClearPane();
	if (!s.criteria || JtAiSearchCore.isEmpty(s.criteria)) {
		s.phase = "done";
		s.page = null;
		this._sUpdate();
		return;
	}
	ids = JtAiSearchCore.searchIds(s);   // 1.2.3: the mails with a matching amount (their page, in any sort), else the criteria
	body = JtAiSearchCore.searchStart(s, offset, this._sTz(), sort, first, ids);
	this._sUpdate(keepEdit);
	this._sRequest(body, seq, 0, function(status, d) {
		if (s.seq === seq) {
			me._sSearched(JtAiSearchCore.searchDone(s, status, d, offset, sort, ids), selId, keepEdit);
		}
	});
};

/* 1.2.3: a request of the search page; asked again shortly while the mail server still ends the one before */
JtZbrAi.prototype._sRequest = function(body, seq, tries, cb) {
	var me = this;
	this._api(body, function(status, d) {
		var wait = JtAiSearchCore.retryAfter(status, tries);
		if (wait && me._s.seq === seq) {
			setTimeout(function() {
				if (me._s.seq === seq) {
					me._sRequest(body, seq, tries + 1, cb);
				}
			}, wait);
		} else {
			cb(status, d);
		}
	});
};

JtZbrAi.prototype._sSearched = function(next, selId, keepEdit) {
	var s = this._s, i;
	if (next === "scan") {
		this._sCheckAmounts();   // 1.2.3: page 1 is drawn after the check
		return;
	}
	this._sUpdate(keepEdit);
	for (i = 0; selId && s.page && i < s.page.results.length; i++) {
		if (JtAiSearchCore.itemId(s.page.results[i]) === selId && this._sPaneLoc !== "off") {
			this._sSelect(i);
		}
	}
};

/* 1.2.3: the server reads the amounts of the mails found (the newest 200, or the next 200); then the page to show */
JtZbrAi.prototype._sCheckAmounts = function() {
	var s = this._s, me = this, seq = ++s.seq;
	var body = JtAiSearchCore.amountStart(s, this._sTz());
	this._sUpdate();
	this._sRequest(body, seq, 0, function(status, d) {
		if (s.seq === seq) {
			me._sAmountNext(JtAiSearchCore.amountDone(s, status, d, me._sSort()), false);
		}
	});
};

/* what follows a check or a button of its line: another check, a search, or drawing the page that is loaded already */
JtZbrAi.prototype._sAmountNext = function(next, otherList) {
	if (next === "scan") {
		this._sCheckAmounts();
	} else if (next === "search") {
		this._sSearch(0, false, false, !otherList);
	} else if (next === "draw") {
		if (otherList) {
			this._s.sel = -1;
			this._sClearPane();
		}
		this._sUpdate(!otherList);
	}
};

JtZbrAi.prototype._sChange = function(c) {
	if (!c) {
		this._s.bad = true;
		return false;
	}
	this._s.criteria = c;
	this._s.relax = null;   // changed criteria: relaxed again when nothing is found
	JtAiSearchCore.amountReset(this._s);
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

JtZbrAi.prototype._sUpdate = function(keepEdit) {
	if (!this._sRoot) {
		return;
	}
	var s = this._s, busy = s.phase === "interpreting";
	this._sGo.disabled = busy;
	this._sStop.style.display = busy ? "" : "none";
	if (s.inputText === null && this._sInput.value !== (s.text || "") && document.activeElement !== this._sInput) {
		this._sInput.value = s.text || "";
	}
	this._sRenderStatus();
	if (!keepEdit || !s.editing) {   // 1.2.3: what the user types while the amounts are checked is not drawn over
		this._sRenderCriteria();
	}
	this._sRenderAmount();
	this._sRenderInfo();
	this._sRenderList();
	this._sRenderFoot();
	this._sSizeSoon();
};

JtZbrAi.prototype._sRenderStatus = function() {
	var s = this._s, el = JtZbrAi.el, box = JtZbrAi.clear(this._sStatus), row;
	if (s.phase === "interpreting" || (s.phase === "searching" && !s.pending)) {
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
	if (s.interp && s.interp.keywordSearch) {
		box.appendChild(el("div", "JtZbrAi-note JtZbrAiS-keywordNote", this._t("s_keywordSearchNote")));
	}
	if (s.interp && s.interp.keywordNone) {
		box.appendChild(el("div", "JtZbrAi-note JtZbrAiS-keywordNone", this._t("s_keywordNone")));
	}
	if (s.interp && s.interp.fallback) {
		var n = box.appendChild(el("div", "JtZbrAi-note", this._t("s_fallback") + " "));
		n.appendChild(document.createTextNode(this._t("s_fallbackWhy", { 0: this._errorText({ error: s.interp.fallback, status: s.interp.status }) })));
	}
};

JtZbrAi.prototype._sRenderCriteria = function() {
	var s = this._s, el = JtZbrAi.el, me = this, box = JtZbrAi.clear(this._sCrit), i;
	if (!s.criteria) {
		box.style.display = "none";
		return;
	}
	box.style.display = "";
	// 1.1.3: the title and its info icon start the chip row (no header row of their own)
	var chips = box.appendChild(el("div", "JtZbrAiS-chips"));
	var title = chips.appendChild(el("span", "JtZbrAiS-critTitle"));
	title.appendChild(el("span", "JtZbrAi-h", this._t("s_criteria")));
	var info = title.appendChild(el("span", "ImgInformation JtZbrAiS-infoIcon"));
	info.title = this._t("s_scope") + " " + this._t("s_disclaimer") + " " + this._t("s_andNote");
	info.setAttribute("aria-label", info.title);
	var list = JtAiSearchCore.chips(s.criteria);
	// 1.1.2: "Match all / Match any" with two or more content criteria; with any, the exclusions, dates and folder are
	// shown in a row of their own as always applied
	var groups = JtAiSearchCore.chipGroups(s.criteria), anyOf = JtAiSearchCore.anyOf(s.criteria);
	var always = chips, newField = s.editing && s.editing.index < 0 ? s.editing.field : null;
	var relaxed = s.page && s.page.relaxed && s.page.relaxed.length ? JtAiSearchCore.relaxedFields(s.page.relaxed) : [];
	if (JtAiSearchCore.showMatch(s.criteria)) {
		chips.appendChild(this._sMatch());
	}
	if (anyOf) {
		always = box.appendChild(el("div", "JtZbrAiS-chips JtZbrAiS-always"));
		var al = always.appendChild(el("span", "JtZbrAiS-alwaysLabel", this._t("s_always")));
		al.title = this._t("s_alwaysTip");
	}
	for (i = 0; i < groups.content.length; i++) {
		chips.appendChild(this._sChip(groups.content[i], JtAiSearchCore.has(relaxed, groups.content[i].field)));
	}
	if (newField && !(anyOf && JtAiSearchCore.isAlways(newField))) {
		chips.appendChild(this._sEditor({ field: newField, index: -1, kind: JtAiSearchCore.kind(newField), value: "" }));
	}
	for (i = 0; i < groups.always.length; i++) {
		always.appendChild(this._sChip(groups.always[i], false));
	}
	if (newField && anyOf && JtAiSearchCore.isAlways(newField)) {
		always.appendChild(this._sEditor({ field: newField, index: -1, kind: JtAiSearchCore.kind(newField), value: "" }));
	}
	if (anyOf && !groups.always.length && !(newField && JtAiSearchCore.isAlways(newField))) {
		always.appendChild(el("span", "JtZbrAi-muted", this._t("s_alwaysNone")));
	}
	if (!list.length && !s.editing) {
		chips.appendChild(el("span", "JtZbrAi-muted", this._t("s_noCriteria")));
	}
	if (JtAiSearchCore.addable(s.criteria).length && !s.editing) {
		var add = chips.appendChild(this._sMenuButton("JtZbrAiS-addPill", this._t("s_add"), null, function(b, kb) { me._sAddMenu(b, kb); }, "ImgPlus"));
		add.setAttribute("aria-label", this._t("s_add"));
	}
	this._sRenderSyntax(box);
};

/* 1.1.2: how the content criteria combine (all / any); kept only with the current search */
JtZbrAi.prototype._sMatch = function() {
	var me = this, c = this._s.criteria, cur = c.match === "any" ? "any" : "all";
	var b = this._sMenuButton("JtZbrAiS-match" + (cur === "any" ? " JtZbrAiS-matchAny" : ""), this._t("s_match_" + cur), this._t("s_matchTip"),
		function(btn, kb) {
			var items = [], i;
			for (i = 0; i < JtAiSearchCore.MATCH.length; i++) {
				items.push({ value: JtAiSearchCore.MATCH[i], label: me._t("s_match_" + JtAiSearchCore.MATCH[i]), radio: true,
					checked: JtAiSearchCore.MATCH[i] === cur });
			}
			me._sMenu(btn, items, function(v) {
				if (v !== cur) {
					me._s.editing = null;
					me._sChange(JtAiSearchCore.setMatch(me._s.criteria, v));
				}
			}, kb);
		}, "ImgListView");
	b.setAttribute("data-value", cur);
	b.setAttribute("aria-label", this._t("s_matchTip") + ": " + this._t("s_match_" + cur));
	b.disabled = JtAiSearchCore.busy(this._s);
	return b;
};

/* the exact query the server built and ran: text only, selectable, with Copy and a remembered open / closed state */
JtZbrAi.prototype._sRenderSyntax = function(box) {
	var s = this._s, el = JtZbrAi.el, me = this, q = s.page && s.page.query;
	if (!q) {
		return;
	}
	var open = this._sPrefs.syntax === "open";
	var wrap = box.appendChild(el("div", "JtZbrAiS-syntax"));
	var row = wrap.appendChild(el("div", "JtZbrAiS-syntaxHead"));
	var tog = row.appendChild(this._button("JtZbrAi-btn-quiet JtZbrAiS-syntaxToggle", this._t("s_syntax"), this._t(open ? "btnCollapse" : "btnExpand"),
		function() { me._sSetPref("syntax", open ? "closed" : "open"); me._sRenderCriteria(); me._sSizeSoon(); }, open ? "collapse" : "expand"));
	tog.setAttribute("aria-expanded", open ? "true" : "false");
	var copy = row.appendChild(this._button("JtZbrAiS-copy", this._t("btnCopy"), null, function() { me._sCopy(q, copy); }, "copy"));
	// 1.1.3: the addresses also searched for a name share this line
	var p = s.page, i, names = [];
	for (i = 0; p.names && i < p.names.length; i++) {
		if (p.names[i].addresses && p.names[i].addresses.length) {
			names.push(this._t("s_names", { 0: p.names[i].name, 1: p.names[i].addresses.join(", ") }));
		}
	}
	if (names.length) {
		row.appendChild(el("span", "JtZbrAiS-sep", "\u00b7")).setAttribute("aria-hidden", "true");
		row.appendChild(el("span", "JtZbrAi-muted JtZbrAiS-names", names.join("; "))).title = names.join("; ");
	}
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
JtZbrAi.prototype._sChip = function(chip, relaxed) {
	var s = this._s, el = JtZbrAi.el, me = this;
	if (s.editing && s.editing.field === chip.field && s.editing.index === chip.index) {
		return this._sEditor(chip);
	}
	var warn = JtAiSearchCore.chipHint(s.hints, chip), off = JtAiSearchCore.amountOff(s.criteria, chip);
	var c = el("span", "JtZbrAiS-chip JtZbrAiS-chip-" + chip.field + (JtAiSearchCore.isExclusion(chip.field) ? " JtZbrAiS-chip-exclude" : "")
		+ (relaxed ? " JtZbrAiS-chip-relaxed" : "") + (warn ? " JtZbrAiS-chip-warn" : "") + (off ? " JtZbrAiS-chip-off" : ""));
	if (warn) {
		c.appendChild(el("span", "ImgWarning JtZbrAi-zimg JtZbrAiS-warnIcon")).setAttribute("aria-hidden", "true");
	}
	var label = c.appendChild(el("button", "JtZbrAiS-chipText", JtAiSearchCore.label(chip, function(k) { return me._t(k); })));
	label.type = "button";
	if (off) {   // 1.2.3: the amount with "Match any"
		label.appendChild(el("span", "JtZbrAiS-chipOffNote", " " + this._t("s_amountOff")));
	}
	label.title = off ? this._t("s_amountOffTip") : warn ? this._t("s_hint_" + warn.code, { 0: warn.value }) : relaxed ? this._t("s_relaxedChip") : this._t("s_editTip");
	label.onclick = function() {
		if (chip.kind === "tri" || chip.kind === "folder" || chip.kind === "match") {
			me._sOptionsMenu(chip, label, false);
		} else if (chip.kind === "date") {
			me._sCalendar(chip, label);
		} else {
			me._s.editing = { field: chip.field, index: chip.index };
			me._sRenderCriteria();
		}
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
	if (chip.kind === "concept") {
		return this._sConceptEditor(chip);
	}
	var el = JtZbrAi.el, me = this, box = el("span", "JtZbrAiS-chip JtZbrAiS-editing" + (this._s.bad ? " JtZbrAiS-bad" : ""));
	box.appendChild(el("span", "JtZbrAiS-editLabel", this._t("s_f_" + chip.field) + this._t("colon")));
	var input, done = false, before = JtAiSearchCore.editText(chip);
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
	input = box.appendChild(document.createElement("input"));
	input.type = "text";
	if (chip.kind === "date") {
		input.placeholder = "yyyy-mm-dd";
		input.maxLength = 10;
	} else if (chip.kind === "amount") {
		input.placeholder = ">= 3000 EUR";
		input.title = this._t("s_amountEditTip");
		input.maxLength = JtAiSearchCore.MAX_TERM;
	} else {
		input.maxLength = JtAiSearchCore.maxLen(chip.field);
	}
	input.value = before;
	input.onblur = function() {
		window.setTimeout(function() {
			if (!done && input.value === before) {
				cancel();
			} else if (!done) {
				apply();
			}
		}, 150);
	};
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

/* 1.2.3: what the amount check found (numbers only) and its buttons */
JtZbrAi.prototype._sRenderAmount = function() {
	var me = this, box = JtZbrAi.clear(this._sAmountBtns), i, b;
	var line = JtAiSearchCore.amountLine(this._s, function(k) { return me._t(k); });
	var icons = { check: "ImgSearch", next: "ImgSearch", unclear: "ImgPlus", only: "ImgCheck", all: "ImgListView" };
	this._sAmount.style.display = line ? "" : "none";
	this._sAmountSpin.style.display = line && line.busy ? "" : "none";
	if (this._sAmountText.textContent !== (line ? line.text : "")) {
		this._sAmountText.textContent = line ? line.text : "";
	}
	for (i = 0; line && i < line.buttons.length; i++) {
		b = box.appendChild(this._button("JtZbrAiS-amount-" + line.buttons[i].id, line.buttons[i].label, null, this._sAmountClick(line.buttons[i].id),
			icons[line.buttons[i].id]));
		b.disabled = line.disabled;
	}
};

JtZbrAi.prototype._sAmountClick = function(id) {
	var me = this;
	return function() {
		me._sAmountNext(JtAiSearchCore.amountAction(me._s, id, me._sSort()), true);
	};
};

/* names found, the resolved dates, what the server changed */
JtZbrAi.prototype._sRenderInfo = function() {
	var s = this._s, el = JtZbrAi.el, me = this, box = JtZbrAi.clear(this._sInfo), p = s.page, i, hints = JtAiSearchCore.shownHints(s);
	if (!p) {
		return;
	}
	if (p.dates && (p.dates.after || p.dates.before)) {
		box.appendChild(el("div", "JtZbrAi-muted", this._t("s_dates", { 0: p.dates.after || this._t("s_dateOpen"),
			1: p.dates.before || this._t("s_dateOpen"), 2: p.tz || "" })));
	}
	for (i = 0; i < hints.length; i++) {   // 1.1.4: what the server corrected, per criterion
		var hl = box.appendChild(el("div", "JtZbrAi-hint JtZbrAiS-hintLine"));
		hl.appendChild(el("span", "ImgWarning JtZbrAi-zimg")).setAttribute("aria-hidden", "true");
		hl.appendChild(el("span", null, this._t("s_hint_" + hints[i].code, { 0: hints[i].value })));
		if (JtAiSearchCore.hintAction(hints[i]) === "sigInclude" && !s.sigAll) {   // 1.2.0
			hl.appendChild(this._button("JtZbrAiS-sigInclude", this._t("s_sigInclude"), this._t("s_sigIncludeTip"), function() {
				me._s.sigAll = true;
				me._s.hints = [];
				JtAiSearchCore.amountReset(me._s);
				me._sSearch(0);
			}, "ImgSearch"));
		}
		if (JtAiSearchCore.hintAction(hints[i]) === "companyText" && !s.companyText) {   // 1.2.2: on every page
			hl.appendChild(this._button("JtZbrAiS-companyText", s.companyCount ? this._t("s_companyText", { 0: hints[i].value,
				1: JtAiSearchCore.diagCount(s.companyCount, function(k, a) { return me._t(k, a); }) }) : this._t("s_companyTextNoCount", { 0: hints[i].value }),
				this._t("s_companyTextTip"), function() {
				me._s.companyText = true;
				me._s.hints = [];
				JtAiSearchCore.amountReset(me._s);
				me._sSearch(0);
			}, "ImgSearch"));
		}
	}
	var keys = JtAiSearchCore.noteKeys((s.interp && s.interp.notes || []).concat(p.notes || []));
	for (i = 0; i < keys.length; i++) {
		box.appendChild(el("div", "JtZbrAi-hint", this._t(keys[i])));
	}
};

JtZbrAi.prototype._sRenderList = function() {
	var s = this._s, el = JtZbrAi.el, me = this, box = JtZbrAi.clear(this._sList), pager = JtZbrAi.clear(this._sPager), p = JtAiSearchCore.listPage(s), i;
	var notice = JtZbrAi.clear(this._sNotice);
	this._sRows = [];
	notice.style.display = "none";
	this._sRenderDiag();
	this._sCount.textContent = "";
	this._sRenderResBar();
	if (!p) {
		if (s.phase === "done" && s.interp && s.interp.notSearch) {
			// 1.2.0: not a request to find mail: a friendly answer, no search
			notice.style.display = "";
			notice.className = "JtZbrAiS-notice JtZbrAiS-notSearch";
			notice.setAttribute("role", "status");
			notice.appendChild(el("span", "ImgInformation JtZbrAi-zimg")).setAttribute("aria-hidden", "true");
			notice.appendChild(el("span", "JtZbrAiS-noticeText", this._t("s_notSearch")));
			notice.appendChild(this._button("JtZbrAiS-anyway", this._t("s_searchAnyway"), this._t("s_searchAnywayTip"), function() {
				me._sAnyway();
			}, "ImgSearch"));
		}
		return;
	}
	// 1.1.2: a relaxed result says which steps were used, and offers the exact result; an exact empty result offers relaxing
	if (p.relaxed && p.relaxed.length) {
		notice.style.display = "";
		notice.className = "JtZbrAiS-notice JtZbrAiS-relaxNote";
		notice.setAttribute("role", "status");
		notice.appendChild(el("span", "ImgInformation JtZbrAi-zimg")).setAttribute("aria-hidden", "true");
		notice.appendChild(el("span", "JtZbrAiS-noticeText", JtAiSearchCore.relaxText(p.relaxed, function(k, a) { return me._t(k, a); })));
		notice.appendChild(this._button("JtZbrAiS-strict", this._t("s_btnStrict"), this._t("s_btnStrictTip"), function() { me._sSetRelax("none"); }, "ImgUndo"));
	} else if (p.baseline) {
		// 1.1.4: the AI's criteria found nothing; the plain keyword search (as typed into Zimbra's search box) did
		notice.style.display = "";
		notice.className = "JtZbrAiS-notice JtZbrAiS-relaxNote JtZbrAiS-baselineNote";
		notice.setAttribute("role", "status");
		notice.appendChild(el("span", "ImgInformation JtZbrAi-zimg")).setAttribute("aria-hidden", "true");
		notice.appendChild(el("span", "JtZbrAiS-noticeText", this._t("s_baselineNote")));
		notice.appendChild(this._button("JtZbrAiS-strict", this._t("s_btnStrict"), this._t("s_btnStrictTip"), function() { me._sSetRelax("none"); }, "ImgUndo"));
	} else if (s.relax === "none" && !p.results.length && p.relaxable) {
		notice.style.display = "";
		notice.className = "JtZbrAiS-notice JtZbrAiS-strictNote";
		notice.appendChild(el("span", "JtZbrAiS-noticeText", this._t("s_strictNote")));
		notice.appendChild(this._button("JtZbrAiS-relax", this._t("s_btnRelax"), null, function() { me._sSetRelax(null); }, "ImgSearch"));
	}
	if (!p.results.length) {
		box.appendChild(el("div", "JtZbrAiS-empty", this._t("s_noResults")));
	} else {
		var r = JtAiSearchCore.range(p);
		this._sCount.textContent = this._t(p.more ? "s_resultsMore" : "s_results", { 0: r[0], 1: r[1] });
		var table = box.appendChild(el("table", "JtZbrAiS-table"));
		var hr = table.appendChild(el("thead")).appendChild(el("tr"));
		hr.appendChild(el("th", "JtZbrAiS-cIcons"));
		hr.appendChild(this._sHead("JtZbrAiS-cFrom", this._t("s_colFrom"), "name"));
		hr.appendChild(this._sHead("JtZbrAiS-cSubject", this._t("s_colSubject"), "subj"));
		hr.appendChild(el("th", "JtZbrAiS-cFolder", this._t("s_colFolder")));
		hr.appendChild(this._sHead("JtZbrAiS-cDate", this._t("s_colDate"), "date"));
		var body = table.appendChild(el("tbody"));
		for (i = 0; i < p.results.length; i++) {
			this._sRows.push(body.appendChild(this._sRow(p.results[i], i)));
		}
	}
	if (p.capped) {
		box.appendChild(el("div", "JtZbrAi-hint", this._t("s_capped")));
	}
	if (JtAiSearchCore.canPrev(p) || JtAiSearchCore.canNext(p)) {
		var prev = pager.appendChild(this._button("", this._t("s_btnPrev"), null, function() { me._sSearch(Math.max(0, p.offset - JtAiSearchCore.PAGE)); },
			"ImgPreviousPage"));
		prev.disabled = !JtAiSearchCore.canPrev(p);
		var next = pager.appendChild(this._button("", this._t("s_btnNext"), null, function() { me._sSearch(p.offset + JtAiSearchCore.PAGE); },
			"ImgNextPage"));
		next.disabled = !JtAiSearchCore.canNext(p);
	}
	if (s.sel >= 0 && this._sRows[s.sel]) {
		this._sRows[s.sel].className += " JtZbrAiS-sel";
	}
	this._sUpdateOpen();
	if (this._sFocusHead && s.phase === "done") {
		var head = this._sList.querySelector("th[data-column='" + this._sFocusHead + "']");
		this._sFocusHead = null;
		if (head) {
			try {
				head.focus();
			} catch (e) {
				// not shown
			}
		}
	}
};

/*
 * 1.1.3: the results toolbar over list and pane: the count on the left; on the right "Mark as read when previewing" (with a
 * pane), View, Open in Mail and Open the message. Narrow: the buttons show their icon only (title and aria-label stay).
 */
JtZbrAi.prototype._sRenderResBar = function() {
	var s = this._s, el = JtZbrAi.el, me = this, bar = JtZbrAi.clear(this._sResBar);
	bar.style.display = JtAiSearchCore.listPage(s) ? "" : "none";
	bar.appendChild(this._sCount);
	bar.appendChild(el("span", "JtZbrAiS-grow"));
	if (this._sPaneLoc !== "off") {
		var lab = bar.appendChild(el("label", "JtZbrAiS-markRead"));
		var cb = lab.appendChild(document.createElement("input"));
		cb.type = "checkbox";
		cb.className = "JtZbrAiS-markReadBox";
		cb.checked = this._sMarkReadOn();
		cb.setAttribute("aria-label", this._t("s_markRead"));
		cb.onclick = function() {
			me._sSetPref("markRead", !!cb.checked);
		};
		lab.title = this._t("s_markRead");
		lab.appendChild(el("span", "JtZbrAiS-markReadText", this._t("s_markRead")));
	}
	var paneIcon = { bottom: "ImgSplitPane", right: "ImgSplitPaneVertical", off: "ImgSplitPaneOff" }[this._sPaneLoc];
	var viewLabel = typeof ZmMsg !== "undefined" && ZmMsg.view ? ZmMsg.view : this._t("s_view");
	var view = bar.appendChild(this._button("JtZbrAiS-view", viewLabel, this._t("s_viewTip"), function() { me._sViewMenu(view, false); }, paneIcon));
	view.setAttribute("aria-haspopup", "true");
	view.setAttribute("aria-label", viewLabel);
	view.onkeydown = function(ev) {
		ev = ev || window.event;
		if (ev.keyCode === 40) {
			me._sViewMenu(view, true);
			return false;
		}
		return true;
	};
	var openTip = this._t(JtAiSearchCore.openTipKey(s.page));   // 1.2.3: at most the newest 300 of the mails with a matching amount
	var open = bar.appendChild(this._button("JtZbrAiS-openInMail", this._t("s_btnOpenInMail"), openTip, function() { me._sOpenInMail(); },
		"ImgMailApp"));
	open.setAttribute("aria-label", this._t("s_btnOpenInMail"));
	this._sSetEnabled(open, JtAiSearchCore.hasResults(s.page) && !!JtAiSearchCore.openQuery(s.page), openTip, this._t("s_noResultsTip"));
	this._sOpenBtn = bar.appendChild(this._button("JtZbrAiS-openMsg", this._t("s_openTip"), this._t("s_openDblTip"), function() { me._sOpenSelected(); },
		"ImgOpenInNewWindow"));
	this._sOpenBtn.setAttribute("aria-label", this._t("s_openTip"));
	this._sUpdateOpen();
};

/* 1.1.4: nothing exact: which single criterion, left out, finds mail (buttons that leave it out; no AI) */
JtZbrAi.prototype._sRenderDiag = function() {
	var s = this._s, el = JtZbrAi.el, me = this, box = JtZbrAi.clear(this._sDiag), p = JtAiSearchCore.listPage(s);
	var list = p ? JtAiSearchCore.diagnosis(p.diagnosis) : [], i;
	box.style.display = list.length ? "" : "none";
	if (!list.length) {
		return;
	}
	box.appendChild(el("span", "JtZbrAiS-diagTitle", this._t("s_diagTitle")));
	var t = function(k, a) {
		return me._t(k, a);
	};
	for (i = 0; i < list.length; i++) {
		var label = JtAiSearchCore.diagLabel(s.criteria, list[i], t);
		if (!label) {
			continue;
		}
		box.appendChild(this._button("JtZbrAiS-diagBtn", this._t("s_diag", { 0: label, 1: JtAiSearchCore.diagCount(list[i], t) }), null,
			(function(d) {
				return function() {
					me._sChange(JtAiSearchCore.diagApply(me._s.criteria, d));
				};
			})(list[i]), "ImgSearch"));
	}
};

/* 1.2.0: "Search anyway": the sentence as plain keywords, searched at once (no second AI call), labelled as such */
JtZbrAi.prototype._sAnyway = function() {
	var s = this._s;
	s.interp = { keywordSearch: true, notes: [], hints: [] };
	s.hints = [];
	s.relax = null;
	JtAiSearchCore.amountReset(s);
	s.criteria = JtAiSearchCore.keywordCriteria(s.text);
	if (JtAiSearchCore.isEmpty(s.criteria)) {
		s.interp = { keywordNone: true, notes: [], hints: [] };   // nothing to search for: said so (no request)
		s.criteria = null;
		s.page = null;
		s.phase = "done";
		this._sUpdate();
		return;
	}
	this._sSearch(0, false);
};

/* "Open the message": the selected result (with or without the pane); greyed out with the reason otherwise */
JtZbrAi.prototype._sUpdateOpen = function() {
	var p = this._s.page, on = JtAiSearchCore.hasResults(p) && this._s.sel >= 0 && !!p.results[this._s.sel];
	if (this._sOpenBtn) {
		this._sSetEnabled(this._sOpenBtn, on, this._t("s_openDblTip"), this._t(JtAiSearchCore.hasResults(p) ? "s_openNoSel" : "s_noResultsTip"));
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
	var subj = tr.appendChild(el("td", "JtZbrAiS-cSubject")), found = JtAiSearchCore.amountOf(this._s.amount, id);
	if (found) {   // 1.2.3: the amount that matched
		subj.appendChild(el("span", "JtZbrAiS-amountTag", found)).title = this._t("s_amountTip");
	}
	subj.appendChild(el("span", "JtZbrAiS-subject", m.subject || this._t("histNoSubject")));
	if (m.snippet) {
		subj.appendChild(el("span", "JtZbrAiS-snippet", " - " + m.snippet));
	}
	tr.appendChild(el("td", "JtZbrAiS-cFolder", JtAiSearchCore.folderLabel(m, function(k) { return me._t(k); })));
	var today = this._s.page && this._s.page.today;
	var date = tr.appendChild(el("td", "JtZbrAiS-cDate", JtAiSearchCore.rowDate(m, today)));
	date.title = JtAiSearchCore.rowFullDate(m);
	if (id) {
		tr.title = this._t(this._sPaneLoc !== "off" ? "s_rowTip" : "s_rowTipOff");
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
	if (this._sPrefs && this._sPrefs.pane) {
		return this._sPrefs.pane;
	}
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
	if (this._sPaneLoc !== "off") {
		this._sPreview(p.results[index]);
	}
	this._sUpdateOpen();
};

/* up / down: the previous / next result in the pane; Enter: open it in Mail */
JtZbrAi.prototype._sListKey = function(ev) {
	var s = this._s, p = JtAiSearchCore.listPage(s), k = ev.keyCode;
	if (!JtAiSearchCore.hasResults(p) || (k !== 38 && k !== 40 && k !== 13)) {
		return true;
	}
	if (k === 13) {
		this._sOpenSelected();
	} else {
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
/* 1.2.2: the sort of the current search: the user's choice, back to Date (newest first) for each new sentence */
JtZbrAi.prototype._sSort = function() {
	return this._s && this._s.sort ? this._s.sort : this._sPrefs.sort;
};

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
		this._sCol.style.flex = "";
		return;
	}
	var pct = this._sPaneLoc === "bottom" ? this._sPrefs.sashBottom || 40 : this._sPrefs.sash || 50;
	this._sCol.style.flex = "0 0 " + pct + "%";
};

JtZbrAi.prototype._sSashDown = function(ev) {
	var me = this, main = this._sMain, right = this._sPaneLoc === "right", key = right ? "sash" : "sashBottom";
	var move = function(e) {
		e = e || window.event;
		var b = main.getBoundingClientRect();
		var pct = right ? (e.clientX - b.left) / b.width * 100 : (e.clientY - b.top) / b.height * 100;
		me._sPrefs[key] = Math.max(20, Math.min(80, Math.round(pct)));
		me._sApplySash();
		me._sSizePane();
		return false;
	};
	var up = function() {
		document.removeEventListener("mousemove", move, true);
		document.removeEventListener("mouseup", up, true);
		me._sSetPref(key, me._sPrefs[key]);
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

JtZbrAi.prototype._sBuildPane = function(loc) {
	var el = JtZbrAi.el, me = this, main = this._sMain;
	if (this._sSash && this._sSash.parentNode) {
		this._sSash.parentNode.removeChild(this._sSash);
	}
	if (this._sPane && this._sPane.parentNode) {
		this._sPane.parentNode.removeChild(this._sPane);
	}
	this._sSash = this._sPane = this._sPaneHost = this._sPaneEmpty = null;
	this._sPaneLoc = loc;
	main.className = "JtZbrAiS-main JtZbrAiS-main-" + loc;
	// the footer: under the list (right, off), at the bottom of the tab (bottom: not between list and pane)
	(loc === "bottom" ? this._sRoot : this._sCol).appendChild(this._sFoot);
	if (loc !== "off") {
		var sash = this._sSash = main.appendChild(el("div", "JtZbrAiS-sash"));
		sash.onmousedown = function(ev) {
			return me._sSashDown(ev || window.event);
		};
		var pane = this._sPane = main.appendChild(el("div", "JtZbrAiS-pane"));
		this._sPaneHost = pane.appendChild(el("div", "JtZbrAiS-paneHost"));
		this._sPaneEmpty = pane.appendChild(el("div", "JtZbrAi-muted JtZbrAiS-paneEmpty", this._t("s_paneEmpty")));
		if (this._sView && !this._sView.isDisposed()) {
			this._sView.reparentHtmlElement(this._sPaneHost);
		}
	} else {
		this._sCol.style.flex = "";
	}
	this._sApplySash();
	var p = this._s.page, sel = this._s.sel;
	if (loc !== "off" && p && sel >= 0 && p.results[sel]) {
		this._sPreview(p.results[sel]);
	}
	if (this._sRows) {
		for (var i = 0; i < this._sRows.length; i++) {
			this._sRows[i].title = this._t(loc !== "off" ? "s_rowTip" : "s_rowTipOff");
		}
	}
	this._sSizeSoon();
};

JtZbrAi.prototype._sViewMenu = function(btn, kb) {
	var me = this, cur = this._sPaneLoc, msg = function(key, own) {
		return typeof ZmMsg !== "undefined" && ZmMsg[key] ? ZmMsg[key] : me._t(own);
	};
	this._sMenu(btn, [
		{ value: "bottom", label: msg("readingPaneAtBottom", "s_paneBottom"), icon: "ImgSplitPane", radio: true, checked: cur === "bottom" },
		{ value: "right", label: msg("readingPaneOnRight", "s_paneRight"), icon: "ImgSplitPaneVertical", radio: true, checked: cur === "right" },
		{ value: "off", label: msg("readingPaneOff", "s_paneOff"), icon: "ImgSplitPaneOff", radio: true, checked: cur === "off" }
	], function(v) {
		if (v !== me._sPaneLoc) {
			me._sSetPref("pane", v);
			me._sBuildPane(v);
			me._sRenderResBar();
		}
	}, kb);
};

JtZbrAi.prototype._sMenu = function(anchor, items, onPick, kb) {
	var me = this, i, it, mi, menu;
	if (this._sOpenMenu && !this._sOpenMenu.isDisposed()) {
		this._sOpenMenu.popdown();
	}
	menu = this._sOpenMenu = new DwtMenu({ parent: appCtxt.getShell(), style: DwtMenu.DROPDOWN_STYLE, className: "ActionMenu JtZbrAiS-menu" });
	var pick = function(v) {
		return function() {
			window.setTimeout(function() {
				onPick(v);
			}, 0);
		};
	};
	for (i = 0; i < items.length; i++) {
		it = items[i];
		if (it.sep) {
			new DwtMenuItem({ parent: menu, style: DwtMenuItem.SEPARATOR_STYLE });
			continue;
		}
		mi = new DwtMenuItem({ parent: menu, style: it.radio ? DwtMenuItem.RADIO_STYLE : DwtMenuItem.IMAGE_STYLE, radioGroupId: it.radio ? 1 : undefined });
		mi.setText(it.label);
		if (it.icon) {
			mi.setImage(it.icon.replace(/^Img/, ""));   // Zimbra adds the Img prefix itself
		}
		if (it.radio) {
			mi.setChecked(!!it.checked, true);
		}
		mi.setData("jtValue", it.value);
		mi.getHtmlElement().setAttribute("data-value", String(it.value));
		mi.setEnabled(it.enabled !== false);
		mi.addSelectionListener(new AjxListener(null, pick(it.value)));
	}
	menu.addPopdownListener(new AjxListener(null, function() {
		anchor.setAttribute("aria-expanded", "false");
		window.setTimeout(function() {
			if (!menu.isDisposed()) {
				menu.dispose();
			}
			if (me._sOpenMenu === menu) {
				me._sOpenMenu = null;
			}
			try {
				if (anchor.offsetParent) {
					anchor.focus();
				}
			} catch (e) {
				// gone
			}
		}, 0);
	}));
	var r = anchor.getBoundingClientRect();
	anchor.setAttribute("aria-expanded", "true");
	menu.popup(0, Math.round(r.left), Math.round(r.bottom + 2), !!kb);
	return menu;
};

JtZbrAi.prototype._sMenuButton = function(cls, label, title, open, icon) {
	var el = JtZbrAi.el, b = el("button", "JtZbrAiS-pill " + cls);
	b.type = "button";
	if (icon) {
		b.appendChild(el("span", icon + " JtZbrAi-zimg")).setAttribute("aria-hidden", "true");
	}
	b.appendChild(el("span", "JtZbrAiS-pillText", label));
	b.appendChild(el("span", "ImgSelectPullDownArrow JtZbrAiS-pillArrow")).setAttribute("aria-hidden", "true");
	b.setAttribute("aria-haspopup", "true");
	b.setAttribute("aria-expanded", "false");
	if (title) {
		b.title = title;
	}
	b.onclick = function() {
		open(b, false);
	};
	b.onkeydown = function(ev) {
		ev = ev || window.event;
		if (ev.keyCode === 13 || ev.keyCode === 32 || ev.keyCode === 40) {
			open(b, true);
			if (ev.preventDefault) {
				ev.preventDefault();
			}
			return false;
		}
		return true;
	};
	return b;
};

JtZbrAi.prototype._sSetRelax = function(mode) {
	this._s.relax = mode;
	JtAiSearchCore.amountReset(this._s);
	this._sSearch(0);
};

JtZbrAi.prototype._sSetEnabled = function(btn, on, tip, offTip) {
	btn.disabled = !on;
	btn.setAttribute("aria-disabled", on ? "false" : "true");
	btn.title = on ? tip || "" : offTip || "";
	btn.className = btn.className.replace(/ JtZbrAiS-off/g, "") + (on ? "" : " JtZbrAiS-off");
};

JtZbrAi.prototype._sAddMenu = function(btn, kb) {
	var me = this, can = JtAiSearchCore.addable(this._s.criteria), items = [], g, i, f;
	var icons = { people: "ImgGroup", people_match: "ImgGroup", from: "ImgContact", to: "ImgContact", cc: "ImgContact", companies: "ImgGroup", subject_terms: "ImgMessage",
		body_terms: "ImgMessage", amount: "ImgJtZbrAiS-amountIcon", exclude_from: "ImgCancel", exclude_terms: "ImgCancel", after: "ImgDate", before: "ImgDate",
		has_attachment: "ImgAttachment", unread: "ImgUnreadMessage", flagged: "ImgFlagRed", folder: "ImgFolder" };
	for (g = 0; g < JtAiSearchCore.ADD_GROUPS.length; g++) {
		if (g) {
			items.push({ sep: true });
		}
		for (i = 0; i < JtAiSearchCore.ADD_GROUPS[g].length; i++) {
			f = JtAiSearchCore.ADD_GROUPS[g][i];
			if (f === "people_match" && !JtAiSearchCore.has(can, f)) {
				continue;   // only offered with two people
			}
			items.push({ value: f, label: this._t("s_f_" + f), icon: icons[f], enabled: JtAiSearchCore.has(can, f) });
		}
	}
	this._sMenu(btn, items, function(f) {
		me._sAddField(f, btn);
	}, kb);
};

JtZbrAi.prototype._sAddField = function(f, anchor) {
	var me = this, k = JtAiSearchCore.kind(f);
	if (k === "tri" || k === "folder" || k === "match") {
		this._sOptionsMenu({ field: f, index: -1, kind: k, value: "" }, anchor, false);
	} else if (k === "date") {
		this._sCalendar({ field: f, index: -1, kind: k, value: "" }, anchor);
	} else {
		this._s.editing = { field: f, index: -1 };
		this._sRenderCriteria();
	}
	return me;
};

JtZbrAi.prototype._sOptionsMenu = function(chip, anchor, kb) {
	var me = this, opts = JtAiSearchCore.options(chip.field), items = [], i;
	for (i = 0; i < opts.length; i++) {
		items.push({ value: opts[i], label: JtAiSearchCore.optionLabel(chip.field, opts[i], function(k) { return me._t(k); }), radio: true,
			checked: chip.value === opts[i] });
	}
	this._sMenu(anchor, items, function(v) {
		me._sChange(JtAiSearchCore.set(me._s.criteria, chip.field, chip.index, v));
	}, kb);
};

JtZbrAi.prototype._sCalendar = function(chip, anchor) {
	var me = this, menu, cal, d = null;
	try {
		if (this._sOpenMenu && !this._sOpenMenu.isDisposed()) {
			this._sOpenMenu.popdown();
		}
		menu = this._sOpenMenu = new DwtMenu({ parent: appCtxt.getShell(), style: DwtMenu.CALENDAR_PICKER_STYLE, className: "DwtCalendarMenu JtZbrAiS-calMenu" });
		cal = new DwtCalendar({ parent: menu });
		if (JtAiSearchCore.validDate(chip.value)) {
			var p = chip.value.split("-");
			d = new Date(+p[0], +p[1] - 1, +p[2]);
		}
		cal.setDate(d || new Date());
		cal.addSelectionListener(new AjxListener(null, function(ev) {
			var x = ev && ev.detail;
			if (!x || !x.getFullYear) {
				return;
			}
			var v = x.getFullYear() + "-" + (x.getMonth() < 9 ? "0" : "") + (x.getMonth() + 1) + "-" + (x.getDate() < 10 ? "0" : "") + x.getDate();
			menu.popdown();
			window.setTimeout(function() {
				me._sChange(JtAiSearchCore.set(me._s.criteria, chip.field, chip.index, v));
			}, 0);
		}));
		menu.addPopdownListener(new AjxListener(null, function() {
			window.setTimeout(function() {
				if (!menu.isDisposed()) {
					menu.dispose();
				}
				if (me._sOpenMenu === menu) {
					me._sOpenMenu = null;
				}
			}, 0);
		}));
		var r = anchor.getBoundingClientRect();
		menu.popup(0, Math.round(r.left), Math.round(r.bottom + 2));
	} catch (e) {
		// no calendar: the text field (yyyy-mm-dd); a half-made menu is thrown away
		try {
			if (menu && !menu.isDisposed()) {
				menu.dispose();
			}
		} catch (e2) {
			// gone
		}
		if (this._sOpenMenu === menu) {
			this._sOpenMenu = null;
		}
		this._s.editing = { field: chip.field, index: chip.index };
		this._sRenderCriteria();
	}
};

JtZbrAi.prototype._sConceptEditor = function(chip) {
	var el = JtZbrAi.el, me = this, s = this._s;
	if (!s.editWords || s.editWords.field !== chip.field || s.editWords.index !== chip.index) {
		s.editWords = { field: chip.field, index: chip.index, words: JtAiSearchCore.words(chip.value) };
	}
	var ew = s.editWords;
	var box = el("span", "JtZbrAiS-chip JtZbrAiS-editing JtZbrAiS-conceptEdit" + (s.bad ? " JtZbrAiS-bad" : ""));
	box.appendChild(el("span", "JtZbrAiS-editLabel", this._t("s_f_" + chip.field) + this._t("colon")));
	var redraw = function() {
		var nb = me._sConceptEditor(chip);
		if (box.parentNode) {
			box.parentNode.replaceChild(nb, box);
		}
	};
	var i;
	for (i = 0; i < ew.words.length; i++) {
		if (i) {
			box.appendChild(el("span", "JtZbrAiS-or", JtAiSearchCore.trim(this._t("s_or"))));
		}
		var tag = box.appendChild(el("span", "JtZbrAiS-word"));
		tag.appendChild(el("span", null, ew.words[i]));
		var wx = tag.appendChild(el("button", "JtZbrAiS-wordX", "\u00d7"));
		wx.type = "button";
		wx.title = this._t("s_wordRemove");
		wx.setAttribute("aria-label", this._t("s_wordRemove") + " " + ew.words[i]);
		wx.onclick = (function(k) {
			return function() {
				ew.words.splice(k, 1);
				redraw();
			};
		})(i);
	}
	var input = box.appendChild(document.createElement("input"));
	input.type = "text";
	input.className = "JtZbrAiS-editInput JtZbrAiS-wordInput";
	input.maxLength = JtAiSearchCore.MAX_TERM;
	input.placeholder = this._t("s_wordAdd");
	input.setAttribute("aria-label", this._t("s_wordAdd"));
	input.disabled = ew.words.length >= JtAiSearchCore.MAX_WORDS;
	var addWord = function() {
		var w = JtAiSearchCore.trim(input.value);
		if (w && ew.words.length < JtAiSearchCore.MAX_WORDS && !JtAiSearchCore.has(ew.words, w)) {
			ew.words.push(w);
		}
		input.value = "";
		redraw();
	};
	var apply = function() {
		var w = JtAiSearchCore.trim(input.value), words = ew.words.slice(0);
		if (w && !JtAiSearchCore.has(words, w) && words.length < JtAiSearchCore.MAX_WORDS) {
			words.push(w);
		}
		if (!words.length) {
			if (chip.index < 0) {
				cancel();
			} else {
				s.editWords = null;
				me._sChange(JtAiSearchCore.remove(s.criteria, chip.field, chip.index));
			}
			return;
		}
		s.editWords = null;
		if (!me._sChange(JtAiSearchCore.set(s.criteria, chip.field, chip.index, words))) {
			box.className += " JtZbrAiS-bad";
		}
	};
	var cancel = function() {
		s.editWords = null;
		s.editing = null;
		s.bad = false;
		me._sRenderCriteria();
	};
	input.onkeydown = function(ev) {
		ev = ev || window.event;
		if (ev.keyCode === 13) {
			if (JtAiSearchCore.trim(input.value)) {
				addWord();
			} else {
				apply();
			}
			return false;
		}
		if (ev.keyCode === 27) {
			cancel();
			return false;
		}
		return true;
	};
	box.appendChild(this._button("JtZbrAi-btn-main JtZbrAiS-ok", this._t("s_btnOk"), null, apply, "ImgCheck"));
	var x = box.appendChild(el("button", "JtZbrAiS-chipX", "\u00d7"));
	x.type = "button";
	x.title = this._t("btnCancel");
	x.onclick = cancel;
	window.setTimeout(function() {
		try {
			if (!input.disabled) {
				input.focus();
			}
		} catch (e) {
			// gone
		}
	}, 0);
	return box;
};

JtZbrAi.prototype._sHead = function(cls, label, column) {
	var el = JtZbrAi.el, me = this, cur = JtAiSearchCore.sortColumn(this._sSort()), on = cur[0] === column;
	// 1.1.3: the whole header cell is the target (as in Zimbra's mail list): click, or Enter / Space when focused
	var th = el("th", cls + " JtZbrAiS-sortable" + (on ? " JtZbrAiS-sorted" : ""));
	th.setAttribute("aria-sort", on ? (cur[1] === "asc" ? "ascending" : "descending") : "none");
	th.tabIndex = 0;
	th.title = this._t("s_sortTip");
	var b = th.appendChild(el("span", "JtZbrAiS-sortBtn"));
	b.appendChild(el("span", null, label));
	if (on) {
		b.appendChild(el("span", (cur[1] === "asc" ? "ImgColumnUpArrow" : "ImgColumnDownArrow") + " JtZbrAiS-sortArrow")).setAttribute("aria-hidden", "true");
	}
	var sort = function(kb) {
		me._s.sort = JtAiSearchCore.sortFor(me._sSort(), column);
		me._sSetPref("sort", me._s.sort);
		me._sFocusHead = kb ? column : null;   // the keyboard stays on this column's header after the list is drawn again
		me._sSearch(0, false, true);
	};
	th.onclick = function() {
		sort(false);
	};
	th.onkeydown = function(ev) {
		ev = ev || window.event;
		if (ev.keyCode === 13 || ev.keyCode === 32) {
			if (ev.stopPropagation) {
				ev.stopPropagation();   // not also the list's Enter (open the message)
			}
			ev.cancelBubble = true;
			if (ev.preventDefault) {
				ev.preventDefault();
			}
			sort(true);
			return false;
		}
		return true;
	};
	th.setAttribute("data-column", column);
	return th;
};

JtZbrAi.prototype._sHelp = function() {
	var me = this, el = JtZbrAi.el, d = this._sHelpDlg, i;
	if (!d || d.isDisposed()) {
		d = this._sHelpDlg = new DwtDialog({ parent: appCtxt.getShell(), title: this._t("s_helpTitle"), standardButtons: [DwtDialog.OK_BUTTON],
			id: Dwt.getNextId("JtZbrAiS_help_") });
		d.getButton(DwtDialog.OK_BUTTON).setText(this._t("s_close"));
		var cid = Dwt.getNextId("JtZbrAiS_helpBody_");
		d.setContent("<div id='" + cid + "' class='JtZbrAiS-help'></div>");
		var body = document.getElementById(cid);
		for (i = 1; i <= 5; i++) {
			body.appendChild(el("p", "JtZbrAiS-helpP", this._t("s_help" + i)));
		}
		body.appendChild(el("div", "JtZbrAiS-helpH", this._t("s_helpExamples")));
		var ul = body.appendChild(el("ul", "JtZbrAiS-helpEx"));
		for (i = 1; i <= 10; i++) {
			var b = ul.appendChild(el("li")).appendChild(el("button", "JtZbrAiS-exBtn", this._t("s_ex" + i)));
			b.type = "button";
			b.onclick = (function(text) {
				return function() {
					me._sInput.value = text;
					me._s.inputText = null;
					d.popdown();
					me._sAsk();
				};
			})(this._t("s_ex" + i));
		}
		d.addPopdownListener(new AjxListener(null, function() {
			window.setTimeout(function() {
				try {
					me._sInput.focus();
				} catch (e) {
					// gone
				}
			}, 0);
		}));
		d.getHtmlElement().onkeydown = function(ev) {
			ev = ev || window.event;
			if (ev.keyCode === 27) {
				d.popdown();
				return false;
			}
			return true;
		};
	}
	d.popup();
	window.setTimeout(function() {
		try {
			var first = d.getHtmlElement().querySelector(".JtZbrAiS-exBtn");
			if (first) {
				first.focus();
			}
		} catch (e) {
			// no focus
		}
	}, 50);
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
	if (JtAiSearchCore.hasResults(p) && JtAiSearchCore.openQuery(p)) {
		this._sOpenByQuery(JtAiSearchCore.openQuery(p), this._sSort());
	}
};

JtZbrAi.prototype._sOpenByQuery = function(query, sort) {
	try {
		var params = { query: String(query), searchFor: ZmId.SEARCH_MAIL, userText: true };
		if (sort && JtAiSearchCore.has(JtAiSearchCore.SORTS, sort)) {
			params.sortBy = sort;   // Zimbra's own sort names
		}
		appCtxt.getSearchController().search(params);
	} catch (e) {
		// a convenience: the list here stays
	}
};
