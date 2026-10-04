(ns denote-mono.llm-wiki.interface-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [denote-mono.config.interface :as config]
            [denote-mono.filesystem.interface :as fs]
            [denote-mono.llm-wiki.interface :as llm-wiki]
            [denote-mono.llm-wiki.source :as source])
  (:import (java.io File)
           (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

(defn- temp-dir
  []
  (str (Files/createTempDirectory "denote-llm-wiki-test"
                                  (make-array FileAttribute 0))))

(defn- make-context
  []
  (let [root (fs/canonical (temp-dir))
        dir (str root "/wiki")]
    (.mkdirs (File. dir))
    {:config (config/default-config),
     :silo {:name :wiki, :root root, :path dir, :llm-wiki true},
     :env {}}))

(defn- root-path
  [context relative]
  (str (get-in context [:silo :root]) "/" relative))

(defn- wiki-path
  [context relative]
  (str (get-in context [:silo :path]) "/" relative))

(defn- raw-files
  "Names of the preserved sources under raw/, sidecars excluded."
  [context]
  (->> (.list (File. (str (get-in context [:silo :root]) "/raw")))
       (remove #(str/ends-with? % ".meta.edn"))
       sort
       vec))

(defn- raw-path
  [context name]
  (str (get-in context [:silo :root]) "/raw/" name))

(defn- write-note!
  "Write a markdown-yaml Denote note with exact front matter, returning
  its absolute path. NOTE keys: :id :sig :title :keywords :body."
  [context {:keys [id sig title keywords body]}]
  (let [slug (str/lower-case (str/replace title #"[^A-Za-z0-9]+" "-"))
        filename (str id
                      (when sig (str "==" sig))
                      "--"
                      slug
                      (when (seq keywords) (str "__" (str/join "_" keywords)))
                      ".md")
        content (str "---\n"
                     "title:      \""
                     title
                     "\"\n"
                     "date:       2024-01-01\n"
                     "tags:       ["
                     (str/join ", " (map #(str "\"" % "\"") keywords))
                     "]\n"
                     "identifier: \"" id
                     "\"\n" (when sig (str "signature:  \"" sig "\"\n"))
                     "---\n\n" body)
        path (wiki-path context filename)]
    (fs/write-text path content)
    path))

(defn- problem-checks [result] (set (map :check (:problems result))))

(defn- bump-mtime!
  "Advance PATH's mtime so it no longer matches a recorded ingest."
  [path]
  (let [file (File. ^String path)]
    (.setLastModified file (+ (.lastModified file) 1000))))

(defn- fake-source-record
  [{:keys [input kind uri display-name content path fingerprint body
           content-type]}]
  (cond-> {:input input,
           :kind kind,
           :uri uri,
           :display-name display-name,
           :content content,
           :fingerprint (merge {:sha256 (source/sha256 content)} fingerprint)}
    path (assoc :path path)
    body (assoc :body
           body :content-type
           content-type)))

(defn- fake-url-source
  [url content]
  (fake-source-record {:input url,
                       :kind :url,
                       :uri url,
                       :display-name "article",
                       :content content,
                       :body (.getBytes (str "<p>" content "</p>") "UTF-8"),
                       :content-type "text/html; charset=utf-8",
                       :fingerprint {:etag "\"v1\"",
                                     :last-modified
                                     "Tue, 18 Jun 2024 10:00:00 GMT",
                                     :final-url url}}))

(defn- fake-pdf-source
  [path content]
  (let [abs (fs/canonical path)]
    (fake-source-record {:input path,
                         :kind :pdf-file,
                         :path abs,
                         :uri (str "file:" abs),
                         :display-name "paper.pdf",
                         :content content,
                         :fingerprint {:mtime 1710000000000}})))


(defn- with-agent
  "CONTEXT with a stand-in for pi. Each launch is recorded in LAUNCHES as
  {:argv :opts}; ACT then plays the agent, called with the context its own
  `denote llm-wiki` commands would run in. ACT returns the reply text, or
  a full {:exit :out} result."
  [context launches act]
  (assoc context
    :run-process (fn [argv opts]
                   (swap! launches conj {:argv argv, :opts opts})
                   (let [reply (act (-> (dissoc context :run-process)
                                        (update :env merge (:env opts))))]
                     (if (map? reply) reply {:exit 0, :out (str reply)})))))

(defn- no-agent
  [context]
  (assoc context
    :run-process (fn [& _] (throw (ex-info "pi must not be launched" {})))))

(defn- arg-after
  "The argument following FLAG in the first recorded launch."
  [launch flag]
  (second (drop-while #(not= flag %) (:argv launch))))

(defn- message [launch] (last (:argv launch)))

(defn- log-text [context] (fs/read-text (wiki-path context "log.md")))

;;; Scaffold

(deftest scaffold-test
  (let [context (make-context)
        created (:created (llm-wiki/scaffold context))]
    (testing "creates index and log beside the notes, AGENTS.md at the root"
      (is (= 3 (count created)))
      (is (fs/exists? (wiki-path context "index.md")))
      (is (fs/exists? (wiki-path context "log.md")))
      (is (fs/exists? (root-path context "AGENTS.md"))))
    (testing "the instructions name the commands the agent maintains with"
      (let [text (fs/read-text (root-path context "AGENTS.md"))]
        (is (str/includes? text "## Sources"))
        (is (str/includes? text "denote llm-wiki new"))
        (is (str/includes? text "raw/"))))
    (testing "idempotent" (is (= [] (:created (llm-wiki/scaffold context)))))))

;;; Index generation

(deftest regenerate-index-empty-test
  (let [context (make-context)]
    (is (= "# Index\n\nAuto-generated by `denote llm-wiki`. Do not edit.\n"
           (llm-wiki/regenerate-index context)))
    (is (fs/exists? (wiki-path context "index.md")))))

(deftest regenerate-index-golden-test
  (let [context (make-context)]
    (write-note! context
                 {:id "20240101T000000",
                  :sig "1",
                  :title "Alpha",
                  :keywords ["ml"],
                  :body "Alpha note body.\n\nMore text.\n"})
    (write-note! context
                 {:id "20240102T000000",
                  :sig "1=1",
                  :title "Beta",
                  :keywords [],
                  :body "## Heading skipped\n\nBeta note body.\n"})
    (write-note! context
                 {:id "20240103T000000",
                  :sig nil,
                  :title "Gamma",
                  :keywords [],
                  :body "Gamma note body.\n"})
    (is (= (str
             "# Index\n\n"
               "Auto-generated by `denote llm-wiki`. Do not edit.\n\n"
             "- `1` [Alpha](denote:20240101T000000) (ml) — Alpha note body.\n"
               "  - `1=1` [Beta](denote:20240102T000000) — Beta note body.\n"
             "\n## Unsequenced\n\n"
               "- [Gamma](denote:20240103T000000) — Gamma note body.\n")
           (llm-wiki/regenerate-index context)))
    (is (= (llm-wiki/regenerate-index context)
           (fs/read-text (wiki-path context "index.md"))))))

;;; Log

(deftest append-log-test
  (let [context (make-context)]
    (llm-wiki/scaffold context)
    (llm-wiki/append-log context
                         {:date "2026-06-11",
                          :op "ingest",
                          :title "notes.txt",
                          :details ["source: file:/a/notes.txt"
                                    "created: 1 alpha"]})
    (let [log (fs/read-text (wiki-path context "log.md"))]
      (is (str/starts-with? log "# Log\n"))
      (is (str/includes? log "## [2026-06-11] ingest | notes.txt\n"))
      (is (str/includes? log "- source: file:/a/notes.txt\n"))
      (is (str/includes? log "- created: 1 alpha\n")))
    (testing "appends, never rewrites"
      (llm-wiki/append-log
        context
        {:date "2026-06-12", :op "query", :title "What is alpha?", :details []})
      (let [log (fs/read-text (wiki-path context "log.md"))]
        (is (str/includes? log "## [2026-06-11] ingest | notes.txt"))
        (is (str/includes? log "## [2026-06-12] query | What is alpha?"))))))


;;; Notes the agent creates

(deftest new-note-test
  (let [context (make-context)]
    (llm-wiki/scaffold context)
    (fs/write-text (root-path context "raw/paper.txt") "raw")
    (let [top (llm-wiki/new-note context
                                 {:title "Attention",
                                  :keywords "ml, transformers",
                                  :body "Attention body.\n",
                                  :sources ["raw/paper.txt"]})
          child (llm-wiki/new-note context
                                   {:title "Self attention",
                                    :keywords ["ml"],
                                    :parent "1",
                                    :body "Child body.",
                                    :sources ["../raw/paper.txt"
                                              "https://example.com/a"]})]
      (testing "filename, identifier, and sequence are assigned"
        (is (= "1" (:sequence top)))
        (is (= "1=1" (:sequence child)))
        (is (re-matches #"wiki/\d{8}T\d{6}==1--attention__ml_transformers\.md"
                        (:path top)))
        (is (re-matches #"\d{8}T\d{6}" (:identifier top))))
      (testing "the Sources section links raw copies relative to the note"
        (let [text (fs/read-text (root-path context (:path child)))]
          (is (str/includes? text "Child body."))
          (is (str/includes? text
                             "## Sources\n\n- [paper.txt](../raw/paper.txt)\n"))
          (is (str/includes? text "- [a](https://example.com/a)\n")))))
    (testing "a note needs a source"
      (is (thrown-with-msg? Exception
                            #"at least one source"
                            (llm-wiki/new-note context {:title "Orphan"}))))
    (testing "a raw source must exist"
      (is (thrown-with-msg? Exception
                            #"No such raw source"
                            (llm-wiki/new-note context
                                               {:title "Ghost",
                                                :sources ["raw/nope.txt"]}))))
    (testing "the parent sequence must exist"
      (is (thrown-with-msg? Exception
                            #"No note has the sequence 9"
                            (llm-wiki/new-note context
                                               {:title "Lost",
                                                :parent "9",
                                                :sources ["raw/paper.txt"]}))))
    (testing "a title is required"
      (is (thrown-with-msg?
            Exception
            #"needs a title"
            (llm-wiki/new-note context {:sources ["raw/paper.txt"]}))))))

(deftest finish-outside-run-test
  (is (thrown-with-msg? Exception
                        #"Not inside an ingest"
                        (llm-wiki/finish (make-context) {}))))

;;; Lint

(defn- clean-wiki-context
  "A wiki that passes every lint check: two cross-linked notes, each with
  an existing source file, plus a fresh index."
  []
  (let [context (make-context)
        source (str (temp-dir) "/src.txt")]
    (spit source "src")
    (llm-wiki/scaffold context)
    (write-note! context
                 {:id "20240101T000000",
                  :sig "1",
                  :title "Alpha",
                  :keywords ["ml"],
                  :body (str "Alpha body, see [Beta](denote:20240102T000000)."
                             "\n\n## Sources\n\n- [src](file:"
                             source
                             ")\n")})
    (write-note! context
                 {:id "20240102T000000",
                  :sig "1=1",
                  :title "Beta",
                  :keywords [],
                  :body (str "Beta body, see [Alpha](denote:20240101T000000)."
                             "\n\n## Sources\n\n- [src](file:"
                             source
                             ")\n")})
    (llm-wiki/regenerate-index context)
    context))

(deftest lint-clean-test
  (let [result (llm-wiki/lint (clean-wiki-context) {})]
    (is (= [] (:problems result)))
    (is (= [] (:fixed result)))))

(deftest lint-problems-test
  (let [context (clean-wiki-context)
        source (str (temp-dir) "/another.txt")]
    (spit source "x")
    (fs/write-text (wiki-path context "random.txt") "stray")
    (write-note! context
                 {:id "20240104T000000",
                  :sig "1",
                  :title "Dupe",
                  :keywords [],
                  :body
                  (str "Links nowhere real: [x](denote:19990101T000000)"
                         " and [cfg](PLACEHOLDER_CONFIG), and an allowed"
                       " [url](https://example.com)."
                         "\n\n## Sources\n\n- [gone](file:/nope/gone.txt)\n")})
    (write-note!
      context
      {:id "20240105T000000",
       :sig "abc",
       :title "Bad Seq",
       :keywords [],
       :body
       (str "No links here at all.\n\n## Sources\n\n- [s](file:" source ")\n")})
    (write-note! context
                 {:id "20240106T000000",
                  :sig "3",
                  :title "Sourceless",
                  :keywords [],
                  :body
                  "I cite [Alpha](denote:20240101T000000) but no source.\n"})
    (.delete (File. (root-path context "AGENTS.md")))
    (spit (wiki-path context "stray.md") "not a denote file")
    (let [checks (problem-checks (llm-wiki/lint context {}))]
      (is (contains? checks :non-denote-file))
      (is (contains? checks :broken-link))
      (is (contains? checks :missing-source))
      (is (contains? checks :source-missing-on-disk))
      (is (contains? checks :orphan))
      (is (contains? checks :invalid-sequence))
      (is (contains? checks :duplicate-sequence))
      (is (contains? checks :stale-index))
      (is (contains? checks :missing-scaffold))
      (testing "placeholder-style link targets are flagged"
        (let [suspicious (filter #(= :suspicious-link (:check %))
                           (:problems (llm-wiki/lint context {})))]
          (is (= 1 (count suspicious)))
          (is (str/includes? (:detail (first suspicious))
                             "PLACEHOLDER_CONFIG")))))))

(deftest lint-url-source-and-citation-test
  (let [context (make-context)]
    (llm-wiki/scaffold context)
    (write-note! context
                 {:id "20240101T000000",
                  :sig "1",
                  :title "Alpha",
                  :keywords ["ml"],
                  :body (str "Alpha cites [Beta](denote:20240102T000000)."
                             "\n\n## Sources\n\n"
                             "- [article](https://example.com/article)\n")})
    (write-note! context
                 {:id "20240102T000000",
                  :sig "1=1",
                  :title "Beta",
                  :keywords [],
                  :body (str "Beta cites [Alpha](denote:20240101T000000)."
                             "\n\n# Citations\n\n"
                             "- [paper](http://example.com/paper)\n")})
    (llm-wiki/regenerate-index context)
    (let [checks (problem-checks (llm-wiki/lint context {}))]
      (is (not (contains? checks :missing-source)))
      (is (not (contains? checks :source-missing-on-disk))))))

(deftest lint-hand-written-note-test
  (let [context (make-context)
        missing-source (fn []
                         (->> (:problems (llm-wiki/lint context {}))
                              (filter #(= :missing-source (:check %)))
                              (map :path)))]
    (llm-wiki/scaffold context)
    (write-note! context
                 {:id "20240101T000000",
                  :sig "1",
                  :title "Alpha",
                  :keywords [],
                  :body (str "Mine, see [Beta](denote:20240102T000000)."
                             "\n\n## Sources\n\n- Written by hand.\n")})
    (write-note! context
                 {:id "20240102T000000",
                  :sig "1=1",
                  :title "Beta",
                  :keywords [],
                  :body (str "Written by hand, says the body of"
                             " [Alpha](denote:20240101T000000).\n")})
    (testing "a Sources section declaring the note hand-written needs no link"
      (is (= 1 (count (missing-source))))
      (is (str/includes? (first (missing-source)) "beta")))))

(deftest lint-raw-source-test
  (let [context (make-context)]
    (llm-wiki/scaffold context)
    (fs/write-text (raw-path context "20240101T000000--kept.txt") "kept")
    (write-note! context
                 {:id "20240101T000000",
                  :sig "1",
                  :title "Alpha",
                  :keywords [],
                  :body (str "Alpha cites [Beta](denote:20240102T000000)."
                             "\n\n## Sources\n\n"
                             "- [kept](../raw/20240101T000000--kept.txt)\n")})
    (write-note! context
                 {:id "20240102T000000",
                  :sig "1=1",
                  :title "Beta",
                  :keywords [],
                  :body (str "Beta cites [Alpha](denote:20240101T000000)."
                             "\n\n## Sources\n\n"
                             "- [gone](../raw/20240102T000000--gone.txt)\n")})
    (llm-wiki/regenerate-index context)
    (let [problems (:problems (llm-wiki/lint context {}))]
      (testing "only the raw source missing from disk is a problem"
        (is (= [[:source-missing-on-disk "20240102T000000==1=1--beta.md"
                 "source not on disk: raw/20240102T000000--gone.txt"]]
               (mapv (juxt :check :path :detail) problems)))))))

(deftest lint-invalid-source-ref-test
  (doseq [target ["file:~/sources/original.md" "file:../original.md" "file: "]]
    (testing (str "unsupported source target: " target)
      (let [context (clean-wiki-context)
            path (write-note! context
                              {:id "20240103T000000",
                               :sig "2",
                               :title "Invalid Source",
                               :keywords [],
                               :body (str "See [Alpha](denote:20240101T000000)."
                                          "\n\n## Sources\n\n- [original]("
                                          target
                                          ")\n")})]
        (llm-wiki/regenerate-index context)
        (is (= [{:check :invalid-source-ref,
                 :path (.getName (File. path)),
                 :detail
                 (str "source must be an HTTP(S) URL or an absolute file path: "
                      target)}]
               (:problems (llm-wiki/lint context {}))))))))

(deftest lint-fix-test
  (let [context (clean-wiki-context)]
    (fs/write-text (wiki-path context "index.md") "stale")
    (.delete (File. (root-path context "AGENTS.md")))
    (let [result (llm-wiki/lint context {:fix? true})]
      (is (= #{"index.md" "AGENTS.md"} (set (:fixed result)))))
    (is (= [] (:problems (llm-wiki/lint context {}))))))


;;; Ingest

(defn- source-file
  [content]
  (let [path (str (fs/canonical (temp-dir)) "/notes.txt")]
    (spit path content)
    path))

(defn- file-pair!
  "As the agent: file a note titled TITLE from the source and a second one
  that links to it."
  [inner title]
  (let [{:keys [identifier]}
          (llm-wiki/new-note inner {:title title, :body (str title " body.")})]
    (llm-wiki/new-note inner
                       {:title (str title " detail"),
                        :body
                        (str "Refines [" title "](denote:" identifier ").")})))

(defn- create-and-finish
  "An agent that files two linked notes and finishes."
  [title]
  (fn [inner]
    (file-pair! inner title)
    (is (= [] (:problems (llm-wiki/finish inner {}))))
    "Filed two notes."))

(deftest ingest-test
  (let [context (clean-wiki-context)
        source (source-file "Raw source text.")
        launches (atom [])
        alpha "20240101T000000==1--alpha__ml.md"
        result (llm-wiki/ingest
                 (with-agent
                   context
                   launches
                   (fn [inner]
                     (let [{:keys [identifier]}
                             (llm-wiki/new-note
                               inner
                               {:title "Gamma",
                                :parent "1",
                                :body "See [Alpha](denote:20240101T000000)."})]
                       (fs/write-text (wiki-path inner alpha)
                                      (str/replace
                                        (fs/read-text (wiki-path inner alpha))
                                        "Alpha body"
                                        (str "Alpha body, and [Gamma](denote:"
                                             identifier
                                             ")"))))
                     (is (= [] (:problems (llm-wiki/finish inner {}))))
                     "Filed Gamma under Alpha."))
                 source
                 {:date "2026-06-11"})
        launch (first @launches)
        [raw-name] (raw-files context)]
    (testing "the source is preserved under raw/"
      (is (re-matches #"\d{8}T\d{6}--notes\.txt" raw-name))
      (is (= "Raw source text." (slurp (raw-path context raw-name)))))
    (testing "pi is launched once, unattended, in the wiki root"
      (is (= 1 (count @launches)))
      (is (= "pi" (first (:argv launch))))
      (is (some #{"--print"} (:argv launch)))
      (is (= (get-in context [:silo :root]) (get-in launch [:opts :dir])))
      (is (= "" (get-in launch [:opts :in])))
      (is (re-matches #"denote-ingest-\d{8}T\d{9}-[0-9a-f]{8}"
                      (arg-after launch "--session-id"))))
    (testing "the message names the raw copy and its origin"
      (is (str/includes? (message launch) (str "Source: raw/" raw-name)))
      (is (str/includes? (message launch) (str "Origin: file:" source)))
      (is (not (str/includes? (message launch) "Read its text from"))))
    (testing "a wiki that is not the hub stays within itself"
      (is (str/includes? (arg-after launch "--append-system-prompt")
                         "do not read other silos")))
    (testing "what the agent changed is read off the wiki"
      (is (= :complete (:stopped result)))
      (is (= 1 (count (:created result))))
      (is (re-find #"==1=2--gamma\.md$" (first (:created result))))
      (is (= [alpha] (:updated result)))
      (is (= [] (:deleted result)))
      (is (= "Filed Gamma under Alpha." (:report result))))
    (testing "the new note links the raw copy"
      (is (str/includes? (fs/read-text (wiki-path context
                                                  (first (:created result))))
                         (str "](../raw/" raw-name ")"))))
    (testing "index and log are settled after the agent exits"
      (is (str/includes? (fs/read-text (wiki-path context "index.md")) "Gamma"))
      (let [log (log-text context)]
        (is (str/includes? log "## [2026-06-11] ingest | notes.txt"))
        (is (str/includes? log (str "- source: file:" source "\n")))
        (is (str/includes? log (str "- raw: raw/" raw-name "\n")))
        (is (str/includes? log "- status: complete\n"))
        (is (str/includes?
              log
              (str "- session: " (arg-after launch "--session-id") "\n")))
        (is (str/includes? log (str "- created: " (first (:created result)))))
        (is (str/includes? log (str "- updated: " alpha)))))
    (testing "the run directory is gone"
      (is (not (fs/exists? (get-in launch
                                   [:opts :env "DENOTE_LLM_WIKI_RUN"])))))
    (testing "the wiki is still clean"
      (is (= [] (:problems (llm-wiki/lint context {})))))))

(deftest ingest-finish-gate-test
  (let [context (clean-wiki-context)
        launches (atom [])
        gate (atom nil)
        result (llm-wiki/ingest
                 (with-agent context
                             launches
                             (fn [inner]
                               (llm-wiki/new-note
                                 inner
                                 {:title "Dangling",
                                  :body "See [x](denote:19990101T000000)."})
                               (reset! gate (llm-wiki/finish inner {}))
                               "I gave up."))
                 (source-file "text")
                 {})]
    (testing "finish reports the problems the run introduced, and only those"
      (is (= #{:broken-link} (set (map :check (:problems @gate)))))
      (is (every? #(str/includes? (:path %) "dangling") (:problems @gate))))
    (testing "an ingest that never passes the gate is incomplete"
      (is (= :incomplete (:stopped result)))
      (is (str/includes? (log-text context)
                         "- status: incomplete (agent did not finish)\n")))))

(deftest ingest-handoff-and-resume-test
  (let [context (make-context)
        source (source-file "A long source.")
        launches (atom [])
        first-run (llm-wiki/ingest
                    (with-agent context
                                launches
                                (fn [inner]
                                  (file-pair! inner "Part one")
                                  (llm-wiki/finish
                                    inner
                                    {:remaining "Cover  part two\nand three."})
                                  "Stopped early."))
                    source
                    {})
        session (arg-after (first @launches) "--session-id")]
    (testing "a handoff closes the run as unfinished"
      (is (= :incomplete (:stopped first-run)))
      (is (= "Cover part two and three." (:remaining first-run)))
      (is (str/includes? (log-text context)
                         "- status: incomplete (handed off)\n"))
      (is (str/includes? (log-text context)
                         "- remaining: Cover part two and three.\n")))
    (let [second-run
            (llm-wiki/ingest
              (with-agent context launches (create-and-finish "Part two"))
              source
              {})
          launch (second @launches)]
      (testing "re-running resumes the same pi session with the handoff"
        (is (= session (arg-after launch "--session-id")))
        (is (str/includes? (message launch) "This source was ingested before"))
        (is (str/includes? (message launch) "Cover part two and three."))
        (is (str/includes? (message launch) "--part-one.md")))
      (testing "and can complete it"
        (is (= :complete (:stopped second-run)))
        (is (= 1 (count (raw-files context))))))
    (testing "a complete, unchanged source is skipped without an agent"
      (let [result (llm-wiki/ingest (no-agent context) source {})]
        (is (= :skipped (:stopped result)))
        (is (= 2 (count (re-seq #"\] ingest \| " (log-text context)))))))
    (testing "--fresh runs it again in a new session, reusing the raw copy"
      (let [result (llm-wiki/ingest
                     (with-agent context launches (create-and-finish "Again"))
                     source
                     {:fresh? true})
            launch (nth @launches 2)]
        (is (= :complete (:stopped result)))
        (is (not (str/includes? (message launch) "ingested before")))
        (is (= 1 (count (raw-files context))))))
    (testing "a changed source is ingested again, with the earlier notes named"
      (spit source "A long source, revised.")
      (bump-mtime! source)
      (let [result (llm-wiki/ingest
                     (with-agent context launches (create-and-finish "Revised"))
                     source
                     {})
            launch (nth @launches 3)]
        (is (= :complete (:stopped result)))
        (is (not= session (arg-after launch "--session-id")))
        (is (str/includes? (message launch)
                           "This source was ingested before"))))))

(deftest ingest-agent-failure-test
  (let [context (make-context)
        launches (atom [])
        result (llm-wiki/ingest
                 (with-agent context launches (fn [_] {:exit 1, :out ""}))
                 (source-file "text")
                 {})]
    (is (= :incomplete (:stopped result)))
    (is (str/includes? (log-text context)
                       "- status: incomplete (agent exited 1)\n")))
  (testing "a missing pi is a tool error naming the config key"
    (let [context (assoc-in (make-context)
                    [:config :tools :pi]
                    ["definitely-not-a-real-agent-xyz"])
          e (try (llm-wiki/ingest context (source-file "text") {})
                 (catch Exception e e))]
      (is (= :tool (:type (ex-data e))))
      (is (str/includes? (ex-message e) ":tools :pi")))))

(deftest ingest-launch-options-test
  (let [launches (atom [])
        ingest! (fn [context opts]
                  (reset! launches [])
                  (llm-wiki/ingest
                    (with-agent context launches (create-and-finish "Note"))
                    (source-file "text")
                    opts)
                  (first @launches))]
    (testing "an interactive ingest hands the terminal to pi"
      (let [launch (ingest! (make-context) {:interactive? true})]
        (is (not (some #{"--print"} (:argv launch))))
        (is (true? (get-in launch [:opts :inherit-io?])))))
    (testing "the model comes from the option, then the config"
      (is (nil? (arg-after (ingest! (make-context) {}) "--model")))
      (is (= "a/b"
             (arg-after
               (ingest! (assoc-in (make-context) [:config :agent :model] "a/b")
                        {})
               "--model")))
      (is (= "c/d"
             (arg-after
               (ingest! (assoc-in (make-context) [:config :agent :model] "a/b")
                        {:model "c/d"})
               "--model"))))
    (testing "the hub is told which other silos it may read"
      (let [context (make-context)
            client (fs/canonical (temp-dir))
            notes (fs/canonical (temp-dir))
            _ (.mkdirs (File. (str client "/wiki")))
            launch (ingest!
                     (-> context
                         (assoc-in [:config :default-llm-wiki-silo] :wiki)
                         (assoc :silos
                                  [(:silo context)
                                   {:name :acme,
                                    :root client,
                                    :path (str client "/wiki"),
                                    :llm-wiki true}
                                   {:name :diary, :path notes, :llm-wiki false}
                                   {:name :gone,
                                    :path "/no/such/dir",
                                    :llm-wiki false}]))
                     {})
            instructions (arg-after launch "--append-system-prompt")]
        (is (str/includes? instructions
                           (str "- acme (LLM wiki): notes in " client "/wiki")))
        (is (str/includes? instructions (str "- diary (notes): " notes)))
        (is (not (str/includes? instructions "gone")))
        (is (not (str/includes? instructions "do not read other silos")))))))

(deftest ingest-url-source-test
  (let [context (make-context)
        launches (atom [])
        url "https://example.com/article"]
    (with-redefs [source/prepare-source
                    (fn [_ input _] (fake-url-source input "Article text."))]
      (llm-wiki/ingest
        (with-agent context launches (create-and-finish "Article"))
        url
        {}))
    (let [[html extracted meta] (sort (.list (File. (root-path context
                                                               "raw"))))]
      (testing "the fetched page, its text, and its origin are kept"
        (is (str/ends-with? html "--article.html"))
        (is (= (str html ".extracted.txt") extracted))
        (is (= (str html ".meta.edn") meta))
        (is (= "<p>Article text.</p>" (slurp (raw-path context html))))
        (is (= "Article text." (slurp (raw-path context extracted)))))
      (testing "the agent is pointed at the extracted text"
        (is (str/includes? (message (first @launches))
                           (str "Read its text from raw/" extracted))))
      (testing "the log keeps the fetch fingerprint"
        (let [log (log-text context)]
          (is (str/includes? log (str "- source: " url "\n")))
          (is (str/includes? log "- source-etag: \"v1\"\n"))
          (is (str/includes? log (str "- source-final-url: " url "\n"))))))
    (testing "an unchanged page is skipped"
      (with-redefs [source/prepare-source
                      (fn [_ input _] (fake-url-source input "Article text."))]
        (is (= :skipped
               (:stopped (llm-wiki/ingest (no-agent context) url {}))))))))

(deftest ingest-pdf-source-test
  (let [context (make-context)
        launches (atom [])
        pdf (str (temp-dir) "/paper.pdf")]
    (spit pdf "%PDF-fake")
    (with-redefs [source/prepare-source
                    (fn [_ input _] (fake-pdf-source input "Paper text."))]
      (llm-wiki/ingest (with-agent context launches (create-and-finish "Paper"))
                       pdf
                       {}))
    (let [[pdf-name] (filter #(str/ends-with? % ".pdf") (raw-files context))]
      (is (= "%PDF-fake" (slurp (raw-path context pdf-name))))
      (is (= "Paper text."
             (slurp (raw-path context (str pdf-name ".extracted.txt")))))
      (is (str/includes?
            (message (first @launches))
            (str "Read its text from raw/" pdf-name ".extracted.txt"))))))

(deftest ingest-progress-test
  (let [context (make-context)
        lines (atom [])]
    (llm-wiki/ingest (with-agent (assoc context
                                   :on-progress #(swap! lines conj %))
                                 (atom [])
                                 (create-and-finish "Note"))
                     (source-file "text")
                     {})
    (is (= ["ingesting notes.txt" "updating index and log"] @lines))))

(deftest ingest-missing-source-test
  (let [e (try
            (llm-wiki/ingest (no-agent (make-context)) "/no/such/file.txt" {})
            (catch Exception e e))]
    (is (= :validation (:type (ex-data e))))))

;;; Query

(deftest query-test
  (let [context (clean-wiki-context)
        launches (atom [])
        answer "Alpha is covered in [Alpha](denote:20240101T000000)."
        result (llm-wiki/query
                 (with-agent context launches (fn [_] (str answer "\n")))
                 "What is alpha?"
                 {:save? true, :date "2026-06-12"})
        launch (first @launches)]
    (testing "the answer is the agent's reply" (is (= answer (:answer result))))
    (testing "the session cannot edit and takes the question as its message"
      (is (= "edit,write" (arg-after launch "--exclude-tools")))
      (is (some #{"--print"} (:argv launch)))
      (is (nil? (arg-after launch "--session-id")))
      (is (= "What is alpha?" (message launch))))
    (testing "--save files the answer under the first cited note"
      (is (re-find #"==1=2--what-is-alpha__answer\.md$" (:saved-path result)))
      (let [text (fs/read-text (wiki-path context (:saved-path result)))]
        (is (str/includes? text answer))
        (is (str/includes? text "- [alpha](denote:20240101T000000)\n")))
      (is (str/includes? (log-text context)
                         "## [2026-06-12] query | What is alpha?")))
    (testing "an interactive query has no answer to return"
      (is (nil? (:answer (llm-wiki/query
                           (with-agent context launches (fn [_] ""))
                           "And beta?"
                           {:interactive? true})))))
    (testing "a failing agent is a tool error"
      (let [e (try (llm-wiki/query
                     (with-agent context launches (fn [_] {:exit 1, :out ""}))
                     "Anything?"
                     {})
                   (catch Exception e e))]
        (is (= :tool (:type (ex-data e))))))))

;;; Deep lint

(deftest deep-lint-test
  (let [launches (atom [])
        report (:report (llm-wiki/deep-lint (with-agent (clean-wiki-context)
                                                        launches
                                                        (fn [_]
                                                          "- A contradicts B"))
                                            {}))]
    (is (= "- A contradicts B" report))
    (is (= "edit,write" (arg-after (first @launches) "--exclude-tools")))))
