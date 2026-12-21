(ns orcpub.routes
  (:require [io.pedestal.http :as http]
            [io.pedestal.http.route :as route]
            [io.pedestal.test :as test]
            [io.pedestal.http.ring-middlewares :as ring]
            [ring.middleware.resource :as ring-resource]
            [ring.util.response :as ring-resp]
            [io.pedestal.http.body-params :as body-params]
            [io.pedestal.interceptor :as interceptor]
            [io.pedestal.interceptor.error :as error-int]
            [io.pedestal.interceptor.chain :refer [terminate]]
            #_[com.stuartsierra.component :as component]
            [buddy.auth.protocols :as proto]
            [buddy.auth.backends :as backends]
            [buddy.sign.jwt :as jwt]
            [buddy.hashers :as hashers]
            [buddy.auth.middleware :refer [authentication-request]]
            [clojure.edn :as edn]
            [cognitect.transit :as transit]
            [clojure.java.io :as io]
            [orcpub.time :as time :refer [hours ago from-now instant before?]]
            [clojure.string :as s]
            [clojure.spec.alpha :as spec]
            [clojure.pprint]
            [orcpub.dnd.e5.skills :as skill5e]
            [orcpub.dnd.e5.character :as char5e]
            [orcpub.dnd.e5.spells :as spells]
            [orcpub.dnd.e5.magic-items :as mi5e]
            [orcpub.dnd.e5.template :as t5e]
            [datomic.api :as d]
            [bidi.bidi :as bidi]
            [orcpub.common :as common]
            [orcpub.route-map :as route-map]
            [orcpub.db.schema :as schema]
            [orcpub.errors :as errors]
            [orcpub.privacy :as privacy]
            [orcpub.email :as email]
            [orcpub.config :as config]
            [orcpub.index :refer [index-page]]
            [orcpub.pdf :as pdf]
            [orcpub.i18n :as i18n]
            [orcpub.registration :as registration]
            [orcpub.entity.strict :as se]
            [orcpub.entity :as entity]
            [orcpub.security :as security]
            [orcpub.fork.branding :as branding]
            [orcpub.fork.auth :as auth]
            [orcpub.fork.user-data :as user-data]
            [orcpub.routes.party :as party]
            [orcpub.routes.folder :as folder]
            [hiccup.page :as page]
            [environ.core :as environ]
            [clojure.set :as sets]
            [ring.middleware.head :as head]
            [ring.util.codec :as codec]
            [ring.util.request :as req])
  ;; PDFBox 3.x: Use Loader class instead of PDDocument.load() static method
  ;; OLD (2.x): (PDDocument/load input-stream)
  ;; NEW (3.x): (Loader/loadPDF byte-array)  — does NOT accept InputStream
  ;; 
  ;; Import syntax notes for Clojure newcomers:
  ;;   - (org.apache.pdfbox.pdmodel PDDocument PDPage) imports multiple classes from one package
  ;;   - org.apache.pdfbox.Loader imports a single class (no parens needed)
  (:import (org.apache.pdfbox.pdmodel PDPage PDPageContentStream)
           org.apache.pdfbox.Loader
           (java.io ByteArrayOutputStream ByteArrayInputStream))
  (:gen-class))

(deftype FixedBuffer [^long len])

(defn jwt-secret
  "JWT signing secret from SIGNATURE env var.
   nil when unset — check-auth returns 500 with a diagnostic message."
  []
  (environ/env :signature))

(when-not (jwt-secret)
  (println "WARNING: SIGNATURE env var is not set — all authenticated API calls will fail"))

(defn backend []
  (backends/jws {:secret (jwt-secret)}))

(defn first-user-by [db query value]
  (let [result (d/q query
                    db
                    value)
        user-id (ffirst result)]
    (d/pull db '[*] user-id)))

(defn normalize-username
  "trim + lower-case: clave de COMPARACION case-insensitive para usernames
   (y para emails usados como login). El username CANONICO guardado en
   Datomic conserva su capitalizacion original — se usa para el token JWT
   y las respuestas; solo se usa el valor normalizado para buscar/comparar."
  [username]
  (some-> username s/trim s/lower-case))

(defn normalize-email
  "trim + lower-case para emails (ya se comparaban case-insensitive)."
  [email]
  (some-> email s/trim s/lower-case))

;; Case-insensitive username lookup: compara (lower-case ?stored) contra el
;; valor normalizado. CALLERS MUST PASS (normalize-username input).
(def username-query
  '[:find ?e
    :in $ ?username
    :where [?e :orcpub.user/username ?stored]
           [(clojure.string/lower-case ?stored) ?username]])

;; Case-insensitive email lookup to guard against mixed-case legacy data.
;; Callers must pass a lowercased email.
(def email-query
  '[:find ?e
    :in $ ?email
    :where [?e :orcpub.user/email ?stored]
           [(clojure.string/lower-case ?stored) ?email]])

(defn find-user-by-username-or-email [db username-or-email]
  ;; Case-insensitive en username Y en email; devuelve la entidad canonica
  ;; (con el :orcpub.user/username almacenado en BD).
  (let [norm (normalize-username username-or-email)]
    (or (d/q '[:find (pull ?e [*]) .
               :in $ ?username
               :where [?e :orcpub.user/username ?stored]
                      [(clojure.string/lower-case ?stored) ?username]]
             db norm)
        (d/q '[:find (pull ?e [*]) .
               :in $ ?email
               :where [?e :orcpub.user/email ?stored]
                      [(clojure.string/lower-case ?stored) ?email]]
             db norm))))

(defn find-user-by-username [db username]
  ;; Case-insensitive; devuelve la entidad canonica almacenada en BD.
  (d/q '[:find (pull ?e [*]) .
         :in $ ?username
         :where [?e :orcpub.user/username ?stored]
                [(clojure.string/lower-case ?stored) ?username]]
       db
       (normalize-username username)))

(defn lookup-user-by-username [db username password]
  ;; Username case-insensitive (lower-case en la query). La contrasena se
  ;; comprueba TAL CUAL con buddy.hashers/check: 100% case-sensitive, sin
  ;; ninguna transformacion. El pull devuelve la entidad canonica, asi el
  ;; token JWT usa el username almacenado en BD con su capitalizacion original.
  (let [user (d/q '[:find (pull ?e [*]) .
                    :in $ [?username ?password]
                    :where
                    [?e :orcpub.user/username ?stored]
                    [(clojure.string/lower-case ?stored) ?username]
                    [?e :orcpub.user/password ?enc]
                    [(buddy.hashers/check ?password ?enc)]]
                  db
                  [(normalize-username username) password])]
    user))

(defn lookup-user-by-email [db email password]
  ;; Email case-insensitive (trim + lower-case); contrasena tal cual (case-sensitive).
  (let [user (first-user-by db
                         '{:find [?e]
                           :in [$ [?email ?password]]
                           :where [[?e :orcpub.user/email ?email-2]
                                   [(clojure.string/lower-case ?email-2)
                                    ?email]
                                   [?e :orcpub.user/password ?enc]
                                   [(buddy.hashers/check ?password ?enc)]]}
                         [(normalize-email email) password])]
    user))

(defn lookup-user [db username password]
  (if (re-matches registration/email-format username)
    (lookup-user-by-email db username password)
    (lookup-user-by-username db username password)))

(defn terminate-request [context status message]
  (-> context
      terminate
      (assoc :response {:status status :body {:message message}})))

