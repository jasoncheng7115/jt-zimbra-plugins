/*
 * jt-zbr-cal core: appointments and tasks as plain data for the views. Global: JtCal.
 *
 * Plain ES3 without DOM access and without UI texts (Zimbra compiles zimlet scripts with an old JavaScript parser).
 * One flat namespace on purpose, no large closure: Zimbra's zimlet compressor gives variables the same name when too
 * many names are in scope.
 *
 * Times are shown in the browser's time zone, as Zimbra's own calendar does. A day is a "day number": the days since
 * 1970-01-01 of the calendar date (no time zone in it).
 */
var JtCal = {};

JtCal.DAY_MS = 86400000;
JtCal.MIN_MS = 60000;
JtCal.TRASH_ID = "3";
JtCal.GAP_MIN = 15;            // minutes: shorter gaps are not shown

JtCal.isArray = function(x) {
	return Object.prototype.toString.call(x) === "[object Array]";
};

JtCal.list = function(x) {
	return x === null || x === undefined ? [] : (JtCal.isArray(x) ? x : [x]);
};

JtCal.has = function(o, k) {
	return Object.prototype.hasOwnProperty.call(o, k);
};

JtCal.pad = function(n) {
	return (n < 10 ? "0" : "") + n;
};

/* ---------- days ---------- */

/* day number of a calendar date (month 1-12; out of range values roll over) */
JtCal.dayOf = function(y, m, d) {
	return Math.round(Date.UTC(y, m - 1, d) / JtCal.DAY_MS);
};

/* day number (browser time zone) of an instant */
JtCal.dayOfMs = function(ms) {
	var d = new Date(ms);
	return JtCal.dayOf(d.getFullYear(), d.getMonth() + 1, d.getDate());
};

/* { y, m, d, w } of a day number (m 1-12, w 0 = Sunday) */
JtCal.parts = function(day) {
	var d = new Date(day * JtCal.DAY_MS);
	return { y: d.getUTCFullYear(), m: d.getUTCMonth() + 1, d: d.getUTCDate(), w: d.getUTCDay() };
};

/* the instant at which a day starts in the browser time zone (a day can have 23 or 25 hours) */
JtCal.startMs = function(day) {
	var p = JtCal.parts(day);
	return new Date(p.y, p.m - 1, p.d).getTime();
};

JtCal.ymd = function(day) {
	var p = JtCal.parts(day);
	return p.y + "-" + JtCal.pad(p.m) + "-" + JtCal.pad(p.d);
};

/* day number of "YYYY-MM-DD", or null */
JtCal.parseYmd = function(s) {
	var m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(s || "");
	var day = m ? JtCal.dayOf(+m[1], +m[2], +m[3]) : null;
	return day !== null && JtCal.ymd(day) === s ? day : null;
};

JtCal.weekStart = function(day, firstWeekday) {
	return day - ((JtCal.parts(day).w - (firstWeekday || 0) + 7) % 7);
};

/* month as { y, m }, moved by n months */
JtCal.addMonths = function(mon, n) {
	var k = mon.y * 12 + (mon.m - 1) + n;
	return { y: Math.floor(k / 12), m: (k % 12 + 12) % 12 + 1 };
};

/* cells of a small month: null before the 1st, then the day numbers */
JtCal.monthCells = function(mon, firstWeekday) {
	var first = JtCal.dayOf(mon.y, mon.m, 1), next = JtCal.addMonths(mon, 1), last = JtCal.dayOf(next.y, next.m, 1), out = [], i;
	for (i = JtCal.weekStart(first, firstWeekday); i < first; i++) { out.push(null); }
	for (i = first; i < last; i++) { out.push(i); }
	return out;
};

/* minutes since the start of the day, by the clock (browser time zone) */
JtCal.clockMin = function(ms) {
	var d = new Date(ms);
	return d.getHours() * 60 + d.getMinutes();
};

/* ---------- calendars ---------- */

/*
 * Calendars from a GetFolderResponse (tr=1). key: the folder id as it comes back on search hits ("<zid>:<id>" for
 * shared ones). broken: the share was removed or its owner cannot be reached; searches then silently return nothing.
 */
