#!/usr/bin/env python3
"""
build.py - package both zimlets:
  ../dist/jt_zbr_kanban.zip (Classic): jt_zbr_kanban.xml, kanban_core.js (shared core, copied from core/),
    jt_zbr_kanban*.js, jt_zbr_kanban.css, img/*.svg, jt_zbr_kanban.properties (en), jt_zbr_kanban_zh_TW.properties,
    jt_zbr_kanban_ja.properties (+ _en, see below)
  ../dist/jt_zbr_kanban_modern.zip (Modern): jt_zbr_kanban_modern.xml, index.js = modern/jt_zbr_kanban_modern/index.src.js
    with the core, the texts of all three languages (JSON), style.css (icons from classic/.../img as data: URIs) and the
    version filled in; jt_zbr_kanban_modern*.properties (label and description for the zimlet list)
Translations: i18n/{en,zh_TW,ja}.properties (\\uXXXX or UTF-8; written out \\u-escaped, Zimbra reads ISO-8859-1).
No npm, no bundler: the Modern zimlet uses the preact the Modern client hands to every zimlet.
The Modern zip is built as well (released since 0.1.4); JT_KANBAN_MODERN=0 builds the Classic zimlet only and removes a stale Modern zip.
"""
import json
import os
import re
import urllib.parse
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
DIST = os.path.normpath(os.path.join(HERE, '..', 'dist'))
NAME = 'jt_zbr_kanban'
LANGS = (('en', ''), ('zh_TW', '_zh_TW'), ('ja', '_ja'))
SCRIPTS = ('jt_zbr_kanban.js', 'jt_zbr_kanban_board.js', 'jt_zbr_kanban_panel.js', 'jt_zbr_kanban_gantt.js',
           'jt_zbr_kanban_settings.js', 'jt_zbr_kanban_tags.js', 'jt_zbr_kanban_hover.js', 'jt_zbr_kanban_menu.js', 'jt_zbr_kanban_export.js',
           'jt_zbr_kanban_exportui.js')


# Zimbra turns every key into "<zimlet>.<key> = ..." JavaScript and compiles it with an ES3 parser: a reserved word as
# a key breaks the zimlet bundle of the whole COS
JS_RESERVED = set('''break case catch continue default delete do else finally for function if in instanceof new return switch
this throw try typeof var void while with abstract boolean byte char class const debugger double enum export extends final
float goto implements import int interface long native package private protected public short static super synchronized
throws transient volatile null true false'''.split())


def props(path):
    res = {}
    raw = open(path, 'rb').read().decode('utf-8')
    for line in raw.split('\n'):
        line = line.rstrip('\r')
        if not line.strip() or line.lstrip().startswith(('#', '!')):
            continue
        k, sep, v = line.partition('=')
        assert sep, 'bad line in %s: %r' % (path, line)
        v = re.sub(r'\\u([0-9a-fA-F]{4})', lambda m: chr(int(m.group(1), 16)), v.lstrip())
        res[k.strip()] = v
    return res


def escaped(d):
    """Java .properties with \\uXXXX escapes (Zimbra reads them as ISO-8859-1)."""
    out = []
    for k, v in d.items():
        v = ''.join(c if ord(c) < 128 else ('\\u%04x' % ord(c) if ord(c) < 0x10000 else
                    ''.join('\\u%04x' % u for u in (0xD800 + ((ord(c) - 0x10000) >> 10), 0xDC00 + ((ord(c) - 0x10000) & 0x3FF))))
                    for c in v)
        out.append('%s = %s' % (k, v))
    return '\n'.join(out) + '\n'


def main():
    version = open(os.path.join(HERE, '..', 'VERSION')).read().strip()
    num = re.match(r'\d+\.\d+\.\d+', version).group(0)   # zimlet XML: numbers only (Zimbra rejects "0.1.0-dev")
    strings = {lang: props(os.path.join(HERE, 'i18n', '%s.properties' % lang)) for lang, _ in LANGS}
    for lang, s in strings.items():
        diff = set(strings['en']) ^ set(s)
        assert not diff, 'keys differ between en and %s: %s' % (lang, sorted(diff))
    bad = sorted(set(strings['en']) & JS_RESERVED)
    assert not bad, 'i18n keys that are JavaScript reserved words: %s' % bad
    os.makedirs(DIST, exist_ok=True)

    src = os.path.join(HERE, 'classic', NAME)
    core = open(os.path.join(HERE, 'core', 'kanban_core.js'), encoding='utf-8').read()
    out = os.path.join(DIST, NAME + '.zip')
    with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as z:
        z.writestr(NAME + '.xml', open(os.path.join(src, NAME + '.xml')).read().replace('__VERSION__', num))
        z.write(os.path.join(src, 'jt_tabs.js'), 'jt_tabs.js')   # Classic only
        z.writestr('kanban_core.js', core)
        for f in SCRIPTS:
            js = open(os.path.join(src, f), encoding='utf-8').read()
            assert all(ord(c) < 128 for c in js), '%s must be ASCII (texts go in i18n/)' % f
            z.writestr(f, js.replace('__VERSION__', version))
        z.write(os.path.join(src, NAME + '.css'), NAME + '.css')
        for icon in sorted(os.listdir(os.path.join(src, 'img'))):
            if icon.endswith('.svg'):
                z.write(os.path.join(src, 'img', icon), 'img/' + icon)
        for lang, suf in LANGS:
            z.writestr('%s%s.properties' % (NAME, suf), escaped(strings[lang]))
        # explicit English bundle as well: a browser language without its own file falls back through the JVM
        # locale, which is not English on every server
        z.writestr(NAME + '_en.properties', escaped(strings['en']))
    print('built', out)
    # The Modern zimlet is part of every release (1.1.0 went out without it while this was opt-in); JT_KANBAN_MODERN=0
    # builds the Classic zimlet only, for local tests
    modern_zip = os.path.join(DIST, 'jt_zbr_kanban_modern.zip')
    if os.environ.get('JT_KANBAN_MODERN', '1') != '0':
        build_modern(version, num, strings, core)
    elif os.path.exists(modern_zip):
        os.remove(modern_zip)   # no stale Modern build next to the Classic one
        print('removed', modern_zip, '(JT_KANBAN_MODERN=0: Classic zimlet only)')


