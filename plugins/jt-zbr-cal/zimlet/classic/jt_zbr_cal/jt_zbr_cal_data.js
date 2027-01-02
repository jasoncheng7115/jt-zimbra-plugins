/* jt-zbr-cal: SOAP, loading, change notifications, opening Zimbra's own editors */

/* send(requestName, body, callback): callback(err, response) with the inner response object */
JtCalUi.prototype._send = function(name, body, cb) {
	var jsonObj = {}, done = false, respName = name.replace(/Request$/, "Response"), finish;
	if (!body._jsns) {
		body._jsns = name === "GetShareInfoRequest" ? "urn:zimbraAccount" : (name === "BatchRequest" ? "urn:zimbra" : "urn:zimbraMail");
	}
	jsonObj[name] = body;
	finish = function(err, resp) {
		if (!done) {
			done = true;
			cb(err, resp);
		}
	};
	try {
		appCtxt.getAppController().sendRequest({ jsonObj: jsonObj, asyncMode: true, noBusyOverlay: true,
			callback: new AjxCallback(this, function(result) {
				var r;
				try {
					r = result.getResponse();
				} catch (ex) {
					finish({ code: ex.code || "service.FAILURE", message: ex.msg || String(ex) });
					return;
				}
				finish(null, r && r[respName] !== undefined ? r[respName] : r);
			}),
			errorCallback: new AjxCallback(this, function(ex) {
				var code = ex && ex.code || "service.FAILURE";
				if (code === ZmCsfeException.SVC_AUTH_EXPIRED || code === ZmCsfeException.SVC_AUTH_REQUIRED) {
					return false;   // let Zimbra show its own sign-in prompt
				}
				finish({ code: code, message: ex && ex.msg || "" });
				return true;
			})
		});
	} catch (e) {
		finish({ code: "service.FAILURE", message: String(e && e.message || e) });
	}
};

JtCalUi.prototype._api = function() {
	var me = this;
	if (!this._taskApi) {
		this._taskApi = new JtCalTasks.Api(function(name, body, cb) { me._send(name, body, cb); }, { tzOffset: JtCalUi.tzOffset });
	}
	return this._taskApi;
};

/* reload everything: calendars, appointments, tasks */
JtCalUi.prototype.refresh = function() {
	var me = this, seq;
	if (!this._root) { return; }
	this._stale = false;
	this._today = JtCalUi.today();
	seq = this._folderSeq = (this._folderSeq || 0) + 1;
	this._setStatus(this._ready ? "" : this._m("loading"));
	this._send("GetFolderRequest", { view: "appointment", tr: 1 }, function(err, resp) {
		if (seq !== me._folderSeq) { return; }
		if (err) {
			me._notLoaded(err);
			return;
		}
		me._cals = JtCal.calendars(resp);
		me._calsLoaded = true;
		me._range = null;
		me._load();
	});
	this._loadTasks();
};

JtCalUi.prototype._failed = function(err) {
	this._setStatus(this._f("loadFailed", { why: this._errText(err) }), true);
};

/* without the appointments the days look free: say it on the page, next to a button to try again */
JtCalUi.prototype._notLoaded = function(err) {
	this._setStatus("");
	this._loadErr = this._f("loadFailed", { why: this._errText(err) });
	this._show(true);
};

/* appointments of the days needed (some days around the day view, so going back and forth is quick) */
JtCalUi.prototype._load = function() {
	var s = this._span(), me = this, on = [], keys = {}, i, seq, pad;
	if (!this._calsLoaded) { return; }
	this._loadMarks();
	if (this._range && s.from >= this._range.from && s.to <= this._range.to) {
		this._seq++;   // the answer for days that were left again must not replace these
		if (this._errAway) { this._errAway = false; this._loadErr = ""; }
		return;
	}
	pad = this._prefs.view === "list" || this._prefs.view === "month" ? 0 : 7;
	s = { from: s.from - pad, to: s.to + pad };
	for (i = 0; i < this._cals.length; i++) {
		keys[this._cals[i].key] = this._cals[i];
		if (this._calOn(this._cals[i]) && !this._cals[i].broken) { on.push('inid:"' + this._cals[i].id + '"'); }
	}
	seq = ++this._seq;   // an answer that comes late must not replace a newer one
	if (!on.length) {
		this._loaded(s, []);
		return;
	}
	this._send("SearchRequest", { types: "appointment", sortBy: "none", limit: 500, offset: 0, query: { _content: on.join(" OR ") },
		calExpandInstStart: JtCal.startMs(s.from) - 86400000, calExpandInstEnd: JtCal.startMs(s.to + 1) + 86400000 }, function(err, resp) {
		if (seq !== me._seq) { return; }
		if (err) {
			me._errAway = true;   // no longer of interest when the user goes back to days that are loaded
			me._notLoaded(err);
			return;
		}
		me._loadMore(seq, s, resp, [], keys);
	});
};

