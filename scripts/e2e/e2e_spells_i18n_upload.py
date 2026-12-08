# -*- coding: utf-8 -*-
"""E2E (API + Playwright) para las fases del prompt maestro:
  1. Hechizos de subclase/raza y fichas guardadas (string vs keyword).
  2. Traduccion ES de rasgos de clase por nivel y dotes.
  3. Subida de imagen de personaje al servidor (/api/characters/upload-image).
  4. Integridad: 0 pageerrors, 0 HTTP>=500, 22 fichas sicopata7, 8 usuarios,
     campana Strath intactos.

Ejecutar desde la raiz:  python scripts/e2e/e2e_spells_i18n_upload.py
"""
import base64, json, os, subprocess, sys, urllib.request, urllib.error

sys.stdout.reconfigure(encoding="utf-8", errors="replace")
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
BASE = "http://localhost:18892"
OUT = os.path.join(ROOT, "logs", "e2e_spells_i18n_upload.txt")
UPLOADS = os.path.join(ROOT, "uploads", "characters")

results = []
def check(name, cond, extra=""):
    results.append((name, bool(cond)))
    print(("PASS " if cond else "FAIL ") + name + ((" | " + str(extra)[:240]) if extra else ""), flush=True)

def mint(user, role):
    out = subprocess.run([sys.executable, os.path.join(ROOT, "scripts", "mint_token.py"), user, role],
                         capture_output=True, text=True)
    return out.stdout.strip()

def req(method, path, token=None, body=None, json_body=None, raw=None, ctype=None, extra_headers=None):
    data, headers = None, {}
    if json_body is not None:
        data = json.dumps(json_body).encode()
        headers["Content-Type"] = "application/json"
    elif raw is not None:
        data = raw
        headers["Content-Type"] = ctype or "application/octet-stream"
    elif body is not None:
        data = body if isinstance(body, bytes) else body.encode()
        headers["Content-Type"] = "application/transit+json"
    if token:
        headers["Authorization"] = "Bearer " + token
    headers.setdefault("Accept", "application/json")
    if extra_headers:
        headers.update(extra_headers)
    r = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(r) as resp:
            return resp.status, resp.read(), dict(resp.headers)
    except urllib.error.HTTPError as e:
        return e.code, e.read(), dict(e.headers)

def get_json(path, token):
    s, b, h = req("GET", path, token=token)
    try:
        return s, json.loads(b.decode("utf-8", "replace"))
    except Exception:
        return s, b[:200]

def login(user, password):
    s, b, _ = req("POST", "/login", json_body={"username": user, "password": password})
    if s == 200:
        try:
            return json.loads(b.decode())["token"]
        except Exception:
            return None
    return None

# PNG 1x1 valido (magic bytes reales)
PNG_1PX = base64.b64decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==")


def api_integrity(dm_tok):
    print("=== API: integridad ===", flush=True)
    s, lst = get_json("/dnd/5e/characters", dm_tok)
    chars = lst if isinstance(lst, list) else []
    check("GET /dnd/5e/characters (DM) -> 200 con 22 fichas", s == 200 and len(chars) == 22, (s, len(chars)))
    s, users = get_json("/api/users", dm_tok)
    users = users if isinstance(users, list) else []
    check("GET /api/users -> 8 usuarios", s == 200 and len(users) == 8, (s, len(users)))
    s, camps = get_json("/api/campaigns", dm_tok)
    camps = camps if isinstance(camps, list) else []
    check("campana Strath intacta", s == 200 and any("strath" in (c.get("name") or "").lower() for c in camps),
          [c.get("name") for c in camps])
    s, sums = get_json("/dnd/5e/character-summaries", dm_tok)
    sums = sums if isinstance(sums, list) else []
    ancients = [c for c in sums if "ancients" in json.dumps(c).lower()]
    # preferir la de mayor nivel (los conjuros de juramento nivel 2 llegan a niv. 5)
    def lvl(c):
        try:
            return max((cl.get("level") or 0) for cl in c.get("classes", []))
        except Exception:
            return 0
    pal = max(ancients, key=lvl) if ancients else None
    check("existe ficha paladin Oath of the Ancients (nivel >= 5 para Misty Step/Moonbeam)",
          pal is not None and lvl(pal) >= 5, (pal or {}).get("character-name") if isinstance(pal, dict) else pal)
    if pal:
        blob0 = json.dumps(pal)
        import re as _re
        m = _re.search(r'"id"\s*:\s*(\d+)\s*,\s*"player"', blob0) or _re.search(r'db/id\D+(\d+)', blob0)
        fid = m.group(1) if m else None
        if fid:
            s, full = get_json("/dnd/5e/characters/%s" % fid, dm_tok)
            blob = json.dumps(full)
            check("ficha ancients carga con sacred-oath/oath-of-the-ancients (string o keyword)",
                  s == 200 and ("sacred-oath" in blob or "oath-of-the-ancients" in blob), s)
        pal = dict(pal) if isinstance(pal, dict) else {"_blob": blob0, "db/id": fid}
    return pal


