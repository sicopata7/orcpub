# -*- coding: utf-8 -*-
"""translate_orcbrew_es.py — Traduce homebrew/all-content (4).orcbrew al ESPAÑOL
OFICIAL (edición Edge/Wizards en español) generando homebrew/all-content-es.orcbrew.

REGLAS DE ORO (inviolables):
  - NUNCA se toca ninguna :key ni keyword interna: solo se traducen VALORES
    string de campos traducibles (name, description, summary, text, entries,
    flavor, traits, etc. segun logs/auditoria_traduccion_es.json).
  - NUNCA se tocan dados (2d6+3), alcances, niveles, prerrequisitos ni campos
    protegidos (key, class, race, prerequisites, damage, dice, ...).
  - Las 22 fichas de sicopata7 viven en Datomic, no en este archivo: intactas.

Estrategia por categoría (logs/auditoria_traduccion_es.json -> matriz_cruce):
  - Categoría 1 (7 fuentes con PDF oficial ES, 809 ítems): se cruza el título
    EN normalizado (via alias_srd_phb_es.json EN->ES y/o directo) contra
    logs/indice_pdfs_es.json y se inyecta el texto oficial en
    :name/:description/:summary. Lo que no case (158 monstruos de MToF ausentes
    en el PDF "Sin Monstruos", diffs de TCoE Revised) cae al glosario.
  - Categoría 3 (8 fuentes sin PDF ES, 601 ítems): traducción asistida con
    scripts/i18n/glosario_dnd5e_es.json (terminología oficial D&D 5e ES).

Uso: python scripts/i18n/translate_orcbrew_es.py [--input IN.orcbrew] [--output OUT.orcbrew] [--en-index RUTA.edn] [--dry-run]
"""
import json
import os
import re
import sys
import unicodedata
from collections import Counter

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SCRIPTS = os.path.join(ROOT, "scripts", "i18n")
LOGS = os.path.join(ROOT, "logs")
# el original EN vive en homebrew/ o, tras moverse, en backups/
SRC_ORCBREW = os.path.join(ROOT, "homebrew", "all-content (4).orcbrew")
if not os.path.exists(SRC_ORCBREW):
    SRC_ORCBREW = os.path.join(ROOT, "backups", "all-content-en-backup.orcbrew")
OUT_ORCBREW = os.path.join(ROOT, "homebrew", "all-content-es.orcbrew")
BACKUP_ORCBREW = os.path.join(ROOT, "backups", "all-content-en-backup.orcbrew")
# Indice EN de nombres (opcional): permite reconstruir la vista EN sin duplicar
# datos. Si falta, la app funciona igualmente (ensure-en-overlay! lo ignora).
EN_INDEX = os.path.join(ROOT, "resources", "public", "i18n", "all_content_en_names.edn")
REPORT_JSON = os.path.join(LOGS, "traduccion_orcbrew_es.json")
REPORT_MD = os.path.join(LOGS, "traduccion_orcbrew_es.md")

DRY_RUN = "--dry-run" in sys.argv

import edn_format
from edn_format import Keyword

GLOSARIO = json.load(open(os.path.join(SCRIPTS, "glosario_dnd5e_es.json"), encoding="utf-8"))
ALIAS = json.load(open(os.path.join(SCRIPTS, "alias_srd_phb_es.json"), encoding="utf-8"))
INDICE = json.load(open(os.path.join(LOGS, "indice_pdfs_es.json"), encoding="utf-8"))
AUDIT = json.load(open(os.path.join(LOGS, "auditoria_traduccion_es.json"), encoding="utf-8"))

TRADUCIBLES = set(AUDIT["esquema_campos"]["traducibles"])

FUENTE_INFO = {}
for m in AUDIT["matriz_cruce"]["matriz"]:
    FUENTE_INFO[m["fuente"]] = {"codigo": m.get("codigo"), "categoria": m.get("categoria")}

CODIGO_A_LIBRO = {
    "PHB": "PHB", "XGtE": "XGtE", "MM": "MM", "MToF": "MToF", "DMG": "DMG",
    "TCoE": "TCoE", "VRGtR": "VRGtR",
}

PLUGIN_A_ALIAS = {
    "spells": "spells", "monsters": "monsters", "feats": "feats",
    "subclasses": "subclasses", "subraces": "subraces", "races": "races",
    "classes": "classes", "backgrounds": "backgrounds",
    "invocations": "features", "selections": "features", "boons": "features",
    "languages": "races", "encounters": None, "magic-items": "magic_items",
    "equipment": "equipment", "weapons": "weapons", "armor": "armor",
}

