(ns denote-mono.llm-wiki.provenance
  "Source references of wiki notes: the refs a note's Sources section
  links, how they are normalized, and how the section is rendered."
  (:require [clojure.string :as str]
            [denote-mono.filesystem.interface :as fs]
            [denote-mono.llm-wiki.raw :as raw]
            [denote-mono.llm-wiki.source :as source]
            [denote-mono.search.interface :as search]
            [denote-mono.sequence.interface :as sequence]))

(defn- nonblank-source-ref
  [ref]
  (let [ref (some-> ref
                    str/trim)]
    (when-not (str/blank? ref) ref)))

(defn- absolute-path? [path] (.isAbsolute (java.io.File. ^String path)))

(defn normalize-source-ref
  "Normalize an already persisted source ref. A link into raw/ becomes its
  raw ref (`raw/NAME`). URLs and denote: links stay unchanged. Absolute
  file: URIs and absolute local paths become persisted file: URIs. Other
  relative file refs are ignored because OKF imports must resolve bundled
  citations before writing llm-wiki provenance."
  [ref]
  (when-let [ref (nonblank-source-ref ref)]
    (cond (or (source/url? ref)
              (str/starts-with? ref "denote:")
              (str/starts-with? ref "file:~/"))
            ref
          (raw/link-ref ref) (raw/link-ref ref)
          :else
            (let [path (source/file-uri-path ref)]
              (when (absolute-path? path)
                (if (str/starts-with? ref "file:") ref (str "file:" path)))))))

(defn- existing-raw-ref
  [context ref]
  (let [path (raw/ref->path context ref)]
    (or (when (and (fs/inside-root? (raw/raw-root context) path)
                   (fs/exists? path))
          (raw/path->ref context path))
        (throw (ex-info (str "No such raw source: " ref)
                        {:type :validation, :source ref})))))

(defn canonical-source-ref
  "Normalize a newly supplied source ref to a persisted one. ALIASES
  maps the origin of each source being ingested to its raw ref, so naming
  a source by where it came from still links its preserved copy."
  [context aliases ref]
  (when-let [ref (nonblank-source-ref ref)]
    (or
      (get aliases ref)
      (cond (str/starts-with? ref "denote:")
              (let [id (subs ref 7)]
                (when-not (= 1
                             (count (filter
                                      #(= id (get-in % [:filename :identifier]))
                                      (search/list-notes context {} {}))))
                  (throw (ex-info (str "No unique note for source: " ref)
                                  {:type :validation})))
                ref)
            (source/url? ref) ref
            (str/starts-with? ref "file:~/")
              (or (get aliases
                       (source/file-uri (source/normalize-source-path context
                                                                      ref)))
                  ref)
            (raw/link-ref ref) (existing-raw-ref context (raw/link-ref ref))
            :else (let [path (source/file-uri-path ref)]
                    (when-not (absolute-path? path)
                      (throw (ex-info
                               (str "Source must be a raw/ path or a URI: " ref)
                               {:type :validation, :source ref})))
                    (let [uri (source/file-uri ref)]
                      (or (get aliases uri)
                          (raw/path->ref context (source/file-uri-path uri))
                          uri)))))))

(defn- source-label
  [uri]
  (if (str/starts-with? uri "denote:") (subs uri 7) (source/display-name uri)))

;; Built with re-pattern so the source never contains a literal org-style
;; file link opener, which tagref would try to validate as a reference.
(def ^:private org-file-link-pattern
  (re-pattern (str "\\[\\[file" ":([^\\]]+)\\]")))

(def ^:private md-source-link-pattern
  #"\[[^\]]*\]\((file:[^)]+|https?://[^)]+|denote:[^)]+|(?:\.\./)+raw/[^)]+)\)")

(defn source-link-targets
  "All source link targets in CONTENT: links into raw/, file:/http:/https:
  URIs, and the denote: links a saved answer cites."
  [content]
  (concat (map second (re-seq md-source-link-pattern content))
          (map #(str "file:" (second %))
            (re-seq org-file-link-pattern content))))

(defn file-link-targets
  "All file: link targets in CONTENT, in markdown and org link form."
  [content]
  (keep (fn [uri]
          (when (str/starts-with? uri "file:") (source/file-uri-path uri)))
        (source-link-targets content)))

(defn- heading-title
  [line]
  (some-> (second (re-find #"^\s{0,3}#{1,6}\s+(.+?)\s*$" line))
          str/lower-case))

(defn- provenance-section-lines
  [content]
  (let [wanted? #{"sources" "citations"}]
    (loop [[line & more] (str/split-lines content)
           in-section? false
           acc []]
      (if (nil? line)
        acc
        (if-let [heading (heading-title line)]
          (recur more (contains? wanted? heading) acc)
          (recur more in-section? (if in-section? (conj acc line) acc)))))))

(defn provenance-link-targets
  "Source URI links from ## Sources or # Citations sections."
  [content]
  (source-link-targets (str/join "\n" (provenance-section-lines content))))

(defn hand-written?
  "True when the ## Sources section of CONTENT declares the note written
  by hand with a `- Written by hand.` line: a note you authored yourself
  has no ingested source to link."
  [content]
  (boolean (some #(re-find #"(?i)^\s*(?:[-*+]\s+)?written by hand\b" %)
                 (provenance-section-lines content))))

(defn sources-section
  "A \"## Sources\" markdown section linking source REFS from the note at
  silo-relative NOTE-PATH, nil when REFS is empty. Raw refs are linked
  relative to the note, so the wiki can move between machines."
  [note-path refs]
  (let [uris (remove nil? (map normalize-source-ref refs))]
    (when (seq uris)
      (apply str
        "\n\n## Sources\n\n"
        (map (fn [uri]
               (str "- ["
                    (source-label uri)
                    "]("
                    (if (raw/link-ref uri) (raw/note-link note-path uri) uri)
                    ")\n"))
          uris)))))

(defn silo-sequences
  "All valid sequences among the silo's notes."
  [context]
  (vec (keep #(sequence/file-sequence (:path %))
             (search/list-notes context {} {}))))
