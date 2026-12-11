#!/usr/bin/env python3
import json
from pathlib import Path

root = Path(__file__).resolve().parents[2]
pending = json.loads((root / "logs/pending_translations.json").read_text(encoding="utf-8"))
player = [x for x in pending if "monster" not in x.get("section", "") and not (x.get("target") == "edn" and x.get("section") == "features")]
batch = []
for entry in player:
    candidate = batch + [entry]
    if len(candidate) > 80 or len(json.dumps(candidate, ensure_ascii=False, indent=1).encode("utf-8")) > 35 * 1024:
        break
    batch = candidate
(root / "logs/batch_oracle.json").write_text(json.dumps(batch, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
print(f"{len(batch)} entradas guardadas en logs/batch_oracle.json")
