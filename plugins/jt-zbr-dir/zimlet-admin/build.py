#!/usr/bin/env python3
"""Build ../dist/jt_zbr_dir_admin.zip: the admin zimlet + i18n/*.properties (UTF-8 source -> \\u escapes).

Checks while building (any failure stops the build):
  - the three languages have the same keys, every literal t("...") / tf("...") key of the script exists
  - the script is pure ASCII after the CSS is embedded, and parses as ES3 (acorn, when a local copy exists)
  - zh_TW / ja text follows the wording and punctuation rules (tools/check_punct.py)
"""
import glob
import json
import os
import re
import subprocess
import sys
import zipfile

here = os.path.dirname(os.path.abspath(__file__))
name = "jt_zbr_dir_admin"
src = os.path.join(here, name)
dist = os.path.join(here, "..", "dist")
LANGS = (("en", ""), ("en", "_en"), ("zh_TW", "_zh_TW"), ("ja", "_ja"))
sys.path.insert(0, "/opt/jt-zimbra-dev/tools")


def esc(text):
    return "".join(c if ord(c) < 128 else "\\u%04x" % ord(c) for c in text)


def read_props(path):
    out = {}
    for line in open(path, encoding="utf-8"):
        line = line.strip()
        if line and not line.startswith(("#", "!")):
            k, sep, v = line.partition("=")
            assert sep, "bad line in %s: %r" % (path, line)
            assert k.strip() not in out, "duplicate key %s in %s" % (k.strip(), path)
            out[k.strip()] = v.strip()
    return out


def acorn():
    """a local acorn (never downloaded): used to parse the script as ES3"""
    for p in sorted(glob.glob("/opt/*/node_modules/acorn/dist/acorn.js")):
        return p
    return None


def es3_check(js, path):
    a = acorn()
    if not a:
        print("note: no local acorn found, ES3 parse check skipped")
        return
    code = "const a=require(%s);try{a.parse(require('fs').readFileSync(0,'utf8'),{ecmaVersion:3,allowReserved:'never'});}catch(e){console.log(e.message);process.exit(1);}" % json.dumps(a)
    r = subprocess.run(["node", "-e", code], input=js, capture_output=True, text=True)
    if r.returncode:
        raise SystemExit("%s is not ES3: %s" % (path, (r.stdout + r.stderr).strip()))


def text_rules(props, lang):
    try:
        import check_punct
    except ImportError:
        print("note: tools/check_punct.py not found, wording check skipped")
        return
    bad = []
    for k, v in props.items():
        for p in check_punct.problems_text(v, "zh" if lang == "zh_TW" else "ja"):
            bad.append("%s %s: %s" % (lang, k, p))
    if bad:
        raise SystemExit("text rules:\n  " + "\n  ".join(bad))


def main():
    os.makedirs(dist, exist_ok=True)
    version = open(os.path.join(here, "..", "VERSION")).read().strip()
    num = re.match(r"\d+\.\d+\.\d+", version).group(0)
    props = {lang: read_props(os.path.join(here, "i18n", lang + ".properties")) for lang in ("en", "zh_TW", "ja")}
    for lang in props:
        if set(props[lang]) != set(props["en"]):
            raise SystemExit("%s: missing %s, extra %s" % (lang, sorted(set(props["en"]) - set(props[lang])),
                                                           sorted(set(props[lang]) - set(props["en"]))))
    text_rules(props["zh_TW"], "zh_TW")
    text_rules(props["ja"], "ja")
    js_src = open(os.path.join(src, name + ".js"), encoding="utf-8").read()
    used = set(re.findall(r'\btf?\("([a-z0-9_]+)"\s*[,)]', js_src)) | set(re.findall(r'"([a-z0-9]+_[a-z0-9_]+)" :', js_src))
    missing = sorted(k for k in used if k not in props["en"])
    if missing:
        raise SystemExit("keys used in the script but not in en.properties: %s" % missing)
    out = os.path.join(dist, name + ".zip")
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        for f in sorted(os.listdir(src)):
            data = open(os.path.join(src, f), encoding="utf-8").read()
            if f.endswith(".js"):
                data = data.replace("__CSS__", json.dumps(open(os.path.join(here, "style.css"), encoding="utf-8").read()))
                data = data.replace("__VERSION__", version)
                if any(ord(c) > 127 for c in data):
                    raise SystemExit("non-ASCII character in %s: the Administration Console may not serve it as UTF-8" % f)
                es3_check(data, f)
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
