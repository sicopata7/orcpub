(ns orcpub.db.schema
  (:require [datomic.api :as d]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [cheshire.core :as json]
            [orcpub.modifiers :as mod]
            [orcpub.entity.strict :as se]
            [orcpub.dnd.e5.character :as char5e]
            [orcpub.dnd.e5.units :as units5e]
            [orcpub.dnd.e5.party :as party5e]
            [orcpub.dnd.e5.folder :as folder5e]
            [orcpub.dnd.e5.magic-items :as mi5e]
            [orcpub.dnd.e5.weapons :as weapon5e]
            [orcpub.dnd.e5.spells :as spells5e]
            [orcpub.dnd.e5.common :as common5e]
            [orcpub.dnd.e5.character.equipment :as char-equip-5e]
            [orcpub.common :as common]))

(defn string-prop [key]
  {:db/ident key
   :db/valueType :db.type/string
   :db/cardinality :db.cardinality/one})

(defn string-prop-no-history [key]
  {:db/ident key
   :db/valueType :db.type/string
   :db/cardinality :db.cardinality/one
   :db/noHistory true})

(defn fulltext-prop [key]
  {:db/ident key
   :db/valueType :db.type/string
   :db/cardinality :db.cardinality/one
   :db/fulltext true
   :db/noHistory true})

(defn long-prop [key]
  {:db/ident key
   :db/valueType :db.type/long
   :db/cardinality :db.cardinality/one})

(defn prop [key]
  {:db/ident key})

(defn long-type [cfg]
  (assoc cfg :db/valueType :db.type/long))

(defn no-history [cfg]
  (assoc cfg :db/noHistory true))

(defn many [cfg]
  (assoc cfg :db/cardinality :db.cardinality/many))

(defn one [cfg]
  (assoc cfg :db/cardinality :db.cardinality/one))

(defn long-prop-no-history [key]
  {:db/ident key
   :db/valueType :db.type/long
   :db/cardinality :db.cardinality/one
   :db/noHistory true})

(defn bool-prop [key]
  {:db/ident key
   :db/valueType :db.type/boolean
   :db/cardinality :db.cardinality/one})

(defn bool-prop-no-history [key]
  {:db/ident key
   :db/valueType :db.type/boolean
   :db/cardinality :db.cardinality/one
   :db/noHistory true})

(defn kw-prop [key]
  {:db/ident key
   :db/valueType :db.type/keyword
   :db/cardinality :db.cardinality/one})

(defn kw-prop-no-history [key]
  {:db/ident key
   :db/valueType :db.type/keyword
   :db/cardinality :db.cardinality/one
   :db/noHistory true})

(defn many-ref [key]
  {:db/ident key
   :db/valueType :db.type/ref
   :db/cardinality :db.cardinality/many
   :db/isComponent true})

(defn many-ref-no-history [key]
  {:db/ident key
   :db/valueType :db.type/ref
   :db/cardinality :db.cardinality/many
   :db/isComponent true
   :db/noHistory true})

(defn ref-no-history [key]
  {:db/ident key
   :db/valueType :db.type/ref
   :db/cardinality :db.cardinality/one
   :db/isComponent true
   :db/noHistory true})

(defn many-kws [key]
  {:db/ident key
   :db/valueType :db.type/keyword
   :db/cardinality :db.cardinality/many})

(defn many-kws-no-history [key]
  {:db/ident key
   :db/valueType :db.type/keyword
   :db/cardinality :db.cardinality/many
   :db/noHistory true})

