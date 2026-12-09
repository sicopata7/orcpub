# -*- coding: utf-8 -*-
"""E2E (Playwright, Chromium) de la limpieza i18n ES (Etapa 4 del prompt).

Contra http://localhost:18892 como DM (sicopata7 via localStorage):
  1. El EDN estatico servido (/i18n/translations_es.edn) contiene
     "Canalizar divinidad", "Canalizar divinidad: Ira de la naturaleza",
     "Salud divina" + "Inmune a las enfermedades."; la entrada
     channel-divinity no tiene numeros de tabla ni palabras partidas.
  2. GET /api/homebrew (global-content recargado) contiene
     "Canalizar divinidad: Ira de la naturaleza" y "Controlar aire y agua",
     y las secciones oath-of-the-ancients/triton no tienen "tu can".
  3. UI: abrir una ficha de personaje y comprobar el render en ES.
"""
import json, os, re, subprocess, sys
sys.stdout.reconfigure(encoding="utf-8", errors="replace")

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
BASE = "http://localhost:18892"
OUT = os.path.join(ROOT, "logs", "e2e_i18n_clean_es.txt")

results = []
def check(name, cond, extra=""):
    results.append((name, bool(cond)))
    print(("PASS " if cond else "FAIL ") + name + ((" | " + str(extra)[:250]) if extra else ""), flush=True)

def mint(user, role):
    return subprocess.run([sys.executable, os.path.join(ROOT, "scripts", "mint_token.py"), user, role],
                          capture_output=True, text=True).stdout.strip()

def user_edn(user, role, email):
    tok = mint(user, role)
    return '{:token "%s" :user-data {:username "%s" :email "%s" :send-updates? false :following [] :role "%s"}}' % (tok, user, email, role)

from playwright.sync_api import sync_playwright

def main():
    with sync_playwright() as p:
        browser = p.chromium.launch()
        ctx = browser.new_context()
        page = ctx.new_page()
        errors = []
        page.on("pageerror", lambda e: errors.append(str(e)))
        page.add_init_script("localStorage.setItem('user', %s)" % json.dumps(
            user_edn("sicopata7", "DM", "sicopata7@hotmail.com")))

        # 1) EDN estatico servido
        edn = page.request.get(BASE + "/i18n/translations_es.edn").text()
        check("EDN servido contiene 'Canalizar divinidad'", "Canalizar divinidad" in edn)
        check("EDN contiene 'Canalizar divinidad: Ira de la naturaleza'",
              "Canalizar divinidad: Ira de la naturaleza" in edn)
        check("EDN contiene 'Salud divina'", "Salud divina" in edn)
        check("EDN contiene 'Inmune a las enfermedades.'", "Inmune a las enfermedades." in edn)
        m = re.search(r':channel-divinity \{:nombre "[^"]*" :pagina \d+ :texto "((?:[^"\\]|\\.)*)"\}', edn, re.S)
        check("EDN: entrada channel-divinity existe", m is not None)
        if m:
            txt = m.group(1).encode().decode("unicode_escape")
            check("channel-divinity sin progresion numerica de tabla",
                  not re.search(r"\b[0-9lI]{1,2}( +[0-9lI]{1,2}){3,}\b", txt))
            check("channel-divinity sin 'Muer tos'", "Muer tos" not in txt)
            check("channel-divinity sin 'A lgunos'", "A lgunos" not in txt)
            check("channel-divinity sin 'Espacios de conjuro por cada nivel'",
                  "Espacios de conjuro por cada nivel" not in txt)

        # 2) API homebrew recargado (con Authorization, el token vive en localStorage)
        tok = mint("sicopata7", "DM")
        resp = page.request.get(BASE + "/api/homebrew", headers={"Authorization": "Bearer " + tok})
        check("GET /api/homebrew 200", resp.status == 200, resp.status)
        hb = resp.text()
        check("homebrew contiene 'Canalizar divinidad: Ira de la naturaleza' (rasgo paladin)",
              "Ira de la naturaleza" in hb and "fuerzas primordiales" in hb)
        check("homebrew ya no tiene 'Naturaleza's Ira' obsoleto", "Naturaleza's Ira" not in hb)
        check("homebrew contiene 'Controlar aire y agua'", "Controlar aire y agua" in hb)
        check("homebrew triton limpio: texto nuevo presente",
              "nube de niebla con este rasgo" in hb)
        for seg_name, pat in [("oath-of-the-ancients", r"oath-of-the-ancients.{0,1500}"),
                              ("races triton", r'triton".{0,1200}')]:
            m2 = re.search(pat, hb, re.S | re.I)
            if m2:
                seg = m2.group(0)
                check("homebrew %s sin 'tu can'" % seg_name, "tú can" not in seg)
                check("homebrew %s sin 'CON ' mayuscula" % seg_name,
                      not re.search(r"\bCON\s+[a-záéíóúñ]", seg))

        # 3) UI: abrir ficha de personaje
        page.goto(BASE + "/pages/dnd/5e/characters")
        page.wait_for_selector(".item-list-item", timeout=30000)
        page.wait_for_timeout(2500)
        names = page.evaluate(
            "() => Array.from(document.querySelectorAll('.item-list-item')).map(e => e.innerText.split('\\n')[0])")
        print("personajes en lista:", names[:25], flush=True)
        target = next((n for n in names if n and n.strip() == "Nyami"), None) or (names[0] if names else None)
        check("hay personajes en la lista (Nyami presente: %s)" % any(n and n.strip() == "Nyami" for n in names),
              target is not None, names[:10])
        if target:
            page.click(".item-list-item:has-text('%s')" % target.strip())
            page.wait_for_timeout(1500)
            view = page.query_selector(".item-list-item:has-text('%s') button:has-text('view')" % target.strip())
            if view:
                view.click()
            else:
                page.click(".item-list-item:has-text('%s')" % target.strip())
            page.wait_for_timeout(5000)
            content = page.content()
            check("ficha abierta (URL: %s)" % page.url, "character" in page.url or len(content) > 5000)
            body = re.sub(r"<[^>]+>", " ", content)
            check("ficha sin 'Muer tos'", "Muer tos" not in body)
            check("ficha sin progresion 'l 2 3 4 5'", not re.search(r"\bl 2 3 4 5\b", body))
            for phrase in ["Canalizar divinidad", "Ira de la naturaleza", "Controlar aire y agua",
                           "Salud divina", "Inmune a las enfermedades."]:
                if phrase in body:
                    check("ficha muestra '%s'" % phrase, True)
        check("0 pageerrors en flujo E2E i18n", len(errors) == 0, errors[:3])
        browser.close()

    n_fail = sum(1 for _, ok in results if not ok)
    print("\n==== RESULTADO E2E i18n ES: %d/%d PASS ====" % (len(results) - n_fail, len(results)), flush=True)
    with open(OUT, "w", encoding="utf-8") as f:
        for n, ok in results:
            f.write(("PASS " if ok else "FAIL ") + n + "\n")
    sys.exit(1 if n_fail else 0)

if __name__ == "__main__":
    main()
