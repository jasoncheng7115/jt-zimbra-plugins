/*
 * jt-zbr-doc - Modern UI zimlet (Zimbra Modern web client, NE only; tested on NE 10.1.22): "Online documents".
 * View and edit Office files through the document server the administrator set up (PLAN.md sections 10b and 11).
 *
 *   info (once, cached) -> slots are registered only when the account has the feature:
 *     email-attachment-action          "View online" icon next to an attachment (read view only, not in compose)
 *     (attachment-single-action is not used: it turns every attachment Download into a Save dialog)
 *     attachment-viewer                "Open in online viewer" panel for supported formats; null for everything else
 *                                      (the built-in preview stays); below 1025 px it also shows "View online" /
 *                                      "Edit online" for a Briefcase document (the phone layout draws neither of the
 *                                      two Briefcase slots below); on wider screens it shows a Briefcase document in the
 *                                      document server's viewer, read only (1.0.3, as the Classic reading pane does)
 *     briefcase-document-context-menu  "View online" / "Edit online" (+ "Edit with Zimbra Docs" when the admin chose
 *     briefcase-document-header-action  zimbraDocs "offer", "Hide Zimbra Docs" is off (0.9.3; on by default) and the
 *                                      slot passed handleEditZimbraDocument); nothing at all when zimbraDocs is "yield"
 *   open: a blank browser tab is opened inside the click (pop-up blockers), then POST {action: open} -> one-time
 *   ticket -> a form in that tab posts the ticket to /service/extension/jt-zbr-doc/host (never in a URL).
 *
 * The server checks everything again (format, size, permissions, view-only); the buttons here are a convenience.
 * Texts are rendered by preact or set with textContent / input.value: no HTML is built from data anywhere.
 * Debug: localStorage "jtzbrdoc.debug" = "1" logs the props each slot receives (to confirm field names on NE).
 * Written by hand against the preact the Modern client hands to every zimlet (no build tool, no npm packages).
 * build_modern.py fills in the texts, the styles and the version (the placeholders below).
 * Source: https://github.com/jasoncheng7115/jt-zimbra-plugins (AGPL-3.0).
 */