def norm(s):
    """Normaliza un titulo para cruzar EN/ES: minusculas, sin acentos, sin
    signos, dehyphenated, espacios colapsados."""
    if s is None:
        return ""
    s = unicodedata.normalize("NFD", str(s))
    s = "".join(c for c in s if unicodedata.category(c) != "Mn")
    s = s.lower().replace("-", "").replace("’", "").replace("'", "")
    s = re.sub(r"[^a-z0-9 ]+", " ", s)
    s = re.sub(r"\s+", " ", s).strip()
    return s


def clean_pdf_text(texto):
    """Limpia el texto extraido del PDF ES (2 columnas): quita lineas
    duplicadas consecutivas (artefacto de la lectura por columnas) y lineas
    que son solo numero de pagina; une las lineas dentro de cada parrafo."""
    if not texto:
        return ""
    out = []
    prev = None
    for line in texto.split("\n"):
        line = line.strip()
        if not line:
            if out and out[-1] != "":
                out.append("")
            continue
        if line == prev:
            continue
        if re.fullmatch(r"\d{1,3}", line):
            continue
        out.append(line)
        prev = line
    paragraphs = []
    cur = []
    for line in out:
        if line == "":
            if cur:
                paragraphs.append(" ".join(cur))
                cur = []
        else:
            cur.append(line)
    if cur:
        paragraphs.append(" ".join(cur))
    return "\n\n".join(paragraphs)


IDX_BY_LIBRO = {}
for code, lib in INDICE["libros"].items():
    m = {}
    for e in lib.get("todas", []):
        t = e.get("titulo")
        if not t:
            continue
        k = norm(t)
        if not k:
            continue
        cur = m.get(k)
        if cur is None or len(e.get("texto") or "") > len(cur.get("texto") or ""):
            m[k] = e
    IDX_BY_LIBRO[code] = m

ALIAS_BY_SECCION = {}
for sec, mapping in ALIAS.items():
    if sec == "meta" or not isinstance(mapping, dict):
        continue
    d = {}
    for en, es in mapping.items():
        d[norm(en)] = es if isinstance(es, list) else [es]
    ALIAS_BY_SECCION[sec] = d

# translations_es.edn (overlay ES ya construido desde los PDFs oficiales):
#  - :by-name  {norm-name-en -> titulo ES}
#  - secciones por tipo {:key -> {:nombre :pagina :texto oficial ES}}
TRANS_PATH = os.path.join(ROOT, "resources", "public", "i18n", "translations_es.edn")
TRANS = edn_format.loads(open(TRANS_PATH, encoding="utf-8-sig").read())


# nombres oficiales ES curados (XGtE/TCoE/Eberron no SRD)
EXTRA_NAMES = {}
_extra_path = os.path.join(SCRIPTS, "nombres_extra_es.json")
if os.path.exists(_extra_path):
    _extra = json.load(open(_extra_path, encoding="utf-8"))
    for k, v in _extra.get("names", {}).items():
        EXTRA_NAMES[norm(k)] = v
    print("nombres_extra_es.json: %d entradas" % len(EXTRA_NAMES), flush=True)


def _kw(k):
    if isinstance(k, Keyword):
        s = str(k)[1:]
        return s.split("/")[-1] if "/" in s else s
    return str(k)


def _is_map0(x):
    return isinstance(x, dict) or hasattr(x, "items")


BYNAME = {}
KEY2ENTRY = {}
for tk, tv in TRANS.items():
    tn = _kw(tk)
    if tn == "by-name" and _is_map0(tv):
        for k2, v2 in tv.items():
            if isinstance(v2, str):
                BYNAME[norm(k2)] = v2
    elif _is_map0(tv):
        d = {}
        for k2, v2 in tv.items():
            if _is_map0(v2):
                nombre = None
                texto = None
                for fk, fv in v2.items():
                    if _kw(fk) == "nombre" and isinstance(fv, str):
                        nombre = fv
                    if _kw(fk) == "texto" and isinstance(fv, str):
                        texto = fv
                d[_kw(k2)] = {"nombre": nombre, "texto": texto}
        if d:
            KEY2ENTRY[tn] = d
print("translations_es.edn: by-name=%d secciones=%s" % (
    len(BYNAME), {k: len(v) for k, v in KEY2ENTRY.items()}), flush=True)

