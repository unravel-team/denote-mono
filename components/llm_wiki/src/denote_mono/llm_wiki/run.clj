(ns denote-mono.llm-wiki.run
  "Persistent, explicitly selected ingest records. Callers serialize wiki writes."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [denote-mono.filesystem.interface :as fs]
            [denote-mono.llm-wiki.raw :as raw])
  (:import (java.nio.file Files StandardCopyOption)
           (java.util UUID)))

(defn- directory [context] (str (raw/wiki-root context) "/.denote/ingests"))

(defn- state-path
  [context id]
  (when-not (and (string? id)
                 (re-matches #"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}" id))
    (throw (ex-info "Supply a valid --run ID from llm-wiki start"
                    {:type :validation})))
  (let [path (str (directory context) "/" id ".edn")]
    (when-not (fs/inside-root? (raw/wiki-root context) path)
      (throw (ex-info "Ingest record escapes the wiki" {:type :validation})))
    path))

(defn read-state
  [context id]
  (let [path (state-path context id)]
    (when-not (fs/exists? path)
      (throw (ex-info (str "No such ingest: " id) {:type :validation})))
    (let [state (edn/read-string (fs/read-text path))]
      (when-not (and (= id (:id state))
                     (= (raw/wiki-root context) (:root state)))
        (throw (ex-info "Ingest record belongs to another wiki"
                        {:type :validation})))
      state)))

(defn require-open
  [context id]
  (let [state (read-state context id)]
    (when-not (= :open (:status state))
      (throw (ex-info "Ingest is closed; start a new ingest to continue"
                      {:type :validation})))
    state))

(defn write-state!
  [context state]
  (let [path (state-path context (:id state))
        parent (.getParentFile (io/file path))]
    (.mkdirs parent)
    (let [temp (Files/createTempFile
                 (.toPath parent)
                 ".ingest-"
                 ".tmp"
                 (make-array java.nio.file.attribute.FileAttribute 0))]
      (try (fs/write-text (str temp) (str (pr-str state) "\n"))
           (Files/move temp
                       (.toPath (io/file path))
                       (into-array java.nio.file.CopyOption
                                   [StandardCopyOption/ATOMIC_MOVE
                                    StandardCopyOption/REPLACE_EXISTING]))
           (finally (Files/deleteIfExists temp))))
    state))

(defn start!
  [context state]
  (let [dir (io/file (directory context))]
    (when (fs/exists? (str dir))
      (doseq [file (.listFiles dir)
              :when (.endsWith (.getName ^java.io.File file) ".edn")]
        (let [prior (read-state context
                                (subs (.getName ^java.io.File file) 0 36))]
          (when (= :open (:status prior))
            (throw (ex-info (str "An ingest is already open: " (:id prior))
                            {:type :validation}))))))
    (write-state! context
                  (assoc state
                    :id (str (UUID/randomUUID))
                    :status :open))))
