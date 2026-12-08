#!/usr/bin/env python3
"""Rellena translations_es.edn con traducciones ES oficiales para los rasgos de
clase/subclase/raza y dotes que audit_class_feat_es.py marca como missing.

Fuentes (solo capa de visualizacion, contenido SRD oficial):
  - nombre ES: scripts/i18n/alias_srd_phb_es.json (features/feats) y la
    seccion :by-name ya existente en translations_es.edn; fallback: nombre EN.
  - texto ES: logs/cache_5etools_es/ (class/*.json classFeature+subclassFeature,
    feats.json, races.json) — entries en espanol.

Los rasgos sin texto en esas fuentes (UA/homebrew no-SRD) se omiten y la UI
hace fallback al ingles: translations_es.edn sigue limpio de no-SRD.

Uso: python scripts/i18n/fill_missing_features_es.py [--dry-run]
"""
import json, os, re, sys, glob

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
AUDIT = os.path.join(ROOT, "logs", "audit_class_feat_es.json")
ALIAS = os.path.join(ROOT, "scripts", "i18n", "alias_srd_phb_es.json")
CACHE = os.path.join(ROOT, "logs", "cache_5etools_es")
TRANS = os.path.join(ROOT, "resources", "public", "i18n", "translations_es.edn")


def norm(s):
    s = s.upper()
    for a, b in (("Á", "A"), ("À", "A"), ("Â", "A"), ("Ä", "A"), ("É", "E"), ("È", "E"),
                 ("Ê", "E"), ("Ë", "E"), ("Í", "I"), ("Ì", "I"), ("Î", "I"), ("Ï", "I"),
                 ("Ó", "O"), ("Ò", "O"), ("Ô", "O"), ("Ö", "O"), ("Ú", "U"), ("Ù", "U"),
                 ("Û", "U"), ("Ü", "U"), ("Ñ", "N")):
        s = s.replace(a, b)
    s = re.sub(r"[^A-Z0-9 ]", " ", s)
    return re.sub(r"\s+", " ", s).strip()


def clean_entries(entries):
    parts = []
    for e in entries or []:
        if isinstance(e, str):
            parts.append(e)
        elif isinstance(e, dict):
            parts.extend(x for x in e.get("entries", []) if isinstance(x, str))
    txt = "\n".join(parts)
    txt = re.sub(r"\{@(\w+)\s+([^}]*)\}", r"\2", txt)
    txt = re.sub(r"\{@[a-z]+\s*\}", "", txt)
    txt = re.sub(r"\{@(\w+)\}", "", txt)
    return txt.strip()


def walk_named(entries):
    """Yield (name, entries) for every named block nested at any depth."""
    for e in entries or []:
        if isinstance(e, dict):
            if e.get("name") and (e.get("entries") or e.get("entry")):
                yield e["name"], e.get("entries") or [e.get("entry")]
            yield from walk_named(e.get("entries"))
            yield from walk_named(e.get("items"))
            for sub in ("traits", "features", "actions", "reaction", "bonusAction"):
                yield from walk_named(e.get(sub) or [])


def edn_str(s):
    return '"' + s.replace("\\", "\\\\").replace('"', '\\"').replace("\n", "\\n").replace("\r", "") + '"'


def add_entry(idx, name, entries, page):
    if not name:
        return
    k = norm(name)
    txt = clean_entries(entries)
    if k and txt and k not in idx:
        idx[k] = (txt, page or 0)


