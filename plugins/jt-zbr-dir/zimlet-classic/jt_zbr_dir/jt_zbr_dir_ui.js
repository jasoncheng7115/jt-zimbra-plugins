/*
 * jt-zbr-dir - the user's own address-book passwords (SPEC 8.2, 17.4). Shared UI core of both zimlets:
 *   Classic: jt_zbr_dir.js shows it in a dialog (Zimlets panel item "Address book password");
 *   Modern:  zimlet-modern/build.py puts this file into index.js; the page /integrations/jt-zbr-dir mounts it.
 *
 * Plain DOM, no Zimbra objects: the host hands in
 *   t(key)              the raw text of a key (the .properties of the UI language), the key itself when unknown
 *   api(body, cb)       POST body to /service/extension/jt-zbr-dir; cb(status, data) - data = parsed JSON or null
 *   dark, version, lang
 *
 * Rules kept here:
 *   - ES3 and ASCII only (Zimbra's server-side zimlet compiler); non-ASCII only through the .properties files.
 *   - Methods on the prototype and small top-level helpers, no deep nesting: Zimbra's zimlet compressor renames all
 *     locals of functions nested in long scope chains to one name (see the jt-zbr-kanban note).
 *   - Every server value is put in the page as text (createTextNode); no innerHTML anywhere.
 *   - Passwords travel only in the POST body. Password inputs are emptied after each create attempt, when the form is
 *     left and when the UI is closed; a generated password is kept only while it is shown and dropped on "Done".
 */

function JtZbrDirUI(opts) {
	this._t = opts.t;
	this._call = opts.api;
	this._version = opts.version || "";
	this._dark = !!opts.dark;
	this._root = null;
	this._body = null;
	this._gen = 0;             // mount generation: answers that arrive after unmount / remount are dropped
	this._view = "passwords";  // passwords | setup | usage
	this._mode = "list";       // list | create | shown
	this._info = null;
	this._infoStatus = 0;      // 0 = loading, 200 = loaded, else the failed status
	this._infoErr = null;
	this._usage = null;
	this._usageStatus = 0;
	this._flash = [];          // [{kind, text}] messages shown above the list once
	this._confirmId = "";
	this._busy = false;
	this._f = null;            // the create form's elements
	this._shown = null;        // {device, pw, pushed} while a generated password is on screen
	this._checkTimer = 0;
	this._checkSeq = 0;
}

JtZbrDirUI.DEVICE_MAX = 40;
JtZbrDirUI.CHECK_DELAY_MS = 500;
JtZbrDirUI.RULES = ["length", "classes", "contains_name", "common", "sequence", "bad_char", "too_long", "same_as_mailbox"];
JtZbrDirUI.RULE_KEY = {
	length: "ruleLength", classes: "ruleClasses", contains_name: "ruleName", common: "ruleCommon",
	sequence: "ruleSequence", bad_char: "ruleBadChar", too_long: "ruleTooLong", same_as_mailbox: "ruleSame"
};
// shown only while they fail (rare: everyone else sees the five main rules)
JtZbrDirUI.RULE_QUIET = { bad_char: true, too_long: true, same_as_mailbox: true };
JtZbrDirUI.REASONS = {
	bad_password: "reason_bad_password", expired: "reason_expired", suspended: "reason_suspended",
	throttled: "reason_throttled", no_credential: "reason_no_credential", too_many_sessions: "reason_too_many_sessions",
	unauthenticated_bind: "reason_unauthenticated_bind", no_account: "reason_no_account", ambiguous_name: "reason_ambiguous_name",
	bad_name: "reason_bad_name", ip_blocked: "reason_ip_blocked", anonymous: "reason_anonymous", sasl: "reason_sasl",
	ldapv2: "reason_ldapv2"
};
/* reasons of a refused whole address book download (event directory_download_refused) */
JtZbrDirUI.DL_REASONS = {
	account_limit: "dlReason_account_limit", net_limit: "dlReason_net_limit", interval: "dlReason_interval"
};
JtZbrDirUI._n = 0;

/* ---- small helpers (top level: short scope chains) ------------------------------------------------------------ */

JtZbrDirUI.el = function(tag, cls, text) {
	var e = document.createElement(tag);
	if (cls) {
		e.className = cls;
	}
	if (text !== undefined && text !== null) {
		e.appendChild(document.createTextNode(String(text)));
	}
	return e;
};

JtZbrDirUI.clear = function(e) {
	while (e && e.firstChild) {
		e.removeChild(e.firstChild);
	}
};

JtZbrDirUI.id = function() {
	JtZbrDirUI._n++;
	return "JtZbrDir_" + JtZbrDirUI._n;
};

// fn.call(obj, event, arg) as a DOM event handler
JtZbrDirUI.ev = function(obj, fn, arg) {
	return function(e) {
		return fn.call(obj, e || window.event, arg);
	};
};

// fn.call(obj, status, data, arg) as an api() callback
JtZbrDirUI.cb = function(obj, fn, arg) {
	return function(status, data) {
		return fn.call(obj, status, data, arg);
	};
};

JtZbrDirUI.str = function(v, max) {
	if (typeof v !== "string") {
		return "";
	}
	return v.length > max ? v.substring(0, max) : v;
};

JtZbrDirUI.num = function(v) {
	return typeof v === "number" && isFinite(v) ? v : 0;
};

// seconds or milliseconds since 1970 -> milliseconds (credential times are seconds, events milliseconds)
JtZbrDirUI.ms = function(v) {
	v = JtZbrDirUI.num(v);
	return v > 0 && v < 100000000000 ? v * 1000 : v;
};

JtZbrDirUI.pad = function(n) {
	return n < 10 ? "0" + n : String(n);
};

// 2026-12-16 09:05 (local time); the same form in every language
JtZbrDirUI.time = function(v, dateOnly) {
	var ms = JtZbrDirUI.ms(v);
	if (!ms) {
		return "";
	}
	var d = new Date(ms);
	var s = d.getFullYear() + "-" + JtZbrDirUI.pad(d.getMonth() + 1) + "-" + JtZbrDirUI.pad(d.getDate());
	return dateOnly ? s : s + " " + JtZbrDirUI.pad(d.getHours()) + ":" + JtZbrDirUI.pad(d.getMinutes());
};

JtZbrDirUI.stop = function(e) {
	if (e) {
		if (e.preventDefault) {
			e.preventDefault();
		}
		if (e.stopPropagation) {
			e.stopPropagation();
		}
		e.returnValue = false;
		e.cancelBubble = true;
	}
};

JtZbrDirUI.isEnter = function(e) {
	return !!e && (e.keyCode === 13 || e.key === "Enter");
};

/* ---- text ----------------------------------------------------------------------------------------------------- */

JtZbrDirUI.prototype.m = function(key, args) {
	var s = "";
	try {
		s = this._t(key);
	} catch (e) {
		s = "";
	}
	if (typeof s !== "string" || !s) {
		s = key;
	}
	if (args) {
		s = s.replace(/\{(\d+)\}/g, function(all, i) {
			return args[i] !== undefined && args[i] !== null ? String(args[i]) : all;
		});
	}
	return s;
};

/* ---- life cycle ----------------------------------------------------------------------------------------------- */

