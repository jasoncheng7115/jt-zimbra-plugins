/*
 * jt-zbr-pmg - delivery path dialog and bar width (Classic web client)
 *
 * The verdict bar shows only the host name of the sending server. A click opens the whole delivery path, read from the
 * message's Received headers (SOAP GetMsg with just those headers, loaded on demand). The headers are written by the
 * sending side too, so every value is shown as text (textContent), never as HTML, and is length-limited.
 *
 * Copyright (C) 2026 Jason Cheng. AGPL-3.0-or-later.
 */

JtZbrPmg.PATH_MAX_HOPS = 40;
JtZbrPmg.PATH_MAX_FIELD = 200;

/* Received headers (newest first, as in the message) -> hops oldest first: {from, rdns, ip, by, with, date, time, local} */
JtZbrPmg.parseReceived = function(list) {
	var hops = [];
	var cut = function(s) {
		s = String(s || "");
		return s.length > JtZbrPmg.PATH_MAX_FIELD ? s.slice(0, JtZbrPmg.PATH_MAX_FIELD) + "..." : s;
	};
	for (var i = 0; i < list.length && hops.length < JtZbrPmg.PATH_MAX_HOPS; i++) {
		var v = String(list[i] || "").replace(/\s+/g, " ").trim();
		if (!v) {
			continue;
		}
		var semi = v.lastIndexOf(";");
		var head = semi >= 0 ? v.slice(0, semi) : v;
		var date = semi >= 0 ? v.slice(semi + 1).trim() : "";
		var hop = { "from": "", "rdns": "", "ip": "", "by": "", "with": "", "date": "", "time": NaN, "local": false };
		var fm = /^from\s+(\S+)(?:\s+\(([^)]*)\))?(?:\s+\(([^)]*)\))?/i.exec(head);
		if (fm) {
			hop.from = fm[1];
			var paren = (fm[2] || "") + " " + (fm[3] || "");
			var ipm = /\[(?:IPv6:)?([0-9A-Fa-f:.]+)\]/.exec(paren) || /(?:^|\s)\(?((?:\d{1,3}\.){3}\d{1,3})\)?(?:\s|$)/.exec(paren);
			if (ipm) {
				hop.ip = ipm[1];
			}
			var rd = /([A-Za-z0-9][A-Za-z0-9.\-]*)\s+\[/.exec(paren);
			if (rd && rd[1] !== hop.from) {
				hop.rdns = rd[1];
			}
		}
		// "by" and "with" outside comments such as "(using TLSv1.3 with cipher ... (128/128 bits))", nested ones too
		var outer = head, prev = null;
		for (var r = 0; r < 5 && outer !== prev; r++) {
			prev = outer;
			outer = outer.replace(/\([^()]*\)/g, " ");
		}
		var bm = /(?:^|\s)by\s+(\S+)/i.exec(outer);
		if (bm) {
			hop.by = bm[1];
		}
		var wm = /(?:^|\s)with\s+(\S+)/i.exec(outer);
		if (wm) {
			hop["with"] = wm[1];
		}
		hop.date = date;
		hop.time = date ? Date.parse(date.replace(/\s*\([^)]*\)\s*$/, "")) : NaN;
		hop.local = /^(127\.|::1$)/.test(hop.ip) || (!hop.ip && /^localhost\b/i.test(hop.from));
		for (var k in hop) {
			if (typeof hop[k] === "string") {
				hop[k] = cut(hop[k]);
			}
		}
		hops.push(hop);
	}
	return hops.reverse();
};

/* Seconds between two hops, as text ("" when a date is missing or the clocks disagree) */
JtZbrPmg.pathDelay = function(prev, hop) {
	if (!prev || isNaN(prev.time) || isNaN(hop.time)) {
		return "";
	}
	var s = Math.round((hop.time - prev.time) / 1000);
	if (s < 0) {
		return "";
	}
	return s < 60 ? s + " s" : s < 3600 ? Math.round(s / 60) + " min" : Math.round(s / 360) / 10 + " h";
};

/* Click on the sending server in the verdict bar */
JtZbrPmg.prototype._showPath = function(msg, spf) {
	if (!msg || !msg.id) {
		return;
	}
	var jsonObj = { GetMsgRequest: { _jsns: "urn:zimbraMail", m: { id: msg.id, max: 1, header: [{ n: "Received" }] } } };
	appCtxt.getAppController().sendRequest({
		jsonObj: jsonObj,
		asyncMode: true,
		callback: new AjxCallback(this, function(result) {
			var list = [];
			try {
				var a = result.getResponse().GetMsgResponse.m[0]._attrs || {};
				list = a.Received ? (AjxUtil.isArray(a.Received) ? a.Received : [a.Received]) : [];
			} catch (e) {
				list = [];
			}
			this._pathDialog(JtZbrPmg.parseReceived(list), spf);
		}),
		errorCallback: new AjxCallback(this, function() {
			appCtxt.setStatusMsg(this.getMessage("pathError"), ZmStatusView.LEVEL_WARNING);
			return true;
		})
	});
};

