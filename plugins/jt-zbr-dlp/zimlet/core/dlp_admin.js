/* jt-zbr-dlp - the pages of the administrator, without anything of the Administration Console, so they can be tested alone.
 * Everything from outside is written as text. ES3, ASCII. */
var JtDlpAdmin = (function () {
  var U = JtDlpUi, h = U.h, empty = U.empty, TABS = ['status', 'cases', 'rules', 'routes', 'check', 'settings'];

  function Pages(root, o) {
    this.o = o;
    this.t = o.text;
    this.tab = 'status';
    this.message = null;
    this.head = h('div', 'JtDlp-tabs', root);
    this.says = h('div', '', root);
    this.says.setAttribute('role', 'status');
    this.box = h('div', 'JtDlp-body', root);
    this.dirty = false;
    this.which = 'live';
    this.load();
  }
  var A = Pages.prototype;

  A.say = function (text, good) { empty(this.says); if (text) { h('p', good ? 'JtDlp-good' : 'JtDlp-warn', this.says, text); } };
  /** what is wrong with the people in the settings, one line for each */
  A.gaps = function (l, where) {
    var i, out = [], g;
    for (i = 0; l && i < l.length; i++) {
      g = l[i];
      if (where.indexOf(g.where) >= 0) { out.push((g.where ? this.t('gap_' + g.where) + this.t('colon') : '') + (g.name === '*' ? '' : g.name + '  ') + this.t('gap_why_' + g.why)); }
    }
    return out;
  };
  A.fail = function (status, a) {
    var l = a && a.error === 'people' ? this.gaps(a.gaps, ['fallback', 'routes', 'auditors']) : [], i;
    if (l.length) {
      this.say(this.t('gapsSave'));
      for (i = 0; i < l.length; i++) { h('div', 'JtDlp-gap1', this.says.firstChild, l[i]); }
      return;
    }
    this.fail1(status, a);
  };
  A.fail1 = function (status, a) {
    var m = /^field_(\w+)$/.exec((a && a.error) || ''), k = m ? 'bad_' + m[1] : 'error_' + (a && a.error), s = this.t(k);
    if (m) { this.say(this.t('badField', { field: s === k ? this.t(m[1]) : s })); } else { this.say(a && a.error && s !== k ? s : this.t(status === 401 ? 'error_session' : 'failed')); }
  };

  /** why the AI server gave no answer */
  A.problem = function (code) {
    var m = /^status_(\d+)$/.exec(code), s = this.t('ai_' + code);
    return m ? this.t('ai_status', { n: m[1] }) : s === 'ai_' + code ? code : s;
  };

  A.load = function (then) {
    var me = this;
    this.o.post({ action: 'state' }, function (status, a) {
      if (status || !a) { me.fail(status, a); return; }
      me.take(a);
      me.draw();
      if (then) { then(); }
    });
  };
  A.take = function (a) { this.a = a; this.s = JSON.parse(JSON.stringify(a.settings)); this.dirty = false; };
  A.change = function () { if (!this.dirty) { this.dirty = true; this.foot(); } };

  A.show = function (tab) { this.tab = tab; this.say(''); if (this.a) { this.draw(); } if (!this.dirty && tab === 'status') { this.load(); } };

  A.draw = function () {
    var i, b, me = this;
    empty(this.head);
    for (i = 0; i < TABS.length; i++) {
      b = U.button(this.head, this.t('page_' + TABS[i]), TABS[i], (function (x) { return function () { me.show(x); }; }(TABS[i])), 'JtDlp-tab' + (TABS[i] === this.tab ? ' JtDlp-on' : ''));
      b.setAttribute('aria-pressed', TABS[i] === this.tab ? 'true' : 'false');
    }
    empty(this.box);
    this.page = h('div', '', this.box);
    this.end = h('div', 'JtDlp-foot', this.box);
    this['draw_' + this.tab](this.page);
    this.foot();
  };

  A.foot = function () {
    var me = this, b;
    empty(this.end);
    if (!this.dirty) { return; }
    b = U.button(this.end, this.t('save'), 'approve', function () {
      b.disabled = true;
      me.say(me.t('saving'), true);
      me.o.post({ action: 'save', settings: me.s, revision: me.a.revision }, function (status, a) {
        b.disabled = false;
        if (status || !a) { me.fail(status, a); return; }
        me.take(a);
        me.draw();
        me.say(me.t('saved'), true);
      });
    }, 'JtDlp-pri');
    U.button(this.end, this.t('discard'), 'undo', function () { me.say(''); me.load(); });
    h('span', 'JtDlp-mut', this.end, this.t('unsaved'));
  };

  function table(parent, heads) {
    var t = h('table', '', h('div', 'JtDlp-scroll', parent)), tr = h('tr', '', h('thead', '', t)), i, th;
    for (i = 0; i < heads.length; i++) { th = h('th', '', tr, heads[i]); th.setAttribute('scope', 'col'); }
    return h('tbody', '', t);
  }
  function warn(parent, text) { var p = h('p', 'JtDlp-warn', parent); U.sign('warn', p); h('span', '', p, text); }

  /* ---------------------------------------------------------------- status */
  A.draw_status = function (box) {
    var a = this.a, t = this.t, i, s, tb, tr, seen = {}, n = 0, me = this, on = a.settings.mode !== 'off';
    if (a.problem) { warn(box, t('problemSettings', { text: a.problem })); }
    if (a.missing && a.missing.length) { warn(box, t('missing', { names: a.missing.join(', ') })); }
    if (a.unchecked && a.unchecked.length) { warn(box, t('unchecked', { names: a.unchecked.join(', ') })); }
    l = this.gaps(a.gaps, ['stuck', 'fallback', 'routes', 'auditors']);
    for (i = 0; i < l.length; i++) { warn(box, l[i]); }
    for (i = 0; i < a.servers.length; i++) {
      s = a.servers[i];
      if (s.version && !seen[s.version]) { seen[s.version] = 1; n++; }
      if (s.aiProblem) { warn(box, t('aiProblem', { name: s.name, text: this.problem(s.aiProblem) })); }
      if (a.settings.pdf && !a.settings.ocr.on && !s.mailOnly && s.pdfTool === false) { warn(box, t('pdfMissing', { name: s.name })); }
      if (a.settings.ocr.on) { this.eyes(box, s, a.settings.ocr.langs); }
      if ((a.settings.pdf || a.settings.ocr.on) && !s.mailOnly && s.boxed === false) { warn(box, t('boxMissing', { name: s.name })); }
      if (s.copyFull) { warn(box, t('copyFull', { name: s.name })); }
      if (s.records > 18000) { warn(box, t('recordsMany', { name: s.name, n: s.records })); }
      if (s.unknownHeld) { warn(box, t('unknownHeld', { n: s.unknownHeld, name: s.name })); }
    }
    if (n > 1) { warn(box, t('versionsDiffer')); }
    h('p', 'JtDlp-modeline', box, t('mode') + t('colon') + t('mode_' + a.settings.mode));
    h('p', '', box, t('modeText_' + a.settings.mode));
    tb = table(box, [t('server'), t('version'), t('milter'), t('connected'), t('waiting'), t('checking'), t('today'), t('recorded')]);
    for (i = 0; i < a.servers.length; i++) {
      s = a.servers[i];
      tr = h('tr', '', tb);
      h('td', '', tr, s.name);
      h('td', '', tr, s.version || '');
      h('td', '', tr, s.mailOnly ? t('asks', { name: s.asks }) : t(s.listening ? 'milter_on' : 'milter_off'));
      h('td', '', tr, t(!s.mta ? 'connected_none' : s.active === false && s.connected && on ? 'connected_wait' : s.connected ? 'connected_yes' : 'connected_no'));
      h('td', '', tr, s.mailOnly ? '' : s.waiting);
      h('td', '', tr, s.mailOnly ? '' : s.checking || 0);
      h('td', '', tr, s.mailOnly ? '' : s.day);
      h('td', '', tr, s.mailOnly ? '' : s.recorded);
    }
    h('p', 'JtDlp-notes', box, t('notCovered'));
    U.button(h('div', 'JtDlp-row', box), t('reload'), 'reload', function () { me.load(); });
  };

  /** what a server lacks for text recognition */
  A.eyes = function (box, s, langs) {
    var i, miss = [], have = '+' + (s.ocrLangs || []).join('+') + '+';
    if (s.mailOnly || s.ocrTool === undefined) { return; }
    if (!s.ocrTool) { warn(box, this.t('ocrMissing', { name: s.name })); return; }
    for (i = 0; i < langs.length; i++) { if (have.indexOf('+' + langs[i] + '+') < 0) { miss.push(langs[i]); } }
    if (miss.length) { warn(box, this.t('ocrNoLang', { name: s.name, langs: miss.join(', ') })); }
    if (have.indexOf('+osd+') < 0) { warn(box, this.t('ocrNoOsd', { name: s.name })); }
  };

  /* ---------------------------------------------------------------- mail */
  A.draw_cases = function (box) {
    var me = this, t = this.t, bar = h('div', 'JtDlp-row', box), list = h('div', '', box), w = ['live', 'done', 'recorded'], i;
    function one(k) { U.button(bar, t('which_' + k), k, function () { me.which = k; me.draw(); }, me.which === k ? 'JtDlp-on' : ''); }
    for (i = 0; i < w.length; i++) { one(w[i]); }
    h('p', 'JtDlp-explain', box, t(this.a.settings.adminContent ? 'casesTextOpen' : 'casesText') + ' ' + t(this.a.settings.copies ? 'casesCopies' : 'casesNoCopies'));
    box.appendChild(list);
    h('p', 'JtDlp-mut', list, t('loading'));
    this.o.post({ action: 'all', which: this.which, days: 90 }, function (status, a) {
      var i, ul;
      if (me.box !== box.parentNode) { return; }
      empty(list);
      if (status || !a) { me.fail(status, a); return; }
      if (a.missing && a.missing.length) { warn(list, t('missing', { names: a.missing.join(', ') })); }
      if (!a.rows.length) { h('p', 'JtDlp-mut JtDlp-none', list, t('emptyCases')); return; }
      a.rows.sort(function (x, y) { return y.time - x.time; });
      ul = h('ul', 'JtDlp-list', list);
      for (i = 0; i < a.rows.length; i++) { me.row(ul, a.rows[i], box); }
    });
  };
  A.row = function (ul, c, box) {
    var me = this, b = h('button', 'JtDlp-item', h('li', '', ul)), s = h('span', 'JtDlp-main', b), i, names = [];
    b.type = 'button';
    for (i = 0; i < c.hits.length; i++) { names.push(c.hits[i].name || t('rule_damaged')); }
    h('b', '', s, (c.userName || c.fromName) + ' > ' + c.to + (c.toCount > 1 ? ' ' + this.t('andMore', { n: c.toCount - 1 }) : ''));
    h('span', '', s, names.join(', '));
    s = h('span', 'JtDlp-side', b);
    h('span', 'JtDlp-state JtDlp-' + c.state, s, c.observed ? this.t('wouldBe', { what: this.t('action_' + c.would) }) : this.t('state_' + c.state));
    h('span', 'JtDlp-mut', s, U.when(c.time, this.o.locale));
    b.onclick = function () { me.open(box, c); };
  };
  A.open = function (box, c) {
    var me = this;
    this.o.post({ action: 'view', id: c.id, server: c.server }, function (status, a) {
      var x, foot;
      if (status || !a) { me.fail(status, a); return; }
      me.say('');
      empty(box);
      U.button(h('div', 'JtDlp-row', box), me.t('back'), 'back', function () { me.draw(); });
      x = h('div', 'JtDlp-case', box);
      U.detail(x, a['case'], me.o, me);
      foot = h('div', 'JtDlp-foot', box);
      me.decide(foot, a['case'], box);
    });
  };
  A.decide = function (foot, c, box) {
    var me = this;
    empty(foot);
    function act(what, text, note, cls) {
      U.button(foot, me.t(what), what, function () {
        empty(foot);
        U.question(foot, me.t(text, { n: c.toCount }), what, note, me.o, function (n) {
          me.o.post({ action: what, id: c.id, server: c.server, note: n }, function (status, a) { if (status || !a) { me.fail(status, a); me.decide(foot, c, box); } else { me.open(box, c); } });
        }, function () { me.decide(foot, c, box); });
      }, cls);
    }
    if (c.canDecide) { act('approve', 'sureApprove', false, 'JtDlp-pri'); act('reject', 'sureReject', true, 'JtDlp-danger'); }
  };

  /* ---------------------------------------------------------------- fields */
  var serial = 0;
  /** cols: how many of the four columns; the hint stands below the field, so the fields of a row are in one line */
  function label(parent, text, cols) {
    var d = h('div', 'JtDlp-f JtDlp-w' + cols, parent), l = h('label', '', d, text);
    l.htmlFor = 'JtDlpF' + (++serial);
    return d;
  }
  A.input = function (parent, text, value, set, hint, kind, cols) {
    var me = this, d = label(parent, text, cols || (kind === 'number' ? 1 : 2)), e = h(kind === 'area' ? 'textarea' : 'input', '', d), m;
    if (kind === 'area') { e.rows = 4; } else { e.type = kind === 'number' || kind === 'password' ? kind : 'text'; if (kind === 'password') { e.autocomplete = 'new-password'; } if (kind === 'number') { e.min = 0; } }
    e.id = 'JtDlpF' + serial;
    if (hint) { m = h('div', 'JtDlp-mut JtDlp-hint', d, hint); m.id = e.id + 'H'; e.setAttribute('aria-describedby', m.id); }
    e.value = value;
    e.oninput = function () { set(kind === 'number' ? (/^\d{1,6}$/.test(e.value) ? parseInt(e.value, 10) : e.value === '' ? 0 : -1) : e.value); me.change(); };
    return e;
  };
  A.check = function (parent, text, value, set, cols) {
    var me = this, l = h('label', 'JtDlp-check' + (cols ? ' JtDlp-w' + cols : ''), parent), e = h('input', '', l);
    e.type = 'checkbox';
    e.checked = !!value;
    h('span', '', l, text);
    e.onchange = function () { set(e.checked); me.change(); };
    return e;
  };
  A.select = function (parent, text, value, list, set, hint) {
    var me = this, d = label(parent, text, 2), e = h('select', '', d), i, o;
    e.id = 'JtDlpF' + serial;
    for (i = 0; i < list.length; i++) { o = h('option', '', e, list[i][1]); o.value = list[i][0]; }
    e.value = value;
    if (hint) { h('div', 'JtDlp-mut JtDlp-hint', d, hint); }
    e.onchange = function () { set(e.value); me.change(); };
    return e;
  };
  /** Names are looked up while somebody types, and checked when the field is left. senders: a domain or * is right, too. */
  A.people = function (e, senders) {
    var me = this, t = this.t, old = e.oninput, ul = null, l = [], at = -1, asked = 0, timer = 0, note = null, id = 'JtDlpL' + (++serial);
    e.setAttribute('autocomplete', 'off');
    e.setAttribute('role', 'combobox');
    e.setAttribute('aria-autocomplete', 'list');
    e.setAttribute('aria-expanded', 'false');
    e.spellcheck = false;
    /* begin and end of the entry with the cursor */
    function word() {
      var v = e.value, p = typeof e.selectionStart === 'number' ? e.selectionStart : v.length, a = p, b = p;
      while (a > 0 && !/[,;\s]/.test(v.charAt(a - 1))) { a--; }
      while (b < v.length && !/[,;\s]/.test(v.charAt(b))) { b++; }
      return [a, b, v.substring(a, p)];
    }
    function close() {
      asked++;
      clearTimeout(timer);
      if (ul && ul.parentNode) { ul.parentNode.removeChild(ul); }
      ul = null; at = -1;
      e.setAttribute('aria-expanded', 'false');
      e.removeAttribute('aria-activedescendant');
    }
    function mark(n) {
      var i, c = ul.childNodes;
      at = n;
      for (i = 0; i < l.length; i++) { c[i].className = i === n ? 'JtDlp-on' : ''; c[i].setAttribute('aria-selected', i === n ? 'true' : 'false'); }
      if (n >= 0) { e.setAttribute('aria-activedescendant', id + '_' + n); if (c[n].scrollIntoView) { c[n].scrollIntoView({ block: 'nearest' }); } }
    }
    function take(n) {
      var w = word(), v = e.value, x = l[n].name;
      e.value = v.substring(0, w[0]) + x + v.substring(w[1]);
      if (e.setSelectionRange) { e.setSelectionRange(w[0] + x.length, w[0] + x.length); }
      close();
      old.call(e);
      check();
    }
    function open(a) {
      var i, r, b = e.getBoundingClientRect();
      function one(x, n) {
        var li = h('li', '', ul), s;
        li.id = id + '_' + n;
        li.setAttribute('role', 'option');
        s = h('span', 'JtDlp-mut', li, t('kind_of_' + x.kind));
        h('b', '', li, x.name);
        if (x.display && x.display !== x.name) { h('span', 'JtDlp-mut', li, x.display); }
        li.insertBefore(s, null);
        li.onmousedown = function (ev) { if (ev.preventDefault) { ev.preventDefault(); } take(n); return false; };
      }
      if (ul) { ul.parentNode.removeChild(ul); ul = null; }
      l = a.rows || [];
      at = -1;
      ul = h('ul', 'JtDlp-find1', me.head.parentNode);   // outside of the table, which would cut it off
      ul.id = id;
      ul.setAttribute('role', 'listbox');
      for (i = 0; i < l.length; i++) { one(l[i], i); }
      if (!l.length) { h('li', 'JtDlp-mut JtDlp-no', ul, t('findNone')); }
      r = window.innerHeight - b.bottom;
      ul.style.left = b.left + 'px';
      ul.style.width = Math.max(260, b.width) + 'px';
      if (r < 220 && b.top > r) { ul.style.bottom = (window.innerHeight - b.top + 3) + 'px'; } else { ul.style.top = (b.bottom + 3) + 'px'; }
      e.setAttribute('aria-expanded', 'true');
      e.setAttribute('aria-controls', id);
    }
    function look() {
      var w = word()[2], n;
      close();
      if (!w || w === '*') { return; }
      n = asked;
      timer = setTimeout(function () {
        me.o.post({ action: 'find', text: w, senders: !!senders }, function (status, a) { if (n === asked && !status && a && document.activeElement === e) { open(a); } });
      }, 200);
    }
    function check() {
      var names = split(e.value), n = e.value;
      if (note) { note.parentNode.removeChild(note); note = null; e.removeAttribute('aria-invalid'); }
      if (!names.length) { return; }
      me.o.post({ action: 'find', names: names, senders: !!senders }, function (status, a) {
        if (!status && a && e.value === n) { say(a.bad); }
      });
    }
    function say(bad) {
      var i;
      if (!bad.length || note || !e.parentNode) { return; }
      note = h('div', senders ? 'JtDlp-hint JtDlp-doubt' : 'JtDlp-hint JtDlp-wrong');
      note.setAttribute('role', 'alert');
      for (i = 0; i < bad.length; i++) { h('div', '', note, bad[i].name + '  ' + t((senders ? 'sender_' : 'gap_why_') + bad[i].why)); }
      e.parentNode.insertBefore(note, e.nextSibling);
      if (!senders) { e.setAttribute('aria-invalid', 'true'); }
    }
    e.oninput = function () { old.call(e); look(); };
    e.onblur = function () { close(); check(); };
    e.onkeydown = function (ev) {
      var k = ev.key;
      if (!ul || !l.length) { if (ul && k === 'Escape') { close(); } return; }
      if (k === 'ArrowDown') { mark((at + 1) % l.length); } else if (k === 'ArrowUp') { mark((at + l.length - (at < 0 ? 0 : 1)) % l.length); } else if (k === 'Enter' || k === 'Tab' && at >= 0) { take(at < 0 ? 0 : at); } else if (k === 'Escape') { close(); } else { return; }
      ev.preventDefault();
      if (ev.stopPropagation) { ev.stopPropagation(); }
    };
    function known() {   // what the server said with the settings: no question for each field
      var i, k, g, names = split(e.value), bad = [];
      for (i = 0; me.a.gaps && i < me.a.gaps.length; i++) {
        g = me.a.gaps[i];
        if (g.where === 'stuck' || (g.where === 'senders') !== !!senders) { continue; }
        for (k = 0; k < names.length; k++) { if (names[k].toLowerCase() === g.name) { bad.push(g); break; } }
      }
      say(bad);
    }
    known();
    return e;
  };

  function split(v, by) {
    var a = v.split(by || /[,;\s]+/), out = [], i, x;
    for (i = 0; i < a.length; i++) { x = a[i].replace(/^\s+|\s+$/g, ''); if (x) { out.push(x); } }
    return out;
  }

  /* ---------------------------------------------------------------- rules */
  var PRESETS = [['ids', { ids: 10 }], ['cards', { cards: 1 }], ['files', { types: ['dwg', 'dxf', 'step', 'stp', 'sldprt', 'sldasm', 'c', 'cpp', 'cs', 'java', 'py', 'sql'] }], ['unread', { unread: true, action: 'record' }], ['many', { recipients: 50 }], ['ai', { ai: true }], ['empty', {}]];
  function fresh(name, part) {
    var id = '', r, k;
    while (id.length < 10) { id += 'abcdefghijkmnpqrstuvwxyz23456789'.charAt(Math.floor(Math.random() * 32)); }
    r = { id: id, name: name, on: true, action: 'approve', from: [], notFrom: [], notTo: [], attachment: false, unread: false, ai: false, types: [], mb: 0, recipients: 0, ids: 0, cards: 0, words: [], wordsMin: 1 };
    for (k in part) { if (part.hasOwnProperty(k)) { r[k] = part[k]; } }
    return r;
  }
  A.draw_rules = function (box) {
    var me = this, t = this.t, i, rules = this.s.rules, bar;
    if (!rules.length) { h('p', '', box, t('noRules')); }
    function one(i) {
      var r = rules[i], c = h('div', 'JtDlp-case JtDlp-rule', box), top = h('div', 'JtDlp-row', c), why = [], k, n = ['mb', 'recipients', 'ids', 'cards'];
      me.check(top, t('ruleOn'), r.on, function (v) { r.on = v; });
      h('b', 'JtDlp-grow', top, r.name);
      h('span', 'JtDlp-state', top, t('action_' + r.action));
      U.button(top, t(me.editing === r.id ? 'done' : 'edit'), me.editing === r.id ? 'approve' : 'edit', function () { me.editing = me.editing === r.id ? '' : r.id; me.draw(); }, 'JtDlp-small');
      U.button(top, t('remove'), 'remove', function () { rules.splice(i, 1); me.change(); me.draw(); }, 'JtDlp-small JtDlp-danger');
      if (me.editing === r.id) { me.rule(c, r); return; }
      if (r.attachment) { why.push(t('c_attachment')); }
      if (r.unread) { why.push(t('c_unread')); }
      if (r.ai) { why.push(t('c_ai')); }
      if (r.types.length) { why.push(t('c_types') + ' ' + r.types.join(', ')); }
      for (k = 0; k < n.length; k++) { if (r[n[k]]) { why.push(t('c_' + n[k]) + ' ' + r[n[k]]); } }
      if (r.words.length) { why.push(t('c_words') + ' ' + r.words.slice(0, 5).join(', ')); }
      if (why.length) { h('div', 'JtDlp-mut', c, why.join(' / ')); }
      if (r.ai && r.on && !me.s.ai.on) { warn(c, t('aiOff')); }
    }
    for (i = 0; i < rules.length; i++) { one(i); }
    bar = h('div', 'JtDlp-row', box);
    if (rules.length) { h('span', 'JtDlp-mut', bar, t('addRule')); }
    function preset(p) { U.button(bar, t('preset_' + p[0]), p[0] === 'empty' ? 'add' : p[0], function () { var r = fresh(t('preset_' + p[0]), JSON.parse(JSON.stringify(p[1]))); rules.push(r); me.editing = r.id; me.change(); me.draw(); }, 'JtDlp-small'); }
    for (i = 0; i < PRESETS.length; i++) { preset(PRESETS[i]); }
  };
  A.rule = function (box, r) {
    var t = this.t, g = h('div', 'JtDlp-grid', box), me = this, i, n = ['mb', 'recipients', 'ids', 'cards'];
    this.input(g, t('ruleName'), r.name, function (v) { r.name = v; });
    this.select(g, t('action'), r.action, [['record', t('action_record')], ['approve', t('action_approve')], ['refuse', t('action_refuse')]], function (v) { r.action = v; });
    this.people(this.input(g, t('ruleFrom'), r.from.join(', '), function (v) { r.from = split(v); }, t('peopleHint')), true);
    this.people(this.input(g, t('ruleNotFrom'), r.notFrom.join(', '), function (v) { r.notFrom = split(v); }, t('notFromHint')), true);
    this.input(g, t('ruleNotTo'), r.notTo.join(', '), function (v) { r.notTo = split(v); }, t('notToHint'), '', 4);
    h('h3', '', box, t('conditions'));
    g = h('div', 'JtDlp-grid', box);
    this.check(g, t('c_attachment'), r.attachment, function (v) { r.attachment = v; }, 2);
    this.check(g, t('c_unread'), r.unread, function (v) { r.unread = v; }, 2);
    this.check(g, t('c_ai'), r.ai, function (v) { r.ai = v; }, 4);
    if (!this.s.ai.on) { h('div', 'JtDlp-mut JtDlp-w4', g, t('aiOff')); }
    function num(k) { me.input(g, t('c_' + k), r[k], function (v) { r[k] = v; }, null, 'number'); }
    for (i = 0; i < n.length; i++) { num(n[i]); }
    this.input(g, t('c_types'), r.types.join(', '), function (v) { r.types = split(v); }, t('typesHint'), '', 4);
    this.input(g, t('c_words'), r.words.join('\n'), function (v) { r.words = split(v, /\n/); }, null, 'area', 3);
    this.input(g, t('c_wordsMin'), r.wordsMin, function (v) { r.wordsMin = v; }, null, 'number');
  };

  /* ---------------------------------------------------------------- approvers */
  A.draw_routes = function (box) {
    var me = this, t = this.t, l = this.s.routes, tb, i, bar, im = h('div', ''), shown = Math.min(l.length, 200);
    h('p', '', box, t('routesText'));
    bar = h('div', 'JtDlp-explain', box);
    h('p', '', bar, t('routesWhat'));
    h('p', '', bar, this.s.fallback.length ? t('routesLast', { names: this.s.fallback.join(', ') }) : t('routesNoLast'));
    if (this.s.mode !== 'enforce') { h('p', '', bar, t('routesMode_' + this.s.mode)); }
    if (l.length) { tb = table(box, [t('routeWho'), t('routeBy'), t('mayOpen'), '']); }
    function one(r, i) {
      var tr = h('tr', '', tb), who = h('input', '', h('td', '', tr)), by = h('input', '', h('td', '', tr)), may = h('input', '', h('td', '', tr));
      who.type = by.type = 'text';
      may.type = 'checkbox';
      who.placeholder = t('routeWhoHint'); by.placeholder = t('routeByHint');
      who.value = r.who.join(', '); by.value = r.by.join(', '); may.checked = r.may;
      who.setAttribute('aria-label', t('routeWho')); by.setAttribute('aria-label', t('routeBy')); may.setAttribute('aria-label', t('mayOpen'));
      who.oninput = function () { r.who = split(who.value); me.change(); };
      by.oninput = function () { r.by = split(by.value); me.change(); };
      me.people(who, true); me.people(by);
      may.onchange = function () { r.may = may.checked; me.change(); };
      U.button(h('td', '', tr), t('remove'), 'remove', function () { l.splice(i, 1); me.change(); me.draw(); }, 'JtDlp-small JtDlp-danger');
    }
    for (i = 0; i < shown; i++) { one(l[i], i); }
    if (l.length > shown) { h('p', 'JtDlp-mut', box, t('andMore', { n: l.length - shown })); }
    bar = h('div', 'JtDlp-row', box);
    U.button(bar, t('addRoute'), 'add', function () { l.push({ who: [], by: [], may: true }); me.change(); me.draw(); });
    U.button(bar, t('importCsv'), 'up', function () {
      var a, r;
      empty(im);
      h('p', '', im, t('importHint'));
      a = h('textarea', '', im);
      a.rows = 6;
      a.setAttribute('aria-label', t('importCsv'));
      r = h('div', 'JtDlp-row', im);
      U.button(r, t('importDo'), 'approve', function () { var x = csv(a.value); me.s.routes = x.rows.concat(l); me.change(); me.draw(); me.say(t('imported', { n: x.rows.length, bad: x.bad }), !x.bad); }, 'JtDlp-pri');
      a.focus();
    });
    box.appendChild(im);
  };
  /** person, approver on each line; the same person twice: both approve */
  function csv(text) {
    var lines = text.split(/\r?\n/), i, p, by = {}, rows = [], bad = 0, ok = /^[^\s@,;<>"]+@[A-Za-z0-9.-]+$/;
    for (i = 0; i < lines.length; i++) {
      if (!/\S/.test(lines[i])) { continue; }
      p = split(lines[i].replace(/"/g, ''), /[,;\t]/);
      if (p.length < 2 || !ok.test(p[0]) || !ok.test(p[1])) { bad++; continue; }
      p[0] = p[0].toLowerCase();
      if (!by['k' + p[0]]) { by['k' + p[0]] = { who: [p[0]], by: [], may: true }; rows.push(by['k' + p[0]]); }
      by['k' + p[0]].by.push(p[1].toLowerCase());
    }
    return { rows: rows, bad: bad };
  }

  /* ---------------------------------------------------------------- what is looked at: PDF files, the AI server */
  A.draw_check = function (box) {
    var me = this, t = this.t, s = this.s, ai = s.ai, g, i, x, saved = this.a.settings.ai, model, list, key, test, out, row, pdf;
    h('h2', 'JtDlp-part', box, t('pdfTitle'));
    pdf = this.check(box, t('pdfOn'), s.pdf || s.ocr.on, function (v) { s.pdf = v; });
    pdf.disabled = s.ocr.on;
    h('p', 'JtDlp-notes', box, t('pdfText'));
    for (i = 0; i < this.a.servers.length; i++) { if (!this.a.servers[i].mailOnly && this.a.servers[i].pdfTool === false) { warn(box, t('pdfMissing', { name: this.a.servers[i].name })); } }
    this.draw_ocr(box, function (on) { pdf.disabled = on; pdf.checked = s.pdf = on || s.pdf; });
    h('h2', 'JtDlp-part', box, t('aiTitle'));
    this.check(box, t('aiOn'), ai.on, function (v) { ai.on = v; });
    h('p', 'JtDlp-notes', box, t('aiText'));
    g = h('div', 'JtDlp-grid', box);
    this.input(g, t('aiUrl'), ai.url, function (v) { ai.url = v; hint(); }, t('aiUrlHint'));
    key = this.input(g, t('aiKey'), ai.newKey || '', function (v) { ai.newKey = v; }, ' ', 'password');
    x = key.nextSibling;
    function hint() { x.textContent = !saved.hasKey ? t('aiKeyNone') : ai.url.replace(/\/+$/, '') === saved.url ? t('aiKeyKept') : t('aiKeyAgain'); }
    hint();
    model = this.input(g, t('aiModel'), ai.model, function (v) { ai.model = v; });
    list = h('datalist', '', g);
    list.id = model.id + 'L';
    model.setAttribute('list', list.id);
    row = h('div', 'JtDlp-w2 JtDlp-beside', g);
    this.check(h('div', '', row), t('aiOutside'), ai.outside, function (v) { ai.outside = v; });
    h('div', 'JtDlp-mut JtDlp-hint', row, t('aiOutsideHint'));
    this.input(g, t('aiPolicy'), ai.policy, function (v) { ai.policy = v; }, t('aiPolicyHint'), 'area', 4).rows = 7;
    this.select(g, t('aiSend'), ai.send ? 'send' : 'ask', [['ask', t('aiSend_ask')], ['send', t('aiSend_send')]], function (v) { ai.send = v === 'send'; }, t('aiSendHint'));
    this.input(g, t('aiMinutes'), ai.minutes, function (v) { ai.minutes = v; }, t('aiMinutesHint'), 'number');
    this.input(g, t('aiChars'), ai.chars, function (v) { ai.chars = v; }, t('aiCharsHint'), 'number');
    h('h3', '', box, t('aiTry'));
    g = h('div', 'JtDlp-grid', box);
    test = h('textarea', '', label(g, t('aiTryText'), 4));
    test.id = 'JtDlpF' + serial;
    test.rows = 4;
    test.maxLength = 20000;
    row = h('div', 'JtDlp-row', box);
    out = h('div', '', box);
    out.setAttribute('role', 'status');
    function ask(action, b, then) {
      b.disabled = true;
      empty(out);
      h('p', 'JtDlp-mut', out, t('aiAsking'));
      me.o.post({ action: action, ai: ai, text: test.value }, function (status, a) {
        b.disabled = false;
        empty(out);
        if (status || !a) { me.fail(status, a); return; }
        if (a.problem) { warn(out, me.problem(a.problem)); } else { then(a); }
      });
    }
    b(t('aiTryDo'), 'check', 'aiTest', function (a) {
      h('p', a.violation ? 'JtDlp-warn' : 'JtDlp-good', out, t(a.violation ? 'aiFound' : 'aiClean', { n: a.seconds }) + (a.reason ? ' ' + a.reason : ''));
    });
    b(t('aiModels'), 'cases', 'aiModels', function (a) {
      var i;
      empty(list);
      for (i = 0; i < a.models.length; i++) { h('option', '', list).value = a.models[i]; }
      h('p', 'JtDlp-good', out, t('aiModelsAre', { names: a.models.slice(0, 30).join(', ') || '-' }));
    });
    function b(text, icon, action, then) { var e = U.button(row, text, icon, function () { ask(action, e, then); }); }
  };

  A.draw_ocr = function (box, turned) {
    var me = this, t = this.t, o = this.s.ocr, i, k, l, g, row, out, names = [], seen = {}, some = false;
    h('h2', 'JtDlp-part', box, t('ocrTitle'));
    this.check(box, t('ocrOn'), o.on, function (v) { o.on = v; turned(v); });
    h('p', 'JtDlp-notes', box, t('ocrText'));
    for (i = 0; i < this.a.servers.length; i++) { if (!this.a.servers[i].mailOnly) { this.eyes(box, this.a.servers[i], o.langs); some = some || this.a.servers[i].ocrTool; } }
    function add(n) { if (n !== 'osd' && !seen['k' + n]) { seen['k' + n] = 1; names.push(n); } }
    for (i = 0; i < o.langs.length; i++) { add(o.langs[i]); }
    for (i = 0; i < this.a.servers.length; i++) { l = this.a.servers[i].ocrLangs || []; for (k = 0; k < l.length; k++) { add(l[k]); } }
    names.sort();
    function one(n) {
      var s = t('lang_' + n);
      me.check(row, s === 'lang_' + n ? n : s, o.langs.join('+').split('+').indexOf(n) >= 0, function (v) {
        var a = [], j;
        for (j = 0; j < o.langs.length; j++) { if (o.langs[j] !== n) { a.push(o.langs[j]); } }
        if (v) { a.push(n); }
        o.langs = a;
      });
    }
    if (names.length) {
      l = h('div', 'JtDlp-langs', box);
      l.setAttribute('role', 'group');
      l.setAttribute('aria-label', t('ocrLangs'));
      h('div', 'JtDlp-group', l, t('ocrLangs'));
      row = h('div', 'JtDlp-row', l);
      for (i = 0; i < names.length; i++) { one(names[i]); }
      h('div', 'JtDlp-mut JtDlp-hint', l, t('ocrLangsHint'));
    }
    g = h('div', 'JtDlp-grid', box);
    this.input(g, t('ocrPages'), o.pages, function (v) { o.pages = v; }, t('ocrPagesHint'), 'number', 2);
    this.input(g, t('ocrMinutes'), o.minutes, function (v) { o.minutes = v; }, t('ocrMinutesHint'), 'number', 2);
    this.select(g, t('ocrSend'), o.send ? 'send' : 'ask', [['ask', t('aiSend_ask')], ['send', t('aiSend_send')]], function (v) { o.send = v === 'send'; }, t('ocrSendHint'));
    if (!some) { return; }
    row = h('div', 'JtDlp-row', box);
    out = h('div', '', box);
    out.setAttribute('role', 'status');
    k = U.button(row, t('ocrTry'), 'check', function () {
      k.disabled = true;
      empty(out);
      h('p', 'JtDlp-mut', out, t('ocrTrying'));
      me.o.post({ action: 'ocrTest', ocr: o }, function (status, a) {
        k.disabled = false;
        empty(out);
        if (status || !a) { me.fail(status, a); return; }
        if (a.problem) { warn(out, t('ocr_' + a.problem)); return; }
        h('p', 'JtDlp-good', out, t('ocrTook', { name: a.server, n: a.seconds }));
        h('p', 'JtDlp-mut', out, t('ocrRead', { text: a.text }));
      });
    });
  };

  /* ---------------------------------------------------------------- settings */
  A.draw_settings = function (box) {
    var me = this, t = this.t, s = this.s, m = ['off', 'observe', 'enforce'], i, f = h('fieldset', '', box), g;
    h('legend', '', f, t('mode'));
    function one(k) {
      var l = h('label', 'JtDlp-mode', f), e = h('input', '', l), d = h('span', '', l);
      e.type = 'radio'; e.name = 'JtDlpMode'; e.value = k; e.checked = s.mode === k;
      h('b', '', d, t('mode_' + k));
      h('span', 'JtDlp-mut', d, t('modeText_' + k));
      e.onchange = function () { s.mode = k; me.change(); };
    }
    for (i = 0; i < m.length; i++) { one(m[i]); }
    h('p', 'JtDlp-notes', box, t('modeChange'));
    h('p', 'JtDlp-notes', box, t('modeMilter'));
    g = h('div', 'JtDlp-grid', box);
    this.people(this.input(g, t('fallback'), s.fallback.join(', '), function (v) { s.fallback = split(v); }, t('fallbackHint'), '', 4));
    this.check(g, t('fallback') + t('colon') + t('mayOpen'), s.fallbackMay, function (v) { s.fallbackMay = v; }, 4);
    this.input(g, t('expireHours'), s.expireHours, function (v) { s.expireHours = v; }, t('expireHint'), 'number', 2);
    this.input(g, t('keepDays'), s.keepDays, function (v) { s.keepDays = v; }, t('keepHint'), 'number', 2);
    this.check(g, t('notify'), s.notify, function (v) { s.notify = v; }, 4);
    h('h2', 'JtDlp-part', box, t('auditTitle'));
    h('p', 'JtDlp-notes', box, t('auditIntro'));
    g = h('div', 'JtDlp-grid', box);
    this.people(this.input(g, t('auditors'), s.auditors.join(', '), function (v) { s.auditors = split(v); }, t('auditorsHint'), '', 4));
    this.check(g, t('copies'), s.copies, function (v) { s.copies = v; }, 4);
    h('div', 'JtDlp-mut JtDlp-hint JtDlp-w4 JtDlp-under', g, t('copiesHint'));
    this.input(g, t('copyGb'), s.copyGb, function (v) { s.copyGb = v; }, t('copyGbHint') + this.room(), 'number', 2);
    this.check(g, t('adminContent'), s.adminContent, function (v) { s.adminContent = v; }, 4);
    h('div', 'JtDlp-mut JtDlp-hint JtDlp-w4 JtDlp-under', g, t('adminContentHint'));
    h('h2', 'JtDlp-part', box, t('relaysTitle'));
    h('p', 'JtDlp-notes', box, t('relaysText'));
    g = h('div', 'JtDlp-grid', box);
    this.input(g, t('relays'), s.relays.join(', '), function (v) { s.relays = split(v); }, t('relaysHint'), '', 4);
  };

  /** how much the copies take now */
  A.room = function () {
    var i, l = this.a.servers, out = [];
    for (i = 0; i < l.length; i++) { if (l[i].copyBytes) { out.push(l[i].name + ' ' + U.size(l[i].copyBytes)); } }
    return out.length ? ' ' + this.t('copyUsed', { text: out.join(', ') }) : '';
  };

  return { Pages: Pages, csv: csv };
}());
