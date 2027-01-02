/* jt-zbr-who - what the pages have in common, without a page: programs, groups, places. ES3, ASCII. */
var JtWhoCore = (function () {
  var WAYS = ['WEB', 'IMAP', 'SMTP', 'PHONE', 'DAV', 'ADMIN'];
  var HOUR = 3600000, DAY = 24 * HOUR, NEW_DAYS = 7;

  /** Apple's numbers of its devices ("iPhone17,3"), as a phone tells them while synchronising; what is not here is shown as the number */
  var MODELS = '|iPhone10,1=iPhone 8|iPhone10,4=iPhone 8|iPhone10,2=iPhone 8 Plus|iPhone10,5=iPhone 8 Plus|iPhone10,3=iPhone X|iPhone10,6=iPhone X|iPhone11,2=iPhone XS|iPhone11,4=iPhone XS Max|iPhone11,6=iPhone XS Max|iPhone11,8=iPhone XR'
    + '|iPhone12,1=iPhone 11|iPhone12,3=iPhone 11 Pro|iPhone12,5=iPhone 11 Pro Max|iPhone12,8=iPhone SE (2020)|iPhone13,1=iPhone 12 mini|iPhone13,2=iPhone 12|iPhone13,3=iPhone 12 Pro|iPhone13,4=iPhone 12 Pro Max'
    + '|iPhone14,2=iPhone 13 Pro|iPhone14,3=iPhone 13 Pro Max|iPhone14,4=iPhone 13 mini|iPhone14,5=iPhone 13|iPhone14,6=iPhone SE (2022)|iPhone14,7=iPhone 14|iPhone14,8=iPhone 14 Plus|iPhone15,2=iPhone 14 Pro|iPhone15,3=iPhone 14 Pro Max'
    + '|iPhone15,4=iPhone 15|iPhone15,5=iPhone 15 Plus|iPhone16,1=iPhone 15 Pro|iPhone16,2=iPhone 15 Pro Max|iPhone17,1=iPhone 16 Pro|iPhone17,2=iPhone 16 Pro Max|iPhone17,3=iPhone 16|iPhone17,4=iPhone 16 Plus|iPhone17,5=iPhone 16e'
    + '|iPhone18,1=iPhone 17 Pro|iPhone18,2=iPhone 17 Pro Max|iPhone18,3=iPhone 17|iPhone18,4=iPhone Air|iPhone18,5=iPhone 17e'
    + '|iPad7,1=iPad Pro 12.9 (2017)|iPad7,2=iPad Pro 12.9 (2017)|iPad7,3=iPad Pro 10.5|iPad7,4=iPad Pro 10.5|iPad7,5=iPad 6|iPad7,6=iPad 6|iPad7,11=iPad 7|iPad7,12=iPad 7'
    + '|iPad8,1=iPad Pro 11 (2018)|iPad8,2=iPad Pro 11 (2018)|iPad8,3=iPad Pro 11 (2018)|iPad8,4=iPad Pro 11 (2018)|iPad8,5=iPad Pro 12.9 (2018)|iPad8,6=iPad Pro 12.9 (2018)|iPad8,7=iPad Pro 12.9 (2018)|iPad8,8=iPad Pro 12.9 (2018)'
    + '|iPad8,9=iPad Pro 11 (2020)|iPad8,10=iPad Pro 11 (2020)|iPad8,11=iPad Pro 12.9 (2020)|iPad8,12=iPad Pro 12.9 (2020)|iPad11,1=iPad mini 5|iPad11,2=iPad mini 5|iPad11,3=iPad Air 3|iPad11,4=iPad Air 3|iPad11,6=iPad 8|iPad11,7=iPad 8'
    + '|iPad12,1=iPad 9|iPad12,2=iPad 9|iPad13,1=iPad Air 4|iPad13,2=iPad Air 4|iPad13,4=iPad Pro 11 (M1)|iPad13,5=iPad Pro 11 (M1)|iPad13,6=iPad Pro 11 (M1)|iPad13,7=iPad Pro 11 (M1)'
    + '|iPad13,8=iPad Pro 12.9 (M1)|iPad13,9=iPad Pro 12.9 (M1)|iPad13,10=iPad Pro 12.9 (M1)|iPad13,11=iPad Pro 12.9 (M1)|iPad13,16=iPad Air 5|iPad13,17=iPad Air 5|iPad13,18=iPad 10|iPad13,19=iPad 10'
    + '|iPad14,1=iPad mini 6|iPad14,2=iPad mini 6|iPad14,3=iPad Pro 11 (M2)|iPad14,4=iPad Pro 11 (M2)|iPad14,5=iPad Pro 12.9 (M2)|iPad14,6=iPad Pro 12.9 (M2)|iPad14,8=iPad Air 11 (M2)|iPad14,9=iPad Air 11 (M2)|iPad14,10=iPad Air 13 (M2)|iPad14,11=iPad Air 13 (M2)'
    + '|iPad15,3=iPad Air 11 (M3)|iPad15,4=iPad Air 11 (M3)|iPad15,5=iPad Air 13 (M3)|iPad15,6=iPad Air 13 (M3)|iPad15,7=iPad (A16)|iPad15,8=iPad (A16)|iPad16,1=iPad mini (A17 Pro)|iPad16,2=iPad mini (A17 Pro)'
    + '|iPad16,3=iPad Pro 11 (M4)|iPad16,4=iPad Pro 11 (M4)|iPad16,5=iPad Pro 13 (M4)|iPad16,6=iPad Pro 13 (M4)|iPad16,8=iPad Air 11 (M4)|iPad16,9=iPad Air 11 (M4)|iPad16,10=iPad Air 13 (M4)|iPad16,11=iPad Air 13 (M4)|';
  function model(kind, number) {
    var k = kind + number.replace('C', ','), i = MODELS.indexOf('|' + k + '=');
    return i < 0 ? k : MODELS.substring(i + k.length + 2, MODELS.indexOf('|', i + 1));
  }

  function has(s, w) { return s.indexOf(w) >= 0; }

  /** {kind, name, system}: name is '' when the program does not tell; user agents are free text of the client */
  function program(ua, way) {
    var s = String(ua || ''), m, name = '', sys = '';
    if (way === 'PHONE') {
      m = /^Apple-?(iPhone|iPad)(\d{1,3}C\d{1,3})?/.exec(s);
      if (m) { return { name: m[2] ? model(m[1], m[2]) : m[1], system: '' }; }
      if (/^Android/i.test(s)) { return { name: 'Android', system: '' }; }
      if (/^Outlook/i.test(s)) { return { name: 'Outlook', system: '' }; }
      m = /^([A-Za-z]{2,20})-([A-Za-z ]{2,20})/.exec(s);
      return { name: m ? m[1] + ' ' + m[2] : (/^[^\/(;]{0,40}/.exec(s)[0]).replace(/\s+$/, ''), system: '' };
    }
    if (/^(Zimbra|zclient)\/\d/.test(s)) { return { name: '', system: '' }; }   // Zimbra's own proxy in front of IMAP, or its login page
    if (has(s, 'Windows')) { sys = 'Windows'; } else if (has(s, 'iPhone')) { sys = 'iPhone'; } else if (has(s, 'iPad')) { sys = 'iPad'; }
    else if (has(s, 'Android')) { sys = 'Android'; } else if (has(s, 'Mac OS X') || has(s, 'Macintosh')) { sys = 'macOS'; }
    else if (/^macOS\//.test(s)) { sys = 'macOS'; } else if (/^iOS\//.test(s)) { sys = 'iOS'; } else if (has(s, 'CrOS')) { sys = 'ChromeOS'; } else if (has(s, 'Linux')) { sys = 'Linux'; }
    if (/ Zimbra\/\d/.test(s)) { name = 'Zimbra'; sys = ''; }   // another Zimbra server that reads a shared calendar
    else if (has(s, 'Thunderbird')) { name = 'Thunderbird'; } else if (has(s, 'Outlook') || has(s, 'Microsoft Office')) { name = 'Outlook'; }
    else if (/Edg(e|A|iOS)?\//.test(s)) { name = 'Edge'; } else if (has(s, 'OPR/')) { name = 'Opera'; } else if (/Firefox\/|FxiOS\//.test(s)) { name = 'Firefox'; }
    else if (/Chrome\/|CriOS\//.test(s)) { name = 'Chrome'; } else if (has(s, 'Safari/')) { name = 'Safari'; }
    else if (has(s, 'CalendarAgent') || has(s, 'dataaccessd')) { name = 'Apple Calendar'; } else if (has(s, 'AddressBook')) { name = 'Apple Contacts'; }
    else { m = /^[^\/(;]{1,40}/.exec(s); name = m ? m[0].replace(/\s+$/, '') : ''; }
    return { name: name, system: sys };
  }

  /** the lane of the chart: POP3 with IMAP, everything rare together */
  function lane(way) { return way === 'POP3' ? 'IMAP' : way === 'OTHER' ? 'DAV' : way; }

  /** the answer of the server as objects; days: how many to use */
  function rows(a, days) {
    var out = [], i, r, p, from = days ? a.now - days * DAY : 0;
    for (i = 0; i < a.rows.length; i++) {
      r = a.rows[i];
      if (r[7] < from) { continue; }
      p = program(a.programs[r[3]], r[1]);
      out.push({ hour: r[0] * HOUR, way: r[1], ip: a.ips[r[2]], agent: a.programs[r[3]], program: p.name, system: p.system, ok: r[4] === 'OK', result: r[4], count: r[5], first: r[6], last: r[7],
        firstSeen: a.firstSeen[r[2]], servers: r[8] || [] });
    }
    return out;
  }

  /** a good sign-in from an address that was never there before; not in the first days of the records, when everything is new */
  function isNew(a, ip, firstSeen, known) {
    return !!(ip && firstSeen && a.now - firstSeen < NEW_DAYS * DAY && firstSeen - a.oldest > 3 * DAY && !(known && known[ip] >= firstSeen));
  }

  function join(to, from) { for (var i = 0; i < from.length; i++) { if (indexOf(to, from[i]) < 0) { to.push(from[i]); } } }

  /** one line of the table: the same program at the same address, all ways together */
  function groups(list) {
    var by = {}, out = [], i, r, k, g;
    for (i = 0; i < list.length; i++) {
      r = list[i];
      k = [r.ip, r.program, r.system, r.result, r.way === 'ADMIN' ? 1 : 0].join('\n');
      g = by['k' + k];
      if (!g) { g = by['k' + k] = { ip: r.ip, program: r.program, system: r.system, agent: r.agent, ok: r.ok, result: r.result, ways: [], servers: [], count: 0, last: 0, firstSeen: r.firstSeen }; out.push(g); }
      if (indexOf(g.ways, r.way) < 0) { g.ways.push(r.way); }
      join(g.servers, r.servers);
      g.count += r.count;
      g.last = Math.max(g.last, r.last);
    }
    out.sort(function (x, y) { return y.last - x.last; });
    return out;
  }

  /** by address, the most used first */
  function sources(list) {
    var by = {}, out = [], i, r, g;
    for (i = 0; i < list.length; i++) {
      r = list[i];
      g = by['k' + r.ip];
      if (!g) { g = by['k' + r.ip] = { ip: r.ip, ok: 0, failed: 0, ways: [], servers: [], last: 0, firstSeen: r.firstSeen }; out.push(g); }
      if (r.ok) { g.ok += r.count; } else { g.failed += r.count; }
      if (indexOf(g.ways, r.way) < 0) { g.ways.push(r.way); }
      join(g.servers, r.servers);
      g.last = Math.max(g.last, r.last);
    }
    out.sort(function (x, y) { return y.ok - x.ok || y.failed - x.failed || y.last - x.last; });
    return out;
  }

  /** places on the map: sources with the same place are one; without a place: internal or unknown */
  function places(src, info, byCity) {
    var by = {}, out = [], i, s, o, k, p;
    for (i = 0; i < src.length; i++) {
      s = src[i];
      o = info[s.ip] || {};
      k = o.country ? o.country + (byCity ? '\n' + (o.city || '') : '') : o.internal ? '-in' : '-un';
      p = by['k' + k];
      if (!p) { p = by['k' + k] = { country: o.country || '', city: byCity ? o.city || '' : '', internal: !o.country && !!o.internal, ok: 0, failed: 0, ips: [], names: [], w: 0, lat: 0, lon: 0, x: 0, y: 0, z: 0, isNew: false }; out.push(p); }
      p.ok += s.ok;
      p.failed += s.failed;
      p.ips.push(s.ip);
      if (o.name) { p.names.push(o.name); }
      p.isNew = p.isNew || !!s.isNew;
      if (typeof o.lat === 'number') { add(p, o.lat, o.lon, s.ok + s.failed); }
    }
    for (i = 0; i < out.length; i++) {
      p = out[i];
      if (p.w) { p.lon = Math.atan2(p.y, p.x) * 180 / Math.PI; p.lat = Math.atan2(p.z, Math.sqrt(p.x * p.x + p.y * p.y)) * 180 / Math.PI; p.on = true; }
    }
    out.sort(function (x, y) { return y.ok - x.ok || y.failed - x.failed; });
    return out;
  }

  /** the middle on the globe, so places on both sides of the date line do not meet in Africa */
  function add(p, lat, lon, n) {
    var a = lat * Math.PI / 180, o = lon * Math.PI / 180;
    p.x += n * Math.cos(a) * Math.cos(o); p.y += n * Math.cos(a) * Math.sin(o); p.z += n * Math.sin(a); p.w += n;
  }

  /** the one country all located sources are in, when it is the home country; else '' */
  function onlyHome(src, info, home) {
    var i, c, found = false;
    for (i = 0; i < src.length; i++) {
      c = (info[src[i].ip] || {}).country;
      if (c && c !== home) { return ''; }
      found = found || !!c;
    }
    return found && home ? home : '';
  }

  /** columns of the time axis, in the time zone of the browser: [{from, to}], hours for one day, else days */
  function columns(now, days) {
    var out = [], d = new Date(now), i, a, b;
    if (days <= 1) {
      d.setMinutes(0, 0, 0);
      for (i = 23; i >= 0; i--) { a = d.getTime() - i * HOUR; out.push({ from: a, to: a + HOUR }); }
      return out;
    }
    for (i = days - 1; i >= 0; i--) {
      a = new Date(d.getFullYear(), d.getMonth(), d.getDate() - i);
      b = new Date(d.getFullYear(), d.getMonth(), d.getDate() - i + 1);   // a day of 23 or 25 hours stays one column
      out.push({ from: a.getTime(), to: b.getTime() });
    }
    return out;
  }

  /** {lane: [{count, isNew, list}]} */
  function chart(list, cols, isNewRow) {
    var out = {}, i, r, n, c, l, lo, hi, mid;
    for (i = 0; i < list.length; i++) {
      r = list[i];
      lo = 0; hi = cols.length - 1; c = -1;
      while (lo <= hi) {
        mid = (lo + hi) >> 1;
        if (r.last < cols[mid].from) { hi = mid - 1; } else if (r.last >= cols[mid].to) { lo = mid + 1; } else { c = mid; break; }
      }
      if (c < 0) { continue; }
      n = r.ok ? lane(r.way) : 'FAILED';
      l = out[n] || (out[n] = []);
      if (!l[c]) { l[c] = { count: 0, isNew: false, list: [] }; }
      l[c].count += r.count;
      l[c].list.push(r);
      if (r.ok && isNewRow(r) && r.firstSeen >= cols[c].from && r.firstSeen < cols[c].to) { l[c].isNew = true; }
    }
    return out;
  }

  function indexOf(a, v) { for (var i = 0; i < a.length; i++) { if (a[i] === v) { return i; } } return -1; }

  /** does a line match what was typed: address, name, place, program */
  function matches(g, o, q, country) {
    if (!q) { return true; }
    return [g.ip, g.program || '', g.system || '', o.name || '', o.city || '', country].join('\n').toLowerCase().indexOf(q.toLowerCase()) >= 0;
  }

  return { WAYS: WAYS, DAY: DAY, HOUR: HOUR, program: program, lane: lane, rows: rows, isNew: isNew, groups: groups, sources: sources, places: places, onlyHome: onlyHome, columns: columns, chart: chart, matches: matches, indexOf: indexOf };
}());
if (typeof module !== 'undefined' && module.exports) { module.exports = JtWhoCore; }
