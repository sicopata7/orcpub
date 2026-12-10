#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Reinicia orcpub oculto (Popen + DEVNULL). Uso: python scripts/i18n/launch_restart.py"""
import os, subprocess
ROOT = r"d:\Users\sicop\Documents\DMV Local\orcpub"
out = open(os.path.join(ROOT, "logs", "restart_gating.log"), "w", encoding="utf-8")
subprocess.Popen(["cmd", "/c", "orcpub.bat", "restart"], cwd=ROOT,
                 stdin=subprocess.DEVNULL, stdout=out, stderr=subprocess.STDOUT,
                 creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
print("restart lanzado oculto -> logs/restart_gating.log")