(def user-schema
  [{:db/ident :orcpub.user/username
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one}
   {:db/ident :orcpub.user/first-and-last-name
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one}
   {:db/ident :orcpub.user/email
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one}
   {:db/ident :orcpub.user/password
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one}
   {:db/ident :orcpub.user/send-updates?
    :db/valueType :db.type/boolean
    :db/cardinality :db.cardinality/one}
   {:db/ident :orcpub.user/verified?
    :db/valueType :db.type/boolean
    :db/cardinality :db.cardinality/one}
   {:db/ident :orcpub.user/verification-key
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one}
   {:db/ident :orcpub.user/created
    :db/valueType :db.type/instant
    :db/cardinality :db.cardinality/one}
   {:db/ident :orcpub.user/verification-sent
    :db/valueType :db.type/instant
    :db/cardinality :db.cardinality/one}
   {:db/ident :orcpub.user/password-reset-sent
    :db/valueType :db.type/instant
    :db/cardinality :db.cardinality/one}
   {:db/ident :orcpub.user/password-reset
    :db/valueType :db.type/instant
    :db/cardinality :db.cardinality/one}
   {:db/ident :orcpub.user/password-reset-key
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one}
   {:db/ident :orcpub.user/pending-email
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one}
   {:db/ident :orcpub.user/following
    :db/valueType :db.type/ref
    :db/cardinality :db.cardinality/many}
   {:db/ident :orcpub.user/patron
    :db/valueType :db.type/boolean
    :db/cardinality :db.cardinality/one}
   {:db/ident :orcpub.user/patron-tier
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one}
   {:db/ident :orcpub.user/last-login
    :db/valueType :db.type/instant
    :db/cardinality :db.cardinality/one}
   {:db/ident :orcpub.user/role
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one}])

(def entity-schema
  [{:db/ident ::se/key
    :db/valueType :db.type/keyword
    :db/cardinality :db.cardinality/one}
   {:db/ident ::se/owner
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one}
   {:db/ident ::se/homebrew?
    :db/valueType :db.type/boolean
    :db/cardinality :db.cardinality/one}
   {:db/ident ::se/option
    :db/valueType :db.type/ref
    :db/cardinality :db.cardinality/one
    :db/isComponent true}
   {:db/ident ::se/options
    :db/valueType :db.type/ref
    :db/cardinality :db.cardinality/many
    :db/isComponent true}
   {:db/ident ::se/values
    :db/valueType :db.type/ref
    :db/cardinality :db.cardinality/one
    :db/isComponent true}
   {:db/ident ::se/summary
    :db/valueType :db.type/ref
    :db/cardinality :db.cardinality/one
    :db/isComponent true}
   {:db/ident ::se/selections
    :db/valueType :db.type/ref
    :db/cardinality :db.cardinality/many
    :db/isComponent true}
   {:db/ident ::se/int-value
    :db/valueType :db.type/long
    :db/cardinality :db.cardinality/one}
   {:db/ident ::se/string-value
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one}
   {:db/ident ::se/map-value
    :db/valueType :db.type/ref
    :db/cardinality :db.cardinality/one
    :db/isComponent true}])

(def entity-type-schema
  [{:db/ident ::se/type
    :db/valueType :db.type/keyword
    :db/cardinality :db.cardinality/one}
   {:db/ident ::se/game
    :db/valueType :db.type/keyword
    :db/cardinality :db.cardinality/one}
   {:db/ident ::se/game-version
    :db/valueType :db.type/keyword
    :db/cardinality :db.cardinality/one}])