def api_upload(dm_tok, sandra_tok):
    print("=== API: subida de imagen ===", flush=True)
    uploaded = []
    s, b, _ = req("POST", "/api/characters/upload-image",
                  json_body={"filename": "foto.png", "data-base64": base64.b64encode(PNG_1PX).decode()},
                  token=dm_tok)
    url = None
    if s == 200:
        try:
            url = json.loads(b.decode()).get("url")
        except Exception:
            pass
    check("POST upload PNG valida (DM) -> 200 {:url /api/uploads/characters/...}",
          s == 200 and bool(url) and url.startswith("/api/uploads/characters/"), (s, b[:120]))
    if url:
        uploaded.append(url)
        check("fichero guardado en uploads/characters/",
              os.path.exists(os.path.join(UPLOADS, os.path.basename(url))))
        s2, b2, h2 = req("GET", url)
        check("GET imagen subida -> 200 image/png + cache",
              s2 == 200 and h2.get("Content-Type") == "image/png" and "max-age" in (h2.get("Cache-Control") or ""),
              (s2, h2.get("Content-Type"), h2.get("Cache-Control")))
        check("bytes identicos a los subidos", b2 == PNG_1PX, len(b2))
    jpg = b"\xff\xd8\xff\xe0" + b"\x00" * 100
    s, b, _ = req("POST", "/api/characters/upload-image",
                  json_body={"filename": "sandra.jpg", "data-base64": base64.b64encode(jpg).decode()},
                  token=sandra_tok)
    check("POST upload JPG valida (Jugador Sandra) -> 200", s == 200, (s, b[:120]))
    if s == 200:
        url2 = json.loads(b.decode())["url"]
        uploaded.append(url2)
        s2, b2, h2 = req("GET", url2)
        check("GET imagen de Sandra -> 200 image/jpeg", s2 == 200 and h2.get("Content-Type") == "image/jpeg",
              (s2, h2.get("Content-Type")))
    s, b, _ = req("POST", "/api/characters/upload-image",
                  json_body={"filename": "x.txt", "data-base64": base64.b64encode(b"hola").decode()}, token=dm_tok)
    check("extension no permitida -> 400", s == 400, (s, b[:100]))
    s, b, _ = req("POST", "/api/characters/upload-image",
                  json_body={"filename": "x.png", "data-base64": base64.b64encode(b"not an image").decode()}, token=dm_tok)
    check("magic bytes invalidos -> 400", s == 400, (s, b[:100]))
    big = base64.b64encode(b"\x89PNG\r\n\x1a\n" + b"\x00" * (5 * 1024 * 1024 + 10)).decode()
    s, b, _ = req("POST", "/api/characters/upload-image",
                  json_body={"filename": "big.png", "data-base64": big}, token=dm_tok)
    check(">5 MB -> 400", s == 400, (s, b[:100]))
    s, b, _ = req("POST", "/api/characters/upload-image",
                  json_body={"filename": "x.png", "data-base64": base64.b64encode(PNG_1PX).decode()})
    check("sin auth -> 401", s == 401, s)
    s, b, _ = req("GET", "/api/uploads/characters/..%2F..%2Fproject.clj")
    check("GET traversal -> 400", s == 400, s)
    s, b, _ = req("GET", "/api/uploads/characters/no-existe.png")
    check("GET inexistente -> 404", s == 404, s)
    s, b, _ = req("POST", "/api/characters/upload-image", raw=PNG_1PX, ctype="image/png", token=dm_tok)
    check("body crudo sin x-file-name -> 400", s == 400, s)
    s, b, _ = req("POST", "/api/characters/upload-image", raw=PNG_1PX, ctype="image/png", token=dm_tok,
                  extra_headers={"x-file-name": "raw.png"})
    ok_raw = False
    if s == 200:
        try:
            ok_raw = json.loads(b.decode()).get("url", "").startswith("/api/uploads/characters/")
            uploaded.append(json.loads(b.decode())["url"])
        except Exception:
            pass
    check("body crudo con x-file-name -> 200 {:url}", s == 200 and ok_raw, (s, b[:100]))
    return uploaded