/* Zimbra answers with all appointments at once; follow "more" all the same, up to a limit */
JtCalUi.prototype._loadMore = function(seq, s, resp, hits, keys) {
	var got = JtCal.list(resp && resp.appt), me = this;
	hits = hits.concat(got);
	if (resp && resp.more && got.length && hits.length < 20000) {
		this._send("SearchRequest", { types: "appointment", sortBy: "none", limit: 500, offset: hits.length, query: { _content: this._lastQuery(keys) },
			calExpandInstStart: JtCal.startMs(s.from) - 86400000, calExpandInstEnd: JtCal.startMs(s.to + 1) + 86400000 }, function(err, r2) {
			if (seq !== me._seq) { return; }
			if (err) {
				me._errAway = true;
				me._notLoaded(err);
				return;
			}
			me._loadMore(seq, s, r2, hits, keys);
		});
		return;
	}
	this._loaded(s, JtCal.events({ appt: hits }, keys));
};

JtCalUi.prototype._lastQuery = function(keys) {
	var on = [], k;
	for (k in keys) {
		if (JtCal.has(keys, k) && this._calOn(keys[k]) && !keys[k].broken) { on.push('inid:"' + keys[k].id + '"'); }
	}
	return on.join(" OR ");
};

JtCalUi.prototype._loaded = function(range, events) {
	var first = !this._ready;
	this._events = events;
	this._range = this._have = range;
	this._loadErr = "";
	this._errAway = false;
	this._ready = true;
	this._loadedAt = new Date().getTime();
	this._loads = (this._loads || 0) + 1;
	this._setStatus("");
	if (first) { this._scrollNow = true; }
	this._show(!this._scrollNow);
};

/* days with appointments for the small months; also tells which calendars cannot be read */
JtCalUi.prototype._loadMarks = function() {
	var a = JtCal.dayOf(this._mon.y, this._mon.m, 1), n = JtCal.addMonths(this._mon, this._prefs.months), b = JtCal.dayOf(n.y, n.m, 1), folders = [], i, seq, me = this, body, tz;
	for (i = 0; i < this._cals.length; i++) {
		if (this._calOn(this._cals[i]) && !this._cals[i].broken) { folders.push({ id: this._cals[i].id }); }
	}
	seq = this._markSeq = (this._markSeq || 0) + 1;
	if (!folders.length) {
		this._marks = {};
		this._calErr = {};
		return;
	}
	body = { s: JtCal.startMs(a), e: JtCal.startMs(b), folder: folders };
	tz = this._browserTz();
	if (tz) { body.tz = [tz]; }
	this._send("GetMiniCalRequest", body, function(err, resp) {
		var dates, errs, k;
		if (seq !== me._markSeq || err) { return; }
		dates = JtCal.list(resp && resp.date);
		errs = JtCal.list(resp && resp.error);
		me._marks = {};
		me._calErr = {};
		for (k = 0; k < dates.length; k++) { me._marks[String(dates[k]._content || dates[k])] = true; }
		for (k = 0; k < errs.length; k++) { me._calErr[String(errs[k].id)] = true; }
		me._show(true);
	});
};

/* the browser's time zone, in which the days are shown; without it the server uses the account's */
JtCalUi.prototype._browserTz = function() {
	var id;
	try {
		id = AjxTimezone.getServerId(AjxTimezone.DEFAULT);
		return id ? { id: id, stdoff: AjxTimezone.getRule(AjxTimezone.DEFAULT).standard.offset } : null;
	} catch (e) {
		return null;
	}
};

/* names of the calendars that are switched on but cannot be read */
JtCalUi.prototype._unread = function() {
	var out = [], i, c;
	for (i = 0; i < this._cals.length; i++) {
		c = this._cals[i];
		if (this._calOn(c) && (c.broken || JtCal.has(this._calErr, c.id))) { out.push(this._calName(c)); }
	}
	return out;
};

/* Zimbra's own localized name for its system folders (third argument: without HTML markup) */
JtCalUi.prototype._calName = function(c) {
	var f = null;
	try {
		f = appCtxt.getById(c.id);
		if (f && f.getName) { return f.getName(false, null, true) || c.name; }
	} catch (e) {
		// use the server's name
	}
	return c.name;
};

/* ---------- tasks ---------- */

