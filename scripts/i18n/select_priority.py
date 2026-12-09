#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Selecciona y ordena las entradas pendientes por prioridad para la
retraduccion por lotes (ETAPA 2) y vuelca un printer de lotes.

Prioridad:
  P0: claves E2E (channel divinity, divine health, triton, genasi, nature's
      wrath, control air and water, oath of the ancients, paladin, cleric)
  P1: edn features/feats/subclasses/races/subraces/classes/backgrounds (todas)
  P2: orcbrew classes/subclasses/races/subraces/feats/backgrounds/selections/
      invocations/languages
  P3: edn spells + orcbrew spells
  P4: edn monsters / magic-items / equipment + orcbrew monsters

Escribe logs/pending_priority.json (ordenado) y imprime estadisticas.
Uso: python scripts/i18n/select_priority.py
"""
import json, os, re
from collections import Counter

ROOT = r"d:\Users\sicop\Documents\DMV Local\orcpub"
P = os.path.join(ROOT, "logs", "pending_translations.json")
OUT = os.path.join(ROOT, "logs", "pending_priority.json")

data = json.load(open(P, encoding="utf-8"))

P0_RE = re.compile(r"channel.?divinity|divine.?health|nature.?s.?wrath|control.?air|triton|genasi|"
                   r"oath.?of.?the.?ancients|paladin|cleric|ancients", re.I)

SECTION_P1 = {"features", "feats", "subclasses", "races", "subraces", "classes", "backgrounds"}
SECTION_P2 = {"classes", "subclasses", "races", "subraces", "feats", "backgrounds",
              "selections", "invocations", "languages"}
SECTION_P3 = {"spells"}


def prio(e):
    blob = (e["key"] + " " + e["en_name"] + " " + e["section"]).lower()
    if P0_RE.search(blob):
        return 0
    if e["target"] == "edn" and e["section"] in SECTION_P1:
        return 1
    if e["target"] == "orcbrew" and e["section"] in SECTION_P2:
        return 2
    if e["section"] in SECTION_P3:
        return 3
    return 4


def sev(e):
    order = {"pdf_garbage": 0, "spanglish": 1, "untranslated_srd": 2, "untranslated_other": 3}
    return order.get(e["reason"], 9)


data.sort(key=lambda e: (prio(e), sev(e), e["target"], e["section"], e["key"]))
for i, e in enumerate(data):
    e["prio"] = prio(e)
    e["batch_index"] = i

with open(OUT, "w", encoding="utf-8") as f:
    json.dump(data, f, ensure_ascii=False, indent=1)

pc = Counter(e["prio"] for e in data)
print("total", len(data), "por prioridad:", dict(sorted(pc.items())))
for p in sorted(pc):
    secs = Counter("%s/%s" % (e["target"], e["section"]) for e in data if e["prio"] == p)
    print("P%d (%d): %s" % (p, pc[p], dict(secs.most_common(12))))
