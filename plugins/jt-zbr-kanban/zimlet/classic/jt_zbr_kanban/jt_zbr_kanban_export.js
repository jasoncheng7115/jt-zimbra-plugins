/*
 * jt-zbr-kanban Classic: export of what is shown (board or Gantt) as .xlsx, .ods or .csv, built in the browser:
 * a small ZIP writer (stored entries + CRC-32), Office Open XML and OpenDocument spreadsheet XML. No library.
 *
 * Safety: task text can come from other people (shared lists). Every text cell is written as a string
 * (inlineStr / office:value-type="string"), never as a formula; CSV cells starting with = + - @ tab or CR get a
 * leading apostrophe; all XML is escaped and characters not allowed in XML 1.0 are dropped.
 *
 * JtKbExport.build(format, model) -> { bytes: Uint8Array, mime, ext }
 *   model = {
 *     title, subtitle, sheetList, sheetGantt, font,
 *     accent: "RRGGBB",
 *     columns: [{ key, label, width, type: "text" | "date" | "pct" | "wrap" }],
 *     rows: [{ group: "name", depth } | { cells: { key: value }, depth }],   value: string, "YYYY-MM-DD" (date), 0..100 (pct)
 *     gantt: null | { from, to, unit: "day" | "week" | "month", today, nameLabel, monthFormat: "{0} year {1} month {2} name",
 *                     monthShortFormat: "{0} month {1} name", monthNames: [12 short names],
 *                     rows: [{ group, depth } | { name, depth, start, due, state, milestone }] }
 *   depth: tree level (Gantt with nested lists) - written as a cell indent (xlsx indent, ods left margin), not as spaces
 *   }
 * ES3 only (Zimbra compiles Classic zimlet scripts with an old parser).
 */