JtCalUi.prototype._loadTasks = function() {
	var me = this, seq = this._taskSeq = (this._taskSeq || 0) + 1;
	this._api().load({ doneDays: 14 }, JtCal.ymd(this._today), function(err, data) {
		if (seq !== me._taskSeq) { return; }
		if (err) {
			me._failed(err);
			return;
		}
		me._tasks = { columns: data.columns || [], cards: data.cards || [], doneCards: data.doneCards || [] };
		me._tasksLoaded = true;
		me._show(true);
	});
};

JtCalUi.prototype._list = function(id) {
	return JtCalTasks.columnOf(this._tasks.columns, { folderId: id });
};

/* tasks shown: open ones, and recently completed ones when the user wants them */
JtCalUi.prototype._shownTasks = function(done) {
	var me = this;
	if (!this._prefs.tasks) { return []; }
	return JtCal.visibleTasks(done ? this._tasks.doneCards : this._tasks.cards, function(id) { return me._listOn(id); }, this._words);
};

JtCalUi.prototype._replaceCard = function(card) {
	var a = this._tasks, i, lists = [a.cards, a.doneCards], k;
	for (k = 0; k < 2; k++) {
		for (i = lists[k].length - 1; i >= 0; i--) {
			if (lists[k][i].id === card.id) { lists[k].splice(i, 1); }
		}
	}
	(card.status === "COMP" ? a.doneCards : a.cards).push(card);
};

/* change a task; the row is locked meanwhile. done(newCard) */
JtCalUi.prototype._saveTask = function(card, changes, done) {
	var me = this;
	this._busy = this._busy || {};
	if (this._busy[card.id]) { return; }
	this._busy[card.id] = true;
	this._show(true);
	this._api().save(card, changes, function(err, nc) {
		delete me._busy[card.id];
		if (err) {
			me._toast(me._errText(err), { error: true });
			me._loadTasks();   // show the task as it is on the server
			me._show(true);
			return;
		}
		me._taskSeq++;         // a load that started before the change must not bring the old state back
		me._replaceCard(nc);
		me._show(true);
		if (done) { done(nc); }
	});
};

JtCalUi.prototype._toggleTask = function(card) {
	var me = this, was = card.status, pct = card.percent;
	if (was === "COMP") {
		this._saveTask(card, { status: "NEED" });
		return;
	}
	this._saveTask(card, { status: "COMP" }, function(nc) {
		me._toast(me._f("taskDone", { name: card.subject }), { label: me._m("undo"), action: function() {
			me._saveTask(nc, pct > 0 && pct < 100 ? { status: was, percent: pct } : { status: was });
		} });
	});
};

/* ---------- Zimbra's own editors ---------- */

JtCalUi.prototype._withCalendar = function(fn) {
	var me = this;
	AjxDispatcher.require(["MailCore", "CalendarCore", "Calendar", "CalendarAppt"], false, new AjxCallback(this, function() {
		try {
			fn(AjxDispatcher.run("GetCalController"));
			me._stale = true;   // reload when this tab is shown again
		} catch (e) {
			me._toast(me._m("errOpen"), { error: true });
		}
	}));
};

/* Zimbra asks "this one or the series" itself, and opens what cannot be changed read-only */
JtCalUi.prototype._openAppt = function(ev) {
	this._withCalendar(function(ctlr) {
		ctlr._showAppointmentDetails(ZmAppt.createFromDom(ev.hit, { list: new ZmApptList() }, ev.inst, true));
	});
};

JtCalUi.prototype._newAppt = function() {
	var p = JtCal.parts(this._day), now = new Date(), min = 9 * 60;
	if (this._day === JtCalUi.today()) { min = Math.min(23 * 60, Math.ceil((now.getHours() * 60 + now.getMinutes() + 1) / 30) * 30); }
	this._withCalendar(function(ctlr) {
		ctlr.newAppointment(null, null, null, new Date(p.y, p.m - 1, p.d, 0, min));
	});
};

JtCalUi.prototype._openTask = function(card) {
	var me = this, col = this._list(card.folderId);
	AjxDispatcher.require(["MailCore", "CalendarCore", "Calendar", "TasksCore", "Tasks"], false, new AjxCallback(this, function() {
		var task;
		try {
			task = ZmTask.createFromDom({ id: card.id, invId: card.invId, l: col ? col.id : card.folderId, name: card.subject, status: card.status,
				percentComplete: card.percent, recur: card.recur }, { list: null }, {});
			AjxDispatcher.run("GetTaskListController")._editTask(task);
			me._stale = true;
		} catch (e) {
			me._toast(me._m("errOpen"), { error: true });
		}
	}));
};

/* ---------- keeping up to date ---------- */

