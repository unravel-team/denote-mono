(ns denote-mono.llm-wiki.agent
  "Launch the pi coding agent over an LLM wiki. The agent works in the wiki
  root with its own tools; this namespace only decides how it is started."
  (:require [denote-mono.llm-wiki.raw :as raw]
            [denote-mono.process.interface :as process]))

(defn argv
  "The command line that starts pi. OPTS: :instructions (appended to the
  system prompt), :message (the first user message), :model, :session (an
  exact session id, created when missing and resumed otherwise),
  :read-only? (no edit or write tool), :interactive? (a terminal session
  instead of one printed reply)."
  [context {:keys [instructions message model session read-only? interactive?]}]
  (let [model (or model (get-in context [:config :agent :model]))]
    (-> (vec (get-in context [:config :tools :pi] ["pi"]))
        (into (when model ["--model" model]))
        (into (when session ["--session-id" session]))
        (into (when read-only? ["--exclude-tools" "edit,write"]))
        (into ["--append-system-prompt" instructions])
        (into (when-not interactive? ["--print"]))
        ;; Everything after -- is the message, even when it starts with a
        ;; dash.
        (into ["--" message]))))

(defn launch
  "Start pi in the wiki root and wait for it. An interactive run takes
  over the terminal; otherwise the reply is captured and pi narrates on
  stderr. ENV is added to the agent's environment. Returns
  {:exit N :out STR}. Throws ex-info {:type :tool} when pi is missing."
  [context opts env]
  (let [command (argv context opts)
        ;; Tests substitute :run-process to play the agent's part.
        run (or (:run-process context) process/run)
        result (run
                 command
                 (if (:interactive? opts)
                   {:dir (raw/wiki-root context), :env env, :inherit-io? true}
                   {:dir (raw/wiki-root context),
                    :env env,
                    ;; An empty stdin: pi must not wait on, or
                    ;; swallow, whatever this process was piped.
                    :in "",
                    :inherit-err? true}))]
    (when (= :missing-binary (:error result))
      (throw (ex-info (str "Could not run the agent `"
                           (first command)
                           "`: install pi or set :tools :pi in the config")
                      {:type :tool, :command (first command)})))
    result))