(def character-schema
  (concat
   [{:db/ident ::char5e/share?
    :db/valueType :db.type/boolean
     :db/cardinality :db.cardinality/one}
    {:db/ident ::char5e/prepared-spells-by-class
     :db/valueType :db.type/ref
     :db/cardinality :db.cardinality/many
     :db/isComponent true
     :db/noHistory true}
    {:db/ident ::char5e/prepared-spells
     :db/valueType :db.type/keyword
     :db/cardinality :db.cardinality/many
     :db/noHistory true}
    {:db/ident ::char5e/current-hit-points
     :db/valueType :db.type/long
     :db/cardinality :db.cardinality/one
     :db/noHistory true}
    {:db/ident ::char5e/notes
     :db/valueType :db.type/string
     :db/cardinality :db.cardinality/one
     :db/noHistory true}
    {:db/ident ::char5e/assigned-dm-id
     :db/valueType :db.type/string
     :db/cardinality :db.cardinality/one}
    ;; RBAC: jugador propietario, DM y campaña asociada de la ficha.
    ;; Se guardan dentro del componente ::se/values del personaje (igual que
    ;; el resto de campos de la ficha) para que hagan round-trip con el frontend.
    {:db/ident :orcpub.character/player
     :db/valueType :db.type/string
     :db/cardinality :db.cardinality/one
     :db/noHistory true}
    {:db/ident :orcpub.character/dm
     :db/valueType :db.type/string
     :db/cardinality :db.cardinality/one
     :db/noHistory true}
    {:db/ident :orcpub.character/campaign-id
     :db/valueType :db.type/string
     :db/cardinality :db.cardinality/one
     :db/noHistory true}]
   (map
    many-ref
    [::char5e/custom-equipment
     ::char5e/custom-treasure
     ::char5e/classes])
   (map
    long-prop
    [::char5e/str
     ::char5e/dex
     ::char5e/con
     ::char5e/int
     ::char5e/wis
     ::char5e/cha
     ::char5e/level
     ::char5e/xps])
   (map
    kw-prop-no-history
    [::char5e/worn-armor
     ::char5e/wielded-shield
     ::char5e/main-hand-weapon
     ::char5e/off-hand-weapon])
   (map
    fulltext-prop
    [::char5e/character-name
     ::char5e/description])
   (map
    string-prop
    [::char5e/race-name
     ::char5e/subrace-name
     ::char5e/class-name
     ::char5e/subclass-name
     ::char5e/weight
     ::char5e/faction-image-url
     ::char5e/hair
     ::char5e/player-name
     ::char5e/skin
     ::char5e/height
     ::char5e/flaws
     ::char5e/faction-image-url-failed
     ::char5e/image-url
     ::char5e/description
     ::char5e/personality-trait-1
     ::char5e/eyes
     ::char5e/age
     ::char5e/sex
     ::char5e/ideals
     ::char5e/personality-trait-2
     ::char5e/image-url-failed
     ::char5e/bonds
     ::char5e/faction-name])))

(def features-used-schema
  (concat
   [{:db/ident ::char5e/features-used
     :db/valueType :db.type/ref
     :db/isComponent true
     :db/cardinality :db.cardinality/one
     :db/noHistory true}
    (ref-no-history ::spells5e/slots-used)]
   (for [i (range 1 10)]
     (->> (common5e/slot-level-key i)
         prop
         long-type
         many
         no-history))
   (map
    (fn [unit]
      {:db/ident unit
       :db/valueType :db.type/string
       :db/cardinality :db.cardinality/many
       :db/noHistory true})
    [::units5e/minute
     ::units5e/hour
     ::units5e/turn
     ::units5e/day
     ::units5e/round
     ::units5e/rest
     ::units5e/long-rest])))

(def party-schema
  [{:db/ident ::party5e/owner
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one}
   {:db/ident ::party5e/name
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one}
   {:db/ident ::party5e/character-ids
    :db/valueType :db.type/ref
    :db/cardinality :db.cardinality/many}])

(def folder-schema
  [{:db/ident ::folder5e/owner
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one}
   {:db/ident ::folder5e/name
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one}
   {:db/ident ::folder5e/character-ids
    :db/valueType :db.type/ref
    :db/cardinality :db.cardinality/many}])

(def character-equipment-schema
  (concat
   [(string-prop ::char-equip-5e/name)
    (long-prop ::char-equip-5e/quantity)]
   (map
    bool-prop
    [::char-equip-5e/equipped?
     ::char-equip-5e/background-starting-equipment?
     ::char-equip-5e/class-starting-equipment?])))