def api_i18n():
    print("=== API: i18n ES servido ===", flush=True)
    s, b, _ = req("GET", "/i18n/translations_es.edn")
    txt = b.decode("utf-8", "replace")


def ui_tests(dm_tok, pal):
    from playwright.sync_api import sync_playwright
    print("=== UI Playwright (ES + EN) ===", flush=True)
    edn = '{:token "%s" :user-data {:username "sicopata7" :email "dm@example.com" :send-updates? false :following [] :role "DM"}}' % dm_tok
    errors, http500 = [], []
    fid = None
    if pal:
        import re as _re
        blob0 = json.dumps(pal)
        m = _re.search(r'"id"\s*:\s*(\d+)\s*,\s*"player"', blob0) or _re.search(r'db/id\D+(\d+)', blob0)
        fid = m.group(1) if m else (pal.get("db/id") if isinstance(pal, dict) else None)
    with sync_playwright() as p:
        browser = p.chromium.launch()
        # --- SES (ES por defecto) ---
        ctx = browser.new_context()
        page = ctx.new_page()
        page.on("pageerror", lambda e: errors.append(str(e)))
        page.on("response", lambda r: http500.append((r.status, r.url)) if r.status >= 500 else None)
        page.add_init_script("localStorage.setItem('user', %s); localStorage.setItem('orcpub_lang', 'es');" % json.dumps(edn))
        if fid:
            page.goto(BASE + "/pages/dnd/5e/characters/%s" % fid)
            page.wait_for_timeout(7000)
            for sel in ('[class*="b-b-2"]:has-text("CONJUROS")', 'text=Conjuros', "text=Spells"):
                try:
                    page.locator(sel).first.click(timeout=3000)
                    break
                except Exception:
                    pass
            page.wait_for_timeout(4000)
            body = page.inner_text("body")
            check("ES: ficha Ancients nivel 5 muestra 'Paso brumoso' (Misty Step)",
                  "Paso brumoso" in body, [l for l in body.split("\n") if "brumoso" in l.lower() or "misty" in l.lower()][:5])
            check("ES: ficha Ancients nivel 5 muestra Luz/Rayo de luna (Moonbeam)",
                  ("Luz de luna" in body) or ("Rayo de luna" in body),
                  [l for l in body.split("\n") if "luna" in l.lower() or "moonbeam" in l.lower()][:5])
            for sel in ('[class*="b-b-2"]:has-text("RASGOS")', "text=Rasgos", "text=Features"):
                try:
                    page.locator(sel).first.click(timeout=3000)
                    break
                except Exception:
                    pass
            page.wait_for_timeout(2500)
            body = page.inner_text("body")
            check("ES: rasgos de clase en espanol (Sentido divino/Furia/Impulso de accion)",
                  any(k in body for k in ("Sentido divino", "Furia", "Impulso de acci", "Aura de protecci")),
                  [l for l in body.split("\n") if any(k in l for k in ("divino", "Furia", "acci"))][:5])
        else:
            check("ES: hay ficha Ancients para probar en UI", False)
        # --- EN ---
        ctx2 = browser.new_context()
        page2 = ctx2.new_page()
        page2.on("pageerror", lambda e: errors.append(str(e)))
        page2.on("response", lambda r: http500.append((r.status, r.url)) if r.status >= 500 else None)
        page2.add_init_script("localStorage.setItem('user', %s); localStorage.setItem('orcpub_lang', 'en');" % json.dumps(edn))
        if fid:
            page2.goto(BASE + "/pages/dnd/5e/characters/%s" % fid)
            page2.wait_for_timeout(7000)
            for sel in ('[class*="b-b-2"]:has-text("Spells")', "text=Spells", "text=Conjuros"):
                try:
                    page2.locator(sel).first.click(timeout=3000)
                    break
                except Exception:
                    pass
            page2.wait_for_timeout(4000)
            body2 = page2.inner_text("body")
            check("EN: vuelve a ingles (Misty Step / Moonbeam)", "Misty Step" in body2 or "Moonbeam" in body2,
                  [l for l in body2.split("\n") if "misty" in l.lower() or "moonbeam" in l.lower()][:5])
        # --- subida de imagen desde el constructor (nuevo personaje) ---
        page3 = ctx.new_page()
        page3.on("pageerror", lambda e: errors.append(str(e)))
        page3.on("response", lambda r: http500.append((r.status, r.url)) if r.status >= 500 else None)
        page3.add_init_script("localStorage.setItem('user', %s); localStorage.setItem('orcpub_lang', 'es');" % json.dumps(edn))
        page3.goto(BASE + "/pages/dnd/5e/character-builder")
        page3.wait_for_timeout(8000)
        # ir a la pestana Description/Descripcion donde esta el componente de imagen
        for sel in ("text=DESCRIPCIÓN", "text=Descripci", "text=Description"):
            try:
                page3.locator(sel).first.click(timeout=3000)
                break
            except Exception:
                pass
        page3.wait_for_timeout(3000)
        body3 = page3.inner_text("body")
        check("constructor ES muestra boton 'Subir imagen' (pestana Description)",
              "subir imagen" in body3.lower(),
              [l for l in body3.split("\n") if "imagen" in l.lower()][:8])
        png_path = os.path.join(ROOT, "logs", "e2e_test_img.png")
        with open(png_path, "wb") as f:
            f.write(PNG_1PX)
        try:
            page3.wait_for_selector("#character-image-file-input", state="attached", timeout=20000)
            inp = page3.locator("#character-image-file-input")
            inp.set_input_files(png_path)
            page3.wait_for_timeout(4000)
            imgs = page3.eval_on_selector_all(
                "img.image-character-thumbnail",
                "els => els.map(e => e.getAttribute('src'))")
            check("tras subir, la miniatura usa /api/uploads/characters/...",
                  any(s and s.startswith("/api/uploads/characters/") for s in imgs), imgs)
            if imgs and any(s and s.startswith("/api/uploads/") for s in imgs):
                src = next(s for s in imgs if s and s.startswith("/api/uploads/"))
                s4, b4, h4 = req("GET", src)
                check("la imagen subida responde 200 image/png (vista DM)", s4 == 200 and h4.get("Content-Type") == "image/png",
                      (s4, h4.get("Content-Type")))
        except Exception as e:
            check("input de subida de imagen presente en el constructor", False, repr(e)[:160])
        os.path.exists(png_path) and os.remove(png_path)
        browser.close()
    check("0 pageerrors en UI", len(errors) == 0, errors[:3])
    check("0 respuestas HTTP >= 500 en UI", len(http500) == 0, http500[:3])

