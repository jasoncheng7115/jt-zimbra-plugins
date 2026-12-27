#!/usr/bin/env python3
"""Build dist/jt_zbr_2fa.zip (Classic) and dist/jt_zbr_2fa_admin.zip (Administration Console): scripts + texts.

Checked before packaging: scripts are ASCII and use no innerHTML; every language has the keys of en with the same
{n} places; every key a script asks for exists. Texts: UTF-8 source -> \\uXXXX, the form Zimbra reads.
"""
import json, os, re, zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
VERSION = open(os.path.join(HERE, "VERSION")).read().strip()
# Zimbra writes the texts as name.key = "..."; its old script compressor fails on these keys, and then no zimlet loads
RESERVED = set("""abstract boolean break byte case catch char class const continue debugger default delete do double else enum
export extends false final finally float for function goto if implements import in instanceof int interface long native new null
package private protected public return short static super switch synchronized this throw throws transient true try typeof var
void volatile while with""".split())
NUM = re.match(r"\d+\.\d+\.\d+", VERSION).group(0)


def texts(folder):
    out = {}
    for lang in ("en", "zh_TW", "ja"):
        t = {}
        for line in open(os.path.join(HERE, folder, "i18n", lang + ".properties"), encoding="utf-8"):
            k, sep, v = line.rstrip("\n").partition(" = ")
            if not sep or k in t or k in RESERVED or not re.match(r"[A-Za-z_]\w*$", k):
                raise SystemExit("%s/%s: bad line %r" % (folder, lang, line))
            t[k] = v
        out[lang] = t
    for lang, t in out.items():
        if set(t) != set(out["en"]):
            raise SystemExit("%s/%s: other keys than en: %s" % (folder, lang, sorted(set(t) ^ set(out["en"]))))
        for k in t:
            if sorted(re.findall(r"\{\d\}", t[k])) != sorted(re.findall(r"\{\d\}", out["en"][k])):
                raise SystemExit("%s/%s: %s has other {n} places than en" % (folder, lang, k))
    return out


def escape(v):
    u = v.replace("\\", "\\\\").encode("utf-16-be")
    units = [int.from_bytes(u[i:i + 2], "big") for i in range(0, len(u), 2)]
    return "".join(chr(c) if 32 <= c < 127 else "\\u%04x" % c for c in units)


def build(folder, name):
    t = texts(folder)
    src = os.path.join(HERE, folder, name)
    js = open(os.path.join(src, name + ".js"), encoding="utf-8").read()
    if any(ord(c) > 126 for c in js):
        raise SystemExit(name + ".js: non-ASCII character")
    if re.search(r"\.(inner|outer)HTML|insertAdjacentHTML|document\.write", js):
        raise SystemExit(name + ".js: innerHTML is not allowed")
    asked = set(re.findall(r'(?:\bt|_text)\("([a-z_]+)"[,)]', js))
    if asked - set(t["en"]):
        raise SystemExit("%s.js: unknown texts %s" % (name, sorted(asked - set(t["en"]))))
    css = os.path.join(HERE, folder, "style.css")
    if os.path.exists(css):
        js = js.replace("__CSS__", json.dumps(open(css, encoding="ascii").read()))
    xml = open(os.path.join(src, name + ".xml"), encoding="utf-8").read().replace("@VERSION@", NUM)
    out = os.path.join(HERE, "dist", name + ".zip")
    os.makedirs(os.path.dirname(out), exist_ok=True)
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        def add(f, body):
            z.writestr(zipfile.ZipInfo(f, (2026, 1, 1, 0, 0, 0)), body)   # same content, same file
        add(name + ".xml", xml)
        add(name + ".js", js.replace("@VERSION@", VERSION))
        # "_en" too: Zimbra does not fall back to the base file for English
        for lang, suffix in (("en", ""), ("en", "_en"), ("zh_TW", "_zh_TW"), ("ja", "_ja")):
            add("%s%s.properties" % (name, suffix), "".join("%s = %s\n" % (k, escape(v)) for k, v in t[lang].items()))
    print("built", out, VERSION)


build("zimlet-classic", "jt_zbr_2fa")
build("zimlet-admin", "jt_zbr_2fa_admin")
