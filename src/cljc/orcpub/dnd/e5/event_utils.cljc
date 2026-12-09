(ns ^{:doc "Shared utility functions used by both event handlers and subscription
     files. Extracted from events.cljs to break the circular dependency:
     subs.cljs -> events.cljs -> (can't import subs.cljs)."}
  orcpub.dnd.e5.event-utils
  (:require [orcpub.modifiers :as mod]
            [orcpub.route-map :as routes]
            [clojure.string :as s]
            #?(:cljs [re-frame.core :refer [dispatch]])
            #?(:cljs [cljs.reader :as reader])))

;; -- URL helpers (CLJS-only: depend on js/window.location) --

#?(:cljs
   (defn backend-url
     "Rewrites a path to the backend URL in local dev (port 8890)."
     [path]
     (if (and js/window.location
              (s/starts-with? js/window.location.href "http://localhost"))
       path
       path)))

#?(:cljs
   (defn url-for-route
     "Builds a full backend URL for a bidi route."
     [route & args]
     (backend-url (apply routes/path-for route args))))

;; -- Auth --

(defn auth-token
  "Single source of truth for the JWT: app-db [:user-data :token], with a
   fallback to the localStorage \"user\" cache (written by
   user->local-store) when app-db has lost it. Returns nil when there is
   no session. Used by EVERY authenticated request, including
   GET/PUT /api/homebrew, so they all send the exact same header format."
  [db]
  (or (-> db :user-data :token)
      #?(:cljs
         (try
           (some-> js/window.localStorage
                   (.getItem "user")
                   (reader/read-string)
                   :token)
           (catch js/Object _ nil))
         :clj nil)))

(defn auth-headers
  "Returns Authorization header map from db (Bearer scheme, as expected by
   the backend check-auth interceptor, which accepts both \"Bearer <jwt>\"
   and \"Token <jwt>\"). Handles nil token gracefully."
  [db]
  (let [token (auth-token db)]
    (if token
      {"Authorization" (str "Bearer " token)}
      {})))

;; -- Error helpers --

(defn show-generic-error
  "Returns a dispatch vector for the generic error message."
  []
  [:show-error-message [:div "There was an error, please refresh your browser and try again."]])

#?(:cljs
   (defn handle-api-response
     "Dispatch on HTTP response status with sensible defaults.
      on-success is called for 200. Options:
        :on-401  — called on 401 (default: dispatch :route-to-login)
        :on-500  — called on 500 (default: dispatch show-generic-error)
        :context — string describing the request, used in console warning for unhandled statuses"
     [response on-success & {:keys [on-401 on-500 context]}]
     (case (:status response)
       200 (on-success)
       401 (if on-401
             (on-401)
             (dispatch [:route-to-login]))
       500 (if on-500
             (on-500)
             (dispatch (show-generic-error)))
       (js/console.warn "Unhandled HTTP status:" (:status response)
                        (str "(" (or context "unknown request") ")")))))

;; -- Modifier config --

(defn mod-cfg
  "Builds a modifier config map."
  [key & args]
  {::mod/key key
   ::mod/args args})

(defmulti mod-key
  "Extracts a comparison key from a modifier config."
  (fn [{:keys [::mod/key ::mod/args] :as item}]
    key))

(defmethod mod-key :ability [{:keys [::mod/key ::mod/args]}]
  [key (first args)])

(defmethod mod-key :ability-override [{:keys [::mod/key ::mod/args]}]
  [key (first args)])

(defmethod mod-key :default [{:keys [::mod/key ::mod/args]}]
  [key args])

(defn compare-mod-keys
  "Comparator for modifier configs, used by sorted-set."
  [item-1 item-2]
  (compare (mod-key item-1)
           (mod-key item-2)))

(defn default-mod-set
  "Ensures a modifier set is a sorted-set ordered by compare-mod-keys."
  [mod-set]
  (if (and (set? mod-set)
           (sorted? mod-set))
    mod-set
    (into (sorted-set-by compare-mod-keys) mod-set)))
