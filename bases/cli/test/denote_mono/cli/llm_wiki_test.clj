(ns denote-mono.cli.llm-wiki-test
  "CLI contracts backed by actual wiki files, with no agent subprocess."
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [denote-mono.cli.core :as cli]
            [denote-mono.filesystem.interface :as fs]
            [denote-mono.llm-wiki.source :as source]
            [denote-mono.process.interface :as process])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

(def ^:dynamic *root* nil)
(def ^:dynamic *source* nil)
(def ^:dynamic *harness* nil)

(defn- temp-dir
  []
  (fs/canonical (str (Files/createTempDirectory "denote-cli-wiki"
                                                (make-array FileAttribute 0)))))

(use-fixtures :each
              (fn [f]
                (let [root (temp-dir)
                      src (str root "/source.txt")]
                  (spit src "A source about attention.")
                  (spit (str root "/config.edn")
                        (pr-str {:default-llm-wiki-silo :wiki,
                                 :silos {:wiki {:path (str root "/brain"),
                                                :llm-wiki true}}}))
                  (binding [*root* root
                            *source* src
                            *harness*
                              {:env {"HOME" root}, :cwd root, :tty? false}]
                    (f)))))

(defn- command
  [& args]
  (cli/run (into ["--config" (str *root* "/config.edn") "llm-wiki"] args)
           *harness*))

(defn- value!
  [& args]
  (let [result (apply command args)]
    (is (= 0 (:exit result)) (:out result))
    (edn/read-string (:out result))))

(defn- body-file
  [body]
  (let [path (str *root* "/body.md")]
    (spit path body)
    path))

(deftest portable-source-lifecycle
  (let [note
          (value! "new" "--title" "Portable" "--source" "https://example.org")
        id (:identifier note)
        ref "file:~/source.txt"]
    (value! "update" id "--body-file" (body-file "First") "--source" ref)
    (value! "update" id "--body-file" (body-file "Next"))
    (is (str/includes? (:out (command "read" id)) ref))
    (is (zero? (:exit (command "index"))))
    (is (not (str/includes? (:out (command "lint")) ref)))
    (fs/delete-file *source*)
    (let [lint (command "lint")]
      (is (= 3 (:exit lint)))
      (is (str/includes? (:out lint) "external-source-unavailable")))))

