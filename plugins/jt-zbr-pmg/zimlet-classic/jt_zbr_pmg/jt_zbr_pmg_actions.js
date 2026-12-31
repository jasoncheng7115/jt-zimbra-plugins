/*
 * jt-zbr-pmg — phase 2 actions for the Classic UI:
 *   1. Trust / block a sender in the user's own PMG welcomelist / blocklist
 *      (verdict bar buttons + "Proxmox MG ▸" submenu in the mail list context menu)
 *   2. Quarantine count on the "Proxmox MG" tab ("Proxmox MG (3)"): new spam-quarantine
 *      items since the user last opened the tab; polled every 10 min, cleared on open.
 * All PMG access goes through the Zimbra extension (this._api); the account is always the
 * logged-in Zimbra user.
 */

JtZbrPmg.BADGE_POLL_MS = 10 * 60 * 1000;
JtZbrPmg.BADGE_FIRST_MS = 8 * 1000;          // first check shortly after login
JtZbrPmg.DEFAULT_SEEN_AGE = 7 * 86400;       // never opened → count the last 7 days (PMG GUI default)
JtZbrPmg.MAX_SENDERS = 20;
JtZbrPmg.SENDER_RE = /^(\*|[a-z0-9._%+\-]{1,64})@[a-z0-9\-]+(\.[a-z0-9\-]+)+$/;

/* ---- sender helpers ----------------------------------------------------- */

JtZbrPmg.myAddress = function() {
	var a = appCtxt.getActiveAccount && appCtxt.getActiveAccount();
	return ((a && a.name) || appCtxt.get(ZmSetting.USERNAME) || "").toLowerCase();
};

/* From-address of a message or conversation (first sender that isn't me). */
JtZbrPmg.senderOf = function(item) {
	if (!item) {
		return null;
	}
	var me = JtZbrPmg.myAddress();
	var cands = [];
	if (item.getAddress && item.type === ZmItem.MSG) {
		cands.push(item.getAddress(AjxEmailAddress.FROM));
	} else if (item.getAddresses) {
		var v = item.getAddresses(AjxEmailAddress.FROM);
		cands = (v && v.getArray) ? v.getArray() : [];
	}
	for (var i = 0; i < cands.length; i++) {
		var addr = cands[i] && cands[i].getAddress && cands[i].getAddress();
		addr = addr ? String(addr).toLowerCase() : "";
		if (addr && addr !== me && JtZbrPmg.SENDER_RE.test(addr)) {
			return addr;
		}
	}
	return null;
};

JtZbrPmg.domainPattern = function(addr) {
	var at = addr.lastIndexOf("@");
	return at > 0 ? "*" + addr.slice(at) : null;
};

/* ---- trust / block -------------------------------------------------------- */

/*
 * verb: "welcome" | "block" | "unwelcome" | "unblock"; senders: array of "local@domain" or "*@domain".
 * Every action asks first (user 2026-12-04: one click must never change the lists — easy to misclick).
 * For a single address the dialog says what really happens: already on that list → nothing to do;
 * on the other list → it moves (PMG keeps an address in one list only).
 */
JtZbrPmg.prototype._listAction = function(verb, senders, origin) {
	var list = [], own = JtZbrPmg.domainPattern(JtZbrPmg.myAddress()), ownSkipped = false;
	for (var i = 0; i < senders.length && list.length < JtZbrPmg.MAX_SENDERS; i++) {
		var s = senders[i] && String(senders[i]).toLowerCase();
		if (verb === "welcome" && s && s === own) {
			ownSkipped = true;   // trusting the own domain would let forged own-domain senders skip PMG (the server refuses it too)
			continue;
		}
		if (s && JtZbrPmg.SENDER_RE.test(s) && AjxUtil.indexOf(list, s) === -1 && s !== JtZbrPmg.myAddress()) {
			list.push(s);
		}
	}
	if (!list.length && ownSkipped) {
		appCtxt.setStatusMsg(this.getMessage("ownDomain"), ZmStatusView.LEVEL_WARNING);
		return;
	}
	if (!list.length) {
		appCtxt.setStatusMsg(this.getMessage("noSender"), ZmStatusView.LEVEL_WARNING);
		return;
	}
	if (list.length > 1 || verb.indexOf("un") === 0) {
		this._confirmList(verb, list, null);
		return;
	}
	// one address: look at the lists first. origin = the sender address (for "*@domain", the status of its domain)
	var target = list[0];
	var probe = target.indexOf("*@") === 0 ? origin : target;
	if (!probe || !JtZbrPmg.SENDER_RE.test(probe) || probe.indexOf("*@") === 0) {
		this._confirmList(verb, list, null);
		return;
	}
	this._listStatus(probe, function(st) {
		var cur = st ? (target.indexOf("*@") === 0 ? st.domain : st.sender) : null;
		if (cur === verb) {
			appCtxt.setStatusMsg(AjxMessageFormat.format(this.getMessage(verb === "block" ? "alreadyBlocked" : "alreadyTrusted"),
				[target]), ZmStatusView.LEVEL_INFO);
			return;
		}
		this._confirmList(verb, list, cur);
	});
};

