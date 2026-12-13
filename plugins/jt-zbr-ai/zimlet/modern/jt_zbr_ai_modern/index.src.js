/*
 * jt-zbr-ai - Modern UI zimlet (Zimbra Modern web client): "AI check" bar above the message body
 * (slot message-body-top). Same server side and behaviour as the Classic zimlet:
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
	var useState = hooks.useState, useEffect = hooks.useEffect;
	var zc = shims['@zimbra-client/components'] || {};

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
			r.contextLimited ? h('div', { class: 'jtzbrai-muted' }, t('replyContextLimited')) : null,
			r.to && r.to.length ? h('div', { class: 'jtzbrai-muted' }, t('replyRecipients', { 0: r.to.join(', ') })) : null,
			st.saveError ? h('div', { class: 'jtzbrai-error' }, t('e_' + st.saveError) || t('e_internal')) : null,
			h('div', { class: 'jtzbrai-formRow' },
				btn('jtzbrai-btn-main', t('btnSaveDraft'), t('btnSaveDraftTipModern'), save(false), 'reply'),
				btn('', t('btnSaveDraftAll'), t('btnSaveDraftAllTipModern'), save(true), 'reply'),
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
				r.thread ? h('div', { class: 'jtzbrai-muted' }, t('coverThread', { 0: r.thread.total, 1: r.thread.aiRead }))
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
		} catch (e) {
			// all or nothing: take back what was registered before the failure
			done.forEach(function (d) {
				try { if (typeof context.plugins.unregister === 'function') { context.plugins.unregister(d[0], d[1]); } } catch (x) { /* keep going */ }
			});
			return;
		}
		try {
			applyThemeClass();
			var mo = new window.MutationObserver(function () { setTimeout(applyThemeClass, 50); });
			mo.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] });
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
