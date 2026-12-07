#!/usr/bin/env python3
"""
build.py - package the user zimlets into ../dist/:
  jt_zbr_ai.zip         Classic UI  (classic/jt_zbr_ai/ + i18n/*.properties escaped for Zimbra)
  jt_zbr_ai_modern.zip  Modern UI   (modern/jt_zbr_ai_modern/index.src.js with __STRINGS__ / __CSS__ / __VERSION__)
One set of translations (i18n/, UTF-8) for both clients. No npm, no bundler.
"""
import json
import os
import re
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
DIST = os.path.normpath(os.path.join(HERE, '..', 'dist'))
LANGS = (('en', ''), ('zh_TW', '_zh_TW'), ('ja', '_ja'))


def props(path):
    res = {}
    for line in open(path, encoding='utf-8'):
        line = line.rstrip('\n')
        if not line.strip() or line.lstrip().startswith(('#', '!')):
            continue
        k, sep, v = line.partition('=')
        assert sep, 'bad line in %s: %r' % (path, line)
        res[k.strip()] = v.lstrip().rstrip('\r')   # a trailing space is part of the value (Java keeps it too)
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
    missing = {lang: sorted(set(strings['en']) - set(s)) for lang, s in strings.items() if set(strings['en']) - set(s)}
    assert not missing, 'missing translations: %s' % missing
    os.makedirs(DIST, exist_ok=True)

    src = os.path.join(HERE, 'classic', 'jt_zbr_ai')
    js = open(os.path.join(src, 'jt_zbr_ai.js'), encoding='utf-8').read()
    assert all(ord(c) < 128 for c in js), 'jt_zbr_ai.js must be ASCII (texts go in i18n/)'
    with zipfile.ZipFile(os.path.join(DIST, 'jt_zbr_ai.zip'), 'w', zipfile.ZIP_DEFLATED) as z:
        z.writestr('jt_zbr_ai.xml', open(os.path.join(src, 'jt_zbr_ai.xml')).read().replace('__VERSION__', num))
        z.writestr('jt_zbr_ai.js', js.replace('__VERSION__', version))
        z.write(os.path.join(src, 'jt_zbr_ai.css'), 'jt_zbr_ai.css')
        for icon in sorted(os.listdir(os.path.join(src, 'img'))):
            if icon.endswith('.svg'):
                z.write(os.path.join(src, 'img', icon), 'img/' + icon)
        for lang, suf in LANGS:
            z.writestr('jt_zbr_ai%s.properties' % suf, escaped(strings[lang]))
        # Zimbra reads the "_ai" at the end of "jt_zbr_ai.properties" as a language code, so that file is never the
        # default bundle: English needs an explicit _en file (other languages fall back to it via the JVM locale)
        z.writestr('jt_zbr_ai_en.properties', escaped(strings['en']))

    msrc = os.path.join(HERE, 'modern', 'jt_zbr_ai_modern')
    mjs = open(os.path.join(msrc, 'index.src.js'), encoding='utf-8').read()
    css = open(os.path.join(msrc, 'style.css'), encoding='utf-8').read()
    assert '__STRINGS__' in mjs and '__CSS__' in mjs and '__VERSION__' in mjs
    mjs = mjs.replace('__VERSION__', version).replace('__STRINGS__', json.dumps(strings, ensure_ascii=True)) \
        .replace('__CSS__', json.dumps(css, ensure_ascii=True))
    with zipfile.ZipFile(os.path.join(DIST, 'jt_zbr_ai_modern.zip'), 'w', zipfile.ZIP_DEFLATED) as z:
        z.writestr('index.js', mjs)
        z.writestr('jt_zbr_ai_modern.xml', open(os.path.join(msrc, 'jt_zbr_ai_modern.xml')).read().replace('__VERSION__', num))
        for lang, suf in LANGS:
            z.writestr('jt_zbr_ai_modern%s.properties' % suf,
                       escaped({k: strings[lang][k] for k in ('label', 'description')}))
        z.writestr('jt_zbr_ai_modern_en.properties', escaped({k: strings['en'][k] for k in ('label', 'description')}))
    print('built', os.path.join(DIST, 'jt_zbr_ai.zip'), os.path.join(DIST, 'jt_zbr_ai_modern.zip'))


if __name__ == '__main__':
    main()
