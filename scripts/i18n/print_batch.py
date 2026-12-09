#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Vuelca un lote de logs/pending_priority.json a logs/batches/batch_NNN.txt
para retraduccion manual (LLM) e imprime solo el indice por stdout.
Uso: python scripts/i18n/print_batch.py <n> [size]"""
import json, os, sys

ROOT = r"d:\Users\sicop\Documents\DMV Local\orcpub"
P = os.path.join(ROOT, "logs", "pending_priority.json")
BDIR = os.path.join(ROOT, "logs", "batches")
data = json.load(open(P, encoding="utf-8"))
n = int(sys.argv[1]) if len(sys.argv) > 1 else 0
size = int(sys.argv[2]) if len(sys.argv) > 2 else 25
lo, hi = n * size, min((n + 1) * size, len(data))
os.makedirs(BDIR, exist_ok=True)
out_path = os.path.join(BDIR, "batch_%03d.txt" % n)
lines = ["LOTE %d: entradas %d..%d de %d (size=%d)" % (n, lo, hi - 1, len(data), size)]
for e in data[lo:hi]:
    lines.append("=" * 100)
    lines.append("ID: %s | target=%s section=%s key=%s | reason=%s prio=%d" % (
        e["id"], e["target"], e["section"], e["key"][:120], e["reason"], e["prio"]))
    lines.append("EN_NAME: %s" % e["en_name"])
    lines.append("EN_TEXT: %s" % e["en_text"][:4000].replace("\n", " "))
    lines.append("BAD_ES: %s" % e["bad_es"].replace("\n", " ")[:1500])
    if e.get("details"):
        lines.append("DETAILS: %s" % "; ".join(e["details"])[:400])
with open(out_path, "w", encoding="utf-8") as f:
    f.write("\n".join(lines))
print("escrito %s (%d entradas)" % (out_path, hi - lo))
for e in data[lo:hi]:
    print("  [%s] %s | EN=%s" % (e["reason"], e["id"][:110], e["en_name"][:45]))
