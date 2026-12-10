#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Lanza 'lein fig:build' en segundo plano (Popen + DEVNULL) escribiendo en
logs/fig_build_level_gating.log. Uso: python scripts/i18n/launch_fig_build.py"""
import os, subprocess
ROOT = r"d:\Users\sicop\Documents\DMV Local\orcpub"
out = open(os.path.join(ROOT, "logs", "fig_build_level_gating.log"), "w", encoding="utf-8")
subprocess.Popen(["C:\\bin\\lein.bat", "fig:build"], cwd=ROOT,
                 stdin=subprocess.DEVNULL, stdout=out, stderr=subprocess.STDOUT,
                 creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
print("fig:build lanzado en segundo plano -> logs/fig_build_level_gating.log")
