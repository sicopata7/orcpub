import json
import re
import subprocess
import sys
import urllib.request
from pathlib import Path

ROOT = Path(r"D:\Users\sicop\Documents\DMV Local\orcpub")
PENDING_PATH = ROOT / "logs" / "pending_translations.json"
SUMMARY_PATH = ROOT / "logs" / "audit_dirty_summary.json"
BATCH_PATH = ROOT / "logs" / "batch_monsters_win.json"
MONSTERS_CLJC = ROOT / "src" / "cljc" / "orcpub" / "dnd" / "e5" / "monsters.cljc"


def run_cmd(args):
    return subprocess.run(args, cwd=str(ROOT), capture_output=True, text=True)


def extract_cljc_snippet(cljc_text, key_str):
    clean_key = key_str.split("/")[-1].lstrip(":")
    m = re.search(r":key\s+:" + re.escape(clean_key) + r"(?![a-zA-Z0-9_-])", cljc_text)
    if not m:
        return ""
    start = cljc_text.rfind("{", 0, m.start())
    if start == -1:
        return ""
    depth, in_str, esc = 0, False, False
    for i in range(start, len(cljc_text)):
        ch = cljc_text[i]
        if in_str:
            if esc:
                esc = False
            elif ch == "\\":
                esc = True
            elif ch == '"':
                in_str = False
        else:
            if ch == '"':
                in_str = True
            elif ch == "{":
                depth += 1
            elif ch == "}":
                depth -= 1
                if depth == 0:
                    return cljc_text[start : i + 1][:2200]
    return ""


def prepare():
    res = run_cmd([sys.executable, "scripts/i18n/audit_dirty_translations.py"])
    if res.returncode != 0:
        print("ERROR audit:", res.stderr)
        sys.exit(1)

    summary = json.loads(SUMMARY_PATH.read_text(encoding="utf-8"))
    pending = json.loads(PENDING_PATH.read_text(encoding="utf-8"))

    rules = [
        ("orcbrew/quick", lambda x: x.get("target") == "orcbrew" and x.get("section") in ("languages", "races", "classes", "spells", "invocations", "backgrounds", "feats"), 350, 48500),
        ("orcbrew/selections", lambda x: x.get("target") == "orcbrew" and x.get("section") == "selections", 350, 48500),
        ("orcbrew/subclasses", lambda x: x.get("target") == "orcbrew" and x.get("section") == "subclasses", 300, 48500),
        ("edn/features", lambda x: x.get("target") == "edn" and x.get("section") == "features", 350, 48500),
        ("other_non_monsters", lambda x: x.get("section") != "monsters", 300, 48500),
        ("edn/monsters", lambda x: x.get("target") == "edn" and x.get("section") == "monsters", 30, 46000),
        ("orcbrew/monsters", lambda x: x.get("target") == "orcbrew" and x.get("section") == "monsters", 150, 48500),
    ]

    chosen_label, chosen_items = "none", []
    cljc_text = MONSTERS_CLJC.read_text(encoding="utf-8") if MONSTERS_CLJC.exists() else ""

    for label, pred, max_count, max_bytes in rules:
        subset = [x for x in pending if pred(x)]
        if not subset:
            continue
        chosen_label = label
        acc = []
        for raw in subset[:max_count]:
            item = dict(raw)
            if label == "edn/monsters" and cljc_text and item.get("key"):
                item["en_cljc"] = extract_cljc_snippet(cljc_text, str(item["key"]))
            trial = ("[\n" + ",\n".join(json.dumps(x, ensure_ascii=False, separators=(",", ":")) for x in (acc + [item])) + "\n]").encode("utf-8")
            if len(trial) > max_bytes and acc:
                break
            acc.append(item)
        chosen_items = acc
        break

    BATCH_PATH.write_text("[\n" + ",\n".join(json.dumps(x, ensure_ascii=False, separators=(",", ":")) for x in chosen_items) + "\n]", encoding="utf-8")
    print(f"PREPARE OK | Total pendientes: {summary.get('total')} | Lote: {chosen_label} ({len(chosen_items)} items, {BATCH_PATH.stat().st_size} bytes)")


def finish():
    res_apply = run_cmd([sys.executable, "scripts/i18n/apply_and_validate_es.py"])
    print(res_apply.stdout.strip())
    if res_apply.returncode != 0:
        print("ERROR apply:", res_apply.stderr)
        sys.exit(1)

    m2 = Path.home() / ".m2" / "repository"
    jars = [str(p) for p in m2.rglob("*.jar") if any(k in p.name for k in ("clojure-1.", "spec.alpha", "core.specs.alpha"))]
    if jars:
        cp = ";".join(jars)
        clj_expr = '(require \'clojure.edn) (doseq [f ["resources/public/i18n/translations_es.edn" "homebrew/all-content-es.orcbrew"]] (clojure.edn/read-string (slurp f)) (println "EDN OK:" f))'
        res_edn = run_cmd(["java", "-cp", cp, "clojure.main", "-e", clj_expr])
        print(res_edn.stdout.strip() or res_edn.stderr.strip())
        if res_edn.returncode != 0:
            sys.exit(1)

    run_cmd([sys.executable, "scripts/i18n/audit_dirty_translations.py"])
    summary = json.loads(SUMMARY_PATH.read_text(encoding="utf-8"))

    try:
        req = urllib.request.Request(
            "http://localhost:18892/api/homebrew/reload-dir",
            data=b"{}",
            headers={"Content-Type": "application/edn", "X-User": "sicopata7"},
            method="POST",
        )
        with urllib.request.urlopen(req, timeout=15) as r:
            print("Reload-dir HTTP:", r.status)
    except Exception as e:
        print("Aviso reload-dir:", e)

    if BATCH_PATH.exists():
        BATCH_PATH.unlink()

    diff = run_cmd(["git", "diff", "--name-only", "resources/public/i18n/translations_es.edn"])
    if diff.stdout.strip():
        run_cmd(["git", "add", "resources/public/i18n/translations_es.edn"])
        run_cmd(["git", "commit", "-m", "Translate and clean up Spanish batch in Windows"])
        print("Git commit creado en develop.")

    print(f"FINISH OK | Pendientes actuales: {summary.get('total')} | Desglose: {summary.get('by_target_section')}")


if __name__ == "__main__":
    mode = sys.argv[1] if len(sys.argv) > 1 else ""
    if mode == "prepare":
        prepare()
    elif mode == "finish":
        finish()
    else:
        print("Uso: python scripts/i18n/batch_cycle.py [prepare|finish]")
        sys.exit(1)