# seccion del plugin -> seccion de translations_es.edn
PLUGIN_A_TRANS = {
    "spells": "spells", "monsters": "monsters", "feats": "feats",
    "subclasses": "subclasses", "subraces": "subraces", "races": "races",
    "classes": "classes", "backgrounds": "backgrounds",
    "invocations": "features", "selections": "features", "boons": "features",
    "languages": None, "encounters": None, "magic-items": "magic-items",
    "equipment": "equipment", "weapons": "weapons", "armor": "armor",
}


def _add(phrases, en, es):
    if en and es:
        phrases.append((en, es))


def build_phrase_table():
    phrases = []
    g = GLOSARIO
    for k, v in g.get("mechanics", {}).items():
        natural = k.replace("-", " ")
        _add(phrases, natural, v)
        _add(phrases, natural + "s", v if v.endswith("s") else v + "s")
    for sec in ("schools", "damage_types", "conditions", "skills", "classes", "races", "sizes", "alignments"):
        for k, v in g.get(sec, {}).items():
            base = k.replace("-", " ")
            _add(phrases, base, v)
            _add(phrases, base + "s", v if v.endswith("s") else v + "s")
    for k, v in g.get("abilities", {}).items():
        _add(phrases, k, v["name"])
        _add(phrases, k, v["abbr"])
        _add(phrases, k + " score", v["name"] + " (puntuacion)")
        _add(phrases, k + " modifier", "modificador de " + v["name"].lower())
        _add(phrases, k + " saving throw", "tirada de salvacion de " + v["name"].lower())
    curated = [
        ("saving throw", "tirada de salvación"), ("saving throws", "tiradas de salvación"),
        ("armor class", "Clase de Armadura"), ("hit points", "puntos de golpe"),
        ("hit point", "punto de golpe"), ("proficiency bonus", "bonificador por competencia"),
        ("spell slot", "espacio de conjuro"), ("spell slots", "espacios de conjuro"),
        ("short rest", "descanso corto"), ("long rest", "descanso largo"),
        ("advantage", "ventaja"), ("disadvantage", "desventaja"),
        ("cantrip", "truco"), ("cantrips", "trucos"),
        ("hit die", "dado de golpe"), ("hit dice", "dados de golpe"),
        ("attack roll", "tirada de ataque"), ("attack rolls", "tiradas de ataque"),
        ("damage roll", "tirada de daño"), ("damage rolls", "tiradas de daño"),
        ("death save", "tirada de salvación contra la muerte"),
        ("death saving throw", "tirada de salvación contra la muerte"),
        ("passive perception", "Percepción pasiva"), ("carrying capacity", "capacidad de carga"),
        ("difficult terrain", "terreno difícil"), ("concentration", "concentración"),
        ("ritual", "ritual"), ("rituals", "rituales"), ("initiative", "iniciativa"),
        ("speed", "velocidad"), ("inspiration", "inspiración"),
        ("bonus action", "acción adicional"), ("bonus actions", "acciones adicionales"),
        ("reaction", "reacción"), ("reactions", "reacciones"),
        ("action", "acción"), ("actions", "acciones"),
        ("movement", "movimiento"), ("spell", "conjuro"), ("spells", "conjuros"),
        ("spellcasting", "lanzamiento de conjuros"), ("feat", "dote"), ("feats", "dotes"),
        ("monster", "monstruo"), ("monsters", "monstruos"),
        ("creature", "criatura"), ("creatures", "criaturas"),
        ("weapon", "arma"), ("weapons", "armas"), ("armor", "armadura"), ("armors", "armaduras"),
        ("shield", "escudo"), ("shields", "escudos"),
        ("level", "nivel"), ("levels", "niveles"),
        ("proficiency", "competencia"), ("proficient", "competente"),
        ("skill", "habilidad"), ("skills", "habilidades"),
        ("ability score", "puntuación de característica"),
        ("ability scores", "puntuaciones de característica"),
        ("ability modifier", "modificador de característica"),
        ("ability", "característica"), ("abilities", "características"),
        ("saving throw modifier", "modificador de tirada de salvación"),
        ("class", "clase"), ("classes", "clases"), ("race", "raza"), ("races", "razas"),
        ("subclass", "subclase"), ("subclasses", "subclases"),
        ("background", "trasfondo"), ("backgrounds", "trasfondos"),
        ("size", "tamaño"), ("alignment", "alineamiento"),
        ("condition", "estado"), ("conditions", "estados"),
        ("damage type", "tipo de daño"), ("damage types", "tipos de daño"),
        ("school of magic", "escuela de magia"), ("school", "escuela"),
        ("casting time", "tiempo de lanzamiento"), ("range", "alcance"),
        ("duration", "duración"), ("components", "componentes"),
        ("verbal", "verbal"), ("somatic", "somático"), ("material", "material"),
        ("legendary action", "acción legendaria"), ("legendary actions", "acciones legendarias"),
        ("lair action", "acción de guarida"), ("lair actions", "acciones de guarida"),
        ("challenge rating", "nivel de desafío"), ("challenge", "desafío"),
        ("experience points", "puntos de experiencia"),
        ("temporary hit points", "puntos de golpe temporales"),
        ("spell attack", "ataque de conjuro"), ("spell save dc", "CD de tirada de salvación de conjuros"),
        ("spell save", "tirada de salvación de conjuros"),
        ("darkvision", "visión en la oscuridad"), ("blindsight", "visión ciega"),
        ("tremorsense", "sentido sísmico"), ("truesight", "visión verdadera"),
        ("walking speed", "velocidad de desplazamiento"), ("fly speed", "velocidad de vuelo"),
        ("swim speed", "velocidad de natación"), ("climb speed", "velocidad de trepar"),
        ("caster", "lanzador de conjuros"), ("spellcaster", "lanzador de conjuros"),
        ("nonmagical", "no mágico"), ("magical", "mágico"),
        ("attunement", "sintonización"), ("attuned", "sintonizado"),
        ("friendly", "amigable"), ("hostile", "hostil"),
        ("immune to", "inmune a"), ("resistant to", "resistente a"), ("vulnerable to", "vulnerable a"),
        ("immune", "inmune"), ("resistant", "resistente"), ("vulnerable", "vulnerable"),
    ]
    curated += [
        ("at higher levels", "a niveles superiores"), ("at higher level", "a niveles superiores"),
        ("line of sight", "línea de visión"), ("line of effect", "línea de efecto"),
        ("within range", "dentro del alcance"), ("a target", "un objetivo"),
        ("the target", "el objetivo"), ("each target", "cada objetivo"),
        ("one creature", "una criatura"), ("a creature", "una criatura"),
        ("the creature", "la criatura"), ("an object", "un objeto"), ("the object", "el objeto"),
        ("a weapon", "un arma"), ("the weapon", "el arma"),
        ("melee weapon attack", "ataque con arma cuerpo a cuerpo"),
        ("ranged weapon attack", "ataque con arma a distancia"),
        ("melee spell attack", "ataque de conjuro cuerpo a cuerpo"),
        ("ranged spell attack", "ataque de conjuro a distancia"),
        ("weapon attack", "ataque con arma"),
        ("on a hit", "si impacta"), ("on a miss", "si falla"),
        ("until the end of your next turn", "hasta el final de tu siguiente turno"),
        ("at the start of your turn", "al comienzo de tu turno"),
        ("at the end of your turn", "al final de tu turno"),
        ("at the start of each of its turns", "al comienzo de cada uno de sus turnos"),
        ("at the end of each of its turns", "al final de cada uno de sus turnos"),
        ("once per turn", "una vez por turno"), ("each round", "cada ronda"),
        ("up to", "hasta"), ("at least", "al menos"), ("no more than", "no más de"),
        ("feet", "pies"), ("foot", "pie"), ("mile", "milla"), ("miles", "millas"),
        ("square", "cuadrado"), ("cube", "cubo"), ("sphere", "esfera"),
        ("cone", "cono"), ("line", "línea"), ("cylinder", "cilindro"),
        ("radius", "radio"), ("diameter", "diámetro"),
        ("pound", "libra"), ("pounds", "libras"), ("ounce", "onza"), ("ounces", "onzas"),
        ("gold pieces", "piezas de oro"), ("silver pieces", "piezas de plata"),
        ("copper pieces", "piezas de cobre"),
        ("slayer", "cazador"), ("hunter", "cazador"), ("ranger", "explorador"),
        ("sphere", "esfera"), ("storm", "tormenta"), ("thunder", "trueno"),
        ("step", "paso"), ("strike", "golpe"), ("blade", "hoja"), ("sword", "espada"),
        ("dragon", "dragón"), ("fear", "miedo"), ("fury", "furia"), ("frost", "escarcha"),
        ("ice", "hielo"), ("fire", "fuego"), ("flame", "llama"), ("shadow", "sombra"),
        ("shadows", "sombras"), ("darkness", "oscuridad"), ("light", "luz"),
        ("wall of", "muro de"), ("word of", "palabra de"), ("power word", "palabra de poder"),
        ("summon", "invocar"), ("greater", "superior"), ("lesser", "inferiores"),
        ("tiny", "diminuto"), ("mighty", "poderoso"), ("healing", "sanador"),
        ("spirit", "espíritu"), ("spirits", "espíritus"), ("nature", "naturaleza"),
        ("guardian", "guardián"), ("wrath", "ira"), ("primal", "primigenio"),
        ("savagery", "ferocidad"), ("elemental", "elemental"), ("vitriolic", "vitriólico"),
        ("psychic", "psíquico"), ("scream", "grito"), ("mind", "mente"), ("mental", "mental"),
        ("charm", "hechizar"), ("control", "controlar"), ("create", "crear"),
        ("transmute", "transmutar"), ("rock", "roca"), ("earth", "tierra"),
        ("water", "agua"), ("wind", "viento"), ("winds", "vientos"), ("sand", "arena"),
        ("maelstrom", "vorágine"), ("tidal", "mareomotriz"), ("wave", "ola"),
        ("bones", "huesos"), ("homunculus", "homúnculo"), ("ceremony", "ceremonia"),
        ("catapult", "catapulta"), ("holy", "sagrado"), ("weapon", "arma"),
        ("investiture of", "investidura de"), ("immolation", "inmolación"),
        ("infestation", "infestación"), ("snare", "trampa"), ("gust", "ráfaga"),
        ("far step", "paso lejano"), ("soul", "alma"), ("cage", "jaula"),
        ("skill empowerment", "potenciación de habilidad"),
        ("beast bond", "vínculo con la bestia"), ("vínculo de la bestia", "vínculo con la bestia"),
        ("requires", "requiere"), ("prerequisite", "prerrequisito"), ("prerequisites", "prerrequisitos"),
        ("no other", "ninguna otra"), ("feature", "rasgo"), ("features", "rasgos"),
        ("curses", "maldice"), ("hex", "maleficio"), ("pact of the blade", "pacto de la hoja"),
        ("pact of the chain", "pacto de la cadena"), ("pact of the tome", "pacto del tomo"),
        ("pact of the talisman", "pacto del talismán"), ("eldritch blast", "ráfaga eldritch"),
        ("eldritch", "eldritch"), ("cantrip", "truco"), ("warlock", "Brujo"),
        ("college of", "colegio de"), ("way of the", "sendero del"), ("path of the", "sendero del"),
        ("oath of", "juramento de"), ("circle of", "círculo de"), ("domain", "dominio"),
        ("of the", "del"), ("of", "de"),
        ("bear", "oso"), ("wolf", "lobo"), ("giant", "gigante"), ("goblin", "goblin"),
        ("kobold", "kobold"), ("orc", "orco"), ("hobgoblin", "hobgoblin"), ("bugbear", "bugbear"),
        ("ogre", "ogro"), ("troll", "trol"), ("demon", "demonio"), ("devil", "diablo"),
        ("fiend", "maligno"), ("undead", "no-muerto"), ("skeleton", "esqueleto"),
        ("zombie", "zombi"), ("ghost", "fantasma"), ("wraith", "espectro"), ("vampire", "vampiro"),
        ("mephit", "mefito"), ("drow", "drow"), ("deep", "profundo"), ("scion", "vástago"),
        ("chief", "jefe"), ("inventor", "inventor"), ("priest", "sacerdote"), ("war", "guerra"),
        ("red", "rojo"), ("fang", "colmillo"), ("gem", "gema"), ("variant", "variante"),
        ("summoning", "invocación"), ("pit", "foso"), ("cave", "caverna"), ("ice", "hielo"),
        ("mind", "mente"), ("flayer", "devorador"), ("intellect", "intelecto"), ("devourer", "devorador"),
        ("troglodyte", "troglodita"), ("hound", "sabueso"), ("the great old one", "el Gran Viejo"),
        ("archdruid", "archidruida"), ("archmage", "archimago"),
    ]
    for en, es in curated:
        _add(phrases, en, es)
    phrases.sort(key=lambda p: len(p[0]), reverse=True)
    alts = sorted({re.escape(p) for p, _ in phrases}, key=len, reverse=True)
    table = {}
    for p, es in phrases:
        table[p.lower()] = es
    rx = re.compile(r"(?<![A-Za-zÀ-ÿ])(?P<g>" + "|".join(alts) + r")(?![A-Za-zÀ-ÿ])", re.IGNORECASE)
    return rx, table


