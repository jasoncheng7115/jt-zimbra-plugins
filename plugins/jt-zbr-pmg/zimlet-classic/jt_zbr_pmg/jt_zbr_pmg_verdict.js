/*
 * jt-zbr-pmg — PMG verdict bar in the Classic UI reading pane.
 *
 * For mail that passed through Proxmox Mail Gateway, shows above the body:
 *   spam score + level, SPF result, sending server, PMG subject tags,
 *   and (expandable) every SpamAssassin rule that fired.
 * Purely client side: data comes from headers PMG adds —
 *   X-PMG-Spam-Info or X-SPAM-LEVEL  ("Spam detection results:  <score>" + one line per rule)
 *   Received-SPF  (result, client-ip, helo)
 *   Subject tags  ([SPAM]: / [疑似詐騙]: / [SPF FAIL]: / [帳戶確認]:)
 * Mail without X-SPAM-LEVEL (e.g. internal mail) gets no bar.
 * Headers can be written by the sender too, so the bar is shown only when
 *   - the message really came through PMG: the first Received hop that Zimbra did not add itself is from PMG's address
 *     (JtZbrPmg.viaPmg in jt_zbr_pmg_path.js; addresses from the extension, action "info"), and
 *   - each header used is in the message exactly once (a second copy means someone else wrote one).
 */

// PMG spam info. X-PMG-Spam-Info is preferred: a Zimbra server with antispam (amavis) strips X-Spam-*
// headers, including PMG's default X-SPAM-LEVEL. Both carry PMG's __SPAM_INFO__ text.
JtZbrPmg.HDR_INFO = "X-PMG-Spam-Info";
JtZbrPmg.HDR_SPAM = "X-SPAM-LEVEL";
JtZbrPmg.HDR_SPF = "Received-SPF";
JtZbrPmg.HDR_RCVD = "Received";
// spam info longer than this is not PMG's (keeps the rule parser fast on hostile input)
JtZbrPmg.MAX_INFO = 8192;

/* A header value only if the header is there exactly once (Zimbra gives an array for repeated headers). */
JtZbrPmg.once = function(v) {
	if (Array.isArray(v)) {
		return v.length === 1 && typeof v[0] === "string" ? v[0] : null;
	}
	return typeof v === "string" ? v : null;
};

// PMG's default rules "Mark Spam (Level 3)" and "Quarantine/Mark Spam (Level 5)": used when PMG's own levels are not known
JtZbrPmg.LEVEL_MARK = 3;
JtZbrPmg.LEVEL_SPAM = 5;

/*
 * The spam score thresholds the verdict uses. spam = the extension's info.spam: the lowest level of PMG's own active
 * rules for incoming mail per action ({mark, quarantine, block}; a key is missing when there is no such rule). Nothing
 * known -> PMG's defaults (pmg: false).
 *   -> { warn: level from which the mail is "suspicious", bad: level from which it is "spam" (null = never),
 *        steps: [[kind, level], ...] ascending (kind mark / quarantine / block), pmg: true when read from PMG }
 */
JtZbrPmg.spamLevels = function(spam) {
	var num = function(v) {
		return typeof v === "number" && v >= 0 && v <= 999 && Math.floor(v) === v ? v : null;
	};
	var o = spam && typeof spam === "object" ? spam : {};
	var m = num(o.mark), q = num(o.quarantine), b = num(o.block);
	var pmg = m !== null || q !== null || b !== null;
	if (!pmg) {
		m = JtZbrPmg.LEVEL_MARK;
		q = JtZbrPmg.LEVEL_SPAM;
	}
	if (q !== null && b !== null && q >= b) {
		q = null;   // blocked before it would be quarantined
	}
	var hard = q === null ? b : b === null ? q : Math.min(q, b);
	if (m !== null && hard !== null && m >= hard) {
		m = null;   // marked only together with the quarantine / block
	}
	var steps = [];
	if (m !== null) {
		steps.push(["mark", m]);
	}
	if (q !== null) {
		steps.push(["quarantine", q]);
	}
	if (b !== null) {
		steps.push(["block", b]);
	}
	return { warn: steps[0][1], bad: hard, steps: steps, pmg: pmg };
};

// "ok" / "warn" / "bad" for a score
JtZbrPmg.scoreLevel = function(score, lv) {
	return lv.bad !== null && score >= lv.bad ? "bad" : score >= lv.warn ? "warn" : "ok";
};

