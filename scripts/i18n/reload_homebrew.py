#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""POST /api/homebrew/reload-dir con token DM recien minteado."""
import json, os, subprocess, sys, urllib.request

ROOT = r"d:\Users\sicop\Documents\DMV Local\orcpub"
tok = subprocess.run([sys.executable, os.path.join(ROOT, "scripts", "mint_token.py"),
                      "sicopata7", "DM", "5"], capture_output=True, text=True).stdout.strip()
req = urllib.request.Request(
    "http://localhost:18892/api/homebrew/reload-dir",
    data=b"{}", method="POST",
    headers={"Authorization": "Bearer " + tok, "Content-Type": "application/json"})
try:
    with urllib.request.urlopen(req, timeout=90) as r:
        body = r.read().decode("utf-8", "replace")
        print("status", r.status)
        print(body[:600])
except urllib.error.HTTPError as e:
    print("HTTP", e.code, e.read().decode("utf-8", "replace")[:600])
