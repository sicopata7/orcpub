#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Imprime la cabecera ES de cada conjuro de un lote batch_sfi_XX.json.
Uso: python scripts/i18n/header_es.py logs/batch_sfi_01.json"""
import json, os, re, sys

ROOT = r"d:\Users\sicop\Documents\DMV Local\orcpub"
HEADERS = json.load(open(os.path.join(ROOT, "logs", "spell_headers.json"), encoding="utf-8"))

SCHOOLS = {"evocation": "Evocación", "conjuration": "Conjuración", "abjuration": "Abjuración",
           "transmutation": "Transmutación", "enchantment": "Encantamiento", "necromancy": "Nigromancia",
           "divination": "Adivinación", "illusion": "Ilusión"}

UNIT_ES = [("minutes", "minutos"), ("minute", "minuto"), ("hours", "horas"), ("hour", "hora"),
           ("days", "días"), ("day", "día"), ("actions", "acciones"), ("action", "acción"),
           ("feet", "pies"), ("foot", "pie"), ("miles", "millas"), ("mile", "milla")]


def en_units_to_es(s):
    s = s.strip().strip('"')
    low = s.lower()
    if low in ("instantaneous",):
        return "Instantáneo"
    if low in ("touch",):
        return "Toque"
    if low in ("self",):
        return "Lanzador"
    if low.startswith("self"):
        rest = s[4:].strip()
        m = re.match(r"\((\d+)-foot? ([a-z]+)\)", rest, re.I)
        if m:
            return "Lanzador (%s de %s pies)" % (m.group(2), m.group(1))
        return "Lanzador" + rest.replace("feet", "pies").replace("foot", "pie")
    if low in ("sight",):
        return "Vista"
    if low in ("unlimited",):
        return "Ilimitado"
    if low in ("special",):
        return "Especial"
    if low == "actions-1":
        return "1 acción"
    if low == "bonus-actions-1":
        return "1 acción adicional"
    if low == "reaction":
        return "1 reacción"
    if low == "conc-1-min":
        return "Concentración, hasta 1 minuto"
    if low == "conc-10-min":
        return "Concentración, hasta 10 minutos"
    out = s
    if low.startswith("concentration"):
        rest = s[len("Concentration"):].strip().lstrip(",").strip()
        out = "Concentración" + (", hasta " + rest if rest.lower().startswith(("up to", "until")) or rest else "")
        rest = re.sub(r"^up to |^until ", "", rest, flags=re.I)
        for en, es in UNIT_ES:
            rest = re.sub(r"\b%s\b" % en, es, rest, flags=re.I)
        out = "Concentración, hasta " + rest if rest else "Concentración"
        return out
    for en, es in UNIT_ES:
        out = re.sub(r"\b%s\b" % en, es, out, flags=re.I)
    out = out.replace("Until dispelled", "Hasta que sea disipado").replace("Until triggered", "Hasta que se active")
    out = out.replace("up to", "hasta")
    return out


def header_es(key):
    h = HEADERS.get(key)
    if not h:
        return ""
    lvl = h.get("level", "?")
    lvl_es = "truco" if lvl == "0" else "nivel " + lvl
    school = SCHOOLS.get(h.get("school", ""), h.get("school", "?"))
    ct = en_units_to_es(h.get("casting-time", ""))
    rg = en_units_to_es(h.get("range", ""))
    du = en_units_to_es(h.get("duration", ""))
    comp = h.get("components", {})
    letters = ", ".join(c for c, flag in (("V", comp.get("verbal")), ("S", comp.get("somatic")), ("M", comp.get("material"))) if flag == "true")
    return "%s %s · Tiempo de lanzamiento: %s · Alcance: %s · Componentes: %s · Duración: %s" % (
        school, lvl_es, ct, rg, letters or "—", du)


def main():
    batch = json.load(open(sys.argv[1], encoding="utf-8"))
    for e in batch:
        if e.get("section") != "spells":
            continue
        print("%s | %s | %s" % (e["key"], e["en_name"], header_es(e["key"])))


if __name__ == "__main__":
    main()