// a score as shown on the verdict tag: at most one decimal
JtZbrPmg.fmtScore = function(score) {
	return String(Math.round(score * 10) / 10);
};

// the explanation of the levels, e.g. "...: below 3 clean, 3 or more marked, 5 or more quarantined (PMG rules)"
JtZbrPmg.prototype._scoreHelp = function(lv) {
	var parts = [AjxMessageFormat.format(this.getMessage("scoreHelpClean"), [lv.warn])];
	for (var i = 0; i < lv.steps.length; i++) {
		parts.push(AjxMessageFormat.format(this.getMessage("scoreHelp_" + lv.steps[i][0]), [lv.steps[i][1]]));
	}
	return this.getMessage("scoreHelpHead") + parts.join(this.getMessage("scoreHelpSep")) +
		this.getMessage(lv.pmg ? "scoreHelpPmg" : "scoreHelpDefault");
};


// Subject tags written by PMG rules → message key + severity.
JtZbrPmg.SUBJECT_TAGS = [
	{ re: /\[SPAM\]:/i,       key: "tagSpam",    sev: "bad"  },
	{ re: /\[疑似詐騙\]:/,     key: "tagFraud",   sev: "bad"  },
	{ re: /\[SPF FAIL\]:/i,   key: "tagSpfFail", sev: "bad"  },
	{ re: /\[帳戶確認\]:/,     key: "tagAccount", sev: "warn" }
];

/* Ask the server to include our headers whenever the client fetches a message. */
JtZbrPmg.prototype._initVerdict = function() {
	this._verdictCache = {};    // msgId → {spam, spf} (also caches "no PMG headers")
	if (window.addEventListener) {
		window.addEventListener("resize", function() {
			if (JtZbrPmg.fitSoon) {
				JtZbrPmg.fitSoon();
			}
		});
	}
	try {
		AjxDispatcher.require("MailCore");
		if (window.ZmMailMsg && ZmMailMsg.requestHeaders) {
			ZmMailMsg.requestHeaders.jtZbrPmgInfo = JtZbrPmg.HDR_INFO;
			ZmMailMsg.requestHeaders.jtZbrPmgSpam = JtZbrPmg.HDR_SPAM;
			ZmMailMsg.requestHeaders.jtZbrPmgSpf = JtZbrPmg.HDR_SPF;
			ZmMailMsg.requestHeaders.jtZbrPmgRcvd = JtZbrPmg.HDR_RCVD;
		}
	} catch (e) {
		// Mail package unavailable: the bar falls back to fetching headers per message.
	}
};

/* Reading pane / separate message view. */
JtZbrPmg.prototype.onMsgView = function(msg, oldMsg, msgView) {
	this._showVerdict(msg, msgView);
};

/* Conversation view: a message capsule was expanded. */
JtZbrPmg.prototype.onMsgExpansion = function(msg, msgView) {
	this._showVerdict(msg, msgView);
};

JtZbrPmg.prototype._showVerdict = function(msg, msgView) {
	if (!msg || !msgView || !msg.id) {
		return;
	}
	var hdrs = this._headersFromMsg(msg) || this._verdictCache[msg.id];
	if (hdrs) {
		this._whenInfo(function() { this._renderVerdict(msg, msgView, hdrs); });
		return;
	}
	// Message was loaded before our headers were registered (e.g. at login): fetch just the headers.
	var jsonObj = { GetMsgRequest: { _jsns: "urn:zimbraMail", m: {
		id: msg.id, max: 1,
		header: [{ n: JtZbrPmg.HDR_INFO }, { n: JtZbrPmg.HDR_SPAM }, { n: JtZbrPmg.HDR_SPF }, { n: JtZbrPmg.HDR_RCVD }]
	} } };
	appCtxt.getAppController().sendRequest({
		jsonObj: jsonObj,
		asyncMode: true,
		noBusyOverlay: true,
		callback: new AjxCallback(this, function(result) {
			var m = null;
			try {
				m = result.getResponse().GetMsgResponse.m[0];
			} catch (e) {
				return;
			}
			var attrs = (m && m._attrs) || {};
			var h = { spam: JtZbrPmg.pickInfo(attrs[JtZbrPmg.HDR_INFO], attrs[JtZbrPmg.HDR_SPAM]),
				spf: JtZbrPmg.once(attrs[JtZbrPmg.HDR_SPF]), rcvd: attrs[JtZbrPmg.HDR_RCVD] || [] };
			this._verdictCache[msg.id] = h;
			this._whenInfo(function() { this._renderVerdict(msg, msgView, h); });
		}),
		errorCallback: new AjxCallback(this, function() { return true; })   // silent: the bar is optional
	});
};