(def check-auth
  "Interceptor that verifies the JWT bearer token on authenticated routes.
   Returns 401 for missing/invalid tokens, 500 with diagnostic if the
   JWT secret itself is not configured."
  (interceptor/interceptor
   {:name :check-auth
    :enter (fn [context]
             (if-not (jwt-secret)
               (terminate-request context 500
                                  "Server misconfigured: SIGNATURE env var not set")
               (try
                 (let [request (:request context)
                       ;; Accept both "Bearer <jwt>" (frontend + e2e tests) and legacy "Token <jwt>"
                       ;; Authorization prefixes.
                       token (when-let [h (get-in request [:headers "authorization"])] (s/replace-first h #"^(?:Bearer|Token)\s+" ""))
                        claims (when token (try (jwt/unsign token (jwt-secret)) (catch Exception e nil)))
                        updated-request (assoc request :identity claims)
                       username (:user claims)]
                   (if (and (:identity updated-request)
                            username)
                     (assoc context :request (assoc updated-request :username username))
                     (terminate-request context 401 "Unauthorized")))
                 (catch Exception e
                   (terminate-request context 401
                                      (str "Authentication failed: "
                                           (.getMessage e)))))))}))

(def require-role-dm
  "RBAC interceptor: allows the request through only if the JWT identity
   (populated by check-auth) carries :role \"DM\". Otherwise terminates the
   chain with HTTP 403 and a JSON body
   {\"error\": \"Acceso denegado. Se requiere rol DM.\"}.
   Must be chained AFTER check-auth."
  (interceptor/interceptor
   {:name :require-role-dm
    :enter (fn [context]
             (let [role (get-in context [:request :identity :role])]
               (if (= "DM" role)
                 context
                 (-> context
                     terminate
                     (assoc :response {:status 403
                                       :body {:error "Acceso denegado. Se requiere rol DM."}})))))}))

(defn party-owner [db id]
  (d/q '[:find ?owner .
         :in $ ?id
         :where [?id :orcpub.dnd.e5.party/owner ?owner]]
       db
       id))

(def id-path [:request :path-params :id])

(def parse-id
  (interceptor/interceptor
   {:name :parse-id
    :enter (fn [context]
             (let [id-str (get-in context id-path)]
               (if (and id-str (re-matches #"\d+" id-str))
                 (assoc-in context
                           id-path
                           (Long/parseLong id-str))
                 (terminate-request context 400 "Bad ID"))))}))


(def check-party-owner
  (interceptor/interceptor
   {:name :check-party-owner
    :enter (fn [context]
             (let [{:keys [identity db] {:keys [id]} :path-params} (:request context)
                   party-owner (party-owner db id)]
               (if (= (:user identity) party-owner)
                 context
                 (terminate-request context 401 "You don't own this party"))))}))

(defn folder-owner [db id]
  (d/q '[:find ?owner .
         :in $ ?id
         :where [?id :orcpub.dnd.e5.folder/owner ?owner]]
       db
       id))

(def check-folder-owner
  (interceptor/interceptor
   {:name :check-folder-owner
    :enter (fn [context]
             (let [{:keys [identity db] {:keys [id]} :path-params} (:request context)
                   owner (folder-owner db id)]
               (cond
                 (nil? owner) (terminate-request context 404 "Folder not found")
                 (= (:user identity) owner) context
                 :else (terminate-request context 401 "You don't own this folder"))))}))

(defn redirect [route-key]
  (ring-resp/redirect (route-map/path-for route-key)))


(defn verification-expired? [verification-sent]
  (before? (instant verification-sent) (-> 24 hours ago)))

(defn login-error [error-key & [data]]
  {:status 401 :body (merge
                      data
                      {:error error-key})})

(defn create-token
  "Signs a JWT for `username`. When `role` is provided it is embedded in the
   token claims so RBAC interceptors (e.g. require-role-dm) can authorize
   without an extra DB lookup."
  ([username exp] (create-token username exp nil))
  ([username exp role]
   (jwt/sign (cond-> {:user username
                      :exp exp}
               (some? role) (assoc :role role))
             (environ/env :signature))))

(defn following-usernames [db ids]
  (map :orcpub.user/username
       (d/pull-many db '[:orcpub.user/username] ids)))

(defn user-body
  "Build the user API response. Core fields are inline; fork-specific
   fields (e.g. tier data) are added by user-data/enrich-response."
  [db user]
  (cond-> (user-data/enrich-response
           {:username (:orcpub.user/username user)
            :email (:orcpub.user/email user)
            :send-updates? (boolean (:orcpub.user/send-updates? user))
            :following (following-usernames db (map :db/id (:orcpub.user/following user)))}
           user)
    (:orcpub.user/pending-email user)
    (assoc :pending-email (:orcpub.user/pending-email user))))

(defn bad-credentials-response [db username ip]
  ;; La clave de rate-limit se normaliza (trim + lower-case) para que
  ;; "Sandra", "sandra" y " SANDRA " compartan el mismo bucket de intentos.
  (let [username (normalize-username username)]
    (security/add-failed-login-attempt! username ip)
    (if (security/too-many-attempts-for-username? username)
      (login-error errors/too-many-attempts)
      (let [user-for-username (find-user-by-username-or-email db username)]
        (login-error (if (:db/id user-for-username)
                       errors/bad-credentials
                       errors/no-account))))))

(defn create-login-response [db conn user id & [headers]]
  (let [token (create-token (:orcpub.user/username user)
                            (-> auth/token-lifetime-hours hours from-now)
                            (:orcpub.user/role user))
        now (java.util.Date.)]
    (when auth/track-last-login?
      (d/transact conn [{:db/id id
                         :orcpub.user/last-login now}]))
    {:status 200
     :headers headers
     :body {:user-data (user-body db user)
            :token token}}))

(defn login-response
  [{:keys [json-params db conn remote-addr] :as request}]
  (let [{raw-username :username raw-password :password} json-params]
    (cond
      (s/blank? raw-username) (login-error errors/username-required)
      (s/blank? raw-password) (login-error errors/password-required)
      :else (let [username (s/trim raw-username)
                  password (s/trim raw-password)
                  {:keys [:orcpub.user/verified?
                          :orcpub.user/verification-sent
                          :orcpub.user/email
                          :db/id] :as user} (lookup-user db username password)
                  unverified? (not verified?)
                  expired? (and verification-sent (verification-expired? verification-sent))]
              (cond
                (nil? id) (bad-credentials-response db username remote-addr)
                (and unverified? expired?) (login-error errors/unverified-expired)
                unverified? (login-error errors/unverified {:email email})
                :else
                (create-login-response db conn user id))))))

(defn login [{:keys [json-params db] :as request}]
  (try
    (let [resp (login-response request)]
      resp)
    (catch Throwable e (prn "E" e) (throw e))))


(defn user-for-email [db email]
  (let [user (first-user-by db
                            '{:find [?e]
                              :in [$ ?email]
                              :where [[?e :orcpub.user/email ?email-2]
                                      [(clojure.string/lower-case ?email-2)
                                       ?email]]}
                            (normalize-email email))]
    user))

(defn base-url [{:keys [scheme headers]}]
  (str (or (headers "x-forwarded-proto") (name scheme)) "://" (headers "host")))

(defn send-verification-email [request params verification-key]
  (email/send-verification-email
   (base-url request)
   params
   verification-key))

(defn send-email-change-verification [request params verification-key]
  (email/send-email-change-verification
   (base-url request)
   params
   verification-key))

(defn do-verification [request params conn & [tx-data]]
  (let [verification-key (str (java.util.UUID/randomUUID))
        now (java.util.Date.)]
    (try
      @(d/transact
        conn
        [(merge
          tx-data
          {:orcpub.user/verified? false
           :orcpub.user/verification-key verification-key
           :orcpub.user/verification-sent now})])
      (send-verification-email request params verification-key)
      {:status 200}
      (catch Exception e
        (println "ERROR: Failed to create verification record:" (.getMessage e))
        (throw (ex-info "Unable to complete registration. Please try again or contact support."
                        {:error :verification-failed}
                        e))))))

(def allowed-registration-roles
  "Roles that may be injected via the register endpoint when
   config/allow-register-role? is enabled (local E2E tests / admin bootstrap
   only). Web registration otherwise always creates a \"Jugador\"."
  #{"Admin" "DM" "Jugador"})

(defn register [{:keys [json-params db conn] :as request}]
  (let [{:keys [username email password send-updates? role]} json-params
        username (when username (s/trim username))
        email (when email (s/lower-case (s/trim email)))
        password (when password (s/trim password))
        ;; Role injection is only honored when explicitly enabled via
        ;; ALLOW_REGISTER_ROLE=true (never in production) and only for a
        ;; whitelisted role value.
        requested-role (when (and (config/allow-register-role?)
                                  (contains? allowed-registration-roles role))
                         role)
        ;; Unicidad de username CASE-INSENSITIVE: bloquea registrar "sandra"
        ;; si ya existe "Sandra" (y viceversa). El username guardado conserva
        ;; la capitalizacion dada (ya viene con trim) como forma canonica.
        validation (registration/validate-registration
                    (assoc json-params :username username :email email)
                    (seq (d/q email-query db email))
                    (seq (d/q username-query db (normalize-username username))))
        now (java.util.Date.)]
    (try
      (if (seq validation)
        {:status 400
         :body validation}
        (let [tx-data (merge
                       {:orcpub.user/email email
                        :orcpub.user/username username
                        :orcpub.user/password (hashers/encrypt password)
                        :orcpub.user/send-updates? send-updates?
                        :orcpub.user/created now
                        :orcpub.user/verified? true}
                       (when auth/record-last-login-at-registration?
                         {:orcpub.user/last-login now})
                       (user-data/registration-defaults)
                       (when requested-role
                         {:orcpub.user/role requested-role}))]
          @(d/transact conn [tx-data])
          (let [updated-db (d/db conn)
                user-id (ffirst (d/q username-query updated-db (normalize-username username)))
                user (d/entity updated-db user-id)
                token (create-token username
                                    (-> auth/token-lifetime-hours hours from-now)
                                    (:orcpub.user/role user))]
            {:status 200
             :body {:user-data (user-body updated-db user)
                    :token token}})))
      (catch Throwable e (prn e) (throw e)))))

(def user-for-verification-key-query
  '[:find ?e
    :in $ ?key
    :where [?e :orcpub.user/verification-key ?key]])

(def user-for-email-query
  '[:find ?e
    :in $ ?email
    :where [?e :orcpub.user/email ?email]])

(defn user-for-verification-key [db key]
  (first-user-by db user-for-verification-key-query key))

(defn user-id-for-username [db username]
  ;; Case-insensitive: resuelve la ENTIDAD canonica aunque el caller envie
  ;; otra capitalizacion ("SANDRA" -> entidad de "Sandra").
  (d/q
   '[:find ?e .
     :in $ ?username
     :where [?e :orcpub.user/username ?stored]
            [(clojure.string/lower-case ?stored) ?username]]
   db
   (normalize-username username)))

(defn verify [{:keys [query-params db conn] :as request}]
  (if-let [key (:key query-params)]
    (let [{:keys [:orcpub.user/verification-sent
                  :orcpub.user/verified?
                  :orcpub.user/username
                  :orcpub.user/pending-email
                  :db/id] :as user} (user-for-verification-key (d/db conn) key)]
      (if username
        (cond
          (and verified? (nil? pending-email))
          (redirect route-map/verify-success-route)

          (or (nil? verification-sent)
              (verification-expired? verification-sent))
          ;; Clean up stale pending state so user can request a fresh change
          (do (let [retractions (cond-> [[:db/retract id :orcpub.user/verification-key key]
                                         [:db/retract id :orcpub.user/verification-sent verification-sent]]
                                  pending-email
                                  (conj [:db/retract id :orcpub.user/pending-email pending-email]))]
                @(d/transact conn retractions))
              (redirect route-map/verify-failed-route))

          pending-email
          ;; Guard: re-check that the target email hasn't been claimed since request.
          ;; All paths retract verification-key and verification-sent to prevent
          ;; link reuse and avoid stale rate-limit data.
          (if (seq (d/q email-query (d/db conn) pending-email))
            (do @(d/transact conn [[:db/retract id :orcpub.user/pending-email pending-email]
                                   [:db/retract id :orcpub.user/verification-key key]
                                   [:db/retract id :orcpub.user/verification-sent verification-sent]])
                (redirect route-map/verify-failed-route))
            (do @(d/transact conn [{:db/id id
                                    :orcpub.user/email pending-email}
                                   [:db/retract id :orcpub.user/pending-email pending-email]
                                   [:db/retract id :orcpub.user/verification-key key]
                                   [:db/retract id :orcpub.user/verification-sent verification-sent]])
                (redirect route-map/verify-success-route)))

          :else
          (do @(d/transact conn [{:db/id id
                                  :orcpub.user/verified? true}])
              (redirect route-map/verify-success-route)))
        {:status 400}))
    {:status 400}))

(defn re-verify [{:keys [query-params db conn] :as request}]
  (let [email (:email query-params)
        {:keys [:orcpub.user/verification-sent
                :orcpub.user/verified?
                :db/id] :as user} (user-for-email db email)]
    (if verified?
      (redirect route-map/verify-success-route)
      (do-verification request
                       (merge query-params
                              {:first-and-last-name auth/verification-display-name})
                       conn
                       {:db/id id}))))

;; ─── Email Preferences ─────────────────────────────────────────────

(defn unsubscribe-token
  "Create a JWT-signed unsubscribe token for embedding in email links.
   Stateless — no DB storage needed. Verified by checking JWT signature."
  [email]
  (jwt/sign {:email (s/lower-case email) :action "unsubscribe"}
            (environ/env :signature)))

(defn unsubscribe
  "GET handler for /unsubscribe?token=<jwt>.
   Verifies JWT signature, sets send-updates? to false, redirects to success page.
   Idempotent — unsubscribing twice is harmless."
  [{:keys [query-params db conn]}]
  (let [token (:token query-params)]
    (if (s/blank? token)
      {:status 400 :body "Missing token"}
      (try
        (let [{:keys [email action]} (jwt/unsign token (environ/env :signature))]
          (if (not= "unsubscribe" action)
            {:status 400 :body "Invalid token"}
            (let [{:keys [:db/id]} (user-for-email (d/db conn) email)]
              (if id
                (do @(d/transact conn [{:db/id id :orcpub.user/send-updates? false}])
                    (redirect route-map/unsubscribe-success-route))
                {:status 400 :body "Unknown email"}))))
        (catch Exception _
          {:status 400 :body "Invalid or tampered token"})))))

(defn update-user-preferences
  "PUT handler for /user — update user preferences (currently send-updates?).
   Requires authentication. Only updates fields present in transit-params.
   Re-reads from DB after transact to return authoritative state."
  [{:keys [transit-params db conn identity]}]
  (let [username (:user identity)
        {:keys [:db/id]} (find-user-by-username db username)]
    (if id
      (do (when (contains? transit-params :send-updates?)
            @(d/transact conn [{:db/id id
                                :orcpub.user/send-updates? (boolean (:send-updates? transit-params))}]))
          ;; Re-read from DB after transact for authoritative response
          (let [updated-user (d/entity (d/db conn) id)]
            {:status 200
             :body {:send-updates? (boolean (:orcpub.user/send-updates? updated-user))}}))
      {:status 400 :body {:error "User not found"}})))

(defn do-send-password-reset [user-id email conn request]
  (let [key (str (java.util.UUID/randomUUID))]
    (try
      @(d/transact
        conn
        [{:db/id user-id
          :orcpub.user/password-reset-key key
          :orcpub.user/password-reset-sent (java.util.Date.)}])
      (email/send-reset-email
       (base-url request)
       {:first-and-last-name auth/verification-display-name
        :email email}
       key)
      {:status 200}
      (catch Exception e
        (println "ERROR: Failed to initiate password reset for user" user-id ":" (.getMessage e))
        (throw (ex-info "Unable to initiate password reset. Please try again or contact support."
                        {:error :password-reset-failed
                         :user-id user-id}
                        e))))))

(defn password-reset-expired? [password-reset-sent]
  (and password-reset-sent (before? (instant password-reset-sent) (-> 24 hours ago))))

(defn password-already-reset? [password-reset password-reset-sent]
  (and password-reset (before? (instant password-reset-sent) (instant password-reset))))

(defn send-password-reset [{:keys [query-params db conn scheme headers] :as request}]
  (try
    (let [email (:email query-params)
          {:keys [:orcpub.user/password-reset-sent
                  :orcpub.user/password-reset
                  :db/id] :as user} (user-for-email db email)
          expired? (password-reset-expired? password-reset-sent)
          already-reset? (password-already-reset? password-reset password-reset-sent)]
      (if id
        (do-send-password-reset id email conn request)
        {:status 400 :body {:error :no-account}}))
    (catch Throwable e (prn e) (throw e))))

(defn do-password-reset [conn user-id password]
  (try
    @(d/transact
      conn
      [{:db/id user-id
        :orcpub.user/password (hashers/encrypt (s/trim password))
        :orcpub.user/password-reset (java.util.Date.)
        :orcpub.user/verified? true}])
    {:status 200}
    (catch Exception e
      (println "ERROR: Failed to reset password for user" user-id ":" (.getMessage e))
      (throw (ex-info "Unable to reset password. Please try again or contact support."
                      {:error :password-update-failed
                       :user-id user-id}
                      e)))))

(defn reset-password [{:keys [json-params db conn cookies identity] :as request}]
  (try
    (let [{:keys [password verify-password]} json-params
          username (:user identity)
          {:keys [:db/id] :as user} (first-user-by db username-query (normalize-username username))]
      (cond
        (not= password verify-password) {:status 400 :message "Passwords do not match"}
        (seq (registration/validate-password password)) {:status 400 :message "New password is invalid"}
        :else (do-password-reset conn id password)))
    (catch Throwable t (prn t) (throw t))))

(def font-sizes
  (merge
   (zipmap (map :key skill5e/skills) (repeat 8))
   (zipmap (map (fn [k] (keyword (str (name k) "-save"))) char5e/ability-keys) (repeat 8))
   {:personality-traits 8
    :ideals 8
    :bonds 8
    :flaws 8
    :features-and-traits 8
    :features-and-traits-2 8
    :attacks-and-spellcasting 8
    :backstory 8
    :other-profs 8
    :equipment 8
    :weapon-name-1 8
    :weapon-name-2 8
    :weapon-name-3 8}))

(defn add-spell-cards! [doc spells-known spell-save-dcs spell-attack-mods custom-spells print-spell-card-dc-mod? logo-img bw? bw-faded?]  (try
    (let [custom-spells-map (common/map-by-key custom-spells)
          spells-map (merge spells/spell-map custom-spells-map)
          flat-spells (-> spells-known vals flatten)
          ;; key->comparable-str: custom-spells can carry string :key values
          ;; (homebrew over JSON) while SRD spells use keywords; plain compare
          ;; on the mixed vector would throw ClassCastException on the JVM.
          sorted-spells (sort-by
                         (fn [{:keys [class key]}]
                           [(common/key->comparable-str (if (keyword? class)
                                                          (common/kw-to-name class)
                                                          class))
                            (common/key->comparable-str key)])
                         flat-spells)
          parts (vec (partition-all 9 flat-spells))
          ;; Load the embedded fonts + build the memoized image embedder ONCE per
          ;; document, not once per page (print-spells/print-backs used to re-parse
          ;; 4 TTFs per call, and each card icon was re-decoded+embedded per spell).
          fonts (pdf/load-fonts doc)
          img (pdf/make-image-loader doc)]
      (doseq [i (range (count parts))
              :let [part (parts i)]]
        (let [page (PDPage.)]
          (.addPage doc page)
          (with-open [cs (PDPageContentStream. doc page)]
            (let [spells (sequence
                          (comp
                           (filter (fn [spell] (spells-map (:key spell))))
                           (map
                            (fn [{:keys [key class]}]
                              {:spell (spells-map key)
                               :class-nm class
                               :dc (spell-save-dcs class)
                               :attack-bonus (spell-attack-mods class)})))
                          part)
                  remaining-desc-lines (vec
                                        (pdf/print-spells
                                         cs
                                         doc
                                         fonts
                                         img
                                         2.5
                                         3.5
                                         spells
                                         i
                                         print-spell-card-dc-mod?
                                         bw?
                                         bw-faded?))
                  back-page (PDPage.)]
              (with-open [back-page-cs (PDPageContentStream. doc back-page)]
                (.addPage doc back-page)
                (pdf/print-backs back-page-cs fonts img 2.5 3.5 remaining-desc-lines i
                                 logo-img)))))))
    (catch Exception e (prn "FAILED ADDING SPELLS CARDS!" e))))

;; Definido mas abajo (seccion de uploads); se usa aqui para resolver la
;; imagen del personaje en el PDF (URL externa o /api/uploads/... local).
(declare pdf-image-source)

(defn character-pdf-2 [req]
  (let [fields (try
                 (-> req :form-params :body edn/read-string)
                 (catch Exception e
                   (throw (ex-info "Invalid character data format. Unable to parse PDF request."
                                   {:error :invalid-pdf-data}
                                   e))))
        
        {:keys [image-url image-url-failed faction-image-url faction-image-url-failed spells-known custom-spells spell-save-dcs spell-attack-mods print-spell-cards? print-character-sheet-style? print-spell-card-dc-mod? print-card-back-logo? card-back-logo-faded? print-bw? bw-faded? character-name class-level player-name flatten? pdf-lang]} fields
        ;; Normalize print-character-sheet-style?: nil / "" / unknown -> 1
        ;; Only styles 1-4 have template PDFs (style 0 has none -> NPE at .openStream).
        print-character-sheet-style? (case (str print-character-sheet-style?)
                                       "1" 1
                                       "2" 2
                                       "3" 3
                                       "4" 4
                                       1)

        ;; Printer-friendly mode: monochrome spell-card icons + a forced solid-black
        ;; card-back logo (no color anywhere on the cards). bw-faded? picks the
        ;; icon style: default solid black (white-halo labels) vs faded grayscale.
        bw? (true? print-bw?)
        bw-faded? (true? bw-faded?)

        ;; Resolve the card-back logo to a concrete resource once. nil = off.
        ;; Default is the solid-black mark; the faded brand-orange watermark is an
        ;; opt-in for color printing, and B&W mode overrides it back to solid black.
        card-back-logo-img (when print-card-back-logo?
                             (if (and card-back-logo-faded? (not bw?))
                               "public/image/dmv-mark-faded-orange.png"
                               "public/image/dmv-mark-black.png"))

        sheet6 (str "fillable-char-sheetstyle-" print-character-sheet-style? "-6-spells.pdf")
        sheet5 (str "fillable-char-sheetstyle-" print-character-sheet-style? "-5-spells.pdf")
        sheet4 (str "fillable-char-sheetstyle-" print-character-sheet-style? "-4-spells.pdf")
        sheet3 (str "fillable-char-sheetstyle-" print-character-sheet-style? "-3-spells.pdf")
        sheet2 (str "fillable-char-sheetstyle-" print-character-sheet-style? "-2-spells.pdf")
        sheet1 (str "fillable-char-sheetstyle-" print-character-sheet-style? "-1-spells.pdf")
        sheet0 (str "fillable-char-sheetstyle-" print-character-sheet-style? "-0-spells.pdf")
        input (let [tmpl (cond
                           (find fields :spellcasting-class-6) sheet6
                           (find fields :spellcasting-class-5) sheet5
                           (find fields :spellcasting-class-4) sheet4
                           (find fields :spellcasting-class-3) sheet3
                           (find fields :spellcasting-class-2) sheet2
                           (find fields :spellcasting-class-1) sheet1
                           :else sheet0)
                  res  (io/resource tmpl)]
                (if res
                  (.openStream res)
                  (throw (ex-info "PDF template not found on classpath"
                                  {:error :missing-pdf-template :template tmpl}))))
        output (ByteArrayOutputStream.)
        filename (cond
                   (and (s/blank? player-name) (s/blank? character-name)) "character.pdf"
                   (s/blank? player-name) (str character-name " - " class-level ".pdf")
                   :else (str player-name " - " character-name " - " class-level ".pdf"))]
        
    ;; PDFBox 3.x: Loader/loadPDF accepts byte[], File, or RandomAccessRead —
    ;; NOT InputStream. Read the resource stream into a byte array first.
    ;; PROMPT 4B: el cliente envia :pdf-lang en el spec; aqui se fija el idioma
    ;; de las etiquetas server-side (tarjetas de conjuro) durante esta request.
    (binding [i18n/*force-lang* (keyword (or pdf-lang "en"))]
    (with-open [doc (Loader/loadPDF (.readAllBytes input))]
      ;; Fillable in every browser by default. The old non-Chrome flattening was a
      ;; workaround for Firefox ignoring NeedAppearances; write-fields! now bakes
      ;; real appearance streams, so values render everywhere AND the form stays
      ;; editable. Clients that want a locked/static PDF pass `:flatten? true`.
      (pdf/write-fields! doc fields (true? flatten?) font-sizes)
      (when (and print-spell-cards? (seq spells-known))
        (add-spell-cards! doc spells-known spell-save-dcs spell-attack-mods custom-spells print-spell-card-dc-mod? card-back-logo-img bw? bw-faded?))

      (when-let [img-src (and (not image-url-failed) (pdf-image-source image-url))]
        (case print-character-sheet-style?
          1 (pdf/draw-image! doc (pdf/get-page doc 1) img-src 0.45 1.75 2.35 3.15)
          2 (pdf/draw-image! doc (pdf/get-page doc 1) img-src 0.45 1.75 2.35 3.15)
          3 (pdf/draw-image! doc (pdf/get-page doc 1) img-src 0.45 1.75 2.35 3.15)
          4 (pdf/draw-image! doc (pdf/get-page doc 0) img-src 0.50 0.85 2.35 3.15)))
      (when (and faction-image-url
                 (re-matches #"^(https?|ftp|file)://[-a-zA-Z0-9+&@#/%?=~_|!:,.;]*[-a-zA-Z0-9+&@#/%=~_|]" faction-image-url)
                 (not faction-image-url-failed))
        (case print-character-sheet-style?
          1 (pdf/draw-image! doc (pdf/get-page doc 1) faction-image-url 5.88 2.4 1.905 1.52)
          2 (pdf/draw-image! doc (pdf/get-page doc 1) faction-image-url 5.88 2.4 1.905 1.52)
          3 (pdf/draw-image! doc (pdf/get-page doc 1) faction-image-url 5.88 2.0 1.905 1.52)
          4 nil))
      (.save doc output)))
    (let [a (.toByteArray output)]
      {:status 200
       :headers {"Content-Disposition" (str "inline; filename=\"" filename "\"")}
       :body (ByteArrayInputStream. a)})))

(defn html-response
  [html & [response]]
  (let [merged (merge
                response
                {:status 200
                 :body html
                 :headers {"Content-Type" "text/html"}})]
    merged))

(def user-by-password-reset-key-query
  '[:find ?e
    :in $ ?key
    :where [?e :orcpub.user/password-reset-key ?key]])

(def default-title branding/default-page-title)

(def default-description branding/app-tagline)

(defn default-image-url
  "OG meta image URL. Uses https:// for social sharing compatibility."
  [host]
  (str "https://" host branding/og-image-filename))

(defn index-page-response [{:keys [headers uri csp-nonce] :as request}
                           {:keys [title description image-url]}
                           & [response]]
  (let [host (headers "host")]
    (merge
     response
     {:status 200
      :headers {"Content-Type" "text/html" }
      :body
      (index-page
       {:url (str "http://" host uri)
        :title (or title default-title)
        :description (or description default-description)
        :image (or image-url (default-image-url host))
        :nonce csp-nonce}
       (= "/" uri))})))

(defn default-index-page [request & [response]]
  (index-page-response request {} response))

(defn index [{:keys [headers scheme uri server-name] :as request} & [response]]
  (default-index-page request response))

(defn reset-password-page [{:keys [query-params db conn] :as req}]
  (if-let [key (:key query-params)]
    (let [{:keys [:db/id
                  :orcpub.user/username
                  :orcpub.user/password-reset-key
                  :orcpub.user/password-reset-sent
                  :orcpub.user/password-reset] :as user}
          (first-user-by db user-by-password-reset-key-query key)
          expired? (password-reset-expired? password-reset-sent)
          already-reset? (password-already-reset? password-reset password-reset-sent)]
      (cond
        expired? (redirect route-map/password-reset-expired-route)
        already-reset? (redirect route-map/password-reset-used-route)
        :else (let [token (create-token username (-> 1 hours from-now))]
                (index req {:cookies {"token" token}}))))
    {:status 400
     :body "Key is required"}))

(defn check-field [query value db]
  {:status 200
   :body (-> (d/q query db value)
             seq
             boolean
             str)})

(defn check-username [{:keys [db query-params]}]
  ;; Disponibilidad case-insensitive: "SANDRA" esta tomada si existe "Sandra".
  (check-field username-query (normalize-username (:username query-params)) db))

(defn check-email [{:keys [db query-params]}]
  (check-field email-query (normalize-email (:email query-params)) db))

(defn character-for-id [db id]
  (d/pull db '[*] id))

(defn ensure-entity-id
  "Garantiza que un mapa de entidad devuelto por la API lleve :id no nulo
  (el cliente lo usa en bidi/path-for; si faltara lanzaria ExceptionInfo
  \"Cannot form URI without a value given for :id parameter\"). Si :id es
  nil se toma de :db/id. Devuelve el mapa tal cual si no es un mapa o no
  tieneningun id."
  [m]
  (if (and (map? m) (nil? (:id m)) (:db/id m))
    (assoc m :id (:db/id m))
    m))

(defn ensure-entity-ids
  "Versión de ensure-entity-id para colecciones de entidades."
  [coll]
  (mapv ensure-entity-id coll))

(defn diff-branch [ids]
  (fn [n]
    (or
     (and (map? n)
          (ids (:db/id n)))
     (sequential? n))))

(defn get-new-id [temp-id result]
  (-> result :tempids (get temp-id)))

(defn create-entity [conn username entity owner-prop]
  (try
    (as-> entity $
      (entity/remove-ids $)
      (assoc $
             :db/id "tempid"
             owner-prop username)
      @(d/transact conn [$])
      (get-new-id "tempid" $)
      (d/pull (d/db conn) '[*] $))
    (catch Exception e
      (println "ERROR: Failed to create entity for user" username ":" (.getMessage e))
      (throw (ex-info "Unable to create entity. Please try again or contact support."
                      {:error :entity-creation-failed
                       :username username}
                      e)))))

(defn email-for-username [db username]
  ;; Case-insensitive; resuelve la entidad canonica.
  (d/q '[:find ?email .
         :in $ ?username
         :where
         [?e :orcpub.user/username ?stored]
         [(clojure.string/lower-case ?stored) ?username]
         [?e :orcpub.user/email ?email]]
       db
       (normalize-username username)))

(defn update-entity [conn username entity owner-prop]
  (try
    (let [id (:db/id entity)
          current (d/pull (d/db conn) '[*] id)
          owner (get current owner-prop)
          email (email-for-username (d/db conn) username)]
      (if ((set [username email]) owner)
        (let [current-ids (entity/db-ids current)
              new-ids (entity/db-ids entity)
              retract-ids (sets/difference current-ids new-ids)
              retractions (map
                           (fn [retract-id]
                             [:db/retractEntity retract-id])
                           retract-ids)
              remove-ids (sets/difference new-ids current-ids)
              with-ids-removed (entity/remove-specific-ids entity remove-ids)
              new-entity (assoc with-ids-removed owner-prop username)
              result @(d/transact conn (concat retractions [new-entity]))]
          (d/pull (d/db conn) '[*] id))
        (throw (ex-info "Not user entity"
                        {:error :not-user-entity}))))
    (catch clojure.lang.ExceptionInfo e
      (throw e))
    (catch Exception e
      (println "ERROR: Failed to update entity for user" username ":" (.getMessage e))
      (throw (ex-info "Unable to update entity. Please try again or contact support."
                      {:error :entity-update-failed
                       :username username
                       :entity-id (:db/id entity)}
                      e)))))

(defn save-entity [conn username e owner-prop]
  (let [without-empty-fields (entity/remove-empty-fields e)]
    (if (:db/id without-empty-fields)
      (update-entity conn username without-empty-fields owner-prop)
      (create-entity conn username without-empty-fields owner-prop))))

(defn owns-entity? [db username entity-id]
  (let [user (find-user-by-username db username)
        username (:orcpub.user/username user)
        email (:orcpub.user/email user)
        entity (d/pull db '[:orcpub.entity.strict/owner] entity-id)
        owner (:orcpub.entity.strict/owner entity)]
    (or (= email owner)
        (= username owner))))

(defn entity-problem [desc actual expected]
  (str desc ", expected: " expected ", actual: " actual))

(defn entity-type-problems [expected-game expected-version expected-type {:keys [::se/type ::se/game ::se/game-version]}]
  (cond-> nil
    (not= expected-game game) (conj (entity-problem "Entity is from the wrong game" game expected-game))
    (not= expected-version game-version) (conj (entity-problem "Entity is from the wrong game version" game-version expected-version))
    (not= expected-type type) (conj (entity-problem "Entity is wrong type" type expected-type))))

(def dnd-e5-char-type-problems (partial entity-type-problems :dnd :e5 :character))

(defn add-dnd-5e-character-tags [character]
  (assoc character
         ::se/game :dnd
         ::se/game-version :e5
         ::se/type :character))

(defn character-access?
  "True when `username` may open/edit the character entity `id`: when he is
  the ::se/owner, or when the ficha carries him as :orcpub.character/player
  (fichas asignadas por un DM) or as :orcpub.character/dm (fichas gestionadas
  por el DM). Los campos se leen tanto en atributos raiz como dentro de
  ::se/values (donde viven realmente)."
  [db username id]
  (let [user (find-user-by-username db username)
        email (:orcpub.user/email user)
        char (d/pull db '[::se/owner
                          :orcpub.character/player
                          :orcpub.character/dm
                          {::se/values [:orcpub.character/player
                                        :orcpub.character/dm
                                        :orcpub.character/campaign-id]}]
                     id)
        owner (::se/owner char)
        player (or (:orcpub.character/player char)
                   (get-in char [::se/values :orcpub.character/player]))
        dm (or (:orcpub.character/dm char)
               (get-in char [::se/values :orcpub.character/dm]))]
    (boolean (or ((set [username email]) owner)
                 (= username player)
                 (= username dm)))))

(defn- campaign-by-uuid-str
  "Look up a campaign by its UUID string (nil when blank/invalid/missing)."
  [db cid-str]
  (when-not (s/blank? cid-str)
    (try
      (d/q '[:find (pull ?e [:db/id
                             :orcpub.campaign/id
                             :orcpub.campaign/dm
                             :orcpub.campaign/players]) .
             :in $ ?cid
             :where [?e :orcpub.campaign/id ?cid]]
           db
           (java.util.UUID/fromString cid-str))
      (catch Exception _ nil))))

(defn- character-role
  "Role of `username` from Datomic (defaults to \"Jugador\" for legacy users)."
  [db username]
  (or (:orcpub.user/role (find-user-by-username db username))
      "Jugador"))

(defn- dm-role?
  "True when `username` has role DM or Admin in Datomic (control total sobre
  todas las fichas)."
  [db username]
  (contains? #{"DM" "Admin"} (character-role db username)))

(defn- blank-str?
  "True when `v` is nil or a blank string (\"\" / whitespace)."
  [v]
  (or (nil? v) (and (string? v) (s/blank? v))))

(defn- client-dm-value
  "Valor de :orcpub.character/dm enviado por el cliente en `character`
  (atributo raiz o dentro de ::se/values), normalizado a string no vacia."
  [character]
  (some-> (or (:orcpub.character/dm character)
              (get-in character [::se/values :orcpub.character/dm]))
          str s/trim not-empty))

(defn- allowed-dm-for-player
  "REGLA CONDICIONAL de :dm para un usuario SIN rol DM:
   - si en BD (`admin-dm`) hay un DM asignado (no blank), ese valor se impone
     SIEMPRE: el Jugador no puede modificar ni vaciar :dm;
   - si en BD :dm esta vacio (nil/blank), se acepta el valor del cliente
     (`client-dm`) SOLO si es un usuario con rol DM/Admin; si no, nil."
  [db admin-dm client-dm]
  (cond
    (not (blank-str? admin-dm)) admin-dm
    (blank-str? client-dm) nil
    (dm-role? db client-dm) client-dm
    :else nil))

(def ^:private character-admin-keys
  "Los 3 campos administrativos de asignacion que un Jugador jamas puede
  modificar: DM, campana y jugador asignado."
  [:orcpub.character/dm :orcpub.character/campaign-id :orcpub.character/player])

(defn- character-admin-values
  "Valores REALES de los 3 campos administrativos leidos de la entidad `entity`
  en BD, tanto en atributos raiz como dentro de ::se/values."
  [entity]
  (let [values (::se/values entity)]
    (into {}
          (map (fn [k] [k (or (get entity k) (get values k))]))
          character-admin-keys)))

(defn- force-admin-fields
  "BLINDAJE RBAC: sobreescribe en `character` los 3 campos administrativos con
  los valores `admin` (venidos de BD), tanto en el mapa raiz como dentro de
  ::se/values. Un Jugador no puede cambiar DM/campaña/jugador aunque envie una
  peticion manipulada. Los valores nil se normalizan a \"\" porque Datomic
  rechaza nil en las transacciones (:db.error/nil-value)."
  [character admin]
  (let [aval (fn [k] (or (get admin k) ""))
        with-root (reduce (fn [c k] (assoc c k (aval k)))
                          character
                          character-admin-keys)
        values (get with-root ::se/values {})
        values' (merge (or values {}) (into {} (map (fn [k] [k (aval k)])) character-admin-keys))]
    (assoc with-root ::se/values values')))

(defn apply-character-rbac
  "Enforce the Jugador/DM rules on a strict character map before persisting.
  Returns {:response {...}} to reject the request, or {:character m} listo
  para transaccionar:
   - Ficha EXISTENTE (con :db/id): el DM (rol DM/Admin) tiene control total.
     Un Jugador solo puede guardar fichas a las que tenga acceso (owner,
     :player o :dm); si no, 403. Si tiene acceso, :player y :campaign-id se
     sobreescriben SIEMPRE con los valores reales de BD (blindaje anti
     peticiones manipuladas). El campo :dm es CONDICIONAL: si en BD ya tiene
     un DM asignado se impone el de BD (bloqueado para el Jugador); si esta
     vacio, el Jugador puede asignar un DM (solo usuarios con rol DM; otro
     valor -> 400).
   - Ficha NUEVA creada por un Jugador: :player se fuerza a su username y
     :campaign-id queda nil; :dm puede asignarse a un usuario con rol DM.
   - Ficha NUEVA creada por un DM: puede asignar cualquier jugador existente,
     queda registrado como :dm, y la campana debe ser suya."
  [db username character]
  (let [values (get character ::se/values {})
        player (some-> (get values :orcpub.character/player) str s/trim)
        ;; Lookup case-insensitive del player: se almacena su username canonico.
        player-eid (when-not (s/blank? player)
                     (ffirst (d/q username-query db (normalize-username player))))
        player (or (when player-eid
                     (:orcpub.user/username (d/entity db player-eid)))
                   player)
        campaign-id (some-> (get values :orcpub.character/campaign-id) str s/trim)
        campaign (campaign-by-uuid-str db campaign-id)
        existing-id (:db/id character)
        existing (when existing-id (d/pull db '[*] existing-id))
        set-fields (fn [player dm cid]
                     (assoc character ::se/values
                            (merge (or values {})
                                   {:orcpub.character/player (or player "")
                                    :orcpub.character/dm (or dm "")
                                    :orcpub.character/campaign-id (or cid "")})))]
    (cond
      ;; ---- ficha existente pero no encontrada en BD ----
      (and existing-id (nil? existing))
      {:response {:status 404 :body {:error "Ficha no encontrada"}}}

      ;; ---- ficha existente ----
      existing
      (if (dm-role? db username)
        {:character character} ; DM: control total, conserva los 3 campos del body
        (if (character-access? db username existing-id)
          ;; Jugador con acceso: blindaje de :player/:campaign-id desde BD y
          ;; regla condicional de :dm (bloqueado si en BD ya hay DM asignado;
          ;; asignable solo a un usuario con rol DM si en BD esta vacio).
          (let [admin (character-admin-values existing)
                bd-dm (:orcpub.character/dm admin)
                client-dm (client-dm-value character)]
            (cond
              (not (blank-str? bd-dm))
              {:character (force-admin-fields character admin)}

              (and client-dm (not (dm-role? db client-dm)))
              {:response {:status 400
                          :body {:error "El DM asignado debe ser un usuario con rol DM"}}}

              :else
              {:character (force-admin-fields character
                                              (assoc admin :orcpub.character/dm
                                                     (allowed-dm-for-player db bd-dm client-dm)))}))
          {:response {:status 403 :body {:error "No tienes permiso para editar esta ficha"}}}))

      ;; ---- ficha nueva ----
      :else
      (if (dm-role? db username)
        (let [player (if (s/blank? player) username player)]
          (cond
            (and (not (s/blank? player)) (nil? player-eid))
            {:response {:status 400 :body {:error (str "Jugador no encontrado: " player)}}}

            (and (not (s/blank? campaign-id)) (nil? campaign))
            {:response {:status 400 :body {:error "Campana no encontrada"}}}

            (and campaign (not= (:orcpub.campaign/dm campaign) username))
            {:response {:status 403 :body {:error "No eres el DM propietario de esta campana"}}}

            :else
            {:character (set-fields player username campaign-id)}))
        ;; Jugador creando ficha nueva: player = su username; campaign-id
        ;; bloqueado (nil); :dm asignable solo a un usuario con rol DM.
        (let [client-dm (client-dm-value character)]
          (if (and client-dm (not (dm-role? db client-dm)))
            {:response {:status 400
                        :body {:error "El DM asignado debe ser un usuario con rol DM"}}}
            {:character (force-admin-fields character
                                            {:orcpub.character/player username
                                             :orcpub.character/dm (when client-dm client-dm)
                                             :orcpub.character/campaign-id nil})}))))))

(defn update-character [db conn character username]
  (let [id (:db/id character)]
    (if (or (dm-role? db username) (character-access? db username id))
      (let [current-character (d/pull db '[*] id)
            owner (::se/owner current-character)
            ;; Preserve the original owner when the editor only has access
            ;; via :orcpub.character/player or :orcpub.character/dm (e.g. a
            ;; Jugador editing a ficha assigned by the DM).
            new-owner (if ((set [username (email-for-username (d/db conn) username)]) owner)
                        username
                        owner)
            ;; BLINDAJE (defensa en profundidad): un usuario que no sea DM
            ;; (Jugador) nunca puede tocar :player ni :campaign-id; se
            ;; restauran desde la entidad actual en BD. El campo :dm es
            ;; condicional: si en BD ya tiene DM asignado se impone ese valor;
            ;; si esta vacio, se permite asignar el DM enviado (ya validado
            ;; por apply-character-rbac) solo si es usuario con rol DM.
            character (if (dm-role? db username)
                        character
                        (let [admin (character-admin-values current-character)
                              admin (assoc admin :orcpub.character/dm
                                           (allowed-dm-for-player db
                                                                  (:orcpub.character/dm admin)
                                                                  (client-dm-value character)))]
                          (force-admin-fields character admin)))
            problems [] #_(dnd-e5-char-type-problems current-character)
            current-valid? (spec/valid? ::se/entity current-character)]
        (when-not current-valid?
          (prn "INVALID CHARACTER FOUND, REPLACING" #_current-character)
          (prn "INVALID CHARACTER EXPLANATION" #_(spec/explain-data ::se/entity current-character)))
        (if (seq problems)
          (throw (ex-info "Character has problems"
                          {:error :character-problems :problems problems}))
          (if-not current-valid?
            (let [new-character (entity/remove-ids character)
                  tx [[:db/retractEntity (:db/id current-character)]
                      (-> new-character
                          (assoc :db/id "tempid"
                                 :orcpub.entity.strict/owner new-owner)
                          add-dnd-5e-character-tags)]
                  result @(d/transact conn tx)]
              (d/pull (d/db conn) '[*] (-> result :tempids (get "tempid"))))
            (let [new-character (entity/remove-orphan-ids character)
                  current-ids (entity/db-ids current-character)
                  new-ids (entity/db-ids new-character)
                  retract-ids (sets/difference current-ids new-ids)
                  retractions (map
                               (fn [retract-id]
                                 [:db/retractEntity retract-id])
                               retract-ids)
                  tx (conj retractions
                           (-> new-character
                               (assoc :orcpub.entity.strict/owner new-owner)
                               add-dnd-5e-character-tags))]
              @(d/transact conn tx)
              (d/pull (d/db conn) '[*] id)))))
      (throw (ex-info "Forbidden: not user character"
                      {:error :not-user-character})))))

(defn create-new-character
  "Creates a new D&D 5e character.

  Args:
    conn - Database connection
    character - Character data map
    username - Owner username

  Returns:
    Created character entity

  Throws:
    ExceptionInfo on database failure"
  [conn character username]
  (errors/with-db-error-handling :character-creation-failed
    {:username username}
    "Unable to create character. Please try again or contact support."
    (let [result @(d/transact conn
                              [(-> character
                                   (assoc :db/id "tempid"
                                          ::se/owner username)
                                   add-dnd-5e-character-tags)])
          new-id (get-new-id "tempid" result)]
      (d/pull (d/db conn) '[*] new-id))))

(defn clean-up-character [character]
  (if (-> character ::se/values ::char5e/xps string?)
    (update-in character
               [::se/values ::char5e/xps]
               #(try
                  (if-not (s/blank? %)
                    (Long/parseLong %)
                    0)
                  (catch NumberFormatException e 0)))
    character))

(defn do-save-character [db conn transit-params identity]
  (let [character (entity/remove-empty-fields transit-params)
        username (:user identity)
        current-id (:db/id character)]
    (try
      (if-let [data (spec/explain-data ::se/entity character)]
        {:status 400 :body data}
        (let [{:keys [response character]} (apply-character-rbac db username character)]
          (if response
            response
            (let [clean-character (clean-up-character character)
                  updated-character (if (:db/id clean-character)
                                      (update-character db conn clean-character username)
                                      (create-new-character conn clean-character username))]
              {:status 200 :body (ensure-entity-id updated-character)}))))
      (catch clojure.lang.ExceptionInfo e
        (let [data (ex-data e)]
          (case (:error data)
            :character-problems {:status 400 :body (:problems data)}
            :not-user-character {:status 403 :body {:error "No tienes permiso para editar esta ficha"}}
            (throw e))))   ; re-throw unrecognised ExceptionInfo (e.g. :db/error from Datomic)
      (catch Exception e (prn "ERROR" e) (throw e)))))

(defn save-character [{:keys [db transit-params body conn identity] :as request}]
  (do-save-character db conn transit-params identity))

(defn put-character
  "PUT /dnd/5e/characters/:id — igual que POST /dnd/5e/characters pero sobre la
  ruta con :id (el body strict lleva el :db/id). Aplica el mismo RBAC que
  save-character (403 si no es owner/player/dm; blindaje de los 3 campos
  administrativos para Jugadores)."
  [{:keys [db transit-params body conn identity] :as request}]
  (do-save-character db conn transit-params identity))

(defn owns-item [db username item-id]
  (let [item (d/pull db '[::mi5e/owner] item-id)]
    (= username (::mi5e/owner item))))

(defn save-item [{:keys [db transit-params body conn identity] :as request}]
  (if-let [data (spec/explain-data ::mi5e/magic-item transit-params)]
    {:status 400 :body data}
    (let [username (:user identity)
          result (save-entity conn username transit-params ::mi5e/owner)]
      {:status 200
       :body result})))

(defn get-item [{:keys [db] {:keys [:id]} :path-params}]
  (let [item (d/pull db '[*] id)]
    (if (::mi5e/owner item)
      {:status 200
       :body item}
      {:status 404})))

(defn delete-item
  "Deletes a magic item owned by the user.

  Args:
    request - HTTP request with item ID

  Returns:
    HTTP 200 on success, 401 if not owned

  Throws:
    ExceptionInfo on database failure"
  [{:keys [db conn username] {:keys [:id]} :path-params}]
  (let [{:keys [::mi5e/owner]} (d/pull db '[::mi5e/owner] id)]
    (if (= username owner)
      (errors/with-db-error-handling :item-deletion-failed
        {:item-id id}
        "Unable to delete item. Please try again or contact support."
        @(d/transact conn [[:db/retractEntity id]])
        {:status 200})
      {:status 401})))

(defn item-list
  "GET /dnd/5e/items — check-auth. Returns the caller's own custom items PLUS
   the items owned by any DM/Admin user (shared read-only with everyone —
   players can neither modify nor delete them: save/delete still check
   ::mi5e/owner). This is what makes DM-created objetos/armas/armaduras/
   objetos mágicos visible in the compendium and character sheets of players."
  [{:keys [db identity]}]
  (let [username (:user identity)
        own (d/q '[:find (pull ?e [*])
                   :in $ ?username
                   :where
                   [?e ::mi5e/owner ?username]]
                 db
                 username)
        shared (d/q '[:find (pull ?e [*])
                      :in $ ?roles
                      :where
                      [?e ::mi5e/owner ?o]
                      [?u :orcpub.user/username ?o]
                      [?u :orcpub.user/role ?r]
                      [(contains? ?roles ?r)]]
                    db #{"DM" "Admin"})]
    {:status 200 :body (map first (concat own shared))}))

(defn- character-visible-ids
  "Entity ids of the fichas visible to `username` in \"Mis personajes\":
  owned by him (username or legacy email), plus — depending on role —
  fichas where he is :orcpub.character/player (Jugador: fichas asignadas por
  un DM) or :orcpub.character/dm (DM: fichas de sus jugadores)."
  [db user username]
  (let [role (or (:orcpub.user/role user) "Jugador")
        jug? (= "Jugador" role)
        own-ids (d/q '[:find ?e
                       :in $ [?idents ...]
                       :where [?e ::se/owner ?idents]]
                     db
                     [(:orcpub.user/username user)
                      (:orcpub.user/email user)])
        player-q '[:find ?e
                    :in $ ?username
                    :where
                    [?e ::se/values ?v]
                    [?v :orcpub.character/player ?username]]
        dm-q '[:find ?e
                :in $ ?username
                :where
                [?e ::se/values ?v]
                [?v :orcpub.character/dm ?username]]
        access-ids (if jug?
                     (d/q player-q db username)
                     (concat (d/q player-q db username)
                             (d/q dm-q db username)))]
    (distinct (concat (map first own-ids) (map first access-ids)))))

(defn character-list [{:keys [db identity] :as request}]
  (let [username (:user identity)
        user (find-user-by-username-or-email db username)
        ids (character-visible-ids db user username)
        characters (d/pull-many db '[*] ids)]
    {:status 200 :body (ensure-entity-ids characters)}))

(defn character-summary-list [{:keys [db body conn identity] :as request}]
  (let [username (:user identity)
        user (find-user-by-username-or-email db username)
        following-ids (map :db/id (:orcpub.user/following user))
        following-usernames (following-usernames db following-ids)
        own-ids (d/q '[:find ?e
                       :in $ [?idents ...]
                       :where [?e ::se/owner ?idents]]
                     db
                     (concat
                      [(:orcpub.user/username user)
                       (:orcpub.user/email user)]
                      following-usernames))
        access-ids (character-visible-ids db user username)
        results (d/pull-many db '[:db/id
                                  ::se/summary
                                  ::se/owner
                                  {::se/values [:orcpub.character/player
                                                :orcpub.character/dm
                                                :orcpub.character/campaign-id]}]
                             (distinct (concat (map first own-ids) access-ids)))
        characters (mapv
                    (fn [{:keys [:db/id ::se/owner ::se/summary ::se/values]}]
                      (assoc
                       summary
                       :db/id id
                       :id id
                       ::se/owner (if (= owner (:orcpub.user/email user))
                                    (:orcpub.user/username user)
                                    owner)
                       ;; campos de asignacion (solo lectura en el cliente)
                       :player (:orcpub.character/player values)
                       :dm (:orcpub.character/dm values)
                       :campaign-id (:orcpub.character/campaign-id values)))
                    results)]
    {:status 200 :body (ensure-entity-ids characters)}))

(defn follow-user
  "Adds a user to the authenticated user's following list.

  Args:
    request - HTTP request with username to follow

  Returns:
    HTTP 200 on success

  Throws:
    ExceptionInfo on database failure"
  [{:keys [db conn identity] {:keys [user]} :path-params}]
  (let [other-user-id (user-id-for-username db user)
        username (:user identity)
        user-id (user-id-for-username db username)]
    (errors/with-db-error-handling :follow-user-failed
      {:follower username :followed user}
      "Unable to follow user. Please try again or contact support."
      @(d/transact conn [{:db/id user-id
                          :orcpub.user/following other-user-id}])
      {:status 200})))

(defn unfollow-user
  "Removes a user from the authenticated user's following list.

  Args:
    request - HTTP request with username to unfollow

  Returns:
    HTTP 200 on success

  Throws:
    ExceptionInfo on database failure"
  [{:keys [db conn identity] {:keys [user]} :path-params}]
  (let [other-user-id (user-id-for-username db user)
        username (:user identity)
        user-id (user-id-for-username db username)]
    (errors/with-db-error-handling :unfollow-user-failed
      {:follower username :unfollowed user}
      "Unable to unfollow user. Please try again or contact support."
      @(d/transact conn [[:db/retract user-id :orcpub.user/following other-user-id]])
      {:status 200})))

(defn delete-character
  "Deletes a character owned by the authenticated user.

  Args:
    request - HTTP request with character ID in path params

  Returns:
    HTTP 200 on success, 400 for problems, 401 if not owned

  Throws:
    ExceptionInfo on invalid ID or database failure"
  [{:keys [db conn identity] {:keys [id]} :path-params}]
  (let [parsed-id (errors/with-validation :invalid-character-id
                    {:id id}
                    "Invalid character ID format"
                    (Long/parseLong id))
        username (:user identity)
        character (d/pull db '[*] parsed-id)
        values (::se/values character)
        dm-of (or (:orcpub.character/dm character)
                  (:orcpub.character/dm values))
        problems [] #_(dnd-e5-char-type-problems character)]
    ;; Pueden borrar: el owner, el DM de la ficha, o cualquier usuario con
    ;; rol DM (control total). Un Jugador no puede borrar fichas de otros.
    (if (or (owns-entity? db username parsed-id)
            (dm-role? db username)
            (= username dm-of))
      (if (empty? problems)
        (errors/with-db-error-handling :character-deletion-failed
          {:character-id parsed-id}
          "Unable to delete character. Please try again or contact support."
          @(d/transact conn [[:db/retractEntity parsed-id]])
          {:status 200})
        {:status 400 :body problems})
      {:status 403 :body {:error "No tienes permiso para borrar esta ficha"}})))

(defn get-character-for-id [db id]
  (let [{:keys [::se/owner] :as character} (d/pull db '[*] id)
        problems [] #_(dnd-e5-char-type-problems character)]
    (if (or (not owner) (seq problems))
      {:status 400 :body problems}
      {:status 200 :body (ensure-entity-id character)})))

(defn character-summary-for-id [db id]
  ;; Fixed: bare destructuring outside let silently returned nil
  (let [{:keys [::se/summary]} (d/pull db '[::se/summary {::se/values [::char5e/description ::char5e/image-url]}] id)]
    summary))

(defn get-character
  "Retrieves a character by ID. Auth required (check-auth): only the owner, the
  assigned :player, the :dm of the ficha, or a user with role DM may read it
  (403 otherwise, 404 when it does not exist).

  Args:
    request - HTTP request with character ID in path params

  Returns:
    HTTP response with character data

  Throws:
    ExceptionInfo on invalid ID format"
  [{:keys [db identity] {:keys [:id]} :path-params}]
  (let [parsed-id (errors/with-validation :invalid-character-id
                    {:id id}
                    "Invalid character ID format"
                    (Long/parseLong id))
        username (:user identity)
        character (d/pull db '[*] parsed-id)]
    (cond
      (nil? character)
      {:status 404 :body {:error "Ficha no encontrada"}}

      (or (dm-role? db username) (character-access? db username parsed-id))
      (get-character-for-id db parsed-id)

      :else
      {:status 403 :body {:error "No tienes permiso para ver esta ficha"}})))

(defn report-character-problem
  "User-initiated report that a character failed to load. Auth required. Emails
   the client-supplied diagnostic (char-id, reader error, raw undecodable data)
   to the configured support address, cc'ing the reporting user. Rate-limited
   and gated on email config inside email/send-character-report; returns its
   {:sent? .. :reason ..} so the client can fall back to the copyable report."
  [{:keys [db transit-params identity]}]
  (let [username   (:user identity)
        user       (find-user-by-username-or-email db username)
        user-email (:orcpub.user/email user)
        {:keys [char-id error raw]} transit-params]
    {:status 200
     :body   (email/send-character-report
              {:char-id char-id :user-email user-email :error error :raw raw})}))

(defn get-user [{:keys [db identity]}]
  (let [username (:user identity)
        user (find-user-by-username-or-email db username)]
    {:status 200 :body (user-body db user)}))

(defn list-users
  "GET /api/users — protected by check-auth + require-role-dm. Returns the
  registered users ({:username :role}) so a DM can pick which player a
  character ficha is assigned to."
  [{:keys [db] :as request}]
  (let [users (d/q '[:find [(pull ?e [:orcpub.user/username :orcpub.user/role]) ...]
                     :where [?e :orcpub.user/username _]]
                   db)]
    {:status 200
     :body (mapv (fn [{:keys [:orcpub.user/username :orcpub.user/role]}]
                   {:username username
                    :role (or role "Jugador")})
                 users)}))

(defn list-dm-users
  "GET /api/dms — protected by check-auth (CUALQUIER usuario autenticado,
  también Jugadores). Returns [{:username :role}] solo de los usuarios con rol
  DM/Admin, para que un Jugador pueda elegir DM en el selector de la ficha
  (la lista completa de usuarios sigue siendo solo para DMs)."
  [{:keys [db]}]
  (let [users (d/q '[:find [(pull ?e [:orcpub.user/username :orcpub.user/role]) ...]
                     :where [?e :orcpub.user/username _]]
                   db)]
    {:status 200
     :body (mapv (fn [{:keys [:orcpub.user/username :orcpub.user/role]}]
                   {:username username
                    :role (or role "DM")})
                 (filter (fn [{:keys [:orcpub.user/role]}]
                           (contains? #{"DM" "Admin"} (or role "Jugador")))
                         users))}))

(def valid-roles
  "Roles assignable through PUT /api/users/:username/role."
  #{"DM" "Jugador"})

(defn dm-count
  "Number of users currently holding the \"DM\" role."
  [db]
  (ffirst (d/q '[:find (count ?e)
                 :where [?e :orcpub.user/role "DM"]]
               db)))

(defn set-user-role
  "PUT /api/users/:username/role — protected by check-auth + require-role-dm.

   Body: {\"role\": \"DM\"} or {\"role\": \"Jugador\"}.\n
   - 400 if the role is not in `valid-roles`
   - 404 if the target user does not exist
   - 400 if a DM would be demoted to \"Jugador\" while being the last DM
   - 200 {:username ... :role ...} after transacting :orcpub.user/role"
  [{:keys [db conn json-params path-params]}]
  (let [username (:username path-params)
        role (:role json-params)]
    (cond
      (not (contains? valid-roles role))
      {:status 400
       :body {:error "Rol inválido: usa \"DM\" o \"Jugador\"."}}

      :else
      ;; user-id-for-username es case-insensitive: resuelve la entidad
      ;; canonica aunque el path venga con otra capitalizacion.
      (if-let [user-id (user-id-for-username db username)]
        (let [user-entity (d/entity db user-id)
              canonical-username (:orcpub.user/username user-entity)
              current-role (:orcpub.user/role user-entity)]
          (if (and (= "DM" current-role)
                   (not= "DM" role)
                   (<= (dm-count db) 1))
            {:status 400
             :body {:error "No puedes quitar el rol al único DM"}}
            (do
              @(d/transact conn [{:db/id user-id
                                  :orcpub.user/role role}])
              ;; Se responde con el username CANONICO almacenado en BD.
              {:status 200
               :body {:username canonical-username
                      :role role}})))
        {:status 404
         :body {:error (str "Usuario no encontrado: " username)}}))))

(defn delete-user
  "Deletes the authenticated user's account.

  Args:
    request - HTTP request with authenticated user identity

  Returns:
    HTTP 200 on success

  Throws:
    ExceptionInfo on database failure"
  [{:keys [db conn identity]}]
  (let [username (:user identity)
        user (d/q '[:find ?u .
                    :in $ ?username
                    :where [?u :orcpub.user/username ?stored]
                           [(clojure.string/lower-case ?stored) ?username]]
                  db
                  (normalize-username username))]
    (errors/with-db-error-handling :user-deletion-failed
      {:username username}
      "Unable to delete user account. Please try again or contact support."
      @(d/transact conn [[:db/retractEntity user]])
      {:status 200})))

(def min-password-length
  "Minimum length accepted for a new password (change-password endpoint)."
  6)

(defn change-password
  "POST /api/account/change-password — protected by check-auth (any
   authenticated user changes their OWN password).

   Body (JSON via :json-params or Transit via :transit-params):
     {:current-password \"...\" :new-password \"...\"}

   - 404 if the authenticated user no longer exists in Datomic
   - 401 {:error :wrong-current-password} if the current password does not
     match :orcpub.user/password (buddy.hashers/check, 100% case-sensitive,
     same trim as login)
   - 400 {:error :password-too-short} if the new password is blank or shorter
     than `min-password-length`
   - 200 {:ok true :username <canonical>} after transacting the new hash"
  [{:keys [db conn identity json-params transit-params] :as request}]
  (let [params (or transit-params json-params)
        current-password (:current-password params)
        new-password (:new-password params)
        username (:user identity)
        user (find-user-by-username db username)]
    (cond
      (nil? user)
      {:status 404
       :body {:error :user-not-found
              :message "User not found"}}

      (or (s/blank? current-password)
          (not (try (hashers/check (s/trim current-password)
                                   (:orcpub.user/password user))
                    (catch Exception _ false))))
      {:status 401
       :body {:error :wrong-current-password
              :message "La contraseña actual no es correcta / Current password is incorrect"}}

      (or (s/blank? new-password)
          (< (count (s/trim new-password)) min-password-length))
      {:status 400
       :body {:error :password-too-short
              :message (str "La nueva contraseña debe tener al menos "
                            min-password-length
                            " caracteres / New password must be at least "
                            min-password-length " characters long")}}

      :else
      (do
        @(d/transact conn [{:db/id (:db/id user)
                            :orcpub.user/password (hashers/encrypt (s/trim new-password))}])
        {:status 200
         :body {:ok true
                :username (:orcpub.user/username user)}}))))

(defn rate-limit-remaining-secs
  "Seconds until the user can act again. In the 0–1 min zone (email in transit)
   returns time until the 1-min resend window opens. In the 1–5 min zone (for a
   different email) returns time until the 5-min cooldown expires."
  [verification-sent new-email pending-email]
  (when verification-sent
    (let [elapsed-ms (- (System/currentTimeMillis) (.getTime ^java.util.Date verification-sent))
          ;; If same email, they're waiting for the 1-min resend window to open.
          ;; If different email, they're waiting for the full 5-min cooldown.
          target-ms (if (= new-email pending-email)
                      (* 1 60 1000)
                      (* 5 60 1000))
          remaining-ms (- target-ms elapsed-ms)]
      (when (pos? remaining-ms)
        (int (Math/ceil (/ remaining-ms 1000.0)))))))

(defn email-change-rate-limited? [verification-sent pending-email new-email]
  ;; Only rate-limit if the last key was generated for a pending email change
  ;; (not for initial registration verification).
  ;; Three zones from verification-sent:
  ;;   0–1 min  → too soon, email is in transit (always blocked)
  ;;   1–5 min  → free resend allowed for same email, otherwise blocked
  ;;   5+ min   → open for any request
  (and pending-email
       verification-sent
       (let [elapsed-ms (- (System/currentTimeMillis) (.getTime ^java.util.Date verification-sent))
             same-email? (= new-email pending-email)]
         (cond
           (>= elapsed-ms (* 5 60 1000)) false          ;; past cooldown
           (< elapsed-ms (* 1 60 1000))  true           ;; too soon
           :else                          (not same-email?)))) ;; 1-5 min: resend ok, new email blocked
  )

(defn request-email-change [{:keys [transit-params db conn identity] :as request}]
  (try
    ;; Client sends {:new-email "..."} (confirm-email is validated client-side only)
    (let [new-email (s/lower-case (s/trim (str (:new-email transit-params))))
          username (:user identity)]
      (if (nil? username)
        {:status 400 :body {:error :user-not-found}}
        (let [{:keys [:db/id
                      :orcpub.user/email
                      :orcpub.user/pending-email
                      :orcpub.user/verification-sent] :as user} (find-user-by-username db username)]
          (cond
            (nil? id)
            {:status 400 :body {:error :user-not-found}}

            (registration/bad-email? new-email)
            {:status 400 :body {:error :invalid-email}}

            (= new-email (some-> email s/lower-case))
            {:status 400 :body {:error :same-as-current}}

            (email-change-rate-limited? verification-sent pending-email new-email)
            {:status 429 :body {:error :too-many-requests
                                :retry-after-secs (rate-limit-remaining-secs verification-sent new-email pending-email)}}

            ;; Check no other account already owns this email
            (seq (d/q email-query db new-email))
            {:status 400 :body {:error :email-taken}}

            ;; Free resend: same email, 1–5 min after original send. Re-send with
            ;; existing key and don't update verification-sent (no rolling window).
            (and (= new-email pending-email)
                 verification-sent
                 (let [elapsed (- (System/currentTimeMillis) (.getTime ^java.util.Date verification-sent))]
                   (and (>= elapsed (* 1 60 1000))
                        (< elapsed (* 5 60 1000)))))
            (try
              (send-email-change-verification request
                                              {:email new-email :username username}
                                              (:orcpub.user/verification-key user))
              {:status 200 :body {:pending-email new-email}}
              (catch Throwable e
                (prn "Email resend failed:" (.getMessage e))
                {:status 500 :body {:error :email-send-failed}}))

            :else
            (let [verification-key (str (java.util.UUID/randomUUID))
                  now (java.util.Date.)]
              @(d/transact conn [{:db/id id
                                  :orcpub.user/pending-email new-email
                                  :orcpub.user/verification-key verification-key
                                  :orcpub.user/verification-sent now}])
              ;; Roll back pending-email if verification email fails to send
              (try
                (send-email-change-verification request
                                                {:email new-email :username username}
                                                verification-key)
                {:status 200 :body {:pending-email new-email}}
                (catch Throwable e
                  (errors/log-error "ERROR:" (str "Email send failed, rolling back pending state: " (.getMessage e)))
                  ;; Full rollback: retract all attributes set by the failed attempt
                  @(d/transact conn [[:db/retract id :orcpub.user/pending-email new-email]
                                     [:db/retract id :orcpub.user/verification-key verification-key]
                                     [:db/retract id :orcpub.user/verification-sent now]])
                  {:status 500 :body {:error :email-send-failed}})))))))
    (catch Throwable e (prn e) (throw e))))

(defn character-summary-description [{:keys [::char5e/race-name ::char5e/subrace-name ::char5e/classes]}]
  (str race-name
       " "
       (when subrace-name (str "(" subrace-name ") "))
       " "
       (when (seq classes)
         (s/join
          " / "
          (map
           (fn [{:keys [::char5e/class-name
                        ::char5e/subclass-name
                        ::char5e/level]}]
             (str class-name " (" level ")"))
           classes)))))

(def index-page-paths
  [[route-map/dnd-e5-char-list-page-route]
   [route-map/dnd-e5-char-parties-page-route]
   [route-map/dnd-e5-monster-list-page-route]
   [route-map/dnd-e5-monster-page-route :key ":key"]
   [route-map/dnd-e5-spell-list-page-route]
   [route-map/dnd-e5-spell-page-route :key ":key"]
   [route-map/dnd-e5-spell-builder-page-route]
   [route-map/dnd-e5-monster-builder-page-route]
   [route-map/dnd-e5-selection-builder-page-route]
   [route-map/dnd-e5-background-builder-page-route]
   [route-map/dnd-e5-encounter-builder-page-route]
   [route-map/dnd-e5-combat-tracker-page-route]
   [route-map/dnd-e5-race-builder-page-route]
   [route-map/dnd-e5-subrace-builder-page-route]
   [route-map/dnd-e5-subclass-builder-page-route]
   [route-map/dnd-e5-class-builder-page-route]
   [route-map/dnd-e5-language-builder-page-route]
   [route-map/dnd-e5-invocation-builder-page-route]
   [route-map/dnd-e5-boon-builder-page-route]
   [route-map/dnd-e5-feat-builder-page-route]
   [route-map/dnd-e5-item-list-page-route]
   [route-map/dnd-e5-item-page-route :key ":key"]
   [route-map/dnd-e5-item-builder-page-route]
   [route-map/dnd-e5-char-builder-route]
   [route-map/dnd-e5-newb-char-builder-route]
   [route-map/dnd-e5-my-content-route]
   [route-map/send-password-reset-page-route]
   [route-map/my-account-page-route]
   [route-map/register-page-route]
   [route-map/login-page-route]
   [route-map/verify-sent-route]
   [route-map/password-reset-sent-route]
   [route-map/password-reset-expired-route]
   [route-map/password-reset-used-route]
   [route-map/verify-failed-route]
   [route-map/verify-success-route]
   [route-map/unsubscribe-success-route]
   [route-map/dnd-e5-orcacle-page-route]
   [route-map/campaigns-page-route]])

(defn character-page [{:keys [db conn identity headers scheme uri] {:keys [id]} :path-params :as request}]
  (let [host (headers "host")
        {:keys [::se/summary
                ::se/values] :as summary-obj} (character-summary-for-id db id)
        {:keys [::char5e/character-name]} summary
        {:keys [::char5e/description
                ::char5e/image-url]} values]
    (index-page-response request
                         {:title character-name
                          :description (str (character-summary-description summary)
                                            ". "
                                            description)
                          :image-url image-url}
                         {"X-Frame-Options" "ALLOW-FROM https://www.worldanvil.com/"})))

(def header-style
  {:style "color:#2c3445"})

(defn terms-page [body-fn]
  {:status 200
   :headers {"Content-Type" "text/html"}
   :body (body-fn)})

(defn privacy-policy-page [req]
  (terms-page privacy/privacy-policy))

(defn terms-of-use-page [req]
  (terms-page privacy/terms-of-use))

(defn community-guidelines-page [_]
  (terms-page privacy/community-guidelines))

(defn cookie-policy-page [_]
  (terms-page privacy/cookie-policy))

(defn health-check [_]
  {:status 200 :body "OK"})

(def campaign-pull-pattern
  "Attributes returned for a campaign in API responses."
  [:db/id
   :orcpub.campaign/id
   :orcpub.campaign/name
   :orcpub.campaign/description
   :orcpub.campaign/dm
   :orcpub.campaign/players
   :orcpub.campaign/created])

(defn campaign->json
  "Serialize a pulled campaign entity to a JSON-friendly map."
  [campaign]
  {:id (str (:orcpub.campaign/id campaign))
   :name (:orcpub.campaign/name campaign)
   :description (:orcpub.campaign/description campaign)
   :dm (:orcpub.campaign/dm campaign)
   :players (vec (sort (:orcpub.campaign/players campaign)))
   :created (some-> (:orcpub.campaign/created campaign) str)})

(def campaign-by-uuid-query
  '[:find (pull ?e pattern) .
    :in $ ?cid pattern
    :where [?e :orcpub.campaign/id ?cid]])

(defn find-campaign-by-uuid
  "Returns the pulled campaign for UUID `cid`, or nil if none exists."
  [db cid]
  (d/q campaign-by-uuid-query db cid campaign-pull-pattern))

(defn create-campaign
  "POST /api/campaigns — protected by check-auth + require-role-dm.
   Persists a real campaign in Datomic, owned by the authenticated DM
   (username from the JWT identity). Returns 201 with the created object,
   or 400 when :name is missing/blank."
  [{:keys [json-params conn identity] :as request}]
  (let [name (some-> (:name json-params) str s/trim)
        description (some-> (:description json-params) str)
        username (:user identity)]
    (if (s/blank? name)
      {:status 400
       :body {:error "El campo 'name' es obligatorio y no puede estar vacío"}}
      (let [id (java.util.UUID/randomUUID)
            now (java.util.Date.)
            tx-data {:orcpub.campaign/id id
                     :orcpub.campaign/name name
                     :orcpub.campaign/description (or description "")
                     :orcpub.campaign/dm username
                     :orcpub.campaign/created now}]
        @(d/transact conn [tx-data])
        {:status 201
         :body (campaign->json (merge tx-data {:db/id nil}))}))))

(def campaign-character-pull-pattern
  "Pull pattern for the fichas linked to a campaign (id, name, player, race,
  class, level + resumen de combate: PG y características). player/dm/campaign-id
  live in the ::se/values component."
  [:db/id
   :orcpub.entity.strict/owner
   {::se/summary [::char5e/character-name
                  ::char5e/race-name
                  {::char5e/classes [::char5e/class-name ::char5e/level
                                     ::char5e/subclass-name]}]}
   {::se/values [:orcpub.character/player
                 :orcpub.character/dm
                 :orcpub.character/campaign-id
                 ::char5e/current-hit-points
                 ::char5e/str
                 ::char5e/dex
                 ::char5e/con
                 ::char5e/int
                 ::char5e/wis
                 ::char5e/cha]}])

(defn campaign-characters
  "All character fichas linked to the campaign with UUID string `cid`,
  serialized as {:id :name :player :race :class :level :hit-points :abilities}.
  Every map always carries a non-nil :id (from :db/id) so the client can
  bidi/path-for it without throwing."
  [db cid]
  (let [chars (d/q '[:find [(pull ?c pattern) ...]
                     :in $ ?cid pattern
                     :where
                     [?c ::se/values ?v]
                     [?v :orcpub.character/campaign-id ?cid]]
                   db
                   cid
                   campaign-character-pull-pattern)]
    (mapv (fn [c]
            (let [summary (::se/summary c)
                  values (::se/values c)
                  classes (::char5e/classes summary)
                  levels (keep ::char5e/level classes)]
              {:id (:db/id c)
               :owner (:orcpub.entity.strict/owner c)
               :name (or (::char5e/character-name summary)
                         (get values ::char5e/character-name))
               :player (get values :orcpub.character/player)
               :dm (get values :orcpub.character/dm)
               :race (or (::char5e/race-name summary)
                         (get values ::char5e/race-name))
               :class (some->> classes (map ::char5e/class-name) seq (s/join " / "))
               :subclass (some->> classes (keep ::char5e/subclass-name) seq (s/join " / "))
               :level (when (seq levels) (apply + levels))
               :hit-points (get values ::char5e/current-hit-points)
               :abilities {:str (get values ::char5e/str)
                           :dex (get values ::char5e/dex)
                           :con (get values ::char5e/con)
                           :int (get values ::char5e/int)
                           :wis (get values ::char5e/wis)
                           :cha (get values ::char5e/cha)}}))
          chars)))

(defn- own-ficha?
  "true si la ficha pertenece al usuario: :player o :owner coincide con su
   username canonico (comparacion case-insensitive via normalize-username)."
  [canonical-username ch]
  (let [u (normalize-username canonical-username)]
    (and (seq u)
         (boolean (some #(= u (normalize-username %))
                        [(:player ch) (:owner ch)])))))

(defn visible-campaign-characters
  "Fichas de la campaña visibles para el usuario autenticado (PRIVACIDAD):
   - Rol DM/Admin: TODAS las fichas de la campaña (comportamiento del DM).
   - Jugador miembro de la campaña: SOLO sus fichas propias (:player/:owner
     == su username canonico, case-insensitive). Nunca se exponen en el JSON
     fichas de otros compañeros (GET /dnd/5e/characters/:id sigue en 403).
   - Usuario que no es miembro ni DM propietario: []."
  [db campaign user role identity-username]
  (let [cid (str (:orcpub.campaign/id campaign))
        canon (or (:orcpub.user/username user) identity-username)
        ncanon (normalize-username canon)
        member? (contains? (set (map normalize-username (:orcpub.campaign/players campaign)))
                           ncanon)
        owner-dm? (= (normalize-username (:orcpub.campaign/dm campaign)) ncanon)
        dm-role? (contains? #{"DM" "Admin"} role)]
    (cond
      (not (or (and dm-role? owner-dm?) member?)) []
      dm-role? (campaign-characters db cid)
      :else (filterv #(own-ficha? canon %) (campaign-characters db cid)))))

(defn list-campaigns
  "GET /api/campaigns — protected by check-auth.
   Returns 200 with the JSON list of all campaigns in Datomic. Cada campaña
   incluye :characters con SOLO las fichas visibles para el usuario (ver
   visible-campaign-characters)."
  [{:keys [db identity] :as request}]
  (let [username (:user identity)
        user (find-user-by-username db username)
        role (or (:orcpub.user/role user) (get-in identity [:identity :role]))
        campaigns (d/q '[:find [(pull ?e pattern) ...]
                         :in $ pattern
                         :where [?e :orcpub.campaign/id _]]
                       db
                       campaign-pull-pattern)]
    {:status 200
     :body (mapv (fn [campaign]
                   (assoc (campaign->json campaign)
                          :characters (visible-campaign-characters
                                       db campaign user role username)))
                 campaigns)}))

(defn get-campaign
  "GET /api/campaigns/:id — protected by check-auth.
   Devuelve la campaña con :characters filtradas por privacidad: DM (rol)
   ve todas; Jugador miembro solo las suyas; no miembro ve [].
   404 si la campaña no existe."
  [{:keys [db identity] {:keys [id]} :path-params}]
  (let [uuid (try (java.util.UUID/fromString (str id))
                  (catch Exception _ nil))
        campaign (when uuid (find-campaign-by-uuid db uuid))
        username (:user identity)
        user (find-user-by-username db username)
        role (or (:orcpub.user/role user) (get-in identity [:identity :role]))]
    (if (nil? campaign)
      {:status 404
       :body {:error "Campaña no encontrada"}}
      {:status 200
       :body (assoc (campaign->json campaign)
                    :characters (visible-campaign-characters
                                 db campaign user role username))})))

(defn delete-campaign
  "DELETE /api/campaigns/:id — protected by check-auth + require-role-dm.
   :id is the campaign UUID (string). 404 if it does not exist, 403 if it
   belongs to another DM, otherwise retracts the entity (:db/retractEntity)
   and returns 200."
  [{:keys [db conn identity] {:keys [id]} :path-params :as request}]
  (let [uuid (try (java.util.UUID/fromString (str id))
                  (catch Exception _ nil))
        campaign (when uuid (find-campaign-by-uuid db uuid))
        username (:user identity)]
    (cond
      (nil? campaign)
      {:status 404
       :body {:error "Campaña no encontrada"}}

      (not= (:orcpub.campaign/dm campaign) username)
      {:status 403
       :body {:error "No eres el DM propietario de esta campaña"}}

      :else
      (do @(d/transact conn [[:db/retractEntity (:db/id campaign)]])
          {:status 200
           :body {:message "Campaña eliminada"
                  :id (str (:orcpub.campaign/id campaign))}}))))

(defn- campaign-request-context
  "Shared lookup for the /api/campaigns/:id/... endpoints: parses the :id
   path param as a UUID and pulls the campaign. Returns [campaign uuid]."
  [{:keys [db] {:keys [id]} :path-params}]
  (let [uuid (try (java.util.UUID/fromString (str id))
                  (catch Exception _ nil))]
    [(when uuid (find-campaign-by-uuid db uuid)) uuid]))

(defn add-campaign-player
  "POST /api/campaigns/:id/players — protected by check-auth + require-role-dm.
   Body: {\"username\": \"...\"}. 404 if the campaign does not exist, 403 if the
   authenticated user is not the DM owner of the campaign, 400 if :username is
   blank, 404 if no user with that username exists in Datomic (username-query).
   Otherwise adds the username to :orcpub.campaign/players and returns 200
   with the updated campaign."
  [{:keys [db conn identity json-params] :as request}]
  (let [[campaign uuid] (campaign-request-context request)
        username (:user identity)
        player (some-> (:username json-params) str s/trim)
        ;; Lookup case-insensitive: resuelve la entidad canonica del jugador.
        player-eid (when-not (s/blank? player)
                     (ffirst (d/q username-query db (normalize-username player))))
        player-canon (when player-eid
                       (:orcpub.user/username (d/entity db player-eid)))]
    (cond
      (nil? campaign)
      {:status 404
       :body {:error "Campaña no encontrada"}}

      (not= (:orcpub.campaign/dm campaign) username)
      {:status 403
       :body {:error "No eres el DM propietario de esta campaña"}}

      (s/blank? player)
      {:status 400
       :body {:error "El campo 'username' es obligatorio y no puede estar vacío"}}

      (nil? player-eid)
      {:status 404
       :body {:error "Usuario no encontrado"}}

      :else
      ;; Se guarda SIEMPRE el username canonico almacenado en BD.
      (do @(d/transact conn [[:db/add (:db/id campaign) :orcpub.campaign/players player-canon]])
          {:status 200
           :body (campaign->json (find-campaign-by-uuid (d/db conn) uuid))}))))

(defn remove-campaign-player
  "DELETE /api/campaigns/:id/players/:username — protected by check-auth +
   require-role-dm. 404 if the campaign does not exist, 403 if the
   authenticated user is not the DM owner of the campaign. Otherwise retracts
   [:db/retract entity-id :orcpub.campaign/players username] and returns 200
   with the updated campaign."
  [{:keys [conn identity] :as request}]
  (let [[campaign uuid] (campaign-request-context request)
        caller (:user identity)
        player (str (get-in request [:path-params :username]))]
    (cond
      (nil? campaign)
      {:status 404
       :body {:error "Campaña no encontrada"}}

      (not= (:orcpub.campaign/dm campaign) caller)
      {:status 403
       :body {:error "No eres el DM propietario de esta campaña"}}

      :else
      (do @(d/transact conn [[:db/retract (:db/id campaign) :orcpub.campaign/players player]])
          {:status 200
           :body (campaign->json (find-campaign-by-uuid (d/db conn) uuid))}))))

(defn- character-values-eid
  "Entity id of the ::se/values component of character `char-id` (nil if none)."
  [db char-id]
  (d/q '[:find ?v . :in $ ?c :where [?c :orcpub.entity.strict/values ?v]] db char-id))

(defn- campaign-character-context
  "Shared lookup for /api/campaigns/:id/characters/:character-id: parses both
  path params. Returns [campaign uuid char-id]."
  [{:keys [db] {:keys [id character-id]} :path-params}]
  (let [uuid (try (java.util.UUID/fromString (str id)) (catch Exception _ nil))
        cid (try (Long/parseLong (str character-id)) (catch Exception _ nil))]
    [(when uuid (find-campaign-by-uuid db uuid)) uuid cid]))

(defn link-campaign-character
  "PUT /api/campaigns/:id/characters/:character-id — check-auth + require-role-dm.
  Body (JSON): {\"player\": \"<username>\"} (optional; must exist). Links the
  character to the campaign by setting :orcpub.character/campaign-id in its
  ::se/values component, plus :orcpub.character/dm (the caller) and
  :orcpub.character/player. 404 campaign/character not found, 403 when the
  caller is not the DM owner of the campaign or the ficha is not accessible
  to him, 400 invalid player. Returns 200 with the campaign's refreshed
  fichas list."
  [{:keys [db conn identity json-params] :as request}]
  (let [[campaign uuid char-id] (campaign-character-context request)
        caller (:user identity)
        player (some-> (:player json-params) str s/trim)
        ;; Lookup case-insensitive: resuelve la entidad canonica del jugador.
        player-eid (when-not (s/blank? player)
                     (ffirst (d/q username-query db (normalize-username player))))
        player-canon (when player-eid
                       (:orcpub.user/username (d/entity db player-eid)))]
    (cond
      (nil? campaign)
      {:status 404 :body {:error "Campaña no encontrada"}}

      (nil? char-id)
      {:status 400 :body {:error "ID de ficha inválido"}}

      (not= (:orcpub.campaign/dm campaign) caller)
      {:status 403 :body {:error "No eres el DM propietario de esta campaña"}}

      (not (d/q '[:find ?c . :in $ ?c :where [?c :orcpub.entity.strict/type :character]] db char-id))
      {:status 404 :body {:error "Ficha no encontrada"}}

      (not (character-access? db caller char-id))
      {:status 403 :body {:error "No tienes acceso a esta ficha"}}

      (and (not (s/blank? player)) (nil? player-eid))
      {:status 400 :body {:error (str "Jugador no encontrado: " player)}}

      :else
      (let [_ (when-not (character-values-eid db char-id)
                @(d/transact conn [{:db/id char-id
                                    :orcpub.entity.strict/values {}}]))
            values-eid (character-values-eid (d/db conn) char-id)
            tx (cond-> [[:db/add values-eid :orcpub.character/campaign-id (str uuid)]
                        [:db/add values-eid :orcpub.character/dm caller]]
                       (not (s/blank? player)) (conj [:db/add values-eid :orcpub.character/player player-canon]))]
        @(d/transact conn tx)
        {:status 200
         :body {:campaign-id (str uuid)
                :character-id char-id
                :characters (campaign-characters (d/db conn) (str uuid))}}))))

(defn unlink-campaign-character
  "DELETE /api/campaigns/:id/characters/:character-id — check-auth +
  require-role-dm. Unlinks the ficha from the campaign (retracts
  :orcpub.character/campaign-id from its ::se/values). Same 404/403 rules
  as link-campaign-character. Returns 200 with the refreshed fichas list."
  [{:keys [db conn identity] :as request}]
  (let [[campaign uuid char-id] (campaign-character-context request)
        caller (:user identity)]
    (cond
      (nil? campaign)
      {:status 404 :body {:error "Campaña no encontrada"}}

      (nil? char-id)
      {:status 400 :body {:error "ID de ficha inválido"}}

      (not= (:orcpub.campaign/dm campaign) caller)
      {:status 403 :body {:error "No eres el DM propietario de esta campaña"}}

      (not (character-access? db caller char-id))
      {:status 403 :body {:error "No tienes acceso a esta ficha"}}

      :else
      (do (when-let [values-eid (character-values-eid db char-id)]
            @(d/transact conn [[:db/retract values-eid :orcpub.character/campaign-id (str uuid)]]))
          {:status 200
           :body {:campaign-id (str uuid)
                  :character-id char-id
                  :characters (campaign-characters (d/db conn) (str uuid))}}))))


;; ─── Global Homebrew (.orcbrew) content — server-wide, persisted in Datomic ───
;;
;; GET  /api/homebrew — check-auth (DM + Jugador). Returns the whole shared
;;   homebrew library. Content negotiation: when the request Accept header
;;   includes "application/edn" the raw stored EDN string is returned with
;;   Content-Type application/edn (used by the ClojureScript frontend so
;;   keywords survive the round trip); otherwise a JSON object is returned
;;   ({} when nothing has been stored yet).
;;
;; PUT  /api/homebrew — check-auth + require-role-dm (403 for Jugador).
;;   Body may be Transit (application/transit+json, used by the frontend) or
;;   JSON (application/json, used by API clients/tests). The parsed map
;;   replaces the stored library and is persisted as an EDN string under
;;   :orcpub.homebrew/key "global-content". Returns 200 with the freshly
;;   stored content (same negotiation as GET).

(defn- pr-str-full
  "pr-str with *print-length*/*print-level* unbound. The stored homebrew EDN
   must be COMPLETE: this runtime has *print-length* bound to 50, so a plain
   pr-str would silently elide any map with more than 50 entries as '...',
   storing corrupt EDN that later reads back as {}."
  [x]
  (binding [*print-length* nil *print-level* nil]
    (pr-str x)))

(defn- homebrew-accept-transit?
  "True when the request Accept header asks for transit."
  [request]
  (s/includes? (str (get-in request [:headers "accept"])) "transit"))

(def ^:private homebrew-marker-keys
  "Keys left behind in global-content when a client stored an http-safe
  decode-error marker instead of real plugins. Stripped on read and write,
  in both keyword and string form (JSON bodies arrive as string keys)."
  #{:decode-error :error :raw
    "decode-error" "error" "raw"
    :orcpub.dnd.e5.http-safe/decode-error
    :orcpub.dnd.e5.http-safe/error
    :orcpub.dnd.e5.http-safe/raw
    "orcpub.dnd.e5.http-safe/decode-error"
    "orcpub.dnd.e5.http-safe/error"
    "orcpub.dnd.e5.http-safe/raw"})

(defn clean-homebrew-data
  "Recursively remove decode-error marker keys from stored homebrew data."
  [x]
  (cond
    (map? x) (into {}
                   (comp
                    (remove (fn [[k _]] (contains? homebrew-marker-keys k)))
                    (map (fn [[k v]] [k (clean-homebrew-data v)])))
                   x)
    (sequential? x) (mapv clean-homebrew-data x)
    (set? x) (into #{} (map clean-homebrew-data) x)
    :else x))

(defn- parse-homebrew-data
  "Parse the stored EDN string into a data structure ({} when empty/unreadable)."
  [data]
  (if (and data (not (s/blank? data)))
    (try (let [v (edn/read-string data)]
           (if (map? v) v {}))
         (catch Exception e
           (println "WARNING: unreadable homebrew data in DB:" (.getMessage e))
           {}))
    {}))

(defn- transit-json-response
  "Serialize `data` as application/transit+json (keywords survive the round
  trip, exactly like the rest of the API consumed with :transit-params)."
  [data]
  (let [out (java.io.ByteArrayOutputStream.)
        writer (transit/writer out :json)]
    (transit/write writer data)
    {:status 200
     :headers {"Content-Type" "application/transit+json"}
     :body (.toString out "UTF-8")}))

(defn- staff-role?
  "True when the JWT identity carries role \"DM\" or \"Admin\" — the roles
   allowed to publish shared homebrew content server-wide."
  [identity]
  (contains? #{"DM" "Admin"} (:role identity)))

(defn get-homebrew
  "GET /api/homebrew — protected by check-auth. Returns the homebrew library
   VISIBLE to the caller, as an ordered deep merge (merge-with merge):
     1. global-content (all-content + ficheros homebrew/) — base
     2. shared-custom (paquete \"Custom\" + overrides compartidos de paquetes
        publicados por DM/Admin) — gana sobre global-content al coincidir
        nombre de paquete o :key, y sobrevive a la recarga de homebrew/
     3. user:<username> (override PERSONAL y privado del usuario) — gana sobre
        todo lo anterior solo para ese usuario.
   global-content nunca se corrompe. application/transit+json when the Accept
   header includes \"transit\", JSON otherwise (never raw EDN, which the HTTP
   client cannot decode). Contaminated global-content (decode-error markers)
   is cleaned and re-persisted automatically on read."
  [{:keys [db conn identity] :as request}]
  (let [username (:user identity)
        entry (schema/find-global-homebrew db)
        shared-entry (schema/find-homebrew-by-key db schema/shared-homebrew-key)
        user-entry (schema/find-homebrew-by-key db (schema/user-homebrew-key username))
        parsed-raw (parse-homebrew-data (:orcpub.homebrew/data entry))
        shared-raw (parse-homebrew-data (:orcpub.homebrew/data shared-entry))
        user-raw (parse-homebrew-data (:orcpub.homebrew/data user-entry))
        lookup (common/global-key-lookup parsed-raw)
        ;; Normalize string :key VALUES to keywords (left behind in Datomic by
        ;; JSON PUTs / old tests) so every store and every Transit response is
        ;; consistent with the SRD keyword keys.
        ;; normalize-homebrew-set-fields: known SET fields (a feat's
        ;; :ability-increases) left as JSON string arrays in old stores are
        ;; coerced to keyword sets, so clients never disj a PersistentVector.
        parsed (common/normalize-homebrew-set-fields (common/normalize-homebrew-key-values lookup parsed-raw))
        shared-parsed (common/normalize-homebrew-set-fields (common/normalize-homebrew-key-values lookup shared-raw))
        user-parsed (common/normalize-homebrew-set-fields (common/normalize-homebrew-key-values lookup user-raw))
        merged (merge-with merge parsed shared-parsed user-parsed)
        cleaned (clean-homebrew-data merged)]
    ;; One-time self-healing migration: persist each store back to Datomic when
    ;; its normalized/cleaned form actually changed (string :key -> keyword,
    ;; decode-error markers removed).
    (when conn
      (doseq [[e before after] [[entry parsed-raw parsed]
                                [shared-entry shared-raw shared-parsed]
                                [user-entry user-raw user-parsed]]]
        (when (and e (not= (clean-homebrew-data after) (clean-homebrew-data before)))
          (try
            @(d/transact conn [{:db/id (:db/id e)
                                :orcpub.homebrew/data (pr-str-full (clean-homebrew-data after))
                                :orcpub.homebrew/updated-at (java.util.Date.)}])
            (println "Normalized homebrew store" (pr-str (:orcpub.homebrew/key e))
                     "(cleaned markers / string :key values -> keywords)")
            (catch Exception ex
              (println "WARNING: could not persist normalized homebrew data:" (.getMessage ex)))))))
    (if (homebrew-accept-transit? request)
      (transit-json-response cleaned)
      {:status 200
       :body cleaned})))

(defn- json-key->str
  "The JSON body parser coerces keys to keywords; recover the original JSON
   string key (\"ns/name\" when the keyword has a namespace, else the name)."
  [k]
  (if (keyword? k)
    (if-let [ns (namespace k)]
      (str ns "/" (name k))
      (name k))
    k))

(defn- denormalize-json-keys
  "Recursively turn keyword map keys (from the JSON body parser) back into
   their original string form, so storing + reading the EDN round-trips the
   JSON payload exactly."
  [x]
  (cond
    (map? x) (into {} (map (fn [[k v]] [(json-key->str k) (denormalize-json-keys v)])) x)
    (sequential? x) (mapv denormalize-json-keys x)
    (set? x) (into #{} (map denormalize-json-keys) x)
    :else x))

(defn- canon-key [k] (if (keyword? k) (name k) (str k)))

(defn- canon
  "Canonical form for comparison: keyword keys/values -> name string, map keys
   -> strings, sets -> sorted vectors, recursive. Values that JSON cannot
   represent (sets, keywords, instants...) become comparable between the EDN
   library and a JSON body, so a JSON PUT of an unmodified package is
   recognized as equal to global-content."
  [x]
  (cond
    (map? x) (into {} (map (fn [[k v]] [(canon-key k) (canon v)])) x)
    (set? x) (vec (sort-by pr-str (map canon x)))
    (sequential? x) (mapv canon x)
    (keyword? x) (name x)
    :else x))

(defn- shared-overrides
  "Packages of `data` that differ from the `global` library: brand-new packages
   (e.g. \"Custom\") and updated versions of existing ones. Packages equal to
   global (compared in canonical form, so a JSON round-trip still matches) are
   dropped, so a later reload of homebrew/ (reload-dir) still reaches every
   user instead of being frozen by a full-library copy."
  [global data]
  (into {}
        (keep (fn [[k v]] (when (not= (canon v) (canon (get global k))) [k v])))
        data))

;; global-key-lookup / normalize-key-value / normalize-homebrew-key-values
;; viven en orcpub.common (cljc) para poder reutilizarlos también desde
;; orcpub.db.schema (sync-homebrew-dir!).

(defn- rekey-to-global
  "JSON bodies lose keyword namespaces on the wire (the JSON encoder emits
   `name`, so :orcpub.dnd.e5/spells arrives as \"spells\"). Re-attach the
   original keyword keys (looked up in global-content) so a JSON PUT diffs
   against global-content exactly like the Transit PUT the frontend sends."
  [lookup x]
  (cond
    (map? x) (into {}
                   (map (fn [[k v]]
                          (let [k2 (if (and (string? k) (contains? lookup k))
                                     (get lookup k)
                                     k)]
                            [k2 (rekey-to-global lookup v)])))
                   x)
    (sequential? x) (mapv #(rekey-to-global lookup %) x)
    :else x))

(defn put-homebrew
  "PUT /api/homebrew — protected by check-auth (cualquier usuario autenticado).
   Accepts a Transit or JSON map.

   - Rol DM/Admin: the content is published SERVER-WIDE. Only the packages
     that differ from global-content are stored under
     :orcpub.homebrew/key \"shared-custom\" in Datomic Pro (the \"Custom\"
     package plus shared overrides of existing packages), so every user —
     Jugadores included — sees it via GET /api/homebrew, and nothing is stored
     as private \"user:<dm>\".
   - Rol Jugador: the map is stored as the caller's PERSONAL homebrew library
     under :orcpub.homebrew/key \"user:<username>\" — an override/versión
     personalizada that never corrupts global-content nor shared-custom.

   GET /api/homebrew merges global + shared-custom + user, so
   creaciones/ediciones/borrados hechos desde la web sobreviven a F5, limpieza
   de localStorage y cambio de dispositivo. Returns 200 with the resulting
   merged library (same negotiation as GET), 400 if the body is not a map."
  [{:keys [db conn identity json-params transit-params] :as request}]
  (let [global (parse-homebrew-data (:orcpub.homebrew/data (schema/find-global-homebrew db)))
        lookup (common/global-key-lookup global)
        raw (or transit-params (some-> json-params denormalize-json-keys))
        ;; Los bodies JSON pierden el namespace de las keywords al serializar;
        ;; se re-colocan con las claves de global-content para que el diff
        ;; (y el almacenamiento) casen exactamente con la librería base.
        ;; normalize-homebrew-key-values convierte además los VALORES :key
        ;; string (ej. "chromatic-orb") a keyword (:chromatic-orb), usando la
        ;; keyword canónica de global-content cuando existe, para que en
        ;; Datomic (shared-custom / user:<username>) todas las :key sean
        ;; keywords consistentes con el SRD y global-content.
        data (clean-homebrew-data
              (common/normalize-homebrew-set-fields
               (common/normalize-homebrew-key-values
                lookup
                (if (and (map? raw) (nil? transit-params))
                  (rekey-to-global lookup raw)
                  raw))))
        username (:user identity)]
    (if-not (map? data)
      {:status 400
       :body {:error "Se esperaba un mapa (JSON o Transit) con el contenido homebrew"}}
      (if (staff-role? identity)
        ;; DM/Admin: publicar como override compartido en "shared-custom"
        (let [shared (shared-overrides global data)
              existing (schema/find-homebrew-by-key db schema/shared-homebrew-key)
              tx [(cond-> {:orcpub.homebrew/data (pr-str-full shared)
                           :orcpub.homebrew/updated-at (java.util.Date.)
                           :orcpub.homebrew/updated-by username
                           :orcpub.homebrew/owner schema/shared-homebrew-key
                           :orcpub.homebrew/key schema/shared-homebrew-key}
                    (some? existing) (assoc :db/id (:db/id existing)))]]
          @(d/transact conn tx)
          (get-homebrew {:db (d/db conn)
                         :conn conn
                         :identity identity
                         :headers (:headers request)}))
        ;; Jugador: override personal y privado en "user:<username>"
        (let [hb-key (schema/user-homebrew-key username)
              existing (schema/find-homebrew-by-key db hb-key)
              tx [(cond-> {:orcpub.homebrew/data (pr-str-full data)
                           :orcpub.homebrew/updated-at (java.util.Date.)
                           :orcpub.homebrew/updated-by username
                           :orcpub.homebrew/owner username
                           :orcpub.homebrew/key hb-key}
                    (some? existing) (assoc :db/id (:db/id existing)))]]
          @(d/transact conn tx)
          (get-homebrew {:db (d/db conn)
                         :conn conn
                         :identity identity
                         :headers (:headers request)}))))))

(defn reload-homebrew-dir
  "POST /api/homebrew/reload-dir — protected by check-auth + require-role-dm.
   Re-reads every *.orcbrew file from the homebrew/ folder (HOMEBREW_DIR env
   var overrides the path) and merges it (merge-with merge) into the stored
   global homebrew library in Datomic Pro — web-uploaded content (PUT
   /api/homebrew) is NEVER deleted. Returns 200 with
   {:ok true :dir ... :files n :sources m :changed? bool :homebrew <library>}
   (Transit when the Accept header includes \"transit\")."
  [{:keys [conn] :as request}]
  (let [result (schema/sync-homebrew-dir! conn)
        entry (schema/find-global-homebrew (d/db conn))
        cleaned (clean-homebrew-data (parse-homebrew-data (:orcpub.homebrew/data entry)))
        resp {:ok true
              :dir (:dir result)
              :files (:files result)
              :sources (:sources result)
              :changed? (:changed? result)
              :homebrew cleaned}]
    (if (homebrew-accept-transit? request)
      (transit-json-response resp)
      {:status 200
       :body resp})))

;; ─── Encuentros persistidos por usuario (Encounter Builder) ────────────────
;; GET    /dnd/5e/encounters        lista los encuentros del usuario (check-auth)
;; POST   /dnd/5e/encounters        crea (upsert por :key) un encuentro
;; PUT    /dnd/5e/encounters/:id    actualiza nombre/data del encuentro propio
;; DELETE /dnd/5e/encounters/:id    borra el encuentro propio
;; El body llega como :transit-params (application/transit+json) y las
;; respuestas son transit+json gracias a transit-response-interceptor
;; (rutas ^/dnd/5e), así que las keywords de la estructura del encuentro
;; sobreviven el round-trip. :data se guarda como EDN string y se devuelve
;; parseado para que el frontend reciba keywords nativas.

(defn- parse-encounter-data
  "Parsea el EDN almacenado en :orcpub.encounter/data (con :default para
   reader tags desconocidos). Devuelve nil si está vacío."
  [data]
  (if (and data (not (s/blank? data)))
    (try (edn/read-string {:default (fn [_tag v] v)} data)
         (catch Exception e
           (println "WARNING: unreadable encounter data:" (.getMessage e))
           nil))
    nil))

(defn- encounter-out [e]
  {:db/id (:db/id e)
   :key (:orcpub.encounter/key e)
   :name (:orcpub.encounter/name e)
   :updated-at (:orcpub.encounter/updated-at e)
   :data (parse-encounter-data (:orcpub.encounter/data e))})

(defn- encounter-key-str [k]
  (cond
    (keyword? k) (name k)
    (string? k) k
    :else (str k)))

(defn list-encounters
  "GET /dnd/5e/encounters — lista los encuentros del usuario autenticado."
  [{:keys [db identity]}]
  (let [username (:user identity)
        es (d/q '[:find [(pull ?e [*]) ...]
                  :in $ ?u
                  :where [?e :orcpub.encounter/owner ?u]]
                db username)]
    {:status 200
     :body (mapv encounter-out es)}))

(defn- find-encounter-by-key [db owner key-str]
  (d/q '[:find (pull ?e [*]) .
         :in $ ?u ?k
         :where
         [?e :orcpub.encounter/owner ?u]
         [?e :orcpub.encounter/key ?k]]
       db owner key-str))

(defn- encounter-owned-by? [db username id]
  (= username (d/q '[:find ?o . :in $ ?id :where [?id :orcpub.encounter/owner ?o]] db id)))

(defn- encounter-exists? [db id]
  ;; OJO: (d/pull db '[:db/id] id) NO vale para detectar borrado (:db/id nunca
  ;; se retracta); se comprueba via el atributo :owner.
  (some? (d/q '[:find ?o . :in $ ?id :where [?id :orcpub.encounter/owner ?o]] db id)))

(defn create-encounter
  "POST /dnd/5e/encounters — crea un encuentro del usuario (upsert por :key:
   si ya existe un encuentro con esa key para el owner, se actualiza).
   Body (:transit-params): {:key <kw|string> :name <string> :data <map>}.
   Devuelve 200 con la entidad creada/actualizada, 400 si falta :data o :key."
  [{:keys [db conn identity transit-params json-params] :as request}]
  (let [username (:user identity)
        {:keys [key name data]} (or transit-params json-params)
        key-str (some-> key encounter-key-str not-empty)]
    (cond
      (or (nil? key-str) (not (map? data)))
      {:status 400
       :body {:error "Se esperaba :transit-params con :key (no vacío) y :data (mapa)"}}
      :else
      (let [existing (find-encounter-by-key db username key-str)
            tx [(cond-> {:orcpub.encounter/owner username
                         :orcpub.encounter/key key-str
                         :orcpub.encounter/name (str (or name key-str))
                         :orcpub.encounter/data (pr-str-full data)
                         :orcpub.encounter/updated-at (java.util.Date.)}
                  (some? existing) (assoc :db/id (:db/id existing))
                  (nil? existing) (assoc :db/id "new-encounter"))]
            res @(d/transact conn tx)
            id (or (:db/id existing) (get-in res [:tempids "new-encounter"]))
            entity (d/pull (d/db conn) '[*] id)]
        {:status 200
         :body (encounter-out entity)}))))

(defn update-encounter
  "PUT /dnd/5e/encounters/:id — actualiza :name/:data (y opcionalmente :key)
   del encuentro propio. 404 si no existe, 401 si es de otro usuario."
  [{:keys [db conn identity transit-params json-params] :as request}]
  (let [username (:user identity)
        id (get-in request [:path-params :id])]
    (cond
      (not (encounter-exists? db id))
      {:status 404 :body {:error "Encuentro no encontrado"}}
      (not (encounter-owned-by? db username id))
      {:status 401 :body {:error "No es tu encuentro"}}
      :else
      (let [{:keys [key name data]} (or transit-params json-params)
            entity (d/pull db '[*] id)
            tx [(cond-> {:db/id id
                         :orcpub.encounter/updated-at (java.util.Date.)}
                  (some? key) (assoc :orcpub.encounter/key (encounter-key-str key))
                  (some? name) (assoc :orcpub.encounter/name (str name))
                  (map? data) (assoc :orcpub.encounter/data (pr-str-full data)))]]
        @(d/transact conn tx)
        {:status 200
         :body (encounter-out (d/pull (d/db conn) '[*] id))}))))

(defn delete-encounter
  "DELETE /dnd/5e/encounters/:id — borra el encuentro propio.
   404 si no existe, 401 si es de otro usuario, 200 {:deleted <id>}."
  [{:keys [db conn identity] :as request}]
  (let [username (:user identity)
        id (get-in request [:path-params :id])]
    (cond
      (not (encounter-exists? db id))
      {:status 404 :body {:error "Encuentro no encontrado"}}
      (not (encounter-owned-by? db username id))
      {:status 401 :body {:error "No es tu encuentro"}}
      :else
      (do @(d/transact conn [[:db/retractEntity id]])
          {:status 200 :body {:deleted id}}))))

(def index-page-routes
  (mapv
   (fn [[route & args]]
     [(apply route-map/path-for route args) :get `default-index-page :route-name route])
   index-page-paths))

(def expanded-index-routes
  (route/expand-routes
   (set index-page-routes)))

(def service-error-handler
  (error-int/error-dispatch [ctx ex]
                            :else (do
                                    (email/send-error-email ctx ex)
                                    (assoc ctx :io.pedestal.interceptor.chain/error ex))))

(def file-hashes (atom {}))

(defn get-file [{:keys [uri] :as request}]
  (ring-resource/resource-request request "public"))

(def get-css get-file)

(def get-js get-file)

(def get-image get-file)

(def get-favicon get-file)

(def webjars-root "META-INF/resources/webjars/")

(defn- webjar-content-type
  "MIME type for a webjar asset path, by extension."
  [path]
  (case (s/lower-case (last (s/split path #"\.")))
    "css" "text/css"
    "js" "text/javascript"
    "woff2" "font/woff2"
    "woff" "font/woff"
    "ttf" "font/ttf"
    "eot" "application/vnd.ms-fontobject"
    "svg" "image/svg+xml"
    "png" "image/png"
    "jpg" "image/jpeg"
    "gif" "image/gif"
    "ico" "image/x-icon"
    "map" "application/json"
    "application/octet-stream"))

(defn get-webjar
  "Get a resource contained within a webjar.
   Expects route to be /assets/*

   NOTE: returns an InputStream body (not a java.net.URL) — Pedestal's Jetty
   does not write URL bodies, which made every webjar asset come back as an
   empty 200 (invisible FontAwesome icons). The explicit class loader guards
   against threads whose context class loader cannot see app classpath jars."
  [request]
  (let [path (subs (codec/url-decode (req/path-info request)) 1)
        new-path (s/replace-first path #"^assets/" webjars-root)
        res (or (io/resource new-path)
                (.getResource (.getClassLoader clojure.lang.RT) new-path))]
    (if res
      (-> {:status 200
           :headers {"Content-Type" (webjar-content-type new-path)}
           :body (.openStream ^java.net.URL res)}
          (head/head-response request))
      {:status 404 :body "Not found"})))

(defn get-asset
  "Serve /assets/* — first from resources/public/assets (plain classpath
   directory, the same mechanism that serves /css/* and /js/*), falling back
   to the webjar lookup."
  [{:keys [uri] :as request}]
  (or (ring-resource/resource-request request "public")
      (get-webjar request)))

;; ---------------------------------------------------------------------------
;; Subida de imagenes de personaje al servidor (uploads/characters/)
;; ---------------------------------------------------------------------------

(def uploads-characters-dir
  "Directorio persistente (fuera de Git) para las imagenes subidas por los
   usuarios: <raiz-proyecto>/uploads/characters/."
  (io/file "uploads" "characters"))

(def ^:private max-upload-bytes
  "5 MB."
  (* 5 1024 1024))

(def ^:private image-content-types
  {"png" "image/png"
   "jpg" "image/jpeg"
   "jpeg" "image/jpeg"
   "webp" "image/webp"
   "gif" "image/gif"})

(defn- sniff-image-type
  "Magic bytes -> extension (\"png\"|\"jpg\"|\"gif\"|\"webp\") o nil si no es
   una imagen valida. OJO: (aget bs i) devuelve un byte SIGNED en la JVM, asi
   que hay que enmascarar con 0xFF antes de comparar con 0x89/0xFF/etc."
  [^bytes bs]
  (let [n (alength bs)
        b (fn [i] (bit-and 0xFF (aget bs i)))]
    (cond
      (and (>= n 8) (= 0x89 (b 0)) (= 0x50 (b 1)) (= 0x4E (b 2)) (= 0x47 (b 3))) "png"
      (and (>= n 3) (= 0xFF (b 0)) (= 0xD8 (b 1)) (= 0xFF (b 2))) "jpg"
      (and (>= n 6) (= 0x47 (b 0)) (= 0x49 (b 1)) (= 0x46 (b 2))) "gif"
      (and (>= n 12)
           (= 0x52 (b 0)) (= 0x49 (b 1)) (= 0x46 (b 2)) (= 0x46 (b 3))
           (= 0x57 (b 4)) (= 0x45 (b 5)) (= 0x42 (b 6)) (= 0x50 (b 7))) "webp"
      :else nil)))

(defn- image-bytes-from-request
  "Extrae {:filename :bytes} de la request: multipart (:file), JSON/Transit
   ({:filename .. :data-base64 ..} o :data), o body binario crudo con cabecera
   x-file-name y Content-Type image/*."
  [{:keys [multipart-params json-params transit-params] :as request}]
  (cond
    (and (map? multipart-params) (:file multipart-params))
    (let [f (:file multipart-params)]
      {:filename (:filename f)
       :bytes (java.nio.file.Files/readAllBytes (.toPath ^java.io.File (:tempfile f)))})

    (or (:data-base64 json-params) (:data-base64 transit-params)
        (:data json-params) (:data transit-params))
    (let [params (or json-params transit-params)
          b64 (or (:data-base64 params) (:data params))]
      {:filename (or (:filename params) (:name params))
       :bytes (.decode (java.util.Base64/getDecoder)
                       (s/replace (str b64) #"^data:[^;]+;base64," ""))})

    :else
    (let [body (:body request)
          filename (or (get-in request [:headers "x-file-name"])
                       (get-in request [:headers "X-File-Name"]))]
      (when (instance? java.io.InputStream body)
        (let [baos (ByteArrayOutputStream.)]
          (io/copy body baos)
          {:filename filename
           :bytes (.toByteArray baos)})))))

(defn upload-character-image
  "POST /api/characters/upload-image — protegido con check-auth.

   Acepta multipart/form-data (campo \"file\"), JSON/Transit
   {:filename \"x.png\" :data-base64 \"...\"} o body binario con cabecera
   x-file-name. Valida la extension (png/jpg/jpeg/webp/gif), los magic bytes
   y un tamano maximo de 5 MB (400 con mensaje claro si no).

   Guarda en uploads/characters/<username>_<uuid>.<ext> y responde
   200 {:url \"/api/uploads/characters/<filename>\"}."
  [{:keys [identity] :as request}]
  (let [username (:user identity)
        {:keys [filename bytes]} (try
                                   (image-bytes-from-request request)
                                   (catch Exception _ nil))]
    (cond
      (nil? bytes)
      {:status 400
       :body {:error "Missing image data: send multipart field \"file\", JSON {:filename :data-base64}, or a raw image body with x-file-name"}}

      (s/blank? (str filename))
      {:status 400 :body {:error "Missing filename"}}

      :else
      (let [ext (s/lower-case (last (s/split (str filename) #"\.")))
            ext (if (= ext "jpeg") "jpg" ext)
            sniffed (when bytes (sniff-image-type bytes))]
        (cond
          (not (contains? image-content-types ext))
          {:status 400
           :body {:error "Invalid image type: allowed extensions are png, jpg, jpeg, webp, gif"}}

          (> (alength ^bytes bytes) max-upload-bytes)
          {:status 400
           :body {:error "Image exceeds the 5 MB limit"}}

          (not (and sniffed (= sniffed ext)))
          {:status 400
           :body {:error "File content is not a valid image of the declared type (magic bytes mismatch)"}}

          :else
          (let [safe-user (s/replace (str username) #"[^a-zA-Z0-9_-]" "_")
                out-name (str safe-user "_" (java.util.UUID/randomUUID) "." ext)
                out-file (io/file uploads-characters-dir out-name)]
            (.mkdirs ^java.io.File uploads-characters-dir)
            (java.nio.file.Files/write (.toPath out-file)
                                       ^bytes bytes
                                       (into-array java.nio.file.StandardOpenOption []))
            {:status 200
             :body {:url (str "/api/uploads/characters/" out-name)}}))))))

(defn get-uploaded-character-image
  "GET /api/uploads/characters/:filename — publico (las <img> no envian JWT).
   Valida estrictamente el nombre ([a-zA-Z0-9._-]+, sin \"..\" ni separadores
   de ruta) y sirve el fichero desde uploads/characters/ con su Content-Type
   y cache inmutable."
  [{:keys [path-params] :as request}]
  (let [filename (str (:filename path-params))]
    (if-not (and (re-matches #"[a-zA-Z0-9._-]+" filename)
                 (not (s/includes? filename "..")))
      {:status 400 :body "Invalid filename"}
      (let [base (.getCanonicalFile ^java.io.File uploads-characters-dir)
            f (io/file base filename)
            canonical (.getCanonicalPath f)
            base-path (.getCanonicalPath base)]
        (if (and (s/starts-with? canonical (str base-path java.io.File/separator))
                 (.isFile f))
          (let [ext (s/lower-case (last (s/split filename #"\.")))]
            {:status 200
             :headers {"Content-Type" (get image-content-types ext "application/octet-stream")
                       "Cache-Control" "public, max-age=31536000, immutable"}
             :body (io/input-stream f)})
          {:status 404 :body "Not found"})))))

(defn- pdf-image-source
  "Resuelve la URL de imagen del PDF: las imagenes subidas al servidor
   (\"/api/uploads/characters/<f>\") se sirven del disco; las externas deben
   ser http(s)/ftp/file. nil si no es valida."
  [image-url]
  (cond
    (and image-url (s/starts-with? image-url "/api/uploads/characters/"))
    (let [fname (subs image-url (count "/api/uploads/characters/"))]
      (when (and (re-matches #"[a-zA-Z0-9._-]+" fname)
                 (not (s/includes? fname "..")))
        (let [f (io/file uploads-characters-dir fname)]
          (when (.isFile f)
            (str (.toURI f))))))
    (and image-url
         (re-matches #"^(https?|ftp|file)://[-a-zA-Z0-9+&@#/%?=~_|!:,.;]*[-a-zA-Z0-9+&@#/%=~_|]" image-url))
    image-url
    :else nil))

(def routes
  (concat
   (route/expand-routes
    [[["/" {:get `index}
       ^:interceptors [(body-params/body-params) service-error-handler]
       ["/js/*" {:get `get-js}]
       ["/css/*" {:get `get-css}]
       ["/assets/*" {:get `get-asset}]
       ["/image/*" {:get `get-image}]
       ["/favicon/*" {:get `get-favicon}]
       [(route-map/path-for route-map/register-route)
        {:post `register}]
       [(route-map/path-for route-map/user-route) ^:interceptors [check-auth]
        {:get `get-user
         :put `update-user-preferences
         :delete `delete-user}]
       [(route-map/path-for route-map/user-email-route) ^:interceptors [check-auth]
        {:put `request-email-change}]
       [(route-map/path-for route-map/follow-user-route :user ":user") ^:interceptors [check-auth]
        {:post `follow-user
         :delete `unfollow-user}]

       ;; Items
       [(route-map/path-for route-map/dnd-e5-items-route) ^:interceptors [check-auth]
        {:post `save-item
         :get `item-list}]
       [(route-map/path-for route-map/dnd-e5-item-route :id ":id") ^:interceptors [check-auth parse-id]
        {:delete `delete-item}]
       [(route-map/path-for route-map/dnd-e5-item-route :id ":id") ^:interceptors [parse-id]
        {:get `get-item}]

       ;; Characters
       [(route-map/path-for route-map/dnd-e5-char-list-route) ^:interceptors [check-auth]
        {:post `save-character
         :get `character-list}]
       [(route-map/path-for route-map/dnd-e5-char-summary-list-route) ^:interceptors [check-auth]
        {:get `character-summary-list}]
       [(route-map/path-for route-map/dnd-e5-char-report-route) ^:interceptors [check-auth]
        {:post `report-character-problem}]
       [(route-map/path-for route-map/dnd-e5-char-route :id ":id") ^:interceptors [check-auth]
        {:delete `delete-character}]
       [(route-map/path-for route-map/dnd-e5-char-route :id ":id") ^:interceptors [check-auth]
        {:get `get-character
         ;; PUT sobre la ficha = guardado (equivalente al POST con :db/id);
         ;; put-character aplica el RBAC (403 si no es owner/player/dm y
         ;; blindaje de :dm/:campaign-id/:player para Jugadores).
         :put `put-character}]

       [(route-map/path-for route-map/dnd-e5-char-page-route :id ":id") ^:interceptors [parse-id]
        {:get `character-page}]
       [(route-map/path-for route-map/dnd-e5-char-parties-route) ^:interceptors [check-auth]
        {:post `party/create-party
         :get `party/parties}]
       [(route-map/path-for route-map/dnd-e5-char-party-route :id ":id") ^:interceptors [check-auth parse-id check-party-owner]
        {:delete `party/delete-party}]
       [(route-map/path-for route-map/dnd-e5-char-party-name-route :id ":id") ^:interceptors [check-auth parse-id check-party-owner]
        {:put `party/update-party-name}]
       [(route-map/path-for route-map/dnd-e5-char-party-characters-route :id ":id") ^:interceptors [check-auth parse-id check-party-owner]
        {:post `party/add-character}]
       [(route-map/path-for route-map/dnd-e5-char-party-character-route :id ":id" :character-id ":character-id") ^:interceptors [check-auth parse-id check-party-owner]
        {:delete `party/remove-character}]
       [(route-map/path-for route-map/dnd-e5-char-folders-route) ^:interceptors [check-auth]
        {:post `folder/create-folder
         :get `folder/folders}]
       [(route-map/path-for route-map/dnd-e5-char-folder-route :id ":id") ^:interceptors [check-auth parse-id check-folder-owner]
        {:delete `folder/delete-folder}]
       [(route-map/path-for route-map/dnd-e5-char-folder-name-route :id ":id") ^:interceptors [check-auth parse-id check-folder-owner]
        {:put `folder/update-folder-name}]
       [(route-map/path-for route-map/dnd-e5-char-folder-characters-route :id ":id") ^:interceptors [check-auth parse-id check-folder-owner]
        {:post `folder/add-character}]
       [(route-map/path-for route-map/dnd-e5-char-folder-character-route :id ":id" :character-id ":character-id") ^:interceptors [check-auth parse-id check-folder-owner]
        {:delete `folder/remove-character}]
       [(route-map/path-for route-map/login-route)
        {:post `login}]
       [(route-map/path-for route-map/character-pdf-route)
        {:post `character-pdf-2}]
       [(route-map/path-for route-map/verify-route)
        {:get `verify}]
       [(route-map/path-for route-map/re-verify-route)
        {:get `re-verify}]
       [(route-map/path-for route-map/unsubscribe-route)
        {:get `unsubscribe}]
       [(route-map/path-for route-map/reset-password-route) ^:interceptors [ring/cookies check-auth]
        {:post `reset-password}]
       [(route-map/path-for route-map/reset-password-page-route) ^:interceptors [ring/cookies]
        {:get `reset-password-page}]
       [(route-map/path-for route-map/send-password-reset-route)
        {:get `send-password-reset}]
       [(route-map/path-for route-map/privacy-policy-route)
        {:get `privacy-policy-page}]
       [(route-map/path-for route-map/terms-of-use-route)
        {:get `terms-of-use-page}]
       [(route-map/path-for route-map/community-guidelines-route)
        {:get `community-guidelines-page}]
       [(route-map/path-for route-map/cookies-policy-route)
        {:get `cookie-policy-page}]
       [(route-map/path-for route-map/check-email-route)
        {:get `check-email}]
       [(route-map/path-for route-map/check-username-route)
        {:get `check-username}]
       ;; Campaigns (RBAC demo). NOTE: JSON body parsing (body-params) is
       ;; inherited from the root "/" route — chaining it again here would
       ;; consume the request body stream twice and break parsing.
       ;; Effective chain: body-params (root) -> check-auth -> require-role-dm
       ["/api/campaigns" ^:interceptors [check-auth require-role-dm]
        {:post `create-campaign}]
       ["/api/campaigns" ^:interceptors [check-auth]
        {:get `list-campaigns}]
       ;; GET :id solo requiere autenticacion: las fichas devueltas ya van
       ;; filtradas por privacidad (visible-campaign-characters).
       ["/api/campaigns/:id" ^:interceptors [check-auth]
        {:get `get-campaign}]
       ["/api/campaigns/:id" ^:interceptors [check-auth require-role-dm]
        {:delete `delete-campaign}]
       ["/api/campaigns/:id/players" ^:interceptors [check-auth require-role-dm]
        {:post `add-campaign-player}]
       ["/api/campaigns/:id/players/:username" ^:interceptors [check-auth require-role-dm]
        {:delete `remove-campaign-player}]
       ["/api/campaigns/:id/characters/:character-id" ^:interceptors [check-auth require-role-dm]
        {:put `link-campaign-character
         :delete `unlink-campaign-character}]
       ;; Registered users (username + role) — DM only, so a DM can pick the
       ;; player a character ficha is assigned to.
       ["/api/users" ^:interceptors [check-auth require-role-dm]
        {:get `list-users}]
       ;; DM users only (username + role) — ANY authenticated user (a Jugador
       ;; needs it for the ficha's DM selector when :dm is unassigned).
       ;; NOTA: la ruta es "/api/dms" (no "/api/users/dms") porque el router
       ;; prefix-tree de Pedestal da prioridad al hijo wildcard ":username"
       ;; sobre el estatico "dms" bajo "/api/users/" y la ruta quedaria
       ;; ensombrecida (404).
       ["/api/dms" ^:interceptors [check-auth]
        {:get `list-dm-users}]
       ;; Change own password (ANY authenticated user): POST with
       ;; {:current-password ... :new-password ...} (JSON or Transit).
       ;; 401 wrong current password, 400 too-short new password, 200 ok.
       ["/api/account/change-password" ^:interceptors [check-auth]
        {:post `change-password}]
       ;; Role management (DM only): PUT /api/users/:username/role with
       ;; {"role": "DM"|"Jugador"} -> 200 {:username :role}
       ;; 400 invalid role / last-DM protection, 404 unknown user, 403 non-DM.
       ["/api/users/:username/role" ^:interceptors [check-auth require-role-dm]
        {:put `set-user-role}]
       ;; Global homebrew content (shared .orcbrew library, persisted in Datomic).
       ;; GET devuelve global-content + shared-custom (DM/Admin) + user:<username>.
       ;; NOTE: JSON/Transit body parsing (body-params) is inherited from the
       ;; root "/" route, same as /api/campaigns.
       ["/api/homebrew" ^:interceptors [check-auth]
        {:get `get-homebrew}]
       ;; PUT: DM/Admin publican en "shared-custom" (visible para TODOS los
       ;; usuarios); un Jugador guarda su override PERSONAL en "user:<username>"
       ;; sin corromper global-content ni shared-custom.
       ["/api/homebrew" ^:interceptors [check-auth]
        {:put `put-homebrew}]
       ;; Encuentros del usuario (Encounter Builder) persistidos en Datomic Pro.
       ;; Respuestas transit+json via transit-response-interceptor (ruta ^/dnd/5e).
       ["/dnd/5e/encounters" ^:interceptors [check-auth]
        {:get `list-encounters
         :post `create-encounter}]
       ["/dnd/5e/encounters/:id" ^:interceptors [check-auth parse-id]
        {:put `update-encounter
         :delete `delete-encounter}]
       ;; Recarga en caliente de la carpeta homebrew/ (solo DM): fusiona los
       ;; *.orcbrew del disco con el contenido ya guardado (nunca borra nada).
       ["/api/homebrew/reload-dir" ^:interceptors [check-auth require-role-dm]
        {:post `reload-homebrew-dir}]
       ;; Imagen de personaje subida al servidor (check-auth). El body-params
       ;; se hereda de la ruta raiz "/" (NO re-encadenar aqui).
       ["/api/characters/upload-image" ^:interceptors [check-auth]
        {:post `upload-character-image}]
       ;; Servicio publico de las imagenes subidas (las <img> no llevan JWT).
       ["/api/uploads/characters/:filename"
        {:get `get-uploaded-character-image}]
       ["/health"
        {:get `health-check}]]]])
   expanded-index-routes))


