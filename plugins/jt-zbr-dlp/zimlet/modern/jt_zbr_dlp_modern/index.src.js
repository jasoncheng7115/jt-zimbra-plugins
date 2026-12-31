/*
 * jt-zbr-dlp - Modern web client (Network Edition): the tab "Outgoing mail approval" below Mail (slot email-tab-item + route). It is the same page as in the
 * Classic client (core/), put in below unchanged by build.py, on the same server side:
 * POST /service/extension/jt-zbr-dlp with the session, its CSRF token and a marker header.
 * Written by hand against the objects the client hands to every zimlet: no build tool, no eval, no innerHTML from outside.
 * A client that does not have them gets nothing registered.
 * Source: https://github.com/jasoncheng7115/jt-zimbra-plugins (AGPL-3.0).
 */
/* global zimlet */
zimlet(function (context) {
	// (no 'use strict': the shared code is written for the ES3 environment of the Classic client)
	// Zimlet code runs in a sandbox frame of the same origin: work on the page the user sees
	var window = (function () {
		var g = typeof globalThis !== 'undefined' ? globalThis : self, cands = [], i;
		try { cands.push(g.top); } catch (e) { /* cross-origin */ }
		try { cands.push(g.parent); } catch (e) { /* cross-origin */ }
		for (i = 0; i < cands.length; i++) {
			try { if (cands[i] && cands[i].document && cands[i].document.getElementById('zimbra-client')) { return cands[i]; } } catch (e) { /* skip */ }
		}
		return g;
	})();
	var document = window.document, navigator = window.navigator;
	context = context || {};
	var shims = context.shims || {}, preact = shims['preact'] || {}, hooks = shims['preact/hooks'] || {}, zc = shims['@zimbra-client/components'] || {}, zh = shims['@zimbra-client/hooks'] || {};
	/* version __VERSION__ */
	var h = preact.createElement || preact.h, useEffect = hooks.useEffect, useRef = hooks.useRef, useState = hooks.useState, Component = preact.Component;
	var URL_BASE = '/service/extension/jt-zbr-dlp', ROUTE = 'jt-zbr-dlp';

	/* ---- the page itself (core/) ---- */
	__CORE__

	/* ---- language ---- */
	var STRINGS = __STRINGS__;
	function account() {
		try { return (context.getAccount && context.getAccount()) || {}; } catch (e) { return {}; }
	}
	function locale() {
		var a = account();
		return String((a.prefs && a.prefs.zimbraPrefLocale) || a.zimbraPrefLocale || document.documentElement.lang || navigator.language || 'en').replace('-', '_');
	}
	function lang() {
		var l = locale().toLowerCase();
		return /^zh/.test(l) ? 'zh_TW' : /^ja/.test(l) ? 'ja' : 'en';
	}
	function t(key, values) {
		var s = STRINGS[lang()][key], k;
		if (s === undefined) { return key; }
		for (k in values || {}) { if (Object.prototype.hasOwnProperty.call(values, k)) { s = s.split('{' + k + '}').join(values[k]); } }
		return s;
	}

	/* ---- light / dark: <html data-theme>, without it what is really drawn ---- */
	function luminance(css) {
		var m = String(css || '').match(/rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([\d.]+))?\)/);
		return !m || (m[4] !== undefined && parseFloat(m[4]) < 0.5) ? -1 : (0.2126 * m[1] + 0.7152 * m[2] + 0.0722 * m[3]) / 255;
	}
	function isDark(el) {
		var v = document.documentElement.getAttribute('data-theme'), l;
		if (v === 'dark' || v === 'light') { return v === 'dark'; }
		for (; el && el.nodeType === 1; el = el.parentNode) {
			l = luminance(window.getComputedStyle(el).backgroundColor);
			if (l >= 0) { return l < 0.5; }
		}
		return false;
	}

	/* ---- server; the client renews the CSRF token after sign-in and keeps it in localStorage ---- */
	function csrf() {
		var v = null;
		try { v = window.localStorage.getItem('csrfToken'); } catch (e) { v = null; }
		return v || context.csrfToken || '';
	}
	function call(url, body, headers, done) {   // done(error status or 0, answer), once
		var over = false, timer, stop = typeof AbortController === 'function' ? new AbortController() : null, k,
			o = { method: body ? 'POST' : 'GET', credentials: 'same-origin', headers: {}, signal: stop ? stop.signal : undefined };
		function end(status, a) { if (!over) { over = true; window.clearTimeout(timer); done(status, a); } }
		if (body) {
			o.body = JSON.stringify(body);
			o.headers = { 'Content-Type': 'application/json', 'X-Zimbra-Csrf-Token': csrf() };
			for (k in headers) { if (Object.prototype.hasOwnProperty.call(headers, k)) { o.headers[k] = headers[k]; } }
		}
		timer = window.setTimeout(function () { end(500, null); if (stop) { stop.abort(); } }, 60000);
		fetch(url, o).then(function (r) {
			return r.text().then(function (x) {
				var a = null;
				try { a = JSON.parse(x); } catch (e) { a = null; }
				end(r.ok && a ? 0 : (r.ok ? 500 : r.status), a);
			});
		}).then(null, function () { end(500, null); });
	}
	/* ---- how many mails wait for this person: on the tab ---- */
	var waits = { n: 0, on: [] };
	function setWaits(n) { waits.n = n; waits.on.forEach(function (f) { f(n); }); }
	function askLater(seconds) {
		window.setTimeout(function () {
			call(URL_BASE, { action: 'count' }, { 'X-JtZbrDlp': '1' }, function (status, a) {
				if (status === 401 || status === 403) { return; }   // signed out: nothing more to ask
				if (!status && typeof a.count === 'number') { setWaits(a.count); }
				askLater(Math.max(60, Math.min(3600, !status && Number(a.next) || 600)));
			});
		}, seconds * 1000);
	}
	/* ---- one page while it is shown ---- */
	function Page(host) {
		var me = this, box;
		this.box = box = JtDlpUi.h('div', 'JtDlp JtDlp-modern', host);
		box.id = 'JtZbrDlpPage';
		JtDlpUi.h('h1', '', box, t('label'));
		JtDlpUi.h('p', '', box, t('intro'));
		this.root = JtDlpUi.h('div', '', box);
		this.fit();
		this.theme();
		if (window.ResizeObserver) { this.size = new window.ResizeObserver(function () { me.fit(); }); this.size.observe(box); }
		this.colours = new window.MutationObserver(function () { me.theme(); });
		this.colours.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme', 'class', 'style'] });
		this.page = new JtDlpUi.Page(this.root, {
			text: t,
			locale: locale(),
			post: function (body, done) { call(URL_BASE, body, { 'X-JtZbrDlp': '1' }, done); },
			count: setWaits,
			file: file
		});
	}
	/* an attachment: the server wants the CSRF token, so it cannot be a plain link */
	function file(body, name, done) {
		fetch(URL_BASE, { method: 'POST', credentials: 'same-origin', body: JSON.stringify(body), headers: { 'Content-Type': 'application/json', 'X-Zimbra-Csrf-Token': csrf(), 'X-JtZbrDlp': '1' } }).then(function (r) {
			if (!r.ok) { throw new Error('status ' + r.status); }
			return r.blob();
		}).then(function (b) {
			var a = document.createElement('a'), u = window.URL.createObjectURL(b);
			a.href = u;
			a.download = name;
			document.body.appendChild(a);
			a.click();
			document.body.removeChild(a);
			window.setTimeout(function () { window.URL.revokeObjectURL(u); }, 60000);
			done(true);
		}).then(null, function () { done(false); });
	}
	Page.prototype.fit = function () {
		var w = this.box.clientWidth, c = this.box.classList;
		if (!w) { return; }
		c.toggle('JtDlp-phone', w < 600);
		if (this.page) { this.page.resize(); }
	};
	Page.prototype.theme = function () { this.box.classList.toggle('JtDlp-dark', isDark(this.box.parentNode)); };
	Page.prototype.close = function () {
		this.gone = true;
		if (this.size) { this.size.disconnect(); }
		this.colours.disconnect();
		if (this.page) { this.page.close(); }
		if (this.box.parentNode) { this.box.parentNode.removeChild(this.box); }
	};

	function warn(what, e) { try { window.console.warn('jt-zbr-dlp: ' + what, e); } catch (x) { /* no console */ } }

	/* an error in here shows nothing instead of breaking the client */
	function Host() {
		var ref = useRef(null);
		useEffect(function () {
			var page = null;
			try { page = new Page(ref.current); } catch (e) { warn('page failed', e); }
			return function () { try { if (page) { page.close(); } } catch (e) { warn('page not closed', e); } };
		}, []);
		return h('div', { class: 'JtDlp-page', ref: ref });
	}
	function Safe(props) { Component.call(this, props); this.state = { failed: false }; }
	if (typeof Component === 'function') {
		Safe.prototype = Object.create(Component.prototype);
		Safe.prototype.constructor = Safe;
		Safe.getDerivedStateFromError = function () { return { failed: true }; };
		Safe.prototype.componentDidCatch = function (e) { warn('page failed', e); };
		Safe.prototype.render = function () { return this.state.failed ? null : h(this.props.tab ? Tab : Host, null); };
	}

	function useSlugs() {
		try { return (zh.useClientConfig && zh.useClientConfig({ slugs: 'routes.slugs' }).slugs) || {}; } catch (e) { return {}; }
	}
	/* where the client is served from: a plain path only, it goes into a link */
	function basePath() {
		var p = String(window.location.pathname || ''), i = p.indexOf('/' + ROUTE), base = i > 0 ? p.substring(0, p.lastIndexOf('/', i - 1)) : '';
		return /^(\/[A-Za-z0-9._-]+)*$/.test(base) ? base : '';
	}
	function Tab() {
		var s = useSlugs(), href = basePath() + '/' + (s.email || 'email') + '/' + ROUTE;
		var st = useState(waits.n), n = st[0], setN = st[1];
		var label = [h('span', { key: 'i', class: 'JtDlp-tabIcon', 'aria-hidden': 'true' }), t('label')];
		useEffect(function () {
			waits.on.push(setN);
			setN(waits.n);
			return function () { waits.on = waits.on.filter(function (f) { return f !== setN; }); };
		}, []);
		if (n > 0) { label.push(h('span', { key: 'n', class: 'JtDlp-badge', title: t('tabWaits', { n: n }) }, n > 99 ? '99+' : String(n))); }
		if (!zc.MenuItem) { return h('a', { href: href, title: t('tabTip'), class: 'JtDlp-tabLink' }, label); }
		return h(zc.MenuItem, { responsive: true, href: href, title: t('tabTip') }, label);
	}
	/* the client calls slot functions inside its own drawing, all zimlets share that place: each part is a component of its own */
	function guarded(fn) { return function () { try { return fn(); } catch (e) { warn('not shown', e); return null; } }; }
	var TabSlot = guarded(function () { return h(Safe, { tab: true }); });
	var Routes = guarded(function () { var s = useSlugs(); return [h(Safe, { key: ROUTE, path: '/' + (s.email || 'email') + '/' + ROUTE })]; });

	/* ---- styles: the text of context.styles is shared by all zimlets and can be replaced, so there is one of our own;
	   when the Content Security Policy refuses it, a style sheet object takes its place ---- */
	var CSS = __CSS__;
	function styles() {
		var st = document.getElementById('jtzbrdlp-css'), sheet;
		if (st) { return; }
		st = document.createElement('style');
		st.id = 'jtzbrdlp-css';
		st.textContent = CSS;
		document.head.appendChild(st);
		if (!(st.sheet && st.sheet.cssRules && st.sheet.cssRules.length) && typeof window.CSSStyleSheet === 'function' && document.adoptedStyleSheets) {
			sheet = new window.CSSStyleSheet();
			sheet.replaceSync(CSS);
			document.adoptedStyleSheets = document.adoptedStyleSheets.concat([sheet]);
		}
	}

	return {
		init: function () {
			var plugins = context.plugins, tab = false;
			if (typeof h !== 'function' || !useEffect || !useRef || !useState || typeof Component !== 'function' || !plugins || typeof plugins.register !== 'function') {
				warn('this web client is not known, the page is not added');
				return;
			}
			try {
				styles();
				plugins.register('slot::email-tab-item', TabSlot);
				tab = true;
				plugins.register('slot::routes', Routes);
				askLater(5 + Math.random() * 15);   // not everybody at once after a restart
			} catch (e) {
				warn('the page could not be added', e);
				// a tab without its page would lead nowhere: take it back
				if (tab && typeof plugins.unregister === 'function') { try { plugins.unregister('slot::email-tab-item', TabSlot); } catch (x) { /* nothing more to do */ } }
			}
		}
	};
});
