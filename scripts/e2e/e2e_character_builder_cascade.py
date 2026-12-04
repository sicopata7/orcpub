# -*- coding: utf-8 -*-
"""E2E: cascada reactiva del constructor de personajes (subrazas, subclases,
ASI/dotes, competencias e indicadores del menu) en ES y EN, tanto al crear un
personaje nuevo como al editar uno existente, + no-regresion de dedup de
objetos y de las 22 fichas de sicopata7.

Uso: python scripts/e2e/e2e_character_builder_cascade.py [--base http://localhost:18892]
"""
import json, subprocess, urllib.request, urllib.error, os, sys, collections, argparse

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
BASE = "http://localhost:18892"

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
    print("== A) API: 22 fichas de sicopata7 ==", flush=True)
    dm = mint("sicopata7", "DM")
    s, chars = req("GET", "/dnd/5e/characters", token=dm)
    n = len(chars) if isinstance(chars, list) else chars
    check("GET /dnd/5e/characters -> 22 fichas intactas", s == 200 and n == 22, (s, n))
    names = []
    if isinstance(chars, list):
        for c in chars:
            nm = c.get("name") or (c.get("values") or {}).get("name") or ""
            names.append(str(nm))
    raw = json.dumps(chars).lower()
    has_ulren = "ulren" in raw or "zephion" in raw
    check("existe ficha Ulren Odair o Zephion para editar", has_ulren, names[:8])
    return dm

def has_text(page, variants):
    body = page.evaluate("document.body.innerText || ''")
    low = body.lower()
    return any(v.lower() in low for v in variants)

def section_titles(page):
    return page.eval_on_selector_all(
        "span.m-l-5.f-s-18.f-w-b", "els => els.map(e => e.textContent.trim())")

def option_labels(page):
    return page.eval_on_selector_all(
        "div.p-10.b-1 span.f-w-b", "els => els.map(e => e.textContent.trim())")

def set_lang(page, lang):
    # localStorage solo existe en un documento real: navegar primero a la app
    page.goto(BASE + "/")
    page.wait_for_timeout(1500)
    page.evaluate("localStorage.setItem('orcpub_lang', %s)" % json.dumps(lang))

def click_tab(page, variants):
    for v in variants:
        loc = page.locator("div.p-5.pointer", has_text=v)
        if loc.count():
            loc.first.click()
            page.wait_for_timeout(1500)
            return True
    return False

def fase_nuevo(page, lang, errors):
    tag = lang.upper()
    set_lang(page, lang)
    page.goto(BASE + "/pages/dnd/5e/character-builder")
    page.wait_for_timeout(4000)
    check("[%s] constructor carga (columna de opciones)" % tag,
          page.locator("#options-column").count() > 0)

    # --- Raza con subrazas: pestaña Raza / Race ---
    click_tab(page, ["Raza", "Race"])
    chosen = None
    for el in page.locator("div.p-10.b-1").all():
        sp = el.locator("span.f-w-b")
        if sp.count():
            t = sp.first.inner_text().strip().lower()
            if t in ("elf", "elfo"):
                chosen = el
                break
    check("[%s] opción Elfo/Elf visible en pestaña Raza" % tag, chosen is not None)
    if chosen:
        chosen.click()
        page.wait_for_timeout(2000)
    titles = [t.lower() for t in section_titles(page)]
    check("[%s] aparece selector Subraza/Subrace tras elegir Elfo" % tag,
          any("subrace" in t or "subraza" in t for t in titles), titles[:12])
    subrace_opts = [o for o in option_labels(page)
                    if ("elf" in o.lower() or "elfo" in o.lower()
                        or o.lower() in ("custom", "personalizada"))]
    check("[%s] subrazas listadas (>=2)" % tag, len(subrace_opts) >= 2, subrace_opts[:6])
    badges = page.eval_on_selector_all("span.bg-red", "els => els.map(e => e.textContent.trim())")
    check("[%s] indicador numérico del menú visible (badge rojo)" % tag,
          any(b == "1" for b in badges), badges[:6])

    # --- Clase Guerrero a nivel 5: pestaña Clase ---
    click_tab(page, ["Clase / Nivel", "Class / Level", "Clase", "Class"])
    page.wait_for_timeout(1000)
    cls_sel = page.locator("select.builder-option-dropdown").first
    opts = cls_sel.locator("option").all_inner_texts()
    fighter_val = None
    for op in cls_sel.locator("option").all():
        t = op.inner_text().strip().lower()
        v = op.get_attribute("value")
        if "fighter" in t or "guerrero" in t:
            fighter_val = v
            break
    check("[%s] opción Guerrero/Fighter en desplegable de clase" % tag, fighter_val is not None, opts[:8])
    if fighter_val:
        cls_sel.select_option(value=fighter_val)
        page.wait_for_timeout(2500)
    lvl_sel = page.locator("select.builder-option-dropdown:has(option[value='level-5'])").first
    lvl_sel.select_option(value="level-5")
    page.wait_for_timeout(2500)
    titles = [t.lower() for t in section_titles(page)]
    check("[%s] nivel 5 despliega Estilo de combate/Fighting Style" % tag,
          any("fighting style" in t or "estilo de combate" in t for t in titles), titles[:14])
    check("[%s] nivel 5 despliega Arquetipo marcial/Martial Archetype (subclase)" % tag,
          any("martial archetype" in t or "arquetipo" in t for t in titles), titles[:14])

    # --- ASI / Dote: pestaña Ability Scores / Feats ---
    click_tab(page, ["Ability Scores / Feats", "Puntuaciones de característica", "Características"])
    page.wait_for_timeout(1500)
    titles = [t.lower() for t in section_titles(page)]
    check("[%s] aparece Mejora de característica o Dote / ASI or Feat" % tag,
          any("ability score improvement" in t or "mejora de característica" in t for t in titles),
          titles[:14])
    opts = [o.lower() for o in option_labels(page)]
    check("[%s] ASI/Dote permite elegir subir característica O una Dote (Feat)" % tag,
          any("ability score improvement" in o or "mejora de característica" in o for o in opts)
          and any(o.strip() in ("feat", "dote") for o in opts), opts[:10])

    # --- Competencias: pestaña Proficiencies ---
    click_tab(page, ["Competencias", "Proficiencies"])
    page.wait_for_timeout(1500)
    titles = [t.lower() for t in section_titles(page)]
    n_opts = len(option_labels(page))
    check("[%s] aparecen Competencias (Skill Proficiency) con opciones" % tag,
          any("skill proficiency" in t or "competencia" in t for t in titles) and n_opts >= 5,
          (titles[:10], n_opts))

