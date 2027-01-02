/* jt-zbr-who - the page: chart, map, table, source statistics. The same in the Classic, Modern and administration client.
 * Every text from outside (programs, names, places) is written as text, never as HTML. ES3, ASCII. */
var JtWhoUi = (function () {
  var C = JtWhoCore, M = JtWhoMap, PAGE = 50;

  function h(name, cls, parent, text) {
    var e = document.createElement(name);
    if (cls) { e.className = cls; }
    if (text !== undefined && text !== null) { e.appendChild(document.createTextNode(text)); }
    if (parent) { parent.appendChild(e); }
    return e;
  }
  function empty(e) { while (e.firstChild) { e.removeChild(e.firstChild); } }

  /** o: {text(key, values), locale, post(body, done(error, answer)), map(file, done(outlines)), known: {}, onKnown(ip, time), onNotMe(), body(days),
   *  several: only for the administrator of several servers, see who_admin.js} */
  function Page(root, o) {
    this.root = root;
    this.o = o;
    this.days = 7;
    this.view = 'time';
    this.tab = 'list';
    this.query = '';
    this.shown = PAGE;
    this.info = {};
    this.outlines = {};
    this.serial = 0;
    this.tries = 0;
    this.known = o.known || {};
    this.build();
    this.load();
  }
  var P = Page.prototype;

  P.t = function (k, v) { return this.o.text(k, v); };
  P.num = function (n) { try { return n.toLocaleString(this.tag()); } catch (e) { return String(n); } };
  P.tag = function () { return this.o.locale.replace('_', '-'); };
  P.country = function (c) {
    if (!c) { return ''; }
    try { this.names = this.names || new Intl.DisplayNames([this.tag()], { type: 'region' }); return this.names.of(c) || c; } catch (e) { return c; }
  };
  P.date = function (ms, how) {
    try { return new Intl.DateTimeFormat(this.tag(), how).format(new Date(ms)); } catch (e) { return new Date(ms).toLocaleString(); }
  };
  P.when = function (ms) {
    var d = new Date(this.a.now), today = new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime(), y = new Date(d.getFullYear(), d.getMonth(), d.getDate() - 1).getTime(),
      time = this.date(ms, { hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
    if (ms >= today) { return this.t('today') + ' ' + time; }
    if (ms >= y) { return this.t('yesterday') + ' ' + time; }
    return this.date(ms, { month: 'numeric', day: 'numeric' }) + ' ' + time;
  };
  P.programName = function (g) {
    var name = g.program === 'Apple Calendar' ? this.t('appleCalendar') : g.program === 'Apple Contacts' ? this.t('appleContacts') : g.program;
    if (g.ways.length === 1 && g.ways[0] === 'ADMIN') { return this.t('byAdmin'); }
    if (!g.program) { return this.t(g.ways.length === 1 && g.ways[0] === 'WEB' ? 'unknownBrowser' : 'unknownProgram'); }
    return g.system && g.system !== g.program ? this.t('programOn', { program: name, system: g.system }) : name;
  };
  P.wayNames = function (ways) {
    var out = [], i, all = ['WEB', 'IMAP', 'POP3', 'SMTP', 'PHONE', 'DAV', 'ADMIN', 'OTHER'];
    for (i = 0; i < all.length; i++) { if (C.indexOf(ways, all[i]) >= 0) { out.push(this.t('way' + all[i])); } }
    return out.join(this.t('listComma'));
  };
  /** the databases have no Traditional Chinese names; some are in the texts: "Taipei=...|Hsinchu=..." */
  P.city = function (i) {
    var all, k, n = i.country === 'TW' ? String(i.city || '').replace(/ (City|County|District|Township)$/, '').toLowerCase().replace(/[^a-z]/g, '') : '', best, j, d, near = Infinity;
    if (!n) { return i.city; }
    all = '|' + this.t('citiesTW') + '|';
    k = all.indexOf('|' + n + '=');
    if (k < 0) { return i.city; }
    best = all.substring(k + n.length + 2, all.indexOf('|', k + 1)).split('/');
    for (j = 0, k = best[0]; best.length > 1 && j < best.length; j++) {   // places spelled alike: the one at about this latitude
      d = Math.abs(parseFloat(best[j].split('@')[1]) - i.lat);
      if (d < near) { near = d; k = best[j]; }
    }
    return k.split('@')[0];
  };
  P.placeText = function (i) {
    if (i.country) { return i.city ? this.t('cityIn', { city: this.city(i), country: this.country(i.country) }) : this.country(i.country); }
    return i.internal ? this.t('internal') : '';
  };

  P.button = function (parent, text, on, act, cls) {
    var b = h('button', 'JtWho-btn' + (cls ? ' ' + cls : '') + (on ? ' JtWho-on' : ''), parent, text), me = this;
    b.type = 'button';
    if (on !== null) { b.setAttribute('aria-pressed', on ? 'true' : 'false'); }
    b.onclick = function () { act.call(me); };
    return b;
  };

  /** a small drawing in front of the words of a button; the words stay what is read aloud */
  P.sign = function (b, name) { b.insertBefore(icon(name, 'JtWho-sign'), b.firstChild); };

  P.build = function () {
    var r = this.root, me = this, s;
    empty(r);
    this.part = h('div', '', r);
    this.alert = h('div', '', r);
    this.card = h('section', 'JtWho-card', r);
    s = h('div', 'JtWho-bar', this.card);
    this.title = h('b', 'JtWho-title', s);
    this.views = h('span', 'JtWho-seg', s);
    h('span', 'JtWho-gap', s);
    this.ranges = h('span', 'JtWho-seg', s);
    this.stage = h('div', 'JtWho-stage', this.card);
    this.tip = h('div', 'JtWho-tip', this.card);
    this.tip.style.display = 'none';
    s = h('div', 'JtWho-bar JtWho-tabs', r);
    this.tabs = h('span', 'JtWho-tabset', s);
    h('span', 'JtWho-gap', s);
    this.filter = h('span', '', s);
    this.search = h('input', 'JtWho-search', s);
    this.search.type = 'text';
    this.search.placeholder = this.t('search');
    this.search.setAttribute('aria-label', this.t('search'));
    this.search.oninput = function () { me.query = me.search.value.replace(/^\s+|\s+$/g, ''); me.shown = PAGE; me.table(); };
    this.body = h('div', '', r);
    this.foot = h('p', 'JtWho-foot', r);
    h('div', 'JtWho-wait', this.stage, this.t('loading'));
  };

  P.load = function () {
    var me = this, n = ++this.serial, body = this.o.body ? this.o.body(this.days) : { action: 'mine', days: this.days };
    this.o.post(body, function (error, a) {
      if (me.gone || n !== me.serial) { return; }
      if (error) {
        empty(me.stage); empty(me.body);
        h('div', 'JtWho-wait', me.stage, me.t(error === 401 ? 'noSession' : 'noAnswer'));
        me.sign(me.button(me.stage.firstChild, me.t('again'), null, me.load), 'again');
        return;
      }
      me.a = a;
      me.info = a.sources;
      me.tries = 0;
      me.draw();
      me.later(a.waiting);
    });
  };

  /** names and places come a little later; the page asks for a minute at most */
  P.later = function (waiting) {
    var me = this, n = this.serial;
    if (!waiting || !waiting.length || this.tries++ > 14) { return; }
    this.timer = setTimeout(function () {
      if (me.gone || n !== me.serial) { return; }
      me.o.post({ action: 'sources', ips: waiting }, function (error, a) {
        var ip, some = false;
        if (error || me.gone || n !== me.serial) { return; }
        for (ip in a.sources) { if (a.sources.hasOwnProperty(ip) && C.indexOf(a.waiting, ip) < 0) { me.info[ip] = a.sources[ip]; some = true; } }
        if (some) { me.draw(); }
        me.later(a.waiting);
      });
    }, this.tries < 4 ? 900 : 5000);
  };

  P.draw = function () {
    var a = this.a, i, r, me = this;
    this.list = C.rows(a, 0);
    this.src = C.sources(this.list);
    for (i = 0; i < this.src.length; i++) { this.src[i].isNew = this.src[i].ok > 0 && C.isNew(a, this.src[i].ip, this.src[i].firstSeen, this.known); }
    empty(this.title);
    this.title.appendChild(document.createTextNode(this.t(this.view === 'map' ? 'titleMap' : 'titleTime', { range: this.t(a.days <= 1 ? 'lastDay' : 'lastDays', { n: a.days }) })));
    empty(this.views);
    this.viewButtons();
    this.parts();
    empty(this.ranges);
    r = [1, 7, 30, 90];
    for (i = 0; i < r.length; i++) { if (r[i] <= Math.max(7, a.maxDays)) { this.range(r[i]); } }
    this.warn();
    this.out();
    if (this.view === 'map') { this.map(); } else { this.time(); }
    this.table();
    this.foot.innerHTML = '';
    this.foot.appendChild(document.createTextNode(this.t('foot', { n: a.maxDays }) + (a.cut ? ' ' + this.t('cut') : '')));
  };
  /** not every server of this Zimbra has answered: what is shown is not everything, and that is said */
  P.parts = function () {
    var p = this.a.parts, lines, box, d, i;
    empty(this.part);
    if (this.o.several) { this.o.several.filter(this); }
    lines = this.o.several ? this.o.several.missing(this.a) : p && p.missing ? [this.t('partMissing', { missing: this.num(p.missing), all: this.num(p.all) })] : [];
    if (!lines.length) { return; }
    box = h('div', 'JtWho-alert', this.part);
    box.setAttribute('role', 'status');
    box.appendChild(icon('warn'));
    d = h('div', 'JtWho-grow', box);
    for (i = 0; i < lines.length; i++) { h(i ? 'div' : 'b', '', d, lines[i]); }
    this.sign(this.button(box, this.t('again'), null, this.load), 'again');
  };
  /** the column with the servers, when there are several and the page is the administrator's */
  P.manyServers = function () { return !!(this.o.several && this.a.servers); };
  P.wide = function (n) { return (this.manyServers() ? Math.round(n * 0.85) : n) + '%'; };
  P.serverCell = function (tr, list) { if (this.manyServers()) { this.o.several.cell(h('td', '', tr), this.a, list); } };

  P.viewButtons = function () {
    var me = this;
    this.sign(this.button(this.views, this.t('viewTime'), this.view === 'time', function () { me.view = 'time'; me.draw(); }), 'time');
    this.sign(this.button(this.views, this.t('viewMap'), this.view === 'map', function () { me.view = 'map'; me.draw(); }), 'map');
  };
  P.range = function (n) {
    this.button(this.ranges, this.t(n === 1 ? 'range1' : 'range', { n: n }), this.a.days === Math.min(n, this.a.maxDays), function () { this.days = n; this.shown = PAGE; this.load(); });
  };

  /** the newest address that was never there before */
  P.warn = function () {
    var i, s, n = null, box, d, o, me = this;
    empty(this.alert);
    if (this.o.quiet) { return; }
    for (i = 0; i < this.src.length; i++) { s = this.src[i]; if (s.isNew && !(this.info[s.ip] || {}).internal && (!n || s.firstSeen > n.firstSeen)) { n = s; } }
    if (!n) { return; }
    o = this.info[n.ip] || {};
    box = h('div', 'JtWho-alert', this.alert);
    box.appendChild(icon('warn'));
    d = h('div', 'JtWho-grow', box);
    h('b', '', d, this.t('newSource', { when: this.when(n.firstSeen), source: [n.ip, this.placeText(o), this.newProgram(n.ip) || this.wayNames(n.ways)].join(this.t('comma')).replace(this.t('comma') + this.t('comma'), this.t('comma')) }));
    h('div', '', d, this.t('newSourceMore'));
    this.sign(this.button(box, this.t('itWasMe'), null, function () { me.known[n.ip] = n.firstSeen; me.o.onKnown(n.ip, n.firstSeen); me.draw(); }), 'me');
    this.sign(this.button(box, this.t('notMe'), null, function () { me.o.onNotMe(); }, 'JtWho-pri'), 'notme');
  };
  /** the device that signed in first from there: "iPhone 16" tells more than the way it came */
  P.newProgram = function (ip) {
    var i, r, first = null;
    for (i = 0; i < this.list.length; i++) { r = this.list[i]; if (r.ip === ip && r.ok && r.program && (!first || r.first < first.first)) { first = r; } }
    return first ? this.programName({ program: first.program, system: first.system, ways: [first.way] }) : '';
  };

  var ICONS = {
    warn: ['M12 3 2 21h20z', 'M12 10v5M12 17.5v1'],
    again: ['M20 11a8 8 0 1 0-2.300 5.700', 'M20 4v7h-7'],
    time: ['M3 5v14h18', 'M7 14h.01M12 9h.01M17 12h.01'],
    map: ['M12 21s-7-6.2-7-11.5a7 7 0 0 1 14 0C19 14.8 12 21 12 21z', 'M12 7.2a2.4 2.4 0 1 0 .01 0z'],
    me: ['M9 4a4 4 0 1 0 .01 0z', 'M2 20c0-4 3-6.5 7-6.5 1.6 0 3 .4 4.200 1.100', 'M14.500 18.500l2.500 2.500 5-5.500'],
    notme: ['M9 4a4 4 0 1 0 .01 0z', 'M2 20c0-4 3-6.5 7-6.5 1.6 0 3 .4 4.200 1.100', 'M16 16l5 5M21 16l-5 5']
  };
  function icon(n, cls) {
    var size = cls ? 16 : 22, s = M.el('svg', { width: size, height: size, viewBox: '0 0 24 24', 'class': cls || 'JtWho-icon', 'aria-hidden': 'true' }), i;
    for (i = 0; i < ICONS[n].length; i++) { M.el('path', { d: ICONS[n][i], 'class': n === 'time' && i ? 'JtWho-dots' : '' }, s); }
    return s;
  }

  P.over = function (lines, x, y) {
    var i, w;
    empty(this.tip);
    for (i = 0; i < lines.length; i++) { h(i ? 'div' : 'b', '', this.tip, lines[i]); }
    this.tip.style.display = '';
    w = this.card.offsetWidth;
    this.tip.style.left = Math.max(4, Math.min(w - this.tip.offsetWidth - 4, x - this.tip.offsetWidth / 2)) + 'px';
    this.tip.style.top = (y - this.tip.offsetHeight - 8 < 0 ? y + 22 : y - this.tip.offsetHeight - 8) + 'px';
  };
  P.out = function () { this.tip.style.display = 'none'; };
  P.at = function (e) { var a = e.getBoundingClientRect(), b = this.card.getBoundingClientRect(); return [a.left - b.left + a.width / 2, a.top - b.top]; };

  P.keys = function (parent, isNew) {
    var k = h('div', 'JtWho-keys', parent), s, me = this;
    function one(cls, text, shape) { s = h('span', '', k); s.appendChild(shape); s.appendChild(document.createTextNode(text)); }
    function svg(f) { var v = M.el('svg', { width: 20, height: 20, 'aria-hidden': 'true' }); f(v); return v; }
    one('', me.t('keyOk'), svg(function (v) { M.el('circle', { cx: 10, cy: 10, r: 5, 'class': 'JtWho-dot' }, v); }));
    if (isNew) { one('', me.t('keyNew'), svg(function (v) { M.el('circle', { cx: 10, cy: 10, r: 4, 'class': 'JtWho-dot' }, v); M.el('circle', { cx: 10, cy: 10, r: 8, 'class': 'JtWho-ring' }, v); })); }
    one('', me.t('keyFailed'), svg(function (v) { M.el('path', { d: 'M10 4l7 12h-14z', 'class': 'JtWho-dot JtWho-failed' }, v); }));
  };

  P.time = function () {
    var me = this, W = Math.max(420, this.stage.clientWidth || 900), left = 118, RH = 30, cols = C.columns(this.a.now, this.a.days), cw, data, names = [], i, j, n, c, y, x, r, svg, g, anyNew = false, step, label, H, big = 1;
    data = C.chart(this.list, cols, function (row) { return C.isNew(me.a, row.ip, row.firstSeen, me.known); });
    for (i = 0; i < C.WAYS.length; i++) { if (i < 4 || data[C.WAYS[i]]) { names.push(C.WAYS[i]); } }
    names.push('FAILED');
    for (i = 0; i < names.length; i++) {   // room for the longest name
      label = this.t('lane' + names[i]);
      for (j = 0, x = 16; j < label.length; j++) { x += label.charCodeAt(j) > 255 ? 13.5 : 7.4; }
      left = Math.max(left, x);
    }
    cw = (W - left - 8) / cols.length;
    H = names.length * RH + 28;
    for (n in data) { for (j = 0; j < data[n].length; j++) { if (data[n][j]) { big = Math.max(big, data[n][j].count); } } }
    empty(this.stage);
    svg = M.el('svg', { width: W, height: H, viewBox: '0 0 ' + W + ' ' + H, 'class': 'JtWho-time' }, this.stage);
    for (i = 0; i < names.length; i++) {
      n = names[i]; y = i * RH + RH / 2;
      M.el('text', { x: 0, y: y + 4.5, 'class': 'JtWho-lane' }, svg, this.t('lane' + n));
      M.el('line', { x1: left, x2: W - 8, y1: y, y2: y, 'class': 'JtWho-line' }, svg);
      for (j = 0; j < cols.length; j++) {
        c = data[n] && data[n][j];
        if (!c) { continue; }
        x = left + j * cw + cw / 2;
        r = Math.min(cw / 2 - 1, 4 + 7 * Math.log(c.count) / Math.LN10 / Math.max(1, Math.log(big) / Math.LN10));
        r = Math.max(3.5, r);
        g = M.el('g', { 'class': 'JtWho-mark' + (n === 'FAILED' ? ' JtWho-bad' : ''), tabindex: '0', role: 'img' }, svg);
        M.el('rect', { x: x - Math.max(cw / 2, 8), y: y - RH / 2, width: Math.max(cw, 16), height: RH, 'class': 'JtWho-hit' }, g);
        if (n === 'FAILED') { M.el('path', { d: 'M' + x + ' ' + (y - r - 1) + 'l' + (r + 1.5) + ' ' + (2 * r + 1) + 'h-' + (2 * r + 3) + 'z', 'class': 'JtWho-dot' }, g); }
        else { M.el('circle', { cx: x, cy: y, r: r, 'class': 'JtWho-dot' }, g); }
        if (c.isNew) { anyNew = true; M.el('circle', { cx: x, cy: y, r: r + 4, 'class': 'JtWho-ring' }, g); }
        this.point(g, n, cols[j], c);
      }
    }
    step = this.a.days <= 1 ? 3 : this.a.days <= 7 ? 1 : this.a.days <= 31 ? 7 : 14;
    for (j = cols.length - 1; j >= 0; j -= step) {
      x = left + j * cw + cw / 2;
      label = this.a.days <= 1 ? this.date(cols[j].from, { hour: '2-digit', minute: '2-digit', hourCycle: 'h23' }) : j === cols.length - 1 ? this.t('today') : this.date(cols[j].from, { month: 'numeric', day: 'numeric' });
      M.el('text', { x: Math.min(x, W - 22), y: H - 7, 'text-anchor': 'middle', 'class': 'JtWho-tick' + (j === cols.length - 1 ? ' JtWho-now' : '') }, svg, label);
    }
    this.keys(this.stage, anyNew);
    if (!this.list.length) { h('div', 'JtWho-wait', this.stage, this.t('nothing')); }
  };

  P.point = function (g, n, col, c) {
    var me = this, lines = [this.a.days <= 1 ? this.when(col.from) : this.date(col.from, { month: 'numeric', day: 'numeric', weekday: 'short' }), this.t('lane' + n) + ' ' + this.t('times', { n: this.num(c.count) })], src = C.sources(c.list), i, o;
    for (i = 0; i < Math.min(4, src.length); i++) { o = this.info[src[i].ip] || {}; lines.push([src[i].ip || this.t('unknownSource'), o.name || this.placeText(o), this.num(src[i].ok + src[i].failed)].join('  ').replace(/ {3,}/, '  ')); }
    if (src.length > 4) { lines.push(this.t('andMore', { n: this.num(src.length - 4) })); }
    g.setAttribute('aria-label', lines.join(', '));
    g.onmouseover = g.onfocus = function () { var p = me.at(g); me.over(lines, p[0], p[1] + 4); };
    g.onmouseout = g.onblur = function () { me.out(); };
  };

  P.outline = function (file, done) {
    var me = this;
    if (this.outlines[file] !== undefined) { done(this.outlines[file]); return; }
    this.o.map(file, function (x) { me.outlines[file] = x; done(x); });
  };

  P.map = function () {
    var me = this, home = C.onlyHome(this.src, this.info, this.a.home), n = this.serial;
    empty(this.stage);
    h('div', 'JtWho-wait', this.stage, this.t('loading'));
    this.outline('world', function (w) {
      if (me.gone || me.view !== 'map' || n !== me.serial) { return; }
      if (!w) { me.stage.firstChild.firstChild.data = me.t('noAnswer'); return; }
      if (home) { me.outline(home, function (r) { if (!me.gone && me.view === 'map' && n === me.serial) { me.mapNow(w, home, r); } }); } else { me.mapNow(w, '', null); }
    });
  };

  P.mapNow = function (world, zoom, regions) {
    var me = this, all = C.places(this.src, this.info, !!zoom), on = [], hot = {}, i, p, left, side, W, big = 1, box, row, bar, anyNew = false, where;
    empty(this.stage);
    for (i = 0; i < all.length; i++) {
      p = all[i];
      p.label = p.internal ? this.t('internal') : this.city(p) || this.country(p.country) || this.t('noPlace');
      p.count = this.num(p.ok || p.failed);
      p.title = p.label + ' ' + (p.ok ? this.t('times', { n: this.num(p.ok) }) : '') + (p.failed ? ' ' + this.t('failedTimes', { n: this.num(p.failed) }) : '');
      if (p.country) { hot[p.country] = 1; }
      if (p.on) { on.push(p); }
      anyNew = anyNew || p.isNew;
      big = Math.max(big, p.ok, p.failed);
    }
    box = h('div', 'JtWho-mapbox', this.stage);
    left = h('div', 'JtWho-mapleft', box);
    side = h('div', 'JtWho-side', box);
    W = Math.max(360, left.clientWidth);
    left.appendChild(M.draw({ width: W, height: Math.round(Math.min(470, Math.max(300, W * (zoom ? 0.66 : 0.52)))), world: world, regions: regions, zoom: zoom, places: on, hot: hot,
      onOver: function (q, g) { var a = me.at(g); me.over([q.title].concat(me.lines(q)), a[0], a[1]); }, onOut: function () { me.out(); } }));
    this.keys(left, anyNew);
    for (i = 0; i < Math.min(6, all.length); i++) {
      p = all[i];
      row = h('div', 'JtWho-place', side);
      where = h('div', 'JtWho-placehead', row);
      h('b', '', where, p.label);
      if (p.isNew) { h('span', 'JtWho-tag JtWho-new', where, this.t('isNew')); }
      h('span', 'JtWho-gap', where);
      h('span', 'JtWho-n', where, p.ok ? this.num(p.ok) : this.t('failedTimes', { n: this.num(p.failed) }));
      bar = h('div', 'JtWho-track' + (p.ok ? '' : ' JtWho-bad'), row);
      h('i', '', bar).style.width = Math.max(1.5, 100 * (p.ok || p.failed) / big) + '%';
      h('small', '', row, p.ips.length === 1 ? p.names[0] || p.ips[0] || this.t('unknownSource') : this.t(p.names.length ? 'ipsAndName' : 'ips', { n: this.num(p.ips.length), name: p.names[0] || '' }));
    }
    if (all.length > 6) { h('p', '', side, this.t('andMore', { n: this.num(all.length - 6) })); }
    if (zoom) { h('p', 'JtWho-note', side, this.t('zoomed')); }
    else if (!on.length) { h('p', 'JtWho-note', side, this.t('noPlaces')); }
  };
  P.lines = function (p) {
    var out = [], i;
    for (i = 0; i < Math.min(5, p.ips.length); i++) { out.push(p.ips[i] + ((this.info[p.ips[i]] || {}).name ? '  ' + this.info[p.ips[i]].name : '')); }
    if (p.ips.length > 5) { out.push(this.t('andMore', { n: this.num(p.ips.length - 5) })); }
    return out;
  };

  function head(table, cells) {
    var tr = h('tr', '', h('thead', '', table)), i, th;
    for (i = 0; i < cells.length; i++) { th = h('th', cells[i][1] || '', tr, cells[i][0]); th.setAttribute('scope', 'col'); if (cells[i][2]) { th.style.width = cells[i][2]; } }
    return h('tbody', '', table);
  }

  P.tabButton = function (name, text) {
    var b = this.button(this.tabs, text, this.tab === name, function () { this.tab = name; this.shown = PAGE; this.table(); }, 'JtWho-tab');
    b.setAttribute('role', 'tab');
  };

  P.table = function () {
    var i, all, tb, t, r, o, c, list = [], more, me = this, others = this.a.shared || [];
    empty(this.tabs);
    this.tabButton('list', this.t('tabList'));
    this.tabButton('sources', this.t('tabSources'));
    this.tabButton('shared', this.t('tabShared') + (others.length ? ' (' + this.num(others.length) + ')' : ''));
    empty(this.body);
    if (this.tab === 'shared') { this.others(others); return; }
    all = this.tab === 'list' ? C.groups(this.list) : this.src;
    for (i = 0; i < all.length; i++) { o = this.info[all[i].ip] || {}; if (C.matches(all[i], o, this.query, this.placeText(o) + '\n' + (all[i].program ? this.programName(all[i]) : ''))) { list.push(all[i]); } }
    if (!list.length) { h('div', 'JtWho-wait', this.body, this.t(all.length ? 'noMatch' : 'nothing')); return; }
    t = h('table', 'JtWho-table', h('div', 'JtWho-scroll', this.body));
    if (this.tab === 'list') {
      c = [[this.t('colProgram'), '', this.wide(25)], [this.t('colWay'), '', this.wide(15)], [this.t('colSource'), '', this.wide(27)], [this.t('colLast'), '', this.wide(14)], [this.t('colCount'), 'JtWho-num', this.wide(9)], [this.t('colResult'), '', this.wide(10)]];
      if (this.manyServers()) { c.push([this.o.several.title, '', '15%']); }
      tb = head(t, c);
      for (i = 0; i < Math.min(this.shown, list.length); i++) { this.row(tb, list[i]); }
    } else {
      r = 1;
      for (i = 0; i < list.length; i++) { r = Math.max(r, list[i].ok, list[i].failed); }
      c = [[this.t('colAddress'), '', this.wide(30)], [this.t('colPlace'), '', this.wide(18)], [this.t('colCounts'), '', this.wide(23)], [this.t('colWay'), '', this.wide(15)], [this.t('colLast'), '', this.wide(14)]];
      if (this.manyServers()) { c.push([this.o.several.title, '', '15%']); }
      tb = head(t, c);
      for (i = 0; i < Math.min(this.shown, list.length); i++) { this.sourceRow(tb, list[i], r); }
    }
    if (list.length > this.shown) { more = h('div', 'JtWho-more', this.body); this.button(more, this.t('showMore', { n: this.num(list.length - this.shown) }), null, function () { me.shown += 200; me.table(); }); }
  };

  /** other accounts that signed in to read a shared folder of this one: [account, folder, program, count, first, last] */
  P.others = function (all) {
    var me = this, list = [], i, r, p, tb, tr, td, more, q = this.query.toLowerCase();
    h('p', 'JtWho-foot', this.body, this.t('sharedNote'));
    for (i = 0; i < all.length; i++) {
      r = all[i];
      p = C.program(r[2], 'DAV');
      p = this.programName({ program: p.name, system: p.system, ways: ['DAV'] });
      if (!q || (r[0] + '\n' + r[1] + '\n' + p).toLowerCase().indexOf(q) >= 0) { list.push([r, p]); }
    }
    if (!list.length) { h('div', 'JtWho-wait', this.body, this.t(all.length ? 'noMatch' : 'sharedNone')); return; }
    tb = head(h('table', 'JtWho-table', h('div', 'JtWho-scroll', this.body)), [[this.t('colReader'), '', '32%'], [this.t('colFolder'), '', '20%'], [this.t('colProgram'), '', '25%'], [this.t('colLast'), '', '14%'], [this.t('colCount'), 'JtWho-num', '9%']]);
    for (i = 0; i < Math.min(this.shown, list.length); i++) {
      r = list[i][0];
      tr = h('tr', '', tb);
      h('b', 'JtWho-ip', h('td', '', tr), r[0] === '(other)' ? this.t('otherAccounts') : r[0]);
      h('td', '', tr, r[1] || '\u2013');
      td = h('td', '', tr, list[i][1]);
      if (r[2]) { td.title = r[2]; }
      h('td', '', tr, this.when(r[5]));
      h('td', 'JtWho-num', tr, this.num(r[3]));
    }
    if (list.length > this.shown) { more = h('div', 'JtWho-more', this.body); this.button(more, this.t('showMore', { n: this.num(list.length - this.shown) }), null, function () { me.shown += 200; me.table(); }); }
  };

  P.source = function (td, ip, sub) {
    var o = this.info[ip] || {};
    h('b', 'JtWho-ip', td, ip || this.t('unknownSource'));
    if (!ip) { h('small', '', td, this.t('unknownWhy')); }
    if (sub) { h('small', '', td, [o.name, this.placeText(o)].join('\n').replace(/^\n|\n$/g, '').replace('\n', this.t('comma'))); }
    return o;
  };

  P.row = function (tb, g) {
    var isNew = g.ok && C.isNew(this.a, g.ip, g.firstSeen, this.known), tr = h('tr', isNew ? 'JtWho-warn' : '', tb), td = h('td', '', tr);
    h('span', '', td, this.programName(g));
    if (g.ok && this.a.here && g.ip === this.a.here && g.ways.length === 1 && g.ways[0] === 'WEB' && this.sameAgent(g)) { h('span', 'JtWho-tag JtWho-me', td, this.t('thisOne')); }
    if (isNew) { h('span', 'JtWho-tag JtWho-new', td, this.t('isNew')); }
    if (g.agent && g.agent !== g.program) { td.title = g.agent; }
    h('td', '', tr, this.wayNames(g.ways));
    this.source(h('td', '', tr), g.ip, true);
    h('td', '', tr, this.when(g.last));
    h('td', 'JtWho-num', tr, this.num(g.count));
    h('span', 'JtWho-tag ' + (g.ok ? 'JtWho-ok' : 'JtWho-no'), h('td', '', tr), this.t('result' + g.result));
    this.serverCell(tr, g.servers);
  };
  P.sameAgent = function (g) { var p = C.program(navigator.userAgent, 'WEB'); return p.name === g.program && p.system === g.system; };

  P.sourceRow = function (tb, s, big) {
    var tr = h('tr', s.isNew ? 'JtWho-warn' : '', tb), td = h('td', '', tr), o = this.source(td, s.ip, false), bar;
    if (s.isNew) { h('span', 'JtWho-tag JtWho-new', td, this.t('isNew')); }
    h('small', '', td, o.name || (s.ip ? this.t('noName') : ''));
    h('td', '', tr, this.placeText(o) || this.t('noPlace'));
    td = h('td', '', tr);
    if (s.ok || !s.failed) { bar = h('div', 'JtWho-hbar', td); h('i', '', bar).style.width = Math.max(2, 62 * s.ok / big) + '%'; h('span', '', bar, this.num(s.ok)); }
    if (s.failed) { bar = h('div', 'JtWho-hbar JtWho-bad', td); h('i', '', bar).style.width = Math.max(2, 62 * s.failed / big) + '%'; h('span', '', bar, this.t('failedTimes', { n: this.num(s.failed) })); }
    h('td', '', tr, this.wayNames(s.ways));
    h('td', '', tr, this.when(s.last));
    this.serverCell(tr, s.servers);
  };

  /** after the width has changed */
  P.resize = function () { var w = this.stage.clientWidth; if (this.a && w && w !== this.width) { this.width = w; this.out(); if (this.view === 'map') { this.map(); } else { this.time(); } } };
  P.close = function () { this.gone = true; clearTimeout(this.timer); empty(this.root); };

  return { Page: Page, icon: icon, h: h, empty: empty, head: head };
}());