JtZbrDirUI.prototype.mount = function(parent) {
	this.unmount();
	this._gen++;
	var root = JtZbrDirUI.el("div", "JtZbrDir" + (this._dark ? " JtZbrDir-dark" : ""));
	root.setAttribute("data-jtzbrdir", "1");
	this._root = root;
	this._tabs = JtZbrDirUI.el("div", "JtZbrDir-tabs");
	this._tabs.setAttribute("role", "tablist");
	root.appendChild(this._tabs);
	this._body = JtZbrDirUI.el("div", "JtZbrDir-body");
	this._body.setAttribute("role", "tabpanel");
	root.appendChild(this._body);
	var foot = JtZbrDirUI.el("div", "JtZbrDir-foot", this._version ? this.m("version", [this._version]) : "");
	root.appendChild(foot);
	parent.appendChild(root);
	this._view = "passwords";
	this._fold = {};   // set-up steps (Outlook, Thunderbird): collapsed until opened
	this._mode = "list";
	this._flash = [];
	this._usage = null;
	this._usageStatus = 0;
	this._usageLoading = false;
	this._confirmId = "";
	this._renderTabs();
	this.load();
};

/* Leaves nothing behind: secrets dropped, timers stopped, the DOM removed, late answers ignored. */
JtZbrDirUI.prototype.unmount = function() {
	this._gen++;
	this._wipe();
	this._shown = null;
	if (this._root && this._root.parentNode) {
		this._root.parentNode.removeChild(this._root);
	}
	this._root = null;
	this._body = null;
	this._busy = false;
};

JtZbrDirUI.prototype.isMounted = function() {
	return !!this._root;
};

JtZbrDirUI.prototype.setDark = function(dark) {
	this._dark = !!dark;
	if (this._root) {
		this._root.className = "JtZbrDir" + (this._dark ? " JtZbrDir-dark" : "");
	}
};

/* Empties every password input of the create form and stops a pending complexity check. */
JtZbrDirUI.prototype._wipe = function() {
	if (this._checkTimer) {
		window.clearTimeout(this._checkTimer);
		this._checkTimer = 0;
	}
	this._checkSeq++;
	var f = this._f;
	if (f) {
		if (f.zpw) {
			f.zpw.value = "";
		}
		if (f.pw1) {
			f.pw1.value = "";
		}
		if (f.pw2) {
			f.pw2.value = "";
		}
	}
	this._f = null;
};

JtZbrDirUI.prototype._api = function(body, fn, arg) {
	var gen = this._gen, me = this;
	try {
		this._call(body, function(status, data) {
			if (gen !== me._gen) {
				return;   // closed or opened again meanwhile
			}
			fn.call(me, status, data && typeof data === "object" ? data : null, arg);
		});
	} catch (e) {
		fn.call(this, 0, null, arg);
	}
};

/* ---- tabs ----------------------------------------------------------------------------------------------------- */

JtZbrDirUI.VIEWS = ["passwords", "setup", "usage"];
JtZbrDirUI.VIEW_KEY = { passwords: "tabPasswords", setup: "tabSetup", usage: "tabUsage" };

JtZbrDirUI.prototype._renderTabs = function() {
	JtZbrDirUI.clear(this._tabs);
	var locked = this._mode === "shown";   // a generated password on screen: finish that first
	for (var i = 0; i < JtZbrDirUI.VIEWS.length; i++) {
		var v = JtZbrDirUI.VIEWS[i];
		var b = JtZbrDirUI.el("button", "JtZbrDir-tab" + (v === this._view ? " JtZbrDir-tab-on" : ""), this.m(JtZbrDirUI.VIEW_KEY[v]));
		b.type = "button";
		b.setAttribute("role", "tab");
		b.setAttribute("aria-selected", v === this._view ? "true" : "false");
		b.setAttribute("data-view", v);
		b.disabled = locked && v !== this._view;
		b.onclick = JtZbrDirUI.ev(this, this._onTab, v);
		this._tabs.appendChild(b);
	}
};

JtZbrDirUI.prototype._onTab = function(e, v) {
	if (v === this._view || this._mode === "shown") {
		return;
	}
	if (this._mode === "create") {
		this._wipe();
		this._mode = "list";
	}
	this._view = v;
	this.render();
};

/* ---- loading -------------------------------------------------------------------------------------------------- */

JtZbrDirUI.prototype.load = function() {
	this._infoStatus = 0;
	this.render();
	this._api({ action: "info" }, this._onInfo);
};

JtZbrDirUI.prototype._onInfo = function(status, data) {
	if (status === 200 && data) {
		this._info = this._cleanInfo(data);
		this._infoStatus = 200;
	} else {
		this._infoStatus = status || -1;
		this._infoErr = data;
	}
	if (this._mode !== "create" && this._mode !== "shown") {
		this.render();
	} else if (this._mode === "create" && this._f) {
		this._paintCreateState();
	}
};

/* Only the fields and types this UI uses. */
JtZbrDirUI.prototype._cleanInfo = function(d) {
	var p = d.policy && typeof d.policy === "object" ? d.policy : {};
	var s = d.setup && typeof d.setup === "object" ? d.setup : {};
	var out = {
		account: JtZbrDirUI.str(d.account, 320),
		published: d.published === true,
		signinOnly: d.signin_only === true,
		domainPublished: d.domain_published === true,
		lockedUntil: JtZbrDirUI.ms(d.locked_until),
		version: JtZbrDirUI.str(d.version, 40),
		policy: {
			minLength: JtZbrDirUI.num(p.min_length) || 12,
			allowCustom: p.allow_custom === true,
			max: JtZbrDirUI.num(p.max_per_user) || 3,
			expiryDays: JtZbrDirUI.num(p.expiry_days),
			mailboxCheck: p.mailbox_check === true
		},
		setup: {
			host: JtZbrDirUI.str(s.host, 253),
			port: JtZbrDirUI.num(s.port) || 50636,
			baseDn: JtZbrDirUI.str(s.base_dn, 512),
			login: JtZbrDirUI.str(s.login, 320) || JtZbrDirUI.str(d.account, 320),
			ssl: s.ssl !== false,
			download: s.download === true,
			downloadPerDay: JtZbrDirUI.num(s.download_per_day),
			downloadInterval: JtZbrDirUI.num(s.download_interval_min),
			// a certificate mail programs trust without a question (0.1.2): no "security exception" hints
			trusted: s.trusted === true,
			// shortest search term (0.8.0, Thunderbird tips): letters and digits, Chinese, Japanese or Korean characters
			minAlnum: JtZbrDirUI.num(s.min_alnum) || 2,
			minCjk: JtZbrDirUI.num(s.min_cjk) || 1
		},
		creds: []
	};
	var c = d.creds && d.creds.length ? d.creds : [];
	for (var i = 0; i < c.length && i < 50; i++) {
		var x = c[i];
		if (!x || typeof x.id !== "string" || !/^[0-9a-f]{32}$/.test(x.id)) {
			continue;
		}
		out.creds.push({
			id: x.id,
			device: JtZbrDirUI.str(x.device, 80),
			method: x.method === "custom" ? "custom" : "generated",
			created: JtZbrDirUI.ms(x.created),
			expires: JtZbrDirUI.ms(x.expires),
			expired: x.expired === true,
			lastUsed: JtZbrDirUI.ms(x.last_used),
			lastIp: JtZbrDirUI.str(x.last_ip, 64)
		});
	}
	return out;
};

JtZbrDirUI.prototype.loadUsage = function() {
	this._usageStatus = 0;
	this._usageLoading = true;
	this._api({ action: "usage" }, this._onUsage);
};

