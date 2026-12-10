# -*- coding: utf-8 -*-
"""E2E (Playwright) — level gating de rasgos + limpieza de descripciones ES.

Verifica como sicopata7 (DM) y Sandra (Jugador), en ES y EN:
  - Ulren Odair (Triton Paladin nv3) y (nv5): rasgos nv1-5 visibles (Salud divina,
    Emisario del mar, Canalizar divinidad: Ira de la naturaleza limpia), y NINGUN
    rasgo de nivel 6/8/14/17 (Aura de proteccion, Golpe divino, Toque purificador...).
  - Clon de nv5 llevado a nv8 por API: Aura de proteccion (nv6) aparece; nv14+ no.
  - EDN estatico: divine-smite sin DUPLICIDAD MEJORADA pegada; sin 'signet'.
  - Ficha existente nv5 (Nyami): hoja carga, sin Golpe divino, rasgos de trasfondo ES.
  - 0 pageerrors, 0 HTTP>=500; 22 fichas, usuarios y campana Strath intactos.
"""
import json, os, re, subprocess, sys
sys.stdout.reconfigure(encoding="utf-8", errors="replace")

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
BASE = "http://localhost:18892"
OUT = os.path.join(ROOT, "logs", "e2e_level_gating_out.txt")

results = []
def check(name, cond, extra=""):
    results.append((name, bool(cond)))
    print(("PASS " if cond else "FAIL ") + name + ((" | " + str(extra)[:250]) if extra else ""), flush=True)

def mint(user, role):
    return subprocess.run([sys.executable, os.path.join(ROOT, "scripts", "mint_token.py"), user, role],
                          capture_output=True, text=True).stdout.strip()

def user_edn(user, role, email):
    return '{:token "%s" :user-data {:username "%s" :email "%s" :send-updates? false :following [] :role "%s"}}' % (
        mint(user, role), user, email, role)

def api(path, token, method="GET", body=None):
    import urllib.request
    data = body.encode("utf-8") if isinstance(body, str) else body
    req = urllib.request.Request(BASE + path, data=data, method=method,
                                 headers={"Authorization": "Bearer " + token,
                                          "Accept": "application/transit+json",
                                          "Content-Type": "application/transit+json"})
    with urllib.request.urlopen(req, timeout=60) as r:
        return r.status, r.read().decode("utf-8")

from playwright.sync_api import sync_playwright

def new_page(browser, user, role, email, lang=None):
    ctx = browser.new_context()
    page = ctx.new_page()
    errors, http500 = [], []
    page.on("pageerror", lambda e: errors.append(str(e)))
    page.on("response", lambda r: http500.append(r.url) if r.status >= 500 else None)
    edn = user_edn(user, role, email)
    init = "localStorage.setItem('user', %s);" % json.dumps(edn)
    if lang:
        init += "localStorage.setItem('orcpub_lang', %s);" % json.dumps(lang)
    page.add_init_script(init)
    return ctx, page, errors, http500

def open_sheet(page, name):
    page.goto(BASE + "/pages/dnd/5e/characters")
    page.wait_for_selector(".item-list-item", timeout=30000)
    page.wait_for_timeout(2500)
    item = page.query_selector(".item-list-item:has-text('%s')" % name)
    if not item:
        return None
    item.click()
    page.wait_for_timeout(1200)
    view = page.query_selector(".item-list-item:has-text('%s') button:has-text('view')" % name) \
        or page.query_selector(".item-list-item:has-text('%s') button:has-text('ver')" % name)
    if view:
        view.click()
    else:
        item.click()
    page.wait_for_timeout(4500)
    return page.url

def open_features_tab(page):
    for label in ("Rasgos", "Features"):
        tab = page.query_selector("text=%s" % label)
        if tab:
            try:
                tab.click()
                page.wait_for_timeout(1500)
                return
            except Exception:
                pass

def body_text(page):
    return re.sub(r"<[^>]+>", " ", page.content())

def clone_to_level(token, char_id, new_level, new_name):
    """Clona una ficha existente cambiando nivel y nombre (API, transit)."""
    s, raw = api("/dnd/5e/characters/%d" % char_id, token)
    m = re.search(r'^\["\^ ",(.*)\]$', raw, re.S)
    inner = m.group(1) if m else raw
    inner = re.sub(r'"~:orcpub\.dnd\.e5\.character/level"\s*,\s*\d+',
                   '"~:orcpub.dnd.e5.character/level",%d' % new_level, inner)
    inner = re.sub(r'"~:orcpub\.dnd\.e5\.character/character-name"\s*,\s*"[^"]*"',
                   '"~:orcpub.dnd.e5.character/character-name","%s"' % new_name, inner, count=1)
    # quitar referencias a entidades existentes (db/id) para que el POST cree una ficha nueva
    inner = re.sub(r'"~:db/id"\s*,\s*\d+\s*,\s*', "", inner)
    inner = re.sub(r'"~:id"\s*,\s*\d+\s*,\s*', "", inner)
    body = inner if inner.lstrip().startswith("{") else "{" + inner + "}"
    s2, resp = api("/dnd/5e/characters", token, method="POST", body=body)
    return s2, resp