/* {sender, domain} ∈ "welcome" | "block" | "none" for one address (cached a few minutes); null when PMG is not reachable. */
JtZbrPmg.STATUS_TTL_MS = 3 * 60 * 1000;
JtZbrPmg.prototype._listStatus = function(sender, callback, fresh) {
	this._statusCache = this._statusCache || {};
	var c = this._statusCache[sender];
	if (!fresh && c && c.until > new Date().getTime()) {
		callback.call(this, c.st);
		return;
	}
	this._api({ action: "status", sender: sender }, function(status, data) {
		var st = status === 200 && data && data.ok ? { sender: data.sender, domain: data.domain } : null;
		if (st) {
			this._statusCache[sender] = { st: st, until: new Date().getTime() + JtZbrPmg.STATUS_TTL_MS };
		}
		callback.call(this, st);
	});
};

JtZbrPmg.prototype._confirmList = function(verb, list, current) {
	var shown = JtZbrPmg.encAttr(list.join(", "));
	var key = verb === "block" ? (current === "welcome" ? "confirmMoveToBlock" : "confirmBlock")
		: verb === "welcome" ? (current === "block" ? "confirmMoveToTrust" : "confirmTrust")
		: verb === "unblock" ? "confirmUnblock" : "confirmUntrust";
	var dlg = appCtxt.getYesNoMsgDialog();
	dlg.reset();
	dlg.setMessage(AjxMessageFormat.format(this.getMessage(key), [shown]), DwtMessageDialog.WARNING_STYLE);
	// Enter = "No" and the focus on "No", so a stray Enter changes nothing. The dialog is Zimbra's shared one:
	// put Enter back on "Yes" when it closes.
	var restore = function() {
		if (dlg.associateEnterWithButton) {
			dlg.associateEnterWithButton(DwtDialog.YES_BUTTON);
		}
	};
	dlg.registerCallback(DwtDialog.YES_BUTTON, function() {
		restore();
		dlg.popdown();
		this._doListAction(verb, list);
	}, this);
	dlg.registerCallback(DwtDialog.NO_BUTTON, function() {
		restore();
		dlg.popdown();
	}, this);
	if (dlg.associateEnterWithButton) {
		dlg.associateEnterWithButton(DwtDialog.NO_BUTTON);
	}
	dlg.popup();
	var no = dlg.getButton && dlg.getButton(DwtDialog.NO_BUTTON);
	if (no) {
		try {
			appCtxt.getKeyboardMgr().grabFocus(no);
		} catch (e) {
			if (no.focus) {
				no.focus();
			}
		}
	}
};

JtZbrPmg.prototype._doListAction = function(verb, list) {
	var me = this, done = 0, failed = [];
	var next = function() {
		if (done + failed.length === list.length) {
			if (failed.length) {
				appCtxt.setStatusMsg(AjxMessageFormat.format(me.getMessage("errAction"), [failed.join(", ")]),
					ZmStatusView.LEVEL_CRITICAL);
			} else {
				var dk = { block: "doneBlock", welcome: "doneTrust", unblock: "doneUnblock", unwelcome: "doneUntrust" }[verb];
				appCtxt.setStatusMsg(AjxMessageFormat.format(me.getMessage(dk), [list.join(", ")]) + " " + me.getMessage("manageHint"),
					ZmStatusView.LEVEL_INFO);
			}
			me._statusCache = {};          // the lists changed
			me._refreshVerdictStatus();    // update the verdict bars on screen
			return;
		}
		var sender = list[done + failed.length];
		me._api({ action: verb, sender: sender }, function(status, data) {
			if (status === 200 && data && data.ok) {
				done++;
			} else {
				failed.push(sender);
			}
			next();
		});
	};
	next();
};

