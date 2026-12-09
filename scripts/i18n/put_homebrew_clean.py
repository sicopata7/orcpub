#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""PUT /api/homebrew con el all-content-es.orcbrew limpio (como DM), para que
shared-custom quede solo con el diff real respecto al global-content ya
recargado (limpia los overrides obsoletos con spanglish).

Uso: python scripts/i18n/put_homebrew_clean.py
"""
import json, os, subprocess, sys, urllib.request
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from edn_lite import parse

ROOT = r"d:\Users\sicop\Documents\DMV Local\orcpub"
ORC = os.path.join(ROOT, "homebrew", "all-content-es.orcbrew")


def to_jsonable(v):
    if isinstance(v, dict):
        return {to_jsonable(k): to_jsonable(x) for k, x in v.items()}
    if isinstance(v, (list, tuple)):
        return [to_jsonable(x) for x in v]
    if isinstance(v, (set,)):
        return [to_jsonable(x) for x in v]
    if isinstance(v, str) and v.startswith(":"):
        return v[1:]  # keyword -> "ns/name" (el server rekey-to-global lo restaura)
    return v


val, _ = parse(open(ORC, encoding="utf-8").read())
data = to_jsonable(val)
body = json.dumps(data, ensure_ascii=False).encode("utf-8")
print("body bytes:", len(body))

tok = subprocess.run([sys.executable, os.path.join(ROOT, "scripts", "mint_token.py"),
                      "sicopata7", "DM", "5"], capture_output=True, text=True).stdout.strip()
req = urllib.request.Request(
    "http://localhost:18892/api/homebrew", data=body, method="PUT",
    headers={"Authorization": "Bearer " + tok, "Content-Type": "application/json"})
try:
    with urllib.request.urlopen(req, timeout=180) as r:
        resp = r.read().decode("utf-8", "replace")
        print("PUT status", r.status, "resp size:", len(resp))
        for kw in ["fuerzas primordiales", "Naturaleza's Ira", "Controlar aire y agua"]:
            print("  resp contiene", repr(kw), ":", kw in resp)
except urllib.error.HTTPError as e:
    print("HTTP", e.code, e.read().decode("utf-8", "replace")[:800])
