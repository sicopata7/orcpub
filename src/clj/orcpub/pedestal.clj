(ns orcpub.pedestal
  (:require [com.stuartsierra.component :as component]
            [io.pedestal.http :as http]
            [io.pedestal.interceptor :as interceptor]
            [io.pedestal.interceptor.chain :as chain]
            [io.pedestal.log :as log]
            [pandect.algo.sha1 :refer [sha1]]
            [datomic.api :as d]
            [clojure.string :as s]
            [clojure.data.json :as json]
            [cognitect.transit :as transit]
            [java-time.api :as t]
            [orcpub.csp :as csp]
            [orcpub.config :as config]
            [orcpub.fork.integrations :as integrations])
  (:import [java.io File]
           [java.time.format DateTimeFormatter]))

;; ---------------------------------------------------------------------------
;; CORS (local dev tool: allow any localhost/127.0.0.1 origin — e.g. Figwheel
;; dev server on :3449 calling the API on :8890/:18892).
;;
;; The :dev service-map sets ::http/allowed-origins itself (allow-origin
;; interceptor added by http/default-interceptors), so this interceptor is
;; only conj'ed when the service map does NOT define ::http/allowed-origins
;; (i.e. prod profile, where the SPA is normally served same-origin anyway).
;; That avoids duplicate Access-Control-Allow-Origin headers.
;; ---------------------------------------------------------------------------

