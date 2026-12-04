# -*- coding: utf-8 -*-
"""E2E final: cambio de contraseña en Mi cuenta + dedup de objetos + usuarios.

Fases:
  A) API POST /api/account/change-password (como Sandra, Jugador real):
     sin auth 401, actual incorrecta 401, nueva corta 400, cambio OK 200,
     login con la nueva 200 y con la vieja 401, y restauracion de la original.
  B) Limpieza de usuarios: GET /api/dms solo ["sicopata7"], GET /api/users
     exactamente los 8 reales, 22 fichas de sicopata7 y campaña Strath intactas.
  C) UI (Playwright): compendio de Objetos y selectores del constructor sin
     objetos duplicados en ES y EN; tarjeta "Cambiar contraseña" bilingüe en
     Mi cuenta con error rojo al fallar la actual; 0 pageerrors.

Uso: python scripts/e2e/e2e_account_and_dedup.py [--base http://localhost:18892]
"""
import json, subprocess, urllib.request, urllib.error, os, sys, collections, argparse

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
BASE = "http://localhost:18892"
SANDRA_USER, SANDRA_PW = "Sandra", "Kk5RFeCFHrAG"
REAL_USERS = sorted(["sicopata7", "Sandra", "Wooloo", "Carlos", "Monica", "Adri", "Cris", "Luxeon"])

RESULTS = []
def check(name, ok, detail=""):
    RESULTS.append(bool(ok))
    print(("PASS" if ok else "FAIL") + " " + name + (" | " + str(detail)[:200] if detail else ""), flush=True)

def mint(user, role):
    return subprocess.run([sys.executable, os.path.join(ROOT, "scripts", "mint_token.py"), user, role],
                          capture_output=True, text=True).stdout.strip()

