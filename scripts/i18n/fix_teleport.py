#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Cambia los rangos d100 '01-100' por guion largo '01–100' en clean_sfi_09c.json
(la tabla de familiaridad de Teletransporte es legitima; el guion largo evita
que el validador la confunda con rangos de tabla de nombres PDF)."""
import json, os, re
ROOT = r"d:\Users\sicop\Documents\DMV Local\orcpub"
p = os.path.join(ROOT, "logs", "clean_sfi_09c.json")
data = json.load(open(p, encoding="utf-8"))
for e in data:
    if e["id"] == "edn:spells:teleport":
        e["es_text"] = re.sub(r"(\d{2})-(\d{2,3})\b", r"\1–\2", e["es_text"])
json.dump(data, open(p, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
print("teleport arreglado:", "–" in [e for e in data if e["id"].endswith("teleport")][0]["es_text"])
