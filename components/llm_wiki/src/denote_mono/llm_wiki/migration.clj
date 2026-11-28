(ns denote-mono.llm-wiki.migration
  "Explicit, prefix-only migration of external links in Markdown provenance."
  (:require [clojure.string :as str]
            [denote-mono.filesystem.interface :as fs]
            [denote-mono.llm-wiki.source :as source]
            [denote-mono.search.interface :as search]))

(defn- home-prefix
  [old-home]
  (let [path (some-> old-home
                     (str/replace #"/+$" ""))]
    (when-not (and path
                   (str/starts-with? path "/")
                   (not (re-find #"(?:^|/)(?:\.|\.\.)(?:/|$)" path)))
      (throw (ex-info "Supply --old-home as an absolute directory other than /"
                      {:type :validation})))
    (str path "/")))

(defn- rewrite-line
  [line context prefix changes relative-path]
  (str/replace
    line
    #"(`+)[^`]*?\1|(?<![!\\])\[[^\]\r\n]*\]\((file:[^)\r\n]+)\)"
    (fn [[match _ uri]]
      (let [path (some-> uri
                         source/file-uri-path)]
        (if (and path
                 (str/starts-with? path prefix)
                 (not (re-find #"(?:^|/)\.\.(?:/|$)" path)))
          (let [target (str "file:~/" (subs path (count prefix)))]
            (vswap! changes
                    conj
                    {:path relative-path,
                     :from uri,
                     :to target,
                     :available (fs/exists? (source/normalize-source-path
                                              context
                                              target))})
            (str (subs match 0 (- (count match) (count uri) 1)) target ")"))
          match)))))

(defn- migrate-note
  [context prefix apply? {:keys [path relative-path]}]
  (let [original (fs/read-text path)
        changes (volatile! [])
        lines (str/split original #"(?<=\n)" -1)
        delimiter (#{"---" "+++"} (str/trim (first lines)))
        content
          (loop [[line & more] lines
                 front? delimiter
                 first? true
                 section? false
                 fence nil
                 out (StringBuilder.)]
            (if-not line
              (str out)
              (let [bare (str/replace line #"[\r\n]+$" "")
                    marker (second (re-find #"^ {0,3}(`{3,}|~{3,})" bare))
                    heading (second (re-find #"^ {0,3}#{1,6}\s+(.+?)\s*$"
                                             bare))]
                (.append
                  out
                  ^String
                  (if (and section?
                           (not front?)
                           (not fence)
                           (not marker)
                           (not heading)
                           (not (re-find #"^(?: {4}|\t)" bare)))
                    (rewrite-line line context prefix changes relative-path)
                    line))
                (recur more
                       (and front? (or first? (not= delimiter bare)))
                       false
                       (if (and heading (not fence) (not front?))
                         (#{"sources" "citations"} (str/lower-case heading))
                         section?)
                       (cond front? nil
                             fence (when-not (and marker
                                                  (str/starts-with? marker
                                                                    fence)
                                                  (= marker (str/trim bare)))
                                     fence)
                             :else marker)
                       out))))]
    (when (and apply? (seq @changes)) (fs/write-text path content))
    @changes))

(defn migrate-sources
  [context {:keys [old-home dry-run apply]}]
  (when (= (boolean dry-run) (boolean apply))
    (throw (ex-info "Choose exactly one of --dry-run or --apply"
                    {:type :validation})))
  (let [prefix (home-prefix old-home)]
    {:changes (into []
                    (mapcat #(migrate-note context prefix apply %))
                    (filter #(#{:markdown-yaml :markdown-toml} (:file-type %))
                      (search/list-notes context {} {})))}))