def fase_editar(page, lang, errors):
    tag = lang.upper()
    set_lang(page, lang)
    page.goto(BASE + "/pages/dnd/5e/characters")
    page.wait_for_selector(".item-list-item", timeout=30000)
    page.wait_for_timeout(2500)
    target = None
    for el in page.locator(".item-list-item").all():
        t = el.inner_text().lower()
        if "ulren" in t or "zephion" in t:
            target = el
            break
    check("[%s] ficha Ulren/Zephion listada para editar" % tag, target is not None)
    if target is None:
        return
    edit = target.locator("button:has-text('Editar'), button:has-text('edit')")
    if edit.count():
        edit.first.click()
    else:
        target.click()
        page.wait_for_timeout(1200)
        e2 = page.locator("button:has-text('Editar'), button:has-text('edit')")
        if e2.count():
            e2.first.click()
    page.wait_for_url("**/character-builder**", timeout=20000)
    page.wait_for_timeout(4000)
    check("[%s] ficha existente carga en el constructor" % tag,
          page.locator("#options-column").count() > 0)
    click_tab(page, ["Clase / Nivel", "Class / Level", "Clase", "Class"])
    page.wait_for_timeout(1200)
    lvl = page.locator("select.builder-option-dropdown:has(option[value='level-5'])")
    if lvl.count():
        lvl.first.select_option(value="level-5")
        page.wait_for_timeout(2500)
        titles = [t.lower() for t in section_titles(page)]
        subcls = ("arquetipo", "martial archetype", "sacred oath", "sagrada", "sagrado",
                  "primal path", "senda", "tradición", "monastic tradition", "archetype",
                  "ability score improvement", "mejora")
        check("[%s] al editar: cambiar nivel despliega subclase/ASI" % tag,
              any(any(s in t for s in subcls) for t in titles), titles[:12])
    else:
        check("[%s] al editar: selector de nivel presente" % tag, False, "no level-5 option")

def fase_dedup(page, lang, errors):
    tag = lang.upper()
    set_lang(page, lang)
    page.goto(BASE + "/pages/dnd/5e/magic-items")
    page.wait_for_selector(".item-list-item", timeout=30000)
    page.wait_for_timeout(1000)
    names = page.eval_on_selector_all(
        ".item-list-item span.f-s-24.f-w-b", "els => els.map(e => e.textContent.trim())")
    dups = [n for n, k in collections.Counter(names).items() if k > 1]
    check("[%s] compendio Objetos: 0 duplicados (%d items)" % (tag, len(names)), not dups, dups[:5])

def fase_ui(dm):
    print("== B) UI Playwright: cascada del constructor ES y EN ==", flush=True)
    from playwright.sync_api import sync_playwright
    edn = ('{:token "%s" :user-data {:username "sicopata7" :email "sicopata7@hotmail.com"'
           ' :send-updates? false :following [] :role "DM"}}' % dm)
    with sync_playwright() as p:
        browser = p.chromium.launch()
        errors = []
        page = browser.new_context().new_page()
        page.on("pageerror", lambda e: errors.append(str(e)))
        page.add_init_script("localStorage.setItem('user', %s)" % json.dumps(edn))
        fase_nuevo(page, "es", errors)
        fase_nuevo(page, "en", errors)
        fase_editar(page, "es", errors)
        fase_dedup(page, "es", errors)
        fase_dedup(page, "en", errors)
        check("0 pageerrors en todo el flujo", not errors, errors[:3])
        browser.close()

def main():
    global BASE
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default=BASE)
    BASE = ap.parse_args().base
    dm = fase_api()
    fase_ui(dm)
    print("== RESUMEN: %d/%d PASS ==" % (sum(RESULTS), len(RESULTS)), flush=True)
    sys.exit(0 if all(RESULTS) else 1)

if __name__ == "__main__":
    main()