def main():
    dm_tok = mint("sicopata7", "DM")
    sandra_tok = login("Sandra", "Kk5RFeCFHrAG") or mint("Sandra", "Jugador")
    check("tokens listos (DM mint + Sandra login/mint)", bool(dm_tok) and bool(sandra_tok))
    pal = api_integrity(dm_tok)
    uploaded = api_upload(dm_tok, sandra_tok)
    api_i18n()
    try:
        ui_tests(dm_tok, pal)
    except Exception as e:
        import traceback
        traceback.print_exc()
        check("UI Playwright sin excepcion", False, repr(e)[:200])
    removed = 0
    if os.path.isdir(UPLOADS):
        for f in os.listdir(UPLOADS):
            if f != ".gitkeep":
                try:
                    os.remove(os.path.join(UPLOADS, f))
                    removed += 1
                except OSError:
                    pass
    print("limpieza uploads E2E: %d ficheros borrados" % removed, flush=True)
    fails = [n for n, ok in results if not ok]
    print("\n==== RESUMEN: %d checks, %d FAIL ====" % (len(results), len(fails)), flush=True)
    for n in fails:
        print("  FAIL:", n, flush=True)
    with open(OUT, "w", encoding="utf-8") as f:
        for n, ok in results:
            f.write(("PASS " if ok else "FAIL ") + n + "\n")
    sys.exit(1 if fails else 0)


if __name__ == "__main__":
    main()

    check("GET /i18n/translations_es.edn -> 200", s == 200, s)
    check("overlay ES contiene :moonbeam y :misty-step", ":moonbeam" in txt and ":misty-step" in txt)
    s, b, _ = req("GET", "/js/compiled/out/orcpub/character_builder.js")
    check("JS compilado incluye 'Subir imagen'", "Subir imagen" in b.decode("utf-8", "replace"))

PNG_1PX = base64.b64decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==")
