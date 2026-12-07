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
 */

// PMG spam info. X-PMG-Spam-Info is preferred: a Zimbra server with antispam (amavis) strips X-Spam-*
// headers, including PMG's default X-SPAM-LEVEL. Both carry PMG's __SPAM_INFO__ text.
JtZbrPmg.HDR_INFO = "X-PMG-Spam-Info";
JtZbrPmg.HDR_SPAM = "X-SPAM-LEVEL";
JtZbrPmg.HDR_SPF = "Received-SPF";

// Same thresholds as PMG's default rules "Mark Spam (Level 3)" and "Quarantine/Mark Spam (Level 5)".
JtZbrPmg.LEVEL_MARK = 3;
JtZbrPmg.LEVEL_SPAM = 5;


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
		this._renderVerdict(msg, msgView, hdrs);
		return;
	}
	// Message was loaded before our headers were registered (e.g. at login): fetch just the headers.
	var jsonObj = { GetMsgRequest: { _jsns: "urn:zimbraMail", m: {
		id: msg.id, max: 1,
		header: [{ n: JtZbrPmg.HDR_INFO }, { n: JtZbrPmg.HDR_SPAM }, { n: JtZbrPmg.HDR_SPF }]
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
			var h = { spam: JtZbrPmg.pickInfo(attrs[JtZbrPmg.HDR_INFO], attrs[JtZbrPmg.HDR_SPAM]), spf: attrs[JtZbrPmg.HDR_SPF] || null };
			this._verdictCache[msg.id] = h;
			this._renderVerdict(msg, msgView, h);
		}),
		errorCallback: new AjxCallback(this, function() { return true; })   // silent: the bar is optional
	});
};

/* PMG's text, from X-PMG-Spam-Info or else X-SPAM-LEVEL — only if it really is PMG's format (amavis' X-Spam-Level is "***"). */
JtZbrPmg.pickInfo = function(info, level) {
	var re = /results:\s*-?\d/i;
	return (info && re.test(info)) ? info : (level && re.test(level)) ? level : null;
};

JtZbrPmg.prototype._headersFromMsg = function(msg) {
	if (!msg.getMimeHeader) {
		return null;
	}
	var spam = JtZbrPmg.pickInfo(msg.getMimeHeader(JtZbrPmg.HDR_INFO), msg.getMimeHeader(JtZbrPmg.HDR_SPAM));
	if (!spam) {
		return null;
	}
	return { spam: spam, spf: msg.getMimeHeader(JtZbrPmg.HDR_SPF) };
};

/* ---- parsing ------------------------------------------------------------ */