(deftest migrate-sources-preserves-note
  (let [{:keys [path]}
          (value! "new" "--title" "Old" "--source" "https://example.org")
        file (str *root* "/brain/" path)
        before (str (slurp file)
                    "- [keep label](file:/old/home/source.txt)\r\n"
                      "- [absent](file:/old/home/missing.txt)\r\n"
                    "- [another](file:/old/home2/file.txt)\r\n"
                      "## Later\r\n[body](file:/old/home/source.txt)")
        migrate #(command "migrate-sources" "--old-home" "/old/home" %)]
    (spit file before)
    (is (not (zero? (:exit
                      (command "migrate-sources" "--old-home" "/old/home")))))
    (is (not (zero? (:exit (command "migrate-sources"
                                    "--old-home" "/old/home"
                                    "--dry-run" "--apply")))))
    (let [preview (migrate "--dry-run")]
      (is (zero? (:exit preview)))
      (is (= {"file:~/missing.txt" false, "file:~/source.txt" true}
             (into {}
                   (map (juxt :to :available))
                   (:changes (edn/read-string (:out preview)))))))
    (is (= before (slurp file)))
    (is (zero? (:exit (migrate "--apply"))))
    (is (= (-> before
               (str/replace "[keep label](file:/old/home/"
                            "[keep label](file:~/")
               (str/replace "[absent](file:/old/home/" "[absent](file:~/"))
           (slurp file)))))

(deftest explicit-ingest-lifecycle
  (let [start (value! "start" *source*)
        id (:id start)
        raw (:raw start)
        body (body-file "Attention explains focus.")]
    (testing "source is preserved and readable across independent calls"
      (is (= "A source about attention." (:out (command "read" raw))))
      (is (= :open (:status (value! "status" "--run" id))))
      (is (= 3 (:exit (command "start" *source*)))))
    (let [top (value! "new" "--title" "Attention" "--run" id "--body-file" body)
          child (value! "new"
                        "--title" "Focus"
                        "--run" id
                        "--parent" (:sequence top)
                        "--body-file" (body-file "A focused refinement."))
          top-id (:identifier top)
          child-id (:identifier child)
          before (:out (command "read" top-id))]
      (is (= "1" (:sequence top)))
      (is (= "1=1" (:sequence child)))
      (value! "link" top-id "--to" child-id)
      (value! "link" child-id "--to" top-id)
      (let [linked (:out (command "read" top-id))]
        (value! "link" top-id "--to" child-id)
        (is (= linked (:out (command "read" top-id)))))
      (value! "update" top-id
              "--run" id
              "--body-file"
                (body-file (str "Revised focus. [Focus](denote:" child-id ")")))
      (let [after (:out (command "read" top-id))]
        (is (= (second (re-find #"(?s)\A(---.*?---\n)" before))
               (second (re-find #"(?s)\A(---.*?---\n)" after))))
        (is (str/includes? after (str "../" raw)))
        (is (str/includes? after "Revised focus.")))
      (let [finished (value! "finish" "--run" id)
            log (:out (command "read" "wiki/log.md"))]
        (is (= :complete (:status finished)))
        (is (= 2 (count (get-in finished [:changes :created]))))
        (value! "finish" "--run" id)
        (is (= log (:out (command "read" "wiki/log.md"))))
        (is (str/includes? log (str "run: " id)))
        (is (= "complete" (:status (value! "history" *source*)))))
      (is (= 3 (:exit (command "new" "--title" "Closed" "--run" id))))
      (is (str/includes? (:out (command "read" "wiki/index.md")) "Attention"))
      (is (= 0 (:exit (command "lint")))))))

(deftest finish-gate-and-handoff
  (let [id (:id (value! "start" *source*))
        n (value! "new"
                  "--title" "Broken"
                  "--run" id
                  "--body-file" (body-file
                                  "[Missing](denote:19990101T000000)"))]
    (is (= 3 (:exit (command "finish" "--run" id))))
    (is (= :open (:status (value! "status" "--run" id))))
    (value! "update" (:identifier n)
            "--run" id
            "--body-file" (body-file "Repaired."))
    (is (= :complete (:status (value! "finish" "--run" id))))
    (let [next-id (:id (value! "start" *source*))]
      (is (= :incomplete
             (:status (value! "finish"
                              "--run" next-id
                              "--remaining" "Read final chapter"))))
      (let [continued (value! "start" *source*)]
        (is (= "Read final chapter" (get-in continued [:previous :remaining])))
        (value! "finish"
                "--run" (:id continued)
                "--remaining" "Still pending")))))

(deftest mutation-boundaries-and-explicit-provenance
  (is (= 0 (:exit (command "index"))))
  (is (= 3 (:exit (command "finish"))))
  (is (= 3 (:exit (command "new" "--title" "No sources"))))
  (is (= 3 (:exit (command "read" "../source.txt"))))
  (is (= 3
         (:exit (command "new"
                         "--title" "Escape"
                         "--source" (str "raw/../../source.txt")))))
  (is (= 3
         (:exit (command "update" "wiki/index.md"
                         "--body-file" (body-file "bad")))))
  (let [base (value! "new"
                     "--title" "Base"
                     "--source" "https://example.com/source"
                     "--body-file" (body-file "Base claim."))
        answer (value! "new"
                       "--title" "An answer"
                       "--source" (str "denote:" (:identifier base))
                       "--parent" (:sequence base)
                       "--body-file" (body-file
                                       "An agent supplied this answer."))]
    (is (str/includes? (:out (command "read" (:identifier answer)))
                       (str "denote:" (:identifier base))))
    (is (= 3
           (:exit (command "link" (:identifier base)
                           "--to" "19990101T000000"))))
    (is (= 3
           (:exit (command "new"
                           "--title" "Bad citation"
                           "--source" "denote:19990101T000000")))))
  (value! "log"
          "--operation" "query"
          "--title" "Question\n## forged"
          "--detail" "One\n- status: complete")
  (let [log (:out (command "read" "wiki/log.md"))]
    (is (= 1 (count (re-seq #"(?m)^## " log)))))
  (is (= 3 (:exit (command "log" "--operation" "ingest" "--title" "Forged"))))
  (doseq [args [["ingest" *source*] ["query" "Q"] ["lint" "--deep"]
                ["start" *source* "--model" "p/m"]]]
    (is (= 2 (:exit (apply command args)))))
  (is (= 0 (:exit (command "lint" "--fix")))))

(deftest url-and-pdf-source-bookkeeping
  (let [url "https://example.com/article"]
    (with-redefs [source/fetch-url (fn [_ _]
                                     {:status 200,
                                      :content-type "text/html",
                                      :body (.getBytes "<p>Useful prose</p>"
                                                       "UTF-8")})]
      (let [record (value! "start" url)]
        (is (str/includes? (:out (command "read" (:extracted record)))
                           "Useful prose"))
        (value! "finish" "--run" (:id record)))))
  (let [pdf (str *root* "/paper.pdf")]
    (spit pdf "%PDF-test")
    (let [real-run process/run]
      (with-redefs [process/run (fn [argv opts]
                                  (if (= "pdftotext" (first argv))
                                    {:exit 0, :out "Extracted PDF content"}
                                    (real-run argv opts)))]
        (let [record (value! "start" pdf)]
          (is (= "Extracted PDF content"
                 (:out (command "read" (:extracted record)))))
          (value! "finish" "--run" (:id record)))))))

(deftest owner-written-provenance-survives-update
  (is (= 0 (:exit (command "index"))))
  (let [path (str *root* "/brain/wiki/20240101T000000==1--owner.md")]
    (spit
      path
      "---\ntitle: Owner\nidentifier: 20240101T000000\n---\n\nOwner text.\n\n## Sources\n\n- Written by hand.\n")
    (value! "update" "20240101T000000"
            "--body-file" (body-file "Owner revision."))
    (is (str/includes? (:out (command "read" "20240101T000000"))
                       "- Written by hand."))))

(deftest raw-captures-are-immutable
  (let [first-run (value! "start" *source*)
        raw (:raw first-run)
        mtime (.lastModified (java.io.File. *source*))]
    (value! "finish" "--run" (:id first-run))
    (spit *source* "A revised source.")
    (.setLastModified (java.io.File. *source*) mtime)
    (let [next-run (value! "start" *source*)]
      (is (not= raw (:raw next-run)))
      (is (= "A source about attention." (:out (command "read" raw))))
      (is (= "A revised source." (:out (command "read" (:raw next-run)))))
      (value! "finish" "--run" (:id next-run)))))

(deftest silo-and-path-guards
  (is (= 3 (:exit (command "--silo" "unknown" "index"))))
  (is (= 0 (:exit (command "index"))))
  (let [outside (str *root* "/outside.txt")
        link (.toPath (java.io.File. (str *root* "/brain/raw/escape.txt")))]
    (spit outside "outside")
    (Files/createDirectories (.getParent link) (make-array FileAttribute 0))
    (Files/createSymbolicLink link
                              (.toPath (java.io.File. outside))
                              (make-array FileAttribute 0))
    (is (= 3 (:exit (command "read" "raw/escape.txt"))))))