JtZbrDirUI.prototype._onUsage = function(status, data) {
	var list = [];
	this._usageLoading = false;
	if (status === 200 && data && data.events && data.events.length !== undefined) {
		for (var i = 0; i < data.events.length && i < 500; i++) {
			var x = data.events[i];
			if (x && typeof x === "object") {
				list.push({ ts: JtZbrDirUI.ms(x.ts), event: JtZbrDirUI.str(x.event, 40), ip: JtZbrDirUI.str(x.ip, 64),
					device: JtZbrDirUI.str(x.device, 80), reason: JtZbrDirUI.str(x.reason, 40), count: JtZbrDirUI.num(x.count) });
			}
		}
	}
	this._usage = list;
	this._usageStatus = status || -1;
	if (this._view === "usage") {
		this.render();
	}
};

/* ---- messages ------------------------------------------------------------------------------------------------- */

/* The text for a failed call (status, error code); "" when there is no special one. */
JtZbrDirUI.prototype.errText = function(status, data) {
	var code = data && typeof data.error === "string" ? data.error : "";
	if (status === 401 || code === "session") {
		return this.m("errSession");
	}
	if (code === "delegated") {
		return this.m("errDelegated");   // signed in from the admin console ("View mail"): only the user may set passwords
	}
	if (code === "not_enabled" || code === "account") {
		return this.m("errNotEnabled");
	}
	if (code === "timeout_unknown" || status === 504) {
		return this.m("errUnknown");
	}
	if (code === "not_push_server" || status === 503) {
		return this.m("errNotServer");
	}
	if (code === "rate" || status === 429) {
		return this.m("errRate");
	}
	if (code === "reauth") {
		return this.m("errReauth");
	}
	if (code === "busy") {
		return this.m("errBusy");
	}
	if (code === "too_many") {
		return this.m("errTooMany");
	}
	if (code === "not_published") {
		return this.m("errNotPublished");
	}
	if (code === "custom_not_allowed") {
		return this.m("errCustomNotAllowed");
	}
	if (code === "device") {
		return this.m("errDevice");
	}
	if (code === "not_found") {
		return this.m("errNotFound");
	}
	if (code === "complexity") {
		return this.m("errComplexity");
	}
	if (code === "csrf") {
		return this.m("errSession");
	}
	return this.m("errGeneric") + (status > 0 ? " (" + status + ")" : "");
};

JtZbrDirUI.prototype._banner = function(parent, kind, text) {
	var b = JtZbrDirUI.el("div", "JtZbrDir-msg JtZbrDir-msg-" + kind, text);
	b.setAttribute("role", kind === "bad" || kind === "warn" ? "alert" : "status");
	parent.appendChild(b);
	return b;
};

JtZbrDirUI.prototype._button = function(parent, text, cls, fn, arg) {
	var b = JtZbrDirUI.el("button", "JtZbrDir-btn" + (cls ? " " + cls : ""), text);
	b.type = "button";
	b.onclick = JtZbrDirUI.ev(this, fn, arg);
	parent.appendChild(b);
	return b;
};

/* ---- rendering ------------------------------------------------------------------------------------------------ */

JtZbrDirUI.prototype.render = function() {
	if (!this._body) {
		return;
	}
	JtZbrDirUI.clear(this._body);
	this._renderTabs();
	if (this._view === "setup") {
		this._renderLoaded(this._renderSetup);
	} else if (this._view === "usage") {
		this._renderUsage();
	} else if (this._mode === "create") {
		this._renderLoaded(this._renderCreate);
	} else if (this._mode === "shown") {
		this._renderShown();
	} else {
		this._renderLoaded(this._renderList);
	}
};

JtZbrDirUI.prototype._renderLoaded = function(fn) {
	if (this._infoStatus === 0) {
		this._body.appendChild(JtZbrDirUI.el("div", "JtZbrDir-loading", this.m("loading")));
		return;
	}
	if (this._infoStatus !== 200 || !this._info) {
		this._banner(this._body, "bad", this.errText(this._infoStatus, this._infoErr));
		if (this._infoStatus !== 401) {
			this._button(this._body, this.m("retry"), "", this.load);
		}
		return;
	}
	fn.call(this);
};

/* State banners of the account; returns true when no password can be created at all. */
JtZbrDirUI.prototype._renderStates = function(parent, noLock) {
	var i = this._info, now = new Date().getTime();
	if (!i.domainPublished) {
		var dom = i.account.indexOf("@") > 0 ? i.account.substring(i.account.indexOf("@") + 1) : i.account;
		this._banner(parent, "info", this.m("stDomain", [dom]));
		return true;
	}
	if (!i.published) {
		this._banner(parent, "info", this.m("stNotPublished"));
		return true;
	}
	if (i.signinOnly) {
		this._banner(parent, "info", this.m("stSigninOnly"));
	}
	if (i.lockedUntil > now && !noLock) {
		this._banner(parent, "warn", this.m("stLocked", [JtZbrDirUI.time(i.lockedUntil)]));
	}
	return false;
};

JtZbrDirUI.prototype._renderList = function() {
	var b = this._body, i = this._info;
	b.appendChild(JtZbrDirUI.el("p", "JtZbrDir-intro", this.m("intro")));
	for (var k = 0; k < this._flash.length; k++) {
		this._banner(b, this._flash[k].kind, this._flash[k].text);
	}
	this._flash = [];
	var blocked = this._renderStates(b);

	if (!i.creds.length) {
		b.appendChild(JtZbrDirUI.el("p", "JtZbrDir-empty", this.m("noPasswords")));
	} else {
		this._renderTable(b);
	}

	var bar = JtZbrDirUI.el("div", "JtZbrDir-bar");
	b.appendChild(bar);
	if (!blocked) {
		var full = i.creds.length >= i.policy.max;
		var locked = i.lockedUntil > new Date().getTime();
		var c = this._button(bar, this.m("create"), "JtZbrDir-primary", this._onCreateOpen);
		c.setAttribute("data-act", "create");
		c.disabled = full || locked;
		bar.appendChild(JtZbrDirUI.el("span", "JtZbrDir-muted", this.m("countOf", [i.creds.length, i.policy.max])));
		if (full) {
			b.appendChild(JtZbrDirUI.el("p", "JtZbrDir-note", this.m("maxReached", [i.policy.max])));
		}
		b.appendChild(JtZbrDirUI.el("p", "JtZbrDir-note", i.policy.expiryDays > 0 ? this.m("expiryNote", [i.policy.expiryDays]) : this.m("expiryNone")));
	}
	var r = this._button(bar, this.m("refresh"), "JtZbrDir-link", this.load);
	r.setAttribute("data-act", "refresh");
};

JtZbrDirUI.prototype._renderTable = function(parent) {
	var wrap = JtZbrDirUI.el("div", "JtZbrDir-tablewrap");
	var t = JtZbrDirUI.el("table", "JtZbrDir-table");
	var th = JtZbrDirUI.el("thead"), tr = JtZbrDirUI.el("tr");
	var cols = ["colDevice", "colCreated", "colExpires", "colLastUsed", "colMethod", ""];
	for (var c = 0; c < cols.length; c++) {
		var h = JtZbrDirUI.el("th", null, cols[c] ? this.m(cols[c]) : "");
		h.setAttribute("scope", "col");
		tr.appendChild(h);
	}
	th.appendChild(tr);
	t.appendChild(th);
	var tb = JtZbrDirUI.el("tbody");
	for (var i = 0; i < this._info.creds.length; i++) {
		this._renderRow(tb, this._info.creds[i]);
	}
	t.appendChild(tb);
	wrap.appendChild(t);
	parent.appendChild(wrap);
};

