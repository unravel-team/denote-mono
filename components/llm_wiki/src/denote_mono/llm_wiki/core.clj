(ns denote-mono.llm-wiki.core
  "Agentic LLM-wiki maintenance. Every operation that needs judgement is a
  pi session over the wiki; this namespace prepares the ground before the
  agent starts and settles the books after it exits."
  (:require [clojure.string :as str]
            [denote-mono.filesystem.interface :as fs]
            [denote-mono.file-type.interface :as file-type]
            [denote-mono.llm-wiki.agent :as agent]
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
  (:import (java.time LocalDate LocalDateTime ZoneId)
           (java.time.format DateTimeFormatter)))

;;;; Plumbing

(def ^:private link-id-pattern #"denote:([0-9]{8}T[0-9]{6})")

(defn- silo-root [context] (fs/canonical (get-in context [:silo :path])))

(defn- entry-date [opts] (or (:date opts) (str (LocalDate/now))))

(defn- progress-fn
  "The context's :on-progress (a fn of one string), or a no-op."
  [context]
  (or (:on-progress context) (constantly nil)))

(defn- one-line
  [s]
  (when s
    (let [collapsed (str/trim (str/replace s #"\s+" " "))]
      (when-not (str/blank? collapsed) collapsed))))

(defn- hub?
  "The default llm-wiki silo is the hub: the one wiki that may draw on the
  others. Every other wiki stays within itself."
  [context]
  (let [silo-name (get-in context [:silo :name])]
    (and silo-name
         (= silo-name (get-in context [:config :default-llm-wiki-silo])))))

(defn- other-silos-section
  "Prompt block naming the other configured silos the agent may read, nil
  when there is none on disk. CONTEXT's :silos is the seq of all of them."
  [context]
  (let [here (get-in context [:silo :name])
        others (->> (:silos context)
                    (remove #(= here (:name %)))
                    (filter #(fs/directory? (:path %)))
                    (sort-by #(name (:name %))))]
    (when (seq others)
      (str "Other silos you may read, and must never write to:\n"
           (apply str
             (map (fn [{:keys [root path llm-wiki], silo-name :name}]
                    (if llm-wiki
                      (str "- "
                           (name silo-name)
                           " (LLM wiki): notes in "
                           path
                           ", sources in "
                           root
                           "/raw\n")
                      (str "- " (name silo-name) " (notes): " path "\n")))
               others))
           "When you draw on another silo, name the silo and the note title"
           " in prose. Do not link to it: `denote:` links only resolve inside"
           " this wiki."))))

;;;; Notes the agent creates

(defn- normalize-keywords
  [keywords]
  (if (string? keywords)
    (vec (remove str/blank? (str/split keywords #"[,\s]+")))
    (vec keywords)))

(defn new-note
  "Create a wiki note: the filename, identifier, and sequence are assigned
  here, and a Sources section linking SOURCES is appended to BODY. Inside
  an ingest run SOURCES defaults to the source being ingested. Returns
  {:path WIKI-ROOT-RELATIVE :identifier ID :sequence SEQ}."
  [context {:keys [title keywords parent body sources]}]
  (when (str/blank? title)
    (throw (ex-info "A note needs a title" {:type :validation})))
  (let [active (run/current context)
        refs (or (not-empty sources)
                 (some-> (:raw active)
                         vector))
        _ (when (empty? refs)
            (throw (ex-info "A note needs at least one source (raw/NAME or URL)"
                            {:type :validation})))
        aliases (if active {(:origin active) (:raw active)} {})
        refs (mapv #(provenance/canonical-source-ref context aliases %) refs)
        scheme (get-in context [:config :sequence :scheme] :numeric)
        sequences (provenance/silo-sequences context)
        _ (when (and parent (not (some #{parent} sequences)))
            (throw (ex-info (str "No note has the sequence " parent)
                            {:type :validation, :parent parent})))
        signature (if parent
                    (sequence/next-child sequences parent scheme)
                    (sequence/next-parent sequences scheme))
        plan (note/plan-new {:title title,
                             :keywords (normalize-keywords keywords),
                             :signature signature,
                             :type :markdown-yaml,
                             ;; New notes sit directly in wiki/.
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

;;;; The finish gate

(defn- problem-key [problem] (select-keys problem [:check :path :detail]))

(defn- checked-problems
  "Lint problems of the wiki with a freshly generated index."
  [context]
  (index/regenerate-index context)
  (mapv problem-key (:problems (lint/lint context {}))))

(defn finish
  "Called by the agent to close its ingest run. With :remaining the run is
  recorded as unfinished and that text is handed to the next run. Without
  it the wiki must be free of problems the run introduced: any are
  returned as {:problems [...]} and the run stays open, otherwise the run
  is marked complete and {:problems []} is returned."
  [context {:keys [remaining]}]
  (let [active (or (run/current context)
                   (throw (ex-info
                            (str "Not inside an ingest: `denote llm-wiki"
                                 " finish` only works in an agent started by"
                                 " `denote llm-wiki ingest`")
                            {:type :validation})))]
    (when-not (= (:root active) (raw/wiki-root context))
      (throw (ex-info (str "This ingest belongs to the wiki at " (:root active))
                      {:type :validation})))
    (if-let [remaining (one-line remaining)]
      (do (run/finish! (:dir active) remaining)
          {:problems [], :remaining remaining})
      (let [baseline (set (:baseline active))
            introduced (vec (remove baseline (checked-problems context)))]
        (when (empty? introduced) (run/finish! (:dir active) nil))
        {:problems introduced, :remaining nil}))))

;;;; Ingest

(def ^:private ingest-instructions
  (str "You are ingesting one source into the wiki in this directory."
         " AGENTS.md describes the wiki and the commands that maintain it."
       " Read the source in full, read wiki/index.md, and read the notes the"
         " source overlaps. Update the notes it extends and create notes for"
       " the topics it adds: around 10-15 focused notes for a substantial"
         " source, fewer for a small one. File each new note under the parent"
       " it refines and cross-link related notes in both directions. Every"
         " note you create or extend must list the source under Sources.\n\n"
       "When the source is fully covered, run `denote llm-wiki finish`. It"
         " checks the wiki and lists every problem your changes introduced;"
       " fix each one and run it again until it succeeds. If you must stop"
         " before the source is covered, run"
       " `denote llm-wiki finish --remaining \"WHAT IS LEFT\"` instead."
         " End with a one-paragraph report of what you did."))

(def ^:private stay-inside
  (str "This wiki is one separate body of work. Use only this directory"
       " for this ingest; do not read other silos."))

(defn- continuation-section
  "Message block describing a previous ingest of the same source, so the
  agent continues instead of starting over."
  [{:keys [status created updated remaining]}]
  (str "This source was ingested before (status: "
       (or status "unknown")
       ").\n"
       "Notes already created or updated from it:\n"
       (apply str
         (map #(str "- wiki/" % "\n") (distinct (concat created updated))))
       (when remaining
         (str "That run left this handoff note:\n" remaining "\n"))
       "Continue that work: check the source against these notes, complete"
       " what is missing, and finish the cross-links. Prefer extending a"
       " note over creating a duplicate."))

(defn- ingest-message
  [source raw-ref extracted history]
  (str "Ingest this source into the wiki.\n\n"
       "Source: "
       raw-ref
       "\n"
       "Origin: "
       (:uri source)
       "\n"
       "Source type: "
       (name (:kind source))
       "\n"
       (when extracted
         (str "Read its text from "
              extracted
              "; the original is not plain text.\n"))
       (when history (str "\n" (continuation-section history) "\n"))))

(defn- unchanged-since-ingest?
  "True when HISTORY proves the source is fully ingested and unchanged.
  Prefer source hash comparison; fall back to legacy mtime logic for old
  entries without hash metadata."
  [{:keys [status source-hash source-mtime date]} {:keys [fingerprint]}]
  (let [current-mtime (:mtime fingerprint)
        current-hash (:sha256 fingerprint)]
    (boolean (and (= "complete" status)
                  (or (and source-hash (= source-hash current-hash))
                      (if source-mtime
                        (and current-mtime
                             (= current-mtime (parse-long source-mtime)))
                        (when (and current-mtime date)
                          (< current-mtime
                             (-> (LocalDate/parse date)
                                 (.atStartOfDay (ZoneId/systemDefault))
                                 .toInstant
                                 .toEpochMilli)))))))))

(defn validate-source!
  "Reject a missing, directory, or unsupported ingest source. Callers with
  several sources prepare all of them before the first LLM call, so a bad
  source costs nothing."
  [source-path]
  (source/validate-source! source-path))

(def ^:private skipped-result
  {:created [],
   :updated [],
   :deleted [],
   :report nil,
   :stopped :skipped,
   :remaining nil})

(defn- snapshot
  "Content hash of every note, keyed by its path inside wiki/."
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

(defn- new-session-id
  "A pi session id for a fresh ingest of the source at URI."
  [uri]
  (str "denote-ingest-" (.format (LocalDateTime/now)
                                 (DateTimeFormatter/ofPattern
                                   "yyyyMMdd'T'HHmmssSSS"))
       "-" (subs (source/sha256 uri) 0 8)))

(defn- resumable-session
  "The session of the previous ingest in HISTORY when this run continues
  it: the same source content, left unfinished."
  [history fingerprint]
  (when (and (:session history)
             (not= "complete" (:status history))
             (= (:source-hash history) (:sha256 fingerprint)))
    (:session history)))

(declare run-ingest)

(defn ingest-prepared
  "Distill already prepared SOURCE into the wiki in a pi session, then
  refresh the index and the log. A source whose latest log entry is
  complete and unchanged since is skipped outright (:stopped :skipped): no
  agent, no new log entry; :fresh? overrides. OPTS: :interactive? :model
  :fresh? :date.
  Returns {:created :updated :deleted :report :stopped :remaining}, where
  :stopped is :skipped, :complete, or :incomplete."
  [context prepared opts]
  (let [progress (progress-fn context)
        history (when-not (:fresh? opts)
                  (scaffold/ingest-history context (:uri prepared)))]
    (if (and history (unchanged-since-ingest? history prepared))
      (do (progress (str "skipping "
                         (:display-name prepared)
                         " (unchanged since last ingest)"))
          skipped-result)
      (run-ingest context prepared opts history))))

(defn ingest
  "Prepare SOURCE and distill it into the wiki."
  [context source opts]
  (ingest-prepared context (source/prepare-source context source opts) opts))

(defn- run-ingest
  [context source opts history]
  (let [progress (progress-fn context)
        fingerprint (get source :fingerprint)
        mtime (:mtime fingerprint)
        _ (scaffold/scaffold context)
        ;; Looked up afresh so that --fresh, which drops HISTORY, still
        ;; reuses the copy of an unchanged source.
        raw-ref (raw/preserve! context
                               source
                               (scaffold/ingest-history context (:uri source)))
        extracted (raw/write-extracted! context source raw-ref)
        session (or (resumable-session history fingerprint)
                    (new-session-id (:uri source)))
        before (snapshot context)
        run-dir (run/start! {:root (raw/wiki-root context),
                             :raw raw-ref,
                             :origin (:uri source),
                             :baseline (checked-problems context)})
        _ (progress (str "ingesting "
                         (:display-name source)
                         (when history " (continuing a previous ingest)")))
        {:keys [exit out]}
          (try (agent/launch
                 context
                 {:instructions (str ingest-instructions
                                     "\n\n"
                                     (or (when (hub? context)
                                           (other-silos-section context))
                                         stay-inside)),
                  :message (ingest-message source raw-ref extracted history),
                  :model (:model opts),
                  :session session,
                  :interactive? (:interactive? opts)}
                 {run/env-var run-dir})
               (catch Exception e (run/end! run-dir) (throw e)))
        outcome (run/outcome run-dir)
        _ (run/end! run-dir)
        _ (progress "updating index and log")
        _ (index/regenerate-index context)
        {:keys [created updated deleted]} (changes before (snapshot context))
        remaining (:remaining outcome)
        status (cond (not (zero? exit))
                       (str "incomplete (agent exited " exit ")")
                     (nil? outcome) "incomplete (agent did not finish)"
                     remaining "incomplete (handed off)"
                     :else "complete")]
    (scaffold/append-log
      context
      {:date (entry-date opts),
       :op "ingest",
       :title (:display-name source),
       :details (concat [(str "source: " (:uri source)) (str "raw: " raw-ref)
                         (str "source-kind: " (name (:kind source)))
                         (str "source-hash: " (:sha256 fingerprint))
                         (str "status: " status) (str "session: " session)]
                        ;; Captured before the run: a file edited while
                        ;; ingesting will mismatch and reprocess next time.
                        (when mtime [(str "source-mtime: " mtime)])
                        (when-let [etag (:etag fingerprint)]
                          [(str "source-etag: " etag)])
                        (when-let [last-modified (:last-modified fingerprint)]
                          [(str "source-last-modified: " last-modified)])
                        (when-let [final-url (:final-url fingerprint)]
                          [(str "source-final-url: " final-url)])
                        (map #(str "created: " %) created)
                        (map #(str "updated: " %) updated)
                        (map #(str "deleted: " %) deleted)
                        (when remaining [(str "remaining: " remaining)]))})
    {:created created,
     :updated updated,
     :deleted deleted,
     :report (not-empty (str/trim (or out ""))),
     :status status,
     :stopped (if (= "complete" status) :complete :incomplete),
     :remaining remaining}))

;;;; Query

(def ^:private query-instructions
  (str "Answer the question from the wiki in this directory. AGENTS.md"
       " describes the wiki and the commands that explore it: start from"
         " wiki/index.md and read the notes that bear on the question. Answer"
       " ONLY from what the notes say, and cite every claim with a"
         " [title](denote:ID) link to the note it comes from. Say so explicitly"
       " when the wiki does not cover the question. Do not create or change"
         " any file. Reply with the answer alone."))

(defn- cited-section
  "An answer distills wiki notes, not raw sources, so its Sources section
  cites them as denote: links."
  [cited]
  (when (seq cited)
    (apply str
      "\n\n## Sources\n\n"
      (map (fn [{:keys [filename]}]
             (str "- ["
                  (:title filename)
                  "](denote:"
                  (:identifier filename)
                  ")\n"))
        cited))))

(defn- save-answer
  "File ANSWER as a wiki note under the first cited note, refresh the
  index and the log, and return the new note's relative path."
  [context question answer opts]
  (let [root (silo-root context)
        notes (search/list-notes context {} {})
        by-id (into {}
                    (keep (fn [note]
                            (when-let [id (get-in note [:filename :identifier])]
                              [id note])))
                    notes)
        cited (vec (keep by-id
                         (distinct (map second
                                     (re-seq link-id-pattern answer)))))
        scheme (get-in context [:config :sequence :scheme] :numeric)
        sequences (provenance/silo-sequences context)
        parent (get-in (first cited) [:filename :signature])
        signature (if parent
                    (sequence/next-child sequences parent scheme)
                    (sequence/next-parent sequences scheme))
        plan (note/plan-new {:title question,
                             :keywords ["answer"],
                             :signature signature,
                             :type :markdown-yaml,
                             :template (str (str/trim answer)
                                            (cited-section cited))}
                            context
                            {})
        created (note/create plan {})
        relative (subs (:path created) (inc (count root)))]
    (index/regenerate-index context)
    (scaffold/append-log context
                         {:date (entry-date opts),
                          :op "query",
                          :title question,
                          :details
                          (conj (mapv #(str "cited: " (:relative-path %)) cited)
                                (str "saved: " relative))})
    relative))

(defn- read-only-session
  "Run a pi session that may not edit the wiki. Returns the trimmed reply,
  nil for an interactive session. Throws ex-info {:type :tool} when the
  agent fails."
  [context instructions message opts]
  (scaffold/scaffold context)
  (let [{:keys [exit out]} (agent/launch context
                                         {:instructions
                                          (str/join "\n\n"
                                                    (keep identity
                                                          [instructions
                                                           (other-silos-section
                                                             context)])),
                                          :message message,
                                          :model (:model opts),
                                          :read-only? true,
                                          :interactive? (:interactive? opts)}
                                         {})]
    (when-not (zero? exit)
      (throw (ex-info (str "The agent exited with status " exit)
                      {:type :tool, :exit exit})))
    (when-not (:interactive? opts) (str/trim (or out "")))))

(defn query
  "Answer QUESTION from the wiki in a read-only pi session. With
  {:save? true} the answer is filed as a note; an interactive session has
  no single answer to return or save. Returns {:answer :saved-path}."
  [context question opts]
  (let [answer (read-only-session context query-instructions question opts)
        saved (when (and (:save? opts) (not (str/blank? answer)))
                (save-answer context question answer opts))]
    {:answer answer, :saved-path saved}))

;;;; Deep lint

(def ^:private deep-lint-instructions
  (str "Audit the wiki in this directory, which AGENTS.md describes, for"
       " contradictions between notes, stale claims, duplicated topics, and"
         " notes filed under the wrong parent. Start from wiki/index.md. Do"
       " not create or change any file. Reply with your findings as a"
         " markdown list, naming the notes involved."))

(defn deep-lint
  "Audit the wiki in a read-only pi session. Returns {:report STR}."
  [context opts]
  {:report (read-only-session context
                              deep-lint-instructions
                              "Audit the wiki and report your findings."
                              opts)})
