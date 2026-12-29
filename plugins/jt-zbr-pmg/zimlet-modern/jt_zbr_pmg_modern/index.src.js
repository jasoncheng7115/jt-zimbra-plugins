/*
 * jt-zbr-pmg — Modern UI zimlet (Zimbra Modern web client).
 *
 * The same features as the Classic zimlet, on the same server side (POST /service/extension/jt-zbr-pmg with the
 * Zimbra session + CSRF token; PMG is never contacted from here except the one-time SSO page in the iframe):
 *   - "Proxmox MG" tab next to "Mail" (slot email-tab-item + route /email/jt-zbr-pmg): the user's own native PMG
 *     quarantine, signed in by a one-time code; the count of new quarantined mail on the tab
 *   - verdict bar above the message body (slot message-body-top): spam score, SPF, sending server, PMG subject tags,
 *     every rule that fired, trust / block buttons
 *   - "Proxmox MG ▸" in the message "more" menu (slot action-menu-mail-more): trust / block sender or domain
 * PMG follows the UI language (English, 繁體中文, 日本語) and the light / dark mode, also when it changes.
 *
 * Written by hand against the objects the Modern client hands to every zimlet (preact, its components) — no build
 * tool and no npm packages. release.sh / build.sh replace __STRINGS__ with the texts of the three languages.
 * Source: https://github.com/jasoncheng7115/jt-zimbra-plugins (AGPL-3.0).
 */