JtZbrDirUI.prototype._renderRow = function(tb, x) {
	var tr = JtZbrDirUI.el("tr", x.expired ? "JtZbrDir-expired" : "");
	tr.setAttribute("data-id", x.id);
	if (this._confirmId === x.id) {
		var td = JtZbrDirUI.el("td", "JtZbrDir-confirm");
		td.colSpan = 6;
		td.appendChild(JtZbrDirUI.el("span", null, this.m("revokeConfirm", [x.device])));
		var y = this._button(td, this.m("revokeYes"), "JtZbrDir-danger", this._onRevokeYes, x);
		y.setAttribute("data-act", "revoke-yes");
		var n = this._button(td, this.m("cancel"), "", this._onRevokeNo);
		n.setAttribute("data-act", "revoke-no");
		tr.appendChild(td);
		tb.appendChild(tr);
		return;
	}
	tr.appendChild(JtZbrDirUI.el("td", "JtZbrDir-device", x.device));
	tr.appendChild(JtZbrDirUI.el("td", "JtZbrDir-nowrap", JtZbrDirUI.time(x.created, true)));
	var exp = JtZbrDirUI.el("td", "JtZbrDir-nowrap", x.expires ? JtZbrDirUI.time(x.expires, true) : this.m("noExpiry"));
	if (x.expired) {
		exp.appendChild(JtZbrDirUI.el("span", "JtZbrDir-tag JtZbrDir-tag-bad", this.m("expired")));
	}
	tr.appendChild(exp);
	var used = JtZbrDirUI.el("td");
	if (x.lastUsed) {
		used.appendChild(JtZbrDirUI.el("span", "JtZbrDir-nowrap", JtZbrDirUI.time(x.lastUsed)));
		if (x.lastIp) {
			used.appendChild(JtZbrDirUI.el("span", "JtZbrDir-muted JtZbrDir-ip", x.lastIp));
		}
	} else {
		used.appendChild(JtZbrDirUI.el("span", "JtZbrDir-muted", this.m("neverUsed")));
	}
	tr.appendChild(used);
	tr.appendChild(JtZbrDirUI.el("td", null, this.m(x.method === "custom" ? "methodCustom" : "methodGenerated")));
	var act = JtZbrDirUI.el("td", "JtZbrDir-actions");
	var r = this._button(act, this.m("revoke"), "JtZbrDir-small", this._onRevoke, x);
	r.setAttribute("data-act", "revoke");
	r.setAttribute("aria-label", this.m("revoke") + ": " + x.device);
	tr.appendChild(act);
	tb.appendChild(tr);
};

/* ---- revoke --------------------------------------------------------------------------------------------------- */

JtZbrDirUI.prototype._onRevoke = function(e, x) {
	this._confirmId = x.id;
	this.render();
	var y = this._body && this._body.querySelector("[data-act=revoke-no]");
	if (y && y.focus) {
		y.focus();   // the safe choice has the focus
	}
};

JtZbrDirUI.prototype._onRevokeNo = function() {
	this._confirmId = "";
	this.render();
};

JtZbrDirUI.prototype._onRevokeYes = function(e, x) {
	if (this._busy) {
		return;
	}
	this._busy = true;
	var btns = this._body.querySelectorAll("button");
	for (var i = 0; i < btns.length; i++) {
		btns[i].disabled = true;
	}
	this._api({ action: "revoke", id: x.id }, this._onRevoked, x);
};

JtZbrDirUI.prototype._onRevoked = function(status, data, x) {
	this._busy = false;
	this._confirmId = "";
	if (status === 200) {
		this._flash.push({ kind: "ok", text: this.m("revoked", [x.device]) });
		if (data && data.pushed === false) {
			this._flash.push({ kind: "warn", text: this.m("notPushed") });
		}
	} else {
		this._flash.push({ kind: "bad", text: this.errText(status, data) });
	}
	this.load();
};

/* ---- create --------------------------------------------------------------------------------------------------- */

JtZbrDirUI.prototype._onCreateOpen = function() {
	this._mode = "create";
	this.render();
	if (this._f && this._f.zpw && this._f.zpw.focus) {
		this._f.zpw.focus();
	}
};

JtZbrDirUI.prototype._onCreateCancel = function() {
	this._wipe();
	this._mode = "list";
	this.render();
};

JtZbrDirUI.prototype._field = function(parent, label, input, help) {
	var row = JtZbrDirUI.el("div", "JtZbrDir-field");
	var id = JtZbrDirUI.id();
	input.id = id;
	var l = JtZbrDirUI.el("label", "JtZbrDir-label", label);
	l.htmlFor = id;
	row.appendChild(l);
	row.appendChild(input);
	if (help) {
		var hid = id + "_help";
		var hp = JtZbrDirUI.el("div", "JtZbrDir-help", help);
		hp.id = hid;
		input.setAttribute("aria-describedby", hid);
		row.appendChild(hp);
	}
	parent.appendChild(row);
	return row;
};

JtZbrDirUI.prototype._input = function(type, auto, name) {
	var i = document.createElement("input");
	i.type = type;
	i.className = "JtZbrDir-input";
	i.setAttribute("autocomplete", auto);
	i.setAttribute("spellcheck", "false");
	i.setAttribute("autocapitalize", "off");
	i.setAttribute("data-f", name);
	if (type === "password") {
		/* Not a sign-in or change-password form: keep password managers from saving or replacing the Zimbra password. */
		i.setAttribute("data-lpignore", "true");
		i.setAttribute("data-1p-ignore", "true");
		i.setAttribute("data-bwignore", "true");
		i.setAttribute("data-form-type", "other");
	}
	i.onkeydown = JtZbrDirUI.ev(this, this._onKey);
	return i;
};

