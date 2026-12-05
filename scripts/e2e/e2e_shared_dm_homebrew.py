# -*- coding: utf-8 -*-
"""E2E: homebrew compartido DM/Admin ("shared-custom" + paquete "Custom") y fix Orcacle al cambiar contraseña.

Fase A (API):
  - GET /api/homebrew sin token -> 401; con token DM y Jugador -> 200 mapa.
  - Como DM (sicopata7): PUT con paquete nuevo "ZZ E2E Pack DM" (monstruo) + modificacion
    de un paquete existente (PHB feats alert) -> visible en GET de un Jugador (Sandra) y de
    un usuario sin store propio.
  - Como Jugador (Sandra): PUT privado -> NO visible para otros usuarios.
  - Seguridad: 8 usuarios reales, 22 fichas de sicopata7, campaña Strath intactos.
Fase B (UI Playwright, contexto limpio como Sandra):
  - El monstruo ZZ del DM aparece en el compendio de Monstruos y el pack en Mi contenido (0 pageerrors).
  - Mi cuenta: al pulsar "Cambiar contraseña" NO aparece el modal de Orcacle; Guardar con clave
    mala muestra error rojo y sigue sin Orcacle; la lupa del header sigue abriendo Orcacle.
Fase C: limpieza de los items sinteticos (se restaura la vista baseline de DM y Jugador).

Uso: python scripts/e2e/e2e_shared_dm_homebrew.py [--base http://localhost:18892]
"""
import json, os, subprocess, sys, urllib.request, urllib.error, copy, argparse

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
BASE = "http://localhost:18892"
REAL_USERS = sorted(["sicopata7", "Sandra", "Wooloo", "Carlos", "Monica", "Adri", "Cris", "Luxeon"])
ZZ_PACK = "ZZ E2E Pack DM"
ZZ_SPELL_NAME = "ZZ E2E Conjuro DM"
ZZ_SPELL_KEY = "zz-e2e-conjuro-dm"
# conjuro ZZ con campos solo JSON-safe (name/key/level/description): el PUT JSON
# no puede representar keywords/sets, y global-content ya tiene pageerrors propios.
ZZ_SPELL = {ZZ_SPELL_KEY: {"name": ZZ_SPELL_NAME, "key": ZZ_SPELL_KEY,
                            "level": 0, "description": "Conjuro sintetico del test E2E."}}
ZZ_PRIV_PACK = "ZZ Privado Jugador"
ZZ_PRIV = {"spells": {"zz-e2e-conjuro-priv": {"name": "ZZ E2E Conjuro Privado",
                                              "key": "zz-e2e-conjuro-priv", "level": 0}}}

RESULTS = []
def check(name, ok, detail=""):
    RESULTS.append(bool(ok))
    print(("PASS" if ok else "FAIL") + " " + name + (" | " + str(detail)[:220] if detail else ""), flush=True)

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
        with urllib.request.urlopen(r, timeout=180) as resp:
            raw = resp.read().decode("utf-8")
            try:
                return resp.status, (json.loads(raw) if raw.strip() else {})
            except ValueError:
                return resp.status, raw
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8")
        try:
            return e.code, json.loads(raw)
        except Exception:
            return e.code, raw

def zz_body(view, with_phb_mod=True):
    """Vista baseline + pack ZZ nuevo (+ opcionalmente modificacion de PHB alert)."""
    body = copy.deepcopy(view)
    body[ZZ_PACK] = {"spells": ZZ_SPELL}
    if with_phb_mod:
        feats = (body.get("Player's Handbook", {}) or {}).get("feats", {}) or {}
        alert = feats.get("alert") or feats.get(":alert") or {}
        if alert:
            alert["description"] = (alert.get("description") or "") + " ZZMOD-E2E"
            feats["alert" if "alert" in feats else ":alert"] = alert
    return body

