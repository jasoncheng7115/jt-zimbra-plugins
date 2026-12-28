/*
 * jt-zbr-cal - Modern UI zimlet: the same "Planner" page as in the Classic client, because it runs the same code:
 * build.py puts the shared core, the Classic zimlet's scripts and the styles into this file unchanged. Here are only
 *   - small stand-ins for the few Zimbra Classic objects those scripts use ("Zimbra shim"), backed by the Modern
 *     client: SOAP by fetch with the CSRF token, settings through GetInfo / ModifyProperties (one set for both clients);
 *   - the Modern layer: the tab below Calendar, light / dark, opening Zimbra's own appointment pages, and reloading
 *     while the page is shown (the Modern client gives zimlets no change notifications).
 * Subjects, places and notes can come from other people: they only ever go into the page as text, never as HTML.
 * build.py fills in the placeholders. Source: https://github.com/jasoncheng7115/jt-zimbra-plugins (AGPL-3.0).
 */
/* global zimlet */
zimlet(function (context) {
	// (no 'use strict' here: the Classic scripts below are written for Zimbra Classic's non-strict ES3 environment)
	// Zimlet code runs in a same-origin sandbox frame: work on the real page (the window that holds #zimbra-client).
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
	// A client that does not hand out what this zimlet needs gets nothing registered (init() below), never an exception
	context = context || {};
	var shims = context.shims || {};
	var preact = shims['preact'] || {}, hooks = shims['preact/hooks'] || {}, router = shims['preact-router'] || {};
	var zc = shims['@zimbra-client/components'] || {}, zh = shims['@zimbra-client/hooks'] || {};
	var h = preact.createElement || preact.h;
	var useEffect = hooks.useEffect, useRef = hooks.useRef;

	/* ---- shared core and task core ---- */
	__CORE__
	__TASKS__

	var ROUTE = 'jt-zbr-cal';
	var PROP_ZIMLET = 'jt_zbr_cal';   // the Classic zimlet's name: both clients share one settings property
	var APP = 'jtcal';
	var planner = null;               // the one page object of this session (the Classic handler object)
	var prefs = {};                   // zimbraPref... attributes from GetInfo

	/* ---- language ---- */
	var STRINGS = __STRINGS__;
	function account() {
		try { return (context.getAccount && context.getAccount()) || {}; } catch (e) { return {}; }
	}
	function lang() {
		var a = account();
		var l = String(prefs.zimbraPrefLocale || (a.prefs && a.prefs.zimbraPrefLocale) || a.zimbraPrefLocale || document.documentElement.lang || navigator.language || 'en')
			.replace('-', '_').toLowerCase();
		if (/^zh/.test(l)) { return 'zh_TW'; }
		return /^ja/.test(l) ? 'ja' : 'en';
	}
	function t(key) {
		var s = STRINGS[lang()] && STRINGS[lang()][key];
		if (s === undefined) { s = STRINGS.en[key]; }
		return s === undefined ? key : s;
	}

	/* ---- light / dark ---- */
	function luminance(css) {
		var m = String(css || '').match(/rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([\d.]+))?\)/);
		if (!m || (m[4] !== undefined && parseFloat(m[4]) < 0.5)) { return -1; }
		return (0.2126 * m[1] + 0.7152 * m[2] + 0.0722 * m[3]) / 255;
	}
	function isDark() {
		var v = document.documentElement.getAttribute('data-theme');
		if (v === 'dark') { return true; }
		if (v === 'light') { return false; }
		var probe = document.createElement('div');
		probe.style.cssText = 'position:absolute;width:0;height:0;visibility:hidden;background:var(--body-bg)';
		document.body.appendChild(probe);
		var l = luminance(window.getComputedStyle(probe).backgroundColor);
		document.body.removeChild(probe);
		var els = [document.getElementById('zimbra-client'), document.body, document.documentElement];
		for (var i = 0; l < 0 && i < els.length; i++) { if (els[i]) { l = luminance(window.getComputedStyle(els[i]).backgroundColor); } }
		return l >= 0 && l < 0.5;
	}
	function onThemeChange(cb) {
		var mo = new window.MutationObserver(cb);
		mo.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme', 'class'] });
		var mq = window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)');
		if (mq && mq.addEventListener) { mq.addEventListener('change', cb); }
	}


	/* ---- SOAP; the CSRF token is renewed by the client after sign-in and kept in localStorage ---- */
	function csrf() {
		var v = null;
		try { v = window.localStorage.getItem('csrfToken'); } catch (e) { v = null; }
		return v || context.csrfToken || '';
	}
	var SOAP_TIMEOUT_MS = 90000;
	var AUTH_LOST = { 'service.AUTH_EXPIRED': true, 'service.AUTH_REQUIRED': true };
	/* send(requestName, body, callback) for the core: callback(err, response) with the inner response object;
	   err = { code, message } (a SOAP fault's code, "cal.NETWORK" when the server cannot be reached) */
	function soap(name, body, cb) {
		body = body || {};
		if (!body._jsns) {
			body._jsns = /^(GetShareInfo|GetInfo|ModifyProperties)Request$/.test(name) ? 'urn:zimbraAccount' :
				name === 'BatchRequest' ? 'urn:zimbra' : 'urn:zimbraMail';
		}
		var env = { Header: { context: { _jsns: 'urn:zimbra', csrfToken: csrf() || undefined } }, Body: {} };
		env.Body[name] = body;
		var respName = name.replace(/Request$/, 'Response'), done = false;
		var finish = function (err, r) {
			if (!done) {
				done = true;
				window.clearTimeout(timer);
				cb(err, r);
			}
		};
		var timer = window.setTimeout(function () { finish({ code: 'cal.NETWORK', message: 'timeout' }); }, SOAP_TIMEOUT_MS);
		try {
			fetch('/service/soap/' + name, {
				method: 'POST',
				credentials: 'same-origin',
				headers: { 'Content-Type': 'application/json', 'X-Zimbra-Csrf-Token': csrf() },
				body: JSON.stringify(env)
			}).then(function (r) {
				return r.text().then(function (txt) { return { status: r.status, txt: txt }; });
			}).then(function (res) {
				var j = null;
				try { j = JSON.parse(res.txt); } catch (e) { j = null; }
				var b = j && j.Body;
				if (!b) {
					finish({ code: res.status ? 'service.FAILURE' : 'cal.NETWORK', message: 'HTTP ' + res.status });
					return;
				}
				if (b.Fault) {
					var f = b.Fault, d = f.Detail && f.Detail.Error;
					if (Array.isArray(d)) { d = d[0]; }
					var code = (d && d.Code) || 'service.FAILURE';
					if (AUTH_LOST[code] && planner) {
						planner._authLost();
					}
					finish({ code: code, message: (f.Reason && f.Reason.Text) || '' });
					return;
				}
				if (planner && planner._authStopped) {
					planner._authBack();   // signed in again: a request went through
				}
				finish(null, b[respName] !== undefined ? b[respName] : b);
			}, function () {
				finish({ code: 'cal.NETWORK', message: 'network' });
			});
		} catch (e) {
			finish({ code: 'cal.NETWORK', message: String(e && e.message || e) });
		}
	}


	/* ---- the user's Zimbra time zone (task dates are all-day dates in it) ---- */
	var tzId = null, tzFmt = null;
	/* minutes east of UTC in the user's Zimbra time zone at utcMs (dates are all-day); the browser's zone when the
	   preference is missing or unknown to the browser */
	function tzOffset(utcMs) {
		if (tzId && window.Intl && window.Intl.DateTimeFormat) {
			try {
				if (!tzFmt) {
					tzFmt = new window.Intl.DateTimeFormat('en-US', { timeZone: tzId, hour12: false, year: 'numeric', month: 'numeric',
						day: 'numeric', hour: 'numeric', minute: 'numeric', second: 'numeric' });
				}
				var parts = tzFmt.formatToParts(new Date(utcMs)), v = {};
				for (var i = 0; i < parts.length; i++) { v[parts[i].type] = parseInt(parts[i].value, 10); }
				var whole = utcMs - (((utcMs % 1000) + 1000) % 1000);
				var off = Math.round((Date.UTC(v.year, v.month - 1, v.day, v.hour === 24 ? 0 : v.hour, v.minute, v.second) - whole) / 60000);
				if (typeof off === 'number' && !isNaN(off) && Math.abs(off) <= 16 * 60) { return off; }
			} catch (e) {
				tzId = null;   // unknown to this browser: fall back
				tzFmt = null;
			}
		}
		return -new Date(utcMs).getTimezoneOffset();
	}



	/* ================================================================================== Zimbra shim ==== */

	function ZmZimletBase() {
	}
	ZmZimletBase.prototype.getMessage = function (key) {
		return t(key);
	};
	ZmZimletBase.prototype.createApp = function () {
		return APP;
	};
	ZmZimletBase.prototype.getUserProperty = function (name) {
		var p = this.__props || {};
		return Object.prototype.hasOwnProperty.call(p, name) ? p[name] : null;
	};
	ZmZimletBase.prototype.setUserProperty = function (name, value) {
		var me = this;
		this.__props = this.__props || {};
		this.__props[name] = value;
		soap('ModifyPropertiesRequest', { prop: [{ zimlet: PROP_ZIMLET, name: name, _content: value }] }, function (err) {
			if (err && me._toastEl) { me._toast(me._errText(err), { error: true }); }
		});
	};
	var idCount = 0;
	var Dwt = { getNextId: function (prefix) { return prefix + 'M' + (++idCount); } };
	var ZmSetting = { DEFAULT_TIMEZONE: 'zimbraPrefTimeZoneId', CAL_FIRST_DAY_OF_WEEK: 'zimbraPrefCalendarFirstDayOfWeek',
		CAL_WORKING_HOURS: 'zimbraPrefCalendarWorkingHours', CAL_SHOW_DECLINED_MEETINGS: 'zimbraPrefCalendarShowDeclinedMeetings' };
	var ZmAppViewMgr = { LEFT_NAV: 'leftNav' };
	var ZmCsfeException = {}, AjxTimezone, AjxDispatcher, AjxCallback, ZmAppt, ZmApptList, ZmTask;   // replaced below
	var shimApp = {
		setContent: function (html) {   // our own fixed markup: an id and a class
			var host = planner && planner._host, m = /id='([A-Za-z0-9_]+)'/.exec(String(html)), root;
			if (!host || !m) { return; }
			JtCalUi.clear(host);
			root = document.createElement('div');
			root.id = m[1];
			root.className = 'JtCal-root JtCal-modern';
			host.appendChild(root);
		},
		getController: function () {
			return { getToolbar: function () { return null; } };   // our toolbar stays at the top of the page
		}
	};
	var appCtxt = {
		isChildWindow: false,
		get: function (name) {
			var v = prefs[name];
			return v === 'TRUE' ? true : (v === 'FALSE' ? false : v);
		},
		getApp: function () { return shimApp; },
		getAppController: function () { return {}; },
		getById: function () { return null; }
	};

	/* ============================================================== Classic zimlet scripts (unchanged) ==== */