JtZbrDirUI.prototype._renderCreate = function() {
	var b = this._body, i = this._info, p = i.policy;
	var f = { };
	this._f = f;
	var box = JtZbrDirUI.el("div", "JtZbrDir-form");
	b.appendChild(box);
	box.appendChild(JtZbrDirUI.el("h3", "JtZbrDir-h", this.m("createTitle")));
	if (this._renderStates(box, true)) {
		this._button(box, this.m("backToList"), "", this._onCreateCancel);
		return;
	}

	// 1. who you are
	box.appendChild(JtZbrDirUI.el("h4", "JtZbrDir-step", this.m("step1")));
	f.zpw = this._input("password", "off", "zpw");
	f.zpw.maxLength = 256;
	this._field(box, this.m("zimbraPw"), f.zpw, this.m("zimbraPwHelp"));
	f.zpw.oninput = JtZbrDirUI.ev(this, this._paintCreateState);

	// 2. device and password
	box.appendChild(JtZbrDirUI.el("h4", "JtZbrDir-step", this.m("step2")));
	f.device = this._input("text", "off", "device");
	f.device.maxLength = JtZbrDirUI.DEVICE_MAX;
	f.device.setAttribute("placeholder", this.m("devicePh"));
	this._field(box, this.m("device"), f.device, this.m("deviceHelp", [JtZbrDirUI.DEVICE_MAX]));
	f.device.oninput = JtZbrDirUI.ev(this, this._paintCreateState);

	var fs = JtZbrDirUI.el("fieldset", "JtZbrDir-methods");
	fs.appendChild(JtZbrDirUI.el("legend", "JtZbrDir-label", this.m("methodLabel")));
	var name = JtZbrDirUI.id();
	f.optGen = this._radio(fs, name, "generated", this.m("optGenerated"), true);
	if (p.allowCustom) {
		f.optCustom = this._radio(fs, name, "custom", this.m("optCustom"), false);
	} else {
		fs.appendChild(JtZbrDirUI.el("div", "JtZbrDir-help", this.m("customOff")));
	}
	box.appendChild(fs);

	if (p.allowCustom) {
		f.custom = JtZbrDirUI.el("div", "JtZbrDir-custom");
		f.custom.style.display = "none";
		box.appendChild(f.custom);
		if (p.mailboxCheck) {
			f.custom.appendChild(JtZbrDirUI.el("p", "JtZbrDir-help", this.m("noteMailboxCheck")));
		} else {
			this._banner(f.custom, "warn", this.m("warnNoMailboxCheck"));
		}
		f.pw1 = this._input("password", "off", "pw1");
		f.pw1.maxLength = 256;
		this._field(f.custom, this.m("newPw"), f.pw1);
		f.pw1.oninput = JtZbrDirUI.ev(this, this._onPwInput);
		f.pw2 = this._input("password", "off", "pw2");
		f.pw2.maxLength = 256;
		this._field(f.custom, this.m("newPw2"), f.pw2);
		f.pw2.oninput = JtZbrDirUI.ev(this, this._onPwInput);
		f.custom.appendChild(JtZbrDirUI.el("div", "JtZbrDir-label", this.m("rulesTitle")));
		f.rules = JtZbrDirUI.el("ul", "JtZbrDir-rules");
		f.rules.setAttribute("aria-live", "polite");
		f.custom.appendChild(f.rules);
		f.checkMsg = JtZbrDirUI.el("div", "JtZbrDir-help");
		f.custom.appendChild(f.checkMsg);
		f.failed = null;      // rule codes that failed for f.checked (null = not checked yet)
		f.checked = null;
	}

	f.err = JtZbrDirUI.el("div", "JtZbrDir-formerr");
	f.err.setAttribute("role", "alert");
	box.appendChild(f.err);
	var bar = JtZbrDirUI.el("div", "JtZbrDir-bar");
	f.go = this._button(bar, this.m("createBtn"), "JtZbrDir-primary", this._onCreateGo);
	f.go.setAttribute("data-act", "create-go");
	var c = this._button(bar, this.m("cancel"), "", this._onCreateCancel);
	c.setAttribute("data-act", "create-cancel");
	box.appendChild(bar);
	this._paintRules();
	this._paintCreateState();
};

JtZbrDirUI.prototype._radio = function(parent, name, value, label, checked) {
	var row = JtZbrDirUI.el("div", "JtZbrDir-radio");
	var r = document.createElement("input");
	r.type = "radio";
	r.name = name;
	r.value = value;
	r.id = JtZbrDirUI.id();
	r.checked = checked;
	r.defaultChecked = checked;
	r.setAttribute("data-f", "mode-" + value);
	r.onclick = JtZbrDirUI.ev(this, this._onMode);
	var l = JtZbrDirUI.el("label", null, label);
	l.htmlFor = r.id;
	row.appendChild(r);
	row.appendChild(l);
	parent.appendChild(row);
	return r;
};

JtZbrDirUI.prototype._isCustom = function() {
	return !!(this._f && this._f.optCustom && this._f.optCustom.checked);
};

JtZbrDirUI.prototype._onMode = function() {
	var f = this._f;
	if (!f || !f.custom) {
		return;
	}
	var custom = this._isCustom();
	f.custom.style.display = custom ? "" : "none";
	if (!custom) {
		f.pw1.value = "";
		f.pw2.value = "";
		f.failed = null;
		f.checked = null;
		this._paintRules();
	} else if (f.pw1.focus) {
		f.pw1.focus();
	}
	this._paintCreateState();
};

JtZbrDirUI.prototype._onKey = function(e) {
	if (JtZbrDirUI.isEnter(e)) {
		JtZbrDirUI.stop(e);   // also keeps Enter away from the host (a Classic dialog would act on it)
		if (this._f && this._f.go && !this._f.go.disabled) {
			this._onCreateGo();
		}
		return false;
	}
	return true;
};

JtZbrDirUI.prototype._onPwInput = function() {
	var f = this._f;
	if (!f) {
		return;
	}
	if (this._checkTimer) {
		window.clearTimeout(this._checkTimer);
		this._checkTimer = 0;
	}
	this._checkSeq++;
	JtZbrDirUI.clear(f.checkMsg);
	if (f.pw1.value !== f.checked) {
		f.failed = null;
		f.checked = null;
	}
	if (f.pw1.value) {
		var me = this;
		this._checkTimer = window.setTimeout(function() {
			me._checkTimer = 0;
			me._runCheck();
		}, JtZbrDirUI.CHECK_DELAY_MS);
	}
	this._paintRules();
	this._paintCreateState();
};

JtZbrDirUI.prototype._runCheck = function() {
	var f = this._f;
	if (!f || !f.pw1 || !f.pw1.value) {
		return;
	}
	this._checkSeq++;
	f.checkMsg.appendChild(document.createTextNode(this.m("checking")));
	this._api({ action: "check", password: f.pw1.value }, this._onCheck, { seq: this._checkSeq, f: f });
};

JtZbrDirUI.prototype._onCheck = function(status, data, ctx) {
	var f = this._f;
	if (!f || f !== ctx.f || ctx.seq !== this._checkSeq) {
		return;   // typed on meanwhile, or the form is gone
	}
	JtZbrDirUI.clear(f.checkMsg);
	if (status === 200 && data && data.failed && data.failed.length !== undefined) {
		var failed = [];
		for (var i = 0; i < data.failed.length; i++) {
			if (typeof data.failed[i] === "string") {
				failed.push(data.failed[i]);
			}
		}
		f.failed = failed;
		f.checked = f.pw1.value;
	} else {
		f.checkMsg.appendChild(document.createTextNode(status === 429 ? this.m("checkRate") : this.errText(status, data)));
	}
	this._paintRules();
	this._paintCreateState();
};

JtZbrDirUI.prototype._hasRule = function(list, r) {
	for (var i = 0; list && i < list.length; i++) {
		if (list[i] === r) {
			return true;
		}
	}
	return false;
};

/* The requirement list: each rule neutral (not checked yet), met or failed. */
JtZbrDirUI.prototype._paintRules = function() {
	var f = this._f;
	if (!f || !f.rules) {
		return;
	}
	JtZbrDirUI.clear(f.rules);
	var failed = f.failed, known = failed !== null;
	for (var i = 0; i < JtZbrDirUI.RULES.length; i++) {
		var r = JtZbrDirUI.RULES[i];
		var bad = known && this._hasRule(failed, r);
		if (JtZbrDirUI.RULE_QUIET[r] && !bad) {
			continue;
		}
		var txt = this.m(JtZbrDirUI.RULE_KEY[r], [this._info.policy.minLength]);
		this._ruleItem(f.rules, r, known ? (bad ? "bad" : "ok") : "", txt);
	}
	var match = "";
	if (f.pw2.value) {
		match = f.pw1.value === f.pw2.value ? "ok" : "bad";
	}
	this._ruleItem(f.rules, "match", match, this.m("ruleMatch"));
};

