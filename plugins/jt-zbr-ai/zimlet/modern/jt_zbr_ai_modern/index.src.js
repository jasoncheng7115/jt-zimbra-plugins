/*
 * jt-zbr-ai - Modern UI zimlet (Zimbra Modern web client): "AI check" bar above the message body
 * (slot message-body-top), and the "AI Search" page below Mail (slot email-tab-item + route
 * /email/jt-zbr-ai-search, 1.1.0). Same server side and behaviour as the Classic zimlet:
 *   click -> POST /service/extension/jt-zbr-ai {action: submit} (Zimbra session + CSRF token) -> background job on
 *   the mail server -> poll every 2 s -> fixed program checks and the AI assessment, shown separately.
 * This script never talks to the AI server and never does anything to the message.
 * Server texts are rendered as text by preact (no HTML).
 * Written by hand against the preact the Modern client hands to every zimlet (no build tool, no npm packages).
 * build.py fills in the texts, the styles and the version (the three placeholders below).
 * Source: https://github.com/jasoncheng7115/jt-zimbra-plugins (AGPL-3.0).
 */
/* global zimlet */
zimlet(function (context) {
	'use strict';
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
	// Fail closed: a client that hands out other shims (or none) gets no zimlet instead of a broken page; init() then
	// registers nothing (see ready()).
	var shims = (context && context.shims) || {};
	var preact = shims['preact'] || {};
	var hooks = shims['preact/hooks'] || {};
	var h = preact.createElement || preact.h;
	var useState = hooks.useState, useEffect = hooks.useEffect, useRef = hooks.useRef;
	var zc = shims['@zimbra-client/components'] || {};
	var zh = shims['@zimbra-client/hooks'] || {};

	/* ---- AI search: the part shared with the Classic zimlet (zimlet/core/search_core.js, inserted by build.py) ---- */
__SEARCH_CORE__

	/* inline Markdown that models put in plain-text answers: `code` and **bold**; a leading "- " or "# " is dropped.
	   Returns [kind, text] pieces; kind "" | "code" | "b". Unpaired marks stay as they are. Never HTML. */
	var mdParts = function(text) {
		var s = String(text == null ? "" : text).replace(/^\s*(?:#{1,6}\s+|[-*\u2022]\s+)/, "");
		var out = [], re = /`([^`\n]+)`|\*\*([^*\n]+)\*\*/g, last = 0, m;
		while ((m = re.exec(s))) {
			if (m.index > last) {
				out.push(["", s.slice(last, m.index)]);
			}
			out.push(m[1] !== undefined ? ["code", m[1]] : ["b", m[2]]);
			last = re.lastIndex;
		}
		if (last < s.length) {
			out.push(["", s.slice(last)]);
		}
		return out;
	};
	function md(text) {
		return mdParts(text).map(function (p, i) {
			return p[0] ? h(p[0] === 'code' ? 'code' : 'b', { key: i, class: p[0] === 'code' ? 'jtzbrai-code' : null }, p[1]) : p[1];
		});
	}

	var ENDPOINT = '/service/extension/jt-zbr-ai';
	var SOURCE_URL = 'https://github.com/jasoncheng7115/jt-zimbra-plugins/tree/main/plugins/jt-zbr-ai';
	var VERSION = '__VERSION__';
	// version a is newer than b; the server reports the installed package version, so a newer one means this page still runs the zimlet of an earlier release
	function newer(a, b) {
		var x = String(a || '').split(/[.-]/), y = String(b || '').split(/[.-]/);
		for (var i = 0; i < 3; i++) {
			var p = parseInt(x[i], 10) || 0, q = parseInt(y[i], 10) || 0;
			if (p !== q) { return p > q; }
		}
		return false;
	}
	var POLL_MS = 1000, LONG_WAIT_S = 60;   // 1 s: live progress while the answer streams
	var ITEM_ID = /^[1-9][0-9]{0,9}$/;

	/* ---- language ------------------------------------------------------------------------------------------- */
	var STRINGS = __STRINGS__;   // {en: {...}, zh_TW: {...}, ja: {...}}
	function account() {
		try { return (context.getAccount && context.getAccount()) || {}; } catch (e) { return {}; }
	}
	function lang() {
		var a = account();
		var l = String((a.prefs && a.prefs.zimbraPrefLocale) || a.zimbraPrefLocale || document.documentElement.lang || navigator.language || 'en')
			.replace('-', '_').toLowerCase();
		if (/^zh/.test(l)) { return 'zh_TW'; }
		return /^ja/.test(l) ? 'ja' : 'en';
	}
	function t(key, args) {
		var s = (STRINGS[lang()] && STRINGS[lang()][key]) || STRINGS.en[key];
		if (s === undefined) { return null; }
		if (args) {
			s = s.replace(/\{([A-Za-z0-9_]+)\}/g, function (m, k) { return args[k] !== undefined && args[k] !== null ? String(args[k]) : m; });
		}
		return s;
	}

	/* ---- light / dark (same detection as jt-zbr-pmg) -------------------------------------------------------- */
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
	function applyThemeClass() { document.documentElement.classList.toggle('jtzbrai-dark', isDark()); }
	/* calls cb when the client's theme attribute changes or, in device-theme mode, when the operating system switches
	   between light and dark (the client then changes its colours without touching data-theme); returns the remover */
	function onThemeChange(cb) {
		var mo = null, mq = null, later = function () { setTimeout(cb, 50); };
		try {
			mo = new window.MutationObserver(later);
			mo.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] });
		} catch (e) { mo = null; }
		try {
			mq = window.matchMedia ? window.matchMedia('(prefers-color-scheme: dark)') : null;
			if (mq && mq.addEventListener) { mq.addEventListener('change', later); }
			else if (mq && mq.addListener) { mq.addListener(later); }
		} catch (e) { mq = null; }
		return function () {
			try { if (mo) { mo.disconnect(); } } catch (e) { /* gone */ }
			try {
				if (mq && mq.removeEventListener) { mq.removeEventListener('change', later); }
				else if (mq && mq.removeListener) { mq.removeListener(later); }
			} catch (e) { /* gone */ }
		};
	}

	/* ---- server calls ---------------------------------------------------------------------------------------- */
	function csrf() {
		var v = null;
		try { v = window.localStorage.getItem('csrfToken'); } catch (e) { v = null; }
		return v || context.csrfToken || '';
	}
	function api(body) {
		return fetch(ENDPOINT, {
			method: 'POST',
			credentials: 'same-origin',
			headers: { 'Content-Type': 'application/json', 'X-Zimbra-Csrf-Token': csrf(), 'X-JtZbrAi': '1' },
			body: JSON.stringify(body)
		}).then(function (r) {
			return r.json().catch(function () { return null; }).then(function (d) { return { status: r.status, data: d }; });
		}, function () { return { status: 0, data: null }; });
	}

	/* ---- shared state: one entry per message, every bar showing that message re-renders -------------------- */
	var info = null, infoWaiters = [];
	var states = {}, listeners = [];
	function setState(id, st) {
		if (st && !st.form && states[id] && states[id].form) { st.form = states[id].form; }   // reply options survive
		states[id] = st;
		listeners.slice().forEach(function (f) { f(id); });
	}
	function loadInfo() {
		api({ action: 'info' }).then(function (r) {
			info = r.status === 200 && r.data ? r.data : { features: {} };
			infoWaiters.splice(0).forEach(function (f) { f(); });
		});
	}
	function fail(id, st, code, status) {
		setState(id, { phase: 'error', error: String(code), status: status || 0, view: st && st.view });
	}
	/* keys: "123" verdict, "t:123" whole thread, "h:123" correspondence history, "s:123" summary, "x:123" translation, "r:123" reply draft */
	function kindOf(key) { var m = /^([tsrxh]):/.exec(key); return m ? m[1] : 'v'; }
	function msgOf(key) { return key.replace(/^[tsrxh]:/, ''); }
	function defaultForm() { return { tone: 'formal', replyLang: 'auto', instruction: '' }; }
	function feature(name) { return !!(info && info.features && info.features[name]); }
	function start(id, fresh) {
		var st = { phase: 'running', view: { progress: kindOf(id) === 'h' ? 'searching' : 'queued', elapsed: 0 } };
		setState(id, st);
		if (kindOf(id) === 'h') {   // a mailbox search on the mail server, answered directly (no AI job)
			api({ action: 'history', msgId: msgOf(id) }).then(function (r) {
				if (states[id] !== st) { return; }
				if (r.status === 200 && r.data && r.data.addresses) { setState(id, { phase: 'done', result: r.data }); }
				else { fail(id, st, r.data && r.data.error ? r.data.error : (r.status ? 'internal' : 'network')); }
			});
			return;
		}
		var kind = kindOf(id), body = { action: 'submit', msgId: msgOf(id), lang: lang() };
		if (kind === 's') { body.feature = 'summary'; if (fresh) { body.fresh = true; } }
		else if (kind === 'x') { body.feature = 'translate'; body.target = (st.form && st.form.target) || lang(); }
		else if (kind === 'r') {
			var f = st.form || defaultForm();
			body.feature = 'reply'; body.tone = f.tone; body.replyLang = f.replyLang; body.instruction = f.instruction;
			if (f.audience === 'sender') { body.audience = 'sender'; }
		} else { body.feature = 'verdict'; body.scope = kind === 't' ? 'thread' : 'msg'; }
		api(body).then(function (r) {
			if (states[id] !== st) { return; }
			if (r.status === 202 && r.data && r.data.job) {
				st.job = r.data.job;
				poll(id, st);
			} else {
				fail(id, st, r.data && r.data.error ? r.data.error : (r.status ? 'internal' : 'network'));
			}
		});
	}
	function poll(id, st) {
		setTimeout(function () {
			if (states[id] !== st) { return; }   // cancelled or restarted: an old job
			api({ action: 'poll', job: st.job }).then(function (r) {
				if (states[id] !== st) { return; }
				if (r.status !== 200 || !r.data) {
					fail(id, st, r.data && r.data.error ? r.data.error : (r.status ? 'internal' : 'network'));
					return;
				}
				var d = r.data;
				if (d.state === 'done') {
					setState(id, { phase: 'done', result: d.result, view: d, job: st.job });
				} else if (d.state === 'error') {
					fail(id, { view: d }, d.error || 'internal', d.status);
				} else if (d.state === 'cancelled') {
					setState(id, { phase: 'cancelled', byAdmin: !!d.byAdmin });
				} else {
					var next = { phase: 'running', job: st.job, view: d };
					setState(id, next);
					poll(id, next);
				}
			});
		}, POLL_MS);
	}
	function cancel(id) {
		var st = states[id];
		setState(id, { phase: 'cancelled' });
		if (st && st.job) { api({ action: 'cancel', job: st.job }); }
	}

	/* ---- the bar --------------------------------------------------------------------------------------------- */
	/* bordered button with an icon (like the jt-zbr-pmg info bar); icon: ai, again, collapse, expand, cancel */
	function btn(cls, label, title, onClick, icon) {
		return h('button', { type: 'button', class: 'jtzbrai-btn ' + cls, title: title || undefined, onClick: onClick },
			icon ? h('span', { class: 'jtzbrai-ico jtzbrai-ico-' + icon, 'aria-hidden': 'true' }) : null, h('span', null, label));
	}
	function errorText(st) {
		var s = t('e_' + st.error) || t('e_internal');
		return st.status ? s + ' ' + t('e_status', { 0: st.status }) : s;
	}
	function stepText(v) {
		var lv = v.live || {};
		return v.progress === 'searching' ? t('stepSearching')
			: v.progress === 'thinking' ? t('stepThinking', { 0: v.elapsed || 0, 1: lv.think || 0 })
			: v.progress === 'writing' ? t('stepWriting', { 0: v.elapsed || 0, 1: (lv.think || 0) + (lv.answer || 0) })
			: v.progress === 'waiting_model' ? t('stepWaitingModel', { 0: v.elapsed || 0 })
			: v.progress === 'part' ? t('stepPart', { 0: v.part || 1, 1: v.parts || 1, 2: v.elapsed || 0 })
			: v.progress === 'reading' ? t('stepReading')
			: v.progress === 'checking' ? t('stepChecking')
			: v.progress === 'running' ? t('stepRunning') : t('stepQueued');
	}
	function msgLabel(r, no) {
		var list = (r.thread && r.thread.messages) || [], m = null;
		for (var i = 0; i < list.length; i++) { if (list[i].no === no) { m = list[i]; break; } }
		var who = m ? (m.name || m.from || '') : '';
		return t('msgNo', { 0: no }) + (who ? ' ' + who : '');
	}
	function foot(r, view, disclaimer) {
		var tokens = (view.inTokens || 0) + (view.outTokens || 0);
		return h('div', { class: 'jtzbrai-foot' },
			h('span', null, t('meta', { 0: r.model || view.model || '?', 1: r.seconds || view.elapsed || 0, 2: tokens })),
			h('span', null, t(disclaimer)),
			h('a', { class: 'jtzbrai-src', href: SOURCE_URL, target: '_blank', rel: 'noopener noreferrer', title: t('projectSite') }, 'AGPL-3.0'));
	}
	function chip(r, no) {
		var list = (r.thread && r.thread.messages) || [], m = null;
		for (var i = 0; i < list.length; i++) { if (list[i].no === no) { m = list[i]; break; } }
		return h('span', { class: 'jtzbrai-fmsg', title: m ? (m.name ? m.name + ' <' + m.from + '>' : m.from) + (m.date ? '  ' + m.date : '') : undefined },
			t('msgNo', { 0: no }));
	}
	function SummaryBody(props) {
		var r = props.result || {}, view = props.view || {}, s = r.summary || {}, th = r.thread || {};
		var secs = [['decisions', 'sum_decisions'], ['open_questions', 'sum_open_questions'], ['actions', 'sum_actions'], ['deadlines', 'sum_deadlines']];
		var any = false;
		var parts = secs.map(function (sec) {
			var list = s[sec[0]] || [];
			if (!list.length) { return null; }
			any = true;
			return h('div', { key: sec[0], class: 'jtzbrai-sec' }, h('div', { class: 'jtzbrai-h' }, t(sec[1])),
				h('ul', { class: 'jtzbrai-points' }, list.map(function (it, i) {
					var text = sec[0] === 'actions' ? (it.who ? (it.who === 'you' ? t('whoYou') : it.who) + t('colon') : '') + it.what + (it.due ? ' ' + t('dueTag', { 0: it.due }) : '')
						: sec[0] === 'deadlines' ? (it.date ? it.date + t('colon') : '') + it.what : it.text;
					return h('li', { key: i }, md(text), (it.msgs || []).map(function (no) { return [' ', chip(r, no)]; }));
				})));
		});
		return h('div', { class: 'jtzbrai-body' },
			s.overview ? h('div', { class: 'jtzbrai-overview' }, md(s.overview)) : null,
			parts,
			!s.overview && !any ? h('div', { class: 'jtzbrai-muted' }, t('sum_none')) : null,
			h('div', { class: 'jtzbrai-muted' }, t(th.total > 1 ? 'coverSummary' : 'coverSummaryOne', { 0: th.total || 1, 1: th.read || th.total || 1 })),
			th.parts > 1 ? h('div', { class: 'jtzbrai-muted' }, t('coverParts', { 0: th.parts })) : null,
			r.removed ? h('div', { class: 'jtzbrai-muted' }, t('sumRemoved', { 0: r.removed })) : null,
			foot(r, view, 'sumDisclaimer'));
	}
	function ReplyForm(props) {
		var key = props.k, st = states[key] || {};
		var f = st.form || (st.form = defaultForm());
		var sel = function (label, name, values) {
			return h('label', { class: 'jtzbrai-field' }, h('span', null, t(label)),
				h('select', { value: f[name], onChange: function (e) { f[name] = e.target.value; } },
					values.map(function (v) { return h('option', { key: v[0], value: v[0] }, t(v[1])); })));
		};
		var ta = null;
		return h('div', { class: 'jtzbrai-body jtzbrai-form' },
			h('div', { class: 'jtzbrai-formRow' },
				sel('tone', 'tone', [['formal', 'tone_formal'], ['friendly', 'tone_friendly'], ['concise', 'tone_concise']]),
				sel('replyLang', 'replyLang', [['auto', 'rl_auto'], ['zh_TW', 'rl_zh_TW'], ['en', 'rl_en'], ['ja', 'rl_ja']])),
			h('label', { class: 'jtzbrai-field jtzbrai-fieldWide' }, h('span', null, t('instruction')),
				h('textarea', { class: 'jtzbrai-instr', rows: 2, maxLength: 500, placeholder: t('instructionPh'), value: f.instruction,
					ref: function (e) { ta = e; }, onInput: function (e) { f.instruction = e.target.value; } })),
			h('div', { class: 'jtzbrai-formRow' },
				btn('jtzbrai-btn-main', t('btnGenerate'), null, function () { if (ta) { f.instruction = ta.value; } start(key); }, 'ai')));
	}
	/* the AI's translation of the draft into the user's language: text only, for reading (never in the draft);
	   expanded or collapsed, remembered in this browser */
	var REF_KEY = 'jtzbrai.replyReference';
	function refOpen(set) {
		try {
			if (set !== undefined) { window.localStorage.setItem(REF_KEY, set ? '1' : '0'); }
			return window.localStorage.getItem(REF_KEY) !== '0';
		} catch (e) { return set === undefined ? true : set; }
	}
	function Reference(props) {
		var open = refOpen(), body = null, ico = null, head = null;
		var show = function () {
			if (ico) { ico.className = 'jtzbrai-ico jtzbrai-ico-' + (open ? 'collapse' : 'expand'); }
			if (body) { body.style.display = open ? '' : 'none'; }
			if (head) { head.setAttribute('aria-expanded', open ? 'true' : 'false'); }
		};
		return h('div', { class: 'jtzbrai-ref' },
			h('button', { type: 'button', class: 'jtzbrai-refHead', title: t('replyReferenceTip'), 'aria-expanded': open ? 'true' : 'false',
				ref: function (e) { head = e; }, onClick: function () { open = refOpen(!open); show(); } },
				h('span', { class: 'jtzbrai-ico jtzbrai-ico-' + (open ? 'collapse' : 'expand'), 'aria-hidden': 'true', ref: function (e) { ico = e; } }),
				h('span', null, t('replyReference'))),
			h('div', { class: 'jtzbrai-refText', style: open ? undefined : { display: 'none' }, ref: function (e) { body = e; } }, props.text));
	}
	/* "a@b, c@d" or "a@b, c@d and 3 more" */
	function names(list, total) {
		var l = (list || []).slice(0, 3), n = Math.max(total || 0, (list || []).length) - l.length;
		return n > 0 ? t('replyAndMore', { 0: l.join(', '), 1: n }) : l.join(', ');
	}
	function ReplyBody(props) {
		var key = props.k, st = states[key] || {}, r = st.result || {};
		var text = st.edited != null ? st.edited : (r.body || '');
		var notice = function (msg) { setState(key, Object.assign({}, st, { notice: msg })); };
		var save = function (all) {
			return function () {
				api({ action: 'draft', msgId: msgOf(key), body: st.edited != null ? st.edited : (r.body || ''), all: all, lang: lang() }).then(function (res) {
					if (res.status === 200 && res.data && res.data.draftId) { notice(t('savedDraft')); }
					else { setState(key, Object.assign({}, st, { notice: null, saveError: (res.data && res.data.error) || 'internal' })); }
				});
			};
		};
		var rewrite = function (audience) {   // for other recipients: other earlier mail may be used, so a new draft
			return function () { st.form = Object.assign(st.form || defaultForm(), { audience: audience }); start(key); };
		};
		var copy = function () {
			var v = st.edited != null ? st.edited : (r.body || '');
			if (navigator.clipboard && navigator.clipboard.writeText) {
				navigator.clipboard.writeText(v).then(function () { notice(t('copied')); }, function () {});
			}
		};
		return h('div', { class: 'jtzbrai-body' },
			h('textarea', { class: 'jtzbrai-draft', rows: Math.min(18, Math.max(6, String(text).split('\n').length + 1)), value: text,
				onInput: function (e) { st.edited = e.target.value; } }),
			r.reference ? h(Reference, { text: String(r.reference) }) : null,
			r.removed ? h('div', { class: 'jtzbrai-muted' }, t('replyRemoved', { 0: r.removed })) : null,
			r.copiedEarlier ? h('div', { class: 'jtzbrai-note' }, t('replyCopied')) : null,
			r.replyTo ? h('div', { class: 'jtzbrai-note' }, t('replyToDiffers', { 0: r.replyTo, 1: r.sender || '?' })) : null,
			r.contextLimited ? h('div', { class: 'jtzbrai-muted' }, t('replyContextLimited', { 0: r.contextLimited, 1: names(r.contextBecause, r.contextBecauseTotal) })) : null,
			r.to && r.to.length ? h('div', { class: 'jtzbrai-muted' }, t('replyRecipients', { 0: r.to.join(', ') })) : null,
			!r.senderOnly && r.toAll && r.to && r.toAll.length > r.to.length ? h('div', { class: 'jtzbrai-muted' }, t('replyRecipientsAll', { 0: r.toAll.join(', ') })) : null,
			st.saveError ? h('div', { class: 'jtzbrai-error' }, t('e_' + st.saveError) || t('e_internal')) : null,
			h('div', { class: 'jtzbrai-formRow' },
				btn('jtzbrai-btn-main', t('btnSaveDraft'), t('btnSaveDraftTipModern'), save(false), 'reply'),
				r.senderOnly ? btn('', t('btnForAll'), t('btnForAllTip'), rewrite(''), 'again')
					: btn('', t('btnSaveDraftAll'), t('btnSaveDraftAllTipModern'), save(true), 'reply'),
				!r.senderOnly && r.senderOnlyHelps ? btn('', t('btnSenderOnly'), t('btnSenderOnlyTip'), rewrite('sender'), 'again') : null,
				btn('', t('btnCopy'), null, copy, 'copy')),
			foot(r, st.view || {}, 'replyDisclaimer'));
	}
	var TARGETS = ['zh_TW', 'en', 'ja', 'ko', 'zh_CN', 'vi', 'th', 'id', 'de', 'fr', 'es'];
	function TranslateTarget(props) {
		var key = props.k, st = states[key] || {};
		var f = st.form || (st.form = { target: lang() });
		return h('div', { class: 'jtzbrai-formRow jtzbrai-target' },
			h('label', { class: 'jtzbrai-field' }, h('span', null, t('translateTo')),
				h('select', { value: f.target, onChange: function (e) { f.target = e.target.value; if (st.phase === 'done') { start(key); } } },
					TARGETS.map(function (c) { return h('option', { key: c, value: c }, t('lang_' + c)); }))));
	}
	function TranslateBody(props) {
		var key = props.k, st = states[key] || {}, r = st.result || {};
		var copy = function () {
			var v = (r.subject ? r.subject + '\n\n' : '') + (r.text || '');
			if (navigator.clipboard && navigator.clipboard.writeText) {
				navigator.clipboard.writeText(v).then(function () { setState(key, Object.assign({}, st, { notice: t('copied') })); }, function () {});
			}
		};
		return h('div', { class: 'jtzbrai-body' },
			r.subject ? h('div', { class: 'jtzbrai-trSubject' }, r.subject) : null,
			h('div', { class: 'jtzbrai-trText' }, r.text || ''),
			r.source ? h('div', { class: 'jtzbrai-muted' }, t('trSource', { 0: r.source })) : null,
			r.truncated ? h('div', { class: 'jtzbrai-muted' }, t('trTruncated')) : null,
			r.removed ? h('div', { class: 'jtzbrai-muted' }, t('trRemoved', { 0: r.removed })) : null,
			h('div', { class: 'jtzbrai-formRow' }, btn('', t('btnCopy'), null, copy, 'copy')),
			foot(r, st.view || {}, 'trDisclaimer'));
	}
	/* correspondence history: per address, mail outside this conversation in the user's own mailbox */
	function day(ms) {
		if (!ms) { return ''; }
		var d = new Date(ms), p = function (n) { return (n < 10 ? '0' : '') + n; };
		return d.getFullYear() + '-' + p(d.getMonth() + 1) + '-' + p(d.getDate());
	}
	function HistoryBody(props) {
		var r = props.result || {}, list = r.addresses || [];
		return h('div', { class: 'jtzbrai-body jtzbrai-hist' },
			r.authFailed && r.authFailed.length ? h('div', { class: 'jtzbrai-note' }, t('histAuthFail', { 0: r.authFailed.join(', ') })) : null,
			r.ownFromNotSent ? h('div', { class: 'jtzbrai-note' }, t('histOwnFrom')) : null,
			!list.length && !r.ownFromNotSent ? h('div', { class: 'jtzbrai-muted' }, t('histSelf')) : null,
			list.map(function (a, i) {
				var total = (a.received || 0) + (a.sent || 0);
				return h('div', { key: i, class: 'jtzbrai-histAddr' },
					h('div', { class: 'jtzbrai-histHead' },
						h('b', null, t('histRole_' + a.role) || a.role),
						h('code', { class: 'jtzbrai-code' }, a.address),
						a.ownDomain ? h('span', { class: 'jtzbrai-muted' }, t('histOwnDomain')) : null),
					a.unsupported ? h('div', { class: 'jtzbrai-muted' }, t('histUnsupported'))
						: !total ? h('div', { class: 'jtzbrai-note' }, t(a.role === 'replyTo' ? 'histNoneReplyTo' : 'histNone'))
						: [h('div', { key: 'c', class: 'jtzbrai-histCount' }, t(a.capped ? 'histCountMore' : 'histCount', { 0: a.received || 0, 1: a.sent || 0 })),
							h('div', { key: 'd', class: 'jtzbrai-muted' }, t('histDates', { 0: day(a.first), 1: day(a.last) })),
							h('ul', { key: 'l', class: 'jtzbrai-histList' }, (a.recent || []).map(function (m, k) {
								return h('li', { key: k },
									h('span', { class: 'jtzbrai-histDate' }, day(m.date)),
									h('span', { class: 'jtzbrai-histDir jtzbrai-histDir-' + (m.dir === 'out' ? 'out' : 'in') }, t(m.dir === 'out' ? 'histOut' : 'histIn')),
									h('span', { class: 'jtzbrai-histSubj', title: m.subject || '' }, m.subject || t('histNoSubject')));
							}))],
					a.domain ? h('div', { class: 'jtzbrai-muted' }, a.domain.messages
						? t('histDomain', { 0: a.domain.name, 1: a.domain.senders, 2: a.domain.messages })
						: t('histDomainNone', { 0: a.domain.name })) : null);
			}),
			h('div', { class: 'jtzbrai-foot' }, h('span', null, t('histNote'))));
	}
	function ResultBody(props) {
		var r = props.result || {}, view = props.view || {}, ai = r.ai || {};
		var order = { high: 0, warn: 1, info: 2 };
		var findings = (r.findings || []).slice().sort(function (a, b) { return (a.level in order ? order[a.level] : 3) - (b.level in order ? order[b.level] : 3); });
		var tokens = (view.inTokens || 0) + (view.outTokens || 0);
		return h('div', { class: 'jtzbrai-body' },
			r.raisedByRules ? h('div', { class: 'jtzbrai-note' }, t('raisedByRules')) : null,
			// fixed checks: one compact section (findings in two columns when wide); the AI section full width below
			h('div', { class: 'jtzbrai-sec' },
				h('div', { class: 'jtzbrai-hrow' },
					h('span', { class: 'jtzbrai-h' }, t('rulesTitle')),
					findings.length ? null : h('span', { class: 'jtzbrai-muted' }, t('rulesNone'))),
				findings.length ? h('ul', { class: 'jtzbrai-findings' }, findings.map(function (f, i) {
					return h('li', { key: i, class: 'jtzbrai-f' },
						h('span', { class: 'jtzbrai-lvl jtzbrai-lvl-' + f.level }, t('lvl_' + f.level) || f.level),
						f.msg ? h('span', { class: 'jtzbrai-fmsg' }, msgLabel(r, f.msg)) : null,
						h('span', { class: 'jtzbrai-ftext' }, (t('f_' + f.id + (f.args && f.args.own === '*' ? '_hosted' : ''), f.args || {}) || f.id) + (f.args && f.args.quoted ? ' ' + t('inQuote') : '')));
				})) : null),
			h('div', { class: 'jtzbrai-sec' },
				h('div', { class: 'jtzbrai-hrow' },
					h('span', { class: 'jtzbrai-h' }, t('aiTitle')),
					h('span', { class: 'jtzbrai-aiv jtzbrai-aiv-' + ai.verdict },
						t('aiVerdict', { 0: t('verdict_' + ai.verdict), 1: t('conf_' + ai.confidence) }))),
				ai.reasons && ai.reasons.length ? h('ul', { class: 'jtzbrai-reasons' }, ai.reasons.map(function (x, i) { return h('li', { key: i }, md(x)); })) : null,
				ai.advice ? h('div', { class: 'jtzbrai-advice' }, h('b', null, t('aiAdvice') + ' '), md(ai.advice)) : null,
				ai.removed ? h('div', { class: 'jtzbrai-muted' }, t('aiRemoved', { 0: ai.removed })) : null,
				r.thread ? h('div', { class: 'jtzbrai-muted' }, t('coverThread', { 0: r.thread.total, 1: r.thread.aiRead }),
					r.thread.longer ? h('div', { class: 'jtzbrai-note' }, t('coverThreadLonger', { 0: r.thread.total })) : null)
					: r.quotedChars ? h('div', { class: 'jtzbrai-muted' }, t('coverQuoted', { 0: r.quotedChars })) : null,
				r.textTruncated ? h('div', { class: 'jtzbrai-muted' }, t('coverTruncated', { 0: r.textSent, 1: r.textChars })) : null,
				r.linksTotal ? h('div', { class: 'jtzbrai-muted' }, t('coverLinks', { 0: r.linksTotal })) : null),
			h('div', { class: 'jtzbrai-foot' },
				h('span', null, t('meta', { 0: r.model || view.model || '?', 1: r.seconds || view.elapsed || 0, 2: tokens })),
				h('span', null, t('disclaimer')),
				h('a', { class: 'jtzbrai-src', href: SOURCE_URL, target: '_blank', rel: 'noopener noreferrer', title: t('projectSite') }, 'AGPL-3.0')));
	}
	/* conversation size if the client knows it (1 when unknown) */
	function convSize(msg) {
		var c = msg && (msg.conversation || msg.conv);
		var n = c && (c.numMessages || c.messageCount || (c.messages && c.messages.length));
		// count unknown but part of a conversation: -1 ("check the thread" without a number)
		return n || (msg && msg.conversationId && !/^-/.test(String(msg.conversationId)) ? -1 : 1);
	}
	/* one block: key = message id, or "t:" + id for the whole thread */
	function block(key, convN) {
		var kind = kindOf(key), id = msgOf(key), verdictKind = kind === 'v' || kind === 't';
		var st = states[key] || { phase: 'idle' };
		var r = st.result || {};
		if (r.thread && r.thread.total) { convN = r.thread.total; }
		var many = convN > 1 || convN === -1;   // -1: a conversation of unknown size
		var withN = function (key) { return convN === -1 ? t(key + 'Any') : t(key, { 0: convN }); };
		// collapsed or not belongs to the message (shared with the "more" menu), not to this bar instance
		var hidden = !!st.hidden;
		var setHidden = function (v) { setState(key, Object.assign({}, st, { hidden: v })); };
		var actions = [];   // buttons on the right, as in the jt-zbr-pmg info bar
		var title = kind === 't' ? withN('barTitleThread') : kind === 's' ? (many ? withN('barTitleSummary') : t('barTitleSummaryOne'))
			: kind === 'r' ? t('barTitleReply') : kind === 'x' ? t('barTitleTranslate') : kind === 'h' ? t('barTitleHistory') : t('barTitle');
		var row = [h('span', { class: 'jtzbrai-brand' }, h('span', { class: 'jtzbrai-logo', 'aria-hidden': 'true' }), title)];
		var model = function () { row.push(h('span', { class: 'jtzbrai-model' }, t('modelTag', { 0: r.model || (st.view || {}).model || '?' }))); };
		if (st.phase === 'running') {
			var v = st.view || {};
			row.push(h('span', { class: 'jtzbrai-spin', 'aria-hidden': 'true' }), h('span', { class: 'jtzbrai-step', role: 'status' }, stepText(v)));
			if (v.progress === 'waiting_model' && (v.elapsed || 0) >= LONG_WAIT_S) { row.push(h('span', { class: 'jtzbrai-hint' }, t('stepWaitingLong'))); }
			actions.push(btn('', t('btnCancel'), null, function () { cancel(key); }, 'cancel'));
		} else if (st.phase === 'done') {
			if (verdictKind) {
				row.push(hidden ? btn('jtzbrai-pill jtzbrai-pill-' + r.verdict, t('verdict_' + r.verdict), t('btnExpand'), function () { setHidden(false); })
					: h('span', { class: 'jtzbrai-pill jtzbrai-pill-' + r.verdict }, t('verdict_' + r.verdict)));
			}
			if (kind !== 'h') { model(); }
			if (r.cached) { row.push(h('span', { class: 'jtzbrai-hint' }, t('cachedNote'))); }
			if (st.notice) { row.push(h('span', { class: 'jtzbrai-ok' }, st.notice)); }
			if (!hidden) {
				actions.push(btn('', t(kind === 's' ? 'btnAgainSummary' : kind === 'r' ? 'btnAgainReply' : kind === 'x' ? 'btnAgainTranslate' : kind === 'h' ? 'btnAgainHistory' : 'btnAgain'), null, function () {
					if (kind === 'r') { setState(key, Object.assign({}, st, { phase: 'form' })); } else { start(key, true); }
				}, 'again'), btn('', t('btnCollapse'), null, function () { setHidden(true); }, 'collapse'));
			} else {
				actions.push(btn('', t('btnExpand'), null, function () { setHidden(false); }, 'expand'));
			}
		} else if (verdictKind || kind === 's' || kind === 'x' || kind === 'h') {
			if (kind !== 'v' || feature('verdict')) {
				var main = kind === 't' ? ['btnThread', 'btnThreadTip'] : kind === 's' ? ['btnSummaryGo', 'btnSummaryTip']
					: kind === 'x' ? ['btnTranslateGo', 'btnTranslateTip'] : kind === 'h' ? ['btnHistoryGo', 'btnHistoryTip'] : ['btnVerdict', 'btnVerdictTip'];
				actions.push(btn('jtzbrai-btn-main', kind === 't' ? withN(main[0]) : t(main[0]), t(main[1]), function () { start(key); }, 'ai'));
			}
		}
		if (st.phase === 'cancelled') { row.push(h('span', { class: 'jtzbrai-hint' }, t(st.byAdmin ? 'cancelledByAdmin' : 'cancelled'))); }
		if (st.phase === 'error') { row.push(h('span', { class: 'jtzbrai-error', role: 'alert' }, errorText(st))); }
		if (kind === 'v') {
			if (newer(info.version, VERSION)) { row.push(h('span', { class: 'jtzbrai-hint' }, t('reload'))); }
			if (feature('verdict') && many && !states['t:' + id]) {
				actions.push(btn('', withN('btnThread'), t('btnThreadTip'), function () { start('t:' + id); }, 'ai'));
			}
			if (feature('history') && !states['h:' + id]) {
				actions.push(btn('', t('btnHistory'), t('btnHistoryTip'), function () { start('h:' + id); }, 'history'));
			}
			if (feature('summary') && !states['s:' + id]) {
				actions.push(btn('', t('btnSummary'), t('btnSummaryTip'), function () { start('s:' + id); }, 'summary'));
			}
			if (feature('translate') && !states['x:' + id]) {
				actions.push(btn('', t('btnTranslate'), t('btnTranslateTip'), function () { start('x:' + id); }, 'translate'));
			}
			if (feature('reply') && !states['r:' + id]) {
				actions.push(btn('', t('btnReply'), t('btnReplyTip'), function () { setState('r:' + id, { phase: 'form', form: defaultForm() }); }, 'reply'));
			}
		} else {
			actions.push(btn('', t('btnClose'), null, function () {
				if (st.phase === 'running') { cancel(key); }
				delete states[key];
				setState(id, states[id]);   // re-render the message bar (its button comes back)
			}, 'close'));
		}
		row.push(h('span', { class: 'jtzbrai-actions' }, actions));
		var body = null;
		if (st.phase === 'done' && !hidden) {
			body = verdictKind ? h(ResultBody, { result: st.result, view: st.view }) : kind === 's' ? h(SummaryBody, { result: st.result, view: st.view })
				: kind === 'x' ? h(TranslateBody, { k: key }) : kind === 'h' ? h(HistoryBody, { result: st.result }) : h(ReplyBody, { k: key });
		} else if (kind === 'r' && (st.phase === 'form' || st.phase === 'error' || st.phase === 'cancelled')) {
			body = h(ReplyForm, { k: key });
		}
		return h('div', { key: key, class: 'jtzbrai jtzbrai-' + st.phase + ' jtzbrai-k-' + kind + (kind === 't' ? ' jtzbrai-thread' : '')
				+ (verdictKind && st.phase === 'done' ? ' jtzbrai-r-' + r.verdict : '') },
			h('div', { class: 'jtzbrai-row' }, row),
			kind === 'x' && st.phase !== 'running' && !hidden ? h(TranslateTarget, { k: key }) : null,
			st.phase === 'running' && st.view && st.view.live && st.view.live.preview
				? h('div', { class: 'jtzbrai-live' }, h('div', { class: 'jtzbrai-liveLabel' }, t('liveLabel')),
					h('div', { class: 'jtzbrai-liveText' }, st.view.live.preview)) : null,
			body);
	}
	function AiBar(props) {
		var msg = props.emailData || {};
		var id = String(msg.id || '');
		var s1 = useState(0), setTick = s1[1];
		useEffect(function () {
			var f = function (changed) { if (changed === '*' || msgOf(String(changed)) === id) { setTick(function (x) { return x + 1; }); } };
			listeners.push(f);
			if (!info) { infoWaiters.push(function () { f('*'); }); }
			return function () { listeners = listeners.filter(function (g) { return g !== f; }); };
		}, [id]);
		var draft = msg.flags && String(msg.flags).indexOf('d') >= 0;
		if (!info || !(feature('verdict') || feature('summary') || feature('reply') || feature('translate') || feature('history')) || !ITEM_ID.test(id) || draft) { return null; }
		var n = convSize(msg);
		return h('div', { class: 'jtzbrai-bars' }, block(id, n),
			['t', 'h', 's', 'x', 'r'].map(function (k) { return states[k + ':' + id] ? block(k + ':' + id, n) : null; }));
	}

	/* ---- "AI check" in the message "more" menu: starts the check, or expands an earlier result -------------- */
	function runFromMenu(key) {
		var st = states[key];
		if (kindOf(key) === 'r') { if (!st) { setState(key, { phase: 'form', form: defaultForm() }); } }
		else if (!st || (st.phase !== 'running' && st.phase !== 'done')) { start(key); }
		if (states[key] && states[key].phase === 'done' && states[key].hidden) { setState(key, Object.assign({}, states[key], { hidden: false })); }
	}
	function MoreMenu(props) {
		var msg = props.emailData || {};
		var id = String(msg.id || '');
		var draft = msg.flags && String(msg.flags).indexOf('d') >= 0;
		if (!zc.ActionMenuItem || !info || !ITEM_ID.test(id) || draft) { return null; }
		var icon = function () { return h('span', { class: 'jtzbrai-logo', 'aria-hidden': 'true' }); };
		var items = [];
		if (feature('verdict')) {
			items.push(h(zc.ActionMenuItem, { icon: icon(), onClick: function () { runFromMenu(id); } }, t('btnVerdict')));
			if (convSize(msg) !== 1) { items.push(h(zc.ActionMenuItem, { icon: icon(), onClick: function () { runFromMenu('t:' + id); } }, t('menuThread'))); }
		}
		if (feature('history')) { items.push(h(zc.ActionMenuItem, { icon: icon(), onClick: function () { runFromMenu('h:' + id); } }, t('menuHistory'))); }
		if (feature('summary')) { items.push(h(zc.ActionMenuItem, { icon: icon(), onClick: function () { runFromMenu('s:' + id); } }, t('menuSummary'))); }
		if (feature('translate')) { items.push(h(zc.ActionMenuItem, { icon: icon(), onClick: function () { runFromMenu('x:' + id); } }, t('menuTranslate'))); }
		if (feature('reply')) { items.push(h(zc.ActionMenuItem, { icon: icon(), onClick: function () { runFromMenu('r:' + id); } }, t('chooseReply'))); }
		if (!items.length) { return null; }
		return zc.ActionMenuGroup ? h(zc.ActionMenuGroup, null, items) : items;
	}

	/* ================================================================================ AI search page (1.1.0) ==== */
	/*
	 * The same flow as the Classic tab (jt_zbr_ai_search.js): the user's sentence -> background AI job on the mail
	 * server (only the sentence, today's date and the time zone go to the AI) -> criteria as chips (change, remove, add)
	 * -> every change searches again on the mail server without the AI (it validates the criteria, looks up names and
	 * builds the query itself) -> one page of results from the user's own mailbox. One state for the page, kept while
	 * the user is elsewhere in the client. Server texts are rendered as text by preact (no HTML).
	 */
	var SROUTE = 'jt-zbr-ai-search';
	var AMOUNT_WAIT_MS = 30000;   // 1.2.3: the server stops after 10 s; without an answer page 1 is shown
	var TIMES = String.fromCharCode(215);
	var S = { phase: 'idle', text: '', inputText: null, job: null, view: null, interp: null, criteria: null, page: null, error: null,
		status: 0, editing: null, bad: false, seq: 0, relax: null, menu: null, help: false, editWords: null,
		amount: null, base: null, baseSort: '', pending: false };
	var sInputEl = null;
	var sListeners = [];
	function sNotify() { sListeners.slice().forEach(function (f) { f(); }); }
	/* the per-user settings of the page: the zimlet user property "searchPrefs" of jt_zbr_ai (shared with Classic) */
	var sPrefs = JtAiSearchCore.prefs(null), sPrefsLoaded = false;
	function soap(name, ns, body) {
		var env = { Header: { context: { _jsns: 'urn:zimbra' } }, Body: {} };
		body._jsns = ns;
		env.Body[name] = body;
		return fetch('/service/soap/' + name, { method: 'POST', credentials: 'same-origin',
			headers: { 'Content-Type': 'application/json', 'X-Zimbra-Csrf-Token': csrf() }, body: JSON.stringify(env) })
			.then(function (r) { return r.json(); }).catch(function () { return null; });
	}
	/* read once; a change before the stored prefs are known is kept and merged into them, so the Classic client's settings
	   (markRead, sash) are never overwritten with defaults */
	var sPrefsReady = false, sPending = {};
	function sLoadPrefs() {
		if (sPrefsLoaded) { return; }
		sPrefsLoaded = true;
		soap('GetInfoRequest', 'urn:zimbraAccount', { sections: 'props' }).then(function (j) {
			var info = j && j.Body && j.Body.GetInfoResponse;
			if (!info) { sPrefsLoaded = false; return; }   // not known: nothing is written
			var props = (info.props && info.props.prop) || [];
			for (var i = 0; i < props.length; i++) {
				if (props[i].zimlet === 'jt_zbr_ai' && props[i].name === 'searchPrefs') { sPrefs = JtAiSearchCore.prefs(props[i]._content); }
			}
			sPrefsReady = true;
			var changed = false;
			for (var k in sPending) { if (sPending.hasOwnProperty(k)) { sPrefs[k] = sPending[k]; changed = true; } }
			sPending = {};
			if (changed) { sSavePrefs(); }
			sNotify();
		});
	}
	function sSavePrefs() {
		soap('ModifyPropertiesRequest', 'urn:zimbraAccount', { prop: [{ zimlet: 'jt_zbr_ai', name: 'searchPrefs', _content: JSON.stringify(sPrefs) }] });
	}
	function sSort() { return S.sort || sPrefs.sort; }   // 1.2.2: the current search's sort
	function sSetPref(key, value) {
		sPrefs[key] = value;
		if (!sPrefsReady) { sPending[key] = value; sLoadPrefs(); return; }
		sSavePrefs();
	}
	function sTz() {
		var a = account(), z = String((a.prefs && a.prefs.zimbraPrefTimeZoneId) || a.zimbraPrefTimeZoneId || '');
		return /^[A-Za-z][A-Za-z0-9_+\-]*(\/[A-Za-z0-9_+\-]+){0,2}$/.test(z) ? z : JtAiSearchCore.timeZone();
	}
	function sErr(code, status) { return errorText({ error: String(code), status: status || 0 }); }
	function sAsk(text, anyway) {
		text = JtAiSearchCore.trim(text);
		if (!text || S.phase === 'interpreting') { return; }
		if (text.length > JtAiSearchCore.MAX_TEXT) { S.error = 'text'; sNotify(); return; }
		var seq = ++S.seq;
		S.phase = 'interpreting'; S.text = text; S.inputText = null; S.error = null; S.status = 0; S.interp = null; S.page = null;
		S.criteria = null; S.editing = null; S.relax = null; S.hints = []; S.sigAll = false; S.companyText = false; S.companyCount = null; S.view = { progress: 'queued', elapsed: 0 };
		JtAiSearchCore.amountReset(S);
		if (anyway !== true) { S.sort = 'dateDesc'; }   // 1.2.2: a new sentence starts newest first (this search only; the saved choice stays)
		if (S.menu) { sCloseMenu(false); }
		sNotify();
		api(JtAiSearchCore.interpretBody(text, lang(), sTz(), anyway === true)).then(function (r) {
			if (S.seq !== seq) { return; }
			if (r.status === 202 && r.data && r.data.job) { S.job = r.data.job; sPoll(seq); }
			else { sFail(seq, r.data && r.data.error ? r.data.error : (r.status ? 'internal' : 'network'), 0); }
		});
	}
	function sPoll(seq) {
		setTimeout(function () {
			if (S.seq !== seq) { return; }
			api({ action: 'poll', job: S.job }).then(function (r) {
				if (S.seq !== seq) { return; }
				var d = r.data;
				if (r.status !== 200 || !d) { sFail(seq, d && d.error ? d.error : (r.status ? 'internal' : 'network'), 0); }
				else if (d.state === 'done' && d.result && d.result.criteria) {
					S.job = null; S.view = d; S.interp = d.result; S.criteria = JtAiSearchCore.copy(d.result.criteria);
					S.hints = JtAiSearchCore.hints(d.result.hints);
					sSearch(0, true);
				} else if (d.state === 'error') { sFail(seq, d.error || 'internal', d.status); }
				else if (d.state === 'cancelled') { S.job = null; S.phase = 'idle'; S.error = d.byAdmin ? 'admin_cancelled' : null; sNotify(); }
				else { S.view = d; sNotify(); sPoll(seq); }
			});
		}, POLL_MS);
	}
	function sFail(seq, code, status) {
		if (S.seq !== seq) { return; }
		S.job = null; S.phase = 'idle'; S.error = String(code); S.status = status || 0;
		sNotify();
	}
	function sCancel() {
		S.seq++;
		if (S.job) { api({ action: 'cancel', job: S.job }); }
		S.job = null; S.phase = S.criteria ? 'done' : 'idle';
		sNotify();
	}
	/* one page; the server relaxes the criteria when nothing is found (S.relax null), not for "Exact matches only" ("none");
	   the next pages of a relaxed result name its steps */
	/* 1.2.3: a request of the search page; asked again shortly while the mail server still ends the one before */
	function sRequest(body, seq, tries) {
		return api(body).then(function (r) {
			var wait = JtAiSearchCore.retryAfter(r.status, tries);
			if (!wait || S.seq !== seq) { return r; }
			return new Promise(function (done) { setTimeout(done, wait); }).then(function () { return S.seq === seq ? sRequest(body, seq, tries + 1) : r; });
		});
	}
	function sSearch(offset, first, keepEdit) {
		var seq = ++S.seq, sort = sSort(), ids, body;
		if (!keepEdit) {   // 1.2.3: kept when the search follows an amount check (an editor the user opened meanwhile stays)
			S.editing = null; S.bad = false; S.editWords = null;
			if (S.menu) { sCloseMenu(false); }
		}
		if (!S.criteria || JtAiSearchCore.isEmpty(S.criteria)) { S.phase = 'done'; S.page = null; sNotify(); return; }
		ids = JtAiSearchCore.searchIds(S);   // 1.2.3: the mails with a matching amount (their page, in any sort), else the criteria
		body = JtAiSearchCore.searchStart(S, offset, sTz(), sort, first, ids);
		sNotify();
		sRequest(body, seq, 0).then(function (r) {
			if (S.seq !== seq) { return; }
			if (JtAiSearchCore.searchDone(S, r.status, r.data, offset, sort, ids) === 'scan') { sCheckAmounts(); }   // page 1 is drawn after the check
			else { sNotify(); }
		});
	}
	/* 1.2.3: the server reads the amounts of the mails found (the newest 200, or the next 200); then the page to show */
	function sCheckAmounts() {
		var seq = ++S.seq, timer = null, body = JtAiSearchCore.amountStart(S, sTz());
		var done = function (status, d) {
			clearTimeout(timer);
			if (S.seq !== seq) { return; }
			S.seq++;   // answered (or given up): a late answer is not used
			sAmountNext(JtAiSearchCore.amountDone(S, status, d, sSort()), true);
		};
		timer = setTimeout(function () { done(0, null); }, AMOUNT_WAIT_MS);
		sNotify();
		sRequest(body, seq, 0).then(function (r) { done(r.status, r.data); });
	}
	/* what follows a check or a button of its line: another check, a search, or drawing the page that is loaded already */
	function sAmountNext(next, keepEdit) {
		if (next === 'scan') { sCheckAmounts(); }
		else if (next === 'search') { sSearch(0, false, keepEdit); }
		else if (next === 'draw') { sNotify(); }
	}
	function sChange(c) {
		if (!c) { S.bad = true; sNotify(); return false; }
		S.criteria = c;
		S.relax = null;   // changed criteria: relaxed again when nothing is found
		JtAiSearchCore.amountReset(S);
		sSearch(0);
		return true;
	}
	function sSetRelax(mode) { S.relax = mode; JtAiSearchCore.amountReset(S); sSearch(0); }
	/* 1.2.0: "Search anyway": the sentence as plain keywords, searched at once (no second AI call), labelled as such */
	function sAnyway() {
		S.interp = { keywordSearch: true, notes: [], hints: [] }; S.hints = []; S.relax = null; JtAiSearchCore.amountReset(S);
		S.criteria = JtAiSearchCore.keywordCriteria(S.text);
		if (JtAiSearchCore.isEmpty(S.criteria)) {   // nothing to search for: said so (no request)
			S.interp = { keywordNone: true, notes: [], hints: [] }; S.criteria = null; S.page = null; S.phase = 'done'; sNotify(); return;
		}
		sSearch(0, false);
	}

	/* ---- a menu in the client's style (own, accessible): a pill button and a list of items; one open at a time ---- */
	var sMenuOff = null;
	function sCloseMenu(focusBack) {
		var m = S.menu;
		S.menu = null;
		if (sMenuOff) { sMenuOff(); sMenuOff = null; }
		sNotify();
		if (focusBack && m) {
			setTimeout(function () { try { var b = document.getElementById(m.id); if (b) { b.focus(); } } catch (e) { /* gone */ } }, 0);
		}
	}
	function sOpenMenu(id, items, onPick, kb) {
		if (S.menu && S.menu.id === id) { sCloseMenu(true); return; }
		if (sMenuOff) { sMenuOff(); sMenuOff = null; }
		var first = 0;
		while (first < items.length && (items[first].sep || items[first].enabled === false)) { first++; }
		S.menu = { id: id, items: items, onPick: onPick, active: kb ? first : -1 };
		// a click elsewhere closes it (the listener is removed when the menu closes)
		var away = function (e) {
			var box = document.getElementById(id + '-menu'), b = document.getElementById(id);
			if ((box && box.contains(e.target)) || (b && b.contains(e.target))) { return; }
			sCloseMenu(false);
		};
		// Esc closes it wherever the focus is (also when it was opened with the mouse and the focus stayed on the pill)
		var esc = function (e) { if (e.keyCode === 27) { e.preventDefault(); sCloseMenu(true); } };
		try {
			document.addEventListener('mousedown', away, true);
			document.addEventListener('keydown', esc, true);
			sMenuOff = function () { document.removeEventListener('mousedown', away, true); document.removeEventListener('keydown', esc, true); };
		} catch (e) { /* no document */ }
		sNotify();
		if (kb) { setTimeout(sFocusActive, 0); }
	}
	function sFocusActive() {
		try {
			var m = S.menu, el = m && document.getElementById(m.id + '-item-' + m.active);
			if (el) { el.focus(); }
		} catch (e) { /* gone */ }
	}
	function sMenuKey(e) {
		var m = S.menu, n, i;
		if (!m) { return; }
		if (e.keyCode === 27) { e.preventDefault(); sCloseMenu(true); return; }
		if (e.keyCode === 40 || e.keyCode === 38) {
			e.preventDefault();
			n = m.items.length;
			for (i = 1; i <= n; i++) {
				var k = (m.active + (e.keyCode === 40 ? i : -i) + n * 2) % n;
				if (!m.items[k].sep && m.items[k].enabled !== false) { m.active = k; break; }
			}
			sNotify();
			setTimeout(sFocusActive, 0);
		}
	}
	/* the pill that opens a menu: click, or Enter / Space / Arrow down */
	function SMenuButton(props) {
		var id = props.id, open = !!(S.menu && S.menu.id === id);
		return h('span', { class: 'jtzbrai-s-menuWrap' },
			h('button', { type: 'button', id: id, class: 'jtzbrai-s-pill ' + (props.cls || ''), title: props.title || undefined,
				'aria-label': props.aria || undefined, 'aria-haspopup': 'menu', 'aria-expanded': open ? 'true' : 'false', disabled: !!props.disabled,
				onClick: function () { props.open(false); },
				onKeyDown: function (e) {
					if (e.keyCode === 27 && S.menu && S.menu.id === id) { e.preventDefault(); sCloseMenu(true); }
					else if (e.keyCode === 13 || e.keyCode === 32 || e.keyCode === 40) { e.preventDefault(); props.open(true); }
				} },
				props.icon ? h('span', { class: 'jtzbrai-ico jtzbrai-ico-' + props.icon, 'aria-hidden': 'true' }) : null,
				h('span', { class: 'jtzbrai-s-pillText' }, props.label),
				h('span', { class: 'jtzbrai-ico jtzbrai-ico-down', 'aria-hidden': 'true' })),
			open ? h(SMenuList, null) : null);
	}
	function SMenuList() {
		var m = S.menu;
		if (!m) { return null; }
		return h('div', { id: m.id + '-menu', class: 'jtzbrai-s-menu', role: 'menu', onKeyDown: sMenuKey },
			m.items.map(function (it, i) {
				if (it.sep) { return h('div', { key: 's' + i, class: 'jtzbrai-s-menuSep', role: 'separator' }); }
				return h('button', { key: 'i' + i, id: m.id + '-item-' + i, type: 'button', role: it.radio ? 'menuitemradio' : 'menuitem',
					'aria-checked': it.radio ? (it.checked ? 'true' : 'false') : undefined, disabled: it.enabled === false, 'data-value': String(it.value),
					class: 'jtzbrai-s-menuItem' + (i === m.active ? ' jtzbrai-s-menuActive' : '') + (it.checked ? ' jtzbrai-s-menuChecked' : ''),
					tabIndex: i === m.active ? 0 : -1,
					onClick: function () { var f = m.onPick; sCloseMenu(true); f(it.value); } },
					h('span', { class: 'jtzbrai-ico jtzbrai-ico-' + (it.radio ? (it.checked ? 'check' : 'none') : it.icon || 'none'), 'aria-hidden': 'true' }),
					h('span', null, it.label));
			}));
	}

	/* addresses inside the client: its base path (e.g. /modern) and route names come from the client */
	function useSlugs() {
		try { return (zh.useClientConfig && zh.useClientConfig({ slugs: 'routes.slugs' }).slugs) || {}; } catch (e) { return {}; }
	}
	function basePath(slugs) {
		var p = String(window.location.pathname || ''), i = p.indexOf('/' + SROUTE);
		var base = i > 0 ? p.substring(0, p.lastIndexOf('/', i - 1)) : '';   // without the area's name before the route
		return /^(\/[A-Za-z0-9._-]+)*$/.test(base) ? base : '';   // a plain path only (it goes into links)
	}
	/* the message in the client: /email/<folder path, each segment encoded>/message/<id>. (No "Open in Mail" here: the
	   Modern client keeps its search terms in its own state, not in the address, and offers zimlets no documented way to
	   run a search; the Classic tab has the button.) */
	function messageHref(slugs, row) {
		var segs = String(row.path || '').split('/').filter(function (x) { return x !== ''; });
		var path = segs.length ? segs.map(function (x) { return encodeURIComponent(x); }).join('/') : 'Inbox';
		return basePath(slugs) + '/' + (slugs.email || 'email') + '/' + path + '/' + (slugs.message || 'message') + '/'
			+ encodeURIComponent(JtAiSearchCore.itemId(row) || '');
	}

	/* "AI Search" tab below Mail, next to Zimbra's own tab; nothing for users without the feature */
	function SearchTab() {
		var s1 = useState(0), setTick = s1[1];
		useEffect(function () {
			if (!info) { infoWaiters.push(function () { setTick(function (x) { return x + 1; }); }); }
		}, []);
		var slugs = useSlugs();
		if (!info || !feature('search')) { return null; }
		var href = basePath(slugs) + '/' + (slugs.email || 'email') + '/' + SROUTE;
		var label = [h('span', { key: 'i', class: 'jtzbrai-s-tabIcon', 'aria-hidden': 'true' }), t('s_tab')];
		if (!zc.MenuItem) { return h('a', { href: href, title: t('s_tabTip'), class: 'jtzbrai-s-tabLink' }, label); }
		return h(zc.MenuItem, { responsive: true, href: href, title: t('s_tabTip') }, label);
	}

	/* a criterion: its label (click to change: fixed choices open a menu, words and names an editor) and a remove button */
	function SChip(props) {
		var chip = props.chip;
		var editing = S.editing && S.editing.field === chip.field && S.editing.index === chip.index;
		if (editing) { return h(SEditor, { chip: chip }); }
		var label = JtAiSearchCore.label(chip, function (k) { return t(k); });
		var fixed = chip.kind === 'tri' || chip.kind === 'folder' || chip.kind === 'match';
		var mid = 'jtzbrai-s-chip-' + chip.field + '-' + chip.index;
		var warn = JtAiSearchCore.chipHint(S.hints, chip), off = JtAiSearchCore.amountOff(S.criteria, chip);   // off: the amount with "Match any"
		return h('span', { class: 'jtzbrai-s-chip jtzbrai-s-chip-' + chip.field + (JtAiSearchCore.isExclusion(chip.field) ? ' jtzbrai-s-chip-exclude' : '')
			+ (props.relaxed ? ' jtzbrai-s-chip-relaxed' : '') + (warn ? ' jtzbrai-s-chip-warn' : '') + (off ? ' jtzbrai-s-chip-off' : '') },
			warn ? h('span', { class: 'jtzbrai-ico jtzbrai-ico-warn', 'aria-hidden': 'true' }) : null,
			h('button', { type: 'button', id: mid, class: 'jtzbrai-s-chipText',
				title: off ? t('s_amountOffTip') : warn ? t('s_hint_' + warn.code, { 0: warn.value }) : props.relaxed ? t('s_relaxedChip') : t('s_editTip'),
				'aria-haspopup': fixed ? 'menu' : undefined,
				onClick: function () {
					if (fixed) { sOptionsMenu(chip, mid, false); } else { S.editing = { field: chip.field, index: chip.index }; sNotify(); }
				} }, label, off ? h('span', { class: 'jtzbrai-s-chipOffNote' }, ' ' + t('s_amountOff')) : null),
			fixed && S.menu && S.menu.id === mid ? h(SMenuList, null) : null,
			h('button', { type: 'button', class: 'jtzbrai-s-chipX', title: t('s_remove'), 'aria-label': t('s_remove') + ' ' + label,
				onClick: function () { sChange(JtAiSearchCore.remove(S.criteria, chip.field, chip.index)); } }, TIMES));
	}
	function sOptionsMenu(chip, id, kb) {
		var opts = JtAiSearchCore.options(chip.field);
		sOpenMenu(id, opts.map(function (o) {
			return { value: o, label: JtAiSearchCore.optionLabel(chip.field, o, function (k) { return t(k); }), radio: true, checked: chip.value === o };
		}), function (v) { sChange(JtAiSearchCore.set(S.criteria, chip.field, chip.index, v)); }, kb);
	}
	/* the editor of a name, an address, a word or a date (the date: the browser's date field) */
	function SEditor(props) {
		var chip = props.chip;
		if (chip.kind === 'concept') { return h(SConceptEditor, { chip: chip }); }
		var ref = useRef(null), done = { v: false }, before = JtAiSearchCore.editText(chip), amount = chip.kind === 'amount';
		useEffect(function () { try { if (ref.current) { ref.current.focus(); } } catch (e) { /* gone */ } }, []);
		var apply = function () {
			if (done.v || !ref.current) { return; }
			done.v = true;
			if (!sChange(JtAiSearchCore.set(S.criteria, chip.field, chip.index, ref.current.value))) { done.v = false; }
		};
		var cancel = function () { done.v = true; S.editing = null; S.bad = false; sNotify(); };
		var keys = function (e) {
			if (e.keyCode === 13) { e.preventDefault(); apply(); }
			else if (e.keyCode === 27) { e.preventDefault(); cancel(); }
		};
		var field = h('input', { ref: ref, class: 'jtzbrai-s-editInput', type: chip.kind === 'date' ? 'date' : 'text',
			maxLength: chip.kind === 'date' ? undefined : JtAiSearchCore.maxLen(chip.field),
			placeholder: amount ? '>= 3000 EUR' : undefined, title: amount ? t('s_amountEditTip') : undefined,
			defaultValue: before,   // not "value": the page may be drawn again while the user types
			'aria-label': t('s_f_' + chip.field), onKeyDown: keys,
			onBlur: function () {
				setTimeout(function () {
					if (done.v || !ref.current) { return; }
					if (ref.current.value === before) { cancel(); } else { apply(); }
				}, 150);
			} });
		return h('span', { class: 'jtzbrai-s-chip jtzbrai-s-editing' + (S.bad ? ' jtzbrai-s-bad' : '') },
			h('span', { class: 'jtzbrai-s-editLabel' }, t('s_f_' + chip.field) + t('colon')), field,
			h('button', { type: 'button', class: 'jtzbrai-s-chipX', title: t('btnCancel'), onMouseDown: function () { done.v = true; },
				onClick: cancel }, TIMES));
	}
	/* 1.1.2: a concept: its words as small tags (each removable), a field to add one, OK / cancel */
	function SConceptEditor(props) {
		var chip = props.chip, ref = useRef(null);
		if (!S.editWords || S.editWords.field !== chip.field || S.editWords.index !== chip.index) {
			S.editWords = { field: chip.field, index: chip.index, words: JtAiSearchCore.words(chip.value) };
		}
		var ew = S.editWords;
		useEffect(function () { try { if (ref.current) { ref.current.focus(); } } catch (e) { /* gone */ } }, []);
		var cancel = function () { S.editWords = null; S.editing = null; S.bad = false; sNotify(); };
		var apply = function () {
			var w = JtAiSearchCore.trim(ref.current ? ref.current.value : ''), words = ew.words.slice(0);
			if (w && words.indexOf(w) < 0 && words.length < JtAiSearchCore.MAX_WORDS) { words.push(w); }
			if (!words.length) {
				if (chip.index < 0) { cancel(); } else { S.editWords = null; sChange(JtAiSearchCore.remove(S.criteria, chip.field, chip.index)); }
				return;
			}
			S.editWords = null;
			sChange(JtAiSearchCore.set(S.criteria, chip.field, chip.index, words));
		};
		var add = function () {
			var w = JtAiSearchCore.trim(ref.current ? ref.current.value : '');
			if (w && ew.words.length < JtAiSearchCore.MAX_WORDS && ew.words.indexOf(w) < 0) { ew.words.push(w); }
			if (ref.current) { ref.current.value = ''; }
			sNotify();
		};
		var parts = [];
		ew.words.forEach(function (w, i) {
			if (i) { parts.push(h('span', { key: 'o' + i, class: 'jtzbrai-s-or' }, t('s_or'))); }
			parts.push(h('span', { key: 'w' + i, class: 'jtzbrai-s-word' }, h('span', null, w),
				h('button', { type: 'button', class: 'jtzbrai-s-wordX', title: t('s_wordRemove'), 'aria-label': t('s_wordRemove') + ' ' + w,
					onClick: function () { ew.words.splice(i, 1); sNotify(); } }, TIMES)));
		});
		return h('span', { class: 'jtzbrai-s-chip jtzbrai-s-editing jtzbrai-s-conceptEdit' + (S.bad ? ' jtzbrai-s-bad' : '') },
			h('span', { class: 'jtzbrai-s-editLabel' }, t('s_f_' + chip.field) + t('colon')), parts,
			h('input', { ref: ref, type: 'text', class: 'jtzbrai-s-editInput jtzbrai-s-wordInput', maxLength: JtAiSearchCore.MAX_TERM,
				placeholder: t('s_wordAdd'), 'aria-label': t('s_wordAdd'), disabled: ew.words.length >= JtAiSearchCore.MAX_WORDS,
				onKeyDown: function (e) {
					if (e.keyCode === 13) { e.preventDefault(); if (JtAiSearchCore.trim(e.target.value)) { add(); } else { apply(); } }
					else if (e.keyCode === 27) { e.preventDefault(); cancel(); }
				} }),
			btn('jtzbrai-btn-main jtzbrai-s-ok', t('s_btnOk'), null, apply, 'check'),
			h('button', { type: 'button', class: 'jtzbrai-s-chipX', title: t('btnCancel'), onClick: cancel }, TIMES));
	}
	/* 1.1.2: how the content criteria combine (all / any); kept only with the current search */
	function SMatch() {
		var m = S.criteria.match === 'any' ? 'any' : 'all';
		return h(SMenuButton, { id: 'jtzbrai-s-match', cls: 'jtzbrai-s-match' + (m === 'any' ? ' jtzbrai-s-matchAny' : ''), label: t('s_match_' + m), icon: 'list',
			title: t('s_matchTip'), aria: t('s_matchTip') + ': ' + t('s_match_' + m), disabled: JtAiSearchCore.busy(S),
			open: function (kb) {
				sOpenMenu('jtzbrai-s-match', JtAiSearchCore.MATCH.map(function (v) { return { value: v, label: t('s_match_' + v), radio: true, checked: v === m }; }),
					function (v) { if (v !== m) { S.editing = null; sChange(JtAiSearchCore.setMatch(S.criteria, v)); } }, kb);
			} });
	}
	/* the "Add criterion" menu: grouped, fields that cannot take one more value greyed out */
	var ADD_ICONS = { people: 'people', people_match: 'people', from: 'person', to: 'person', cc: 'person', companies: 'people', subject_terms: 'text', body_terms: 'text', amount: 'amount',
		exclude_from: 'block', exclude_terms: 'block', after: 'date', before: 'date', has_attachment: 'clip', unread: 'unread', flagged: 'flag', folder: 'folder' };
	function sAddMenu(kb) {
		var can = JtAiSearchCore.addable(S.criteria), items = [];
		JtAiSearchCore.ADD_GROUPS.forEach(function (g, gi) {
			if (gi) { items.push({ sep: true }); }
			g.forEach(function (f) {
				if (f === 'people_match' && can.indexOf(f) < 0) { return; }
				items.push({ value: f, label: t('s_f_' + f), icon: ADD_ICONS[f], enabled: can.indexOf(f) >= 0 });
			});
		});
		sOpenMenu('jtzbrai-s-add', items, function (f) {
			var k = JtAiSearchCore.kind(f);
			if (k === 'tri' || k === 'folder' || k === 'match') {
				setTimeout(function () { sOptionsMenu({ field: f, index: -1, kind: k, value: '' }, 'jtzbrai-s-add', true); }, 0);
			} else { S.editing = { field: f, index: -1 }; sNotify(); }
		}, kb);
	}
	function SCriteria(props) {
		var list = JtAiSearchCore.chips(S.criteria), add = JtAiSearchCore.addable(S.criteria);
		// 1.1.2: with "Match any" the exclusions, dates and folder are shown in a row of their own as always applied
		var groups = JtAiSearchCore.chipGroups(S.criteria), anyOf = JtAiSearchCore.anyOf(S.criteria);
		var relaxed = S.page && S.page.relaxed && S.page.relaxed.length ? JtAiSearchCore.relaxedFields(S.page.relaxed) : [];
		var nf = S.editing && S.editing.index < 0 ? S.editing.field : null, nfAlways = !!nf && anyOf && JtAiSearchCore.isAlways(nf);
		var editor = nf ? h(SEditor, { key: 'new:' + nf, chip: { field: nf, index: -1, kind: JtAiSearchCore.kind(nf), value: '' } }) : null;
		var chip = function (c) { return h(SChip, { key: c.field + ':' + c.index, chip: c, relaxed: relaxed.indexOf(c.field) >= 0 && !JtAiSearchCore.isAlways(c.field) }); };
		// 1.1.3: the title and its info icon start the chip row
		return h('div', { class: 'jtzbrai-s-crit' },
			h('div', { class: 'jtzbrai-s-chips' },
				h('span', { key: 'title', class: 'jtzbrai-s-critTitle' }, h('span', { class: 'jtzbrai-h' }, t('s_criteria')),
					h('span', { class: 'jtzbrai-s-infoIcon', title: t('s_scope') + ' ' + t('s_disclaimer') + ' ' + t('s_andNote'),
						'aria-label': t('s_scope') + ' ' + t('s_disclaimer') + ' ' + t('s_andNote'), role: 'img' })),
				JtAiSearchCore.showMatch(S.criteria) ? h(SMatch, { key: 'match' }) : null,
				groups.content.map(chip),
				anyOf ? null : groups.always.map(chip),
				nfAlways ? null : editor,
				!list.length && !S.editing ? h('span', { class: 'jtzbrai-muted' }, t('s_noCriteria')) : null,
				add.length && !S.editing ? h(SMenuButton, { key: 'add', id: 'jtzbrai-s-add', cls: 'jtzbrai-s-addPill', label: t('s_add'), aria: t('s_add'), icon: 'plus',
					open: function (kb) { sAddMenu(kb); } }) : null),
			anyOf ? h('div', { class: 'jtzbrai-s-chips jtzbrai-s-always' },
				h('span', { class: 'jtzbrai-s-alwaysLabel', title: t('s_alwaysTip') }, t('s_always')),
				groups.always.map(chip),
				nfAlways ? editor : null,
				!groups.always.length && !nfAlways ? h('span', { class: 'jtzbrai-muted' }, t('s_alwaysNone')) : null) : null,
			h(SSyntax, null));
	}
	/* the exact query the server built and ran: text only, selectable, Copy, open / closed remembered per user */
	function SSyntax() {
		var q = S.page && S.page.query;
		if (!q) { return null; }
		var open = sPrefs.syntax === 'open', copyBtn = null;   // 1.1.2: collapsed unless the user opened it
		var names = (S.page.names || []).filter(function (n) { return n.addresses && n.addresses.length; })
			.map(function (n) { return t('s_names', { 0: n.name, 1: n.addresses.join(', ') }); });
		var copy = function () {
			var done = function () {
				if (copyBtn) { copyBtn.lastChild.textContent = t('copied'); setTimeout(function () { if (copyBtn) { copyBtn.lastChild.textContent = t('btnCopy'); } }, 1500); }
			};
			try { navigator.clipboard.writeText(q).then(done, function () {}); } catch (e) { /* no clipboard */ }
		};
		return h('div', { class: 'jtzbrai-s-syntax' },
			h('div', { class: 'jtzbrai-s-syntaxHead' },
				h('button', { type: 'button', class: 'jtzbrai-btn jtzbrai-btn-quiet jtzbrai-s-syntaxToggle', 'aria-expanded': open ? 'true' : 'false',
					title: t(open ? 'btnCollapse' : 'btnExpand'), onClick: function () { sSetPref('syntax', open ? 'closed' : 'open'); sNotify(); } },
					h('span', { class: 'jtzbrai-ico jtzbrai-ico-' + (open ? 'collapse' : 'expand'), 'aria-hidden': 'true' }), h('span', null, t('s_syntax'))),
				h('button', { type: 'button', class: 'jtzbrai-btn jtzbrai-s-copy', onClick: copy, ref: function (e) { copyBtn = e; } },
					h('span', { class: 'jtzbrai-ico jtzbrai-ico-copy', 'aria-hidden': 'true' }), h('span', null, t('btnCopy'))),
				// 1.1.3: the addresses also searched for a name share this line
				names.length ? h('span', { class: 'jtzbrai-s-sep', 'aria-hidden': 'true' }, '\u00b7') : null,
				names.length ? h('span', { class: 'jtzbrai-muted jtzbrai-s-names', title: names.join('; ') }, names.join('; ')) : null),
			open ? h('div', { class: 'jtzbrai-s-syntaxText' }, q) : null);
	}
	/* 1.2.3: what the amount check found (numbers only) and its buttons */
	var AMOUNT_ICONS = { check: 'search', next: 'search', unclear: 'plus', only: 'check', all: 'list' };
	function SAmount() {
		var line = JtAiSearchCore.amountLine(S, function (k) { return t(k); });
		if (!line) { return null; }
		return h('div', { class: 'jtzbrai-s-amount' },
			line.busy ? h('span', { class: 'jtzbrai-spin' }) : null,
			h('span', { class: 'jtzbrai-s-amountText', role: 'status' }, line.text),
			line.buttons.map(function (b) {
				return h('button', { key: b.id, type: 'button', class: 'jtzbrai-btn jtzbrai-s-amount-' + b.id, disabled: line.disabled,
					onClick: function () { sAmountNext(JtAiSearchCore.amountAction(S, b.id, sSort()), false); } },
					h('span', { class: 'jtzbrai-ico jtzbrai-ico-' + AMOUNT_ICONS[b.id], 'aria-hidden': 'true' }), h('span', null, b.label));
			}));
	}
	function SInfo() {
		var p = S.page, out = [];
		if (!p) { return null; }
		if (p.dates && (p.dates.after || p.dates.before)) {
			out.push(h('div', { key: 'd', class: 'jtzbrai-muted' }, t('s_dates', { 0: p.dates.after || t('s_dateOpen'), 1: p.dates.before || t('s_dateOpen'), 2: p.tz || '' })));
		}
		JtAiSearchCore.shownHints(S).forEach(function (hn, i) {   // 1.1.4: what the server corrected, per criterion
			out.push(h('div', { key: 'h' + i, class: 'jtzbrai-hint jtzbrai-s-hintLine' }, h('span', { class: 'jtzbrai-ico jtzbrai-ico-warn', 'aria-hidden': 'true' }),
				h('span', null, t('s_hint_' + hn.code, { 0: hn.value })),
				JtAiSearchCore.hintAction(hn) === 'sigInclude' && !S.sigAll ? h('button', { type: 'button', class: 'jtzbrai-btn jtzbrai-s-sigInclude',
					title: t('s_sigIncludeTip'), onClick: function () { S.sigAll = true; S.hints = []; JtAiSearchCore.amountReset(S); sSearch(0); } },
					h('span', { class: 'jtzbrai-ico jtzbrai-ico-search', 'aria-hidden': 'true' }), h('span', null, t('s_sigInclude'))) : null,
				JtAiSearchCore.hintAction(hn) === 'companyText' && !S.companyText ? h('button', { type: 'button',
					class: 'jtzbrai-btn jtzbrai-s-companyText', title: t('s_companyTextTip'),
					onClick: function () { S.companyText = true; S.hints = []; JtAiSearchCore.amountReset(S); sSearch(0); } },
					h('span', { class: 'jtzbrai-ico jtzbrai-ico-search', 'aria-hidden': 'true' }),
					h('span', null, S.companyCount ? t('s_companyText', { 0: hn.value, 1: JtAiSearchCore.diagCount(S.companyCount, t) })
						: t('s_companyTextNoCount', { 0: hn.value }))) : null));
		});
		JtAiSearchCore.noteKeys(((S.interp && S.interp.notes) || []).concat(p.notes || [])).forEach(function (k) {
			out.push(h('div', { key: k, class: 'jtzbrai-hint' }, t(k)));
		});
		return out.length ? h('div', { class: 'jtzbrai-s-info' }, out) : null;
	}
	function SRow(props) {
		var m = props.m, slugs = props.slugs, id = JtAiSearchCore.itemId(m), link = null, found = JtAiSearchCore.amountOf(S.amount, id);
		var who = m.to ? t('s_toPrefix', { 0: m.to }) : (m.name || m.address || '');
		var open = function (e) {
			if (link && e && e.target !== link && !(link.contains && link.contains(e.target))) { link.click(); }
		};
		return h('tr', { class: 'jtzbrai-s-row' + (m.unread ? ' jtzbrai-s-unread' : ''), onClick: open },
			h('td', { class: 'jtzbrai-s-cIcons' },
				m.unread ? h('span', { class: 'jtzbrai-s-dot', title: t('s_unreadTip'), 'aria-label': t('s_unreadTip'), role: 'img' }) : null,
				m.flagged ? h('span', { class: 'jtzbrai-s-ico jtzbrai-s-ico-flag', title: t('s_flaggedTip'), 'aria-label': t('s_flaggedTip'), role: 'img' }) : null,
				m.attachment ? h('span', { class: 'jtzbrai-s-ico jtzbrai-s-ico-clip', title: t('s_attachTip'), 'aria-label': t('s_attachTip'), role: 'img' }) : null),
			h('td', { class: 'jtzbrai-s-cFrom', title: m.to ? m.to : (m.name ? m.name + ' <' + m.address + '>' : m.address || '') }, who),
			h('td', { class: 'jtzbrai-s-cSubject' },
				found ? h('span', { class: 'jtzbrai-s-amountTag', title: t('s_amountTip') }, found) : null,   // 1.2.3: the amount that matched
				id ? h('a', { class: 'jtzbrai-s-subject', href: messageHref(slugs, m), title: t('s_openTip'), ref: function (e) { link = e; } },
					m.subject || t('histNoSubject')) : h('span', { class: 'jtzbrai-s-subject' }, m.subject || t('histNoSubject')),
				m.snippet ? h('span', { class: 'jtzbrai-s-snippet' }, ' - ' + m.snippet) : null),
			h('td', { class: 'jtzbrai-s-cFolder' }, JtAiSearchCore.folderLabel(m, function (k) { return t(k); })),
			h('td', { class: 'jtzbrai-s-cDate', title: JtAiSearchCore.rowFullDate(m) }, JtAiSearchCore.rowDate(m, S.page && S.page.today)));
	}
	/* a sortable column header: click sorts by it, again for the other direction; aria-sort; the same criteria, page 1 */
	function SHead(props) {
		var cur = JtAiSearchCore.sortColumn(sSort()), on = cur[0] === props.column;
		// 1.1.3: the whole header cell is the target: click, or Enter / Space when focused
		var sort = function () { S.sort = JtAiSearchCore.sortFor(sSort(), props.column); sSetPref('sort', S.sort); sSearch(0); };
		return h('th', { class: props.cls + ' jtzbrai-s-sortable' + (on ? ' jtzbrai-s-sorted' : ''), tabIndex: 0, title: t('s_sortTip'),
			'aria-sort': on ? (cur[1] === 'asc' ? 'ascending' : 'descending') : 'none', onClick: sort,
			onKeyDown: function (e) { if (e.keyCode === 13 || e.keyCode === 32) { e.preventDefault(); sort(); } } },
			h('span', { class: 'jtzbrai-s-sortBtn' },
				h('span', null, props.label),
				on ? h('span', { class: 'jtzbrai-ico jtzbrai-ico-' + (cur[1] === 'asc' ? 'sortUp' : 'sortDown'), 'aria-hidden': 'true' }) : null));
	}
	function SNotice() {
		var p = S.page;
		if (p && p.relaxed && p.relaxed.length) {
			return h('div', { class: 'jtzbrai-s-notice jtzbrai-s-relaxNote', role: 'status' },
				h('span', { class: 'jtzbrai-s-noticeText' }, JtAiSearchCore.relaxText(p.relaxed, function (k, a) { return t(k, a); })),
				btn('jtzbrai-s-strict', t('s_btnStrict'), t('s_btnStrictTip'), function () { sSetRelax('none'); }, 'undo'));
		}
		if (p && p.baseline) {   // 1.1.4: the AI's criteria found nothing; the plain keyword search did
			return h('div', { class: 'jtzbrai-s-notice jtzbrai-s-relaxNote jtzbrai-s-baselineNote', role: 'status' },
				h('span', { class: 'jtzbrai-s-noticeText' }, t('s_baselineNote')),
				btn('jtzbrai-s-strict', t('s_btnStrict'), t('s_btnStrictTip'), function () { sSetRelax('none'); }, 'undo'));
		}
		if (p && S.relax === 'none' && !p.results.length && p.relaxable) {
			return h('div', { class: 'jtzbrai-s-notice jtzbrai-s-strictNote' },
				h('span', { class: 'jtzbrai-s-noticeText' }, t('s_strictNote')),
				btn('jtzbrai-s-relax', t('s_btnRelax'), null, function () { sSetRelax(null); }, 'search'));
		}
		return null;
	}
	/* 1.1.4: nothing exact: which single criterion, left out, finds mail (buttons that leave it out; no AI) */
	function SDiag() {
		var p = S.page, list = p ? JtAiSearchCore.diagnosis(p.diagnosis) : [];
		var tt = function (k, a) { return t(k, a); };
		var btns = list.map(function (d, i) {
			var label = JtAiSearchCore.diagLabel(S.criteria, d, tt);
			return label ? h('button', { key: 'd' + i, type: 'button', class: 'jtzbrai-btn jtzbrai-s-diagBtn',
				onClick: function () { sChange(JtAiSearchCore.diagApply(S.criteria, d)); } },
				h('span', { class: 'jtzbrai-ico jtzbrai-ico-search', 'aria-hidden': 'true' }),
				h('span', null, t('s_diag', { 0: label, 1: JtAiSearchCore.diagCount(d, tt) }))) : null;
		}).filter(function (x) { return x; });
		return btns.length ? h('div', { class: 'jtzbrai-s-diag' }, h('span', { class: 'jtzbrai-s-diagTitle' }, t('s_diagTitle')), btns) : null;
	}
	function SList(props) {
		var p = JtAiSearchCore.listPage(S), slugs = props.slugs;
		if (!p) {
			// 1.2.0: not a request to find mail: a friendly answer, no search
			return S.phase === 'done' && S.interp && S.interp.notSearch ? h('div', { class: 'jtzbrai-s-notice jtzbrai-s-notSearch', role: 'status' },
				h('span', { class: 'jtzbrai-ico jtzbrai-ico-help', 'aria-hidden': 'true' }), h('span', null, t('s_notSearch')),
				h('button', { type: 'button', class: 'jtzbrai-btn jtzbrai-s-anyway', title: t('s_searchAnywayTip'), onClick: function () { sAnyway(); } },
					h('span', { class: 'jtzbrai-ico jtzbrai-ico-search', 'aria-hidden': 'true' }), h('span', null, t('s_searchAnyway')))) : null;
		}
		var r = JtAiSearchCore.range(p);
		return h('div', { class: 'jtzbrai-s-list' },
			h(SNotice, null), h(SDiag, null),
			!p.results.length ? h('div', { class: 'jtzbrai-s-empty' }, t('s_noResults')) : [
				h('div', { key: 'c', class: 'jtzbrai-muted jtzbrai-s-count' }, t(p.more ? 's_resultsMore' : 's_results', { 0: r[0], 1: r[1] })),
				h('table', { key: 't', class: 'jtzbrai-s-table' },
					h('thead', null, h('tr', null, h('th', { class: 'jtzbrai-s-cIcons' }),
						h(SHead, { cls: 'jtzbrai-s-cFrom', label: t('s_colFrom'), column: 'name' }),
						h(SHead, { cls: 'jtzbrai-s-cSubject', label: t('s_colSubject'), column: 'subj' }),
						h('th', { class: 'jtzbrai-s-cFolder' }, t('s_colFolder')),
						h(SHead, { cls: 'jtzbrai-s-cDate', label: t('s_colDate'), column: 'date' }))),
					h('tbody', null, p.results.map(function (m) { return h(SRow, { key: String(m.id), m: m, slugs: slugs }); })))],
			p.capped ? h('div', { class: 'jtzbrai-hint' }, t('s_capped')) : null,
			JtAiSearchCore.canPrev(p) || JtAiSearchCore.canNext(p) ? h('div', { class: 'jtzbrai-s-pager' },
				h('button', { type: 'button', class: 'jtzbrai-btn', disabled: !JtAiSearchCore.canPrev(p),
					onClick: function () { sSearch(Math.max(0, p.offset - JtAiSearchCore.PAGE)); } },
					h('span', { class: 'jtzbrai-ico jtzbrai-ico-prev', 'aria-hidden': 'true' }), h('span', null, t('s_btnPrev'))),
				h('button', { type: 'button', class: 'jtzbrai-btn', disabled: !JtAiSearchCore.canNext(p),
					onClick: function () { sSearch(p.offset + JtAiSearchCore.PAGE); } },
					h('span', { class: 'jtzbrai-ico jtzbrai-ico-next', 'aria-hidden': 'true' }), h('span', null, t('s_btnNext')))) : null);
	}
	/* the help: how to write a request, what the AI understands, examples that run a search (an accessible modal) */
	var sHelpOff = null;
	function sHelpOpen(open) {
		S.help = open;
		if (sHelpOff) { sHelpOff(); sHelpOff = null; }
		if (open) {
			var esc = function (e) { if (e.keyCode === 27) { e.preventDefault(); sHelpOpen(false); } };
			try { document.addEventListener('keydown', esc, true); sHelpOff = function () { document.removeEventListener('keydown', esc, true); }; } catch (e) { /* no document */ }
			setTimeout(function () { try { var b = document.querySelector('.jtzbrai-s-exBtn'); if (b) { b.focus(); } } catch (e) { /* none */ } }, 30);
		} else {
			setTimeout(function () { try { if (sInputEl) { sInputEl.focus(); } } catch (e) { /* gone */ } }, 0);
		}
		sNotify();
	}
	function SHelp() {
		if (!S.help) { return null; }
		var ex = [], i, paras = [];
		for (i = 1; i <= 5; i++) { paras.push(h('p', { key: 'p' + i, class: 'jtzbrai-s-helpP' }, t('s_help' + i))); }
		for (i = 1; i <= 10; i++) {
			ex.push(h('li', { key: 'e' + i }, h('button', { type: 'button', class: 'jtzbrai-s-exBtn', onClick: (function (text) {
				return function () { if (sInputEl) { sInputEl.value = text; } S.inputText = null; sHelpOpen(false); sAsk(text); };
			})(t('s_ex' + i)) }, t('s_ex' + i))));
		}
		return h('div', { class: 'jtzbrai-s-modalBack', onClick: function (e) { if (e.target === e.currentTarget) { sHelpOpen(false); } } },
			h('div', { class: 'jtzbrai-s-modal', role: 'dialog', 'aria-modal': 'true', 'aria-labelledby': 'jtzbrai-s-helpTitle' },
				h('div', { class: 'jtzbrai-s-modalHead' }, h('span', { id: 'jtzbrai-s-helpTitle', class: 'jtzbrai-h' }, t('s_helpTitle')),
					h('button', { type: 'button', class: 'jtzbrai-s-chipX jtzbrai-s-modalX', title: t('s_close'), 'aria-label': t('s_close'),
						onClick: function () { sHelpOpen(false); } }, TIMES)),
				h('div', { class: 'jtzbrai-s-help' }, paras, h('div', { class: 'jtzbrai-s-helpH' }, t('s_helpExamples')),
					h('ul', { class: 'jtzbrai-s-helpEx' }, ex)),
				h('div', { class: 'jtzbrai-s-modalFoot' }, btn('jtzbrai-btn-main', t('s_close'), null, function () { sHelpOpen(false); }, 'check'))));
	}
	function SearchPage() {
		var s1 = useState(0), setTick = s1[1], input = useRef(null);
		useEffect(function () {
			var f = function () { setTick(function (x) { return x + 1; }); };
			sListeners.push(f);
			if (!info) { infoWaiters.push(f); }
			try { if (input.current && !S.page) { input.current.focus(); } } catch (e) { /* not shown */ }
			// light / dark: the page follows a switch of the client theme or of the operating system while it is open
			var stopTheme = onThemeChange(function () { applyThemeClass(); f(); });
			try { sLoadPrefs(); } catch (e) { /* the defaults stay */ }
			return function () {
				sListeners = sListeners.filter(function (g) { return g !== f; });
				stopTheme();
				// the page goes away: no document listener of an open menu or of the help stays behind
				if (sHelpOff) { sHelpOff(); sHelpOff = null; }
				if (sMenuOff) { sMenuOff(); sMenuOff = null; }
				S.help = false; S.menu = null;
			};
		}, []);
		var slugs = useSlugs();
		if (info && !feature('search')) {
			return h('div', { class: 'jtzbrai-s' }, h('div', { class: 'jtzbrai-error' }, t('e_feature_disabled')));
		}
		var busy = S.phase === 'interpreting', v = S.view || {}, r = S.interp;
		var status = [];
		if (busy || (S.phase === 'searching' && !S.pending)) {
			status.push(h('div', { key: 'p', class: 'jtzbrai-row' }, h('span', { class: 'jtzbrai-spin' }),
				h('span', { class: 'jtzbrai-hint' }, S.phase === 'searching' ? t('s_searching')
					: v.progress && v.progress !== 'queued' ? stepText(v) : t('s_interpreting')),
				busy && v.elapsed >= LONG_WAIT_S ? h('span', { class: 'jtzbrai-hint' }, t('stepWaitingLong')) : null));
		}
		if (S.error) {
			status.push(h('div', { key: 'e', class: 'jtzbrai-error', role: 'alert' }, S.error === 'admin_cancelled' ? t('cancelledByAdmin')
				: S.error === 'text' ? t('e_text') : sErr(S.error, S.status)));
		}
		if (r && r.fallback) {
			status.push(h('div', { key: 'f', class: 'jtzbrai-note' }, t('s_fallback') + ' ' + t('s_fallbackWhy', { 0: sErr(r.fallback, r.status) })));
		}
		if (S.interp && S.interp.keywordSearch) {
			status.push(h('div', { key: 'k', class: 'jtzbrai-note jtzbrai-s-keywordNote' }, t('s_keywordSearchNote')));
		}
		if (S.interp && S.interp.keywordNone) {
			status.push(h('div', { key: 'kn', class: 'jtzbrai-note jtzbrai-s-keywordNone' }, t('s_keywordNone')));
		}
		return h('div', { class: 'jtzbrai-s' },
			h('div', { class: 'jtzbrai-s-head' }, h('span', { class: 'jtzbrai-brand' }, h('span', { class: 'jtzbrai-s-tabIcon', 'aria-hidden': 'true' }), t('s_title')),
				h('span', { class: 'jtzbrai-muted jtzbrai-s-intro' }, t('s_intro'))),
			h('form', { class: 'jtzbrai-s-ask', onSubmit: function (e) { e.preventDefault(); sAsk(input.current ? input.current.value : ''); } },
				h('input', { ref: function (e) { input.current = e; sInputEl = e; }, type: 'text', class: 'jtzbrai-s-input', maxLength: JtAiSearchCore.MAX_TEXT,
					placeholder: t('s_placeholder'), 'aria-label': t('s_title'),
					// the sentence of the criteria shown stays in the field; what the user typed wins
					defaultValue: S.inputText !== null ? S.inputText : S.text,
					onInput: function (e) { S.inputText = e.target.value; } }),
				h('button', { type: 'submit', class: 'jtzbrai-btn jtzbrai-btn-main', disabled: busy },
					h('span', { class: 'jtzbrai-ico jtzbrai-ico-ai', 'aria-hidden': 'true' }), h('span', null, t('s_btnSearch'))),
				busy ? btn('', t('s_btnCancel'), null, sCancel, 'cancel') : null,
				h('button', { type: 'button', class: 'jtzbrai-btn jtzbrai-s-helpBtn', title: t('s_helpTitle'), 'aria-label': t('s_btnHelp'),
					onClick: function () { sHelpOpen(true); } },
					h('span', { class: 'jtzbrai-ico jtzbrai-ico-help', 'aria-hidden': 'true' }), h('span', { class: 'jtzbrai-s-btnLabel' }, t('s_btnHelp')))),
			h(SHelp, null),
			status.length ? h('div', { class: 'jtzbrai-s-status' }, status) : null,
			S.criteria ? h(SCriteria, { slugs: slugs }) : null,
			h(SAmount, null),
			h(SInfo, null),
			h(SList, { slugs: slugs }),
			S.page || S.criteria ? h('div', { class: 'jtzbrai-s-foot' },
				h('span', { class: 'jtzbrai-muted jtzbrai-s-meta', title: r && !r.fallback ? t('meta', { 0: r.model || v.model || '?', 1: r.seconds || v.elapsed || 0,
					2: (v.inTokens || 0) + (v.outTokens || 0) }) : undefined },
					r && !r.fallback ? t('s_metaShort', { 0: r.model || v.model || '?', 1: r.seconds || v.elapsed || 0 }) : ''),
				h('a', { class: 'jtzbrai-src', href: SOURCE_URL, target: '_blank', rel: 'noopener noreferrer', title: t('projectSite') }, 'AGPL-3.0')) : null);
	}
	function BoundedSearchPage(props) {
		return Boundary ? h(Boundary, { name: 'ai-search-page' }, h(SearchPage, props)) : SearchPage(props);
	}
	function SearchRoutes() {
		var slugs = useSlugs();
		// up to 1.2.4 the page was under Integrations: bookmarks keep working
		return [h(GuardedSearchPage, { key: SROUTE, path: '/' + (slugs.email || 'email') + '/' + SROUTE }),
			h(GuardedSearchPage, { key: SROUTE + '-old', path: '/' + (slugs.integrations || 'integrations') + '/' + SROUTE })];
	}

	var CSS = __CSS__;

	/* everything the zimlet needs from the client; without it init() registers nothing */
	function ready() {
		return typeof h === 'function' && typeof useState === 'function' && typeof useEffect === 'function'
			&& !!(context && context.plugins) && typeof context.plugins.register === 'function';
	}
	/* A slot component that throws must never break the client's render: the error is logged once and the slot shows
	   nothing. The whole component call is wrapped (its hooks still run in the same order inside it). */
	var warned = {};
	function guarded(name, Comp) {
		return function (props) {
			try { return Comp(props); } catch (e) {
				if (!warned[name]) {
					warned[name] = true;
					try { console.warn('jt-zbr-ai: ' + name + ' failed, not shown:', e); } catch (e2) { /* no console */ }
				}
				return null;
			}
		};
	}
	/* The client calls every slot function directly inside its own Slot render (invokePlugin, NE 10.1.22): the hooks of
	   all zimlets in one slot share the Slot's hook list, and errors in child components (the AI answer views) or in
	   effects never reach guarded(). The bar is therefore drawn as a component of its own under an error boundary: own
	   hooks, and an error anywhere below shows nothing. Without preact.Component: the plain guarded() call as before. */
	var Component = preact.Component;
	var Boundary = null;
	if (typeof Component === 'function') {
		Boundary = function (props) { Component.call(this, props); this.state = { failed: false }; };
		Boundary.prototype = Object.create(Component.prototype);
		Boundary.prototype.constructor = Boundary;
		Boundary.getDerivedStateFromError = function () { return { failed: true }; };
		Boundary.prototype.componentDidCatch = function (e) {
			try { console.warn('jt-zbr-ai: ' + this.props.name + ' failed, not shown:', e); } catch (x) { /* no console */ }
		};
		Boundary.prototype.render = function (p, s) { return s.failed ? null : p.children; };
	}
	function BoundedAiBar(props) {
		// keyed by message: a failure hides the bar for that message only; the next message gets a fresh boundary
		var id = props && props.emailData && props.emailData.id;
		return Boundary ? h(Boundary, { name: 'message-body-top', key: 'm' + String(id || '') }, h(AiBar, props)) : AiBar(props);
	}
	var GuardedAiBar = guarded('message-body-top', BoundedAiBar), GuardedMoreMenu = guarded('action-menu-mail-more', MoreMenu);
	/* AI search: the tab is drawn as a component of its own (own hooks) under an error boundary, like the bar */
	var GuardedSearchTab = guarded('email-tab-item', function () {
		return Boundary ? h(Boundary, { name: 'email-tab-item' }, h(SearchTab, null)) : h(SearchTab, null);
	});
	var GuardedSearchPage = guarded('ai-search-page', BoundedSearchPage), GuardedSearchRoutes = guarded('routes', SearchRoutes);
	/* Under a Content Security Policy without 'unsafe-inline' for styles the browser refuses an inline <style> (its
	   .sheet stays null). A constructable stylesheet is not an inline style, so in that case (only then: otherwise the
	   cascade stays as before) the same CSS is adopted by the page, made with the page's own CSSStyleSheet. */
	function adoptCss(st) {
		try {
			if ((st && st.sheet && st.sheet.cssRules && st.sheet.cssRules.length) || window.__jtzbraiSheet) { return; }
			if (typeof window.CSSStyleSheet !== 'function' || !document.adoptedStyleSheets) { return; }
			var sh = new window.CSSStyleSheet();
			sh.replaceSync(CSS);
			document.adoptedStyleSheets = document.adoptedStyleSheets.concat([sh]);
			window.__jtzbraiSheet = true;
		} catch (e) { /* no styles */ }
	}

	var exports = {};
	exports.init = function () {
		if (!ready()) { return; }
		var done = [];
		try {
			context.plugins.register('slot::message-body-top', GuardedAiBar);
			done.push(['slot::message-body-top', GuardedAiBar]);
			context.plugins.register('slot::action-menu-mail-more', GuardedMoreMenu);
			done.push(['slot::action-menu-mail-more', GuardedMoreMenu]);
			// AI search: a tab below Mail and its page (the tab is shown only when the feature is on); only in a
			// client that also hands out useRef (the page needs it)
			if (typeof useRef === 'function') {
				context.plugins.register('slot::email-tab-item', GuardedSearchTab);
				done.push(['slot::email-tab-item', GuardedSearchTab]);
				context.plugins.register('slot::routes', GuardedSearchRoutes);
			}
		} catch (e) {
			// all or nothing: take back what was registered before the failure
			done.forEach(function (d) {
				try { if (typeof context.plugins.unregister === 'function') { context.plugins.unregister(d[0], d[1]); } } catch (x) { /* keep going */ }
			});
			return;
		}
		try {
			applyThemeClass();
			onThemeChange(applyThemeClass);   // for the whole session (the bars and the search page)
		} catch (e) { /* no theme following: the light styles stay */ }
		// Styles in both places. context.styles.set keeps one <style> per zimlet bundle name, and all server zimlets load
		// as one consolidated bundle: they share that element and each set() replaces its text (the last caller wins;
		// jt-zbr-doc and jt-zbr-pmg call it too; seen in the NE 10.1.22 client). So our own <style> is always added too.
		try { if (context.styles && typeof context.styles.set === 'function') { context.styles.set(CSS); } } catch (e) { /* own copy below */ }
		try {
			var st = document.getElementById('jtzbrai-css');
			if (!st) {
				st = document.createElement('style');
				st.id = 'jtzbrai-css';
				st.textContent = CSS;
				document.head.appendChild(st);
			}
			adoptCss(st);
		} catch (e) { /* styles.set copy only */ }
		try { loadInfo(); } catch (e) { /* no fetch: info stays empty, the slots show nothing */ }
	};
	return exports;
});
