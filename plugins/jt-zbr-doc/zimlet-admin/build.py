#!/usr/bin/env python3
"""Build ../dist/jt_zbr_doc_admin.zip: zimlet files + i18n/*.properties (UTF-8 source -> \\u escapes).

Checks while building: the three languages have the same keys; the script is pure ASCII after the CSS is embedded.
"""
import json
import os
import re
import zipfile

here = os.path.dirname(os.path.abspath(__file__))
name = "jt_zbr_doc_admin"
src = os.path.join(here, name)
dist = os.path.join(here, "..", "dist")
LANGS = (("en", ""), ("en", "_en"), ("zh_TW", "_zh_TW"), ("ja", "_ja"))


def esc(text):
    return "".join(c if ord(c) < 128 else "\\u%04x" % ord(c) for c in text)


def keys(path):
    out = []
    for line in open(path, encoding="utf-8"):
        line = line.strip()
        if line and not line.startswith(("#", "!")):
            k, sep, _ = line.partition("=")
            assert sep, "bad line in %s: %r" % (path, line)
            out.append(k.strip())
    assert len(out) == len(set(out)), "duplicate keys in " + path
    return set(out)


def main():
    os.makedirs(dist, exist_ok=True)
    version = open(os.path.join(here, "..", "VERSION")).read().strip()
    num = re.match(r"\d+\.\d+\.\d+", version).group(0)
    k = {lang: keys(os.path.join(here, "i18n", lang + ".properties")) for lang in ("en", "zh_TW", "ja")}
    for lang in k:
        if k[lang] != k["en"]:
            raise SystemExit("%s: missing %s, extra %s" % (lang, sorted(k["en"] - k[lang]), sorted(k[lang] - k["en"])))
    out = os.path.join(dist, name + ".zip")
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        for f in sorted(os.listdir(src)):
            data = open(os.path.join(src, f), encoding="utf-8").read()
            if f.endswith(".js"):
                data = data.replace("__CSS__", json.dumps(open(os.path.join(here, "style.css"), encoding="utf-8").read()))
                data = data.replace("__VERSION__", version)
                if any(ord(c) > 127 for c in data):
                    raise SystemExit("non-ASCII character in %s: the Administration Console may not serve it as UTF-8" % f)
            if f.endswith(".xml"):
                data = re.sub(r'version="[^"]*"', 'version="%s"' % num, data, count=1)
            z.writestr(f, data)
        # "_en" too: Zimbra's zimlet resource servlet does not fall back to the base file for English
        for lang, suffix in LANGS:
            data = open(os.path.join(here, "i18n", lang + ".properties"), encoding="utf-8").read()
            z.writestr("%s%s.properties" % (name, suffix), esc(data))
    print("built", os.path.abspath(out))


if __name__ == "__main__":
    main()