JtZbrDirUI.prototype._ruleItem = function(ul, code, state, text) {
	var li = JtZbrDirUI.el("li", "JtZbrDir-rule" + (state ? " JtZbrDir-rule-" + state : ""));
	li.setAttribute("data-rule", code);
	li.setAttribute("data-state", state || "unknown");
	var mark = JtZbrDirUI.el("span", "JtZbrDir-mark", state === "ok" ? "\u2713" : state === "bad" ? "\u2717" : "\u2022");
	mark.setAttribute("aria-hidden", "true");
	li.appendChild(mark);
	li.appendChild(document.createTextNode(text));
	if (state) {
		li.appendChild(JtZbrDirUI.el("span", "JtZbrDir-sr", " (" + this.m(state === "ok" ? "ruleMet" : "ruleNotMet") + ")"));
	}
	ul.appendChild(li);
};

JtZbrDirUI.prototype._canCreate = function() {
	var f = this._f, i = this._info;
	if (!f || !f.zpw || this._busy || !i) {
		return false;
	}
	if (i.lockedUntil > new Date().getTime() || i.creds.length >= i.policy.max) {
		return false;
	}
	if (!f.zpw.value || !this._trim(f.device.value)) {
		return false;
	}
	if (this._isCustom()) {
		return !!f.pw1.value && f.pw1.value === f.pw2.value && f.checked === f.pw1.value && f.failed !== null && f.failed.length === 0;
	}
	return true;
};

JtZbrDirUI.prototype._trim = function(s) {
	return String(s || "").replace(/^\s+|\s+$/g, "");
};

JtZbrDirUI.prototype._paintCreateState = function() {
	var f = this._f;
	if (!f || !f.go) {
		return;
	}
	f.go.disabled = !this._canCreate();
	if (this._info && this._info.lockedUntil > new Date().getTime()) {
		this._setFormErr(this.m("stLocked", [JtZbrDirUI.time(this._info.lockedUntil)]));
	}
};

JtZbrDirUI.prototype._setFormErr = function(text) {
	if (this._f && this._f.err) {
		JtZbrDirUI.clear(this._f.err);
		if (text) {
			this._f.err.appendChild(document.createTextNode(text));
		}
	}
};

JtZbrDirUI.prototype._onCreateGo = function() {
	var f = this._f;
	if (!this._canCreate()) {
		return;
	}
	var custom = this._isCustom();
	var device = this._trim(f.device.value);
	var body = { action: "create", zimbra_password: f.zpw.value, device: device, mode: custom ? "custom" : "generated" };
	if (custom) {
		body.password = f.pw1.value;
	}
	f.zpw.value = "";   // asked again on every attempt
	this._busy = true;
	this._setFormErr("");
	f.go.disabled = true;
	JtZbrDirUI.clear(f.go);
	f.go.appendChild(document.createTextNode(this.m("creating")));
	this._api(body, this._onCreated, { device: device, custom: custom, f: f });
	body.zimbra_password = "";
	body.password = "";
};

JtZbrDirUI.prototype._onCreated = function(status, data, ctx) {
	this._busy = false;
	var f = this._f;
	if (status === 200 && data && typeof data.id === "string") {
		this._wipe();
		if (!ctx.custom && typeof data.password === "string" && data.password) {
			this._shown = { device: ctx.device, pw: data.password, pushed: data.pushed !== false };
			data.password = "";
			this._mode = "shown";
			this._view = "passwords";
			this.render();
			this._api({ action: "info" }, this._onInfo);   // the list behind it
			return;
		}
		this._mode = "list";
		this._flash.push({ kind: "ok", text: this.m("createdCustom", [ctx.device]) });
		if (data.pushed === false) {
			this._flash.push({ kind: "warn", text: this.m("notPushed") });
		}
		this.load();
		return;
	}
	if (!f || f !== ctx.f) {
		return;
	}
	JtZbrDirUI.clear(f.go);
	f.go.appendChild(document.createTextNode(this.m("createBtn")));
	var code = data && typeof data.error === "string" ? data.error : "";
	if (code === "locked") {
		this._info.lockedUntil = JtZbrDirUI.ms(data.until);
		this._setFormErr(this.m("stLocked", [JtZbrDirUI.time(this._info.lockedUntil)]));
	} else if (code === "complexity") {
		var failed = [];
		for (var i = 0; data.failed && i < data.failed.length; i++) {
			if (typeof data.failed[i] === "string") {
				failed.push(data.failed[i]);
			}
		}
		f.failed = failed;
		f.checked = f.pw1 ? f.pw1.value : null;
		this._paintRules();
		this._setFormErr(this.m("errComplexity"));
	} else {
		this._setFormErr(this.errText(status, data));
	}
	if (code === "reauth") {
		this._api({ action: "info" }, this._onInfo);   // locked after too many tries?
	}
	if (code === "too_many" || code === "not_published" || code === "custom_not_allowed" || code === "timeout_unknown") {
		this._api({ action: "info" }, this._onInfo);
	}
	this._paintCreateState();
	var focus = code === "device" ? f.device : code === "complexity" && f.pw1 ? f.pw1 : f.zpw;
	if (focus && focus.focus) {
		focus.focus();
	}
};

/* ---- a generated password, shown once ------------------------------------------------------------------------- */

JtZbrDirUI.prototype._renderShown = function() {
	var b = this._body, s = this._shown;
	if (!s) {
		this._mode = "list";
		this._renderLoaded(this._renderList);
		return;
	}
	var box = JtZbrDirUI.el("div", "JtZbrDir-form");
	b.appendChild(box);
	box.appendChild(JtZbrDirUI.el("h3", "JtZbrDir-h", this.m("shownTitle", [s.device])));
	this._banner(box, "warn", this.m("shownOnce"));
	var pw = JtZbrDirUI.el("div", "JtZbrDir-secret");
	pw.setAttribute("data-f", "secret");
	pw.setAttribute("aria-label", this.m("shownLabel"));
	// groups of four for reading it out or typing it; no spaces in the text itself, so a selection copies it whole
	for (var i = 0; i < s.pw.length; i += 4) {
		pw.appendChild(JtZbrDirUI.el("span", "JtZbrDir-grp", s.pw.substring(i, i + 4)));
	}
	box.appendChild(pw);
	var bar = JtZbrDirUI.el("div", "JtZbrDir-bar");
	var cp = this._button(bar, this.m("copy"), "JtZbrDir-primary", this._onCopySecret);
	cp.setAttribute("data-act", "copy");
	this._copyMsg = JtZbrDirUI.el("span", "JtZbrDir-muted");
	this._copyMsg.setAttribute("role", "status");
	bar.appendChild(this._copyMsg);
	box.appendChild(bar);
	if (!s.pushed) {
		this._banner(box, "warn", this.m("notPushed"));
	}
	box.appendChild(JtZbrDirUI.el("p", "JtZbrDir-help", this.m("shownNext")));
	var bar2 = JtZbrDirUI.el("div", "JtZbrDir-bar");
	var d = this._button(bar2, this.m("done"), "", this._onShownDone);
	d.setAttribute("data-act", "done");
	box.appendChild(bar2);
	if (cp.focus) {
		cp.focus();
	}
};

