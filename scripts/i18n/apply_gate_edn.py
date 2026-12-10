#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Aplica las entradas EDN de logs/clean_gate_*.json localizando cada bloque
`:key {:nombre ... :texto ...}` en translations_es.edn por regex de bloque
(string-aware) y reemplazando solo esos literales. Sin tocar :key.
Uso: python scripts/i18n/apply_gate_edn.py [--dry-run]"""
import glob, json, os, re, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from edn_lite import parse, edn_quote
import dirty_detect as dd

ROOT = r"d:\Users\sicop\Documents\DMV Local\orcpub"
TRANS = os.path.join(ROOT, "resources/public/i18n/translations_es.edn")

STR_RE = re.compile(r'"(?:[^"\\]|\\.)*"')


def find_block(text, key):
    """Devuelve (start_bloque, end_bloque, nombre_span, texto_span) para `:key {`."""
    m = re.search(r'\n    :%s \{' % re.escape(key), text)
    if not m:
        return None
    start = m.end() - 1  # posicion del '{'
    depth = 0
    i = start
    nombre_span = texto_span = None
    while i < len(text):
        c = text[i]
        if c == '"':
            sm = STR_RE.match(text, i)
            i = sm.end()
            continue
        if c == "{":
            depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0:
                end = i + 1
                break
        i += 1
    else:
        return None
    block = text[start:end]
    nm = re.search(r':nombre\s+("(?:[^"\\]|\\.)*")', block)
    tx = re.search(r':texto\s+("(?:[^"\\]|\\.)*")', block)
    if nm:
        nombre_span = [start + nm.start(1), start + nm.end(1)]
    if tx:
        texto_span = [start + tx.start(1), start + tx.end(1)]
    return (start, end, nombre_span, texto_span)


def main():
    dry = "--dry-run" in sys.argv
    text = open(TRANS, encoding="utf-8").read()
    repl = []
    applied = skipped = 0
    for f in sorted(glob.glob(os.path.join(ROOT, "logs", "clean_gate_*.json"))):
        for c in json.load(open(f, encoding="utf-8")):
            if c.get("target", "edn") != "edn" or c["id"].startswith("orcbrew:"):
                continue
            key = c.get("key") or c["id"].split(":", 2)[2]
            ok1, p1 = dd.validate_clean(c.get("es_name") or "")
            ok2, p2 = dd.validate_clean(c.get("es_text") or "")
            if not (ok1 and ok2):
                print("RECHAZADA", c["id"], p1 + p2)
                skipped += 1
                continue
            blk = find_block(text, key)
            if not blk:
                print("NO ENCONTRADO :%s" % key)
                skipped += 1
                continue
            _, _, ns, ts = blk
            if ns and c.get("es_name"):
                repl.append((ns[0], ns[1], edn_quote(c["es_name"])))
            if ts and c.get("es_text"):
                repl.append((ts[0], ts[1], edn_quote(c["es_text"])))
            applied += 1
    for start, end, lit in sorted(repl, key=lambda r: -r[0]):
        text = text[:start] + lit + text[end:]
    parse(text)
    print("parse OK | aplicadas:", applied, "| omitidas:", skipped)
    if not dry:
        open(TRANS, "w", encoding="utf-8").write(text)
        print("escrito", TRANS)
    else:
        print("(dry-run)")


if __name__ == "__main__":
    main()
