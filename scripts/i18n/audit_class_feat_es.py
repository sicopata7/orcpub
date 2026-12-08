#!/usr/bin/env python3
"""Audita rasgos de clase/subclase/raza y dotes que siguen sin traduccion ES.

Extrae los :name de :traits de classes.cljc (SRD), template.cljc y
templates/ua_feats.cljc, calcula su key kebab (misma regla que
common/name-to-kw) y comprueba si translations_es.edn tiene entrada en
:features / :feats / :by-name. Escribe logs/audit_class_feat_es.json.

Uso: python scripts/i18n/audit_class_feat_es.py
"""
import json, re, os

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SRC = os.path.join(ROOT, "src", "cljc", "orcpub", "dnd", "e5")
TRANS = os.path.join(ROOT, "resources", "public", "i18n", "translations_es.edn")
OUT = os.path.join(ROOT, "logs", "audit_class_feat_es.json")


def name_to_kw(name):
    s = name.lower().replace("'", "")
    s = re.sub(r"\W", "-", s)
    s = re.sub(r"-+", "-", s).strip("-")
    return s or "unnamed"


def extract_names(path, label):
    txt = open(path, encoding="utf-8").read()
    out = []
    for m in re.finditer(r":traits\s*\[\s*\{(.*?)\}\s*\]", txt, re.S):
        block = m.group(1)
        nm = re.search(r':name\s+"((?:[^"\\]|\\.)*)"', block)
        if nm:
            out.append((label, nm.group(1).encode().decode("unicode_escape")))
    for m in re.finditer(r'\{:name\s+"((?:[^"\\]|\\.)*)"\s+:level', txt):
        out.append((label, m.group(1).encode().decode("unicode_escape")))
    return out


def section(trans, name, end_names):
    """Devuelve el segmento de la categoria `name` hasta el siguiente bloque
    top-level (cualquiera de end_names) o EOF."""
    i = trans.find(":" + name + " {")
    if i < 0:
        return ""
    ends = [trans.find(":" + e + " {", i + 1) for e in end_names]
    ends = [e for e in ends if e > i]
    j = min(ends) if ends else len(trans)
    return trans[i:j]


def main():
    trans = open(TRANS, encoding="utf-8").read()
    cats = ["abilities", "alignments", "armor", "backgrounds", "by-name", "classes",
            "conditions", "damage", "equipment", "feats", "features", "magic-items",
            "mechanics", "monsters", "races", "schools", "sizes", "skills", "spells",
            "subclasses", "subraces", "ui", "weapons"]
    features_seg = section(trans, "features", cats)
    feats_seg = section(trans, "feats", cats)
    byname_seg = section(trans, "by-name", cats)

    sources = [
        (os.path.join(SRC, "classes.cljc"), "classes.cljc"),
        (os.path.join(SRC, "template.cljc"), "template.cljc"),
        (os.path.join(SRC, "templates", "ua_feats.cljc"), "ua_feats.cljc"),
        (os.path.join(SRC, "templates", "ua_base.cljc"), "ua_base.cljc"),
    ]
    items, missing = [], []
    seen = set()
    for path, label in sources:
        if not os.path.exists(path):
            continue
        for src, name in extract_names(path, label):
            if not name or name.startswith("[Unnamed"):
                continue
            k = name_to_kw(name)
            if (label, k) in seen:
                continue
            seen.add((label, k))
            has_feat = (":" + k + " {") in features_seg
            has_feats = (":" + k + " {") in feats_seg
            has_byname = ('"' + name.lower() + '"') in byname_seg
            ok = has_feat or has_feats or has_byname
            items.append({"fuente": src, "nombre_en": name, "key": k,
                          "features": has_feat, "feats": has_feats,
                          "by-name": has_byname, "ok": ok})
            if not ok:
                missing.append(items[-1])
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w", encoding="utf-8") as f:
        json.dump({"total": len(items), "missing": len(missing), "items": items},
                  f, ensure_ascii=False, indent=1)
    print("TOTAL", len(items), "MISSING", len(missing), "->", OUT)
    for m in missing[:60]:
        print("  MISSING", m["fuente"], m["nombre_en"], "->", m["key"])


if __name__ == "__main__":
    main()