JtZbrDirUI.prototype._onCopySecret = function() {
	if (this._shown) {
		this.copy(this._shown.pw, this._copyMsg);
	}
};

JtZbrDirUI.prototype._onShownDone = function() {
	if (this._shown) {
		this._shown.pw = "";
	}
	this._shown = null;
	this._mode = "list";
	this.render();
};

/* Clipboard: the async API (secure pages), else a hidden text area and execCommand. msg gets Copied / failed. */
JtZbrDirUI.prototype.copy = function(text, msg) {
	var me = this;
	var done = function(ok) {
		if (msg) {
			JtZbrDirUI.clear(msg);
			msg.appendChild(document.createTextNode(me.m(ok ? "copied" : "copyFailed")));
		}
	};
	try {
		if (window.navigator && window.navigator.clipboard && window.navigator.clipboard.writeText) {
			window.navigator.clipboard.writeText(text).then(function() {
				done(true);
			}, function() {
				done(JtZbrDirUI.copyOld(text));
			});
			return;
		}
	} catch (e) {
		// fall through
	}
	done(JtZbrDirUI.copyOld(text));
};

JtZbrDirUI.copyOld = function(text) {
	var ta = document.createElement("textarea"), ok = false;
	ta.value = text;
	ta.setAttribute("readonly", "readonly");
	ta.style.position = "fixed";
	ta.style.left = "-9999px";
	ta.style.top = "0";
	document.body.appendChild(ta);
	try {
		ta.select();
		ok = !!document.execCommand("copy");
	} catch (e) {
		ok = false;
	}
	ta.value = "";
	document.body.removeChild(ta);
	return ok;
};

/* ---- set-up instructions -------------------------------------------------------------------------------------- */

JtZbrDirUI.prototype._renderSetup = function() {
	var b = this._body, s = this._info.setup;
	this._renderStates(b, true);
	if (!s.host || !s.baseDn) {
		this._banner(b, "info", this.m("notConfigured"));
		return;
	}
	b.appendChild(JtZbrDirUI.el("p", "JtZbrDir-intro", this.m("setupIntro")));
	var t = JtZbrDirUI.el("table", "JtZbrDir-values");
	var tb = JtZbrDirUI.el("tbody");
	// labels name the fields as the mail programs do; the hint line under a value names them per program
	this._valueRow(tb, "valServer", s.host, true, "hintServer");
	this._valueRow(tb, "valPort", String(s.port), false);
	this._valueRow(tb, "valSsl", this.m("valSslValue"), false, "hintSsl");
	this._valueRow(tb, "valBaseDn", s.baseDn, true, "hintBaseDn");
	this._valueRow(tb, "valLogin", s.login, true, "hintLogin");
	this._valueRow(tb, "valPassword", this.m("valPasswordValue"), false);
	t.appendChild(tb);
	b.appendChild(t);
	// searching keeps its limits either way; the whole list only when the administrator allows downloads
	this._banner(b, "info", s.download ? this.m("searchDownload") : this.m("searchOnly"));

	var o = this._foldSection(b, "outlook", this.m("outlookTitle"));
	this._steps(o, [
		this.m("outlook1"),
		this.m("outlook2"),
		this.m("outlook3", [s.host, s.login]),
		this.m("outlook4", [s.port]),
		this.m("outlook5", [s.baseDn]),
		this.m("outlook6")
	]);
	o.appendChild(JtZbrDirUI.el("p", "JtZbrDir-help", this.m("outlookNote")));

	var tbd = this._foldSection(b, "tb", this.m("tbTitle"));
	this._steps(tbd, [
		this.m("tb1"),
		this.m("tb2", [s.host, s.baseDn, s.port, s.login]),
		this.m(s.trusted ? "tb3t" : "tb3"),
		this.m("tb4"),
		this.m("tb5")
	]);
	if (s.download) {
		// "Download Now" gives an offline copy that can be browsed while Thunderbird is offline; limited per day
		this._banner(tbd, "info", this.m("tbDownload", [s.downloadPerDay || 4, s.downloadInterval || 5])).setAttribute("role", "note");
	} else {
		// a warning, not a footnote: "Download Now" fails on purpose (the whole address book is not handed out)
		this._banner(tbd, "warn", this.m("tbNote")).setAttribute("role", "note");   // (static text: no alert on every render)
	}
	// good to know (0.8.0, from a real test with Thunderbird 153): what looks wrong but is normal
	tbd.appendChild(JtZbrDirUI.el("p", "JtZbrDir-subh", this.m("tbTipsTitle")));
	var tips = [this.m("tbTipMin", [s.minAlnum, s.minCjk]), this.m("tbTipMatch"), this.m("tbTipCount")];
	if (s.trusted) {
		tips.push(this.m("tbTipCert")); // old security exceptions are no longer needed
	}
	this._tips(tbd, tips);
	this._renderMoreClients(b, s);
};

/* Further mail programs (0.1.1): documented from their manuals and UI texts, not tested with the gateway yet (a note
   says so); programs without LDAPS address books are listed under "Other mail programs". Collapsed like the others. */
JtZbrDirUI.prototype._renderMoreClients = function(b, s) {
	var args = [s.host, s.login, s.port, s.baseDn];
	var list = [["apple", 5], ["evo", 5], ["kmail", 5]];
	for (var i = 0; i < list.length; i++) {
		var sec = this._foldSection(b, list[i][0], this.m(list[i][0] + "Title"));
		var steps = [];
		for (var k = 1; k <= list[i][1]; k++) {
			// with a trusted certificate: no "trust the self-signed certificate first" (Apple Mail), no last step (KMail)
			if (s.trusted && list[i][0] === "kmail" && k === 5) {
				continue;
			}
			steps.push(this.m(list[i][0] + k + (s.trusted && list[i][0] === "apple" && k === 5 ? "t" : ""), args));
		}
		this._steps(sec, steps);
		if (list[i][0] === "evo") {
			sec.appendChild(JtZbrDirUI.el("p", "JtZbrDir-help", this.m("evoNote")));
		}
		sec.appendChild(JtZbrDirUI.el("p", "JtZbrDir-help", this.m("untested")));
	}
	var other = this._foldSection(b, "other", this.m("otherTitle"));
	other.appendChild(JtZbrDirUI.el("p", "JtZbrDir-help", this.m("other1")));
	other.appendChild(JtZbrDirUI.el("p", "JtZbrDir-help", this.m("other2")));
};

JtZbrDirUI.prototype._valueRow = function(tb, key, value, copy, hintKey) {
	var tr = JtZbrDirUI.el("tr");
	var th = JtZbrDirUI.el("th", null, this.m(key));
	th.setAttribute("scope", "row");
	tr.appendChild(th);
	var td = JtZbrDirUI.el("td");
	td.appendChild(JtZbrDirUI.el("span", copy ? "JtZbrDir-code" : null, value));
	if (copy) {
		var msg = JtZbrDirUI.el("span", "JtZbrDir-muted");
		var b = this._button(td, this.m("copy"), "JtZbrDir-small", this._onCopyValue, { value: value, msg: msg });
		b.setAttribute("aria-label", this.m("copy") + ": " + this.m(key));
		td.appendChild(msg);
	}
	if (hintKey) {
		td.appendChild(JtZbrDirUI.el("div", "JtZbrDir-vhint", this.m(hintKey)));
	}
	tr.appendChild(td);
	tb.appendChild(tr);
};