JtCal.calendars = function(resp) {
	var out = [], root = JtCal.list(resp && resp.folder)[0];
	if (root) { JtCal._walk(root, null, out, 0); }
	return out;
};

JtCal._walk = function(node, link, out, depth) {
	var own = JtCal.list(node.folder), links = JtCal.list(node.link), i;
	if (depth > 60) { return; }
	for (i = 0; i < own.length; i++) { JtCal._walkOne(own[i], false, link, out, depth); }
	for (i = 0; i < links.length; i++) { JtCal._walkOne(links[i], true, link, out, depth); }
};

JtCal._walkOne = function(f, isLink, link, out, depth) {
	var id = String(f.id), share = link, c;
	if (id === JtCal.TRASH_ID) { return; }
	if (isLink) { share = { zid: f.zid ? String(f.zid) : null, owner: f.owner || null, broken: !!f.broken, perm: f.perm }; }
	if (f.view === "appointment") {
		c = { id: id, key: id, name: f.name || "", rgb: f.rgb ? String(f.rgb) : null, color: +f.color || 0,
			checked: String(f.f || "").indexOf("#") >= 0, shared: !!share, owner: share ? share.owner : null,
			broken: !!f.broken || !!(share && share.broken), feed: !!f.url };
		if (isLink) {
			c.key = f.zid + ":" + f.rid;
		} else if (share && share.zid && id.indexOf(":") < 0) {
			c.key = share.zid + ":" + id;
		}
		out.push(c);
	}
	JtCal._walk(f, share, out, depth + 1);
};

/* ---------- appointments ---------- */

/* a field of an instance; an exception does not inherit from the series (as in Zimbra's own client) */
JtCal._attr = function(hit, inst, name) {
	return inst[name] !== null && inst[name] !== undefined ? inst[name] : (inst.ex ? null : hit[name]);
};

/*
 * Appointment instances of a SearchResponse. calByKey: { key: calendar }.
 * name is null for private appointments of other people. All-day: day / dayEnd (last day, inclusive).
 */
JtCal.events = function(resp, calByKey) {
	var hits = JtCal.list(resp && resp.appt), out = [], i, j, insts, e;
	for (i = 0; i < hits.length; i++) {
		insts = JtCal.list(hits[i].inst);
		for (j = 0; j < insts.length; j++) {
			e = JtCal._event(hits[i], insts[j], calByKey);
			if (e) { out.push(e); }
		}
	}
	out.sort(JtCal.cmpEvents);
	return out;
};

JtCal._event = function(hit, inst, calByKey) {
	var s = +inst.s, dur = +JtCal._attr(hit, inst, "dur") || 0, a = JtCal._attr, l = String(hit.l), e, tzo, name;
	if (isNaN(s) || inst.s === null || inst.s === undefined) { return null; }
	name = a(hit, inst, "name");
	e = { id: String(hit.id), invId: String(inst.invId || hit.invId), rid: String(inst.ridZ || inst.s), calKey: l,
		cal: calByKey && JtCal.has(calByKey, l) ? calByKey[l] : null,
		name: name === undefined || name === null ? null : String(name), loc: String(a(hit, inst, "loc") || ""),
		status: a(hit, inst, "status") || "", ptst: a(hit, inst, "ptst") || "", priv: (a(hit, inst, "class") || "PUB") !== "PUB",
		recur: !!(hit.recur || inst.recur), except: !!inst.ex, alarm: !!a(hit, inst, "alarm"), meeting: !!a(hit, inst, "otherAtt"),
		busy: (a(hit, inst, "fb") || "B") !== "F" && a(hit, inst, "transp") !== "T", draft: !!a(hit, inst, "draft"),
		tagIds: JtCal.split(hit.t), tagNames: JtCal.split(hit.tn), allDay: !!(inst.allDay !== undefined && inst.allDay !== null ? inst.allDay : hit.allDay),
		start: s, end: s + dur, day: 0, dayEnd: 0, hit: hit, inst: inst };
	e.key = e.id + "|" + e.rid;
	if (e.allDay) {
		// the start is midnight in the account's time zone; with its offset it gives the calendar date
		tzo = inst.tzo !== undefined && inst.tzo !== null ? +inst.tzo : +hit.tzo || 0;
		e.day = Math.floor((s + tzo) / JtCal.DAY_MS);
		e.dayEnd = e.day + Math.max(1, Math.round(dur / JtCal.DAY_MS)) - 1;
	} else {
		if (dur < JtCal.MIN_MS) { e.end = s; }   // Zimbra gives an appointment without length one second
		e.day = JtCal.dayOfMs(s);
		e.dayEnd = e.end > s ? JtCal.dayOfMs(e.end - 1) : e.day;
	}
	return e;
};

