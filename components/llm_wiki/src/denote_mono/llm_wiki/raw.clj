(ns denote-mono.llm-wiki.raw
  "Preserve every ingested source as an immutable copy under raw/, the
  sibling of the wiki notes directory. Copies are named by the rename
  component, exactly as `denote rename` would name them, and carry a
  sidecar recording where they came from."
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [denote-mono.filesystem.interface :as fs]
            [denote-mono.filename.interface :as filename]
            [denote-mono.rename.interface :as rename])
  (:import (java.net URI)
           (java.nio.file Files Paths)
           (java.security MessageDigest)
           (java.time OffsetDateTime)
           (java.time.temporal ChronoUnit)))

(def ^:private dir-name "raw")

(defn- basename
  [path]
  (if-let [i (str/last-index-of path "/")]
    (subs path (inc i))
    path))

(defn- parent [path] (subs path 0 (str/last-index-of path "/")))

(defn wiki-root
  "The directory holding both wiki/ and raw/."
  [context]
  (parent (fs/canonical (get-in context [:silo :path]))))

(defn raw-root [context] (str (wiki-root context) "/" dir-name))

;;;; Refs
;;
;; A raw ref is the copy's path relative to the wiki root, `raw/NAME`. It
;; is what log.md records; notes link to it relative to their own
;; directory, `../raw/NAME`.