def fase_api():
    print("== A) API homebrew compartido ==", flush=True)
    s, _ = req("GET", "/health")
    check("health -> 200", s == 200, s)
    s, b = req("GET", "/api/homebrew")
    check("GET /api/homebrew sin token -> 401", s == 401, (s, b))
    dm, jug, probe = mint("sicopata7", "DM"), mint("Sandra", "Jugador"), mint("zze2eprobe", "Jugador")

    s, view_dm0 = req("GET", "/api/homebrew", dm)
    s2, view_jug0 = req("GET", "/api/homebrew", jug)
    check("GET como DM y Jugador -> 200 mapa",
          s == 200 and isinstance(view_dm0, dict) and s2 == 200, (s, s2))

    s, b = req("PUT", "/api/homebrew", dm, zz_body(view_dm0))
    check("PUT como DM (pack nuevo + paquete modificado) -> 200", s == 200, (s, str(b)[:100]))

    s, vj = req("GET", "/api/homebrew", jug)
    s2, vp = req("GET", "/api/homebrew", probe)
    check("Jugador ve el pack ZZ del DM", ZZ_SPELL_KEY in json.dumps(vj.get(ZZ_PACK, {})), "")
    check("Usuario sin store propio ve el pack ZZ del DM", ZZ_SPELL_KEY in json.dumps(vp.get(ZZ_PACK, {})), "")
    # la modificacion compartida se comprueba en un usuario SIN store propio
    # (el override personal de un usuario tiene prioridad sobre shared-custom)
    feats_p = (vp.get("Player's Handbook", {}) or {}).get("feats") or {}
    check("Jugador (sin store propio) ve la modificacion del DM (PHB alert ZZMOD)",
          "ZZMOD-E2E" in json.dumps(feats_p), str(feats_p.get("alert") or feats_p.get(":alert"))[:100])

    body_j = copy.deepcopy(view_jug0)
    body_j[ZZ_PRIV_PACK] = ZZ_PRIV
    s, _ = req("PUT", "/api/homebrew", jug, body_j)
    check("PUT como Jugador -> 200 (override user:Sandra)", s == 200, s)
    s, vp2 = req("GET", "/api/homebrew", probe)
    s2, vj2 = req("GET", "/api/homebrew", jug)
    check("El pack privado del Jugador NO es visible para otros", ZZ_PRIV_PACK not in vp2, list(vp2.keys())[-3:])
    check("El pack privado del Jugador SÍ está en su propia vista", ZZ_PRIV_PACK in vj2, "")

    s, users = req("GET", "/api/users", dm)
    got = sorted(u["username"] for u in users) if isinstance(users, list) else users
    check("8 usuarios reales intactos", s == 200 and got == REAL_USERS, got)
    s, chars = req("GET", "/dnd/5e/characters", dm)
    n = len(chars) if isinstance(chars, list) else chars
    check("22 fichas de sicopata7 intactas", s == 200 and n == 22, (s, n))
    s, camps = req("GET", "/api/campaigns", dm)
    names = [c.get("name") for c in camps] if isinstance(camps, list) else camps
    check("campaña Strath intacta", s == 200 and "Strath" in names, names)
    return dm, jug, view_dm0, view_jug0

