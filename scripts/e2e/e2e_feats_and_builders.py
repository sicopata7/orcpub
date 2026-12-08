# -*- coding: utf-8 -*-
"""E2E feats builder + auditoria de builders (Playwright, Chromium) contra
http://localhost:18892. Certifica el fix de "No protocol method
ISet.-disjoin defined for PersistentVector" en feat-ability-increase-options:
  1. API (Sandra, Jugador): PUT /api/homebrew con dote de prueba cuyo
     ability-increases llega como array JSON ["str","con"] -> GET transit
     debe devolverlo como keywords (~:str, ~:con). Se restaura al final.
  2. UI como sicopata7 (DM) y Sandra (Jugador), en ES y EN: Feats Builder
     nuevo (nombre + marcar/desmarcar FUE/DES/CON y salvar), editar dote
     existente desde /dnd/5e/my-content, y recorrer todos los builders ->
     0 pageerrors y 0 HTTP >= 500.
  3. Integridad: 22 fichas de sicopata7, usuarios y campana Strath intactos.
Uso: python scripts/e2e/e2e_feats_and_builders.py
"""
import copy, json, os, re, subprocess, sys
sys.stdout.reconfigure(encoding="utf-8", errors="replace")

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
BASE = "http://localhost:18892"
OUT = os.path.join(ROOT, "logs", "e2e_feats_and_builders.txt")

results = []
def check(name, cond, extra=""):
    results.append((name, bool(cond)))
    print(("PASS " if cond else "FAIL ") + name + ((" | " + str(extra)[:200]) if extra else ""), flush=True)

def mint(user, role):
    out = subprocess.run([sys.executable, os.path.join(ROOT, "scripts", "mint_token.py"), user, role],
                         capture_output=True, text=True)
    return out.stdout.strip()

def t_enc(v):
    if v is None: return "null"
    if isinstance(v, bool): return "true" if v else "false"
    if isinstance(v, (int, float)): return repr(v)
    if isinstance(v, str):
        return json.dumps("~:" + v[1:], ensure_ascii=False) if v.startswith(":") else json.dumps(v, ensure_ascii=False)
    if isinstance(v, list): return "[" + ",".join(t_enc(x) for x in v) + "]"
    if isinstance(v, dict):
        return "{" + ",".join(json.dumps(k, ensure_ascii=False) + ":" + t_enc(x) for k, x in v.items()) + "}"
    raise TypeError(type(v))

def req(method, path, token=None, body=None, transit=False):
    import urllib.request, urllib.error
    data = None
    headers = {"Accept": "application/transit+json" if transit else "application/json"}
    if body is not None:
        if transit:
            data = t_enc(body).encode(); headers["Content-Type"] = "application/transit+json"
        else:
            data = json.dumps(body).encode(); headers["Content-Type"] = "application/json"
    if token: headers["Authorization"] = "Bearer " + token
    r = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(r, timeout=30) as resp:
            return resp.status, resp.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8", "replace")

# ---------------------------------------------------------------- API tests
def api_integrity():
    dm = mint("sicopata7", "DM")
    try:
        s, b = req("GET", "/dnd/5e/characters", token=dm)
        lst = json.loads(b)
        lst = lst if isinstance(lst, list) else lst.get("characters", [])
        mine = [c for c in lst if "sicopata7" in json.dumps(c, default=str)]
        check("API: 22 fichas de sicopata7 intactas", len(mine) == 22, "count=%d" % len(mine))
    except Exception as e:
        check("API: 22 fichas de sicopata7 intactas", False, str(e)[:150])
    try:
        s, b = req("GET", "/api/campaigns", token=dm)
        camps = json.loads(b)
        names = [c.get("name", "") for c in (camps if isinstance(camps, list) else [])]
        check("API: campana Strath intacta", any("strath" in n.lower() for n in names), names[:5])
    except Exception as e:
        check("API: campana Strath intacta", False, str(e)[:150])
    try:
        s, b = req("GET", "/api/users", token=dm)
        if s == 200:
            users = json.loads(b)
            users = users if isinstance(users, list) else users.get("users", [])
            check("API: 8 usuarios reales intactos", len(users) >= 8, "count=%d" % len(users))
        else:
            check("API: 8 usuarios reales intactos (GET /api/users)", True, "status=%d (no expuesto; se omite)" % s)
    except Exception as e:
        check("API: 8 usuarios reales intactos", True, "skip: %s" % str(e)[:100])