JtCal.split = function(s) {
	var a = String(s === null || s === undefined ? "" : s).split(","), out = [], i;
	for (i = 0; i < a.length; i++) {
		if (a[i]) { out.push(a[i]); }
	}
	return out;
};

JtCal.cmpEvents = function(a, b) {
	if (a.allDay !== b.allDay) { return a.allDay ? -1 : 1; }
	if (a.allDay && a.day !== b.day) { return a.day - b.day; }
	return (a.start - b.start) || (a.end - b.end) || (a.key < b.key ? -1 : (a.key > b.key ? 1 : 0));
};

/* text filter (every word must occur in subject, place, tags or calendar name) */
JtCal.words = function(q) {
	var a = String(q || "").toLowerCase().split(/\s+/), out = [], i;
	for (i = 0; i < a.length; i++) {
		if (a[i]) { out.push(a[i]); }
	}
	return out;
};

JtCal.matches = function(text, words) {
	var t = String(text || "").toLowerCase(), i;
	for (i = 0; i < words.length; i++) {
		if (t.indexOf(words[i]) < 0) { return false; }
	}
	return true;
};

/* events shown: calendar switched on, declined ones by the user's Zimbra preference, text filter */
JtCal.visibleEvents = function(events, isOn, showDeclined, words) {
	var out = [], i, e;
	for (i = 0; i < events.length; i++) {
		e = events[i];
		if (!isOn(e.calKey) || (!showDeclined && e.ptst === "DE")) { continue; }
		if (words.length && !JtCal.matches([e.name || "", e.loc, e.tagNames.join(" "), e.cal ? e.cal.name : ""].join(" "), words)) { continue; }
		out.push(e);
	}
	return out;
};

/*
 * One day: { allDay: [event], timed: [{ e, s, t, fromBefore, toNext }], groups: [{ items, s, t, overlap }] }.
 * s / t: start and end cut to this day. groups: neighbours that overlap each other form one group; appointments shown
 * as "free" never count as overlapping. overlap: { s, t } of the first clash, or null.
 */
JtCal.day = function(events, day) {
	var a = JtCal.startMs(day), b = JtCal.startMs(day + 1), out = { day: day, from: a, to: b, allDay: [], timed: [], groups: [] }, i, e;
	for (i = 0; i < events.length; i++) {
		e = events[i];
		if (e.allDay) {
			if (e.day <= day && day <= e.dayEnd) { out.allDay.push(e); }
		} else if (e.day <= day && day <= e.dayEnd) {
			out.timed.push({ e: e, s: Math.max(e.start, a), t: Math.min(e.end, b), fromBefore: e.start < a, toNext: e.end > b, clash: false });
		}
	}
	out.timed.sort(JtCal._cmpTimed);
	out.groups = JtCal._groups(out.timed);
	return out;
};

JtCal._cmpTimed = function(x, y) {
	return (x.s - y.s) || (x.t - y.t) || JtCal.cmpEvents(x.e, y.e);
};

