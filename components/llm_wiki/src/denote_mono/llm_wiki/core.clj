(ns denote-mono.llm-wiki.core
  "Deterministic wiki operations. The calling agent supplies all editorial decisions."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [denote-mono.filesystem.interface :as fs]
            [denote-mono.file-type.interface :as file-type]
            [denote-mono.llm-wiki.index :as index]
            [denote-mono.llm-wiki.lint :as lint]
            [denote-mono.llm-wiki.provenance :as provenance]
            [denote-mono.llm-wiki.raw :as raw]
            [denote-mono.llm-wiki.run :as run]
            [denote-mono.llm-wiki.scaffold :as scaffold]
            [denote-mono.llm-wiki.source :as source]
            [denote-mono.note.interface :as note]
            [denote-mono.search.interface :as search]
            [denote-mono.sequence.interface :as sequence])
  (:import (java.io RandomAccessFile)
           (java.time LocalDate)))

(defn- silo-root [context] (fs/canonical (get-in context [:silo :path])))

(defn- one-line [s] (str/trim (str/replace (str s) #"\s+" " ")))

(defn with-lock
  "Serialize command bookkeeping, not external edits or editorial work."
  [context f]
  (let [root (raw/wiki-root context)
        path (str root "/.denote/wiki.lock")]
    (doseq [relative ["raw" "wiki/index.md" "wiki/log.md" "AGENTS.md"
                      ".denote/ingests"]]
      (when-not (fs/inside-root? root (str root "/" relative))
        (throw (ex-info (str "Wiki path escapes root: " relative)
                        {:type :validation}))))
    (when-not (fs/inside-root? (raw/wiki-root context) path)
      (throw (ex-info "Wiki state escapes the wiki" {:type :validation})))
    (.mkdirs (.getParentFile (io/file path)))
    (with-open [file (RandomAccessFile. ^String path "rw")
                channel (.getChannel file)
                _lock (.lock channel)]
      (f))))

(defn- note-record
  [context ref]
  (let [notes (search/list-notes context {} {})
        path (fs/canonical (if (.isAbsolute (io/file ref))
                             ref
                             (str (silo-root context) "/" ref)))
        matches (filter #(or (= ref (get-in % [:filename :identifier]))
                             (= path (:path %))
                             (= (fs/canonical
                                  (str (raw/wiki-root context) "/" ref))
                                (:path %)))
                  notes)]
    (when-not (= 1 (count matches))
      (throw (ex-info (str "Expected one existing wiki note: " ref)
                      {:type :validation})))
    (let [record (first matches)]
      (when-not (and (fs/inside-root? (silo-root context) (:path record))
                     (= :markdown-yaml (:file-type record)))
        (throw (ex-info "Wiki mutation requires a contained Markdown YAML note"
                        {:type :validation})))
      record)))

(defn read-file
  [context ref]
  (let [by-id (some #(when (= ref (get-in % [:filename :identifier])) (:path %))
                    (search/list-notes context {} {}))
        root (raw/wiki-root context)
        path (or by-id
                 (fs/canonical
                   (if (.isAbsolute (io/file ref)) ref (str root "/" ref))))]
    (when-not (and (fs/inside-root? root path)
                   (fs/exists? path)
                   (not (fs/directory? path))
                   (file-type/text-file? path))
      (throw (ex-info "Read requires a contained text file or note identifier"
                      {:type :validation})))
    (fs/read-text path)))

(defn- source-refs
  [context sources run-id]
  (let [active (when run-id (run/require-open context run-id))
        refs (distinct (concat sources (when active [(:raw active)])))
        aliases (if active {(:origin active) (:raw active)} {})]
    (mapv #(provenance/canonical-source-ref context aliases %) refs)))

(defn new-note
  "Assign identity and Folgezettel placement; attach explicit or run provenance."
  [context {:keys [title keywords parent body sources run]}]
  (when (str/blank? title)
    (throw (ex-info "A note needs a title" {:type :validation})))
  (let [refs (source-refs context sources run)
        _ (when (empty? refs)
            (throw (ex-info "A note needs at least one --source or --run"
                            {:type :validation})))
        scheme (get-in context [:config :sequence :scheme] :numeric)
        sequences (provenance/silo-sequences context)
        _ (when (and parent (not (some #{parent} sequences)))
            (throw (ex-info (str "No note has the sequence " parent)
                            {:type :validation})))
        signature (if parent
                    (sequence/next-child sequences parent scheme)
                    (sequence/next-parent sequences scheme))
        keywords (if (string? keywords)
                   (vec (remove str/blank? (str/split keywords #"[,\s]+")))
                   (vec keywords))
        plan (note/plan-new {:title title,
                             :keywords keywords,
                             :signature signature,
                             :type :markdown-yaml,
                             :template (str (str/trim (or body ""))
                                            (provenance/sources-section ""
                                                                        refs))}
                            context
                            {})
        created (note/create plan {})]
    {:path (str "wiki/"
                (subs (:path created) (inc (count (silo-root context))))),
     :identifier (:identifier created),
     :sequence signature}))

(defn update-note
  [context ref {:keys [body sources run]}]
  (when (nil? body)
    (throw (ex-info "Supply --body-file for update" {:type :validation})))
  (let [{:keys [path relative-path]} (note-record context ref)
        existing (fs/read-text path)
        hand-written? (provenance/hand-written? existing)
        [front _] (index/split-front-matter :markdown-yaml existing)
        refs (distinct (concat (provenance/provenance-link-targets existing)
                               (provenance/provenance-link-targets body)
                               (source-refs context sources run)))
        clean (str/replace body #"(?ms)^## Sources\s*\n.*?(?=^## |\z)" "")]
    (when (and (empty? refs) (not hand-written?))
      (throw (ex-info "An updated note needs provenance" {:type :validation})))
    (fs/write-text path
                   (str front
                        "\n"
                        (str/trim clean)
                        (or (provenance/sources-section relative-path refs)
                            (when hand-written? "\n\n## Sources\n\n"))
                        (when hand-written? "- Written by hand.\n")))
    {:path relative-path}))

(defn link-note
  [context ref target]
  (let [{:keys [path]} (note-record context ref)
        destination (note-record context target)
        id (get-in destination [:filename :identifier])
        content (fs/read-text path)
        link (str "denote:" id)]
    (when-not (some #{id}
                    (map second (re-seq #"denote:([0-9]{8}T[0-9]{6})" content)))
      (let [[front body] (index/split-front-matter :markdown-yaml content)
            heading (str/index-of body "## Sources")
            [before after] (if heading
                             [(subs body 0 heading) (subs body heading)]
                             [body ""])]
        (fs/write-text path
                       (str front
                            (str/trimr before)
                            "\n\n- [" (get-in destination [:filename :title])
                            "](" link
                            ")\n\n" after))))
    {:target id}))

(defn- snapshot
  [context]
  (into {}
        (keep (fn [{:keys [path relative-path]}]
                (when (file-type/text-file? path)
                  [relative-path (source/sha256 (fs/read-text path))])))
        (search/list-notes context {} {})))

(defn- changes
  [before after]
  {:created (vec (sort (remove (set (keys before)) (keys after)))),
   :updated (vec (sort (for [[path hash] after
                             :when (and (contains? before path)
                                        (not= hash (before path)))]
                         path))),
   :deleted (vec (sort (remove (set (keys after)) (keys before))))})

(defn- checked-problems
  [context]
  (index/regenerate-index context)
  (mapv #(select-keys % [:check :path :detail])
    (:problems (lint/lint context {}))))

(defn start
  [context source-path opts]
  (let [prepared (source/prepare-source context source-path opts)
        _ (scaffold/scaffold context)
        previous (scaffold/ingest-history context (:uri prepared))
        ;; Reserve a record before changing raw sources. All calls hold
        ;; wiki.lock.
        state (run/start! context
                          {:root (raw/wiki-root context),
                           :origin (:uri prepared),
                           :title (:display-name prepared),
                           :kind (:kind prepared),
                           :fingerprint (:fingerprint prepared),
                           :before (snapshot context),
                           :baseline (checked-problems context),
                           :previous previous})]
    (try (let [ref (raw/preserve! context prepared previous)
               extracted (raw/write-extracted! context prepared ref)]
           (run/write-state! context
                             (assoc state
                               :raw ref
                               :extracted extracted)))
         (catch Exception e
           (run/write-state! context
                             (assoc state
                               :status :failed
                               :error (.getMessage e)))
           (throw e)))))

(defn append-log
  [context {:keys [operation title details]}]
  (when (or (str/blank? operation) (str/blank? title))
    (throw (ex-info "Log needs --operation and --title" {:type :validation})))
  (when (= "ingest" operation)
    (throw (ex-info "Ingest log entries are written only by finish"
                    {:type :validation})))
  (scaffold/append-log context
                       {:date (str (LocalDate/now)),
                        :op (one-line operation),
                        :title (one-line title),
                        :details (map one-line details)}))

(defn finish
  [context {:keys [run remaining]}]
  (let [active (run/read-state context run)]
    (if (not= :open (:status active))
      (if (contains? #{:complete :incomplete} (:status active))
        (select-keys active [:problems :remaining :status :changes])
        (throw (ex-info "Cannot finish a failed ingest; start again"
                        {:type :validation})))
      (let [remaining (not-empty (one-line (or remaining "")))
            introduced (if remaining
                         []
                         (vec (remove (set (:baseline active))
                                (checked-problems context))))]
        (if (seq introduced)
          {:problems introduced}
          (let [delta (changes (:before active) (snapshot context))
                status (if remaining :incomplete :complete)
                result (assoc active
                         :status status
                         :remaining remaining
                         :problems []
                         :changes delta)
                marker (str "- run: " run "\n")
                log-path (str (silo-root context) "/log.md")]
            (index/regenerate-index context)
            ;; Run marker makes retry after a record-write failure
            ;; log-idempotent.
            (when-not (and (fs/exists? log-path)
                           (str/includes? (fs/read-text log-path) marker))
              (scaffold/append-log
                context
                {:date (str (LocalDate/now)),
                 :op "ingest",
                 :title (one-line (:title active)),
                 :details
                 (concat
                   [(str "run: " run) (str "source: " (:origin active))
                    (str "raw: " (:raw active))
                    (str "source-kind: " (name (:kind active)))
                    (str "source-hash: " (get-in active [:fingerprint :sha256]))
                    (str "status: " (name status))]
                   (mapcat (fn [[k paths]] (map #(str (name k) ": " %) paths))
                     delta)
                   (when remaining [(str "remaining: " remaining)]))}))
            (run/write-state! context result)
            (select-keys result [:problems :remaining :status :changes])))))))
