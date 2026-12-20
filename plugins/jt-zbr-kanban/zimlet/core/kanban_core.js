/*
 * jt-zbr-kanban shared core (Classic + Modern). Global: JtKanban.
 *
 * Plain ES3: no let/const/arrow/class/template strings, no String.prototype.trim, no Array.isArray/indexOf/forEach,
 * no Object.keys, no reserved words as property names (use c["class"]). Zimbra's server-side zimlet compiler parses
 * this file with an old JavaScript parser. No DOM access and no UI text here.
 *
 * Contract: docs/ARCH.md (section "core API"). SOAP facts: docs/SPIKE.md.
 *
 * Dates on cards are always all-day "YYYY-MM-DD". "today" arguments are "YYYY-MM-DD" strings computed by the caller
 * in the user's Zimbra timezone.
 */
var JtKanban = (function () {
    var NS_MAIL = "urn:zimbraMail";
    var NS_ZIMBRA = "urn:zimbra";
    var DAY_MS = 86400000;
    var DONE = "done";
    var OPEN_STATUSES = "NEED,INPR,WAITING,DEFERRED";
    var STATUSES = ["NEED", "INPR", "WAITING", "DEFERRED", "COMP"];
    // fields of a GetMsg comp that ModifyTask must not get back (SPIKE.md 1.3)
    var READONLY = ["calItemId", "ciFolder", "compNum", "d", "fr", "isOrg", "noBlob", "x_uid", "rsvp", "method", "url"];
    var STATE_RANK = { overdue: 0, today: 1, tomorrow: 2, week: 3, later: 4, none: 5 };
    var PRIO_RANK = { high: 0, normal: 1, low: 2 };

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

    // merge every whitespace run that contains a line break (also U+2028 / U+2029) into one space, then trim (linear)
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
                if (c === 10 || c === 13 || c === 0x2028 || c === 0x2029) { nl = true; }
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

    /*
     * Progress entries as the side panel shows them (JtKb.splitNotes): the leading run of "[YYYY-MM-DD HH:MM] text"
     * lines of the plain notes (blank lines between them allowed). lines = plain.split("\n") (a "\r" stays at the end
     * of its line and is not part of the text). -> [{ line: index in lines, stamp, text }]
     */
    // [\s\S]: a line (already split at "\n") may hold "\r", U+2028 or U+2029, which "." does not match
    var PROG_LINE = /^\[(\d{4}-\d{2}-\d{2} \d{2}:\d{2})\]\s?([\s\S]*)$/;
    // a line without the "\r" of a CRLF line end (other "\r" stay part of the line)
    function noCr(l) { return l.charAt(l.length - 1) === "\r" ? l.substring(0, l.length - 1) : l; }
    // the lines of plain notes: split at "\n" only (the same split the core writes with)
    function noteLines(plain) { return String(plain == null ? "" : plain).split("\n"); }
    // entries also get nth: how many identical entries (same stamp and text) come before it
    function progressEntries(lines) {
        var out = [], i, m, l, seen = {}, k;
        for (i = 0; i < lines.length; i++) {
            l = noCr(lines[i]);
            m = PROG_LINE.exec(l);
            if (m) {
                k = "k" + m[1] + "\n" + m[2];
                seen[k] = (seen[k] || 0) + 1;
                out.push({ line: i, stamp: m[1], text: m[2], nth: seen[k] - 1 });
            } else if (trim(l) !== "" || !out.length) { break; }
        }
        return out;
    }

    function isDashLine(l) { return /^\s*-{3,}\s*$/.test(l); }

    /*
     * Plain notes as the side panel shows them: { entries (progressEntries), lines (without CRLF's "\r"), restStart
     * (first line of the description: after the entries, the blank lines after them and a "---" line), rest (trimmed) }.
     * The panel uses exactly these line numbers when it asks the core to change a line.
     */
    function splitNotes(plain) {
        var raw = noteLines(plain), lines = [], entries = progressEntries(raw), i, n = raw.length;
        for (i = 0; i < n; i++) { lines.push(noCr(raw[i])); }
        i = 0;
        if (entries.length) {
            i = entries[entries.length - 1].line + 1;
            while (i < n && trim(lines[i]) === "") { i++; }
            if (i < n && isDashLine(lines[i])) { i++; }
        }
        return { entries: entries, lines: lines, restStart: i, rest: trim(lines.slice(i).join("\n")) };
    }

    /*
     * Positions of every "<" that starts a tag in the text of an HTML document: comments, quoted attribute values and the
     * contents of script / style / textarea / title / xmp / noscript / iframe / noembed / noframes elements are skipped,
     * everything after <plaintext> is text, a "<" not followed by a letter, "/", "!" or "?" is text. One linear pass.
     * -> positions, ascending; .unsure is true when a script holds "<!--" (its end is then hard to tell: callers refuse)
     */
    /*
     * Tag starts before and after replacing html[from, oldEnd) with something that ends at newEnd: the same outside that
     * part (after it shifted by the length change) and no unsure scan. Linear.
     */
    function sameTagsOutside(before, after, from, oldEnd, newEnd) {
        var a = [], b = [], i, d = newEnd - oldEnd;
        if (after.unsure) { return false; }
        for (i = 0; i < before.length; i++) {
            if (before[i] < from) { a.push(before[i]); } else if (before[i] >= oldEnd) { a.push(before[i] + d); }
        }
        for (i = 0; i < after.length; i++) {
            if (after[i] < from || after[i] >= newEnd) { b.push(after[i]); }
        }
        if (a.length !== b.length) { return false; }
        for (i = 0; i < a.length; i++) { if (a[i] !== b[i]) { return false; } }
        return true;
    }

    // the positions p of at (ascending) where both p and p + off are in starts (ascending): one merge, linear
    function startsBoth(at, off, starts) {
        var out = [], a = 0, b = 0, c = 0, p;
        for (; a < at.length; a++) {
            p = at[a];
            while (b < starts.length && starts[b] < p) { b++; }
            while (c < starts.length && starts[c] < p + off) { c++; }
            if (starts[b] === p && starts[c] === p + off) { out.push(p); }
        }
        return out;
    }

    function tagStarts(html) {
        var out = [], n = html.length, i = 0, j, k, c, q, name, close, lower = null;
        while (i < n) {
            j = html.indexOf("<", i);
            if (j < 0) { break; }
            if (html.substring(j, j + 4) === "<!--") {
                close = html.indexOf("-->", j + 4);
                i = close < 0 ? n : close + 3;
                continue;
            }
            c = html.charAt(j + 1);
            if (!/[A-Za-z\/!?]/.test(c)) { i = j + 1; continue; }
            out.push(j);
            k = j + 1;
            if (c === "/") { k++; }
            name = "";
            while (k < n && name.length < 10 && /[A-Za-z0-9]/.test(html.charAt(k))) { name += html.charAt(k); k++; }
            q = "";
            while (k < n) {
                c = html.charAt(k);
                if (q) { if (c === q) { q = ""; } } else if (c === "\"" || c === "'") { q = c; } else if (c === ">") { break; }
                k++;
            }
            i = k + 1;
            name = name.toLowerCase();
            if (html.charAt(j + 1) === "/") { continue; }
            if (name === "plaintext") { break; }
            if (/^(script|style|textarea|title|xmp|noscript|iframe|noembed|noframes)$/.test(name)) {
                if (lower === null) { lower = asciiLower(html); }
                close = lower.indexOf("</" + name, i);
                if (name === "script" && lower.substring(i, close < 0 ? n : close).indexOf("<!--") >= 0) { out.unsure = true; }
                i = close < 0 ? n : close;
            }
        }
        return out;
    }

    // every index of needle in hay (non-overlapping, linear)
    function indexesOf(hay, needle) {
        var out = [], at = 0, k;
        while ((k = hay.indexOf(needle, at)) >= 0) { out.push(k); at = k + needle.length; }
        return out;
    }

    /*
     * Edit (text) or delete (text === null) one progress entry. ref = { index, stamp, text, nth }: the entry as the
     * panel showed it; it must still be the entry at that index with exactly that stamp and text and the same number
     * (nth) of identical entries before it (kanban.NOTE_CHANGED
     * otherwise: nothing is written). The timestamp stays. Only that line changes; deleting the last entry also drops
     * the "---" line that separated the entries from the description. HTML notes: the entry's "<p>[stamp] text</p>"
     * (as addProgress writes it) is changed too; when the HTML does not hold the entries that way, kanban.NOTE_HTML.
     * -> { plain, html } or { err }
     */
    // HTML the entry editing does not touch (case-insensitive): comments / doctype / CDATA ("<!"), processing
    // instructions, "</" not followed by a letter, and elements whose content is not parsed as normal HTML
    var COMPLEX_HTML = /<!|<\?|<\/[^A-Za-z]|<\/?(?:svg|math|script|style|textarea|title|noscript|iframe|noembed|noframes|xmp|plaintext|template)/i;

    // a progress entry's text as it is written (line breaks become spaces, trimmed)
    function noteLine(text) { return trim(oneLine(text)); }

    function changeProgress(plain, html, ref, text) {
        var lines = noteLines(plain), entries = progressEntries(lines), e, cr, t, i, j;
        var oldEntry, newEntry, dupBefore = 0, dupAll = 0, at, block, out, k;
        if (!ref || typeof ref.index !== "number" || ref.index < 0 || ref.index % 1) { return { err: perr("kanban.NOTE_CHANGED", "no such entry") }; }
        e = entries[ref.index];
        if (!e || e.stamp !== ref.stamp || e.text !== ref.text || e.nth !== ref.nth) { return { err: perr("kanban.NOTE_CHANGED", "the entry changed") }; }
        if (text !== null) {
            t = noteLine(text);
            if (t === "") { return { err: perr("kanban.EMPTY", "empty progress line") }; }
        }
        cr = lines[e.line].charAt(lines[e.line].length - 1) === "\r" ? "\r" : "";
        oldEntry = "[" + e.stamp + "] " + e.text;
        newEntry = text === null ? null : "[" + e.stamp + "] " + t;
        if (text !== null) {
            lines[e.line] = newEntry + cr;
        } else {
            lines.splice(e.line, 1);
            if (entries.length === 1) {   // no entry left: drop the blank lines and the "---" separator after it
                j = e.line;
                while (j < lines.length && trim(lines[j]) === "") { j++; }
                if (j < lines.length && /^\s*-{3,}\s*$/.test(lines[j])) { lines.splice(e.line, j - e.line + 1); }
            }
        }
        out = { plain: lines.join("\n"), html: null };
        if (html != null && html !== "") {
            html = String(html);
            // only simple HTML is changed here (what addProgress and mail_jason write: <p>, <hr>, <div>, <br> ...):
            // comments, processing instructions, raw-text and foreign elements make the entry's place uncertain
            if (COMPLEX_HTML.test(html)) { return { err: perr("kanban.NOTE_HTML", "formatted notes too complex to change here") }; }
            for (i = 0; i < entries.length; i++) {
                if (entries[i].stamp === e.stamp && entries[i].text === e.text) {
                    dupAll++;
                    if (i < ref.index) { dupBefore++; }
                }
            }
            block = "<p>" + escapeHtml(oldEntry) + "</p>";
            // only real <p> elements of the text: not inside a comment, a tag, an attribute value or a script / textarea
            at = indexesOf(html, block);
            k = at.length ? tagStarts(html) : [];
            if (k.unsure) { return { err: perr("kanban.NOTE_HTML", "the formatted notes are not simple enough to change here") }; }
            at = startsBoth(at, block.length - 4, k);
            if (at.length !== dupAll) { return { err: perr("kanban.NOTE_HTML", "the formatted notes do not hold this entry as written here") }; }
            at = at[dupBefore];
            j = at + block.length;
            // the entry stands between tags or line breaks
            if (!/^[>\n\r]?$/.test(html.charAt(at - 1)) || !/^[<\n\r]?$/.test(html.charAt(j))) {
                return { err: perr("kanban.NOTE_HTML", "the entry is not between tags") };
            }
            if (newEntry !== null) {
                block = "<p>" + escapeHtml(newEntry) + "</p>";
            } else {
                block = "";
                if (entries.length === 1) {
                    i = /^<hr\s*\/?>/i.exec(html.substring(j, j + 16));
                    if (i) {
                        j += i[0].length;
                        if (!/^[<\n\r]?$/.test(html.charAt(j))) { return { err: perr("kanban.NOTE_HTML", "the <hr> is not between tags") }; }
                    }
                }
            }
            out.html = html.substring(0, at) + block + html.substring(j);
            // every tag outside the changed part must still be the same tag: nothing may join into a new one
            if (!sameTagsOutside(k, tagStarts(out.html), at, j, at + block.length)) {
                return { err: perr("kanban.NOTE_HTML", "the change would alter the formatted notes around the entry") };
            }
        }
        return out;
    }

    /*
     * Checklist line of the description: "- [ ] text", "* [x] text", "-[X] text", "[ ] text" (leading spaces allowed).
     * -> { checked, text } or null
     */
    var CHECK_LINE = /^(\s*(?:[-*]\s*)?\[)([ xX])\]([\s\S]*)$/;
    // line: a line of splitNotes(...).lines exactly (toggleCheck reads the same text)
    function checkLine(line) {
        var m = CHECK_LINE.exec(String(line));
        return m ? { checked: m[2] !== " ", text: trim(m[3]) } : null;
    }

    /*
     * Tick / untick one checklist line of plain notes. ref = { line: index in plain.split("\n"), text: that line as
     * the panel showed it (without a trailing "\r"), nth: how many identical lines come before it }: it must still be
     * exactly that line with the same number of identical lines above (kanban.NOTE_CHANGED otherwise). Only the character between the brackets changes; every other byte stays. -> { plain } or { err }
     */
    function toggleCheck(plain, ref, checked) {
        var lines = noteLines(plain), l, cr, m, i, nth = 0;
        if (!ref || typeof ref.line !== "number" || ref.line < 0 || ref.line % 1 || ref.line >= lines.length) {
            return { err: perr("kanban.NOTE_CHANGED", "no such line") };
        }
        l = lines[ref.line];
        cr = l.charAt(l.length - 1) === "\r" ? "\r" : "";
        if (cr) { l = l.substring(0, l.length - 1); }
        if (l !== ref.text) { return { err: perr("kanban.NOTE_CHANGED", "the line changed") }; }
        for (i = 0; i < ref.line; i++) { if (noCr(lines[i]) === l) { nth++; } }
        if (nth !== ref.nth) { return { err: perr("kanban.NOTE_CHANGED", "lines were added or removed above") }; }
        m = CHECK_LINE.exec(l);
        if (!m) { return { err: perr("kanban.NOTE_CHANGED", "not a checklist line") }; }
        lines[ref.line] = m[1] + (checked ? "x" : " ") + "]" + m[3] + cr;
        return { plain: lines.join("\n") };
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
        var r;
        a = String(a || "").toLowerCase();
        b = String(b || "").toLowerCase();
        if (a === b) { return 0; }
        // different strings can collate as equal (ignorable or zero-width characters, NFC / NFD): then the code units
        // decide, so the order is consistent (cmpStr(a, b) === -cmpStr(b, a)) as Array.prototype.sort requires
        r = a.localeCompare(b);
        if (r) { return r < 0 ? -1 : 1; }
        return a < b ? -1 : 1;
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
            if (!isCard(c)) { continue; }   // a missing entry is never shown (and never breaks a view)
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
            if (card && (cardLocked(card) || card.readOnly)) { return false; }
            return true;   // a list of another owner too: planMove adds the rights that move needs
        }
        return false;
    }

    /*
     * planMove(card, fromCol, toCol, prefs, srcList) -> { ok, reason, ops, crossOwner }
     *   reasons when ok=false: locked (recurring / assigned / read-only card), broken, perm
     *   same owner: ops run in order [{op:"modify", changes}] then [{op:"move", folderId}]
     *   another owner (crossOwner: true; the UI asks first): Zimbra copies the task into the other mailbox with a new id
     *   and deletes the old one, so the source list needs "d", the target "i" and "w" (the status of the target column
     *   and anything the copy lost are written on the new task): ops [{op:"move", folderId, crossOwner}] then modify.
     *   srcList: the card's own list when fromCol is the virtual done column (its rights decide), else unused.
     */
    function planMove(card, fromCol, toCol, prefs, srcList) {
        var p = normPrefs(prefs), ops = [], changes = null, st, enter, leave, cross, src;
        var fromDone = !!(fromCol && fromCol.id === DONE), toDone = !!(toCol && toCol.id === DONE);
        if (!card || !toCol) { return { ok: false, reason: "invalid", ops: [] }; }
        if (fromCol && fromCol.id === toCol.id) { return { ok: true, reason: "same", ops: [] }; }
        if (cardLocked(card) || card.readOnly) { return { ok: false, reason: "locked", ops: [] }; }
        if (toCol.broken || (fromCol && fromCol.broken)) { return { ok: false, reason: "broken", ops: [] }; }
        if (toDone) {
            if (card.status !== "COMP" || card.percent !== 100) { ops.push({ op: "modify", changes: { status: "COMP", percent: 100 } }); }
            return { ok: true, reason: null, ops: ops };
        }
        cross = ownerKey(card.owner) !== ownerKey(toCol.owner);
        enter = p.enterStatus[toCol.id] || null;
        if (fromDone) {
            changes = { status: enter || "INPR", percent: 0 };
        } else {
            st = card.status;
            leave = fromCol ? (p.enterStatus[fromCol.id] || null) : null;
            if (enter && st !== enter) { changes = { status: enter }; }
            else if (!enter && leave && st === leave) { changes = { status: "INPR" }; }
        }
        if (cross && card.priv) { return { ok: false, reason: "private", ops: [] }; }   // a private or confidential task stays with its owner
        if (cross) {
            // source list: the column dragged from, or the card's own list when it comes from the done column; an
            // unknown list of another owner never passes (own lists always have every right)
            src = fromDone ? (srcList || null) : fromCol;
            if (src ? !hasPerm(src, "d") : !!ownerKey(card.owner)) { return { ok: false, reason: "perm", ops: [] }; }
            if (!hasPerm(toCol, "i") || !hasPerm(toCol, "w")) { return { ok: false, reason: "perm", ops: [] }; }
            ops.push({ op: "move", folderId: toCol.id, crossOwner: true });
            if (changes) { ops.push({ op: "modify", changes: changes }); }
            return { ok: true, reason: null, ops: ops, crossOwner: true };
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
        var o = opts || {}, t = dayNum(o.today), sel, span, rows, axis;
        if (t === null) { t = Math.floor(new Date().getTime() / DAY_MS); }
        sel = ganttSelect(cards, o);
        span = ganttSpan(sel.list, sel.range, o.scale || "week", t, o.width || 0);
        rows = ganttRows(sel.list, o.group || "list", o.columns || [], span);
        axis = ganttAxis(span);
        return { from: ymdOf(span.from), to: ymdOf(span.to), days: span.days, dayWidth: span.dw, width: span.dw * span.days,
                 todayX: (t - span.from) * span.dw, ticks: axis.ticks, weekends: axis.weekends, bars: rows.bars, groups: rows.groups,
                 skipped: sel.skipped + rows.skipped };
    }

    /*
     * gantt() is split into these small steps on purpose (and its helpers below live at the top level): Zimbra's
     * server-side zimlet compressor runs out of short names when a function has too many names in scope (this core
     * file is one big closure) and then gives several variables the same name ("function (ee, ee)"), which broke the
     * chart. tests/compiled_bundle_check.py checks the compiled bundle for that.
     */

    // the tasks to show: real tasks only, done ones only when asked, an explicit range (opts.from / opts.to) keeps the
    // tasks meeting it (and every unscheduled one). -> { list, range: { from, to } (day numbers) or null, skipped }
    function ganttSelect(cards, o) {
        var list = [], kept = [], skipped = 0, i, c, s, e, rf = dayNum(o.from), rt = dayNum(o.to);
        for (i = 0; i < (cards || []).length; i++) {
            c = cards[i];
            if (!isCard(c)) { skipped++; continue; }   // never a missing card: one bad entry must not stop the chart
            if (o.showDone || c.status !== "COMP") { list.push(c); }
        }
        if (rf === null || rt === null || rt < rf) { return { list: list, range: null, skipped: skipped }; }
        if (rt - rf > GANTT_MAX_RANGE_DAYS) { rt = rf + GANTT_MAX_RANGE_DAYS; }
        for (i = 0; i < list.length; i++) {
            s = dayNum(list[i].start);
            e = dayNum(list[i].due);
            if (s === null && e === null) { kept.push(list[i]); continue; }   // unscheduled: always listed
            if (s === null) { s = e; }
            if (e === null) { e = s; }
            if (e >= rf && s <= rt) { kept.push(list[i]); }
        }
        return { list: kept, range: { from: rf, to: rt }, skipped: skipped };
    }

    // the timeline: the range, else the tasks' span (clamped around today) per scale -> { scale, from, to, days, dw }
    function ganttSpan(list, range, scale, t, width) {
        var minD = t, maxD = t, i, s, e, from, to, days;
        for (i = 0; !range && i < list.length; i++) {   // default: span of the tasks (clamped below)
            s = dayNum(list[i].start);
            e = dayNum(list[i].due);
            if (s !== null && s < minD) { minD = s; }
            if (e !== null && e < minD) { minD = e; }
            if (s !== null && s > maxD) { maxD = s; }
            if (e !== null && e > maxD) { maxD = e; }
        }
        minD = Math.max(minD, t - GANTT_PAST_DAYS);
        maxD = Math.min(maxD, t + GANTT_FUTURE_DAYS);
        if (range) {
            from = range.from;
            to = range.to;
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
        return { scale: scale, from: from, to: to, days: days, dw: Math.max(GANTT_MIN_DW[scale], width / days) };
    }

    // groups (sorted) and one bar per task, row by row -> { groups, bars, skipped }
    function ganttRows(list, group, cols, span) {
        var groups = [], gIndex = {}, colIndex = {}, bars = [], row = 0, skipped = 0, i, n, g, c;
        for (i = 0; i < cols.length; i++) { colIndex[cols[i].id] = i; }
        for (i = 0; i < list.length; i++) {
            c = list[i];
            g = ganttGroupOf(c, group, colIndex, cols);
            if (gIndex[g.id] === undefined) {
                gIndex[g.id] = groups.length;
                groups.push({ id: g.id, name: g.name, order: g.order, first: groups.length, items: [] });
            }
            groups[gIndex[g.id]].items.push(c);
        }
        groups.sort(ganttCmpGroups);
        for (i = 0; i < groups.length; i++) {
            g = groups[i];
            g.items.sort(ganttCmpItems);
            g.row = row;
            g.rows = g.items.length;
            for (n = 0; n < g.items.length; n++) {
                c = g.items[n];
                if (!isCard(c)) { g.rows--; skipped++; continue; }
                bars.push(ganttBar(c, g.id, row, span));
                row++;
            }
            delete g.items;
            delete g.order;
            delete g.first;
        }
        return { groups: groups, bars: bars, skipped: skipped };
    }

    // one task's bar (start and due), milestone (one date) or "none" (no date)
    function ganttBar(c, groupId, row, span) {
        var from = span.from, to = span.to, dw = span.dw, sd = dayNum(c.start), dd = dayNum(c.due), s, e;
        var key = { id: c.id, kind: "none", x: 0, w: 0, row: row, locked: !!(c.readOnly || cardLocked(c)),
                    start: c.start || null, due: c.due || null, group: groupId, clippedStart: false, clippedEnd: false };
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
        return key;
    }

    // date ticks per scale and the weekend bands. A period (week, month) cut by the start or the end of the timeline
    // gets a narrower tick that still carries the period's own date (its Monday / first day): an explicit range
    // ("recent" = today -14 days) usually starts in the middle of a month, and that month must get a header cell too.
    function ganttAxis(span) {
        var ticks = [], weekends = [], from = span.from, to = span.to, dw = span.dw, n, w, p;
        for (n = from; n <= to; n++) {
            if (span.scale === "day") {
                ticks.push({ date: ymdOf(n), x: (n - from) * dw, w: dw });
            } else if (span.scale === "week") {
                p = mondayOf(n);
                if (n === p || n === from) {
                    w = Math.min(p + 6, to) - n + 1;
                    ticks.push({ date: ymdOf(p), x: (n - from) * dw, w: w * dw });
                }
            } else {
                p = monthStart(n);
                if (n === p || n === from) {
                    w = Math.min(monthEnd(n), to) - n + 1;
                    ticks.push({ date: ymdOf(p), x: (n - from) * dw, w: w * dw });
                }
            }
            if (weekdayOf(n) === 6) { weekends.push({ x: (n - from) * dw, w: (n + 1 <= to ? 2 : 1) * dw }); }
            else if (weekdayOf(n) === 0 && n === from) { weekends.push({ x: 0, w: dw }); }
        }
        return { ticks: ticks, weekends: weekends };
    }

    // a card object (not null, undefined, a number ...)
    function isCard(c) { return !!c && typeof c === "object"; }

    // gantt helpers (top level with parameters, see above)
    function ganttGroupOf(card, group, colIndex, cols) {
        var k;
        if (group === "priority") { return { id: card.priority || "normal", name: null, order: PRIO_RANK[card.priority || "normal"] }; }
        if (group === "list") {
            k = colIndex[card.folderId];
            return { id: String(card.folderId), name: k === undefined ? null : cols[k].name, order: k === undefined ? 1000 : k };
        }
        return { id: "all", name: null, order: 0 };
    }

    function ganttCmpGroups(a, b) { return (a.order - b.order) || (a.first - b.first); }

    // start, else due, else null (unscheduled: last)
    function ganttSortKey(card) {
        var sn, dn;
        if (!isCard(card)) { return null; }
        sn = dayNum(card.start);
        dn = dayNum(card.due);
        return sn !== null ? sn : dn;
    }

    function ganttCmpItems(a, b) {
        var ka, kb, da, db, oa = isCard(a), ob = isCard(b);
        if (!oa || !ob) { return oa === ob ? 0 : (oa ? -1 : 1); }   // (cannot happen: filtered before)
        ka = ganttSortKey(a);
        kb = ganttSortKey(b);
        if (ka !== kb) {
            if (ka === null) { return 1; }
            if (kb === null) { return -1; }
            return ka - kb;
        }
        da = dayNum(a.due);
        db = dayNum(b.due);
        if (da !== db) { return (da === null ? 1e9 : da) - (db === null ? 1e9 : db); }
        return cmpStr(a.subject, b.subject);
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

    Api.hitDates = function (hit, tzOff) {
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
    };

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
    // foreign: the item is in a list shared by someone else - its tag ids belong to the owner's mailbox, so never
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
        var dates = Api.hitDates(hit, tzOff), fp = firstProgress(hit.fr || "");
        var card = {
            id: String(hit.id), invId: String(hit.invId), folderId: col ? col.id : String(hit.l),
            owner: { zid: col ? col.owner.zid : null, name: col ? col.owner.name : null },
            subject: hit.name || "", location: hit.loc || "", priority: prioFromZimbra(hit.priority),
            status: inList(STATUSES, hit.status) ? hit.status : "NEED",
            percent: Math.max(0, Math.min(100, parseInt(hit.percentComplete, 10) || 0)),
            start: dates.start, due: dates.due, alarm: !!hit.alarm, hasAttach: String(hit.f || "").indexOf("a") >= 0,
            fragment: hit.fr || "", firstProgress: fp, recur: !!hit.recur, priv: !!hit["class"] && hit["class"] !== "PUB",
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
            recur: !!c.recur, priv: !!c["class"] && c["class"] !== "PUB", assignedToOther: c.isOrg === false || c.isOrg === "0",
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
        if (ch._xprop && ch._xprop.length) { c.xprop = Api.kanbanXprops(c.xprop, ch._xprop, true); }   // internal: after a move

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

    /*
     * The kanban's own X-properties (X-JT-KANBAN-*) of "want" that "have" lacks, by name. merge: false -> just those
     * (an array, empty when nothing was lost); true -> a copy of "have" with them added. Other X-properties are never
     * written by the board (they belong to whoever set them).
     */
    Api.kanbanXprops = function (have, want, merge) {
        var h = have == null ? [] : (isArray(have) ? have : [have]), w = want == null ? [] : (isArray(want) ? want : [want]);
        var names = {}, out = merge ? h.slice() : [], i, n;
        for (i = 0; i < h.length; i++) { if (h[i] && h[i].name) { names[String(h[i].name).toUpperCase()] = true; } }
        for (i = 0; i < w.length; i++) {
            n = w[i] && w[i].name ? String(w[i].name).toUpperCase() : "";
            if (/^X-JT-KANBAN-/.test(n) && !names[n]) { out.push(clone(w[i])); names[n] = true; }
        }
        return out;
    };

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
                if (String(f.id) === "3") { continue; }   // Trash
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

    Api.publicColumn = function (col) {
        return { id: col.id, name: col.name, owner: { zid: col.owner.zid, name: col.owner.name, email: col.owner.email },
                 perm: col.perm, shared: col.shared, broken: col.broken, readOnly: col.readOnly, color: col.color,
                 grants: col.grants, parentId: col.parentId == null ? null : col.parentId, path: col.path || col.name };
    };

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
    /*
     * load is split into small methods that share one state object (st) instead of one function with deeply nested
     * callbacks: Zimbra's zimlet compressor gives variables the same name when too many names are in scope (see gantt).
     */
    Api.prototype.load = function (prefs, today, cb) {
        var self = this, p = normPrefs(prefs), cutoff = dayNum(today);
        if (cutoff === null) { cutoff = Math.floor(new Date().getTime() / DAY_MS); }
        cutoff = cutoff - p.doneDays + 1;
        this._call("GetFolderRequest", { _jsns: NS_MAIL, view: "task", tr: 1 }, function (err, fr) {
            if (err) { cb(err); return; }
            self._loadLists(fr, p, cutoff, cb);
        });
    };

    // the lists (columns); then, in parallel, the owners' display names and the tasks (st.pending = 2)
    Api.prototype._loadLists = function (fr, p, cutoff, cb) {
        var st = { api: this, cols: columnsFromFolders(fr), pending: 2, result: {}, failed: null, trunc: { open: false, done: false }, cb: cb };
        var cols = st.cols, terms = [], owners = [], ownerSeen = {}, i;
        this._remember(cols);
        for (i = 0; i < cols.length; i++) {
            if (!cols[i].broken && !inList(p.hidden, cols[i].id)) {
                terms.push("inid:" + (cols[i].id.indexOf(":") >= 0 ? "\"" + cols[i].id + "\"" : cols[i].id));
            }
            if (cols[i].owner.email && !ownerSeen[cols[i].owner.email]) {
                ownerSeen[cols[i].owner.email] = true;
                owners.push(cols[i].owner.email);
            }
        }
        if (owners.length) { this._loadOwners(st, owners); } else { loadFinish(st); }
        if (!terms.length) { st.result = { cards: [], doneCards: [] }; loadFinish(st); return; }
        this._loadTasks(st, terms.join(" OR "), cutoff);
    };

    // one part of the load is done; the last one answers
    function loadFinish(st) {
        var out = { columns: [], cards: [], doneCards: [] }, i;
        if (--st.pending > 0) { return; }
        if (st.failed) { st.cb(st.failed); return; }
        for (i = 0; i < st.cols.length; i++) { out.columns.push(Api.publicColumn(st.cols[i])); }
        out.cards = st.result.cards || [];
        out.doneCards = st.result.doneCards || [];
        out.tags = st.api._tagList || [];
        out.truncated = st.trunc.open || st.trunc.done;
        out.truncatedDetail = st.trunc;
        st.cb(null, out);
    }

    function loadFail(st, err) {
        st.failed = err;
        loadFinish(st);
    }

    // owner display names for shared lists (best effort)
    Api.prototype._loadOwners = function (st, owners) {
        var batch = { _jsns: NS_ZIMBRA, onerror: "continue", GetShareInfoRequest: [] }, i;
        for (i = 0; i < owners.length; i++) {
            batch.GetShareInfoRequest.push({ _jsns: "urn:zimbraAccount", requestId: String(i), owner: { by: "name", _content: owners[i] } });
        }
        this._call("BatchRequest", batch, function (e2, br) {
            Api.ownerNames(st.cols, e2 ? {} : batchItems(br, "GetShareInfoResponse"));
            loadFinish(st);
        });
    };

    Api.ownerNames = function (cols, items) {
        var names = {}, k, sh, j, c;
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
    };

    // first pages of open and done tasks and the tags in one batch
    Api.prototype._loadTasks = function (st, query, cutoff) {
        var self = this, maxOpen = this._opts.maxOpen || 2000, maxDone = this._opts.maxDone || 500, sbase, cbase, batch;
        sbase = { _jsns: NS_MAIL, query: query, types: "task", limit: Math.min(500, maxOpen), offset: 0,
                  allowableTaskStatus: OPEN_STATUSES, sortBy: "none" };
        cbase = { _jsns: NS_MAIL, query: query, types: "task", limit: Math.min(200, maxDone), offset: 0,
                  allowableTaskStatus: "COMP", sortBy: "dateDesc" };
        batch = { _jsns: NS_ZIMBRA, onerror: "continue",
                  SearchRequest: [extend({ requestId: "open" }, sbase), extend({ requestId: "done" }, cbase)],
                  GetTagRequest: { _jsns: NS_MAIL, requestId: "tags" } };
        this._call("BatchRequest", batch, function (e3, br) {
            var items, tg;
            if (e3) { loadFail(st, e3); return; }
            items = batchItems(br, "GetTagResponse");
            if (items.tags && items.tags.resp) {
                tg = tagsFromResponse(items.tags.resp);
                self._tagMap = tg.map;
                self._tagList = tg.list;
            }
            items = batchItems(br, "SearchResponse");
            if (!items.open || !items.done) { loadFail(st, perr("kanban.BAD_RESPONSE", "batch search")); return; }
            if (items.open.err || items.done.err) { loadFail(st, items.open.err || items.done.err); return; }
            self._loadHits(st, { base: sbase, resp: items.open.resp, max: maxOpen }, { base: cbase, resp: items.done.resp, max: maxDone }, cutoff);
        });
    };

    // the further pages, then the cards
    Api.prototype._loadHits = function (st, open, done, cutoff) {
        var self = this, tz = this._tz();
        this._searchAll(open.base, open.resp, null, open.max, function (e4, openHits, t4) {
            if (e4) { loadFail(st, e4); return; }
            st.trunc.open = t4;
            // done hits come newest-modified first: stop paging once a page ends before the window
            self._searchAll(done.base, done.resp, function (hits) {
                return mdDay(hits[hits.length - 1], tz) < cutoff;
            }, done.max, function (e5, doneHits, t5) {
                if (e5) { loadFail(st, e5); return; }
                // capped while the oldest fetched hit was still inside the window: more done cards exist
                st.trunc.done = !!(t5 && doneHits.length && mdDay(doneHits[doneHits.length - 1], tz) >= cutoff);
                self._buildCards(openHits, doneHits, cutoff, function (e6, r) {
                    if (e6) { st.failed = e6; } else { st.result = r; }
                    loadFinish(st);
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
     * move(card, toColumn, prefs, cb) -> cb(err, newCard, info). Source column: the virtual done column when the card
     * is COMP, otherwise the card's list (from the last load). Plan errors: { code: "kanban.<reason>" }.
     * A move to a list of another owner (planMove crossOwner) runs only with opts.allowCross (the user confirmed) and
     * gives the task a NEW id: info = { oldId, note } - the caller drops the card with oldId; note (optional):
     *   "kanban.MOVED_PARTIAL"     moved, but the column status or lost kanban X-properties could not be written
     *   "kanban.MOVED_UNCONFIRMED" the move was sent but the task was not found in the target list: its new place is
     *                              not confirmed and nothing was written (newCard null; reload)
     * When the move itself fails, err is set; info.copyId names a copy found in the target list anyway (reload).
     */
    Api.prototype.move = function (card, toColumn, prefs, cb, opts) {
        var self = this, fromCol, plan, i = 0, cur = card, src = this._colOfCard(card);
        fromCol = card.status === "COMP" ? { id: DONE, owner: { zid: null } } :
            (src || { id: String(card.folderId), owner: card.owner, perm: null, shared: card.owner && card.owner.zid ? "sharedIn" : "own" });
        if (toColumn && toColumn.id !== DONE && this._colsById[toColumn.id]) { toColumn = this._colsById[toColumn.id]; }
        plan = planMove(card, fromCol, toColumn, prefs, src);
        if (!plan.ok) { cb(perr("kanban." + plan.reason, plan.reason)); return; }
        if (!plan.ops.length) { cb(null, card); return; }
        if (plan.crossOwner) {
            // only after the user confirmed (the UI passes { allowCross: true })
            if (!(opts && opts.allowCross)) { cb(perr("kanban.crossNotConfirmed", "a move to another owner needs a confirmation")); return; }
            this._moveCross(card, toColumn, plan, cb);
            return;
        }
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

    /*
     * Move to a list of another owner. Zimbra copies the task into the other mailbox (new id; UID, X-properties,
     * flags, dates, reminder, status, body and attachments verified to survive on OSE 10.1) and deletes the old one;
     * tags do not move (they belong to a mailbox). The rights are enforced by the server as well: the move needs delete
     * on the source and insert on the target folder, ModifyTask needs write. Steps (one state object mv, small methods:
     * Zimbra's zimlet compressor renames locals when a scope chain gets too long, see load):
     *   _moveCross  GetMsg the task (UID, X-properties; a private or confidential task is refused here as well)
     *   _mvGot      ItemAction move (target: the folder's "<zid>:<id>"; the response only echoes the OLD id)
     *   _mvSearch   find the copy in the target list by subject + UID (UIDs are unique in a mailbox; the search
     *               index may lag: up to 5 searches) - also after a failed move, to report a copy left there
     *   _mvDone     ModifyTask on the copy: the column status and the kanban X-properties it lacks
     */
    Api.prototype._moveCross = function (card, toCol, plan, cb) {
        var mv = { api: this, card: card, col: toCol, mod: null, cb: cb, oldId: String(card.id), uid: null, name: "",
                   xprop: null, err: null, tries: 0, cand: [], k: 0, best: null, msg: null }, i;
        for (i = 0; i < plan.ops.length; i++) { if (plan.ops[i].op === "modify") { mv.mod = plan.ops[i].changes; } }
        this._getMsg(card.invId, function (err, m) { mv.api._mvGot(mv, err, m); });
    };

    Api.prototype._mvGot = function (mv, err, m) {
        var c = (!err && compOf(m)) || {};
        if (err) { mv.cb(err); return; }
        if (c["class"] && c["class"] !== "PUB") { mv.cb(perr("kanban.private", "private or confidential task")); return; }
        mv.uid = c.uid || c.x_uid || null;
        mv.name = c.name || "";
        mv.xprop = c.xprop;
        this._call("ItemActionRequest", { _jsns: NS_MAIL, action: { op: "move", id: mv.oldId, l: mv.col.key || mv.col.id } },
                   function (e2) { mv.err = e2 || null; mv.api._mvSearch(mv); });
    };

    Api.prototype._mvSearch = function (mv) {
        var id = String(mv.col.id);
        if (!mv.uid) { this._mvDone(mv); return; }
        this._call("SearchRequest", { _jsns: NS_MAIL, query: "inid:" + (id.indexOf(":") >= 0 ? "\"" + id + "\"" : id), types: "task",
                                     limit: 100, sortBy: "dateDesc", allowableTaskStatus: OPEN_STATUSES + ",COMP" },
                   function (err, r) { mv.api._mvHits(mv, err, r); });
    };

    Api.prototype._mvHits = function (mv, err, r) {
        var hits = (!err && r && r.task) || [], i;
        if (!isArray(hits)) { hits = [hits]; }
        mv.cand = [];
        mv.k = 0;
        for (i = 0; i < hits.length && mv.cand.length < 20; i++) {
            if (String(hits[i].name || "") === mv.name) { mv.cand.push(hits[i]); }
        }
        this._mvNext(mv);
    };

    // check the candidates one by one (GetMsg: their UID); several with this UID cannot happen in one mailbox, the
    // newest id is still preferred
    Api.prototype._mvNext = function (mv) {
        var h = mv.cand[mv.k++];
        if (h) { this._getMsg(h.invId, function (e, m) { mv.api._mvCheck(mv, h, e, m); }); return; }
        if (mv.best || mv.tries >= 4) { this._mvDone(mv); return; }
        mv.tries++;
        setTimeout(function () { mv.api._mvSearch(mv); }, this._findWaitMs * mv.tries);
    };

    Api.prototype._mvCheck = function (mv, h, e, m) {
        var c = (!e && compOf(m)) || {};
        if ((c.uid || c.x_uid) === mv.uid && (!mv.best || this._idNum(h.id) > this._idNum(mv.best.id))) {
            mv.best = h;
            mv.msg = m;
        }
        this._mvNext(mv);
    };

    Api.prototype._idNum = function (id) { return parseInt(String(id).replace(/^.*:/, ""), 10) || 0; };

    Api.prototype._mvDone = function (mv) {
        var base, lost, changes;
        if (mv.err) { mv.cb(mv.err, null, mv.best ? { oldId: mv.oldId, copyId: String(mv.best.id) } : undefined); return; }
        if (!mv.best) { mv.cb(null, null, { oldId: mv.oldId, note: "kanban.MOVED_UNCONFIRMED" }); return; }
        base = { id: String(mv.best.id), folderId: mv.col.id,
                 owner: { zid: mv.col.owner ? mv.col.owner.zid : null, name: mv.col.owner ? mv.col.owner.name : null } };
        mv.copy = this._cardFromMsg(mv.msg, base);
        lost = Api.kanbanXprops((compOf(mv.msg) || {}).xprop, mv.xprop, false);
        if (!mv.mod && !lost.length) { mv.cb(null, mv.copy, { oldId: mv.oldId }); return; }
        changes = mv.mod ? clone(mv.mod) : {};
        if (lost.length) { changes._xprop = lost; }
        this._modify(mv.copy, mv.msg, changes, { ms: mv.msg.ms, rev: mv.msg.rev },
                     function (e4, nc) { mv.cb(null, e4 ? mv.copy : nc, e4 ? { oldId: mv.oldId, note: "kanban.MOVED_PARTIAL" } : { oldId: mv.oldId }); });
    };

    Api.prototype._findWaitMs = 700;   // tests set it lower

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
     * editProgress(card, ref, text, cb) -> cb(err, newCard): change (text) or delete (text === null) one progress
     *   entry, ref = { index, stamp, text } as shown (see changeProgress). Re-reads the task and writes against that
     *   version, like addProgress; the entry must still be there unchanged (kanban.NOTE_CHANGED).
     */
    Api.prototype.editProgress = function (card, ref, text, cb) {
        var self = this;
        this._getMsg(card.invId, function (err, msg) {
            var cur, r;
            if (err) { cb(err); return; }
            cur = notesOf(msg);
            if (cur.truncated || cur.large) { cb(perr("kanban.NOTES_TOO_LARGE", "notes too large to edit here")); return; }
            r = changeProgress(cur.plain, cur.html, ref, text);
            if (r.err) { cb(r.err); return; }
            self._modify(card, msg, { notes: r }, msg, cb);
        });
    };

    /*
     * setCheck(card, ref, checked, cb) -> cb(err, newCard): tick / untick one checklist line of the description,
     *   ref = { line, text } (see toggleCheck). Plain-text notes only (kanban.NOTE_HTML when the task has HTML notes).
     */
    Api.prototype.setCheck = function (card, ref, checked, cb) {
        var self = this;
        this._getMsg(card.invId, function (err, msg) {
            var cur, r;
            if (err) { cb(err); return; }
            cur = notesOf(msg);
            if (cur.truncated || cur.large) { cb(perr("kanban.NOTES_TOO_LARGE", "notes too large to edit here")); return; }
            if (cur.html != null && cur.html !== "") { cb(perr("kanban.NOTE_HTML", "formatted notes")); return; }
            r = toggleCheck(cur.plain, ref, checked);
            if (r.err) { cb(r.err); return; }
            self._modify(card, msg, { notes: { plain: r.plain, html: null } }, msg, cb);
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
        checkLine: checkLine,
        splitNotes: splitNotes,
        noteLine: noteLine,
        firstProgress: firstProgress,
        gantt: gantt,
        ganttDrag: ganttDrag,
        columnOf: columnOf,
        todayIn: todayIn,
        addDays: addDays,
        // internals exposed for unit tests
        _i: { trim: trim, tagsOf: tagsOf, tagsFromResponse: tagsFromResponse, oneLine: oneLine, applyChanges: applyChanges, buildModify: buildModify, cardFromHit: cardFromHit, cardFromMsg: cardFromMsg, ymdFromDt: ymdFromDt, notesOf: notesOf, bodyMp: bodyMp,
            progressEntries: progressEntries, changeProgress: changeProgress, toggleCheck: toggleCheck, tagStarts: tagStarts,
              columnsFromFolders: columnsFromFolders, attachParts: attachParts, alarmInfo: alarmInfo, stamp: stamp,
              dayNum: dayNum, localToUtc: localToUtc, READONLY: READONLY }
    };
})();

if (typeof module !== "undefined" && module.exports) { module.exports = JtKanban; }