JtZbrDirUI.prototype._onCopyValue = function(e, x) {
	this.copy(x.value, x.msg);
};

JtZbrDirUI.prototype._section = function(parent, title) {
	var s = JtZbrDirUI.el("div", "JtZbrDir-section");
	s.appendChild(JtZbrDirUI.el("h3", "JtZbrDir-h", title));
	parent.appendChild(s);
	return s;
};

/* A section whose heading is a button: collapsed at first, a click (or Enter / Space) opens or closes it. The state
   is kept per section (this._fold) while the UI is mounted, so a re-render does not close what the user opened. */
JtZbrDirUI.prototype._foldSection = function(parent, key, title) {
	var s = JtZbrDirUI.el("div", "JtZbrDir-section JtZbrDir-foldsec");
	var h = JtZbrDirUI.el("h3", "JtZbrDir-h");
	var id = "JtZbrDir-fold-" + key + "-" + this._gen;
	var b = JtZbrDirUI.el("button", "JtZbrDir-fold", title);
	var body = JtZbrDirUI.el("div", "JtZbrDir-foldbody");
	var open = !!(this._fold && this._fold[key]);
	b.type = "button";
	b.setAttribute("aria-controls", id);
	b.setAttribute("data-fold", key);
	body.id = id;
	h.appendChild(b);
	s.appendChild(h);
	s.appendChild(body);
	this._setFold(b, body, open);
	b.onclick = JtZbrDirUI.ev(this, this._onFold, { key: key, b: b, body: body });
	parent.appendChild(s);
	return body;
};

JtZbrDirUI.prototype._setFold = function(b, body, open) {
	b.setAttribute("aria-expanded", open ? "true" : "false");
	body.style.display = open ? "" : "none";
};

JtZbrDirUI.prototype._onFold = function(e, x) {
	var open = x.b.getAttribute("aria-expanded") !== "true";
	if (!this._fold) {
		this._fold = {};
	}
	this._fold[x.key] = open;
	this._setFold(x.b, x.body, open);
};

JtZbrDirUI.prototype._tips = function(parent, list) {
	var ul = JtZbrDirUI.el("ul", "JtZbrDir-tips");
	for (var i = 0; i < list.length; i++) {
		ul.appendChild(JtZbrDirUI.el("li", null, list[i]));
	}
	parent.appendChild(ul);
};

JtZbrDirUI.prototype._steps = function(parent, list) {
	var ol = JtZbrDirUI.el("ol", "JtZbrDir-steps");
	for (var i = 0; i < list.length; i++) {
		ol.appendChild(JtZbrDirUI.el("li", null, list[i]));
	}
	parent.appendChild(ol);
};

/* ---- own use of the last 30 days ------------------------------------------------------------------------------ */

JtZbrDirUI.prototype._renderUsage = function() {
	var b = this._body;
	b.appendChild(JtZbrDirUI.el("p", "JtZbrDir-intro", this.m("usageIntro")));
	if (!this._usageStatus) {
		b.appendChild(JtZbrDirUI.el("div", "JtZbrDir-loading", this.m("loading")));
		if (!this._usageLoading) {
			this.loadUsage();
		}
		return;
	}
	if (this._usageStatus !== 200) {
		this._banner(b, "bad", this.errText(this._usageStatus, null));
	} else if (!this._usage.length) {
		b.appendChild(JtZbrDirUI.el("p", "JtZbrDir-empty", this.m("usageNone")));
	} else {
		var wrap = JtZbrDirUI.el("div", "JtZbrDir-tablewrap");
		var t = JtZbrDirUI.el("table", "JtZbrDir-table");
		var th = JtZbrDirUI.el("thead"), tr = JtZbrDirUI.el("tr");
		var cols = ["colTime", "colIp", "colDevice", "colResult"];
		for (var c = 0; c < cols.length; c++) {
			var h = JtZbrDirUI.el("th", null, this.m(cols[c]));
			h.setAttribute("scope", "col");
			tr.appendChild(h);
		}
		th.appendChild(tr);
		t.appendChild(th);
		var tb = JtZbrDirUI.el("tbody");
		for (var i = 0; i < this._usage.length; i++) {
			this._usageRow(tb, this._usage[i]);
		}
		t.appendChild(tb);
		wrap.appendChild(t);
		b.appendChild(wrap);
		b.appendChild(JtZbrDirUI.el("p", "JtZbrDir-help", this.m("usageHint")));
	}
	var bar = JtZbrDirUI.el("div", "JtZbrDir-bar");
	var r = this._button(bar, this.m("refresh"), "JtZbrDir-link", this._onUsageRefresh);
	r.setAttribute("data-act", "usage-refresh");
	b.appendChild(bar);
};

JtZbrDirUI.prototype._onUsageRefresh = function() {
	this.loadUsage();
	this.render();
};

JtZbrDirUI.prototype._usageRow = function(tb, x) {
	var tr = JtZbrDirUI.el("tr", "JtZbrDir-ev-" + (x.event === "auth_ok" ? "ok" : x.event === "auth_fail" ? "bad" : "info"));
	tr.appendChild(JtZbrDirUI.el("td", "JtZbrDir-nowrap", JtZbrDirUI.time(x.ts)));
	var ip = JtZbrDirUI.el("td", "JtZbrDir-nowrap");
	ip.appendChild(JtZbrDirUI.el("span", "JtZbrDir-num", x.ip));
	tr.appendChild(ip);
	tr.appendChild(JtZbrDirUI.el("td", "JtZbrDir-device", x.device || "-"));
	var res = JtZbrDirUI.el("td");
	var kind = "info", key = "evOther";
	if (x.event === "auth_ok") {
		kind = "ok";
		key = "evOk";
	} else if (x.event === "auth_fail") {
		kind = "bad";
		key = "evFail";
	} else if (x.event === "conn_revoked") {
		key = "evRevoked";
	} else if (x.event === "cred_new_ip") {
		key = "evNewIp";
	} else if (x.event === "cred_multi_location") {
		kind = "warn";
		key = "evMulti";
	} else if (x.event === "directory_downloaded") {
		key = "evDownload";
	} else if (x.event === "directory_download_refused") {
		kind = "warn";
		key = "evDownloadRefused";
	}
	res.appendChild(JtZbrDirUI.el("span", "JtZbrDir-tag JtZbrDir-tag-" + kind, this.m(key)));
	// An unknown code (a newer gateway) gets a generic text, never the raw code.
	var rk = "";
	if (x.event === "auth_fail" && x.reason) {
		rk = JtZbrDirUI.REASONS.hasOwnProperty(x.reason) ? JtZbrDirUI.REASONS[x.reason] : "reason_other";
	} else if (x.event === "directory_download_refused") {
		rk = JtZbrDirUI.DL_REASONS.hasOwnProperty(x.reason) ? JtZbrDirUI.DL_REASONS[x.reason] : "dlReason_other";
	}
	if (rk) {
		res.appendChild(JtZbrDirUI.el("span", "JtZbrDir-muted", " " + this.m(rk)));
	}
	if (x.event === "directory_downloaded") {
		res.appendChild(JtZbrDirUI.el("span", "JtZbrDir-muted", " " + this.m(x.reason ? "dlPartial" : "dlCount", [x.count])));
	}
	tr.appendChild(res);
	tb.appendChild(tr);
};
