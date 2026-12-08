(ns orcpub.common
  (:require [clojure.string :as s]
            #?(:clj [clojure.spec.alpha :as spec])
            #?(:cljs [cljs.spec.alpha :as spec])))

(def dot-char "•")

(def ^:private bare-colon-re
  ;; Matches EITHER a full "string literal" OR a bare-colon token (the printed
  ;; form of the empty keyword `:`). Scanning left-to-right, a string literal is
  ;; consumed whole, so a `:` inside a string is never seen as a bare colon.
  ;; The lookahead requires the colon to be followed by a delimiter or end, so
  ;; `:foo`, `::x`, `:ns/foo`, and `#:ns{...}` are all left untouched.
  #"\"(?:[^\"\\]|\\.)*\"|:(?=[\s,{}\[\]()\";]|$)")

(defn sanitize-edn-colons
  "SELF-HEAL: return `edn-str` with every bare-colon token (unreadable empty
   keyword) replaced by a unique placeholder `:unnamed-N`, so an already-corrupt
   EDN blob (a saved character or localStorage plugins carrying a `:` key) can
   be read instead of crashing the load with \"A single colon is not a valid
   keyword.\" String-aware: colons inside \"...\" and all valid keywords are
   preserved. Returns {:text <sanitized> :count <replacements>}; :count 0 means
   the input was already clean (do not rewrite it)."
  [edn-str]
  (if (string? edn-str)
    (let [cnt (atom 0)
          text (s/replace edn-str bare-colon-re
                          (fn [m] (if (= \" (first m))
                                    m
                                    (str ":unnamed-" (swap! cnt inc)))))]
      {:text text :count @cnt})
    {:text edn-str :count 0}))

(defn- name-to-kw-aux [name ns]
  (when (string? name)
    (as-> name $
        (s/lower-case $)
        (s/replace $ #"'" "")
        (s/replace $ #"\W" "-")
        (s/replace $ #"\-+" "-")
        ;; Never emit the empty keyword `:` — a name that reduced to "" (blank,
        ;; or apostrophe-only like "'") would build (keyword "") = a bare `:`,
        ;; an unreadable EDN token that crashes read-string on load. Substitute a
        ;; stable placeholder keyed off the ORIGINAL name so distinct empties
        ;; ("" vs "'" vs "''") stay distinct. Only the empty case is touched, so
        ;; no existing (non-blank) key changes.
        (if (s/blank? $) (str "unnamed-" (hash name)) $)
        (keyword ns $))))

(def memoized-name-to-kw (memoize name-to-kw-aux))

(defn name-to-kw [name & [ns]]
  (memoized-name-to-kw name ns))

(defn kw-to-name [kw & [capitalize?]]
  (when (keyword? kw)
    (as-> kw $
      (name $)
      (s/split $ #"\-")
      (if capitalize? (map s/capitalize $) $)
      (s/join " " $))))

(defn map-by [by values]
  (zipmap (map by values) values))

(defn map-by-key [values]
  (map-by :key values))

(defn map-by-id [values]
  (map-by :db/id values))

;; dead — zero callers (only ref is in #_ discarded views.cljs block)
#_(defmacro ptime [message body]
  `(do (prn ~message)
       (time ~body)))

(defn bonus-str [val]
  (str (when (pos? val) "+") val))

(defn mod-str [val]
  (cond (pos? val) (str "+" val)
        (neg? val) (str "-" (int (Math/abs val)))
        :else (str "+" val)))

(defn map-vals [val-fn m]
  (reduce-kv
   (fn [m2 k v]
     (assoc m2 k (val-fn k v)))
   {}
   m))

(defn list-print [list & [preceding-last]]
  (let [preceding-last (or preceding-last "and")]
    (case (count list)
      0 ""
      1 (str (first list))
      2 (s/join (str " " preceding-last " ") list)
      (str
       (s/join ", " (butlast list))
       ", " preceding-last " "
       (last list)))))

(defn round-up [num]
  (int (Math/ceil (double num))))

(defn warn [message]
  #?(:cljs (js/console.warn message))
  #?(:clj (prn "WARNING: " message)))

(defn safe-name [kw]
  (if (keyword? kw)
    (name kw)
    (warn (str "non-keyword value passed to safe-name: " kw))))

(defn safe-capitalize [s]
  (when (string? s) (s/capitalize s)))

(defn safe-capitalize-kw [kw]
  (some-> kw
          name
          safe-capitalize))

(defn kw-base
  "Extract the base part of a keyword (before first dash).
   E.g., :artificer-kibbles-tasty -> \"artificer\""
  [kw]
  (when (keyword? kw)
    (first (s/split (name kw) #"-"))))

(defn traverse-nested
  "HOF for traversing nested option structures (vector/map/nil pattern).
   Calls (f item path) for each nested item, returns concatenated results."
  [f coll path]
  (mapcat
   (fn [[k v]]
     (cond
       (vector? v)
       (apply concat (map-indexed (fn [idx item] (f item (conj path k idx))) v))
       (map? v)
       (f v (conj path k))
       :else nil))
   coll))

(defn sentensize [desc]
  (when desc
    (str
     (s/upper-case (subs desc 0 1))
     (subs desc 1)
     (when (not (s/ends-with? desc "."))
       "."))))

(def add-keys-xform
  (map
   #(assoc % :key (name-to-kw (:name %)))))

(defn add-keys [vals]
  (into [] add-keys-xform vals))

(defn remove-first [f v]
  (concat
   (take-while (complement f) v)
   (rest (drop-while (complement f) v))))

(defn add-namespaces-to-keys [ns-str item]
  (into {}
        (map
         (fn [x]
           (let [[k v] x]
             [(if (simple-keyword? k)
                (keyword ns-str (name k))
                k)
              v]))
         item)))

(spec/fdef add-namespaces-to-keys
           :args (spec/cat :ns-str string? :item (spec/map-of keyword? any?))
           :ret (spec/map-of qualified-keyword? any?)
           :fn #(and (= (count (-> % :args :item))
                        (count (-> % :ret)))
                     (= (set (-> % :args :item keys))
                        (set (->> % :ret keys (map (fn [k] (keyword (name k)))))))))

(defn ordinal [i]
  (case i
    1 "1st"
    2 "2nd"
    3 "3rd"
    (str i "th")))

(defn starts-with-letter? [nm]
  (re-matches #"^[a-zA-Z].*" nm))

(defn keyword-starts-with-letter? [kw]
  (and (keyword? kw)
       (-> kw name starts-with-letter?)))

;; ── Number-word translation, for repairing keyword-trap names ────────────────
;; A homebrew NAME derives its KEY, and a key must start with a letter
;; (keyword-starts-with-letter?). Names that LEAD with a number ("9 Lives",
;; "2nd Wind") are the most common trap. Instead of discarding the name, we
;; translate the leading number to its word form so the user's intent survives:
;;   "9 Lives"  -> "Nine Lives"      "2nd Wind" -> "Second Wind"
;;   "20 Sided" -> "Twenty Sided"    "13th Warrior" -> "Thirteenth Warrior"
;; This is BOUNDED on purpose (see max-number-word): above the cap a leading
;; number reads as data — a year/stat/code ("2020 Vision") — not a word, so the
;; translator declines and the caller falls back (strip symbols, else placeholder).
;; Depth is cheap to extend; the cap is a quality knob, not an effort limit.

(def ^:const max-number-word
  "Inclusive cap for number->word name repair. 0..this translate to words; a
   larger leading number reads as data, not a name, so translation declines.
   999 covers every realistic name ('100 Hands', '300'); bump to 9999 for
   '1000 Cuts'. It's a constant precisely so moving the ceiling stays one edit."
  999)

(def ^:private cardinal-ones
  ["zero" "one" "two" "three" "four" "five" "six" "seven" "eight" "nine" "ten"
   "eleven" "twelve" "thirteen" "fourteen" "fifteen" "sixteen" "seventeen"
   "eighteen" "nineteen"])

(def ^:private cardinal-tens
  ["" "" "twenty" "thirty" "forty" "fifty" "sixty" "seventy" "eighty" "ninety"])

(defn cardinal->words
  "Cardinal words for 0 <= n <= 999 (121 -> \"one hundred twenty-one\"), else nil."
  [n]
  (cond
    (or (not (integer? n)) (neg? n) (> n 999)) nil
    (< n 20)  (nth cardinal-ones n)
    (< n 100) (let [t (nth cardinal-tens (quot n 10)) o (rem n 10)]
                (if (zero? o) t (str t "-" (nth cardinal-ones o))))
    :else     (let [h (nth cardinal-ones (quot n 100)) r (rem n 100)]
                (if (zero? r) (str h " hundred")
                    (str h " hundred " (cardinal->words r))))))

(def ^:private cardinal->ordinal-word
  ;; The irregular ordinal stems; every other word just takes a "th" suffix
  ;; (fourth, sixth, seventh, tenth, thirteenth, …).
  {"zero" "zeroth"  "one" "first"   "two" "second"  "three" "third"
   "five" "fifth"   "eight" "eighth" "nine" "ninth" "twelve" "twelfth"
   "twenty" "twentieth"  "thirty" "thirtieth"  "forty" "fortieth"
   "fifty" "fiftieth"    "sixty" "sixtieth"    "seventy" "seventieth"
   "eighty" "eightieth"  "ninety" "ninetieth"  "hundred" "hundredth"})

(defn- ordinalize-word [w]
  (or (cardinal->ordinal-word w) (str w "th")))

(defn ordinal->words
  "Ordinal words for 0 <= n <= 999 (21 -> \"twenty-first\", 13 -> \"thirteenth\",
   100 -> \"one hundredth\"), else nil. Only the FINAL atom is ordinalized."
  [n]
  (when-let [c (cardinal->words n)]
    (let [sp   (s/last-index-of c " ")
          head (if sp (subs c 0 (inc sp)) "")
          tail (if sp (subs c (inc sp)) c)
          hy   (s/last-index-of tail "-")]
      (if hy
        (str head (subs tail 0 (inc hy)) (ordinalize-word (subs tail (inc hy))))
        (str head (ordinalize-word tail))))))

(defn- parse-uint [digits]
  #?(:clj  (try (Long/parseLong digits) (catch Exception _ nil))
     :cljs (let [n (js/parseInt digits 10)] (when-not (js/isNaN n) n))))

(defn- title-number-phrase
  "Title-case a number phrase for a name lead: \"twenty-one\" -> \"Twenty-one\",
   \"one hundred\" -> \"One Hundred\" (capitalize the letter after start/space)."
  [phrase]
  (s/replace phrase #"(^|\s)([a-z])"
             (fn [[_ pre ch]] (str pre (s/upper-case ch)))))

(defn lead-number->words
  "If `name` starts with a number — cardinal (\"9 Lives\") or ordinal
   (\"2nd Wind\") — return it with that leading number replaced by its
   Title-Cased word form (\"Nine Lives\", \"Second Wind\"). Returns nil when the
   name doesn't start with a translatable, in-range (<= max-number-word) number,
   or when the digits are glued to a non-ordinal letter (dice/version tokens like
   \"3d6\", \"5e\" are deliberately left alone rather than mangled)."
  [name]
  (when (string? name)
    (let [t (s/triml name)]
      (when-let [[_ digits tail] (re-matches #"(\d+)([\s\S]*)" t)]
        (when (<= (count digits) 4)                 ; length guard before parse
          (when-let [n (parse-uint digits)]
            (when (<= n max-number-word)
              (let [ord (re-find #"(?i)^(st|nd|rd|th)($|\s[\s\S]*|[^a-zA-Z][\s\S]*)" tail)]
                (cond
                  ;; ordinal: "2nd Wind" -> "Second Wind"
                  ord
                  (when-let [w (ordinal->words n)]
                    (str (title-number-phrase w) (nth ord 2)))
                  ;; cardinal: only when the digits are a standalone token
                  ;; (next char is whitespace, end, or a non-alphanumeric)
                  (re-find #"^($|\s|[^a-zA-Z0-9])" tail)
                  (when-let [w (cardinal->words n)]
                    (str (title-number-phrase w) tail))
                  ;; else glued to a letter ("3d6", "5e") — not ours to touch
                  :else nil)))))))))

(defn repair-name-lead
  "Best-effort coerce `name` to a valid, letter-leading name — least-destructive
   first: (1) leading number -> word (preserves intent), else (2) strip leading
   non-letters. Returns the repaired name, or nil when nothing usable remains
   (all-symbol names, or an out-of-range number with no letters after it) — the
   caller then falls back to a placeholder like \"Unnamed <Type>\". Purely a
   SUGGESTION; the caller still checks the derived key for collisions."
  [name]
  (when (string? name)
    (let [t (s/trim name)]
      (cond
        (starts-with-letter? t) t
        (lead-number->words t)  (lead-number->words t)
        :else (let [stripped (s/trim (s/replace t #"^[^a-zA-Z]+" ""))]
                (when (starts-with-letter? stripped) stripped))))))

(defn toggle-flag
  "Flip a boolean flag, but leave a collection untouched instead of collapsing it.
   Use in place of bare `not` for builder toggles whose path could land on a MAP:
   `(not {…})` is `false`, which DESTROYS the map so every child read returns nil
   (the 'true/false/nil from clicking a lot' corruption)."
  [v]
  (if (coll? v) v (not v)))

(defn toggle-in
  "Toggle a boolean flag at path `ks` in `m` (like `update-in` with `not`), with
   two safeguards: the LEAF uses `toggle-flag` so it never collapses a map; a
   non-associative INTERMEDIATE (a stray `false` from the old collapse bug, or an
   absent slot) is healed to a fresh map instead of crashing on `(assoc false …)`,
   so a click on a previously-corrupted spot self-heals."
  [m ks]
  (let [[k & more] ks]
    (if (seq more)
      (let [child (get m k)
            child (if (associative? child) child {})]   ; heal a collapsed node
        (assoc m k (toggle-in child more)))
      (assoc m k (toggle-flag (get m k))))))

(defn remove-at-index [v index]
  (vec
   (keep-indexed
    (fn [i item]
      (when (not= i index)
        item))
    v)))

(def rounds-per-minute 10)
(def minutes-per-hour 60)
;; dead — redefined in views.cljs (also dead there), never referenced from common
#_(def hours-per-day 24)

(def rounds-per-hour (* minutes-per-hour rounds-per-minute))

;; dead — zero callers
#_(defn rounds-to-hours [rounds]
  (int (/ rounds rounds-per-hour)))

;; dead — zero callers
#_(defn rounds-to-minutes [rounds]
  (int (/ (rem rounds rounds-per-hour) rounds-per-minute)))

(def filter-true-xform
  (filter (fn [[k v]] v)))

(defn true-keys [m]
  (keys (sequence filter-true-xform m)))

(defn dissoc-in [m path]
  (update-in m
             (butlast path)
             (fn [x]
               (dissoc x (last path)))))

(defn print-bonus-map [m]
  (s/join ", "
          (map
           (fn [[k v]] (str (safe-capitalize-kw k) " " (bonus-str v)))
           m)))

;; Crash-safe case fold for sort/compare keys: coerces a nil/non-string to "" so
;; core s/lower-case can't crash on it. Never throws — it folds arbitrary keys
;; (e.g. :level), so a non-string isn't a bug here; that judgment is the caller's
;; (see feature-name, where the dev-throw lives).
(defn lower-case [x]
  (s/lower-case (str x)))

;; Case-insensitive `sort-by`, built on the safe fold above so a nil/non-string key
;; sorts as "" rather than throwing.
(defn aloof-sort-by [sorter coll]
  (sort-by (comp lower-case sorter) coll))

;; ---------------------------------------------------------------------------
;; Type-safe key comparison. Homebrew content that arrived over plain JSON
;; (or from an old localStorage cache) carries :key values as STRINGS
;; ("chromatic-orb") while the SRD data uses KEYWORDS (:encode-thoughts).
;; Plain `compare` on such a mix throws "Cannot compare chromatic-orb to
;; :encode-thoughts" (CLJS) / ClassCastException (JVM), crashing every
;; sorted-set-by / sorted-map-by / sort-by over :key. The helpers below make
;; any mix of keyword / string / nil / other comparable without throwing and
;; with a deterministic tie-break so sorted collections never collapse
;; distinct entries.
;; ---------------------------------------------------------------------------

(defn key->comparable-str
  "Homogeneous string representation of a key, so `compare` never sees mixed
  types: keyword -> \"ns/name\" (or \"name\"), string -> stripped of a leading
  \":\", nil -> \"\", anything else -> (str x)."
  [k]
  (cond
    (keyword? k) (if-let [ns (namespace k)]
                   (str ns "/" (name k))
                   (name k))
    (string? k)  (if (s/starts-with? k ":")
                   (subs k 1)
                   k)
    (nil? k)     ""
    :else        (str k)))

(defn key->kw
  "Canonical keyword form of a key: a string gains the leading colon (a
  leading \":\" is stripped first, and \"ns/name\" keeps its namespace),
  keywords pass through, nil stays nil, anything else becomes (keyword (str x))."
  [k]
  (cond
    (keyword? k) k
    (string? k)  (keyword (if (s/starts-with? k ":") (subs k 1) k))
    (nil? k)     nil
    :else        (keyword (str k))))

(defn safe-compare
  "Type-safe `compare`: uses native `compare` when the two values are mutually
  comparable (numbers, strings, keywords among themselves, ...); when it throws
  (mixed types, e.g. string \"chromatic-orb\" vs keyword :encode-thoughts) falls
  back to comparing the homogeneous `key->comparable-str` forms. A native 0 on
  values that are `not=` (e.g. :ns/a vs :a) is broken deterministically by
  `pr-str`, so `sorted-set-by`/`sorted-map-by` never lose entries."
  [a b]
  (if (= a b)
    0
    (let [c #?(:cljs (try (compare a b) (catch js/Error _ ::thrown))
               :clj  (try (compare a b) (catch Exception _ ::thrown)))]
      (cond
        (= c ::thrown) (let [c2 (compare (key->comparable-str a) (key->comparable-str b))]
                         (if (zero? c2)
                           (compare (pr-str a) (pr-str b))
                           c2))
        (zero? c)      (compare (pr-str a) (pr-str b))
        :else          c))))

(defn safe-compare-keys
  "`safe-compare` for :key-style values (keyword / string / nil mix)."
  [k1 k2]
  (safe-compare k1 k2))

(defn safe-compare-seq
  "Element-wise `safe-compare` over sequences (vectors like selection paths or
  juxt tuples), so a mixed-type element deep inside never throws."
  [a b]
  (loop [xs (seq a) ys (seq b)]
    (cond
      (nil? xs) (if (nil? ys) 0 -1)
      (nil? ys) 1
      :else (let [c (safe-compare (first xs) (first ys))]
              (if (zero? c)
                (recur (next xs) (next ys))
                c)))))

(defn lookup-by-key
  "Lookup in map `m` by `k` regardless of whether `k` or the stored key is a
  keyword or a string: tries `k` itself, its keyword form (strings), and its
  bare name string (keywords). Finds :chromatic-orb whether the map is keyed by
  \"chromatic-orb\" or :chromatic-orb."
  [m k]
  (or (get m k)
      (when (string? k)
        (or (get m (key->kw k))
            (get m (if (s/starts-with? k ":") (subs k 1) k))))
      (when (keyword? k)
        (get m (name k)))))

(defn index-by-key
  "Like `map-by-key` but indexes every value under ALL comparable forms of its
  :key (raw key, keyword form, and bare name string when the raw key is a
  keyword), so `(m k)` / `(get m k)` succeeds whether the caller passes
  :chromatic-orb or \"chromatic-orb\". Falls back to (name-to-kw :name) when
  :key is missing, exactly like the old map-by-key call sites."
  [values]
  (reduce
   ;; OJO: no destructurar {:keys [name ...]} — la variable local `name`
   ;; sombrearía clojure.core/name y `(name k)` explotaría en runtime
   ;; ("name.call is not a function" en el JS compilado).
   (fn [m v]
     (let [k  (or (:key v) (name-to-kw (:name v)))
           kk (key->kw k)
           ks (when (keyword? k) (clojure.core/name k))]
       (cond-> (assoc m k v)
         (and kk (not= kk k))              (assoc kk v)
         (and ks (not= ks k) (not= ks kk)) (assoc ks v))))
   {}
   values))

;; ---------------------------------------------------------------------------
;; Type-tolerant normalization helpers. Homebrew/SRD data mixed with JSON/Transit
;; can carry attribute values as keywords (:medium), strings ("Medium" /
;; "Mediano"), numbers (CR 0.25) or nil. These helpers compare/render such
;; values WITHOUT ever invoking a value as a function (the classic CLJS
;; "x.call is not a function") and without `name` throwing on nil/numbers.
;; ---------------------------------------------------------------------------

(defn norm-kw
  "Normalizes any value to a lowercase dash-separated keyword for tolerant
  comparisons: :medium, \"Medium\" and \"medium\" all become :medium.
  nil -> nil. Never throws."
  [x]
  (when (some? x)
    (keyword (s/lower-case (s/replace (str x) #"\s+" "-")))))

(defn safe-name-str
  "`name` that never throws: keyword -> name, string -> as-is, nil -> \"\",
  anything else -> (str x). Use it everywhere `(name x)` could receive a
  nil or a number (e.g. CR 0.25, level 1) from homebrew JSON."
  [x]
  (cond
    (nil? x)     ""
    (keyword? x) (name x)
    (string? x)  x
    :else        (str x)))

(defn contains-normalized?
  "Tolerant `contains?`: true when some element of `coll` normalizes equal to
  `v` (so :medium matches \"Medium\"). Never calls `coll` or `v` as a function;
  nil coll -> false."
  [coll v]
  (let [nv (norm-kw v)]
    (boolean
     (and nv
          (some (fn [e] (= nv (norm-kw e))) (or coll #{}))))))

(defn hidden-entries
  "Normalizes a filter-state value into the set of normalized keys that are
  hidden (truthy): accepts a map {k true/false} (re-frame filter maps), a set
  or a vector (homebrew JSON). nil -> #{}."
  [x]
  (cond
    (map? x)      (into #{}
                        (comp (filter val) (map key) (map norm-kw) (remove nil?))
                        x)
    (nil? x)      #{}
    (coll? x)     (into #{} (comp (map norm-kw) (remove nil?)) x)
    :else         #{}))

;; ---------------------------------------------------------------------------
;; Set-coercion helpers. Homebrew content that arrived over plain JSON (or from
;; an old localStorage cache) carries SET fields as VECTORS of strings — e.g. a
;; feat's :ability-increases [\"str\" \"con\"] — and calling `disj` (or
;; clojure.set/difference/intersection) on a PersistentVector throws
;; \"No protocol method ISet.-disjoin defined for type ... PersistentVector\".
;; ---------------------------------------------------------------------------

(defn ensure-kw-set
  "Coerce `x` into a clean PersistentHashSet of keywords: nil -> #{}; a map ->
  its TRUTHY keys as keywords (re-frame filter maps {k true}); any other
  collection -> key->kw of each element, so [\"str\"], [:str] and #{\"str\"}
  all become #{:str}. A lone scalar becomes a singleton set. Never throws."
  [x]
  (cond
    (nil? x)  #{}
    (map? x)  (into #{} (comp (filter val) (map key) (map key->kw) (remove nil?)) x)
    (coll? x) (into #{} (comp (map key->kw) (remove nil?)) x)
    :else     (if-let [k (key->kw x)] #{k} #{})))

(defn safe-disj
  "disj that first coerces `coll` to a keyword set: (disj (ensure-kw-set coll)
  (key->kw item)). Safe on nil / vectors / lists / sets of strings or keywords."
  [coll item]
  (disj (ensure-kw-set coll) (key->kw item)))

(defn safe-disj-raw
  "disj WITHOUT keyword conversion, for sets whose elements are strings, numbers
  or maps: coerces a non-set coll to (set coll) first. Safe on nil/vectors."
  [coll item]
  (disj (if (set? coll) coll (set (or coll #{}))) item))

(defn contains-kw?
  "Name-tolerant membership test: true when some element of `coll` is keyword-
  equal to `x` BY BARE NAME — so :str matches :orcpub.dnd.e5.character/str and
  \"str\" — which is how homebrew JSON ability keys line up with the namespaced
  UI keys. Never throws; nil coll -> false."
  [coll x]
  (let [nx (some-> x key->kw clojure.core/name)]
    (boolean (and nx (some #(= nx (some-> % key->kw clojure.core/name)) (or coll #{}))))))

(defn toggle-kw-set
  "Toggle `item` in `coll`, always returning a clean keyword SET: a homebrew
  vector like [\"str\" \"con\"] is coerced to #{:str :con} first, so disj never
  sees a PersistentVector. Membership is name-tolerant and the stored form is
  key->kw of `item`, so one bare name never appears twice with two namespaces."
  [coll item]
  (let [s  (ensure-kw-set coll)
        k  (key->kw item)
        nm (some-> k clojure.core/name)]
    (if (and nm (some #(= nm (some-> % key->kw clojure.core/name)) s))
      (into #{} (remove #(= nm (some-> % key->kw clojure.core/name))) s)
      (if k (conj s k) s))))

(defn toggle-in-set
  "Set-toggle WITHOUT element conversion (for sets of numbers/strings/maps):
  coerces a non-set coll to (set coll) first, so disj/conj never hit
  ISet.-disjoin on a PersistentVector."
  [coll item]
  (let [s (if (set? coll) coll (set (or coll #{})))]
    (if (contains? s item)
      (disj s item)
      (conj s item))))

(def ^:private homebrew-kw-set-fields
  "Homebrew item fields that are SETS of keywords in the app but arrive from
  JSON as arrays of strings (a feat's :ability-increases [\"str\" \"con\"])."
  #{:ability-increases "ability-increases"})

(defn normalize-homebrew-set-fields
  "Recursively coerce the known SET-valued homebrew fields (see
  homebrew-kw-set-fields) from JSON vectors/sets of strings into clean keyword
  sets via ensure-kw-set, so no client disj/conj ever disjoins a PersistentVector.
  Every other value passes through unchanged."
  [x]
  (cond
    (map? x) (into {}
                   (map (fn [[k v]]
                          (if (and (contains? homebrew-kw-set-fields k)
                                   (or (sequential? v) (set? v)))
                            [k (ensure-kw-set v)]
                            [k (normalize-homebrew-set-fields v)])))
                   x)
    (sequential? x) (mapv normalize-homebrew-set-fields x)
    (set? x)        (into #{} (map normalize-homebrew-set-fields) x)
    :else x))


(defn global-key-lookup
  "Map (name kw) -> kw for every keyword key found recursively in `x` (content
  types like :orcpub.dnd.e5/spells, item keys like :alert, fields...). Prefers
  the keyword WITH namespace (e.g. :orcpub.dnd.e5/spells over :spells)."
  [x]
  (let [m (atom {})]
    (letfn [(walk [v]
              (cond
                (map? v) (doseq [[k vv] v]
                           (when (keyword? k)
                             (swap! m update (name k)
                                    (fn [prev]
                                      (cond
                                        (nil? prev) k
                                        (namespace prev) prev
                                        (namespace k) k
                                        :else prev))))
                           (walk vv))
                (sequential? v) (doseq [e v] (walk e))
                :else nil))]
      (walk x))
    @m))

(defn normalize-key-value
  "A string :key value -> keyword: prefers the canonical keyword from a
  `global-key-lookup` map (name -> kw, so namespaced keys match global-content
  exactly) when the name is known there, else (keyword s) which still preserves
  a \"ns/name\" namespace. Keywords and non-strings pass through untouched."
  [lookup k]
  (cond
    (keyword? k) k
    (string? k)  (let [s (if (s/starts-with? k ":") (subs k 1) k)]
                   (or (get lookup s) (keyword s)))
    :else k))

(defn normalize-homebrew-key-values
  "Recursively convert every string :key / \"key\" VALUE in a homebrew tree to
  a keyword, so persisted homebrew (Datomic global-content / shared-custom /
  user:<username>) and every API consumer — Transit included — see :key
  consistently as keywords, matching the SRD. Map keys are a separate concern
  (rekey-to-global on the server)."
  [lookup x]
  (cond
    (map? x) (into {}
                   (map (fn [[k v]]
                          (if (and (or (= k :key) (= k "key")) (string? v))
                            [k (normalize-key-value lookup v)]
                            [k (normalize-homebrew-key-values lookup v)])))
                   x)
    (sequential? x) (mapv #(normalize-homebrew-key-values lookup %) x)
    (set? x) (into #{} (map #(normalize-homebrew-key-values lookup %)) x)
    :else x))

;; Display name with an obvious placeholder, not a blank: any unusable name ->
;; "[Unnamed feature]" (shown and sorted by), never a blank or a plausible-looking
;; coercion. Here a string IS expected, so a wrong-typed name is a real bug — dev
;; throws to surface it; prod also shows the placeholder rather than hiding it as
;; e.g. "42". (The generic lower-case fold can't tell, so it never throws.)
(defn feature-name [{:keys [name]}]
  (cond
    (and (string? name) (not (s/blank? name))) name
    (or (nil? name) (string? name)) "[Unnamed feature]"   ; nil or blank string
    :else #?(:cljs (if ^boolean goog/DEBUG
                     (throw (ex-info "feature :name is not a string" {:name name}))
                     "[Unnamed feature]")
             :clj "[Unnamed feature]")))

(defn ->kebab-case [s]
  (-> s
      ;; Insert hyphen before each capital letter, but not at the start.
      (s/replace #"([A-Z])" "-$1")
      .toLowerCase))
