#!/usr/bin/env python3
"""
build_modern.py - package the Modern UI zimlet of jt-zbr-doc (Zimbra NE only) into ../../dist/jt_zbr_doc_modern.zip:

  index.js                          jt_zbr_doc_modern/index.src.js with __STRINGS__ / __CSS__ / __VERSION__ filled in
  jt_zbr_doc_modern.xml             version: numbers only (Zimbra rejects "0.1.0-dev")
  jt_zbr_doc_modern*.properties     zimlet label and description (en, zh_TW, ja), \\uXXXX escaped

Texts: jt_zbr_doc_modern/i18n/{en,zh_TW,ja}.properties (UTF-8). All three must have the same keys.
No npm, no bundler, no downloads. Called by ../build.py (build()) or on its own:

  build_modern.py [--dist DIR]
"""
import json
import os
import re
import shutil
import subprocess
import sys
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(HERE, 'jt_zbr_doc_modern')
ROOT = os.path.normpath(os.path.join(HERE, '..', '..'))
DIST = os.path.join(ROOT, 'dist')
NAME = 'jt_zbr_doc_modern'
LANGS = (('en', ''), ('zh_TW', '_zh_TW'), ('ja', '_ja'))
ZIMLET_KEYS = ('label', 'description')


def props(path):
    res = {}
    for line in open(path, encoding='utf-8'):
        line = line.rstrip('\n')
        if not line.strip() or line.lstrip().startswith(('#', '!')):
            continue
        k, sep, v = line.partition('=')
        assert sep, 'bad line in %s: %r' % (path, line)
        k = k.strip()
        assert k not in res, 'duplicate key %s in %s' % (k, path)
        res[k] = v.lstrip().rstrip('\r')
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


def strings():
    res = {lang: props(os.path.join(SRC, 'i18n', '%s.properties' % lang)) for lang, _ in LANGS}
    en = set(res['en'])
    for lang, s in res.items():
        missing, extra = sorted(en - set(s)), sorted(set(s) - en)
        assert not missing and not extra, '%s.properties: missing %s, extra %s' % (lang, missing, extra)
        for k, v in s.items():
            # the same {placeholders} in every language
            assert sorted(re.findall(r'\{[A-Za-z0-9_]+\}', v)) == sorted(re.findall(r'\{[A-Za-z0-9_]+\}', res['en'][k])), \
                '%s.properties: placeholders of %s differ from English' % (lang, k)
    return res


def build(dist=DIST):
    version = open(os.path.join(ROOT, 'VERSION')).read().strip()
    num = re.match(r'\d+\.\d+\.\d+', version).group(0)
    assert re.match(r'^[0-9A-Za-z.+-]+$', version), 'odd VERSION'
    texts = strings()
    js = open(os.path.join(SRC, 'index.src.js'), encoding='utf-8').read()
    css = open(os.path.join(SRC, 'style.css'), encoding='utf-8').read()
    assert all(ord(c) < 128 for c in js), 'index.src.js must be ASCII (texts go in i18n/)'
    for ph in ('__STRINGS__', '__CSS__', '__VERSION__'):
        assert js.count(ph) == 1, 'placeholder %s must appear once in index.src.js' % ph
    out = js.replace('__VERSION__', version).replace('__STRINGS__', json.dumps(texts, ensure_ascii=True, sort_keys=True)) \
        .replace('__CSS__', json.dumps(css, ensure_ascii=True))
    assert all(ord(c) < 128 for c in out)
    xml = open(os.path.join(SRC, NAME + '.xml'), encoding='utf-8').read().replace('__VERSION__', num)
    os.makedirs(dist, exist_ok=True)
    target = os.path.join(dist, NAME + '.zip')
    tmp = target + '.tmp'
    with zipfile.ZipFile(tmp, 'w', zipfile.ZIP_DEFLATED) as z:
        z.writestr('index.js', out)
        z.writestr(NAME + '.xml', xml)
        for lang, suf in LANGS:
            z.writestr('%s%s.properties' % (NAME, suf), escaped({k: texts[lang][k] for k in ZIMLET_KEYS}))
        # "jt_zbr_doc_modern.properties" ends in "_modern", which Zimbra may read as a language code: English gets
        # an explicit _en file as well (same as jt-zbr-ai)
        z.writestr('%s_en.properties' % NAME, escaped({k: texts['en'][k] for k in ZIMLET_KEYS}))
    os.replace(tmp, target)
    node = shutil.which('node')
    if node:   # syntax check of what was packaged (node is not needed for the build itself)
        chk = os.path.join(dist, '.' + NAME + '.check.js')
        try:
            open(chk, 'w', encoding='ascii').write(out)
            subprocess.run([node, '--check', chk], check=True)
        finally:
            if os.path.exists(chk):
                os.remove(chk)
    print('built', target)
    return target


if __name__ == '__main__':
    d = DIST
    if '--dist' in sys.argv:
        d = os.path.abspath(sys.argv[sys.argv.index('--dist') + 1])
    build(d)