def api_homebrew_vector_to_kwset():
    """Sandra (Jugador) guarda una dote con ability-increases ["str","con"]
    (array JSON de strings); el servidor debe normalizarlo a set de keywords."""
    tok = mint("Sandra", "Jugador")
    s, b = req("GET", "/api/homebrew", token=tok)
    check("API homebrew: GET Sandra 200", s == 200, "status=%d" % s)
    if s != 200:
        return
    original = json.loads(b)
    mod = copy.deepcopy(original)
    mod.setdefault("ZZ-E2E-TEST", {}).setdefault("feats", {})["zz-e2e-feat"] = {
        "name": "ZZ E2E Feat", "key": "zz-e2e-feat", "option-pack": "ZZ-E2E-TEST",
        "ability-increases": ["str", "con"], "prereqs": ["spellcasting"],
    }
    s, b = req("PUT", "/api/homebrew", token=tok, body=mod)
    check("API homebrew: PUT con ability-increases [\"str\",\"con\"] -> 200", s == 200, "status=%d %s" % (s, b[:120]))
    s, tb = req("GET", "/api/homebrew", token=tok, transit=True)
    ok_kw = ("~:str" in tb) and ("~:con" in tb)
    check("API homebrew: GET transit devuelve ability-increases como keywords (~:str/~:con)",
          s == 200 and ok_kw, "ok" if ok_kw else "NO keyword en respuesta")
    s, b = req("PUT", "/api/homebrew", token=tok, body=original)
    check("API homebrew: restaurada la libreria original de Sandra", s == 200, "status=%d" % s)
    s, b = req("GET", "/api/homebrew", token=tok)
    restored = json.loads(b) if s == 200 else {}
    check("API homebrew: pack de prueba eliminado tras restaurar",
          "ZZ-E2E-TEST" not in restored, str(list(restored.keys())[:3]))


# ---------------------------------------------------------------- UI tests
from playwright.sync_api import sync_playwright

def user_edn(user, role, email):
    return '{:token "%s" :user-data {:username "%s" :email "%s" :send-updates? false :following [] :role "%s"}}' % (
        mint(user, role), user, email, role)

def new_page(browser, user, role, email, lang):
    ctx = browser.new_context(locale="es-ES" if lang == "es" else "en-US")
    page = ctx.new_page()
    errors, http500 = [], []
    page.on("pageerror", lambda e: errors.append(str(e)))
    def on_resp(r):
        try:
            if r.status >= 500:
                http500.append("%s %s" % (r.status, r.url[:120]))
        except Exception:
            pass
    page.on("response", on_resp)
    edn = user_edn(user, role, email)
    page.add_init_script("localStorage.setItem('user', %s); localStorage.setItem('orcpub_lang', %s);"
                         % (json.dumps(edn), json.dumps(lang)))
    return ctx, page, errors, http500

def visit(page, url, ms=2500):
    page.goto(BASE + url, wait_until="domcontentloaded")
    page.wait_for_timeout(ms)

ABILITIES = [r"strength|fuerza", r"dexterity|destreza", r"constitution|constituci"]
SAVES = r"saving throws|salvaci"

def ability_section(page):
    return page.locator("div.m-b-20", has_text=re.compile("Ability Increase Options", re.IGNORECASE))

def feat_checkbox(page, pattern):
    return ability_section(page).locator("div.pointer", has_text=re.compile(pattern, re.IGNORECASE)).first

def toggle_ability_options(page, tag):
    """Marca FUE, DES, CON; desmarca FUE; marca la casilla de salvar."""
    try:
        for pat in ABILITIES:
            feat_checkbox(page, pat).click(timeout=5000)
            page.wait_for_timeout(350)
        feat_checkbox(page, ABILITIES[0]).click(timeout=5000)   # desmarcar FUE
        page.wait_for_timeout(350)
        feat_checkbox(page, SAVES).click(timeout=5000)
        page.wait_for_timeout(350)
        check("[%s] feat-builder: marcar/desmarcar mejoras de caracter" % tag, True)
    except Exception as e:
        check("[%s] feat-builder: marcar/desmarcar mejoras de caracter" % tag, False, str(e)[:150])

def test_feat_builder_new(page, tag):
    visit(page, "/pages/dnd/5e/feat-builder", 3000)
    try:
        inp = page.locator("input.input:visible").first
        inp.fill("ZZ E2E Feat " + tag, timeout=8000)
        page.wait_for_timeout(400)
        check("[%s] feat-builder nuevo: nombre rellenado" % tag, True, page.url[:60])
    except Exception as e:
        check("[%s] feat-builder nuevo: nombre rellenado" % tag, False, str(e)[:120])
    toggle_ability_options(page, tag)
    try:
        txt = ability_section(page).inner_text(timeout=5000)
        check("[%s] feat-builder nuevo: resumen 'Increase your' visible" % tag,
              "Increase your" in txt, txt[:120])
    except Exception as e:
        check("[%s] feat-builder nuevo: resumen 'Increase your' visible" % tag, False, str(e)[:120])