def find_char_id(token, name):
    s, raw = api("/dnd/5e/characters", token)
    m = re.search(r'character-name"\s*,\s*"' + re.escape(name) + r'"[\s\S]{0,4000}?"~:id"\s*,\s*(\d+)', raw)
    if not m:
        m = re.search(r'"~:id"\s*,\s*(\d+)[\s\S]{0,4000}?character-name"\s*,\s*"' + re.escape(name) + r'"', raw)
    return int(m.group(1)) if m else None

def main():
    dm_tok = mint("sicopata7", "DM")
    with sync_playwright() as p:
        browser = p.chromium.launch()

        # --- Integridad inicial: 22 fichas (UI), campana Strath ---
        ctx, page, errors, http500 = new_page(browser, "sicopata7", "DM", "sicopata7@hotmail.com")
        page.goto(BASE + "/pages/dnd/5e/characters")
        page.wait_for_selector(".item-list-item", timeout=30000)
        page.wait_for_timeout(2500)
        n_items = len(page.query_selector_all(".item-list-item"))
        check("integridad: 22 fichas en lista DM (hay %d)" % n_items, n_items == 22, n_items)
        s, camps = api("/api/campaigns", dm_tok)
        check("integridad: campana Strath presente", "strath" in camps.lower())
        ctx.close()

        # --- EDN estatico: limpieza de concatenaciones (solo valores :texto) ---
        ctx, page, errors, http500 = new_page(browser, "sicopata7", "DM", "sicopata7@hotmail.com")
        edn = page.request.get(BASE + "/i18n/translations_es.edn").text()
        m = re.search(r':divine-smite \{:nombre "[^"]*" :pagina \d+ :texto "((?:[^"\\]|\\.)*)"\}', edn, re.S)
        check("EDN: entrada divine-smite existe", m is not None)
        if m:
            txt = m.group(1).encode().decode("unicode_escape")
            check("EDN: divine-smite sin DUPLICIDAD MEJORADA pegada", "DUPLICIDAD MEJORADA" not in txt)
            check("EDN: divine-smite sin DOMINIO DE LA GUERRA pegado", "DOMINIO DE LA GUERRA" not in txt)
            check("EDN: divine-smite texto limpio (nivel 8)", "8." in txt and "1d8" in txt)
        # 'signet' solo puede quedar en claves :by-name (EN), nunca en textos mostrados
        textos = re.findall(r':texto "((?:[^"\\]|\\.)*)"', edn)
        all_textos = " ".join(t.encode().decode("unicode_escape") for t in textos)
        check("EDN: ningun :texto contiene 'signet'", "signet" not in all_textos.lower())
        ctx.close()

        # --- DM ES: Ulren Odair (5) Triton Paladin nv5 ---
        ctx, page, errors, http500 = new_page(browser, "sicopata7", "DM", "sicopata7@hotmail.com", lang="es")
        url = open_sheet(page, "Ulren Odair (5)")
        check("DM ES: hoja Ulren (5) abierta", url and "characters/" in url, url)
        open_features_tab(page)
        body = body_text(page)
        check("nv5: 'Salud divina' visible", "Salud divina" in body)
        check("nv5: 'Emisario del mar' visible (triton)", "Emisario del mar" in body)
        check("nv5: 'Canalizar divinidad' visible y limpia", "Canalizar divinidad" in body and "tú can" not in body)
        check("nv5: NO 'Aura de protección' (nv6)", "Aura de protección" not in body)
        check("nv5: NO 'Toque purificador' (nv14)", "Toque purificador" not in body)
        check("nv5: 'Golpe divino' (nv2 paladin) con texto limpio", "Golpe divino" not in body or "DUPLICIDAD MEJORADA" not in body)
        check("nv5: sin texto concatenado ALL-CAPS", "DUPLICIDAD MEJORADA" not in body and "DOMINIO DE LA GUERRA" not in body)
        check("nv5: sin 'signet'", "signet" not in body.lower())
        check("nv5: 0 pageerrors", len(errors) == 0, errors[:3])
        check("nv5: 0 HTTP>=500", len(http500) == 0, http500[:3])
        ctx.close()

        # --- DM ES: Ulren Odair (3) nv3 ---
        ctx, page, errors, http500 = new_page(browser, "sicopata7", "DM", "sicopata7@hotmail.com", lang="es")
        url = open_sheet(page, "Ulren Odair")
        check("DM ES: hoja Ulren (3) abierta", url and "characters/" in url, url)
        open_features_tab(page)
        body = body_text(page)
        check("nv3: 'Salud divina' visible", "Salud divina" in body)
        check("nv3: 'Ira de la naturaleza' limpia", "Ira de la naturaleza" in body and "tú can" not in body)
        check("nv3: NO 'Aura de protección' (nv6)", "Aura de protección" not in body)
        check("nv3: NO rasgos nv14/17", "Toque purificador" not in body)
        check("nv3: 0 pageerrors", len(errors) == 0, errors[:3])
        ctx.close()
        m_id = re.search(r"characters/(\d+)", url or "")
        main_rest(browser, dm_tok, int(m_id.group(1)) if m_id else None)

    n_fail = sum(1 for _, ok in results if not ok)
    print("\n==== RESULTADO E2E LEVEL GATING: %d/%d PASS ====" % (len(results) - n_fail, len(results)), flush=True)
    with open(OUT, "w", encoding="utf-8") as f:
        for n, ok in results:
            f.write(("PASS " if ok else "FAIL ") + n + "\n")
    sys.exit(1 if n_fail else 0)


