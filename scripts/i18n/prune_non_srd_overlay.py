# -*- coding: utf-8 -*-
"""Recorta de resources/public/i18n/translations_es.edn las entradas que SOLO
pertenecen a contenido no-SRD (libros como Xanathar, Tasha, Mordenkainen,
Eberron, Volo... presentes en homebrew/*.orcbrew -> global-content).

Criterio conservador:
  - key no-SRD = clave presente en global-content (GET /api/homebrew) y NO
    referenciada en ningun fuente SRD del codigo (src/cljc/**/*.cljc via
    `:key :xxx` o `name-key \"...\"`).
  - Solo se tocan las categorias de contenido (spells, monsters, magic-items,
    equipment, weapons, armor, races, subraces, classes, subclasses, feats,
    backgrounds, features, by-name). Las categorias genericas (ui, skills,
    abilities...) se conservan intactas.
  - Nunca se altera ninguna :key persistida: solo se borran entradas de
    VISUALIZACION cuyo contenido no es SRD.

Uso: python scripts/i18n/prune_non_srd_overlay.py [--dry-run]
"""
import argparse, json, os, re, subprocess, sys, urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
OVERLAY = os.path.join(ROOT, "resources", "public", "i18n", "translations_es.edn")
BASE = "http://localhost:18892"

CONTENT_CATS = {"spells", "monsters", "magic-items", "equipment", "weapons", "armor",
                "races", "subraces", "classes", "subclasses", "feats", "backgrounds",
                "features", "by-name"}

CAT_RE = re.compile(r"^  :([\w-]+) \{")
ENTRY_RE = re.compile(r"^(\s+):([\w-]+)(\s|\{)")
BYNAME_RE = re.compile(r'^(\s+)"([^"]+)"\s+"')

def name_to_kw(name):
    s = re.sub(r"'", "", name.lower())
    s = re.sub(r"\W", "-", s)
    s = re.sub(r"-+", "-", s)
    return s if s else "unnamed-%d" % hash(name)

def code_srd_keys():
    keys = set()
    for dirpath, _d, files in os.walk(os.path.join(ROOT, "src", "cljc")):
        for fn in files:
            if not fn.endswith(".cljc"):
                continue
            txt = open(os.path.join(dirpath, fn), encoding="utf-8", errors="replace").read()
            keys.update(re.findall(r":key\s+:([a-zA-Z0-9\-]+)", txt))
            for nm in re.findall(r'name-key\s+"([^"]+)"', txt):
                keys.add(name_to_kw(nm))
            # Muchos contenidos SRD derivan la :key de :name via common/name-to-kw
            for nm in re.findall(r':name\s+"([^"]+)"', txt):
                keys.add(name_to_kw(nm))
    return keys

def homebrew_keys():
    tok = subprocess.run([sys.executable, os.path.join(ROOT, "scripts", "mint_token.py"), "sicopata7", "DM"],
                         capture_output=True, text=True).stdout.strip()
    req = urllib.request.Request(BASE + "/api/homebrew", headers={"Authorization": "Bearer " + tok, "Accept": "application/json"})
    with urllib.request.urlopen(req, timeout=60) as r:
        data = json.loads(r.read().decode("utf-8"))
    keys = set()
    for src, plugin in data.items():
        if not isinstance(plugin, dict):
            continue
        for t, m in plugin.items():
            if isinstance(m, dict):
                keys.update(str(k) for k in m.keys())
            elif isinstance(m, list):
                for it in m:
                    if isinstance(it, dict) and it.get("key"):
                        keys.add(str(it["key"]).lstrip(":"))
    return keys

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()

    srd = code_srd_keys()
    hb = homebrew_keys()
    non_srd = {k for k in hb if k not in srd}
    # Nombres propios exclusivos de libros no-SRD (Leomund NO: Tiny Hut y Secret
    # Chest si son SRD 5.1). Se usan para limpiar entradas by-name residuales.
    proper = re.compile(r"Mordenkainen|Tasha|Bigby|Evard|Tenser|Carceri|Hadar|Eberron|Khorvaire|Xanathar|Volo|Rary|Drawmij", re.I)
    forced_keys = {"artificer"}
    print("claves SRD en codigo: %d | claves homebrew: %d | solo-no-SRD: %d" % (len(srd), len(hb), len(non_srd)))

    lines = open(OVERLAY, encoding="utf-8").readlines()
    out, cat, removed = [], None, 0
    for line in lines:
        m = CAT_RE.match(line)
        if m:
            cat = m.group(1)
            out.append(line)
            continue
        if cat in CONTENT_CATS:
            em = ENTRY_RE.match(line)
            if em and (em.group(2) in non_srd or em.group(2) in forced_keys):
                removed += 1
                continue
            if cat == "by-name":
                bm = BYNAME_RE.match(line)
                if bm and (name_to_kw(bm.group(2)) in non_srd or proper.search(line)):
                    removed += 1
                    continue
        out.append(line)
    print("entradas no-SRD eliminadas: %d" % removed)
    if not args.dry_run and removed:
        open(OVERLAY, "w", encoding="utf-8", newline="").writelines(out)
        print("overlay reescrito:", OVERLAY)
    elif args.dry_run:
        print("(dry-run: no se ha escrito nada)")

if __name__ == "__main__":
    main()