(defn link-ref
  "The raw ref a link TARGET points at, nil when it is not a raw link."
  [target]
  (second (re-matches #"(?:\.\./)*(raw/.+)" (str/trim target))))

(defn note-link
  "Link target for raw REF as seen from the note at silo-relative
  NOTE-PATH."
  [note-path ref]
  (str (apply str (repeat (inc (count (re-seq #"/" note-path))) "../")) ref))

(defn ref->path [context ref] (str (wiki-root context) "/" ref))

(defn path->ref
  "The raw ref of absolute PATH, nil when PATH is not inside raw/."
  [context path]
  (let [root (raw-root context)
        path (fs/canonical path)]
    (when (and (not= root path) (fs/inside-root? root path))
      (str dir-name "/" (subs path (inc (count root)))))))

(defn extracted-ref
  "The ref of the plain text extracted from the copy at REF."
  [ref]
  (str ref ".extracted.txt"))

;;;; Sidecar metadata

(defn- meta-path [path] (str path ".meta.edn"))

(defn- read-meta
  [path]
  (let [file (meta-path path)]
    (when (fs/exists? file)
      (try (edn/read-string (fs/read-text file)) (catch Exception _ nil)))))

(defn- write-meta!
  [path {:keys [uri kind fingerprint]}]
  (let [entries (cond-> [[:origin uri] [:kind kind]
                         [:source-hash (:sha256 fingerprint)]
                         [:captured
                          (str (.truncatedTo (OffsetDateTime/now)
                                             ChronoUnit/SECONDS))]]
                  (:etag fingerprint) (conj [:etag (:etag fingerprint)])
                  (:last-modified fingerprint)
                    (conj [:last-modified (:last-modified fingerprint)])
                  (:final-url fingerprint) (conj [:final-url
                                                  (:final-url fingerprint)]))]
    (fs/write-text
      (meta-path path)
      (str "{"
           (str/join "\n "
                     (map (fn [[k v]] (str (pr-str k) " " (pr-str v))) entries))
           "}\n"))))

;;;; Copying

(def ^:private content-type-extensions
  [["html" ".html"] ["markdown" ".md"] ["json" ".json"] ["xml" ".xml"]])

(defn- url-extension
  [content-type]
  (let [content-type (str/lower-case (or content-type ""))]
    (or (some (fn [[marker extension]]
                (when (str/includes? content-type marker) extension))
              content-type-extensions)
        ".txt")))

(defn- url-file-name
  "A file name for the body fetched from URL: its last path segment, else
  its host, with an extension from CONTENT-TYPE unless it has one."
  [url content-type]
  (let [^URI uri (URI/create url)
        segment (last (remove str/blank?
                        (str/split (or (.getPath uri) "") #"/")))]
    (if (and segment (re-find #"\.[A-Za-z0-9]{1,5}$" segment))
      segment
      (str (or segment (.getHost uri)) (url-extension content-type)))))

(defn- stage!
  "Put SOURCE's original bytes in DIR under its own name: a copy of a
  local file, or the body fetched from a URL."
  [dir {:keys [path uri body content content-type]}]
  (if path
    (fs/copy-file path (str dir "/" (basename path)))
    (fs/write-bytes (str dir "/" (url-file-name uri content-type))
                    (or body (.getBytes ^String content "UTF-8")))))

(defn- denote-rename!
  "Rename FILE into Denote form as `denote rename FILE --front-matter
  none` does: an existing Denote name is kept, any other name gains an
  identifier from the file's modification time and a title from its
  stem. The content is never touched."
  [context file]
  (let [plan (rename/plan-rename file
                                 {}
                                 (select-keys context [:config])
                                 {:front-matter :none})]
    (:destination (rename/apply-plan (rename/validate-plan plan {}) {}))))

(defn- copy!
  [context {:keys [uri], :as source}]
  (let [staging (fs/temp-directory "denote-llm-wiki-raw")
        staged (denote-rename! context (stage! staging source))
        initial-ref (str dir-name "/" (basename staged))
        initial-dest (ref->path context initial-ref)
        ;; A new capture never overwrites an old original, even for one
        ;; origin.
        staged (if (fs/exists? initial-dest)
                 (let [bytes (Files/readAllBytes
                               (Paths/get staged (make-array String 0)))
                       digest (.digest (MessageDigest/getInstance "SHA-256")
                                       bytes)
                       hash (apply str
                              (map #(format "%02x" (bit-and % 0xff)) digest))
                       title (:title (filename/parse (basename staged)))
                       plan (rename/plan-rename staged
                                                {:title (str title "-" hash)}
                                                (select-keys context [:config])
                                                {:front-matter :none})]
                   (:destination
                     (rename/apply-plan (rename/validate-plan plan {}) {})))
                 staged)
        ref (str dir-name "/" (basename staged))
        dest (ref->path context ref)]
    (try (when (and (fs/exists? dest) (not= uri (:origin (read-meta dest))))
           (throw (ex-info (str "A different source is already preserved as "
                                ref
                                "; rename one of them")
                           {:type :collision, :source uri, :destination dest})))
         (when-not (fs/exists? dest)
           (fs/rename-file staged dest {})
           (write-meta! dest source))
         ref
         (finally (fs/delete-file staged) (fs/delete-file staging)))))

(defn preserve!
  "Make sure prepared SOURCE has a copy under raw/ and return its raw
  ref. A source already inside raw/ is used in place; an unchanged source
  keeps the copy that PRIOR, its latest ingest-history, recorded."
  [context {:keys [path fingerprint], :as source} prior]
  (or (when path (path->ref context path))
      (when-let [ref (:raw prior)]
        (when (and (= (:source-hash prior) (:sha256 fingerprint))
                   (fs/exists? (ref->path context ref)))
          ref))
      (copy! context source)))

(defn write-extracted!
  "Keep the text extracted from SOURCE beside its copy at REF, so an agent
  reads prose instead of PDF or HTML bytes. Returns the text's ref, nil
  for a source that is already plain text."
  [context {:keys [kind content]} ref]
  (when (contains? #{:pdf-file :url} kind)
    (let [extracted (extracted-ref ref)]
      (let [path (ref->path context extracted)]
        (when (and (fs/exists? path) (not= content (fs/read-text path)))
          (throw (ex-info
                   "Existing extracted source differs; preserve a new capture"
                   {:type :collision})))
        (when-not (fs/exists? path) (fs/write-text path content)))
      extracted)))
