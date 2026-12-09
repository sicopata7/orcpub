#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Vuelca solo entradas target=orcbrew de los lotes sfi indicados a un txt compacto.
Uso: python scripts/i18n/dump_orcbrew_sfi.py logs/batch_sfi_31.json ..."""
import json, os, sys
for f in sys.argv[1:]:
    data = json.load(open(f, encoding="utf-8"))
    for e in data:
        if e.get("target") != "orcbrew":
            continue
        print("=" * 100)
        print("ID: %s | section=%s | reason=%s" % (e["id"], e["section"], e["reason"]))
        print("EN_NAME: %s" % e["en_name"])
        print("EN_TEXT: %s" % e["en_text"][:2500].replace("\n", " "))
        print("BAD_ES: %s" % e["bad_es"][:600].replace("\n", " "))
