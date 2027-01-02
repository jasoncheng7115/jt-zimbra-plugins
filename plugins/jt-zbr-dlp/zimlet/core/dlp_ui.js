/* jt-zbr-dlp - the page of a person: what waits for me, my own held mail. The same in every client and on the own page.
 * o: text(key, values), locale, post(body, done(status, answer)), file(body, name, done(ok)), open {id, server}. Everything from outside is written as text. ES3, ASCII. */
var JtDlpUi = (function () {
  function h(name, cls, parent, text) {
    var e = document.createElement(name);
    if (cls) { e.className = cls; }
    if (text !== undefined && text !== null) { e.appendChild(document.createTextNode(String(text))); }
    if (parent) { parent.appendChild(e); }
    return e;
  }
  function empty(e) { while (e.firstChild) { e.removeChild(e.firstChild); } }

  var SIGNS = { ask: 'M4 5h16v14H4zM8 12l3 3 5-6', mine: 'M3 6h18v12H3zM3 7l9 6 9-6', done: 'M12 3a9 9 0 1 0 .01 0M12 7v5l4 2', approve: 'M4 12l5 6L20 6', reject: 'M6 6l12 12M18 6L6 18', withdraw: 'M9 6L4 11l5 5M4 11h10a6 6 0 0 1 6 6v1',
    file: 'M7 3h7l4 4v14H7zM14 3v4h4', up: 'M12 16V5M7 10l5-5 5 5M5 20h14', load: 'M12 4v11M7 11l5 5 5-5M5 20h14', reload: 'M20 11a8 8 0 1 0-2 6M20 5v6h-6', back: 'M15 5l-7 7 7 7', warn: 'M12 4l9 16H3zM12 10v4M12 17v.5',
    status: 'M3 12h4l3-8 4 16 3-8h4', cases: 'M3 6h18v12H3zM3 7l9 6 9-6', rules: 'M4 5h16l-6 7v6l-4 2v-8z', routes: 'M9 11a3.5 3.5 0 1 0-.01 0M3 20c0-4 2.500-6 6-6s6 2 6 6M16 5a3 3 0 0 1 0 6M18 14c2 1 3 3 3 6',
    audit: 'M12 3l7 3v5c0 5-3 8-7 10-4-2-7-5-7-10V6zM9 11l2 2 4-4', search: 'M10 4a6 6 0 1 0 .01 0M14.500 14.500L20 20', more: 'M12 5v14M6 13l6 6 6-6', raw: 'M3 6h18v12H3zM3 7l9 6 9-6',
    settings: 'M4 7h8M18 7h2M4 17h2M12 17h8M15 4a3 3 0 1 0 .01 0M9 14a3 3 0 1 0 .01 0', live: 'M7 3h10M7 21h10M8 3c0 5 8 6 8 9s-8 4-8 9M16 3c0 5-8 6-8 9s8 4 8 9', recorded: 'M6 3h9l4 4v14H6zM9 12h7M9 16h7',
    check: 'M10 4a6 6 0 1 0 .01 0M14.500 14.500L20 20M7.500 10l2 2 3.500-4', ai: 'M12 3l2 6 6 2-6 2-2 6-2-6-6-2 6-2zM19 16v4M17 18h4', key: 'M8 8a4 4 0 1 0 .01 0M12 12h9M18 12v4M15 12v3',
    edit: 'M4 20l1-4L16 5l3 3L8 19zM14 7l3 3', add: 'M12 5v14M5 12h14', remove: 'M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13M10 11v5M14 11v5', undo: 'M9 6L4 11l5 5M4 11h10a6 6 0 0 1 6 6v1',
    ids: 'M3 5h18v14H3zM8.500 9a1.500 1.500 0 1 0 .01 0M5.500 16c.5-2.500 5.500-2.500 6 0M14 10h4M14 14h4', cards: 'M3 6h18v12H3zM3 10h18M6 15h4', files: 'M8 8l-4 4 4 4M16 8l4 4-4 4M13 5l-2 14', unread: 'M7 3h7l4 4v14H7zM14 3v4h4M12.500 11v4M12.500 18v.5',
    many: 'M9 11a3.500 3.500 0 1 0-.01 0M3 20c0-4 2.500-6 6-6s6 2 6 6M16 5a3 3 0 0 1 0 6M18 14c2 1 3 3 3 6', signIn: 'M13 4h6v16h-6M9 8l4 4-4 4M4 12h9', signOut: 'M11 4H5v16h6M15 8l4 4-4 4M9 12h10' };
  function sign(name, parent) {
    var ns = 'http://www.w3.org/2000/svg', s = document.createElementNS(ns, 'svg'), p = document.createElementNS(ns, 'path');
    s.setAttribute('viewBox', '0 0 24 24'); s.setAttribute('width', '16'); s.setAttribute('height', '16'); s.setAttribute('class', 'JtDlp-sign'); s.setAttribute('aria-hidden', 'true');
    p.setAttribute('d', SIGNS[name]); s.appendChild(p); parent.appendChild(s);
    return s;
  }
  function button(parent, text, icon, act, cls) {
    var b = h('button', 'JtDlp-btn' + (cls ? ' ' + cls : ''), parent);
    b.type = 'button';
    sign(icon, b);
    h('span', '', b, text);
    b.onclick = act;
    return b;
  }
  function size(n) { return n < 1024 ? n + ' B' : n < 1048576 ? Math.round(n / 1024) + ' KB' : (n / 1048576).toFixed(1) + ' MB'; }
  function when(ms, locale) {
    if (!ms) { return ''; }
    try { return new Date(ms).toLocaleString(locale.replace('_', '-'), { year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' }); } catch (e) { return new Date(ms).toLocaleString(); }
  }

  /** one case in full; used by the person's page and by the administrator's */
  function detail(box, c, o, act) {
    var t = o.text, i, x, dl, ul, li, b, to = c.to || [], items = c.items || [], hist = c.history || [], n;
    empty(box);
    h('h2', '', box, c.subject || t('noSubject'));
    x = h('div', 'JtDlp-state JtDlp-' + c.state, box, t('state_' + c.state));
    if (c.state === 'open' && !c.verified) { x = h('p', 'JtDlp-warn', box); sign('warn', x); h('span', '', x, t('unverified')); }
    dl = h('dl', '', box);
    function row(k, v) { h('dt', '', dl, t(k)); return h('dd', '', dl, v); }
    row('sender', (c.userName || c.fromName) + (c.userName && c.userName !== c.fromName ? ' (' + c.fromName + ')' : ''));
    row('recipients', to.slice(0, 20).join(', ') + (c.toCount > Math.min(20, to.length) ? ' ' + t('andMore', { n: c.toCount - Math.min(20, to.length) }) : ''));
    row('sentAt', when(c.time, o.locale));
    if (c.state === 'open') { row('until', when(c.until, o.locale)); }
    row('size', size(c.size));
    x = row('rules');
    for (i = 0; i < c.hits.length; i++) { h('div', '', x, (c.hits[i].name || t('rule_damaged')) + (c.hits[i].why.length ? ' (' + why(c.hits[i], t) + ')' : '')); }
    if (c.ai && c.ai.reason) { x = row('aiSays', c.ai.reason); h('div', 'JtDlp-mut', x, t('aiNote', { name: c.ai.model })); }
    if (c.by && c.state === 'open') { row('approvers', c.by.length ? c.by.join(', ') : t('nobody')); }
    if (items.length) {
      h('h3', '', box, t('attachments'));
      ul = h('ul', 'JtDlp-files', box);
      for (i = 0; i < items.length; i++) {
        li = h('li', '', ul);
        sign('file', li);
        n = h('span', 'JtDlp-name', li, items[i].name);
        h('span', 'JtDlp-mut', li, size(items[i].size) + (!items[i].read ? ' - ' + t('notRead') : items[i].seen >= 0 ? ' - ' + t(items[i].seen ? 'recognised' : 'recognisedNone') : ''));
        if (c.content) { loader(li, i, items[i].name); }
      }
      if (c.itemCount > items.length) { h('li', 'JtDlp-mut', ul, t('moreItems', { n: c.itemCount - items.length })); }
    }
    function loader(li, i, name) { b = button(li, t('download'), 'load', function () { o.file({ action: 'file', id: c.id, server: c.server, number: i }, name, function (ok) { if (!ok) { act.say(t('failed')); } }); }, 'JtDlp-small'); }
    if (c.whyNot) { inside(); } else if (c.state === 'open') {
      h('h3', '', box, t('content'));
      if (c.content) { h('pre', '', box, c.text || t('emptyContent')); } else { h('p', 'JtDlp-mut', box, t('noContent')); }
    }
    /* for auditors and administrators: the content, or why it is not there, and who has seen it */
    function inside() {
      var i, v = c.views || [], p, r;
      h('h3', '', box, t('content'));
      if (c.content) {
        h('pre', '', box, c.text || t('emptyContent'));
        r = h('div', 'JtDlp-row JtDlp-after', box);
        button(r, t('raw'), 'raw', function () { o.file({ action: 'raw', id: c.id, server: c.server }, c.id + '.eml', function (ok) { if (!ok) { act.say(t('failed')); } }); }, 'JtDlp-small');
        h('span', 'JtDlp-mut', r, t('viewNoted'));
      } else {
        p = h('div', 'JtDlp-explain', box);
        for (i = 0; i < c.whyNot.length; i++) { h('p', '', p, t('why_not_' + c.whyNot[i])); }
      }
      if (c.sha256) {
        p = h('p', c.same === false ? 'JtDlp-warn' : 'JtDlp-mut JtDlp-sha', box, t(c.same === undefined ? 'hash' : c.same ? 'hashSame' : 'hashOther'));
        h('code', '', p, c.sha256);
      }
      h('h3', '', box, t('views'));
      if (!v.length) { h('p', 'JtDlp-mut', box, t('viewsNone')); return; }
      r = h('ul', 'JtDlp-hist', box);
      for (i = 0; i < v.length; i++) { h('li', '', r, when(v[i].last, o.locale) + '  ' + v[i].who + '  ' + t('role_' + v[i].role) + ' - ' + t('viewTimes', { n: v[i].n, files: v[i].files })); }
    }
    if (hist.length) {
      h('h3', '', box, t('history'));
      ul = h('ul', 'JtDlp-hist', box);
      for (i = 0; i < hist.length; i++) { h('li', '', ul, when(hist[i].time, o.locale) + '  ' + t('did_' + hist[i].what) + (hist[i].who ? '  ' + hist[i].who : '') + (hist[i].note ? ' - ' + hist[i].note : '')); }
    }
  }
  function why(hit, t) {
    var out = [], i, p;
    for (i = 0; i < hit.why.length; i++) { p = hit.why[i].split(':'); out.push(t('why_' + p[0], { n: p[1] })); }
    return out.join(', ');
  }

  /** the question before something happens: nothing is done with one click alone */
  function question(box, text, key, withNote, o, go, stop) {
    var q = h('div', 'JtDlp-question', box), n = null, l, r, yes;
    h('p', '', q, text);
    if (withNote) {
      l = h('label', '', q, o.text('noteAsk'));
      n = h('textarea', '', l);
      n.rows = 2;
      n.maxLength = 500;
    }
    r = h('div', 'JtDlp-row', q);
    yes = button(r, o.text(key), key, function () { yes.disabled = true; go(n ? n.value : ''); }, key === 'approve' ? 'JtDlp-pri' : 'JtDlp-danger JtDlp-sure');
    button(r, o.text('cancel'), 'back', stop);
    (n || yes).focus();
    return q;
  }

  function Page(root, o) {
    this.o = o;
    this.t = o.text;
    this.root = root;
    this.tab = '';
    this.find = { which: 'all', days: 30, q: '' };
    this.message = h('div', 'JtDlp-message', root);
    this.message.setAttribute('role', 'status');
    this.bar = h('div', 'JtDlp-tabs', root);
    this.body = h('div', 'JtDlp-body', root);
    this.closed = false;
    if (o.open && o.open.id) { this.show(o.open.id, o.open.server || ''); } else { this.load(); }
  }
  var V = Page.prototype;

  V.close = function () { this.closed = true; };
  V.resize = function () { return undefined; };
  V.say = function (text) { empty(this.message); if (text) { h('p', 'JtDlp-warn', this.message, text); } };
  V.error = function (status, a) { var k = 'error_' + (a && a.error), s = this.t(k); this.say(a && a.error && s !== k ? s : status === 401 ? this.t('error_session') : this.t('failed')); };

  V.ask = function (body, done) {
    var me = this;
    this.o.post(body, function (status, a) {
      if (me.closed) { return; }
      if (status || !a) { me.error(status, a); if (status === 401 && me.o.onSession) { me.o.onSession(); } done(null); } else { done(a); }
    });
  };

  V.load = function () {
    var me = this;
    this.shown = false;
    this.at = new Date().getTime();
    this.say('');
    empty(this.body);
    h('p', 'JtDlp-mut', this.body, this.t('loading'));
    this.ask({ action: 'list' }, function (a) {
      if (!a) { empty(me.body); me.tabs(null); return; }
      me.a = a;
      if (me.tab === 'audit' && !a.auditor) { me.tab = ''; }
      if (!me.tab) { me.tab = a.auditor && !a.ask.length && !a.mine.length ? 'audit' : a.ask.length || !a.mine.length ? 'ask' : 'mine'; }
      me.draw();
      if (a.missing && a.missing.length) { me.say(me.t('missing', { names: a.missing.join(', ') })); }
    });
  };

  /** shown again: the list is read anew, an open mail or a question stays */
  V.again = function () { if (this.a && !this.shown && new Date().getTime() - this.at > 5000) { this.load(); } };

  V.tabs = function (a) {
    var me = this, k, keys = [['ask', 'tabAsk'], ['mine', 'tabMine'], ['done', 'tabDone']], i, b;
    empty(this.bar);
    function one(key, text) {
      b = button(me.bar, me.t(text) + (key === 'ask' && a && a.ask.length ? ' (' + a.ask.length + ')' : ''), key, function () { me.tab = key; if (me.a) { me.say(''); me.draw(); } else { me.load(); } }, 'JtDlp-tab' + (me.tab === key ? ' JtDlp-on' : ''));
      b.setAttribute('aria-pressed', me.tab === key ? 'true' : 'false');
    }
    if (a && a.auditor) { keys.push(['audit', 'tabAudit']); }
    for (i = 0; i < keys.length; i++) { k = keys[i]; one(k[0], k[1]); }
    h('span', 'JtDlp-gap', this.bar);
    button(this.bar, this.t('reload'), 'reload', function () { me.load(); });
  };

  V.draw = function () {
    var l, me = this;
    this.tabs(this.a);
    if (this.o.count) { this.o.count(this.a.ask.length); }
    empty(this.body);
    if (this.tab === 'audit') { this.audit(); return; }
    l = this.a[this.tab].slice(0);
    l.sort(function (x, y) { return y.time - x.time; });
    if (!l.length) { h('p', 'JtDlp-mut JtDlp-none', this.body, this.t(this.tab === 'ask' ? 'emptyAsk' : this.tab === 'mine' ? 'emptyMine' : 'emptyDone')); return; }
    this.rows(h('ul', 'JtDlp-list', this.body), l, this.tab === 'mine' ? '' : 'people', function (c) { me.show(c.id, c.server); });
  };

  V.rows = function (ul, l, kind, go) {
    var me = this, i;
    function one(c) {
      var b = h('button', 'JtDlp-item', h('li', '', ul)), s;
      b.type = 'button';
      s = h('span', 'JtDlp-main', b);
      h('b', '', s, c.subject || me.t('noSubject'));
      h('span', '', s, (kind ? (c.userName || c.fromName) + ' > ' : '') + c.to + (c.toCount > 1 ? ' ' + me.t('andMore', { n: c.toCount - 1 }) : ''));
      s = h('span', 'JtDlp-side', b);
      h('span', 'JtDlp-state JtDlp-' + c.state, s, me.t('state_' + c.state));
      h('span', 'JtDlp-mut', s, when(c.time, me.o.locale));
      b.onclick = function () { go(c); };
    }
    for (i = 0; i < l.length; i++) { one(l[i]); }
  };

  /** an auditor: every record of everybody, by time, kind and text */
  V.audit = function () {
    var me = this, t = this.t, f = this.find, bar, list, q, go, KINDS = ['all', 'recorded', 'done', 'live'], DAYS = [7, 30, 90, 365, 3650], rows = [], at = 0;
    h('p', 'JtDlp-explain', this.body, t('auditText'));
    bar = h('form', 'JtDlp-row', this.body);
    function pick(name, value, list, text, set) {
      var e = h('select', '', bar), i, x;
      e.setAttribute('aria-label', t(name));
      for (i = 0; i < list.length; i++) { x = h('option', '', e, text(list[i])); x.value = list[i]; }
      e.value = String(value);
      e.onchange = function () { set(e.value); load(0); };
    }
    pick('auditKind', f.which, KINDS, function (k) { return t('kind_' + k); }, function (v) { f.which = v; });
    pick('auditDays', f.days, DAYS, function (n) { return n === 3650 ? t('daysAll') : t('daysLast', { n: n }); }, function (v) { f.days = parseInt(v, 10); });
    q = h('input', 'JtDlp-find', bar);
    q.type = 'text';
    q.maxLength = 200;
    q.value = f.q;
    q.placeholder = t('auditFind');
    q.setAttribute('aria-label', t('auditFind'));
    go = button(bar, t('search'), 'search', null);
    go.type = 'submit';
    bar.onsubmit = function (e) { if (e && e.preventDefault) { e.preventDefault(); } f.q = q.value; load(0); return false; };
    list = h('div', '', this.body);
    function load(before) {
      var mine = ++at;
      if (!before) { rows = []; empty(list); h('p', 'JtDlp-mut', list, t('loading')); }
      me.ask({ action: 'all', which: f.which, days: f.days, q: f.q, before: before }, function (a) {
        var cut = 0, i, n = 0;
        if (mine !== at || me.shown || me.tab !== 'audit') { return; }
        empty(list);
        if (!a) { return; }
        // each server sends its newest ones: older than the oldest of a server that has more, the list would have gaps
        for (i = 0; a.more && i < a.more.length; i++) { cut = Math.max(cut, a.more[i]); }
        a.rows.sort(function (x, y) { return y.time - x.time; });
        for (i = 0; i < a.rows.length; i++) { if (a.rows[i].time >= cut) { rows.push(a.rows[i]); n++; } }
        me.say(a.missing && a.missing.length ? t('missing', { names: a.missing.join(', ') }) : '');
        if (!rows.length) { h('p', 'JtDlp-mut JtDlp-none', list, t('auditNone')); return; }
        me.rows(h('ul', 'JtDlp-list', list), rows, 'people', function (c) { me.show(c.id, c.server); });
        i = h('div', 'JtDlp-foot', list);
        h('span', 'JtDlp-mut', i, t('auditCount', { n: rows.length }));
        if (cut && n) { button(i, t('auditMore'), 'more', function () { this.disabled = true; load(cut); }, 'JtDlp-small'); }
      });
    }
    load(0);
  };

  V.show = function (id, server) {
    var me = this;
    this.shown = true;
    this.say('');
    empty(this.bar);
    button(this.bar, this.t('back'), 'back', function () { me.load(); });
    empty(this.body);
    h('p', 'JtDlp-mut', this.body, this.t('loading'));
    this.ask({ action: 'view', id: id, server: server }, function (a) {
      var box, foot;
      empty(me.body);
      if (!a) { return; }
      box = h('div', 'JtDlp-case', me.body);
      detail(box, a['case'], me.o, me);
      foot = h('div', 'JtDlp-foot', me.body);
      me.actions(foot, a['case']);
    });
  };

  V.actions = function (foot, c) {
    var me = this;
    empty(foot);
    function act(what, text, note, cls) {
      button(foot, me.t(what), what, function () {
        empty(foot);
        question(foot, me.t(text, { n: c.toCount }), what, note, me.o, function (n) {
          me.ask({ action: what, id: c.id, server: c.server, note: n }, function (a) { if (a) { me.show(c.id, c.server); } else { me.actions(foot, c); } });
        }, function () { me.actions(foot, c); });
      }, cls);
    }
    if (c.canDecide) { act('approve', 'sureApprove', false, 'JtDlp-pri'); act('reject', 'sureReject', true, 'JtDlp-danger'); }
    if (c.canWithdraw) { act('withdraw', 'sureWithdraw', false, 'JtDlp-danger'); }
  };

  return { Page: Page, h: h, empty: empty, button: button, sign: sign, detail: detail, question: question, size: size, when: when, why: why };
}());
