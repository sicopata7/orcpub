#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Extrae metadatos de conjuros desde spells.cljc a logs/spell_headers.json.

Salida por conjuro (clave kebab del :name EN):
  {en_name, level, school, casting_time, range, components, duration, ritual?}
Uso: python scripts/i18n/spell_headers.py
"""
import json, os, re, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from edn_lite import parse_all, _unescape

ROOT = r"d:\Users\sicop\Documents\DMV Local\orcpub"
SPELLS = os.path.join(ROOT, "src", "cljc", "orcpub", "dnd", "e5", "spells.cljc")
OUT = os.path.join(ROOT, "logs", "spell_headers.json")

NAME_RE = re.compile(r':name\s+"((?:[^"\\]|\\.)*)"')


def name_to_kw(name):
    s = name.lower().replace("'", "")
    s = re.sub(r"\W", "-", s, flags=re.UNICODE)
    return re.sub(r"-+", "-", s).strip("-") or "unnamed"


def field(txt, key, start):
    pat = r":%s\s+(\"[^\"]*\"|\{[^{}]*\}|[^\s,}\]]+)" % re.escape(key)
    m = re.search(pat, txt[start:start + 900])
    return m.group(1) if m else None


def main():
    txt = open(SPELLS, encoding="utf-8").read()
    names = list(NAME_RE.finditer(txt))
    out = {}
    for i, m in enumerate(names):
        nm = _unescape(m.group(1))
        end = names[i + 1].start() if i + 1 < len(names) else len(txt)
        seg = txt[m.end():end]
        # cortar en la siguiente entrada de lista para no contaminar
        rec = {"en_name": nm}
        for k in ("level", "school", "casting-time", "range", "duration"):
            v = field(seg, k, 0)
            if v is not None:
                rec[k] = v.strip('"')
        cm = re.search(r':components\s+\{([^{}]*)\}', seg)
        comp = {}
        if cm:
            for mm in re.finditer(r':(\w+)\s+(true|false|"[^"]*")', cm.group(1)):
                comp[mm.group(1)] = mm.group(2).strip('"')
        rec["components"] = comp
        rec["ritual"] = ":ritual true" in seg[:400] or "ritual" in (rec.get("duration", ""))
        out[name_to_kw(nm)] = rec
    with open(OUT, "w", encoding="utf-8") as f:
        json.dump(out, f, ensure_ascii=False, indent=1)
    print("conjuros indexados:", len(out), "->", OUT)
    # ejemplo
    for k in ["acid-arrow", "animal-friendship", "awaken"]:
        print(k, out.get(k))


if __name__ == "__main__":
    main()