/* see which notifications concern this tab: wrap the request manager's handler (the zimlet hook only gets the name) */
JtCalUi.prototype._hookNotify = function() {
	var rm = appCtxt.getRequestMgr && appCtxt.getRequestMgr(), orig;
	if (!rm || typeof rm._notifyHandler !== "function" || rm._jtCalHooked) { return; }
	rm._jtCalHooked = true;
	orig = rm._notifyHandler;
	rm._notifyHandler = function(notify) {
		try {
			if (JtCalUi.instance && JtCalUi.instance._concerns(notify)) { JtCalUi.instance._changed(); }
		} catch (e) {
			// never break Zimbra's own handling
		}
		return orig.apply(this, arguments);
	};
	this._notifyHooked = true;
};

JtCalUi.prototype._concerns = function(notify) {
	var kinds = notify ? [notify.created, notify.modified] : [], k, i, f, ids, known;
	for (k = 0; k < kinds.length; k++) {
		if (!kinds[k]) { continue; }
		if (JtCal.list(kinds[k].appt).length || JtCal.list(kinds[k].task).length) { return true; }
		f = JtCal.list(kinds[k].folder).concat(JtCal.list(kinds[k].link));
		known = this._knownIds();
		for (i = 0; i < f.length; i++) {
			if (f[i] && (f[i].view === "appointment" || f[i].view === "task" || JtCal.has(known, String(f[i].id)))) { return true; }
		}
	}
	if (notify && notify.deleted && notify.deleted.id) {
		ids = String(notify.deleted.id).split(",");
		known = this._knownIds();
		for (i = 0; i < ids.length; i++) {
			if (JtCal.has(known, ids[i])) { return true; }
		}
	}
	return false;
};

JtCalUi.prototype._knownIds = function() {
	var out = {}, i, lists = [this._cals, this._events, this._tasks.columns, this._tasks.cards, this._tasks.doneCards], k;
	for (k = 0; k < lists.length; k++) {
		for (i = 0; i < lists[k].length; i++) { out[String(lists[k][i].id)] = true; }
	}
	return out;
};

JtCalUi.prototype._changed = function() {
	if (!this._root) { return; }
	if (!this._active) {
		this._stale = true;
		return;
	}
	// a burst gives one reload, and reloads keep a distance
	if (!this._reloadTimer) { this._schedule(Math.max(1000, 3000 - (new Date().getTime() - (this._loadedAt || 0)))); }
};

JtCalUi.prototype._schedule = function(ms) {
	var me = this;
	window.clearTimeout(this._reloadTimer);
	this._reloadTimer = window.setTimeout(function() {
		me._reloadTimer = null;
		if (me._active) { me.refresh(); } else { me._stale = true; }
	}, ms);
};

/* Zimbra's own refresh button */
JtCalUi.prototype.runAppFunction = function(funcName) {
	if (funcName === "runRefresh" && this._root && this._active) { this.refresh(); }
};

/*
 * While the tab is shown: move the time line, fetch pending notifications, and reload now and then for shared
 * calendars. Paused while the browser tab is hidden or nobody uses it, so an unattended page does not keep the
 * session alive.
 */
JtCalUi.prototype._startTimers = function() {
	var me = this;
	this._stopTimers();
	this._watchInput();
	this._lastInput = new Date().getTime();
	this._noopTimer = window.setInterval(function() { me._tick(); }, JtCalUi.NOOP_MS);
};

JtCalUi.prototype._stopTimers = function() {
	window.clearInterval(this._noopTimer);
	this._noopTimer = null;
};

JtCalUi.prototype._watchInput = function() {
	var me = this, seen;
	if (this._inputHooked) { return; }
	this._inputHooked = true;
	seen = function() {
		var now = new Date().getTime(), idle = now - me._lastInput > JtCalUi.IDLE_MS;
		me._lastInput = now;
		if (idle && me._active && !document.hidden) { me._tick(); }   // back after a break: catch up at once
	};
	document.addEventListener("mousemove", seen, true);
	document.addEventListener("keydown", seen, true);
	document.addEventListener("visibilitychange", function() {
		if (!document.hidden && me._active) {
			me._lastInput = new Date().getTime();
			me._tick();
		}
	}, false);
};

JtCalUi.prototype._tick = function() {
	var now = new Date().getTime(), ctlr = appCtxt.getAppController(), min = Math.floor(now / 60000);
	if (!this._active || document.hidden) { return; }
	this._checkDay();
	if (min !== this._shownMin && !this._editing) { this._show(true); }   // not while a date is being typed
	if (now - this._lastInput > JtCalUi.IDLE_MS) { return; }
	if (now - (this._loadedAt || 0) > JtCalUi.RELOAD_MS) {
		this.refresh();
		return;
	}
	if (ctlr && typeof ctlr.sendNoOp === "function" && !ctlr._pollInstantNotifications) {
		try {
			ctlr.sendNoOp();
		} catch (e) {
			// next time
		}
	}
};
