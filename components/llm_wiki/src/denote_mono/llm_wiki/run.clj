(ns denote-mono.llm-wiki.run
  "State of one agent run. `denote llm-wiki ingest` starts a run, launches
  the agent with DENOTE_LLM_WIKI_RUN naming the run's directory, and reads
  the outcome back when the agent exits. The `denote llm-wiki` commands the
  agent calls find their run through that variable."
  (:require [clojure.edn :as edn]
            [denote-mono.filesystem.interface :as fs]))

(def env-var "DENOTE_LLM_WIKI_RUN")

(defn- state-path [dir] (str dir "/run.edn"))

(defn- finished-path [dir] (str dir "/finished.edn"))

(defn start!
  "Record STATE, a map, in a fresh run directory and return its path."
  [state]
  (let [dir (fs/temp-directory "denote-llm-wiki-run")]
    (fs/write-text (state-path dir) (pr-str state))
    dir))

(defn current
  "The run the process in CONTEXT belongs to, as its state plus :dir. Nil
  outside a run."
  [context]
  (when-let [dir (not-empty (get (:env context) env-var))]
    (when (fs/exists? (state-path dir))
      (assoc (edn/read-string (fs/read-text (state-path dir))) :dir dir))))

(defn finish!
  "Mark the run in DIR finished. REMAINING, when given, describes work the
  agent left undone."
  [dir remaining]
  (fs/write-text (finished-path dir) (pr-str {:remaining remaining})))

(defn outcome
  "{:remaining STR-or-nil} once the run in DIR was marked finished, else
  nil."
  [dir]
  (when (fs/exists? (finished-path dir))
    (edn/read-string (fs/read-text (finished-path dir)))))

(defn end!
  "Remove the run directory DIR."
  [dir]
  (doseq [path [(state-path dir) (finished-path dir) dir]]
    (fs/delete-file path)))