/* global zimlet */
zimlet(function (context) {
	'use strict';
	// The Modern client runs zimlet code in a sandbox frame of the same origin: its document / location are not the
	// page the user sees. Everything below works on the real page (the window that holds #zimbra-client).
	var window = (function () {
		var g = typeof globalThis !== 'undefined' ? globalThis : self;
		var cands = [];
		try { cands.push(g.top); } catch (e) { /* cross-origin */ }
		try { cands.push(g.parent); } catch (e) { /* cross-origin */ }
		for (var i = 0; i < cands.length; i++) {
			try { if (cands[i] && cands[i].document && cands[i].document.getElementById('zimbra-client')) { return cands[i]; } } catch (e) { /* skip */ }
		}
		return g;
	})();
	var document = window.document, location = window.location;
	var MutationObserver = window.MutationObserver, ResizeObserver = window.ResizeObserver;
	var getComputedStyle = function (el) { return window.getComputedStyle(el); };
	// Fail closed: a client without the objects below (another Modern UI version) gets no PMG parts, and no error.
	context = context || {};
	var shims = context.shims || {};
	var preact = shims['preact'] || {};
	var hooks = shims['preact/hooks'] || {};
	var zc = shims['@zimbra-client/components'] || {};
	var zh = shims['@zimbra-client/hooks'] || {};
	var h = preact.createElement || preact.h;
	var useState = hooks.useState, useEffect = hooks.useEffect, useRef = hooks.useRef;

	var ENDPOINT = '/service/extension/jt-zbr-pmg';
	var SOAP = '/service/soap/GetMsgRequest';
	var SOURCE_URL = 'https://github.com/jasoncheng7115/jt-zimbra-plugins/tree/main/plugins/jt-zbr-pmg';
	var SSO_URL_RE = /^https:\/\/[A-Za-z0-9.\-]+(:\d+)?\/sso\?c=[0-9a-f]{64}$/;
	var ROUTE = 'jt-zbr-pmg';
	var VERSION = '__VERSION__';   // from ../VERSION at build time
	var HDR_INFO = 'X-PMG-Spam-Info', HDR_SPAM = 'X-SPAM-LEVEL', HDR_SPF = 'Received-SPF', HDR_RCVD = 'Received';
	var MAX_INFO = 8192, MAX_RCVD = 2048;               // longer headers are cut before any regular expression sees them
	var LOGOUT_URL_RE = /^https:\/\/[A-Za-z0-9.\-]+(:\d+)?\/logout$/;
	var LEVEL_MARK = 3, LEVEL_SPAM = 5;               // PMG default rules "Mark Spam" / "Quarantine" levels (PMG's own not known)
	var SENDER_RE = /^(\*|[a-z0-9._%+\-]{1,64})@[a-z0-9\-]+(\.[a-z0-9\-]+)+$/;
	var BADGE_FIRST_MS = 8000, BADGE_POLL_MS = 10 * 60 * 1000, DEFAULT_SEEN_AGE = 7 * 86400;
	var LOAD_TIMEOUT_MS = 30000;
	// 1.1.4: the quarantine in a tab of its own, served by the extension (outside the Modern client and its CSP)
	var TAB_PAGE = ENDPOINT + '/tab';
	var TAB_HANDOFF_KEY = 'jtzbrpmg-tab';   // one-time hand-off for that page: {n, ts}, taken out by the page at once
	// README section on the Modern web client's Content Security Policy (frame-src), per UI language (GitHub anchors)
	var CSP_HELP = {
		en: 'README.md#modern-web-client-on-zimbra-10123-content-security-policy',
		zh_TW: 'README_zh-TW.md#zimbra-10123-%E7%9A%84-modern-%E7%B6%B2%E9%A0%81%E7%89%88content-security-policy',
		ja: 'README_ja.md#zimbra-10123-%E3%81%AE-modern-web-%E3%82%AF%E3%83%A9%E3%82%A4%E3%82%A2%E3%83%B3%E3%83%88content-security-policy'
	};
	var PRELOAD_DELAY_MS = 5000;   // sign in to PMG in the background this long after login
	var SUBJECT_TAGS = [
		{ re: /\[SPAM\]:/i, key: 'tagSpam', sev: 'bad' },
		{ re: /\[疑似詐騙\]:/, key: 'tagFraud', sev: 'bad' },
		{ re: /\[SPF FAIL\]:/i, key: 'tagSpfFail', sev: 'bad' },
		{ re: /\[帳戶確認\]:/, key: 'tagAccount', sev: 'warn' }
	];

	/* ---- language ------------------------------------------------------------------------------------------- */
	var STRINGS = __STRINGS__;   // {en: {...}, zh_TW: {...}, ja: {...}} from the .properties files
	function account() {
		try { return (context.getAccount && context.getAccount()) || {}; } catch (e) { return {}; }
	}
	// The language the Modern client shows: the account preference, else the page / browser language.
	function uiLocale() {
		var a = account();
		var pref = (a.prefs && a.prefs.zimbraPrefLocale) || a.zimbraPrefLocale || '';
		return String(pref || document.documentElement.lang || navigator.language || 'en');
	}
	function lang() {
		var l = uiLocale().replace('-', '_').toLowerCase();
		if (/^zh_(tw|hk|mo|hant)/.test(l)) { return 'zh_TW'; }
		if (/^ja/.test(l)) { return 'ja'; }
		return 'en';
	}
	function t(key, args) {
		var s = (STRINGS[lang()] && STRINGS[lang()][key]) || STRINGS.en[key] || key;
		if (args) { s = s.replace(/\{(\d+)\}/g, function (m, i) { return args[i] !== undefined ? args[i] : m; }); }
		return s;
	}
	// For PMG's SSO (&l=): Zimbra locale form, e.g. zh_TW / ja / en_US; mapped to PMG's languages on the PMG side.
	function pmgLocale() {
		var l = uiLocale().replace('-', '_');
		var m = l.match(/^([a-z]{2,3})(?:_([A-Za-z]{2,3}))?/i);
		return m ? m[1].toLowerCase() + (m[2] ? '_' + m[2].toUpperCase() : '') : '';
	}

	/* ---- light / dark ---------------------------------------------------------------------------------------- */
	// The Modern client has three colour modes: dark (<html data-theme="dark">), light ("light") and "system" (no
	// attribute). What "system" really looks like depends on the client version, so for anything but an explicit
	// dark / light we measure what is actually drawn: the client's --body-bg colour, else the page background.
	function luminance(css) {
		var m = String(css || '').match(/rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([\d.]+))?\)/);
		if (!m || (m[4] !== undefined && parseFloat(m[4]) < 0.5)) { return -1; }
		return (0.2126 * m[1] + 0.7152 * m[2] + 0.0722 * m[3]) / 255;
	}
	function measuredDark() {
		var probe = document.createElement('div');
		probe.style.cssText = 'position:absolute;width:0;height:0;visibility:hidden;background:var(--body-bg)';
		document.body.appendChild(probe);
		var l = luminance(getComputedStyle(probe).backgroundColor);
		document.body.removeChild(probe);
		var els = [document.getElementById('zimbra-client'), document.body, document.documentElement];
		for (var i = 0; l < 0 && i < els.length; i++) { if (els[i]) { l = luminance(getComputedStyle(els[i]).backgroundColor); } }
		return l >= 0 && l < 0.5;
	}
	function isDark() {
		var v = document.documentElement.getAttribute('data-theme');
		if (v === 'dark') { return true; }
		if (v === 'light') { return false; }
		return measuredDark();
	}
	// our own styles follow the same answer: html.jtzbrpmg-dark
	function applyThemeClass() { document.documentElement.classList.toggle('jtzbrpmg-dark', isDark()); }
	function onThemeChange(cb) {
		var mo = new MutationObserver(cb);
		mo.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] });
		var mq = window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)');
		if (mq && mq.addEventListener) { mq.addEventListener('change', cb); }
		return function () { mo.disconnect(); if (mq && mq.removeEventListener) { mq.removeEventListener('change', cb); } };
	}

	/* ---- server calls ---------------------------------------------------------------------------------------- */
	// The current CSRF token: the Modern client renews it after sign-in and keeps it in localStorage ("csrfToken");
	// the value handed to the zimlet at start-up can be outdated.
	function csrf() {
		var v = null;
		try { v = window.localStorage.getItem('csrfToken'); } catch (e) { v = null; }
		return v || context.csrfToken || '';
	}

	// POST an action to the Zimbra extension. Resolves {status, data}. Identity = the Zimbra session cookie.
	var API_TIMEOUT_MS = 20000;   // a hung request (e.g. a dead socket right after waking up) gives up like Classic's
	function api(body) {
		var ac = null, tm = 0;
		try { ac = typeof AbortController === 'function' ? new AbortController() : null; } catch (e) { ac = null; }
		if (ac) { tm = setTimeout(function () { try { ac.abort(); } catch (e) { /* done */ } }, API_TIMEOUT_MS); }
		return fetch(ENDPOINT, {
			signal: ac ? ac.signal : undefined,
			method: 'POST',
			credentials: 'same-origin',
			headers: { 'Content-Type': 'application/json', 'X-Zimbra-Csrf-Token': csrf(), 'X-JtZbrPmg': '1' },
			body: JSON.stringify(body || {})
		}).then(function (r) {
			return r.text().then(function (txt) {
				var data = null;
				try { data = JSON.parse(txt); } catch (e) { data = null; }
				clearTimeout(tm);
				return { status: r.status, data: data };
			});
		}).then(null, function () { clearTimeout(tm); return { status: 0, data: null }; });   // also a failed body read
	}

	// From the extension, once: the addresses PMG delivers mail from (the verdict bar only for mail that came through
	// PMG) and PMG's sign-out URL. On failure: no addresses (no bar), no sign-out.
	var infoPromise = null;
	function info() {
		if (!infoPromise) {
			infoPromise = api({ action: 'info' }).then(function (r) {
				var d = r.status === 200 && r.data ? r.data : {};
				return {
					relays: Array.isArray(d.relays) ? d.relays.filter(function (ip) { return typeof ip === 'string' && /^[0-9a-f.:]{2,45}$/i.test(ip); }) : [],
					hosts: Array.isArray(d.hosts) ? d.hosts.filter(function (n) { return typeof n === 'string' && /^[a-z0-9.\-]{1,253}$/.test(n); }) : [],
					zrelays: Array.isArray(d.zrelays) ? d.zrelays.filter(function (ip) { return typeof ip === 'string' && /^[0-9a-f.:]{2,45}$/i.test(ip); }) : [],
					ports: Array.isArray(d.amavisPorts) && d.amavisPorts.length ? d.amavisPorts.filter(function (x) { return typeof x === 'string' && /^[0-9]{1,5}$/.test(x); }) : null,
					logout: typeof d.logout === 'string' && LOGOUT_URL_RE.test(d.logout) ? d.logout : '',
					spam: d.spam && typeof d.spam === 'object' ? d.spam : null   // PMG's spam levels, checked by spamLevels
				};
			});
		}
		return infoPromise;
	}

	/* The spam score thresholds the verdict uses (same as the Classic zimlet's JtZbrPmg.spamLevels). spam = info.spam: the
	   lowest level of PMG's own active rules for incoming mail per action ({mark, quarantine, block}); nothing known ->
	   PMG's defaults (pmg: false). -> {warn, bad (null = never), steps: [[kind, level], ...] ascending, pmg} */
	function spamLevels(spam) {
		var num = function (v) { return typeof v === 'number' && v >= 0 && v <= 999 && Math.floor(v) === v ? v : null; };
		var o = spam && typeof spam === 'object' ? spam : {};
		var m = num(o.mark), q = num(o.quarantine), b = num(o.block);
		var pmg = m !== null || q !== null || b !== null;
		if (!pmg) { m = LEVEL_MARK; q = LEVEL_SPAM; }
		if (q !== null && b !== null && q >= b) { q = null; }   // blocked before it would be quarantined
		var hard = q === null ? b : b === null ? q : Math.min(q, b);
		if (m !== null && hard !== null && m >= hard) { m = null; }   // marked only together with the quarantine / block
		var steps = [];
		if (m !== null) { steps.push(['mark', m]); }
		if (q !== null) { steps.push(['quarantine', q]); }
		if (b !== null) { steps.push(['block', b]); }
		return { warn: steps[0][1], bad: hard, steps: steps, pmg: pmg };
	}
	function scoreLevel(score, lv) { return lv.bad !== null && score >= lv.bad ? 'bad' : score >= lv.warn ? 'warn' : 'ok'; }
	function fmtScore(score) { return String(Math.round(score * 10) / 10); }
	function scoreHelp(lv) {
		return t('scoreHelpHead') + [t('scoreHelpClean', [lv.warn])].concat(lv.steps.map(function (s) { return t('scoreHelp_' + s[0], [s[1]]); }))
			.join(t('scoreHelpSep')) + t(lv.pmg ? 'scoreHelpPmg' : 'scoreHelpDefault');
	}

	// A header value only if the header is there exactly once (a second copy means someone else wrote one).
	function once(v) {
		if (Array.isArray(v)) { return v.length === 1 && typeof v[0] === 'string' ? v[0] : null; }
		return typeof v === 'string' ? v : null;
	}

	// The PMG headers of one message (the Modern client does not load them): SOAP GetMsg with just these headers.
	var headerCache = {};
	function pmgHeaders(id) {
		if (headerCache[id]) { return Promise.resolve(headerCache[id]); }
		var req = { Header: { context: { _jsns: 'urn:zimbra', csrfToken: csrf() || undefined } },
			Body: { GetMsgRequest: { _jsns: 'urn:zimbraMail', m: { id: id, max: 1, header: [{ n: HDR_INFO }, { n: HDR_SPAM }, { n: HDR_SPF }, { n: HDR_RCVD }] } } } };
		return fetch(SOAP, {
			method: 'POST', credentials: 'same-origin',
			headers: { 'Content-Type': 'application/json', 'X-Zimbra-Csrf-Token': csrf() },
			body: JSON.stringify(req)
		}).then(function (r) { return r.json(); }).then(function (j) {
			var m = j && j.Body && j.Body.GetMsgResponse && j.Body.GetMsgResponse.m && j.Body.GetMsgResponse.m[0];
			var a = {};
			((m && m._attrs) ? Object.keys(m._attrs) : []).forEach(function (k) { a[k] = m._attrs[k]; });
			var res = { spam: pickInfo(a[HDR_INFO], a[HDR_SPAM]), spf: once(a[HDR_SPF]), rcvd: a[HDR_RCVD] || [] };
			return info().then(function (inf) {
				res.via = viaPmg(res.rcvd, inf.relays, inf.hosts, { zrelays: inf.zrelays, ports: inf.ports });   // came through PMG: else the headers were written by someone else
				res.levels = spamLevels(inf.spam);
				headerCache[id] = res;
				return res;
			});
		}, function () { return { spam: null, spf: null, via: false }; });
	}

	// The delivery path: every Received header of one message, loaded only when the user asks for it.
	function receivedHeaders(id) {
		var req = { Header: { context: { _jsns: 'urn:zimbra', csrfToken: csrf() || undefined } },
			Body: { GetMsgRequest: { _jsns: 'urn:zimbraMail', m: { id: id, max: 1, header: [{ n: 'Received' }] } } } };
		return fetch(SOAP, {
			method: 'POST', credentials: 'same-origin',
			headers: { 'Content-Type': 'application/json', 'X-Zimbra-Csrf-Token': csrf() },
			body: JSON.stringify(req)
		}).then(function (r) { return r.json(); }).then(function (j) {
			var m = j && j.Body && j.Body.GetMsgResponse && j.Body.GetMsgResponse.m && j.Body.GetMsgResponse.m[0];
			var v = m && m._attrs && m._attrs.Received;
			return v ? (Array.isArray(v) ? v : [v]) : [];
		});
	}

	/* Received headers (newest first) -> hops oldest first (same as the Classic zimlet). Headers are written by the
	   sending side too: everything is shown as text and length-limited. */
	function parseReceived(list) {
		var hops = [];
		var cut = function (s) { s = String(s || ''); return s.length > 200 ? s.slice(0, 200) + '...' : s; };
		for (var i = 0; i < list.length && hops.length < 40; i++) {
			var v = String(list[i] || '').slice(0, MAX_RCVD).replace(/\s+/g, ' ').trim();
			if (!v) { continue; }
			var semi = v.lastIndexOf(';');
			var head = semi >= 0 ? v.slice(0, semi) : v;
			var date = semi >= 0 ? v.slice(semi + 1).trim() : '';
			var hop = { 'from': '', 'rdns': '', 'ip': '', 'by': '', 'with': '', 'date': date, 'time': NaN, 'local': false };
			var fm = /^from (\S{1,300})(?: \(([^)]{0,600})\))?(?: \(([^)]{0,600})\))?/i.exec(head);
			if (fm) {
				hop.from = fm[1];
				var paren = (fm[2] || '') + ' ' + (fm[3] || '');
				var ipm = /\[(?:IPv6:)?([0-9A-Fa-f:.]{2,45})\]/.exec(paren) || /(?:^| )\(?((?:\d{1,3}\.){3}\d{1,3})\)?(?: |$)/.exec(paren);
				if (ipm) { hop.ip = ipm[1]; }
				var rd = /(?:^| )([A-Za-z0-9][A-Za-z0-9.\-]{0,252}) \[/.exec(paren);   // bounded: no quadratic scan
				if (rd && rd[1] !== hop.from) { hop.rdns = rd[1]; }
			}
			var outer = head, prev = null;
			for (var r = 0; r < 5 && outer !== prev; r++) { prev = outer; outer = outer.replace(/\([^()]*\)/g, ' '); }
			var bm = /(?:^| )by (\S{1,300})/i.exec(outer);
			if (bm) { hop.by = bm[1]; }
			var wm = /(?:^| )with (\S{1,64})/i.exec(outer);
			if (wm) { hop['with'] = wm[1]; }
			hop.time = date ? Date.parse(date.slice(0, 120).replace(/ ?\([^)]{0,80}\) ?$/, '')) : NaN;
			hop.local = /^(127\.|::1$)/.test(hop.ip) || (!hop.ip && /^localhost\b/i.test(hop.from));
			Object.keys(hop).forEach(function (k) { if (typeof hop[k] === 'string') { hop[k] = cut(hop[k]); } });
			hops.push(hop);
		}
		return hops.reverse();
	}

	/* Did the message really come through PMG? Same rules as the Classic zimlet (jt_zbr_pmg_path.js, viaPmg): this
	   server's LMTP hop on top; then segments of Zimbra MTA hops (Postfix from 127.x by a Zimbra host; amavis
	   "by localhost (<Zimbra host> [127.0.0.1]) (amavis, port N)" with N in ports, each once per segment); the hop
	   that brought the mail in must sit right below the inbound amavis port (ports[0]) or right at the segment start:
	   from PMG to a Zimbra host (done), or from a trusted upstream Zimbra MTA (zrelays; its own segment follows). */
	var AMAVIS_PORTS = ['10026', '10032'], MAX_UPSTREAM = 2;
	function normIp(ip) { return String(ip || '').toLowerCase().replace(/^ipv6:/, '').replace(/^::ffff:(\d)/, '$1'); }
	function viaPmg(list, relays, hosts, opts) {
		opts = opts || {};
		if (!list || !relays || !relays.length || !hosts || !hosts.length) { return false; }
		var setOf = function (a, f) { var o = {}; (a || []).forEach(function (x) { o[f(x)] = true; }); return o; };
		var pmgSet = setOf(relays, normIp), up = setOf(opts.zrelays, normIp);
		var zh = setOf(hosts, function (n) { return String(n).toLowerCase(); });
		var ports = opts.ports && opts.ports.length ? opts.ports : AMAVIS_PORTS;
		var okPort = setOf(ports, String), inPort = String(ports[0]);
		list = Array.isArray(list) ? list : [list];
		function hop(i) {
			var raw = String(list[i] || '').slice(0, MAX_RCVD).replace(/\s+/g, ' ');
			var x = parseReceived([raw])[0];
			if (!x) { return null; }
			x.ip = normIp(x.ip); x.byLc = String(x.by || '').toLowerCase(); x.loop = /^(127\.|::1$)/.test(x.ip);
			x.amavis = /\(amavis/i.test(raw);
			var am = /\bby localhost \(([A-Za-z0-9.\-]{1,253}) \[(?:127\.0\.0\.1|::1)\]\) \(amavis(?:d-new)?, port (\d{1,5})\)/i.exec(raw);
			x.amavisPort = am && x.loop && x.byLc === 'localhost' && zh[am[1].toLowerCase()] ? am[2] : null;
			return x;
		}
		var top = hop(0);
		if (!top || !/^LMTP$/i.test(top['with']) || !zh[top.byLc]) { return false; }
		var used = {}, prev = 'start', upstream = 0;
		for (var i = 1; i < list.length && i < 24; i++) {
			var x = hop(i);
			if (!x || !x.ip) { return false; }
			var inbound = prev === 'start' || prev === 'am' + inPort;
			if (pmgSet[x.ip]) { return inbound && !!zh[x.byLc]; }
			if (up[x.ip]) {
				if (!inbound || !zh[x.byLc] || ++upstream > MAX_UPSTREAM) { return false; }
				used = {}; prev = 'start'; continue;
			}
			if (x.amavis) {
				if (!x.amavisPort || !okPort[x.amavisPort] || used[x.amavisPort]) { return false; }
				used[x.amavisPort] = true; prev = 'am' + x.amavisPort; continue;
			}
			if (x.loop && zh[x.byLc]) { prev = 'pf'; continue; }
			return false;
		}
		return false;
	}

	function pathDelay(prev, hop) {
		if (!prev || isNaN(prev.time) || isNaN(hop.time)) { return ''; }
		var s = Math.round((hop.time - prev.time) / 1000);
		if (s < 0) { return ''; }
		return s < 60 ? s + ' s' : s < 3600 ? Math.round(s / 60) + ' min' : Math.round(s / 360) / 10 + ' h';
	}

	function stamp(ms) {
		var d = new Date(ms), p = function (n) { return (n < 10 ? '0' : '') + n; };
		return d.getFullYear() + '-' + p(d.getMonth() + 1) + '-' + p(d.getDate()) + ' ' + p(d.getHours()) + ':' + p(d.getMinutes()) + ':' + p(d.getSeconds());
	}

	/* the delivery path in a window over the page; Esc or the button closes it */
	function PathDialog(props) {
		var hops = props.hops, spf = props.spf;
		useEffect(function () {
			var onKey = function (e) { if (e.key === 'Escape') { props.onClose(); } };
			document.addEventListener('keydown', onKey);
			return function () { document.removeEventListener('keydown', onKey); };
		}, []);
		var body;
		if (hops === null) { body = h('div', { class: 'jtzbrpmg-p-hint' }, t('pathLoading')); }
		else if (hops === false) { body = h('div', { class: 'jtzbrpmg-p-hint' }, t('pathError')); }
		else if (!hops.length) { body = h('div', { class: 'jtzbrpmg-p-hint' }, t('pathNone')); }
		else {
			body = [h('div', { class: 'jtzbrpmg-p-hint' }, t('pathHint')),
				h('table', { class: 'jtzbrpmg-p-table' },
					h('thead', null, h('tr', null, ['#', t('pathFrom'), t('pathIp'), t('pathBy'), t('pathWith'), t('pathTime'), t('pathDelay')]
						.map(function (x, i) { return h('th', { key: i }, x); }))),
					h('tbody', null, hops.map(function (p, i) {
						var cls = p.local ? 'jtzbrpmg-p-local' : (spf && spf.ip && p.ip === spf.ip ? 'jtzbrpmg-p-edge' : '');
						return h('tr', { key: i, class: cls },
							h('td', { class: 'jtzbrpmg-p-n' }, String(i + 1)),
							h('td', { class: 'jtzbrpmg-mono' }, p.from || '-', p.rdns ? h('div', { class: 'jtzbrpmg-p-rdns' }, t('pathRdns') + ' ' + p.rdns) : null),
							h('td', { class: 'jtzbrpmg-mono jtzbrpmg-p-nowrap' }, p.ip || '-'),
							h('td', { class: 'jtzbrpmg-mono' }, p.by || '-'),
							h('td', null, p['with'] || ''),
							h('td', { class: 'jtzbrpmg-p-nowrap' }, isNaN(p.time) ? p.date : stamp(p.time)),
							h('td', { class: 'jtzbrpmg-p-nowrap jtzbrpmg-p-num' }, pathDelay(hops[i - 1], p)));
					}))),
				h('div', { class: 'jtzbrpmg-p-hint jtzbrpmg-p-note' }, t('pathNote'))];
		}
		return h('div', { class: 'jtzbrpmg-p-bg', onClick: function (e) { if (e.target === e.currentTarget) { props.onClose(); } } },
			h('div', { class: 'jtzbrpmg-p-box', role: 'dialog', 'aria-modal': 'true', 'aria-label': t('pathTitle') },
				h('div', { class: 'jtzbrpmg-p-head' }, h('b', null, t('pathTitle')),
					h('button', { type: 'button', class: 'jtzbrpmg-p-close', title: 'Esc', onClick: props.onClose }, '\u00d7')),
				spf && (spf.helo || spf.ip) ? h('div', { class: 'jtzbrpmg-p-sum' }, t('serverLabel'),
					h('span', { class: 'jtzbrpmg-mono' }, spf.helo || '?'), spf.ip ? h('span', { class: 'jtzbrpmg-mono jtzbrpmg-p-dim' }, spf.ip) : null,
					spf.result ? h('span', { class: 'jtzbrpmg-p-dim' }, 'SPF ' + spf.result) : null) : null,
				h('div', { class: 'jtzbrpmg-p-scroll' }, body)));
	}

	/* ---- parsing (same as the Classic zimlet) ---------------------------------------------------------------- */
	// PMG's text, from X-PMG-Spam-Info or else X-SPAM-LEVEL — only PMG's format (amavis' X-Spam-Level is "***").
	function pickInfo(info, level) {
		var re = /results: {0,20}-?\d/i;
		var ok = function (v) { return v && v.length <= MAX_INFO && re.test(v); };
		if (info !== null && info !== undefined && !(Array.isArray(info) && !info.length)) {
			info = once(info);   // X-PMG-Spam-Info is there: it alone decides (twice = no verdict, no fallback)
			return ok(info) ? info : null;
		}
		level = once(level);   // only without X-PMG-Spam-Info: PMG's default X-SPAM-LEVEL
		return ok(level) ? level : null;
	}
	function parseSpamLevel(value) {
		if (!value) { return null; }
		value = String(value).slice(0, MAX_INFO);
		var m = value.match(/results:\s{0,20}(-?\d{1,6}(?:\.\d{1,6})?)/i);
		if (!m) { return null; }
		var res = { score: parseFloat(m[1]), rules: [] };
		var rest = value.slice(m.index + m[0].length);
		// one rule per line (linear); only an unfolded one-line header is split with a regular expression, on 2 KB
		var lineRe = /^\s{0,20}([A-Z][A-Z0-9_]{2,60})\s{1,20}(-?\d{1,6}(?:\.\d{1,6})?)(?:\s{1,20}(.{0,400}))?/;
		var lines = rest.split(/\r?\n/), r;
		if (lines.length > 1) {
			lines.forEach(function (l) {
				var x = lineRe.exec(l);
				if (x) { res.rules.push({ name: x[1], score: parseFloat(x[2]), desc: (x[3] || '').replace(/\s+/g, ' ').trim() }); }
			});
		} else {
			var ruleRe = /([A-Z][A-Z0-9_]{2,60})\s{1,20}(-?\d{1,6}(?:\.\d{1,6})?)\s{1,20}([\s\S]{0,400}?)(?=\s{1,20}[A-Z][A-Z0-9_]{2,60}\s{1,20}-?\d{1,6}(?:\.\d{1,6})?\s|\s*$)/g;
			rest = rest.slice(0, 2048);
			while ((r = ruleRe.exec(rest)) !== null) {
				res.rules.push({ name: r[1], score: parseFloat(r[2]), desc: r[3].replace(/\s+/g, ' ').trim() });
			}
		}
		res.rules.sort(function (a, b) { return b.score - a.score; });
		return res;
	}
	function parseSpf(value) {
		if (!value) { return null; }
		var v = String(value);
		var m = v.match(/^\s*(pass|fail|softfail|neutral|none|temperror|permerror)\b/i);
		var ip = v.match(/client-ip=([0-9a-fA-F.:]+)/);
		var helo = v.match(/helo=([A-Za-z0-9.\-_:\[\]]{1,253})/);   // host name characters only
		return { result: m ? m[1].toLowerCase() : 'unknown', ip: ip ? ip[1] : '', helo: helo ? helo[1] : '' };
	}

	/* ---- senders ---------------------------------------------------------------------------------------------- */
	function myAddress() {
		var a = account();
		return String(a.name || (a.attrs && a.attrs.zimbraMailDeliveryAddress) || '').toLowerCase();
	}
	// The From address of a message (or of the first message of a conversation) that isn't me.
	function senderOf(item) {
		if (!item) { return null; }
		var msgs = item.messages && item.messages.length ? item.messages : [item];
		var me = myAddress();
		for (var i = 0; i < msgs.length; i++) {
			var m = msgs[i] || {};
			var cands = [].concat(m.from || []).concat((m.emailAddresses || []).filter(function (x) { return x && x.type === 'f'; }));
			for (var j = 0; j < cands.length; j++) {
				var addr = String((cands[j] && (cands[j].address || cands[j].email)) || '').toLowerCase();
				if (addr && addr !== me && SENDER_RE.test(addr)) { return addr; }
			}
		}
		return null;
	}
	function domainPattern(addr) {
		var at = addr.lastIndexOf('@');
		return at > 0 ? '*' + addr.slice(at) : null;
	}

	/* ---- notices (at the top, like Zimbra's own status messages) ------------------------------------------------------------------ */
	function toast(text, bad) {
		var el = document.createElement('div');
		el.className = 'jtzbrpmg-toast' + (bad ? ' jtzbrpmg-toast-bad' : '');
		el.setAttribute('role', 'status');
		el.textContent = text;
		document.body.appendChild(el);
		setTimeout(function () { el.classList.add('jtzbrpmg-toast-out'); }, 4500);
		setTimeout(function () { if (el.parentNode) { el.parentNode.removeChild(el); } }, 5200);
	}

	// One element with its class (DOM calls only, no HTML strings: nothing for a strict Content Security Policy to block).
	function elem(tag, cls, parent) {
		var e = document.createElement(tag);
		e.className = cls;
		if (parent) { parent.appendChild(e); }
		return e;
	}

	// Confirmation dialog. Resolves true only on the confirm button; Cancel has the focus (a stray Enter changes
	// nothing); Escape, a click outside and Cancel all resolve false.
	function confirmDialog(html, verb) {
		return new Promise(function (resolve) {
			var prev = document.activeElement;
			var back = elem('div', 'jtzbrpmg-modal-back');
			var box = elem('div', 'jtzbrpmg-modal', back);
			box.setAttribute('role', 'alertdialog');
			box.setAttribute('aria-modal', 'true');
			box.setAttribute('aria-labelledby', 'jtzbrpmg-mt');
			box.setAttribute('aria-describedby', 'jtzbrpmg-mb');
			var head = elem('div', 'jtzbrpmg-modal-head', box);
			head.id = 'jtzbrpmg-mt';
			elem('span', 'jtzbrpmg-tabicon', head);
			head.appendChild(document.createTextNode(t('confirmTitle')));
			// the message: texts from our own translations, the address as text; <br> becomes a line break
			var body = elem('div', 'jtzbrpmg-modal-body', box);
			body.id = 'jtzbrpmg-mb';
			html.split(/<br\s*\/?>/i).forEach(function (line, i) {
				if (i) { body.appendChild(document.createElement('br')); }
				body.appendChild(document.createTextNode(line));
			});
			var btns = elem('div', 'jtzbrpmg-modal-btns', box);
			var cancel = elem('button', 'jtzbrpmg-mbtn jtzbrpmg-mbtn-cancel', btns);
			var ok = elem('button', 'jtzbrpmg-mbtn jtzbrpmg-mbtn-' + (verb === 'block' ? 'bad' : verb === 'welcome' ? 'ok' : 'neutral'), btns);
			cancel.type = 'button';
			ok.type = 'button';
			cancel.textContent = t('btnCancel');
			ok.textContent = t({ block: 'btnDoBlock', welcome: 'btnDoTrust', unblock: 'btnDoUnblock', unwelcome: 'btnDoUntrust' }[verb]);
			function close(v) {
				document.removeEventListener('keydown', onKey, true);
				if (back.parentNode) { back.parentNode.removeChild(back); }
				if (prev && prev.focus) { try { prev.focus(); } catch (e) { /* gone */ } }
				resolve(v);
			}
			function onKey(e) {
				if (e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); close(false); }
				else if (e.key === 'Tab') {   // keep the focus inside the dialog
					e.preventDefault();
					(document.activeElement === cancel ? ok : cancel).focus();
				}
			}
			cancel.onclick = function () { close(false); };
			ok.onclick = function () { close(true); };
			back.onclick = function (e) { if (e.target === back) { close(false); } };
			document.addEventListener('keydown', onKey, true);
			document.body.appendChild(back);
			cancel.focus();
		});
	}

	// List status of one address: {sender, domain} ∈ "welcome" | "block" | "none" (cached a few minutes; null = unknown).
	var statusCache = {}, statusListeners = [];
	function listStatus(sender, fresh) {
		var c = statusCache[sender];
		if (!fresh && c && c.until > Date.now()) { return Promise.resolve(c.st); }
		return api({ action: 'status', sender: sender }).then(function (r) {
			var st = r.status === 200 && r.data && r.data.ok ? { sender: r.data.sender, domain: r.data.domain } : null;
			if (st) { statusCache[sender] = { st: st, until: Date.now() + 3 * 60 * 1000 }; }
			return st;
		});
	}

	// verb "welcome" | "block" | "unwelcome" | "unblock"; senders "local@domain" or "*@domain"; origin = the sender
	// address (lets a single "*@domain" look up its domain's status). Every action asks first (user 2026-12-04: one
	// click must never change the lists — easy to misclick); for one address the dialog says what really happens.
	function listAction(verb, senders, origin) {
		var list = [], own = domainPattern(myAddress()), ownSkipped = false;
		senders.forEach(function (s) {
			s = s && String(s).toLowerCase();
			// trusting the own domain would let forged own-domain senders skip PMG (the server refuses it too)
			if (verb === 'welcome' && s && s === own) { ownSkipped = true; return; }
			if (s && SENDER_RE.test(s) && list.indexOf(s) === -1 && s !== myAddress()) { list.push(s); }
		});
		if (!list.length) { toast(t(ownSkipped ? 'ownDomain' : 'noSender'), true); return; }
		var target = list[0], probe = target.indexOf('*@') === 0 ? origin : target;
		var ask = function (cur) {
			var key = verb === 'block' ? (cur === 'welcome' ? 'confirmMoveToBlock' : 'confirmBlock')
				: verb === 'welcome' ? (cur === 'block' ? 'confirmMoveToTrust' : 'confirmTrust')
				: verb === 'unblock' ? 'confirmUnblock' : 'confirmUntrust';
			confirmDialog(t(key, [list.join(', ')]), verb).then(function (yes) { if (yes) { doListAction(verb, list); } });
		};
		if (list.length > 1 || verb.indexOf('un') === 0 || !probe || probe.indexOf('*@') === 0) { ask(null); return; }
		listStatus(probe).then(function (st) {
			var cur = st ? (target.indexOf('*@') === 0 ? st.domain : st.sender) : null;
			if (cur === verb) { toast(t(verb === 'block' ? 'alreadyBlocked' : 'alreadyTrusted', [target])); return; }
			ask(cur);
		});
	}

	function doListAction(verb, list) {
		var failed = [];
		list.reduce(function (p, s) {
			return p.then(function () {
				return api({ action: verb, sender: s }).then(function (r) { if (!(r.status === 200 && r.data && r.data.ok)) { failed.push(s); } });
			});
		}, Promise.resolve()).then(function () {
			if (failed.length) { toast(t('errAction', [failed.join(', ')]), true); }
			else {
				var dk = { block: 'doneBlock', welcome: 'doneTrust', unblock: 'doneUnblock', unwelcome: 'doneUntrust' }[verb];
				toast(t(dk, [list.join(', ')]) + ' ' + t('manageHint'));
			}
			statusCache = {};                                       // the lists changed
			statusListeners.forEach(function (f) { f(); });          // verdict bars on screen look again
		});
	}

	/* ---- quarantine count ------------------------------------------------------------------------------------- */
	var badge = { count: 0, atLoad: 0, listeners: [] };   // atLoad: the count already in the PMG page's list
	var FRESH_WINDOW_S = 600;   // the count since this long before the page loaded is the baseline for "new since then"
	function seenKey() { return 'jtZbrPmg.lastSeen.' + myAddress(); }
	function getSeen() {
		var v = 0;
		try { v = parseInt(window.localStorage.getItem(seenKey()), 10) || 0; } catch (e) { v = 0; }
		return v || Math.floor(Date.now() / 1000) - DEFAULT_SEEN_AGE;
	}
	function setBadge(n) { badge.count = n; badge.listeners.forEach(function (f) { f(n); }); }
	function markSeen() {
		try { window.localStorage.setItem(seenKey(), String(Math.floor(Date.now() / 1000))); } catch (e) { /* blocked */ }
		setBadge(0);
		badge.atLoad = 0;   // the count starts again from now
	}
	function onRoute() { return location.pathname.indexOf('/' + ROUTE) !== -1; }
	function refreshBadge() {
		if (onRoute()) { return; }   // the user is looking at the quarantine right now
		var sentAt = Math.floor(Date.now() / 1000);
		api({ action: 'count', since: getSeen() }).then(function (r) {
			if (r.status === 200 && r.data && typeof r.data.count === 'number') {
				setBadge(r.data.count);
				if (pmg.loadedAt && sentAt <= pmg.loadedAt) { badge.atLoad = r.data.count; }   // counted before the page loaded: in its list
			}
		});
	}

	/* ---- the "Proxmox MG" tab next to "Mail" ------------------------------------------------------------------ */
	function useSlugs() {
		try { return zh.useClientConfig({ slugs: 'routes.slugs' }).slugs || {}; } catch (e) { return {}; }
	}
	function TabItem() {
		var slugs = useSlugs();
		var st = useState(badge.count), n = st[0], setN = st[1];
		useEffect(function () {
			badge.listeners.push(setN);
			return function () { badge.listeners = badge.listeners.filter(function (f) { return f !== setN; }); };
		}, []);
		var Item = zc.MenuItem;
		var label = [h('span', { class: 'jtzbrpmg-tabicon', 'aria-hidden': 'true' }), t('tabLabel')];
		if (n > 0) { label.push(h('span', { class: 'jtzbrpmg-badge', title: t('badgeTooltip', [n]) }, String(n))); }
		return h(Item, { responsive: true, href: '/' + (slugs.email || 'email') + '/' + ROUTE, title: t('tabTooltip') }, label);
	}

	/*
	 * One PMG iframe for the whole session, kept in the page (outside the client's views) so it survives tab switches:
	 * opening the tab again shows the signed-in page at once. It is placed over the tab's area while the tab is open
	 * and hidden otherwise; PMG renews its own ticket while loaded. Signed in in the background after login.
	 */
	var pmg = { box: null, frame: null, step: 'idle', err: '', theme: null, busy: false, timer: 0, loadedAt: 0, base: null, baseSince: 0, listeners: [],
		shown: false, signedOut: false, keep: false, keepTries: 0, keepTimer: 0, keepLastTry: 0, keepStopped: false, keepWanted: false,
		attempt: null, blocked: false, offerTab: false };
	function pmgState(step, err, offerTab) {
		pmg.step = step; pmg.err = err || ''; pmg.offerTab = !!offerTab || step === 'blocked';
		if (step === 'done') { keepEnd(); pmg.keepStopped = false; pmg.keepWanted = false; }   // signed in: the keep-alive starts over
		pmg.listeners.forEach(function (f) { f(); });
	}
	// Where the PMG page is attached. The client draws itself in one container with "contain: strict", a layer of its own:
	// its menus and its Settings window are inside, whatever their z-index. A box in <body> covers them all, so the box
	// goes into that container, just above the page and below menus and windows (style.css).
	function pmgHost() {
		return document.querySelector('[class*="app-shell-loader_app"]') || document.body;
	}
	function pmgBox() {
		if (pmg.box && pmg.box.parentNode && pmg.box.isConnected !== false) { return pmg.box; }
		if (pmg.box) { pmg.step = 'idle'; pmg.busy = false; pmg.loadedAt = 0; }   // the client replaced its container: the PMG page went with it
		pmg.box = document.createElement('div');
		pmg.box.className = 'jtzbrpmg-persist';
		parkBox(pmg.box);
		pmg.frame = document.createElement('iframe');
		pmg.frame.className = 'jtzbrpmg-frame';
		pmg.frame.setAttribute('aria-label', t('tabTooltip'));
		pmg.frame.setAttribute('referrerpolicy', 'no-referrer');
		// PMG may run scripts, forms, pop-ups and downloads in its own origin, but not navigate the Zimbra page
		pmg.frame.setAttribute('sandbox', 'allow-scripts allow-same-origin allow-forms allow-popups allow-downloads');
		pmg.frame.addEventListener('load', function () {
			if (pmg.step === 'load' && pmg.frame.src && pmg.frame.src !== 'about:blank') {
				clearTimeout(pmg.timer);
				pmg.loadedAt = Math.floor(Date.now() / 1000);
				takeBaseline();
				badge.atLoad = badge.count;   // already in the list just loaded
				pmgState('done');
			}
		});
		pmg.box.appendChild(pmg.frame);
		pmgHost().appendChild(pmg.box);
		if (!pmg.cspWatch) {   // once per page (the box lives as long as the page)
			pmg.cspWatch = true;
			window.addEventListener('securitypolicyviolation', onCspViolation);
		}
		return pmg.box;
	}

	/*
	 * 1.1.4: the web client's Content Security Policy may forbid PMG in a frame (Zimbra 10.1.23 Modern:
	 * zimbraReverseProxyModernCSP=enforce, default frame-src 'self'). The browser then reports a violation for the
	 * PMG address; the policy is fixed for the page, so no further frame attempts are made until the page is
	 * reloaded, and the page offers the quarantine in a new tab instead. A frame that neither loads nor reports a
	 * violation within LOAD_TIMEOUT_MS gets the same offer (with a retry).
	 * The new tab cannot simply open the SSO address: PMG accepts its one-time codes only inside a frame
	 * (Sec-Fetch-Dest: iframe, so that a code passed on as a link signs nobody in). It opens the extension's tab page
	 * instead (TabPage.java, tab.js), outside the Modern client, which gets a fresh code itself and frames PMG. The
	 * blocked frame's code is never reused: the browser blocked it before sending it, and it expires unused.
	 */
	function originOf(u) { var m = /^(https?:\/\/[^\/?#]+)/i.exec(String(u || '')); return m ? m[1].toLowerCase() : ''; }
	function hostOf(o) { return String(o || '').replace(/^https?:\/\//i, '').replace(/:\d+$/, ''); }
	function onCspViolation(e) {
		var a = pmg.attempt;
		// report-only: nothing blocked; an event made by a script (isTrusted false) proves nothing
		if (!a || pmg.blocked || !e || e.isTrusted === false || (e.disposition && e.disposition !== 'enforce')) { return; }
		var dir = String(e.effectiveDirective || e.violatedDirective || '').split(' ')[0];
		if (dir !== 'frame-src' && dir !== 'child-src' && dir !== 'default-src') { return; }
		var bo = originOf(e.blockedURI);
		if (!bo || hostOf(bo) !== a.host) { return; }   // not about our PMG
		if (pmg.step !== 'load' && !(pmg.step === 'done' && Date.now() - a.at < LOAD_TIMEOUT_MS)) { return; }
		pmg.blocked = true;
		clearTimeout(pmg.timer);
		pmg.loadedAt = 0;   // nothing to keep signed in
		keepEnd(); pmg.keepStopped = true;
		try { pmg.frame.src = 'about:blank'; } catch (err) { /* keep going */ }
		pmgState('blocked', t('frameBlocked'));
	}
	// the SSO answer as the quarantine address (language and theme added), or '' (then an error text for r)
	function ssoTarget(r, dark) {
		var url = r && r.data && r.data.url;
		if (!r || r.status !== 200 || !url || !SSO_URL_RE.test(url)) { return ''; }
		var loc = pmgLocale();
		if (/^[a-z]{2,3}(_[A-Z]{2,3})?$/.test(loc)) { url += '&l=' + loc; }
		return url + '&t=' + (dark ? 'proxmox-dark' : 'crisp');
	}
	function ssoError(r) {
		var st = r && r.status;
		var key = st === 401 ? 'errSession' : st === 403 && r.data && r.data.error === 'domain' ? 'errDomain'
			: st === 403 ? 'errDenied' : st === 429 ? 'errRate' : st === 502 ? 'errPmg' : 'errGeneric';
		return t(key) + (st ? ' (' + st + ')' : '');
	}
	// "Open quarantine in a new tab": the extension's tab page with the PMG language and theme. No code and no token
	// leave this page: a random one-time hand-off (128 bits) goes to localStorage and in the address fragment; the
	// page takes it out at once and runs only when both match and it is fresh (other sites cannot start it).
	function openInTab() {
		var q = [], loc = pmgLocale(), n = '', b, i;
		try {
			b = new Uint8Array(16);
			window.crypto.getRandomValues(b);
			for (i = 0; i < b.length; i++) { n += (b[i] < 16 ? '0' : '') + b[i].toString(16); }
			window.localStorage.setItem(TAB_HANDOFF_KEY, JSON.stringify({ n: n, ts: Date.now() }));
		} catch (e) { n = ''; }   // the page then asks to open it again from the tab
		if (/^[a-z]{2,3}(_[A-Z]{2,3})?$/.test(loc)) { q.push('l=' + loc); }
		q.push('t=' + (isDark() ? 'proxmox-dark' : 'crisp'));
		window.open(TAB_PAGE + '?' + q.join('&') + (n ? '#' + n : ''), '_blank', 'noopener,noreferrer');
	}

	// Out of sight but laid out at a normal size: PMG's GUI (ExtJS) does not load its lists while display:none.
	// inert while parked: the unseen PMG page can take no keyboard focus, clicks or screen-reader attention.
	function parkBox(box) {
		box.inert = true;
		box.setAttribute('aria-hidden', 'true');
		box.style.visibility = 'hidden';
		box.style.left = '-20000px'; box.style.top = '0px';
		box.style.width = Math.max(window.innerWidth - 200, 900) + 'px';
		box.style.height = Math.max(window.innerHeight - 160, 600) + 'px';
	}
	// The PMG page has loaded: remember how much quarantined mail there was, to tell later whether new mail came in.
	function takeBaseline() {
		var since = pmg.loadedAt - FRESH_WINDOW_S;
		pmg.baseSince = since; pmg.base = null;
		api({ action: 'count', since: since }).then(function (r) {
			if (pmg.baseSince === since && r.status === 200 && r.data && typeof r.data.count === 'number') { pmg.base = r.data.count; }
		});
	}
	function pmgConnect() {
		if (pmg.blocked) { pmgState('blocked', t('frameBlocked')); return; }   // the page's policy does not change: no frame attempt
		if (pmg.busy) { return; }
		pmg.busy = true;
		pmgBox();
		pmgState('auth');
		api({ action: 'sso' }).then(function (r) {
			pmg.busy = false;
			if (pmg.signedOut) { return; }   // the page is being left / signed out meanwhile: no new PMG sign-in
			var dark = isDark(), url = ssoTarget(r, dark);
			if (!url) {
				pmgState('error', ssoError(r));
				keepFailed(r.status);
				return;
			}
			pmg.theme = dark;
			var o = originOf(url);
			pmg.attempt = { url: url, origin: o, host: hostOf(o), at: Date.now() };
			pmgState('load');
			clearTimeout(pmg.timer);
			pmg.timer = setTimeout(function () {
				if (pmg.step === 'load') {
					pmgState('error', t('frameTimeout'), true);
					keepFailed(0);
				}
			}, LOAD_TIMEOUT_MS);
			pmg.frame.src = url;
		});
	}

	/*
	 * Keep the PMG sign-in valid without the user noticing. PMG's login ticket lasts 2 hours and the PMG page renews it
	 * every 15 minutes, but only while its timers run: after the computer slept or the browser froze the tab, or when a
	 * renewal failed (network drop, PMG restart), PMG falls back to its login window. PMG is another origin, so its
	 * state cannot be read from here; instead sign in again (one SSO, the same as the Reload button):
	 * - after this page's own timer was stopped for KEEP_GAP_MS (the computer slept or the tab was frozen);
	 * - when the network comes back after being down for at least KEEP_OFFLINE_MS (a tab being looked at only after
	 *   KEEP_OFFLINE_SHOWN_MS; after a shorter outage it signs in the next time the tab is opened);
	 * - in the background every KEEP_REFRESH_MS while the tab is not shown (also covers failed renewals).
	 * Bounded: not within KEEP_RECENT_MS of a successful load, one series at a time, a random delay of up to
	 * KEEP_JITTER_MS (several Zimbra tabs share the account's SSO limit), at most KEEP_RETRIES retries (a 429 waits out
	 * the server's one-minute window), the next background try only KEEP_REFRESH_MS after the last one, and none at all
	 * after 401 / 403 until a sign-in succeeds (e.g. the user's Reload).
	 */
	var KEEP_TICK_MS = 60000, KEEP_GAP_MS = 30 * 60000, KEEP_OFFLINE_MS = 60000, KEEP_OFFLINE_SHOWN_MS = 15 * 60000;
	var KEEP_REFRESH_MS = 60 * 60000, KEEP_RECENT_MS = 5 * 60000, KEEP_JITTER_MS = 15000;
	var KEEP_RETRY_MS = 30000, KEEP_RATE_RETRY_MS = 65000, KEEP_RETRIES = 5;
	function pmgRenew(hiddenOnly) {
		var now = Date.now();
		if (!pmg.loadedAt || pmg.signedOut || pmg.blocked || pmg.keepStopped || pmg.keep || pmg.busy || pmg.step === 'load' || pmg.step === 'auth'
			|| now - pmg.loadedAt * 1000 < KEEP_RECENT_MS) { return; }   // not loaded, refused before, running, or just loaded
		if (hiddenOnly && pmg.shown) { pmg.keepWanted = true; return; }   // done the next time the tab is opened
		pmg.keep = true; pmg.keepHiddenOnly = hiddenOnly; pmg.keepTries = 0; pmg.keepLastTry = now;
		// the tab in front signs in at once (only one tab can be in front); the others after a random delay
		var front = pmg.shown && (!document.visibilityState || document.visibilityState === 'visible');
		keepLater(front ? 0 : Math.floor(Math.random() * KEEP_JITTER_MS));
	}
	function keepLater(ms) {
		clearTimeout(pmg.keepTimer);
		pmg.keepTimer = setTimeout(function () {
			if (!pmg.keep || pmg.signedOut || pmg.busy || pmg.step === 'load') { return; }
			// the user opened the tab meanwhile and is reading it: sign in the next time it is opened
			if (pmg.keepHiddenOnly && pmg.shown && pmg.step === 'done') { keepEnd(); pmg.keepWanted = true; return; }
			pmgConnect();
		}, ms);
	}
	// a sign-in failed (status 0 = no answer or a load timeout): retry within a series, stop for good on 401 / 403
	function keepFailed(status) {
		if (status === 401 || status === 403) { pmg.keepStopped = true; }
		if (!pmg.keep || pmg.keepStopped || pmg.keepTries >= KEEP_RETRIES) { keepEnd(); return; }
		pmg.keepTries++;
		keepLater(status === 429 ? KEEP_RATE_RETRY_MS : KEEP_RETRY_MS);
	}
	function keepEnd() { clearTimeout(pmg.keepTimer); pmg.keep = false; }
	function initKeepAlive() {
		var last = Date.now(), offAt = 0;
		setInterval(function () {
			var now = Date.now(), gap = now - last;
			last = now;
			if (gap < 0) {   // the clock was set back: count again from here
				if (pmg.loadedAt) { pmg.loadedAt = Math.floor(now / 1000); }
				pmg.keepLastTry = Math.min(pmg.keepLastTry, now);
				return;
			}
			if (gap >= KEEP_GAP_MS) { pmgRenew(false); }   // also when the tab is shown: PMG may be at its login window
			else if (!pmg.shown && pmg.loadedAt && now - Math.max(pmg.loadedAt * 1000, pmg.keepLastTry) >= KEEP_REFRESH_MS) { pmgRenew(true); }
		}, KEEP_TICK_MS);
		window.addEventListener('offline', function () { offAt = Date.now(); });
		window.addEventListener('online', function () {
			var down = offAt ? Date.now() - offAt : 0;
			offAt = 0;
			if (down >= KEEP_OFFLINE_MS) { pmgRenew(down < KEEP_OFFLINE_SHOWN_MS); }
		});
	}

	function QuarantinePage() {
		var stageRef = useRef(null);
		var s1 = useState(0), setTick = s1[1];
		useEffect(function () {
			var pending = badge.count > badge.atLoad;   // the tab's count went up after the page loaded
			markSeen();
			var rerender = function () { setTick(function (n) { return n + 1; }); };
			pmg.listeners.push(rerender);
			pmg.shown = true;
			var box = pmgBox();   // first: when the page went with the old container this starts again from "idle"
			if (pmg.step === 'idle' || pmg.step === 'error' || pmg.step === 'blocked' || pmg.keepWanted || (pmg.step === 'done' && pmg.theme !== isDark())) {
				pmg.keepWanted = false;
				pmgConnect();
			} else if (pmg.step === 'done' && pmg.loadedAt) {
				// The page was loaded earlier and does not refresh its list by itself (another origin: no way to refresh
				// it from here). Mail quarantined since then - the tab's count went up, or more than when it loaded: sign in again.
				if (pending) {
					pmgConnect();
				} else if (typeof pmg.base === 'number') {
					var since = pmg.baseSince, base = pmg.base;
					api({ action: 'count', since: since }).then(function (r) {
						if (r.status === 200 && r.data && r.data.count > base && pmg.baseSince === since && pmg.step === 'done' && !pmg.busy) { pmgConnect(); }
					});
				}
			}
			// keep the iframe exactly over the tab's area
			var place = function () {
				var st = stageRef.current;
				if (!st) { return; }
				var r = st.getBoundingClientRect(), o = box.parentNode === document.body ? null : box.parentNode.getBoundingClientRect();
				// "fixed" counts from the container (contain: strict), not from the window
				box.style.left = r.left - (o ? o.left : 0) + 'px'; box.style.top = r.top - (o ? o.top : 0) + 'px';
				box.style.width = r.width + 'px'; box.style.height = r.height + 'px';
				var shown = pmg.step === 'done';
				box.style.visibility = shown ? 'visible' : 'hidden';
				box.inert = !shown;
				if (shown) { box.removeAttribute('aria-hidden'); } else { box.setAttribute('aria-hidden', 'true'); }
			};
			place();
			var iv = setInterval(place, 400);   // the client's layout can move without a resize event
			window.addEventListener('resize', place);
			var ro = ResizeObserver && stageRef.current ? new ResizeObserver(place) : null;
			if (ro) { ro.observe(stageRef.current); }
			pmg.listeners.push(place);
			// PMG keeps its theme in its own cookie: sign in again when the user switches light / dark
			var off = onThemeChange(function () { setTimeout(function () { if (pmg.step === 'done' && isDark() !== pmg.theme) { pmgConnect(); } }, 60); });
			return function () {
				off(); clearInterval(iv); window.removeEventListener('resize', place);
				if (ro) { ro.disconnect(); }
				pmg.listeners = pmg.listeners.filter(function (f) { return f !== rerender && f !== place; });
				pmg.shown = false;
				parkBox(box);   // out of sight, not removed: it stays signed in
			};
		}, []);
		var step = pmg.step === 'idle' ? 'auth' : pmg.step, err = pmg.err, failed = step === 'error' || step === 'blocked';
		var overlay = h('div', { class: 'jtzbrpmg-overlay' + (step === 'done' ? ' jtzbrpmg-hidden' : '') + (failed ? ' jtzbrpmg-failed' : '') },
			failed ? null : h('div', { class: 'jtzbrpmg-spinner', 'aria-hidden': 'true' }),
			step === 'blocked' ? null : h('ul', { class: 'jtzbrpmg-steps' },
				h('li', { class: step === 'auth' ? 'jtzbrpmg-active' : (step === 'load' || step === 'done') ? 'jtzbrpmg-done' : '' }, t('stepAuth')),
				h('li', { class: step === 'load' ? 'jtzbrpmg-active' : step === 'done' ? 'jtzbrpmg-done' : '' }, t('stepLoad'))),
			err ? h('div', { class: 'jtzbrpmg-err', role: 'alert' }, err) : null,
			failed && pmg.offerTab ? h('button', { type: 'button', class: 'jtzbrpmg-btn jtzbrpmg-newtab', onClick: openInTab },
				h('span', { class: 'jtzbrpmg-ico jtzbrpmg-ico-newtab', 'aria-hidden': 'true' }), t('openNewTab')) : null,
			step === 'error' ? h('button', { type: 'button', class: 'jtzbrpmg-btn' + (pmg.offerTab ? ' jtzbrpmg-btn2' : ''), onClick: pmgConnect }, t('retry')) : null,
			failed && pmg.offerTab ? h('div', { class: 'jtzbrpmg-hint' }, t('frameAdminHint') + ' ',
				h('a', { href: SOURCE_URL.replace('/tree/', '/blob/') + '/' + (CSP_HELP[lang()] || CSP_HELP.en), target: '_blank', rel: 'noopener noreferrer' }, t('frameAdminLink'))) : null);
		return h('div', { class: 'jtzbrpmg-page' },
			h('div', { class: 'jtzbrpmg-toolbar' },
				h('button', { type: 'button', class: 'jtzbrpmg-tbtn', onClick: pmgConnect, title: t('reloadTooltip') }, h('span', { class: 'jtzbrpmg-ico jtzbrpmg-ico-reload', 'aria-hidden': 'true' }), t('reload')),
				h('span', { class: 'jtzbrpmg-fill' }),
				h('span', { class: 'jtzbrpmg-ver', title: 'jt-zbr-pmg ' + VERSION }, 'v' + VERSION),
				h('a', { class: 'jtzbrpmg-tbtn', href: SOURCE_URL, target: '_blank', rel: 'noopener', title: t('sourceTooltip') }, h('span', { class: 'jtzbrpmg-ico jtzbrpmg-ico-project', 'aria-hidden': 'true' }), t('projectSite'))),
			h('div', { class: 'jtzbrpmg-stage', ref: stageRef }, overlay));
	}

	function Routes() {
		var slugs = useSlugs();
		return [h(QuarantineRoute, { path: '/' + (slugs.email || 'email') + '/' + ROUTE })];
	}
	// the route item keeps `path` on itself (the router reads it); the page below it runs under the error boundary
	function QuarantineRoute(props) {
		return Boundary ? h(Boundary, { name: 'quarantine page' }, h(QuarantinePage, props)) : h(QuarantinePage, props);
	}

	/* ---- verdict bar above the message body ------------------------------------------------------------------- */
	/* One line (wraps only when narrow): PMG · [verdict] [SPF] [subject tags] [list status] [Source] .... [Verdict n]
	   [Trust] [Block] [Block domain]. The verdict / SPF tags open a small popover with the details (Esc or a click
	   outside closes it); "Source" opens the delivery path; "Verdict [n]" toggles the table of rules. Text only. */
	function VerdictBar(props) {
		var msg = props.emailData || {};
		var id = msg.id;
		var s1 = useState(null), hdrs = s1[0], setHdrs = s1[1];
		var s2 = useState(false), open = s2[0], setOpen = s2[1];
		var s3 = useState(null), status = s3[0], setStatus = s3[1];
		var s4 = useState(undefined), path = s4[0], setPath = s4[1];   // undefined: closed; null: loading; false: error
		var s5 = useState(null), pop = s5[0], setPop = s5[1];            // null | 'verdict' | 'spf'
		var popRef = useRef(null);
		var who = senderOf(msg);
		useEffect(function () {
			var alive = true;
			setStatus(null);
			if (!who) { return function () { alive = false; }; }
			var look = function (fresh) { listStatus(who, fresh).then(function (x) { if (alive) { setStatus(x); } }); };
			var onChange = function () { look(true); };
			statusListeners.push(onChange);
			look(false);
			return function () { alive = false; statusListeners = statusListeners.filter(function (f) { return f !== onChange; }); };
		}, [who]);
		useEffect(function () {
			var alive = true;
			setHdrs(null); setOpen(false); setPath(undefined); setPop(null);
			if (id && !/^-/.test(String(id))) { pmgHeaders(id).then(function (x) { if (alive) { setHdrs(x); } }); }
			return function () { alive = false; };
		}, [id]);
		useEffect(function () {   // popover: Esc / click outside closes it; the focus goes into it
			if (!pop) { return undefined; }
			var onKey = function (e) { if (e.key === 'Escape') { e.stopPropagation(); setPop(null); } };
			var onDown = function (e) {
				var el = popRef.current;
				if (el && !el.contains(e.target) && !(e.target.closest && e.target.closest('[data-jtzbrpmgpop]'))) { setPop(null); }
			};
			document.addEventListener('keydown', onKey, true);
			document.addEventListener('mousedown', onDown, true);
			if (popRef.current && popRef.current.focus) { popRef.current.focus(); }
			return function () { document.removeEventListener('keydown', onKey, true); document.removeEventListener('mousedown', onDown, true); };
		}, [pop]);
		var spam = hdrs && hdrs.via ? parseSpamLevel(hdrs.spam) : null;
		if (!spam) { return null; }   // not processed by PMG (internal or sent mail), or the headers were not written by PMG
		var spf = parseSpf(hdrs.spf);
		var lv = hdrs.levels || spamLevels(null);
		var level = scoreLevel(spam.score, lv);
		var help = scoreHelp(lv);
		var levelText = t(level === 'bad' ? 'levelSpam' : level === 'warn' ? 'levelSuspect' : 'levelClean');
		var spfSev = !spf ? '' : spf.result === 'pass' ? 'ok' : (spf.result === 'fail' || spf.result === 'softfail') ? 'bad' : 'neutral';
		function popover(which) {
			var lines = which === 'verdict'
				? [[levelText, 'head'], [t('popScore', [spam.score])], [help]]
				: [['SPF ' + spf.result, 'head'], [t('spfHelp')], [spf.ip ? t('serverLabel') + (spf.helo || '?') + ' (' + spf.ip + ')' : ''],
					[t('popSpfRaw'), 'label'], [String(hdrs.spf || '').replace(/\s+/g, ' ').slice(0, 500), 'mono']];
			return h('div', { class: 'jtzbrpmg-v-pop', role: 'dialog', tabIndex: -1, ref: popRef },
				h('button', { type: 'button', class: 'jtzbrpmg-v-popclose', title: t('btnClose'), 'aria-label': t('btnClose'), onClick: function () { setPop(null); } }, '×'),
				lines.filter(function (l) { return l[0]; }).map(function (l, i) {
					return h('div', { key: i, class: 'jtzbrpmg-v-popline' + (l[1] ? ' jtzbrpmg-v-pop' + l[1] : '') }, String(l[0]));
				}));
		}
		function tag(which, sev, title, content) {
			return h('span', { class: 'jtzbrpmg-v-tagwrap' },
				h('button', { type: 'button', class: 'jtzbrpmg-v-chip jtzbrpmg-v-tag jtzbrpmg-' + sev, title: title, 'data-jtzbrpmgpop': which,
					'aria-haspopup': 'dialog', 'aria-expanded': pop === which ? 'true' : 'false',
					onClick: function () { setPop(pop === which ? null : which); } }, content),
				pop === which ? popover(which) : null);
		}
		var chips = [tag('verdict', level, help, [h('b', { key: 'l' }, levelText),
			level !== 'ok' ? h('span', { key: 's', class: 'jtzbrpmg-v-score' }, t('chipScore', [fmtScore(spam.score)])) : null])];
		if (spf) { chips.push(tag('spf', spfSev, t('spfHelp'), ['SPF ', h('b', null, spf.result)])); }
		SUBJECT_TAGS.forEach(function (tg) {
			if (tg.key === 'tagSpam' && level === 'bad') { return; }
			if (tg.re.test(msg.subject || '')) { chips.push(h('span', { class: 'jtzbrpmg-v-chip jtzbrpmg-' + tg.sev }, t(tg.key))); }
		});
		var sender = senderOf(msg);
		var dom = sender ? domainPattern(sender) : '';
		var st = status || {};
		if (st.sender === 'welcome') { chips.push(h('span', { class: 'jtzbrpmg-v-chip jtzbrpmg-ok' }, h('b', null, t('statusTrusted')))); }
		if (st.sender === 'block') { chips.push(h('span', { class: 'jtzbrpmg-v-chip jtzbrpmg-bad' }, h('b', null, t('statusBlocked')))); }
		if (st.domain === 'welcome') { chips.push(h('span', { class: 'jtzbrpmg-v-chip jtzbrpmg-ok' }, h('b', null, t('statusDomainTrusted')))); }
		if (st.domain === 'block') { chips.push(h('span', { class: 'jtzbrpmg-v-chip jtzbrpmg-bad' }, h('b', null, t('statusDomainBlocked')))); }
		// "Sent from": the delivery path (its window starts with the sending server)
		chips.push(h('button', { type: 'button', class: 'jtzbrpmg-v-btn jtzbrpmg-v-src', title: t('serverHelp') + '. ' + t('pathOpen'), 'aria-label': t('btnSource'),
			onClick: function () {
				setPath(null);
				receivedHeaders(id).then(function (list) { setPath(parseReceived(list)); }, function () { setPath(false); });
			} }, h('span', { class: 'jtzbrpmg-ico jtzbrpmg-ico-path', 'aria-hidden': 'true' }), h('span', { class: 'jtzbrpmg-v-btntext' }, t('btnSource'))));
		// each button turns into its opposite when the address is already on that list
		function btn(cls, icon, on, onVerb, onShort, onLong, offVerb, offShort, offLong, target) {
			var tip = t(on ? onLong : offLong) + ': ' + target;
			return h('button', { type: 'button', class: 'jtzbrpmg-v-btn ' + cls, title: tip, 'aria-label': tip,
				onClick: function () { listAction(on ? onVerb : offVerb, [target], sender); } },
				h('span', { class: 'jtzbrpmg-ico jtzbrpmg-ico-' + icon, 'aria-hidden': 'true' }), h('span', { class: 'jtzbrpmg-v-btntext' }, t(on ? onShort : offShort)));
		}
		var rulesTip = spam.rules.length ? t('detailsCount', [spam.rules.length]) : '';
		var toggle = spam.rules.length ? h('button', { type: 'button', class: 'jtzbrpmg-v-btn jtzbrpmg-v-toggle', 'aria-expanded': open ? 'true' : 'false',
			title: rulesTip, onClick: function () { setOpen(!open); } },
			h('span', { class: 'jtzbrpmg-ico jtzbrpmg-ico-' + (open ? 'collapse' : 'expand'), 'aria-hidden': 'true' }),
			h('span', { class: 'jtzbrpmg-v-btntext' }, t('btnRules')), h('span', { class: 'jtzbrpmg-v-count' }, String(spam.rules.length))) : null;
		var actions = h('span', { class: 'jtzbrpmg-v-actions' }, toggle,
			sender ? btn('jtzbrpmg-v-btn-ok', 'trust', st.sender === 'welcome', 'unwelcome', 'btnUntrust', 'untrustSender', 'welcome', 'btnTrust', 'trustSender', sender) : null,
			sender ? btn('jtzbrpmg-v-btn-bad', 'block', st.sender === 'block', 'unblock', 'btnUnblock', 'unblockSender', 'block', 'btnBlock', 'blockSender', sender) : null,
			sender ? btn('jtzbrpmg-v-btn-bad', 'blockdomain', st.domain === 'block', 'unblock', 'btnUnblockDomain', 'unblockDomain', 'block', 'btnBlockDomain', 'blockDomain', dom) : null);
		return h('div', { class: 'jtzbrpmg-v jtzbrpmg-v-' + level + (open ? ' jtzbrpmg-v-open' : '') },
			h('div', { class: 'jtzbrpmg-v-row' }, h('span', { class: 'jtzbrpmg-v-brand' }, h('span', { class: 'jtzbrpmg-tabicon' }), t('verdictTitle')), chips, actions),
			open ? h('table', { class: 'jtzbrpmg-v-rules' },
				h('thead', null, h('tr', null, h('th', null, t('rule')), h('th', { class: 'jtzbrpmg-v-pts' }, t('points')), h('th', null, t('ruleDesc')))),
				h('tbody', null, spam.rules.map(function (r) {
					return h('tr', { key: r.name },
						h('td', { class: 'jtzbrpmg-mono' }, r.name),
						h('td', { class: 'jtzbrpmg-v-pts ' + (r.score >= 1 ? 'jtzbrpmg-v-pos' : r.score < 0 ? 'jtzbrpmg-v-neg' : '') }, (r.score > 0 ? '+' : '') + r.score),
						h('td', null, r.desc));
				}))) : null,
			path !== undefined ? h(PathDialog, { hops: path, spf: spf, onClose: function () { setPath(undefined); } }) : null);
	}

	/* ---- trust / block in the message "more" menu ----------------------------------------------------------- */
	// Four plain items with the PMG icon. A nested submenu ends up behind the main menu when the menu is long.
	function MoreMenu(props) {
		var sender = senderOf(props.emailData);
		if (!sender || !zc.ActionMenuItem) { return null; }
		var Item = zc.ActionMenuItem;
		var icon = function () { return h('span', { class: 'jtzbrpmg-tabicon', 'aria-hidden': 'true' }); };
		var items = [
			h(Item, { icon: icon(), onClick: function () { listAction('welcome', [sender]); } }, t('trustSender')),
			h(Item, { icon: icon(), onClick: function () { listAction('welcome', [domainPattern(sender)], sender); } }, t('trustDomain')),
			h(Item, { icon: icon(), onClick: function () { listAction('block', [sender]); } }, t('blockSender')),
			h(Item, { icon: icon(), onClick: function () { listAction('block', [domainPattern(sender)], sender); } }, t('blockDomain'))
		];
		return zc.ActionMenuGroup ? h(zc.ActionMenuGroup, null, items) : items;
	}

	// PMG sign-out (logout URL from the extension): a beacon, and the quarantine frame loads the sign-out page
	var infoNow = null;
	function pmgSignOut() {
		var url = infoNow && infoNow.logout;
		if (!url) { return; }
		try { if (navigator.sendBeacon) { navigator.sendBeacon(url); } } catch (e) { /* the frame below does it */ }
		try {   // and the quarantine frame posts to the sign-out page (PMG accepts POST only there)
			if (pmg.frame) {
				pmg.frame.name = pmg.frame.name || 'jtzbrpmg-frame';
				var form = document.createElement('form');
				form.method = 'POST'; form.action = url; form.target = pmg.frame.name; form.style.display = 'none';
				document.body.appendChild(form);
				form.submit();
				pmg.loadedAt = 0; pmg.step = 'idle'; pmg.signedOut = true; keepEnd();
			}
		} catch (e) { /* page is going */ }
	}

	/* ---- styles ------------------------------------------------------------------------------------------------- */
	var CSS = __CSS__;

	// A Content Security Policy without 'unsafe-inline' for styles makes the browser refuse an inline <style> (its
	// .sheet stays null), and the shared styles.set copy can be replaced by another zimlet. A constructable stylesheet
	// is not an inline style, so in that case (only then: otherwise the cascade stays as before) the same CSS is adopted
	// by the document. The sheet is made with the page's own CSSStyleSheet (a sheet from another frame is refused).
	function adoptCss(st) {
		try {
			if ((st && st.sheet && st.sheet.cssRules && st.sheet.cssRules.length) || window.__jtzbrpmgSheet) { return; }
			if (typeof window.CSSStyleSheet !== 'function' || !document.adoptedStyleSheets) { return; }
			var sh = new window.CSSStyleSheet();
			sh.replaceSync(CSS);
			document.adoptedStyleSheets = document.adoptedStyleSheets.concat([sh]);
			window.__jtzbrpmgSheet = true;
		} catch (e) { /* no styles */ }
	}

	/* ---- registration ------------------------------------------------------------------------------------------- */
	// A slot component that throws renders nothing (null) instead of breaking the client's own view; logged once.
	// The component runs inside the wrapper's render, so its hooks are called in the same order as before.
	function guard(name, Comp) {
		var logged = false;
		return function (props) {
			try { return Comp(props); } catch (e) {
				if (!logged) { logged = true; try { console.warn('jt-zbr-pmg: ' + name + ' failed', e); } catch (x) { /* no console */ } }
				return null;
			}
		};
	}
	// The client calls every slot function directly inside its own Slot render (invokePlugin, NE 10.1.22), so the
	// hooks of all zimlets in one slot share the Slot's hook list, and an error thrown in a child component or an
	// effect is not caught by guard(). The verdict bar and the quarantine page (both draw data from mail headers or
	// PMG) are therefore drawn as components of their own under an error boundary: own hooks, and an error anywhere
	// below shows nothing instead of breaking the client. Without preact.Component: the plain guard() call as before.
	var Component = preact.Component;
	var Boundary = null;
	if (typeof Component === 'function') {
		Boundary = function (props) { Component.call(this, props); this.state = { failed: false }; };
		Boundary.prototype = Object.create(Component.prototype);
		Boundary.prototype.constructor = Boundary;
		Boundary.getDerivedStateFromError = function () { return { failed: true }; };
		Boundary.prototype.componentDidCatch = function (e) {
			try { console.warn('jt-zbr-pmg: ' + this.props.name + ' failed', e); } catch (x) { /* no console */ }
		};
		Boundary.prototype.render = function (p, s) { return s.failed ? null : p.children; };
	}
	function bounded(name, Comp) {
		// keyed by message: a failure hides the bar for that message only; the next message gets a fresh boundary
		return guard(name, function (props) {
			var id = props && props.emailData && props.emailData.id;
			return Boundary ? h(Boundary, { name: name, key: 'm' + String(id || '') }, h(Comp, props)) : Comp(props);
		});
	}
	// slot name -> the guarded component (the same object for register and any later unregister)
	var SLOTS = {
		'slot::email-tab-item': guard('slot::email-tab-item', TabItem),
		'slot::routes': guard('slot::routes', Routes),
		'slot::message-body-top': bounded('slot::message-body-top', VerdictBar),
		'slot::action-menu-mail-more': guard('slot::action-menu-mail-more', MoreMenu)
	};

	var exports = {};
	// for tools/zimlet_parse_test.js and tests/modern_zimlet_test.js (node): the header parsers on their own, the slots
	exports.__test = { parseReceived: parseReceived, viaPmg: viaPmg, pickInfo: pickInfo, parseSpamLevel: parseSpamLevel, once: once,
		spamLevels: spamLevels, scoreLevel: scoreLevel, fmtScore: fmtScore, guard: guard, slots: SLOTS, pmg: pmg,
		pmgConnect: pmgConnect, openInTab: openInTab, onCspViolation: onCspViolation, QuarantinePage: QuarantinePage };
	exports.init = function () {
		var plugins = context.plugins;
		// fail closed: without preact (h, hooks) or the plugin registry this client is not one we know; add nothing
		if (typeof h !== 'function' || typeof useState !== 'function' || typeof useEffect !== 'function' || typeof useRef !== 'function'
			|| !plugins || typeof plugins.register !== 'function') {
			try { console.warn('jt-zbr-pmg: Modern client API not found, PMG parts not loaded'); } catch (e) { /* no console */ }
			return;
		}
		// all or nothing: if one registration throws, the ones before it are taken back (same objects) and nothing
		// else starts (no tab without its route, no PMG preload)
		var done = [];
		try {
			for (var name in SLOTS) {
				if (Object.prototype.hasOwnProperty.call(SLOTS, name)) { plugins.register(name, SLOTS[name]); done.push(name); }
			}
		} catch (e) {
			done.forEach(function (n) {
				try { if (typeof plugins.unregister === 'function') { plugins.unregister(n, SLOTS[n]); } } catch (x) { /* keep going */ }
			});
			try { console.warn('jt-zbr-pmg: registration failed, PMG parts not loaded', e); } catch (x) { /* no console */ }
			return;
		}
		info().then(function (x) { infoNow = x; });
		// everything after the registration in its own try: one failing step (e.g. no MutationObserver) must not skip
		// the styles, the preload or the PMG sign-out below
		try {
			applyThemeClass();
			onThemeChange(function () { setTimeout(applyThemeClass, 50); });
		} catch (e) { /* no theme following: the light styles stay */ }
		// Styles in both places. context.styles.set puts the CSS unscoped into the page's <head>, and it does reach
		// <body> too (checked on NE 10.1.22), but it is not ours alone: every server zimlet is loaded in one consolidated
		// bundle ("serverConsolidatedZimlets") that shares one <style id="zimlet-style-serverConsolidatedZimlets">, and
		// each set() replaces its text, so another zimlet's CSS can wipe ours. Hence our own <style> as well (added once).
		try { if (context.styles && typeof context.styles.set === 'function') { context.styles.set(CSS); } } catch (e) { /* own <style> below */ }
		try {
			var st = document.getElementById('jtzbrpmg-css');
			if (!st) {
				st = document.createElement('style');
				st.id = 'jtzbrpmg-css';
				st.textContent = CSS;
				document.head.appendChild(st);
			}
			adoptCss(st);
		} catch (e) { /* styles.set copy only */ }
		setTimeout(function () { if (pmg.step === 'idle') { pmgConnect(); } }, PRELOAD_DELAY_MS);   // tab opens instantly later
		try { initKeepAlive(); } catch (e) { /* the Reload button still signs in again */ }
		// Signing out of Zimbra (the client then leaves the page), closing or reloading the tab: sign out of PMG too
		// (the PMG component expires its login cookie; a beacon still goes out while the page unloads).
		try {
			window.addEventListener('pagehide', function (ev) {
				if (!ev.persisted && pmg.loadedAt) { pmgSignOut(); }
			});
		} catch (e) { /* no sign-out on unload */ }
		setTimeout(refreshBadge, BADGE_FIRST_MS);
		setInterval(refreshBadge, BADGE_POLL_MS);
	};
	return exports;
});
