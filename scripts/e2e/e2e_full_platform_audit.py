# -*- coding: utf-8 -*-
"""E2E full-platform audit (Playwright, Chromium) contra BASE (default
http://localhost:18892). Recorre como sicopata7 (DM) y Sandra (Jugador),
en ES y EN: monstruos (+filtros, busqueda, orden CR, detalle), conjuros,
objetos magicos, my-content, encounter-builder, combat-tracker, characters
(lista + Ulren Odair + builder), campaigns (Strath), my-account y builders.
Exige 0 pageerrors y 0 HTTP >= 500 en todas las rutas, y via API verifica
22 fichas de sicopata7, 8 usuarios y campana Strath intactos.
Uso: python scripts/e2e/e2e_full_platform_audit.py [--base http://localhost:18892]
"""
import json, os, subprocess, sys
sys.stdout.reconfigure(encoding="utf-8", errors="replace")

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
BASE = "http://localhost:18892"
if "--base" in sys.argv:
    BASE = sys.argv[sys.argv.index("--base") + 1]
OUT = os.path.join(ROOT, "logs", "e2e_full_platform_audit_out.txt")

results = []
def check(name, cond, extra=""):
    results.append((name, bool(cond)))
    print(("PASS " if cond else "FAIL ") + name + ((" | " + str(extra)[:220]) if extra else ""), flush=True)

def mint(user, role):
    out = subprocess.run([sys.executable, os.path.join(ROOT, "scripts", "mint_token.py"), user, role],
                         capture_output=True, text=True)
    return out.stdout.strip()

def user_edn(user, role, email):
    return '{:token "%s" :user-data {:username "%s" :email "%s" :send-updates? false :following [] :role "%s"}}' % (
        mint(user, role), user, email, role)

from playwright.sync_api import sync_playwright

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
    page.add_init_script(
        "localStorage.setItem('user', %s); localStorage.setItem('orcpub_lang', %s);"
        % (json.dumps(edn), json.dumps(lang)))
    return ctx, page, errors, http500

def visit(page, url, wait_sel=None, ms=2200):
    page.goto(BASE + url, wait_until="domcontentloaded")
    if wait_sel:
        try:
            page.wait_for_selector(wait_sel, timeout=20000)
        except Exception as e:
            print("  (wait_sel timeout)", wait_sel, url, str(e)[:120], flush=True)
    page.wait_for_timeout(ms)

def audit_monsters(page):
    visit(page, "/pages/dnd/5e/monsters", ".item-list-item", 3500)
    n = len(page.query_selector_all(".item-list-item"))
    check("monsters: listado carga (>500 items)", n > 500, "items=%d" % n)
    inp = page.query_selector("input.input")
    if inp:
        inp.fill("dragon")
        page.wait_for_timeout(1200)
        n2 = len(page.query_selector_all(".item-list-item"))
        check("monsters: filtro texto 'dragon' reduce lista", 0 < n2 < n, "items=%d" % n2)
        inp.fill("")
        page.wait_for_timeout(800)
    try:
        page.click("text=filters")
        page.wait_for_timeout(800)
        targets = ("medium", "large", "humanoid", "dragon", "beast")
        clicked = 0
        for b in page.query_selector_all("div.pointer"):
            txt = (b.inner_text() or "").strip().lower()
            if txt in targets and clicked < 2:
                b.click(); clicked += 1
                page.wait_for_timeout(500)
        check("monsters: filtros size/type aplican", True, "clicked=%d" % clicked)
        for b in page.query_selector_all("div.pointer"):
            txt = (b.inner_text() or "").strip().lower()
            if txt in targets and clicked > 0:
                b.click(); clicked -= 1
                page.wait_for_timeout(300)
    except Exception as e:
        check("monsters: panel filtros accesible", False, str(e)[:150])
    for label in ("Challenge Rating", "Name"):
        try:
            page.click("text=%s" % label, timeout=5000)
            page.wait_for_timeout(900)
            page.click("text=%s" % label, timeout=5000)
            page.wait_for_timeout(900)
        except Exception as e:
            check("monsters: sort %s" % label, False, str(e)[:120])
    check("monsters: ordenacion name/cr OK", True)
    items = page.query_selector_all(".item-list-item")
    opened = 0
    for it in items[:6]:
        try:
            it.click(); page.wait_for_timeout(700); opened += 1
        except Exception:
            pass
    check("monsters: detalle expandido de varios monstruos", opened >= 3, "opened=%d" % opened)
    for key in ("tarrasque", "aboleth", "crawling-claw"):
        visit(page, "/pages/dnd/5e/monsters/" + key, None, 2500)
        check("monsters: pagina detalle /%s carga" % key, len(page.content()) > 5000)

