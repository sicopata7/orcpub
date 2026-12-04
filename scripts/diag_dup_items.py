# -*- coding: utf-8 -*-
"""Diagnostico de duplicidad de objetos (FASE 2).

Inspecciona de donde provienen las entradas multiples de un mismo objeto:
  1. global-content en Datomic Pro (via GET /api/homebrew, merge global+user):
     dup por :key y por nombre normalizado dentro de cada tipo y entre fuentes.
  2. homebrew/*.orcbrew del disco (mismas fuentes que global-content).
  3. custom items del usuario (GET /dnd/5e/items): dup por :key/nombre.
  4. anota los puntos de concatenacion del frontend que la dedup cubre
     (equipment_subs.cljs ::char5e/sorted-items, ::mi5e/all-weapons,
      ::mi5e/custom-and-standard-weapons, compute.cljc compute-sorted-items,
      entity.cljc selection-options).

Uso: python scripts/diag_dup_items.py [--base http://localhost:18892] [--user sicopata7] [--role DM]
"""
import json, subprocess, urllib.request, collections, re, os, sys, argparse

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

def norm(s):
    return re.sub(r"[^a-z0-9]+", " ", str(s or "").lower()).strip()

def mint(base_root, user, role):
    return subprocess.run([sys.executable, os.path.join(base_root, "scripts", "mint_token.py"), user, role],
                          capture_output=True, text=True).stdout.strip()

def req(base, method, path, token=None, body=None, accept="application/json"):
    data = json.dumps(body).encode() if body is not None else None
    headers = {"Accept": accept}
    if token:
        headers["Authorization"] = "Bearer " + token
    if data:
        headers["Content-Type"] = "application/json"
    r = urllib.request.Request(base + path, data=data, headers=headers, method=method)
    with urllib.request.urlopen(r, timeout=60) as resp:
        return resp.status, resp.read().decode("utf-8")

def dup_report(data, label):
    """data: {source: {type: {key: item}}} -> imprime dups por clave y nombre."""
    total_dup_k = total_dup_n = 0
    for t in sorted({t for p in data.values() if isinstance(p, dict) for t in p}):
        keys, names, srcs = collections.Counter(), collections.Counter(), collections.defaultdict(set)
        for src, plugin in data.items():
            if not isinstance(plugin, dict):
                continue
            m = plugin.get(t)
            entries = m.items() if isinstance(m, dict) else ([(it.get("key"), it) for it in m if isinstance(it, dict)] if isinstance(m, list) else [])
            for k, v in entries:
                if isinstance(v, dict):
                    keys[str(k)] += 1
                    srcs[str(k)].add(src)
                    names[norm(v.get("name"))] += 1
        dk = {k: (c, sorted(srcs[k])) for k, c in keys.items() if c > 1}
        dn = {n: c for n, c in names.items() if c > 1}
        total_dup_k += len(dk)
        total_dup_n += len(dn)
        if dk or dn:
            print("  [%s] tipo %r: %d claves, DUP-KEY=%d DUP-NAME=%d" % (label, t, len(keys), len(dk), len(dn)))
            for k, (c, s) in list(dk.items())[:6]:
                print("      DUP-KEY %s x%d en %s" % (k, c, s[:4]))
            for n, c in list(dn.items())[:6]:
                print("      DUP-NAME %r x%d" % (n, c))
    print("  [%s] TOTAL dup-key=%d dup-name=%d" % (label, total_dup_k, total_dup_n))
    return total_dup_k, total_dup_n

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://localhost:18892")
    ap.add_argument("--user", default="sicopata7")
    ap.add_argument("--role", default="DM")
    args = ap.parse_args()

    tok = mint(ROOT, args.user, args.role)

    print("== 1. global-content (Datomic Pro via GET /api/homebrew) ==")
    s, body = req(args.base, "GET", "/api/homebrew", tok)
    print("GET /api/homebrew ->", s)
    if s == 200:
        data = json.loads(body)
        sources = list(data.keys()) if isinstance(data, dict) else []
        print("  fuentes (%d): %s" % (len(sources), sources[:20]))
        dup_report(data, "global-content")

    print("== 2. custom items del usuario (GET /dnd/5e/items) ==")
    s, body = req(args.base, "GET", "/dnd/5e/items", tok)
    print("GET /dnd/5e/items ->", s)
    if s == 200:
        items = json.loads(body)
        keys = collections.Counter(str(i.get("key")) for i in items)
        names = collections.Counter(norm(i.get("name")) for i in items)
        print("  custom items=%d dup-key=%s dup-name=%s" % (
            len(items), {k: c for k, c in keys.items() if c > 1}, {n: c for n, c in names.items() if c > 1}))

    print("== 3. puntos de concatenacion del frontend cubiertos por dedup ==")
    for f in ["src/cljs/orcpub/dnd/e5/equipment_subs.cljs",
              "src/cljc/orcpub/dnd/e5/compute.cljc",
              "src/cljc/orcpub/entity.cljc"]:
        p = os.path.join(ROOT, f)
        txt = open(p, encoding="utf-8", errors="replace").read() if os.path.exists(p) else ""
        n = txt.count("dedup-items") + txt.count("selection-options")
        print("  %s: dedup-items/selection-options refs=%d" % (f, n))

if __name__ == "__main__":
    main()
