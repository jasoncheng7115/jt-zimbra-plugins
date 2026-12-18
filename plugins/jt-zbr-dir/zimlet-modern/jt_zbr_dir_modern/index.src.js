/*
 * jt-zbr-dir - Modern UI zimlet (Zimbra Modern web client): the user's own address-book passwords for Outlook and
 * Thunderbird. The same UI as the Classic zimlet (zimlet-classic/jt_zbr_dir/jt_zbr_dir_ui.js, put in below by
 * build.py) on the same server side: POST /service/extension/jt-zbr-dir with the Zimbra session, the CSRF token and
 * the X-JtZbrDir marker.
 *   - "Address book password" under Integrations (slot integrations-tab-item + route /integrations/jt-zbr-dir)
 * Languages: English, 繁體中文, 日本語 (the client's language); light / dark follows the client, also when it changes.
 *
 * Written by hand against the objects the Modern client hands to every zimlet (preact, its components) - no build
 * tool, no npm packages, no eval, no inline scripts, no innerHTML. Fails closed on an unknown client.
 * Source: https://github.com/jasoncheng7115/jt-zimbra-plugins (AGPL-3.0).
 */
/* global zimlet */
zimlet(function (context) {
	// (no 'use strict': the shared UI core below is written for Zimbra Classic's non-strict ES3 environment)
	// The Modern client runs zimlet code in a sandbox frame of the same origin: its document / location are not the
	// page the user sees. Everything below (and the core) works on the real page (the window that holds #zimbra-client).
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
	var document = window.document;
	context = context || {};
	var shims = context.shims || {};
	var preact = shims['preact'] || {};
	var hooks = shims['preact/hooks'] || {};
	var zc = shims['@zimbra-client/components'] || {};
	var zh = shims['@zimbra-client/hooks'] || {};
	var h = preact.createElement || preact.h;
	var useEffect = hooks.useEffect, useRef = hooks.useRef;

	var ENDPOINT = '/service/extension/jt-zbr-dir';
	var ROUTE = 'jt-zbr-dir';
	var TAB_SLOT = 'slot::integrations-tab-item';
	var VERSION = '__VERSION__';   // from ../VERSION at build time
	var API_TIMEOUT_MS = 30000;

	/* ---- the shared UI core (zimlet-classic/jt_zbr_dir/jt_zbr_dir_ui.js) ---------------------------------------- */
	__CORE__

	/* ---- language --------------------------------------------------------------------------------------------- */
	var STRINGS = __STRINGS__;   // {en: {...}, zh_TW: {...}, ja: {...}} from zimlet-classic/i18n
	function account() {
		try { return (context.getAccount && context.getAccount()) || {}; } catch (e) { return {}; }
	}
	// The language the Modern client shows: the account preference, else the page / browser language.
	function uiLocale() {
		var a = account();
		var pref = (a.prefs && a.prefs.zimbraPrefLocale) || a.zimbraPrefLocale || '';
		return String(pref || document.documentElement.lang || window.navigator.language || 'en');
	}
	function lang() {
		var l = uiLocale().replace('-', '_').toLowerCase();
		if (/^zh_(tw|hk|mo|hant)/.test(l)) { return 'zh_TW'; }
		if (/^ja/.test(l)) { return 'ja'; }
		return 'en';
	}
	// the raw text (the core fills in {0} ...)
	function raw(key) {
		var L = STRINGS[lang()] || {};
		return Object.prototype.hasOwnProperty.call(L, key) ? L[key]
			: Object.prototype.hasOwnProperty.call(STRINGS.en, key) ? STRINGS.en[key] : key;
	}

	/* ---- light / dark ----------------------------------------------------------------------------------------- */
	// The Modern client has three colour modes: dark (<html data-theme="dark">), light ("light") and "system" (no
	// attribute). For anything but an explicit dark / light, measure what is actually drawn: the client's --body-bg
	// colour, else the page background.
	function luminance(css) {
		var m = String(css || '').match(/rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([\d.]+))?\)/);
		if (!m || (m[4] !== undefined && parseFloat(m[4]) < 0.5)) { return -1; }
		return (0.2126 * m[1] + 0.7152 * m[2] + 0.0722 * m[3]) / 255;
	}
	function measuredDark() {
		var probe = document.createElement('div');
		probe.style.cssText = 'position:absolute;width:0;height:0;visibility:hidden;background:var(--body-bg)';
		document.body.appendChild(probe);
		var l = luminance(window.getComputedStyle(probe).backgroundColor);
		document.body.removeChild(probe);
		var els = [document.getElementById('zimbra-client'), document.body, document.documentElement];
		for (var i = 0; l < 0 && i < els.length; i++) { if (els[i]) { l = luminance(window.getComputedStyle(els[i]).backgroundColor); } }
		return l >= 0 && l < 0.5;
	}
	function isDark() {
		try {
			var v = document.documentElement.getAttribute('data-theme');
			if (v === 'dark') { return true; }
			if (v === 'light') { return false; }
			return measuredDark();
		} catch (e) { return false; }
	}
	function onThemeChange(cb) {
		var mo = null, mq = null;
		try {
			mo = new window.MutationObserver(cb);
			mo.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme', 'class', 'style'] });
		} catch (e) { mo = null; }
		try {
			mq = window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)');
			if (mq && mq.addEventListener) { mq.addEventListener('change', cb); }
		} catch (e) { mq = null; }
		return function () {
			try { if (mo) { mo.disconnect(); } } catch (e) { /* gone */ }
			try { if (mq && mq.removeEventListener) { mq.removeEventListener('change', cb); } } catch (e) { /* gone */ }
		};
	}

	/* ---- server calls ----------------------------------------------------------------------------------------- */
	// The current CSRF token: the Modern client renews it after sign-in and keeps it in localStorage ("csrfToken");
	// the value handed to the zimlet at start-up can be outdated.
	function csrf() {
		var v = null;
		try { v = window.localStorage.getItem('csrfToken'); } catch (e) { v = null; }
		return v || context.csrfToken || '';
	}
	// POST an action; cb(status, data). Identity = the Zimbra session cookie. Passwords only in the body; nothing logged.
	function api(body, cb) {
		var ac = null, tm = 0, done = false;
		var finish = function (status, data) {
			if (done) { return; }
			done = true;
			clearTimeout(tm);
			cb(status, data);
		};
		try { ac = typeof AbortController === 'function' ? new AbortController() : null; } catch (e) { ac = null; }
		tm = setTimeout(function () {
			try { if (ac) { ac.abort(); } } catch (e) { /* done */ }
			finish(0, null);
		}, API_TIMEOUT_MS);
		var payload = JSON.stringify(body || {});
		fetch(ENDPOINT, {
			signal: ac ? ac.signal : undefined,
			method: 'POST',
			credentials: 'same-origin',
			cache: 'no-store',
			headers: { 'Content-Type': 'application/json', 'X-Zimbra-Csrf-Token': csrf(), 'X-JtZbrDir': '1' },
			body: payload
		}).then(function (r) {
			return r.text().then(function (txt) {
				var data = null;
				try { data = JSON.parse(txt); } catch (e) { data = null; }
				finish(r.status, data);
			});
		}).then(null, function () { finish(0, null); });   // network error, abort, or a failed body read
		payload = '';
	}

	/* ---- the "Address book password" entry under Integrations --------------------------------------------------- */
	function useSlugs() {
		try { return (zh.useClientConfig && zh.useClientConfig({ slugs: 'routes.slugs' }).slugs) || {}; } catch (e) { return {}; }
	}
	function TabItem() {
		var slugs = useSlugs();
		var href = '/' + (slugs.integrations || 'integrations') + '/' + ROUTE;
		var label = [h('span', { class: 'jtzbrdir-tabicon', 'aria-hidden': 'true' }), raw('label')];
		if (!zc.MenuItem) {
			return h('a', { href: href, title: raw('panelTooltip'), class: 'jtzbrdir-tablink' }, label);
		}
		return h(zc.MenuItem, { responsive: true, href: href, title: raw('panelTooltip') }, label);
	}

	/* the page: a host element; the shared UI is mounted while the page is shown and unmounted (secrets dropped) after */
	function DirPage() {
		var ref = useRef(null);
		useEffect(function () {
			var ui = null, off = null;
			try {
				ui = new JtZbrDirUI({ t: raw, api: api, version: VERSION, dark: isDark() });
				if (ref.current) { ui.mount(ref.current); }
				off = onThemeChange(function () { setTimeout(function () { if (ui) { ui.setDark(isDark()); } }, 50); });
			} catch (e) {
				try { window.console.warn('jt-zbr-dir: page failed', e); } catch (x) { /* no console */ }
			}
			return function () {
				try { if (off) { off(); } } catch (e) { /* gone */ }
				try { if (ui) { ui.unmount(); } } catch (e) { /* gone */ }
				ui = null;
			};
		}, []);
		return h('div', { class: 'jtzbrdir-page' },
			h('h2', { class: 'jtzbrdir-title' }, raw('title')),
			h('div', { class: 'jtzbrdir-host', ref: ref }));
	}
	// the route item keeps `path` on itself (the router reads it); the page below it runs under the error boundary
	function DirRoute(props) {
		return Boundary ? h(Boundary, { name: 'page' }, h(DirPage, props)) : h(DirPage, props);
	}
	function Routes() {
		var slugs = useSlugs();
		return [h(DirRoute, { key: 'jt-zbr-dir', path: '/' + (slugs.integrations || 'integrations') + '/' + ROUTE })];
	}

	/* ---- styles ------------------------------------------------------------------------------------------------- */
	var CSS = __CSS__;

	// A Content Security Policy without 'unsafe-inline' for styles makes the browser refuse an inline <style> (its
	// .sheet stays null), and the shared styles.set copy can be replaced by another zimlet. A constructable stylesheet
	// is not an inline style, so in that case (only then) the same CSS is adopted by the document. The sheet is made
	// with the page's own CSSStyleSheet (a sheet from another frame is refused).
	function adoptCss(st) {
		try {
			if ((st && st.sheet && st.sheet.cssRules && st.sheet.cssRules.length) || window.__jtzbrdirSheet) { return; }
			if (typeof window.CSSStyleSheet !== 'function' || !document.adoptedStyleSheets) { return; }
			var sh = new window.CSSStyleSheet();
			sh.replaceSync(CSS);
			document.adoptedStyleSheets = document.adoptedStyleSheets.concat([sh]);
			window.__jtzbrdirSheet = true;
		} catch (e) { /* no styles */ }
	}

	/* ---- registration ------------------------------------------------------------------------------------------- */
	// A slot component that throws renders nothing (null) instead of breaking the client's own view; logged once.
	// The component runs inside the wrapper's render, so its hooks are called in the same order as before.
	function guard(name, Comp) {
		var logged = false;
		return function (props) {
			try { return Comp(props); } catch (e) {
				if (!logged) { logged = true; try { window.console.warn('jt-zbr-dir: ' + name + ' failed', e); } catch (x) { /* no console */ } }
				return null;
			}
		};
	}
	// The client calls every slot function directly inside its own Slot render (invokePlugin, NE 10.1.22): an error
	// in a child component or an effect is not caught by guard(). The page is therefore drawn as a component of its own
	// under an error boundary: an error anywhere below shows nothing instead of breaking the client.
	var Component = preact.Component;
	var Boundary = null;
	if (typeof Component === 'function') {
		Boundary = function (props) { Component.call(this, props); this.state = { failed: false }; };
		Boundary.prototype = Object.create(Component.prototype);
		Boundary.prototype.constructor = Boundary;
		Boundary.getDerivedStateFromError = function () { return { failed: true }; };
		Boundary.prototype.componentDidCatch = function (e) {
			try { window.console.warn('jt-zbr-dir: ' + this.props.name + ' failed', e); } catch (x) { /* no console */ }
		};
		Boundary.prototype.render = function (p, s) { return s.failed ? null : p.children; };
	}
	// slot name -> the guarded component (the same object for register and any later unregister)
	var SLOTS = {};
	SLOTS[TAB_SLOT] = guard(TAB_SLOT, TabItem);
	SLOTS['slot::routes'] = guard('slot::routes', Routes);

	var exports = {};
	// for tests/zimlet/modern_zimlet_test.js (node): the slots, the core, the texts
	exports.__test = { slots: SLOTS, JtZbrDirUI: JtZbrDirUI, lang: lang, raw: raw, isDark: isDark, api: api, DirPage: DirPage, Boundary: Boundary };
	exports.init = function () {
		var plugins = context.plugins;
		// fail closed: without preact (h, hooks) or the plugin registry this client is not one we know; add nothing
		if (typeof h !== 'function' || typeof useEffect !== 'function' || typeof useRef !== 'function'
			|| !plugins || typeof plugins.register !== 'function') {
			try { window.console.warn('jt-zbr-dir: Modern client API not found, address book page not loaded'); } catch (e) { /* no console */ }
			return;
		}
		// all or nothing: if one registration throws, the ones before it are taken back (no entry without its page)
		var done = [];
		try {
			for (var name in SLOTS) {
				if (Object.prototype.hasOwnProperty.call(SLOTS, name)) { plugins.register(name, SLOTS[name]); done.push(name); }
			}
		} catch (e) {
			done.forEach(function (n) {
				try { if (typeof plugins.unregister === 'function') { plugins.unregister(n, SLOTS[n]); } } catch (x) { /* keep going */ }
			});
			try { window.console.warn('jt-zbr-dir: registration failed, address book page not loaded', e); } catch (x) { /* no console */ }
			return;
		}
		// Styles in both places: context.styles.set (shared by all server zimlets, each set() replaces the text) and our
		// own <style> (added once), with a constructable stylesheet when a CSP refuses the inline one.
		try { if (context.styles && typeof context.styles.set === 'function') { context.styles.set(CSS); } } catch (e) { /* own <style> below */ }
		try {
			var st = document.getElementById('jtzbrdir-css');
			if (!st) {
				st = document.createElement('style');
				st.id = 'jtzbrdir-css';
				st.textContent = CSS;
				document.head.appendChild(st);
			}
			adoptCss(st);
		} catch (e) { /* styles.set copy only */ }
	};
	return exports;
});