JtZbrPmg.prototype._pathDialog = function(hops, spf) {
	var me = this;
	var el = function(tag, cls, text) {
		var e = document.createElement(tag);
		if (cls) {
			e.className = cls;
		}
		if (text !== undefined && text !== null) {
			e.textContent = String(text);
		}
		return e;
	};
	var box = el("div", "JtZbrPmgP");
	// summary: the server that handed the message to the gateway (from Received-SPF), with its address
	if (spf && (spf.helo || spf.ip)) {
		var sum = el("div", "JtZbrPmgP-sum");
		sum.appendChild(el("span", "JtZbrPmgP-k", this.getMessage("serverLabel")));
		sum.appendChild(el("span", "JtZbrPmgV-mono", spf.helo || "?"));
		if (spf.ip) {
			sum.appendChild(el("span", "JtZbrPmgP-ip", spf.ip));
		}
		if (spf.result) {
			sum.appendChild(el("span", "JtZbrPmgP-spf", "SPF " + spf.result));
		}
		box.appendChild(sum);
	}
	if (!hops.length) {
		box.appendChild(el("div", "JtZbrPmgP-none", this.getMessage("pathNone")));
	} else {
		box.appendChild(el("div", "JtZbrPmgP-hint", this.getMessage("pathHint")));
		var table = el("table", "JtZbrPmgP-table");
		var thead = el("thead"), hr = el("tr");
		["#", this.getMessage("pathFrom"), this.getMessage("pathIp"), this.getMessage("pathBy"), this.getMessage("pathWith"),
			this.getMessage("pathTime"), this.getMessage("pathDelay")].forEach(function(t) { hr.appendChild(el("th", null, t)); });
		thead.appendChild(hr);
		table.appendChild(thead);
		var tb = el("tbody");
		hops.forEach(function(h, i) {
			var tr = el("tr", h.local ? "JtZbrPmgP-local" : (spf && spf.ip && h.ip === spf.ip ? "JtZbrPmgP-edge" : ""));
			tr.appendChild(el("td", "JtZbrPmgP-n", String(i + 1)));
			var from = el("td", "JtZbrPmgV-mono", h.from || "-");
			if (h.rdns) {
				from.appendChild(el("div", "JtZbrPmgP-rdns", me.getMessage("pathRdns") + " " + h.rdns));
			}
			tr.appendChild(from);
			tr.appendChild(el("td", "JtZbrPmgV-mono JtZbrPmgP-ipc", h.ip || "-"));
			tr.appendChild(el("td", "JtZbrPmgV-mono", h.by || "-"));
			tr.appendChild(el("td", null, h["with"] || ""));
			tr.appendChild(el("td", "JtZbrPmgP-time", isNaN(h.time) ? h.date : new AjxDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date(h.time))));
			tr.appendChild(el("td", "JtZbrPmgP-num", JtZbrPmg.pathDelay(hops[i - 1], h)));
			tb.appendChild(tr);
		});
		table.appendChild(tb);
		box.appendChild(table);
		box.appendChild(el("div", "JtZbrPmgP-note", this.getMessage("pathNote")));
	}
	var view = new DwtComposite(appCtxt.getShell());
	view.getHtmlElement().appendChild(box);
	var dlg = new DwtDialog({ parent: appCtxt.getShell(), title: this.getMessage("pathTitle"), view: view,
		standardButtons: [DwtDialog.OK_BUTTON] });
	dlg.setButtonListener(DwtDialog.OK_BUTTON, new AjxListener(this, function() {
		dlg.popdown();
		dlg.dispose();
	}));
	dlg.popup();
};

/*
 * Keep the verdict bars inside the visible part of the reading pane. For some HTML mails Zimbra fixes the width of the
 * message box in pixels when it first shows it and does not shrink it when the window or the pane gets narrower. Each
 * bar gets a max-width up to the right edge of the nearest clipping ancestor, recomputed when that ancestor is resized.
 */
JtZbrPmg.fitBars = function() {
	var bars = document.querySelectorAll(".JtZbrPmgV");
	for (var i = 0; i < bars.length; i++) {
		JtZbrPmg.fitBar(bars[i]);
	}
};

JtZbrPmg.fitBar = function(bar) {
	if (!bar.offsetParent) {
		return;
	}
	var right = Infinity, clip = null;
	for (var p = bar.parentElement; p && p !== document.body; p = p.parentElement) {
		if (window.getComputedStyle(p).overflowX !== "visible" && p.clientWidth) {
			var r = p.getBoundingClientRect().left + p.clientLeft + p.clientWidth;
			if (r < right) {
				right = r;
				clip = p;
			}
		}
	}
	if (!clip) {
		bar.style.maxWidth = "";
		return;
	}
	var w = Math.floor(right - bar.getBoundingClientRect().left - 6);
	bar.style.maxWidth = w > 200 ? w + "px" : "";
	if (window.ResizeObserver && !clip.__jtZbrPmgFit) {
		clip.__jtZbrPmgFit = true;
		JtZbrPmg._fitObserver = JtZbrPmg._fitObserver || new ResizeObserver(function() { JtZbrPmg.fitSoon(); });
		JtZbrPmg._fitObserver.observe(clip);
	}
};

JtZbrPmg.fitSoon = function() {
	if (JtZbrPmg._fitPending) {
		return;
	}
	JtZbrPmg._fitPending = true;
	(window.requestAnimationFrame || window.setTimeout)(function() {
		JtZbrPmg._fitPending = false;
		JtZbrPmg.fitBars();
	});
};
