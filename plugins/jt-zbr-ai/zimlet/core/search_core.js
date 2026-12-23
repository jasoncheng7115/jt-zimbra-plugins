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
	C.ADD_GROUPS = [["people", "people_match", "from", "to", "cc", "companies"], ["subject_terms", "body_terms", "amount"], ["exclude_from", "exclude_terms"],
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
	C.FIELDS = ["people", "people_match", "from", "to", "cc", "companies", "subject_terms", "body_terms", "keywords", "amount", "exclude_from", "exclude_terms",
		"after", "before", "has_attachment", "unread", "flagged", "folder"];
	/* 1.2.3: the amount condition: null or {op, value, value2 (between only), currency}; "$" is any dollar, "" any currency */
	C.AMOUNT_OPS = ["gte", "gt", "lte", "lt", "between", "approx"];
	C.CURRENCIES = ["", "$", "\u00a5", "TWD", "USD", "EUR", "JPY", "CNY", "HKD", "GBP", "SGD", "KRW", "AUD", "CAD", "CHF"];
	C.MAX_AMOUNT = 1e13;
	C.MAX_AMOUNT_CHECK = 1000;   // mails read per search (200 per request), and ids sent with one search
	C.AMOUNT_QUERY_IDS = 300;    // ids in the query for "Open in Mail"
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
			: field === "people_match" ? "match" : field === "amount" ? "amount" : "";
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
		return { from: [], to: [], cc: [], people: [], people_match: "all", companies: [], subject_terms: [], body_terms: [], keywords: [], amount: null,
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
		o.amount = C.copyAmount(c.amount);
		if (o.amount && C.contentCount(o) < 2) {
			o.match = "all";   // 1.2.3: any of one criterion is the same as all, and the amount is applied with all only
		}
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
			} else if (k === "amount") {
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
		} else if (k === "amount") {
			o.amount = null;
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
		if (k === "amount") {
			v = typeof value === "string" ? C.parseAmount(value) : C.copyAmount(value);
			if (!v) {
				return null;
			}
			o.amount = v;
			return C.copy(o);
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
					|| ((k === "date" || k === "amount") && !c[f]) || (k === "tri" && c[f] === "any")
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
		if (k === "amount") {
			return t("s_f_amount") + t("colon") + C.amountText(chip.value, t);
		}
		return t("s_f_" + chip.field) + t("colon") + chip.value;
	};

	/* the text a chip's editor starts with */
	C.editText = function(chip) {
		return chip && chip.kind === "amount" ? C.amountInput(chip.value) : chip && chip.value || "";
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
	/* the hints to show: 1.2.3: not "the amount was left out" while it is applied; the broader search of a company when
	   the amount check used it (that key is made here, the server does not send it) */
	C.shownHints = function(s) {
		var out = [], i, h, applied = C.amountApplied(s.criteria), broader = C.amountListed(s) && s.amount.companyText;
		for (i = 0; s.hints && i < s.hints.length; i++) {
			h = s.hints[i];
			if (h.code === "company_headers" && broader) {
				out.push({ code: "company_amount", field: h.field, value: h.value });
			} else if (h.code !== "amount_dropped" || !applied) {
				out.push(h);
			}
		}
		return out;
	};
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

	/* ---- 1.2.3: amount comparison ------------------------------------------------------------------------------------
	 * search (page 1, without the amount) -> searchAmounts (the server reads the amounts of the newest 200 mails found) ->
	 * search with the ids of the matches (the page shown, in any sort; later pages and sorts send the ids again).
	 * The state of a client's search (its object "s"): criteria, page, relax, text, hints, sigAll, companyText, phase, and
	 *   amount   null, or what the check found (amountState)
	 *   base     page 1 without the amount ("Show all results"), baseSort its sort
	 *   pending  page 1 is known but not drawn yet: the amounts are being checked
	 */
	C.amountNum = function(v) {
		return typeof v === "number" && v >= 0 && v <= C.MAX_AMOUNT;
	};
	C.copyAmount = function(a) {
		var o, cur, v;
		if (!a || typeof a !== "object" || !has(C.AMOUNT_OPS, a.op) || !C.amountNum(a.value)) {
			return null;
		}
		cur = a.currency == null ? "" : a.currency;
		if (!has(C.CURRENCIES, cur) || (a.op === "between" && !C.amountNum(a.value2))) {
			return null;
		}
		o = { op: a.op, value: a.value, currency: cur };
		if (a.op === "between") {
			v = a.value2;
			o.value = Math.min(a.value, v);
			o.value2 = Math.max(a.value, v);
		}
		return o;
	};

	/* what may be typed for a currency (upper case; the longer ones first), and its code */
	C.CURRENCY_WORDS = [["NT$", "TWD"], ["US$", "USD"], ["HK$", "HKD"], ["S$", "SGD"], ["A$", "AUD"], ["C$", "CAD"], ["TWD", "TWD"], ["USD", "USD"], ["EUROS", "EUR"], ["EURO", "EUR"], ["DOLLARS", "$"], ["DOLLAR", "$"],
		["EUR", "EUR"], ["JPY", "JPY"], ["CNY", "CNY"], ["HKD", "HKD"], ["GBP", "GBP"], ["SGD", "SGD"], ["KRW", "KRW"], ["AUD", "AUD"], ["CAD", "CAD"],
		["CHF", "CHF"], ["\u20ac", "EUR"], ["\u00a3", "GBP"], ["\u20a9", "KRW"], ["\u5186", "JPY"], ["$", "$"], ["\u00a5", "\u00a5"], ["\u5143", ""]];

	/* takes a currency off the start or the end of p.s into p.cur; false: two different ones */
	C.takeCurrency = function(p) {
		var i, k, w, n, found;
		for (k = 0; k < 2; k++) {
			found = false;
			for (i = 0; !found && i < C.CURRENCY_WORDS.length; i++) {
				w = C.CURRENCY_WORDS[i];
				n = w[0].length;
				if (k ? p.s.length >= n && p.s.substring(p.s.length - n) === w[0] : p.s.substring(0, n) === w[0]) {
					if (p.cur && w[1] && p.cur !== w[1]) {
						return false;
					}
					p.cur = w[1] || p.cur;   // "3000 yuan" in Chinese alone: any currency, as in a sentence
					p.s = C.trim(k ? p.s.substring(0, p.s.length - n) : p.s.substring(n));
					found = true;
				}
			}
		}
		return true;
	};

	/* a typed number: 3000, 3,000, 3.000,50, 3 000, 3'000.5; one separator before exactly three digits groups thousands,
	   else it is the decimal one. NaN when it is none. */
	C.parseNumber = function(text) {
		var s = String(text), dot, comma, dec = "", m = /^(.*[0-9]) ?([KM\u842c\u4e07\u5343])$/.exec(s);
		if (m) {   // 3k, 1.5M, and the Chinese ten thousand and thousand
			return C.parseNumber(m[1]) * (m[2] === "K" || m[2] === "\u5343" ? 1000 : m[2] === "M" ? 1000000 : 10000);
		}
		if (s.length > 30 || !/^[0-9]/.test(s)) {
			return NaN;
		}
		if (/^[0-9]{1,3}([ '][0-9]{3})+([.,][0-9]{1,4})?$/.test(s)) {
			s = s.replace(/[ ']/g, "");
			m = /^([0-9]+)[.,]([0-9]+)$/.exec(s);
			return m ? parseFloat(m[1] + "." + m[2]) : parseFloat(s);
		}
		dot = s.lastIndexOf(".");
		comma = s.lastIndexOf(",");
		if (dot >= 0 && comma >= 0) {
			dec = dot > comma ? "." : ",";
		} else if ((dot >= 0 || comma >= 0) && s.split(dot >= 0 ? "." : ",").length === 2 && !/^[1-9][0-9]{0,2}[.,][0-9]{3}$/.test(s)) {
			dec = dot >= 0 ? "." : ",";
		}
		if (dec) {
			m = s.split(dec);
			if (m.length !== 2 || !/^[0-9]{1,8}$/.test(m[1])) {
				return NaN;
			}
			s = m[0];
			dec = "." + m[1];
		}
		if (!/^[0-9]+$/.test(s) && !/^[0-9]{1,3}(,[0-9]{2,3})*,[0-9]{3}$/.test(s) && !/^[0-9]{1,3}(\.[0-9]{3})+$/.test(s)) {
			return NaN;
		}
		return parseFloat(s.replace(/[.,]/g, "") + dec);
	};

	/* the amount as typed in the chip's editor: ">= 3000 EUR", ">3000", "<= 5000", "3000-5000 USD", "~3000"; else null */
	C.parseAmount = function(text) {
		var ops = { ">=": "gte", "=>": "gte", ">": "gt", "<=": "lte", "=<": "lte", "<": "lt", "~": "approx" }, m, parts, a, b, p = { s: "", cur: "" };
		// full-width characters of an input method, and the usual signs for the same
		p.s = String(text == null ? "" : text).substring(0, 200).replace(/[\uff01-\uff5e]/g, function(c) {
			return String.fromCharCode(c.charCodeAt(0) - 0xfee0);
		}).replace(/\uffe5/g, "\u00a5").replace(/\u2265/g, ">=").replace(/\u2264/g, "<=").replace(/[\u301c\u2248]/g, "~").replace(/[\u2013\u2014]/g, "-");
		p.s = C.trim(p.s).toUpperCase();
		if (!p.s || p.s.length > C.MAX_TERM) {
			return null;
		}
		m = /^([A-Z$\u00a5\u20ac\u00a3\u20a9]*) ?(>=|=>|<=|=<|>|<|~) ?(.*)$/.exec(p.s);
		if (m) {
			// "EUR >= 3000": the currency before the sign goes to the number
			a = { s: m[1] + m[3], cur: "" };
			b = m[1] ? { s: m[1], cur: "" } : null;
			if ((b && (!C.takeCurrency(b) || b.s)) || !C.takeCurrency(a)) {
				return null;
			}
			return C.copyAmount({ op: ops[m[2]], value: C.parseNumber(a.s), currency: a.cur });
		}
		parts = p.s.split(/ ?[~\-] ?/);
		if (parts.length !== 2) {
			return null;
		}
		a = { s: parts[0], cur: "" };
		b = { s: parts[1], cur: "" };
		if (!C.takeCurrency(a) || !C.takeCurrency(b) || (a.cur && b.cur && a.cur !== b.cur)) {
			return null;
		}
		return C.copyAmount({ op: "between", value: C.parseNumber(a.s), value2: C.parseNumber(b.s), currency: a.cur || b.cur });
	};

	/* the amount as text for the editor (parseAmount reads it back) */
	C.amountInput = function(a) {
		var signs = { gte: ">= ", gt: "> ", lte: "<= ", lt: "< ", between: "", approx: "~" };
		a = C.copyAmount(a);
		return a ? signs[a.op] + C.amountPlain(a.value) + (a.op === "between" ? "-" + C.amountPlain(a.value2) : "") + (a.currency ? " " + a.currency : "") : "";
	};
	/* without separators; three decimals would read as thousands ("3.125") */
	C.amountPlain = function(n) {
		return n === Math.floor(n) ? String(n) : n.toFixed(2);
	};
	C.amountNumber = function(n) {
		var p = C.amountPlain(n).split(".");
		return p[0].replace(/(\d)(?=(\d{3})+$)/g, "$1,") + (p.length > 1 ? "." + p[1] : "");
	};

	/* a text with its {0}, {1}: also when t() takes no arguments */
	C.fill = function(text, args) {
		return String(text).replace(/\{([0-9])\}/g, function(m, k) {
			return args[k] === undefined ? m : String(args[k]);
		});
	};
	/* "at least EUR 3,000", "3,000 EUR ..." in the word order of the language */
	C.amountText = function(a, t) {
		var n, o = C.copyAmount(a);
		if (!o) {
			return "";
		}
		n = C.amountNumber(o.value);
		if (o.op === "between") {
			n = C.fill(t("s_amount_between"), [n, C.amountNumber(o.value2)]);
		}
		if (o.currency) {
			n = o.currency.length === 1 ? o.currency + n : C.fill(t("s_amountCur"), [n, o.currency]);
		}
		return o.op === "between" ? n : C.fill(t("s_amount_" + o.op), [n]);
	};

	/* the amount is part of the search: set, and every criterion must match */
	C.amountApplied = function(c) {
		return !!(c && c.amount && c.match !== "any");
	};
	/* the chip of an amount that is not applied (match = any) */
	C.amountOff = function(c, chip) {
		return !!(chip && chip.kind === "amount" && !C.amountApplied(c));
	};

	/* ids: every id read as a match or as unclear, newest scan first; matches / unclear: [{id, text}] / [id] */
	C.amountState = function() {
		return { matches: [], unclear: [], ids: [], checked: 0, left: 0, more: false, capped: false, cursor: null, lo: "", hi: "", mixed: false, currency: "",
			companyText: false, showUnclear: false, showAll: false, failed: false, nextFailed: false };
	};
	C.amountId = function(v) {
		return typeof v === "number" && v === Math.floor(v) && v > 0 && v <= 2147483647;
	};
	C.amountCount = function(v) {
		return typeof v === "number" && v > 0 && v < 1e9 ? Math.floor(v) : 0;
	};
	/* the text of a match; "" when the mail is none */
	C.amountOf = function(a, id) {
		var i;
		for (i = 0; a && i < a.matches.length; i++) {
			if (String(a.matches[i].id) === String(id)) {
				return a.matches[i].text;
			}
		}
		return "";
	};
	/* the value and the currency sign of an amount text of the server ("EUR 3,250.00", "NT$ 35,000") */
	C.shownValue = function(text) {
		return parseFloat(String(text).replace(/[^0-9.]/g, ""));
	};
	C.shownUnit = function(text) {
		return String(text).replace(/[0-9.,\s]/g, "");
	};
	C.amountRange = function(a, lo, hi, first) {
		if (!lo || !hi || (!first && (a.mixed || C.shownUnit(lo) !== C.shownUnit(a.lo)))) {
			a.mixed = true;
			a.lo = a.hi = "";
			return;
		}
		a.lo = first || C.shownValue(lo) < C.shownValue(a.lo) ? lo : a.lo;
		a.hi = first || C.shownValue(hi) > C.shownValue(a.hi) ? hi : a.hi;
	};

	/* one answer of searchAmounts added to the state (its numbers are those of this request) */
	C.amountMerge = function(a, d) {
		var i, m, first = !a.matches.length, seen = {}, list = d && d.matches || [], un = d && d.unclear || [];
		for (i = 0; i < a.ids.length; i++) {
			seen["m" + a.ids[i]] = true;
		}
		for (i = 0; i < list.length && a.matches.length < C.MAX_AMOUNT_CHECK && a.ids.length < 2 * C.MAX_AMOUNT_CHECK; i++) {
			m = list[i];
			if (m && C.amountId(m.id) && !seen["m" + m.id]) {
				seen["m" + m.id] = true;
				a.ids.push(m.id);
				a.matches.push({ id: m.id, text: C.trim(typeof m.text === "string" ? m.text : "").substring(0, 60) });
			}
		}
		for (i = 0; i < un.length && a.unclear.length < C.MAX_AMOUNT_CHECK && a.ids.length < 2 * C.MAX_AMOUNT_CHECK; i++) {
			if (C.amountId(un[i]) && !seen["m" + un[i]]) {
				seen["m" + un[i]] = true;
				a.ids.push(un[i]);
				a.unclear.push(un[i]);
			}
		}
		if (list.length && a.matches.length) {
			C.amountRange(a, typeof d.lo === "string" ? d.lo : "", typeof d.hi === "string" ? d.hi : "", first);
		}
		a.checked += C.amountCount(d && d.checked);
		a.left += C.amountCount(d && d.left);
		a.cursor = d && d.cursor && typeof d.cursor === "object" ? d.cursor : null;
		a.more = !!(d && d.more === true);
		a.capped = !!(d && d.capped === true);
		a.currency = d && typeof d.currency === "string" && has(C.CURRENCIES, d.currency) ? d.currency : a.currency;
		a.companyText = a.companyText || !!(d && d.companyText === true);
		return a;
	};

	/* the ids of the list: the matches, with the unclear mails when asked for; the newest scan first, at most 1000 */
	C.amountIds = function(a) {
		var out = [], i, match = {};
		for (i = 0; a && i < a.matches.length; i++) {
			match["m" + a.matches[i].id] = true;
		}
		for (i = 0; a && i < a.ids.length && out.length < C.MAX_AMOUNT_CHECK; i++) {
			if (a.showUnclear || match["m" + a.ids[i]] === true) {
				out.push(a.ids[i]);
			}
		}
		return out;
	};
	/* the list shows the mails with a matching amount (not all results) */
	C.amountListed = function(s) {
		return !!(s.amount && !s.amount.failed && !s.amount.showAll && s.amount.matches.length && C.amountApplied(s.criteria));
	};
	C.amountCanNext = function(a) {
		return !!(a && a.more && a.cursor && a.checked < C.MAX_AMOUNT_CHECK);
	};

	/* a new sentence, a changed criterion, "Exact matches only" ...: nothing of the last check is used again */
	C.amountReset = function(s) {
		s.amount = null;
		s.base = null;
		s.baseSort = "";
		s.pending = false;
	};
	/* the page to draw: none while the amounts of page 1 are being checked */
	C.listPage = function(s) {
		return s.pending ? null : s.page;
	};
	/* a search is on its way: match and the amount buttons are disabled */
	C.busy = function(s) {
		return s.phase === "interpreting" || s.phase === "searching" || s.phase === "amounts";
	};

	/* the relaxation of a page: what its next page (and the amount check) has to ask for */
	C.pageRelax = function(mode, page) {
		return mode === "none" ? "none" : page && page.baseline ? "baseline" : page && page.relaxed && page.relaxed.length ? page.relaxed : null;
	};

	/* a search starts: its request; ids (searchIds): the page of the mails with a matching amount */
	C.searchIds = function(s) {
		return C.amountListed(s) ? C.amountIds(s.amount) : null;
	};
	C.searchStart = function(s, offset, tz, sort, first, ids) {
		s.phase = "searching";
		s.error = null;
		s.status = 0;
		if (ids) {
			return C.idsBody(ids, offset, tz, sort, s.criteria.folder);
		}
		if (!offset) {
			s.companyCount = null;   // counted again with every search that is not a next page
		}
		return C.searchBody(s.criteria, offset, tz, first, C.pageRelax(s.relax, offset > 0 ? s.page : null), sort, s.text, s.sigAll, s.companyText);
	};
	/* folder: mails moved to Junk or Trash since the check are left out, unless that folder is searched */
	C.idsBody = function(ids, offset, tz, sort, folder) {
		return { action: "search", ids: ids.slice(0, C.MAX_AMOUNT_CHECK), offset: Math.max(0, Math.min(C.MAX_OFFSET, offset || 0)), limit: C.PAGE,
			tz: tz || "", sort: has(C.SORTS, sort) ? sort : "dateDesc",
			folder: has(C.FOLDERS, folder) ? folder : "any" };
	};

	/* the answer of a search; returns "scan" when the amounts of the mails found are to be checked now */
	/* 1.2.3: the hints shown and those of a new answer, each once; those every first page sends again (first: true) are not
	   kept from the search before, so a hint about a criterion that was changed or removed goes away */
	C.HINTS_PER_SEARCH = ["company_headers", "signature_word", "signature_only", "signature_included"];
	C.mergeHints = function(old, add, first) {
		var out = [], seen = {}, i, h, k, all = (old || []).concat(add || []), n = (old || []).length;
		for (i = 0; i < all.length && out.length < 20; i++) {
			h = all[i];
			k = h.code + "\n" + h.field + "\n" + h.value;
			if (seen[k] !== true && !(first && i < n && has(C.HINTS_PER_SEARCH, h.code))) {
				seen[k] = true;
				out.push(h);
			}
		}
		return out;
	};
	/* 409: the mail server still works on the request before (it ends soon): asked again after this many ms, 0: no more */
	C.retryAfter = function(status, tries) {
		return status === 409 && tries < 6 ? 400 + tries * 300 : 0;
	};
	C.searchDone = function(s, status, d, offset, sort, ids) {
		s.phase = "done";
		if (status !== 200 || !d || !d.results) {
			return C.searchFailed(s, status, d, sort, ids);
		}
		if (ids) {
			s.pending = false;
			if (s.amount) {
				s.amount.pageFailed = false;
				s.amount.shownUnclear = s.amount.showUnclear;   // what the list has: the state to go back to when the next one fails
			}
			s.page = C.idsPage(s.base, d, ids.length);
			return "";
		}
		s.page = d;
		s.criteria = C.copy(d.criteria);
		if (d.companyBroadened === true) {
			s.companyText = true;   // 1.2.2: the next pages search the same way
		}
		if (d.companyText && typeof d.companyText.count === "number") {
			s.companyCount = d.companyText;   // 1.2.2: the broader search's count (page 1), kept for the button on later pages
		}
		s.hints = C.mergeHints(s.hints, C.hints(d.hints), !offset);
		if (!offset) {
			s.base = d;
			s.baseSort = sort;
			if (!s.amount && C.amountApplied(s.criteria) && C.hasResults(d)) {
				s.pending = true;
				return "scan";
			}
		}
		return "";
	};
	/* page 1 without the amount is shown when the page of the matches cannot be loaded */
	C.searchFailed = function(s, status, d, sort, ids) {
		s.pending = false;
		if (ids && s.amount && s.page && s.page.mailIds) {
			s.amount.pageFailed = true;
			s.amount.showUnclear = s.amount.shownUnclear === true;   // a sort or a next page that failed: the list shown and what is known stay
			return "";
		}
		s.page = null;
		if (ids) {
			s.amount = C.amountState();
			s.amount.failed = true;
			if (s.base && s.baseSort === sort) {
				s.page = s.base;
				return "";
			}
		}
		s.error = d && d.error ? d.error : status ? "internal" : "network";
		return "";
	};
	/* the page of the matches: its rows and paging; everything about the criteria stays that of page 1 */
	C.idsPage = function(base, d, count) {
		var o = {}, k;
		for (k in base) {
			if (Object.prototype.hasOwnProperty.call(base, k)) {
				o[k] = base[k];
			}
		}
		o.results = d.results;
		o.offset = d.offset || 0;
		o.more = d.more === true;
		o.capped = d.capped === true;
		o.today = d.today || o.today;
		o.mailQuery = typeof d.query === "string" ? d.query : "";
		o.mailIds = count;
		return o;
	};
	/* "Open in Mail": the query to run, and the text of its tooltip */
	C.openQuery = function(p) {
		return p ? p.mailIds ? p.mailQuery : p.query || "" : "";
	};
	C.openTipKey = function(p) {
		return p && p.mailIds > C.AMOUNT_QUERY_IDS ? "s_amountOpenTip" : "s_btnOpenInMailTip";
	};

	/* the amount check starts (or goes on with the older mails): its request */
	C.amountStart = function(s, tz) {
		var a = s.amount && !s.amount.failed ? s.amount : null;
		s.phase = "amounts";
		s.error = null;
		s.status = 0;
		return C.searchAmountsBody(s.criteria, tz, C.pageRelax(s.relax, s.base), s.text, s.sigAll, s.companyText || !!(a && a.companyText),
			!!(s.base && s.base.signatureOnly), a ? a.cursor : null);
	};
	C.searchAmountsBody = function(c, tz, relax, sentence, sigAll, companyText, signatureOnly, cursor) {
		var b = C.searchBody(c, 0, tz, false, relax, null, sentence, sigAll, companyText);
		b.action = "searchAmounts";
		delete b.offset;
		delete b.limit;
		if (signatureOnly) {
			b.signatureOnly = true;
		}
		b.cursor = cursor || null;
		return b;
	};
	/* the answer of the check; returns what to do next: "search" (load the page to show) or "draw" */
	C.amountDone = function(s, status, d, sort) {
		var ok = status === 200 && !!d && !!d.matches && typeof d.matches.length === "number", a = s.amount && !s.amount.failed ? s.amount : null;
		var before = C.amountListed(s) ? C.amountIds(a).length : 0;
		s.phase = "done";
		if (!ok && a) {
			a.nextFailed = true;   // what is known stays
		} else {
			s.amount = a = a || C.amountState();
			a.nextFailed = false;
			if (ok) {
				C.amountMerge(a, d);
			}
			a.failed = !a.checked;
		}
		if (C.amountListed(s) && C.amountIds(a).length !== before) {
			return "search";
		}
		s.pending = false;
		return s.page ? "draw" : C.showBase(s, sort);
	};
	C.showBase = function(s, sort) {
		if (s.base && s.baseSort === sort) {
			s.page = s.base;
			return "draw";
		}
		return "search";
	};

	/* a button of the line under the chips; returns "scan", "search" or "draw" */
	C.amountAction = function(s, id, sort) {
		var a = s.amount;
		if (!a || C.busy(s)) {
			return "";
		}
		if (id === "check" || id === "next") {
			return "scan";
		}
		a.pageFailed = false;
		a.showUnclear = id === "unclear";
		a.showAll = id === "all";
		return a.showAll ? C.showBase(s, sort) : "search";
	};

	/* sentences in a row: a space between them, but not after a full-width stop */
	C.sentences = function(list) {
		var out = "", i;
		for (i = 0; i < list.length; i++) {
			out += (out && !/\u3002$/.test(out) ? " " : "") + list[i];
		}
		return out;
	};
	/* the line under the chips: {text, busy, disabled, buttons: [{id, label}]}, or null; from numbers only */
	C.amountLine = function(s, t) {
		var a = s.amount, text = [], checking = s.phase === "amounts" || s.pending, o;
		if (!C.amountApplied(s.criteria) || (!a && !checking)) {
			return null;
		}
		if (a && !a.failed && !s.pending) {
			text = C.amountSummary(a, t, C.hasResults(s.page));
		} else if (!checking) {
			text = [t("s_amountFailed")];
		}
		if (checking) {
			text.push(t("s_amountChecking"));
		}
		o = { text: C.sentences(text), busy: checking, disabled: C.busy(s), buttons: [] };
		if (a && !s.pending) {
			o.buttons = C.amountButtons(a, t);
		}
		return o;
	};
	C.amountSummary = function(a, t, shown) {
		var n = a.matches.length, all = !a.more && !a.capped, out = [], m;
		if (!n) {
			out.push(C.fill(t(all ? "s_amountNoneAll" : "s_amountNone"), [a.checked]));
			if (a.unclear.length) {
				out.push(C.fill(t("s_amountUnread"), [a.unclear.length]));
			}
		} else {
			m = C.fill(t(!a.lo ? "s_amountN" : a.lo === a.hi ? "s_amountNOne" : "s_amountNRange"), [n, a.lo, a.hi]);
			out.push(C.fill(t(all ? "s_amountAll" : "s_amountSome"), [a.checked, m]));
		}
		if (shown && (!n || a.showAll)) {
			out.push(t("s_amountAllShown"));
		}
		if (n && a.showUnclear) {
			out.push(C.fill(t("s_amountUnclearShown"), [Math.max(0, C.amountIds(a).length - n)]));
		}
		if (a.nextFailed) {
			out.push(t("s_amountNextFailed"));
		}
		if (a.pageFailed) {
			out.push(t("s_amountPageFailed"));
		}
		return out;
	};
	C.amountButtons = function(a, t) {
		var out = [], n = a.matches.length;
		if (a.failed) {
			return [{ id: "check", label: t("s_amountCheck") }];
		}
		if (n && (a.showUnclear || a.showAll)) {
			out.push({ id: "only", label: t("s_amountOnly") });
		}
		if (n && !a.showUnclear && !a.showAll && a.unclear.length) {
			out.push({ id: "unclear", label: C.fill(t(a.currency ? "s_amountUnclearCur" : "s_amountUnclear"), [a.unclear.length, a.currency]) });
		}
		if (C.amountCanNext(a)) {
			out.push({ id: "next", label: t("s_amountNext") });
		}
		if (n && !a.showAll) {
			out.push({ id: "all", label: t("s_amountShowAll") });
		}
		return out;
	};

	return C;
})();
if (typeof module !== "undefined" && module.exports) { module.exports = JtAiSearchCore; }
