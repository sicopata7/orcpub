#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Chequea balance de parens/brackets/braces (string-aware, ; comments) en archivos clj.
Uso: python scripts/i18n/parens.py <archivo...>"""
import sys

def check(path):
    txt = open(path, encoding="utf-8", errors="replace").read()
    stack = []
    i = 0
    pairs = {')': '(', ']': '[', '}': '{'}
    line = 1
    while i < len(txt):
        c = txt[i]
        if c == "\n":
            line += 1
        elif c == ";":
            j = txt.find("\n", i)
            i = len(txt) if j < 0 else j
            continue
        elif c == '"':
            j = i + 1
            while j < len(txt):
                if txt[j] == "\\":
                    j += 2
                    continue
                if txt[j] == '"':
                    break
                j += 1
            i = j
        elif c == "\\":  # char literal
            i += 2
            continue
        elif c in "([{":
            stack.append((c, line))
        elif c in ")]}":
            if not stack or stack[-1][0] != pairs[c]:
                return "DESBALANCE en linea %d: cierra %r pero pila top=%r" % (line, c, stack[-1] if stack else None)
            stack.pop()
        i += 1
    if stack:
        return "SIN CERRAR: %r" % (stack[-3:],)
    return "OK"

for p in sys.argv[1:]:
    print(p, "->", check(p))