(def magic-item-schema
  (concat
   (map
    string-prop-no-history
    [::mi5e/name
     ::mi5e/owner
     ::mi5e/description
     ::mi5e/string-arg])
   (map
    many-ref-no-history
    [::mod/args
     ::mi5e/modifiers])
   (map
    many-kws-no-history
    [::mi5e/subtypes
     ::mi5e/attunement])
   (map
    long-prop-no-history
    [::mod/int-arg
     ::mi5e/magical-damage-bonus
     ::mi5e/magical-attack-bonus
     ::mi5e/magical-ac-bonus])
   (map
    kw-prop-no-history
    [::mod/key
     ::mod/keyword-arg
     ::mi5e/type
     ::mi5e/rarity])))

(def weapon-schema
  (concat
   [(ref-no-history ::weapon5e/range)
    (ref-no-history ::weapon5e/versatile)]
   (map
    kw-prop-no-history
    [::weapon5e/type
     ::weapon5e/key
     ::weapon5e/damage-type])
   (map
    long-prop-no-history
    [::weapon5e/damage-die-count
     ::weapon5e/damage-die
     ::weapon5e/min
     ::weapon5e/max])
   (map
    bool-prop-no-history
    [::weapon5e/special?
     ::weapon5e/loading?
     ::weapon5e/melee?
     ::weapon5e/ranged?
     ::weapon5e/heavy?
     ::weapon5e/light?
     ::weapon5e/thrown?
     ::weapon5e/two-handed?
     ::weapon5e/finesse?
     ::weapon5e/reach?
     ::weapon5e/ammunition?])))

(def homebrew-schema
  [{:db/ident :orcpub.homebrew/name
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one}
   {:db/ident :orcpub.homebrew/content
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one}
   {:db/ident :orcpub.homebrew/owner
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one}
   {:db/ident :orcpub.homebrew/dm-assigned
    :db/valueType :db.type/ref
    :db/cardinality :db.cardinality/one
    :db/noHistory true}
   ;; Global server-wide homebrew content (.orcbrew plugins shared by all users).
   ;; One entity per :orcpub.homebrew/key — the well-known key "global-content"
   ;; holds the whole shared library as an EDN string in :orcpub.homebrew/data.
   {:db/ident :orcpub.homebrew/key
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one
    :db/unique :db.unique/identity}
   {:db/ident :orcpub.homebrew/data
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one
    :db/noHistory true}
   {:db/ident :orcpub.homebrew/updated-at
    :db/valueType :db.type/instant
    :db/cardinality :db.cardinality/one}
   {:db/ident :orcpub.homebrew/updated-by
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one}])

