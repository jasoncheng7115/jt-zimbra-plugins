#!/usr/bin/env python3
"""
build.py — package the Modern UI zimlet into ../dist/jt_zbr_pmg_modern.zip (files at the zip root).

index.js = jt_zbr_pmg_modern/index.src.js with
  __STRINGS__  the texts of the Classic zimlet's .properties files (en, zh_TW, ja: one set of translations)
  __CSS__      jt_zbr_pmg_modern/style.css
No npm, no bundler: the zimlet uses the preact and components the Modern client hands to every zimlet.
"""
import json
import os
import re
import urllib.parse
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(HERE, 'jt_zbr_pmg_modern')
CLASSIC = os.path.join(HERE, '..', 'zimlet-classic', 'jt_zbr_pmg')
OUT = os.path.normpath(os.path.join(HERE, '..', 'dist', 'jt_zbr_pmg_modern.zip'))


def props(path):
    """Java .properties (\\uXXXX escapes, # comments, key = value)"""
    res = {}
    for line in open(path, encoding='latin-1'):
        line = line.rstrip('\n')
        if not line.strip() or line.lstrip().startswith(('#', '!')):
            continue
        k, _, v = line.partition('=')
        v = re.sub(r'\\u([0-9a-fA-F]{4})', lambda m: chr(int(m.group(1), 16)), v.lstrip().rstrip('\r'))   # Java keeps trailing spaces ("Sent from: ")
        v = v.replace('\\n', '\n')   # Java escape for a line break
        res[k.strip()] = v
    return res


def main():
    strings = {lang: props(os.path.join(CLASSIC, 'jt_zbr_pmg%s.properties' % suf))
               for lang, suf in (('en', ''), ('zh_TW', '_zh_TW'), ('ja', '_ja'))}
    js = open(os.path.join(SRC, 'index.src.js'), encoding='utf-8').read()
    css = open(os.path.join(SRC, 'style.css'), encoding='utf-8').read()
    # __ICON_<name>__ → the Classic zimlet's img/<name>.svg as a data URI (one set of icons for both clients)
    def icon(m):
        svg = open(os.path.join(CLASSIC, 'img', m.group(1) + '.svg'), encoding='utf-8').read().strip()
        return 'data:image/svg+xml,' + urllib.parse.quote(svg, safe=" =:/'")
    css = re.sub(r'__ICON_([a-z-]+)__', icon, css)
    assert '__STRINGS__' in js and '__CSS__' in js and '__VERSION__' in js
    version = open(os.path.join(HERE, '..', 'VERSION')).read().strip()
    js = js.replace('__VERSION__', version)
    js = js.replace('__STRINGS__', json.dumps(strings, ensure_ascii=True)).replace('__CSS__', json.dumps(css, ensure_ascii=True))
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with zipfile.ZipFile(OUT, 'w', zipfile.ZIP_DEFLATED) as z:
        z.writestr('index.js', js)
        for f in sorted(os.listdir(SRC)):
            if f.endswith(('.xml', '.properties')):
                z.write(os.path.join(SRC, f), f)
    print('built', OUT)


if __name__ == '__main__':
    main()
