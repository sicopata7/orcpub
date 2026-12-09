#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Parser EDN minimo con arbol de spans, compartido por los scripts i18n.

Soporta: mapas {}, vectores [], listas (), conjuntos #{}, keywords :foo,
strings con escapes, numeros, true/false/nil, simbolos, comentarios ;; y #_.

API:
  parse(text)       -> (valor, pos_final)
  parse_tree(text)  -> Node (arbol con spans start/end; en strings end incluye
                       la comilla de cierre)
  Node.kind: 'map','vec','list','set','str','kw','num','sym','bool','nil'
  Node.value (hojas), .children (colecciones), .pairs (mapas)
"""
import re

__all__ = ["parse", "parse_tree", "parse_all", "EDNError", "Keyword", "Symbol",
           "Node", "edn_quote"]


class EDNError(Exception):
    pass


class Keyword(str):
    __slots__ = ()

    def __repr__(self):
        return ":" + str(self)


class Symbol(str):
    __slots__ = ()


_TOKEN_RE = re.compile(r"""
    (?P<ws>[\s,]+)
  | (?P<comment>;[^\n]*)
  | (?P<string>"(?:[^"\\]|\\.)*")
  | (?P<keyword>:[^\s\{\}\[\]\(\)",;]+)
  | (?P<number>[+-]?\d+(?:\.\d+)?(?:/[0-9]+)?[MN]?)
  | (?P<symbol>[^\s\{\}\[\]\(\)",;:]+)
""", re.VERBOSE)

_ESCAPES = {"n": "\n", "t": "\t", "r": "\r", '"': '"', "\\": "\\", "b": "\b", "f": "\f"}


def _unescape(s):
    out = []
    i = 0
    while i < len(s):
        c = s[i]
        if c == "\\" and i + 1 < len(s):
            n = s[i + 1]
            out.append(_ESCAPES.get(n, n))
            i += 2
        else:
            out.append(c)
            i += 1
    return "".join(out)


def edn_quote(s):
    """Serializa un string python como literal EDN (con comillas)."""
    return '"' + (s.replace("\\", "\\\\").replace('"', '\\"')
                    .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t")) + '"'


class Node:
    __slots__ = ("kind", "value", "start", "end", "children", "pairs")

    def __init__(self, kind, value=None, start=0, end=0, children=None, pairs=None):
        self.kind = kind
        self.value = value
        self.start = start
        self.end = end
        self.children = children or []
        self.pairs = pairs or []

    def to_value(self):
        if self.kind == "map":
            return {k.to_value(): v.to_value() for k, v in self.pairs}
        if self.kind in ("vec", "list"):
            return [c.to_value() for c in self.children]
        if self.kind == "set":
            return {c.to_value() for c in self.children}
        return self.value

    def __repr__(self):
        return "Node(%s, %r)" % (self.kind, self.value)


class _Parser:
    def __init__(self, text):
        self.text = text
        self.pos = 0
        self.n = len(text)

    def _skip_trivia(self):
        while self.pos < self.n:
            c = self.text[self.pos]
            if c in " \t\r\n,":
                self.pos += 1
            elif c == ";":
                j = self.text.find("\n", self.pos)
                self.pos = self.n if j < 0 else j + 1
            elif c == "#" and self.pos + 1 < self.n and self.text[self.pos + 1] == "_":
                self.pos += 2
                self._skip_trivia()
                self._value()
            else:
                return

    def _value(self):
        self._skip_trivia()
        if self.pos >= self.n:
            raise EDNError("EOF inesperado en %d" % self.pos)
        start = self.pos
        c = self.text[self.pos]
        if c == "{":
            return self._map(start)
        if c == "[":
            return self._vector(start)
        if c == "(":
            return self._list(start)
        if c == "#" and self.pos + 1 < self.n and self.text[self.pos + 1] == "{":
            return self._set(start)
        if c == '"':
            return self._string(start)
        m = _TOKEN_RE.match(self.text, self.pos)
        if not m:
            raise EDNError("token invalido en %d: %r" % (self.pos, self.text[self.pos:self.pos + 40]))
        self.pos = m.end()
        kind = m.lastgroup
        tok = m.group()
        if kind == "keyword":
            return Node("kw", Keyword(tok[1:]), start, self.pos)
        if kind == "number":
            t = tok.rstrip("MN")
            if "/" in t:
                a, b = t.split("/")
                val = (int(a), int(b))
            elif "." in t:
                val = float(t)
            else:
                val = int(t)
            return Node("num", val, start, self.pos)
        if tok == "true":
            return Node("bool", True, start, self.pos)
        if tok == "false":
            return Node("bool", False, start, self.pos)
        if tok == "nil":
            return Node("nil", None, start, self.pos)
        return Node("sym", Symbol(tok), start, self.pos)

    def _string(self, start):
        m = _TOKEN_RE.match(self.text, self.pos)
        if not m or m.lastgroup != "string":
            raise EDNError("string esperado en %d" % self.pos)
        self.pos = m.end()
        return Node("str", _unescape(m.group()[1:-1]), start, self.pos)

    def _coll(self, start, open_len, close_c, kind, is_map=False):
        self.pos += open_len
        children = []
        pairs = []
        while True:
            self._skip_trivia()
            if self.pos >= self.n:
                raise EDNError("sin cierre %r en %d" % (close_c, self.pos))
            if self.text[self.pos] == close_c:
                self.pos += 1
                if is_map:
                    if len(children) % 2:
                        raise EDNError("mapa impar en %d" % start)
                    for i in range(0, len(children), 2):
                        pairs.append((children[i], children[i + 1]))
                return Node(kind, None, start, self.pos, children=children, pairs=pairs)
            children.append(self._value())

    def _map(self, start):
        return self._coll(start, 1, "}", "map", is_map=True)

    def _vector(self, start):
        return self._coll(start, 1, "]", "vec")

    def _list(self, start):
        return self._coll(start, 1, ")", "list")

    def _set(self, start):
        return self._coll(start, 2, "}", "set")


def parse_tree(text):
    """Parsea el primer valor EDN de `text` como arbol de nodos."""
    return _Parser(text)._value()


def parse(text):
    """Parsea el primer valor EDN de `text`. Devuelve (valor, pos_final)."""
    p = _Parser(text)
    node = p._value()
    return node.to_value(), p.pos


def parse_all(text):
    """Parsea todos los valores EDN de `text`."""
    p = _Parser(text)
    out = []
    while True:
        p._skip_trivia()
        if p.pos >= p.n:
            break
        out.append(p._value().to_value())
    return out
