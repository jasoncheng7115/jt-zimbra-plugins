/*
 * jt-zbr-kanban shared core (Classic + Modern). Global: JtKanban.
 *
 * Plain ES3: no let/const/arrow/class/template strings, no String.prototype.trim, no Array.isArray/indexOf/forEach,
 * no Object.keys, no reserved words as property names (use c["class"]). Zimbra's server-side zimlet compiler parses
 * this file with an old JavaScript parser. No DOM access and no UI text here.
 *
 * Contract: docs/ARCH.md "核心 API". SOAP facts: docs/SPIKE.md.
 *
 * Dates on cards are always all-day "YYYY-MM-DD". "today" arguments are "YYYY-MM-DD" strings computed by the caller
 * in the user's Zimbra timezone.
 */
var JtKanban = (function () {
    var NS_MAIL = "urn:zimbraMail";
    var NS_ACCT = "urn:zimbraAccount";
    var NS_ZIMBRA = "urn:zimbra";
    var DAY_MS = 86400000;
    var DONE = "done";
    var OPEN_STATUSES = "NEED,INPR,WAITING,DEFERRED";
    var STATUSES = ["NEED", "INPR", "WAITING", "DEFERRED", "COMP"];
    // fields of a GetMsg comp that ModifyTask must not get back (SPIKE.md 1.3)
    var READONLY = ["calItemId", "ciFolder", "compNum", "d", "fr", "isOrg", "noBlob", "x_uid", "rsvp", "method", "url"];
    var STATE_RANK = { overdue: 0, today: 1, tomorrow: 2, week: 3, later: 4, none: 5 };
    var PRIO_RANK = { high: 0, normal: 1, low: 2 };
    var TRASH_ID = "3";

    /* ------------------------------------------------------------------ small helpers */

    function isArray(x) { return Object.prototype.toString.call(x) === "[object Array]"; }

    // whitespace as in /\s/ plus NBSP and the ideographic space; linear scans only (notes may come from other users)
    function isWs(c) {
        if (c > 32 && c < 0xa0) { return false; }
        return (c >= 9 && c <= 13) || c === 32 || c === 0xa0 || c === 0x1680 || (c >= 0x2000 && c <= 0x200a) ||
            c === 0x2028 || c === 0x2029 || c === 0x202f || c === 0x205f || c === 0x3000 || c === 0xfeff;
    }

    function trim(s) {
        var a = 0, b;
        s = String(s);
        b = s.length;
        while (a < b && isWs(s.charCodeAt(a))) { a++; }
        while (b > a && isWs(s.charCodeAt(b - 1))) { b--; }
        return s.substring(a, b);
    }

    // true when s has only whitespace (stops at the first other character)
    function isBlank(s) {
        var i, n;
        s = String(s);
        n = s.length;
        for (i = 0; i < n; i++) {
            if (!isWs(s.charCodeAt(i))) { return false; }
        }
        return true;
    }

    function pad(n) { return (n < 10 ? "0" : "") + n; }

    function inList(list, v) {
        var i;
        if (!list) { return false; }
        for (i = 0; i < list.length; i++) {
            if (list[i] === v) { return true; }
        }
        return false;
    }

    function clone(o) {
        var out, k, i;
        if (o === null || typeof o !== "object") { return o; }
        if (isArray(o)) {
            out = [];
            for (i = 0; i < o.length; i++) { out.push(clone(o[i])); }
            return out;
        }
        out = {};
        for (k in o) {
            if (Object.prototype.hasOwnProperty.call(o, k)) { out[k] = clone(o[k]); }
        }
        return out;
    }

    function extend(dst, src) {
        var k;
        for (k in src) {
            if (Object.prototype.hasOwnProperty.call(src, k)) { dst[k] = src[k]; }
        }
        return dst;
    }

    // JSON SOAP output wraps most child elements in arrays; accept both shapes
    function first(x) { return isArray(x) ? x[0] : x; }

    function content(x) {
        var v = first(x);
        if (v == null) { return null; }
        if (typeof v === "string") { return v; }
        return v._content == null ? null : String(v._content);
    }

    function perr(code, message) { return { code: code, message: message || code }; }

    /* ------------------------------------------------------------------ dates */

    // "YYYY-MM-DD" -> day number (days since 1970-01-01), or null
    function dayNum(ymd) {
        var m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(ymd || "");
        if (!m) { return null; }
        return Math.round(Date.UTC(+m[1], +m[2] - 1, +m[3]) / DAY_MS);
    }

    function ymdOf(n) {
        var d = new Date(n * DAY_MS);
        return d.getUTCFullYear() + "-" + pad(d.getUTCMonth() + 1) + "-" + pad(d.getUTCDate());
    }

    function addDays(ymd, n) {
        var d = dayNum(ymd);
        return d === null ? null : ymdOf(d + n);
    }

    // 0 = Sunday .. 6 = Saturday (1970-01-01 was a Thursday)
    function weekdayOf(n) { return ((n + 4) % 7 + 7) % 7; }

    // ms timestamp shifted by an offset already applied -> "YYYY-MM-DD" from UTC fields
    function ymdFromShiftedMs(ms) {
        var d = new Date(ms);
        return d.getUTCFullYear() + "-" + pad(d.getUTCMonth() + 1) + "-" + pad(d.getUTCDate());
    }

    /*
     * Date of a GetMsg date-time element in the user's timezone: { d, tz?, u? } or a plain string.
     *   "20261207"                      all-day: the date itself
     *   "20261211T200000" + u (UTC ms)  timed: u shifted by the user's offset (the TZID may differ from the user's)
     *   "20261207T010000Z"              UTC: shifted by the user's offset
     *   timed without u and without Z   floating / unknown zone: the wall-clock date
     */
    function ymdFromDt(dt, tzOff) {
        var d = dt && typeof dt === "object" ? dt.d : dt, u = dt && typeof dt === "object" ? dt.u : null;
        if (d && String(d).indexOf("T") >= 0 && u != null && !isNaN(+u)) {
            return ymdFromShiftedMs(+u + offsetMinutes(tzOff, +u) * 60000);
        }
        return ymdFromIcal(d, tzOff);
    }

    // "20261207" / "20261207T090000" / "20261207T010000Z" -> "YYYY-MM-DD"; Z times converted with tzOffset
    function ymdFromIcal(d, tzOff) {
        var m = /^(\d{4})(\d{2})(\d{2})(?:T(\d{2})(\d{2})(\d{2})(Z?))?/.exec(d || "");
        var ms;
        if (!m) { return null; }
        if (m[7] === "Z") {
            ms = Date.UTC(+m[1], +m[2] - 1, +m[3], +m[4], +m[5], +m[6]);
            return ymdFromShiftedMs(ms + offsetMinutes(tzOff, ms) * 60000);
        }
        return m[1] + "-" + m[2] + "-" + m[3];
    }

    function icalDate(ymd) { return ymd.replace(/-/g, ""); }

    // tzOff: number of minutes east of UTC, or function(utcMs) -> minutes; default 0 (UTC)
    function offsetMinutes(tzOff, ms) {
        if (typeof tzOff === "function") { return +tzOff(ms) || 0; }
        return +tzOff || 0;
    }

    // local wall time (user tz) -> UTC ms
    function localToUtc(ymd, hhmm, tzOff) {
        var dm = /^(\d{4})-(\d{2})-(\d{2})$/.exec(ymd || "");
        var tm = /^(\d{1,2}):(\d{2})$/.exec(hhmm || "00:00");
        var wall, guess;
        if (!dm || !tm) { return null; }
        wall = Date.UTC(+dm[1], +dm[2] - 1, +dm[3], +tm[1], +tm[2]);
        guess = wall - offsetMinutes(tzOff, wall) * 60000;
        return wall - offsetMinutes(tzOff, guess) * 60000;   // second pass handles DST edges
    }

    function icalUtc(ms) {
        var d = new Date(ms);
        return d.getUTCFullYear() + pad(d.getUTCMonth() + 1) + pad(d.getUTCDate()) + "T" +
            pad(d.getUTCHours()) + pad(d.getUTCMinutes()) + pad(d.getUTCSeconds()) + "Z";
    }

    function utcToLocal(ms, tzOff) {
        var d = new Date(ms + offsetMinutes(tzOff, ms) * 60000);
        return { date: d.getUTCFullYear() + "-" + pad(d.getUTCMonth() + 1) + "-" + pad(d.getUTCDate()),
                 time: pad(d.getUTCHours()) + ":" + pad(d.getUTCMinutes()) };
    }

    /* ------------------------------------------------------------------ progress log (SPEC section 7) */
    // Ported from spike/progress.js (verified against Zimbra). Timestamps use the user's timezone (tzOffset); for a
    // user in Asia/Taipei this is the same output as mail_jason's MCP.

    var STAMP_RE = /^\[\d{4}-\d{2}-\d{2} \d{2}:\d{2}\]/;

    function stamp(now, tzOff) {
        var ms = now.getTime(), d = new Date(ms + offsetMinutes(tzOff, ms) * 60000);
        return "[" + d.getUTCFullYear() + "-" + pad(d.getUTCMonth() + 1) + "-" + pad(d.getUTCDate()) +
            " " + pad(d.getUTCHours()) + ":" + pad(d.getUTCMinutes()) + "]";
    }

    // merge every whitespace run that contains a line break into one space, then trim (linear)
    function oneLine(line) {
        var s = String(line == null ? "" : line), out = [], i = 0, j, n = s.length, nl, c;
        while (i < n) {
            c = s.charCodeAt(i);
            if (!isWs(c)) {
                j = i + 1;
                while (j < n && !isWs(s.charCodeAt(j))) { j++; }
                out.push(s.substring(i, j));
                i = j;
                continue;
            }
            j = i;
            nl = false;
            while (j < n) {
                c = s.charCodeAt(j);
                if (!isWs(c)) { break; }
                if (c === 10 || c === 13) { nl = true; }
                j++;
            }
            out.push(nl ? " " : s.substring(i, j));
            i = j;
        }
        return trim(out.join(""));
    }

    function escapeHtml(s) {
        return String(s).replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
            .replace(/"/g, "&quot;").replace(/'/g, "&#39;");
    }

    function decodeBasic(s) {
        return s.replace(/&nbsp;/g, " ").replace(/&lt;/g, "<").replace(/&gt;/g, ">")
            .replace(/&quot;/g, "\"").replace(/&#39;/g, "'").replace(/&amp;/g, "&");
    }

    // only the head of very long notes is parsed; the rest is kept untouched
    var NOTES_PARSE_MAX = 262144;

    function insertPlain(plain, entry) {
        plain = plain == null ? "" : String(plain);
        if (STAMP_RE.test(plain.substring(0, 64))) { return entry + "\n" + plain; }
        if (isBlank(plain)) { return entry; }
        return entry + "\n---\n" + plain;
    }

    // index just after the opening <body ...> tag, or 0 ([^<>] keeps the scan linear on hostile input)
    function bodyStart(head) {
        var m = /<body\b[^<>]*>/i.exec(head);
        return m ? m.index + m[0].length : 0;
    }

    /*
     * Leading visible text of an HTML body (tags removed, <br> as newline, script/style skipped), at most ~256
     * characters after leading whitespace: enough for "is it empty" and "does it start with a stamp". One linear pass.
     */
    // lowercase ASCII A-Z only: keeps every index (toLowerCase can lengthen e.g. "\u0130")
    function asciiLower(s) {
        return s.replace(/[A-Z]+/g, function (m) { return m.toLowerCase(); });
    }

    function leadText(html) {
        var head = html.substring(0, NOTES_PARSE_MAX), lower = null, i = bodyStart(head), n = head.length;
        var out = [], len = 0, c, j, name, close, k;
        while (i < n && len < 256) {
            c = head.charAt(i);
            if (c !== "<") {
                j = i + 1;
                while (j < n && head.charAt(j) !== "<" && j - i < 256) { j++; }
                if (len || !isBlank(head.substring(i, j))) {
                    out.push(head.substring(i, j));
                    len += j - i;
                }
                i = j;
                continue;
            }
            // a tag is "<" ... ">" without another "<" inside; otherwise the "<" is text
            j = i + 1;
            while (j < n && head.charAt(j) !== ">" && head.charAt(j) !== "<") { j++; }
            if (j >= n || head.charAt(j) === "<") {
                out.push(head.substring(i, j));
                len += j - i;
                i = j;
                continue;
            }
            name = "";
            k = i + 1;
            while (k < j && name.length < 8 && /[A-Za-z\/]/.test(head.charAt(k))) { name += head.charAt(k); k++; }
            name = name.toLowerCase();
            if (name === "/body") { break; }
            if (name === "script" || name === "style") {
                if (lower === null) { lower = asciiLower(head); }
                close = lower.indexOf("</" + name, j);
                if (close < 0) { break; }
                k = lower.indexOf(">", close);
                i = k < 0 ? n : k + 1;
                continue;
            }
            if (name === "br" || name === "br/") {
                if (len) { out.push("\n"); len++; }
            }
            i = j + 1;
        }
        return decodeBasic(out.join(""));
    }

    function insertPoint(head) {
        var pos = bodyStart(head);
        var m = /^\s*<div\b[^<>]*>/i.exec(head.substring(pos, pos + 4096));
        return m ? pos + m[0].length : pos;
    }

    function insertHtml(html, entry) {
        var lead = trim(leadText(html));
        var block = "<p>" + escapeHtml(entry) + "</p>";
        var at;
        if (!STAMP_RE.test(lead) && lead !== "") { block += "<hr>"; }
        if (isBlank(html)) { return "<html><body><div>" + block + "</div></body></html>"; }
        at = insertPoint(html.substring(0, NOTES_PARSE_MAX));
        return html.substring(0, at) + block + html.substring(at);
    }

    // tzOff: user's timezone (minutes east of UTC or function(utcMs) -> minutes), default UTC
    function insertProgress(plainText, htmlText, line, now, tzOff) {
        var entry = stamp(now || new Date(), tzOff) + " " + oneLine(line);
        var out = { plain: insertPlain(plainText, entry), html: null };
        if (htmlText != null && htmlText !== "") { out.html = insertHtml(String(htmlText), entry); }
        return out;
    }

    // newest progress entry from plain text or a search-hit fragment ("fr"): { stamp: "YYYY-MM-DD HH:MM", text }
    // only the first 1000 characters are looked at
    function firstProgress(text) {
        var m = /^\[(\d{4}-\d{2}-\d{2} \d{2}:\d{2})\] ?([^\n]*)/.exec(trim(String(text || "").substring(0, 1000)));
        var body;
        if (!m) { return null; }
        body = m[2].split(/ \[\d{4}-\d{2}-\d{2} \d{2}:\d{2}\]| -- ?/)[0];
        return { stamp: m[1], text: trim(body) };
    }

    /* ------------------------------------------------------------------ priorities */

    function prioFromZimbra(p) {
        var n = parseInt(p, 10);
        if (!n) { return "normal"; }
        if (n < 5) { return "high"; }
        if (n > 5) { return "low"; }
        return "normal";
    }

    function prioToZimbra(p) { return p === "high" ? "1" : (p === "low" ? "9" : "5"); }

    /* ------------------------------------------------------------------ pure board functions */

    function defaultPrefs() {
        return { order: [], hidden: [], enterStatus: {}, doneDays: 14, doneCollapsed: false,
                 ganttScale: "week", ganttGroup: "list", ganttShowDone: false };
    }

    function normPrefs(prefs) {
        var p = defaultPrefs();
        if (prefs) { extend(p, prefs); }
        if (!p.order) { p.order = []; }
        if (!p.hidden) { p.hidden = []; }
        if (!p.enterStatus) { p.enterStatus = {}; }
        if (!(p.doneDays > 0)) { p.doneDays = 14; }
        return p;
    }

    /*
     * dueState(card, today) -> { state, days, weekday, date, done }
     *   state: overdue | today | tomorrow | week | later | none ("week" = later this week, the week ends on Sunday,
     *          Monday is the first day); days = due - today (negative when overdue); weekday 0 (Sun) .. 6 (Sat) of
     *          the due date; date "MM/DD". COMP cards are computed the same way and flagged done:true (UI dims them).
     */
    function dueState(card, today) {
        var t = dayNum(today), d = dayNum(card && card.due), diff, toSunday, state, dt;
        var done = !!(card && card.status === "COMP");
        if (d === null || t === null) {
            return { state: "none", days: null, weekday: null, date: null, done: done };
        }
        diff = d - t;
        toSunday = (7 - weekdayOf(t)) % 7;
        if (diff < 0) { state = "overdue"; }
        else if (diff === 0) { state = "today"; }
        else if (diff === 1) { state = "tomorrow"; }
        else if (diff <= toSunday) { state = "week"; }
        else { state = "later"; }
        dt = new Date(d * DAY_MS);
        return { state: state, days: diff, weekday: weekdayOf(d), date: pad(dt.getUTCMonth() + 1) + "/" + pad(dt.getUTCDate()),
                 done: done };
    }

    function cmpStr(a, b) {
        a = String(a || "").toLowerCase();
        b = String(b || "").toLowerCase();
        if (a === b) { return 0; }
        return a.localeCompare(b) < 0 ? -1 : 1;
    }

    // due state -> priority -> due date -> subject (stable)
    function sortCards(cards, today) {
        var rows = [], i, out = [];
        for (i = 0; i < (cards || []).length; i++) {
            rows.push({ c: cards[i], i: i, s: STATE_RANK[dueState(cards[i], today).state],
                        p: PRIO_RANK[cards[i].priority] === undefined ? 1 : PRIO_RANK[cards[i].priority],
                        d: dayNum(cards[i].due) });
        }
        rows.sort(function (a, b) {
            var x;
            if (a.s !== b.s) { return a.s - b.s; }
            if (a.p !== b.p) { return a.p - b.p; }
            if (a.d !== b.d) {
                if (a.d === null) { return 1; }
                if (b.d === null) { return -1; }
                return a.d - b.d;
            }
            x = cmpStr(a.c.subject, b.c.subject);
            return x || (a.i - b.i);
        });
        for (i = 0; i < rows.length; i++) { out.push(rows[i].c); }
        return out;
    }

    /*
     * filterCards(cards, query, quick, today): query matches subject, location, fragment (case-insensitive, all
     * whitespace-separated words must match). quick: all | todayOverdue (overdue or today) | week (due by Sunday,
     * overdue included) | high. COMP cards never match todayOverdue / week.
     */
    function filterCards(cards, query, quick, today) {
        var words = trim(query || "").toLowerCase().split(/\s+/), out = [], i, j, c, hay, ok, st;
        if (words.length === 1 && words[0] === "") { words = []; }
        for (i = 0; i < (cards || []).length; i++) {
            c = cards[i];
            ok = true;
            if (words.length) {
                hay = ((c.subject || "") + "\n" + (c.location || "") + "\n" + (c.fragment || "")).toLowerCase();
                for (j = 0; j < words.length && ok; j++) {
                    if (hay.indexOf(words[j]) < 0) { ok = false; }
                }
            }
            if (ok && quick && quick !== "all") {
                if (quick === "high") {
                    ok = c.priority === "high";
                } else {
                    st = dueState(c, today).state;
                    if (c.status === "COMP") { ok = false; }
                    else if (quick === "todayOverdue") { ok = st === "overdue" || st === "today"; }
                    else if (quick === "week") { ok = st === "overdue" || st === "today" || st === "tomorrow" || st === "week"; }
                }
            }
            if (ok) { out.push(c); }
        }
        return out;
    }

    // order by prefs.order, columns not listed keep their folder order after the listed ones, hidden ones removed
    function orderColumns(columns, prefs) {
        var p = normPrefs(prefs), out = [], used = {}, i, j;
        columns = columns || [];
        for (i = 0; i < p.order.length; i++) {
            for (j = 0; j < columns.length; j++) {
                if (columns[j].id === p.order[i] && !used[columns[j].id]) {
                    used[columns[j].id] = true;
                    if (!inList(p.hidden, columns[j].id)) { out.push(columns[j]); }
                }
            }
        }
        for (j = 0; j < columns.length; j++) {
            if (!used[columns[j].id]) {
                used[columns[j].id] = true;
                if (!inList(p.hidden, columns[j].id)) { out.push(columns[j]); }
            }
        }
        return out;
    }

    function ownerKey(o) { return o && o.zid ? String(o.zid) : ""; }

    // permission letter on a real column; own columns (perm null, not shared-in) have every right
    function hasPerm(column, ch) {
        if (!column || column.broken) { return false; }
        if (column.shared !== "sharedIn" && column.perm == null) { return true; }
        return column.perm != null && String(column.perm).indexOf(ch) >= 0;
    }

    function cardLocked(card) { return !!(card && (card.recur || card.assignedToOther)); }

    /*
     * can(column, card, action): action = edit | move | create | trash | dragTo.
     * Pass the card's own list column for edit/move/trash (not the virtual done column). For an exact drop check
     * (source rights, owners, status rules) use planMove(...).ok.
     */
    function can(column, card, action) {
        if (!column || column.broken) { return false; }
        if (column.id === DONE) {
            if (action === "dragTo" || action === "edit" || action === "move") {
                return !!card && !card.readOnly && !cardLocked(card);
            }
            return false;
        }
        switch (action) {
        case "edit":
        case "move":
            return hasPerm(column, "w") && !!card && !cardLocked(card) && !card.readOnly;
        case "create":
            return hasPerm(column, "i");
        case "trash":
            return hasPerm(column, "d");
        case "dragTo":
            if (!hasPerm(column, "i") || !hasPerm(column, "w")) { return false; }
            if (card) {
                if (cardLocked(card) || card.readOnly) { return false; }
                if (ownerKey(card.owner) !== ownerKey(column.owner)) { return false; }
            }
            return true;
        }
        return false;
    }

    /*
     * planMove(card, fromCol, toCol, prefs) -> { ok, reason, ops }
     *   reasons when ok=false: locked (recurring / assigned / read-only card), broken, perm, otherOwner
     *   ops run in order: [{op:"modify", changes}] then [{op:"move", folderId}]
     */
    function planMove(card, fromCol, toCol, prefs) {
        var p = normPrefs(prefs), ops = [], changes = null, st, enter, leave;
        var fromDone = !!(fromCol && fromCol.id === DONE), toDone = !!(toCol && toCol.id === DONE);
        if (!card || !toCol) { return { ok: false, reason: "invalid", ops: [] }; }
        if (fromCol && fromCol.id === toCol.id) { return { ok: true, reason: "same", ops: [] }; }
        if (cardLocked(card) || card.readOnly) { return { ok: false, reason: "locked", ops: [] }; }
        if (toCol.broken || (fromCol && fromCol.broken)) { return { ok: false, reason: "broken", ops: [] }; }
        if (toDone) {
            if (card.status !== "COMP" || card.percent !== 100) { ops.push({ op: "modify", changes: { status: "COMP", percent: 100 } }); }
            return { ok: true, reason: null, ops: ops };
        }
        if (ownerKey(card.owner) !== ownerKey(toCol.owner)) { return { ok: false, reason: "otherOwner", ops: [] }; }
        enter = p.enterStatus[toCol.id] || null;
        if (fromDone) {
            changes = { status: enter || "INPR", percent: 0 };
        } else {
            st = card.status;
            leave = fromCol ? (p.enterStatus[fromCol.id] || null) : null;
            if (enter && st !== enter) { changes = { status: enter }; }
            else if (!enter && leave && st === leave) { changes = { status: "INPR" }; }
        }
        if (String(card.folderId) !== String(toCol.id)) {
            if (!hasPerm(toCol, "i") || (!fromDone && fromCol && !hasPerm(fromCol, "d"))) {
                return { ok: false, reason: "perm", ops: [] };
            }
        }
        if (changes && !hasPerm(toCol, "w")) { return { ok: false, reason: "perm", ops: [] }; }
        if (changes) { ops.push({ op: "modify", changes: changes }); }
        if (String(card.folderId) !== String(toCol.id)) { ops.push({ op: "move", folderId: toCol.id }); }
        return { ok: true, reason: null, ops: ops };
    }

    /* ------------------------------------------------------------------ gantt */

    var GANTT_MIN_DW = { day: 28, week: 12, month: 4 };
    var GANTT_PAST_DAYS = 366;
    var GANTT_FUTURE_DAYS = 3 * 366;
    var GANTT_MAX_RANGE_DAYS = 5 * 366;   // opts.from / opts.to: longest explicit range

    function mondayOf(n) { return n - ((weekdayOf(n) + 6) % 7); }

    function monthStart(n) {
        var d = new Date(n * DAY_MS);
        return Math.round(Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), 1) / DAY_MS);
    }

    function monthEnd(n) {
        var d = new Date(n * DAY_MS);
        return Math.round(Date.UTC(d.getUTCFullYear(), d.getUTCMonth() + 1, 1) / DAY_MS) - 1;
    }

    /*
     * gantt(cards, opts) -> { from, to, days, dayWidth, width, todayX, ticks, weekends, bars, groups }
     *   opts = { scale: day|week|month, group: list|priority|none, columns (ordered), today, width, showDone }
     *   bars: { id, kind: bar|milestone|none, x, w, row, locked, start, due, group, clippedStart, clippedEnd };
     *   milestone x is the diamond centre. The range never goes beyond today -1 year .. today +3 years (bounded tick
     *   count even with absurd dates); bars reaching past it are cut at the edge with clippedStart / clippedEnd = true
     *   (draw an arrow there). A bar entirely outside becomes a one-day stub at the nearest edge.
     *   groups: { id, name, row, rows } in display order (priority group ids: high/normal/low; none: "all").
     *   ticks: { date, x, w } per day / Monday / first of month. Pixel values; width >= opts.width (scroll if wider).
     */
    function gantt(cards, opts) {
        var o = opts || {}, scale = o.scale || "week", group = o.group || "list", t = dayNum(o.today);
        var list = [], i, c, s, e, minD, maxD, from, to, days, dw, width, groups = [], gIndex = {}, bars = [], ticks = [];
        var weekends = [], key, g, row, n, cols = o.columns || [], colIndex = {}, k, span, dd, sd;
        if (t === null) { t = Math.floor(new Date().getTime() / DAY_MS); }
        for (i = 0; i < (cards || []).length; i++) {
            if (o.showDone || cards[i].status !== "COMP") { list.push(cards[i]); }
        }
        // explicit range (opts.from / opts.to, "YYYY-MM-DD"): only tasks meeting it, the timeline is exactly the range
        var rf = dayNum(o.from), rt = dayNum(o.to), ranged = rf !== null && rt !== null && rt >= rf, kept;
        if (ranged) {
            if (rt - rf > GANTT_MAX_RANGE_DAYS) { rt = rf + GANTT_MAX_RANGE_DAYS; }
            kept = [];
            for (i = 0; i < list.length; i++) {
                s = dayNum(list[i].start);
                e = dayNum(list[i].due);
                if (s === null && e === null) { kept.push(list[i]); continue; }   // unscheduled: always listed
                if (s === null) { s = e; }
                if (e === null) { e = s; }
                if (e >= rf && s <= rt) { kept.push(list[i]); }
            }
            list = kept;
        }
        minD = t;
        maxD = t;
        for (i = 0; !ranged && i < list.length; i++) {   // default: span of the tasks (clamped below)
            s = dayNum(list[i].start);
            e = dayNum(list[i].due);
            if (s !== null && s < minD) { minD = s; }
            if (e !== null && e < minD) { minD = e; }
            if (s !== null && s > maxD) { maxD = s; }
            if (e !== null && e > maxD) { maxD = e; }
        }
        minD = Math.max(minD, t - GANTT_PAST_DAYS);
        maxD = Math.min(maxD, t + GANTT_FUTURE_DAYS);
        if (ranged) {
            from = rf;
            to = rt;
            if (scale !== "day" && scale !== "month") { scale = "week"; }
        } else if (scale === "day") {
            from = minD - 2;
            to = Math.max(maxD + 2, from + 20);
        } else if (scale === "month") {
            from = monthStart(minD);
            to = monthEnd(maxD);
            while (to - from < 89) { to = monthEnd(to + 1); }
        } else {
            scale = "week";
            from = mondayOf(minD) - 7;
            to = mondayOf(maxD) + 13;
            while (to - from < 55) { to += 7; }
        }
        days = to - from + 1;
        dw = Math.max(GANTT_MIN_DW[scale], (o.width || 0) / days);
        width = dw * days;

        for (i = 0; i < cols.length; i++) { colIndex[cols[i].id] = i; }
        function groupOf(card) {
            if (group === "priority") { return { id: card.priority || "normal", name: null, order: PRIO_RANK[card.priority || "normal"] }; }
            if (group === "list") {
                k = colIndex[card.folderId];
                return { id: String(card.folderId), name: k === undefined ? null : cols[k].name,
                         order: k === undefined ? 1000 : k };
            }
            return { id: "all", name: null, order: 0 };
        }
        for (i = 0; i < list.length; i++) {
            c = list[i];
            g = groupOf(c);
            if (gIndex[g.id] === undefined) {
                gIndex[g.id] = groups.length;
                groups.push({ id: g.id, name: g.name, order: g.order, first: groups.length, items: [] });
            }
            groups[gIndex[g.id]].items.push(c);
        }
        groups.sort(function (a, b) { return (a.order - b.order) || (a.first - b.first); });
        function sortKey(card) {
            var sn = dayNum(card.start), dn = dayNum(card.due);
            return sn !== null ? sn : (dn !== null ? dn : null);
        }
        row = 0;
        for (i = 0; i < groups.length; i++) {
            g = groups[i];
            g.items.sort(function (a, b) {
                var ka = sortKey(a), kb = sortKey(b), da, db;
                if (ka !== kb) {
                    if (ka === null) { return 1; }
                    if (kb === null) { return -1; }
                    return ka - kb;
                }
                da = dayNum(a.due);
                db = dayNum(b.due);
                if (da !== db) { return (da === null ? 1e9 : da) - (db === null ? 1e9 : db); }
                return cmpStr(a.subject, b.subject);
            });
            g.row = row;
            g.rows = g.items.length;
            for (n = 0; n < g.items.length; n++) {
                c = g.items[n];
                sd = dayNum(c.start);
                dd = dayNum(c.due);
                key = { id: c.id, kind: "none", x: 0, w: 0, row: row, locked: !!(c.readOnly || cardLocked(c)),
                        start: c.start || null, due: c.due || null, group: g.id, clippedStart: false, clippedEnd: false };
                if (sd !== null && dd !== null && sd <= dd) {
                    key.kind = "bar";
                    key.clippedStart = sd < from;
                    key.clippedEnd = dd > to;
                    s = Math.min(Math.max(sd, from), to);
                    e = Math.max(Math.min(dd, to), from);
                    if (e < s) { e = s; }
                    key.x = (s - from) * dw;
                    key.w = (e - s + 1) * dw;
                } else if (dd !== null || sd !== null) {
                    key.kind = "milestone";
                    s = dd !== null ? dd : sd;
                    key.clippedStart = s < from;
                    key.clippedEnd = s > to;
                    s = Math.min(Math.max(s, from), to);
                    key.x = (s - from) * dw + dw / 2;
                }
                bars.push(key);
                row++;
            }
            delete g.items;
            delete g.order;
            delete g.first;
        }
        for (n = from; n <= to; n++) {
            if (scale === "day") {
                ticks.push({ date: ymdOf(n), x: (n - from) * dw, w: dw });
            } else if (scale === "week") {
                if (weekdayOf(n) === 1) { ticks.push({ date: ymdOf(n), x: (n - from) * dw, w: 7 * dw }); }
            } else if (n === monthStart(n)) {
                span = Math.min(monthEnd(n), to) - n + 1;
                ticks.push({ date: ymdOf(n), x: (n - from) * dw, w: span * dw });
            }
            if (weekdayOf(n) === 6) { weekends.push({ x: (n - from) * dw, w: (n + 1 <= to ? 2 : 1) * dw }); }
            else if (weekdayOf(n) === 0 && n === from) { weekends.push({ x: 0, w: dw }); }
        }
        return { from: ymdOf(from), to: ymdOf(to), days: days, dayWidth: dw, width: width,
                 todayX: (t - from) * dw, ticks: ticks, weekends: weekends, bars: bars, groups: groups };
    }

    /*
     * ganttDrag(bar, mode, deltaDays) -> changes for Api.save ({} when nothing changes). Snapped to whole days.
     *   move: shift start and due; start: change start (never after due); end: change due (never before start).
     */
    function ganttDrag(bar, mode, deltaDays) {
        var delta = Math.round(+deltaDays || 0), s, d, out = {};
        if (!bar || !delta) { return out; }
        s = dayNum(bar.start);
        d = dayNum(bar.due);
        if (d === null && s === null) { return out; }
        if (d === null) { d = s; }
        if (mode === "move") {
            if (s !== null) { out.start = ymdOf(s + delta); }
            out.due = ymdOf(d + delta);
        } else if (mode === "start") {
            s = (s === null ? d : s) + delta;
            if (s > d) { s = d; }
            if (s !== dayNum(bar.start)) { out.start = ymdOf(s); }
        } else if (mode === "end") {
            d += delta;
            if (s !== null && d < s) { d = s; }
            if (d !== dayNum(bar.due)) { out.due = ymdOf(d); }
        }
        return out;
    }

    /* ------------------------------------------------------------------ SOAP -> model */

    function parseFault(f) {
        var detail = f && f.Detail && first(f.Detail.Error), reason = f && f.Reason;
        return perr((detail && detail.Code) || "service.FAILURE", (reason && reason.Text) || (detail && detail.Code) || "fault");
    }

    // response may be the XxxResponse object itself or a Body wrapper { XxxResponse: {...} }
    function unwrap(reqName, resp) {
        var rn = reqName.replace(/Request$/, "Response");
        if (resp && resp[rn]) { return first(resp[rn]); }
        return resp;
    }

    function batchItems(resp, respName) {
        var list = resp && resp[respName], out = {}, i, faults = resp && resp.Fault;
        if (list && !isArray(list)) { list = [list]; }
        for (i = 0; list && i < list.length; i++) { out[list[i].requestId] = { resp: list[i] }; }
        if (faults && !isArray(faults)) { faults = [faults]; }
        for (i = 0; faults && i < faults.length; i++) { out[faults[i].requestId] = { err: parseFault(faults[i]) }; }
        return out;
    }

    function hitDates(hit, tzOff) {
        var inst = first(hit.inst) || {}, out = { start: null, due: null }, ms;
        if (inst.s != null) {
            ms = +inst.s;
            out.start = ymdFromShiftedMs(ms + (hit.allDay ? (+inst.tzo || 0) : offsetMinutes(tzOff, ms) * 60000));
        }
        if (inst.dueDate != null) {
            ms = +inst.dueDate;
            out.due = ymdFromShiftedMs(ms + (hit.allDay ? (+inst.tzoDue || 0) : offsetMinutes(tzOff, ms) * 60000));
        }
        return out;
    }

    // last-modified day of a search hit / card in the user's timezone
    function mdDay(hit, tzOff) {
        var ms = hit.md != null ? +hit.md * 1000 : +hit.d;
        return Math.floor((ms + offsetMinutes(tzOff, ms) * 60000) / DAY_MS);
    }

    function columnReadOnly(col) { return !col || col.broken || !hasPerm(col, "w"); }

    /*
     * tags of a search hit / message: t = tag ids, tn = tag names (comma-separated). Known tags (the user's own, from
     * GetTagRequest) carry their colour; others (e.g. the owner's tags on a shared list) keep the name, no colour.
     */
    // foreign: the item is in a list shared by someone else — its tag ids belong to the owner's mailbox, so never
    // match them against the user's own tags (names only, no colour, not filterable)
    function tagsOf(obj, tagMap, foreign) {
        var ids = String((obj && obj.t) || "").split(","), names = String((obj && obj.tn) || "").split(","), out = [], i, id, k;
        tagMap = foreign ? {} : (tagMap || {});
        for (i = 0; i < Math.max(ids.length, names.length); i++) {
            id = trim(ids[i] || "");
            k = id && Object.prototype.hasOwnProperty.call(tagMap, id) ? tagMap[id] : null;
            if (k) { out.push({ id: k.id, name: k.name, color: k.color }); }
            else if (id || trim(names[i] || "")) { out.push({ id: id || null, name: trim(names[i] || "") || id, color: null, foreign: true }); }
        }
        return out;
    }

    // GetTagResponse -> { list: [{ id, name, color }], map: { id: tag } }; color = "#rrggbb" or a Zimbra colour number
    function tagsFromResponse(resp) {
        var tags = (resp && resp.tag) || [], list = [], map = {}, i, t, c;
        if (!isArray(tags)) { tags = [tags]; }
        for (i = 0; i < tags.length; i++) {
            t = tags[i];
            c = t.rgb ? String(t.rgb) : (t.color != null && +t.color > 0 ? +t.color : null);
            map[String(t.id)] = { id: String(t.id), name: String(t.name || ""), color: c };
            list.push(map[String(t.id)]);
        }
        return { list: list, map: map };
    }

    function cardFromHit(hit, col, tzOff, tagMap) {
        var dates = hitDates(hit, tzOff), fp = firstProgress(hit.fr || "");
        var card = {
            id: String(hit.id), invId: String(hit.invId), folderId: col ? col.id : String(hit.l),
            owner: { zid: col ? col.owner.zid : null, name: col ? col.owner.name : null },
            subject: hit.name || "", location: hit.loc || "", priority: prioFromZimbra(hit.priority),
            status: inList(STATUSES, hit.status) ? hit.status : "NEED",
            percent: Math.max(0, Math.min(100, parseInt(hit.percentComplete, 10) || 0)),
            start: dates.start, due: dates.due, alarm: !!hit.alarm, hasAttach: String(hit.f || "").indexOf("a") >= 0,
            fragment: hit.fr || "", firstProgress: fp, recur: !!hit.recur,
            assignedToOther: hit.isOrg === false || hit.isOrg === "0",
            ms: hit.ms, rev: hit.rev, md: hit.md, completed: null, readOnly: false, tags: tagsOf(hit, tagMap, !!(col && col.shared === "sharedIn"))
        };
        card.readOnly = columnReadOnly(col) || cardLocked(card);
        return card;
    }

    // attachment parts of a GetMsg message (they must be listed in attach.mp or ModifyTask drops them)
    function attachParts(msg) {
        var out = [];
        function walk(parts) {
            var i, p;
            if (!parts) { return; }
            if (!isArray(parts)) { parts = [parts]; }
            for (i = 0; i < parts.length; i++) {
                p = parts[i];
                if (p.part && !p.body && (p.cd === "attachment" || p.filename || p.ci)) {
                    out.push(p);   // its own parts (an attached message's files) travel inside it
                } else {
                    walk(p.mp);
                }
            }
        }
        walk(msg && msg.mp);
        return out;
    }

    function compOf(msg) {
        var inv = msg && first(msg.inv);
        return inv ? first(inv.comp) : null;
    }

    function cardFromMsg(msg, base, col, tzOff, tagMap) {
        var c = compOf(msg) || {}, plain = notesOf(msg).plain, sdt = first(c.s), edt = first(c.e), card, calId;
        base = base || {};
        calId = base.id;
        if (!calId && c.calItemId != null) { calId = String(c.calItemId); }
        if (!calId) { calId = String(msg.id).replace(/-\d+$/, ""); }
        card = {
            id: calId, invId: String(msg.id),
            folderId: col ? col.id : (base.folderId != null ? base.folderId : String(msg.l)),
            owner: col ? { zid: col.owner.zid, name: col.owner.name } : (base.owner || { zid: null, name: null }),
            subject: c.name || "", location: c.loc || "", priority: prioFromZimbra(c.priority),
            status: inList(STATUSES, c.status) ? c.status : "NEED",
            percent: Math.max(0, Math.min(100, parseInt(c.percentComplete, 10) || 0)),
            start: sdt ? ymdFromDt(sdt, tzOff) : null, due: edt ? ymdFromDt(edt, tzOff) : null,
            alarm: !!(c.alarm && (!isArray(c.alarm) || c.alarm.length)),
            hasAttach: attachParts(msg).length > 0,
            fragment: c.fr || msg.fr || "", firstProgress: firstProgress(plain != null ? plain : (c.fr || "")),
            recur: !!c.recur, assignedToOther: c.isOrg === false || c.isOrg === "0",
            ms: msg.ms, rev: msg.rev, md: msg.md,
            completed: c.completed ? ymdFromIcal(c.completed, tzOff) : null, readOnly: false,
            tags: (msg.t != null || msg.tn != null) ? tagsOf(msg, tagMap, !!(col && col.shared === "sharedIn")) : (base.tags || [])
        };
        card.readOnly = (col ? columnReadOnly(col) : !!base.columnReadOnly) || cardLocked(card);
        return card;
    }

    function alarmInfo(c, tzOff) {
        var a = c && first(c.alarm), tr, abs, rel, m, ms;
        if (!a) { return null; }
        tr = first(a.trigger) || {};
        abs = first(tr.abs);
        rel = first(tr.rel);
        if (abs && abs.d) {
            m = /^(\d{4})(\d{2})(\d{2})T(\d{2})(\d{2})(\d{2})Z$/.exec(abs.d);
            if (m) {
                ms = Date.UTC(+m[1], +m[2] - 1, +m[3], +m[4], +m[5], +m[6]);
                return utcToLocal(ms, tzOff);
            }
        }
        if (rel) {
            return { relative: true, minutes: (+rel.m || 0) + 60 * (+rel.h || 0) + 1440 * (+rel.d || 0) + 10080 * (+rel.w || 0),
                     before: !!rel.neg, related: rel.related || "START" };
        }
        return { relative: true, minutes: 0, before: false, related: "START" };
    }

    /*
     * Current notes of a GetMsg message: { plain, html|null }. Prefers the comp desc/descHtml, falls back to the MIME
     * text parts (GetMsg with html:1 returns their content).
     */
    function notesOf(msg) {
        var c = compOf(msg) || {}, plain = content(c.desc), html = c.descHtml ? content(c.descHtml) : null, tp = null, hp = null;
        var cut = false, out;
        function walk(parts) {
            var i, p;
            if (!parts) { return; }
            if (!isArray(parts)) { parts = [parts]; }
            for (i = 0; i < parts.length; i++) {
                p = parts[i];
                if (p.cd !== "attachment" && !p.filename && p.content != null) {
                    if (p.ct === "text/plain" && tp === null) { tp = String(p.content); cut = cut || !!p.truncated; }
                    if (p.ct === "text/html" && hp === null) { hp = String(p.content); cut = cut || !!p.truncated; }
                }
                walk(p.mp);
            }
        }
        if (plain === null && html === null) {   // comp has no description: use the MIME text parts
            walk(msg && msg.mp);
            plain = tp;
            html = hp;
        }
        out = { plain: plain == null ? "" : plain, html: html === "" ? null : html };
        // truncated: only a cut copy was fetched (GetMsg max) -> must never be written back
        out.truncated = cut;
        // large: longer than what getDetail hands to the UI
        out.large = out.plain.length > NOTES_PARSE_MAX || (out.html !== null && out.html.length > NOTES_PARSE_MAX);
        return out;
    }

    // MIME body like the native client (ZmCalItem._addNotesToRequest): multipart/alternative with text/plain
    // and, when the task has HTML notes, text/html. Sent on EVERY ModifyTask, or Zimbra drops the text body.
    function bodyMp(notes) {
        var parts = [{ ct: "text/plain", content: notes && notes.plain != null ? String(notes.plain) : "" }];
        if (notes && notes.html != null && notes.html !== "") { parts.push({ ct: "text/html", content: String(notes.html) }); }
        return { ct: "multipart/alternative", mp: parts };
    }

    /*
     * Apply ARCH "save" changes to a ModifyTask comp built from GetMsg. curNotes = notesOf(msg).
     * Returns { comp, su, notes } or { err }. The notes go into m.mp (buildModify), not into the comp.
     */
    function applyChanges(c0, changes, tzOff, curNotes) {
        var c = clone(c0), i, ch = changes || {}, status, pct, curStart, curDue, newStart, newDue, sdt, edt, ms;
        for (i = 0; i < READONLY.length; i++) { delete c[READONLY[i]]; }
        if (ch.subject !== undefined) { c.name = String(ch.subject == null ? "" : ch.subject); }
        if (ch.location !== undefined) { c.loc = String(ch.location == null ? "" : ch.location); }
        if (ch.priority !== undefined) { c.priority = prioToZimbra(ch.priority); }

        // status <-> percent: COMP and 100 always go together
        status = inList(STATUSES, c.status) ? c.status : "NEED";
        pct = parseInt(c.percentComplete, 10) || 0;
        if (ch.status !== undefined && ch.status !== null) {
            if (!inList(STATUSES, ch.status)) { return { err: perr("kanban.BAD_STATUS", "bad status " + ch.status) }; }
            if (ch.status === "COMP") { pct = 100; }
            else if (status === "COMP" || pct === 100) { pct = 0; }
            status = ch.status;
        }
        if (ch.percent !== undefined && ch.percent !== null) {
            pct = Math.max(0, Math.min(100, Math.round(+ch.percent || 0)));
            if (pct === 100) { status = "COMP"; }
            else if (status === "COMP") { status = "INPR"; }
        }
        if (ch.status !== undefined || ch.percent !== undefined) {
            if (status !== c.status) { delete c.completed; }   // server fills / clears the completion date itself
            c.status = status;
            c.percentComplete = String(pct);
        }
        if (status !== "COMP") { delete c.completed; }

        // dates (all-day only)
        if (ch.start !== undefined || ch.due !== undefined) {
            sdt = first(c.s);
            edt = first(c.e);
            curStart = sdt ? ymdFromDt(sdt, tzOff) : null;
            curDue = edt ? ymdFromDt(edt, tzOff) : null;
            newStart = ch.start !== undefined ? (ch.start || null) : curStart;
            newDue = ch.due !== undefined ? (ch.due || null) : curDue;
            if (newStart && dayNum(newStart) === null) { return { err: perr("kanban.BAD_DATE", "bad start " + newStart) }; }
            if (newDue && dayNum(newDue) === null) { return { err: perr("kanban.BAD_DATE", "bad due " + newDue) }; }
            if (ch.due !== undefined && !newDue && ch.start === undefined) { newStart = null; }  // Zimbra drops start without due
            if (newStart && !newDue) { newDue = newStart; }
            if (newStart && newDue && dayNum(newDue) < dayNum(newStart)) {
                return { err: perr("kanban.DUE_BEFORE_START", "due date is before start date") };
            }
            delete c.s;
            delete c.e;
            delete c.dur;
            if (newDue) {
                c.allDay = "1";
                c.e = { d: icalDate(newDue) };
                if (newStart) { c.s = { d: icalDate(newStart) }; }
            } else {
                delete c.allDay;
            }
        }

        if (ch.alarm !== undefined) {
            if (ch.alarm === null) {
                delete c.alarm;
            } else {
                ms = localToUtc(ch.alarm.date, ch.alarm.time, tzOff);
                if (ms === null) { return { err: perr("kanban.BAD_DATE", "bad alarm") }; }
                c.alarm = [{ action: "DISPLAY", trigger: { abs: { d: icalUtc(ms) } }, desc: {} }];
            }
        }

        delete c.desc;
        delete c.descHtml;
        if (ch.notes !== undefined && ch.notes !== null) {
            curNotes = { plain: ch.notes.plain == null ? "" : String(ch.notes.plain),
                         html: ch.notes.html != null && ch.notes.html !== "" ? String(ch.notes.html) : null };
        }
        return { comp: c, su: c.name || "", notes: curNotes || { plain: "", html: null } };
    }

    // att (optional): { aids: [upload ids to add], remove: [part numbers to leave out] }; every other part is kept
    function buildModify(msg, comp, su, ms, rev, notes, att) {
        var parts = attachParts(msg), m = { su: su, inv: { comp: [comp] }, mp: bodyMp(notes) }, i, mp = [];
        var drop = (att && att.remove) || [];
        for (i = 0; i < parts.length; i++) {
            if (!inList(drop, String(parts[i].part))) { mp.push({ mid: String(msg.id), part: parts[i].part }); }
        }
        if (mp.length) { m.attach = { mp: mp }; }
        if (att && att.aids && att.aids.length) {
            m.attach = m.attach || {};
            m.attach.aid = att.aids.join(",");
        }
        return { _jsns: NS_MAIL, id: String(msg.id), comp: "0", ms: ms, rev: rev, m: m };
    }

    /* ------------------------------------------------------------------ folders -> columns */

    function columnsFromFolders(resp) {
        var cols = [], root = resp && first(resp.folder);

        function grants(f) {
            var acl = first(f.acl), g = acl && acl.grant, out = [], i;
            if (g && !isArray(g)) { g = [g]; }
            for (i = 0; g && i < g.length; i++) {
                out.push({ type: g[i].gt || null, name: g[i].d || null, zid: g[i].zid || null, perm: g[i].perm || null });
            }
            return out;
        }

        function color(f) {
            if (f.rgb) { return String(f.rgb); }
            if (f.color && +f.color > 0) { return +f.color; }
            return null;
        }

        // parent: the nearest enclosing task-list column (sub-lists: parentId / path for tree views)
        function walk(node, link, parent) {
            var kids = [], i, f, isLink, col, g;
            if (!node) { return; }
            if (node.folder) { kids = kids.concat(isArray(node.folder) ? node.folder : [node.folder]); }
            if (node.link) {
                g = isArray(node.link) ? node.link : [node.link];
                for (i = 0; i < g.length; i++) { g[i]._isLink = true; }
                kids = kids.concat(g);
            }
            for (i = 0; i < kids.length; i++) {
                f = kids[i];
                col = null;
                isLink = !!f._isLink;
                if (String(f.id) === TRASH_ID) { continue; }
                if (f.view === "task") {
                    col = { id: String(f.id), name: f.name || "", key: String(f.id), color: color(f),
                            owner: { zid: null, name: null, email: null }, perm: null, shared: "own",
                            broken: false, readOnly: false, grants: [] };
                    if (isLink) {
                        col.key = f.zid + ":" + f.rid;
                        col.owner = { zid: String(f.zid), name: null, email: f.owner || null };
                        col.perm = f.perm == null ? null : String(f.perm);
                        col.shared = "sharedIn";
                        col.broken = !!f.broken;
                    } else if (link) {
                        // sub-folder inside a mounted share: id is already "<zid>:<id>"
                        col.owner = { zid: link.owner.zid, name: null, email: link.owner.email };
                        col.perm = f.perm == null ? link.perm : String(f.perm);
                        col.shared = "sharedIn";
                        col.broken = !!(f.broken || link.broken);
                        if (String(f.id).indexOf(":") < 0 && link.owner.zid) { col.key = link.owner.zid + ":" + f.id; }
                    } else {
                        col.grants = grants(f);
                        if (col.grants.length) { col.shared = "sharedOut"; }
                    }
                    col.readOnly = columnReadOnly(col);
                    col.parentId = parent ? parent.id : null;
                    col.path = parent ? parent.path + "/" + col.name : col.name;
                    cols.push(col);
                }
                walk(f, isLink ? (col || { owner: { zid: String(f.zid), email: f.owner || null }, perm: f.perm == null ? null : String(f.perm),
                                           broken: !!f.broken }) : link, col || parent);
                delete f._isLink;
            }
        }
        walk(root, null, null);
        return cols;
    }

    function publicColumn(col) {
        return { id: col.id, name: col.name, owner: { zid: col.owner.zid, name: col.owner.name, email: col.owner.email },
                 perm: col.perm, shared: col.shared, broken: col.broken, readOnly: col.readOnly, color: col.color,
                 grants: col.grants, parentId: col.parentId == null ? null : col.parentId, path: col.path || col.name };
    }

    /* ------------------------------------------------------------------ Api */

    /*
     * Api(send, options)
     *   send(requestName, body, callback(err, response)); body already carries _jsns.
     *   options.tzOffset: minutes east of UTC, or function(utcMs) -> minutes (user's Zimbra timezone). Used for the
     *   done-column window, completion dates, timed dates and alarms. Default 0.
     *   options.maxOpen / options.maxDone: caps for load (default 2000 / 500), see load().truncated.
     */
    function Api(send, options) {
        if (!(this instanceof Api)) { return new Api(send, options); }
        this._send = send;
        this._opts = options || {};
        this._colsById = {};
        this._colsByKey = {};
    }

    Api.prototype._call = function (name, body, cb) {
        var done = false;
        try {
            this._send(name, body, function (err, resp) {
                if (done) { return; }
                done = true;
                if (err) { cb(err.code ? err : perr("service.FAILURE", String(err.message || err))); return; }
                // BatchResponse carries per-request Fault entries (with requestId); handled by batchItems
                if (resp && resp.Fault && name !== "BatchRequest") { cb(parseFault(first(resp.Fault))); return; }
                cb(null, unwrap(name, resp));
            });
        } catch (e) {
            if (!done) { done = true; cb(perr("kanban.SEND_FAILED", String(e && e.message || e))); }
        }
    };

    Api.prototype._tz = function () { return this._opts.tzOffset || 0; };

    Api.prototype._remember = function (cols) {
        var i;
        this._colsById = {};
        this._colsByKey = {};
        for (i = 0; i < cols.length; i++) {
            this._colsById[cols[i].id] = cols[i];
            this._colsByKey[cols[i].key] = cols[i];
        }
    };

    Api.prototype._colForL = function (l) {
        return this._colsByKey[String(l)] || this._colsById[String(l)] || null;
    };

    Api.prototype._getMsg = function (invId, cb) {
        // max cuts only the MIME body part content (verified: comp desc/descHtml stay complete)
        this._call("GetMsgRequest", { _jsns: NS_MAIL, m: { id: String(invId), html: 1, max: NOTES_PARSE_MAX } }, function (err, r) {
            var m = r && first(r.m);
            if (err) { cb(err); return; }
            if (!m || !compOf(m)) { cb(perr("kanban.BAD_RESPONSE", "GetMsg returned no task")); return; }
            cb(null, m);
        });
    };

    Api.prototype._colOfCard = function (card) {
        return this._colsById[String(card.folderId)] || null;
    };

    Api.prototype._cardFromMsg = function (msg, base) {
        var col = this._colForL(msg.l) || (base && this._colOfCard(base)) || null;
        return cardFromMsg(msg, base, col, this._tz(), this._tagMap);
    };

    // paged search, at most max hits; stop(hits) may return true to stop paging early.
    // cb(err, hits, truncated): truncated = the cap was hit while the server had more
    Api.prototype._searchAll = function (body, firstResp, stop, max, cb) {
        var self = this, all = [];
        function take(r) {
            var hits = (r && r.task) || [], i, more = !!(r && r.more);
            if (!isArray(hits)) { hits = [hits]; }
            for (i = 0; i < hits.length; i++) {
                if (all.length >= max) { more = true; break; }
                all.push(hits[i]);
            }
            if (more && all.length >= max) { cb(null, all, true); return; }
            if (more && hits.length && !(stop && stop(hits))) {
                body = extend({}, body);
                body.offset = all.length;
                body.limit = Math.min(body.limit, max - all.length);
                self._call("SearchRequest", body, function (err, r2) {
                    if (err) { cb(err); return; }
                    take(r2);
                });
                return;
            }
            cb(null, all, false);
        }
        take(firstResp);
    };

    /*
     * load(prefs, today, cb) -> cb(err, { columns, cards, doneCards, truncated, truncatedDetail })
     *   columns: every task list incl. hidden and broken ones, folder order (use orderColumns for display);
     *   cards: open cards of visible, readable lists; doneCards: COMP cards completed in the last doneDays days
     *   (completion date, or last-modified date when there is none), today included.
     *   truncated: true when more than options.maxOpen (2000) open cards or more than options.maxDone (500) done
     *   cards exist; only that many are returned (the UI should say the board is incomplete).
     *   truncatedDetail: { open: bool, done: bool }.
     */
    Api.prototype.load = function (prefs, today, cb) {
        var self = this, p = normPrefs(prefs), tz = this._tz();
        var cutoff = dayNum(today);
        if (cutoff === null) { cutoff = Math.floor(new Date().getTime() / DAY_MS); }
        cutoff = cutoff - p.doneDays + 1;
        this._call("GetFolderRequest", { _jsns: NS_MAIL, view: "task", tr: 1 }, function (err, fr) {
            var cols, terms = [], i, owners = [], ownerSeen = {}, pending = 2, result = {}, failed = null, sbase, cbase, batch;
            var maxOpen = self._opts.maxOpen || 2000, maxDone = self._opts.maxDone || 500, trunc = { open: false, done: false };
            if (err) { cb(err); return; }
            cols = columnsFromFolders(fr);
            self._remember(cols);
            for (i = 0; i < cols.length; i++) {
                if (!cols[i].broken && !inList(p.hidden, cols[i].id)) {
                    terms.push("inid:" + (cols[i].id.indexOf(":") >= 0 ? "\"" + cols[i].id + "\"" : cols[i].id));
                }
                if (cols[i].owner.email && !ownerSeen[cols[i].owner.email]) {
                    ownerSeen[cols[i].owner.email] = true;
                    owners.push(cols[i].owner.email);
                }
            }

            function finish() {
                var out = { columns: [], cards: [], doneCards: [] };
                if (--pending > 0) { return; }
                if (failed) { cb(failed); return; }
                for (i = 0; i < cols.length; i++) { out.columns.push(publicColumn(cols[i])); }
                out.cards = result.cards || [];
                out.doneCards = result.doneCards || [];
                out.tags = self._tagList || [];
                out.truncated = trunc.open || trunc.done;
                out.truncatedDetail = trunc;
                cb(null, out);
            }

            // owner display names for shared lists (best effort)
            if (owners.length) {
                batch = { _jsns: NS_ZIMBRA, onerror: "continue", GetShareInfoRequest: [] };
                for (i = 0; i < owners.length; i++) {
                    batch.GetShareInfoRequest.push({ _jsns: NS_ACCT, requestId: String(i), owner: { by: "name", _content: owners[i] } });
                }
                self._call("BatchRequest", batch, function (e2, br) {
                    var items = e2 ? {} : batchItems(br, "GetShareInfoResponse"), names = {}, k, sh, j, c;
                    for (k in items) {
                        if (Object.prototype.hasOwnProperty.call(items, k) && items[k].resp) {
                            sh = items[k].resp.share || [];
                            if (!isArray(sh)) { sh = [sh]; }
                            for (j = 0; j < sh.length; j++) {
                                if (sh[j].ownerId && sh[j].ownerName) { names[sh[j].ownerId] = sh[j].ownerName; }
                                if (sh[j].ownerEmail && sh[j].ownerName) { names[String(sh[j].ownerEmail).toLowerCase()] = sh[j].ownerName; }
                            }
                        }
                    }
                    for (j = 0; j < cols.length; j++) {
                        c = cols[j];
                        if (c.owner.zid || c.owner.email) {
                            c.owner.name = names[c.owner.zid] || names[String(c.owner.email || "").toLowerCase()] || null;
                        }
                    }
                    finish();
                });
            } else {
                finish();
            }

            if (!terms.length) { result = { cards: [], doneCards: [] }; finish(); return; }
            sbase = { _jsns: NS_MAIL, query: terms.join(" OR "), types: "task", limit: Math.min(500, maxOpen), offset: 0,
                      allowableTaskStatus: OPEN_STATUSES, sortBy: "none" };
            cbase = { _jsns: NS_MAIL, query: terms.join(" OR "), types: "task", limit: Math.min(200, maxDone), offset: 0,
                      allowableTaskStatus: "COMP", sortBy: "dateDesc" };
            batch = { _jsns: NS_ZIMBRA, onerror: "continue",
                      SearchRequest: [extend({ requestId: "open" }, sbase), extend({ requestId: "done" }, cbase)],
                      GetTagRequest: { _jsns: NS_MAIL, requestId: "tags" } };
            self._call("BatchRequest", batch, function (e3, br) {
                var items, openR, doneR;
                if (e3) { failed = e3; finish(); return; }
                items = batchItems(br, "GetTagResponse");
                if (items.tags && items.tags.resp) {
                    var tg = tagsFromResponse(items.tags.resp);
                    self._tagMap = tg.map;
                    self._tagList = tg.list;
                }
                items = batchItems(br, "SearchResponse");
                openR = items.open;
                doneR = items.done;
                if (!openR || !doneR) { failed = perr("kanban.BAD_RESPONSE", "batch search"); finish(); return; }
                if (openR.err || doneR.err) { failed = openR.err || doneR.err; finish(); return; }
                self._searchAll(sbase, openR.resp, null, maxOpen, function (e4, openHits, t4) {
                    if (e4) { failed = e4; finish(); return; }
                    trunc.open = t4;
                    // done hits come newest-modified first: stop paging once a page ends before the window
                    self._searchAll(cbase, doneR.resp, function (hits) {
                        return mdDay(hits[hits.length - 1], tz) < cutoff;
                    }, maxDone, function (e5, doneHits, t5) {
                        if (e5) { failed = e5; finish(); return; }
                        // capped while the oldest fetched hit was still inside the window: more done cards exist
                        trunc.done = !!(t5 && doneHits.length && mdDay(doneHits[doneHits.length - 1], tz) >= cutoff);
                        self._buildCards(openHits, doneHits, cutoff, function (e6, r) {
                            if (e6) { failed = e6; } else { result = r; }
                            finish();
                        });
                    });
                });
            });
        });
    };

    Api.prototype._buildCards = function (openHits, doneHits, cutoff, cb) {
        var self = this, tz = this._tz(), cards = [], cand = [], i, col, h, card, seen = {};
        for (i = 0; i < openHits.length; i++) {
            h = openHits[i];
            if (seen[h.id]) { continue; }
            seen[h.id] = true;
            col = this._colForL(h.l);
            card = cardFromHit(h, col, tz, this._tagMap);
            if (card.status === "COMP") { continue; }
            cards.push(card);
        }
        for (i = 0; i < doneHits.length; i++) {
            h = doneHits[i];
            if (seen[h.id] || h.status !== "COMP") { continue; }
            seen[h.id] = true;
            if (mdDay(h, tz) >= cutoff) {
                cand.push(cardFromHit(h, this._colForL(h.l), tz, this._tagMap));
            }
        }
        this._completedDates(cand, function (err) {
            var done = [], j, d;
            if (err) { cb(err); return; }
            for (j = 0; j < cand.length; j++) {
                d = cand[j].completed ? dayNum(cand[j].completed) : mdDay(cand[j], tz);
                if (d >= cutoff) { done.push(cand[j]); }
            }
            cb(null, { cards: cards, doneCards: done });
        });
    };

    // fill card.completed for done candidates with BatchRequest GetMsg (chunks of 100)
    Api.prototype._completedDates = function (cards, cb) {
        var self = this, tz = this._tz(), pos = 0;
        function next() {
            var chunk = cards.slice(pos, pos + 100), batch, i;
            if (!chunk.length) { cb(null); return; }
            batch = { _jsns: NS_ZIMBRA, onerror: "continue", GetMsgRequest: [] };
            for (i = 0; i < chunk.length; i++) {
                batch.GetMsgRequest.push({ _jsns: NS_MAIL, requestId: String(pos + i), m: { id: chunk[i].invId, max: 1 } });
            }
            self._call("BatchRequest", batch, function (err, br) {
                var items, k, it, m, c;
                if (err) { cb(err); return; }
                items = batchItems(br, "GetMsgResponse");
                for (k = 0; k < chunk.length; k++) {
                    it = items[String(pos + k)];
                    m = it && it.resp && first(it.resp.m);
                    c = m && compOf(m);
                    if (c && c.completed) { chunk[k].completed = ymdFromIcal(c.completed, tz); }
                }
                pos += chunk.length;
                next();
            });
        }
        next();
    };

    /*
     * save(card, changes, cb) -> cb(err, newCard). Conflict check uses card.ms + card.rev (the snapshot the user saw);
     * a stale snapshot fails with mail.INVITE_OUT_OF_DATE. Always replace the card with newCard afterwards.
     */
    Api.prototype.save = function (card, changes, cb) {
        var self = this;
        this._getMsg(card.invId, function (err, msg) {
            if (err) { cb(err); return; }
            self._modify(card, msg, changes, card.ms != null && card.rev != null ? card : msg, cb);
        });
    };

    Api.prototype._modify = function (card, msg, changes, ver, cb) {
        var self = this, cur = notesOf(msg), r, body;
        // never write back a cut copy; never replace notes the UI only saw capped (getDetail notesTruncated)
        if (cur.truncated || (changes && changes.notes && cur.large && !changes._progress)) {
            cb(perr("kanban.NOTES_TOO_LARGE", "notes too large to edit here")); return;
        }
        r = applyChanges(compOf(msg), changes, this._tz(), cur);
        if (r.err) { cb(r.err); return; }
        body = buildModify(msg, r.comp, r.su, ver.ms, ver.rev, r.notes, changes && changes._attach);
        this._call("ModifyTaskRequest", body, function (err, resp) {
            if (err) { cb(err); return; }
            self._getMsg((resp && resp.invId) || msg.id, function (e2, m2) {
                if (e2) { cb(e2); return; }
                cb(null, self._cardFromMsg(m2, card));
            });
        });
    };

    /*
     * move(card, toColumn, prefs, cb) -> cb(err, newCard). Source column: the virtual done column when the card is
     * COMP, otherwise the card's list (from the last load). Plan errors: { code: "kanban.<reason>" }.
     */
    Api.prototype.move = function (card, toColumn, prefs, cb) {
        var self = this, fromCol, plan, i = 0, cur = card;
        fromCol = card.status === "COMP" ? { id: DONE, owner: { zid: null } } :
            (this._colOfCard(card) || { id: String(card.folderId), owner: card.owner, perm: null, shared: card.owner && card.owner.zid ? "sharedIn" : "own" });
        if (toColumn && toColumn.id !== DONE && this._colsById[toColumn.id]) { toColumn = this._colsById[toColumn.id]; }
        plan = planMove(card, fromCol, toColumn, prefs);
        if (!plan.ok) { cb(perr("kanban." + plan.reason, plan.reason)); return; }
        if (!plan.ops.length) { cb(null, card); return; }
        function step() {
            var op = plan.ops[i++], target;
            if (!op) {
                // re-read: ItemAction moved the item and bumped ms
                self._getMsg(cur.invId, function (err, m) {
                    if (err) { cb(err); return; }
                    cb(null, self._cardFromMsg(m, cur));
                });
                return;
            }
            if (op.op === "modify") {
                self.save(cur, op.changes, function (err, nc) {
                    if (err) { cb(err); return; }
                    cur = nc;
                    if (i >= plan.ops.length) { cb(null, nc); return; }
                    step();
                });
            } else {
                target = self._colsById[op.folderId] ? self._colsById[op.folderId].key : op.folderId;
                self._call("ItemActionRequest", { _jsns: NS_MAIL, action: { op: "move", id: cur.id, l: target } }, function (err) {
                    if (err) { cb(err); return; }
                    cur = extend(clone(cur), { folderId: op.folderId });
                    step();
                });
            }
        }
        step();
    };

    // create(column, subject, cb) -> cb(err, card): priority normal, status NEED, no dates
    Api.prototype.create = function (column, subject, cb) {
        var self = this, col = (column && this._colsById[column.id]) || column, comp;
        if (!col || col.id === DONE) { cb(perr("kanban.invalid", "no target list")); return; }
        // no organizer: Zimbra then reports isOrg=true for the list owner (verified on OSE 10.1)
        comp = { name: String(subject || ""), priority: "5", status: "NEED", percentComplete: "0" };
        this._call("CreateTaskRequest", { _jsns: NS_MAIL, m: { l: col.id, su: comp.name, inv: { comp: [comp] } } }, function (err, r) {
            if (err) { cb(err); return; }
            self._getMsg(r.invId, function (e2, m) {
                if (e2) { cb(e2); return; }
                cb(null, self._cardFromMsg(m, { id: r.calItemId != null ? String(r.calItemId) : null, folderId: col.id,
                                                owner: { zid: col.owner ? col.owner.zid : null, name: col.owner ? col.owner.name : null } }));
            });
        });
    };

    /*
     * setTags(card, addIds, removeIds, cb) -> cb(err, newCard): ItemAction tag / !tag by tag id, one after another,
     * then the task is read again (ms changes).
     */
    Api.prototype.setTags = function (card, addIds, removeIds, cb) {
        var self = this, ops = [], i = 0;
        for (var a = 0; addIds && a < addIds.length; a++) { ops.push({ op: "tag", tag: String(addIds[a]) }); }
        for (var r = 0; removeIds && r < removeIds.length; r++) { ops.push({ op: "!tag", tag: String(removeIds[r]) }); }
        function next() {
            var o = ops[i++];
            if (!o) {
                self._getMsg(card.invId, function (err, m) {
                    if (err) { cb(err); return; }
                    cb(null, self._cardFromMsg(m, card));
                });
                return;
            }
            self._call("ItemActionRequest", { _jsns: NS_MAIL, action: { op: o.op, id: card.id, tag: o.tag } }, function (err) {
                if (err) { cb(err); return; }
                next();
            });
        }
        next();
    };

    Api.prototype.trash = function (card, cb) {
        this._call("ItemActionRequest", { _jsns: NS_MAIL, action: { op: "trash", id: card.id } }, function (err) { cb(err || null); });
    };

    /*
     * addProgress(card, line, now, cb) -> cb(err, newCard). Reads the current notes and writes with the fresh ms/rev
     * (append-only, so other people's edits are kept; a write in between still fails with INVITE_OUT_OF_DATE).
     */
    Api.prototype.addProgress = function (card, line, now, cb) {
        var self = this;
        if (trim(oneLine(line)) === "") { cb(perr("kanban.EMPTY", "empty progress line")); return; }
        this._getMsg(card.invId, function (err, msg) {
            var cur, r;
            if (err) { cb(err); return; }
            cur = notesOf(msg);
            r = insertProgress(cur.plain, cur.html, line, now, self._tz());
            self._modify(card, msg, { notes: r, _progress: true }, msg, cb);
        });
    };

    /*
     * addAttachments(card, aids, cb) -> cb(err, newCard): files uploaded to /service/upload (their upload ids) are
     *   added to the task; its other fields and attachments stay as the server has them (re-read first, like
     *   addProgress).
     * removeAttachment(card, att, cb) -> cb(err, newCard): att = { part, name, size } from getDetail. When that part
     *   is not the same file any more (the task changed meanwhile) or is an inline image of the notes, nothing is
     *   removed: mail.INVITE_OUT_OF_DATE.
     */
    var AID_RE = /^[A-Za-z0-9][A-Za-z0-9:_.-]{0,199}$/;
    Api.prototype.addAttachments = function (card, aids, cb) {
        var self = this, i;
        if (!aids || !aids.length) { cb(perr("kanban.EMPTY", "nothing uploaded")); return; }
        for (i = 0; i < aids.length; i++) {
            if (typeof aids[i] !== "string" || !AID_RE.test(aids[i])) { cb(perr("kanban.BAD_UPLOAD", "bad upload id")); return; }
        }
        this._getMsg(card.invId, function (err, msg) {
            if (err) { cb(err); return; }
            self._modify(card, msg, { _attach: { aids: aids.slice(0) } }, msg, cb);
        });
    };

    Api.prototype.removeAttachment = function (card, att, cb) {
        var self = this;
        if (!att || att.part == null) { cb(perr("kanban.EMPTY", "no attachment")); return; }
        this._getMsg(card.invId, function (err, msg) {
            var parts, i, hit = null;
            if (err) { cb(err); return; }
            parts = attachParts(msg);
            for (i = 0; i < parts.length; i++) {
                if (String(parts[i].part) === String(att.part)) { hit = parts[i]; }
            }
            // the same file as shown: name, and size when the caller knows it; inline images of the notes stay
            if (!hit || hit.ci || String(hit.filename || "") !== String(att.name || "") ||
                    (att.size != null && +(hit.s || 0) !== +att.size)) {
                cb(perr("mail.INVITE_OUT_OF_DATE", "attachment changed")); return;
            }
            self._modify(card, msg, { _attach: { remove: [String(att.part)] } }, msg, cb);
        });
    };

    /*
     * getDetail(card, cb) -> cb(err, { card, notesPlain, notesHtml, notesTruncated, attachments: [{ part, name, size, url, type }],
     *                                  alarm: { date, time } | { relative, minutes, before, related } | null })
     *   Notes longer than 256 K characters are cut and notesTruncated is true: show them read-only, because
     *   save({ notes }) on such a task fails with kanban.NOTES_TOO_LARGE (addProgress and other fields still work).
     *   The returned card is fresh (new ms/rev): use it as the side-panel snapshot for later saves.
     */
    Api.prototype.getDetail = function (card, cb) {
        var self = this;
        this._getMsg(card.invId, function (err, msg) {
            var c, parts, att = [], i, notes;
            if (err) { cb(err); return; }
            c = compOf(msg);
            notes = notesOf(msg);
            parts = attachParts(msg);
            for (i = 0; i < parts.length; i++) {
                att.push({ part: parts[i].part, name: parts[i].filename || "", size: parts[i].s || 0, type: parts[i].ct || "", inline: !!parts[i].ci,
                           url: "/service/home/~/?auth=co&id=" + encodeURIComponent(String(msg.id)) + "&part=" + encodeURIComponent(parts[i].part) });
            }
            cb(null, { card: self._cardFromMsg(msg, card), notesPlain: notes.plain.substring(0, NOTES_PARSE_MAX),
                       notesHtml: notes.html === null ? null : notes.html.substring(0, NOTES_PARSE_MAX),
                       notesTruncated: notes.large || notes.truncated, attachments: att, alarm: alarmInfo(c, self._tz()) });
        });
    };

    /* ------------------------------------------------------------------ exports */

    // the column a card belongs to (for can()), from a column list
    function columnOf(columns, card) {
        var i;
        for (i = 0; columns && i < columns.length; i++) {
            if (String(columns[i].id) === String(card.folderId)) { return columns[i]; }
        }
        return null;
    }

    // today as "YYYY-MM-DD" in a timezone (minutes east of UTC, or function(utcMs) -> minutes)
    function todayIn(tzOff, now) {
        var ms = (now || new Date()).getTime();
        return ymdFromShiftedMs(ms + offsetMinutes(tzOff, ms) * 60000);
    }

    return {
        version: "0.1.0",
        DONE: DONE,
        Api: Api,
        defaultPrefs: defaultPrefs,
        dueState: dueState,
        sortCards: sortCards,
        filterCards: filterCards,
        orderColumns: orderColumns,
        can: can,
        planMove: planMove,
        insertProgress: insertProgress,
        firstProgress: firstProgress,
        gantt: gantt,
        ganttDrag: ganttDrag,
        columnOf: columnOf,
        todayIn: todayIn,
        addDays: addDays,
        // internals exposed for unit tests
        _i: { trim: trim, tagsOf: tagsOf, tagsFromResponse: tagsFromResponse, oneLine: oneLine, applyChanges: applyChanges, buildModify: buildModify, cardFromHit: cardFromHit, cardFromMsg: cardFromMsg, ymdFromDt: ymdFromDt, notesOf: notesOf, bodyMp: bodyMp,
              columnsFromFolders: columnsFromFolders, attachParts: attachParts, alarmInfo: alarmInfo, stamp: stamp,
              dayNum: dayNum, localToUtc: localToUtc, READONLY: READONLY }
    };
})();

if (typeof module !== "undefined" && module.exports) { module.exports = JtKanban; }
