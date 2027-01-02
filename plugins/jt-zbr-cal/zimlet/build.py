#!/usr/bin/env python3
"""
build.py - package both zimlets:
  ../dist/jt_zbr_cal.zip         Classic
  ../dist/jt_zbr_cal_modern.zip  Modern: one index.js with the same core, the Classic scripts (unchanged) and styles, and the
                                 Modern layer (modern/jt_zbr_cal_modern/index.src.js)
Task reading and writing comes from jt-zbr-kanban: its core (../../jt-zbr-kanban/zimlet/core/kanban_core.js) is copied in as
cal_tasks.js under the global name JtCalTasks, so both zimlets can be installed side by side in any version.
Translations: i18n/{en,zh_TW,ja}.properties (UTF-8; written out \\u-escaped, Zimbra reads ISO-8859-1). No npm, no bundler.
"""
import collections
import json
import os
import re
import urllib.parse
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
DIST = os.path.normpath(os.path.join(HERE, '..', 'dist'))
TASKS = os.path.normpath(os.path.join(HERE, '..', '..', 'jt-zbr-kanban', 'zimlet', 'core', 'kanban_core.js'))
NAME = 'jt_zbr_cal'
LANGS = (('en', ''), ('zh_TW', '_zh_TW'), ('ja', '_ja'))
SCRIPTS = ('jt_zbr_cal.js', 'jt_zbr_cal_data.js', 'jt_zbr_cal_side.js', 'jt_zbr_cal_views.js', 'jt_zbr_cal_grid.js', 'jt_zbr_cal_pane.js')
# Zimbra turns every key into "<zimlet>.<key> = ..." JavaScript for an ES3 parser: a reserved word as a key breaks the
# zimlet bundle of the whole COS
JS_RESERVED = set('''break case catch continue default delete do else finally for function if in instanceof new return switch
this throw try typeof var void while with abstract boolean byte char class const debugger double enum export extends final
float goto implements import int interface long native package private protected public short static super synchronized
throws transient volatile null true false'''.split())


def props(path):
    res = {}
    for line in open(path, encoding='utf-8').read().split('\n'):
        if not line.strip() or line.lstrip().startswith(('#', '!')):
            continue
        k, sep, v = line.partition('=')
        assert sep, 'bad line in %s: %r' % (path, line)
        assert k.strip() not in res, 'key twice in %s: %s' % (path, k)
        res[k.strip()] = re.sub(r'\\u([0-9a-fA-F]{4})', lambda m: chr(int(m.group(1), 16)), v.lstrip(' '))
    return res


def escaped(d):
    out = []
    for k, v in d.items():
        if v.endswith(' '):   # kept by Java, but visible here
            v = v[:-1] + '\\u0020'
        assert all(ord(c) < 0x10000 for c in v), 'only BMP characters: %s' % k
        out.append('%s = %s' % (k, ''.join(c if ord(c) < 128 else '\\u%04x' % ord(c) for c in v)))
    return '\n'.join(out) + '\n'


def script(path, version):
    js = open(path, encoding='utf-8').read()
    assert all(ord(c) < 128 for c in js), '%s must be ASCII (texts go in i18n/)' % path
    return js.replace('__VERSION__', version)


def main():
    version = open(os.path.join(HERE, '..', 'VERSION')).read().strip()
    num = re.match(r'\d+\.\d+\.\d+', version).group(0)
    strings = {lang: props(os.path.join(HERE, 'i18n', lang + '.properties')) for lang, _ in LANGS}
    for lang, s in strings.items():
        assert set(strings['en']) == set(s), 'keys differ between en and %s: %s' % (lang, sorted(set(strings['en']) ^ set(s)))
        for k in s:
            assert sorted(re.findall(r'\{\w+\}', s[k])) == sorted(re.findall(r'\{\w+\}', strings['en'][k])) or k.startswith(('date', 'month')), \
                'fields differ: %s %s' % (lang, k)
    bad = sorted(set(strings['en']) & JS_RESERVED)
    assert not bad, 'i18n keys that are JavaScript reserved words: %s' % bad

    src = os.path.join(HERE, 'classic', NAME)
    tasks = open(TASKS, encoding='utf-8').read()
    assert 'var JtKanban = (function' in tasks
    tasks = tasks.replace('JtKanban', 'JtCalTasks')
    os.makedirs(DIST, exist_ok=True)
    out = os.path.join(DIST, NAME + '.zip')
    with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as z:
        z.writestr(NAME + '.xml', open(os.path.join(src, NAME + '.xml')).read().replace('__VERSION__', num))
        z.write(os.path.join(src, 'jt_tabs.js'), 'jt_tabs.js')   # Classic only
        z.writestr('cal_core.js', script(os.path.join(HERE, 'core', 'cal_core.js'), version))
        z.writestr('cal_tasks.js', tasks)
        for f in SCRIPTS:
            z.writestr(f, script(os.path.join(src, f), version))
        z.write(os.path.join(src, NAME + '.css'), NAME + '.css')
        for icon in sorted(os.listdir(os.path.join(src, 'img'))):
            if icon.endswith('.svg'):
                z.write(os.path.join(src, 'img', icon), 'img/' + icon)
        for lang, suf in LANGS:
            z.writestr(NAME + suf + '.properties', escaped(strings[lang]))
        # English under its own name as well: a language without a file falls back through the server's locale
        z.writestr(NAME + '_en.properties', escaped(strings['en']))
    print('built', out)
    build_modern(version, num, strings, tasks)



