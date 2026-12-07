# -*- coding: utf-8 -*-
"""E2E: fix "Cannot compare chromatic-orb to :encode-thoughts" (spell_subs
sorted-set-by over mixed string/keyword :key) + homebrew :key normalization.

API: 22 fichas de sicopata7, 8 usuarios, campaña Strath intactos; GET
/api/homebrew (transit) 200 como DM y Jugador; la migración de string :key ->
keyword es idempotente (no reaparecen líneas "Normalized homebrew store").

UI (Playwright) como sicopata7 (DM) y Sandra (Jugador), en ES y EN:
constructor nuevo (raza + clase + nivel + pestaña conjuros), editar ficha
existente (Ulren Odair), compendios /spells y /items -> 0 pageerrors.

Uso: python scripts/e2e/e2e_compare_keys_fix.py
"""
import json, os, subprocess, sys, urllib.request, urllib.error
sys.stdout.reconfigure(encoding="utf-8", errors="replace")

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
BASE = "http://localhost:18892"
OUT = os.path.join(ROOT, "logs", "e2e_compare_keys_fix.txt")
SERVER_LOG = os.path.join(ROOT, "logs", "orcpub.log")

results = []

def check(name, cond, extra=""):
    results.append((name, bool(cond)))
    print(("PASS " if cond else "FAIL ") + name + ((" | " + str(extra)[:200]) if extra else ""), flush=True)

def mint(user, role):
    out = subprocess.run([sys.executable, os.path.join(ROOT, "scripts", "mint_token.py"), user, role],
                         capture_output=True, text=True)
    return out.stdout.strip()

def req(method, path, token=None, accept="application/json", body=None):
    h = {"Accept": accept}
    if token:
        h["Authorization"] = "Bearer " + token
    data = None
    if body is not None:
        data = json.dumps(body).encode()
        h["Content-Type"] = "application/json"
    r = urllib.request.Request(BASE + path, data=data, headers=h, method=method)
    try:
        with urllib.request.urlopen(r) as resp:
            return resp.status, resp.read().decode("utf-8", errors="replace")
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8", errors="replace")

def user_edn(user, role, email):
    tok = mint(user, role)
    return '{:token "%s" :user-data {:username "%s" :email "%s" :send-updates? false :following [] :role "%s"}}' % (tok, user, email, role)

def fase_api():
    print("=== FASE API: integridad + normalización homebrew ===", flush=True)
    dm = mint("sicopata7", "DM")
    jug = mint("Sandra", "Jugador")
    check("tokens DM/Jugador minteados", bool(dm) and bool(jug))
    s, raw = req("GET", "/dnd/5e/characters", dm)
    chars = json.loads(raw) if s == 200 else []
    check("API: 22 fichas de sicopata7 intactas", s == 200 and len(chars) == 22, (s, len(chars)))
    s, raw = req("GET", "/api/users", dm)
    users = json.loads(raw) if s == 200 else []
    check("API: 8 usuarios intactos", s == 200 and len(users) == 8, (s, len(users)))
    s, raw = req("GET", "/api/campaigns", dm)
    camps = json.loads(raw) if s == 200 else []
    strath = next((c for c in camps if (c.get("name") or "").lower() == "strath"), None)
    check("API: campaña Strath intacta (dm=sicopata7)", strath is not None and strath.get("dm") == "sicopata7",
          (s, [c.get("name") for c in camps][:5]))
    for user, tok in (("sicopata7", dm), ("Sandra", jug)):
        s, raw = req("GET", "/api/homebrew", tok, accept="application/transit+json")
        check("API: GET /api/homebrew (transit) 200 como %s" % user, s == 200 and len(raw) > 1000, (s, len(raw)))
    def norm_lines():
        try:
            return sum(1 for l in open(SERVER_LOG, encoding="utf-8", errors="replace")
                       if "Normalized homebrew store" in l)
        except Exception:
            return -1
    before = norm_lines()
    req("GET", "/api/homebrew", dm, accept="application/transit+json")
    req("GET", "/api/homebrew", jug, accept="application/transit+json")
    after = norm_lines()
    check("API: migración :key string->keyword idempotente (log estable)", before >= 0 and after == before,
          (before, after))

from playwright.sync_api import sync_playwright

def new_page(browser, user, role, email, lang):
    ctx = browser.new_context()
    page = ctx.new_page()
    errors = []
    page.on("pageerror", lambda e: errors.append(str(e)))
    page.add_init_script("localStorage.setItem('user', %s)" % json.dumps(user_edn(user, role, email)))
    page.add_init_script("localStorage.setItem('orcpub_lang', %s)" % json.dumps(lang))
    return ctx, page, errors

