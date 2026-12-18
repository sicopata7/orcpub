#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""ETAPA 3 - Valida e inyecta las traducciones limpias.

1. Valida logs/clean_translations_es.json: ningun es_name/es_text puede tener
   palabras inglesas (lista del prompt) ni secuencias de tabla PDF.
2. Aplica los cambios en resources/public/i18n/translations_es.edn (solo
   contenido SRD) y homebrew/all-content-es.orcbrew, SOLO sobre los spans
   originales (las claves :key jamas se tocan). Las entradas nuevas del EDN se
   insertan al inicio de su seccion con :pagina 0.
3. Re-parsea ambos archivos con el parser EDN (y luego se valida con
   clojure.edn/read-string desde validate_edn.clj).

Uso: python scripts/i18n/apply_and_validate_es.py [--dry-run] [--clean RUTA_JSON]

Los spans se toman siempre de logs/pending_translations.json (auditoria mas
reciente) por id: las entradas ya aplicadas en rondas anteriores se omiten.
"""
import json, os, shutil, sys
from collections import Counter

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from edn_lite import parse, edn_quote
import dirty_detect as dd

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
CLEAN = os.path.join(ROOT, "logs", "clean_translations_es.json")
PEND = os.path.join(ROOT, "logs", "pending_translations.json")
TRANS = os.path.join(ROOT, "resources", "public", "i18n", "translations_es.edn")
ORC = os.path.join(ROOT, "homebrew", "all-content-es.orcbrew")
BACKUPS = os.path.join(ROOT, "backups")
REPORT = os.path.join(ROOT, "logs", "apply_report.json")


def read(p):
    with open(p, encoding="utf-8") as f:
        return f.read()


def write(p, s):
    with open(p, "w", encoding="utf-8") as f:
        f.write(s)


def main():
    dry = "--dry-run" in sys.argv
    clean_path = CLEAN
    if "--clean" in sys.argv:
        clean_path = sys.argv[sys.argv.index("--clean") + 1]
    clean = json.load(open(clean_path, encoding="utf-8"))
    pending = {}
    if os.path.exists(PEND):
        for p in json.load(open(PEND, encoding="utf-8")):
            pending[p["id"]] = p
    # quedarnos solo con entradas aun pendientes, con spans frescos
    fresh = []
    skipped = 0
    for c in clean:
        p = pending.get(c["id"])
        if p is None:
            skipped += 1
            continue
        c = dict(c)
        for k in ("target", "section", "key", "nombre_span", "texto_span", "path", "en_text"):
            if p.get(k) is not None or k in ("nombre_span", "texto_span"):
                c[k] = p.get(k)
        fresh.append(c)
    print("clean: %d entradas | aun pendientes: %d | ya aplicadas (omitidas): %d"
          % (len(clean), len(fresh), skipped))

    # 1) Validacion
    valid, invalid = [], []
    for c in fresh:
        ok1, p1 = dd.validate_clean(c.get("es_name") or "")
        ok2, p2 = dd.validate_clean(c.get("es_text") or "")
        if ok1 and ok2:
            valid.append(c)
        else:
            invalid.append((c["id"], p1 + p2))
    print("validadas OK: %d | rechazadas: %d" % (len(valid), len(invalid)))
    for cid, probs in invalid[:20]:
        print("  RECHAZADA", cid, probs[:6])

    # 2) Aplicar sobre spans
    trans_text = read(TRANS)
    orc_text = read(ORC)
    trans_repl = []  # (start, end, new_literal)
    orc_repl = []
    new_edn = []     # (section, key, es_name, es_text)
    applied = Counter()

    for c in valid:
        if c["target"] == "edn":
            ns, ts = c.get("nombre_span"), c.get("texto_span")
            if ns and c.get("es_name"):
                trans_repl.append((ns[0], ns[1], edn_quote(c["es_name"])))
                applied["edn_nombre"] += 1
            if ts and (c.get("es_text") or (c.get("es_text") == "" and not (c.get("en_text") or "").strip())):
                trans_repl.append((ts[0], ts[1], edn_quote(c.get("es_text") or "")))
                applied["edn_texto"] += 1
            if not ns and not ts and (c.get("es_name") or c.get("es_text")):
                new_edn.append((c["section"], c["key"], c["es_name"], c.get("es_text") or ""))
                applied["edn_nuevas"] += 1
        else:
            ns, ts = c.get("nombre_span"), c.get("texto_span")
            if ns and c.get("es_name"):
                orc_repl.append((ns[0], ns[1], edn_quote(c["es_name"])))
                applied["orcbrew_nombre"] += 1
            if ts and c.get("es_text"):
                orc_repl.append((ts[0], ts[1], edn_quote(c["es_text"])))
                applied["orcbrew_texto"] += 1

    def apply_repl(text, repl):
        for start, end, lit in sorted(repl, key=lambda r: -r[0]):
            text = text[:start] + lit + text[end:]
        return text

    trans_new = apply_repl(trans_text, trans_repl)

    # Insercion de entradas nuevas en su seccion del EDN
    inserts = {}
    for section, key, es_name, es_text in new_edn:
        inserts.setdefault(section, []).append(
            '    :%s {:nombre %s :pagina 0 :texto %s}\n' % (key, edn_quote(es_name or key), edn_quote(es_text)))
    for section, lines in inserts.items():
        anchor = "\n  :%s {\n" % section
        i = trans_new.find(anchor)
        if i < 0:
            print("  AVISO: no se encontro :%s { para insertar" % section)
            continue
        pos = i + len(anchor)
        trans_new = trans_new[:pos] + "".join(lines) + trans_new[pos:]

    orc_new = apply_repl(orc_text, orc_repl)

    # 3) Chequeo de sintaxis con el parser EDN propio
    parse(trans_new)
    parse(orc_new)
    print("parse EDN (python) OK tras aplicar")

    if not dry:
        os.makedirs(BACKUPS, exist_ok=True)
        for src, bak in [(TRANS, os.path.join(BACKUPS, "translations_es.edn.pre-clean.bak")),
                         (ORC, os.path.join(BACKUPS, "all-content-es.orcbrew.pre-clean.bak"))]:
            if not os.path.exists(bak):
                shutil.copy2(src, bak)
                print("backup:", bak)
        write(TRANS, trans_new)
        write(ORC, orc_new)
        print("escrito:", TRANS)
        print("escrito:", ORC)
    else:
        print("(dry-run: no se escribe nada)")

    report = {"applied": dict(applied), "invalid": [[c, p] for c, p in invalid],
              "total_valid": len(valid)}
    with open(REPORT, "w", encoding="utf-8") as f:
        json.dump(report, f, ensure_ascii=False, indent=1)
    print("reporte:", REPORT)


if __name__ == "__main__":
    main()
