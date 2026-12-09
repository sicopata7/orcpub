#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""FASE 1 - Divide logs/pending_translations.json en micro-lotes de conjuros,
dotes, rasgos y objetos (spells, feats, features, items/magic-items/equipment/
weapons/armor), excluyendo monsters. Prioriza en_text no vacio.

Escribe logs/batch_sfi_XX.json (<=25 entradas, registro pending completo con
spans) e imprime totales.

Uso: python scripts/i18n/slice_sfi_batches.py
"""
import json, os
from collections import Counter

ROOT = r"d:\Users\sicop\Documents\DMV Local\orcpub"
PEND = os.path.join(ROOT, "logs", "pending_translations.json")
OUTDIR = os.path.join(ROOT, "logs")
SIZE = 25

# secciones de conjuro/dote/objeto/rasgo (sin monsters)
SFI_SECTIONS = {"spells", "feats", "features", "magic-items", "equipment",
                "weapons", "armor", "items"}
# orden de prioridad de secciones para el procesamiento
SEC_PRIO = {"spells": 0, "feats": 1, "features": 2, "magic-items": 3,
            "equipment": 4, "weapons": 5, "armor": 6, "items": 7}


MAX_BYTES = 24000  # cada lote < 25 KB para poder leerse con read_file


def main():
    import glob
    for old in glob.glob(os.path.join(OUTDIR, "batch_sfi_*.json")):
        os.remove(old)
    data = json.load(open(PEND, encoding="utf-8"))
    sfi = [e for e in data if e.get("section") in SFI_SECTIONS]
    # en_text no vacio primero; luego por seccion y clave
    sfi.sort(key=lambda e: (0 if (e.get("en_text") or "").strip() else 1,
                            SEC_PRIO.get(e["section"], 9), e["target"], e["key"]))
    counts = Counter(e["section"] for e in sfi)
    with_text = sum(1 for e in sfi if (e.get("en_text") or "").strip())
    print("entradas SFI filtradas:", len(sfi), "(con en_text:", with_text,
          ", solo nombre:", len(sfi) - with_text, ")")
    print("por seccion:", dict(counts))

    # empaquetar por tamano y por conteo
    batches, cur, cur_bytes = [], [], 0
    for e in sfi:
        eb = len(json.dumps(e, ensure_ascii=False))
        if cur and (len(cur) >= SIZE or cur_bytes + eb > MAX_BYTES):
            batches.append(cur)
            cur, cur_bytes = [], 0
        cur.append(e)
        cur_bytes += eb
    if cur:
        batches.append(cur)
    print("lotes:", len(batches))
    for i, chunk in enumerate(batches):
        path = os.path.join(OUTDIR, "batch_sfi_%02d.json" % (i + 1))
        with open(path, "w", encoding="utf-8") as f:
            json.dump(chunk, f, ensure_ascii=False, indent=1)
        secs = Counter(e["section"] for e in chunk)
        print("  %s: %d entradas %d bytes %s" % (
            os.path.basename(path), len(chunk), os.path.getsize(path), dict(secs)))


if __name__ == "__main__":
    main()