/* global zimlet */
zimlet(function (context) {
	'use strict';
	context = context || {};   // no context: usable() is false below and nothing is registered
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
	var shims = context.shims || {};
	var preact = shims['preact'] || {};
	var h = preact.createElement || preact.h;
	var hooks = shims['preact/hooks'] || {};
	var zc = shims['@zimbra-client/components'] || {};
	var zb = shims['@zimbra-client/blocks'] || {};

	var ENDPOINT = '/service/extension/jt-zbr-doc';
	var HOST_PATH = ENDPOINT + '/host';
	var VERSION = '__VERSION__';
	var STRINGS = __STRINGS__;   // {en: {...}, zh_TW: {...}, ja: {...}}
	var CSS = __CSS__;

	// ids as the Modern client gives them: own item "257", shared item "<owner zimbraId>:257"
	var ITEM_ID = /^(?:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}:)?[1-9][0-9]{0,9}$/i;
	var OWNER_FOLDER = /^([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}):[0-9]{1,10}$/i;
	var PART = /^[1-9][0-9]{0,3}(?:\.[1-9][0-9]{0,3}){0,9}$/;
	var TICKET = /^[A-Za-z0-9_-]{20,128}$/;
	var EXT = /\.([A-Za-z0-9]{1,10})$/;
	var CONVERT = /^(docx|xlsx|pptx)$/;
	var JOB = /^[A-Za-z0-9_-]{43}$/;
	var has = function (o, k) { return !!o && Object.prototype.hasOwnProperty.call(o, k); };

	/* ---- language ------------------------------------------------------------------------------------------- */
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
		if (s === undefined) { return ''; }
		if (args) {
			s = s.replace(/\{([A-Za-z0-9_]+)\}/g, function (m, k) { return has(args, k) && args[k] !== null && args[k] !== undefined ? String(args[k]) : m; });
		}
		return s;
	}

	/* ---- light / dark (same detection as jt-zbr-ai and jt-zbr-pmg) ------------------------------------------ */
	function luminance(css) {
		var m = String(css || '').match(/rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([\d.]+))?\)/);
		if (!m || (m[4] !== undefined && parseFloat(m[4]) < 0.5)) { return -1; }
		return (0.2126 * m[1] + 0.7152 * m[2] + 0.0722 * m[3]) / 255;
	}
	function isDark() {
		var v = document.documentElement.getAttribute('data-theme');
		if (v === 'dark') { return true; }
		if (v === 'light') { return false; }
		var l = -1;
		try {
			var probe = document.createElement('div');
			probe.style.cssText = 'position:absolute;width:0;height:0;visibility:hidden;background:var(--body-bg)';
			document.body.appendChild(probe);
			l = luminance(window.getComputedStyle(probe).backgroundColor);
			document.body.removeChild(probe);
			var els = [document.getElementById('zimbra-client'), document.body, document.documentElement];
			for (var i = 0; l < 0 && i < els.length; i++) { if (els[i]) { l = luminance(window.getComputedStyle(els[i]).backgroundColor); } }
		} catch (e) { l = -1; }
		return l >= 0 && l < 0.5;
	}
	function applyThemeClass() { document.documentElement.classList.toggle('jtzbrdoc-dark', isDark()); }
	/*
	 * 1.0.1: follow the client's colour mode while the page is open: an explicit light / dark choice changes
	 * <html data-theme>; in "device theme" mode (no data-theme) the client follows the operating system, which only
	 * prefers-color-scheme tells (a live OS switch changed nothing before). Returns the function that removes both.
	 */
	function onThemeChange(cb) {
		var mo = null, mq = null;
		try {
			mo = new window.MutationObserver(cb);
			mo.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] });
		} catch (e) { mo = null; }
		try { mq = window.matchMedia ? window.matchMedia('(prefers-color-scheme: dark)') : null; } catch (e) { mq = null; }
		if (mq && mq.addEventListener) { mq.addEventListener('change', cb); }
		else if (mq && mq.addListener) { mq.addListener(cb); }   // older Safari
		return function () {
			if (mo) { mo.disconnect(); mo = null; }
			if (mq && mq.removeEventListener) { mq.removeEventListener('change', cb); }
			else if (mq && mq.removeListener) { mq.removeListener(cb); }
			mq = null;
		};
	}
	var themeOff = null;   // the current theme watch (one per page; a second init replaces it)
	function watchTheme() {
		if (themeOff) { themeOff(); }
		themeOff = onThemeChange(function () { window.setTimeout(applyThemeClass, 50); });
	}
	function unwatchTheme() {
		if (themeOff) { themeOff(); themeOff = null; }
	}

	/* ---- debug: the real slot props, to confirm the field names on NE (off unless localStorage says so) ------- */
	function debugOn() {
		try { return window.localStorage.getItem('jtzbrdoc.debug') === '1'; } catch (e) { return false; }
	}
	function dump(v, depth, seen) {
		if (v === null || v === undefined || typeof v === 'boolean' || typeof v === 'number') { return v; }
		if (typeof v === 'string') { return v.length > 300 ? v.slice(0, 300) + '...' : v; }
		if (typeof v === 'function') { return '[function' + (v.name ? ' ' + v.name : '') + ']'; }
		if (typeof v !== 'object') { return '[' + typeof v + ']'; }
		if (seen.indexOf(v) >= 0) { return '[cycle]'; }
		if (depth <= 0) { return Array.isArray(v) ? '[array ' + v.length + ']' : '[object]'; }
		if (v.nodeType || v.__k !== undefined || v.$$typeof) { return '[node]'; }   // DOM node or vnode
		seen.push(v);
		var out;
		if (Array.isArray(v)) {
			out = v.slice(0, 5).map(function (x) { return dump(x, depth - 1, seen); });
			if (v.length > 5) { out.push('... ' + (v.length - 5) + ' more'); }
		} else {
			out = {};
			var keys = Object.keys(v).slice(0, 60);
			for (var i = 0; i < keys.length; i++) { out[keys[i]] = dump(v[keys[i]], depth - 1, seen); }
		}
		seen.pop();
		return out;
	}
	var logged = {}, loggedN = 0;
	function debug(what, data) {
		if (!debugOn()) { return; }
		var s;
		try { s = JSON.stringify(dump(data, 4, [])); } catch (e) { s = '[unprintable]'; }
		if (logged[what + s] || loggedN > 300) { return; }   // each distinct prop set once
		logged[what + s] = true;
		loggedN++;
		try { window.console.log('[jt-zbr-doc ' + VERSION + '] ' + what + ': ' + s); } catch (e) { /* no console */ }
	}

	/* ---- server calls ---------------------------------------------------------------------------------------- */
	function csrf() {
		var v = null;
		try { v = window.localStorage.getItem('csrfToken'); } catch (e) { v = null; }
		return v || context.csrfToken || '';
	}
	function api(body) {
		return window.fetch(ENDPOINT, {
			method: 'POST',
			credentials: 'same-origin',
			headers: { 'Content-Type': 'application/json', 'X-Zimbra-Csrf-Token': csrf(), 'X-JtZbrDoc': '1' },
			body: JSON.stringify(body)
		}).then(function (r) {
			return r.json().catch(function () { return null; }).then(function (d) { return { status: r.status, data: d }; });
		}, function () { return { status: 0, data: null }; });
	}
	function errorCode(r) {
		var c = r && r.data && typeof r.data.error === 'string' ? r.data.error : '';
		if (c) { return c; }
		if (!r || !r.status) { return 'network'; }
		return r.status === 401 ? 'auth' : 'internal';
	}
	function errorText(code) {
		var s = t('e_' + code);
		if (s) { return s; }
		return t('e_internal') + (/^[a-z_]{1,32}$/.test(code) ? (lang() === 'ja' ? '' : ' ') + t('e_code', { code: code }) : '');
	}

	/* ---- info (once per page load) ----------------------------------------------------------------------------- */
	var info = null;
	function fmtOf(name) {
		var m = EXT.exec(String(name || ''));
		var ext = m ? m[1].toLowerCase() : '';
		var f = ext && info && info.formats && has(info.formats, ext) ? info.formats[ext] : null;
		if (!f || f.view !== true) { return null; }
		var edit = f.edit === true && info.viewOnly !== true;
		return { ext: ext, view: true, edit: edit, convert: !edit && info.viewOnly !== true && CONVERT.test(String(f.convert || '')) ? f.convert : '' };
	}
	function tooBig(size) {
		var max = info && typeof info.maxSize === 'number' ? info.maxSize : 0;
		return max > 0 && typeof size === 'number' && size > max;
	}

	/* ---- what the slots give us ----------------------------------------------------------------------------------- */
	// mail attachment -> {msgId, part, name, size}; messageId / part as the Modern client uses them when it forwards
	// an attachment (existingAttachments: {messageId, part}); the download url (...?id=<msg>&part=<part>) as a fallback
	function query(url, key) {
		var m = new RegExp('[?&]' + key + '=([^&#]*)').exec(String(url || ''));
		if (!m) { return ''; }
		try { return decodeURIComponent(m[1]); } catch (e) { return ''; }
	}
	function attRef(a) {
		if (!a || typeof a !== 'object') { return null; }
		var msgId = String(a.messageId || query(a.url, 'id') || '');
		var part = String(a.part || query(a.url, 'part') || '');
		var name = String(a.filename || a.name || '');
		if (!ITEM_ID.test(msgId) || !PART.test(part) || !name) { return null; }
		return { msgId: msgId, part: part, name: name, size: a.size };
	}
	// Briefcase item -> {id, name}; old-version rows ("<id>_<ver>", isLatest false) get nothing (open works on the
	// current version only); a shared item with a bare id gets the owner from its folderId "<owner>:<folder>"
	function docRef(d) {
		if (!d || typeof d !== 'object' || d.isLatest === false) { return null; }
		var id = String(d.id || ''), name = String(d.name || d.filename || '');
		if (id.indexOf('_') >= 0) { return null; }
		var of = OWNER_FOLDER.exec(String(d.folderId || ''));
		if (of && id.indexOf(':') < 0) { id = of[1] + ':' + id; }
		if (!ITEM_ID.test(id) || !name) { return null; }
		return { id: id, name: name, size: d.size };
	}
	// write access as far as the client knows it; the server decides in the end (error "perm")
	function writable(props, d) {
		if (props.disableRename === true) { return false; }   // context menu: false = the user may change the folder
		if (typeof d.permissions === 'string' && d.permissions.indexOf('w') < 0) { return false; }
		return true;
	}

	/* ---- notices (fixed at the top of the page, like Zimbra's own) ---------------------------------------------- */
	var toastTimer = null;
	function toast(text, bad, action) {
		var old = document.getElementById('jtzbrdoc-toast');
		if (old && old.parentNode) { old.parentNode.removeChild(old); }
		if (toastTimer) { window.clearTimeout(toastTimer); }
		applyThemeClass();
		var el = document.createElement('div');
		el.id = 'jtzbrdoc-toast';
		el.className = 'jtzbrdoc-toast' + (bad ? ' jtzbrdoc-toast-bad' : '');
		el.setAttribute('role', bad ? 'alert' : 'status');
		var span = document.createElement('span');
		span.textContent = text;
		el.appendChild(span);
		var close = function () { if (el.parentNode) { el.parentNode.removeChild(el); } };
		if (action) {
			var b = document.createElement('button');
			b.type = 'button';
			b.className = 'jtzbrdoc-toastBtn';
			b.textContent = action.label;
			b.addEventListener('click', function () { close(); action.run(); });
			el.appendChild(b);
		}
		var x = document.createElement('button');
		x.type = 'button';
		x.className = 'jtzbrdoc-toastX';
		x.setAttribute('aria-label', t('btnClose'));
		x.title = t('btnClose');
		x.textContent = '\u00d7';
		x.addEventListener('click', close);
		el.appendChild(x);
		document.body.appendChild(el);
		toastTimer = window.setTimeout(close, action ? 45000 : (bad ? 9000 : 5000));   // the ticket lives 60 s
	}

	/* ---- opening: blank tab inside the click, ticket from the server, form POST into that tab --------------------- */
	function origin() {
		var l = window.location;
		return l.origin || (l.protocol + '//' + l.host);
	}
	function tabDoc(w) {
		try { return w && !w.closed && w.document && w.document.body ? w.document : null; } catch (e) { return null; }
	}
	function tabText(w, text) {
		var d = tabDoc(w);
		if (!d) { return; }
		try {
			d.title = t('label');
			var p = d.getElementById('jtzbrdoc-wait');
			if (!p) {
				try {   // without a viewport a phone shows the blank tab zoomed out
					if (d.head && !d.querySelector('meta[name=viewport]')) {
						var vp = d.createElement('meta');
						vp.name = 'viewport';
						vp.content = 'width=device-width, initial-scale=1';
						d.head.appendChild(vp);
					}
				} catch (e) { /* the text shows anyway */ }
				p = d.createElement('p');
				p.id = 'jtzbrdoc-wait';
				var dark = isDark();
				d.body.style.cssText = 'margin:0;background:' + (dark ? '#1e2027' : '#fff');
				p.style.cssText = 'margin:48px 24px;font:15px/1.5 system-ui,-apple-system,"Segoe UI",sans-serif;color:' + (dark ? '#d6d8e0' : '#444');
				d.body.appendChild(p);
			}
			p.textContent = text;
		} catch (e) { /* the tab went elsewhere */ }
	}
	// 0.9.7: on a phone (the Briefcase/attachment phone layout) the document opens in this same tab. iOS switches to a
	// new tab at once and freezes this page, so the open request was never sent (seen live: no request left the phone);
	// some phone browsers also drop the pop-up. The browser's Back button returns to the web client.
	var SAME_TAB = { same: true, closed: false, close: function () { /* nothing to close */ } };
	function blankTab(text) {
		if (phoneLayout()) { return SAME_TAB; }
		var w = null;
		try { w = window.open('', '_blank'); } catch (e) { w = null; }
		if (!w) { return null; }
		try { w.opener = null; } catch (e) { /* keep going: the host page clears it as well */ }
		tabText(w, text);
		return w;
	}
	// pane: the reading pane's frame (the host page fits the document to it and says when the editor answers)
	function ticketForm(d, ticket, target, back, pane) {
		var form = d.createElement('form');
		form.method = 'post';
		form.action = origin() + HOST_PATH;
		form.target = target;
		if (target === '_blank') { form.setAttribute('rel', 'noopener'); }
		form.style.display = 'none';
		var input = d.createElement('input');
		input.type = 'hidden';
		input.name = 'ticket';
		input.value = ticket;
		form.appendChild(input);
		var theme = d.createElement('input');   // the editor follows a dark Modern theme where it can (Collabora Online)
		theme.type = 'hidden';
		theme.name = 'theme';
		theme.value = isDark() ? 'dark' : 'light';
		form.appendChild(theme);
		if (pane) {
			var pn = d.createElement('input');
			pn.type = 'hidden';
			pn.name = 'pane';
			pn.value = '1';
			form.appendChild(pn);
		}
		if (back) {   // 0.9.8: opened in the web client's own tab: the editor's close button goes back here
			var bk = d.createElement('input');
			bk.type = 'hidden';
			bk.name = 'back';
			bk.value = '1';
			form.appendChild(bk);
		}
		d.body.appendChild(form);
		form.submit();
		if (pane) { window.setTimeout(function () { if (form.parentNode) { form.parentNode.removeChild(form); } }, 2000); }
		if (target === '_blank' && form.parentNode) { form.parentNode.removeChild(form); }
	}
	// r: the answer to {action: open}
	function finish(w, r) {
		var ticket = r && r.status === 200 && r.data && typeof r.data.ticket === 'string' ? r.data.ticket : '';
		if (!TICKET.test(ticket)) {
			if (w) { try { w.close(); } catch (e) { /* already closed */ } }
			toast(errorText(r && r.status === 200 ? 'internal' : errorCode(r)), true);
			return;
		}
		if (w === SAME_TAB) {
			try { ticketForm(document, ticket, '_self', true); } catch (e) { toast(errorText('internal'), true); }
			return;
		}
		if (w && w.closed) { return; }   // the user closed the tab meanwhile
		var d = tabDoc(w);
		if (d) {
			try { ticketForm(d, ticket, '_self'); return; } catch (e) { /* fall through: from this page */ }
		}
		if (w) { try { w.close(); } catch (e) { /* ignore */ } }
		// no usable tab (pop-ups blocked): one more click by the user opens it
		toast(t('e_popup'), true, { label: t('btnOpen'), run: function () { ticketForm(document, ticket, '_blank'); } });
	}
	function openDoc(ref, mode) {
		if (mode === 'edit') { releasePanes(ref.id); }
		var w = blankTab(t('opening', { name: ref.name }));
		api({ action: 'open', src: 'doc', id: ref.id, mode: mode === 'edit' ? 'edit' : 'view' }).then(function (r) { finish(w, r); });
	}
	function openAtt(ref) {
		var w = blankTab(t('opening', { name: ref.name }));
		api({ action: 'open', src: 'att', msgId: ref.msgId, part: ref.part, mode: 'view' }).then(function (r) { finish(w, r); });
	}
	function saveAndEdit(ref) {
		var w = blankTab(t('saving', { name: ref.name }));
		api({ action: 'saveAttachment', msgId: ref.msgId, part: ref.part }).then(function (r) {
			var d = r && r.status === 200 ? r.data : null;
			var id = d && d.id !== undefined && d.id !== null ? String(d.id) : '';
			if (!ITEM_ID.test(id)) {
				if (w) { try { w.close(); } catch (e) { /* already closed */ } }
				toast(errorText(r && r.status === 200 ? 'internal' : errorCode(r)), true);
				return;
			}
			var name = typeof d.name === 'string' && d.name ? d.name : ref.name;
			toast(t('savedTo', { name: name }), false);
			tabText(w, t('opening', { name: name }));
			api({ action: 'open', src: 'doc', id: id, mode: 'edit' }).then(function (r2) { finish(w, r2); });
		});
	}

	/* ---- 0.9.1: convert, then edit (no server edits this format; a copy in docx / xlsx / pptx can be edited) ----- */
	function closeModal() {
		var old = document.getElementById('jtzbrdoc-modal');
		if (old && old.parentNode) { old.parentNode.removeChild(old); }
	}
	function askConvert(ref, target) {
		closeModal();
		applyThemeClass();
		var back = document.createElement('div');
		back.id = 'jtzbrdoc-modal';
		back.className = 'jtzbrdoc-modalBack';
		var box = document.createElement('div');
		box.className = 'jtzbrdoc-modal';
		box.setAttribute('role', 'dialog');
		box.setAttribute('aria-modal', 'true');
		box.setAttribute('aria-labelledby', 'jtzbrdoc-modalTitle');
		var title = document.createElement('div');
		title.id = 'jtzbrdoc-modalTitle';
		title.className = 'jtzbrdoc-modalTitle';
		title.textContent = t('cvTitle');
		var text = document.createElement('p');
		text.className = 'jtzbrdoc-modalText';
		text.textContent = t('cvAsk', { name: ref.name, target: '.' + target });
		var row = document.createElement('div');
		row.className = 'jtzbrdoc-modalRow';
		var cancel = document.createElement('button');
		cancel.type = 'button';
		cancel.className = 'jtzbrdoc-modalBtn';
		cancel.textContent = t('btnCancel');
		var ok = document.createElement('button');
		ok.type = 'button';
		ok.className = 'jtzbrdoc-modalBtn jtzbrdoc-modalBtnMain';
		ok.textContent = t('cvOk');
		var onKey = function (e) { if (e.key === 'Escape') { done(); } };
		var done = function () { document.removeEventListener('keydown', onKey, true); closeModal(); };
		cancel.addEventListener('click', done);
		back.addEventListener('click', function (e) { if (e.target === back) { done(); } });
		ok.addEventListener('click', function () { done(); runConvert(ref, target); });
		document.addEventListener('keydown', onKey, true);
		row.appendChild(cancel);
		row.appendChild(ok);
		box.appendChild(title);
		box.appendChild(text);
		box.appendChild(row);
		back.appendChild(box);
		document.body.appendChild(back);
		try { ok.focus(); } catch (e) { /* ignore */ }
	}
	function runConvert(ref, target) {
		var busy = t('cvBusy', { name: ref.name, target: '.' + target });
		var w = blankTab(busy);   // inside the click: pop-up blockers
		toast(busy, false);
		var fail = function (code) {
			if (w) { try { w.close(); } catch (e) { /* already closed */ } }
			toast(errorText(code), true);
		};
		api({ action: 'convert', id: ref.id }).then(function (r) {
			var job = r && r.status === 200 && r.data && typeof r.data.job === 'string' ? r.data.job : '';
			if (!JOB.test(job)) { fail(r && r.status === 200 ? 'internal' : errorCode(r)); return; }
			var t0 = Date.now();
			var poll = function () {
				api({ action: 'convertStatus', job: job }).then(function (s) {
					var d = s && s.status === 200 ? s.data : null;
					if (d && d.state === 'running' && Date.now() - t0 < 200000) { window.setTimeout(poll, 1500); return; }
					if (d && d.state === 'done' && typeof d.id === 'string' && ITEM_ID.test(d.id) && typeof d.name === 'string' && d.name) {
						toast(t('cvDone', { name: d.name }), false);
						tabText(w, t('opening', { name: d.name }));
						api({ action: 'open', src: 'doc', id: d.id, mode: 'edit' }).then(function (r2) { finish(w, r2); });
						return;
					}
					if (d && d.state === 'failed') { fail(typeof d.error === 'string' && /^[a-z_]{1,32}$/.test(d.error) ? d.error : 'convert_failed'); return; }
					fail(d && d.state === 'running' ? 'convert_timeout' : errorCode(s));
				});
			};
			window.setTimeout(poll, 1500);
		});
	}

	/* ---- elements ----------------------------------------------------------------------------------------------- */
	function icon(kind, extra) {
		return h('span', { class: 'jtzbrdoc-ico jtzbrdoc-ico-' + kind + (extra ? ' ' + extra : ''), 'aria-hidden': 'true' });
	}
	function stop(e) {
		if (e) {
			if (e.preventDefault) { e.preventDefault(); }
			if (e.stopPropagation) { e.stopPropagation(); }
		}
	}

	// (a) attachment icon (reading view; compose passes removable: true)
	function AttachmentAction(props) {
		props = props || {};
		debug('slot email-attachment-action', props);
		if (props.removable) { return null; }
		var ref = attRef(props.attachment), f = ref && fmtOf(ref.name);
		if (!f || tooBig(ref.size)) { return null; }
		var label = t('viewOnline');
		return h('button', { type: 'button', class: 'zimbra-client_action-button_button zimbra-client_action-button_sm zimbra-client_attachment-grid_actionIcon jtzbrdoc-attIcon',
			title: label, 'aria-label': label, onClick: function (e) { stop(e); openAtt(ref); } }, icon('view'));
	}

	// (a) attachment preview: only for formats the document server handles; null = the built-in preview stays.
	// "Show the standard preview" hides the panel for that attachment until the page is reloaded.
	// The same slot also shows a Briefcase document on small screens: see BriefcaseViewer.
	var builtin = {};
	function AttachmentViewer(props) {
		props = props || {};
		debug('slot attachment-viewer', props);
		var ref = attRef(props.attachment), f = ref && fmtOf(ref.name);
		if (!ref) { return BriefcaseViewer(props.attachment); }
		if (!f || tooBig(ref.size) || builtin[ref.msgId + '/' + ref.part]) { return null; }
		return h('div', { class: 'jtzbrdoc-viewer' },
			h('div', { class: 'jtzbrdoc-viewerBox' },
				h('span', { class: 'jtzbrdoc-docIcon', 'aria-hidden': 'true' }),
				h('div', { class: 'jtzbrdoc-viewerName', title: ref.name }, ref.name),
				h('div', { class: 'jtzbrdoc-muted' }, phoneLayout() ? t('viewerHintPhone') : t('viewerHint')),
				h('div', { class: 'jtzbrdoc-row' },
					h('button', { type: 'button', class: 'jtzbrdoc-btn jtzbrdoc-btn-main', onClick: function (e) { stop(e); openAtt(ref); } },
						icon('view'), h('span', null, t('viewerOpen'))),
					f.edit ? h('button', { type: 'button', class: 'jtzbrdoc-btn', onClick: function (e) { stop(e); saveAndEdit(ref); } },
						icon('save'), h('span', null, t('saveEdit'))) : null),
				h('button', { type: 'button', class: 'jtzbrdoc-link', onClick: function (e) {
					stop(e);
					builtin[ref.msgId + '/' + ref.part] = true;
					refresh('attachment-viewer');
				} }, t('viewerBuiltin'))));
	}

	// (b) Briefcase on small screens. Below 1025 px (the Modern client's "desktopView" breakpoint, screenMd) the
	// Briefcase uses its phone layout: tapping a document opens a full-page view whose toolbar (back, download, move,
	// delete) has no slot, and neither the header action nor the context menu slot is drawn. The document itself is
	// shown by the attachment viewer, with the Briefcase item as "attachment" ({...document, url: "/home/<user>/...?id="})
	// and its built-in HTML preview (view=html) unless a plugin fills the "attachment-viewer" slot. So there, for the
	// formats we open, the slot shows the same choices as the desktop toolbar. No "Show the standard preview" link here
	// (0.9.7, user feedback): it was redundant next to View online and, once tapped, stayed in force for that document
	// until the page was reloaded. On wider screens the desktop reading pane draws the same viewer: see paneViewer.
	var DESKTOP = '(min-width: 1025px)';
	function phoneLayout() {
		try { return !window.matchMedia(DESKTOP).matches; } catch (e) { return false; }
	}
	function briefcaseItem(d) {
		return !!d && typeof d === 'object' && !d.messageId && !d.part && typeof d.url === 'string' && d.url.indexOf('/home/') === 0;
	}
	function BriefcaseViewer(d) {
		if (!info || info.zimbraDocs === 'yield' || !briefcaseItem(d)) { return null; }
		if (!phoneLayout()) { return paneViewer(d); }
		var ref = docRef(d), f = ref && fmtOf(ref.name);
		if (!f || tooBig(ref.size)) { return null; }
		var edit = null;
		if (f.edit && writable({}, d)) { edit = function () { openDoc(ref, 'edit'); }; }
		else if (f.convert && writable({}, d)) { edit = function () { askConvert(ref, f.convert); }; }
		return h('div', { class: 'jtzbrdoc-viewer jtzbrdoc-viewer-doc' },
			h('div', { class: 'jtzbrdoc-viewerBox' },
				h('span', { class: 'jtzbrdoc-docIcon', 'aria-hidden': 'true' }),
				h('div', { class: 'jtzbrdoc-viewerName', title: ref.name }, ref.name),
				h('div', { class: 'jtzbrdoc-muted' }, phoneLayout() ? t('viewerHintPhone') : t('viewerHint')),
				h('div', { class: 'jtzbrdoc-row' },
					h('button', { type: 'button', class: 'jtzbrdoc-btn jtzbrdoc-btn-main jtzbrdoc-docView', onClick: function (e) { stop(e); openDoc(ref, 'view'); } },
						icon('view'), h('span', null, t('viewOnline'))),
					edit ? h('button', { type: 'button', class: 'jtzbrdoc-btn jtzbrdoc-docEdit', onClick: function (e) { stop(e); edit(); } },
						icon('edit'), h('span', null, t('editOnline'))) : null)));
	}

	/*
	 * (b) Briefcase reading pane on wider screens (1.0.3): the document in the document server's viewer, read only, in
	 * place of the built-in preview, as in the Classic web client. PDF (Zimbra's own viewer), other formats, files over
	 * the size limit and everything that fails to open keep the built-in preview. Selecting files quickly opens only the
	 * last one (short delay), and the previous document is unloaded first: one viewer per pane on the document server.
	 */
	var PANE_DELAY_MS = 350, PANE_SLOW_MS = 20000, PANE_REOPEN_MS = 5000, VER = /^[1-9][0-9]{0,8}$/;
	// as FRAME_SANDBOX in the Classic zimlet: our host page and the editor inside it cannot navigate the web client
	var PANE_SANDBOX = 'allow-scripts allow-same-origin allow-forms allow-popups allow-downloads allow-modals';
	var panes = [], paneSeq = 0, paneSkip = null;   // paneSkip: the one document that shows the built-in preview for now

	// an older version comes with the plain id and "&ver=<n>" in its address; without that number it is left alone
	function paneRef(d) {
		var ver = query(d.url, 'ver');
		if (ver ? !VER.test(ver) : d.isLatest === false) { return null; }
		var ref = docRef({ id: d.id, name: d.name || d.filename, folderId: d.folderId, size: d.size });
		if (ref) {
			ref.ver = ver ? Number(ver) : 0;
			ref.key = ref.id + '@' + (ver || d.version || '') + '@' + (d.date || '');
		}
		return ref;
	}
	function paneViewer(d) {
		if (typeof hooks.useState !== 'function' || typeof hooks.useEffect !== 'function' || typeof hooks.useRef !== 'function') { return null; }
		// skipPane needs it to give the area back to the built-in preview
		if (!context.plugins || typeof context.plugins.unregister !== 'function') { return null; }
		var ref = paneRef(d), f = ref && fmtOf(ref.name);
		if (!f || f.ext === 'pdf' || tooBig(ref.size)) { return null; }
		if (paneSkip === ref.key) { return null; }
		paneSkip = null;   // another document: the earlier one gets a new try when it is selected again
		return h(SafePane, { key: 'jtzbrdoc-pane', doc: ref, paneKey: ref.key });
	}
	function BriefcasePane(props) {
		var box = hooks.useRef(null), st = hooks.useState('wait'), pane = hooks.useRef(null);
		hooks.useEffect(function () {
			var p = null;
			try { p = pane.current = startPane(box.current, props.doc, st[1]); } catch (e) { debug('pane', String((e && e.message) || e)); }
			return function () {
				pane.current = null;
				if (p) { p.stop(); }
			};
		}, [props.paneKey]);
		var skip = function (e) { stop(e); skipPane(props.paneKey); };
		var link = h('button', { type: 'button', class: 'jtzbrdoc-link', onClick: skip }, t('viewerBuiltin'));
		var state = st[0], note = null;
		if (state === 'slow') {
			note = h('div', { class: 'jtzbrdoc-paneBar', role: 'status' }, h('span', null, t('paneSlow')), link);
		} else if (state === 'wait') {
			note = h('div', { class: 'jtzbrdoc-paneNote jtzbrdoc-muted', role: 'status' }, t('opening', { name: props.doc.name }));
		} else if (state === 'released') {
			note = h('div', { class: 'jtzbrdoc-paneNote' }, h('div', { class: 'jtzbrdoc-muted' }, t('paneEditing')),
				h('button', { type: 'button', class: 'jtzbrdoc-btn', onClick: function (e) { stop(e); if (pane.current) { pane.current.open(0); } } },
					icon('view'), h('span', null, t('paneShow'))));
		}
		// the frame is put into paneBox by startPane: preact has no children there and leaves it alone
		return h('div', { class: 'jtzbrdoc-pane' }, note, h('div', { class: 'jtzbrdoc-paneBox', ref: box }));
	}
	var SafePane = guard('briefcase-pane', BriefcasePane);
	function skipPane(key) {
		paneSkip = key;
		refresh('attachment-viewer');
	}
	/*
	 * Before a document opens for editing, a pane that shows it read only lets it go: a viewer that is already open can
	 * make the new session read only (one document per file on the document server). It comes back when the user returns
	 * to this page, or with its button. (Whether the editor's tab was closed cannot be asked: its page has COOP.)
	 */
	function releasePanes(id) {
		panes.slice().forEach(function (p) { if (p.id === id) { p.release(); } });
	}
	// the host page's marker (same origin): "reload" when the browser reloaded the frame or went back to it
	function frameMarker(f) {
		try { return f.contentDocument.documentElement.getAttribute('data-jtzbrdoc'); } catch (e) { return null; }
	}
	function startPane(box, ref, show) {
		var alive = true, seq = 0, frame = null, timer = 0, slow = 0, posted = false, reopens = 0, releasedAt = 0;
		// the host page tells when the editor answered; an older extension (not restarted yet) does not
		var tells = !!info && info.version === VERSION;
		function clear() {   // a removed frame unloads its document
			seq++;
			posted = false;
			if (timer) { window.clearTimeout(timer); timer = 0; }
			if (slow) { window.clearTimeout(slow); slow = 0; }
			if (frame && frame.parentNode) { frame.parentNode.removeChild(frame); }
			frame = null;
		}
		function answered() {
			if (slow) { window.clearTimeout(slow); slow = 0; }
			show('on');
		}
		// a new, never navigated frame for every document: posting into it adds no entry to the browser history
		function freshFrame() {
			var f = document.createElement('iframe');
			f.name = 'jtZbrDocPane' + (++paneSeq);
			f.className = 'jtzbrdoc-paneFrame';
			f.title = t('viewOnline') + ': ' + ref.name;
			f.setAttribute('sandbox', PANE_SANDBOX);
			f.setAttribute('allow', 'clipboard-read; clipboard-write; fullscreen');
			f.setAttribute('referrerpolicy', 'no-referrer');
			f.addEventListener('load', function () {
				if (!alive || f !== frame || !posted) { return; }   // the first, empty page
				if (frameMarker(f) === 'reload') { reopen(); return; }
				f.className = 'jtzbrdoc-paneFrame jtzbrdoc-paneOn';
				if (!tells) { answered(); }
			});
			box.appendChild(f);
			frame = f;
		}
		function open(delay) {
			clear();
			releasedAt = 0;
			show('wait');
			freshFrame();
			var n = seq;
			timer = window.setTimeout(function () {
				timer = 0;
				var body = { action: 'open', src: 'doc', id: ref.id, mode: 'view' };
				if (ref.ver) { body.ver = ref.ver; }
				api(body).then(function (r) {
					if (!alive || n !== seq) { return; }   // another file meanwhile: this ticket expires unused
					var ticket = r.status === 200 && r.data && typeof r.data.ticket === 'string' ? r.data.ticket : '';
					if (!TICKET.test(ticket)) {
						debug('pane open', { status: r.status, error: errorCode(r) });
						clear();
						skipPane(ref.key);   // the built-in preview of this file instead
						return;
					}
					posted = true;
					slow = window.setTimeout(function () { slow = 0; show('slow'); }, PANE_SLOW_MS);
					ticketForm(document, ticket, frame.name, false, true);
				});
			}, delay);
		}
		function reopen() {   // new ticket, at most 3 times per document
			if (timer || ++reopens > 3) { return; }
			open(0);
		}
		function onMessage(e) {
			if (!alive || !frame || !e || e.origin !== origin() || e.source !== frame.contentWindow) { return; }
			if (e.data === 'jtzbrdoc-ready') { answered(); }
			else if (e.data === 'jtzbrdoc-reopen') { reopen(); }
		}
		function onVisible() {   // back from the editor's tab
			if (!alive || !releasedAt || document.visibilityState !== 'visible') { return; }
			var wait = Math.max(PANE_DELAY_MS, releasedAt + PANE_REOPEN_MS - Date.now());   // the edit session comes first
			if (timer) { window.clearTimeout(timer); }
			timer = window.setTimeout(function () { timer = 0; if (alive && releasedAt) { open(0); } }, wait);
		}
		var me = {
			id: ref.id,
			open: open,
			release: function () {
				clear();
				releasedAt = Date.now();
				show('released');
			},
			stop: function () {
				alive = false;
				clear();
				window.removeEventListener('message', onMessage);
				document.removeEventListener('visibilitychange', onVisible);
				panes = panes.filter(function (p) { return p !== me; });
			}
		};
		window.addEventListener('message', onMessage);
		document.addEventListener('visibilitychange', onVisible);
		panes.push(me);
		open(PANE_DELAY_MS);
		return me;
	}

	// (b) Briefcase: context menu and toolbar. Anything returned here replaces the built-in "Edit" (Zimbra Docs),
	// so with zimbraDocs "offer" the slot's handleEditZimbraDocument gets its own item, unless the administrator hides
	// Zimbra Docs (0.9.3 hideZimbraDocs: the built-in item stays replaced for the formats we open); "yield" renders
	// nothing. Formats we do not open render nothing either: Zimbra's own button stays for them.
	function briefcaseActions(slot, props) {
		props = props || {};
		debug('slot ' + slot, props);
		if (!info || info.zimbraDocs === 'yield') { return null; }
		var list = props.selectedList;
		if (!list || list.length !== 1) { return null; }
		var ref = docRef(list[0]), f = ref && fmtOf(ref.name);
		if (!f || tooBig(ref.size)) { return null; }
		var acts = [['view', 'viewOnline', function () { openDoc(ref, 'view'); }]];
		if (f.edit && writable(props, list[0])) { acts.push(['edit', 'editOnline', function () { openDoc(ref, 'edit'); }]); }
		else if (f.convert && writable(props, list[0])) { acts.push(['edit', 'editOnline', function () { askConvert(ref, f.convert); }]); }
		if (typeof props.handleEditZimbraDocument === 'function' && !info.hideZimbraDocs) {   // passed only when Zimbra Docs may edit it
			var zd = props.handleEditZimbraDocument;
			acts.push(['zdocs', 'editZimbraDocs', function () { zd(); }]);
		}
		if (slot === 'briefcase-document-context-menu') {
			return acts.map(function (a) {
				return zc.ActionMenuItem
					? h(zc.ActionMenuItem, { key: 'jtzbrdoc-' + a[0], icon: icon(a[0]), onClick: a[2] }, t(a[1]))
					: h('button', { key: 'jtzbrdoc-' + a[0], type: 'button', role: 'menuitem', class: 'zimbra-client_action-menu-item_item jtzbrdoc-menuItem', onClick: a[2] },
						icon(a[0]), h('span', null, t(a[1])));
			});
		}
		return acts.map(function (a) {
			return h('button', { key: 'jtzbrdoc-' + a[0], type: 'button', title: t(a[1]),
				class: 'zimbra-client_action-button_button zimbra-client_action-button_colored zimbra-client_action-button_md jtzbrdoc-hdrBtn',
				onClick: function (e) { stop(e); a[2](); } },
				icon(a[0], 'zimbra-client_action-button_icon'), h('span', { class: 'zimbra-client_action-button_text' }, t(a[1])));
		});
	}
	function ContextMenu(props) { return briefcaseActions('briefcase-document-context-menu', props); }
	function HeaderAction(props) { return briefcaseActions('briefcase-document-header-action', props); }

	/* ---- registration ---------------------------------------------------------------------------------------------- */
	// Every function handed to the client is wrapped: an exception in our code returns null (nothing drawn) instead
	// of breaking the client's render. The wrapped function is kept in SLOTS, so register and unregister see the same one.
	function guard(name, fn) {
		return function () {
			try { return fn.apply(this, arguments); } catch (e) {
				debug('error in ' + name, String((e && e.message) || e));
				return null;
			}
		};
	}
	var SLOTS = {
		'email-attachment-action': guard('email-attachment-action', AttachmentAction),
		'attachment-viewer': guard('attachment-viewer', AttachmentViewer),
		'briefcase-document-context-menu': guard('briefcase-document-context-menu', ContextMenu),
		'briefcase-document-header-action': guard('briefcase-document-header-action', HeaderAction)
	};
	// a slot re-renders when its plugins change: unregister + register makes the client draw it again
	function refresh(slot) {
		var fn = SLOTS[slot];
		// without unregister, registering again would add a second copy of the slot (two panels)
		if (!context.plugins || typeof context.plugins.unregister !== 'function') { return; }
		try {
			context.plugins.unregister('slot::' + slot, fn);
			context.plugins.register('slot::' + slot, fn);
		} catch (e) { /* the next render picks it up */ }
	}
	// attachment-single-action is not used (user decision 2026-12-09): while that slot is registered, the client turns
	// every attachment's "Download" into a "Save" dialog. "Save to Briefcase and edit" stays in the attachment viewer.
	function register() {
		for (var s in SLOTS) {
			if (has(SLOTS, s)) {
				try { context.plugins.register('slot::' + s, SLOTS[s]); } catch (e) { debug('register ' + s, String((e && e.message) || e)); }
			}
		}
	}
	// what this client offers: preact and a plugin registry; without them (a client this build does not know) nothing
	// is registered at all
	function usable() {
		return typeof h === 'function' && !!context.plugins && typeof context.plugins.register === 'function';
	}
	// Styles in both places. context.styles.set belongs to the zimlet *name*, and all server zimlets load as one bundle
	// ("serverConsolidatedZimlets"): they share one styles object, each set() replaces the text, the last caller wins.
	// So the client's copy is not reliable when other zimlets call set() too, and our own <style> (added once) always
	// carries the CSS (the toast and the convert dialog in <body> included). set() stays in a try: a client where it
	// throws must not stop the rest of init.
	// A Content Security Policy without 'unsafe-inline' for styles makes the browser refuse the inline <style> (its
	// .sheet stays null): then, and only then (otherwise the cascade stays as before), the same CSS is adopted as a
	// constructable stylesheet, which is not an inline style; made with the page's own CSSStyleSheet (a sheet from
	// another frame is refused).
	function addStyles() {
		if (context.styles && typeof context.styles.set === 'function') {
			try { context.styles.set(CSS); } catch (e) { debug('styles.set', String((e && e.message) || e)); }
		}
		var st = document.getElementById('jtzbrdoc-css');
		if (!st) {
			st = document.createElement('style');
			st.id = 'jtzbrdoc-css';
			st.textContent = CSS;
			document.head.appendChild(st);
		}
		try {
			if ((st.sheet && st.sheet.cssRules && st.sheet.cssRules.length) || window.__jtzbrdocSheet) { return; }
			if (typeof window.CSSStyleSheet !== 'function' || !document.adoptedStyleSheets) { return; }
			var sh = new window.CSSStyleSheet();
			sh.replaceSync(CSS);
			document.adoptedStyleSheets = document.adoptedStyleSheets.concat([sh]);
			window.__jtzbrdocSheet = true;
		} catch (e) { debug('adoptedStyleSheets', String((e && e.message) || e)); }
	}
	// formats must be an object of {ext: {view, edit}}: anything else counts as "nothing supported"
	function cleanInfo(d) {
		var out = { enabled: false, formats: {} };
		if (!d || typeof d !== 'object') { return out; }
		out.enabled = d.enabled === true;
		out.viewOnly = d.viewOnly === true;
		out.zimbraDocs = d.zimbraDocs === 'yield' ? 'yield' : 'offer';
		out.hideZimbraDocs = d.hideZimbraDocs === true && out.zimbraDocs === 'offer';   // 0.9.3; older servers: not sent = off
		out.maxSize = typeof d.maxSize === 'number' && d.maxSize > 0 ? d.maxSize : 0;
		out.version = typeof d.version === 'string' ? d.version : '';
		if (d.formats && typeof d.formats === 'object') {
			for (var k in d.formats) {
				if (has(d.formats, k) && /^[a-z0-9]{1,10}$/.test(k) && d.formats[k] && d.formats[k].view === true) {
					out.formats[k] = { view: true, edit: d.formats[k].edit === true };
					if (!out.formats[k].edit && CONVERT.test(String(d.formats[k].convert || ''))) { out.formats[k].convert = d.formats[k].convert; }
				}
			}
		}
		return out;
	}

	var exports = {};
	exports.init = function () {
		if (!usable()) {   // fail closed: no preact or no plugin registry in this client
			debug('init', { skipped: 'no preact or plugins.register', preact: typeof h, register: typeof (context.plugins && context.plugins.register) });
			return;
		}
		try {
			applyThemeClass();
			try { watchTheme(); } catch (e) { /* no theme updates */ }
			// a style failure must not keep the buttons away
			try { addStyles(); } catch (e) { debug('addStyles', String((e && e.message) || e)); }
			api({ action: 'info' }).then(function (r) {
				debug('info', { status: r.status, data: r.data });
				if (r.status !== 200) { return; }
				info = cleanInfo(r.data);
				if (info.enabled) { register(); }
			}).catch(function (e) { debug('info', String((e && e.message) || e)); });
		} catch (e) { debug('init', String((e && e.message) || e)); }
	};
	// for tests/modern_zimlet_test.js (node): the pure helpers
	// The theme watch lives as long as the page, like the zimlet. unload() removes it for a caller that takes the zimlet
	// out of the page (the tests; a client that unloads zimlets), so nothing is left listening.
	exports.unload = function () { unwatchTheme(); };
	exports.__test = { watching: function () { return !!themeOff; }, attRef: attRef, docRef: docRef, paneRef: paneRef, panes: function () { return panes.length; }, briefcaseItem: briefcaseItem, cleanInfo: cleanInfo, errorText: errorText, t: t, dump: dump, fmtOf: function (n, i) { info = i; return fmtOf(n); } };
	return exports;
});
