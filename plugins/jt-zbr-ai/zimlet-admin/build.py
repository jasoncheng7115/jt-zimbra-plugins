#!/usr/bin/env python3
"""Build ../dist/jt_zbr_ai_admin.zip: zimlet files + i18n/*.properties (UTF-8 source → \\u escapes)."""
import json, os, re, zipfile
here = os.path.dirname(os.path.abspath(__file__))
name = "jt_zbr_ai_admin"
src = os.path.join(here, name)
dist = os.path.join(here, "..", "dist")
os.makedirs(dist, exist_ok=True)
version = open(os.path.join(here, "..", "VERSION")).read().strip()
num = re.match(r"\d+\.\d+\.\d+", version).group(0)

def esc(text):
    return "".join(c if ord(c) < 128 else "\\u%04x" % ord(c) for c in text)

out = os.path.join(dist, name + ".zip")
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
    for f in sorted(os.listdir(src)):
        data = open(os.path.join(src, f), encoding="utf-8").read()
        if f.endswith(".js"):
            data = data.replace("__CSS__", json.dumps(open(os.path.join(here, "style.css"), encoding="utf-8").read()))
            if any(ord(c) > 127 for c in data):
                raise SystemExit("non-ASCII character in %s: the Administration Console may not serve it as UTF-8" % f)
        if f.endswith(".xml"):
            data = re.sub(r'version="[^"]*"', 'version="%s"' % num, data, count=1)
        z.writestr(f, data)
    # "_en" too: Zimbra's zimlet resource servlet does not fall back to the base file for English
    for lang, suffix in (("en", ""), ("en", "_en"), ("zh_TW", "_zh_TW"), ("ja", "_ja")):
        data = open(os.path.join(here, "i18n", lang + ".properties"), encoding="utf-8").read()
        z.writestr("%s%s.properties" % (name, suffix), esc(data))
print("built", os.path.abspath(out))