JtZbrPmg.parseSpamLevel = function(value) {
	if (!value) {
		return null;
	}
	var m = String(value).match(/results:\s*(-?\d+(?:\.\d+)?)/i);
	if (!m) {
		return null;
	}
	var res = { score: parseFloat(m[1]), rules: [] };
	var rest = String(value).slice(m.index + m[0].length);
	var ruleRe = /([A-Z][A-Z0-9_]{2,})\s+(-?\d+(?:\.\d+)?)\s+([\s\S]*?)(?=\s+[A-Z][A-Z0-9_]{2,}\s+-?\d+(?:\.\d+)?\s|\s*$)/g;
	var r;
	while ((r = ruleRe.exec(rest)) !== null) {
		res.rules.push({ name: r[1], score: parseFloat(r[2]), desc: AjxStringUtil.trim(r[3].replace(/\s+/g, " ")) });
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

JtZbrPmg.prototype._renderVerdict = function(msg, msgView, hdrs) {
	var spam = JtZbrPmg.parseSpamLevel(hdrs && hdrs.spam);
	var barId = msgView._htmlElId + "_jtZbrPmgVerdict";
	var old = document.getElementById(barId);
	if (old) {
		old.parentNode.removeChild(old);
	}
	if (!spam) {
		return;   // not processed by PMG
	}
	var spf = JtZbrPmg.parseSpf(hdrs.spf);
	var enc = JtZbrPmg.encAttr;
	var me = this;
	var msgOf = function(k) { return enc(me.getMessage(k)); };

	var level = spam.score >= JtZbrPmg.LEVEL_SPAM ? "bad" : spam.score >= JtZbrPmg.LEVEL_MARK ? "warn" : "ok";
	var levelKey = level === "bad" ? "levelSpam" : level === "warn" ? "levelSuspect" : "levelClean";

	var html = [];

	// Row 1: brand · verdict · SPF · PMG tags ............ actions
	html.push("<div class='JtZbrPmgV-row JtZbrPmgV-main'>");
	html.push("<span class='JtZbrPmgV-brand'><span class='JtZbrPmgV-logo'></span>", msgOf("verdictTitle"), "</span>");
	html.push("<span class='JtZbrPmgV-chip JtZbrPmgV-", level, "' title='", msgOf("scoreHelp"), "'>",
		"<b>", msgOf(levelKey), "</b><span class='JtZbrPmgV-score'>", enc(String(spam.score)), " ", msgOf("scoreUnit"), "</span></span>");
	if (spf) {
		var spfSev = spf.result === "pass" ? "ok" : (spf.result === "fail" || spf.result === "softfail") ? "bad" : "neutral";
		html.push("<span class='JtZbrPmgV-chip JtZbrPmgV-", spfSev, "' title='", msgOf("spfHelp"), "'>SPF <b>",
			enc(spf.result), "</b></span>");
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
	if (spf && (spf.helo || spf.ip)) {
		// host name only; a click shows the whole delivery path with every address (jt_zbr_pmg_path.js)
		html.push("<span class='JtZbrPmgV-server'><button type='button' class='JtZbrPmgV-serverBtn' title='", msgOf("serverHelp"), ". ",
			msgOf("pathOpen"), "'>", msgOf("serverLabel"), "<span class='JtZbrPmgV-mono'>", enc(spf.helo || spf.ip), "</span></button></span>");
	}
	html.push("</div>");

	// Row 2, on the right: details (a bordered button with a chevron, like the jt-zbr-ai bar) · trust / block buttons
	var detailsLabel = AjxMessageFormat.format(this.getMessage("detailsCount"), [spam.rules.length]);
	html.push("<div class='JtZbrPmgV-row JtZbrPmgV-sub'><span class='JtZbrPmgV-actions'>");
	if (spam.rules.length) {
		html.push("<button type='button' class='JtZbrPmgV-btn JtZbrPmgV-toggle' aria-expanded='false' title='", enc(detailsLabel),
			"'><span class='JtZbrPmgV-btnIcon ImgJtZbrPmg-expand'></span><span class='JtZbrPmgV-btnText'>", enc(detailsLabel), "</span></button>");
	}
	html.push(this._verdictActionsHtml ? this._verdictActionsHtml(msg) : "");   // trust / block (jt_zbr_pmg_actions.js)
	html.push("</span></div>");

	// Details (collapsed)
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
			// open: "Collapse" with an up chevron; closed: "Details (n rules)" with a down chevron
			var label = open ? me.getMessage("btnCollapse") : detailsLabel;
			toggle.querySelector(".JtZbrPmgV-btnIcon").className = "JtZbrPmgV-btnIcon ImgJtZbrPmg-" + (open ? "collapse" : "expand");
			toggle.querySelector(".JtZbrPmgV-btnText").textContent = label;
			toggle.title = label;
			bar.className = bar.className.replace(/\s*JtZbrPmgV-open/g, "") + (open ? " JtZbrPmgV-open" : "");
		};
	}
	if (this._wireVerdictActions) {
		this._wireVerdictActions(bar, msg);
	}
	var serverBtn = bar.querySelector(".JtZbrPmgV-serverBtn");
	if (serverBtn && this._showPath) {
		serverBtn.onclick = function() {
			me._showPath(msg, spf);
		};
	}

	// Buttons show icon + text; only if row 2 really overflows do they collapse to icons
	// (labels stay in the tooltips). Re-evaluated whenever the reading pane is resized.
	var fit = function() {
		if (!bar.offsetWidth) {
			return;
		}
		var row = bar.querySelector(".JtZbrPmgV-sub");
		bar.className = bar.className.replace(/\s*JtZbrPmgV-compact/g, "");
		if (row && row.scrollWidth > row.clientWidth + 1) {
			bar.className += " JtZbrPmgV-compact";
		}
	};
	if (window.ResizeObserver) {
		new ResizeObserver(fit).observe(bar);
	}

	// Put it right above the message body; fall back to the top of the view.
	var body = msgView._msgBodyDivId && document.getElementById(msgView._msgBodyDivId);
	if (body && body.parentNode) {
		body.parentNode.insertBefore(bar, body);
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