MODERN = 'jt_zbr_cal_modern'


def build_modern(version, num, strings, tasks):
    src, csrc = os.path.join(HERE, 'modern', MODERN), os.path.join(HERE, 'classic', NAME)
    js = script(os.path.join(src, 'index.src.js'), version)
    css = open(os.path.join(csrc, NAME + '.css'), encoding='utf-8').read() + open(os.path.join(src, 'style.css'), encoding='utf-8').read()

    def icon(m):   # one set of icons for both clients; one file here, so they go into the style sheet
        svg = open(os.path.join(csrc, 'img', m.group(1) + '.svg'), encoding='utf-8').read().strip()
        return 'url("data:image/svg+xml,' + urllib.parse.quote(svg, safe=" =:/'") + '")'
    css = re.sub(r'url\("img/([a-z-]+)\.svg"\)', icon, css)
    assert 'img/' not in css, 'unexpected image reference'

    def inner(code, name):   # without the node.js export line (the zimlet sandbox may define "module")
        line = 'if (typeof module !== "undefined" && module.exports) { module.exports = %s; }' % name
        assert code.count(line) == 1, 'export line of %s changed' % name
        return code.replace(line, '')
    twice = [d for d, n in collections.Counter(re.findall(r'(?m)^((?:JtCalUi(?:\.prototype)?|JtCal)\.\w+) = ', ''.join(open(os.path.join(csrc, f), encoding='utf-8').read() for f in SCRIPTS)
             + open(os.path.join(HERE, 'core', 'cal_core.js'), encoding='utf-8').read())).items() if n > 1]
    assert not twice, 'defined twice: %s' % twice
    classic = '\n'.join('/* ---- %s ---- */\n%s' % (f, script(os.path.join(csrc, f), version)) for f in SCRIPTS)
    # what the Modern layer replaces must exist in the Classic scripts, otherwise it was renamed there
    for m in set(re.findall(r'proto\.(\w+) = ', js)) - {'_goTo', '_authLost', '_authBack', 'attach', 'detach'}:
        assert 'JtCalUi.prototype.%s = ' % m in classic, 'Classic method gone: ' + m
    for k in re.findall(r"\bt\('(\w+)'\)", js):
        assert k in strings['en'], 'text missing: ' + k
    fill = {'__CORE__': inner(script(os.path.join(HERE, 'core', 'cal_core.js'), version), 'JtCal'), '__TASKS__': inner(tasks, 'JtCalTasks'),
            '__CLASSIC__': classic, '__STRINGS__': json.dumps(strings, sort_keys=True), '__CSS__': json.dumps(css)}
    for k in fill:
        assert js.count(k) == 1, 'placeholder %s must appear exactly once' % k
    js = ''.join(fill.get(p, p) for p in re.split('(%s)' % '|'.join(fill), js))
    out = os.path.join(DIST, MODERN + '.zip')
    with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as z:
        z.writestr(MODERN + '.xml', open(os.path.join(src, MODERN + '.xml')).read().replace('__VERSION__', num))
        z.writestr('index.js', js)
        for lang, suf in LANGS + (('en', '_en'),):
            z.writestr(MODERN + suf + '.properties', escaped({k: strings[lang][k] for k in ('label', 'description')}))
    print('built', out)


if __name__ == '__main__':
    main()
