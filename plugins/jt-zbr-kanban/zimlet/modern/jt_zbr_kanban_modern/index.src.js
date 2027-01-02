/*
 * jt-zbr-kanban - Modern UI zimlet (Zimbra Modern web client): the Kanban page (board, Gantt chart, Tags view) over the
 * user's native Zimbra Tasks, the same as the Classic zimlet - because it IS the Classic zimlet's code:
 *
 *   - build.py puts the Classic zimlet's scripts (zimlet/classic/jt_zbr_kanban/*.js, in the order of its XML) into this
 *     file unchanged, together with the shared core (zimlet/core/kanban_core.js) and the Classic styles. Every
 *     feature, text and fix of the Classic zimlet is therefore the same here.
 *   - The few Zimbra Classic objects those scripts use (ZmZimletBase, appCtxt, AjxCallback ...) are small stand-ins
 *     below ("Zimbra shim"), backed by the Modern client: SOAP via fetch with the CSRF token, the zimlet user property
 *     "prefs" of jt_zbr_kanban via GetInfo / ModifyPropertiesRequest (one settings set for both clients), the user's
 *     time zone and language from GetInfo.
 *   - "Modern layer" (after the Classic scripts): what only the Modern client needs - the "Kanban" tab under
 *     Calendar (slot calendar-tab-item, route /calendar/jt-zbr-kanban) rendered with the client's preact;
 *     reloading every 60 s while the page is shown and the user is active (the Modern client gives zimlets no change
 *     notifications; paused when the browser tab is hidden or after 10 min idle); light / dark from the client; and
 *     phones: one column at a time with column tabs, swipe, touch and hold to drag (touch is translated into the mouse
 *     events the Classic code handles), side panel full width, swipe right to close it.
 *
 * Task content can come from other people (shared lists): it is only ever put in the page as text
 * (createTextNode / textContent), never as HTML - in the Classic scripts and here.
 * build.py fills in the placeholders: the core, the Classic scripts, the texts (zimlet/i18n/*.properties), the
 * styles and the version. Source: https://github.com/jasoncheng7115/jt-zimbra-plugins (AGPL-3.0).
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
	// Fail closed: a client that does not hand out what this zimlet needs (another zimlet API, e.g. a later Modern UI
	// before this zimlet is rebuilt for it) gets nothing registered (init() below) - never an exception that could stop
	// the client's own start-up or its other zimlets.
	context = context || {};
	var shims = context.shims || {};
	var preact = shims['preact'] || {};
	var hooks = shims['preact/hooks'] || {};
	var zc = shims['@zimbra-client/components'] || {};
	var zh = shims['@zimbra-client/hooks'] || {};
	var h = preact.createElement || preact.h;
	var useEffect = hooks.useEffect, useRef = hooks.useRef;

	/* ---- shared core (zimlet/core/kanban_core.js, global name JtKanban in this closure) ------------------------ */
	__CORE__

	var VERSION = '__VERSION__';
	var SOURCE_URL = 'https://github.com/jasoncheng7115/jt-zimbra-plugins/tree/main/plugins/jt-zbr-kanban';
	var ROUTE = 'jt-zbr-kanban';
	var PROP_ZIMLET = 'jt_zbr_kanban';   // the Classic zimlet's name: both clients share one settings property
	var PREF_KEY = 'prefs';

	/* ---- language ------------------------------------------------------------------------------------------- */
	var STRINGS = __STRINGS__;   // {en: {...}, zh_TW: {...}, ja: {...}} from zimlet/i18n/*.properties
	var serverLocale = null;     // zimbraPrefLocale from GetInfo (more reliable than the client's copy)
	function account() {
		try { return (context.getAccount && context.getAccount()) || {}; } catch (e) { return {}; }
	}
	function lang() {
		var a = account();
		var l = String(serverLocale || (a.prefs && a.prefs.zimbraPrefLocale) || a.zimbraPrefLocale || document.documentElement.lang || navigator.language || 'en')
			.replace('-', '_').toLowerCase();
		if (/^zh/.test(l)) { return 'zh_TW'; }
		return /^ja/.test(l) ? 'ja' : 'en';
	}
	function t(key) {
		var s = STRINGS[lang()] && STRINGS[lang()][key];
		if (s === undefined) { s = STRINGS.en[key]; }
		return s === undefined ? key : s;
	}

	/* ---- light / dark (same detection as jt-zbr-pmg / jt-zbr-ai) ---------------------------------------------- */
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

	/* ---- SOAP ------------------------------------------------------------------------------------------------ */
	// The current CSRF token: the Modern client renews it after sign-in and keeps it in localStorage ("csrfToken").
	function csrf() {
		var v = null;
		try { v = window.localStorage.getItem('csrfToken'); } catch (e) { v = null; }
		return v || context.csrfToken || '';
	}
	var SOAP_TIMEOUT_MS = 90000;
	var AUTH_LOST = { 'service.AUTH_EXPIRED': true, 'service.AUTH_REQUIRED': true };
	/* send(requestName, body, callback) for the core: callback(err, response) with the inner XxxResponse object;
	   err = { code, message } (a SOAP fault's code, "kanban.NETWORK" when the server cannot be reached) */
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
		var timer = window.setTimeout(function () { finish({ code: 'kanban.NETWORK', message: 'timeout' }); }, SOAP_TIMEOUT_MS);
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
					finish({ code: res.status ? 'service.FAILURE' : 'kanban.NETWORK', message: 'HTTP ' + res.status });
					return;
				}
				if (b.Fault) {
					var f = b.Fault, d = f.Detail && f.Detail.Error;
					if (Array.isArray(d)) { d = d[0]; }
					var code = (d && d.Code) || 'service.FAILURE';
					if (AUTH_LOST[code] && board && board._authLost) {
						board._authLost();
					}
					finish({ code: code, message: (f.Reason && f.Reason.Text) || '' });
					return;
				}
				if (board && board._authStopped && board._authBack) {
					board._authBack();   // signed in again: a request went through
				}
				finish(null, b[respName] !== undefined ? b[respName] : b);
			}, function () {
				finish({ code: 'kanban.NETWORK', message: 'network' });
			});
		} catch (e) {
			finish({ code: 'kanban.NETWORK', message: String(e && e.message || e) });
		}
	}

	/* ---- the user's Zimbra time zone (zimbraPrefTimeZoneId, e.g. "Asia/Taipei") ------------------------------ */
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
	/* The Zimbra Classic objects the Classic scripts use, backed by the Modern client. Only what they call exists. */

	var APP = 'jtkb';
	var board = null;   // the one board of this session (the Classic handler object)

	function ZmZimletBase() {
	}
	ZmZimletBase.prototype.getMessage = function (key) {
		return t(key);
	};
	ZmZimletBase.prototype.createApp = function () {
		return APP;
	};
	// the zimlet user properties come from GetInfo (attach() below); "prefs" is shared with the Classic zimlet
	ZmZimletBase.prototype.getUserProperty = function (name) {
		var p = this.__props || {};
		return p.hasOwnProperty(name) ? p[name] : null;
	};
	ZmZimletBase.prototype.setUserProperty = function (name, value, save, cb) {
		var me = this;
		this.__props = this.__props || {};
		this.__props[name] = value;
		soap('ModifyPropertiesRequest', { _jsns: 'urn:zimbraAccount',
			prop: [{ zimlet: PROP_ZIMLET, name: name, _content: value }] }, function (err) {
			if (err && me._toast) {
				me._toast(me._errText(err), { error: true });
			}
			if (cb && cb.run) {
				cb.run();
			}
		});
	};

	function AjxCallback(obj, fn) {
		this.obj = obj;
		this.fn = fn;
	}
	AjxCallback.prototype.run = function () {
		return this.fn ? this.fn.apply(this.obj, arguments) : null;
	};

	var Dwt = {
		n: 0,
		getNextId: function (prefix) {
			Dwt.n++;
			return (prefix || 'JtKbM_') + Dwt.n;
		}
	};
	var ZmSetting = { DEFAULT_TIMEZONE: 'TZ' };
	var ZmCsfeException = { SVC_AUTH_EXPIRED: 'service.AUTH_EXPIRED', SVC_AUTH_REQUIRED: 'service.AUTH_REQUIRED' };
	var ZmAppViewMgr = { LEFT_NAV: 'leftNav' };
	var ZmFolder, ZmMsg, AjxTimezone, ZmToolBar;   // not in the Modern client: the Classic code checks before using them

	// the Classic app: setContent() puts the board root (the Classic code's own fixed markup: an id and a class) into the
	// Modern page; no toolbar of Zimbra's to host ours (it stays at the top of the page)
	var shimApp = {
		setContent: function (html) {
			var host = board && board._host, m = /id='([A-Za-z0-9_]+)'/.exec(String(html));
			if (!host || !m) {
				return;
			}
			Kb.clear(host);
			var root = document.createElement('div');
			root.id = m[1];
			root.className = 'JtKb-root';
			host.appendChild(root);
		},
		getController: function () {
			return { getToolbar: function () { return null; }, getView: function () { return null; } };
		}
	};
	var appCtxt = {
		isChildWindow: false,
		get: function () {
			return tzId;
		},
		getApp: function () {
			return shimApp;
		},
		getAppController: function () {
			return { sendNoOp: function () {}, sendRequest: function () {} };
		},
		getRequestMgr: function () {
			return null;
		},
		getById: function () {
			return null;
		},
		getAppViewMgr: function () {
			return { setHiddenComponents: function () {} };
		}
	};

	/* small helpers for the Modern layer (the Classic scripts bring their own as JtKb.*) */
	var Kb = {
		clear: function (e) {
			while (e && e.firstChild) { e.removeChild(e.firstChild); }
		},
		now: function () {
			return new Date().getTime();
		}
	};

	/* ============================================================== Classic zimlet scripts (unchanged) ==== */
