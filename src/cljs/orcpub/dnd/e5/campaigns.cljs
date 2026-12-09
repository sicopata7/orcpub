(ns orcpub.dnd.e5.campaigns
  "Campaigns section (private DM tool).

   - Lists GET /api/campaigns (name, description, DM owner, created date).
   - Role (\"DM\" / \"Jugador\") is kept in app-db under
     [:user-data :user-data :role] (login/register response + GET /user refresh)
     and exposed via the ::user-role / ::is-dm? subscriptions.
   - DMs additionally get a create form (POST /api/campaigns) and a delete
     button on their own campaigns (DELETE /api/campaigns/:id), and can
     assign/remove players by username on their own campaigns
     (POST /api/campaigns/:id/players, DELETE /api/campaigns/:id/players/:username).
   - Jugador role: read-only (no form, no delete buttons).
   - API errors (400/401/403/404/...) are surfaced via the ::error subscription."
  (:require [re-frame.core :as rf :refer [reg-event-db reg-event-fx reg-sub reg-sub-raw dispatch subscribe]]
            [reagent.core :as r]
            [reagent.ratom :as ra]
            [orcpub.dnd.e5.event-utils :as event-utils]
            [orcpub.dnd.e5.http-safe :as http]
            [orcpub.dnd.e5.subs :as e5subs] ;; registra las subs ::char5e/* (combate)
            [orcpub.dnd.e5.character :as char] ;; ::char/character id carga la ficha completa (GET /dnd/5e/characters/:id)
            [orcpub.route-map :as routes]
            [orcpub.i18n :as i18n]
            [clojure.string :as s]
            [cljs.core.async :refer [<!]])
  (:require-macros [cljs.core.async.macros :refer [go]]))

(def campaigns-url "/api/campaigns")
(def users-url "/api/users")
(def char-summaries-url "/dnd/5e/character-summaries")

(defn- api-headers
  "JSON + Bearer auth headers for the campaigns API. URLs are relative because
   the SPA is served by the same Pedestal server (same-origin)."
  [db]
  (merge {"Accept" "application/json"
          "Content-Type" "application/json"}
         (event-utils/auth-headers db)))

(defn- error-message
  "Human-readable message for a failed API response (400/401/403/404/...)."
  [response fallback]
  (or (some-> response :body :error)
      (some-> response :body :message)
      (case (:status response)
        400 (str fallback " (400: petición inválida)")
        401 (str fallback " (401: no autorizado — inicia sesión de nuevo)")
        403 (str fallback " (403: acceso denegado — se requiere rol DM)")
        404 (str fallback " (404: no encontrado)")
        (str fallback " (HTTP " (:status response) ")"))))

;; ---------------------------------------------------------------------------
;; Events
;; ---------------------------------------------------------------------------

(reg-event-fx
 ::load-campaigns
 (fn [{:keys [db]} _]
   (go (let [resp (<! (http/get campaigns-url {:headers (api-headers db)}))]
         (dispatch [::campaigns-response resp])))
   ;; Refresh user data (including :role) from GET /user so the role badge and
   ;; the DM controls are correct even after a page reload.
   (go (let [resp (<! (http/get (event-utils/url-for-route routes/user-route)
                                {:headers (api-headers db)}))]
         (when (= 200 (:status resp))
           (dispatch [:set-user-data {:user-data (:body resp)}]))))
   ;; Registered users (GET /api/users, DM only) for the player dropdown on
   ;; the character sheet. Jugadores get 403 and the list stays empty.
   (go (let [resp (<! (http/get users-url {:headers (api-headers db)}))]
         (dispatch [::users-response resp])))
   {:db (-> db (assoc ::loading? true) (dissoc ::error))}))

(reg-event-db
 ::campaigns-response
 (fn [db [_ response]]
   (if (= 200 (:status response))
     (-> db
         (assoc ::campaigns (vec (or (:body response) []))
                ::loading? false)
         (dissoc ::error))
     (-> db
         (assoc ::loading? false
                ::error (error-message response "No se pudieron cargar las campañas"))))))

(reg-event-db
 ::set-campaign-form-field
 (fn [db [_ field value]]
   (assoc-in db [::form field] value)))

(reg-event-fx
 ::create-campaign
 (fn [{:keys [db]} _]
   (let [{:keys [name description]} (get db ::form {:name "" :description ""})]
     (go (let [resp (<! (http/post campaigns-url
                                   {:headers (api-headers db)
                                    :json-params {:name (or name "")
                                                  :description (or description "")}}))]
           (dispatch [::campaign-created resp])))
     {})))

(reg-event-fx
 ::campaign-created
 (fn [{:keys [db]} [_ response]]
   (if (<= 200 (:status response) 299)
     {:db (assoc db ::form {:name "" :description ""})
      :dispatch [::load-campaigns]} ;; refresh the list automatically
     {:db (assoc db ::error (error-message response "No se pudo crear la campaña"))
      :dispatch-n (when (= 401 (:status response)) [[:clear-login]])})))

(reg-event-fx
 ::delete-campaign
 (fn [{:keys [db]} [_ id]]
   (go (let [resp (<! (http/delete (str campaigns-url "/" id)
                                   {:headers (api-headers db)}))]
         (dispatch [::campaign-deleted resp])))
   {}))

(reg-event-fx
 ::campaign-deleted
 (fn [{:keys [db]} [_ response]]
   (if (<= 200 (:status response) 299)
     {:dispatch [::load-campaigns]} ;; refresh the list automatically
     {:db (assoc db ::error (error-message response "No se pudo eliminar la campaña"))
      :dispatch-n (when (= 401 (:status response)) [[:clear-login]])})))

(reg-event-db
 ::set-player-input
 (fn [db [_ campaign-id value]]
   (assoc-in db [::player-inputs campaign-id] value)))

(reg-event-fx
 ::add-player
 (fn [{:keys [db]} [_ campaign-id username]]
   (go (let [resp (<! (http/post (str campaigns-url "/" campaign-id "/players")
                                 {:headers (api-headers db)
                                  :json-params {:username username}}))]
         (dispatch [::player-action-response campaign-id resp "No se pudo añadir el jugador"])))
   {}))

(reg-event-fx
 ::remove-player
 (fn [{:keys [db]} [_ campaign-id username]]
   (go (let [resp (<! (http/delete (str campaigns-url "/" campaign-id "/players/"
                                       (js/encodeURIComponent username))
                                   {:headers (api-headers db)}))]
         (dispatch [::player-action-response campaign-id resp "No se pudo quitar el jugador"])))
   {}))

(reg-event-fx
 ::player-action-response
 (fn [{:keys [db]} [_ campaign-id response fallback]]
   (if (<= 200 (:status response) 299)
     {:db (-> db
              (dissoc ::error)
              (assoc-in [::player-inputs campaign-id] ""))
      :dispatch [::load-campaigns]} ;; refresh the list automatically
     {:db (assoc db ::error (error-message response fallback))
      :dispatch-n (when (= 401 (:status response)) [[:clear-login]])})))

(reg-event-fx
 ::load-users
 (fn [{:keys [db]} _]
   (go (let [resp (<! (http/get users-url {:headers (api-headers db)}))]
         (dispatch [::users-response resp])))
   {}))

(reg-event-db
 ::users-response
 (fn [db [_ response]]
   (if (= 200 (:status response))
     (assoc db ::users (vec (or (:body response) [])))
     db)))

(reg-event-fx
 ::set-user-role
 (fn [{:keys [db]} [_ username new-role]]
   (go (let [resp (<! (http/put (str users-url "/" (js/encodeURIComponent username) "/role")
                                {:headers (api-headers db)
                                 :json-params {:role new-role}}))]
         (dispatch [::user-role-response resp])))
   {}))

(reg-event-fx
 ::user-role-response
 (fn [{:keys [db]} [_ response]]
   (if (<= 200 (:status response) 299)
     {:db (dissoc db ::error)
      ;; recarga la lista de usuarios automaticamente tras el cambio
      :dispatch [::load-users]}
     {:db (assoc db ::error (error-message response "No se pudo cambiar el rol"))
      :dispatch-n (when (= 401 (:status response)) [[:clear-login]])})))

;; ---------------------------------------------------------------------------
;; Fichas vinculadas a campañas (FASE 2)
;; ---------------------------------------------------------------------------

(reg-event-fx
 ::load-character-summaries
 (fn [{:keys [db]} _]
   (go (let [resp (<! (http/get char-summaries-url {:headers (api-headers db)}))]
         (dispatch [::character-summaries-response resp])))
   {}))

(reg-event-db
 ::character-summaries-response
 (fn [db [_ response]]
   (if (= 200 (:status response))
     (assoc db ::character-summaries (vec (or (:body response) [])))
     db)))

(reg-sub ::character-summaries (fn [db _] (get db ::character-summaries [])))

(reg-event-db
 ::set-link-input
 (fn [db [_ campaign-id field value]]
   (assoc-in db [::link-inputs campaign-id field] value)))

(reg-sub
 ::link-input
 (fn [db [_ campaign-id field]]
   (get-in db [::link-inputs campaign-id field] "")))

(reg-event-fx
 ::link-character
 (fn [{:keys [db]} [_ campaign-id character-id player]]
   (go (let [resp (<! (http/put (str campaigns-url "/" campaign-id "/characters/" character-id)
                                {:headers (api-headers db)
                                 :json-params {:player (or player "")}}))]
         (dispatch [::character-link-response campaign-id resp "No se pudo vincular la ficha"])))
   {}))

(reg-event-fx
 ::unlink-character
 (fn [{:keys [db]} [_ campaign-id character-id]]
   (go (let [resp (<! (http/delete (str campaigns-url "/" campaign-id "/characters/" character-id)
                                   {:headers (api-headers db)}))]
         (dispatch [::character-link-response campaign-id resp "No se pudo desvincular la ficha"])))
   {}))

(reg-event-fx
 ::character-link-response
 (fn [{:keys [db]} [_ campaign-id response fallback]]
   (if (<= 200 (:status response) 299)
     {:db (dissoc db ::error)
      :dispatch [::load-campaigns]} ;; refresca campañas (y sus fichas) automaticamente
     {:db (assoc db ::error (error-message response fallback))
      :dispatch-n (when (= 401 (:status response)) [[:clear-login]])})))


;; ---------------------------------------------------------------------------
;; Subscriptions
;; ---------------------------------------------------------------------------

(reg-sub ::campaigns (fn [db _] (get db ::campaigns [])))
(reg-sub ::loading? (fn [db _] (boolean (get db ::loading? false))))
(reg-sub ::error (fn [db _] (get db ::error)))
(reg-sub ::form (fn [db _] (get db ::form {:name "" :description ""})))

(reg-sub
 ::user-role
 (fn [db _]
   (or (-> db :user-data :user-data :role)
       (-> db :user :role))))

(reg-sub
 ::is-dm?
 :<- [::user-role]
 (fn [role _]
   (= "DM" (some-> role name))))

(reg-sub
 ::current-username
 (fn [db _]
   (-> db :user-data :user-data :username)))
(reg-sub
 ::player-input
 (fn [db [_ campaign-id]]
   (get-in db [::player-inputs campaign-id] "")))

(reg-sub ::users (fn [db _] (get db ::users [])))

(reg-sub-raw
 ::users-list
 (fn [app-db _]
   ;; Registered users (GET /api/users, DM only). Triggers the load on
   ;; subscribe, same pattern as the :plugins sub. Jugadores get 403 -> [].
   (when (event-utils/auth-token @app-db)
     (dispatch [::load-users]))
   (ra/make-reaction
    (fn [] (get @app-db ::users [])))))

(def dms-url "/api/dms")

(reg-event-fx
 ::load-dms
 (fn [{:keys [db]} _]
   (go (let [resp (<! (http/get dms-url {:headers (api-headers db)}))]
         (dispatch [::dms-response resp])))
   {}))

(reg-event-db
 ::dms-response
 (fn [db [_ response]]
   (if (= 200 (:status response))
     (assoc db ::dms (vec (or (:body response) [])))
     db)))

(reg-sub-raw
 ::dms-list
 (fn [app-db _]
   ;; DM users (GET /api/dms — any authenticated user, unlike
   ;; /api/users which is DM-only). Used by the ficha's DM selector: a
   ;; Jugador can pick a DM only while the ficha's :dm is unassigned.
   (when (event-utils/auth-token @app-db)
     (dispatch [::load-dms]))
   (ra/make-reaction
    (fn [] (get @app-db ::dms [])))))

(reg-sub-raw
 ::visible-campaigns
 (fn [app-db _]
   ;; Campaigns relevant to the current user, triggering GET /api/campaigns on
   ;; subscribe. DM: campaigns he owns. Jugador: campaigns where he is in
   ;; :players. Used by the character sheet's Campana dropdown.
   (when (event-utils/auth-token @app-db)
     (dispatch [::load-campaigns]))
   (ra/make-reaction
    (fn []
      (let [db @app-db
            role (or (-> db :user-data :user-data :role) (-> db :user :role))
            username (-> db :user-data :user-data :username)
            campaigns (get db ::campaigns [])]
        (cond
          (= "DM" role) (filterv #(= (:dm %) username) campaigns)
          username (filterv #(contains? (set (:players %)) username) campaigns)
          :else []))))))


;; ---------------------------------------------------------------------------
;; View
;; ---------------------------------------------------------------------------

(def ^:private input-style
  {:height "38px"
   :width "100%"
   :box-sizing "border-box"
   :border "1px solid rgba(255,255,255,0.3)"
   :border-radius "3px"
   :background-color "rgba(0,0,0,0.3)"
   :color "white"
   :padding "0 10px"})

(def ^:private button-style
  {:background-color "#f0a100"
   :color "#1a1a1a"
   :border "none"
   :border-radius "3px"
   :padding "8px 16px"
   :font-weight "bold"
   :cursor "pointer"})

(defn- campaign-form-view
  "Create-campaign form. Only rendered for DMs (see campaigns-page)."
  []
  (let [form @(subscribe [::form])]
    [:div.p-10.b-rad-5.m-b-20 {:style {:background-color "rgba(255,255,255,0.06)"}}
     [:div.f-w-b.white.f-s-16.m-b-10 "Nueva campaña"]
     [:div.m-b-10
      [:div.f-s-10.white.m-b-5 "NOMBRE"]
      [:input {:style input-style
               :value (:name form)
               :placeholder "Nombre de la campaña"
               :on-change #(dispatch [::set-campaign-form-field :name (.. % -target -value)])}]]
     [:div.m-b-10
      [:div.f-s-10.white.m-b-5 "DESCRIPCIÓN"]
      [:textarea {:style (assoc input-style :height "80px" :padding "8px 10px")
                  :value (:description form)
                  :placeholder "Descripción"
                  :on-change #(dispatch [::set-campaign-form-field :description (.. % -target -value)])}]]
     [:button {:style button-style
               :on-click #(dispatch [::create-campaign])}
      "Crear campaña"]]))

(defn- safe-sub
  "Deref defensivo: (subscribe [:kw ...]) sobre una keyword no registrada
  devuelve undefined en re-frame 1.4.4 y @undefined lanza. Devuelve nil."
  [query]
  (let [sub (subscribe query)]
    (when sub @sub)))

(def ^:private ability-labels
  [[:orcpub.dnd.e5.character/str "FUE"]
   [:orcpub.dnd.e5.character/dex "DES"]
   [:orcpub.dnd.e5.character/con "CON"]
   [:orcpub.dnd.e5.character/int "INT"]
   [:orcpub.dnd.e5.character/wis "SAB"]
   [:orcpub.dnd.e5.character/cha "CAR"]])

(defn- campaign-char-combat
  "Resumen rápido de combate de una ficha vinculada: CA, PG, Velocidad y
  características principales. Las subs ::char5e/* cargan la ficha completa
  (GET /dnd/5e/characters/:id) de forma idempotente."
  [char-id]
  (let [ac (safe-sub [:orcpub.dnd.e5.character/current-armor-class char-id])
        max-hp (safe-sub [:orcpub.dnd.e5.character/max-hit-points char-id])
        hp (safe-sub [:orcpub.dnd.e5.character/current-hit-points char-id])
        speed (safe-sub [:orcpub.dnd.e5.character/base-land-speed char-id])
        abilities (safe-sub [:orcpub.dnd.e5.character/abilities char-id])]
    [:div.f-s-11.m-t-5 {:style {:opacity 0.75}}
     (str "CA " (or ac "\u2014")
          " \u00b7 PG " (or hp "\u2014") (when max-hp (str "/" max-hp))
          " \u00b7 Vel " (or speed "\u2014")
          (when (map? abilities)
            (str " \u00b7 " (s/join " " (keep (fn [[k label]]
                                               (when-let [v (get abilities k)]
                                                 (str label " " v)))
                                             ability-labels)))))]))

(defn- ficha-options
  "Opciones <option> de las fichas disponibles (no vinculadas aún)."
  [available]
  (doall
   (map (fn [s]
          (let [cid (or (:db/id s) (:id s))
                nm (or (:orcpub.dnd.e5.character/character-name s)
                       (:character-name s)
                       (str "ficha " cid))]
            ^{:key cid}
            [:option {:value (str cid)} nm]))
        (sort-by (fn [s] (or (:orcpub.dnd.e5.character/character-name s)
                             (:character-name s) ""))
                 available))))

(defn- user-options
  "Opciones <option> de los jugadores registrados."
  [users]
  (doall
   (map (fn [u]
          (let [username (:username u)]
            ^{:key username}
            [:option {:value username} username]))
        (sort-by :username users))))

(defn- link-character-controls
  "Selector rápido del DM: vincular cualquiera de sus fichas existentes a la
  campaña y asignarla a uno de los jugadores registrados."
  [campaign-id linked-ids]
  (let [summaries-sub (subscribe [::character-summaries])
        summaries (when summaries-sub @summaries-sub)
        users-sub (subscribe [::users])
        users (when users-sub @users-sub)
        ficha-input (or @(subscribe [::link-input campaign-id :ficha]) "")
        player-input (or @(subscribe [::link-input campaign-id :player]) "")
        available (filterv (fn [s]
                             (let [cid (or (:db/id s) (:id s))]
                               (and cid (not (contains? linked-ids cid)))))
                           summaries)]
    [:div.flex.align-items-c.m-t-5 {:style {:flex-wrap "wrap"}}
     [:select.input
      {:style {:height "30px" :width "220px" :margin-right "6px"}
       :value ficha-input
       :on-change #(dispatch [::set-link-input campaign-id :ficha (.. % -target -value)])}
      (cons ^{:key "placeholder-ficha"} [:option {:value ""} "Vincular ficha\u2026"]
            (ficha-options available))]
     [:select.input
      {:style {:height "30px" :width "140px" :margin-right "6px"}
       :value player-input
       :on-change #(dispatch [::set-link-input campaign-id :player (.. % -target -value)])}
      (cons ^{:key "placeholder-jugador"} [:option {:value ""} "Jugador\u2026"]
            (user-options users))]
     [:button {:style (assoc button-style :padding "6px 12px" :font-size "11px")
               :on-click #(when (seq ficha-input)
                            (dispatch [::link-character campaign-id
                                       (js/parseInt ficha-input) player-input]))}
      "Vincular"]]))

(defn- campaign-row
  [campaign]
  (let [is-dm? @(subscribe [::is-dm?])
        username @(subscribe [::current-username])
        ;; DM controls only on campaigns owned by the current DM
        mine? (and is-dm? username (= (:dm campaign) username))
        id (:id campaign)
        players (vec (:players campaign))
        player-input (when mine? @(subscribe [::player-input id]))]
    [:div.flex.align-items-c.p-10.m-b-5.b-rad-5
     {:style {:background-color "rgba(255,255,255,0.06)"
              :justify-content "space-between"}}
     [:div
      [:div.f-w-b.white.f-s-16 (:name campaign)]
      (when (seq (:description campaign))
        [:div.white.f-s-13.m-t-5 {:style {:opacity 0.7}} (:description campaign)])
      [:div.f-s-12.m-t-5 {:style {:opacity 0.55}}
       (str "DM: " (or (:dm campaign) "?")
            (when (seq (:created campaign)) (str "  ·  " (:created campaign))))]
      ;; assigned players as badges ("Sin jugadores" when empty)
      [:div.flex.align-items-c.m-t-5 {:style {:flex-wrap "wrap"}}
       [:span.f-s-11.white.m-r-5 {:style {:opacity 0.6}} "Jugadores:"]
       (if (seq players)
         (doall
          (map (fn [p]
                 ^{:key p}
                 [:span.b-rad-5.f-s-11.f-w-b.flex.align-items-c
                  {:style {:background-color "#2c3445" :color "white"
                           :padding "2px 6px" :margin "2px 4px 2px 0"}}
                  p
                  (when mine?
                    [:span.pointer.f-w-b
                     {:style {:margin-left "5px" :color "#ff8080"}
                      :title (str "Quitar a " p)
                      :on-click #(dispatch [::remove-player id p])}
                     "×"])])
               players))
         [:span.f-s-11 {:style {:opacity 0.5}} "Sin jugadores"])]
      ;; Fichas vinculadas a esta campaña — UNA SOLA FILA por ficha con los
      ;; botones Ver + Editar juntos a la derecha (y "×" solo para el DM owner).
      ;; PRIVACIDAD: el backend (GET /api/campaigns) ya filtra las fichas: un
      ;; Jugador solo recibe las suyas (:player/:owner == su username); el DM
      ;; (rol) recibe todas. Doble filtro en cliente por seguridad.
      (let [all-chars (vec (:characters campaign))
            me (some-> username s/lower-case s/trim)
            own? (fn [ch]
                   (boolean (and (seq me)
                                 (contains? (set (keep #(some-> % s/lower-case s/trim)
                                                       [(:player ch) (:owner ch)]))
                                            me))))
            visible (if is-dm? all-chars (filterv own? all-chars))]
        [:<>
        (when (seq visible)
          [:div.m-t-5
           [:div.f-s-11.white.m-b-5 {:style {:opacity 0.6}}
            (if is-dm? "Fichas de la campaña:" "Tus fichas en esta campaña:")]
           (doall
            (map (fn [ch]
                   (let [char-id (or (:id ch) (:db/id ch))
                         ;; Blindaje: nunca path-for con :id nil (safe-path-for
                         ;; devuelve nil y se omite el botón en vez de tumbar la vista)
                         char-path (routes/safe-path-for routes/dnd-e5-char-page-route :id char-id)
                         char-route (when char-path (routes/match-route char-path))
                         char-sub (subscribe [::char/character char-id])
                         full (when char-sub @char-sub)]
                     (when char-id
                       ^{:key char-id}
                       [:div.m-b-5
                        [:div.flex.align-items-c {:style {:justify-content "space-between"}}
                         [:div.flex.align-items-c
                          [:span.white.f-s-13.f-w-b (or (:name ch) "Sin nombre")]
                          (when (seq (:player ch))
                            [:span.f-s-11.m-l-5 {:style {:opacity 0.6}} (str "(" (:player ch) ")")])]
                         [:div.flex.align-items-c
                          (when char-route
                            [:button {:style (assoc button-style :padding "2px 8px" :margin-left "8px" :font-size "11px")
                                      :title "Abrir ficha del personaje"
                                      :on-click #(dispatch [:route char-route])}
                             (i18n/t-label :ui :view "View")])
                          (when (and (map? full) (seq full))
                            [:button {:style (assoc button-style :padding "2px 8px" :margin-left "8px" :font-size "11px")
                                      :title "Editar en el constructor de personajes"
                                      :on-click #(dispatch [:edit-character full])}
                             (i18n/t-label :ui :edit "Edit")])
                          (when (and mine? char-id)
                            [:span.pointer.f-w-b.m-l-5
                             {:style {:color "#ff8080"}
                              :title "Desvincular ficha de la campaña"
                              :on-click #(dispatch [::unlink-character id char-id])}
                             "×"])]]
                        [:div.f-s-11.white.m-t-5 {:style {:opacity 0.75}}
                         (str (or (:race ch) "—")
                              (when (seq (:class ch)) (str " · " (:class ch)))
                              (when (:level ch) (str " Nv." (:level ch)))
                              (when (seq (:subclass ch)) (str " (" (:subclass ch) ")")))]
                        [campaign-char-combat char-id]])))
                 visible))])
        (when (and (not is-dm?) (empty? visible) username
                   (contains? (set (map #(some-> % s/lower-case s/trim) players))
                              (s/lower-case username)))
          [:div.m-t-5.f-s-12 {:style {:opacity 0.6}}
           "Aún no tienes ninguna ficha asignada a esta campaña."])])
      (when mine?
        [:div.flex.align-items-c.m-t-5
         [:input {:style (assoc input-style :width "220px" :height "30px")
                  :value player-input
                  :placeholder "username del jugador"
                  :on-change #(dispatch [::set-player-input id (.. % -target -value)])}]
         [:button {:style (assoc button-style :padding "6px 12px" :margin-left "6px")
                   :on-click #(when (seq player-input)
                                (dispatch [::add-player id player-input]))}
          "Añadir"]])
      (when mine?
        [link-character-controls id (into #{} (keep #(or (:id %) (:db/id %))) (:characters campaign))])]
     (when mine?
       [:button {:style (assoc button-style :background-color "#a03030" :color "white")
                 :on-click #(dispatch [::delete-campaign (:id campaign)])}
        "Eliminar"])]))

(defn- users-roles-panel
  "Gestión de Usuarios y Roles (solo visible para DM). Lists GET /api/users
   with each user's current role and a selector/button to toggle between
   Jugador and DM via PUT /api/users/:username/role; the list reloads
   automatically after each change (::user-role-response -> ::load-users)."
  []
  (let [users-sub (subscribe [::users])
        users (when users-sub @users-sub)]
    [:div.p-10.b-rad-5.m-b-20 {:style {:background-color "rgba(255,255,255,0.06)"}}
     [:div.f-w-b.white.f-s-16.m-b-10 "Gestión de Usuarios y Roles"]
     (if (seq users)
       (doall
        (map (fn [u]
               (let [username (:username u)
                     role (or (:role u) "Jugador")
                     other (if (= "DM" role) "Jugador" "DM")]
                 ^{:key username}
                 [:div.flex.align-items-c.m-b-5
                  {:style {:justify-content "space-between"}}
                  [:span.white.f-s-13 username]
                  [:div.flex.align-items-c
                   [:span.b-rad-5.f-s-11.f-w-b.m-r-5
                    {:style {:background-color (if (= "DM" role) "#f0a100" "#2c3445")
                             :color (if (= "DM" role) "#1a1a1a" "white")
                             :padding "2px 8px"}}
                    role]
                   [:select.input.w-100-p
                    {:value role
                     :style {:height "30px" :width "auto" :margin-right "6px"}
                     :on-change #(dispatch [::set-user-role username (.. % -target -value)])}
                    (doall (map (fn [r] ^{:key r} [:option {:value r} r]) ["Jugador" "DM"]))]
                   [:button {:style (assoc button-style :padding "4px 10px" :font-size "11px")
                             :on-click #(dispatch [::set-user-role username other])}
                    (str "Hacer " other)]]]))
             users))
       [:div.white.f-s-13 {:style {:opacity 0.6}} "No hay usuarios registrados todavía."])]))

(defn campaigns-page
  "Private campaigns view. Loads GET /api/campaigns on mount. DMs get the
   create form + delete buttons + user/role management; Jugador is read-only."
  []
  (r/create-class
   {:component-did-mount (fn [_] (dispatch [::load-campaigns])
                             (dispatch [::load-users])
                             (dispatch [::load-character-summaries]))
    :reagent-render
    (fn []
      (let [campaigns-sub (subscribe [::campaigns])
            campaigns (when campaigns-sub @campaigns-sub)
            loading-sub (subscribe [::loading?])
            loading? (when loading-sub @loading-sub)
            error-sub (subscribe [::error])
            error (when error-sub @error-sub)
            is-dm-sub (subscribe [::is-dm?])
            is-dm? (when is-dm-sub @is-dm-sub)
            role-sub (subscribe [::user-role])
            role (when role-sub @role-sub)]
        [:div.container
         [:div.content {:style {:padding "20px"}}
          [:div.m-b-10
           [:button {:style (assoc button-style
                                  :background-color "#2c3445"
                                  :color "white")
                     :on-click #(dispatch [:route routes/default-route])}
            "← Volver al inicio"]]
          [:div.flex.align-items-c.m-b-10 {:style {:align-items "center"}}
           [:h1.f-s-24.f-w-b.white {:style {:margin "0 12px 0 0"}} "Campañas"]
           (when role
             [:span.b-rad-5.f-s-12.f-w-b
              {:style {:background-color "#f0a100" :color "#1a1a1a"
                       :padding "3px 8px"}}
              (str role)])]
          (when error
            [:div.p-10.b-rad-5.white.m-b-10
             {:style {:background-color "#7a1f1f"}}
             (str error)])
          (when is-dm?
            [:div
             [campaign-form-view]
             [users-roles-panel]])
          (cond
            loading? [:div.white "Cargando campañas…"]
            (seq campaigns)
            [:div (doall (map-indexed (fn [i c]
                                        ^{:key (or (:id c) i)}
                                        [campaign-row c])
                              campaigns))]
            :else [:div.white {:style {:opacity 0.6}} "No hay campañas todavía."])]]))}))