(defn- allowed-origins-env
  "Set of extra allowed origins from the ALLOWED_ORIGIN env var
   (comma-separated, e.g. ALLOWED_ORIGIN=https://mi-dominio.example,https://otro.example)."
  []
  (->> (s/split (or (System/getenv "ALLOWED_ORIGIN") "") #",")
       (map s/trim)
       (remove s/blank?)
       set))

(defn cors-origin-allowed?
  "True when `origin` may call this API cross-origin:
   - local dev: http(s)://localhost:*, http(s)://127.0.0.1:*
   - private LAN: 192.168.*, 10.*, 172.16-31.* and Tailscale CGNAT 100.64.*-100.127.*
   - Tailscale MagicDNS: https://<equipo>.<tailnet>.ts.net
   - any origin listed in the ALLOWED_ORIGIN env var
   - behind a reverse proxy (X-Forwarded-Proto: https) the Origin is reflected
     when its host matches the request Host header (same domain over HTTPS).
   Arity-1 is kept for backwards compatibility (no request context)."
  ([origin] (cors-origin-allowed? origin nil))
  ([origin request]
   (when origin
     (or (boolean (re-matches #"https?://(localhost|127\.0\.0\.1)(:\d+)?" origin))
         (boolean (re-matches
                   #"https?://(192\.168\.\d{1,3}\.\d{1,3}|10\.\d{1,3}\.\d{1,3}\.\d{1,3}|172\.(1[6-9]|2\d|3[01])\.\d{1,3}\.\d{1,3}|100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\.\d{1,3}\.\d{1,3})(:\d+)?"
                   origin))
         (boolean (re-matches #"https://[A-Za-z0-9\-]+(\.[A-Za-z0-9\-]+)*\.ts\.net(:\d+)?" origin))
         (contains? (allowed-origins-env) origin)
         (and request
              (= "https" (get-in request [:headers "x-forwarded-proto"]))
              (when-let [host (get-in request [:headers "host"])]
                (when-let [origin-host (second (re-matches #"https?://([^/:]+)(:\d+)?" origin))]
                  (= origin-host host))))))))

(def cors-interceptor
  "Adds CORS headers for allowed origins (local dev, private LAN, Tailscale
   ts.net / CGNAT, ALLOWED_ORIGIN env, and same-host behind an HTTPS reverse
   proxy) and answers OPTIONS preflight requests with the allowed methods
   (GET/POST/PUT/DELETE/OPTIONS) and headers (Authorization, Content-Type, Accept)."
  (interceptor/interceptor
   {:name ::cors
    :enter (fn [context]
             (let [request (:request context)
                   origin (get-in request [:headers "origin"])]
               (if (and (= :options (:request-method request))
                        (cors-origin-allowed? origin request))
                 (-> context
                     (assoc :response {:status 200
                                       :headers {"Access-Control-Allow-Origin" origin
                                                 "Access-Control-Allow-Credentials" "true"
                                                 "Access-Control-Allow-Methods" "GET, POST, PUT, DELETE, OPTIONS"
                                                 "Access-Control-Allow-Headers" "Authorization, Content-Type, Accept"
                                                 "Access-Control-Max-Age" "86400"}
                                       :body "OK"})
                     chain/terminate)
                 context)))
    :leave (fn [context]
             (let [request (:request context)
                   origin (get-in request [:headers "origin"])]
               (if (cors-origin-allowed? origin request)
                 (update-in context [:response :headers] merge
                            {"Access-Control-Allow-Origin" origin
                             "Access-Control-Allow-Credentials" "true"
                             "Vary" "Origin"})
                 context)))}))

(defn test?
  [service-map]
  (= :test (:env service-map)))

(defn db-interceptor [conn]
  (interceptor/interceptor
   {:name :db-interceptor
    :enter (fn [context]
             (let [conn (:conn conn)
                   db (d/db conn)]
               (update context :request assoc :db db :conn conn)))}))

(defmulti calculate-etag class)

(defmethod calculate-etag String [s]
  (sha1 s))

(defmethod calculate-etag File [f]
  (str (.lastModified f) "-" (.length f)))

(defmethod calculate-etag :default [x]
  nil)

(def rfc822-formatter
  (DateTimeFormatter/ofPattern "EEE, dd MMM yyyy HH:mm:ss Z"))

(defn parse-date [date content-length]
  (when date
    (str (.toEpochMilli
          (t/instant
           (t/zoned-date-time rfc822-formatter (s/replace date #"GMT" "+0000"))))
         "-"
         content-length)))

(defn make-nonce-interceptor
  "Creates an interceptor that generates per-request CSP nonces.

   In prod (dev-mode?=false) with CSP_POLICY=strict:
   - :enter phase generates a nonce and stores it in [:request :csp-nonce]
   - :leave phase adds enforcing Content-Security-Policy header with the nonce

   In dev mode: CSP is skipped entirely. Pedestal 0.7's default CSP is still
   active, but the nonce interceptor becomes a no-op. This avoids flooding the
   browser console with Report-Only violations (inline Figwheel scripts, etc.)
   that obscure real issues during development."
  [dev-mode?]
  (interceptor/interceptor
   {:name :nonce-interceptor
    :enter (fn [ctx]
             (if (and (config/strict-csp?) (not dev-mode?))
               (assoc-in ctx [:request :csp-nonce] (csp/generate-nonce))
               ctx))
    :leave (fn [ctx]
             (if-let [nonce (get-in ctx [:request :csp-nonce])]
               (assoc-in ctx [:response :headers "Content-Security-Policy"]
                         (csp/build-csp-header nonce
                           :dev-mode? false
                           :extra-connect-src (:connect-src integrations/csp-domains)
                           :extra-frame-src (:frame-src integrations/csp-domains)))
               ctx))}))

;; Create the nonce interceptor with current dev-mode? setting
(def nonce-interceptor (make-nonce-interceptor (config/dev-mode?)))

(def etag-interceptor
  (interceptor/interceptor
   {:name :etag-interceptor
    :leave (fn [{:keys [request response] :as context}]
             (try
               (let [{{etag "etag"
                       if-none-match "if-none-match"
                       last-modified "Last-Modified"
                      :as headers} :headers} request
                    {body :body
                     {last-modified "Last-Modified"
                      content-length "Content-Length"} :headers} response
                    old-etag (when if-none-match
                               (-> if-none-match (s/split #"--gzip") first))
                    new-etag (or (parse-date last-modified content-length) (calculate-etag body))
                    not-modified? (and old-etag (= new-etag old-etag))]
                (if not-modified?
                  (-> context
                      (assoc-in [:response :status] 304)
                      (update :response dissoc :body))
                  (if new-etag
                    (assoc-in context [:response :headers "etag"] new-etag)
                    context)))
              (catch Throwable t (log/error :msg "ETag interceptor error" :exception t))))}))
(defn- json-key-str
  "JSON key serializer: keywords/symbols by name (as before), anything else
   (e.g. Long keys inside homebrew maps) via str - plain `name` throws
   ClassCastException on non-Named keys and 500s the whole response."
  [k]
  (if (instance? clojure.lang.Named k)
    (name k)
    (str k)))

(defn- strip-nan
  "Replace IEEE NaN doubles with nil so JSON serialization cannot throw
   (.orcbrew content may carry ##NaN values)."
  [x]
  (cond
    (map? x) (into {} (map (fn [[k v]] [k (strip-nan v)])) x)
    (sequential? x) (mapv strip-nan x)
    (set? x) (into #{} (map strip-nan) x)
    (and (double? x) (Double/isNaN ^double x)) nil
    :else x))

(def json-response-interceptor
  "Serializes map/vector :body responses to JSON with Content-Type: application/json.
   Strings and other bodies pass through unchanged."
  (interceptor/interceptor
   {:name :json-response-interceptor
    :leave (fn [context]
             (let [response (:response context)
                   body (:body response)]
               (if (and body (coll? body) (not (string? body)))
                 (-> context
                     (assoc-in [:response :body] (json/write-str (strip-nan body) :key-fn json-key-str))
                     (assoc-in [:response :headers "Content-Type"] "application/json"))
                 context)))}))

(defn transit-response-interceptor
  "Serializes map/vector :body responses to application/transit+json when the
   client asked for it via Accept: application/transit+json.

   Why: the SPA consumes strict entities (:orcpub.entity.strict/selections etc.)
   whose keyword namespaces are load-bearing — JSON with name-only keys loses
   them and the frontend hydrates blank characters. Transit preserves keywords
   natively, which is the wire format Orcpub2's frontend speaks (the client sends
   :transit-params bodies). Must be conj'ed AFTER json-response-interceptor so
   that, in the :leave phase, transit runs first and json-response then sees a
   string body and passes it through unchanged."
  []
  (interceptor/interceptor
   {:name ::transit-response
    :leave (fn [context]
             (let [request (:request context)
                   accept (str (or (get-in request [:headers "accept"])
                                   (get-in request [:headers "Accept"])))
                   uri (str (:uri request))
                   response (:response context)
                   body (:body response)
                   ;; Strict-entity routes must round-trip keywords natively.
                   ;; Browsers cannot set the Accept header on XHR (Chrome
                   ;; forbids it), so the SPA always sends Accept: */* there;
                   ;; answer transit+json for those routes unless the client
                   ;; explicitly asked for JSON (curl/python tooling does).
                   strict-route? (boolean (re-find #"^/(dnd/5e|api/homebrew)" uri))
                   wants-json? (boolean (re-find #"application/json" accept))
                   wants-transit? (boolean (or (re-find #"application/transit\+json" accept)
                                               (and strict-route? (not wants-json?))))]
               (if (and body
                        (coll? body)
                        (not (string? body))
                        wants-transit?)
                 (let [baos (java.io.ByteArrayOutputStream.)
                       w (transit/writer baos :json)]
                   (transit/write w (strip-nan body))
                   (-> context
                       (assoc-in [:response :body] (.toString baos "UTF-8"))
                       (assoc-in [:response :headers "Content-Type"] "application/transit+json")))
                 context)))}))

(defrecord Pedestal [service-map conn service]
  component/Lifecycle

  (start [this]
    (if service
      this
      (cond-> service-map
        ;; nonce-interceptor first: runs last in :leave phase (sets CSP header after response built)
        true (update ::http/interceptors conj nonce-interceptor (db-interceptor conn) etag-interceptor json-response-interceptor (transit-response-interceptor))
        ;; CORS for local origins only when the profile didn't configure
        ;; ::http/allowed-origins itself (the :dev profile does — avoid
        ;; duplicate Access-Control-Allow-Origin headers there)
        (nil? (::http/allowed-origins service-map)) (update ::http/interceptors conj cors-interceptor)
        true http/create-server
        (not (test? service-map)) http/start
        true ((partial assoc this :service)))))

  (stop [this]
    (when (and service (not (test? service-map)))
      (http/stop service))
    (assoc this :service nil)))

(defn new-pedestal
  []
  (map->Pedestal {}))
