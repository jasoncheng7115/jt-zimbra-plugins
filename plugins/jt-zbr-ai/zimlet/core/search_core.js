/*
 * jt-zbr-ai - AI search: the part shared by the Classic and the Modern zimlet (no DOM, no Zimbra objects).
 * The search criteria as chips (one chip per value), removing / changing / adding a value, labels, dates, the paging
 * of results and the request bodies for the mail server. The server validates everything again: this file only keeps
 * the page tidy. ES3 and ASCII (Zimbra compiles Classic zimlets with an ES3 parser); texts come from i18n/ through t().
 * build.py adds it to the Classic zimlet as search_core.js and puts it into the Modern zimlet's index.js.
 * Source: https://github.com/jasoncheng7115/jt-zimbra-plugins (AGPL-3.0).
 */
var JtAiSearchCore = (function() {
	var C = {};

	C.MAX_TEXT = 500;      // the user's sentence (the server refuses longer ones)
	C.MAX_PEOPLE = 5;
	C.MAX_PERSON = 100;
	C.MAX_TERMS = 5;
	C.MAX_TERM = 60;
	C.PAGE = 50;           // results per page (the server allows at most 100)
	C.MAX_OFFSET = 1000;

	C.LISTS = ["from", "to", "cc", "people", "keywords", "exclude_from", "exclude_terms"];
	/* 1.1.2: subject and text words are concepts: lists of 1-6 alternative words (any of them), at most 4 per field */
	C.CONCEPTS = ["subject_terms", "body_terms"];
	C.MAX_CONCEPTS = 4;
	C.MAX_WORDS = 10;      // 1.2.0: the server adds alternatives (the AI writes at most 6)
	/* 1.2.0: companies: [name as written, other names and mail domains found for it], at most 3 */
	C.MAX_COMPANIES = 3;
	C.MAX_COMPANY_WORDS = 7;
	/* 1.1.2: zero-result relaxation steps, sort orders the server offers */
	C.RELAX_STEPS = ["split", "any_word", "direction", "any_person"];
	C.SORTS = ["dateDesc", "dateAsc", "nameAsc", "nameDesc", "subjAsc", "subjDesc"];
	C.PANES = ["right", "bottom", "off"];
	/* the "Add criterion" menu: groups with a separator between them */
	C.ADD_GROUPS = [["people", "people_match", "from", "to", "cc", "companies"], ["subject_terms", "body_terms"], ["exclude_from", "exclude_terms"],
		["after", "before"], ["has_attachment", "unread", "flagged", "folder"]];
	C.PERSON_LISTS = ["from", "to", "cc", "people", "exclude_from"];
	C.EXCLUDE = ["exclude_from", "exclude_terms"];
	C.TRI = ["has_attachment", "unread", "flagged"];
	C.DATES = ["after", "before"];
	C.FOLDERS = ["any", "inbox", "sent", "drafts", "archive", "junk", "trash"];
	/* 1.1.2: the "content" criteria that match = "any" joins with OR (each list counts once); the others always apply */
	C.CONTENT = ["people", "from", "to", "cc", "companies", "subject_terms", "body_terms", "keywords", "has_attachment", "unread", "flagged"];
	C.ALWAYS = ["exclude_from", "exclude_terms", "after", "before", "folder"];
	C.MATCH = ["all", "any"];
	/* fields in the order of the chips and of the "add" list */
	C.FIELDS = ["people", "people_match", "from", "to", "cc", "companies", "subject_terms", "body_terms", "keywords", "exclude_from", "exclude_terms",
		"after", "before", "has_attachment", "unread", "flagged", "folder"];
	/* Zimbra's fixed system folder ids -> label keys */
	C.SYSTEM_FOLDERS = { "2": "s_folder_inbox", "3": "s_folder_trash", "4": "s_folder_junk", "5": "s_folder_sent", "6": "s_folder_drafts" };

	function has(a, v) {
		for (var i = 0; i < a.length; i++) {
			if (a[i] === v) {
				return true;
			}
		}
		return false;
	}
	C.has = has;

	C.kind = function(field) {
		return has(C.LISTS, field) ? "list" : has(C.CONCEPTS, field) ? "concept" : field === "companies" ? "company" : has(C.DATES, field) ? "date"
			: has(C.TRI, field) ? "tri" : field === "folder" ? "folder"
			: field === "people_match" ? "match" : "";
	};

	C.maxLen = function(field) {
		return has(C.PERSON_LISTS, field) ? C.MAX_PERSON : C.MAX_TERM;
	};

	/* 1.2.0: the names of one company: trimmed, at most 60 characters, each once, at most 7 */
	C.companyWords = function(v) {
		var out = [], i, w, a = typeof v === "string" ? [v] : v && typeof v.length === "number" ? v : [];
		for (i = 0; i < a.length && out.length < C.MAX_COMPANY_WORDS; i++) {
			w = typeof a[i] === "string" ? C.trim(a[i]) : "";
			if (w && w.length <= C.MAX_TERM && !has(out, w)) {
				out.push(w);
			}
		}
		return out;
	};

	C.maxCount = function(field) {
		return has(C.PERSON_LISTS, field) ? C.MAX_PEOPLE : C.MAX_TERMS;
	};

	/* a criterion that leaves mail out (shown in red) */
	C.isExclusion = function(field) {
		return has(C.EXCLUDE, field);
	};

	/* empty criteria (every field present) */
	C.blank = function() {
		return { from: [], to: [], cc: [], people: [], people_match: "all", companies: [], subject_terms: [], body_terms: [], keywords: [],
			exclude_from: [], exclude_terms: [], after: "", before: "", has_attachment: "any", unread: "any", flagged: "any", folder: "any",
			match: "all" };
	};

	/* a clean copy: known fields only, right types, caps; anything else is dropped */
	C.copy = function(c) {
		var o = C.blank(), i, j, f, v;
		c = c || {};
		for (i = 0; i < C.LISTS.length; i++) {
			f = C.LISTS[i];
			if (c[f] && typeof c[f].length === "number" && typeof c[f] !== "string") {
				for (j = 0; j < c[f].length && o[f].length < C.maxCount(f); j++) {
					v = typeof c[f][j] === "string" ? C.trim(c[f][j]) : "";
					if (v && v.length <= C.maxLen(f) && !has(o[f], v)) {
						o[f].push(v);
					}
				}
			}
		}
		for (i = 0; i < C.DATES.length; i++) {
			f = C.DATES[i];
			o[f] = C.validDate(c[f]) ? c[f] : "";
		}
		for (i = 0; i < C.TRI.length; i++) {
			f = C.TRI[i];
			o[f] = c[f] === "yes" || c[f] === "no" ? c[f] : "any";
		}
		for (i = 0; i < C.CONCEPTS.length; i++) {
			f = C.CONCEPTS[i];
			if (c[f] && typeof c[f].length === "number" && typeof c[f] !== "string") {
				for (j = 0; j < c[f].length && o[f].length < C.MAX_CONCEPTS; j++) {
					v = C.words(c[f][j]);
					if (v.length && !C.hasConcept(o[f], v)) {
						o[f].push(v);
					}
				}
			}
		}
		if (c.companies && typeof c.companies.length === "number" && typeof c.companies !== "string") {
			for (j = 0; j < c.companies.length && o.companies.length < C.MAX_COMPANIES; j++) {
				v = C.companyWords(c.companies[j]);
				if (v.length && !C.hasConcept(o.companies, v)) {
					o.companies.push(v);
				}
			}
		}
		o.folder = has(C.FOLDERS, c.folder) ? c.folder : "any";
		o.people_match = c.people_match === "any" ? "any" : "all";
		// match = any without a content criterion is refused by the server: then all
		o.match = c.match === "any" && C.contentCount(o) > 0 ? "any" : "all";
		return o;
	};

	/* the words of one concept: a string (one word, 1.1.1 lists) or a list; trimmed, at most 60 characters, each once, at most 6 */
	C.words = function(v) {
		var out = [], i, w, a = typeof v === "string" ? [v] : v && typeof v.length === "number" ? v : [];
		for (i = 0; i < a.length && out.length < C.MAX_WORDS; i++) {
			w = typeof a[i] === "string" ? C.trim(a[i]) : "";
			if (w && w.length <= C.MAX_TERM && !has(out, w)) {
				out.push(w);
			}
		}
		return out;
	};

	C.hasConcept = function(list, words) {
		for (var i = 0; i < list.length; i++) {
			if (list[i].join("\n") === words.join("\n")) {
				return true;
			}
		}
		return false;
	};

	/* how many content criteria are set (a list counts once, a yes / no flag once) */
	C.contentCount = function(c) {
		var n = 0, i, f;
		c = c || {};
		for (i = 0; i < C.CONTENT.length; i++) {
			f = C.CONTENT[i];
			if (has(C.TRI, f) ? c[f] === "yes" || c[f] === "no" : c[f] && c[f].length > 0) {
				n++;
			}
		}
		return n;
	};

	/* the "Match all / Match any" choice is shown (and has an effect) with two or more content criteria */
	C.showMatch = function(c) {
		return C.contentCount(c) >= 2;
	};

	/* match = any in effect: the exclusions, dates and folder are then shown apart as "always applied" */
	C.anyOf = function(c) {
		return !!c && c.match === "any" && C.showMatch(c);
	};

	C.isAlways = function(field) {
		return has(C.ALWAYS, field);
	};

	/* criteria with match changed; null for an unknown value */
	C.setMatch = function(c, value) {
		if (!has(C.MATCH, value)) {
			return null;
		}
		var o = C.copy(c);
		o.match = value === "any" && C.contentCount(o) > 0 ? "any" : "all";
		return o;
	};

	/* the chips in two groups: content (the OR group with match = any) and always (exclusions, dates, folder) */
	C.chipGroups = function(c) {
		var all = C.chips(c), g = { content: [], always: [] }, i;
		for (i = 0; i < all.length; i++) {
			(C.isAlways(all[i].field) ? g.always : g.content).push(all[i]);
		}
		return g;
	};

	C.trim = function(s) {
		return String(s == null ? "" : s).replace(/[\u0000-\u001f\u007f]/g, " ").replace(/\s+/g, " ").replace(/^ | $/g, "");
	};

	C.validDate = function(s) {
		if (typeof s !== "string" || !/^\d{4}-\d{2}-\d{2}$/.test(s)) {
			return false;
		}
		var p = s.split("-"), d = new Date(Date.UTC(+p[0], +p[1] - 1, +p[2]));
		return d.getUTCFullYear() === +p[0] && d.getUTCMonth() === +p[1] - 1 && d.getUTCDate() === +p[2];
	};

	C.isEmpty = function(c) {
		var chips = C.chips(c);
		return chips.length === 0;
	};

	/* one chip per value: {field, index, kind, value} in field order */
	C.chips = function(c) {
		var out = [], i, j, f, k;
		c = c || {};
		for (i = 0; i < C.FIELDS.length; i++) {
			f = C.FIELDS[i];
			k = C.kind(f);
			if (k === "list" || k === "concept") {
				for (j = 0; c[f] && j < c[f].length; j++) {
					out.push({ field: f, index: j, kind: k, value: c[f][j] });
				}
			} else if (k === "company") {
				for (j = 0; c[f] && j < c[f].length; j++) {
					out.push({ field: f, index: j, kind: k, value: c[f][j][0], alts: c[f][j].slice(1) });
				}
			} else if (k === "date") {
				if (c[f]) {
					out.push({ field: f, index: 0, kind: k, value: c[f] });
				}
			} else if (k === "match") {
				if (c[f] === "any" && c.people && c.people.length > 1) {
					out.push({ field: f, index: 0, kind: k, value: c[f] });
				}
			} else if (c[f] && c[f] !== "any") {
				out.push({ field: f, index: 0, kind: k, value: c[f] });
			}
		}
		return out;
	};

	/* criteria without one value */
	C.remove = function(c, field, index) {
		var o = C.copy(c), k = C.kind(field);
		if (k === "list" || k === "concept" || k === "company") {
			o[field].splice(index, 1);
		} else if (k === "date") {
			o[field] = "";
		} else if (k === "match") {
			o[field] = "all";
		} else if (k) {
			o[field] = "any";
		}
		return C.copy(o);   // match back to all when no content criterion is left
	};

	/*
	 * criteria with one value changed (index < 0: added). Returns null when the value is not acceptable (empty, too
	 * long, not a date, too many values); the caller then keeps the old criteria.
	 */
	C.set = function(c, field, index, value) {
		var o = C.copy(c), k = C.kind(field), v;
		if (k === "list") {
			v = C.trim(value);
			if (!v || v.length > C.maxLen(field)) {
				return null;
			}
			if (index < 0 || index >= o[field].length) {
				if (o[field].length >= C.maxCount(field)) {
					return null;
				}
				if (!has(o[field], v)) {
					o[field].push(v);
				}
			} else {
				o[field][index] = v;
			}
			return o;
		}
		if (k === "company") {
			v = C.trim(value);
			if (!v || v.length > C.MAX_TERM) {
				return null;
			}
			if (index < 0 || index >= o.companies.length) {
				if (o.companies.length >= C.MAX_COMPANIES) {
					return null;
				}
				o.companies.push([v]);
			} else if (o.companies[index][0] !== v) {
				o.companies[index] = [v];   // a changed name: the server looks for its other names again
			}
			return C.copy(o);
		}
		if (k === "concept") {
			v = C.words(value);
			if (!v.length) {
				return null;
			}
			if (index < 0 || index >= o[field].length) {
				if (o[field].length >= C.MAX_CONCEPTS) {
					return null;
				}
				if (!C.hasConcept(o[field], v)) {
					o[field].push(v);
				}
			} else {
				o[field][index] = v;
			}
			return C.copy(o);
		}
		if (k === "date") {
			if (value === "" || value == null) {
				o[field] = "";
				return o;
			}
			return C.validDate(value) ? (o[field] = value, o) : null;
		}
		if (k === "tri") {
			if (value !== "yes" && value !== "no" && value !== "any") {
				return null;
			}
			o[field] = value;
			return o;
		}
		if (k === "folder") {
			if (!has(C.FOLDERS, value)) {
				return null;
			}
			o.folder = value;
			return o;
		}
		if (k === "match") {
			if (value !== "all" && value !== "any") {
				return null;
			}
			o[field] = value;
			return o;
		}
		return null;
	};

	/* the fields one more value can be added to (for the "Add" list) */
	C.addable = function(c) {
		var out = [], i, f, k;
		c = C.copy(c);
		for (i = 0; i < C.FIELDS.length; i++) {
			f = C.FIELDS[i];
			k = C.kind(f);
			if (f === "keywords") {
				continue;   // only the fallback fills it; body text covers the same for the user
			}
			if ((k === "list" && c[f].length < C.maxCount(f)) || (k === "concept" && c[f].length < C.MAX_CONCEPTS) || (k === "company" && c[f].length < C.MAX_COMPANIES)
					|| (k === "date" && !c[f]) || (k === "tri" && c[f] === "any")
					|| (k === "folder" && c.folder === "any") || (k === "match" && c.people.length > 1 && c.people_match === "all")) {
				out.push(f);
			}
		}
		return out;
	};

	/* the choices of a chip that has fixed values */
	C.options = function(field) {
		var k = C.kind(field);
		return k === "tri" ? ["yes", "no"] : k === "folder" ? ["inbox", "sent", "drafts", "archive", "junk", "trash"]
			: k === "match" ? ["any", "all"] : [];
	};

	/* chip label: "From: Peter", "Has attachment", "Folder: Inbox", "From date: 2026-12-07" */
	C.label = function(chip, t) {
		var k = chip.kind;
		if (k === "tri" || k === "match") {
			return t("s_v_" + chip.field + "_" + chip.value);
		}
		if (k === "folder") {
			return t("s_f_folder") + t("colon") + t("s_folder_" + chip.value);
		}
		if (k === "concept") {
			return t("s_f_" + chip.field) + t("colon") + C.words(chip.value).join(" " + C.trim(t("s_or")) + " ");
		}
		if (k === "company") {
			var sep = C.trim(t("s_listSep"));
			sep = sep === "," ? ", " : sep;
			return t("s_f_companies") + t("colon") + chip.value + (chip.alts && chip.alts.length ? " (" + chip.alts.join(sep) + ")" : "");
		}
		return t("s_f_" + chip.field) + t("colon") + chip.value;
	};

	/* the label of a value in an option list */
	C.optionLabel = function(field, value, t) {
		var k = C.kind(field);
		return k === "tri" || k === "match" ? t("s_v_" + field + "_" + value) : t("s_folder_" + value);
	};

	function pad(n) {
		return n < 10 ? "0" + n : String(n);
	}

	/* a result date for the list: "14:05" today, "12-18 09:30" this year, "2025-11-02" before (browser's local time) */
	C.shortDate = function(ms, nowMs) {
		var d = new Date(ms), now = new Date(nowMs || new Date().getTime());
		if (isNaN(d.getTime())) {
			return "";
		}
		if (d.getFullYear() === now.getFullYear() && d.getMonth() === now.getMonth() && d.getDate() === now.getDate()) {
			return pad(d.getHours()) + ":" + pad(d.getMinutes());
		}
		if (d.getFullYear() === now.getFullYear()) {
			return pad(d.getMonth() + 1) + "-" + pad(d.getDate()) + " " + pad(d.getHours()) + ":" + pad(d.getMinutes());
		}
		return d.getFullYear() + "-" + pad(d.getMonth() + 1) + "-" + pad(d.getDate());
	};

	/* a result date in the user's Zimbra time zone: row.local is "yyyy-MM-dd HH:mm" there, today "yyyy-MM-dd" (server) */
	C.rowDate = function(row, today) {
		var l = String(row && row.local || "");
		if (!/^\d{4}-\d{2}-\d{2} \d{2}:\d{2}$/.test(l)) {
			return C.shortDate(row && row.date);
		}
		if (today && l.substring(0, 10) === today) {
			return l.substring(11);
		}
		if (today && l.substring(0, 4) === String(today).substring(0, 4)) {
			return l.substring(5);
		}
		return l.substring(0, 10);
	};
	C.rowFullDate = function(row) {
		var l = String(row && row.local || "");
		return /^\d{4}-\d{2}-\d{2} \d{2}:\d{2}$/.test(l) ? l : C.fullDate(row && row.date);
	};

	C.fullDate = function(ms) {
		var d = new Date(ms);
		return isNaN(d.getTime()) ? "" : d.getFullYear() + "-" + pad(d.getMonth() + 1) + "-" + pad(d.getDate()) + " "
			+ pad(d.getHours()) + ":" + pad(d.getMinutes());
	};

	/* the folder of a result: the label of a system folder, else its own name */
	C.folderLabel = function(row, t) {
		var key = C.SYSTEM_FOLDERS[String(row.folderId)];
		return key ? t(key) : String(row.folder || "");
	};

	/* the notes the server sends (dates_swapped ...) as text keys; unknown ones are left out */
	C.NOTES = ["junk_not_asked", "trash_not_asked", "dates_swapped", "range_capped", "date_out_of_range", "terms_cleaned", "no_archive",
		"terms_to_people", "exclude_capped", "match_not_asked", "match_same_field", "words_cleaned", "year_completed", "signature_capped"];
	/* 1.1.4: per-criterion hints from the server ({code, field, value}); codes only, texts from i18n */
	C.HINTS = ["person_unknown", "role_word_dropped", "folder_inferred_dropped", "date_swapped", "date_dropped", "self_dropped", "folder_to_me_dropped",
		"date_resolved", "name_as_typed", "instructions_ignored", "company_unknown", "signature_word", "signature_only", "signature_included", "company_dropped",
		"person_at_company", "name_part_unknown", "amount_dropped", "company_headers", "company_broadened"];
	C.hints = function(list) {
		var out = [], i, h;
		for (i = 0; list && i < list.length && out.length < 20; i++) {
			h = list[i];
			if (h && has(C.HINTS, h.code) && typeof h.field === "string" && typeof h.value === "string") {
				out.push({ code: h.code, field: h.field, value: C.trim(h.value).substring(0, 100) });
			}
		}
		return out;
	};
	/* 1.1.4: zero-result diagnosis: the criterion a hint offers to leave out (its label) and the criteria without it */
	C.DIAG_FIELDS = ["folder", "has_attachment", "unread", "flagged", "dates", "to", "cc", "from", "people", "companies", "subject_terms", "body_terms"];
	C.diagLabel = function(c, d, t) {
		var f = d.field, sep = ", ";
		if (f === "dates") {
			return t("s_diagDates");
		}
		if (has(C.TRI, f) || f === "folder") {
			return C.label({ field: f, kind: C.kind(f), value: c[f] }, t);
		}
		if (has(C.CONCEPTS, f)) {
			return c[f][d.index] ? C.label({ field: f, kind: "concept", value: c[f][d.index] }, t) : "";
		}
		if (f === "companies") {
			return c[f][d.index] ? C.label({ field: f, kind: "company", value: c[f][d.index][0], alts: c[f][d.index].slice(1) }, t) : "";
		}
		return c[f] && c[f].length ? t("s_f_" + f) + t("colon") + c[f].join(sep) : "";
	};
	C.diagApply = function(c, d) {
		var o = C.copy(c), f = d && d.field;
		if (!has(C.DIAG_FIELDS, f)) {
			return null;
		}
		if (f === "dates") {
			o.after = "";
			o.before = "";
		} else if (has(C.TRI, f) || f === "folder") {
			o[f] = "any";
		} else if (has(C.CONCEPTS, f) || f === "companies") {
			if (typeof d.index !== "number" || !o[f][d.index]) {
				return null;
			}
			o[f].splice(d.index, 1);
		} else {
			o[f] = [];
			if (f === "people") {
				o.people_match = "all";
			}
		}
		return C.copy(o);
	};
	C.diagnosis = function(list) {
		var out = [], i, d;
		for (i = 0; list && i < list.length && out.length < 6; i++) {
			d = list[i];
			if (d && has(C.DIAG_FIELDS, d.field) && typeof d.count === "number" && d.count > 0) {
				out.push({ field: d.field, index: typeof d.index === "number" ? d.index : 0, count: Math.min(d.count, 9999), more: !!d.more,
					approx: !!d.approx });
			}
		}
		return out;
	};

	/* 1.2.0: the count a diagnosis button shows: "50+" (more), "about 12" (cut short by the time budget) */
	C.diagCount = function(d, t) {
		var n = d.count + (d.more ? "+" : "");
		return d.approx && !d.more ? t("s_diagAbout", { 0: n }) : n;
	};

	/* the hint that belongs to a chip (a person searched as a text word), or null */
	C.chipHint = function(hints, chip) {
		var v = chip && chip.value && typeof chip.value !== "string" ? chip.value[0] : chip && chip.value, i;
		for (i = 0; hints && i < hints.length; i++) {
			if ((hints[i].code === "person_unknown" || hints[i].code === "company_unknown") && hints[i].field === chip.field && hints[i].value === v) {
				return hints[i];
			}
			// 1.2.0: a text concept with a word of the user's signature
			if (hints[i].code === "signature_word" && chip.kind === "concept" && chip.field === "body_terms" && has(C.words(chip.value), hints[i].value)) {
				return hints[i];
			}
		}
		return null;
	};
	C.noteKeys = function(notes) {
		var out = [], i;
		for (i = 0; notes && i < notes.length; i++) {
			if (has(C.NOTES, notes[i]) && !has(out, "s_note_" + notes[i])) {
				out.push("s_note_" + notes[i]);
			}
		}
		return out;
	};

	/* the user's time zone as the browser knows it (the server falls back to the account's) */
	C.timeZone = function() {
		try {
			var z = Intl.DateTimeFormat().resolvedOptions().timeZone;
			return typeof z === "string" && /^[A-Za-z][A-Za-z0-9_+\-]*(\/[A-Za-z0-9_+\-]+){0,2}$/.test(z) ? z : "";
		} catch (e) {
			return "";
		}
	};

	/* request bodies */
	C.interpretBody = function(text, lang, tz, anyway) {
		var b = { action: "submit", feature: "search", text: String(text).substring(0, C.MAX_TEXT), lang: lang, tz: tz || "" };
		if (anyway) {
			b.anyway = true;   // 1.2.0: "Search anyway": searched even when the AI says it is not a search
		}
		return b;
	};
	/* 1.2.0: "Search anyway": the sentence as plain keywords (as typed into Zimbra's search box; no AI), like the server's
	   fallback: split at spaces and punctuation, at most 5 words of at most 60 characters, a single letter or digit left out */
	C.KEYWORD_SPLIT = /[\s,.;:!?()\[\]{}<>"'`|\/\\\u3001\uFF0C\u3002\uFF1B\uFF1A\uFF01\uFF1F\u300C\u300D\u300E\u300F\uFF08\uFF09\u3010\u3011\u300A\u300B\u3008\u3009\u30FB\u2026]+/;
	/* a letter or a digit (Latin, Greek, Cyrillic, kana, CJK, Hangul): a token without one is no search word */
	C.WORD_CHAR = /[A-Za-z0-9\u00C0-\u024F\u0370-\u03FF\u0400-\u04FF\u3040-\u30FF\u3400-\u9FFF\uAC00-\uD7AF\uF900-\uFAFF\uFF10-\uFF19\uFF21-\uFF3A\uFF41-\uFF5A]/;
	C.keywordCriteria = function(text) {
		var o = C.blank(), parts = String(text == null ? "" : text).substring(0, C.MAX_TEXT).split(C.KEYWORD_SPLIT), i, w;
		for (i = 0; i < parts.length && o.keywords.length < C.MAX_TERMS; i++) {
			w = C.trim(parts[i]).substring(0, C.MAX_TERM);
			if (w && !/^[A-Za-z0-9]$/.test(w) && C.WORD_CHAR.test(w) && !has(o.keywords, w)) {
				o.keywords.push(w);
			}
		}
		return o;
	};

	/* 1.2.0: a hint line may offer an action: "include signature matches" for a word of the user's signature */
	C.hintAction = function(h) {
		return h && h.code === "signature_word" ? "sigInclude" : h && h.code === "company_headers" ? "companyText" : "";
	};
	C.searchBody = function(c, offset, tz, first, relax, sort, sentence, sigAll, companyText) {
		var off = Math.max(0, Math.min(C.MAX_OFFSET, offset || 0));
		var b = { action: "search", criteria: C.copy(c), offset: off, limit: C.PAGE, tz: tz || "" };
		if (first) {
			b.first = true;   // the first search after the AI step: the server may move a person's name to the people
		}
		if (typeof sentence === "string" && C.trim(sentence)) {
			b.sentence = C.trim(sentence).substring(0, C.MAX_TEXT);   // 1.1.4: for the built-in style baseline query
		}
		if (relax === "none" || relax === "baseline") {
			b.relax = relax;   // "Exact matches only", or the next page of a plain keyword result
		} else if (relax && typeof relax.length === "number" && typeof relax !== "string") {
			b.relax = C.steps(relax);   // the next page of a relaxed result: the same steps
		}
		if (has(C.SORTS, sort) && sort !== "dateDesc") {
			b.sort = sort;
		}
		if (sigAll) {
			b.signature = "include";   // 1.2.0: also mail that has the word only in the user's signature
		}
		if (companyText) {
			b.companyText = true;   // 1.2.2: a company with a verified domain also where only the text mentions it
		}
		return b;
	};

	/* known relaxation steps, each once, in their order */
	C.steps = function(a) {
		var out = [], i;
		for (i = 0; i < C.RELAX_STEPS.length; i++) {
			if (a && has(a, C.RELAX_STEPS[i])) {
				out.push(C.RELAX_STEPS[i]);
			}
		}
		return out;
	};

	/* the fields a relaxation changed (their chips are marked) */
	C.relaxedFields = function(steps) {
		var s = C.steps(steps), out = [];
		if (has(s, "split") || has(s, "any_word")) {
			out = out.concat(["subject_terms", "body_terms", "keywords"]);
		}
		if (has(s, "direction")) {
			out = out.concat(["from", "to", "cc"]);
		}
		if (has(s, "any_person")) {
			out = out.concat(["people", "people_match"]);
		}
		return out;
	};

	/* "Nothing matched exactly; these results use relaxed criteria: any word, sender as correspondent" */
	C.relaxText = function(steps, t) {
		var s = C.steps(steps), names = [], i;
		for (i = 0; i < s.length; i++) {
			names.push(t("s_relax_" + s[i]));
		}
		return names.length ? t("s_relaxed", { 0: names.join(t("s_relaxSep")) }) : "";
	};

	/* a page with results (actions that need one are disabled otherwise) */
	C.hasResults = function(p) {
		return !!(p && p.results && p.results.length);
	};

	/* sort by a column: the same column toggles the direction; a new column starts with its usual direction */
	C.sortFor = function(current, column) {
		var asc = { date: "dateAsc", name: "nameAsc", subj: "subjAsc" }, desc = { date: "dateDesc", name: "nameDesc", subj: "subjDesc" };
		if (!asc[column]) {
			return current;
		}
		if (current === desc[column]) {
			return asc[column];
		}
		if (current === asc[column]) {
			return desc[column];
		}
		return column === "date" ? "dateDesc" : asc[column];
	};

	/* the column a sort order belongs to and its direction: ["date", "desc"] */
	C.sortColumn = function(sort) {
		var m = /^(date|name|subj)(Asc|Desc)$/.exec(has(C.SORTS, sort) ? sort : "dateDesc");
		return [m[1], m[2] === "Asc" ? "asc" : "desc"];
	};

	/* the per-user settings of the search page (zimlet user property "searchPrefs", JSON): checked, never trusted */
	C.prefs = function(raw) {
		var p = {}, o = null;
		try {
			o = raw ? JSON.parse(String(raw).substring(0, 2000)) : null;
		} catch (e) {
			o = null;
		}
		o = o && typeof o === "object" ? o : {};
		p.markRead = o.markRead === true || o.markRead === false ? o.markRead : null;   // null: follow the mail preference
		p.syntax = o.syntax === "open" ? "open" : "closed";   // 1.1.2: collapsed unless the user opened it
		p.sash = typeof o.sash === "number" && o.sash >= 20 && o.sash <= 80 ? Math.round(o.sash) : 50;
		p.sashBottom = typeof o.sashBottom === "number" && o.sashBottom >= 20 && o.sashBottom <= 80 ? Math.round(o.sashBottom) : 40;
		p.pane = has(C.PANES, o.pane) ? o.pane : null;   // null: follow the mail preference
		p.sort = has(C.SORTS, o.sort) ? o.sort : "dateDesc";
		return p;
	};

	/* Zimbra's zimbraPrefMarkMsgRead: 0 now, -1 never, N seconds; returns {on, delay ms} */
	C.markReadDefault = function(pref) {
		var n = parseInt(pref, 10);
		if (isNaN(n)) {
			n = 0;
		}
		return n < 0 ? { on: false, delay: 0 } : { on: true, delay: Math.min(n, 3600) * 1000 };
	};

	/* "Results 51-100" numbers of a page */
	C.range = function(r) {
		var n = r && r.results ? r.results.length : 0;
		return n ? [r.offset + 1, r.offset + n] : [0, 0];
	};
	C.canNext = function(r) {
		return !!(r && r.more && r.offset + C.PAGE <= C.MAX_OFFSET);
	};
	C.canPrev = function(r) {
		return !!(r && r.offset > 0);
	};

	/* a valid message id of a result (the click opens it) */
	C.itemId = function(row) {
		var id = String(row && row.id);
		return /^[1-9][0-9]{0,9}$/.test(id) ? id : null;
	};

	return C;
})();
if (typeof module !== "undefined" && module.exports) { module.exports = JtAiSearchCore; }
