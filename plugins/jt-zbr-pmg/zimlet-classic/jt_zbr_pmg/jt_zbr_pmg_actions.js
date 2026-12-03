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
 * verb: "welcome" | "block"; senders: array of "local@domain" or "*@domain".
 * Blocking always asks for confirmation; trusting a whole domain too.
 */
JtZbrPmg.prototype._listAction = function(verb, senders) {
	var list = [];
	for (var i = 0; i < senders.length && list.length < JtZbrPmg.MAX_SENDERS; i++) {
		var s = senders[i] && String(senders[i]).toLowerCase();
		if (s && JtZbrPmg.SENDER_RE.test(s) && AjxUtil.indexOf(list, s) === -1 && s !== JtZbrPmg.myAddress()) {
			list.push(s);
		}
	}
	if (!list.length) {
		appCtxt.setStatusMsg(this.getMessage("noSender"), ZmStatusView.LEVEL_WARNING);
		return;
	}
	var shown = AjxStringUtil.htmlEncode(list.join(", "));
	var needConfirm = verb === "block" || list.join(",").indexOf("*@") !== -1;
	if (!needConfirm) {
		this._doListAction(verb, list);
		return;
	}
	var dlg = appCtxt.getYesNoMsgDialog();
	dlg.reset();
	dlg.setMessage(AjxMessageFormat.format(this.getMessage(verb === "block" ? "confirmBlock" : "confirmTrust"), [shown]),
		DwtMessageDialog.WARNING_STYLE);
	dlg.registerCallback(DwtDialog.YES_BUTTON, function() {
		dlg.popdown();
		this._doListAction(verb, list);
	}, this);
	dlg.popup();
};

JtZbrPmg.prototype._doListAction = function(verb, list) {
	var me = this, done = 0, failed = [];
	var next = function() {
		if (done + failed.length === list.length) {
			if (failed.length) {
				appCtxt.setStatusMsg(AjxMessageFormat.format(me.getMessage("errAction"), [failed.join(", ")]),
					ZmStatusView.LEVEL_CRITICAL);
			} else {
				appCtxt.setStatusMsg(AjxMessageFormat.format(me.getMessage(verb === "block" ? "doneBlock" : "doneTrust"),
					[list.join(", ")]) + " " + me.getMessage("manageHint"), ZmStatusView.LEVEL_INFO);
			}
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

/* Buttons on the verdict bar (called from jt_zbr_pmg_verdict.js). */
JtZbrPmg.prototype._verdictActionsHtml = function(msg) {
	var sender = JtZbrPmg.senderOf(msg);
	if (!sender) {
		return "";
	}
	var enc = AjxStringUtil.htmlEncode, me = this;
	var domain = JtZbrPmg.domainPattern(sender) || "";
	// Short label on the button; full action + address in the tooltip (and for screen readers).
	var btn = function(action, cls, icon, shortKey, longKey, target) {
		var tip = enc(me.getMessage(longKey) + ": " + target);
		return "<button type='button' class='JtZbrPmgV-btn " + cls + "' data-jtzbrpmg='" + action + "' title='" + tip +
			"' aria-label='" + tip + "'><span class='JtZbrPmgV-btnIcon Img" + icon + "'></span>" +
			"<span class='JtZbrPmgV-btnText'>" + enc(me.getMessage(shortKey)) + "</span></button>";
	};
	return "<span class='JtZbrPmgV-actions'>" +
		btn("welcome", "JtZbrPmgV-btnOk", "JtZbrPmg-trust", "btnTrust", "trustSender", sender) +
		btn("block", "JtZbrPmgV-btnBad", "JtZbrPmg-block", "btnBlock", "blockSender", sender) +
		btn("blockDomain", "JtZbrPmgV-btnBad", "JtZbrPmg-blockDomain", "btnBlockDomain", "blockDomain", domain) +
		"</span>";
};

JtZbrPmg.prototype._wireVerdictActions = function(bar, msg) {
	var sender = JtZbrPmg.senderOf(msg);
	if (!sender) {
		return;
	}
	var links = bar.querySelectorAll("[data-jtzbrpmg]");
	var me = this;
	for (var i = 0; i < links.length; i++) {
		links[i].onclick = function() {
			var a = this.getAttribute("data-jtzbrpmg");
			if (a === "welcome") {
				me._listAction("welcome", [sender]);
			} else if (a === "block") {
				me._listAction("block", [sender]);
			} else if (a === "blockDomain") {
				me._listAction("block", [JtZbrPmg.domainPattern(sender)]);
			}
		};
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
	var senders = [];
	for (var i = 0; i < sel.length; i++) {
		var s = JtZbrPmg.senderOf(sel[i]);
		if (s) {
			senders.push(wholeDomain ? JtZbrPmg.domainPattern(s) : s);
		}
	}
	this._listAction(verb, senders);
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
	this._api({ action: "count", since: this._getSeen() }, function(status, data) {
		if (status === 200 && data && typeof data.count === "number") {
			this._setBadge(data.count);
		}
	});
};

JtZbrPmg.prototype._setBadge = function(n) {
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
