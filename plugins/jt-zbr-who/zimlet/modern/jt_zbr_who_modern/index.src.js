/*
 * jt-zbr-who - Modern web client (Network Edition): the page "Sign-in history" in Settings. It is the same page as in the
 * Classic client (core/: chart, map, tables), put in below unchanged by build.py, on the same server side:
 * POST /service/extension/jt-zbr-who with the session, its CSRF token and a marker header.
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
	var shims = context.shims || {}, preact = shims['preact'] || {}, hooks = shims['preact/hooks'] || {};
	var h = preact.createElement || preact.h, useEffect = hooks.useEffect, useRef = hooks.useRef, Component = preact.Component;
	var VERSION = '__VERSION__', URL_BASE = '/service/extension/jt-zbr-who', CLASSIC = 'jt_zbr_who';   // the confirmed sources are shared with the Classic client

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
	function soap(name, body, done) {
		var env = { Header: { context: { _jsns: 'urn:zimbra', csrfToken: csrf() || undefined } }, Body: {} };
		body._jsns = 'urn:zimbraAccount';
		env.Body[name + 'Request'] = body;
		call('/service/soap/' + name + 'Request', env, {}, function (error, a) { done(error || !a.Body || a.Body.Fault ? 1 : 0, a && a.Body && a.Body[name + 'Response']); });
	}

	/* ---- one page while it is shown ---- */
	function Page(host) {
		var me = this, box;
		this.box = box = JtWhoUi.h('div', 'JtWho JtWho-modern', host);
		box.id = 'JtZbrWhoPage';
		JtWhoUi.h('h1', '', box, t('label'));
		JtWhoUi.h('p', '', box, t('intro'));
		this.ask = JtWhoUi.h('div', '', box);
		this.root = JtWhoUi.h('div', '', box);
		this.frame = host.closest ? host.closest('[role="dialog"]') : null;
		if (this.frame) { this.frame.classList.add('JtWho-wide'); }
		this.fit();
		this.theme();
		if (window.ResizeObserver) { this.size = new window.ResizeObserver(function () { me.fit(); }); this.size.observe(box); }
		this.colours = new window.MutationObserver(function () { me.theme(); });
		this.colours.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme', 'class', 'style'] });
		// what the user confirmed ("It was me") first: without it these sources would be marked as new again
		soap('GetInfo', { sections: 'props' }, function (error, a) {
			var all = (a && a.props && a.props.prop) || [], known = {}, i;
			for (i = 0; i < all.length; i++) {
				if (all[i].zimlet === CLASSIC && all[i].name === 'known') { try { known = JSON.parse(all[i]._content) || {}; } catch (e) { known = {}; } }
			}
			if (!me.gone) { me.start(known); }
		});
	}
	Page.prototype.start = function (known) {
		var me = this;
		this.known = known;
		this.page = new JtWhoUi.Page(this.root, {
			text: t,
			locale: locale(),
			post: function (body, done) { call(URL_BASE, body, { 'X-JtZbrWho': '1' }, done); },
			map: function (file, done) { call(URL_BASE + '/map/' + file + '.json?v=' + VERSION, null, null, function (error, a) { done(error ? null : a); }); },
			known: known,
			onKnown: function (ip, time) { me.keep(ip, time); },
			onNotMe: function () { me.notMe(); }
		});
	};
	Page.prototype.fit = function () {
		var w = this.box.clientWidth, c = this.box.classList;
		if (!w) { return; }
		c.toggle('JtWho-narrow', w < 800);
		c.toggle('JtWho-phone', w < 520);
		if (this.page) { this.page.resize(); }
	};
	Page.prototype.theme = function () { this.box.classList.toggle('JtWho-dark', isDark(this.box.parentNode)); };
	Page.prototype.keep = function (ip, time) {
		var out = {}, now = new Date().getTime(), k;
		this.known[ip] = time;
		for (k in this.known) { if (Object.prototype.hasOwnProperty.call(this.known, k) && now - this.known[k] < 8 * 86400000) { out[k] = this.known[k]; } }   // older ones are not marked as new any more
		soap('ModifyProperties', { prop: [{ zimlet: CLASSIC, name: 'known', _content: JSON.stringify(out) }] }, function () {});
	};
	Page.prototype.button = function (key, act, primary) {
		var b = JtWhoUi.h('button', 'JtWho-btn' + (primary ? ' JtWho-pri' : ''), this.ask, t(key));
		b.type = 'button';
		b.onclick = act;
	};
	Page.prototype.notMe = function () {
		var me = this, a = account().attrs || {};
		JtWhoUi.empty(this.ask);
		this.ask.className = 'JtWho-ask';
		JtWhoUi.h('b', '', this.ask, t('notMeTitle'));
		JtWhoUi.h('p', '', this.ask, t('notMeText'));
		if (String(a.zimbraFeatureChangePasswordEnabled).toUpperCase() !== 'FALSE') { JtWhoUi.h('p', '', this.ask, t('changePasswordWhere')); }
		JtWhoUi.h('p', '', this.ask, t('notMeSessions'));
		this.button('signOutAll', function () {
			soap('EndSession', { all: true, excludeCurrent: true }, function (error) { if (!me.gone) { me.say(t(error ? 'noAnswer' : 'signedOut')); } });
		}, true);
		this.button('cancel', function () { me.closeAsk(); });
		this.ask.scrollIntoView({ block: 'nearest' });
	};
	Page.prototype.say = function (text) {
		var me = this;
		JtWhoUi.empty(this.ask);
		this.ask.className = 'JtWho-ask';
		JtWhoUi.h('p', '', this.ask, text).setAttribute('role', 'status');
		this.button('cancel', function () { me.closeAsk(); });
	};
	Page.prototype.closeAsk = function () { this.ask.className = ''; JtWhoUi.empty(this.ask); };
	Page.prototype.close = function () {
		this.gone = true;
		if (this.size) { this.size.disconnect(); }
		this.colours.disconnect();
		if (this.frame) { this.frame.classList.remove('JtWho-wide'); }
		if (this.page) { this.page.close(); }
		if (this.box.parentNode) { this.box.parentNode.removeChild(this.box); }
	};

	function warn(what, e) { try { window.console.warn('jt-zbr-who: ' + what, e); } catch (x) { /* no console */ } }

	/* an error in here shows nothing instead of breaking Settings */
	function Host() {
		var ref = useRef(null);
		useEffect(function () {
			var page = null;
			try { page = new Page(ref.current); } catch (e) { warn('page failed', e); }
			return function () { try { if (page) { page.close(); } } catch (e) { warn('page not closed', e); } };
		}, []);
		return h('div', { ref: ref });
	}
	function Title() { return h('span', null, t('label')); }
	function Safe(props) { Component.call(this, props); this.state = { failed: false }; }
	if (typeof Component === 'function') {
		Safe.prototype = Object.create(Component.prototype);
		Safe.prototype.constructor = Safe;
		Safe.getDerivedStateFromError = function () { return { failed: true }; };
		Safe.prototype.componentDidCatch = function (e) { warn('page failed', e); };
		Safe.prototype.render = function () { return this.state.failed ? null : h(Host, null); };
	}

	/* ---- styles: the text of context.styles is shared by all zimlets and can be replaced, so there is one of our own;
	   when the Content Security Policy refuses it, a style sheet object takes its place ---- */
	var CSS = __CSS__;
	function styles() {
		var st = document.getElementById('jtzbrwho-css'), sheet;
		if (st) { return; }
		st = document.createElement('style');
		st.id = 'jtzbrwho-css';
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
			var plugins = context.plugins;
			if (typeof h !== 'function' || !useEffect || !useRef || typeof Component !== 'function' || !plugins || typeof plugins.register !== 'function') {
				warn('this web client is not known, the page is not added');
				return;
			}
			try {
				styles();
				plugins.register('settings', { id: 'jtZbrWho', title: h(Title, null), component: Safe });
			} catch (e) { warn('the page could not be added', e); }
		}
	};
});
