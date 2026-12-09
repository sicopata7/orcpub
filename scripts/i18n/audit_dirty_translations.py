#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""ETAPA 1 - Audita traducciones ES corruptas y exporta logs/pending_translations.json.

Inspecciona:
  - resources/public/i18n/translations_es.edn (secciones de contenido)
  - rasgos/dotes del SRD en src/cljc/orcpub/dnd/e5/ (classes, options,
    template, templates/*, spells, monsters, magic_items)
  - homebrew/all-content-es.orcbrew comparado con el original EN
    backups/all-content-en-backup.orcbrew (emparejado por ruta estructural)

Detecta: pdf_garbage (tablas/OCR: "1 2 3 4 5", "26-34 ... 97-00",
"Muer tos", encabezados de tabla), spanglish (palabras funcionales inglesas
mezcladas) y untranslated_srd (rasgos SRD 100% ingles o sin entrada).

NUNCA modifica claves :key ni datos persistidos: solo lee y escribe logs/.

Uso: python scripts/i18n/audit_dirty_translations.py
"""
import json
import os
import re
import sys
import glob
from collections import Counter

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from edn_lite import parse_tree, Keyword, _unescape
import dirty_detect as dd

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
TRANS = os.path.join(ROOT, "resources", "public", "i18n", "translations_es.edn")
ORC_ES = os.path.join(ROOT, "homebrew", "all-content-es.orcbrew")
ORC_EN = os.path.join(ROOT, "backups", "all-content-en-backup.orcbrew")
E5 = os.path.join(ROOT, "src", "cljc", "orcpub", "dnd", "e5")
OUT = os.path.join(ROOT, "logs", "pending_translations.json")
SUMMARY = os.path.join(ROOT, "logs", "audit_dirty_summary.json")

# Secciones de contenido del EDN cuyas entradas tienen {:nombre :pagina :texto}
CONTENT_SECTIONS = ["features", "spells", "races", "subraces", "classes",
                    "subclasses", "feats", "backgrounds", "monsters",
                    "magic-items", "equipment", "weapons", "armor", "by-name"]

# Fuentes SRD de rasgos/dotes (cljc) para el indice EN y para untranslated_srd
SRD_FEATURE_SOURCES = ["classes.cljc", "options.cljc", "template.cljc"]
EN_TEXT_SOURCES = SRD_FEATURE_SOURCES + ["spells.cljc", "monsters.cljc", "magic_items.cljc"]

NAME_RE = re.compile(r':name\s+"((?:[^"\\]|\\.)*)"')
DESC_RE = re.compile(r':(?:description|summary)\s+"((?:[^"\\]|\\.)*)"')
WORD_RE = re.compile(r"[A-Za-zÁÉÍÓÚÑáéíóúñ]+")


def name_to_kw(name):
    s = name.lower().replace("'", "")
    s = re.sub(r"\W", "-", s, flags=re.UNICODE)
    s = re.sub(r"-+", "-", s).strip("-")
    return s or "unnamed"


def read(p):
    with open(p, encoding="utf-8") as f:
        return f.read()


def load_en_index():
    """Indice EN: kw -> (en_name, en_text) y lower -> (en_name, en_text).
    Extrae pares :name ... :description/:summary de los .cljc del SRD."""
    en_kw, en_lower, srd_names = {}, {}, set()
    for fn in EN_TEXT_SOURCES:
        paths = [os.path.join(E5, fn)]
        if fn == "template.cljc":
            paths += sorted(glob.glob(os.path.join(E5, "templates", "*.cljc")))
        for p in paths:
            if not os.path.exists(p):
                continue
            txt = read(p)
            names = list(NAME_RE.finditer(txt))
            for i, m in enumerate(names):
                nm = _unescape(m.group(1))
                end = names[i + 1].start() if i + 1 < len(names) else min(m.end() + 8000, len(txt))
                dm = DESC_RE.search(txt, m.end(), end)
                desc = _unescape(dm.group(1)) if dm else ""
                en_kw.setdefault(name_to_kw(nm), (nm, desc))
                en_lower.setdefault(nm.lower(), (nm, desc))
                if os.path.basename(p) in SRD_FEATURE_SOURCES or "templates" in p:
                    srd_names.add(name_to_kw(nm))
    return en_kw, en_lower, srd_names


def build_corpus(extra_texts):
    """Frecuencias de palabras normalizadas (sin acentos, minusculas) >=3."""
    c = Counter()
    for t in extra_texts:
        for w in WORD_RE.findall(t):
            nw = dd._norm_word(w)
            if len(nw) >= 3:
                c[nw] += 1
    return c


def collect_strings(node, out):
    if node.kind == "str":
        out.append(node.value)
    for ch in node.children:
        collect_strings(ch, out)
    for k, v in node.pairs:
        collect_strings(k, out)
        collect_strings(v, out)


def classify_pair(nombre, texto, corpus):
    """Clasifica nombre+texto; devuelve (primary, reasons, details)."""
    r1, rs1, d1 = dd.classify(nombre, corpus)
    r2, rs2, d2 = dd.classify(texto, corpus)
    reasons = []
    for r in (rs1 + rs2):
        if r not in reasons:
            reasons.append(r)
    details = d1 + d2
    order = ["pdf_garbage", "spanglish", "untranslated_srd", "untranslated_other"]
    primary = next((r for r in order if r in reasons), None)
    return primary, reasons, details


def scan_translations(tree, corpus, en_kw, en_lower, srd_names, byname_en):
    """Recorre el arbol del EDN y devuelve entradas pendientes (target edn)."""
    pending = []
    have = {}  # kw -> True para features/feats presentes
    for k, v in tree.pairs:
        section = str(k.value)
        if section not in CONTENT_SECTIONS or v.kind != "map":
            continue
        for ek, ev in v.pairs:
            key = str(ek.value)
            if section in ("features", "feats"):
                have[key] = True
            if ev.kind == "map":
                fields = {str(kk.value): vv for kk, vv in ev.pairs}
                nombre_n = fields.get("nombre")
                texto_n = fields.get("texto")
                nombre = nombre_n.value if nombre_n and nombre_n.kind == "str" else ""
                texto = texto_n.value if texto_n and texto_n.kind == "str" else ""
                bad_es = (nombre + "\n" + texto).strip()[:1500]
                prim, reasons, details = classify_pair(nombre, texto, corpus)
                if prim:
                    en = en_kw.get(key) or en_lower.get(nombre.lower()) or en_lower.get(key)
                    en_name = en[0] if en else (nombre or key)
                    en_text = (en[1] if en else "")[:6000]
                    pending.append({
                        "id": "edn:%s:%s" % (section, key), "target": "edn",
                        "section": section, "key": key,
                        "en_name": en_name, "en_text": en_text,
                        "bad_es": bad_es, "reason": prim, "reasons": reasons,
                        "details": details[:10],
                        "nombre_span": [nombre_n.start, nombre_n.end] if nombre_n else None,
                        "texto_span": [texto_n.start, texto_n.end] if texto_n else None,
                    })
            elif ev.kind == "str":
                val = ev.value
                prim, reasons, details = dd.classify(val, corpus)
                if prim:
                    en = en_lower.get(key)
                    pending.append({
                        "id": "edn:%s:%s" % (section, key), "target": "edn",
                        "section": section, "key": key,
                        "en_name": en[0] if en else key, "en_text": (en[1] if en else "")[:6000],
                        "bad_es": val[:1500], "reason": prim, "reasons": reasons,
                        "details": details[:10], "nombre_span": None,
                        "texto_span": [ev.start, ev.end],
                    })
            if section == "by-name" and ev.kind == "str":
                byname_en.add(ek.value.lower() if ek.kind == "str" else str(ek.value))
    # Rasgos SRD sin entrada en :features/:feats/:by-name
    for kw, (nm, desc) in sorted(en_kw.items()):
        if kw not in srd_names or kw in have or nm.lower() in byname_en:
            continue
        pending.append({
            "id": "edn:features:%s" % kw, "target": "edn", "section": "features",
            "key": kw, "en_name": nm, "en_text": desc[:6000], "bad_es": "",
            "reason": "untranslated_srd", "reasons": ["untranslated_srd"],
            "details": ["missing entry in translations_es.edn"],
            "nombre_span": None, "texto_span": None,
        })
    return pending, have


def collect_named(es, en, path, out):
    """Recorre en paralelo los arboles ES/EN y recoge los mapas con :name."""
    if es.kind == "map":
        en_map = {}
        if en and en.kind == "map":
            en_map = {str(k.value): v for k, v in en.pairs}
        fields = {str(k.value): v for k, v in es.pairs}
        if "name" in fields and fields["name"].kind == "str":
            out.append((path, es, en))
        for k, v in es.pairs:
            collect_named(v, en_map.get(str(k.value)), path + (str(k.value),), out)
    elif es.kind in ("vec", "list"):
        for i, c in enumerate(es.children):
            ec = en.children[i] if en and i < len(en.children) else None
            collect_named(c, ec, path + (i,), out)


def scan_orcbrew(es_text, en_text, corpus, srd_names):
    """Compara all-content-es.orcbrew con el EN por ruta; devuelve pendientes."""
    es_tree = parse_tree(es_text)
    en_tree = parse_tree(en_text)
    named = []
    collect_named(es_tree, en_tree, (), named)
    pending = []
    for path, es_map, en_map in named:
        es_fields = {str(k.value): v for k, v in es_map.pairs}
        name_n = es_fields.get("name")
        desc_n = es_fields.get("description") or es_fields.get("summary")
        es_name = name_n.value if name_n else ""
        es_desc = desc_n.value if desc_n and desc_n.kind == "str" else ""
        en_fields = {}
        if en_map and en_map.kind == "map":
            en_fields = {str(k.value): v for k, v in en_map.pairs}
        en_name_n = en_fields.get("name")
        en_desc_n = en_fields.get("description") or en_fields.get("summary")
        en_name = en_name_n.value if en_name_n and en_name_n.kind == "str" else es_name
        en_desc = en_desc_n.value if en_desc_n and en_desc_n.kind == "str" else ""
        prim_n, rs_n, det_n = dd.classify(es_name, corpus)
        prim_d, rs_d, det_d = dd.classify(es_desc, corpus)
        reasons = []
        for r in rs_n + rs_d:
            if r not in reasons:
                reasons.append(r)
        if not reasons and es_name and es_name == en_name and dd.is_english_text(es_name) \
                and es_desc and not dd.is_english_text(es_desc):
            reasons.append("spanglish")
            det_n.append("untranslated_name")
        if not reasons and dd.is_english_text(es_name + " " + es_desc):
            reasons.append("untranslated_srd" if name_to_kw(en_name) in srd_names
                           else "untranslated_other")
            det_n.append("fully_english")
        if not reasons:
            continue
        order = ["pdf_garbage", "spanglish", "untranslated_srd", "untranslated_other"]
        primary = next((r for r in order if r in reasons), None)
        ns = next((p for p in path if "orcpub.dnd.e5/" in p), "")
        section = ns.split("orcpub.dnd.e5/")[-1] if ns else "?"
        key = "|".join(str(p) for p in path)
        pending.append({
            "id": "orcbrew:" + key, "target": "orcbrew", "section": section,
            "key": key, "path": [str(p) for p in path],
            "en_name": en_name, "en_text": en_desc[:6000],
            "bad_es": (es_name + "\n" + es_desc).strip()[:1500],
            "reason": primary, "reasons": reasons, "details": (det_n + det_d)[:10],
            "nombre_span": [name_n.start, name_n.end] if name_n else None,
            "texto_span": [desc_n.start, desc_n.end] if desc_n and desc_n.kind == "str" else None,
        })
    return pending


def main():
    trans_text = read(TRANS)
    trans_tree = parse_tree(trans_text)
    orc_es_text = read(ORC_ES)
    orc_en_text = read(ORC_EN) if os.path.exists(ORC_EN) else None

    en_kw, en_lower, srd_names = load_en_index()

    # Corpus de palabras ES conocidas (para detectar palabras partidas)
    strings = []
    collect_strings(trans_tree, strings)
    es_tree_orc = parse_tree(orc_es_text)
    collect_strings(es_tree_orc, strings)
    for jf in ["alias_srd_phb_es.json", "glosario_dnd5e_es.json", "nombres_extra_es.json"]:
        p = os.path.join(ROOT, "scripts", "i18n", jf)
        if os.path.exists(p):
            try:
                strings.append(read(p))
            except Exception:
                pass
    corpus = build_corpus(strings)

    byname_en = set()
    pend_edn, have = scan_translations(trans_tree, corpus, en_kw, en_lower,
                                       srd_names, byname_en)
    pend_orc = scan_orcbrew(orc_es_text, orc_en_text, corpus, srd_names) \
        if orc_en_text else []

    pending = pend_edn + pend_orc
    counts = Counter(e["reason"] for e in pending)
    by_target = Counter(e["target"] for e in pending)
    by_section = Counter("%s/%s" % (e["target"], e["section"]) for e in pending)

    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w", encoding="utf-8") as f:
        json.dump(pending, f, ensure_ascii=False, indent=1)
    summary = {
        "total": len(pending),
        "by_reason": dict(counts),
        "by_target": dict(by_target),
        "by_target_section": dict(by_section),
        "srd_names_indexed": len(srd_names),
        "en_index_size": len(en_kw),
    }
    with open(SUMMARY, "w", encoding="utf-8") as f:
        json.dump(summary, f, ensure_ascii=False, indent=1)

    print("== AUDIT DIRTY TRANSLATIONS ==")
    print("total pendientes: %d  -> %s" % (len(pending), OUT))
    print("por categoria: pdf_garbage=%d spanglish=%d untranslated_srd=%d untranslated_other=%d"
          % (counts.get("pdf_garbage", 0), counts.get("spanglish", 0),
             counts.get("untranslated_srd", 0), counts.get("untranslated_other", 0)))
    print("por target: %s" % dict(by_target))
    print("top secciones:")
    for s, n in by_section.most_common(25):
        print("  %-40s %d" % (s, n))
    print("\nEjemplos:")
    for e in pending[:15]:
        print("  [%s] %s | %s | EN=%s" % (e["reason"], e["id"], e["bad_es"][:80].replace("\n", " "), e["en_name"][:40]))


if __name__ == "__main__":
    main()
