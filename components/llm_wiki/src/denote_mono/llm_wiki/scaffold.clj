(ns denote-mono.llm-wiki.scaffold
  "Create and maintain the machine-managed files of an LLM wiki silo:
  index.md and log.md beside the notes, AGENTS.md at the wiki root."
  (:require [clojure.string :as str]
            [denote-mono.filesystem.interface :as fs]
            [denote-mono.llm-wiki.index :as index]
            [denote-mono.llm-wiki.raw :as raw]
            [denote-mono.llm-wiki.source :as source])
  (:import (java.util.regex Pattern)))

(def file-names
  "The machine-maintained files beside the notes."
  ["index.md" "log.md"])

(def instructions-name
  "The agent instructions at the wiki root, read by pi on startup."
  "AGENTS.md")

(def ^:private file-name-set (set file-names))

(defn scaffold-file? [basename] (contains? file-name-set basename))

(def ^:private initial-log "# Log\n")

(def instructions-content
  (str
    "# LLM wiki\n\n"
    "This directory is a wiki maintained by an LLM agent with the `denote`\n"
      "CLI. Run every command from this directory.\n\n"
    "## Layout\n\n"
      "- `raw/` holds an immutable copy of every ingested source. Read it;\n"
    "  never edit, rename, or delete anything in it. `NAME.meta.edn` records\n"
      "  where a copy came from, and `NAME.extracted.txt` is the plain text\n"
    "  of a PDF or web page.\n" "- `wiki/` holds the notes.\n"
    "- `wiki/index.md` lists every note by sequence; `wiki/log.md` records\n"
      "  every ingest and query. Both are machine-maintained: read them, never\n"
    "  edit them.\n\n" "## Notes\n\n"
    "- Notes are markdown files with YAML front matter, named\n"
      "  `ID==SEQUENCE--title__keywords.md`.\n"
    "- Placement follows Folgezettel: children refine their parents, so\n"
      "  `1=1` elaborates on `1`.\n"
    "- Every note ends with a `## Sources` section linking the raw sources\n"
      "  it distills, like `[name](../raw/name)`. Never remove a source; add\n"
    "  a line when a note draws on another one. A note the owner wrote\n"
      "  by hand has the single line `- Written by hand.` there instead;\n"
    "  never add that line to a note yourself.\n"
      "- Cross-link densely, in both directions, with `[title](denote:ID)`.\n"
    "- Link only to identifiers that exist. Never write placeholder link\n"
      "  targets; create a note first, then link to it.\n"
    "- Notes are evergreen: update an existing note instead of duplicating\n"
      "  its topic.\n\n"
    "## Commands\n\n" "- Create a note only with\n"
    "  `denote llm-wiki new --title TITLE --keywords a,b --parent SEQUENCE"
      " --source raw/NAME --body-file FILE`.\n"
    "  It assigns the file name, identifier, and sequence, appends the\n"
      "  Sources section, and prints all three. Omit `--parent` for a new\n"
    "  top-level note. FILE holds the markdown body without front matter;\n"
      "  `-` reads it from standard input. Never choose a file name,\n"
    "  identifier, or sequence yourself, and never rename a note.\n"
      "- Change an existing note with your edit tool. Keep its front matter\n"
    "  and its Sources section.\n"
      "- `denote find [QUERY]`, `denote grep REGEX`, `denote backlinks ID`,\n"
    "  `denote links ID`, and `denote seq tree` explore the wiki.\n"
      "- `denote llm-wiki lint` checks the wiki; `--fix` refreshes the index.\n"
    "- `denote silo list` shows the other silos. Add `--silo NAME` to a\n"
      "  read command to look inside one.\n\n"
    "## Boundaries\n\n"
      "- Write only inside this directory. Other silos are separate bodies of\n"
    "  work: read them when the task says you may, and never copy their\n"
      "  content here unless it does.\n"))

