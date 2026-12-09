#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Verifica que los conjuros traducidos se sirven limpios en el EDN estatico."""
import re, sys, urllib.request
ROOT = r"d:\Users\sicop\Documents\DMV Local\orcpub"
edn = urllib.request.urlopen("http://localhost:18892/i18n/translations_es.edn", timeout=30).read().decode("utf-8")

checks = [
    (r':acid-arrow \{:nombre "Flecha ácida de Melf"', "acid-arrow nombre"),
    (r"4d4 de daño por ácido", "acid-arrow texto limpio"),
    (r':prismatic-spray \{:nombre "Rociada prismática"', "prismatic-spray nombre"),
    (r':teleport \{:nombre "Teletransporte"', "teleport nombre"),
    (r':wrath', None),  # orcbrew, no en edn
]
for pat, name in checks:
    if name:
        print(("PASS " if re.search(pat, edn, re.S) else "FAIL ") + name)

# basura residual en las entradas tocadas
for key in ["acid-arrow", "prismatic-spray", "teleport", "confusion", "animate-dead", "sending"]:
    m = re.search(r':%s \{:nombre "[^"]*" :pagina \d+ :texto "((?:[^"\\]|\\.)*)"\}' % key, edn, re.S)
    if not m:
        print("FAIL no existe :%s" % key)
        continue
    txt = m.group(1).encode().decode("unicode_escape")
    bad = []
    if re.search(r"\b[0-9lI]{1,2}( +[0-9lI]{1,2}){3,}\b", txt): bad.append("num_prog")
    if re.search(r"[a-z]{1,2} [a-z]{2,}\b", txt) and re.search(r"\b(S ufrir|Muer tos|A lgunos|ti rar|s urge|Don de)\b", txt): bad.append("split")
    for w in ["you", "can", "the", "with", "creature", "spell", "cast", "damage", "turn"]:
        if re.search(r"\b%s\b" % w, txt, re.I): bad.append("en:" + w)
    print(("PASS " if not bad else "FAIL ") + key + (" | " + ",".join(bad) if bad else ""))