JtCal._groups = function(timed) {
	var out = [], cur = null, i, x, g;
	for (i = 0; i < timed.length; i++) {
		x = timed[i];
		if (cur && x.e.busy && x.s < cur.busyTo && x.t > x.s) {
			if (!cur.overlap) { cur.overlap = { s: x.s, t: Math.min(x.t, cur.busyTo) }; }
			cur.items.push(x);
		} else if (cur && !x.e.busy && x.s < cur.busyTo) {
			cur.items.push(x);   // a "free" appointment during another one: shown with it, no clash
		} else {
			cur = { items: [x], s: x.s, t: x.t, busyTo: x.e.busy ? x.t : x.s, overlap: null };
			out.push(cur);
			continue;
		}
		cur.t = Math.max(cur.t, x.t);
		if (x.e.busy) { cur.busyTo = Math.max(cur.busyTo, x.t); }
	}
	for (i = 0; i < out.length; i++) {
		g = out[i];
		if (g.overlap) { JtCal._markClashes(g.items); }
	}
	return out;
};

JtCal._markClashes = function(items) {
	var i, j;
	for (i = 0; i < items.length; i++) {
		for (j = i + 1; j < items.length && items[j].s < items[i].t; j++) {
			if (items[i].e.busy && items[j].e.busy && items[j].t > items[j].s && items[i].t > items[i].s) {
				items[i].clash = items[j].clash = true;
			}
		}
	}
};

/* merged busy spans of a day: [{ s, t }] */
JtCal.busySpans = function(d) {
	var out = [], i, x, last;
	for (i = 0; i < d.timed.length; i++) {
		x = d.timed[i];
		if (!x.e.busy || x.t <= x.s) { continue; }
		last = out[out.length - 1];
		if (last && x.s <= last.t) {
			last.t = Math.max(last.t, x.t);
		} else {
			out.push({ s: x.s, t: x.t });
		}
	}
	return out;
};

/* numbers for the head of a day. work: { from, to } in minutes of the day, or null; gap: the longest one within it */
JtCal.summary = function(d, now, work) {
	var spans = JtCal.busySpans(d), r = { count: d.timed.length + d.allDay.length, left: 0, busy: 0, overlaps: 0, gap: null }, i, from, to;
	for (i = 0; i < d.timed.length; i++) {
		if (d.timed[i].t > now) { r.left++; }
	}
	for (i = 0; i < d.groups.length; i++) {
		if (d.groups[i].overlap) { r.overlaps++; }
	}
	for (i = 0; i < spans.length; i++) { r.busy += Math.round((spans[i].t - spans[i].s) / JtCal.MIN_MS); }
	if (work && work.to > work.from && spans.length) {
		from = JtCal.atMin(d.day, work.from);
		to = JtCal.atMin(d.day, work.to);
		for (i = 0; i <= spans.length; i++) {
			r.gap = JtCal._longer(r.gap, from, Math.min(to, i < spans.length ? spans[i].s : to));
			if (i < spans.length) { from = Math.max(from, spans[i].t); }
		}
	}
	return r;
};

JtCal._longer = function(best, s, t) {
	var m = Math.round((t - s) / JtCal.MIN_MS);
	return m >= JtCal.GAP_MIN && (!best || m > best.min) ? { s: s, t: t, min: m } : best;
};

/* the instant at a clock time (minutes of the day) on a day, browser time zone */
JtCal.atMin = function(day, min) {
	var p = JtCal.parts(day);
	return new Date(p.y, p.m - 1, p.d, 0, min).getTime();
};

/*
 * Rows of the day view: { type: "group", group } | { type: "gap", s, t, min } | { type: "now", next: minutes or null }.
 * Gaps lie between appointments (not before the first or after the last one).
 */
JtCal.rows = function(d, now) {
	var out = [], end = null, i, g, nowDone = !(now >= d.from && now < d.to), s;
	for (i = 0; i < d.groups.length; i++) {
		g = d.groups[i];
		if (!nowDone && now < g.s) {
			if (end !== null) { JtCal._gap(out, end, now); }
			out.push({ type: "now", next: Math.max(1, Math.ceil((g.s - now) / JtCal.MIN_MS)) });
			nowDone = true;
		} else if (end !== null) {
			s = g.s;
			JtCal._gap(out, end, s);
		}
		out.push({ type: "group", group: g });
		// "free" appointments do not fill the time
		if (g.busyTo > g.s || end === null) { end = end === null ? g.busyTo : Math.max(end, g.busyTo); }
		if (!nowDone && now < g.t) {
			out[out.length - 1].now = true;   // running now
			nowDone = true;
		}
	}
	if (!nowDone) { out.push({ type: "now", next: null }); }
	return out;
};

