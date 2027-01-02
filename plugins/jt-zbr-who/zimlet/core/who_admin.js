/* jt-zbr-who - the pages of the administrator: the whole server, one account, settings. Without anything of the
 * Administration Console, so it can be tested alone. Everything from outside is written as text. ES3, ASCII. */
var JtWhoAdmin = (function () {
  var C = JtWhoCore, M = JtWhoMap, U = JtWhoUi, h = U.h, empty = U.empty, PAGE = 50;

  /* ---------------------------------------------------------------- several servers: which one a record is from */
  /** a.servers: [{id, name, missing}], a.server: the one that is shown, '' for all; with one server there is neither */
  function Several(t) {
    this.t = t;
    this.only = '';
    this.title = t('colServer');
  }
  var S = Several.prototype;
  S.missing = function (a) {
    var out = [], i, l = a.servers || [];
    for (i = 0; i < l.length; i++) { if (l[i].missing) { out.push(this.t('serverSays', { name: l[i].name, text: this.t('missing_' + l[i].missing) })); } }
    if (out.length) { out.unshift(this.t('partMissing', { missing: out.length, all: l.length })); }
    return out;
  };
  /** the first part of the name, when that is enough to tell them apart */
  S.brief = function (servers, i) {
    var j, n = servers[i].name.split('.')[0];
    for (j = 0; j < servers.length; j++) { if (j !== i && servers[j].name.split('.')[0] === n) { return servers[i].name; } }
    return n;
  };
  S.cell = function (td, a, list) {
    var i, l = list.slice(0).sort(function (x, y) { return x - y; }), out = [], all = [];
    for (i = 0; i < l.length; i++) { if (a.servers[l[i]]) { out.push(this.brief(a.servers, l[i])); all.push(a.servers[l[i]].name); } }
    td.appendChild(document.createTextNode(out.join(this.t('listComma'))));
    td.title = all.join('\n');
  };
  S.filter = function (page) {
    var me = this, l = page.a.servers, s, i, o;
    empty(page.filter);
    if (!l) { return; }
    s = h('select', 'JtWho-search JtWho-pick', page.filter);
    s.setAttribute('aria-label', this.title);
    for (i = -1; i < l.length; i++) { o = h('option', '', s, i < 0 ? this.t('allServers') : l[i].name); o.value = i < 0 ? '' : l[i].id; }
    s.value = page.a.server;
    s.onchange = function () { me.only = s.value; page.shown = PAGE; page.load(); };
  };

  /* ---------------------------------------------------------------- the whole server: a page with other numbers */
  function Overview(root, o) {
    this.sort = { accounts: 'ok', sources: 'ok' };
    U.Page.call(this, root, o);
  }
  function Base() { }
  Base.prototype = U.Page.prototype;
  var V = Overview.prototype = new Base();

  V.build = function () { Base.prototype.build.call(this); this.tab = 'accounts'; };

  function items(list, key) {
    var out = [], i, r, x;
    for (i = 0; i < list.length; i++) { r = list[i]; x = { ok: r[1], failed: r[2], others: r[3], last: r[4], ways: [], servers: r[5] || [] }; x[key] = r[0]; out.push(x); }
    return out;
  }

  V.draw = function () {
    var a = this.a, me = this, i, r = [1, 7, 30, 90], ok = 0, failed = 0, box = this.alert;
    if (!this.src || this.src.from !== a) { this.src = items(a.byIp, 'ip'); this.src.from = a; this.accounts = items(a.byAccount, 'name'); }
    for (i = 0; i < a.hours.length; i++) { ok += a.hours[i][1]; failed += a.hours[i][2]; }
    empty(box);
    box.className = 'JtWho-tiles';
    function tile(n, text, cls) { var t = h('div', 'JtWho-tile' + (cls || ''), box); h('b', '', t, me.num(n)); h('span', '', t, text); }
    tile(ok, this.t('tileOk'));
    tile(failed, this.t('tileFailed'), failed ? ' JtWho-bad' : '');
    tile(a.accountCount, this.t('tileAccounts'));
    tile(a.ipCount, this.t('tileSources'));
    empty(this.title);
    this.title.appendChild(document.createTextNode(this.t(this.view === 'map' ? 'titleMap' : 'titleTime', { range: this.t(a.days <= 1 ? 'lastDay' : 'lastDays', { n: a.days }) })));
    empty(this.views);
    this.viewButtons();
    this.parts();
    empty(this.ranges);
    for (i = 0; i < r.length; i++) { if (r[i] <= Math.max(7, a.maxDays)) { this.range(r[i]); } }
    this.out();
    if (this.view === 'map') { this.map(); } else { this.time(); }
    this.table();
    empty(this.foot);
    this.foot.appendChild(document.createTextNode(this.t('overviewFoot') + (a.cut ? ' ' + this.t('cut') : '')));
  };

  function nice(n) {
    var p = Math.pow(10, Math.floor(Math.log(Math.max(1, n)) / Math.LN10)), k = Math.max(1, n) / p;
    return Math.max(2, (k <= 1 ? 1 : k <= 2 ? 2 : k <= 5 ? 5 : 10) * p);
  }

  /** two charts with the same time axis: good ones above, refused ones below, each with its own scale */
  V.time = function () {
    var a = this.a, W = Math.max(420, this.stage.clientWidth || 900), left = 118, tops = [14, 158], heights = [112, 62], cols = C.columns(a.now, a.days), cw = (W - left - 8) / cols.length,
      sum = [], i, j, k, t, svg, big, x, y, hh, g, w = Math.min(26, Math.max(2, cw - 3)), H = 250, step, label, me = this, names = ['chartOk', 'chartFailed'];
    for (j = 0; j < cols.length; j++) { sum.push([0, 0]); }
    for (i = 0; i < a.hours.length; i++) {
      t = a.hours[i][0] * C.HOUR;
      for (j = 0; j < cols.length; j++) { if (t < cols[j].to && t + C.HOUR > cols[j].from) { sum[j][0] += a.hours[i][1]; sum[j][1] += a.hours[i][2]; break; } }
    }
    empty(this.stage);
    svg = M.el('svg', { width: W, height: H, viewBox: '0 0 ' + W + ' ' + H, 'class': 'JtWho-time' }, this.stage);
    for (k = 0; k < 2; k++) {
      big = 0;
      for (j = 0; j < sum.length; j++) { big = Math.max(big, sum[j][k]); }
      big = nice(big);
      M.el('text', { x: 0, y: tops[k] + 4.5, 'class': 'JtWho-lane' }, svg, this.t(names[k]));
      for (i = 0; i < 3; i++) {
        y = Math.round(tops[k] + heights[k] * i / 2) + 0.5;
        M.el('line', { x1: left, x2: W - 8, y1: y, y2: y, 'class': 'JtWho-line' }, svg);
        M.el('text', { x: left - 8, y: y + 4, 'text-anchor': 'end', 'class': 'JtWho-tick' }, svg, this.num(big * (2 - i) / 2));
      }
      for (j = 0; j < sum.length; j++) {
        if (!sum[j][k]) { continue; }
        hh = Math.max(2, heights[k] * sum[j][k] / big);
        x = left + j * cw + (cw - w) / 2;
        y = tops[k] + heights[k];
        i = Math.min(4, w / 2, hh);
        M.el('path', { d: 'M' + x + ' ' + y + 'v' + (i - hh) + 'q0 ' + (-i) + ' ' + i + ' ' + (-i) + 'h' + (w - 2 * i) + 'q' + i + ' 0 ' + i + ' ' + i + 'v' + (hh - i) + 'z', 'class': k ? 'JtWho-dot JtWho-failed JtWho-column' : 'JtWho-dot JtWho-column' }, svg);
      }
    }
    for (j = 0; j < cols.length; j++) {
      g = M.el('g', { 'class': 'JtWho-mark JtWho-whole', tabindex: sum[j][0] + sum[j][1] ? '0' : '-1', role: 'img' }, svg);
      M.el('rect', { x: left + j * cw, y: tops[0], width: cw, height: tops[1] + heights[1] - tops[0], 'class': 'JtWho-hit' }, g);
      this.column(g, cols[j], sum[j]);
    }
    step = a.days <= 1 ? 3 : a.days <= 7 ? 1 : a.days <= 31 ? 7 : 14;
    for (j = cols.length - 1; j >= 0; j -= step) {
      x = left + j * cw + cw / 2;
      label = a.days <= 1 ? me.date(cols[j].from, { hour: '2-digit', minute: '2-digit', hourCycle: 'h23' }) : j === cols.length - 1 ? me.t('today') : me.date(cols[j].from, { month: 'numeric', day: 'numeric' });
      M.el('text', { x: Math.min(x, W - 22), y: H - 8, 'text-anchor': 'middle', 'class': 'JtWho-tick' + (j === cols.length - 1 ? ' JtWho-now' : '') }, svg, label);
    }
    if (!a.hours.length) { h('div', 'JtWho-wait', this.stage, this.t('nothing')); }
  };

  V.column = function (g, col, n) {
    var me = this, lines = [this.a.days <= 1 ? this.when(col.from) : this.date(col.from, { month: 'numeric', day: 'numeric', weekday: 'short' }), this.t('tileOk') + ' ' + this.num(n[0]), this.t('tileFailed') + ' ' + this.num(n[1])];
    g.setAttribute('aria-label', lines.join(', '));
    g.onmouseover = g.onfocus = function () { var p = me.at(g); me.over(lines, p[0], p[1] + 4); };
    g.onmouseout = g.onblur = function () { me.out(); };
  };

  V.table = function () {
    var me = this, all, list = [], i, o, x, t, tb, tr, td, by = this.sort[this.tab], isAcc = this.tab === 'accounts', big = 1, more;
    empty(this.tabs);
    this.tabButton('accounts', this.t('tabAccounts'));
    this.tabButton('sources', this.t('tabSources'));
    empty(this.body);
    all = isAcc ? this.accounts : this.src;
    for (i = 0; i < all.length; i++) {
      x = all[i];
      o = isAcc ? {} : this.info[x.ip] || {};
      if (isAcc ? !this.query || x.name.toLowerCase().indexOf(this.query.toLowerCase()) >= 0 : C.matches(x, o, this.query, this.placeText(o))) { list.push(x); big = Math.max(big, x.ok, x.failed); }
    }
    if (!list.length) { h('div', 'JtWho-wait', this.body, this.t(all.length ? 'noMatch' : 'nothing')); return; }
    list.sort(function (p, q) { return q[by] - p[by] || q.ok - p.ok || q.last - p.last; });
    t = h('table', 'JtWho-table', h('div', 'JtWho-scroll', this.body));
    tr = h('tr', '', h('thead', '', t));
    function column(key, text, width) {
      var th = h('th', '', tr), b;
      th.setAttribute('scope', 'col');
      th.style.width = width;
      if (!key) { th.appendChild(document.createTextNode(text)); return; }
      b = h('button', 'JtWho-sort' + (key === by ? ' JtWho-on' : ''), th, text);
      b.type = 'button';
      if (key === by) { th.setAttribute('aria-sort', 'descending'); }
      b.onclick = function () { me.sort[me.tab] = key; me.table(); };
    }
    column('', this.t(isAcc ? 'colAccount' : 'colAddress'), '34%');
    if (!isAcc) { column('', this.t('colPlace'), '16%'); }
    column('ok', this.t('tileOk'), isAcc ? '20%' : '15%');
    column('failed', this.t('tileFailed'), isAcc ? '18%' : '14%');
    column('others', this.t(isAcc ? 'colSources' : 'colAccounts'), isAcc ? '12%' : '9%');
    column('last', this.t('colLast'), isAcc ? '16%' : '12%');
    if (this.manyServers()) { column('', this.o.several.title, '14%'); }
    tb = h('tbody', '', t);
    function bar(n, bad) {
      var c = h('td', '', tr), b;
      if (!n) { h('span', 'JtWho-zero', c, '0'); return; }
      b = h('div', 'JtWho-hbar' + (bad ? ' JtWho-bad' : ''), c);
      h('i', '', b).style.width = Math.max(2, 55 * n / big) + '%';
      h('span', '', b, me.num(n));
    }
    for (i = 0; i < Math.min(this.shown, list.length); i++) {
      x = list[i];
      tr = h('tr', '', tb);
      td = h('td', '', tr);
      if (isAcc) { this.link(td, x.name, this.openAccount(x.name)); } else {
        o = this.info[x.ip] || {};
        this.link(td, x.ip || this.t('unknownSource'), this.openSource(tr, x.ip));
        if (!x.ip) { h('small', '', td, this.t('unknownWhy')); }
        if (x.ip) { h('small', '', td, o.name || this.t('noName')); }
        h('td', '', tr, this.placeText(o) || this.t('noPlace'));
      }
      bar(x.ok, false);
      bar(x.failed, true);
      h('td', '', tr, this.num(x.others) + (x.others >= 1000 ? '+' : ''));
      h('td', '', tr, this.when(x.last));
      this.serverCell(tr, x.servers);
    }
    if (list.length > this.shown) { more = h('div', 'JtWho-more', this.body); this.button(more, this.t('showMore', { n: this.num(list.length - this.shown) }), null, function () { me.shown += 200; me.table(); }); }
  };

  V.link = function (parent, text, act) {
    var b = h('button', 'JtWho-link', parent, text);
    b.type = 'button';
    b.onclick = act;
    return b;
  };
  V.openAccount = function (name) { var me = this; return function () { me.o.onAccount(name); }; };

  /** the accounts of one address, in a row below it */
  V.openSource = function (tr, ip) {
    var me = this;
    return function () {
      var next = tr.nextSibling, row, td, n = me.serial, button = this;
      if (next && next.className === 'JtWho-inner') { next.parentNode.removeChild(next); button.setAttribute('aria-expanded', 'false'); return; }
      row = document.createElement('tr');
      row.className = 'JtWho-inner';
      td = h('td', '', row, me.t('loading'));
      td.colSpan = 7;
      tr.parentNode.insertBefore(row, next);
      button.setAttribute('aria-expanded', 'true');
      me.o.post({ action: 'source', ip: ip, days: me.days, server: me.o.several.only }, function (error, a) {
        var i, l, d;
        if (me.gone || n !== me.serial || !row.parentNode) { return; }
        empty(td);
        if (error) { td.appendChild(document.createTextNode(me.t('noAnswer'))); return; }
        l = items(a.accounts, 'name');
        l.sort(function (p, q) { return q.ok - p.ok || q.failed - p.failed; });
        for (i = 0; i < Math.min(100, l.length); i++) {
          d = h('div', 'JtWho-who', td);
          me.link(d, l[i].name, me.openAccount(l[i].name));
          h('span', '', d, (l[i].ok ? me.t('okTimes', { n: me.num(l[i].ok) }) : '') + (l[i].ok && l[i].failed ? me.t('comma') : '') + (l[i].failed ? me.t('failedTimes', { n: me.num(l[i].failed) }) : ''));
        }
        if (a.count > 100) { h('div', '', td, me.t('andMore', { n: me.num(a.count - Math.min(100, l.length)) })); }
        if (!l.length) { td.appendChild(document.createTextNode(me.t('nothing'))); }
        d = me.o.several.missing(a);
        for (i = 0; i < d.length; i++) { h('div', 'JtWho-hint', td, d[i]); }
      });
    };
  };

  /* ---------------------------------------------------------------- settings */
  function Form(root, o) {
    this.root = root;
    this.o = o;
    this.f = {};
    h('div', 'JtWho-wait', root, o.text('loading'));
    this.load('state', '');
  }
  var F = Form.prototype;
  F.t = function (k, v) { return this.o.text(k, v); };
  F.close = function () { this.gone = true; clearTimeout(this.timer); empty(this.root); };
  F.resize = function () { };

  F.load = function (action, message) {
    var me = this;
    this.o.post({ action: action }, function (error, a) {
      if (me.gone) { return; }
      if (error) { empty(me.root); h('div', 'JtWho-wait', me.root, me.t(error === 401 ? 'noSession' : 'noAnswer')); return; }
      me.draw(a, message);
    });
  };

  F.time = function (ms) { try { return new Intl.DateTimeFormat(this.o.locale.replace('_', '-'), { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(ms)); } catch (e) { return new Date(ms).toLocaleString(); } };
  F.country = function (c) { try { return new Intl.DisplayNames([this.o.locale.replace('_', '-')], { type: 'region' }).of(c) || c; } catch (e) { return c; } };

  /** the other mailbox servers, asked just now, and the mail servers on which no plugin can run */
  F.servers = function (state, a, box) {
    var i, x, l = a.others || [], bad;
    if (l.length) { this.hint(box, 'perServer', { name: a.name }); }
    for (i = 0; i < l.length; i++) {
      x = l[i];
      if (x.missing) { state(false, this.t('serverSays', { name: x.name, text: this.t('missing_' + x.missing) })); continue; }
      bad = [];
      if (!x.auditOk) { bad.push(this.t('stateAudit')); }
      if (!x.trusted) { bad.push(this.t('stateTrusted')); }
      if (x.dropped) { bad.push(this.t('stateDropped', { n: x.dropped })); }
      if (x.clock) { bad.push(this.t('serverClock', { n: Math.round(Math.abs(x.clock) / 60) })); }
      if (x.keepDays !== a.settings.keepDays) { bad.push(this.t('serverKeep', { n: x.keepDays })); }
      if (x.version !== a.version) { bad.push(this.t('serverVersion', { version: x.version })); }
      state(!bad.length, this.t('serverSays', { name: x.name, text: bad.length ? bad.join(/^(zh|ja)/.test(this.o.locale) ? '' : ' ') : this.t('serverReading', { version: x.version, n: x.keepDays }) }));
    }
    l = a.mtaOnly || [];
    if (l.length) { this.hint(box, 'mtaOnly', { names: l.join(this.t('listComma')) }); }
  };

  F.section = function (key) { var s = h('section', 'JtWho-card JtWho-form', this.root); h('h2', '', s, this.t(key)); return s; };
  F.hint = function (parent, key, v) { return h('p', 'JtWho-hint', parent, this.t(key, v)); };

  F.input = function (parent, key, value, width, type) {
    var l = h('label', 'JtWho-field', parent), i;
    h('span', '', l, this.t('set_' + key));
    i = h('input', 'JtWho-search', l);
    i.type = type || 'text';
    i.style.width = width + 'px';
    i.value = value;
    i.setAttribute('autocomplete', type === 'password' ? 'new-password' : 'off');
    i.spellcheck = false;
    this.f[key] = i;
    return l;
  };
  F.check = function (parent, key, value) {
    var l = h('label', 'JtWho-check', parent), i = h('input', '', l);
    i.type = 'checkbox';
    i.checked = value;
    h('span', '', l, this.t('set_' + key));
    this.f[key] = i;
    return i;
  };
  /** a secret is never sent back to the page: only that there is one */
  F.secret = function (parent, key, isSet) {
    var l = this.input(parent, key, '', 330, 'password'), b, me = this;
    if (!isSet) { return; }
    this.f[key].placeholder = this.t('secretSet');
    b = h('button', 'JtWho-btn', l, this.t('remove'));
    b.type = 'button';
    b.onclick = function () { var s = {}; s[key] = null; me.save(s); };
  };
  F.button = function (parent, key, act, cls) {
    var b = h('button', 'JtWho-btn' + (cls ? ' ' + cls : ''), parent, this.t(key)), me = this;
    b.type = 'button';
    b.onclick = function () { act.call(me, b); };
    return b;
  };

  F.draw = function (a, message) {
    var s = a.settings, me = this, box, line, i, r, names = ['none', 'ipam', 'maxmind'], good = true;
    this.a = a;
    this.f = {};
    empty(this.root);
    box = this.section('state');
    function state(ok, text) { good = good && ok; h('div', 'JtWho-state ' + (ok ? 'JtWho-good' : 'JtWho-attention'), box, text); }
    if (a.auditOk && !a.error) { state(true, me.t('stateReading', { time: me.time(a.lastRead), since: me.time(a.since) })); } else { state(false, me.t('stateAudit')); }
    if (!a.mailOk) { state(false, me.t('stateMail')); }
    if (!a.trusted) { state(false, me.t('stateTrusted')); }
    if (a.dropped) { state(false, me.t('stateDropped', { n: a.dropped })); }
    if (a.lookupProblem) { state(false, me.t('problem_' + a.lookupProblem)); }
    this.until(state, s);
    this.servers(state, a, box);

    box = this.section('keep');
    this.input(box, 'keepDays', s.keepDays, 70);
    this.input(box, 'userDays', s.userDays, 70);
    this.hint(box, 'keepHint');

    box = this.section('names');
    this.check(box, 'dns', s.dns);
    this.check(box, 'ipamNames', s.ipamNames).onchange = function () { me.parts(); };

    box = this.section('places');
    for (i = 0; i < names.length; i++) {
      line = h('label', 'JtWho-check', box);
      r = h('input', '', line);
      r.type = 'radio';
      r.name = 'JtWhoPlaces';
      r.value = names[i];
      r.checked = s.places === names[i];
      r.onchange = function () { me.parts(); };
      h('span', '', line, this.t('places_' + names[i]));
      this.f['places_' + names[i]] = r;
    }
    line = this.input(box, 'home', s.home, 60);
    this.f.home.maxLength = 2;
    this.f.home.placeholder = a.homeAuto;
    this.homeName = h('span', 'JtWho-hint', line);
    this.f.home.oninput = function () { me.showHome(); };
    this.showHome();
    this.hint(box, 'homeHint');

    this.ipam = box = this.section('ipam');
    this.input(box, 'ipamUrl', s.ipamUrl, 330).lastChild.placeholder = 'https://ipam.example.com';
    this.secret(box, 'ipamToken', a.settings.ipamTokenSet);
    this.input(box, 'ipamUntil', s.ipamUntil, 160, 'date');
    this.hint(box, 'ipamHint');
    line = h('div', 'JtWho-line2', box);
    this.button(line, 'test', this.test);
    this.testSays = h('span', 'JtWho-says', line);
    this.testSays.setAttribute('role', 'status');

    this.maxmind = box = this.section('maxmind');
    this.input(box, 'account', s.account, 160);
    this.secret(box, 'key', a.settings.keySet);
    this.hint(box, 'maxmindHint');
    line = h('div', 'JtWho-line2', box);
    if (a.settings.keySet && s.account && s.places === 'maxmind') { this.button(line, 'fetch', function (b) { b.disabled = true; me.load('fetch', ''); }); }
    h('span', 'JtWho-says' + (/^(|ok|running)$/.test(a.download) ? '' : ' JtWho-bad2'), line, (a.download ? this.t('download_' + a.download) + ' ' : '') + (a.databaseBuilt ? this.t('database', { time: this.time(a.databaseBuilt) }) : this.t('noDatabase')));

    line = h('div', 'JtWho-line2', this.root);
    this.button(line, 'save', function () { this.save({}); }, 'JtWho-pri');
    this.says = h('span', 'JtWho-says', line, message || '');
    this.says.setAttribute('role', 'status');
    this.parts();
    clearTimeout(this.timer);
    if (a.download === 'running') { this.timer = setTimeout(function () { if (!me.gone && !me.dirty()) { me.load('state', ''); } }, 5000); }
  };

  /** the token of jt-ipam ends on a day; say so before that */
  F.until = function (state, s) {
    var days, d;
    if (!s.ipamUntil || !(s.ipamNames || s.places === 'ipam')) { return; }
    d = s.ipamUntil.split('-');
    days = Math.round((new Date(+d[0], d[1] - 1, +d[2]).getTime() - new Date().getTime()) / C.DAY + 0.5);
    if (days < 0) { state(false, this.t('tokenOver')); } else if (days <= 14) { state(false, this.t('tokenSoon', { n: days })); }
  };

  F.showHome = function () {
    var v = this.f.home.value.toUpperCase();
    empty(this.homeName);
    this.homeName.appendChild(document.createTextNode(v ? (/^[A-Z]{2}$/.test(v) ? this.country(v) : '') : this.t('homeAuto', { country: this.a.homeAuto ? this.country(this.a.homeAuto) : '-' })));
  };

  /** only what the choices above need */
  F.parts = function () {
    this.ipam.style.display = this.f.ipamNames.checked || this.f.places_ipam.checked ? '' : 'none';
    this.maxmind.style.display = this.f.places_maxmind.checked ? '' : 'none';
  };

  F.values = function () {
    var f = this.f, s = { keepDays: f.keepDays.value, userDays: f.userDays.value, dns: f.dns.checked, ipamNames: f.ipamNames.checked, places: f.places_ipam.checked ? 'ipam' : f.places_maxmind.checked ? 'maxmind' : 'none',
      home: f.home.value, ipamUrl: f.ipamUrl.value, ipamUntil: f.ipamUntil.value, account: f.account.value }, k = ['keepDays', 'userDays'], i;
    for (i = 0; i < k.length; i++) { s[k[i]] = /^\s*\d{1,4}\s*$/.test(s[k[i]]) ? parseInt(s[k[i]], 10) : 0; }
    if (f.ipamToken.value) { s.ipamToken = f.ipamToken.value; }
    if (f.key.value) { s.key = f.key.value; }
    return s;
  };
  F.dirty = function () {
    var v = this.values(), s = this.a.settings, k;
    for (k in v) { if (v.hasOwnProperty(k) && v[k] !== s[k]) { return true; } }
    return false;
  };

  F.problem = function (a) {
    var m = /^field_(\w+)$/.exec((a && a.error) || '');
    return m ? this.t('badField', { field: this.t(m[1] === 'places' ? 'places' : 'set_' + m[1]) }) : this.t('noAnswer');
  };
  F.tell = function (e, text, bad) { empty(e); e.className = 'JtWho-says ' + (bad ? 'JtWho-bad2' : 'JtWho-good2'); e.appendChild(document.createTextNode(text)); };

  F.save = function (extra) {
    var me = this, s = this.values(), k;
    for (k in extra) { if (extra.hasOwnProperty(k)) { s[k] = extra[k]; } }
    this.tell(this.says, this.t('saving'), false);
    this.o.post({ action: 'save', settings: s }, function (error, a) {
      if (me.gone) { return; }
      if (error) { me.tell(me.says, me.problem(a), true); return; }
      me.draw(a, me.t('saved'));
      me.says.className = 'JtWho-says JtWho-good2';
    });
  };

  F.test = function (b) {
    var me = this;
    b.disabled = true;
    this.tell(this.testSays, this.t('testing'), false);
    this.o.post({ action: 'test', settings: this.values() }, function (error, a) {
      b.disabled = false;
      if (me.gone) { return; }
      if (error) { me.tell(me.testSays, me.problem(a), true); return; }
      me.tell(me.testSays, me.t(a.problem ? 'test_' + a.problem : 'test_ok'), !!a.problem);
    });
  };

  /* ---------------------------------------------------------------- all three */
  function Pages(root, o) {
    var me = this;
    this.root = root;
    this.o = o;
    this.name = '';
    this.o.several = new Several(o.text);
    this.head = h('div', 'JtWho-tabset JtWho-top', root);
    this.box = h('div', '', root);
    this.o.onAccount = function (name) { me.name = name; me.show('account'); };
    this.show('overview');
  }
  var A = Pages.prototype, TABS = ['overview', 'account', 'settings'];

  A.show = function (tab) {
    var i, b, me = this;
    this.tab = tab;
    empty(this.head);
    for (i = 0; i < TABS.length; i++) {
      b = h('button', 'JtWho-btn JtWho-tab' + (TABS[i] === tab ? ' JtWho-on' : ''), this.head, this.o.text('page_' + TABS[i]));
      b.type = 'button';
      b.setAttribute('role', 'tab');
      b.setAttribute('aria-selected', TABS[i] === tab ? 'true' : 'false');
      b.onclick = (function (t) { return function () { me.o.several.only = ''; me.show(t); }; }(TABS[i]));
    }
    this.leave();
    if (tab === 'overview') { this.page = new Overview(this.box, this.with_(function (days) { return { action: 'overview', days: days, server: me.o.several.only }; })); }
    if (tab === 'settings') { this.page = new Form(this.box, this.o); }
    if (tab === 'account') { this.account(); }
  };
  A.with_ = function (body) {
    var o = {}, k;
    for (k in this.o) { if (this.o.hasOwnProperty(k)) { o[k] = this.o[k]; } }
    o.body = body;
    return o;
  };
  A.leave = function () { if (this.page) { this.page.close(); this.page = null; } empty(this.box); };

  A.account = function () {
    var me = this, f = h('form', 'JtWho-bar JtWho-ask2', this.box), i, b, box = h('div', '', this.box), o;
    i = h('input', 'JtWho-search', f);
    i.type = 'text';
    i.maxLength = 256;
    i.style.width = '320px';
    i.value = this.name;
    i.placeholder = this.o.text('accountHint');
    i.setAttribute('aria-label', this.o.text('accountHint'));
    b = h('button', 'JtWho-btn JtWho-pri', f, this.o.text('showAccount'));
    b.type = 'submit';
    function open() {
      if (me.page) { me.page.close(); me.page = null; }
      empty(box);
      me.name = i.value.replace(/^\s+|\s+$/g, '');
      if (!me.name) { return; }
      o = me.with_(function (days) { return { action: 'account', name: me.name, days: days, server: me.o.several.only }; });
      o.quiet = true;
      me.page = new U.Page(box, o);
    }
    f.onsubmit = function () { open(); return false; };
    if (this.name) { open(); } else { i.focus(); }
  };
  A.resize = function () { if (this.page) { this.page.resize(); } };
  A.close = function () { this.leave(); };

  return { Pages: Pages, Overview: Overview, Form: Form };
}());