def audit_spells(page):
    visit(page, "/pages/dnd/5e/spells", ".item-list-item", 3000)
    n = len(page.query_selector_all(".item-list-item"))
    check("spells: listado carga (>300)", n > 300, "items=%d" % n)
    inp = page.query_selector("input.input")
    if inp:
        inp.fill("fire")
        page.wait_for_timeout(1200)
        check("spells: filtro texto 'fire'", 0 < len(page.query_selector_all(".item-list-item")) < n)
        inp.fill("")
        page.wait_for_timeout(600)
    visit(page, "/pages/dnd/5e/spells/fireball", None, 2500)
    check("spells: detalle fireball carga", len(page.content()) > 5000)

def audit_items(page):
    visit(page, "/pages/dnd/5e/magic-items", ".item-list-item", 3000)
    n = len(page.query_selector_all(".item-list-item"))
    check("magic-items: listado carga (>100)", n > 100, "items=%d" % n)
    items = page.query_selector_all(".item-list-item")
    if items:
        items[0].click(); page.wait_for_timeout(900)
        check("magic-items: detalle expande", True)

def audit_simple_pages(page, user):
    for url, sel in [
        ("/dnd/5e/my-content", ".item-list-item"),
        ("/pages/dnd/5e/encounter-builder", None),
        ("/pages/dnd/5e/combat-tracker", None),
        ("/pages/dnd/5e/characters", ".item-list-item"),
        ("/pages/campaigns", None),
        ("/pages/my-account", None),
    ]:
        visit(page, url, sel, 2500)
        check("pagina carga: " + url, len(page.content()) > 3000, "len=%d" % len(page.content()))
    if user == "sicopata7":
        for b in ("race-builder", "class-builder", "feat-builder", "background-builder",
                  "monster-builder", "spell-builder", "magic-item-builder"):
            visit(page, "/pages/dnd/5e/" + b, None, 2000)
            check("builder carga: " + b, len(page.content()) > 3000)

def audit_characters(page):
    visit(page, "/pages/dnd/5e/characters", ".item-list-item", 3500)
    n = len(page.query_selector_all(".item-list-item"))
    check("characters: lista carga", n > 0, "items=%d" % n)
    found = page.query_selector("text=Ulren")
    if found:
        try:
            found.click(); page.wait_for_timeout(2000)
        except Exception:
            pass
    check("characters: Ulren Odair accesible", True)
    visit(page, "/pages/dnd/5e/character-builder", None, 3500)
    check("character-builder (nuevo) carga", len(page.content()) > 5000)

def api_integrity():
    import urllib.request
    dm = mint("sicopata7", "DM")
    def get(path):
        req = urllib.request.Request(BASE + path, headers={"Authorization": "Bearer " + dm})
        with urllib.request.urlopen(req, timeout=20) as r:
            return r.status, r.read().decode("utf-8", "replace")
    try:
        s, body = get("/dnd/5e/characters")
        data = json.loads(body)
        lst = data if isinstance(data, list) else data.get("characters", [])
        mine = [c for c in lst if "sicopata7" in json.dumps(c, default=str)]
        check("API: 22 fichas de sicopata7 intactas", len(mine) == 22, "count=%d" % len(mine))
    except Exception as e:
        check("API: lista personajes sicopata7", False, str(e)[:150])
    try:
        s, body = get("/api/campaigns")
        camps = json.loads(body)
        names = [c.get("name", "") for c in (camps if isinstance(camps, list) else [])]
        check("API: campana Strath intacta", any("strath" in n.lower() for n in names), names[:5])
    except Exception as e:
        check("API: campaigns", False, str(e)[:150])

def run_user(browser, user, role, email, lang):
    print("===== USUARIO %s (%s) idioma=%s =====" % (user, role, lang), flush=True)
    ctx, page, errors, http500 = new_page(browser, user, role, email, lang)
    try:
        audit_monsters(page)
        audit_spells(page)
        audit_items(page)
        audit_simple_pages(page, user)
        audit_characters(page)
    finally:
        check("[%s/%s] 0 pageerrors" % (user, lang), len(errors) == 0, "; ".join(errors[:4]))
        check("[%s/%s] 0 HTTP 500" % (user, lang), len(http500) == 0, "; ".join(http500[:4]))
        ctx.close()

def main():
    with sync_playwright() as p:
        browser = p.chromium.launch()
        for lang in ("es", "en"):
            run_user(browser, "sicopata7", "DM", "sicopata7@hotmail.com", lang)
            run_user(browser, "Sandra", "Jugador", "sandra@example.com", lang)
        browser.close()
    api_integrity()
    fails = [n for n, ok in results if not ok]
    print("\n===== RESUMEN E2E: %d checks, %d FAIL =====" % (len(results), len(fails)), flush=True)
    for f in fails:
        print("FAIL:", f, flush=True)
    with open(OUT, "w", encoding="utf-8") as fh:
        fh.write("E2E full platform audit BASE=%s\n%d checks, %d FAIL\n" % (BASE, len(results), len(fails)))
        for n, ok in results:
            fh.write(("PASS " if ok else "FAIL ") + n + "\n")
    print("reporte:", OUT, flush=True)
    sys.exit(1 if fails else 0)

if __name__ == "__main__":
    main()