/* PMG's text, from X-PMG-Spam-Info or else X-SPAM-LEVEL — only if it really is PMG's format (amavis' X-Spam-Level is "***"). */
JtZbrPmg.pickInfo = function(info, level) {
	var re = /results: {0,20}-?\d/i;
	var ok = function(v) { return v && v.length <= JtZbrPmg.MAX_INFO && re.test(v); };
	if (info !== null && info !== undefined && !(Array.isArray(info) && !info.length)) {
		info = JtZbrPmg.once(info);   // X-PMG-Spam-Info is there: it alone decides (twice = no verdict, no fallback)
		return ok(info) ? info : null;
	}
	level = JtZbrPmg.once(level);   // only without X-PMG-Spam-Info: PMG's default X-SPAM-LEVEL
	return ok(level) ? level : null;
};

/* Headers already loaded with the message (requestHeaders); null if they were not requested (then GetMsg is used). */
JtZbrPmg.prototype._headersFromMsg = function(msg) {
	if (!msg.getMimeHeader) {
		return null;
	}
	var rcvd = msg.getMimeHeader(JtZbrPmg.HDR_RCVD);
	var spam = JtZbrPmg.pickInfo(msg.getMimeHeader(JtZbrPmg.HDR_INFO), msg.getMimeHeader(JtZbrPmg.HDR_SPAM));
	if (!spam || !rcvd) {
		return null;
	}
	return { spam: spam, spf: JtZbrPmg.once(msg.getMimeHeader(JtZbrPmg.HDR_SPF)), rcvd: rcvd };
};

/* ---- parsing ------------------------------------------------------------ */

JtZbrPmg.parseSpamLevel = function(value) {
	if (!value) {
		return null;
	}
	value = String(value).slice(0, JtZbrPmg.MAX_INFO);
	var m = value.match(/results:\s{0,20}(-?\d{1,6}(?:\.\d{1,6})?)/i);
	if (!m) {
		return null;
	}
	var res = { score: parseFloat(m[1]), rules: [] };
	var rest = value.slice(m.index + m[0].length);
	// PMG writes one rule per line ("RULE  score  description"): parse line by line (linear). Only a header that
	// arrives unfolded on one line is split with a regular expression, on at most 2 KB.
	var lineRe = /^\s{0,20}([A-Z][A-Z0-9_]{2,60})\s{1,20}(-?\d{1,6}(?:\.\d{1,6})?)(?:\s{1,20}(.{0,400}))?/;
	var lines = rest.split(/\r?\n/), r;
	if (lines.length > 1) {
		for (var i = 0; i < lines.length; i++) {
			if ((r = lineRe.exec(lines[i])) !== null) {
				res.rules.push({ name: r[1], score: parseFloat(r[2]), desc: AjxStringUtil.trim((r[3] || "").replace(/\s+/g, " ")) });
			}
		}
	} else {
		var ruleRe = /([A-Z][A-Z0-9_]{2,60})\s{1,20}(-?\d{1,6}(?:\.\d{1,6})?)\s{1,20}([\s\S]{0,400}?)(?=\s{1,20}[A-Z][A-Z0-9_]{2,60}\s{1,20}-?\d{1,6}(?:\.\d{1,6})?\s|\s*$)/g;
		rest = rest.slice(0, 2048);
		while ((r = ruleRe.exec(rest)) !== null) {
			res.rules.push({ name: r[1], score: parseFloat(r[2]), desc: AjxStringUtil.trim(r[3].replace(/\s+/g, " ")) });
		}
	}
	res.rules.sort(function(a, b) { return b.score - a.score; });
	return res;
};

JtZbrPmg.parseSpf = function(value) {
	if (!value) {
		return null;
	}
	var v = String(value);
	var m = v.match(/^\s*(pass|fail|softfail|neutral|none|temperror|permerror)\b/i);
	var ip = v.match(/client-ip=([0-9a-fA-F.:]+)/);
	var helo = v.match(/helo=([A-Za-z0-9.\-_:\[\]]{1,253})/);   // host name characters only (attacker-controlled header)
	return {
		result: m ? m[1].toLowerCase() : "unknown",
		ip: ip ? ip[1] : "",
		helo: helo ? helo[1] : ""
	};
};

