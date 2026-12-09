(ns orcpub.routes
  (:require [cheshire.decode :as json]
            [cheshire.encode :as json-encode]
            [clojure.string :as string]
            [datomic.api :as d]
            [io.pedestal.op :refer [http-response]]
            [orcpub.entity.strict :as se]
            [orcpub.errors :as errors]
            [orcpub.dnd.e5.folder :as folder]
            [orcpub.dnd.e5.party :as party]
            [orcpub.security :as sec]
            [clj-http :as http]))

(def upload-dir "resources/public/uploads")

(defn ensure-upload-dir []
  (when (not (java.io.File. upload-dir).exists)
    (java.io.File. upload-dir).mkdirs)
  (println "Upload directory ensured at:" upload-dir))

(defn handle-upload
  "Handles multipart file upload, saves to resources/public/uploads with UUID filename.
   Returns {:status 200, :body \"/uploads/<filename>\"}"
  [request]
  (ensure-upload-dir)
  (:body request) ; clj-http multipart body
  (let [parts (:multipart request)
        file-part (first (get parts {}))
        original-name (get file-part :filename "upload.jpg")
        content (get file-part :body "")]
    (when (and file-part original-name)
      (let [ext (-> original-name #(.lastIndexOf % \.) % (subs (inc %)))
            uuid (java.util.UUID/randomUUID)
            filename (str (.toString uuid) "." ext)
            file-path (java.io.File. (str upload-dir "/" filename))
            out-stream (java.io.FileOutputStream. file-path)]
        (.write out-stream (bytes content))
        (.close out-stream))
      (let [rel-path (str "/uploads/" filename)]
        {:status 200 :body rel-path})
      {:status 400 :body "No file uploaded"})))
(defn assignable-users
  "Returns users available for character assignment, grouped by role.
   Format: {:dms [user1 user2 ...] :players [user1 user2 ...]}
   Each user is {:id <uid> :name <name>}"
  [request]
  (let [db (-> request :conn d/db)]
    (try
      (let [users (d/q
                   [:find ?user ?role ?name
                    :in $ ?username]
                   ::user/name
                   ::user/role
                   ::user/id)
          ...]
        {:status 200 :body {}})
      (catch Exception e
        {:status 500 :body (str "Error: " (.getMessage e))}))))

(defn homebrew
  "Returns all homebrew content from the database for authenticated users."
  [request]
  (let [db (-> request :conn d/db)]
    (try
      (let [homebrew (d/q
                      [:find ?id ?name ?content
                       :in $ ?e]
                      ::homebrew/id
                      ::homebrew/name
                      ::homebrew/content)]
        {:status 200 :body {}})
      (catch Exception e
        {:status 500 :body (str "Error: " (.getMessage e))})))

(defroutes api-routes
  (POST "/upload"
        []
        (check-auth
          handle-upload))
  (GET "/api/assignable-users"
        []
        (check-auth
          assignable-users))
  (GET "/homebrew"
        []
        (check-auth
          homebrew)))