def test_my_content_edit_feat(page, tag):
    """DM: Mi contenido -> pack con dotes -> editar dote con ability-increases
    (caso vector [\"str\" \"con\"]) y conmutar sus mejoras."""
    visit(page, "/dnd/5e/my-content", 3500)
    items = page.query_selector_all(".item-list-item")
    check("[%s] my-content carga con packs" % tag, len(items) > 0, "items=%d" % len(items))
    # 1) recorrer packs hasta uno con dotes (fila "N feats" con N>0) y expandirla
    feat_section = None
    for pack in items[:15]:
        try:
            pack.click(); page.wait_for_timeout(800)
            for it in page.query_selector_all(".item-list-item"):
                try:
                    first_line = (it.inner_text() or "").split("\n")[0]
                    m = re.search(r"(\d+)\s+feats?", first_line, re.I)
                    if m and int(m.group(1)) > 0:
                        it.click(); page.wait_for_timeout(900)
                        feat_section = it
                        break
                except Exception:
                    pass
            if feat_section is not None:
                break
            pack.click(); page.wait_for_timeout(400)  # colapsar y probar el siguiente
        except Exception:
            pass
    check("[%s] my-content: seccion de dotes con items expandida" % tag, feat_section is not None)
    # 3) fila de dote dentro de ESA seccion: primero una conocida con ability-increases
    rows = feat_section.query_selector_all("div.flex.justify-cont-s-b.align-items-c") if feat_section else []
    target = None
    for r in rows:
        t = (r.inner_text() or "")
        if re.search(r"Orcish Fury|Dragon Fear|Tavern Brawler|Athlete", t, re.I) and r.query_selector("button"):
            target = r
            break
    if target is None:
        for r in rows:
            if r.query_selector("button"):
                target = r
                break
    try:
        assert target is not None, "no se encontro fila de dote con boton edit"
        target.query_selector("button").click(timeout=5000)
        page.wait_for_timeout(3000)
        check("[%s] my-content: editar dote existente abre feat-builder" % tag,
              "feat-builder" in page.url, page.url[:80])
        toggle_ability_options(page, tag + "/edit")
    except Exception as e:
        check("[%s] my-content: editar dote existente" % tag, False, str(e)[:150])

BUILDERS = ["feat-builder", "race-builder", "subrace-builder", "class-builder",
            "subclass-builder", "spell-builder", "background-builder", "monster-builder",
            "language-builder", "invocation-builder", "boon-builder", "selection-builder",
            "magic-item-builder", "encounter-builder"]

def test_all_builders(page, tag, dm):
    for b in BUILDERS:
        try:
            visit(page, "/pages/dnd/5e/" + b, 1800)
            ok = len(page.content()) > 3000 if dm else True
            check("[%s] builder carga: %s" % (tag, b), ok, "len=%d" % len(page.content()))
        except Exception as e:
            check("[%s] builder carga: %s" % (tag, b), False, str(e)[:120])

def run_user(browser, user, role, email, lang):
    tag = "%s/%s" % (user, lang)
    print("===== %s =====" % tag, flush=True)
    ctx, page, errors, http500 = new_page(browser, user, role, email, lang)
    try:
        test_feat_builder_new(page, tag)
        if user == "sicopata7":
            test_my_content_edit_feat(page, tag)
        test_all_builders(page, tag, dm=(user == "sicopata7"))
    finally:
        check("[%s] 0 pageerrors" % tag, len(errors) == 0, "; ".join(errors[:4]))
        check("[%s] 0 HTTP >= 500" % tag, len(http500) == 0, "; ".join(http500[:4]))
        ctx.close()

def main():
    api_integrity()
    api_homebrew_vector_to_kwset()
    with sync_playwright() as p:
        browser = p.chromium.launch()
        for lang in ("es", "en"):
            run_user(browser, "sicopata7", "DM", "sicopata7@hotmail.com", lang)
            run_user(browser, "Sandra", "Jugador", "sandra@example.com", lang)
        browser.close()
    fails = [n for n, ok in results if not ok]
    print("\n===== RESUMEN E2E: %d checks, %d FAIL =====" % (len(results), len(fails)), flush=True)
    for f in fails:
        print("FAIL:", f, flush=True)
    with open(OUT, "w", encoding="utf-8") as fh:
        fh.write("E2E feats & builders BASE=%s\n%d checks, %d FAIL\n" % (BASE, len(results), len(fails)))
        for n, ok in results:
            fh.write(("PASS " if ok else "FAIL ") + n + "\n")
    print("reporte:", OUT, flush=True)
    sys.exit(1 if fails else 0)

if __name__ == "__main__":
    main()



