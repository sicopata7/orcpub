#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Lanza la validacion EDN con lein en segundo plano (Popen + DEVNULL, nunca
capture_output sobre procesos que heredan pipes). Escribe logs/validate_edn_out.txt."""
import os, subprocess
ROOT = r"d:\Users\sicop\Documents\DMV Local\orcpub"
out = open(os.path.join(ROOT, "logs", "validate_edn_out.txt"), "w", encoding="utf-8")
subprocess.Popen(
    ["C:\\bin\\lein.bat", "run", "-m", "clojure.main", "scripts/i18n/validate_edn.clj"],
    cwd=ROOT, stdin=subprocess.DEVNULL, stdout=out, stderr=subprocess.STDOUT,
    creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
print("lanzando lein en segundo plano...")