/* Trust / block buttons on the verdict bar (called from jt_zbr_pmg_verdict.js, which puts them in the button group). */
JtZbrPmg.prototype._verdictActionsHtml = function(msg) {
	var sender = JtZbrPmg.senderOf(msg);
	if (!sender) {
		return "";
	}
	var enc = JtZbrPmg.encAttr, me = this;
	var domain = JtZbrPmg.domainPattern(sender) || "";
	// Short label on the button; full action + address in the tooltip (and for screen readers).
	var btn = function(action, cls, icon, shortKey, longKey, target) {
		var tip = enc(me.getMessage(longKey) + ": " + target);
		return "<button type='button' class='JtZbrPmgV-btn " + cls + "' data-jtzbrpmg='" + action + "' title='" + tip +
			"' aria-label='" + tip + "'><span class='JtZbrPmgV-btnIcon Img" + icon + "'></span>" +
			"<span class='JtZbrPmgV-btnText'>" + enc(me.getMessage(shortKey)) + "</span></button>";
	};
	return btn("welcome", "JtZbrPmgV-btnOk JtZbrPmgV-bTrust", "JtZbrPmg-trust", "btnTrust", "trustSender", sender) +
		btn("block", "JtZbrPmgV-btnBad JtZbrPmgV-bBlock", "JtZbrPmg-block", "btnBlock", "blockSender", sender) +
		btn("blockDomain", "JtZbrPmgV-btnBad JtZbrPmgV-bBlockDomain", "JtZbrPmg-blockDomain", "btnBlockDomain", "blockDomain", domain);
};

JtZbrPmg.prototype._wireVerdictActions = function(bar, msg) {
	var sender = JtZbrPmg.senderOf(msg);
	if (!sender) {
		return;
	}
	bar.setAttribute("data-jtzbrpmg-sender", sender);
	var links = bar.querySelectorAll("[data-jtzbrpmg]");
	var me = this;
	for (var i = 0; i < links.length; i++) {
		links[i].onclick = function() {
			// the button's current action (it changes with the list status: trust ⇄ untrust ...)
			var a = this.getAttribute("data-jtzbrpmg");
			var dom = JtZbrPmg.domainPattern(sender);
			var map = { welcome: ["welcome", sender], unwelcome: ["unwelcome", sender], block: ["block", sender],
				unblock: ["unblock", sender], blockDomain: ["block", dom], unblockDomain: ["unblock", dom] };
			if (map[a]) {
				me._listAction(map[a][0], [map[a][1]], sender);
			}
		};
	}
	this._updateVerdictStatus(bar, sender, false);
};

/*
 * Status on the verdict bar: "Trusted" / "Blocked" / "Domain trusted" / "Domain blocked" chips, and the buttons turn
 * into their opposite (Trust → Untrust, Block → Unblock, Block domain → Unblock domain), so nothing is clicked in vain.
 */
