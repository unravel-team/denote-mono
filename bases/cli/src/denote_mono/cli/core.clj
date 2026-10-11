(ns denote-mono.cli.core
  "Thin CLI entry point composing denote-mono component interfaces.
  Handlers return {:exit CODE :out STRING}; printing and System/exit live
  only in -main."
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.pprint :as pprint]
            [clojure.string :as str]
            [clojure.tools.cli :as tools-cli]
            [denote-mono.cli.completions :as completions]
            [denote-mono.config.interface :as config]
            [denote-mono.editor.interface :as editor]
            [denote-mono.filename.interface :as filename]
            [denote-mono.filesystem.interface :as fs]
            [denote-mono.llm-wiki.interface :as llm-wiki]
            [denote-mono.note.interface :as note]
            [denote-mono.process.interface :as process]
            [denote-mono.rename.interface :as rename]
            [denote-mono.search.interface :as search]
            [denote-mono.sequence.interface :as sequence]
            [denote-mono.silo.interface :as silo])
  (:gen-class))

(def exit-codes
  {:success 0,
   :failure 1,
   :usage 2,
   :validation 3,
   :collision 4,
   :tool 5,
   :no-match 6})

(def help-text
  "denote - Denote-style note management from the command line

Usage: denote [GLOBAL-OPTIONS] COMMAND [OPTIONS]

Global options:
  --silo NAME      Operate on the named silo
  --root PATH      Operate on an explicit root directory
  --config PATH    Use a specific config file
  --version        Print version and exit

--silo, --root, and --config are accepted before or after the command;
the value given after the command wins.

Commands:
  init             Create a first-run config and notes directory
                   (--path --name --llm-wiki-path --print --force)
  find [QUERY]     Find notes (filters: --match --keyword --signature
                   --title --id; output: --sort --json --edn --print0).
                   On a terminal fzf selects interactively: Enter opens
                   the selection in $EDITOR, Ctrl-P prints it instead
  grep QUERY       Search note contents (rg-accelerated when available).
                   On a terminal fzf selects: Enter opens, Ctrl-P prints
  backlinks ID|F   Notes linking to the given note
  links FILE_OR_ID Outgoing denote: links of a note
  rename FILE      Rename any file into Denote form (--title --keyword
                   --signature --id --date --front-matter MODE
                   --break-links --dry-run --yes)
  new              Create a note (--title --keyword --signature --id
                   --date --type --subdir --dry-run --reuse-empty)
  seq next parent|child SEQ|sibling SEQ
  seq new parent|child SEQ|sibling SEQ [new options]
  seq list [SEQ] [--depth N]
  seq tree [SEQ] [--depth N]
  seq convert FILE... --to SCHEME [--dry-run --yes]
  seq reparent FILE PARENT-FILE [--recursive --dry-run --yes]
  seq as-parent FILE [--dry-run]
  llm-wiki ingest SOURCE...  Distill source files or URLs into the LLM wiki
                           in a pi session (--print --fresh)
  llm-wiki query QUESTION  Answer a question from the LLM wiki (--save)
  llm-wiki lint            Check LLM wiki health (--fix --deep)
  llm-wiki new             Create a wiki note (for the agent: --title
                           --keywords --parent --source --body-file)
  llm-wiki finish          Close an ingest from inside its pi session
  silo list        List configured silos
  silo path [NAME] Print the path of a silo
  silo doctor      Check that configured silos exist
  silo new NAME    Add a silo to the config and create it
                   (--path DIR --llm-wiki)
  config show      Print the effective config as EDN (--json)
  config path      Print the config file path
  doctor           Check config, silos, tools, and editor
                   (--fix creates missing silo directories)
  completions SH   Print a completion script for bash, zsh, or fish
  help [TOPIC]     Show this text, a topic, or a command's --help

Configuration:
  Run 'denote init' for first-run setup: it writes config.edn under
  $XDG_CONFIG_HOME/denote-mono (~/.config/denote-mono by default) and
  creates the notes directory. 'denote config show' prints the
  effective settings; 'denote doctor' checks the whole setup.

Topic help: denote help config|silos|links|sequences")

(def ^:private help-topics
  "Static texts for `denote help TOPIC`. Command names take precedence
  at dispatch, so topics must not shadow a command in command-spec."
  {"config"
   "The config file lives at $XDG_CONFIG_HOME/denote-mono/config.edn
(~/.config/denote-mono/config.edn when XDG_CONFIG_HOME is unset).
'denote init' writes it and creates the notes directory; every other
knob is documented inside the file as commented-out defaults, and
'denote config show' prints the effective config, defaults included.

A minimal config names your note directories (\"silos\"):

  {:default-silo :notes
   :silos {:notes {:path \"~/Documents/notes\"}
           :work {:path \"~/work/notes\"}}}

Flag a silo with :llm-wiki true to use it with the llm-wiki commands.
'denote config path' prints the file's location.",
   "silos"
   "A silo is one directory of notes; the config can name several, and
every command operates on exactly one of them.

Selection order for a command:
  1. --silo NAME    the named silo
  2. --root PATH    an explicit directory, configured or not
  3. the silo containing the current working directory
  4. :default-silo from the config

llm-wiki commands resolve the same way, but only among silos flagged
:llm-wiki true, falling back to :default-llm-wiki-silo. Such a silo's
:path holds two folders: wiki/ for the notes and raw/ for a copy of
every ingested source.

  denote silo list          name and path of every silo
  denote silo path [NAME]   print one path (default silo if omitted)
  denote silo doctor        check that the directories exist
  denote silo new NAME --path DIR [--llm-wiki]
                            add a silo to the config file and create its
                            directory; --llm-wiki makes it an LLM wiki",
   "links"
   "Notes link to each other by identifier:

  [[denote:ID][text]]   org
  [text](denote:ID)     markdown

  denote links FILE_OR_ID       outgoing links of a note
  denote backlinks FILE_OR_ID   notes pointing at it

Renaming a note's identifier refuses to break existing backlinks
unless you pass --break-links (the guard applies only inside a
configured silo).",
   "sequences"
   "Sequence signatures (1, 1=1, 1=2=1, ...) order notes into a
Folgezettel tree: children refine their parents.

  denote seq new parent --title \"Project X\"      => 1
  denote seq new child 1 --title \"Design\"        => 1=1
  denote seq new sibling 1=1 --title \"Planning\"  => 1=2
  denote seq next child 1        print the next free slot
  denote seq list [SEQ]          flat listing (--depth N)
  denote seq tree [SEQ]          indented tree (--depth N)
  denote seq reparent FILE PARENT-FILE   move under a parent note (--recursive)
  denote seq convert FILE... --to SCHEME
  denote seq as-parent FILE      give a note a new top-level sequence

Schemes: numeric (default), alphanumeric, alphanumeric-delimited.
Batch mutations print their plan and require --yes."})

(def ^:private context-options
  "Silo/root/config selection, accepted both before and after the
  command. Appended to every context-using command's option table so the
  subcommand position parses (and shows up in its --help); the
  subcommand-position value wins over the global one."
  [[nil "--silo NAME" "Silo name"] [nil "--root PATH" "Explicit root directory"]
   [nil "--config PATH" "Config file path"]])

(def ^:private global-options
  (into context-options
        [[nil "--version" "Print version and exit"]
         ["-h" "--help" "Show help"]]))

(defn- version-string
  "Version embedded at build time (see build.clj); \"dev\" when running
  from source."
  []
  (str "denote "
       (or (some-> (io/resource "denote_mono/version.txt")
                   slurp
                   str/trim)
           "dev")))

(def ^:private find-options
  (into [[nil "--match REGEX" "Filter by basename regex"]
         [nil "--keyword KW" "Filter by keyword"]
         [nil "--signature SIG" "Filter by exact signature"]
         [nil "--title REGEX" "Filter by title regex"]
         [nil "--id ID" "Filter by identifier"]
         [nil "--sort KEY" "Sort key" :default "identifier"]
         [nil "--json" "JSON-lines output"] [nil "--edn" "EDN output"]
         [nil "--print0" "NUL-delimited output"]]
        context-options))

(def ^:private rename-options
  (into [[nil "--title TITLE" "New title; empty string removes"]
         [nil "--keyword KW" "Keyword (repeatable); a single empty removes all"
          :assoc-fn (fn [m k v] (update m k (fnil conj []) v))]
         [nil "--signature SIG" "New signature; empty string removes"]
         [nil "--id ID" "New identifier"]
         [nil "--date DATE" "Date for generated identifier and front matter"]
         [nil "--front-matter MODE" "sync, update-existing, add, or none"
          :parse-fn keyword]
         [nil "--dry-run" "Print the plan without applying it"]
         [nil "--break-links" "Allow identifier changes that break backlinks"]
         [nil "--yes" "Apply without confirmation"]]
        context-options))

(def ^:private new-options
  (into
    [[nil "--title TITLE" "Note title"]
     [nil "--keyword KW" "Keyword (repeatable)" :assoc-fn
      (fn [m k v] (update m k (fnil conj []) v))]
     [nil "--signature SIG" "Signature"] [nil "--id ID" "Explicit identifier"]
     [nil "--date DATE" "Creation date, e.g. \"2024-12-09 10:55:50\""]
     [nil "--type TYPE" "org, markdown-yaml, markdown-toml, or text" :parse-fn
      keyword] [nil "--subdir PATH" "Subdirectory inside the silo"]
     [nil "--dry-run" "Print the planned path without creating"]
     [nil "--reuse-empty" "Reuse an existing empty file"]]
    context-options))

(def ^:private init-options
  ;; No --silo/--root here: init creates the config those flags select
  ;; against. --config picks where the file is written.
  [[nil "--path DIR" "Notes directory for the first silo"]
   [nil "--name NAME" "Silo name" :default "notes"]
   [nil "--llm-wiki-path DIR" "Also configure an LLM wiki silo at DIR"]
   [nil "--print" "Print the config text instead of writing it"]
   [nil "--force" "Overwrite an existing config file"]
   [nil "--config PATH" "Config file path"]])

(defn- prompt-line
  "Prompt on stderr (stdout stays clean for command output) and read one
  line from stdin; blank input or EOF takes DEFAULT."
  [message default]
  (binding [*out* *err*]
    (print (str message (when default (str " [" default "]")) ": "))
    (flush))
  (let [line (read-line)] (if (str/blank? line) default line)))

(defn- prompt-init-options
  "Fill in missing init options interactively. Only called on a terminal;
  non-tty runs must pass --path instead."
  [options]
  (let [path (prompt-line "Notes directory" "~/Documents/notes")
        silo-name (prompt-line "Silo name" (:name options))
        wiki? (= "y"
                 (some-> (prompt-line "Set up an LLM wiki silo? (y/n)" "n")
                         str/lower-case))
        wiki-path (if wiki?
                    (prompt-line "LLM wiki directory" "~/Documents/llm-wiki")
                    (:llm-wiki-path options))]
    (assoc options
      :path path
      :name silo-name
      :llm-wiki-path wiki-path)))

(defn- init-config
  "Run the init plan: print it, refuse to clobber without --force, or
  apply it."
  [plan options]
  (cond (:print options) {:exit (exit-codes :success), :out (:config-text plan)}
        (and (.isFile (io/file (:config-path plan))) (not (:force options)))
          {:exit (exit-codes :validation),
           :out (str "Config already exists at "
                     (:config-path plan)
                     "; pass --force to overwrite")}
        :else (do (config/init-apply! plan)
                  {:exit (exit-codes :success),
                   :out (str "Wrote " (:config-path plan)
                             "\nCreated " (str/join ", " (:dirs plan)))})))

(defn- handle-init
  "First-run setup. Runs before config loading on purpose: it must work
  with no config file and with a broken one."
  [global-opts harness args]
  (let [{:keys [options errors]} (tools-cli/parse-opts args init-options)]
    (if errors
      {:exit (exit-codes :usage), :out (str/join "\n" errors)}
      (let [options (if (and (nil? (:path options)) (:tty? harness))
                      (prompt-init-options options)
                      options)]
        (if (nil? (:path options))
          {:exit (exit-codes :usage),
           :out (str "Usage: denote init --path DIR [--name NAME]"
                     " [--llm-wiki-path DIR] [--print] [--force]")}
          (init-config (config/init-plan
                         {:config-path (or (:config options)
                                           (:config global-opts)
                                           (config/config-path (:env harness))),
                          :silo-name (:name options),
                          :silo-path (:path options),
                          :llm-wiki-path (:llm-wiki-path options),
                          :env (:env harness)})
                       options))))))

(defn- load-validated-config
  [global-opts env]
  (-> (config/load-config {:path (:config global-opts), :env env})
      config/validate))

(defn- make-context
  [global-opts {:keys [env cwd tty?]}]
  (let [cfg (load-validated-config global-opts env)]
    {:config cfg,
     :silo
     (silo/resolve-silo cfg (select-keys global-opts [:silo :root]) cwd env),
     :env env,
     :cwd cwd,
     :tty? tty?}))

(defn- merge-context-opts
  "Overlay the subcommand-position --silo/--root/--config onto the
  global-position ones; the subcommand position wins."
  [global-opts options]
  (merge global-opts (select-keys options [:silo :root :config])))

(defn- note-for-wire
  "Shape a note record for JSON/EDN output: absolute path plus
  serializable metadata, with no relative-path field."
  [note]
  (-> (search/note->wire note)
      (dissoc :relative-path)))

(defn- render-notes
  [notes {:keys [json edn print0]}]
  (cond json (str/join "\n" (map #(json/write-str (note-for-wire %)) notes))
        edn (str/join "\n" (map #(pr-str (note-for-wire %)) notes))
        ;; NUL terminates EVERY record (find -print0 semantics), so
        ;; consumers like xargs -0 never see a stray trailing byte.
        print0 (apply str (map #(str (:path %) "\u0000") notes))
        :else (str/join "\n" (map :path notes))))

(defn- interactive-tty?
  "Best-effort check that this process is attached to an interactive
  terminal. On JDK 22+ System/console returns a console even when
  redirected, so consult isTerminal (reflectively: it does not exist on
  older JDKs, where a non-nil console already means interactive)."
  []
  (let [console (System/console)]
    (boolean (and console
                  (let [is-terminal (try (.getMethod java.io.Console
                                                     "isTerminal"
                                                     (into-array Class []))
                                         (catch NoSuchMethodException _ nil))]
                    (if is-terminal
                      (.invoke ^java.lang.reflect.Method is-terminal
                               console
                               (object-array 0))
                      true))))))

(def ^:private print-key
  "fzf key that prints the selection instead of opening it."
  "ctrl-p")

(defn- fzf-selector?
  "True when the configured selector is fzf itself (rather than an
  arbitrary line filter), i.e. it understands --multi and --expect."
  [argv]
  (str/includes? (last (str/split (first argv) #"/")) "fzf"))

(defn- run-selector
  "Interactively narrow CANDIDATES with the configured selector. Returns
  {:action :open|:print :chosen [lines]}, :cancelled when the user backed
  out, or :unavailable when the selector is not installed. Real fzf gets
  --multi and --expect so Enter opens and Ctrl-P prints; other selectors
  always report :open."
  [context candidates]
  (let [argv (get-in context [:config :tools :fzf] ["fzf"])]
    (if-not (process/available? (first argv))
      :unavailable
      (let [fzf? (fzf-selector? argv)
            argv (cond-> (vec argv)
                   fzf? (into ["--multi" (str "--expect=" print-key)]))
            {:keys [exit out error]}
              (process/run argv {:in (str (str/join "\n" candidates) "\n")})]
        (if (or error (not (zero? exit)))
          :cancelled
          (let [lines (str/split-lines out)
                [key chosen] (if fzf? [(first lines) (rest lines)] [nil lines])]
            {:action (if (= key print-key) :print :open),
             :chosen (vec (remove str/blank? chosen))}))))))

(defn- open-in-editor
  [context paths]
  (let [{:keys [exit]} (editor/open paths (assoc context :inherit-io? true))]
    {:exit (if (zero? exit) (exit-codes :success) (exit-codes :tool)),
     :out ""}))

(defn- interactive-output?
  "Selection engages only on a terminal and when no scripted output format
  was requested."
  [context {:keys [json edn print0]}]
  (boolean (and (:tty? context) (not (or json edn print0)))))

(defn- find-notes
  "Filter and sort notes; on a terminal narrow with the selector (Enter
  opens, Ctrl-P prints), otherwise print."
  [context options query]
  (let [filters (assoc (select-keys options
                                    [:match :keyword :signature :title :id])
                  :query query)
        notes (-> (search/list-notes context filters {})
                  (search/sort-notes (keyword (:sort options)) {}))]
    (cond (empty? notes) {:exit (exit-codes :no-match),
                          :out "No matching notes"}
          (not (interactive-output? context options))
            {:exit (exit-codes :success), :out (render-notes notes options)}
          :else (let [result (run-selector context (map :relative-path notes))]
                  (case result
                    :unavailable {:exit (exit-codes :success),
                                  :out (render-notes notes options)}
                    :cancelled {:exit (exit-codes :no-match),
                                :out "Selection cancelled"}
                    (let [{:keys [action chosen]} result
                          chosen-notes
                            (filterv (comp (set chosen) :relative-path) notes)]
                      (cond (empty? chosen-notes) {:exit (exit-codes :no-match),
                                                   :out "No matching notes"}
                            (= action :print) {:exit (exit-codes :success),
                                               :out (render-notes chosen-notes
                                                                  options)}
                            :else (open-in-editor context
                                                  (map :path
                                                    chosen-notes)))))))))

(defn- handle-find
  [global-opts harness args]
  (let [{:keys [options arguments errors]} (tools-cli/parse-opts args
                                                                 find-options)]
    (if errors
      {:exit (exit-codes :usage), :out (str/join "\n" errors)}
      (find-notes (make-context (merge-context-opts global-opts options)
                                harness)
                  options
                  (first arguments)))))

(defn- resolve-note-path
  "Resolve FILE-OR-ID to a note path: an identifier looks the note up in
  the silo, anything else is treated as a path."
  [context file-or-id]
  (if (filename/date-identifier? file-or-id)
    (or (:path (first (search/list-notes context {:id file-or-id} {})))
        (throw (ex-info (str "No note with identifier " file-or-id)
                        {:type :no-match})))
    file-or-id))

(defn- grep-notes
  [context query]
  (let [matches (search/grep context query {})
        lines (mapv #(str (:relative-path %) ":" (:line-number %) ":" (:line %))
                matches)]
    (cond (empty? matches) {:exit (exit-codes :no-match), :out "No matches"}
          (not (interactive-output? context nil)) {:exit (exit-codes :success),
                                                   :out (str/join "\n" lines)}
          :else (let [result (run-selector context lines)]
                  (case result
                    :unavailable {:exit (exit-codes :success),
                                  :out (str/join "\n" lines)}
                    :cancelled {:exit (exit-codes :no-match),
                                :out "Selection cancelled"}
                    (let [{:keys [action chosen]} result
                          by-line (zipmap lines matches)]
                      (cond (empty? chosen) {:exit (exit-codes :no-match),
                                             :out "No matches"}
                            (= action :print) {:exit (exit-codes :success),
                                               :out (str/join "\n" chosen)}
                            :else (open-in-editor context
                                                  (distinct
                                                    (keep (comp :path by-line)
                                                          chosen))))))))))

(defn- handle-grep
  [global-opts harness args]
  (let [{:keys [options arguments errors]}
          (tools-cli/parse-opts args context-options)
        query (first arguments)]
    (cond errors {:exit (exit-codes :usage), :out (str/join "\n" errors)}
          (nil? query) {:exit (exit-codes :usage),
                        :out "Usage: denote grep QUERY"}
          :else (grep-notes (make-context (merge-context-opts global-opts
                                                              options)
                                          harness)
                            query))))

(defn- handle-backlinks
  [global-opts harness args]
  (let [{:keys [options arguments errors]}
          (tools-cli/parse-opts args context-options)
        file-or-id (first arguments)]
    (cond errors {:exit (exit-codes :usage), :out (str/join "\n" errors)}
          (nil? file-or-id) {:exit (exit-codes :usage),
                             :out "Usage: denote backlinks FILE_OR_ID"}
          :else
            (let [context (make-context (merge-context-opts global-opts options)
                                        harness)
                  id (if (filename/date-identifier? file-or-id)
                       file-or-id
                       (or (filename/extract file-or-id :identifier)
                           (throw (ex-info (str file-or-id " has no identifier")
                                           {:type :validation}))))
                  notes (search/backlinks context id {})]
              (if (seq notes)
                {:exit (exit-codes :success),
                 :out (str/join "\n" (map :relative-path notes))}
                {:exit (exit-codes :no-match), :out "No backlinks"})))))

(defn- handle-links
  [global-opts harness args]
  (let [{:keys [options arguments errors]}
          (tools-cli/parse-opts args context-options)
        file-or-id (first arguments)]
    (cond errors {:exit (exit-codes :usage), :out (str/join "\n" errors)}
          (nil? file-or-id) {:exit (exit-codes :usage),
                             :out "Usage: denote links FILE_OR_ID"}
          :else
            (let [context (make-context (merge-context-opts global-opts options)
                                        harness)
                  path (resolve-note-path context file-or-id)
                  {:keys [notes identifiers]} (search/links context path {})]
              (if (seq identifiers)
                {:exit (exit-codes :success),
                 :out (str/join "\n" (map :relative-path notes))}
                {:exit (exit-codes :no-match), :out "No links"})))))

(defn- options->changes
  "Build the rename changes map from provided CLI options only: omitted
  options keep current components, explicit empty strings remove them."
  [options]
  (cond-> {}
    (contains? options :title) (assoc :title (:title options))
    (contains? options :keyword)
      (assoc :keywords (let [kws (:keyword options)] (if (= [""] kws) [] kws)))
    (contains? options :signature) (assoc :signature (:signature options))
    (contains? options :id) (assoc :identifier (:id options))
    (contains? options :date) (assoc :date (:date options))))

(defn- render-plan
  [{:keys [source destination content-change]}]
  (str source
       " -> "
       destination
       (when-let [actions (seq (:actions content-change))]
         (str "\n"
              (str/join "\n"
                        (for [{:keys [action component old-line new-line]}
                                actions]
                          (str "  " (name action)
                               " " (name component)
                               ": " (or new-line old-line))))))
       (when (:prepend content-change) "\n  prepend front matter")))

(defn- apply-batch-and-report
  "Apply rename PLANS and shape the outcome as an exit/out pair."
  [plans]
  (let [{:keys [applied failed pending]} (rename/apply-batch plans {})]
    (if failed
      {:exit (exit-codes :failure),
       :out (str "Applied " (count applied)
                 ", failed: " (:error failed)
                 ", pending " (count pending))}
      {:exit (exit-codes :success),
       :out (str "Renamed " (count applied) " file(s)")})))

(defn- guard-broken-links!
  "Refuse identifier changes that would break existing backlinks, unless
  --break-links was passed. Only applies inside a silo: outside there is
  no link graph to protect. Throws ex-info {:type :validation} naming the
  affected notes."
  [context plans options]
  (when-not (or (:break-links options) (nil? (:silo context)))
    (doseq [{:keys [source old new]} plans
            :let [old-id (:identifier old)]
            :when (and old-id (not= old-id (:identifier new)))]
      (when-let [linking (seq (search/backlinks context old-id {}))]
        (throw (ex-info (str source
                             " has " (count linking)
                             " backlink(s) to " old-id
                             "; pass --break-links to rename anyway:\n"
                               (str/join "\n" (map :relative-path linking)))
                        {:type :validation, :identifier old-id}))))))

(defn- rename-context
  "Context for renaming FILE. Rename is a plain file operation that works
  anywhere; the silo (when FILE sits inside a configured one) only scopes
  the backlink guard."
  [global-opts {:keys [env cwd tty?]} file]
  (let [cfg (load-validated-config global-opts env)
        silos (sort-by key (silo/all-silos cfg env))
        containing (some (fn [[_ s]] (when (silo/in-silo? file s) s)) silos)]
    {:config cfg, :silo containing, :env env, :cwd cwd, :tty? tty?}))

(defn- handle-rename
  [global-opts harness args]
  (let [{:keys [options arguments errors]} (tools-cli/parse-opts args
                                                                 rename-options)
        file (first arguments)]
    (cond
      errors {:exit (exit-codes :usage), :out (str/join "\n" errors)}
      (nil? file) {:exit (exit-codes :usage),
                   :out "Usage: denote rename FILE [OPTIONS]"}
      :else
        (let [context (rename-context (merge-context-opts global-opts options)
                                      harness
                                      file)
              plan (rename/plan-rename file
                                       (options->changes options)
                                       context
                                       {:front-matter (:front-matter options)})]
          (if (:dry-run options)
            {:exit (exit-codes :success), :out (render-plan plan)}
            (do (guard-broken-links! context [plan] options)
                (let [applied (rename/apply-plan (rename/validate-plan plan {})
                                                 {})]
                  {:exit (exit-codes :success),
                   :out
                   (str (:source applied) " -> " (:destination applied))})))))))

(defn- new-changes-from-options
  [options]
  (cond-> {}
    (:title options) (assoc :title (:title options))
    (:keyword options) (assoc :keywords (:keyword options))
    (:signature options) (assoc :signature (:signature options))
    (:id options) (assoc :identifier (:id options))
    (:date options) (assoc :date (:date options))
    (:type options) (assoc :type (:type options))
    (:subdir options) (assoc :subdir (:subdir options))))

(defn- handle-new
  [global-opts harness args]
  (let [{:keys [options errors]} (tools-cli/parse-opts args new-options)]
    (if errors
      {:exit (exit-codes :usage), :out (str/join "\n" errors)}
      (let [context (make-context (merge-context-opts global-opts options)
                                  harness)
            plan (note/plan-new (new-changes-from-options options) context {})]
        (if (:dry-run options)
          {:exit (exit-codes :success), :out (:path plan)}
          (let [created (note/create plan
                                     {:reuse-empty? (:reuse-empty options)})]
            {:exit (exit-codes :success), :out (:path created)}))))))

(defn- silo-sequences
  "All valid sequences among the silo's notes, with their notes.
  Returns {:sequences [...] :by-sequence {sequence note-record}}."
  [context]
  (let [pairs (keep (fn [note]
                      (when-let [s (sequence/file-sequence (:path note))]
                        [s note]))
                    (search/list-notes context {} {}))]
    {:sequences (mapv first pairs), :by-sequence (into {} pairs)}))

(defn- scheme-from
  [context options]
  (or (:scheme options) (get-in context [:config :sequence :scheme]) :numeric))

(defn- next-for-relation
  "Resolve a seq RELATION (\"parent\", \"child\", \"sibling\") to the next
  sequence, or nil for an unknown relation."
  [sequences relation target scheme]
  (case relation
    "parent" (sequence/next-parent sequences scheme)
    "child" (sequence/next-child sequences target scheme)
    "sibling" (sequence/next-sibling sequences target scheme)
    nil))

(defn- apply-or-confirm
  "Shared --dry-run/--yes gate for seq mutations over rename PLANS."
  [plans options]
  (let [table (str/join "\n" (map render-plan plans))]
    (cond (:dry-run options) {:exit (exit-codes :success), :out table}
          (not (:yes options)) {:exit (exit-codes :validation),
                                :out (str table
                                          "\nRe-run with --yes to apply.")}
          :else (do (doseq [plan plans] (rename/validate-plan plan {}))
                    (apply-batch-and-report plans)))))

(def ^:private seq-options
  (conj new-options
        [nil "--scheme SCHEME" "numeric, alphanumeric, alphanumeric-delimited"
         :parse-fn keyword]
        [nil "--to SCHEME" "Target scheme for convert" :parse-fn keyword]
        [nil "--depth N" "Restrict to sequences up to this depth" :parse-fn
         parse-long]
        [nil "--recursive" "Also reparent descendants"]
        [nil "--yes" "Apply without confirmation"]))

(def ^:private llm-wiki-options
  (into [[nil "--save" "File the answer back as a wiki note (query)"]
         [nil "--deep" "Add an agent review pass (lint)"]
         [nil "--fix" "Repair what can be repaired (lint)"]
         [nil "--fresh" "Ignore previous ingests of the same source (ingest)"]
         [nil "--model MODEL" "Override the configured pi model"]
         [nil "--interactive" "Open a pi session in this terminal"]
         [nil "--print" "Run pi unattended and print its reply"]
         [nil "--title TITLE" "Note title (new)"]
         [nil "--keywords LIST" "Comma-separated keywords (new)"]
         [nil "--parent SEQUENCE" "File the note under this sequence (new)"]
         [nil "--source REF" "A source the note distills, raw/NAME or URL (new)"
          :multi true :default [] :update-fn conj]
         [nil "--body-file FILE"
          "Markdown body of the note; - reads stdin (new)"]
         [nil "--remaining TEXT" "Close the ingest as unfinished (finish)"]]
        context-options))

(def ^:private silo-options
  ;; No --silo/--root here: these commands are about the configured
  ;; silos themselves. --config picks the file to read or extend.
  [[nil "--path DIR" "Directory of the new silo (new)"]
   [nil "--llm-wiki" "Make the new silo an LLM wiki (new)"]
   [nil "--config PATH" "Config file path"]])

(def ^:private config-options
  ;; No --silo/--root here: config show/path are about the configuration
  ;; itself, not any silo context. --config picks the file to inspect.
  [[nil "--json" "JSON output (show)"]
   [nil "--config PATH" "Config file path"]])

(def ^:private doctor-options
  ;; No --silo/--root here: doctor checks the whole configuration, not
  ;; one silo. --config picks the file to check.
  [[nil "--fix" "Create missing silo directories"]
   [nil "--config PATH" "Config file path"]])

(def ^:private command-spec
  "Command surface used for dispatch documentation, per-command --help,
  and completion scripts."
  [{:name "init",
    :usage "init [OPTIONS]",
    :description "Create a first-run config and notes directory",
    :options init-options}
   {:name "find",
    :usage "find [QUERY] [OPTIONS]",
    :description "Find notes",
    :options find-options}
   {:name "grep",
    :usage "grep QUERY [OPTIONS]",
    :description "Search note contents",
    :options context-options}
   {:name "backlinks",
    :usage "backlinks FILE_OR_ID [OPTIONS]",
    :description "Notes linking to the given note",
    :options context-options}
   {:name "links",
    :usage "links FILE_OR_ID [OPTIONS]",
    :description "Outgoing links of a note",
    :options context-options}
   {:name "rename",
    :usage "rename FILE [OPTIONS]",
    :description "Rename one file",
    :options rename-options}
   {:name "new",
    :usage "new [OPTIONS]",
    :description "Create a note",
    :options new-options}
   {:name "llm-wiki",
    :usage
    "llm-wiki ingest SOURCE... | query QUESTION | lint | new | finish [OPTIONS]",
    :description "LLM-maintained wiki operations",
    :options llm-wiki-options,
    :subcommands ["finish" "ingest" "lint" "new" "query"]}
   {:name "seq",
    :usage "seq SUBCOMMAND [ARGS] [OPTIONS]",
    :description "Folgezettel sequence operations",
    :options seq-options,
    :subcommands ["as-parent" "convert" "list" "new" "next" "reparent" "tree"]}
   {:name "silo",
    :usage "silo list | path [NAME] | doctor | new NAME --path DIR",
    :description "Silo operations",
    :options silo-options,
    :subcommands ["doctor" "list" "new" "path"]}
   {:name "config",
    :usage "config show | path [OPTIONS]",
    :description "Configuration operations",
    :options config-options,
    :subcommands ["path" "show"]}
   {:name "doctor",
    :usage "doctor [OPTIONS]",
    :description "Check config, silos, tools, and editor health",
    :options doctor-options}
   {:name "completions",
    :usage "completions bash|zsh|fish",
    :description "Print a shell completion script",
    :options [],
    :subcommands ["bash" "fish" "zsh"]}
   {:name "help",
    :usage "help [TOPIC]",
    :description "Show help for a topic or command",
    :options [],
    :subcommands ["config" "links" "sequences" "silos"]}])

(defn- command-help
  "Per-command help text rendered from command-spec, or nil for an
  unknown command. The options summary comes from the same tables the
  command parses with, so it cannot drift."
  [command]
  (when-let [{:keys [name usage description options subcommands]}
               (some #(when (= command (:name %)) %) command-spec)]
    (str "Usage: denote "
         (or usage name)
         "\n\n"
         description
         (when (seq subcommands)
           (str "\n\nSubcommands: " (str/join ", " subcommands)))
         (when (seq options)
           (str "\n\nOptions:\n"
                (:summary (tools-cli/parse-opts [] options)))))))

(defn- handle-help
  "`denote help` prints the top-level help; `denote help TOPIC` a topic
  text; `denote help COMMAND` the same text as `COMMAND --help`."
  [args]
  (let [topic (first args)]
    (cond (nil? topic) {:exit (exit-codes :success), :out help-text}
          (help-topics topic) {:exit (exit-codes :success),
                               :out (help-topics topic)}
          (command-help topic) {:exit (exit-codes :success),
                                :out (command-help topic)}
          :else {:exit (exit-codes :usage),
                 :out (str "Unknown help topic: " topic
                           "\nTopics: " (str/join ", "
                                                  (sort (keys help-topics)))
                           "\nCommands: "
                             (str/join ", " (map :name command-spec)))})))

(defn- handle-completions
  [args]
  (if-let [script (completions/script (first args) command-spec global-options)]
    {:exit (exit-codes :success), :out script}
    {:exit (exit-codes :usage),
     :out "Usage: denote completions bash|zsh|fish"}))

(defn- selected-sequences
  "Filter SEQUENCES to those under PREFIX (when given) and within the
  --depth seq option."
  [sequences prefix options scheme]
  (cond->> sequences
    prefix (#(sequence/sequences-with-prefix % prefix scheme))
    (:depth options) (filter #(<= (sequence/depth %) (:depth options)))))

(defn- handle-seq
  [global-opts harness args]
  (let [{:keys [options arguments errors]} (tools-cli/parse-opts args
                                                                 seq-options)
        [subcommand & rest-args] arguments]
    (if errors
      {:exit (exit-codes :usage), :out (str/join "\n" errors)}
      (let [context (make-context (merge-context-opts global-opts options)
                                  harness)
            scheme (scheme-from context options)]
        (case subcommand
          "next"
            (let [[relation target] rest-args
                  {:keys [sequences]} (silo-sequences context)
                  result (next-for-relation sequences relation target scheme)]
              (if result
                {:exit (exit-codes :success), :out result}
                {:exit (exit-codes :usage),
                 :out "Usage: denote seq next parent|child SEQ|sibling SEQ"}))
          "new" (let [[relation target] rest-args
                      {:keys [sequences]} (silo-sequences context)
                      signature
                        (next-for-relation sequences relation target scheme)]
                  (if signature
                    (let [changes (assoc (new-changes-from-options options)
                                    :signature signature)
                          plan (note/plan-new changes context {})]
                      (if (:dry-run options)
                        {:exit (exit-codes :success), :out (:path plan)}
                        {:exit (exit-codes :success),
                         :out (:path (note/create plan
                                                  {:reuse-empty?
                                                   (:reuse-empty options)}))}))
                    {:exit (exit-codes :usage),
                     :out
                     "Usage: denote seq new parent|child SEQ|sibling SEQ"}))
          "list" (let [{:keys [sequences by-sequence]} (silo-sequences context)
                       prefix (first rest-args)
                       selected
                         (selected-sequences sequences prefix options scheme)]
                   {:exit (exit-codes :success),
                    :out (str/join
                           "\n"
                           (map #(str % "\t" (:relative-path (by-sequence %)))
                             (sequence/sort-sequences selected)))})
          "tree" (let [{:keys [sequences by-sequence]} (silo-sequences context)
                       prefix (first rest-args)
                       selected
                         (selected-sequences sequences prefix options scheme)
                       base-depth (if prefix (sequence/depth prefix) 1)]
                   {:exit (exit-codes :success),
                    :out (str/join "\n"
                                   (for [s (sequence/sort-sequences selected)
                                         :let [indent (max 0
                                                           (- (sequence/depth s)
                                                              base-depth))]]
                                     (str (apply str (repeat indent "  "))
                                          s
                                          "  "
                                          (:relative-path (by-sequence s)))))})
          "convert"
            (let [target (:to options)
                  files rest-args]
              (if (and target (seq files))
                (let [plans (for [file files
                                  :let [current (sequence/file-sequence file)]
                                  :when current]
                              (rename/plan-rename
                                file
                                {:signature (sequence/convert current target)}
                                context
                                {}))]
                  (apply-or-confirm (vec plans) options))
                {:exit (exit-codes :usage),
                 :out "Usage: denote seq convert FILE... --to SCHEME"}))
          "reparent"
            (let [[file parent-file] rest-args]
              (if (= 2 (count rest-args))
                (let
                  [parent-path (fs/canonical parent-file)
                   _ (when-not (and (.isFile (io/file parent-path))
                                    (filename/valid-denote-filename?
                                      parent-path))
                       (throw (ex-info (str "Not a Denote file: " parent-file)
                                       {:type :validation})))
                   ;; [ref:silo_path_containment]
                   _ (when-not (fs/inside-root? (get-in context [:silo :path])
                                                parent-path)
                       (throw (ex-info
                                (str
                                  "Parent file is outside the selected silo: "
                                  parent-file)
                                {:type :validation})))
                   target-sequence
                     (or (sequence/file-sequence parent-path)
                         (throw
                           (ex-info
                             (str
                               "Parent file has no valid sequence signature: "
                               parent-file)
                             {:type :validation})))
                   {:keys [sequences by-sequence]} (silo-sequences context)
                   old-sequence (sequence/file-sequence file)
                   _ (when (and old-sequence
                                (some #{target-sequence}
                                      (sequence/sequences-with-prefix
                                        [target-sequence]
                                        old-sequence
                                        scheme)))
                       (throw
                         (ex-info
                           "Cannot reparent a note under itself or its descendant"
                           {:type :validation})))
                   new-sequence
                     (sequence/next-child sequences target-sequence scheme)
                   plans (into
                           [(rename/plan-rename file
                                                {:signature new-sequence}
                                                context
                                                {})]
                           (when (and (:recursive options) old-sequence)
                             (for [descendant (sequence/relative sequences
                                                                 old-sequence
                                                                 :all-children
                                                                 scheme)]
                               (rename/plan-rename
                                 (:path (by-sequence descendant))
                                 {:signature (str new-sequence
                                                  (subs descendant
                                                        (count old-sequence)))}
                                 context
                                 {}))))]
                  (apply-or-confirm plans options))
                {:exit (exit-codes :usage),
                 :out "Usage: denote seq reparent FILE PARENT-FILE"}))
          "as-parent"
            (let [file (first rest-args)]
              (cond (nil? file) {:exit (exit-codes :usage),
                                 :out "Usage: denote seq as-parent FILE"}
                    (sequence/file-sequence file)
                      {:exit (exit-codes :validation),
                       :out (str file " already has a sequence signature")}
                    :else
                      (let [{:keys [sequences]} (silo-sequences context)
                            signature (sequence/next-parent sequences scheme)
                            plan (rename/plan-rename file
                                                     {:signature signature}
                                                     context
                                                     {})]
                        (apply-or-confirm [plan] (assoc options :yes true)))))
          {:exit (exit-codes :usage),
           :out (str "Unknown seq subcommand: " subcommand)})))))

(defn- stderr-progress
  "Print one progress line to stderr immediately, keeping stdout clean
  for the command's real output."
  [message]
  (binding [*out* *err*]
    (println message)
    (flush)))

(defn- reject-flat-llm-wiki!
  "An llm-wiki silo keeps its notes in wiki/ beside raw/. A root still in
  the older flat layout would otherwise pass for an empty wiki and grow a
  second one."
  [{:keys [root path], :as silo}]
  (when (and (not (fs/directory? path))
             (some #(fs/exists? (str root "/" %)) ["index.md" "log.md"]))
    (throw (ex-info (str "LLM wiki at "
                         root
                         " uses the old flat layout; move its notes,"
                         " index.md, log.md, and wiki-schema.md into "
                         path)
                    {:type :validation, :path root})))
  silo)

(defn- make-llm-wiki-context
  "Like make-context but resolved against llm-wiki silos only. Agentic
  operations narrate their progress to stderr whenever a human can see it:
  on a full terminal, or with just stderr on one (stdin piped, e.g. under
  xargs)."
  [global-opts {:keys [env cwd tty? stderr-tty?]}]
  (let [cfg (load-validated-config global-opts env)]
    {:config cfg,
     ;; Every configured silo, so an agent can be told what else it may
     ;; read.
     :silos (vals (silo/all-silos cfg env)),
     :silo (reject-flat-llm-wiki! (silo/resolve-llm-wiki-silo
                                    cfg
                                    (select-keys global-opts [:silo :root])
                                    cwd
                                    env)),
     :env env,
     :cwd cwd,
     :tty? tty?,
     ;; force: prod passes a delay (the isatty probe forks a shell, so
     ;; only agentic commands should pay for it); tests pass a boolean.
     :on-progress (when (or tty? (force stderr-tty?)) stderr-progress)}))

(defn- interactive-session?
  "Whether pi takes over the terminal. --interactive and --print decide;
  otherwise BY-DEFAULT applies, and only on a terminal."
  [options {:keys [tty?]} by-default]
  (cond (:print options) false
        (:interactive options) true
        :else (boolean (and by-default tty?))))

(defn- handle-llm-wiki-lint
  [context options agent-opts]
  (let [{:keys [problems fixed]} (llm-wiki/lint context {:fix? (:fix options)})
        fixable #{:stale-index :missing-scaffold}
        remaining
          (if (:fix options) (remove (comp fixable :check) problems) problems)
        deep-report (when (:deep options)
                      (:report (llm-wiki/deep-lint context agent-opts)))
        lines (concat
                (map #(str "Fixed: " %) fixed)
                (map #(str (name (:check %)) ": " (:path %) " — " (:detail %))
                  remaining)
                (when-not (str/blank? deep-report) [deep-report]))]
    (if (seq remaining)
      {:exit (exit-codes :validation), :out (str/join "\n" lines)}
      {:exit (exit-codes :success),
       :out (str/join "\n" (concat lines ["Wiki OK"]))})))

(defn- ingest-source
  "Ingest one prepared source and render the outcome as
  {:failed? BOOL :lines [STR]}."
  [context ingest-opts prepared-source]
  (let [{:keys [created updated deleted report status stopped remaining]}
          (llm-wiki/ingest-prepared context prepared-source ingest-opts)
        changed (concat (map #(str "Created: " %) created)
                        (map #(str "Updated: " %) updated)
                        (map #(str "Deleted: " %) deleted))]
    (case stopped
      :skipped {:failed? false,
                :lines ["Skipped (complete and unchanged since last ingest)"]}
      :complete {:failed? false, :lines (concat changed (when report [report]))}
      {:failed? true,
       :lines (concat changed
                      [(str "Ingest " status
                            ". The wiki keeps what was written; re-run the"
                              " same command to continue.")]
                      (when remaining [(str "Remaining: " remaining)]))})))

(defn- handle-ingest
  "Ingest SOURCES sequentially, each in its own agent session. All sources
  are prepared up front so a bad source fails the batch before the first
  session. Any incomplete source fails the whole run."
  [context options agent-opts sources]
  (let [ingest-opts (assoc agent-opts :fresh? (:fresh options))
        prepared (mapv #(llm-wiki/prepare-source context % {}) sources)
        results (mapv #(ingest-source context ingest-opts %) prepared)
        multi? (< 1 (count prepared))
        blocks (map (fn [source {:keys [lines]}]
                      (str/join "\n"
                                (if multi?
                                  (cons (str (:input source) ":") lines)
                                  lines)))
                 prepared
                 results)]
    {:exit
     (if (some :failed? results) (exit-codes :tool) (exit-codes :success)),
     :out (str/join "\n\n" blocks)}))

(defn- handle-llm-wiki-new
  [context {:keys [title keywords parent source body-file]}]
  (let [body (cond (nil? body-file) nil
                   (= "-" body-file) (slurp *in*)
                   (.isAbsolute (io/file body-file)) (slurp body-file)
                   :else (slurp (io/file (:cwd context) body-file)))
        {:keys [path identifier sequence]} (llm-wiki/new-note
                                             context
                                             {:title title,
                                              :keywords keywords,
                                              :parent parent,
                                              :body body,
                                              :sources source})]
    {:exit (exit-codes :success),
     :out (str "Created: " path
               "\nIdentifier: " identifier
               "\nSequence: " sequence)}))

(defn- handle-llm-wiki-finish
  [context options]
  (let [{:keys [problems remaining]}
          (llm-wiki/finish context (select-keys options [:remaining]))]
    (cond (seq problems)
            {:exit (exit-codes :validation),
             :out (str/join "\n"
                            (concat
                              (map #(str (name (:check %))
                                         ": " (:path %)
                                         " — " (:detail %))
                                problems)
                              [(str "Not finished: fix these problems, then run"
                                    " `denote llm-wiki finish` again.")]))}
          remaining {:exit (exit-codes :success),
                     :out "Recorded as unfinished with your handoff note."}
          :else {:exit (exit-codes :success),
                 :out "Finished: the wiki is consistent."})))

(def ^:private llm-wiki-usage
  (str "Usage: denote llm-wiki ingest SOURCE... | query QUESTION | lint"
       " | new --title TITLE | finish"))

(defn- handle-llm-wiki
  [global-opts harness args]
  (let [{:keys [options arguments errors]}
          (tools-cli/parse-opts args llm-wiki-options)
        [subcommand & rest-args] arguments
        ;; Ingest is a working session and opens pi on a terminal; a query
        ;; or an audit has one reply and prints it.
        agent-opts (fn [by-default]
                     {:model (:model options),
                      :interactive?
                      (interactive-session? options harness by-default)})]
    (if errors
      {:exit (exit-codes :usage), :out (str/join "\n" errors)}
      (let [context (make-llm-wiki-context (merge-context-opts global-opts
                                                               options)
                                           harness)]
        (case subcommand
          "ingest" (if (seq rest-args)
                     (handle-ingest context options (agent-opts true) rest-args)
                     {:exit (exit-codes :usage),
                      :out "Usage: denote llm-wiki ingest SOURCE..."})
          "query"
            (if-let [question (first rest-args)]
              (let [opts (agent-opts false)]
                (if (and (:save options) (:interactive? opts))
                  {:exit (exit-codes :usage),
                   :out "--save needs a printed answer; drop --interactive"}
                  (let [{:keys [answer saved-path]}
                          (llm-wiki/query context
                                          question
                                          (assoc opts :save? (:save options)))]
                    (cond (:interactive? opts) {:exit (exit-codes :success),
                                                :out ""}
                          (str/blank? answer)
                            {:exit (exit-codes :tool),
                             :out
                             "The agent returned an empty reply; try again."}
                          :else {:exit (exit-codes :success),
                                 :out (str answer
                                           (when saved-path
                                             (str "\nSaved: " saved-path)))}))))
              {:exit (exit-codes :usage),
               :out "Usage: denote llm-wiki query QUESTION"})
          "lint" (handle-llm-wiki-lint context options (agent-opts false))
          "new" (if (:title options)
                  (handle-llm-wiki-new context options)
                  {:exit (exit-codes :usage),
                   :out (str "Usage: denote llm-wiki new --title TITLE"
                             " [--keywords LIST] [--parent SEQUENCE]"
                             " [--source REF]... [--body-file FILE]")})
          "finish" (handle-llm-wiki-finish context options)
          {:exit (exit-codes :usage), :out llm-wiki-usage})))))

(defn- overlapping-silo
  "The configured silo whose directory contains DIR or lies inside it."
  [cfg env dir]
  (some (fn [[_ {:keys [root path], :as silo}]]
          (let [other (fs/canonical (or root path))]
            (when (or (fs/inside-root? other dir) (fs/inside-root? dir other))
              silo)))
        (silo/all-silos cfg env)))

(defn- new-silo
  "Register silo SILO-NAME in the config file and create its directory. The
  file is extended as text, so comments and layout survive; the result is
  loaded and validated before it replaces the original."
  [global-opts env silo-name {:keys [path llm-wiki]}]
  (when-not (re-matches #"[a-z0-9][a-z0-9-]*" silo-name)
    (throw (ex-info (str "Silo name must be lowercase letters, digits, and"
                         " hyphens: "
                         silo-name)
                    {:type :validation})))
  (let [config-file (or (:config global-opts) (config/config-path env))
        silo-key (keyword silo-name)
        dir (fs/canonical (config/expand-home path env))
        entry (cond-> {:path path} llm-wiki (assoc :llm-wiki true))
        exists? (.isFile (io/file config-file))
        text (if exists?
               (config/add-silo-text (slurp config-file) silo-key entry)
               (config/new-config-text {:silos {silo-key entry}}))
        candidate (str config-file ".new")]
    (when exists?
      (when-let [other (overlapping-silo (load-validated-config global-opts env)
                                         env
                                         dir)]
        (throw (ex-info (str "Directory " dir
                             " overlaps silo " (name (:name other)))
                        {:type :validation, :path dir}))))
    (io/make-parents candidate)
    (spit candidate text)
    (let [cfg (try (-> (config/load-config {:path candidate, :env env})
                       config/validate)
                   (finally (io/delete-file candidate true)))
          created (get (silo/all-silos cfg env) silo-key)]
      (.mkdirs (io/file (:path created)))
      ;; Written through the existing path, so a symlinked config stays
      ;; one.
      (spit config-file text)
      (when llm-wiki
        (.mkdirs (io/file (str (:root created) "/raw")))
        (llm-wiki/scaffold {:config cfg, :silo created, :env env}))
      {:exit (exit-codes :success),
       :out (str "Created "
                 (if llm-wiki "llm-wiki silo " "silo ")
                 silo-name
                 " at "
                 dir
                 "
Updated "
                 config-file)})))

(def ^:private silo-usage
  "Usage: denote silo list | path [NAME] | doctor | new NAME --path DIR [--llm-wiki]")

(defn- handle-silo
  [global-opts {:keys [env]} args]
  (let [{:keys [options arguments errors]} (tools-cli/parse-opts args
                                                                 silo-options)
        global-opts (merge-context-opts global-opts options)
        [subcommand silo-name] arguments]
    (cond errors {:exit (exit-codes :usage), :out (str/join "\n" errors)}
          (= subcommand "new") (if (and silo-name (:path options))
                                 (new-silo global-opts env silo-name options)
                                 {:exit (exit-codes :usage), :out silo-usage})
          :else (let [cfg (load-validated-config global-opts env)
                      silos (silo/all-silos cfg env)]
                  (case subcommand
                    "list" {:exit (exit-codes :success),
                            :out (if (seq silos)
                                   (str/join
                                     "\n"
                                     (map (fn [[silo-key
                                                {:keys [path llm-wiki]}]]
                                            (str (name silo-key)
                                                 "\t"
                                                 path
                                                 (when llm-wiki "\tllm-wiki")))
                                       (sort-by key silos)))
                                   "No silos configured. Run 'denote init'.")}
                    "path" (let [target (or (some-> silo-name
                                                    keyword)
                                            (:default-silo cfg))]
                             (if-let [path (silo/path-for cfg target env)]
                               {:exit (exit-codes :success), :out path}
                               (throw (ex-info (str "Unknown silo: "
                                                    (some-> target
                                                            name))
                                               {:type :validation,
                                                :silos (keys silos)}))))
                    "doctor" (let [report (silo/doctor cfg env)
                                   problems (remove :ok? report)]
                               (if (seq problems)
                                 {:exit (exit-codes :validation),
                                  :out (str/join "\n"
                                                 (map #(str (name (:name %))
                                                            ": " (:reason %)
                                                            " " (:path %))
                                                   problems))}
                                 {:exit (exit-codes :success),
                                  :out (str (count report) " silo(s) OK")}))
                    {:exit (exit-codes :usage), :out silo-usage})))))

(defn- handle-config
  [global-opts {:keys [env]} args]
  (let [{:keys [options arguments errors]} (tools-cli/parse-opts args
                                                                 config-options)
        [subcommand] arguments
        global-opts (merge-context-opts global-opts options)
        config-file (or (:config global-opts) (config/config-path env))]
    (cond errors {:exit (exit-codes :usage), :out (str/join "\n" errors)}
          ;; The path prints either way; the exit code lets scripts test
          ;; existence (print-result sends the no-match case to stderr).
          (= subcommand "path") {:exit (if (.isFile (io/file config-file))
                                         (exit-codes :success)
                                         (exit-codes :no-match)),
                                 :out config-file}
          (= subcommand "show")
            (let [cfg (load-validated-config global-opts env)]
              {:exit (exit-codes :success),
               :out (if (:json options)
                      (json/write-str cfg)
                      (str/trimr (with-out-str (pprint/pprint cfg))))})
          :else {:exit (exit-codes :usage),
                 :out "Usage: denote config show|path"})))

(defn- doctor-config-check
  "Check that the config file exists, parses, and validates. Returns
  {:lines [...] :cfg CFG}; a nil :cfg means the remaining checks cannot
  run. A missing file is a fail pointing at 'denote init', never an
  exception: doctor is the tool for exactly that situation."
  [config-file env]
  (if-not (.isFile (io/file config-file))
    {:lines [(str "fail: config file not found at "
                  config-file
                  " — run 'denote init' to create one")]}
    (try {:lines [(str "ok: config " config-file)],
          :cfg (-> (config/load-config {:path config-file, :env env})
                   config/validate)}
         (catch clojure.lang.ExceptionInfo e
           {:lines [(str "fail: config: " (ex-message e))]}))))

(defn- doctor-silo-lines
  "One line per configured silo; with FIX?, create missing directories
  (the only silo/doctor failure mode) and report them as fixed."
  [cfg env fix?]
  (for [{silo-name :name, :keys [path ok? reason]} (silo/doctor cfg env)]
    (cond ok? (str "ok: silo " (name silo-name) " " path)
          (and fix? (.mkdirs (io/file path))) (str "ok: silo " (name silo-name)
                                                   " — created " path)
          :else (str "fail: silo " (name silo-name) ": " reason " " path))))

(defn- doctor-tool-lines
  "External tools are optional (graceful fallbacks exist), so a missing
  one warns rather than fails."
  [cfg]
  (for [tool [:fd :rg :fzf :pdftotext]
        :let [argv (get-in cfg [:tools tool])]
        :when (seq argv)]
    (if (process/available? (first argv))
      (str "ok: tool " (name tool) " (" (first argv) ")")
      (str "warn: tool "
           (name tool)
           ": "
           (first argv)
           " not found (optional; a built-in fallback is used)"))))

(defn- doctor-editor-line
  "Mirror editor/editor-command's sources ($VISUAL, $EDITOR, config
  [:tools :editor]); warn when none is set and vi is the fallback."
  [cfg env]
  (if (or (some #(not-empty (get env %)) ["VISUAL" "EDITOR"])
          (seq (get-in cfg [:tools :editor])))
    (str "ok: editor " (str/join " " (editor/editor-command env cfg)))
    (str "warn: editor: none of $VISUAL, $EDITOR, or :tools :editor"
         " is set (falls back to vi)")))

(defn- doctor-agent-lines
  "Only checked when some silo is an LLM wiki; pi is only needed then."
  [cfg]
  (when (some :llm-wiki (vals (:silos cfg)))
    (let [command (first (get-in cfg [:tools :pi]))]
      [(if (process/available? command)
         (str "ok: agent pi (" command ")")
         (str
           "warn: agent: "
           command
           " not found (llm-wiki ingest, query, and lint --deep need pi)"))])))

(defn- handle-doctor
  "Health-check the whole setup: config file, silo directories, external
  tools, editor, and the llm-wiki agent. Warns are fine (exit 0); any fail
  exits 3."
  [global-opts {:keys [env]} args]
  (let [{:keys [options errors]} (tools-cli/parse-opts args doctor-options)]
    (if errors
      {:exit (exit-codes :usage), :out (str/join "\n" errors)}
      (let [global-opts (merge-context-opts global-opts options)
            config-file (or (:config global-opts) (config/config-path env))
            {:keys [lines cfg]} (doctor-config-check config-file env)
            lines (concat lines
                          (when cfg
                            (concat (doctor-silo-lines cfg env (:fix options))
                                    (doctor-tool-lines cfg)
                                    [(doctor-editor-line cfg env)]
                                    (doctor-agent-lines cfg))))]
        {:exit (if (some #(str/starts-with? % "fail:") lines)
                 (exit-codes :validation)
                 (exit-codes :success)),
         :out (str/join "\n" lines)}))))

(defn- stderr-tty?
  "True when stderr is attached to a terminal, even with stdin/stdout
  redirected (e.g. under xargs). The JVM has no isatty, so ask the shell
  about the fd 2 it inherits from this process."
  []
  (try (let [builder (doto (ProcessBuilder. ["/bin/sh" "-c" "test -t 2"])
                       (.redirectError
                         java.lang.ProcessBuilder$Redirect/INHERIT))]
         (zero? (.waitFor (.start builder))))
       (catch Exception _ false)))

(defn run
  "Dispatch ARGS and return {:exit CODE :out STRING}. HARNESS supplies
  :env (map of environment variables) and :cwd, so tests can inject both."
  ([args]
   (run args
        {:env (into {} (System/getenv)),
         :cwd (System/getProperty "user.dir"),
         :tty? (interactive-tty?),
         :stderr-tty? (delay (stderr-tty?))}))
  ([args harness]
   (let [{:keys [options arguments errors]}
           (tools-cli/parse-opts args global-options :in-order true)
         [command & command-args] arguments]
     (try
       (cond errors {:exit (exit-codes :usage), :out (str/join "\n" errors)}
             (or (:version options) (= "version" command))
               {:exit (exit-codes :success), :out (version-string)}
             (or (nil? command) (:help options)) {:exit (exit-codes :success),
                                                  :out help-text}
             (and (some #{"--help" "-h"} command-args) (command-help command))
               {:exit (exit-codes :success), :out (command-help command)}
             (= command "help") (handle-help command-args)
             ;; init must run before any config load: it exists to create
             ;; the config, so a missing or broken file cannot block it.
             (= command "init") (handle-init options harness command-args)
             (= command "silo") (handle-silo options harness command-args)
             (= command "config") (handle-config options harness command-args)
             ;; doctor loads (and checks) the config itself, so a
             ;; missing or broken file is a finding, not a crash.
             (= command "doctor") (handle-doctor options harness command-args)
             (= command "find") (handle-find options harness command-args)
             (= command "rename") (handle-rename options harness command-args)
             (= command "new") (handle-new options harness command-args)
             (= command "grep") (handle-grep options harness command-args)
             (= command "backlinks")
               (handle-backlinks options harness command-args)
             (= command "links") (handle-links options harness command-args)
             (= command "seq") (handle-seq options harness command-args)
             (= command "llm-wiki")
               (handle-llm-wiki options harness command-args)
             (= command "completions") (handle-completions command-args)
             :else {:exit (exit-codes :usage),
                    :out (str "Unknown command: " command "\n\n" help-text)})
       (catch clojure.lang.ExceptionInfo e
         {:exit (exit-codes (or (:type (ex-data e)) :failure)),
          :out (str (ex-message e)
                    (when-let [silos (seq (:silos (ex-data e)))]
                      (str "\nConfigured silos: "
                           (str/join ", " (map name silos))))
                    ;; Components flag the failure kind in ex-data; the
                    ;; CLI layer owns the flag spellings in the hint.
                    (when (= :silo-selection (:hint (ex-data e)))
                      (str "\nRun 'denote init' to create a config, or"
                           " pass --silo NAME / --root PATH.")))})))))

(defn- print-result
  "Print OUT for EXIT: stdout on success, stderr otherwise. Output
  ending in NUL carries its own record terminators (--print0), so no
  newline is appended to it."
  [{:keys [exit out]}]
  (when-not (str/blank? out)
    (let [emit (if (str/ends-with? out "\u0000")
                 (fn [s] (print s) (flush))
                 println)]
      (if (zero? exit) (emit out) (binding [*out* *err*] (emit out))))))

(defn -main
  [& args]
  (let [{:keys [exit], :as result} (run args)]
    (print-result result)
    (System/exit exit)))