__CLASSIC__

	/* ==================================================================================== Modern layer ==== */

	JtKb.tzOffset = tzOffset;          // the user's Zimbra time zone (zimbraPrefTimeZoneId) - "today", midnight
	JtKb.POLL_MS = 60000;              // reload this often while the page is shown and the user is around
	JtKb.IDLE_MS = 600000;             // no reloads after this long without mouse, keyboard or touch input
	JtKb.NARROW_PX = 700;              // narrower than this: one column at a time (phones)
	JtKb.PHONE_PX = 500;               // short side of the screen of a phone (folded toolbar also when it lies on its side)
	JtKb.LONG_PRESS_MS = 400;          // touch and hold this long to drag a card or a Gantt bar
	JtKb.TOUCH_SLOP = 10;              // a touch that moves more than this (px) before that is a scroll / swipe
	JtKb.GANTT_LEFT_NARROW = 140;      // phones: task-name column of the Gantt chart, fixed

	var proto = JtKb.prototype;
	var classic = {
		render: proto._render, renderBoard: proto._renderBoard, setView: proto._setView, isCollapsed: proto._isCollapsed,
		collapseButton: proto._collapseButton, pressMove: proto._pressMove, beginDrag: proto._beginDrag,
		endDragUi: proto._endDragUi, gLeftW: proto._gLeftW, gOnNameEdge: proto._gOnNameEdge, renderGantt: proto._renderGantt,
		showHover: proto._showHover, applyTheme: proto._applyTheme
	};

	/* ---------- server, theme ---------- */

	proto._send = function (name, body, cb) {
		soap(name, body, cb);
	};
	proto._isDarkSkin = function () {
		return isDark();
	};
	proto._applyTheme = function () {
		classic.applyTheme.apply(this, arguments);
		if (this._floatEl) {
			JtKb.toggleClass(this._floatEl, 'JtKb-dark', JtKb.hasClass(this._root, 'JtKb-dark'));
		}
	};
	// accent colour: the Modern client's own (its selected navigation item), made readable by the Classic code
	JtKb.skinColor = function () {
		var el = document.querySelector('a[aria-current="page"]');
		var c = el && JtKb.parseRgb(window.getComputedStyle(el).backgroundColor);
		return c && !(c[0] > 240 && c[1] > 240 && c[2] > 240) && !(c[0] < 15 && c[1] < 15 && c[2] < 15) ? c : null;
	};

	/* ---------- no Classic notifications: poll while the page is shown and the user is around ---------- */

	/*
	 * "Open in new window": the Kanban page's own address (route) with the marker. In that window the Classic code (init,
	 * appLaunch / appActive = attach / detach) sets the class that hides the client's header and its tab row
	 * while the page is shown (style.css); there is no tab to switch to - the address is the page.
	 */
	proto._fullUrl = function () {
		var l = window.location, p = String(l.pathname), i = p.indexOf('/' + ROUTE);
		var path = i >= 0 ? p.substring(0, i + ROUTE.length + 1) : '/modern/calendar/' + ROUTE;
		return l.protocol + '//' + l.host + path + '?' + JtKb.FULL_PARAM;
	};

	proto._hideLeftNav = function () {};
	proto._hookNotify = function () {
		this._notifyHooked = false;
	};
	proto.runAppFunction = function () {};

	/*
	 * The Modern client sends zimlets no change notifications. While the page is shown, the browser tab is visible and
	 * the user is around, reload every POLL_MS so changes made elsewhere (other clients, MCP, shared-list owners) arrive.
	 * No reloads while the tab is hidden or after IDLE_MS without input, so an unattended board does not keep the
	 * session alive; coming back reloads at once. (Replaces the Classic NoOp keep-alive; appActive() stops it.)
	 */
	proto._startNoOp = function () {
		var me = this;
		this._trackInput();
		window.clearInterval(this._noopTimer);
		if (this._authStopped) {
			return;
		}
		this._noopTimer = window.setInterval(function () {
			if (!me._active) {
				window.clearInterval(me._noopTimer);
				return;
			}
			if (document.hidden || Kb.now() - me._lastInput > JtKb.IDLE_MS) {
				return;   // paused: resumes on input or when the tab is visible again
			}
			me._autoRefresh();
		}, JtKb.POLL_MS);
	};
	proto._startPoll = proto._startNoOp;

	proto._trackInput = function () {
		var me = this;
		if (this._inputHooked) {
			return;
		}
		this._inputHooked = true;
		this._lastInput = Kb.now();
		var seen = function () {
			var idle = Kb.now() - me._lastInput > JtKb.IDLE_MS;
			me._lastInput = Kb.now();
			if (idle && me._active && !document.hidden) {
				me._autoRefresh();   // back after a break: catch up at once
			}
		};
		var opts = { capture: true, passive: true };
		document.addEventListener('mousemove', seen, opts);
		document.addEventListener('keydown', seen, opts);
		document.addEventListener('click', seen, opts);
		document.addEventListener('touchstart', seen, opts);
		document.addEventListener('wheel', seen, opts);
		document.addEventListener('visibilitychange', function () {
			if (!document.hidden && me._active) {
				me._lastInput = Kb.now();
				if (Kb.now() - (me._loadedAt || 0) > JtKb.POLL_MS) {
					me._autoRefresh();
				}
			}
		}, false);
	};

	/* a drag, an open settings dialog or a panel with unsaved changes must not be torn down by a reload */
	proto._busyUi = function () {
		return !!((this._press && this._press.dragging) || this._dragging || this._settingsEl ||
			(this._ganttEl && this._ganttEl.querySelector('.JtKb-gDragging')));
	};

	proto._autoRefresh = function () {
		if (!this._rendered || !this._active || this._authStopped) {
			return;   // signed out: no automatic reloads until a manual refresh works again
		}
		if (this._busyUi()) {
			this._stale = true;
			return;
		}
		this._polls = (this._polls || 0) + 1;
		this._loadedAt = Kb.now();
		this.refresh(true);
	};

	/*
	 * The session expired (or the user signed out elsewhere): stop the automatic reloads - they would only fail, and
	 * must not keep trying in an unattended tab - and say so. A request that goes through again (e.g. Refresh after
	 * signing in) starts them again.
	 */
	proto._authLost = function () {
		this._authStopped = true;
		window.clearInterval(this._noopTimer);
		var me = this;
		window.setTimeout(function () {   // after the Classic code has shown its own error text
			if (me._authStopped) {
				me._setLoadStatus(me._m('errSessionExpired'), true);
			}
		}, 0);
	};
	proto._authBack = function () {
		this._authStopped = false;
		if (this._active) {
			this._startNoOp();
		}
	};
	var classicErrText = proto._errText;
	proto._errText = function (err) {
		return err && AUTH_LOST[err.code] ? this._m('errSessionExpired') : classicErrText.apply(this, arguments);
	};
	/* ---------- lifecycle: one board per session, attached to the page while it is shown ---------- */

	proto.attach = function (host) {
		var me = this;
		this._host = host;
		Kb.clear(host);
		if (!this._started) {
			this._started = true;
			host.appendChild(JtKb.el('div', 'JtKb-boot', t('loading')));
			// settings (zimlet user property), time zone and language in one request; then the Classic start-up
			soap('GetInfoRequest', { _jsns: 'urn:zimbraAccount', sections: 'props,prefs' }, function (err, r) {
				var props = {};
				if (!err && r) {
					var pa = (r.prefs && r.prefs._attrs) || {};
					tzId = pa.zimbraPrefTimeZoneId || null;
					serverLocale = pa.zimbraPrefLocale || null;
					var list = (r.props && r.props.prop) || [];
					for (var i = 0; i < list.length; i++) {
						if (list[i] && list[i].zimlet === PROP_ZIMLET) { props[list[i].name] = list[i]._content; }
					}
				}
				if (!tzId) {
					var a = account();
					tzId = (a.prefs && a.prefs.zimbraPrefTimeZoneId) || null;
				}
				me.__props = props;
				me.init();
				me._ready = true;
				if (me._host) {
					me.appLaunch(APP);
					me._layout();
				}
			});
			return;
		}
		if (!this._ready) {
			host.appendChild(JtKb.el('div', 'JtKb-boot', t('loading')));   // still starting: shown when ready
			return;
		}
		if (this._root) {
			host.appendChild(this._root);
		}
		this.appLaunch(APP);
		this._layout();
		this._checkDay();
		this._applyTheme();
	};

	proto.detach = function () {
		this._host = null;   // an open panel stays as it is (unsaved edits included) until the page is shown again
		this.appActive(APP, false);
	};

	/* ---------- the page: Classic render + what the Modern page needs ---------- */

	proto._render = function () {
		var me = this;
		classic.render.apply(this, arguments);
		var root = this._root;
		// narrow screens: one tab per column (tap to show it; drop a dragged card on it)
		this._colTabsEl = JtKb.el('div', 'JtKb-colTabs');
		this._colTabsEl.setAttribute('role', 'tablist');
		this._colTabsEl.setAttribute('aria-label', this._m('columnTabs'));
		root.insertBefore(this._colTabsEl, this._main);
		// a dragged card floats above everything: outside the client's layout (no transformed or clipping parent)
		this._floatEl = JtKb.el('div', 'JtKb-vars JtKb-float');
		document.body.appendChild(this._floatEl);
		this._initTouch();
		this._applyTheme();
		onThemeChange(function () {
			window.setTimeout(function () { me._applyTheme(); }, 60);
		});
		var relayout = function () { me._layout(); };
		window.addEventListener('resize', relayout, false);
		if (window.ResizeObserver) {
			new window.ResizeObserver(relayout).observe(root);
		}
		// Esc closes the side panel also when the focus is not inside it (asks first when there are unsaved changes)
		document.addEventListener('keydown', function (ev) {
			if (ev.keyCode !== 27 || !me._panel || !me._active || me._settingsEl || ev.defaultPrevented) {
				return;
			}
			var act = document.activeElement;
			if (act && (act.className === 'JtKb-quickInput' || (me._panelEl && me._panelEl.contains(act)))) {
				return;   // the Classic code handles Esc there
			}
			me._pGuard();
		}, false);
		var board0 = this._boardEl;
		var raf = null;
		board0.addEventListener('scroll', function () {
			if (!me._narrow || raf) {
				return;
			}
			raf = window.requestAnimationFrame(function () {
				raf = null;
				me._markShownTab();
			});
		}, { passive: true });
	};

	proto._setView = function (v) {
		classic.setView.apply(this, arguments);
		if (this._root) {
			var views = ['board', 'gantt', 'tags'];
			for (var i = 0; i < views.length; i++) {
				JtKb.toggleClass(this._root, 'JtKb-view-' + views[i], views[i] === this._view);
			}
		}
	};

	/* ---------- wide or narrow (phones: one column at a time, folded toolbar) ---------- */

	/* a phone also when it lies on its side and is wider than NARROW_PX: a touch screen whose short side is that of a
	   phone. By the screen, not the window: an on-screen keyboard or a low desktop window does not count. */
	proto._isPhone = function () {
		var s = window.screen, mq = window.matchMedia && window.matchMedia('(pointer: coarse)');
		return !!(mq && mq.matches && s && Math.min(s.width, s.height) <= JtKb.PHONE_PX);
	};

	proto._layout = function () {
		if (!this._root) {
			return;
		}
		var w = this._root.clientWidth || (this._host && this._host.clientWidth) || window.innerWidth;
		var narrow = w > 0 && w < JtKb.NARROW_PX, folded = narrow || (w > 0 && this._isPhone());
		if (narrow !== !!this._narrow || folded !== !!this._folded) {
			this._narrow = narrow;
			JtKb.toggleClass(this._root, 'JtKb-narrow', narrow);
			this._foldBar(folded);
			this._renderView();
		}
	};

	// phones: every column fills the screen, so none is collapsed and there is no collapse button
	// attachment uploads (/service/upload) carry the Modern client's current CSRF token
	proto._csrfToken = function () {
		return csrf();
	};
	proto._isCollapsed = function () {
		return this._narrow ? false : classic.isCollapsed.apply(this, arguments);
	};
	proto._collapseButton = function () {
		return this._narrow ? document.createElement('button') : classic.collapseButton.apply(this, arguments);
	};

	proto._renderBoard = function () {
		var shown = this._narrow ? this._shownCol() : null;
		classic.renderBoard.apply(this, arguments);
		this._renderColTabs();
		if (this._narrow && shown) {
			this._showColumn(shown, true);
		}
		this._markShownTab();
	};

	/* the column tabs (narrow screens): one per column on the board, with its count */
	proto._renderColTabs = function () {
		var me = this, bar = this._colTabsEl;
		if (!bar) {
			return;
		}
		JtKb.clear(bar);
		if (!this._narrow) {
			return;
		}
		var cols = this._boardEl.querySelectorAll('.JtKb-col');
		for (var i = 0; i < cols.length; i++) {
			(function (c) {
				var id = c.getAttribute('data-col');
				var nameEl = c.querySelector('.JtKb-colName'), countEl = c.querySelector('.JtKb-colTitle .JtKb-count');
				var b = me._button(bar, null, 'JtKb-colTab' + (JtKb.hasClass(c, 'JtKb-sharedIn') ? ' JtKb-colTabShared' : ''), null, function () {
					me._showColumn(id);
				});
				b.setAttribute('data-col', id);
				b.setAttribute('role', 'tab');
				JtKb.add(b, JtKb.el('span', 'JtKb-colTabName', nameEl ? nameEl.textContent : ''));
				if (countEl) {
					JtKb.add(b, JtKb.el('span', 'JtKb-count', countEl.textContent));
				}
			})(cols[i]);
		}
		var hint = JtKb.add(bar, JtKb.el('span', 'JtKb-hint JtKb-touchHint', this._m('touchHint')));
		hint.setAttribute('role', 'note');
	};

	/* the column shown on a narrow screen (the one nearest to the board's left edge) */
	proto._shownCol = function () {
		var bd = this._boardEl, cols = bd.querySelectorAll('.JtKb-col'), best = null, bestD = 1e9;
		var left = bd.getBoundingClientRect().left;
		for (var i = 0; i < cols.length; i++) {
			var d = Math.abs(cols[i].getBoundingClientRect().left - left - 8);
			if (d < bestD) {
				bestD = d;
				best = cols[i].getAttribute('data-col');
			}
		}
		return best;
	};

	proto._showColumn = function (id, instant) {
		var bd = this._boardEl;
		var c = bd.querySelector('.JtKb-col[data-col="' + String(id).replace(/["\\]/g, '') + '"]');
		if (!c) {
			return;
		}
		var x = c.offsetLeft - 8;
		if (instant || !bd.scrollTo) {
			bd.scrollLeft = x;
		} else {
			bd.scrollTo({ left: x, behavior: 'smooth' });
		}
		this._markShownTab(String(id));
	};

	proto._markShownTab = function (id) {
		if (!this._narrow || !this._colTabsEl) {
			return;
		}
		id = id || this._shownCol();
		var tabs = this._colTabsEl.querySelectorAll('.JtKb-colTab');
		for (var i = 0; i < tabs.length; i++) {
			var on = tabs[i].getAttribute('data-col') === id;
			JtKb.toggleClass(tabs[i], 'JtKb-on', on);
			tabs[i].setAttribute('aria-selected', on ? 'true' : 'false');
			if (on && this._colTabsEl.scrollWidth > this._colTabsEl.clientWidth && !(this._press && this._press.dragging)) {
				// the shown column's tab in the middle: its neighbours (the usual drop targets) stay in view
				var r = tabs[i].getBoundingClientRect(), br = this._colTabsEl.getBoundingClientRect();
				this._colTabsEl.scrollLeft += (r.left + r.width / 2) - (br.left + br.width / 2);
			}
		}
	};

	/* ---------- drag: column tabs as drop targets, the dragged card floats outside the client's layout ---------- */

	proto._beginDrag = function (press) {
		classic.beginDrag.apply(this, arguments);
		if (press.ghost && this._floatEl) {
			this._applyTheme();
			this._floatEl.appendChild(press.ghost);
		}
		var tabs = this._colTabsEl ? this._colTabsEl.querySelectorAll('.JtKb-colTab') : [];
		for (var i = 0; i < tabs.length; i++) {
			var tr = press.targets && press.targets[tabs[i].getAttribute('data-col')];
			if (tr && !tr.same) {
				JtKb.toggleClass(tabs[i], tr.ok ? 'JtKb-dropOk' : 'JtKb-dropNo', true);
			}
		}
	};

	proto._pressMove = function (ev, press) {
		classic.pressMove.apply(this, arguments);
		if (!press.dragging || !this._narrow || press.root !== this._boardEl) {
			return;
		}
		var x = ev.clientX, y = ev.clientY;
		var g = press.ghost;
		if (g) {
			g.style.display = 'none';
		}
		var under = document.elementFromPoint(x, y);
		if (g) {
			g.style.display = '';
		}
		var tab = JtKb.closest(under, 'JtKb-colTab', this._colTabsEl);
		if (press.overTab && press.overTab !== tab) {
			JtKb.toggleClass(press.overTab, 'JtKb-over', false);
		}
		press.overTab = tab;
		if (tab) {
			JtKb.toggleClass(tab, 'JtKb-over', true);
			var colEl = press.root.querySelector('.JtKb-col[data-col="' + String(tab.getAttribute('data-col')).replace(/["\\]/g, '') + '"]');
			if (press.overEl && press.overEl !== colEl) {
				JtKb.toggleClass(press.overEl, 'JtKb-over', false);
			}
			press.overEl = colEl;
		}
		// the column tabs scroll when the card is held at their left or right end
		var tr = this._colTabsEl.getBoundingClientRect();
		if (y >= tr.top && y <= tr.bottom) {
			if (x < tr.left + 32) {
				this._colTabsEl.scrollLeft -= 14;
			} else if (x > tr.right - 32) {
				this._colTabsEl.scrollLeft += 14;
			}
		}
	};

	proto._endDragUi = function (press) {
		classic.endDragUi.apply(this, arguments);
		if (press && press.ghost && press.ghost.parentNode) {
			press.ghost.parentNode.removeChild(press.ghost);
		}
		var tabs = this._colTabsEl ? this._colTabsEl.querySelectorAll('.JtKb-colTab') : [];
		for (var i = 0; i < tabs.length; i++) {
			JtKb.toggleClass(tabs[i], 'JtKb-dropOk', false);
			JtKb.toggleClass(tabs[i], 'JtKb-dropNo', false);
			JtKb.toggleClass(tabs[i], 'JtKb-over', false);
		}
		var me = this;
		window.setTimeout(function () {
			if (me._stale && me._active && !me._busyUi()) {
				me._autoRefresh();   // a reload that waited for the drag
			}
		}, 300);
	};

	// no hover card right after a touch (it is for mouse pointers)
	proto._showHover = function () {
		if (Kb.now() - (this._lastTouch || 0) < 1500) {
			return;
		}
		return classic.showHover.apply(this, arguments);
	};

	/* ---------- Gantt on phones: fixed narrow task-name column, no resizing ---------- */

	proto._gLeftW = function () {
		return this._narrow ? JtKb.GANTT_LEFT_NARROW : classic.gLeftW.apply(this, arguments);
	};
	// the name column's resize edge: a finger needs a wider grab area than the mouse (touch and hold there, then drag)
	proto._gOnNameEdge = function (t, x) {
		if (this._narrow) {
			return false;
		}
		if (Kb.now() - (this._lastTouch || 0) < 1500) {
			var left = JtKb.closest(t, 'JtKb-gLeft', this._gScroll);
			if (!left) {
				return false;
			}
			var r = left.getBoundingClientRect();
			return x >= r.right - 16 && x <= r.right + 2;
		}
		return classic.gOnNameEdge.apply(this, arguments);
	};
	proto._renderGantt = function () {
		var me = this;
		classic.renderGantt.apply(this, arguments);
		var sc = this._gScroll;
		if (sc && !sc._jtKbTouch) {
			sc._jtKbTouch = true;
			sc.addEventListener('touchstart', function (ev) {
				me._lastTouch = Kb.now();
				if (ev.touches.length === 1) {
					me._touchStart(ev.touches[0], ev.target, 'gantt');
				}
			}, { passive: true });
		}
	};

	/*
	 * ---------- touch -> the Classic mouse handling ----------
	 * Tap: mousedown + mouseup on the spot (the Classic code opens the task). Touch and hold (LONG_PRESS_MS): mousedown,
	 * then the finger's moves as mousemove and the release as mouseup (the Classic code drags, checks the targets and
	 * drops). A touch that moves before that is a scroll or a swipe and left to the browser. The page does not scroll
	 * while a card or a bar is being dragged.
	 */
	function mouse(type, target, x, y) {
		var ev;
		try {
			ev = new window.MouseEvent(type, { bubbles: true, cancelable: true, view: window, clientX: x, clientY: y,
				button: 0, buttons: type === 'mouseup' ? 0 : 1 });
		} catch (e) {
			ev = document.createEvent('MouseEvents');
			ev.initMouseEvent(type, true, true, window, 1, x, y, x, y, false, false, false, false, 0, null);
		}
		target.dispatchEvent(ev);
	}

	proto._initTouch = function () {
		var me = this;
		var start = function (ev) {
			me._lastTouch = Kb.now();
			if (ev.touches.length === 1) {
				me._touchStart(ev.touches[0], ev.target, 'board');
			}
		};
		this._boardEl.addEventListener('touchstart', start, { passive: true });
		if (this._tagsEl) {
			this._tagsEl.addEventListener('touchstart', start, { passive: true });
		}
		// a listener that can stop scrolling must be there before the touch starts (the browser decides then whether
		// it waits for the page): only while something is being dragged
		var block = function (ev) {
			if (ev.cancelable && me._touch && me._touch.armed) {
				ev.preventDefault();
			}
		};
		var els = [this._boardEl, this._tagsEl, this._ganttEl];
		for (var i = 0; i < els.length; i++) {
			if (els[i]) {
				els[i].addEventListener('touchmove', block, { passive: false });
				// no browser menu on a long press
				els[i].addEventListener('contextmenu', function (ev) {
					if (Kb.now() - (me._lastTouch || 0) < 1500) {
						ev.preventDefault();
					}
				}, false);
			}
		}
		// phones: swipe the side panel to the right to close it (asks first when there are unsaved changes)
		var sx = null, sy = 0;
		this._panelEl.addEventListener('touchstart', function (ev) {
			sx = null;
			var tg = ev.target;
			if (me._narrow && ev.touches.length === 1 && !/^(SELECT|TEXTAREA)$/.test(tg.tagName) &&
					!(tg.tagName === 'INPUT' && tg === document.activeElement)) {
				sx = ev.touches[0].clientX;
				sy = ev.touches[0].clientY;
			}
		}, { passive: true });
		this._panelEl.addEventListener('touchend', function (ev) {
			if (sx === null || !ev.changedTouches.length) {
				return;
			}
			var dx = ev.changedTouches[0].clientX - sx, dy = ev.changedTouches[0].clientY - sy;
			sx = null;
			if (dx > 90 && Math.abs(dy) < dx / 2 && me._panel) {
				me._pGuard();
			}
		}, { passive: true });
	};

	/* what a touch at <target> works on: a card (board / Tags view) or a Gantt bar, diamond, row or task name */
	proto._touchTarget = function (target, where) {
		if (!target || /^(INPUT|BUTTON|A|SELECT|TEXTAREA|LABEL)$/.test(target.tagName) || JtKb.closest(target, 'JtKb-colAdd', this._root)) {
			return null;
		}
		if (where === 'gantt') {
			return JtKb.closest(target, 'JtKb-gTaskName', this._gScroll) || JtKb.closest(target, 'JtKb-gBarEl', this._gScroll) ||
				JtKb.closest(target, 'JtKb-gMile', this._gScroll) || JtKb.closest(target, 'JtKb-gPlace', this._gScroll);
		}
		return JtKb.closest(target, 'JtKb-card', this._root);
	};

	proto._touchStart = function (touch, target, where) {
		var me = this, el = this._touchTarget(target, where);
		if (!el || this._touch) {
			return;
		}
		var tc = { tid: touch.identifier, x: touch.clientX, y: touch.clientY, lastX: touch.clientX, lastY: touch.clientY,
			t0: Kb.now(), el: el, target: target, armed: false };
		this._touch = tc;
		var find = function (ev) {
			var list = ev.changedTouches || [];
			for (var i = 0; i < list.length; i++) {
				if (list[i].identifier === tc.tid) {
					return list[i];
				}
			}
			return null;
		};
		var cleanup = function () {
			window.clearTimeout(tc.timer);
			document.removeEventListener('touchmove', move, { capture: true, passive: false });
			document.removeEventListener('touchend', end, true);
			document.removeEventListener('touchcancel', end, true);
			if (me._touch === tc) {
				me._touch = null;
			}
		};
		var move = function (ev) {
			var p = find(ev);
			if (!p) {
				return;
			}
			tc.lastX = p.clientX;
			tc.lastY = p.clientY;
			if (!tc.armed) {
				if (Math.abs(p.clientX - tc.x) + Math.abs(p.clientY - tc.y) > JtKb.TOUCH_SLOP) {
					cleanup();   // a scroll or a swipe: leave it to the browser
				}
				return;
			}
			if (ev.cancelable) {
				ev.preventDefault();
			}
			mouse('mousemove', document, p.clientX, p.clientY);
		};
		var end = function (ev) {
			var p = find(ev);
			if (!p) {
				return;
			}
			cleanup();
			if (tc.armed) {
				if (ev.cancelable) {
					ev.preventDefault();   // no mouse events / click from the browser after it
				}
				if (ev.type === 'touchcancel') {
					if (me._press) {
						me._press.cancelled = true;   // the Classic drop is skipped
					}
					mouse('mouseup', document, tc.x, tc.y);
					return;
				}
				mouse('mouseup', document, p.clientX, p.clientY);
				return;
			}
			if (ev.type === 'touchend' && Kb.now() - tc.t0 < JtKb.LONG_PRESS_MS + 600) {
				// a tap: the Classic click handling on the spot; the browser's own mouse events are suppressed
				if (ev.cancelable) {
					ev.preventDefault();
				}
				mouse('mousedown', tc.target, tc.x, tc.y);
				mouse('mouseup', document, tc.x, tc.y);
			}
		};
		tc.timer = window.setTimeout(function () {
			if (me._touch !== tc || me._prefs.dragEnabled === false) {
				return;   // dragging switched off: a long press is just a tap
			}
			tc.armed = true;
			mouse('mousedown', tc.target, tc.x, tc.y);
			if (where !== 'gantt') {
				// past the Classic drag threshold at once: the card lifts under the finger
				mouse('mousemove', document, tc.lastX + 4, tc.lastY + 4);
			}
			try {
				if (window.navigator.vibrate) { window.navigator.vibrate(15); }
			} catch (e) {
				// not allowed: no matter
			}
		}, JtKb.LONG_PRESS_MS);
		document.addEventListener('touchmove', move, { capture: true, passive: false });
		document.addEventListener('touchend', end, true);
		document.addEventListener('touchcancel', end, true);
	};

	/* ================================================================================ Modern client slots ==== */

	function getBoard() {
		if (!board) {
			board = new JtKb();
			// the browser test (tests/modern_test.py) needs the board object; it sets both flags itself before the page
			// loads. Never exposed otherwise.
			try {
				if (window.localStorage.getItem('jtKbTest') === '1' && window.sessionStorage.getItem('jtKbTest') === '1') {
					window.jtZbrKanban = board;
				}
			} catch (e) {
				// storage blocked: no test hook
			}
		}
		return board;
	}

	/* a slot function or component that throws renders nothing (and says so in the console) instead of breaking the
	   client's render. Only the call is wrapped: the hooks inside run in the same order as before. */
	function guarded(name, fn) {
		return function () {
			try {
				return fn.apply(this, arguments);
			} catch (e) {
				try { window.console.error('jt-zbr-kanban: ' + name + ' failed', e); } catch (e2) { /* no console */ }
				return null;
			}
		};
	}

	function useSlugs() {
		try { return zh.useClientConfig({ slugs: 'routes.slugs' }).slugs || {}; } catch (e) { return {}; }
	}

	/* "Kanban" tab below Calendar, next to Zimbra's own tab (Zimbra's tasks belong to its calendar as well) */
	var TAB_SLOT = 'slot::calendar-tab-item';
	function TabItem() {
		var slugs = useSlugs();
		var Item = zc.MenuItem;
		var label = [h('span', { class: 'JtKb-tabIcon', 'aria-hidden': 'true' }), t('tabLabel')];
		var href = '/' + (slugs.calendar || 'calendar') + '/' + ROUTE;
		if (!Item) {
			return h('a', { href: href, title: t('tabTooltip'), class: 'JtKb-tabLink' }, label);
		}
		return h(Item, { responsive: true, href: href, title: t('tabTooltip') }, label);
	}

	/* the page: a host element; the board is attached while the page is shown */
	function KanbanPage() {
		var ref = useRef(null);
		useEffect(function () {
			var b = null;
			try {
				b = getBoard();
				if (ref.current) {
					b.attach(ref.current);
				}
			} catch (e) {
				try { window.console.error('jt-zbr-kanban: page failed', e); } catch (e2) { /* no console */ }
			}
			return function () {
				try {
					if (b) { b.detach(); }
				} catch (e) {
					try { window.console.error('jt-zbr-kanban: page failed', e); } catch (e2) { /* no console */ }
				}
			};
		}, []);
		return h('div', { class: 'JtKb-page', ref: ref });
	}
	var SafeKanbanPage = guarded('page', KanbanPage);

	function Routes() {
		var slugs = useSlugs();
		// up to 1.2.4 the page was under Integrations: bookmarks and windows left open keep working
		return [h(SafeKanbanPage, { key: 'jt-zbr-kanban', path: '/' + (slugs.calendar || 'calendar') + '/' + ROUTE }),
			h(SafeKanbanPage, { key: 'jt-zbr-kanban-old', path: '/' + (slugs.integrations || 'integrations') + '/' + ROUTE })];
	}

	/* ---- styles ------------------------------------------------------------------------------------------------- */
	var CSS = __CSS__;

	/*
	 * Styles: through the client's context.styles.set() when it has one (the way a client with a Content Security
	 * Policy can permit) AND our own <style> in the page's <head>, as before. Checked on NE 10.1.22 (Modern client
	 * 4.50): set() puts an unscoped <style> in the top document's <head>, which also reaches the dragged card that
	 * floats in <body>. But the client loads all server zimlets as ONE bundle ("serverConsolidatedZimlets") with one
	 * shared styles object: <style id="zimlet-style-serverConsolidatedZimlets">, and every set() replaces its text -
	 * the last zimlet that calls set() wins (jt-zbr-ai, -doc, -pmg call it too). So set() alone could leave this
	 * zimlet without its styles; our own <style> keeps them. A client whose Content Security Policy refuses inline
	 * <style> elements leaves that copy without a sheet (.sheet is null): then, and only then (otherwise the cascade
	 * stays as before), the same CSS is adopted as a constructable stylesheet, which is not an inline style. It is made
	 * with the page's own CSSStyleSheet (a sheet from another frame is refused).
	 */
	function cssFallback() {
		var st = document.getElementById('jtzbrkanban-css');
		if (!st) {
			st = document.createElement('style');
			st.id = 'jtzbrkanban-css';
			st.textContent = CSS;
			document.head.appendChild(st);
		}
		try {
			if ((st.sheet && st.sheet.cssRules && st.sheet.cssRules.length) || window.__jtzbrkanbanSheet) { return; }
			if (typeof window.CSSStyleSheet !== 'function' || !document.adoptedStyleSheets) { return; }
			var sh = new window.CSSStyleSheet();
			sh.replaceSync(CSS);
			document.adoptedStyleSheets = document.adoptedStyleSheets.concat([sh]);
			window.__jtzbrkanbanSheet = true;
		} catch (e) { /* no styles */ }
	}

	var exports = {};
	exports.init = function () {
		var plugins = context.plugins;
		if (typeof h !== 'function' || typeof useRef !== 'function' || typeof useEffect !== 'function' ||
				!plugins || typeof plugins.register !== 'function') {
			try { window.console.warn('jt-zbr-kanban: this web client does not offer what the Modern zimlet needs - not loaded'); } catch (e) { /* no console */ }
			return;
		}
		var tab = guarded('tab', TabItem), routes = guarded('routes', Routes), tabDone = false;
		try {
			plugins.register(TAB_SLOT, tab);
			tabDone = true;
			plugins.register('slot::routes', routes);
		} catch (e) {
			try { window.console.error('jt-zbr-kanban: start failed', e); } catch (e2) { /* no console */ }
			// all or nothing: a tab without its route would lead nowhere, so take it back
			if (tabDone && typeof plugins.unregister === 'function') {
				try { plugins.unregister(TAB_SLOT, tab); } catch (e3) { /* keep going */ }
			}
			return;
		}
		if (context.styles && typeof context.styles.set === 'function') {
			try {
				context.styles.set(CSS);
			} catch (e) {
				// refused: our own <style> below
			}
		}
		try {
			cssFallback();
		} catch (e) {
			try { window.console.error('jt-zbr-kanban: styles failed', e); } catch (e2) { /* no console */ }
		}
	};
	return exports;
});
