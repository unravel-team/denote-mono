(ns denote-mono.cli.llm-wiki-test
  "CLI-level tests for llm-wiki. pi is replaced by a stand-in that plays
  the agent through the same `denote` commands a real session would run."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [denote-mono.cli.core :as cli]
            [denote-mono.filesystem.interface :as fs]
            [denote-mono.llm-wiki.source :as source]
            [denote-mono.process.interface :as process])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

(def ^:dynamic *harness* nil)
(def ^:dynamic *config-path* nil)
(def ^:dynamic *wiki-root* nil)
(def ^:dynamic *raw-source* nil)

(defn- temp-dir
  [prefix]
  (fs/canonical (str (Files/createTempDirectory prefix
                                                (make-array FileAttribute 0)))))

(defn- cli-fixture
  [f]
  (let [notes (temp-dir "denote-llm-wiki-notes")
        wiki (temp-dir "denote-llm-wiki-wiki")
        wiki-notes (str wiki "/wiki")
        config-dir (temp-dir "denote-llm-wiki-config")
        config-path (str config-dir "/config.edn")
        source (str config-dir "/raw-source.txt")]
    (spit (str notes "/20240101T000000--alpha__clojure.org") "alpha")
    (spit source "Raw source text about alpha.")
    (.mkdirs (java.io.File. wiki-notes))
    (spit config-path
          (pr-str {:default-silo :notes,
                   :default-llm-wiki-silo :wiki,
                   :silos {:notes {:path notes},
                           :wiki {:path wiki, :llm-wiki true}}}))
    (binding [*harness* {:env {"EDITOR" "true", "HOME" config-dir},
                         :cwd "/elsewhere"}
              *config-path* config-path
              *wiki-root* wiki-notes
              *raw-source* source]
      (f))))

(use-fixtures :each cli-fixture)

(defn- run-cli
  [harness & args]
  (cli/run (into ["--config" *config-path*] args) harness))

(def ^:dynamic *launches* nil)

(defn- with-pi*
  "Call F with pi replaced by ACT. ACT gets `denote`, a fn that runs the
  CLI as the agent's shell would: in the wiki root, with the run's
  environment. It returns the agent's reply, or a full {:exit :out}."
  [act f]
  (let [real process/run
        launches (atom [])]
    (with-redefs [process/run
                    (fn
                      ([argv] (real argv))
                      ([argv opts]
                       (if (= "pi" (first argv))
                         (let [harness (-> *harness*
                                           (assoc :cwd (:dir opts))
                                           (update :env merge (:env opts)))
                               _ (swap! launches conj {:argv argv, :opts opts})
                               reply (act (fn [& args]
                                            (apply run-cli harness args)))]
                           (if (map? reply) reply {:exit 0, :out (str reply)}))
                         (real argv opts))))]
      (binding [*launches* launches] (f)))))