JtZbrPmg.prototype._updateVerdictStatus = function(bar, sender, fresh) {
	this._listStatus(sender, function(st) {
		if (!st || !bar.parentNode) {
			return;
		}
		var me = this, enc = JtZbrPmg.encAttr;
		var old = bar.querySelectorAll(".JtZbrPmgV-status");
		for (var i = 0; i < old.length; i++) {
			old[i].parentNode.removeChild(old[i]);
		}
		var chips = [];
		if (st.sender === "welcome") { chips.push(["ok", "statusTrusted"]); }
		if (st.sender === "block") { chips.push(["bad", "statusBlocked"]); }
		if (st.domain === "welcome") { chips.push(["ok", "statusDomainTrusted"]); }
		if (st.domain === "block") { chips.push(["bad", "statusDomainBlocked"]); }
		var row = bar.querySelector(".JtZbrPmgV-main");
		var anchor = row && row.querySelector(".JtZbrPmgV-server");
		for (var j = 0; row && j < chips.length; j++) {
			var c = document.createElement("span");
			c.className = "JtZbrPmgV-chip JtZbrPmgV-status JtZbrPmgV-" + chips[j][0];
			c.innerHTML = "<b>" + enc(me.getMessage(chips[j][1])) + "</b>";
			row.insertBefore(c, anchor || null);
		}
		var dom = JtZbrPmg.domainPattern(sender);
		var set = function(sel, on, action, shortKey, longKey, target, offAction, offShort, offLong) {
			var b = bar.querySelector(sel);
			if (!b) {
				return;
			}
			var tip = me.getMessage(on ? longKey : offLong) + ": " + target;
			b.setAttribute("data-jtzbrpmg", on ? action : offAction);
			b.setAttribute("title", tip);
			b.setAttribute("aria-label", tip);
			var txt = b.querySelector(".JtZbrPmgV-btnText");
			if (txt) {
				txt.innerHTML = enc(me.getMessage(on ? shortKey : offShort));
			}
		};
		set(".JtZbrPmgV-bTrust", st.sender === "welcome", "unwelcome", "btnUntrust", "untrustSender", sender, "welcome", "btnTrust", "trustSender");
		set(".JtZbrPmgV-bBlock", st.sender === "block", "unblock", "btnUnblock", "unblockSender", sender, "block", "btnBlock", "blockSender");
		set(".JtZbrPmgV-bBlockDomain", st.domain === "block", "unblockDomain", "btnUnblockDomain", "unblockDomain", dom, "blockDomain", "btnBlockDomain", "blockDomain");
	}, fresh);
};

/* After a list change: refresh every verdict bar on screen. */
JtZbrPmg.prototype._refreshVerdictStatus = function() {
	var bars = document.querySelectorAll(".JtZbrPmgV[data-jtzbrpmg-sender]");
	for (var i = 0; i < bars.length; i++) {
		this._updateVerdictStatus(bars[i], bars[i].getAttribute("data-jtzbrpmg-sender"), i === 0);
	}
};

/* "Proxmox MG ▸" submenu in the mail list (message / conversation) context menu. */
JtZbrPmg.prototype.onActionMenuInitialized = function(controller, menu) {
	if (!menu || !window.ZmMailListController || !(controller instanceof ZmMailListController)) {
		return;
	}
	var id = "JTZBRPMG_MENU";
	if (menu.getMenuItem && menu.getMenuItem(id)) {
		return;
	}
	if (menu.createSeparator) {
		menu.createSeparator();
	}
	// Every mail list (inbox, search results, conversation...) has its own action menu, and the
	// 3rd argument becomes the DOM id — it must be unique per menu, or Dwt re-uses another
	// menu's element and the item silently ends up in the wrong menu.
	var root = menu.createMenuItem(id, { text: this.getMessage("menuTitle"), image: "JtZbrPmg-tabIcon" },
		Dwt.getNextId("JtZbrPmgMenu_"));
	var sub = new ZmPopupMenu(root);
	root.setMenu(sub);

	// [id, message key, verb, whole domain, icon]  — icons: Img<name> classes in jt_zbr_pmg.css
	var items = [
		["JTZBRPMG_TRUST", "trustSender", "welcome", false, "JtZbrPmg-trust"],
		["JTZBRPMG_TRUST_DOMAIN", "trustDomain", "welcome", true, "JtZbrPmg-trustDomain"],
		["JTZBRPMG_BLOCK", "blockSender", "block", false, "JtZbrPmg-block"],
		["JTZBRPMG_BLOCK_DOMAIN", "blockDomain", "block", true, "JtZbrPmg-blockDomain"]
	];
	for (var i = 0; i < items.length; i++) {
		var mi = sub.createMenuItem(items[i][0], { text: this.getMessage(items[i][1]), image: items[i][4] },
			Dwt.getNextId("JtZbrPmgMenuItem_"));
		mi.addSelectionListener(new AjxListener(this, this._menuAction, [controller, items[i][2], items[i][3]]));
	}
};