def click_tab(page, variants):
    for v in variants:
        loc = page.locator("div.p-5.pointer", has_text=v)
        if loc.count():
            loc.first.click()
            page.wait_for_timeout(1200)
            return True
    return False

def no_compare_errors(errors):
    return not any("Cannot compare" in e for e in errors)

def wait_items(page, timeout=25000):
    try:
        page.wait_for_selector(".item-list-item", timeout=timeout)
        return True
    except Exception:
        return False

def flujo_usuario(browser, user, role, email, lang):
    tag = "%s/%s" % (user, lang.upper())
    ctx, page, errors = new_page(browser, user, role, email, lang)
    try:
        page.goto(BASE + "/pages/dnd/5e/character-builder")
        page.wait_for_timeout(6000)
        check("[%s] constructor carga (columna opciones o pestañas)" % tag,
              page.locator("#options-column").count() > 0 or page.locator("div.p-5.pointer").count() > 0,
              (page.locator("#options-column").count(), page.locator("div.p-5.pointer").count()))
        click_tab(page, ["Raza", "Race"])
        for el in page.locator("div.p-10.b-1").all():
            sp = el.locator("span.f-w-b")
            if sp.count() and sp.first.inner_text().strip().lower() in ("elf", "elfo"):
                el.click()
                page.wait_for_timeout(1500)
                break
        click_tab(page, ["Clase / Nivel", "Class / Level", "Clase", "Class"])
        cls_sel = page.locator("select.builder-option-dropdown").first
        if cls_sel.count():
            for op in cls_sel.locator("option").all():
                t = op.inner_text().strip().lower()
                if "fighter" in t or "guerrero" in t:
                    cls_sel.select_option(value=op.get_attribute("value"))
                    page.wait_for_timeout(2000)
                    break
            lvl = page.locator("select.builder-option-dropdown:has(option[value='level-5'])").first
            if lvl.count():
                lvl.select_option(value="level-5")
                page.wait_for_timeout(2000)
        click_tab(page, ["Conjuros", "Spells"])
        page.wait_for_timeout(1500)
        check("[%s] constructor nuevo (raza+clase+nivel+conjuros): 0 pageerrors" % tag,
              len(errors) == 0 and no_compare_errors(errors), errors[:3])

        page.goto(BASE + "/pages/dnd/5e/characters")
        wait_items(page)
        page.wait_for_timeout(2000)
        target = "Ulren Odair" if user == "sicopata7" else None
        item = page.locator(".item-list-item:has-text('%s')" % target).first if target else page.locator(".item-list-item").first
        if item.count():
            item.click()
            page.wait_for_timeout(1200)
            edit = page.locator(".item-list-item button:has-text('edit'), .item-list-item button:has-text('Edit')")
            if edit.count():
                edit.first.click()
                try:
                    page.wait_for_url("**/character-builder**", timeout=20000)
                except Exception:
                    pass
                page.wait_for_timeout(4000)
            else:
                view = page.locator(".item-list-item button:has-text('view'), .item-list-item button:has-text('Ver')")
                if view.count():
                    view.first.click()
                    page.wait_for_timeout(4000)
        check("[%s] editar ficha existente: 0 pageerrors" % tag,
              len(errors) == 0 and no_compare_errors(errors), errors[:3])

        page.goto(BASE + "/pages/dnd/5e/spells")
        wait_items(page)
        page.wait_for_timeout(2500)
        check("[%s] compendio Conjuros: 0 pageerrors" % tag,
              len(errors) == 0 and no_compare_errors(errors), errors[:3])

        page.goto(BASE + "/pages/dnd/5e/items")
        page.wait_for_timeout(6000)
        check("[%s] compendio Objetos: 0 pageerrors" % tag,
              len(errors) == 0 and no_compare_errors(errors), errors[:3])
    finally:
        ctx.close()

def main():
    fase_api()
    with sync_playwright() as p:
        browser = p.chromium.launch()
        try:
            for lang in ("es", "en"):
                flujo_usuario(browser, "sicopata7", "DM", "sicopata7@hotmail.com", lang)
                flujo_usuario(browser, "Sandra", "Jugador", "sandra@example.com", lang)
        finally:
            browser.close()
    n_fail = sum(1 for _, ok in results if not ok)
    print("\n==== RESULTADO E2E compare-keys fix: %d/%d PASS ====" % (len(results) - n_fail, len(results)), flush=True)
    with open(OUT, "w", encoding="utf-8") as f:
        for n, ok in results:
            f.write(("PASS " if ok else "FAIL ") + n + "\n")
    sys.exit(1 if n_fail else 0)

if __name__ == "__main__":
    main()
