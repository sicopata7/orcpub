#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Mezcla logs/batches/clean_*.json en logs/clean_translations_es.json,
cruzando con logs/pending_priority.json para adjuntar spans (posiciones en el
archivo original) necesarios para la inyeccion por apply_and_validate_es.py.

Uso: python scripts/i18n/merge_clean.py
"""
import glob, json, os

ROOT = r"d:\Users\sicop\Documents\DMV Local\orcpub"
BDIR = os.path.join(ROOT, "logs", "batches")
PEND = os.path.join(ROOT, "logs", "pending_priority.json")
OUT = os.path.join(ROOT, "logs", "clean_translations_es.json")

pending = {e["id"]: e for e in json.load(open(PEND, encoding="utf-8"))}
out = []
seen = set()
for f in sorted(glob.glob(os.path.join(BDIR, "clean_*.json"))):
    for c in json.load(open(f, encoding="utf-8")):
        cid = c["id"]
        if cid in seen:
            continue
        seen.add(cid)
        p = pending.get(cid, {})
        rec = {
            "id": cid, "target": p.get("target", "edn"),
            "section": p.get("section", ""), "key": p.get("key", ""),
            "en_name": p.get("en_name", ""), "reason": p.get("reason", ""),
            "es_name": c.get("es_name", ""), "es_text": c.get("es_text", ""),
            "nombre_span": p.get("nombre_span"), "texto_span": p.get("texto_span"),
            "path": p.get("path"),
        }
        out.append(rec)

with open(OUT, "w", encoding="utf-8") as f:
    json.dump(out, f, ensure_ascii=False, indent=1)
print("entradas limpias:", len(out), "->", OUT)
print("por target:", {})
from collections import Counter
print(Counter(r["target"] for r in out))
print("sin span (entradas nuevas a insertar):",
      sum(1 for r in out if r["target"] == "edn" and not r["texto_span"]))