__CLASSIC__

	/* ==================================================================================== Modern layer ==== */

	JtCalUi.tzOffset = tzOffset;
	JtCalUi.RELOAD_MS = 60000;   // no notifications here: reload this often while the page is shown and in use

	var proto = JtCalUi.prototype;
	var classicErrText = proto._errText, classicTick = proto._tick, classicStart = proto._startTimers;

	proto._send = function (name, body, cb) {
		soap(name, body, cb);
	};
	proto._hideLeftNav = function () {};
	proto._hookNotify = function () {};
	proto._isDarkSkin = function () {
		return isDark();
	};
	// accent colour: the client's own (its selected navigation item)
	JtCalUi.skinColor = function () {
		var el = document.querySelector('a[aria-current="page"]');
		var c = el && JtCalUi.rgb(window.getComputedStyle(el).backgroundColor);
		return c && !(c[0] > 240 && c[1] > 240 && c[2] > 240) && !(c[0] < 15 && c[1] < 15 && c[2] < 15) ? c : null;
	};
	proto._browserTz = function () {
		var y = new Date().getFullYear(), id = null;
		try { id = window.Intl.DateTimeFormat().resolvedOptions().timeZone; } catch (e) { id = null; }
		return id ? { id: id, stdoff: Math.min(-new Date(y, 0, 1).getTimezoneOffset(), -new Date(y, 6, 1).getTimezoneOffset()) } : null;
	};
	// Zimbra's own folders have English names on the server
	proto._calName = function (c) {
		if (c.id === '10' && c.name === 'Calendar') { return t('ownCalendar'); }
		if (c.id === '15' && c.name === 'Tasks') { return t('ownTasks'); }
		return c.name;
	};

	/* signed out: no automatic reloads, which could only fail; a request that works again starts them */
	proto._authLost = function () {
		this._authStopped = true;
		this._stopTimers();
	};
	proto._authBack = function () {
		this._authStopped = false;
		if (this._active) { this._startTimers(); }
	};
	proto._startTimers = function () {
		if (!this._authStopped) { classicStart.call(this); }
	};
	proto._tick = function () {
		if (!this._authStopped) { classicTick.call(this); }
	};
	proto._errText = function (err) {
		if (err && AUTH_LOST[err.code]) { return t('errSessionExpired'); }
		if (err && err.code === 'cal.NETWORK') { return t('errNetwork'); }
		return classicErrText.call(this, err);
	};

	/* ---------- Zimbra's own pages ---------- */

	var slugs = {};
	proto._goTo = function (url) {
		this._stale = true;   // reload when this page is shown again
		try {
			router.route(url);
		} catch (e) {
			this._toast(t('errOpenModern'), { error: true });
		}
	};
	// the client's details page: it has the buttons to change or delete, and asks "this one or the series" itself
	proto._openAppt = function (ev) {
		this._goTo('/' + (slugs.calendar || 'calendar') + '/event/details/' + encodeURIComponent(ev.invId) + '?utcRecurrenceId=' +
			encodeURIComponent((ev.inst && ev.inst.ridZ) || '') + '&start=' + ev.start + '&end=' + ev.end);
	};
	proto._newAppt = function () {
		this._goTo('/' + (slugs.calendar || 'calendar') + '/event/new');
	};
	// the client has no address for a single task
	proto._openTask = function () {
		this._goTo('/' + (slugs.calendar || 'calendar') + '/' + (slugs.tasks || 'tasks'));
	};

	/* ---------- one page object per session, attached while the page is shown ---------- */

	proto.attach = function (host) {
		var me = this;
		this._host = host;
		JtCalUi.clear(host);
		if (!this._started) {
			this._started = true;
			host.appendChild(JtCalUi.el('div', 'JtCal-boot', t('loading')));
			soap('GetInfoRequest', { sections: 'props,prefs' }, function (err, r) {
				var list = (r && r.props && r.props.prop) || [], props = {}, i;
				if (err) {
					// never start with default settings that could then overwrite the stored ones
					me._started = false;
					if (me._host) {
						JtCalUi.clear(me._host);
						me._host.appendChild(JtCalUi.el('div', 'JtCal-boot', me._f('loadFailed', { why: me._errText(err) }) + ' '));
						JtCalUi.button(me._host.firstChild, t('retry'), 'JtCal-bootBtn', function () { me.attach(me._host); });
					}
					return;
				}
				prefs = (r.prefs && r.prefs._attrs) || {};
				tzId = prefs.zimbraPrefTimeZoneId || null;
				for (i = 0; i < list.length; i++) {
					if (list[i] && list[i].zimlet === PROP_ZIMLET) { props[list[i].name] = list[i]._content; }
				}
				me.__props = props;
				me.init();
				me._booted = true;
				if (me._host) { me.appLaunch(APP); }
			});
			return;
		}
		if (!this._booted) {
			host.appendChild(JtCalUi.el('div', 'JtCal-boot', t('loading')));   // still starting: shown when ready
			return;
		}
		if (!this._root) {
			this.appLaunch(APP);
			return;
		}
		host.appendChild(this._root);
		this._fit();
		this.appActive(APP, true);
		this._show(true);
	};
	proto.detach = function () {
		this._host = null;
		if (this._booted) { this.appActive(APP, false); }
	};

	/* ================================================================================ Modern client slots ==== */

	function say(what, e) {
		try { window.console.error('jt-zbr-cal: ' + what, e); } catch (e2) { /* no console */ }
	}

	function getPlanner() {
		if (!planner) {
			planner = new JtCalUi();
			onThemeChange(function () {
				if (planner._root && planner._active) { planner._applyTheme(); }
			});
			// the browser test sets both flags itself before the page loads. Never exposed otherwise.
			try {
				if (window.localStorage.getItem('jtCalTest') === '1' && window.sessionStorage.getItem('jtCalTest') === '1') {
					JtCalUi.instance = planner;
					window.JtCalUi = JtCalUi;
					window.JtCal = JtCal;
				}
			} catch (e) {
				// storage blocked: no test hook
			}
		}
		return planner;
	}

	/* a slot function that throws renders nothing instead of breaking the client's page */
	function guarded(name, fn) {
		return function () {
			try {
				return fn.apply(this, arguments);
			} catch (e) {
				say(name + ' failed', e);
				return null;
			}
		};
	}

	function useSlugs() {
		try { slugs = zh.useClientConfig({ slugs: 'routes.slugs' }).slugs || {}; } catch (e) { slugs = {}; }
		return slugs;
	}

	function TabItem() {
		var s = useSlugs(), Item = zc.MenuItem;
		var label = [h('span', { class: 'JtCal-tabIcon', 'aria-hidden': 'true' }), t('tabLabel')];
		var href = '/' + (s.calendar || 'calendar') + '/' + ROUTE;
		if (!Item) { return h('a', { href: href, title: t('tabTooltip'), class: 'JtCal-tabLink' }, label); }
		return h(Item, { responsive: true, href: href, title: t('tabTooltip') }, label);
	}

	function Page() {
		var ref = useRef(null);
		useEffect(function () {
			var p = null;
			try {
				p = getPlanner();
				if (ref.current) { p.attach(ref.current); }
			} catch (e) {
				say('page failed', e);
			}
			return function () {
				try {
					if (p) { p.detach(); }
				} catch (e) {
					say('page failed', e);
				}
			};
		}, []);
		return h('div', { class: 'JtCal-page', ref: ref });
	}
	var SafePage = guarded('page', Page);

	function Routes() {
		var s = useSlugs();
		return [h(SafePage, { key: ROUTE, path: '/' + (s.calendar || 'calendar') + '/' + ROUTE })];
	}

	/* ---- styles: context.styles.set() (which all server zimlets share: the last call wins) and our own <style>; where a
	   Content Security Policy refuses that one, the same rules as a constructable style sheet ---- */
	var CSS = __CSS__;
	function cssFallback() {
		var st = document.getElementById('jtzbrcal-css');
		if (!st) {
			st = document.createElement('style');
			st.id = 'jtzbrcal-css';
			st.textContent = CSS;
			document.head.appendChild(st);
		}
		try {
			if ((st.sheet && st.sheet.cssRules && st.sheet.cssRules.length) || window.__jtzbrcalSheet) { return; }
			if (typeof window.CSSStyleSheet !== 'function' || !document.adoptedStyleSheets) { return; }
			var sh = new window.CSSStyleSheet();
			sh.replaceSync(CSS);
			document.adoptedStyleSheets = document.adoptedStyleSheets.concat([sh]);
			window.__jtzbrcalSheet = true;
		} catch (e) { /* no styles */ }
	}

	/* the row below Zimbra's main menu while the calendar is open: next to its own tab */
	var TAB_SLOT = 'slot::calendar-tab-item';
	var exports = {};
	exports.init = function () {
		var plugins = context.plugins;
		if (typeof h !== 'function' || typeof useRef !== 'function' || typeof useEffect !== 'function' ||
				!plugins || typeof plugins.register !== 'function') {
			try { window.console.warn('jt-zbr-cal: this web client does not offer what the Modern zimlet needs - not loaded'); } catch (e) { /* no console */ }
			return;
		}
		var tab = guarded('tab', TabItem), routes = guarded('routes', Routes), tabDone = false;
		try {
			plugins.register(TAB_SLOT, tab);
			tabDone = true;
			plugins.register('slot::routes', routes);
		} catch (e) {
			say('start failed', e);
			// a tab without its page would lead nowhere: take it back
			if (tabDone && typeof plugins.unregister === 'function') {
				try { plugins.unregister(TAB_SLOT, tab); } catch (e3) { /* keep going */ }
			}
			return;
		}
		if (context.styles && typeof context.styles.set === 'function') {
			try { context.styles.set(CSS); } catch (e) { /* refused: our own <style> below */ }
		}
		try { cssFallback(); } catch (e) { say('styles failed', e); }
	};
	return exports;
});
