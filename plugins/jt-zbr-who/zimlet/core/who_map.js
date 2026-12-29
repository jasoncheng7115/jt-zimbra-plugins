/* jt-zbr-who - the map: outlines from Natural Earth (public domain), drawn as SVG. ES3, ASCII. */
var JtWhoMap = (function () {
  var NS = 'http://www.w3.org/2000/svg', RAD = Math.PI / 180;

  function el(name, at, parent, text) {
    var e = document.createElementNS(NS, name), k;
    for (k in at) { if (at.hasOwnProperty(k)) { e.setAttribute(k, at[k]); } }
    if (text !== undefined) { e.appendChild(document.createTextNode(text)); }
    if (parent) { parent.appendChild(e); }
    return e;
  }

  /** Equal Earth: areas keep their size; for the whole world */
  function world(lon, lat) {
    var p = Math.asin(Math.sqrt(3) / 2 * Math.sin(lat * RAD)), l = ((lon - 11 + 540) % 360 - 180) * RAD, q = p * p, s = q * q * q;
    return [l * Math.cos(p) / (Math.sqrt(3) / 2 * (1.340264 - 3 * 0.081106 * q + s * (7 * 0.000893 + 9 * 0.003796 * q))), -p * (1.340264 - 0.081106 * q + s * (0.000893 + 0.003796 * q))];
  }

  /** Mercator around a middle, for a part of the world; every length of longitude is within half a turn of the middle */
  function near(mid) {
    return function (lon, lat) { return [((lon - mid + 540) % 360 - 180) * RAD, -Math.log(Math.tan(Math.PI / 4 + Math.max(-84, Math.min(84, lat)) * RAD / 2))]; };
  }

  function view(proj, points, W, H, pad) {
    var x0 = 1e9, x1 = -1e9, y0 = 1e9, y1 = -1e9, i, p, k;
    for (i = 0; i < points.length; i++) {
      p = proj(points[i][0], points[i][1]);
      x0 = Math.min(x0, p[0]); x1 = Math.max(x1, p[0]); y0 = Math.min(y0, p[1]); y1 = Math.max(y1, p[1]);
    }
    k = Math.min((W - 2 * pad) / Math.max(1e-6, x1 - x0), (H - 2 * pad) / Math.max(1e-6, y1 - y0));
    return function (lon, lat) { var q = proj(lon, lat); return [W / 2 + k * (q[0] - (x0 + x1) / 2), H / 2 + k * (q[1] - (y0 + y1) / 2)]; };
  }

  function path(rings, unit, at, W, H) {
    var d = [], i, j, r, lon, lat, p, last, q, jump, seen;
    for (i = 0; i < rings.length; i++) {
      r = rings[i]; lon = lat = 0; last = null; q = []; jump = seen = false;
      for (j = 0; j < r.length; j += 2) {
        lon += r[j]; lat += r[j + 1];
        p = at(lon / unit, lat / unit);
        if (last && Math.abs(p[0] - last[0]) > W * 0.6) { jump = true; break; }   // over the edge of the map
        if (p[0] > -W && p[0] < 2 * W && p[1] > -H && p[1] < 2 * H) { seen = true; }
        if (!last || Math.abs(p[0] - last[0]) + Math.abs(p[1] - last[1]) > 0.6) { q.push((last ? 'L' : 'M') + p[0].toFixed(1) + ' ' + p[1].toFixed(1)); last = p; }
      }
      if (!jump && seen && q.length > 2) { d.push(q.join('') + 'Z'); }
    }
    return d.join('');
  }

  /** corners of a country without its far islands: of all points the middle 96 percent */
  function frame(rings, unit) {
    var xs = [], ys = [], i, j, r, lon, lat, first = null, n;
    for (i = 0; i < rings.length; i++) {
      r = rings[i]; lon = lat = 0;
      for (j = 0; j < r.length; j += 2) {
        lon += r[j]; lat += r[j + 1];
        if (first === null) { first = lon / unit; }
        xs.push((lon / unit - first + 540) % 360 - 180 + first); ys.push(lat / unit);
      }
    }
    function num(a, b) { return a - b; }
    xs.sort(num); ys.sort(num); n = xs.length;
    if (!n) { return null; }
    return { x0: xs[Math.floor(n * 0.02)], x1: xs[Math.ceil(n * 0.98) - 1], y0: ys[Math.floor(n * 0.02)], y1: ys[Math.ceil(n * 0.98) - 1] };
  }

  /**
   * o: {width, height, world, regions, zoom: country or '', places: [{lat, lon, ok, failed, isNew, label, count, title}], hot: {country: 1}, onOver(place, event), onOut()}
   */
  function draw(o) {
    var W = o.width, H = o.height, svg = el('svg', { width: W, height: H, viewBox: '0 0 ' + W + ' ' + H, 'class': 'JtWho-map', role: 'img' }), at, c, f, i, p, pts, lon0;
    if (o.zoom && (o.regions || o.world[o.zoom])) {
      f = o.regions && o.regions.length ? frame(o.regions, 1000) : frame(o.world[o.zoom], 100);
      pts = [[f.x0, f.y0], [f.x1, f.y1], [f.x0, f.y1], [f.x1, f.y0]];
      for (i = 0; i < o.places.length; i++) { pts.push([o.places[i].lon, o.places[i].lat]); }
      lon0 = (f.x0 + f.x1) / 2;
      at = view(near(lon0), pts, W, H, 26);
    } else {
      pts = [[-128, 0], [178, 0], [11, 80], [11, -50]];
      at = view(world, pts, W, H, 6);
    }
    for (c in o.world) {
      if (!o.world.hasOwnProperty(c) || (c === o.zoom && o.regions && o.regions.length)) { continue; }
      p = path(o.world[c], 100, at, W, H);
      if (p) { el('path', { d: p, 'class': o.hot[c] ? 'JtWho-hot' : 'JtWho-land' }, svg); }
    }
    if (o.zoom && o.regions && o.regions.length) { el('path', { d: path(o.regions, 1000, at, W, H), 'class': 'JtWho-hot JtWho-region' }, svg); }
    marks(svg, o, at, W, H);
    return svg;
  }

  function overlap(a, b) { return a.x < b.x + b.w && b.x < a.x + a.w && a.y < b.y + b.h && b.y < a.y + a.h; }

  function marks(svg, o, at, W, H) {
    var list = [], taken = [], i, j, k, p, q, r, n, g, t, w, box, tries, free, layer = el('g', {}, svg), names = el('g', { 'class': 'JtWho-names' }, svg);
    for (i = 0; i < o.places.length; i++) {
      p = o.places[i]; q = at(p.lon, p.lat);
      if (isNaN(q[0]) || isNaN(q[1])) { continue; }
      n = p.ok || p.failed;
      r = 5 + Math.min(14, 4 * Math.log(Math.max(1, n)) / Math.LN10);
      list.push({ p: p, x: q[0], y: q[1], r: r });
      taken.push({ x: q[0] - r - 2, y: q[1] - r - 2, w: 2 * r + 4, h: 2 * r + 4 });
    }
    for (i = 0; i < list.length; i++) {
      p = list[i];
      g = el('g', { 'class': p.p.ok ? 'JtWho-mark' : 'JtWho-mark JtWho-bad', tabindex: '0', role: 'img', 'aria-label': p.p.title }, layer);
      el('circle', { cx: p.x, cy: p.y, r: Math.max(14, p.r + 7), 'class': 'JtWho-halo' }, g);
      if (p.p.ok) { el('circle', { cx: p.x, cy: p.y, r: p.r, 'class': 'JtWho-dot' }, g); }
      else { el('path', { d: 'M' + p.x + ' ' + (p.y - p.r) + 'l' + (p.r + 1) + ' ' + (2 * p.r - 1) + 'h-' + (2 * p.r + 2) + 'z', 'class': 'JtWho-dot' }, g); }
      if (p.p.isNew) { el('circle', { cx: p.x, cy: p.y, r: p.r + 5, 'class': 'JtWho-ring' }, g); }
      hover(g, p.p, o);
      if (i > 11 || !p.p.label) { continue; }   // the rest only when pointed at
      t = el('text', {}, null);
      el('tspan', { 'class': 'JtWho-name' }, t, p.p.label);
      el('tspan', { dx: 5 }, t, p.p.count);
      names.appendChild(t);
      w = textWidth(p.p.label) + textWidth(p.p.count) + 25;
      tries = [[p.r + 9, -12], [-p.r - 9 - w, -12], [-w / 2, -p.r - 33], [-w / 2, p.r + 9], [p.r + 26, -34], [-p.r - 26 - w, -34], [p.r + 26, 14], [-p.r - 26 - w, 14]];
      free = null;
      for (j = 0; j < tries.length && !free; j++) {
        box = { x: p.x + tries[j][0], y: p.y + tries[j][1], w: w, h: 24 };
        if (box.x < 4 || box.y < 4 || box.x + w > W - 4 || box.y + 24 > H - 4) { continue; }
        for (k = 0; k < taken.length; k++) { if (overlap(box, taken[k])) { break; } }
        if (k === taken.length) { free = box; }
      }
      if (!free) { names.removeChild(t); continue; }
      taken.push(free);
      if (j > 4) { names.insertBefore(el('line', { x1: p.x, y1: p.y, x2: free.x + (free.x > p.x ? 0 : w), y2: free.y + 12, 'class': 'JtWho-lead' }), t); }
      names.insertBefore(el('rect', { x: free.x, y: free.y, width: w, height: 24, rx: 12 }), t);
      t.setAttribute('x', free.x + 11);
      t.setAttribute('y', free.y + 16.5);
    }
  }

  function textWidth(s) {
    var n = 0, i, c;
    s = String(s);
    for (i = 0; i < s.length; i++) { c = s.charCodeAt(i); n += c > 0x2e7f ? 13 : /[A-Zmw]/.test(s.charAt(i)) ? 9.6 : 7; }
    return n;
  }

  function hover(g, place, o) {
    g.onmouseover = g.onfocus = function (e) { o.onOver(place, g, e); };
    g.onmouseout = g.onblur = function () { o.onOut(); };
  }

  return { draw: draw, el: el, view: view, world: world, near: near, frame: frame, textWidth: textWidth };
}());
if (typeof module !== 'undefined' && module.exports) { module.exports = JtWhoMap; }