(defmacro ^:private with-pi [act & body] `(with-pi* ~act (fn [] ~@body)))

(defn- no-pi [_] (throw (ex-info "pi must not be launched" {})))

(defn- printed-value
  "The value on OUT's line labelled LABEL, e.g. \"Identifier\"."
  [out label]
  (second (re-find (re-pattern (str "(?m)^" label ": (.*)$")) out)))

(defn- body-file
  [text]
  (let [path (str (temp-dir "denote-llm-wiki-body") "/body.md")]
    (spit path text)
    path))

(defn- filing-agent
  "An agent that files a note titled TITLE and one linking to it, closes
  the ingest, and replies REPORT."
  [title report]
  (fn [denote]
    (let [first-note (denote "llm-wiki" "new"
                             "--title" title
                             "--keywords" "ml,notes"
                             "--body-file" (body-file (str title
                                                           " distilled.")))
          id (printed-value (:out first-note) "Identifier")
          second-note
            (denote "llm-wiki" "new"
                    "--title" (str title " detail")
                    "--parent" (printed-value (:out first-note) "Sequence")
                    "--body-file"
                      (body-file (str "Refines [" title "](denote:" id ").")))]
      (is (zero? (:exit first-note)) (:out first-note))
      (is (zero? (:exit second-note)) (:out second-note))
      (is (zero? (:exit (denote "llm-wiki" "finish"))))
      report)))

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
  [url]
  (let [content "Fetched CLI URL text."]
    (fake-source-record {:input url,
                         :kind :url,
                         :uri url,
                         :display-name "article",
                         :content content,
                         :body (.getBytes "<p>Fetched CLI URL text.</p>"
                                          "UTF-8"),
                         :content-type "text/html",
                         :fingerprint {:final-url url}})))

(deftest ingest-command
  (testing "ingest files notes through the agent and reports them"
    (let [{:keys [exit out]}
            (with-pi (filing-agent "Alpha" "Filed the source.")
                     (run-cli *harness* "llm-wiki" "ingest" *raw-source*))]
      (is (zero? exit) out)
      (is (re-find #"Created: \d{8}T\d{6}==1--alpha__ml_notes\.md" out))
      (is (re-find #"Created: \d{8}T\d{6}==1=1--alpha-detail\.md" out))
      (is (str/includes? out "Filed the source."))
      (is (str/includes? (slurp (str *wiki-root* "/index.md")) "Alpha"))
      (is (str/includes? (slurp (str *wiki-root* "/log.md"))
                         "- status: complete\n"))
      (is (zero? (:exit (run-cli *harness* "llm-wiki" "lint"))))))
  (testing "a complete, unchanged source is skipped without pi"
    (let [{:keys [exit out]}
            (with-pi no-pi
                     (run-cli *harness* "llm-wiki" "ingest" *raw-source*))]
      (is (zero? exit))
      (is (str/includes? out "Skipped"))))
  (testing "--fresh runs it again"
    (let [{:keys [exit out]}
            (with-pi
              (filing-agent "Beta" "Again.")
              (run-cli *harness* "llm-wiki" "ingest" *raw-source* "--fresh"))]
      (is (zero? exit))
      (is (str/includes? out "Again."))))
  (testing "a missing source is a validation error before any agent"
    (let [{:keys [exit]}
            (with-pi
              no-pi
              (run-cli *harness* "llm-wiki" "ingest" "/nope/missing.txt"))]
      (is (= 3 exit))))
  (testing "no SOURCE argument is a usage error"
    (let [{:keys [exit out]} (run-cli *harness* "llm-wiki" "ingest")]
      (is (= 2 exit))
      (is (str/includes? out "Usage")))))

(deftest ingest-unfinished
  (testing "an agent that never closes the ingest maps to the tool exit code"
    (let [{:keys [exit out]}
            (with-pi (fn [_] "I looked around.")
                     (run-cli *harness* "llm-wiki" "ingest" *raw-source*))]
      (is (= 5 exit))
      (is (str/includes? out "incomplete (agent did not finish)"))
      (is (str/includes? out "re-run"))))
  (testing "a handoff is reported with what remains"
    (let [{:keys [exit out]}
            (with-pi (fn [denote]
                       (is (zero? (:exit (denote "llm-wiki" "finish"
                                                 "--remaining"
                                                   "Second half."))))
                       "Stopped.")
                     (run-cli *harness* "llm-wiki" "ingest" *raw-source*))]
      (is (= 5 exit))
      (is (str/includes? out "Remaining: Second half.")))))

(deftest agent-commands
  (testing "finish holds the ingest open while the run's notes have problems"
    (with-pi
      (fn [denote]
        (let [{:keys [exit out]}
                (denote "llm-wiki" "new"
                        "--title" "Dangler"
                        "--body-file" (body-file
                                        "See [x](denote:19990101T000000)."))
              path (str (fs/canonical (str *wiki-root* "/.."))
                        "/"
                        (printed-value out "Created"))]
          (is (zero? exit))
          (is (re-matches #"wiki/\d{8}T\d{6}==1--dangler\.md"
                          (printed-value out "Created")))
          (is (str/includes? (slurp path) "](../raw/"))
          (let [{:keys [exit out]} (denote "llm-wiki" "finish")]
            (is (= 3 exit))
            (is (str/includes? out "broken-link"))
            (is (str/includes? out "Not finished")))
          (spit path
                (str/replace (slurp path) #"See \[x\]\([^)]*\)\." "Fixed."))
          (let [{:keys [exit out]} (denote "llm-wiki" "finish")]
            (is (zero? exit))
            (is (str/includes? out "Finished")))
          "Done."))
      (is (zero? (:exit
                   (run-cli *harness* "llm-wiki" "ingest" *raw-source*))))))
  (testing "new reads the body from stdin with --body-file -"
    (run-cli *harness* "llm-wiki" "lint" "--fix")
    (spit (str *wiki-root* "/../raw/paper.txt") "raw")
    (let [{:keys [exit out]} (binding [*in* (java.io.StringReader.
                                              "Body from stdin.")]
                               (run-cli *harness*
                                        "llm-wiki" "new"
                                        "--title" "Piped"
                                        "--source" "raw/paper.txt"
                                        "--body-file" "-"))]
      (is (zero? exit) out)
      (is (str/includes?
            (slurp (str *wiki-root* "/../" (printed-value out "Created")))
            "Body from stdin."))))
  (testing "outside an ingest, new needs a source and finish is refused"
    (is (= 3 (:exit (run-cli *harness* "llm-wiki" "new" "--title" "Bare"))))
    (let [{:keys [exit out]} (run-cli *harness* "llm-wiki" "finish")]
      (is (= 3 exit))
      (is (str/includes? out "Not inside an ingest"))))
  (testing "new without a title is a usage error"
    (is (= 2 (:exit (run-cli *harness* "llm-wiki" "new"))))))

(deftest session-mode
  (let [printed? (fn [harness & args]
                   (with-pi (fn [_] "ok")
                            (apply run-cli harness "llm-wiki" args)
                            (boolean (some #{"--print"}
                                           (:argv (last @*launches*))))))
        tty (assoc *harness* :tty? true)]
    (testing "ingest opens pi on a terminal and prints when piped"
      (is (false? (printed? tty "ingest" *raw-source*)))
      (is (true? (printed? *harness* "ingest" *raw-source*)))
      (is (true? (printed? tty "ingest" *raw-source* "--print"))))
    (testing "query prints unless asked for a session"
      (is (true? (printed? tty "query" "What?")))
      (is (false? (printed? *harness* "query" "What?" "--interactive"))))
    (testing "--model reaches pi"
      (with-pi (fn [_] "ok")
               (run-cli *harness* "llm-wiki" "query" "What?" "--model" "p/m")
               (is (some #{"p/m"} (:argv (last @*launches*))))))))

(deftest ingest-url-source
  (testing "URL ingest keeps the page and logs the URL"
    (let [url "https://example.com/article"
          {:keys [exit out]}
            (with-redefs [source/prepare-source (fn [_ input _]
                                                  (fake-url-source input))]
              (with-pi (filing-agent "URL Alpha" "Filed URL source.")
                       (run-cli *harness* "llm-wiki" "ingest" url)))]
      (is (zero? exit) out)
      (is (str/includes? out "Filed URL source."))
      (is (str/includes? (slurp (str *wiki-root* "/log.md"))
                         (str "- source: " url "\n")))
      (is (some #(str/ends-with? % "--article.html.extracted.txt")
                (.list (java.io.File. (str *wiki-root* "/../raw"))))))))

(deftest ingest-expands-home-source
  (testing "quoted ~/ paths pass CLI prevalidation and ingest normally"
    (let [{:keys [exit out]}
            (with-pi
              (filing-agent "Home" "Filed home source.")
              (run-cli *harness* "llm-wiki" "ingest" "~/raw-source.txt"))]
      (is (zero? exit))
      (is (str/includes? out "Filed home source.")))))

(deftest ingest-multiple-sources
  (let [source2 (str (temp-dir "denote-llm-wiki-src2") "/second.txt")
        titles (atom ["One" "Two"])
        agent (fn [denote]
                (let [title (first @titles)]
                  (swap! titles rest)
                  ((filing-agent title (str "Did " title ".")) denote)))]
    (spit source2 "Second source text.")
    (testing "several SOURCE arguments ingest sequentially, labeled per source"
      (let [{:keys [exit out]}
              (with-pi
                agent
                (run-cli *harness* "llm-wiki" "ingest" *raw-source* source2))]
        (is (zero? exit) out)
        (is (str/includes? out (str *raw-source* ":")))
        (is (str/includes? out (str source2 ":")))
        (is (str/includes? out "Did One."))
        (is (str/includes? out "Did Two."))))
    (testing "one bad source fails the batch before any agent"
      (let [{:keys [exit]} (with-pi no-pi
                                    (run-cli *harness*
                                             "llm-wiki"
                                             "ingest"
                                             *raw-source*
                                             "/nope/missing.txt"))]
        (is (= 3 exit))))
    (testing "an unfinished source fails the batch; later sources still run"
      (spit *raw-source* "Raw source text, revised.")
      (spit source2 "Second source text, revised.")
      (let [calls (atom 0)
            {:keys [exit out]}
              (with-pi
                (fn [denote]
                  (if (= 1 (swap! calls inc))
                    "Gave up."
                    ((filing-agent "Three" "Second done.") denote)))
                (run-cli *harness* "llm-wiki" "ingest" *raw-source* source2))]
        (is (= 5 exit))
        (is (str/includes? out "re-run"))
        (is (str/includes? out "Second done."))))))

(deftest ingest-progress
  (let [narration
          (fn [harness]
            (let [err (java.io.StringWriter.)]
              (binding [*err* err]
                (with-pi
                  (fn [_] "ok")
                  (run-cli harness "llm-wiki" "ingest" *raw-source* "--print")))
              (str err)))]
    (testing "on a terminal, progress is narrated on stderr"
      (is (str/includes? (narration (assoc *harness* :tty? true))
                         "ingesting raw-source.txt")))
    (testing "a tty on stderr alone narrates too (stdin piped, e.g. xargs)"
      (is (str/includes? (narration (assoc *harness* :stderr-tty? true))
                         "ingesting raw-source.txt")))
    (testing "piped output stays silent" (is (= "" (narration *harness*))))))

(deftest query-command
  (testing "query prints the answer"
    (let [{:keys [exit out]}
            (with-pi (fn [_] "Alpha is the root.\n")
                     (run-cli *harness* "llm-wiki" "query" "What is alpha?"))]
      (is (zero? exit))
      (is (= "Alpha is the root." out))))
  (testing "query --save files the answer and reports the path"
    (let [{:keys [exit out]} (with-pi (fn [_] "Alpha is the root.")
                                      (run-cli *harness*
                                               "llm-wiki" "query"
                                               "What is alpha?" "--save"))]
      (is (zero? exit))
      (is (str/includes? out "Saved: "))
      (let [saved (str/trim (subs out (+ (str/index-of out "Saved: ") 7)))]
        (is (str/includes? saved "what-is-alpha"))
        (is (.exists (java.io.File. (str *wiki-root* "/" saved)))))))
  (testing "an empty answer is a tool failure, not silent success"
    (let [{:keys [exit out]}
            (with-pi (fn [_] "")
                     (run-cli *harness* "llm-wiki" "query" "Anything?"))]
      (is (= 5 exit))
      (is (str/includes? out "empty reply"))))
  (testing "a failing agent is a tool failure"
    (let [{:keys [exit]} (with-pi
                           (fn [_] {:exit 1, :out ""})
                           (run-cli *harness* "llm-wiki" "query" "Anything?"))]
      (is (= 5 exit))))
  (testing "--save cannot be combined with a session"
    (let [{:keys [exit]} (with-pi no-pi
                                  (run-cli *harness*
                                           "llm-wiki"
                                           "query" "What?"
                                           "--save" "--interactive"))]
      (is (= 2 exit))))
  (testing "no QUESTION argument is a usage error"
    (is (= 2 (:exit (run-cli *harness* "llm-wiki" "query"))))))

(deftest lint-command
  (testing "an unscaffolded wiki has problems"
    (let [{:keys [exit out]} (run-cli *harness* "llm-wiki" "lint")]
      (is (= 3 exit))
      (is (str/includes? out "stale-index"))
      (is (str/includes? out "missing-scaffold: AGENTS.md"))))
  (testing "--fix repairs the scaffold and index"
    (let [{:keys [exit out]} (run-cli *harness* "llm-wiki" "lint" "--fix")]
      (is (zero? exit))
      (is (str/includes? out "Fixed: index.md"))
      (is (str/includes? out "Fixed: AGENTS.md"))))
  (testing "a repaired empty wiki is clean"
    (let [{:keys [exit out]} (run-cli *harness* "llm-wiki" "lint")]
      (is (zero? exit))
      (is (str/includes? out "OK"))))
  (testing "note problems are reported as check: path lines"
    (spit (str *wiki-root* "/20240105T000000==1--dangler.md")
          "Links to [x](denote:19990101T000000) only.\n")
    (let [{:keys [exit out]} (run-cli *harness* "llm-wiki" "lint")]
      (is (= 3 exit))
      (is (str/includes? out "broken-link"))
      (is (str/includes? out "missing-source"))))
  (testing "--deep appends the agent's report"
    (let [{:keys [exit out]} (with-pi
                               (fn [_] "No contradictions.")
                               (run-cli *harness* "llm-wiki" "lint" "--deep"))]
      (is (= 3 exit))
      (is (str/includes? out "No contradictions.")))))

(deftest silo-selection
  (testing "--silo naming a non-llm-wiki silo is a validation error"
    (let [{:keys [exit out]}
            (run-cli *harness* "--silo" "notes" "llm-wiki" "lint")]
      (is (= 3 exit))
      (is (str/includes? out "not an llm-wiki silo"))))
  (testing "no default and no flagged silo is a validation error"
    (let [config-path (str (temp-dir "denote-llm-wiki-config2") "/config.edn")
          _ (spit config-path
                  (pr-str {:default-silo :notes,
                           :silos {:notes {:path (temp-dir "notes2")}}}))
          {:keys [exit out]} (cli/run ["--config" config-path "llm-wiki" "lint"]
                                      *harness*)]
      (is (= 3 exit))
      (is (str/includes? out "No llm-wiki silo")))))

(deftest flat-layout-refused
  (testing "a wiki still in the flat layout is refused, not treated as empty"
    (let [flat (temp-dir "denote-llm-wiki-flat")
          _ (spit (str flat "/log.md") "# Log\n")
          {:keys [exit out]}
            (run-cli *harness* "--root" flat "llm-wiki" "lint")]
      (is (= 3 exit))
      (is (str/includes? out "old flat layout"))
      (is (str/includes? out (str flat "/wiki")))
      (is (not (.exists (java.io.File. (str flat "/wiki"))))))))

(deftest surface-tests
  (testing "unknown subcommand is a usage error"
    (let [{:keys [exit out]} (run-cli *harness* "llm-wiki" "bogus")]
      (is (= 2 exit))
      (is (str/includes? out "Usage"))))
  (testing "help mentions llm-wiki"
    (let [{:keys [out]} (run-cli *harness* "help")]
      (is (str/includes? out "llm-wiki ingest SOURCE"))))
  (testing "completions know the command and its options"
    (let [{:keys [out]} (run-cli *harness* "completions" "bash")]
      (is (str/includes? out "llm-wiki"))
      (is (str/includes? out "--deep"))
      (is (str/includes? out "--fresh"))
      (is (str/includes? out "--print"))
      (is (str/includes? out "finish")))))