(defn- create-when-missing
  [path action]
  (when-not (fs/exists? path) (action) path))

(defn- instructions-path
  [context]
  (str (raw/wiki-root context) "/" instructions-name))

(defn scaffold
  "Create any missing scaffold file: index.md and log.md beside the notes,
  AGENTS.md at the wiki root. Returns {:created [ABSOLUTE-PATHS]}, [] when
  everything is already present."
  [context]
  (let [root (fs/canonical (get-in context [:silo :path]))
        path (fn [name] (str root "/" name))
        instructions (instructions-path context)]
    {:created
     (vec (keep identity
                [(create-when-missing (path "index.md")
                                      #(index/regenerate-index context))
                 (create-when-missing (path "log.md")
                                      #(fs/write-text (path "log.md")
                                                      initial-log))
                 (create-when-missing
                   instructions
                   #(fs/write-text instructions instructions-content))]))}))

(defn missing-files
  "Names of the scaffold files that do not exist."
  [context]
  (let [root (fs/canonical (get-in context [:silo :path]))]
    (cond-> (vec (remove #(fs/exists? (str root "/" %)) file-names))
      (not (fs/exists? (instructions-path context))) (conj instructions-name))))

(defn- entry-detail
  [entry key]
  (second (re-find (re-pattern (str "(?m)^- " key ": (.*)$")) entry)))

(defn- entry-details
  [entry key]
  (mapv second (re-seq (re-pattern (str "(?m)^- " key ": (.*)$")) entry)))

(defn ingest-history
  "The latest log.md ingest entry for SOURCE-REF, as
  {:date STR-or-nil :status STR-or-nil :source-kind STR-or-nil
   :source-hash STR-or-nil :source-mtime STR-or-nil :source-etag STR-or-nil
   :source-last-modified STR-or-nil :source-final-url STR-or-nil
   :raw REF-or-nil :session ID-or-nil :created [REL] :updated [REL] :remaining STR-or-nil}.
  Nil when the source was never ingested into this wiki."
  [context source-ref]
  (let [root (fs/canonical (get-in context [:silo :path]))
        log-path (str root "/log.md")
        source-uri (source/source-uri source-ref)]
    (when (fs/exists? log-path)
      (let [entries (str/split (fs/read-text log-path) #"(?m)^## ")
            source-line (re-pattern (str "(?m)^- source: "
                                         (Pattern/quote source-uri)
                                         "$"))
            ingest-of-source? (fn [entry]
                                (and (str/includes? entry "] ingest | ")
                                     (re-find source-line entry)))]
        (when-let [entry (last (filter ingest-of-source? entries))]
          {:date (second (re-find #"^\[(\d{4}-\d{2}-\d{2})\]" entry)),
           :status (entry-detail entry "status"),
           :source-kind (entry-detail entry "source-kind"),
           :source-hash (entry-detail entry "source-hash"),
           :source-mtime (entry-detail entry "source-mtime"),
           :source-etag (entry-detail entry "source-etag"),
           :source-last-modified (entry-detail entry "source-last-modified"),
           :source-final-url (entry-detail entry "source-final-url"),
           :raw (entry-detail entry "raw"),
           :session (entry-detail entry "session"),
           :created (entry-details entry "created"),
           :updated (entry-details entry "updated"),
           :remaining (entry-detail entry "remaining")})))))

(defn append-log
  "Append ENTRY {:date :op :title :details} to log.md, creating the file
  when missing. Existing content is never rewritten."
  [context {:keys [date op title details]}]
  (let [root (fs/canonical (get-in context [:silo :path]))
        path (str root "/log.md")
        existing (if (fs/exists? path) (fs/read-text path) initial-log)
        entry (str "\n## [" date
                   "] " op
                   " | " title
                   "\n" (when (seq details)
                          (apply str "\n" (map #(str "- " % "\n") details))))]
    (fs/write-text path (str existing entry))))