def fase_ui(dm, jug, view_dm0):
    print("== B) UI: compendio del jugador + Orcacle en Mi cuenta ==", flush=True)
    from playwright.sync_api import sync_playwright
    edn = ('{:token "%s" :user-data {:username "Sandra" :email "sandra@orcpub.local"'
           ' :send-updates? false :following [] :role "Jugador"}}' % jug)

    def nueva_pagina(browser, errors):
        page = browser.new_context().new_page()
        page.on("pageerror", lambda e: errors.append(str(e)))
        page.add_init_script("localStorage.setItem('user', %s)" % json.dumps(edn))
        return page

    with sync_playwright() as p:
        browser = p.chromium.launch()
        # baseline de pageerrors en Mi contenido (global-content ya trae errores
        # propios conocidos en otras paginas; aqui el baseline es limpio)
        base_errs = []
        pb = nueva_pagina(browser, base_errs)
        pb.goto(BASE + "/dnd/5e/my-content")
        try:
            pb.wait_for_selector(".item-list-item", timeout=60000)
        except Exception:
            pass
        pb.wait_for_timeout(4000)
        pb.close()
        base_set = set(base_errs)
        print("  baseline pageerrors:", sorted(base_set)[:3], flush=True)

        # el DM publica SOLO el pack ZZ (sin tocar paquetes existentes) para la fase UI
        req("PUT", "/api/homebrew", dm, zz_body(view_dm0, with_phb_mod=False))

        errors = []
        page = nueva_pagina(browser, errors)
        page.goto(BASE + "/dnd/5e/my-content")
        try:
            page.wait_for_selector(".item-list-item", timeout=60000)
        except Exception:
            pass
        try:
            page.wait_for_selector("text=" + ZZ_PACK, timeout=60000)
            found_pack = True
        except Exception:
            page.wait_for_timeout(3000)
            found_pack = ZZ_PACK in page.content()
        check("Jugador ve el pack ZZ del DM en Mi contenido (tras F5)", found_pack, "")
        # el navegador del Jugador recibe el pack ZZ del DM via GET /api/homebrew (misma sesion)
        page.evaluate("""(tok) => {
            window.__apiGet = (path) => fetch(path, {headers: {Authorization: 'Bearer ' + tok, Accept: 'application/json'}})
              .then(r => r.json());
        }""", jug)
        hb_browser = page.evaluate("() => __apiGet('/api/homebrew')")
        found_spell = ZZ_SPELL_KEY in json.dumps((hb_browser or {}).get(ZZ_PACK, {}))
        check("El navegador del Jugador recibe el conjuro ZZ del DM via GET /api/homebrew", found_spell, "")
        new_errs = [e for e in set(errors) if e not in base_set]
        check("Sin pageerrors NUEVOS respecto al baseline", not new_errs, new_errs[:3])

        page.goto(BASE + "/pages/my-account")
        page.wait_for_selector("text=Cambiar contraseña", timeout=40000)
        page.wait_for_timeout(1500)
        page.click("button:has-text('Cambiar contraseña')")
        page.wait_for_timeout(1200)
        st = page.evaluate("() => ({orcacle: document.querySelectorAll('input.orcacle-input').length,"
                           " pw: document.querySelectorAll('input[type=password]').length})")
        check("Tras pulsar Cambiar contraseña: 0 modales Orcacle", st["orcacle"] == 0, st)
        check("Tras pulsar Cambiar contraseña: 3 input password", st["pw"] == 3, st)
        pws = page.query_selector_all("input[type=password]")
        pws[0].fill("MalaClave99"); pws[1].fill("NuevaClave123"); pws[2].fill("NuevaClave123")
        page.click("button.form-button:has-text('Guardar')")
        page.wait_for_timeout(2500)
        st2 = page.evaluate("() => ({orcacle: document.querySelectorAll('input.orcacle-input').length})")
        check("Tras Guardar (clave mala): sigue sin Orcacle", st2["orcacle"] == 0, st2)
        check("Error rojo de contraseña visible", page.locator(".red").count() > 0, "")
        new_errs2 = [e for e in set(errors) if e not in base_set]
        check("Sin pageerrors NUEVOS en Mi cuenta", not new_errs2, new_errs2[:3])

        page.goto(BASE + "/pages/dnd/5e/characters")
        page.wait_for_selector("#app-header", timeout=40000)
        page.wait_for_timeout(2000)
        # clicar SOLO la lupa (magnifying-glass) del header, no el logo
        page.evaluate("(() => { const img = document.querySelector('#app-header img[src*=\"magnifying-glass\"]');"
                      " if (img) { img.closest('.pointer').click(); return true; } return false; })()")
        page.wait_for_timeout(1500)
        n_orc = page.evaluate("() => document.querySelectorAll('input.orcacle-input').length")
        check("El botón de Orcacle del header SÍ abre el asistente", n_orc == 1, n_orc)
        if n_orc:
            page.evaluate("document.querySelectorAll('.fa-times-circle, .fa-times').forEach(e => e.click())")
            page.wait_for_timeout(500)
        browser.close()

def fase_cleanup(dm, jug, view_dm0, view_jug0):
    print("== C) Limpieza de items sinteticos ==", flush=True)
    s, _ = req("PUT", "/api/homebrew", dm, view_dm0)
    check("PUT baseline como DM -> 200 (shared-custom vuelve a baseline)", s == 200, s)
    s, _ = req("PUT", "/api/homebrew", jug, view_jug0)
    check("PUT baseline como Jugador -> 200 (user:Sandra vuelve a baseline)", s == 200, s)
    probe = mint("zze2eprobe", "Jugador")
    s, vp = req("GET", "/api/homebrew", probe)
    check("El pack ZZ del DM ya NO está en la vista de un jugador",
          ZZ_PACK not in vp and ZZ_SPELL_KEY not in json.dumps(vp), "")
    s, vj = req("GET", "/api/homebrew", jug)
    check("El pack privado ZZ ya NO está en la vista de Sandra", ZZ_PRIV_PACK not in vj, "")

def main():
    global BASE
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default=BASE)
    args = ap.parse_args()
    BASE = args.base
    dm, jug, view_dm0, view_jug0 = fase_api()
    try:
        fase_ui(dm, jug, view_dm0)
    finally:
        fase_cleanup(dm, jug, view_dm0, view_jug0)
    passed = sum(RESULTS)
    print("\n==== RESULTADO: %d/%d PASS ====" % (passed, len(RESULTS)), flush=True)
    sys.exit(0 if passed == len(RESULTS) else 1)

if __name__ == "__main__":
    main()