/* ---- rendering ---------------------------------------------------------- */

/*
 * One line (wraps only when the pane is narrow):
 *   PMG · [verdict] [SPF] [subject tags] [list status] [Source] ........ [Verdict 12] [Trust] [Block] [Block domain]
 * The verdict and SPF tags are buttons: a click opens a small popover with the details (score and its meaning; SPF
 * result and the Received-SPF text). "Source" opens the delivery path. "Verdict [n]" toggles the table of rules.
 * Everything from the message is put in as text (encAttr / textContent).
 */
JtZbrPmg.prototype._renderVerdict = function(msg, msgView, hdrs) {
	var barId = msgView._htmlElId + "_jtZbrPmgVerdict";
	var old = document.getElementById(barId);
	if (old) {
		old.parentNode.removeChild(old);
	}
	var inf = this._info || {};
	if (!hdrs || !JtZbrPmg.viaPmg(hdrs.rcvd, inf.relays, inf.hosts, { zrelays: inf.zrelays, ports: inf.ports })) {
		return;   // did not come through PMG: its headers, if any, were written by someone else
	}
	var spam = JtZbrPmg.parseSpamLevel(hdrs.spam);
	if (!spam) {
		return;   // not processed by PMG
	}
	var spf = JtZbrPmg.parseSpf(hdrs.spf);
	var enc = JtZbrPmg.encAttr;
	var me = this;
	var msgOf = function(k) { return enc(me.getMessage(k)); };

	var lv = JtZbrPmg.spamLevels(inf.spam);
	var level = JtZbrPmg.scoreLevel(spam.score, lv);
	var scoreHelp = this._scoreHelp(lv);
	var levelKey = level === "bad" ? "levelSpam" : level === "warn" ? "levelSuspect" : "levelClean";
	var spfSev = !spf ? "" : spf.result === "pass" ? "ok" : (spf.result === "fail" || spf.result === "softfail") ? "bad" : "neutral";

	var html = [];
	html.push("<div class='JtZbrPmgV-row JtZbrPmgV-main'>");
	html.push("<span class='JtZbrPmgV-brand'><span class='JtZbrPmgV-logo'></span>", msgOf("verdictTitle"), "</span>");
	html.push("<button type='button' class='JtZbrPmgV-chip JtZbrPmgV-tag JtZbrPmgV-", level, "' data-jtzbrpmgpop='verdict' aria-haspopup='dialog' ",
		"aria-expanded='false' title='", enc(scoreHelp), "'><b>", msgOf(levelKey), "</b>",
		level !== "ok" ? "<span class='JtZbrPmgV-score'>" + enc(AjxMessageFormat.format(this.getMessage("chipScore"), [JtZbrPmg.fmtScore(spam.score)])) + "</span>" : "",
		"</button>");
	if (spf) {
		html.push("<button type='button' class='JtZbrPmgV-chip JtZbrPmgV-tag JtZbrPmgV-", spfSev, "' data-jtzbrpmgpop='spf' aria-haspopup='dialog' ",
			"aria-expanded='false' title='", msgOf("spfHelp"), "'>SPF <b>", enc(spf.result), "</b></button>");
	}
	var subj = msg.subject || "";
	for (var i = 0; i < JtZbrPmg.SUBJECT_TAGS.length; i++) {
		var t = JtZbrPmg.SUBJECT_TAGS[i];
		if (t.key === "tagSpam" && level === "bad") {
			continue;   // already shown as the verdict
		}
		if (t.re.test(subj)) {
			html.push("<span class='JtZbrPmgV-chip JtZbrPmgV-", t.sev, "'>", msgOf(t.key), "</span>");
		}
	}
	// "Sent from": the delivery path (its window starts with the sending server); list status chips go in front of it
	html.push("<span class='JtZbrPmgV-server'><button type='button' class='JtZbrPmgV-btn JtZbrPmgV-src' title='", msgOf("serverHelp"), ". ",
		msgOf("pathOpen"), "' aria-label='", msgOf("btnSource"), "'><span class='JtZbrPmgV-btnIcon ImgJtZbrPmg-path'></span><span class='JtZbrPmgV-btnText'>",
		msgOf("btnSource"), "</span></button></span>");
	// right side: rules (count badge) · trust / block buttons
	html.push("<span class='JtZbrPmgV-actions'>");
	if (spam.rules.length) {
		var rulesTip = AjxMessageFormat.format(this.getMessage("detailsCount"), [spam.rules.length]);
		html.push("<button type='button' class='JtZbrPmgV-btn JtZbrPmgV-toggle' aria-expanded='false' title='", enc(rulesTip),
			"'><span class='JtZbrPmgV-btnIcon ImgJtZbrPmg-expand'></span><span class='JtZbrPmgV-btnText'>", msgOf("btnRules"),
			"</span><span class='JtZbrPmgV-count'>", enc(String(spam.rules.length)), "</span></button>");
	}
	html.push(this._verdictActionsHtml ? this._verdictActionsHtml(msg) : "");   // trust / block (jt_zbr_pmg_actions.js)
	html.push("</span></div>");

	// rules (collapsed)
	if (spam.rules.length) {
		html.push("<div class='JtZbrPmgV-details' hidden><table class='JtZbrPmgV-rules'><thead><tr><th>", msgOf("rule"),
			"</th><th class='JtZbrPmgV-pts'>", msgOf("points"), "</th><th>", msgOf("ruleDesc"), "</th></tr></thead><tbody>");
		for (var j = 0; j < spam.rules.length; j++) {
			var r = spam.rules[j];
			var cls = r.score >= 1 ? "JtZbrPmgV-pos" : r.score < 0 ? "JtZbrPmgV-neg" : "";
			html.push("<tr><td class='JtZbrPmgV-name'>", enc(r.name), "</td><td class='JtZbrPmgV-pts ", cls, "'>",
				r.score > 0 ? "+" : "", enc(String(r.score)), "</td><td>", enc(r.desc), "</td></tr>");
		}
		html.push("</tbody></table></div>");
	}

	var bar = document.createElement("div");
	bar.id = barId;
	bar.className = "JtZbrPmgV JtZbrPmgV-bar-" + level;
	bar.innerHTML = html.join("");

	var toggle = bar.querySelector(".JtZbrPmgV-toggle");
	if (toggle) {
		toggle.onclick = function() {
			var details = bar.querySelector(".JtZbrPmgV-details");
			var open = details.hasAttribute("hidden");
			if (open) {
				details.removeAttribute("hidden");
			} else {
				details.setAttribute("hidden", "");
			}
			toggle.setAttribute("aria-expanded", open ? "true" : "false");
			toggle.querySelector(".JtZbrPmgV-btnIcon").className = "JtZbrPmgV-btnIcon ImgJtZbrPmg-" + (open ? "collapse" : "expand");
			bar.className = bar.className.replace(/\s*JtZbrPmgV-open/g, "") + (open ? " JtZbrPmgV-open" : "");
		};
	}
	// verdict / SPF popovers
	var tags = bar.querySelectorAll("[data-jtzbrpmgpop]");
	for (var k = 0; k < tags.length; k++) {
		tags[k].onclick = function() {
			var which = this.getAttribute("data-jtzbrpmgpop");
			var lines = which === "verdict"
				? [[me.getMessage(levelKey), true], [AjxMessageFormat.format(me.getMessage("popScore"), [spam.score])], [scoreHelp]]
				: [["SPF " + spf.result, true], [me.getMessage("spfHelp")], [spf.ip ? me.getMessage("serverLabel") + (spf.helo || "?") + " (" + spf.ip + ")" : ""],
					[me.getMessage("popSpfRaw"), false, true], [String(hdrs.spf || "").replace(/\s+/g, " ").slice(0, 500), false, false, true]];
			me._popover(this, lines);
		};
	}
	if (this._wireVerdictActions) {
		this._wireVerdictActions(bar, msg);
	}
	var srcBtn = bar.querySelector(".JtZbrPmgV-src");
	if (srcBtn && this._showPath) {
		srcBtn.onclick = function() {
			me._showPath(msg, spf);
		};
	}

	// one line: when the buttons on the right no longer fit next to the tags, they drop their labels (icons stay,
	// labels in the tooltips); if even that does not fit, the line wraps. Re-evaluated when the pane is resized.
	var fit = function() {
		if (!bar.offsetWidth) {
			return;
		}
		var brand = bar.querySelector(".JtZbrPmgV-brand"), acts = bar.querySelector(".JtZbrPmgV-actions");
		bar.className = bar.className.replace(/\s*JtZbrPmgV-compact/g, "");
		if (brand && acts && acts.offsetTop > brand.offsetTop + 4) {
			bar.className += " JtZbrPmgV-compact";
		}
	};
	if (window.ResizeObserver) {
		new ResizeObserver(fit).observe(bar);
	}

	// Put it right above the message body, above the jt-zbr-ai bars whichever zimlet draws first (the main window and
	// a separate window load the zimlets in a different order); fall back to the top of the view.
	var body = msgView._msgBodyDivId && document.getElementById(msgView._msgBodyDivId);
	if (body && body.parentNode) {
		var at = body;
		while (at.previousSibling && at.previousSibling.nodeType === 1 && /(^|\s)JtZbrAi(\s|$)/.test(at.previousSibling.className)) {
			at = at.previousSibling;
		}
		body.parentNode.insertBefore(bar, at);
	} else {
		var el = msgView.getHtmlElement && msgView.getHtmlElement();
		if (el) {
			el.insertBefore(bar, el.firstChild);
		}
	}
	fit();
	if (JtZbrPmg.fitSoon) {
		JtZbrPmg.fitSoon();
	}
};

