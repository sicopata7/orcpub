#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Lanza el E2E en segundo plano (Popen+DEVNULL). Uso: python scripts/i18n/launch_e2e.py [logname]"""
import os, subprocess, sys
ROOT = r"d:\Users\sicop\Documents\DMV Local\orcpub"
log = sys.argv[1] if len(sys.argv) > 1 else "e2e_gating_run4.txt"
out = open(os.path.join(ROOT, "logs", log), "w", encoding="utf-8")
subprocess.Popen(["python", "scripts/e2e/e2e_level_gating_features.py"], cwd=ROOT,
                 stdin=subprocess.DEVNULL, stdout=out, stderr=subprocess.STDOUT,
                 creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
print("e2e lanzado -> logs/" + log)