PHRASE_RX, PHRASE_TABLE = build_phrase_table()

ORD_ES = {1: "1.er", 2: "2.º", 3: "3.er", 4: "4.º", 5: "5.º", 6: "6.º", 7: "7.º", 8: "8.º", 9: "9.º",
          11: "11.º", 12: "12.º", 13: "13.º", 14: "14.º", 15: "15.º", 16: "16.º", 17: "17.º",
          18: "18.º", 19: "19.º", 20: "20.º"}


def _ordinal(m):
    n = int(m.group(1))
    return ORD_ES.get(n, "%d.º" % n)


ORDINAL_RX = re.compile(r"\b(\d{1,2})(?:st|nd|rd|th)\b")


def _match_case(original, replacement):
    if original.isupper():
        return replacement.upper()
    if original[:1].isupper():
        # Title Case palabra a palabra: "Storm Sphere" -> "Tormenta Esfera"
        if all(w[:1].isupper() for w in original.split() if w):
            return " ".join(w[:1].upper() + w[1:] for w in replacement.split(" "))
        return replacement[:1].upper() + replacement[1:]
    return replacement.lower() if replacement.isupper() else replacement


def translate_text(text):
    """Traduce un texto EN -> ES con la tabla de frases oficial. Dados y
    numeros intactos (los patrones solo casan palabras alfabeticas)."""
    if not isinstance(text, str) or not text.strip():
        return text

    def repl(m):
        g = m.group("g")
        es = PHRASE_TABLE.get(g.lower())
        if es is None:
            return g
        return _match_case(g, es)

    out = PHRASE_RX.sub(repl, text)
    out = ORDINAL_RX.sub(_ordinal, out)
    return out