JtCal._gap = function(out, s, t) {
	var m = Math.round((t - s) / JtCal.MIN_MS);
	if (m >= JtCal.GAP_MIN) { out.push({ type: "gap", s: s, t: t, min: m }); }
};

/* the hours shown by the time bar of a day: { from, to } in minutes, whole hours, at least 8 to 18 */
JtCal.barRange = function(d) {
	var from = 480, to = 1080, i, x;
	for (i = 0; i < d.timed.length; i++) {
		x = d.timed[i];
		from = Math.min(from, x.fromBefore ? 0 : Math.floor(JtCal.clockMin(x.s) / 60) * 60);
		to = Math.max(to, x.t >= d.to ? 1440 : Math.ceil(JtCal.clockMin(x.t) / 60) * 60);
	}
	return { from: from, to: to };
};

/* blocks of the time bar, in percent: [{ x, left, width, lane, lanes }] (clashing appointments share the height) */
JtCal.barBlocks = function(d, range) {
	var out = [], span = range.to - range.from, i, j, x, a, b, lanes, items, k;
	for (i = 0; i < d.groups.length; i++) {
		items = d.groups[i].items;
		lanes = [];
		for (j = 0; j < items.length; j++) {
			x = items[j];
			for (k = 0; k < lanes.length && k < 3 && lanes[k] > x.s; k++) { /* first lane that is free */ }
			lanes[k] = Math.max(lanes[k] || 0, x.t);
			a = x.fromBefore ? 0 : JtCal.clockMin(x.s);
			b = x.t >= d.to ? 1440 : JtCal.clockMin(x.t);
			items[j]._lane = k;
			out.push({ x: x, left: (a - range.from) / span * 100, width: Math.max(0, b - a) / span * 100, lane: k, lanes: 1, group: i });
		}
		for (j = out.length - items.length; j < out.length; j++) { out[j].lanes = lanes.length; }
	}
	return out;
};

/* a part of the day in minutes by the clock: { from, to } (0 to 1440) */
JtCal.minSpan = function(s, t, d) {
	return { from: s <= d.from ? 0 : JtCal.clockMin(s), to: t >= d.to ? 1440 : JtCal.clockMin(t) };
};

/* does the span hold this minute? one without length counts for the step that begins at min */
JtCal.holdsMin = function(sp, min, step) {
	return sp.to > sp.from ? sp.from <= min && min < sp.to : sp.from >= min && sp.from < min + step;
};

/* working hours of a weekday from zimbraPrefCalendarWorkingHours ("1:N:0800:1700,2:Y:0800:1700,...", 1 = Sunday) */
JtCal.workHours = function(pref, weekday) {
	var a = String(pref || "").split(","), i, m;
	for (i = 0; i < a.length; i++) {
		m = /^(\d):([YN]):(\d\d)(\d\d):(\d\d)(\d\d)$/.exec(a[i]);
		if (m && +m[1] === weekday + 1) {
			return m[2] === "Y" ? { from: +m[3] * 60 + +m[4], to: +m[5] * 60 + +m[6] } : null;
		}
	}
	return weekday > 0 && weekday < 6 ? { from: 480, to: 1080 } : null;
};

/* ---------- week and month ---------- */

JtCal.MANY = 8;   // a day of the month view with more appointments than this (and than fit) shows its number instead

/* the events of each day from..to: { day: [event] }, every day has its list; one that spans days is in each of them */
JtCal.byDay = function(events, from, to) {
	var out = {}, i, k, e, last;
	for (k = from; k <= to; k++) { out[k] = []; }
	for (i = 0; i < events.length; i++) {
		e = events[i];
		last = Math.min(e.dayEnd, to);
		for (k = Math.max(e.day, from); k <= last; k++) { out[k].push(e); }
	}
	return out;
};

