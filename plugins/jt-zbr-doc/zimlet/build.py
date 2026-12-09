#!/usr/bin/env python3
"""
build.py - package the user zimlets into ../dist/:
  jt_zbr_doc.zip         Classic UI  (classic/jt_zbr_doc/ + i18n/*.properties escaped for Zimbra)
  jt_zbr_doc_modern.zip  Modern UI   built by modern/build_modern.py build(dist) when that file exists
One set of translations (i18n/, UTF-8). No npm, no bundler.

Checks while building (the build stops on any of them):
  - the three languages have the same keys
  - jt_zbr_doc.js is pure ASCII (texts go in i18n/; Zimbra serves zimlet files without a charset)
"""
import os
import re
import sys
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
DIST = os.path.normpath(os.path.join(HERE, '..', 'dist'))
LANGS = (('en', ''), ('zh_TW', '_zh_TW'), ('ja', '_ja'))
NAME = 'jt_zbr_doc'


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
        res[k] = v.lstrip().rstrip('\r')   # a trailing space is part of the value (Java keeps it too)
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
    s = {lang: props(os.path.join(HERE, 'i18n', '%s.properties' % lang)) for lang, _ in LANGS}
    for lang in s:
        missing = sorted(set(s['en']) - set(s[lang]))
        extra = sorted(set(s[lang]) - set(s['en']))
        assert not missing and not extra, '%s: missing %s, extra %s' % (lang, missing, extra)
    return s


def main():
    version = open(os.path.join(HERE, '..', 'VERSION')).read().strip()
    num = re.match(r'\d+\.\d+\.\d+', version).group(0)   # zimlet XML: numbers only (Zimbra rejects "0.1.0-dev")
    text = strings()
    os.makedirs(DIST, exist_ok=True)

    src = os.path.join(HERE, 'classic', NAME)
    js = open(os.path.join(src, NAME + '.js'), encoding='utf-8').read()
    bad = [i for i, c in enumerate(js) if ord(c) > 127]
    assert not bad, '%s.js must be ASCII (texts go in i18n/): first at offset %d' % (NAME, bad[0])
    out = os.path.join(DIST, NAME + '.zip')
    with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as z:
        z.writestr(NAME + '.xml', open(os.path.join(src, NAME + '.xml')).read().replace('__VERSION__', num))
        z.writestr(NAME + '.js', js.replace('__VERSION__', version))
        z.write(os.path.join(src, NAME + '.css'), NAME + '.css')
        for icon in sorted(os.listdir(os.path.join(src, 'img'))):
            if icon.endswith('.svg'):
                z.write(os.path.join(src, 'img', icon), 'img/' + icon)
        for lang, suf in LANGS:
            z.writestr('%s%s.properties' % (NAME, suf), escaped(text[lang]))
        # like jt-zbr-ai: the base file name ends in "_doc", which Zimbra may read as a language code, so English
        # also gets an explicit _en file (other languages fall back to it via the JVM locale)
        z.writestr(NAME + '_en.properties', escaped(text['en']))
    print('built', out)

    modern = os.path.join(HERE, 'modern', 'build_modern.py')
    if os.path.exists(modern):
        sys.path.insert(0, os.path.dirname(modern))
        import build_modern   # noqa: E402  (zimlet/modern/build_modern.py, written for the Modern zimlet)
        build_modern.build(dist=DIST)
    else:
        print('modern/build_modern.py not found: Modern zimlet not built')


if __name__ == '__main__':
    main()
