;; Valida la sintaxis EDN completa de los archivos modificados con
;; clojure.edn/read-string. Uso: lein run -m clojure.main scripts/i18n/validate_edn.clj
(require '[clojure.edn :as edn])

(def root "d:\\Users\\sicop\\Documents\\DMV Local\\orcpub")
(def files [(str root "\\resources\\public\\i18n\\translations_es.edn")
            (str root "\\homebrew\\all-content-es.orcbrew")])

(doseq [f files]
  (try
    (let [v (edn/read-string (slurp f :encoding "UTF-8"))]
      (println "EDN OK:" f "claves-top:" (count (keys v))))
    (catch Exception e
      (println "EDN FAIL:" f (.getMessage e))
      (System/exit 1))))
(println "VALIDACION EDN COMPLETA OK")