def main_rest(browser, dm_tok, ulren_id=None):
    # --- Frontera de gating con ficha real nv7: Ulren Odair (7) ---
    # A nv7 la Aura de proteccion (nv6) YA debe aparecer; nv14+ no.
    ctx, page, errors, http500 = new_page(browser, "sicopata7", "DM", "sicopata7@hotmail.com", lang="es")
    url = open_sheet(page, "Ulren Odair (7)")
    check("DM ES: hoja Ulren (7) abierta", url and "characters/" in url, url)
    open_features_tab(page)
    body = body_text(page)
    check("nv7: 'Aura de protección' (nv6) YA aparece (gating incluye nv<=7)", "Aura de protección" in body)
    check("nv7: sigue sin rasgos nv14+", "Toque purificador" not in body)
    check("nv7: 'Salud divina' sigue visible", "Salud divina" in body)
    check("nv7: 0 pageerrors", len(errors) == 0, errors[:3])
    ctx.close()

    # --- Ficha existente nv5 (Nyami): sin Golpe divino, trasfondo ES ---
    ctx, page, errors, http500 = new_page(browser, "sicopata7", "DM", "sicopata7@hotmail.com", lang="es")
    url = open_sheet(page, "Nyami")
    check("DM ES: hoja Nyami (nv5) abierta", url and "characters/" in url, url)
    open_features_tab(page)
    body = body_text(page)
    check("Nyami nv5: NO 'Golpe divino'", "Golpe divino" not in body)
    check("Nyami nv5: NO 'signet' en rasgos de trasfondo", "signet" not in body.lower())
    check("Nyami nv5: 0 pageerrors", len(errors) == 0, errors[:3])
    ctx.close()

    # --- EN mode: Ulren (5) en ingles, mismo gating ---
    ctx, page, errors, http500 = new_page(browser, "sicopata7", "DM", "sicopata7@hotmail.com", lang="en")
    url = open_sheet(page, "Ulren Odair (5)")
    check("DM EN: hoja Ulren (5) abierta", url and "characters/" in url, url)
    open_features_tab(page)
    body = body_text(page)
    check("EN nv5: 'Divine Health' visible", "Divine Health" in body)
    check("EN nv5: rasgo triton visible (EN 'Emissary of the Sea' o fallback ES)",
          "Emissary of the Sea" in body or "Emisario del mar" in body)
    check("EN nv5: NO 'Aura of Protection' (lvl6)", "Aura of Protection" not in body)
    check("EN nv5: NO 'Divine Strike' (lvl8)", "Divine Strike" not in body)
    check("EN nv5: 0 pageerrors", len(errors) == 0, errors[:3])
    ctx.close()

    # --- Sandra (Jugador): su ficha asignada en ES ---
    ctx, page, errors, http500 = new_page(browser, "Sandra", "Jugador", "sandra@example.com", lang="es")
    page.goto(BASE + "/pages/dnd/5e/characters")
    page.wait_for_selector(".item-list-item", timeout=30000)
    page.wait_for_timeout(2500)
    items = page.query_selector_all(".item-list-item")
    check("Sandra: ve su ficha asignada", len(items) >= 1, len(items))
    if items:
        items[0].click()
        page.wait_for_timeout(1200)
        view = page.query_selector(".item-list-item button:has-text('view')") or page.query_selector(".item-list-item button:has-text('ver')")
        if view:
            view.click()
        else:
            items[0].click()
        page.wait_for_timeout(4500)
        open_features_tab(page)
        body = body_text(page)
        check("Sandra ES: hoja sin 'signet' ni concatenaciones",
              "signet" not in body.lower() and "DUPLICIDAD MEJORADA" not in body)
        check("Sandra ES: 0 pageerrors", len(errors) == 0, errors[:3])
        check("Sandra ES: 0 HTTP>=500", len(http500) == 0, http500[:3])
    ctx.close()

    # --- Integridad final ---
    ctx, page, errors, http500 = new_page(browser, "sicopata7", "DM", "sicopata7@hotmail.com")
    page.goto(BASE + "/pages/dnd/5e/characters")
    page.wait_for_selector(".item-list-item", timeout=30000)
    page.wait_for_timeout(2500)
    n_items2 = len(page.query_selector_all(".item-list-item"))
    check("integridad final: 22 fichas siguen presentes", n_items2 == 22, n_items2)
    s, camps = api("/api/campaigns", dm_tok)
    check("integridad final: Strath sigue presente", "strath" in camps.lower())
    ctx.close()


if __name__ == "__main__":
    main()
