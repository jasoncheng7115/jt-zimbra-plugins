/*
 * jt-zbr-pmg — Classic UI zimlet: "Proxmox MG" tab showing the user's own native
 * Proxmox Mail Gateway quarantine, without a second login.
 *
 * Flow: tab opened → POST /service/extension/jt-zbr-pmg (Zimbra session + CSRF token)
 *       → {url: "https://<pmg>:8007/sso?c=<one-time code>"} → iframe loads it
 *       → PMG sets its own login cookie and shows /quarantine.
 * No PMG credential or ticket ever passes through this script.
 */

function jt_zbr_pmg_HandlerObject() {
}
jt_zbr_pmg_HandlerObject.prototype = new ZmZimletBase();
jt_zbr_pmg_HandlerObject.prototype.constructor = jt_zbr_pmg_HandlerObject;

var JtZbrPmg = jt_zbr_pmg_HandlerObject;

JtZbrPmg.VERSION = "1.1.0";   // set by release.sh
JtZbrPmg.ENDPOINT = "/service/extension/jt-zbr-pmg";
// HTML encoding for text AND attribute values. Zimbra's AjxStringUtil.htmlEncode only encodes < > &, so a quote in a
// mail header (e.g. the HELO name) could end a quoted attribute and inject markup — always use this one.
JtZbrPmg.encAttr = function(s) {
	return AjxStringUtil.htmlEncode(s === null || s === undefined ? "" : String(s)).replace(/"/g, "&quot;").replace(/'/g, "&#39;");
};
// Source code (AGPL-3.0 section 13: users interacting over a network must be offered the source).
JtZbrPmg.SOURCE_URL = "https://github.com/jasoncheng7115/jt-zimbra-plugins/tree/main/plugins/jt-zbr-pmg";
JtZbrPmg.SSO_URL_RE = /^https:\/\/[A-Za-z0-9.\-]+(:\d+)?\/sso\?c=[0-9a-f]{64}$/;

JtZbrPmg.prototype.init = function() {
	this._loadInfo();
	if (appCtxt.isChildWindow) {   // message opened in a new window: only the verdict bar (no tab, no badge, no preload)
		this._initVerdict();
		return;
	}
	this._appName = this.createApp(this.getMessage("tabLabel"), "JtZbrPmg-tabIcon", this.getMessage("tabTooltip"));
	this._hideLeftNav();
	this._initVerdict();   // PMG verdict bar in the reading pane (jt_zbr_pmg_verdict.js)
	this._initBadge();     // quarantine count on the tab (jt_zbr_pmg_actions.js)
	this._initLogout();    // signing out of Zimbra signs out of PMG too

	// Sign in to PMG in the background shortly after login, so the tab opens instantly.
	if (JtZbrPmg.PRELOAD_DELAY_MS >= 0) {
		window.setTimeout(AjxCallback.simpleClosure(this._preload, this), JtZbrPmg.PRELOAD_DELAY_MS);
	}
};

// Delay after login before PMG is loaded in the background (ms); -1 disables preloading.
JtZbrPmg.PRELOAD_DELAY_MS = 5000;

/*
 * From the extension, once per page: the addresses PMG delivers mail from (the verdict bar is shown only for mail
 * that came through PMG) and PMG's sign-out URL. Callers wait with _whenInfo(fn); fn runs once it is known (also when
 * it failed: then _info.relays is empty and no bar is shown).
 */
JtZbrPmg.LOGOUT_URL_RE = /^https:\/\/[A-Za-z0-9.\-]+(:\d+)?\/logout$/;
JtZbrPmg.prototype._loadInfo = function() {
	this._infoWait = [];
	this._api({ action: "info" }, function(status, data) {
		var relays = status === 200 && data && Array.isArray(data.relays) ? data.relays.filter(function(ip) {
			return typeof ip === "string" && /^[0-9a-f.:]{2,45}$/i.test(ip);
		}) : [];
		var hosts = status === 200 && data && Array.isArray(data.hosts) ? data.hosts.filter(function(n) {
			return typeof n === "string" && /^[a-z0-9.\-]{1,253}$/.test(n);
		}) : [];
		var logout = status === 200 && data && typeof data.logout === "string" && JtZbrPmg.LOGOUT_URL_RE.test(data.logout) ? data.logout : "";
		var zrelays = status === 200 && data && Array.isArray(data.zrelays) ? data.zrelays.filter(function(ip) {
			return typeof ip === "string" && /^[0-9a-f.:]{2,45}$/i.test(ip);
		}) : [];
		var ports = status === 200 && data && Array.isArray(data.amavisPorts) ? data.amavisPorts.filter(function(p) {
			return typeof p === "string" && /^[0-9]{1,5}$/.test(p);
		}) : [];
		var spam = status === 200 && data && data.spam && typeof data.spam === "object" ? data.spam : null;   // checked by spamLevels
		this._info = { relays: relays, hosts: hosts, zrelays: zrelays, ports: ports.length ? ports : null, logout: logout, spam: spam };
		var w = this._infoWait;
		this._infoWait = [];
		for (var i = 0; i < w.length; i++) {
			w[i].call(this);
		}
	});
};
JtZbrPmg.prototype._whenInfo = function(fn) {
	if (this._info) {
		fn.call(this);
	} else {
		this._infoWait.push(fn);
	}
};

/*
 * Zimbra logout → PMG sign-out: PMG's login cookie (set for the quarantine tab) is expired by the PMG component
 * (POST /logout on the sign-in port). The logout is held back until the sign-out page has loaded (at most
 * LOGOUT_WAIT_MS). Closing or reloading the browser tab also signs out (a beacon on pagehide).
 */
JtZbrPmg.LOGOUT_WAIT_MS = 1500;
JtZbrPmg.prototype._pmgSignOut = function(done) {
	var url = this._info && this._info.logout;
	if (!url || this._signedOut) {
		if (done) { done(); }
		return;
	}
	this._signedOut = true;
	var finished = false;
	var finish = function() {
		if (!finished) {
			finished = true;
			if (done) { done(); }
		}
	};
	try {
		if (navigator.sendBeacon) {
			navigator.sendBeacon(url);
		}
	} catch (e) {
		// no beacon: the frame below does it
	}
	if (!done) {
		return;
	}
	// the sign-out page is loaded with a POST (PMG accepts nothing else there) into a hidden frame
	var name = Dwt.getNextId("JtZbrPmgOut_");
	var f = document.createElement("iframe");
	f.name = name;
	f.style.cssText = "position:absolute;width:0;height:0;border:0;visibility:hidden";
	f.setAttribute("sandbox", "allow-same-origin");   // no scripts; same origin so the cookie change counts
	f.setAttribute("referrerpolicy", "no-referrer");
	f.setAttribute("aria-hidden", "true");
	document.body.appendChild(f);
	f.onload = finish;
	var form = document.createElement("form");
	form.method = "POST";
	form.action = url;
	form.target = name;
	form.style.display = "none";
	document.body.appendChild(form);
	form.submit();
	window.setTimeout(finish, JtZbrPmg.LOGOUT_WAIT_MS);
};

JtZbrPmg.prototype._initLogout = function() {
	var me = this;
	if (window.ZmZimbraMail && ZmZimbraMail.logOff && !ZmZimbraMail.logOff._jtZbrPmg) {
		var orig = ZmZimbraMail.logOff;
		var wrapped = function() {
			var args = arguments, self = this;
			if (me._signedOut || !me._info || !me._info.logout || appCtxt.isChildWindow) {
				return orig.apply(self, args);
			}
			me._pmgSignOut(function() { orig.apply(self, args); });
		};
		wrapped._jtZbrPmg = true;
		ZmZimbraMail.logOff = wrapped;
	}
	// tab closed or reloaded (not when the page is only put in the back/forward cache)
	window.addEventListener("pagehide", function(ev) {
		if (!ev.persisted && me._loadedAt) {
			me._signedOut = false;
			me._pmgSignOut(null);
		}
	});
};

/* Zimbra notifies zimlets on logout (also for a logout started by a reference that bypasses the wrapper above) */
JtZbrPmg.prototype.onLogoff = function() {
	if (!appCtxt.isChildWindow) {
		this._pmgSignOut(null);
	}
};

/*
 * Background preload: build the tab's (still hidden) view, run the SSO and load the PMG GUI
 * into its iframe. Opening the tab later just shows the already signed-in page. The iframe is
 * never moved in the DOM (that would reload it). PMG renews its own ticket while loaded.
 */
JtZbrPmg.prototype._preload = function() {
	if (this._rendered) {
		return;
	}
	try {
		this._render();
		this._connect();
	} catch (e) {
		this._rendered = false;   // fall back to loading on first open
	}
};

/*
 * PMG has its own navigation, so give it the full width: hide Zimbra's left column
 * (new button, folder/zimlet tree, mini calendar, sash) for this tab only. The top toolbar
 * row stays (the skin keeps its height even when hidden) and carries our Reload button — the same mechanism Zimbra uses for its own full-width views.
 * The view is created lazily on first show, so hook the controller's getView().
 */
JtZbrPmg.HIDDEN_COMPONENTS = ZmAppViewMgr.LEFT_NAV;

JtZbrPmg.prototype._hideLeftNav = function() {
	var app = appCtxt.getApp(this._appName);
	var ctlr = app && app.getController();
	if (!ctlr || ctlr._jtZbrPmgHooked) {
		return;
	}
	ctlr._jtZbrPmgHooked = true;
	var origGetView = ctlr.getView;
	ctlr.getView = function() {
		var isNew = !this._view;
		var view = origGetView.apply(this, arguments);
		if (isNew) {
			appCtxt.getAppViewMgr().setHiddenComponents(this.getDefaultViewType(), JtZbrPmg.HIDDEN_COMPONENTS, true);
		}
		return view;
	};
};

/* First time the tab is opened. */
JtZbrPmg.prototype.appLaunch = function(appName) {
	if (appName !== this._appName) {
		return;
	}
	if (!this._rendered) {   // not preloaded (yet)
		this._render();
		this._connect();
		this._markSeen();
		return;
	}
	this._showFresh();
};

JtZbrPmg.prototype.appActive = function(appName, active) {
	if (appName === this._appName && active) {
		this._showFresh();
	}
	// The PMG GUI renews its own ticket while it is open. If it ever falls back to its login window,
	// the "Reload" button starts a fresh SSO.
};

// The count of quarantined mail since this many seconds before the page loaded is the baseline for "new since then".
JtZbrPmg.FRESH_WINDOW_S = 600;

/* The PMG page has loaded: remember how much quarantined mail there was, to tell later whether new mail came in. */
JtZbrPmg.prototype._takeBaseline = function() {
	var since = this._loadedAt - JtZbrPmg.FRESH_WINDOW_S;
	this._baseSince = since;
	this._base = null;
	this._api({ action: "count", since: since }, function(status, data) {
		if (this._baseSince === since && status === 200 && data && typeof data.count === "number") {
			this._base = data.count;
		}
	});
};

/*
 * The tab is shown. The PMG page was loaded earlier (background preload or an earlier visit) and does not refresh its
 * list by itself; it is another origin, so its list cannot be refreshed from here either. When mail was quarantined
 * after the page loaded - the count on the tab went up since then, or there is more quarantined mail than when it
 * loaded - sign in again, which loads the current list.
 */
JtZbrPmg.prototype._showFresh = function() {
	var pending = (this._badgeCount || 0) > (this._badgeAtLoad || 0);   // the tab's count went up after the page loaded
	this._markSeen();
	if (!this._loadedAt || this._busy || this._loadingSso || this._checking) {
		return;   // still loading: the list it shows is current
	}
	if (pending) {
		this._connect();
		return;
	}
	if (this._base === null || this._base === undefined) {
		return;   // no baseline (the count failed): the Reload button is there
	}
	var since = this._baseSince, base = this._base;
	this._checking = true;
	this._api({ action: "count", since: since }, function(status, data) {
		this._checking = false;
		if (status === 200 && data && data.count > base && this._baseSince === since && !this._busy && !this._loadingSso) {
			this._connect();
		}
	});
};

JtZbrPmg.prototype._render = function() {
	var app = appCtxt.getApp(this._appName);
	this._rendered = true;
	var id = Dwt.getNextId("JtZbrPmg_");
	this._frameId = id + "_frame";
	this._overlayId = id + "_overlay";
	this._retryId = id + "_retry";
	var m = AjxCallback.simpleClosure(function(k) { return JtZbrPmg.encAttr(this.getMessage(k)); }, this);

	app.setContent([
		"<div class='JtZbrPmg-wrap'>",
			"<div class='JtZbrPmg-stage'>",
				"<iframe id='", this._frameId, "' class='JtZbrPmg-frame' src='about:blank' ",
					// PMG may run scripts, forms, pop-ups and downloads in its own origin, but not navigate Zimbra's page
					"sandbox='allow-scripts allow-same-origin allow-forms allow-popups allow-downloads' ",
					"referrerpolicy='no-referrer' title='Proxmox Mail Gateway'></iframe>",
				"<div id='", this._overlayId, "' class='JtZbrPmg-overlay' role='status' aria-live='polite'>",
					"<div class='JtZbrPmg-spinner'></div>",
					"<ul class='JtZbrPmg-steps'>",
						"<li data-step='auth'>", m("stepAuth"), "</li>",
						"<li data-step='load'>", m("stepLoad"), "</li>",
					"</ul>",
					"<div class='JtZbrPmg-errmsg'></div>",
					"<button type='button' id='", this._retryId, "' class='JtZbrPmg-retry'>", m("retry"), "</button>",
				"</div>",
			"</div>",
		"</div>"
	].join(""));

	var connect = AjxCallback.simpleClosure(this._connect, this);
	document.getElementById(this._retryId).onclick = connect;
	this._addToolbarButtons(app, connect);

	var me = this;
	document.getElementById(this._frameId).onload = function() {
		// Fires for about:blank too; only the SSO navigation counts.
		if (me._loadingSso) {
			me._loadingSso = false;
			me._loadedAt = Math.floor(new Date().getTime() / 1000);
			me._takeBaseline();
			me._badgeAtLoad = me._badgeCount || 0;   // already in the list just loaded
			window.clearTimeout(me._loadTimer);
			me._setStep("done");
		}
	};
};

/* Native Zimbra toolbar button(s) in the tab's top toolbar row. */
JtZbrPmg.prototype._addToolbarButtons = function(app, connect) {
	var tb = app.getController().getToolbar && app.getController().getToolbar();
	if (!tb || this._tbReload) {
		return;
	}
	var b = new DwtToolBarButton({ parent: tb });
	b.setText(this.getMessage("reload"));
	b.setImage("Refresh");
	b.setToolTipContent(this.getMessage("reloadTooltip"), true);
	b.addSelectionListener(new AjxListener(this, function() { connect(); }));
	this._tbReload = b;

	tb.addFiller();
	// plugin version, left of the project website button
	var ver = new DwtText({ parent: tb, className: "JtZbrPmg-version" });
	ver.setText("v" + JtZbrPmg.VERSION);
	ver.setToolTipContent("jt-zbr-pmg " + JtZbrPmg.VERSION);
	var src = new DwtToolBarButton({ parent: tb });
	src.setText(this.getMessage("projectSite"));
	src.setImage("JtZbrPmg-project");
	src.setToolTipContent(this.getMessage("sourceTooltip"), true);
	src.addSelectionListener(new AjxListener(this, this._openSource));
};

JtZbrPmg.prototype._openSource = function() {
	window.open(JtZbrPmg.SOURCE_URL, "_blank", "noopener");
};

/*
 * Loading overlay state: "auth" (asking Zimbra/PMG for a sign-in), "load" (PMG page loading),
 * "done" (fade out), or an error message (shown with a Retry button).
 */
JtZbrPmg.prototype._setStep = function(step, errorText) {
	var ov = document.getElementById(this._overlayId);
	if (!ov) {
		return;
	}
	var order = ["auth", "load"];
	var cur = AjxUtil.indexOf(order, step);
	var items = ov.querySelectorAll(".JtZbrPmg-steps li");
	for (var i = 0; i < items.length; i++) {
		var idx = AjxUtil.indexOf(order, items[i].getAttribute("data-step"));
		items[i].className = step === "done" || (cur >= 0 && idx < cur) ? "JtZbrPmg-done"
			: idx === cur ? "JtZbrPmg-active" : "";
	}
	ov.querySelector(".JtZbrPmg-errmsg").innerHTML = errorText ? JtZbrPmg.encAttr(errorText) : "";
	ov.className = "JtZbrPmg-overlay" + (step === "done" ? " JtZbrPmg-hidden" : "") + (step === "error" ? " JtZbrPmg-failed" : "");
};

/*
 * Zimbra Classic skin → PMG theme ("crisp" = PMG light, "proxmox-dark" = PMG dark).
 * Inventory of all 19 skins shipped with Zimbra 10.1: every skin has a light
 * content background (AppC luminance 0.81–1.00) with dark text (#333), so all map to light.
 * twilight / waves / lake / carbon only have a dark header bar; the reading area is light.
 * Edit a value here to change the mapping; skins not listed fall back to measuring.
 */
JtZbrPmg.SKIN_THEME = {
	bare: "crisp", beach: "crisp", bones: "crisp", carbon: "crisp", harmony: "crisp",
	hotrod: "crisp", lake: "crisp", lavender: "crisp", lemongrass: "crisp", oasis: "crisp",
	pebble: "crisp", sand: "crisp", serenity: "crisp", sky: "crisp", smoke: "crisp",
	steel: "crisp", tree: "crisp", twilight: "crisp", waves: "crisp"
};

/*
 * Light or dark PMG theme for the current Zimbra skin: the table above, or — for an
 * unknown skin — the brightness actually rendered behind this tab.
 */
JtZbrPmg.prototype._pmgTheme = function() {
	var skin = appCtxt.get(ZmSetting.SKIN_NAME) || window.appCurrentSkin || "";
	if (JtZbrPmg.SKIN_THEME.hasOwnProperty(skin)) {
		return JtZbrPmg.SKIN_THEME[skin];
	}
	var el = document.getElementById(this._frameId);
	for (el = el && el.parentNode; el && el.nodeType === 1; el = el.parentNode) {
		var bg = window.getComputedStyle(el).backgroundColor || "";
		var m = bg.match(/rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([\d.]+))?\)/);
		if (m && (m[4] === undefined || parseFloat(m[4]) >= 0.5)) {
			var luminance = (0.2126 * m[1] + 0.7152 * m[2] + 0.0722 * m[3]) / 255;
			return luminance < 0.5 ? "proxmox-dark" : "crisp";
		}
	}
	return "crisp";
};