def req(method, path, token=None, body=None):
    data = json.dumps(body).encode() if body is not None else None
    headers = {"Accept": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    if data:
        headers["Content-Type"] = "application/json"
    r = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(r, timeout=30) as resp:
            raw = resp.read().decode("utf-8")
            return resp.status, (json.loads(raw) if raw.strip() else {})
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8")
        try:
            return e.code, json.loads(raw)
        except Exception:
            return e.code, raw

def fase_api():
    print("== A) cambio de contraseña (API) ==", flush=True)
    s, b = req("POST", "/login", body={"username": SANDRA_USER, "password": SANDRA_PW})
    check("login Sandra -> 200", s == 200 and b.get("token"), (s, str(b)[:80]))
    tok = b.get("token")
    s, b = req("POST", "/api/account/change-password", body={"current-password": "x", "new-password": "abcdef"})
    check("sin auth -> 401", s == 401, (s, b))
    s, b = req("POST", "/api/account/change-password", token=tok,
               body={"current-password": "MalaClave99", "new-password": "NuevaClave123"})
    check("actual incorrecta -> 401 wrong-current-password",
          s == 401 and str(b.get("error")) == "wrong-current-password", (s, b))
    s, b = req("POST", "/api/account/change-password", token=tok,
               body={"current-password": SANDRA_PW, "new-password": "abc"})
    check("nueva corta -> 400 password-too-short",
          s == 400 and str(b.get("error")) == "password-too-short", (s, b))
    s, b = req("POST", "/api/account/change-password", token=tok,
               body={"current-password": SANDRA_PW, "new-password": "NuevaClave123"})
    check("cambio OK -> 200", s == 200 and b.get("ok") is True, (s, b))
    s, b = req("POST", "/login", body={"username": SANDRA_USER, "password": "NuevaClave123"})
    check("login con la nueva -> 200", s == 200 and b.get("token"), (s, str(b)[:80]))
    s, b = req("POST", "/login", body={"username": SANDRA_USER, "password": SANDRA_PW})
    check("login con la vieja -> 401", s == 401, (s, str(b)[:80]))
    s, b = req("POST", "/api/account/change-password", token=tok,
               body={"current-password": "NuevaClave123", "new-password": SANDRA_PW})
    check("restaurar original -> 200", s == 200, (s, b))
    s, b = req("POST", "/login", body={"username": SANDRA_USER, "password": SANDRA_PW})
    check("login con la original restaurada -> 200", s == 200, (s, str(b)[:80]))
    return tok

def fase_usuarios(tok):
    print("== B) usuarios / fichas / campaña ==", flush=True)
    s, dms = req("GET", "/api/dms", token=tok)
    check("GET /api/dms == [sicopata7]", s == 200 and [u["username"] for u in dms] == ["sicopata7"], (s, dms))
    dm = mint("sicopata7", "DM")
    s, users = req("GET", "/api/users", token=dm)
    got = sorted(u["username"] for u in users) if isinstance(users, list) else users
    check("GET /api/users == 8 usuarios reales", s == 200 and got == REAL_USERS, (s, got))
    s, chars = req("GET", "/dnd/5e/characters", token=dm)
    n = len(chars) if isinstance(chars, list) else chars
    check("22 fichas de sicopata7 intactas", s == 200 and n == 22, (s, n))
    s, camps = req("GET", "/api/campaigns", token=dm)
    names = [c.get("name") for c in camps] if isinstance(camps, list) else camps
    check("campaña Strath intacta", s == 200 and "Strath" in names, (s, names))

def fase_ui(tok):
    print("== C) UI: dedup ES/EN + Mi cuenta (Playwright) ==", flush=True)
    from playwright.sync_api import sync_playwright
    edn = ('{:token "%s" :user-data {:username "Sandra" :email "sandra@orcpub.local"'
           ' :send-updates? false :following [] :role "Jugador"}}' % tok)
    dm_edn = edn.replace('"Sandra"', '"sicopata7"').replace("sandra@orcpub.local", "sicopata7@hotmail.com").replace('"Jugador"', '"DM"')

    def item_names(page):
        page.wait_for_selector(".item-list-item", timeout=30000)
        page.wait_for_timeout(800)
        return page.eval_on_selector_all(
            ".item-list-item span.f-s-24.f-w-b", "els => els.map(e => e.textContent.trim())")

    def dups_of(names):
        return [n for n, k in collections.Counter(names).items() if k > 1]

    def set_lang(page, lang):
        page.evaluate("localStorage.setItem('orcpub_lang', %s)" % json.dumps(lang))
        page.reload()
        page.wait_for_timeout(1500)

    def selector_dups(page):
        opts = page.eval_on_selector_all(
            "select.builder-option-dropdown option, .builder-option",
            "els => els.map(e => e.textContent.trim()).filter(t => t && t.indexOf('<select') !== 0 && t.length > 1)")
        c = collections.Counter(opts)
        return [n for n, k in c.items() if k > 1], len(opts)

    with sync_playwright() as p:
        browser = p.chromium.launch()
        page = browser.new_context().new_page()
        errors = []
        page.on("pageerror", lambda e: errors.append(str(e)))
        page.add_init_script("localStorage.setItem('user', %s)" % json.dumps(edn))

        # compendio de objetos: ES (por defecto) y EN
        page.goto(BASE + "/pages/dnd/5e/magic-items")
        names_es = item_names(page)
        d = dups_of(names_es)
        check("compendio Objetos ES: 0 duplicados (%d items)" % len(names_es), not d, d[:5])
        set_lang(page, "en")
        page.goto(BASE + "/pages/dnd/5e/magic-items")
        names_en = item_names(page)
        d = dups_of(names_en)
        check("compendio Objetos EN: 0 duplicados (%d items)" % len(names_en), not d, d[:5])
        set_lang(page, "es")

        # Mi cuenta: tarjeta de contraseña bilingüe + error en actual incorrecta
        page.goto(BASE + "/pages/my-account")
        page.wait_for_selector("text=Cambiar contraseña", timeout=30000)
        check("Mi cuenta ES muestra 'Cambiar contraseña'",
              page.locator("text=Cambiar contraseña").count() > 0)
        set_lang(page, "en")
        page.goto(BASE + "/pages/my-account")
        page.wait_for_selector("text=Change Password", timeout=30000)
        check("Mi cuenta EN muestra 'Change Password'",
              page.locator("text=Change Password").count() > 0)
        set_lang(page, "es")
        page.goto(BASE + "/pages/my-account")
        page.wait_for_selector("text=Cambiar contraseña", timeout=30000)
        page.click("button:has-text('Cambiar contraseña')")
        page.wait_for_selector("input[type=password]", timeout=10000)
        pws = page.query_selector_all("input[type=password]")
        pws[0].fill("MalaClave99")
        pws[1].fill("NuevaClave123")
        pws[2].fill("NuevaClave123")
        page.click("button.form-button:has-text('Guardar')")
        page.wait_for_timeout(2500)
        errs = page.locator(".red").all_inner_texts() if page.locator(".red").count() else []
        check("Mi cuenta: actual incorrecta -> error rojo",
              page.locator("text=La contraseña actual no es correcta").count() > 0, errs[:3])

        # constructor (como DM, ficha existente): selectores sin duplicados ES/EN
        page2 = browser.new_context().new_page()
        page2.on("pageerror", lambda e: errors.append(str(e)))
        page2.add_init_script("localStorage.setItem('user', %s)" % json.dumps(dm_edn))
        page2.goto(BASE + "/pages/dnd/5e/characters")
        page2.wait_for_selector(".item-list-item", timeout=30000)
        page2.wait_for_timeout(2500)
        page2.query_selector(".item-list-item").click()
        page2.wait_for_timeout(1200)
        edit = page2.query_selector(".item-list-item button:has-text('edit'), .item-list-item button:has-text('Editar')")
        if edit:
            edit.click()
        page2.wait_for_url("**/character-builder**", timeout=20000)
        page2.wait_for_timeout(3000)
        for tab in ("Options", "Opciones"):
            t = page2.query_selector(".builder-tab:has-text('%s')" % tab)
            if t:
                t.click()
                page2.wait_for_timeout(2500)
                break
        d, n = selector_dups(page2)
        check("constructor ES: selectores sin opciones duplicadas (%d textos)" % n, not d, d[:5])
        set_lang(page2, "en")
        page2.goto(BASE + "/pages/dnd/5e/character-builder")
        page2.wait_for_timeout(3000)
        for tab in ("Options", "Opciones"):
            t = page2.query_selector(".builder-tab:has-text('%s')" % tab)
            if t:
                t.click()
                page2.wait_for_timeout(2500)
                break
        d, n = selector_dups(page2)
        check("constructor EN: selectores sin opciones duplicadas (%d textos)" % n, not d, d[:5])

        check("0 pageerrors en el flujo UI", not errors, errors[:3])
        browser.close()
def main():
    global BASE
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default=BASE)
    BASE = ap.parse_args().base
    tok = fase_api()
    fase_usuarios(tok)
    fase_ui(tok)
    print("== RESUMEN: %d/%d PASS ==" % (sum(RESULTS), len(RESULTS)), flush=True)
    sys.exit(0 if all(RESULTS) else 1)

if __name__ == "__main__":
    main()