(def campaign-schema
  "Campaign (campaña) attributes. A campaign belongs to exactly one DM
   (:orcpub.campaign/dm holds the DM's username)."
  [{:db/ident :orcpub.campaign/id
    :db/valueType :db.type/uuid
    :db/cardinality :db.cardinality/one
    :db/unique :db.unique/identity}
   {:db/ident :orcpub.campaign/name
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one}
   {:db/ident :orcpub.campaign/description
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one}
   {:db/ident :orcpub.campaign/dm
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one}
   {:db/ident :orcpub.campaign/players
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/many}
   {:db/ident :orcpub.campaign/created
    :db/valueType :db.type/instant
    :db/cardinality :db.cardinality/one}])

(def encounter-schema
  "Encuentros (Encounter Builder) persistidos en el servidor por usuario.
   Una entidad por encuentro del propietario (:orcpub.encounter/owner):
   :key (string único por owner), :name, :data (estructura completa del
   encuentro como EDN, preservando keywords) y :updated-at."
  [{:db/ident :orcpub.encounter/owner
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one}
   {:db/ident :orcpub.encounter/key
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one
    :db/unique :db.unique/identity}
   {:db/ident :orcpub.encounter/name
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one}
   {:db/ident :orcpub.encounter/data
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one
    :db/noHistory true}
   {:db/ident :orcpub.encounter/updated-at
    :db/valueType :db.type/instant
    :db/cardinality :db.cardinality/one}])

(def all-schemas
  (concat
   user-schema
   entity-schema
   entity-type-schema
   character-schema
   character-equipment-schema
   features-used-schema
   party-schema
   folder-schema
   magic-item-schema
   weapon-schema
   homebrew-schema
   campaign-schema
   encounter-schema))

;; ---------------------------------------------------------------------------
;; Global homebrew (.orcbrew) bootstrap
;; ---------------------------------------------------------------------------

(def global-homebrew-key "global-content")

(defn user-homebrew-key
  "Clave de la biblioteca homebrew PERSONAL de un usuario
   (override/versión propia, p.ej. \"user:sicopata7\"). Vive en la misma
   entidad :orcpub.homebrew/key, separada de global-content: los PUT de la
   web escriben aquí (nunca corrompen all-content) y el GET hace
   merge-with merge de global + usuario (el usuario gana en conflictos)."
  [username]
  (str "user:" username))

(def shared-homebrew-key
  "Clave de la biblioteca homebrew COMPARTIDA por DMs/Admins
   (\"shared-custom\"). Los PUT /api/homebrew de un DM o Admin guardan aquí
   (como diff frente a global-content) el paquete \"Custom\" y las
   modificaciones de paquetes existentes, de modo que todo el contenido
   creado/editado por un DM es visible para TODOS los usuarios del servidor
   (Jugadores incluidos) y sobrevive a la recarga de global-content desde
   homebrew/. Vive en la misma entidad :orcpub.homebrew/key."
  "shared-custom")

(def shared-custom-pack
  "Nombre del paquete compartido donde viven los contenidos nuevos creados
   por un DM/Admin sin paquete explícito."
  "Custom")

(defn find-homebrew-by-key
  "Entidad homebrew para una :orcpub.homebrew/key dada, o nil."
  [db key]
  (d/q '[:find (pull ?e [*]) .
         :in $ ?k
         :where [?e :orcpub.homebrew/key ?k]]
       db key))

(defn find-global-homebrew
  "Returns the entity holding the server-wide homebrew library under
   :orcpub.homebrew/key \"global-content\", or nil."
  [db]
  (find-homebrew-by-key db global-homebrew-key))

(defn- strip-bom
  "Remove a leading UTF-8 BOM (\uFEFF). Community .orcbrew exports often carry
   one and edn/read-string rejects it with 'Invalid token'."
  [^String text]
  (if (and text (pos? (count text)) (= \uFEFF (.charAt text 0)))
    (subs text 1)
    text))

(defn pr-str-full
  "pr-str with *print-length*/*print-level* unbound: the stored EDN must be
   complete even for libraries with thousands of entries (this runtime has
   *print-length* bound to 50, which would silently elide big maps as '...'
   and corrupt the stored data)."
  [x]
  (binding [*print-length* nil *print-level* nil]
    (pr-str x)))

(defn parse-orcbrew-text
  "Parse an .orcbrew file body robustly. Strips a leading UTF-8 BOM, tries EDN
   first (unknown reader tags fall back to their value via :default; ##NaN and
   ##Inf are native EDN), then JSON. Returns a map or nil."
  [text]
  (when (and text (not (str/blank? text)))
    (let [text (strip-bom text)]
      (or (try (let [v (edn/read-string {:default (fn [_tag v] v)} text)]
                 (when (map? v) v))
               (catch Exception _ nil))
          (try (let [v (json/parse-string text true)]
                 (when (map? v) v))
               (catch Exception _ nil))))))

(defn read-homebrew-dir
  "Parse every *.orcbrew file in `dir` (default \"homebrew/\", overridable via
   the HOMEBREW_DIR env var) into a {source-name plugin} map. Files are read
   with EDN first, JSON as fallback; unparseable files are logged and skipped.
   Returns {} when the directory does not exist or has no .orcbrew files."
  [& [dir]]
  (let [dir (or dir (some-> (System/getenv "HOMEBREW_DIR") not-empty) "homebrew")
        f (io/file dir)]
    (if (.isDirectory f)
      (let [files (->> (.listFiles f)
                       (filter #(.isFile ^java.io.File %))
                       (filter #(str/ends-with? (.getName ^java.io.File %) ".orcbrew"))
                       (sort-by #(.getName ^java.io.File %)))]
        (reduce
          (fn [acc ^java.io.File file]
            (let [parsed (parse-orcbrew-text (slurp file :encoding "UTF-8"))]
              (if (map? parsed)
                (let [nm (str/replace (.getName file) #"\.orcbrew$" "")]
                  (cond
                    ;; whole file is {this-file-name plugin}
                    (and (map? (get parsed nm)) (not (contains? acc nm)))
                    (assoc acc nm (get parsed nm))
                    ;; multi-source file ({source plugin} ...): merge every source
                    (and (seq parsed) (every? (fn [[_ v]] (map? v)) parsed))
                    (merge-with merge acc parsed)
                    ;; otherwise treat the file itself as one source
                    :else (assoc acc nm parsed)))
                (do (println "WARNING: could not parse homebrew file" (.getName file))
                    acc))))
          {}
          files))
      {})))

(defn sync-homebrew-dir!
  "Merge every *.orcbrew file found in `dir` (default \"homebrew/\", HOMEBREW_DIR
   env var overrides the path) into the stored global homebrew library
   (:orcpub.homebrew/key \"global-content\" in Datomic Pro).

   ALWAYS merges with (merge-with merge) on top of whatever is already stored,
   so:
   - .orcbrew files dropped into the folder are incorporated on EVERY server
     boot (and on demand via POST /api/homebrew/reload-dir, no restart needed);
   - content uploaded through the web (PUT /api/homebrew) is NEVER deleted.

   Returns {:dir ... :files n :sources m :changed? bool}. Best-effort: any
   error is logged and swallowed so the server still boots."
  [conn & [dir]]
  (try
    (let [dir (or dir (some-> (System/getenv "HOMEBREW_DIR") not-empty) "homebrew")
          from-dir (read-homebrew-dir dir)
          db (d/db conn)
          existing-entry (find-global-homebrew db)
          existing (parse-orcbrew-text (:orcpub.homebrew/data existing-entry))
          existing (if (map? existing) existing {})
          ;; Normalize string :key VALUES to keywords (JSON-fallback .orcbrew
          ;; files and old web PUTs can carry them) so global-content stores
          ;; :key consistently as keywords, matching the SRD.
          merged (common/normalize-homebrew-key-values
                  (common/global-key-lookup existing)
                  (merge-with merge existing from-dir))
          changed? (or (nil? existing-entry) (not= merged existing))]
      (when changed?
        @(d/transact conn [(cond-> {:orcpub.homebrew/data (pr-str-full merged)
                                    :orcpub.homebrew/updated-at (java.util.Date.)
                                    :orcpub.homebrew/updated-by "homebrew-dir-sync"}
                           (some? existing-entry) (assoc :db/id (:db/id existing-entry))
                           (nil? existing-entry) (assoc :orcpub.homebrew/key global-homebrew-key))])
        (println "sync-homebrew-dir!: merged" (count from-dir) "file(s) from" dir
                 "->" (count merged) "source(s) now in global-content"))
      {:dir dir
       :files (count from-dir)
       :sources (count merged)
       :changed? changed?})
    (catch Exception e
      (println "WARNING: sync-homebrew-dir! failed:" (.getMessage e))
      {:dir (or dir "homebrew") :files 0 :sources 0 :changed? false :error (.getMessage e)})))

(defn load-homebrew-dir-if-empty!
  "Deprecated alias kept for backwards compatibility — now delegates to
   sync-homebrew-dir!, which ALWAYS merges the homebrew/ folder into the
   stored global-content (and never deletes web-uploaded content)."
  [conn & [dir]]
  (sync-homebrew-dir! conn dir))