/*
 * POST an action to the Zimbra extension. callback(status, data) — data is the parsed JSON or null.
 * Identity comes from the Zimbra session cookie; the CSRF token + marker header are required.
 */
JtZbrPmg.prototype._api = function(body, callback) {
	var headers = {
		"Content-Type": "application/json",
		"X-Zimbra-Csrf-Token": window.csrfToken || "",
		"X-JtZbrPmg": "1"
	};
	AjxRpc.invoke(JSON.stringify(body || {}), JtZbrPmg.ENDPOINT, headers, new AjxCallback(this, function(resp) {
		var data = null;
		if (resp && resp.text) {
			try {
				data = JSON.parse(resp.text);
			} catch (e) {
				data = null;
			}
		}
		callback.call(this, resp && resp.success ? 200 : (resp ? resp.status : 0), data);
	}), false, 20000);
};

JtZbrPmg.prototype._connect = function() {
	if (this._busy) {
		return;
	}
	this._busy = true;
	this._loadingSso = false;
	this._setStep("auth");
	this._api({ action: "sso" }, this._handleConnect);
};

JtZbrPmg.LOAD_TIMEOUT_MS = 30000;

JtZbrPmg.prototype._handleConnect = function(status, data) {
	this._busy = false;

	var url = data && data.url;
	if (status !== 200 || !url || !JtZbrPmg.SSO_URL_RE.test(url)) {
		var key = status === 401 ? "errSession"
			: status === 403 && data && data.error === "domain" ? "errDomain"
			: status === 403 ? "errDenied"
			: status === 429 ? "errRate"
			: status === 502 ? "errPmg"
			: "errGeneric";
		this._setStep("error", this.getMessage(key) + (status ? " (" + status + ")" : ""));
		return;
	}

	// Open PMG in the same language as the Zimbra UI (zh_TW / ja / en ...); mapped on the PMG side.
	var locale = appCtxt.get(ZmSetting.LOCALE_NAME) || window.appRequestLocaleId || "";
	if (/^[a-z]{2,3}(_[A-Z]{2,3})?$/.test(locale)) {
		url += "&l=" + locale;
	}
	// ...and in a light/dark theme matching the current Zimbra skin.
	url += "&t=" + this._pmgTheme();

	var frame = document.getElementById(this._frameId);
	if (!frame) {
		return;
	}
	this._setStep("load");
	this._loadingSso = true;
	var me = this;
	window.clearTimeout(this._loadTimer);
	this._loadTimer = window.setTimeout(function() {
		if (me._loadingSso) {
			me._loadingSso = false;
			me._loadedAt = Math.floor(new Date().getTime() / 1000);
			me._takeBaseline();
			me._badgeAtLoad = me._badgeCount || 0;   // already in the list just loaded
			me._setStep("error", me.getMessage("errPmg"));
		}
	}, JtZbrPmg.LOAD_TIMEOUT_MS);
	frame.src = url;
};
