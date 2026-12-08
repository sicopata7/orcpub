(ns orcpub.i18n
  "Capa i18n NO DESTRUCTIVA: traduce SOLO en capa de visualización.

  Regla de oro: NUNCA se traduce ni modifica una :key/keyword interna
  (:fireball, :str, :stealth, :evocation...), un prerrequisito mecanico ni un
  dato persistido en Datomic. Todo lo traducido vive exclusivement aqui, en
  el diccionario de presentacion, y se aplica al renderizar.

  - (t key)               -> string traducido o la key tal cual (fallback 100%)
  - (t-label category key default-en) -> busca en el overlay/glosario; si no hay,
    devuelve default-en intacto (fallback seguro, no rompe nada).
  - (translate-entity type entity) -> para entidades SRD ({:name \"Fireball\" :key :fireball}):
    traduce :name via overlay por :key o por nombre normalizado; el resto del mapa
    (mecanicas, prerrequisitos, keys) queda INTACTO.

  El diccionario base vive inline (glosario oficial ES); el overlay
  resources/public/i18n/translations_es.edn se puede cargar con (load-overlay! m)
  para ampliar sin tocar codigo."
  (:require [clojure.string :as s]
            #?(:clj [clojure.edn :as edn])
            #?(:cljs [cljs.reader :as edn])
            #?(:cljs [re-frame.core :as rf])))

(def ^:private overlay (atom {}))
;; Indice EN (nombres/descripciones originales en ingles) cargado desde
;; /i18n/all_content_en_names.edn para poder volver a EN sin duplicar la BD.
(def ^:private en-overlay (atom {}))
;; Indice inverso nombre-ES (lower) -> nombre-EN, construido al cargar el indice EN
;; cruzandolo con el overlay ES ya cargado.
(def ^:private en-reverse (atom {}))

;; by-name se define mas abajo pero display-name la usa: declare para que el
;; compilador JVM (que no admite forward-refs) lo resuelva al cargar el ns.
(declare by-name)

;; Idioma activo: :es (por defecto en el navegador) o :en.
;; En JVM (tests/servidor) por defecto :en = identidad (sin traducir), para no
;; romper los tests JVM de pdf_spec ni ningun flujo del servidor.
(def lang #?(:clj (atom :en) :cljs (atom :es)))

;; Idioma forzado por request (p.ej. el servidor fija *force-lang* al generar
;; el PDF segun el :pdf-lang que envia el cliente en el spec). nil (por defecto)
;; => se usa @lang: comportamiento identico al de antes en cliente y tests.
(def ^:dynamic *force-lang* nil)

(defn current-lang [] (or *force-lang* @lang))
(defn es? [] (= :es (current-lang)))
(defn- normalize-lang [l] (if (= "en" (s/lower-case (str (name l)))) :en :es))

#?(:cljs (defn- ls-get [k] (when js/localStorage (.getItem js/localStorage k)))
   :clj  (defn- ls-get [_] nil))

(defn set-lang!
  "Fija el idioma activo (:es | :en) y lo persiste en localStorage (cljs)."
  [l]
  (let [l (normalize-lang l)]
    (reset! lang l)
    #?(:cljs (when js/localStorage (.setItem js/localStorage "orcpub_lang" (name l)))))
  nil)

#?(:cljs (defonce ^:private en-loading (atom false))
   :clj  (defonce ^:private en-loading (atom false)))

(def base-dict
  {:abilities {:str "Fuerza" :dex "Destreza" :con "Constitución" :int "Inteligencia"
               :wis "Sabiduría" :cha "Carisma"
               :strength "Fuerza" :dexterity "Destreza" :constitution "Constitución"
               :intelligence "Inteligencia" :wisdom "Sabiduría" :charisma "Carisma"}
   :skills {:acrobatics "Acrobacias" :animal-handling "Trato con animales" :arcana "Arcanos"
            :athletics "Atletismo" :deception "Engaño" :history "Historia" :insight "Perspicacia"
            :intimidation "Intimidación" :investigation "Investigación" :medicine "Medicina"
            :nature "Naturaleza" :perception "Percepción" :performance "Interpretación"
            :persuasion "Persuasión" :religion "Religión" :sleight-of-hand "Juego de manos"
            :stealth "Sigilo" :survival "Supervivencia"}
   :schools {:abjuration "Abjuración" :conjuration "Conjuración" :divination "Adivinación"
             :enchantment "Encantamiento" :evocation "Evocación" :illusion "Ilusión"
             :necromancy "Nigromancia" :transmutation "Transmutación"}
   :damage {:acid "ácido" :bludgeoning "contundente" :cold "frío" :fire "fuego" :force "fuerza"
            :lightning "rayo" :necrotic "necrótico" :piercing "perforante" :poison "veneno"
            :psychic "psíquico" :radiant "radiante" :slashing "cortante" :thunder "trueno"}
   :conditions {:blinded "Cegado" :charmed "Hechizado" :deafened "Ensordecido"
                :exhaustion "Agotamiento" :frightened "Atemorizado" :grappled "Agarcado"
                :incapacitated "Incapacitado" :invisible "Invisible" :paralyzed "Paralizado"
                :petrified "Petrificado" :poisoned "Envenenado" :prone "Tumbado"
                :restrained "Retenido" :stunned "Aturdido" :unconscious "Inconsciente"
               :disease "Enfermedad"}
   :sizes {:tiny "Diminuto" :small "Pequeño" :medium "Mediano" :large "Grande"
           :huge "Enorme" :gargantuan "Gargantuesco"}
   :classes {:barbarian "Bárbaro" :bard "Bardo" :cleric "Clérigo" :druid "Druida"
             :fighter "Guerrero" :monk "Monje" :paladin "Paladín" :ranger "Explorador"
             :rogue "Pícaro" :sorcerer "Hechicero" :warlock "Brujo" :wizard "Mago"}
   :races {:human "Humano" :elf "Elfo" :dwarf "Enano" :halfling "Mediano" :dragonborn "Dracónido"
           :gnome "Gnomo" :half-elf "Semielfo" :half-orc "Semiorco" :tiefling "Tiflin"}
   :ability-abbrev {:str "FUE" :dex "DES" :con "CON" :int "INT" :wis "SAB" :cha "CAR"
                    :strength "FUE" :dexterity "DES" :constitution "CON"
                    :intelligence "INT" :wisdom "SAB" :charisma "CAR"}
   :coins {:cp "PC" :sp "PP" :ep "PE" :gp "PO" :pp "PPT"
           :copper "PC" :silver "PP" :electrum "PE" :gold "PO" :platinum "PPT"}
   :rarities {:common "Común" :uncommon "Poco común" :rare "Raro" :very-rare "Muy raro"
              :legendary "Legendario" :artifact "Artefacto"}
   :alignments {:lawful-good "Legal bueno" :neutral-good "Neutral bueno" :chaotic-good "Caótico bueno"
                :lawful-neutral "Legal neutral" :neutral "Neutral" :chaotic-neutral "Caótico neutral"
                :lawful-evil "Legal malvado" :neutral-evil "Neutral malvado" :chaotic-evil "Caótico malvado"}
   :ui {:race "Raza" :class "Clase" :background "Trasfondo" :abilities "Características"
        :equipment "Equipo" :spells "Conjuros" :feats "Dotes" :description "Descripción"
        :characters "Personajes" :character-builder "Constructor de personajes"
        :campaigns "Campañas" :save "Guardar" :new "Nuevo" :clone "Clonar" :random "Aleatorio"
        :export "Exportar" :view "Ver" :edit "Editar" :delete "Eliminar" :level "Nivel" :lvl "Nv."
        :hit-points "Puntos de golpe" :max-hit-points "Puntos de golpe máximos" :hit-dice "Dados de golpe"
        :armor-class "Clase de Armadura" :ac "CA" :initiative "Iniciativa" :speed "Velocidad"
        :darkvision "Visión en la oscuridad" :critical-hits "Golpes críticos"
        :number-of-attacks "Número de ataques" :passive-perception "Percepción pasiva"
        :proficiency-bonus "Bonificador por competencia" :inspiration "Inspiración"
        :death-saves "Salvaciones contra la muerte" :experience-points "Puntos de experiencia"
        :combat "Combate" :skills "Habilidades" :proficiencies "Competencias" :languages "Idiomas"
        :player "Jugador" :dm "DM" :campaign "Campaña" :name "Nombre"
        :saving-throws "Tiradas de salvación" :conditions "Condiciones" :resistances "Resistencias"
        :monsters "Monstruos" :items "Objetos" :my-content "Mi contenido"
        :encounters "Encuentros" :generators "Generadores" :parties "Grupos"
        :save-new-character "Guardar nuevo personaje" :character-list "Lista de personajes"
        :spell-list "Lista de conjuros" :monster-list "Lista de monstruos"
        :item-list "Lista de objetos" :combat-tracker "Seguimiento de combate"
        :encounter-builder "Constructor de encuentros" :ability-scores "Puntuaciones de característica"
        :class-level "Clase / Nivel" :character-name "Nombre del personaje"
        :player-name "Nombre del jugador" :option-sources "Fuentes de opciones" :weapons "Armas"
        :armor "Armadura" :treasure "Tesoro" :age "Edad" :sex "Sexo"
        :unassigned "-- Sin asignar --" :none "Ninguna" :character-page "Hoja de personaje"
        :monster-page "Página de monstruo" :spell-page "Página de conjuro" :item-page "Página de objeto"
        :my-characters "Mis personajes" :search "buscar" :login "INICIAR SESIÓN" :logout "CERRAR SESIÓN"
        :account "CUENTA"
        :character-list-tab "Lista de personajes" :parties-tab "Grupos"
        :spell-list-tab "Lista de conjuros" :spell-builder-tab "Constructor de conjuros"
        :monster-list-tab "Lista de monstruos" :monster-builder-tab "Constructor de monstruos"
        :item-list-tab "Lista de objetos" :item-builder-tab "Constructor de objetos"
        :combat-tracker-tab "Seguimiento de combate" :encounter-builder-tab "Constructor de encuentros"
        :content-list "Lista de contenido" :feat-builder "Constructor de dotes"
        :background-builder "Constructor de trasfondos" :language-builder "Constructor de idiomas"
        :race-builder "Constructor de razas" :subrace-builder "Constructor de subrazas"
        :class-builder "Constructor de clases" :subclass-builder "Constructor de subclases"
        :invocation-builder "Constructor de invocaciones" :boon-builder "Constructor de dones"
        :selection-builder "Constructor de selecciones"
        :attacks "Ataques" :spellcasting "Lanzamiento de conjuros"
        :spellcasting-ability "Característica de lanzamiento de conjuros"
        :spell-preparation "Preparación de conjuros" :can-prepare "Se puede preparar" :per-day "/día"
        :dont-prepare-spells "No necesitas preparar conjuros"
        :spells-by-level "Conjuros por nivel" :show-all "Mostrar todos"
        :hide-unprepared "Ocultar no preparados" :unprepared-hidden "(no preparados ocultos)"
        :remaining "restantes" :prepared? "¿Preparado?" :prepared-name "¿Preparado? / Nombre"
        :source "Fuente" :src "Fuente" :ability "Car." :aby "Car." :dc "CD" :mod "Mod"
        :attack "Ataque" :atk "Atq" :damage "Daño" :dmg "Daño"
        :proficient? "¿Competente?" :prof? "¿Comp?" :expertise? "¿Pericia doble?" :expertise "Pericia doble"
        :bonus "Bonificación" :details "Detalles" :qty "Cant."
        :tools "Herramientas" :tool-proficiencies "Competencias con herramientas"
        :weapon-proficiencies "Competencias con armas" :armor-proficiencies "Competencias con armaduras"
        :equipped-items "Objetos equipados" :worn-armor "Armadura equipada"
        :wielded-shield "Escudo empuñado" :other-magic-items "Otros objetos mágicos"
        :other-equipment "Otro equipo" :features "Rasgos" :features-traits "Rasgos y atributos"
        :features-traits-and-feats "Rasgos, dotes y atributos"
        :personality-traits "Rasgos de personalidad" :ideals "Ideales" :bonds "Vínculos" :flaws "Defectos"
        :cantrip "Truco" :cantrips "Trucos"
        :casting-time "Tiempo de lanzamiento" :range "Alcance" :duration "Duración"
        :components "Componentes" :school "Escuela" :ritual "(ritual)"
        :can-be-cast-as-ritual "(se puede lanzar como ritual)"
        :roll "Tirar" :check "prueba"
        :roll-hint "ctrl+clic para ventaja, shift+clic para desventaja"
        :cast-spell "lanzar conjuro" :cast-at-level "Lanzar a nivel"
        :two-handed "(dos manos)" :off-hand "(mano secundaria)" :unarmored "(sin armadura)"
        :armored "(con armadura)" :swim "(nadar)" :fly "(volar)" :melee "cuerpo a cuerpo"
        :ranged "a distancia" :hide "ocultar" :show "mostrar"
        :base-ac "CA base" :stealth-disadvantage "desventaja en Sigilo" :type "Tipo" :weight "Peso"
        :lbs "lb" :min-strength "Fuerza mínima" :magical-ac-bonus "Bonificación mágica a la CA"
        :shield-base-ac-bonus "CA base del escudo" :shield-magical-ac-bonus "Bonificación mágica del escudo"
        :max-dex-ac-bonus "Bonificación máx. de DES a la CA" :stealth-disadvantage? "¿Desventaja en Sigilo?"
        :armor-prefix "Armadura: " :shield-prefix "Escudo: " :yes "Sí" :no "No"
        :base-armor "Armadura base" :armor-type "Tipo de armadura" :all "Todas"
        :weapon-type "Tipo de arma" :base-weapon "Arma base" :all-swords "Todas las espadas"
        :all-axes "Todas las hachas" :custom "Personalizada" :base-weapon-details "Detalles del arma base"
        :finesse? "¿Sutileza?" :versatile? "¿Versátil?" :attunement "Requiere sintonización"
        :requires-attunement "(requiere sintonización" :any "Cualquiera" :spellcaster "Lanzador de conjuros"
        :good "Bueno" :evil "Malvado" :gold "Oro" :silver "Plata" :copper "Cobre"
        :electrum "Electrum" :platinum "Platino"
        :bonus-actions "Acciones adicionales" :actions "Acciones" :reactions "Reacciones"
        :other-traits "Otros rasgos" :damage-resistances "Resistencias al daño"
        :damage-immunities "Inmunidades al daño" :condition-immunities "Inmunidades a estados"
        :immunities "Inmunidades" :ft " pies" :create-pdf "Crear PDF" :pdf-options "Opciones de PDF"
        :other-pdfs "Otros PDF" :vincular "Vincular" :vincular-ficha "Vincular ficha…"
        :jugador-placeholder "Jugador…" :jugadores "Jugadores:" :sin-jugadores "Sin jugadores"
        :dm-prefix "DM: " :subclass "Subclase" :sub "Sub." :mult "Mult." :multiplier "Multiplicador"
        :tot "Tot." :total "Total" :total-spellcaster-levels "Niveles totales de lanzador de conjuros"
        :selections "Selecciones" :collapse "plegar" :open "abrir" :clear "limpiar"
         ;; --- claves anadidas PROMPT 4A (cabeceras de conjuros y ficha ES) ---
         :slots "Espacios" :spell-slots "Espacios de conjuro" :caster-levels "Niveles de lanzador"
         :multiclass "multiclase" :levels "Niveles" :no-levels "Sin niveles aún"
         :classes "Clases" :no-classes "Sin clases aún" :create-party "Crear grupo"
         :level-up "Subir de nivel" :notes "Notas" :damage-vulnerabilities "Vulnerabilidades al daño"
         :senses "Sentidos" :challenge "Desafío" :damage-type "Tipo de daño"
         :magical-damage-bonus "Bonificación mágica al daño" :magical-attack-bonus "Bonificación mágica al ataque"
         :proficient "Competente" :finesse "Sutileza" :versatile "Versátil"
         :main-hand-weapon "Arma principal" :off-hand-weapon "Arma secundaria"
         :finish-long-rest "terminar descanso largo" :finish-short-rest "terminar descanso corto"
         :new-item "Nuevo objeto" :cancel "Cancelar" :known "Conocidos" :prepared "Preparados"
         :appearance "Apariencia"
         :gain-cantrips "¿Esta clase obtiene trucos?"
         :how-many-cantrips "¿Cuántos trucos conoce esta clase en nivel 1?"
         :cantrip-levels "¿En qué otros niveles obtiene trucos esta clase?"
         :select-spell-lists "Selecciona conjuros de los que puede elegir esta clase"
         :summary "Resumen" :has-spell-slots "¿Esta clase tiene espacios de conjuro?"
         :except-cantrips "Excepto los trucos, no necesitas seleccionar conjuros conocidos porque puedes preparar cualquier conjuro de la lista de tu clase"
          ;; --- anadido PROMPT 4B (etiquetas de tarjetas PDF server-side) ---
          :spell-mod "Mod. de conjuro"
          ;; --- Mi cuenta / Change Password (ES|EN) ---
          :my-account "Mi cuenta" :delete-account "Eliminar cuenta"
          :change-password "Cambiar contraseña" :current-password "Contraseña actual"
          :new-password "Nueva contraseña" :confirm-new-password "Confirmar nueva contraseña"
          :password-changed-successfully "Contraseña cambiada correctamente"
          :passwords-dont-match "Las contraseñas no coinciden"
          :new-password-too-short "La nueva contraseña debe tener al menos 6 caracteres"
          :wrong-current-password "La contraseña actual no es correcta"
          :password-change-failed "No se pudo cambiar la contraseña. Inténtalo de nuevo."
          :username "Usuario" :email "Correo electrónico"
          :delete-account-question "¿Seguro que quieres eliminar tu cuenta, tus personajes y tus datos asociados?"
          ;; --- Subida de imagen de personaje al servidor (ES|EN) ---
          :character-image "Imagen del personaje" :upload-image "Subir imagen"
          :uploading "Subiendo…" :remove-image "Quitar imagen"
          :upload-failed "Error al subir la imagen; inténtalo de nuevo o revisa el tamaño (máx. 5 MB)"
          :image-too-large "La imagen supera el máximo de 5 MB"
          :image-type-not-allowed "Tipo de imagen no permitido (usa PNG, JPG, WEBP o GIF)"
          :image-url-label "URL de la imagen (opcional)"}})

(defn load-overlay!
  "Mezcla un mapa {categoria {key-lower-case -> texto}} en el overlay (capa de
  presentacion). No toca ninguna keyword persistida."
  [m]
  (when (map? m)
    (swap! overlay (fn [acc] (merge-with merge acc m))))
  nil)

(defn- norm-key [k]
  (s/lower-case (if (keyword? k) (name k) (str k))))

(defn- unwrap
  "Las entradas del overlay generado son mapas {:nombre \"ES\" :pagina n :texto \"...\"};
  para etiquetas solo nos interesa :nombre. Los valores planos pasan tal cual."
  [v]
  (if (and (map? v) (contains? v :nombre))
    (:nombre v)
    v))

(defn load-en-overlay!
  "Carga el indice EN {:categoria {:key {:name .. :description ..}}} y construye
  el indice inverso ES->EN cruzandolo con el overlay ES ya cargado."
  [m]
  (when (map? m)
    (reset! en-overlay m)
    (reset! en-reverse
            (into {}
                  (for [[cat entries] m
                        :when (map? entries)
                        [k v] entries
                        :when (map? v)
                        :let [es-n (or (some-> (get-in @overlay [cat k]) unwrap)
                                       (some-> (get-in @overlay [cat (norm-key k)]) unwrap))]
                        :when (and (string? es-n) (string? (:name v)))]
                    [(s/lower-case es-n) (:name v)]))))
  nil)

(defn- lookup
  "Busca solo en modo :es. En modo :en devuelve nil (el llamador usa el fallback
  en ingles original)."
  [category key]
  (when (es?)
    (let [nk (norm-key key)
          ck (keyword nk)]
      (or (some-> (get-in @overlay [category nk]) unwrap)
          (some-> (get-in @overlay [category ck]) unwrap)
          (get-in base-dict [category ck])
          (get-in base-dict [category nk])
          (get-in base-dict [:ui ck])
          (get-in base-dict [:ui nk])))))

(defn- en-entry [category key]
  (when key
    (let [nk (norm-key key)
          ck (keyword nk)]
      (or (get-in @en-overlay [category nk])
          (get-in @en-overlay [category ck])))))

(defn- en-name-any [key]
  (when key
    (let [nk (norm-key key)
          ck (keyword nk)]
      (some (fn [[_cat entries]]
              (when (map? entries)
                (some-> (or (get entries nk) (get entries ck)) :name)))
            @en-overlay))))

(defn- to-en [es-name]
  (if (string? es-name)
    (or (get @en-reverse (s/lower-case es-name)) es-name)
    es-name))

(defn en-description [category key]
  (some-> (en-entry category key) :description))

(defn display-name
  "Nombre visible de una entidad segun idioma activo.
   - :es -> overlay/base-dict por :key y por nombre EN (by-name); fallback original.
   - :en -> indice EN por :key (en la categoria o en cualquiera) o por nombre ES
     inverso; fallback original (los datos SRD nativos ya son ingles)."
  [category key fallback]
  (if (es?)
    (or (and key (lookup category key))
        (and (string? fallback) (by-name fallback))
        fallback)
    (or (and key (some-> (en-entry category key) :name))
        (and key (en-name-any key))
        (and (string? fallback) (to-en fallback))
        fallback)))

(defn overlay-text
  "Texto largo de una entrada: en :es devuelve :texto del overlay ES (descripcion
  oficial); en :en devuelve :description del indice EN; nil si no hay. Solo visualizacion."
  [category key]
  (if (es?)
    (let [nk (norm-key key)
          ck (keyword nk)
          v (or (get-in @overlay [category nk])
                (get-in @overlay [category ck]))]
      (when (map? v) (:texto v)))
    (en-description category key)))

(defn by-name
  "En :es traduce un nombre EN (p.ej. \"Fireball\") via :by-name del overlay;
  en :en es la identidad. Fallback 100% transparente: devuelve el nombre original."
  [en-name]
  (if (and (es?) (string? en-name))
    (or (get-in @overlay [:by-name (s/lower-case en-name)])
        en-name)
    en-name))

(defn feature-label
  "Etiqueta visible de un rasgo/dote (feature): busca en :features y :feats por
   key kebab (:action-surge) y, como respaldo, por nombre EN en :by-name.
   En :en devuelve el fallback (nombre original en ingles). Fallback 100%."
  [feature-kw en-name]
  (or (and feature-kw (lookup :features feature-kw))
      (and feature-kw (lookup :feats feature-kw))
      (and (string? en-name) (by-name en-name))
      en-name))

(defn feature-text
  "Descripcion larga de un rasgo/dote: :texto del overlay :features/:feats por
   key kebab. En :en devuelve la descripcion EN del indice (si existe); nil si
   no hay (el llamador usa la descripcion original)."
  [feature-kw en-name]
  (or (overlay-text :features feature-kw)
      (overlay-text :feats feature-kw)
      (when (and (es?) (string? en-name))
        (get-in @overlay [:by-name (s/lower-case en-name)]))))

(defn t
  "Traduce una key de presentacion. Fallback: la key tal cual (nunca nil)."
  ([key] (t :ui key))
  ([category key]
   (or (lookup category key)
       (when (keyword? key) (name key))
       (str key))))

(defn t-label
  "Etiqueta visible: busca en overlay+glosario por (category, key); si no existe,
  devuelve default-en INTACTO (fallback seguro 100%: no rompe nada)."
  [category key default-en]
  (or (lookup category key) default-en))

(defn translate-entity
  "Traduce SOLO los campos de presentacion (:name y, en :en, :description) de una
  entidad SRD/homebrew para mostrar; TODO lo demas (keys, mecanicas, prerrequisitos,
  datos persistidos) queda INTACTO.
  - :es -> por :key y por :name (by-name); fallback: name original.
  - :en -> restaura el ingles original via indice EN (por :key o nombre ES inverso);
    fallback: original (los .cljc del SRD ya son ingles nativo)."
  [type entity]
  (if-not (map? entity)
    entity
    (let [k (:key entity)
          nm (:name entity)
          new-name (display-name type k nm)]
      (cond-> entity
        (and new-name (not= new-name nm)) (assoc :name new-name)
        (and (not (es?)) (:description entity))
        (as-> e (if-let [en-desc (en-description type k)]
                  (assoc e :description en-desc)
                  e))))))

;; ---------------------------------------------------------------------------
;; Traductor de medidas de conjuros (tiempos de lanzamiento, alcances, duraciones)
;; ---------------------------------------------------------------------------

(def ^:private unit-words
  "Pares [EN, ES] ordenados (los mas largos primero) para traducir medidas."
  [["bonus actions" "acciones adicionales"] ["bonus action" "acción adicional"]
   ["actions" "acciones"] ["action" "acción"]
   ["reactions" "reacciones"] ["reaction" "reacción"]
   ["minutes" "minutos"] ["minute" "minuto"]
   ["hours" "horas"] ["hour" "hora"]
   ["days" "días"] ["day" "día"]
   ["rounds" "asaltos"] ["round" "asalto"]
   ["turns" "turnos"] ["turn" "turno"]
   ["feet" "pies"] ["foot" "pie"]
   ["miles" "millas"] ["mile" "milla"]
   ["Concentration, up to" "Concentración, hasta"]
   ["Concentration" "Concentración"] ["up to" "hasta"]
   ["Until dispelled" "Hasta disiparse"]
   ["Instantaneous" "Instantáneo"]
   ["Self" "Personal"] ["Touch" "Toque"] ["Unlimited" "Ilimitado"]
   ["Special" "Especial"] ["Varies" "Variable"] ["see text" "ver texto"]
   ["see below" "ver más abajo"]])

(defn- re-esc [s] (s/replace s #"([.*+?^${}()|\[\]\\])" "\\\\$1"))

(defn t-measure
  "Traduce al ES oficial una cadena de medida EN ('1 action', '90 feet',
  '8 hours', 'Concentration, up to 1 minute', 'Self'...). En :en la devuelve tal cual."
  [txt]
  (if (or (not (es?)) (not (string? txt)))
    txt
    (reduce (fn [acc [en es]]
              (s/replace acc
                         (re-pattern (str "(?i)(?<![a-zA-ZÀ-ÿ])" (re-esc en) "(?![a-zA-ZÀ-ÿ])"))
                         es))
            txt
            unit-words)))

;; ---------------------------------------------------------------------------
;; Etiquetas de nivel de conjuro (cabeceras "Trucos" / "Nivel 1..9").
;; En :es usa el glosario oficial ES; en :en reproduce el texto ingles original.
;; ---------------------------------------------------------------------------

(defn ordinal-label
  "Ordinal de n: en :es \"1.º\" (etc.); en :en el original ingles (\"1st\")."
  [n]
  (if (es?)
    (str n ".º")
    (case n 1 "1st" 2 "2nd" 3 "3rd" (str n "th"))))

(defn spell-level-label
  "Cabecera de grupo de conjuros por nivel: :es -> \"Trucos\" / \"Nivel N\";
  :en -> \"Cantrip\" / \"Nth Level\" (formato original)."
  [lvl]
  (if (es?)
    (if (pos? lvl) (str (t :ui :level) " " lvl) (t :ui :cantrips))
    (if (pos? lvl) (str (ordinal-label lvl) " Level") "Cantrip")))


;; ---------------------------------------------------------------------------
;; Indice EN lazy + eventos/suscripcion re-frame (solo CLJS)
;; ---------------------------------------------------------------------------

#?(:cljs
   (defn ensure-en-overlay!
     "Descarga una sola vez /i18n/all_content_en_names.edn y fuerza repintado.
     En JVM es no-op."
     []
     (when (and (not @en-loading) (empty? @en-overlay))
       (reset! en-loading true)
       (-> (js/fetch "/i18n/all_content_en_names.edn" (clj->js {:headers {"Accept" "application/edn"}}))
           (.then (fn [r] (if (.-ok r) (.text r) "")))
           (.then (fn [txt]
                    (when (and txt (not (s/blank? txt)))
                      (try
                        (load-en-overlay! (edn/read-string txt))
                        (rf/dispatch [::bump])
                        (catch js/Object e (js/console.warn "i18n en-index no cargado:" e))))
                    (reset! en-loading false)))
           (.catch (fn [e] (js/console.warn "i18n en-index fetch fallo:" e)
                           (reset! en-loading false))))))
   :default
   (defn ensure-en-overlay! [] nil))

#?(:cljs
   (do
     (rf/reg-event-db ::bump (fn [db _] (update db :i18n-tick (fnil inc 0))))
     (rf/reg-sub ::lang (fn [db _] (get db ::lang (current-lang))))
     (rf/reg-fx ::apply-lang!
                (fn [l]
                  (set-lang! l)
                  (when (= :en (normalize-lang l))
                    (ensure-en-overlay!))))
     (rf/reg-event-fx ::set-lang
                      (fn [{:keys [db]} [_ l]]
                        (let [l (normalize-lang l)]
                          {:db (-> db (assoc ::lang l) (update :i18n-tick (fnil inc 0)))
                           ::apply-lang! l})))
     (rf/reg-event-fx ::init-lang
                      (fn [{:keys [db]} _]
                        (let [l (normalize-lang (or (ls-get "orcpub_lang") "es"))]
                          {:db (-> db (assoc ::lang l) (update :i18n-tick (fnil inc 0)))
                           ::apply-lang! l}))))
   :default nil)
