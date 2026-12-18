#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Detectores de traducciones corruptas (PDF/OCR + spanglish + sin traducir).

Compartido por audit_dirty_translations.py (auditoria) y
apply_and_validate_es.py (validacion previa a la inyeccion).

Razones: "pdf_garbage", "spanglish", "untranslated_srd".
"""
import re

# Palabras funcionales inglesas (del prompt + frecuentes en el SRD de 5e).
# Nota: se excluyen palabras que colisionan con formas verbales españolas comunes:
# "has" (2ª pers. sing. de haber), "have" (subjuntivo), "is" (ser/estar),
# "do" (hacer), "did" (hice), "was" (fui), "were" (fui), "am" (amo),
# "been" (sido), "being" (siendo), "are" (área), "were" (veré).
ENGLISH_FUNC = [
    "you", "can", "the", "with", "and", "from", "within", "until", "target",
    "creature", "spell", "cast", "turn", "turns", "level", "ability",
    "saving", "throw", "damage", "hit", "points", "immune", "disease",
    "action", "bonus", "reaction", "speed", "feet", "range", "duration",
    "your", "this", "that", "when", "while", "if", "make",
    "must", "each", "other", "such", "than", "then", "into", "onto",
    "after", "before", "during", "against", "between", "through", "without",
    "instead", "also", "only", "any", "all", "both", "more", "most", "its",
    "their", "his", "her", "attack", "attacks", "weapon", "armor", "shield",
    "feature", "trait", "traits", "class", "race", "roll", "rolls", "die",
    "modifier", "proficiency", "rest", "long", "short", "heal",
    "healing", "gain", "gained", "choose", "chosen",
    "may", "might", "would", "could", "shall", "should", "will", "not",
    "by", "for",
    "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
]
ENGLISH_FUNC_SET = set(w.lower() for w in ENGLISH_FUNC)

_SPANGLISH_RE = re.compile(
    r"\b(" + "|".join(re.escape(w) for w in sorted(ENGLISH_FUNC_SET, key=len, reverse=True)) + r")\b",
    re.IGNORECASE)

# Marcadores de texto en espanol (para distinguir "100% ingles").
SPANISH_MARKERS = set("""
de la del las los el un una unos unas y o u con sin por para en entre sobre
bajo hasta desde cuando mientras que como asi mas menos muy mucho muchos
puede pueden puedes podeis debo debes debe debemos debeis ser estar esta
estan es son fue era seran sera tendra tendran tiene tienen tuvo habia han
hay hace hizo hara haran me te se nos le les lo mi tu su nuestro vuestra
este esta estos estas ese esa aquel aquellos aquellas mio tuyo suyo
nadie nada algo todo alguien cada otro otra otros otras mismo misma
hacer hace haciendo dicho dicha dichos dichas donde adonde porque por que
cuando si ya no nunca siempre jamas tambien tampoco solo solamente ademas
aqui alli alla ahora entonces luego despues antes durante contra mediante
segun tal tales
""".split())
SPANISH_CHARS_RE = re.compile(r"[áéíóúñÁÉÍÓÚÑ¿¡]")

# Palabras de 1-3 letras validas solas en espanol (para no marcar "de la").
# Ampliado con palabras funcionales muy frecuentes que causan falsos positivos
# en split_word_hits (que, de, en, la, el, por, para, con, sin, ver, por, Don, CA, si).
STOPWORDS_SHORT = set("""
a al de del en el la lo los las un una y o u e es se si te tu mi me os
ya do da di le li ne ni no ha he hi ho su va vi
que con por para sin ver don ca sus sus tus mis mis
""".split())

# Encabezados de tabla / columnas de PDF incrustados.
# "tabla de la/el", "nivel de espacio", "Trucos conocidos", "Conjuros conocidos/preparados"
# son frases legítimas en español; solo marcar patrones inequívocos de tablas PDF.
TABLE_HEADERS = [
    r"espacios de conjuro por (cada )?nivel",
    r"tabla de progresion",
    r"dados de golpe por nivel",
    r"bonificador por competencia por nivel",
]
TABLE_HEADER_RE = re.compile("|".join("(%s)" % h for h in TABLE_HEADERS), re.IGNORECASE)

# Progresiones numericas de tabla: "1 2 3 4 5", "l 2 3 4 5" (OCR de 1).
NUM_PROG_RE = re.compile(r"\b[0-9lI]{1,2}(?:[ ,;/]+[0-9lI]{1,2}){3,}\b")
# Rangos de tabla de nombres aleatorios: "26-34 ... 35-42 ... 97-00".
RANGE_RE = re.compile(r"\b\d{1,3}-\d{2,3}\b")
# Puntillados de indice de PDF: ". . . 69" o "...".
# Excluye puntos suspensivos legítimos al final de texto o seguidos de espacio.
DOTLEADER_RE = re.compile(r"(?:\.\s*){3,}(?=\d)|\.{3,}(?=\d)")
# Tiradas de caracteristicas en bloque: "FUE DES CON INT SAB CAR 21 (+5)...".
ABILITY_RUN_RE = re.compile(r"\b(?:FUE|DES|CON|INT|SAB|CAR)\b(?:\s+(?:FUE|DES|CON|INT|SAB|CAR)\b){2,}")
STAT_RUN_RE = re.compile(r"\b\d{1,3}\s*\([+-]\d+\)(?:\s+\d{1,3}\s*\([+-]\d+\)){2,}")
# Palabra partida con espacio interno: fragmento + palabra cuya union es una
# palabra conocida del corpus (p. ej. "Muer tos" -> "muertos", "p ara").
SPLIT_RE = re.compile(r"\b([A-Za-zÁÉÍÓÚÑáéíóúñ]{1,3})\s+([A-Za-zÁÉÍÓÚÑáéíóúñ]{2,})\b")

_ACCENT_TABLE = str.maketrans("áéíóúñÁÉÍÓÚÑ", "aeiounAEIOUN")


def strip_accents(s):
    return s.translate(_ACCENT_TABLE)


def _norm_word(w):
    return strip_accents(w).lower()


def pdf_garbage(text):
    """Devuelve lista de fragmentos sospechosos de tabla PDF/OCR."""
    hits = []
    if not text:
        return hits
    for m in NUM_PROG_RE.finditer(text):
        hits.append("num_prog:" + m.group(0))
    if len(RANGE_RE.findall(text)) >= 2:
        hits.append("ranges:" + ",".join(RANGE_RE.findall(text)[:6]))
    for m in DOTLEADER_RE.finditer(text):
        hits.append("dotleader:" + m.group(0)[:20])
    for m in TABLE_HEADER_RE.finditer(text):
        hits.append("header:" + m.group(0))
    for m in ABILITY_RUN_RE.finditer(text):
        hits.append("ability_run:" + m.group(0)[:30])
    for m in STAT_RUN_RE.finditer(text):
        hits.append("stat_run:" + m.group(0)[:30])
    return hits


# Lista ESTRICTA del prompt para validacion post-traduccion (sin palabras que
# colisionan con el espanol, como "has"/"have"/"is"/"do").
PROMPT_WORDS = [
    "you", "can", "the", "with", "and", "from", "within", "until", "target",
    "creature", "spell", "cast", "turn", "turns", "level", "ability",
    "saving", "throw", "damage", "hit", "points", "immune", "disease",
    "action", "bonus", "reaction", "speed", "feet", "range", "duration",
]
_PROMPT_RE = re.compile(
    r"\b(" + "|".join(re.escape(w) for w in PROMPT_WORDS) + r")\b", re.IGNORECASE)

_CON_UP_RE = re.compile(r"\bCON\s+(?=[a-záéíóúñ])")


def spanglish_hits(text):
    """Palabras funcionales inglesas mezcladas con texto en espanol."""
    if not text:
        return []
    hits = {m.group(1).lower() for m in _SPANGLISH_RE.finditer(text)}
    if _CON_UP_RE.search(text):
        hits.add("con^")  # "CON este rasgo" (with -> CON en mayusculas)
    return sorted(hits)


def split_word_hits(text, corpus_words):
    """Palabras partidas con espacio interno validadas contra el corpus."""
    hits = []
    if not text or not corpus_words:
        return hits
    for m in SPLIT_RE.finditer(text):
        a, b = m.group(1), m.group(2)
        a_norm = _norm_word(a)
        b_norm = _norm_word(b)
        if a_norm in STOPWORDS_SHORT:
            continue
        if a_norm in {"ser", "oir", "dar"} and b_norm in {"lo", "la", "los", "las", "le", "les"}:
            continue
        joined = _norm_word(a + b)
        if len(joined) >= 4 and corpus_words.get(joined, 0) >= 2:
            hits.append("%s %s -> %s" % (a, b, a + b))
    return hits


def is_english_text(text):
    """True si el texto es practicamente 100% ingles (sin traducir)."""
    if not text or not text.strip():
        return False
    if SPANISH_CHARS_RE.search(text):
        return False
    words = re.findall(r"[A-Za-z']+", text)
    if len(words) < 2:
        return False
    en = sum(1 for w in words if w.lower() in ENGLISH_FUNC_SET)
    return en >= 3 and en / len(words) >= 0.25


def spanglish_hits_strict(text):
    """Solo palabras del prompt (para validar traducciones ya limpias)."""
    if not text:
        return []
    hits = {m.group(1).lower() for m in _PROMPT_RE.finditer(text)}
    if _CON_UP_RE.search(text):
        hits.add("con^")
    return sorted(hits)


# Progresion numerica estricta (solo espacios, como "1 2 3 4 5" / "l 2 3 4 5"):
# las listas legitimas "4, 8, 12, 16" usan comas y no deben marcarse.
NUM_PROG_RE_STRICT = re.compile(r"\b[0-9lI]{1,2}(?: +[0-9lI]{1,2}){3,}\b")
# Encabezados de tabla inequivos (los genericos como "conjuros conocidos" son
# frases legitimas en reglas y solo valen para la auditoria, no la validacion).
TABLE_HEADER_RE_STRICT = re.compile(
    r"(espacios de conjuro por (cada )?nivel|nivel de (lanzador|espacio) de conjuro)",
    re.IGNORECASE)


def pdf_garbage_strict(text):
    """Basura de tabla PDF/OCR inequívoca (para validar textos ya limpios)."""
    hits = []
    if not text:
        return hits
    for m in NUM_PROG_RE_STRICT.finditer(text):
        hits.append("num_prog:" + m.group(0))
    if len(RANGE_RE.findall(text)) >= 2:
        hits.append("ranges:" + ",".join(RANGE_RE.findall(text)[:6]))
    for m in DOTLEADER_RE.finditer(text):
        hits.append("dotleader:" + m.group(0)[:20])
    for m in TABLE_HEADER_RE_STRICT.finditer(text):
        hits.append("header:" + m.group(0))
    for m in ABILITY_RUN_RE.finditer(text):
        hits.append("ability_run:" + m.group(0)[:30])
    for m in STAT_RUN_RE.finditer(text):
        hits.append("stat_run:" + m.group(0)[:30])
    return hits


def validate_clean(text):
    """True si el texto traducido NO tiene palabras inglesas ni basura de tabla."""
    if not text:
        return True, []
    problems = []
    problems += ["en:" + w for w in spanglish_hits_strict(text)]
    problems += pdf_garbage_strict(text)
    return (not problems), problems


def classify(text, corpus_words=None):
    """Clasifica un texto ES.

    Devuelve (reason_principal, reasons, detalles); reason_principal en
    {None, 'pdf_garbage', 'spanglish', 'untranslated_srd'}.
    """
    reasons = []
    details = []
    g = pdf_garbage(text)
    if g:
        reasons.append("pdf_garbage")
        details.extend(g)
    sp = spanglish_hits(text)
    if sp:
        reasons.append("spanglish")
        details.append("en:" + ",".join(sp[:12]))
    sw = split_word_hits(text, corpus_words or {})
    if sw:
        if "pdf_garbage" not in reasons:
            reasons.append("pdf_garbage")
        details.append("split:" + ";".join(sw[:8]))
    if not reasons and is_english_text(text):
        reasons.append("untranslated_srd")
        details.append("english_text")
    primary = reasons[0] if reasons else None
    return primary, reasons, details