def load_text_index():
    idx = {}
    files = glob.glob(os.path.join(CACHE, "class", "class-*.json"))
    files += [os.path.join(CACHE, "feats.json"), os.path.join(CACHE, "races.json"),
              os.path.join(CACHE, "backgrounds.json"), os.path.join(CACHE, "monsterfeatures.json")]
    for f in files:
        try:
            d = json.load(open(f, encoding="utf-8"))
        except Exception:
            continue
        buckets = []
        for key in ("classFeature", "subclassFeature", "feat", "race", "subrace",
                    "background", "monsterFeature"):
            v = d.get(key)
            if isinstance(v, list):
                buckets.extend(v)
        for e in buckets:
            if not isinstance(e, dict):
                continue
            add_entry(idx, e.get("name"), e.get("entries"), e.get("page"))
            for nm, ents in walk_named(e.get("entries")):
                add_entry(idx, nm, ents, e.get("page"))
            for sub in ("traits", "features"):
                for t in e.get(sub) or []:
                    if isinstance(t, dict):
                        add_entry(idx, t.get("name"), t.get("entries"), e.get("page"))
                        for nm, ents in walk_named(t.get("entries")):
                            add_entry(idx, nm, ents, e.get("page"))
        for r in d.get("race", []) or []:
            for sr in r.get("subraces", []) or []:
                add_entry(idx, sr.get("name"), sr.get("entries"), sr.get("page"))
                for nm, ents in walk_named(sr.get("entries")):
                    add_entry(idx, nm, ents, sr.get("page"))
    return idx


def lev(a, b, cap=3):
    """Levenshtein con corte; False si la distancia supera cap."""
    if abs(len(a) - len(b)) > cap:
        return None
    prev = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        cur = [i]
        for j, cb in enumerate(b, 1):
            cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (ca != cb)))
        if min(cur) > cap:
            return None
        prev = cur
    return prev[-1] if prev[-1] <= cap else None


def fuzzy_lookup(idx, key_norm):
    """Exact first; then edit-distance <= 2 against index keys (handles SRD
    typos like 'Undying Sentinal' vs official 'Undying Sentinel')."""
    if key_norm in idx:
        return idx[key_norm]
    best, bestd = None, 3
    for k in idx:
        d = lev(key_norm, k, 2)
        if d is not None and d < bestd and abs(len(k) - len(key_norm)) <= 2:
            best, bestd = k, d
    return idx.get(best) if best else None


def load_byname(trans):
    m = {}
    i = trans.find(":by-name {")
    if i < 0:
        return m
    seg = trans[i:]
    for mm in re.finditer(r'"((?:[^"\\]|\\.)*)"\s+"((?:[^"\\]|\\.)*)"', seg):
        m[mm.group(1)] = mm.group(2)
    return m


def main():
    dry = "--dry-run" in sys.argv
    audit = json.load(open(AUDIT, encoding="utf-8"))
    alias = json.load(open(ALIAS, encoding="utf-8"))
    trans = open(TRANS, encoding="utf-8").read()
    byname = load_byname(trans)
    text_idx = load_text_index()

    anchor = ":features {\n"
    ai = trans.find(anchor)
    if ai < 0:
        print("ERROR: no :features { en translations_es.edn")
        sys.exit(1)
    insert_at = ai + len(anchor)

    added, skipped = [], []
    for item in audit["items"]:
        if item["ok"]:
            continue
        en = item["nombre_en"]
        es_name = alias.get("features", {}).get(en) or alias.get("feats", {}).get(en)
        if isinstance(es_name, list):
            es_name = es_name[0]
        if not es_name:
            es_name = byname.get(en.lower())
        hit = fuzzy_lookup(text_idx, norm(en))
        if not hit:
            skipped.append(en)
            continue
        texto, pagina = hit
        entry = "    :%s {:nombre %s :pagina %s :texto %s}\n" % (
            item["key"], edn_str(es_name or en), pagina, edn_str(texto))
        added.append((item["key"], en, es_name or en))
        if not dry:
            trans = trans[:insert_at] + entry + trans[insert_at:]
            insert_at += len(entry)

    if not dry:
        with open(TRANS, "w", encoding="utf-8") as f:
            f.write(trans)
    print("ADDED", len(added), "SKIPPED", len(skipped))
    for key, en, es in added[:100]:
        print("  +", key, "|", en, "->", es)
    for s in skipped[:40]:
        print("  ?", s)


if __name__ == "__main__":
    main()