/*
 * Small popover under a tag: lines of text [text, bold, label, mono]. Esc, a click outside, the close button or the
 * tag itself close it; the focus goes into it and back to the tag. Built with textContent only.
 */
JtZbrPmg.prototype._popover = function(anchor, lines) {
	var prev = JtZbrPmg._pop;
	if (prev) {
		prev.close();
		if (prev.anchor === anchor) {
			return;   // a second click on the same tag closes it
		}
	}
	var doc = anchor.ownerDocument, win = doc.defaultView || window;
	var pop = doc.createElement("div");
	pop.className = "JtZbrPmgV-pop";
	pop.setAttribute("role", "dialog");
	pop.setAttribute("tabindex", "-1");
	var close = doc.createElement("button");
	close.type = "button";
	close.className = "JtZbrPmgV-popClose";
	close.setAttribute("aria-label", this.getMessage("btnClose"));
	close.title = this.getMessage("btnClose");
	close.textContent = "×";
	pop.appendChild(close);
	for (var i = 0; i < lines.length; i++) {
		if (!lines[i][0]) {
			continue;
		}
		var d = doc.createElement("div");
		d.className = "JtZbrPmgV-popLine" + (lines[i][1] ? " JtZbrPmgV-popHead" : "") + (lines[i][2] ? " JtZbrPmgV-popLabel" : "")
			+ (lines[i][3] ? " JtZbrPmgV-mono" : "");
		d.textContent = String(lines[i][0]);
		pop.appendChild(d);
	}
	doc.body.appendChild(pop);
	var r = anchor.getBoundingClientRect();
	var left = Math.max(8, Math.min(r.left, win.innerWidth - pop.offsetWidth - 8));
	var top = r.bottom + 4;
	if (top + pop.offsetHeight > win.innerHeight - 8) {
		top = Math.max(8, r.top - pop.offsetHeight - 4);
	}
	pop.style.left = left + "px";
	pop.style.top = top + "px";
	anchor.setAttribute("aria-expanded", "true");
	var state = { anchor: anchor };
	var onKey = function(ev) {
		if ((ev.key || ev.keyCode) === "Escape" || ev.keyCode === 27) {
			state.close();
			anchor.focus();
		}
	};
	var onDown = function(ev) {
		if (!pop.contains(ev.target) && ev.target !== anchor && !anchor.contains(ev.target)) {
			state.close();
		}
	};
	state.close = function() {
		doc.removeEventListener("keydown", onKey, true);
		doc.removeEventListener("mousedown", onDown, true);
		win.removeEventListener("resize", state.close);
		if (pop.parentNode) {
			pop.parentNode.removeChild(pop);
		}
		anchor.setAttribute("aria-expanded", "false");
		if (JtZbrPmg._pop === state) {
			JtZbrPmg._pop = null;
		}
	};
	close.onclick = function() {
		state.close();
		anchor.focus();
	};
	doc.addEventListener("keydown", onKey, true);
	doc.addEventListener("mousedown", onDown, true);
	win.addEventListener("resize", state.close);
	JtZbrPmg._pop = state;
	pop.focus();
};