def kname(k):
    """name de una Keyword de edn_format (str(k) da ':ns/name')."""
    if isinstance(k, Keyword):
        s = str(k)
        s = s[1:]
        return s.split("/")[-1] if "/" in s else s
    return str(k) if k is not None else ""


def kfull(k):
    return str(k) if isinstance(k, Keyword) else str(k)


def alias_es_candidates(name, section):
    """Titulos ES candidatos para un nombre EN: curado extra, alias de la
    seccion, luego by-name global (translations_es.edn)."""
    out = []
    k = norm(name)
    if k in EXTRA_NAMES:
        out.append(EXTRA_NAMES[k])
    d = ALIAS_BY_SECCION.get(section or "", {})
    if k in d:
        out.extend(d[k])
    if k in BYNAME:
        out.append(BYNAME[k])
    seen = set()
    res = []
    for x in out:
        if x not in seen:
            seen.add(x)
            res.append(x)
    return res


def find_pdf_entry(name, libro, section):
    """Busca la entrada del PDF ES para un nombre EN: directo por norm, via
    alias EN->ES o via by-name. Devuelve la entrada del indice o None."""
    if not libro or libro not in IDX_BY_LIBRO or not name:
        return None
    idx = IDX_BY_LIBRO[libro]
    k = norm(name)
    if k in idx:
        return idx[k]
    for es in alias_es_candidates(name, section):
        ke = norm(es)
        if ke in idx:
            return idx[ke]
    return None


