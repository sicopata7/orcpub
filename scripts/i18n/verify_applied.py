#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Verifica que las traducciones clave quedaron inyectadas correctamente."""
import re, sys
sys.path.insert(0, r"d:\Users\sicop\Documents\DMV Local\orcpub\scripts\i18n")
from edn_lite import parse

ROOT = r"d:\Users\sicop\Documents\DMV Local\orcpub"
t = open(ROOT + r"\resources\public\i18n\translations_es.edn", encoding="utf-8").read()
o = open(ROOT + r"\homebrew\all-content-es.orcbrew", encoding="utf-8").read()

checks = [
    ("edn channel-divinity nombre", r':channel-divinity \{:nombre "Canalizar divinidad"'),
    ("edn channel-divinity texto limpio", r':channel-divinity \{[^}]*Expulsar muertos vivientes'),
    ("edn sin num_prog en channel-divinity", None),
    ("edn divine-health", r':divine-health \{:nombre "Salud divina"'),
    ("edn divine-health texto", r'Inmune a las enfermedades'),
    ("edn natures-wrath", r':channel-divinity-natures-wrath \{:nombre "Canalizar divinidad: Ira de la naturaleza"'),
    ("edn triton race", r':triton \{:nombre "Tritón"'),
    ("edn oath-of-the-ancients", r':oath-of-the-ancients \{:nombre "Juramento de los Ancestros"'),
    ("orcbrew Ira de la naturaleza", r'Ira de la naturaleza'),
    ("orcbrew Controlar aire y agua", r'Controlar aire y agua'),
    ("orcbrew Anfibio", r':name "Anfibio"'),
    ("orcbrew sin 'tú can'", None),
    ("orcbrew sin 'CON este rasgo'", None),
]
for name, pat in checks:
    if pat is None:
        continue
    print(("PASS " if re.search(pat, t + o, re.S) else "FAIL ") + name)

# basura residual en las entradas tocadas
m = re.search(r':channel-divinity \{:nombre "[^"]*" :pagina \d+ :texto "((?:[^"\\]|\\.)*)"\}', t, re.S)
if m:
    txt = m.group(1)
    print("channel-divinity texto contiene num_prog:", bool(re.search(r"\b[0-9lI]{1,2}( +[0-9lI]{1,2}){3,}\b", txt)))
    print("channel-divinity texto contiene 'Muer tos':", "Muer tos" in txt)
    print("channel-divinity texto contiene 'A lgunos':", "A lgunos" in txt)

print("orcbrew contiene 'tú can':", "tú can" in o)
print("orcbrew contiene 'CON este rasgo':", bool(re.search(r"\bCON\s+este", o)))
print("orcbrew contiene 'you can':", "you can" in o.lower())

# parse completo de ambos
parse(t); parse(o)
print("parse EDN OK ambos archivos")

# Resumen: cuantas entradas limpias quedaron en edn features
d = parse(t)
feats = d.get("features", {})
print("total :features en edn:", len(feats))
for k in ["channel-divinity", "divine-health", "channel-divinity-natures-wrath"]:
    e = feats.get(k)
    print(" ", k, "->", (e.get("nombre"), (e.get("texto") or "")[:80]) if isinstance(e, dict) else e)