/* whole weeks that hold a month: { from, to } */
JtCal.monthSpan = function(mon, firstWeekday) {
	var next = JtCal.addMonths(mon, 1);
	return { from: JtCal.weekStart(JtCal.dayOf(mon.y, mon.m, 1), firstWeekday),
		to: JtCal.weekStart(JtCal.dayOf(next.y, next.m, 1) - 1, firstWeekday) + 6 };
};

/* a date in a month; a short month ends earlier (31 -> 30) */
JtCal.dayInMonth = function(mon, d) {
	var next = JtCal.addMonths(mon, 1);
	return Math.min(JtCal.dayOf(mon.y, mon.m, d), JtCal.dayOf(next.y, next.m, 1) - 1);
};

/* one scale for the time bars of several days, so that they can be compared */
JtCal.commonRange = function(days) {
	var r = { from: 480, to: 1080 }, i, x;
	for (i = 0; i < days.length; i++) {
		x = JtCal.barRange(days[i]);
		r.from = Math.min(r.from, x.from);
		r.to = Math.max(r.to, x.to);
	}
	return r;
};

/* the n longest appointments of a day, in order of time */
JtCal.longest = function(d, n) {
	var a = d.timed.slice(0);
	a.sort(JtCal._cmpLength);
	a = a.slice(0, n);
	a.sort(JtCal._cmpTimed);
	return a;
};

JtCal._cmpLength = function(x, y) {
	return ((y.t - y.s) - (x.t - x.s)) || JtCal._cmpTimed(x, y);
};

/*
 * What a cell of the month view shows in its lines (3 or more): { many, appts, more, names }.
 * many: number and time bar instead of subjects; appts: subjects shown; more: appointments left out;
 * names: tasks by name, else as a number (one line).
 */
JtCal.cellPlan = function(appts, tasks, lines) {
	var room;
	if (appts + tasks <= lines) { return { many: false, appts: appts, more: 0, names: true }; }
	if (appts > JtCal.MANY && appts > lines) { return { many: true, appts: 0, more: 0, names: false }; }
	room = lines - (tasks ? 1 : 0);
	if (appts <= room) { return { many: false, appts: appts, more: 0, names: tasks === 1 }; }
	return { many: false, appts: room - 1, more: appts - room + 1, names: tasks === 1 };
};

/* ---------- tasks (cards of the shared task core: due / completed are "YYYY-MM-DD" or null) ---------- */

/* open tasks for the pane next to a day: overdue and coming ones count from today */
JtCal.taskSections = function(cards, today) {
	var out = { late: [], today: [], next: [], later: [], none: [] }, i, due;
	for (i = 0; i < cards.length; i++) {
		if (cards[i].status === "COMP") { continue; }
		due = JtCal.parseYmd(cards[i].due);
		if (due === null) { out.none.push(cards[i]); }
		else if (due < today) { out.late.push(cards[i]); }
		else if (due === today) { out.today.push(cards[i]); }
		else if (due <= today + 7) { out.next.push(cards[i]); }
		else { out.later.push(cards[i]); }
	}
	for (i in out) {
		if (JtCal.has(out, i)) { out[i].sort(JtCal.cmpTasks); }
	}
	return out;
};

JtCal.PRIO = { high: 0, normal: 1, low: 2 };

JtCal.cmpTasks = function(a, b) {
	var x = a.due || "9999", y = b.due || "9999", p = JtCal.PRIO, sa = String(a.subject).toLowerCase(), sb = String(b.subject).toLowerCase();
	if (x !== y) { return x < y ? -1 : 1; }
	if (p[a.priority] !== p[b.priority]) { return p[a.priority] - p[b.priority]; }
	return sa < sb ? -1 : (sa > sb ? 1 : (a.id < b.id ? -1 : (a.id > b.id ? 1 : 0)));
};

JtCal.tasksDue = function(cards, day) {
	var out = [], s = JtCal.ymd(day), i;
	for (i = 0; i < cards.length; i++) {
		if (cards[i].due === s) { out.push(cards[i]); }
	}
	return out.sort(JtCal.cmpTasks);
};