def lookup_key_entry(item_key_name, section):
    """Entrada oficial ES (translations_es.edn) para la :key del item."""
    tsec = PLUGIN_A_TRANS.get(section)
    if not tsec or not item_key_name:
        return None
    return KEY2ENTRY.get(tsec, {}).get(item_key_name)


def translate_name(name, section, libro):
    """EN -> titulo oficial ES. Devuelve (nombre_es, entrada_pdf_o_None)."""
    if not isinstance(name, str) or not name.strip():
        return name, None
    cands = alias_es_candidates(name, section)
    if cands:
        return cands[0], find_pdf_entry(name, libro, section)
    entry = find_pdf_entry(name, libro, section)
    if entry:
        return clean_pdf_text(entry.get("titulo") or name), entry
    return translate_text(name), None

def _is_map(x):
    return isinstance(x, dict) or hasattr(x, "items")


def _is_list(x):
    return isinstance(x, (list, tuple)) or type(x).__name__ == "ImmutableList"


def translate_item_fields(node, section, libro, stats):
    """Recorre un mapa/lista y traduce los valores string bajo claves
    traducibles. NUNCA toca :key ni campos protegidos. Devuelve copia."""
    if _is_map(node):
        out = {}
        for k, v in node.items():
            kn = kname(k)
            if isinstance(v, str) and kn in TRADUCIBLES:
                if kn == "name":
                    es, entry = translate_name(v, section, libro)
                    out[k] = es
                    stats["names"] += 1
                    if entry is not None:
                        stats["names_pdf"] += 1
                else:
                    out[k] = translate_text(v)
                    stats["texts"] += 1
            elif _is_map(v):
                out[k] = translate_item_fields(v, section, libro, stats)
            elif _is_list(v):
                if kn in TRADUCIBLES:
                    stats["texts"] += 1
                out[k] = [translate_item_fields(x, section, libro, stats) if (_is_map(x) or _is_list(x))
                          else (translate_text(x) if isinstance(x, str) and kn in TRADUCIBLES else x)
                          for x in v]
            else:
                out[k] = v
        return out
    if _is_list(node):
        return [translate_item_fields(x, section, libro, stats) for x in node]
    if isinstance(node, str):
        return translate_text(node)
    return node


