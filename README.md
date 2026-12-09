# Dungeon Master's Vault (DMV) — Edición Local en Español (ES | EN)

> Plataforma **D&D 5e SRD bilingüe (español | inglés)** para crear, gestionar y
> exportar fichas de personaje, con encuentros, homebrew por usuario y hojas en PDF.
> Fork de [OrcPub2](https://github.com/larrychristensen/orcpub) con mejoras propias.

- **Backend:** Clojure 1.12 + Pedestal 0.7 + Buddy (JWT/bcrypt) sobre **Datomic Pro** (`datomic:dev://localhost:4336/orcpub`).
- **Frontend:** ClojureScript + Reagent + re-frame (SPA servida por el propio servidor).
- **Ejecución local en Windows 100 % oculta:** `.\orcpub start|stop|restart|status|logs` (0 ventanas visibles; ver `.clinerules`).
- **Acceso remoto:** Tailscale Funnel sobre el puerto del servidor (`.\orcpub remote-start|remote-url`), sin abrir puertos en el router.

---

## Registro de funcionalidades y cambios

- `[01]` Selector bilingüe **ES | EN** en la barra superior (`ES` por defecto) con persistencia en `localStorage` (`orcpub_lang`).
- `[02]` Traducción completa del **SRD 5e al español oficial**: 319 conjuros con cabeceras/descripciones unificadas, monstruos, razas, clases, subclases, dotes, trasfondos, equipo, características `FUE/DES/CON/INT/SAB/CAR` y las 18 habilidades.
- `[03]` Exportación de hoja de personaje a **PDF en español e inglés** (`src/cljc/orcpub/pdf_spec.cljc`), manteniendo intactos los campos AcroForm.
- `[04]` Persistencia en servidor (Datomic Pro) de **Encuentros** y **Homebrew** por usuario (`user:<username>`); `GET /api/homebrew` fusiona `global-content` + override del usuario.
- `[05]` Serialización **Transit completa** (`application/transit+json`) en Pedestal, preservando los namespaces de las keywords en todo el API.
- `[06]` Sistema **RBAC granular** (DM vs. Jugador) con protección de `:player` y `:campaign-id` en fichas (los Jugadores no pueden modificarlas por API).
- `[07]` Asignación condicional de DM y selector exclusivo de DMs (`GET /api/dms`, cualquier usuario autenticado).
- `[08]` Privacidad de fichas de compañeros y fila única (`Ver` + `Editar`) en Campañas.
- `[09]` Login y registro con **usuario insensible a mayúsculas** (`case-insensitive`) manteniendo la **contraseña 100 % case-sensitive** (bcrypt vía `buddy.hashers`).
- `[10]` **Cambio de contraseña integrado en "Mi cuenta"**: `POST /api/account/change-password` (check-auth) con `{:current-password :new-password}`; 401 si la actual no coincide, 400 si la nueva tiene menos de 6 caracteres, 200 al guardar; tarjeta bilingüe en la UI con validación en cliente (coincidencia + longitud), campos que se limpian y confirmación verde al guardar.
- `[11]` **Deduplicación inteligente** de los catálogos de objetos mágicos, equipo, armas y armaduras (`mi5e/dedup-items` + `entity/selection-options`): por `:key` y por nombre normalizado + categoría/rareza, priorizando la definición completa (SRD), **sin alterar ninguna `:key` persistida** (los mapas de búsqueda conservan todas las claves; las fichas existentes no pierden equipo). Compendio y selectores muestran cada objeto una sola vez en ES y EN.
- `[12]` Herramientas de **importación y migración desde DMV** (`dev/dmv_import.clj`, `scripts/import-dmv-characters.py`).
- `[13]` **Ejecución oculta y automatización en Windows**: `orcpub.bat` / `scripts/orcpub-ctl.ps1` (tareas programadas ocultas), `scripts/run-hidden.vbs`, backups diarios (`backup.bat` → `backups/`), Tailscale Funnel gestionado.
- `[14]` **Suite de certificación E2E automatizada** en `scripts/e2e/` (API + UI con Playwright), p.ej. `scripts/e2e/e2e_account_and_dedup.py` (cambio de contraseña, dedup ES/EN, usuarios, fichas y campaña).
- `[15]` **Auditoría y limpieza de traducciones ES corruptas** (basura de tablas PDF/OCR y spanglish) sin regex palabra-por-palabra: `scripts/i18n/audit_dirty_translations.py` detecta entradas sucias en `translations_es.edn` y `homebrew/*.orcbrew` (comparado con el EN de `backups/`) y las exporta a `logs/pending_translations.json`; se retraducen por lotes desde el original en inglés a `logs/clean_translations_es.json`; `scripts/i18n/apply_and_validate_es.py` valida (sin palabras inglesas ni secuencias de tabla) e inyecta por spans sin tocar `:key`, validando la sintaxis con `clojure.edn/read-string` (`scripts/i18n/validate_edn.clj`). Tras editar el `.orcbrew`: `POST /api/homebrew/reload-dir` como DM y, si hubiera overrides obsoletos en `shared-custom`, `PUT /api/homebrew` con el contenido limpio. Verificación E2E: `scripts/e2e/e2e_i18n_clean_es.py`.

---

## Aviso de contenido SRD (importante)

Este repositorio incluye **exclusivamente contenido SRD** (System Reference Document 5.1):
el código fuente de `src/cljc/orcpub/dnd/e5/*.cljc` y el overlay
`resources/public/i18n/translations_es.edn` (solo terminología y entradas SRD).

**No se distribuyen archivos `.orcbrew` ni índices de contenido no-SRD**: están excluidos
de Git (`.gitignore`) y se conservan solo en el disco local del administrador
(`homebrew/*.orcbrew`, `resources/public/i18n/all_content_en_names.edn`, `data-pro/`,
`backups/`, `logs/`, PDFs no-SRD y volcados de personajes).


### Guía paso a paso para incorporar tu propio `.orcbrew` bilingüe

1. **Copia el `.orcbrew` original en inglés** a `homebrew/` (p.ej. `homebrew/mi-coleccion.orcbrew`)
   y extrae el índice de nombres en inglés a `resources/public/i18n/all_content_en_names.edn`
   (puedes generarlo con `scripts/i18n/build_en_names_index.py`).
2. **Tradúcelo al español** sin tocar el 100 % de las claves `:key`:
   ```bash
   python scripts/i18n/translate_orcbrew_es.py --input homebrew/mi-coleccion.orcbrew \
       --output homebrew/mi-coleccion-es.orcbrew --en-index resources/public/i18n/all_content_en_names.edn
   ```
   (apóyate en el glosario oficial D&D 5e en español o en fuentes de referencia en español).
3. **Recarga el contenido global** sin reiniciar: `POST /api/homebrew/reload-dir` como DM
   (o reinicia con `.\orcpub restart`).
4. **Verifica la alternancia ES | EN** en la barra superior de la aplicación.

> Si `all_content_en_names.edn` no existe (instalación limpia), la app sigue funcionando:
> `ensure-en-overlay!` en `src/cljc/orcpub/i18n.cljc` lo ignora silenciosamente y el modo EN
> usa los nombres originales del código SRD.

---

## Desarrollo local

```bash
git clone <este-repositorio>
cd orcpub
lein fig:build          # compila el CLJS a resources/public/js/compiled/
./menu                  # o .\orcpub start en Windows (servicios ocultos)
# app en http://localhost:18892  (health: GET /health)
```

- Base de datos: Datomic Pro con transactor en `4336` (peer) / `4337` (H2), datos en `data-pro/` (no versionados).
- Backups: `.\backup.bat` → ZIP en `backups/` (se conservan los últimos 10).
- Suite E2E: `python scripts/e2e/e2e_account_and_dedup.py` (requiere los servicios activos).
- Diagnóstico de duplicados de objetos: `python scripts/diag_dup_items.py`.

## Licencia

Ver [LICENSE](LICENSE). El contenido SRD está sujeto a la Open Game License 5.1
(ver `resources/public/dnld/SRD-OGL_V5.1.pdf`).
