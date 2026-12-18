#!/usr/bin/env python3
"""
build.py - package the Classic UI zimlet into ../dist/jt_zbr_dir.zip (files at the zip root, as zmzimletctl expects).

  - texts: i18n/{en,zh_TW,ja}.properties (UTF-8 source) -> jt_zbr_dir[_zh_TW|_ja].properties (\\uXXXX escapes, the
    form Zimbra reads); every language must have exactly the keys of en, and every key the scripts use must exist
  - @VERSION@ in the .xml and .js -> ../VERSION
  - checks before packaging: scripts ASCII only (Zimbra's server-side zimlet compiler), no innerHTML
zimlet-modern/build.py reuses props() / escape() / check_keys() from here (one set of texts for both clients).
No npm, nothing downloaded.
"""
import os
import re
import sys
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(HERE, 'jt_zbr_dir')
I18N = os.path.join(HERE, 'i18n')
ROOT = os.path.normpath(os.path.join(HERE, '..'))
OUT = os.path.join(ROOT, 'dist', 'jt_zbr_dir.zip')
LANGS = (('en', ''), ('zh_TW', '_zh_TW'), ('ja', '_ja'))
SCRIPTS = ('jt_zbr_dir_ui.js', 'jt_zbr_dir.js')


def version():
    return open(os.path.join(ROOT, 'VERSION')).read().strip()


def props(path):
    """UTF-8 .properties source -> ordered list of (key, value); # comments and blank lines skipped"""
    out = []
    for n, line in enumerate(open(path, encoding='utf-8'), 1):
        line = line.rstrip('\n').rstrip('\r')
        if not line.strip() or line.lstrip().startswith(('#', '!')):
            continue
        k, sep, v = line.partition('=')
        if not sep:
            raise SystemExit('%s:%d: no "=" in %r' % (path, n, line))
        out.append((k.strip(), v.strip()))
    keys = [k for k, _ in out]
    dup = sorted({k for k in keys if keys.count(k) > 1})
    if dup:
        raise SystemExit('%s: duplicate keys %s' % (path, dup))
    return out


def strings():
    """{lang: {key: text}}"""
    return {lang: dict(props(os.path.join(I18N, lang + '.properties'))) for lang, _ in LANGS}


def escape(v):
    """Java .properties value: backslash doubled, non-ASCII as \\uXXXX (UTF-16 units), a leading space kept"""
    s = v.replace('\\', '\\\\')
    s = ''.join(c if 32 <= ord(c) < 127 else ''.join('\\u%04x' % u for u in
                                                    _utf16(c)) for c in s)
    return ('\\' + s) if s.startswith(' ') else s


def _utf16(c):
    b = c.encode('utf-16-be')
    return [int.from_bytes(b[i:i + 2], 'big') for i in range(0, len(b), 2)]


def used_keys(js):
    """keys the scripts ask for: m("key"...), _text("key"), raw('key'), and the key tables"""
    keys = set(re.findall(r'\b(?:m|_text|raw)\(\s*["\']([A-Za-z0-9_]+)["\']', js))
    for table in ('RULE_KEY', 'REASONS', 'VIEW_KEY'):
        m = re.search(r'JtZbrDirUI\.%s = \{(.*?)\};' % table, js, re.S)
        if m:
            keys |= set(re.findall(r':\s*"([A-Za-z0-9_]+)"', m.group(1)))
    keys |= set(re.findall(r'"(col[A-Z][A-Za-z]+)"', js))
    keys |= set(re.findall(r'key = "([A-Za-z0-9_]+)"', js))
    keys |= set(re.findall(r'\? "(method[A-Z][a-z]+|rule[A-Z][A-Za-z]+)"', js))
    return keys


def check_keys(texts, js, extra=()):
    en = set(texts['en'])
    for lang, t in texts.items():
        if set(t) != en:
            raise SystemExit('i18n/%s.properties: missing %s, extra %s' % (lang, sorted(en - set(t)), sorted(set(t) - en)))
        for k, v in t.items():
            if len(re.findall(r'\{\d\}', v)) != len(re.findall(r'\{\d\}', texts['en'][k])):
                raise SystemExit('i18n/%s.properties: %s has other {n} placeholders than en' % (lang, k))
    missing = sorted((used_keys(js) | set(extra)) - en)
    if missing:
        raise SystemExit('keys used by the scripts but not in i18n/en.properties: %s' % missing)


def check_scripts(js_by_name):
    for name, js in js_by_name.items():
        bad = [i + 1 for i, line in enumerate(js.split('\n')) if any(ord(c) > 126 for c in line)]
        if bad:
            raise SystemExit('%s: non-ASCII on line(s) %s (Classic scripts must be ASCII; use \\uXXXX or i18n)' % (name, bad[:10]))
        if re.search(r'\.innerHTML\b|\.outerHTML\b|insertAdjacentHTML|document\.write', js):
            raise SystemExit('%s: innerHTML / outerHTML / insertAdjacentHTML / document.write is not allowed' % name)


def main():
    v = version()
    texts = strings()
    js = {n: open(os.path.join(SRC, n), encoding='utf-8').read() for n in SCRIPTS}
    check_scripts(js)
    check_keys(texts, '\n'.join(js.values()), extra=('label', 'description', 'panelTooltip', 'open', 'close', 'title'))
    xml = open(os.path.join(SRC, 'jt_zbr_dir.xml'), encoding='utf-8').read().replace('@VERSION@', v)
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with zipfile.ZipFile(OUT, 'w', zipfile.ZIP_DEFLATED) as z:
        z.writestr('jt_zbr_dir.xml', xml)
        for n in SCRIPTS:
            z.writestr(n, js[n].replace('@VERSION@', v))
        z.write(os.path.join(SRC, 'jt_zbr_dir.css'), 'jt_zbr_dir.css')
        z.write(os.path.join(SRC, 'img', 'dir.svg'), 'img/dir.svg')
        for lang, suf in LANGS:
            body = '# jt-zbr-dir %s - generated by zimlet-classic/build.py from i18n/%s.properties\n' % (v, lang)
            body += ''.join('%s = %s\n' % (k, escape(val)) for k, val in props(os.path.join(I18N, lang + '.properties')))
            z.writestr('jt_zbr_dir%s.properties' % suf, body.encode('ascii'))
    print('built', OUT, v)


if __name__ == '__main__':
    sys.exit(main())