def item_name(item):
    for fk, fv in item.items():
        if kname(fk) == "name" and isinstance(fv, str):
            return fv
    return None


def set_item_field(item, field_name, value):
    for fk in list(item.keys()):
        if kname(fk) == field_name:
            item[fk] = value
            return True
    return False

def main():
    global SRC_ORCBREW, OUT_ORCBREW, DRY_RUN, EN_INDEX
    import argparse
    ap = argparse.ArgumentParser(
        description="Traduce un .orcbrew EN al ES oficial preservando el 100% de las :key.")
    ap.add_argument("--input", default=None,
                    help=".orcbrew EN de entrada (default: homebrew/all-content (4).orcbrew o su backup EN)")
    ap.add_argument("--output", default=None,
                    help=".orcbrew ES de salida (default: homebrew/all-content-es.orcbrew)")
    ap.add_argument("--en-index", default=EN_INDEX,
                    help="Ruta del indice EN de nombres (all_content_en_names.edn); opcional, solo para alternar ES|EN")
    ap.add_argument("--dry-run", action="store_true", default=DRY_RUN,
                    help="No escribe el .orcbrew de salida")
    args = ap.parse_args()
    if args.input:
        SRC_ORCBREW = args.input
    if args.output:
        OUT_ORCBREW = args.output
    EN_INDEX = args.en_index
    DRY_RUN = args.dry_run
    if not os.path.exists(SRC_ORCBREW):
        sys.exit("ERROR: no existe el .orcbrew de entrada: %s (usa --input RUTA)" % SRC_ORCBREW)
    raw = open(SRC_ORCBREW, encoding="utf-8-sig").read()
    data = edn_format.loads(raw)
    print("Fuentes cargadas:", len(data), flush=True)

    report = {"fuentes": {}, "total_items": 0, "total_names": 0, "total_names_pdf": 0,
              "total_texts": 0, "ejemplos": []}
    out_data = {}
    for src, plugins in data.items():
        src = str(src)
        info = FUENTE_INFO.get(src, {})
        libro = CODIGO_A_LIBRO.get(info.get("codigo")) if info.get("categoria") == 1 else None
        stats = Counter()
        out_plugins = {}
        for plugin, items in plugins.items():
            section = PLUGIN_A_ALIAS.get(kname(plugin))
            if not _is_map(items):
                out_plugins[plugin] = items  # p.ej. :disabled? false
                continue
            out_items = {}
            for k, item in items.items():
                if not _is_map(item):
                    out_items[k] = item
                    continue
                name = item_name(item)
                # :key del item (NUNCA se traduce, solo se usa para buscar)
                key_name = None
                for fk, fv in item.items():
                    if kname(fk) == "key":
                        key_name = kname(fv)
                        break
                kentry = lookup_key_entry(key_name, section)
                entry = find_pdf_entry(name, libro, section) if name else None
                item_stats = Counter()
                new_item = translate_item_fields(item, section, libro, item_stats)
                # 1) entrada oficial ES por :key (translations_es.edn <- PDFs)
                if kentry is not None:
                    if kentry.get("nombre"):
                        set_item_field(new_item, "name", kentry["nombre"])
                        item_stats["names_key"] += 1
                    texto = clean_pdf_text(kentry.get("texto") or "")
                    if texto:
                        for fld in ("description", "summary"):
                            if set_item_field(new_item, fld, texto):
                                item_stats["desc_key"] += 1
                # 2) entrada oficial del PDF por titulo (indice_pdfs_es.json):
                # el texto oficial va a description/summary; el titulo del PDF
                # va en MAYUSCULAS, asi que para :name se prefiere el candidato
                # curado/alias (con case correcto) si existe.
                if entry is not None:
                    titulo = clean_pdf_text(entry.get("titulo") or "")
                    texto = clean_pdf_text(entry.get("texto") or "")
                    cands = alias_es_candidates(name, section) if name else []
                    nombre_es = (cands[0] if cands else (titulo or None))
                    if nombre_es:
                        set_item_field(new_item, "name", nombre_es)
                    if texto:
                        for fld in ("description", "summary"):
                            if set_item_field(new_item, fld, texto):
                                item_stats["desc_pdf"] += 1
                out_items[k] = new_item
                stats["items"] += 1
                stats["names"] += item_stats.get("names", 0)
                stats["names_pdf"] += item_stats.get("names_pdf", 0) + (1 if entry is not None else 0)
                stats["names_key"] += item_stats.get("names_key", 0)
                stats["texts"] += item_stats.get("texts", 0)
                stats["desc_pdf"] += item_stats.get("desc_pdf", 0)
                stats["desc_key"] += item_stats.get("desc_key", 0)
                if len(report["ejemplos"]) < 25 and name:
                    nn = item_name(new_item)
                    if nn and nn != name:
                        report["ejemplos"].append({"fuente": src, "en": name, "es": nn,
                                                   "via": "PDF" if entry else "glosario/alias"})
            out_plugins[plugin] = out_items
        out_data[src] = out_plugins
        report["fuentes"][src] = {"categoria": info.get("categoria"), "libro": libro,
                                  "items": stats["items"], "names_trad": stats["names"],
                                  "names_pdf": stats["names_pdf"], "names_key": stats["names_key"],
                                  "texts_trad": stats["texts"],
                                  "desc_pdf": stats["desc_pdf"], "desc_key": stats["desc_key"]}
        report["total_items"] += stats["items"]
        report["total_names"] += stats["names"]
        report["total_names_pdf"] += stats["names_pdf"]
        report["total_names_key"] = report.get("total_names_key", 0) + stats["names_key"]
        report["total_texts"] += stats["texts"]
        print("FUENTE %-45s cat=%s libro=%s items=%d names=%d (key=%d pdf=%d) texts=%d desc(key=%d pdf=%d)" % (
            src, info.get("categoria"), libro, stats["items"], stats["names"],
            stats["names_key"], stats["names_pdf"], stats["texts"],
            stats["desc_key"], stats["desc_pdf"]), flush=True)

    print("TOTAL items:", report["total_items"], "names:", report["total_names"],
          "names_pdf:", report["total_names_pdf"], "texts:", report["total_texts"], flush=True)

    with open(REPORT_JSON, "w", encoding="utf-8") as f:
        json.dump(report, f, ensure_ascii=False, indent=1)
    with open(REPORT_MD, "w", encoding="utf-8") as f:
        f.write("# Traduccion oficial ES de all-content (%d fuentes / %d items)\n\n" % (len(data), report["total_items"]))
        f.write("| Fuente | Cat | Libro PDF | Items | Nombres traducidos | via PDF | Textos traducidos |\n")
        f.write("|---|---|---|---|---|---|---|\n")
        for src, r in report["fuentes"].items():
            f.write("| %s | %s | %s | %d | %d | %d | %d |\n" % (
                src, r["categoria"], r["libro"], r["items"], r["names_trad"], r["names_pdf"], r["texts_trad"]))
        f.write("\n## Ejemplos reales EN -> ES\n\n")
        for e in report["ejemplos"]:
            f.write("- **%s** -> **%s** (%s, %s)\n" % (e["en"], e["es"], e["fuente"], e["via"]))

    if DRY_RUN:
        print("DRY RUN: no se escribe el .orcbrew")
        return

    os.makedirs(os.path.dirname(BACKUP_ORCBREW), exist_ok=True)
    if not os.path.exists(BACKUP_ORCBREW):
        with open(BACKUP_ORCBREW, "w", encoding="utf-8") as f:
            f.write(raw)
        print("Backup EN guardado en", BACKUP_ORCBREW, flush=True)
    out_edn = edn_format.dumps(out_data)
    rt = edn_format.loads(out_edn)
    with open(OUT_ORCBREW, "w", encoding="utf-8") as f:
        f.write(out_edn)
    print("ES escrito en", OUT_ORCBREW, "bytes:", len(out_edn), "round-trip OK:", rt is not None, flush=True)
    if EN_INDEX and not os.path.exists(EN_INDEX):
        print("NOTA: indice EN no encontrado en %s; opcional — ejecuta "
              "scripts/i18n/build_en_names_index.py para regenerarlo y poder alternar ES|EN." % EN_INDEX, flush=True)


if __name__ == "__main__":
    main()