JtZbrPmg.prototype._menuAction = function(controller, verb, wholeDomain) {
	var lv = controller.getListView && controller.getListView();
	var sel = lv ? lv.getSelection() : [];
	var senders = [], first = null;
	for (var i = 0; i < sel.length; i++) {
		var s = JtZbrPmg.senderOf(sel[i]);
		if (s) {
			first = first || s;
			senders.push(wholeDomain ? JtZbrPmg.domainPattern(s) : s);
		}
	}
	this._listAction(verb, senders, first);   // first: lets a single "*@domain" look up its status
};

/* ---- quarantine count badge ---------------------------------------------- */

JtZbrPmg.prototype._seenKey = function() {
	return "jtZbrPmg.lastSeen." + JtZbrPmg.myAddress();
};

JtZbrPmg.prototype._getSeen = function() {
	var v = 0;
	try {
		v = parseInt(window.localStorage.getItem(this._seenKey()), 10) || 0;
	} catch (e) {
		v = 0;
	}
	return v || Math.floor(new Date().getTime() / 1000) - JtZbrPmg.DEFAULT_SEEN_AGE;
};

JtZbrPmg.prototype._markSeen = function() {
	try {
		window.localStorage.setItem(this._seenKey(), String(Math.floor(new Date().getTime() / 1000)));
	} catch (e) {
		// storage blocked: the badge just keeps counting from the default window
	}
	this._setBadge(0);
	this._badgeAtLoad = 0;   // the count starts again from now
};

JtZbrPmg.prototype._initBadge = function() {
	var me = this;
	window.setTimeout(function() { me._refreshBadge(); }, JtZbrPmg.BADGE_FIRST_MS);
	window.setInterval(function() { me._refreshBadge(); }, JtZbrPmg.BADGE_POLL_MS);
};

JtZbrPmg.prototype._refreshBadge = function() {
	var cur = appCtxt.getCurrentAppName && appCtxt.getCurrentAppName();
	if (cur === this._appName) {
		return;   // the user is looking at the quarantine right now
	}
	var sentAt = Math.floor(new Date().getTime() / 1000);
	this._api({ action: "count", since: this._getSeen() }, function(status, data) {
		if (status === 200 && data && typeof data.count === "number") {
			this._setBadge(data.count);
			if (this._loadedAt && sentAt <= this._loadedAt) {
				this._badgeAtLoad = data.count;   // counted before the PMG page loaded: those are in its list
			}
		}
	});
};

JtZbrPmg.prototype._setBadge = function(n) {
	this._badgeCount = n;
	var chooser = appCtxt.getAppController().getAppChooser();
	var btn = chooser && chooser.getButton(this._appName);
	if (!btn) {
		return;
	}
	var label = this.getMessage("tabLabel");
	btn.setText(n > 0 ? label + " (" + (n > 99 ? "99+" : n) + ")" : label);
	btn.setToolTipContent(n > 0
		? AjxMessageFormat.format(this.getMessage("badgeTooltip"), [n])
		: this.getMessage("tabTooltip"), true);
	// the colour Zimbra gives the tab "Mail" for new mail; opening this tab sets the count to 0
	btn.showAlert(n > 0 && appCtxt.getCurrentAppName() !== this._appName);
};

/* ---- left "Zimlets" panel item --------------------------------------------- */

JtZbrPmg.prototype._openTab = function() {
	appCtxt.getAppController().activateApp(this._appName);
};

JtZbrPmg.prototype.singleClicked = function() {
	this._openTab();
};

JtZbrPmg.prototype.doubleClicked = function() {
	this._openTab();
};

JtZbrPmg.prototype.menuItemSelected = function(contextMenu, menuItemId) {
	if (menuItemId === "JTZBRPMG_OPEN") {
		this._openTab();
	} else if (menuItemId === "JTZBRPMG_SOURCE") {
		this._openSource();
	} else if (menuItemId === "JTZBRPMG_RELOAD") {
		this._openTab();
		if (this._rendered) {
			this._connect();
		}
	}
};

/* Mail (messages or conversations) dropped on the panel item → block the sender(s), with confirmation. */
JtZbrPmg.prototype.doDrop = function(obj) {
	var list = AjxUtil.toArray(obj);
	var senders = [];
	for (var i = 0; i < list.length; i++) {
		var s = JtZbrPmg.senderOf(list[i] && (list[i].srcObj || list[i]));
		if (s) {
			senders.push(s);
		}
	}
	this._listAction("block", senders);
};