var JtKbExport = (function() {

	/* ---------------- text helpers ---------------- */

	// drop characters XML 1.0 does not allow (control characters, lone surrogates, U+FFFE/U+FFFF)
	function xmlSafe(s) {
		s = s === null || s === undefined ? "" : String(s);
		var out = [], i, c, n;
		for (i = 0; i < s.length; i++) {
			c = s.charCodeAt(i);
			if (c === 9 || c === 10 || c === 13 || (c >= 32 && c < 0xd800) || (c >= 0xe000 && c <= 0xfffd)) {
				out.push(s.charAt(i));
			} else if (c >= 0xd800 && c <= 0xdbff && i + 1 < s.length) {
				n = s.charCodeAt(i + 1);
				if (n >= 0xdc00 && n <= 0xdfff) {
					out.push(s.charAt(i), s.charAt(i + 1));
					i++;
				}
			}
		}
		return out.join("");
	}

	function esc(s) {
		return xmlSafe(s).replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");
	}

	function utf8(s) {
		var out = [], i, c, d;
		for (i = 0; i < s.length; i++) {
			c = s.charCodeAt(i);
			if (c >= 0xd800 && c <= 0xdbff && i + 1 < s.length) {
				d = s.charCodeAt(i + 1);
				if (d >= 0xdc00 && d <= 0xdfff) {
					c = 0x10000 + ((c - 0xd800) << 10) + (d - 0xdc00);
					i++;
				}
			}
			if (c < 0x80) {
				out.push(c);
			} else if (c < 0x800) {
				out.push(0xc0 | (c >> 6), 0x80 | (c & 63));
			} else if (c < 0x10000) {
				out.push(0xe0 | (c >> 12), 0x80 | ((c >> 6) & 63), 0x80 | (c & 63));
			} else {
				out.push(0xf0 | (c >> 18), 0x80 | ((c >> 12) & 63), 0x80 | ((c >> 6) & 63), 0x80 | (c & 63));
			}
		}
		return out;
	}

	function pad(n) {
		return (n < 10 ? "0" : "") + n;
	}

	function dayNum(ymd) {
		var m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(ymd || "");
		return m ? Math.round(Date.UTC(+m[1], +m[2] - 1, +m[3]) / 86400000) : null;
	}

	function ymdOf(n) {
		var d = new Date(n * 86400000);
		return d.getUTCFullYear() + "-" + pad(d.getUTCMonth() + 1) + "-" + pad(d.getUTCDate());
	}

	// Excel serial date (1900 date system, days since 1899-12-30)
	function serial(ymd) {
		var n = dayNum(ymd);
		return n === null ? null : n + 25569;
	}

	/* ---------------- ZIP (stored, CRC-32) ---------------- */

	var CRC_TABLE = null;

	function crc32(bytes) {
		var i, k, c;
		if (!CRC_TABLE) {
			CRC_TABLE = [];
			for (i = 0; i < 256; i++) {
				c = i;
				for (k = 0; k < 8; k++) {
					c = (c & 1) ? (0xedb88320 ^ (c >>> 1)) : (c >>> 1);
				}
				CRC_TABLE.push(c >>> 0);
			}
		}
		c = 0xffffffff;
		for (i = 0; i < bytes.length; i++) {
			c = CRC_TABLE[(c ^ bytes[i]) & 255] ^ (c >>> 8);
		}
		return (c ^ 0xffffffff) >>> 0;
	}

	function u16(a, v) { a.push(v & 255, (v >>> 8) & 255); }
	function u32(a, v) { a.push(v & 255, (v >>> 8) & 255, (v >>> 16) & 255, (v >>> 24) & 255); }

	// files: [{ name, data: string (UTF-8) }] in order (ODF needs "mimetype" first)
	function zip(files) {
		var parts = [], central = [], offset = 0, i, f, name, data, crc, head, d = new Date();
		var dosTime = (d.getHours() << 11) | (d.getMinutes() << 5) | (d.getSeconds() >> 1);
		var dosDate = ((d.getFullYear() - 1980) << 9) | ((d.getMonth() + 1) << 5) | d.getDate();
		for (i = 0; i < files.length; i++) {
			f = files[i];
			name = utf8(f.name);
			data = utf8(f.data);
			crc = crc32(data);
			head = [];
			u32(head, 0x04034b50); u16(head, 20); u16(head, 0x0800); u16(head, 0);
			u16(head, dosTime); u16(head, dosDate); u32(head, crc); u32(head, data.length); u32(head, data.length);
			u16(head, name.length); u16(head, 0);
			parts.push(head, name, data);
			var c = [];
			u32(c, 0x02014b50); u16(c, 20); u16(c, 20); u16(c, 0x0800); u16(c, 0);
			u16(c, dosTime); u16(c, dosDate); u32(c, crc); u32(c, data.length); u32(c, data.length);
			u16(c, name.length); u16(c, 0); u16(c, 0); u16(c, 0); u16(c, 0); u32(c, 0); u32(c, offset);
			central.push(c, name);
			offset += head.length + name.length + data.length;
		}
		var size = 0;
		for (i = 0; i < central.length; i++) { size += central[i].length; }
		var end = [];
		u32(end, 0x06054b50); u16(end, 0); u16(end, 0); u16(end, files.length); u16(end, files.length);
		u32(end, size); u32(end, offset); u16(end, 0);
		var all = parts.concat(central, [end]), total = 0, pos = 0, j;
		for (i = 0; i < all.length; i++) { total += all[i].length; }
		var out = typeof Uint8Array !== "undefined" ? new Uint8Array(total) : [];
		for (i = 0; i < all.length; i++) {
			for (j = 0; j < all[i].length; j++) {
				out[pos++] = all[i][j];
			}
		}
		return out;
	}

	/* ---------------- styles shared by both formats ---------------- */

	// a style = { b: bold, i: italic, sz: font size, fc: font colour, bg: fill "RRGGBB", al: left|center|right,
	//             wrap, bd: "thin" (grey all round) | "bottom" | "gap" (white band above and below: Gantt bars stay apart),
	//             wk: grey line on the left (week start in the Gantt day scale), num: "date" | "pct",
	//             vt: top-aligned (else centred), ind: tree depth 1..7 (left aligned; about 16 px per level like the Gantt: xlsx indent 2 per level, ods 12 pt) }
	function StyleSet() {
		this.list = [];
		this.index = {};
	}
	StyleSet.prototype.id = function(s) {
		var key = JSON.stringify(s || {});
		if (this.index[key] === undefined) {
			this.index[key] = this.list.length;
			this.list.push(s || {});
		}
		return this.index[key];
	};

	function mixHex(hex, t) {   // towards white
		var r = parseInt(hex.substr(0, 2), 16), g = parseInt(hex.substr(2, 2), 16), b = parseInt(hex.substr(4, 2), 16);
		function h(v) { v = Math.round(v + (255 - v) * t); return (v < 16 ? "0" : "") + v.toString(16).toUpperCase(); }
		return h(r) + h(g) + h(b);
	}

	// tree depth for a cell indent (Excel allows indent 0..15, two per level)
	function indent(depth) {
		depth = Math.floor(+depth || 0);
		return depth > 0 ? Math.min(depth, 7) : 0;
	}

	// column width (characters) that shows a header label next to the filter button; CJK characters count double
	function labelWidth(t) {
		var w = 0, i, c;
		t = String(t || "");
		for (i = 0; i < t.length; i++) {
			c = t.charCodeAt(i);
			w += c >= 0x1100 ? 2.1 : 1.15;
		}
		return Math.ceil(w + 5);
	}

	var STATE_FILL = { overdue: "8B1A1A", today: "D32F2F", tomorrow: "D6336C", week: "E8710A", later: "1A66C2", none: "9AA5B1",
		comp: "B8C0C8" };

	/*
	 * Lay out both sheets once (cells with style ids); the writers only serialise.
	 * Sheet = { name, cols: [width chars], colStyles: [style id|null], rows: [{ height, cells: [{ v, t, s, span }] }],
	 *           freezeRow, freezeCol, filter: { r1, c1, r2, c2 } | null, merges: [[r, c, r2, c2]], printTitleRows, landscape,
	 *           dataBar: { col, r1, r2 } | null }
	 * cell t: "s" string, "d" date (v = YYYY-MM-DD), "p" percent (v = 0..100), "e" empty (style only)
	 */
	function layout(model) {
		var st = new StyleSet(), accent = /^[0-9A-Fa-f]{6}$/.test(model.accent || "") ? model.accent.toUpperCase() : "1A66C2";
		var font = model.font || "Calibri";
		var S = {
			title: st.id({ b: 1, sz: 15, fc: accent }),
			sub: st.id({ i: 1, fc: "5F6B76" }),
			head: st.id({ b: 1, bg: accent, fc: "FFFFFF", al: "center", bd: "thin" }),
			group: st.id({ b: 1, bg: "E6E9ED", bd: "bottom" })
		};
		var cols = model.columns, list = { name: model.sheetList, cols: [], colStyles: [], rows: [], merges: [], freezeRow: 3, freezeCol: 0,
			printTitleRows: 3, landscape: true, dataBar: null, noGrid: true }, i, j, r, row, c, v;
		var nc = cols.length;
		for (j = 0; j < nc; j++) {
			var cw = cols[j].key === "subject" ? Math.max(cols[j].width || 0, 56) : cols[j].width || 14;
			list.cols.push(Math.max(cw, labelWidth(cols[j].label)));
			list.colStyles.push(null);
		}
		list.rows.push({ height: 24, cells: [{ v: model.title, t: "s", s: S.title }] });
		list.merges.push([0, 0, 0, nc - 1]);
		list.rows.push({ cells: [{ v: model.subtitle || "", t: "s", s: S.sub }] });
		list.merges.push([1, 0, 1, nc - 1]);
		row = { height: 22, cells: [] };
		for (j = 0; j < nc; j++) { row.cells.push({ v: cols[j].label, t: "s", s: S.head }); }
		list.rows.push(row);
		var zebra = 0;
		for (i = 0; i < model.rows.length; i++) {
			r = model.rows[i];
			if (r.group !== undefined) {
				row = { cells: [{ v: r.group, t: "s", s: indent(r.depth) ? st.id({ b: 1, bg: "E6E9ED", bd: "bottom", al: "left", ind: indent(r.depth) }) : S.group }] };
				for (j = 1; j < nc; j++) { row.cells.push({ t: "e", s: S.group }); }
				list.merges.push([list.rows.length, 0, list.rows.length, nc - 1]);
				list.rows.push(row);
				zebra = 0;
				continue;
			}
			zebra++;
			var bg = zebra % 2 === 0 ? "F6F8FA" : null;
			row = { cells: [] };
			for (j = 0; j < nc; j++) {
				v = r.cells[cols[j].key];
				var base = { bd: "bottom" };
				if (bg) { base.bg = bg; }
				if (cols[j].type === "date") {
					base.num = "date";
					base.al = "center";
					row.cells.push(v ? { v: v, t: "d", s: st.id(base) } : { t: "e", s: st.id(base) });
				} else if (cols[j].type === "pct") {
					base.num = "pct";
					base.al = "right";
					row.cells.push(v === null || v === undefined || v === "" ? { t: "e", s: st.id(base) } : { v: +v, t: "p", s: st.id(base) });
				} else {
					if (cols[j].type === "wrap") { base.wrap = 1; }
					if (cols[j].type === "center") { base.al = "center"; }
					if (cols[j].key === "subject" && indent(r.depth)) { base.al = "left"; base.ind = indent(r.depth); }
					if (cols[j].key === "list") { base.fc = "6B7785"; }   // repeated on every row (for filters): kept quiet
					row.cells.push({ v: v === null || v === undefined ? "" : String(v), t: "s", s: st.id(base) });
				}
			}
			list.rows.push(row);
		}
		list.filter = { r1: 2, c1: 0, r2: Math.max(2, list.rows.length - 1), c2: nc - 1 };
		var sheets = [list];

		var g = model.gantt;
		if (g) {
			var from = dayNum(g.from), to = dayNum(g.to), today = dayNum(g.today), unit = g.unit || "day";
			var names = g.monthNames || [];
			var monthText = function(y, m) {
				return String(g.monthFormat || "{0}-{1}").replace("{0}", y).replace("{1}", m).replace("{2}", names[m - 1] || m);
			};
			// timeline columns: { a, b (first and last day), top (upper header key + text), label }
			var tcols = [], d, dt, MAXC = 400;
			if (unit === "month") {
				dt = new Date(from * 86400000);
				d = Math.round(Date.UTC(dt.getUTCFullYear(), dt.getUTCMonth(), 1) / 86400000);
				while (d <= to && tcols.length < MAXC) {
					dt = new Date(d * 86400000);
					var nx = Math.round(Date.UTC(dt.getUTCFullYear(), dt.getUTCMonth() + 1, 1) / 86400000);
					tcols.push({ a: d, b: nx - 1, topKey: dt.getUTCFullYear(), top: String(dt.getUTCFullYear()),
						label: String(g.monthShortFormat || "{0}").replace("{0}", dt.getUTCMonth() + 1).replace("{1}", names[dt.getUTCMonth()] || "") });
					d = nx;
				}
			} else {
				var step = unit === "week" ? 7 : 1;
				d = step === 7 ? from - ((new Date(from * 86400000).getUTCDay() + 6) % 7) : from;   // weeks start on Monday
				while (d <= to && tcols.length < MAXC) {
					dt = new Date(d * 86400000);
					tcols.push({ a: d, b: d + step - 1, topKey: dt.getUTCFullYear() * 12 + dt.getUTCMonth(),   // a week belongs to its Monday's month
						top: monthText(dt.getUTCFullYear(), dt.getUTCMonth() + 1),
						label: step === 1 ? String(dt.getUTCDate()) : (dt.getUTCMonth() + 1) + "/" + dt.getUTCDate(), weekend: step === 1 && (dt.getUTCDay() === 0 || dt.getUTCDay() === 6) });
					d += step;
				}
			}
			var n = Math.max(1, tcols.length);
			var gs = { name: model.sheetGantt, cols: [46], colStyles: [null], rows: [], merges: [], freezeRow: 4, freezeCol: 1,
				printTitleRows: 4, landscape: true, dataBar: null, filter: null, noGrid: true };
			// the background of a timeline column: weekend grey, today pale red, a thin line where a week starts (day scale)
			var TODAY_BG = "FCE4E4", WEEKEND_BG = "F0F2F5", todayCol = -1;
			var colBg = function(tc) {
				var isToday = today !== null && tc && today >= tc.a && today <= tc.b;
				return isToday ? TODAY_BG : tc && tc.weekend ? WEEKEND_BG : null;
			};
			var weekStart = function(tc) {
				return unit === "day" && tc && new Date(tc.a * 86400000).getUTCDay() === 1;
			};
			for (j = 0; j < n; j++) {
				var tc = tcols[j], cbg = colBg(tc), cst = {};
				gs.cols.push(unit === "day" ? 3.4 : unit === "week" ? 5.8 : 6.8);
				if (cbg) { cst.bg = cbg; }
				if (weekStart(tc)) { cst.wk = 1; }
				if (cbg === TODAY_BG) { todayCol = j; }
				gs.colStyles.push(cbg || cst.wk ? st.id(cst) : null);
			}
			gs.rows.push({ height: 24, cells: [{ v: model.title + " - " + model.sheetGantt, t: "s", s: S.title }] });
			gs.merges.push([0, 0, 0, Math.min(n, 30)]);
			gs.rows.push({ cells: [{ v: model.subtitle || "", t: "s", s: S.sub }] });
			gs.merges.push([1, 0, 1, Math.min(n, 30)]);
			// two header rows: month (day / week scale) or year (month scale), then day / week / month
			var mh = { cells: [{ v: g.nameLabel || "", t: "s", s: S.head }] }, dh = { cells: [{ t: "e", s: S.head }] };
			var dayHead = st.id({ b: 1, bg: mixHex(accent, 0.85), al: "center", bd: "thin", sz: 8 });
			var todayHead = st.id({ b: 1, bg: "D32F2F", fc: "FFFFFF", al: "center", bd: "thin", sz: 8 });
			var curTop = null, startCol = 1;
			for (j = 0; j < n; j++) {
				if (tcols[j].topKey !== curTop) {
					if (curTop !== null && j > startCol) { gs.merges.push([2, startCol, 2, j]); }
					curTop = tcols[j].topKey;
					startCol = j + 1;
					mh.cells.push({ v: tcols[j].top, t: "s", s: S.head });
				} else {
					mh.cells.push({ t: "e", s: S.head });
				}
				dh.cells.push({ v: tcols[j].label, t: "s", s: j === todayCol ? todayHead : dayHead });
			}
			if (n > startCol) { gs.merges.push([2, startCol, 2, n]); }
			gs.merges.push([2, 0, 3, 0]);
			gs.rows.push(mh);
			gs.rows.push(dh);
			var barStyles = {}, mileStyles = {};
			for (i = 0; i < g.rows.length; i++) {
				r = g.rows[i];
				if (r.group !== undefined) {
					row = { cells: [{ v: r.group, t: "s", s: indent(r.depth) ? st.id({ b: 1, bg: "E6E9ED", bd: "bottom", al: "left", ind: indent(r.depth) }) : S.group }] };
					for (j = 0; j < n; j++) { row.cells.push({ t: "e", s: S.group }); }
					gs.merges.push([gs.rows.length, 0, gs.rows.length, n]);
					gs.rows.push(row);
					continue;
				}
				// the name is clipped to its cell (wrapped text in a fixed-height row), so it never runs over the bars
				// top-aligned: a long name shows its whole first line, the rest is clipped by the row
				row = { height: 20, cells: [{ v: r.name, t: "s", s: st.id(indent(r.depth) ? { bd: "bottom", wrap: 1, vt: 1, al: "left", ind: indent(r.depth) } : { bd: "bottom", wrap: 1, vt: 1 }) }] };
				var sd = dayNum(r.start), ed = dayNum(r.due), color = STATE_FILL[r.state] || STATE_FILL.none;
				if (sd === null) { sd = ed; }
				if (ed === null) { ed = sd; }
				for (j = 0; j < n; j++) {
					var a = tcols[j].a, b = tcols[j].b;
					var hit = sd !== null && ed !== null && ed >= a && sd <= b;
					var mk = color + "|" + (colBg(tcols[j]) || "") + "|" + (weekStart(tcols[j]) ? 1 : 0);
					if (hit && r.milestone) {
						if (mileStyles[mk] === undefined) {
							var ms = { fc: color, al: "center", b: 1 };
							if (colBg(tcols[j])) { ms.bg = colBg(tcols[j]); }
							if (weekStart(tcols[j])) { ms.wk = 1; }
							mileStyles[mk] = st.id(ms);
						}
						row.cells.push({ v: "\u25c6", t: "s", s: mileStyles[mk] });
					} else if (hit) {
						if (barStyles[color] === undefined) { barStyles[color] = st.id({ bg: color, bd: "gap" }); }
						row.cells.push({ t: "e", s: barStyles[color] });
					} else {
						row.cells.push(null);   // column style (weekend / today) shows
					}
				}
				gs.rows.push(row);
			}
			sheets.push(gs);
		}
		return { sheets: sheets, styles: st.list, font: font };
	}

	/* ---------------- XLSX ---------------- */

	function colName(n) {   // 0 -> A
		var s = "";
		n++;
		while (n > 0) {
			var m = (n - 1) % 26;
			s = String.fromCharCode(65 + m) + s;
			n = Math.floor((n - 1) / 26);
		}
		return s;
	}

	function xlsxStyles(styles, font) {
		var fonts = ['<font><sz val="11"/><name val="' + esc(font) + '"/><family val="2"/></font>'], fontIdx = {};
		var fills = ['<fill><patternFill patternType="none"/></fill>', '<fill><patternFill patternType="gray125"/></fill>'], fillIdx = {};
		var borders = ['<border><left/><right/><top/><bottom/><diagonal/></border>'], borderIdx = {};
		var xfs = [], i, s, k, fi, fl, bd, xml;
		var GREY = '<color rgb="FFD3D9DF"/>';
		for (i = 0; i < styles.length; i++) {
			s = styles[i];
			k = (s.b ? "b" : "") + (s.i ? "i" : "") + "|" + (s.sz || 11) + "|" + (s.fc || "");
			if (fontIdx[k] === undefined) {
				fontIdx[k] = fonts.length;
				fonts.push("<font>" + (s.b ? "<b/>" : "") + (s.i ? "<i/>" : "") + '<sz val="' + (s.sz || 11) + '"/>' +
					(s.fc ? '<color rgb="FF' + s.fc + '"/>' : "") + '<name val="' + esc(font) + '"/><family val="2"/></font>');
			}
			fi = k === "|11|" ? 0 : fontIdx[k];
			fl = 0;
			if (s.bg) {
				if (fillIdx[s.bg] === undefined) {
					fillIdx[s.bg] = fills.length;
					fills.push('<fill><patternFill patternType="solid"><fgColor rgb="FF' + s.bg + '"/><bgColor indexed="64"/></patternFill></fill>');
				}
				fl = fillIdx[s.bg];
			}
			bd = 0;
			k = (s.bd || "") + (s.wk ? "wk" : "");
			if (k) {
				if (borderIdx[k] === undefined) {
					borderIdx[k] = borders.length;
					var WHITE = '<color rgb="FFFFFFFF"/>';
					var L = s.bd === "thin" || s.wk ? '<left style="thin">' + GREY + "</left>" : "<left/>";
					var R = s.bd === "thin" ? '<right style="thin">' + GREY + "</right>" : "<right/>";
					var T = s.bd === "thin" ? '<top style="thin">' + GREY + "</top>" : s.bd === "gap" ? '<top style="thick">' + WHITE + "</top>" : "<top/>";
					var B = s.bd === "gap" ? '<bottom style="thick">' + WHITE + "</bottom>" : s.bd ? '<bottom style="thin">' + GREY + "</bottom>" : "<bottom/>";
					borders.push("<border>" + L + R + T + B + "<diagonal/></border>");
				}
				bd = borderIdx[k];
			}
			var numId = s.num === "date" ? 164 : s.num === "pct" ? 9 : 0;
			xml = '<xf numFmtId="' + numId + '" fontId="' + fi + '" fillId="' + fl + '" borderId="' + bd + '" xfId="0"' +
				(numId ? ' applyNumberFormat="1"' : "") + (fi ? ' applyFont="1"' : "") + (fl ? ' applyFill="1"' : "") + (bd ? ' applyBorder="1"' : "");
			if (s.al || s.wrap) {
				xml += ' applyAlignment="1"><alignment' + (s.al ? ' horizontal="' + s.al + '"' : "") + ' vertical="' + (s.vt ? "top" : "center") + '"' +
					(s.ind ? ' indent="' + (s.ind * 2) + '"' : "") + (s.wrap ? ' wrapText="1"' : "") + "/></xf>";
			} else {
				xml += ' applyAlignment="1"><alignment vertical="center"/></xf>';
			}
			xfs.push(xml);
		}
		return '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n' +
			'<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">' +
			'<numFmts count="1"><numFmt numFmtId="164" formatCode="yyyy\\-mm\\-dd"/></numFmts>' +
			'<fonts count="' + fonts.length + '">' + fonts.join("") + "</fonts>" +
			'<fills count="' + fills.length + '">' + fills.join("") + "</fills>" +
			'<borders count="' + borders.length + '">' + borders.join("") + "</borders>" +
			'<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>' +
			'<cellXfs count="' + (xfs.length + 1) + '"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>' + xfs.join("") + "</cellXfs>" +
			'<cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles>' +
			'<dxfs count="0"/><tableStyles count="0"/></styleSheet>';
	}

	function xlsxSheet(sh, idx) {
		var out = [], i, j, r, c, ref, sid;
		out.push('<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" ' +
			'xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" ' +
			'xmlns:x14ac="http://schemas.microsoft.com/office/spreadsheetml/2009/9/ac">');
		out.push('<sheetPr><pageSetUpPr fitToPage="1"/></sheetPr>');
		out.push('<sheetViews><sheetView workbookViewId="0"' + (sh.noGrid ? ' showGridLines="0"' : "") + (idx === 0 ? ' tabSelected="1"' : "") + ">");
		if (sh.freezeRow || sh.freezeCol) {
			var tl = colName(sh.freezeCol) + (sh.freezeRow + 1);
			out.push('<pane' + (sh.freezeCol ? ' xSplit="' + sh.freezeCol + '"' : "") + (sh.freezeRow ? ' ySplit="' + sh.freezeRow + '"' : "") +
				' topLeftCell="' + tl + '" activePane="' + (sh.freezeCol && sh.freezeRow ? "bottomRight" : sh.freezeRow ? "bottomLeft" : "topRight") + '" state="frozen"/>');
		}
		out.push("</sheetView></sheetViews>");
		out.push('<sheetFormatPr defaultRowHeight="16"/><cols>');
		for (j = 0; j < sh.cols.length; j++) {
			out.push('<col min="' + (j + 1) + '" max="' + (j + 1) + '" width="' + sh.cols[j] + '" customWidth="1"' +
				(sh.colStyles[j] !== null ? ' style="' + (sh.colStyles[j] + 1) + '"' : "") + "/>");
		}
		out.push("</cols><sheetData>");
		for (i = 0; i < sh.rows.length; i++) {
			r = sh.rows[i];
			out.push('<row r="' + (i + 1) + '"' + (r.height ? ' ht="' + r.height + '" customHeight="1"' : "") + ">");
			for (j = 0; j < r.cells.length; j++) {
				c = r.cells[j];
				if (!c) {
					continue;
				}
				ref = colName(j) + (i + 1);
				sid = c.s !== undefined ? ' s="' + (c.s + 1) + '"' : "";
				if (c.t === "d" && serial(c.v) !== null) {
					out.push('<c r="' + ref + '"' + sid + "><v>" + serial(c.v) + "</v></c>");
				} else if (c.t === "p") {
					out.push('<c r="' + ref + '"' + sid + "><v>" + (Math.round(c.v) / 100) + "</v></c>");
				} else if (c.t === "e" || c.v === undefined || c.v === null) {
					out.push('<c r="' + ref + '"' + sid + "/>");
				} else {
					out.push('<c r="' + ref + '"' + sid + ' t="inlineStr"><is><t xml:space="preserve">' + esc(c.v) + "</t></is></c>");
				}
			}
			out.push("</row>");
		}
		out.push("</sheetData>");
		if (sh.filter) {
			out.push('<autoFilter ref="' + colName(sh.filter.c1) + (sh.filter.r1 + 1) + ":" + colName(sh.filter.c2) + (sh.filter.r2 + 1) + '"/>');
		}
		if (sh.merges.length) {
			out.push('<mergeCells count="' + sh.merges.length + '">');
			for (i = 0; i < sh.merges.length; i++) {
				var m = sh.merges[i];
				out.push('<mergeCell ref="' + colName(m[1]) + (m[0] + 1) + ":" + colName(m[3]) + (m[2] + 1) + '"/>');
			}
			out.push("</mergeCells>");
		}
		if (sh.dataBar) {
			var db = sh.dataBar, rng = colName(db.col) + (db.r1 + 1) + ":" + colName(db.col) + (db.r2 + 1);
			out.push('<conditionalFormatting sqref="' + rng + '"><cfRule type="dataBar" priority="1"><dataBar>' +
				'<cfvo type="num" val="0"/><cfvo type="num" val="1"/><color rgb="FF' + db.color + '"/></dataBar></cfRule></conditionalFormatting>');
		}
		out.push('<pageMargins left="0.4" right="0.4" top="0.5" bottom="0.5" header="0.3" footer="0.3"/>');
		out.push('<pageSetup paperSize="9" orientation="' + (sh.landscape ? "landscape" : "portrait") + '" fitToWidth="1" fitToHeight="0"/>');
		out.push("</worksheet>");
		return out.join("");
	}

	function xlsx(model) {
		var L = layout(model), files = [], i, sheets = L.sheets;
		var ct = '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">' +
			'<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>' +
			'<Default Extension="xml" ContentType="application/xml"/>' +
			'<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>' +
			'<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>' +
			'<Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/>';
		var wbRels = '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">';
		var wbSheets = "", defined = "";
		for (i = 0; i < sheets.length; i++) {
			ct += '<Override PartName="/xl/worksheets/sheet' + (i + 1) + '.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>';
			wbRels += '<Relationship Id="rId' + (i + 1) + '" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet' + (i + 1) + '.xml"/>';
			var nm = esc(sheetName(sheets[i].name, i));
			wbSheets += '<sheet name="' + nm + '" sheetId="' + (i + 1) + '" r:id="rId' + (i + 1) + '"/>';
			var qn = "'" + nm.replace(/'/g, "''") + "'";
			if (sheets[i].filter) {
				var f = sheets[i].filter;
				defined += '<definedName name="_xlnm._FilterDatabase" localSheetId="' + i + '" hidden="1">' + qn + "!$" + colName(f.c1) + "$" + (f.r1 + 1) +
					":$" + colName(f.c2) + "$" + (f.r2 + 1) + "</definedName>";
			}
			if (sheets[i].printTitleRows) {
				defined += '<definedName name="_xlnm.Print_Titles" localSheetId="' + i + '">' + qn + "!$1:$" + sheets[i].printTitleRows + "</definedName>";
			}
		}
		ct += "</Types>";
		wbRels += '<Relationship Id="rId' + (sheets.length + 1) + '" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>';
		files.push({ name: "[Content_Types].xml", data: ct });
		files.push({ name: "_rels/.rels", data: '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">' +
			'<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>' +
			'<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/></Relationships>' });
		files.push({ name: "docProps/core.xml", data: '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties" ' +
			'xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:dcterms="http://purl.org/dc/terms/" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">' +
			"<dc:title>" + esc(model.title) + "</dc:title><dc:creator>jt-zbr-kanban</dc:creator></cp:coreProperties>" });
		files.push({ name: "xl/workbook.xml", data: '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" ' +
			'xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><bookViews><workbookView activeTab="0"/></bookViews><sheets>' + wbSheets + "</sheets>" +
			(defined ? "<definedNames>" + defined + "</definedNames>" : "") + "</workbook>" });
		files.push({ name: "xl/_rels/workbook.xml.rels", data: wbRels });
		files.push({ name: "xl/styles.xml", data: xlsxStyles(L.styles, L.font) });
		for (i = 0; i < sheets.length; i++) {
			files.push({ name: "xl/worksheets/sheet" + (i + 1) + ".xml", data: xlsxSheet(sheets[i], i) });
		}
		return zip(files);
	}

	// sheet names: no []:*?/\ , at most 31 characters, not empty
	function sheetName(n, i) {
		n = xmlSafe(n).replace(/[\[\]:*?\/\\]/g, " ").substr(0, 31);
		return n || ("Sheet" + (i + 1));
	}

	/* ---------------- ODS ---------------- */

	function odsStyles(styles, font) {
		var out = [], i, s, p;
		for (i = 0; i < styles.length; i++) {
			s = styles[i];
			p = '<style:style style:name="ce' + i + '" style:family="table-cell" style:parent-style-name="Default"' +
				(s.num === "date" ? ' style:data-style-name="NDate"' : s.num === "pct" ? ' style:data-style-name="NPct"' : "") + ">";
			p += '<style:table-cell-properties style:vertical-align="' + (s.vt ? "top" : "middle") + '"' + (s.wrap ? ' fo:wrap-option="wrap"' : "") +
				(s.bg ? ' fo:background-color="#' + s.bg + '"' : "") +
				(s.bd === "thin" ? ' fo:border="0.03pt solid #D3D9DF"' : s.bd === "bottom" ? ' fo:border-bottom="0.03pt solid #D3D9DF"' :
					s.bd === "gap" ? ' fo:border-top="0.08cm solid #FFFFFF" fo:border-bottom="0.08cm solid #FFFFFF"' : "") +
				(s.wk && s.bd !== "thin" ? ' fo:border-left="0.03pt solid #D3D9DF"' : "") + "/>";
			if (s.al) {
				p += '<style:paragraph-properties fo:text-align="' + (s.al === "center" ? "center" : s.al === "right" ? "end" : "start") + '"' +
					(s.ind ? ' fo:margin-left="' + (s.ind * 12) + 'pt"' : "") + "/>";
			}
			p += '<style:text-properties style:font-name="' + esc(font) + '"' + (s.b ? ' fo:font-weight="bold" style:font-weight-asian="bold"' : "") +
				(s.i ? ' fo:font-style="italic"' : "") + (s.sz ? ' fo:font-size="' + s.sz + 'pt" style:font-size-asian="' + s.sz + 'pt"' : "") +
				(s.fc ? ' fo:color="#' + s.fc + '"' : "") + "/>";
			p += "</style:style>";
			out.push(p);
		}
		return out.join("");
	}

	function odsTable(sh, ti) {
		var out = [], i, j, r, c, m, covered = {}, span = {};
		for (i = 0; i < sh.merges.length; i++) {
			m = sh.merges[i];
			span[m[0] + ":" + m[1]] = [m[3] - m[1] + 1, m[2] - m[0] + 1];
			for (var rr = m[0]; rr <= m[2]; rr++) {
				for (var cc = m[1]; cc <= m[3]; cc++) {
					if (rr !== m[0] || cc !== m[1]) { covered[rr + ":" + cc] = true; }
				}
			}
		}
		out.push('<table:table table:name="' + esc(sheetName(sh.name, ti)) + '" table:style-name="ta1"' + (sh.landscape ? ' table:print="true"' : "") + ">");
		if (sh.printTitleRows) {
			out.push("<table:table-header-rows-placeholder/>");
		}
		for (j = 0; j < sh.cols.length; j++) {
			out.push('<table:table-column table:style-name="t' + ti + "c" + j + '"' +
				(sh.colStyles[j] !== null ? ' table:default-cell-style-name="ce' + sh.colStyles[j] + '"' : ' table:default-cell-style-name="Default"') + "/>");
		}
		var openHeader = false;
		for (i = 0; i < sh.rows.length; i++) {
			r = sh.rows[i];
			if (sh.printTitleRows && i === 0) {
				out.push("<table:table-header-rows>");
				openHeader = true;
			}
			out.push("<table:table-row" + (r.height ? ' table:style-name="rh' + Math.round(r.height) + '"' : "") + ">");
			for (j = 0; j < sh.cols.length; j++) {
				c = r.cells[j];
				if (covered[i + ":" + j]) {
					out.push("<table:covered-table-cell/>");
					continue;
				}
				var sp = span[i + ":" + j];
				var spa = sp ? ' table:number-columns-spanned="' + sp[0] + '" table:number-rows-spanned="' + sp[1] + '"' : "";
				if (!c) {
					out.push("<table:table-cell" + (sh.colStyles[j] !== null ? ' table:style-name="ce' + sh.colStyles[j] + '"' : "") + spa + "/>");
					continue;
				}
				var sn = c.s !== undefined ? ' table:style-name="ce' + c.s + '"' : "";
				if (c.t === "d" && dayNum(c.v) !== null) {
					out.push("<table:table-cell" + sn + spa + ' office:value-type="date" office:date-value="' + c.v + '"><text:p>' + c.v + "</text:p></table:table-cell>");
				} else if (c.t === "p") {
					out.push("<table:table-cell" + sn + spa + ' office:value-type="percentage" office:value="' + (Math.round(c.v) / 100) + '"><text:p>' + Math.round(c.v) + "%</text:p></table:table-cell>");
				} else if (c.t === "e" || c.v === undefined || c.v === null) {
					out.push("<table:table-cell" + sn + spa + "/>");
				} else {
					out.push("<table:table-cell" + sn + spa + ' office:value-type="string"><text:p>' + esc(c.v) + "</text:p></table:table-cell>");
				}
			}
			out.push("</table:table-row>");
			if (openHeader && i === sh.printTitleRows - 1) {
				out.push("</table:table-header-rows>");
				openHeader = false;
			}
		}
		if (openHeader) {
			out.push("</table:table-header-rows>");
		}
		out.push("</table:table>");
		return out.join("").replace("<table:table-header-rows-placeholder/>", "");
	}

	function ods(model) {
		var L = layout(model), sheets = L.sheets, i, j, colStyles = "", heights = {}, h, tables = "", db = "";
		for (i = 0; i < sheets.length; i++) {
			for (j = 0; j < sheets[i].cols.length; j++) {
				colStyles += '<style:style style:name="t' + i + "c" + j + '" style:family="table-column"><style:table-column-properties style:column-width="' +
					(sheets[i].cols[j] * 0.21).toFixed(2) + 'cm"/></style:style>';
			}
			for (j = 0; j < sheets[i].rows.length; j++) {
				h = sheets[i].rows[j].height;
				if (h) { heights[Math.round(h)] = true; }
			}
			tables += odsTable(sheets[i], i);
			if (sheets[i].filter) {
				var f = sheets[i].filter, tn = "$'" + esc(sheetName(sheets[i].name, i)).replace(/'/g, "''") + "'";
				db += '<table:database-range table:name="__Anonymous_Sheet_DB__' + i + '" table:target-range-address="' + tn + ".$" + colName(f.c1) + "$" + (f.r1 + 1) +
					":" + ".$" + colName(f.c2) + "$" + (f.r2 + 1) + '" table:display-filter-buttons="true"/>';
			}
		}
		var rowStyles = "";
		for (h in heights) {
			if (heights.hasOwnProperty(h)) {
				rowStyles += '<style:style style:name="rh' + h + '" style:family="table-row"><style:table-row-properties style:row-height="' + (h * 0.0353).toFixed(3) + 'cm" style:use-optimal-row-height="false"/></style:style>';
			}
		}
		var NS = ' xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:style="urn:oasis:names:tc:opendocument:xmlns:style:1.0"' +
			' xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0" xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0"' +
			' xmlns:fo="urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0" xmlns:number="urn:oasis:names:tc:opendocument:xmlns:datastyle:1.0"' +
			' xmlns:svg="urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0" xmlns:config="urn:oasis:names:tc:opendocument:xmlns:config:1.0"' +
			' xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:meta="urn:oasis:names:tc:opendocument:xmlns:meta:1.0" office:version="1.2"';
		var fontDecl = '<office:font-face-decls><style:font-face style:name="' + esc(L.font) + '" svg:font-family="' + esc(L.font) + '"/></office:font-face-decls>';
		var dataStyles = '<number:date-style style:name="NDate"><number:year number:style="long"/><number:text>-</number:text><number:month number:style="long"/>' +
			'<number:text>-</number:text><number:day number:style="long"/></number:date-style>' +
			'<number:percentage-style style:name="NPct"><number:number number:decimal-places="0" number:min-integer-digits="1"/><number:text>%</number:text></number:percentage-style>';
		var content = '<?xml version="1.0" encoding="UTF-8"?>\n<office:document-content' + NS + ">" + fontDecl +
			"<office:automatic-styles>" + colStyles + rowStyles +
			'<style:style style:name="ta1" style:family="table" style:master-page-name="Landscape"><style:table-properties table:display="true"/></style:style>' +
			odsStyles(L.styles, L.font) + "</office:automatic-styles>" +
			"<office:body><office:spreadsheet>" + tables + (db ? "<table:database-ranges>" + db + "</table:database-ranges>" : "") +
			"</office:spreadsheet></office:body></office:document-content>";
		var stylesXml = '<?xml version="1.0" encoding="UTF-8"?>\n<office:document-styles' + NS + ">" + fontDecl +
			"<office:styles>" + dataStyles +
			'<style:default-style style:family="table-cell"><style:text-properties style:font-name="' + esc(L.font) + '" fo:font-size="10pt"/></style:default-style>' +
			'<style:style style:name="Default" style:family="table-cell"/></office:styles>' +
			'<office:automatic-styles><style:page-layout style:name="pmLand"><style:page-layout-properties style:print-orientation="landscape" ' +
			'fo:page-width="29.7cm" fo:page-height="21cm" fo:margin="1cm" style:scale-to-X="1" style:scale-to-Y="0"/></style:page-layout></office:automatic-styles>' +
			'<office:master-styles><style:master-page style:name="Landscape" style:page-layout-name="pmLand"/></office:master-styles></office:document-styles>';
		var cfg = "";
		for (i = 0; i < sheets.length; i++) {
			var s = sheets[i];
			cfg += '<config:config-item-map-entry config:name="' + esc(sheetName(s.name, i)) + '">' +
				(s.noGrid ? '<config:config-item config:name="ShowGrid" config:type="boolean">false</config:config-item>' : "") +
				(s.freezeCol ? '<config:config-item config:name="HorizontalSplitMode" config:type="short">2</config:config-item>' +
					'<config:config-item config:name="HorizontalSplitPosition" config:type="int">' + s.freezeCol + "</config:config-item>" +
					'<config:config-item config:name="PositionRight" config:type="int">' + s.freezeCol + "</config:config-item>" : "") +
				(s.freezeRow ? '<config:config-item config:name="VerticalSplitMode" config:type="short">2</config:config-item>' +
					'<config:config-item config:name="VerticalSplitPosition" config:type="int">' + s.freezeRow + "</config:config-item>" +
					'<config:config-item config:name="PositionBottom" config:type="int">' + s.freezeRow + "</config:config-item>" : "") +
				"</config:config-item-map-entry>";
		}
		var settings = '<?xml version="1.0" encoding="UTF-8"?>\n<office:document-settings' + NS + "><office:settings>" +
			'<config:config-item-set config:name="ooo:view-settings"><config:config-item-map-indexed config:name="Views"><config:config-item-map-entry>' +
			'<config:config-item config:name="ViewId" config:type="string">view1</config:config-item>' +
			'<config:config-item-map-named config:name="Tables">' + cfg + "</config:config-item-map-named>" +
			"</config:config-item-map-entry></config:config-item-map-indexed></config:config-item-set></office:settings></office:document-settings>";
		var manifest = '<?xml version="1.0" encoding="UTF-8"?>\n<manifest:manifest xmlns:manifest="urn:oasis:names:tc:opendocument:xmlns:manifest:1.0" manifest:version="1.2">' +
			'<manifest:file-entry manifest:full-path="/" manifest:version="1.2" manifest:media-type="application/vnd.oasis.opendocument.spreadsheet"/>' +
			'<manifest:file-entry manifest:full-path="content.xml" manifest:media-type="text/xml"/>' +
			'<manifest:file-entry manifest:full-path="styles.xml" manifest:media-type="text/xml"/>' +
			'<manifest:file-entry manifest:full-path="settings.xml" manifest:media-type="text/xml"/>' +
			'<manifest:file-entry manifest:full-path="meta.xml" manifest:media-type="text/xml"/></manifest:manifest>';
		var meta = '<?xml version="1.0" encoding="UTF-8"?>\n<office:document-meta' + NS + "><office:meta><dc:title>" + esc(model.title) +
			"</dc:title><meta:generator>jt-zbr-kanban</meta:generator></office:meta></office:document-meta>";
		return zip([
			{ name: "mimetype", data: "application/vnd.oasis.opendocument.spreadsheet" },
			{ name: "content.xml", data: content },
			{ name: "styles.xml", data: stylesXml },
			{ name: "settings.xml", data: settings },
			{ name: "meta.xml", data: meta },
			{ name: "META-INF/manifest.xml", data: manifest }
		]);
	}

	/* ---------------- CSV ---------------- */

	// a cell that a spreadsheet could read as a formula gets a leading apostrophe
	function csvCell(v) {
		v = xmlSafe(v === null || v === undefined ? "" : String(v));
		if (/^[=+\-@\t\r]/.test(v)) {
			v = "'" + v;
		}
		return '"' + v.replace(/"/g, '""') + '"';
	}

	function csv(model) {
		var cols = model.columns, lines = [], i, j, r, row = [];
		for (j = 0; j < cols.length; j++) { row.push(csvCell(cols[j].label)); }
		lines.push(row.join(","));
		for (i = 0; i < model.rows.length; i++) {
			r = model.rows[i];
			if (r.group !== undefined) {
				continue;
			}
			row = [];
			for (j = 0; j < cols.length; j++) {
				var v = r.cells[cols[j].key];
				row.push(csvCell(cols[j].type === "pct" && v !== "" && v !== null && v !== undefined ? Math.round(v) + "%" : v));
			}
			lines.push(row.join(","));
		}
		var bytes = [0xef, 0xbb, 0xbf].concat(utf8(lines.join("\r\n") + "\r\n"));
		if (typeof Uint8Array !== "undefined") {
			var u = new Uint8Array(bytes.length);
			for (i = 0; i < bytes.length; i++) { u[i] = bytes[i]; }
			return u;
		}
		return bytes;
	}

	var TYPES = {
		xlsx: "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
		ods: "application/vnd.oasis.opendocument.spreadsheet",
		csv: "text/csv;charset=utf-8"
	};

	function build(format, model) {
		var bytes = format === "ods" ? ods(model) : format === "csv" ? csv(model) : xlsx(model);
		return { bytes: bytes, mime: TYPES[format] || TYPES.xlsx, ext: TYPES[format] ? format : "xlsx" };
	}

	/* save in the browser: Blob + a[download]; old browsers: msSaveBlob */
	function download(result, fileName) {
		var blob = new Blob([result.bytes], { type: result.mime });
		if (window.navigator && window.navigator.msSaveOrOpenBlob) {
			window.navigator.msSaveOrOpenBlob(blob, fileName);
			return;
		}
		var url = (window.URL || window.webkitURL).createObjectURL(blob);
		var a = document.createElement("a");
		a.href = url;
		a.download = fileName;
		a.style.display = "none";
		document.body.appendChild(a);
		a.click();
		window.setTimeout(function() {
			document.body.removeChild(a);
			(window.URL || window.webkitURL).revokeObjectURL(url);
		}, 1000);
	}

	return { build: build, download: download, _i: { crc32: crc32, zip: zip, xmlSafe: xmlSafe, csvCell: csvCell, layout: layout, serial: serial } };
})();

if (typeof module !== "undefined" && module.exports) { module.exports = JtKbExport; }
