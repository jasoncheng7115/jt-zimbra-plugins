#!/usr/bin/env python3
"""build.py - ../dist/jt_zbr_dlp.zip (Classic), jt_zbr_dlp_modern.zip (Modern) and jt_zbr_dlp_admin.zip (Administration Console). The page itself (core/) is the same in every client.
Translations: i18n/{en,zh_TW,ja}.properties (UTF-8; written out \\u-escaped, Zimbra reads ISO-8859-1). No npm, no bundler."""
import json
import os
import re
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
DIST = os.path.normpath(os.path.join(HERE, '..', 'dist'))
NAME = 'jt_zbr_dlp'
LANGS = (('en', ''), ('zh_TW', '_zh_TW'), ('ja', '_ja'))
CORE = ('dlp_ui.js',)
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


def compare(strings):
    for lang, s in strings.items():
        assert set(strings['en']) == set(s), 'keys differ between en and %s: %s' % (lang, sorted(set(strings['en']) ^ set(s)))
        for k in s:
            assert set(re.findall(r'\{\w+\}', s[k])) == set(re.findall(r'\{\w+\}', strings['en'][k])), 'fields differ: %s %s' % (lang, k)
    assert not set(strings['en']) & JS_RESERVED, 'i18n keys that are JavaScript reserved words'


def admin(version, user):
    name = NAME + '_admin'
    src = os.path.join(HERE, 'admin', name)
    own = {lang: props(os.path.join(HERE, 'i18n', 'admin', lang + '.properties')) for lang, _ in LANGS}
    strings = {lang: dict(user[lang], **dict(own[lang], locale=lang)) for lang, _ in LANGS}
    compare(strings)
    core = ''.join(script(os.path.join(HERE, 'core', f), version) for f in CORE + ('dlp_admin.js',))
    used = set(re.findall(r"""(?:\bt|\btext|_text|section|hint|button|check|input)\((?:\w+, )?['"](\w+)['"][,)]""", script(os.path.join(HERE, 'core', 'dlp_admin.js'), version)))
    missing = {k for k in used if not any(x == k or x.startswith(k) or x == 'set_' + k for x in strings['en'])}
    assert not missing, 'texts missing: %s' % sorted(missing)
    js = script(os.path.join(src, name + '.js'), version).replace('__CORE__', core).replace('__CSS__', json.dumps(open(os.path.join(HERE, 'core', 'dlp.css')).read() + open(os.path.join(src, 'console.css')).read()))
    out = os.path.join(DIST, name + '.zip')
    with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as z:
        z.writestr(name + '.xml', open(os.path.join(src, name + '.xml')).read().replace('__VERSION__', version))
        z.writestr(name + '.js', js)
        for lang, suf in LANGS + (('en', '_en'),):
            z.writestr(name + suf + '.properties', escaped(strings[lang]))
    print('built', out)


def modern(version, strings):
    name = NAME + '_modern'
    src = os.path.join(HERE, 'modern', name)
    js = open(os.path.join(src, 'index.src.js'), encoding='utf-8').read()
    assert all(ord(c) < 128 for c in js), 'index.src.js must be ASCII'
    for k in re.findall(r"""\b(?:t|button)\((?:error \? )?'(\w+)'""", js):
        assert k in strings['en'], 'text missing: ' + k
    css = open(os.path.join(HERE, 'core', 'dlp.css')).read() + open(os.path.join(src, 'style.css')).read()
    fill = {'__CORE__': '\n'.join(script(os.path.join(HERE, 'core', f), version) for f in CORE), '__STRINGS__': json.dumps(strings, sort_keys=True),
            '__CSS__': json.dumps(css), '__VERSION__': version}
    for k in fill:
        assert js.count(k) == 1, 'placeholder %s must appear exactly once' % k
    js = ''.join(fill.get(p, p) for p in re.split('(%s)' % '|'.join(fill), js))
    out = os.path.join(DIST, name + '.zip')
    with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as z:
        z.writestr(name + '.xml', open(os.path.join(src, name + '.xml')).read().replace('__VERSION__', version))
        z.writestr('index.js', js)
        for lang, suf in LANGS + (('en', '_en'),):
            z.writestr(name + suf + '.properties', escaped({k: strings[lang][k] for k in ('label', 'description')}))
    print('built', out)


def main():
    version = open(os.path.join(HERE, '..', 'VERSION')).read().strip()
    strings = {lang: props(os.path.join(HERE, 'i18n', lang + '.properties')) for lang, _ in LANGS}
    compare(strings)
    src = os.path.join(HERE, 'classic', NAME)
    used = set(re.findall(r"""(?:\bt|_text|_button)\((?:\w+, )?['"](\w+)['"]""", ''.join(script(os.path.join(HERE, 'core', f), version) for f in CORE) + script(os.path.join(src, NAME + '.js'), version)))
    missing = {k for k in used if k not in strings['en'] and not any(x.startswith(k) for x in strings['en'])}
    assert not missing, 'texts missing: %s' % sorted(missing)
    os.makedirs(DIST, exist_ok=True)
    out = os.path.join(DIST, NAME + '.zip')
    with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as z:
        z.writestr(NAME + '.xml', open(os.path.join(src, NAME + '.xml')).read().replace('__VERSION__', version))
        z.write(os.path.join(src, 'jt_tabs.js'), 'jt_tabs.js')   # Classic only
        for f in CORE:
            z.writestr(f, script(os.path.join(HERE, 'core', f), version))
        z.writestr(NAME + '.js', script(os.path.join(src, NAME + '.js'), version))
        z.writestr(NAME + '.css', open(os.path.join(HERE, 'core', 'dlp.css')).read() + open(os.path.join(src, 'classic.css')).read())
        z.write(os.path.join(src, 'img', 'dlp.svg'), 'img/dlp.svg')
        for lang, suf in LANGS + (('en', '_en'),):
            z.writestr(NAME + suf + '.properties', escaped(strings[lang]))
    print('built', out)
    admin(version, strings)
    modern(version, strings)


if __name__ == '__main__':
    main()
