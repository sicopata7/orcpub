#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Acumula logs/clean_sfi_*.json (y clean_*.json) en logs/clean_translations_es.json
con spans frescos tomados de logs/pending_translations.json por id.

Uso: python scripts/i18n/merge_sfi.py
"""
import glob, json, os

ROOT = r"d:\Users\sicop\Documents\DMV Local\orcpub"
LOGS = os.path.join(ROOT, "logs")
PEND = os.path.join(LOGS, "pending_translations.json")
OUT = os.path.join(LOGS, "clean_translations_es.json")

pending = {e["id"]: e for e in json.load(open(PEND, encoding="utf-8"))}
out, seen = [], set()

# primero el clean existente (rondas anteriores), luego los lotes nuevos
files = sorted(glob.glob(os.path.join(LOGS, "clean_*.json"))) + \
        sorted(glob.glob(os.path.join(LOGS, "clean_sfi_*.json")))
for f in files:
    if os.path.basename(f) == "clean_translations_es.json":
        continue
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
print("clean_translations_es.json acumulado:", len(out), "entradas ->", OUT)