MODERN = 'jt_zbr_kanban_modern'
CORE_EXPORT = 'if (typeof module !== "undefined" && module.exports) { module.exports = JtKanban; }'


def build_modern(version, num, strings, core):
    src = os.path.join(HERE, 'modern', MODERN)
    js = open(os.path.join(src, 'index.src.js'), encoding='utf-8').read()
    # styles: the Classic zimlet's style sheet (one look for both clients) + what only the Modern client needs; the colour
    # tokens are also put on .JtKb-vars (the floating copy of a dragged card sits outside the root)
    classic_css = open(os.path.join(HERE, 'classic', NAME, NAME + '.css'), encoding='utf-8').read()
    classic_css = re.sub(r'(?m)^\.JtKb-root \{', '.JtKb-root, .JtKb-vars {', classic_css)
    classic_css = re.sub(r'(?m)^\.JtKb-root\.JtKb-dark \{', '.JtKb-root.JtKb-dark, .JtKb-vars.JtKb-dark {', classic_css)
    classic_css = re.sub(r'url\("img/([a-z-]+)\.svg"\)', r'url("__ICON_\1__")', classic_css)
    assert 'img/' not in re.sub(r'/\*.*?\*/', '', classic_css, flags=re.S), 'Classic CSS: unexpected image reference'
    css = classic_css + '\n' + open(os.path.join(src, 'style.css'), encoding='utf-8').read()
    img = os.path.join(HERE, 'classic', NAME, 'img')

    def icon(m):   # one set of icons for both clients
        svg = open(os.path.join(img, m.group(1) + '.svg'), encoding='utf-8').read().strip()
        return 'data:image/svg+xml,' + urllib.parse.quote(svg, safe=" =:/'")
    css = re.sub(r'__ICON_([a-z-]+)__', icon, css)
    assert '__ICON' not in css
    # the core is used unchanged, except its node.js export line (the zimlet sandbox may define "module")
    assert core.count(CORE_EXPORT) == 1, 'core export line changed: update build.py'
    core_in = core.replace(CORE_EXPORT, '/* (node.js export of the core left out) */')
    assert all(ord(c) < 128 for c in js), 'index.src.js must be ASCII (texts go in i18n/)'
    # every text the Modern zimlet asks for must exist (a missing key would show up as its name)
    used = set(re.findall(r"(?:_m|_f|_fn|\bt)\('([A-Za-z0-9_]+)'\s*[,)]", js))   # whole keys (not 'prio_' + x)
    used |= {'quick_' + q for q in ('all', 'todayOverdue', 'week', 'high')} | {'scale_' + q for q in ('day', 'week', 'month')}
    missing = sorted(k for k in used if k not in strings['en'])
    assert not missing, 'i18n keys used by the Modern zimlet but missing in i18n/: %s' % missing
    for ph in ('__CORE__', '__CLASSIC__', '__STRINGS__', '__CSS__', '__VERSION__'):
        assert js.count(ph) == 1, 'placeholder %s must appear exactly once' % ph
    # the Classic zimlet's scripts, unchanged, in its own order: the Modern zimlet runs the same code (see index.src.js)
    csrc = os.path.join(HERE, 'classic', NAME)
    # the Modern layer wraps Classic methods (index.src.js "var classic = {...}" and a few more): they must still exist
    block = js[js.index('var classic = {'):js.index('};', js.index('var classic = {'))]
    wrapped = set(re.findall(r'proto\.(_?[A-Za-z]+)\b', block)) | {'_errText', '_startNoOp', '_pGuard', '_setLoadStatus'}
    all_classic = ''.join(open(os.path.join(csrc, f), encoding='utf-8').read() for f in SCRIPTS)
    gone = sorted(n for n in wrapped if 'JtKb.prototype.%s = ' % n not in all_classic)
    assert not gone, 'Classic methods used by the Modern layer are gone (renamed?): %s' % gone
    classic_js = ''
    for f in SCRIPTS:
        part = open(os.path.join(csrc, f), encoding='utf-8').read().replace('__VERSION__', version)
        classic_js += '\n/* ---- %s ---- */\n' % f + part
    # placeholders first, inserted content last (nothing inserted is searched again)
    js = js.replace('__VERSION__', version)
    parts = re.split(r'(__STRINGS__|__CSS__|__CORE__|__CLASSIC__)', js)
    fill = {'__STRINGS__': json.dumps(strings, ensure_ascii=True, sort_keys=True),
            '__CSS__': json.dumps(css, ensure_ascii=True), '__CORE__': core_in, '__CLASSIC__': classic_js}
    js = ''.join(fill.get(p, p) for p in parts)
    out = os.path.join(DIST, MODERN + '.zip')
    with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as z:
        z.writestr(MODERN + '.xml', open(os.path.join(src, MODERN + '.xml')).read().replace('__VERSION__', num))
        z.writestr('index.js', js)
        for lang, suf in LANGS:
            z.writestr('%s%s.properties' % (MODERN, suf),
                       escaped({k: strings[lang][k] for k in ('label', 'description')}))
        z.writestr(MODERN + '_en.properties', escaped({k: strings['en'][k] for k in ('label', 'description')}))
    print('built', out)


if __name__ == '__main__':
    main()