JtCal.visibleTasks = function(cards, isOn, words) {
	var out = [], i, j, t;
	for (i = 0; i < cards.length; i++) {
		if (!isOn(String(cards[i].folderId))) { continue; }
		t = [cards[i].subject, cards[i].location];
		for (j = 0; cards[i].tags && j < cards[i].tags.length; j++) { t.push(cards[i].tags[j].name); }
		if (!words.length || JtCal.matches(t.join(" "), words)) { out.push(cards[i]); }
	}
	return out;
};

/* ---------- notes ---------- */

/* text cut at its web addresses: [{ text, href }], href "" for plain text; only http and https become links */
JtCal.links = function(text) {
	var s = String(text === null || text === undefined ? "" : text), re = /https?:\/\/[^\s<>"'\u3000-\u3002\u300c\u300d\uff08\uff09\uff0c\uff1b]+/gi, out = [], at = 0, m, u;
	while (out.length < 400 && (m = re.exec(s)) !== null) {
		u = JtCal._address(m[0]);
		if (u.length < 9) { continue; }
		if (m.index > at) { out.push({ text: s.substring(at, m.index), href: "" }); }
		out.push({ text: u, href: u });
		at = m.index + u.length;
		re.lastIndex = at;
	}
	if (at < s.length) { out.push({ text: s.substring(at), href: "" }); }
	return out;
};

/* an address without the punctuation of the sentence around it; ")" stays when the address has a "(" */
JtCal._address = function(u) {
	var n = u.length, c;
	while (n > 0) {
		c = u.charAt(n - 1);
		if (".,;:!?]}*".indexOf(c) < 0 && (c !== ")" || u.indexOf("(") >= 0)) { break; }
		n--;
	}
	return u.substring(0, n);
};

/*
 * Lines of the notes for display: [{ type: "text" | "item" | "warn", mark, name, text, gap }]. mark: bullet or number in
 * front; name: a short name up to its colon ("Room:"); gap: an empty line came before. mark + name + text is the line
 * as written (except spaces). At most 1000 lines, the rest is one piece.
 */
JtCal.noteLines = function(text) {
	var a = String(text || "").split("\n"), out = [], gap = false, i, l, r, m;
	for (i = 0; i < a.length; i++) {
		if (out.length >= 1000) {
			out.push({ type: "text", mark: "", name: "", text: a.slice(i).join("\n"), gap: gap });
			break;
		}
		l = a[i].trim();
		if (!l) {
			gap = out.length > 0;
			continue;
		}
		r = { type: "text", mark: "", name: "", text: a[i], gap: gap };
		gap = false;
		m = /^(?:[\u2022\u25cf\u25e6\u30fb]|[-*\u2013](?=\s)|\d{1,2}[.)\u3001](?=[\s\u2e80-\uffff]))/.exec(l);
		if (/^[\u26a0\u2757]/.test(l)) {
			r.type = "warn";
			r.text = l;
		} else if (m && l.length > m[0].length) {
			r.type = "item";
			r.mark = m[0];
			r.text = l.substring(m[0].length).trim();
		}
		if (r.type !== "warn") { JtCal._noteName(r); }
		out.push(r);
	}
	return out;
};

/* "Room: 12" has a name, "10:30 call", "https://..." and "C:\\x" have none */
JtCal._noteName = function(r) {
	var l = r.text.trim(), i, k;
	for (i = 0; i < l.length && i <= 20 && l.charAt(i) !== ":" && l.charAt(i) !== "\uff1a"; i++) { /* first colon */ }
	if (i < 2 || i > 20 || i >= l.length) { return; }
	k = l.substring(0, i);
	if (/[\d,.;!?\uff0c\u3002]$/.test(k) || k.split(" ").length > 3 || l.substr(i + 1, 2) === "//") { return; }
	r.name = l.substring(0, i + 1);
	r.text = l.substring(i + 1);
};

if (typeof module !== "undefined" && module.exports) { module.exports = JtCal; }
