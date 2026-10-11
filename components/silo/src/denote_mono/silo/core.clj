(ns denote-mono.silo.core
  "Silo resolution and isolation. A silo is an isolated Denote root; every
  command operates inside exactly one resolved silo unless explicitly told
  otherwise."
  (:require [denote-mono.config.interface :as config]
            [denote-mono.filesystem.interface :as fs]))

(defn- llm-wiki-layout
  "An llm-wiki silo rooted at ROOT keeps its Denote notes in ROOT/wiki,
  beside the preserved sources in ROOT/raw. :path stays the notes
  directory, as for every silo; :root is the directory holding both."
  [silo root]
  (assoc silo
    :root root
    :path (str root "/wiki")
    :llm-wiki true))

(defn all-silos
  "Map of silo name to {:name NAME :path NOTES-DIR :llm-wiki BOOL}. An
  llm-wiki silo also carries :root, its configured directory; its notes
  live in the wiki subdirectory of that."
  [cfg env]
  (into {}
        (map (fn [[name {:keys [path llm-wiki]}]]
               (let [path (config/expand-home path env)]
                 [name
                  (cond-> {:name name, :path path, :llm-wiki (boolean llm-wiki)}
                    llm-wiki (llm-wiki-layout path))])))
        (:silos cfg)))

(defn path-for
  [cfg silo-name env]
  (get-in (all-silos cfg env) [silo-name :path]))

(defn in-silo?
  "True when PATH canonically resolves inside SILO's root.
  [ref:silo_path_containment]"
  [path silo]
  (fs/inside-root? (:path silo) path))

(defn doctor
  "Health-check every configured silo. Returns a seq of
  {:name NAME :path PATH :ok? BOOL :reason STRING-OR-NIL}."
  [cfg env]
  (for [[silo-name {:keys [path]}] (sort-by key (all-silos cfg env))]
    (if (fs/directory? path)
      {:name silo-name, :path path, :ok? true, :reason nil}
      {:name silo-name, :path path, :ok? false, :reason "missing directory"})))

(defn- contains-cwd?
  "True when CWD is anywhere inside SILO, an llm-wiki silo's raw
  directory included."
  [cwd silo]
  (fs/inside-root? (or (:root silo) (:path silo)) cwd))

(defn- silo-name-key
  [silo-name]
  (if (string? silo-name) (keyword silo-name) silo-name))

(defn resolve-silo
  "Resolve the silo a command operates in. Order: explicit :silo name,
  explicit :root path, current directory containment, configured
  :default-silo. Throws ex-info {:type :validation} listing configured
  silos when nothing matches."
  [cfg {:keys [silo root]} cwd env]
  (let [silos (all-silos cfg env)]
    (cond silo (or (get silos (silo-name-key silo))
                   (throw (ex-info (str "Unknown silo: " silo)
                                   {:type :validation, :silos (keys silos)})))
          root {:name nil, :path (fs/canonical (config/expand-home root env))}
          :else (or (when cwd
                      (some (fn [[_ s]] (when (contains-cwd? cwd s) s)) silos))
                    (get silos (:default-silo cfg))
                    (throw (ex-info "No silo selected and no default configured"
                                    {:type :validation,
                                     :silos (keys silos),
                                     :hint :silo-selection}))))))

(defn resolve-llm-wiki-silo
  "Resolve the llm-wiki silo a `denote llm-wiki` command operates in.
  Order mirrors resolve-silo but only silos flagged :llm-wiki qualify:
  explicit :silo name (must be flagged), explicit :root path (taken as an
  ad-hoc llm-wiki root, holding wiki/ and raw/), current directory containment among flagged
  silos, configured :default-llm-wiki-silo. Throws ex-info
  {:type :validation} listing the configured llm-wiki silos."
  [cfg {:keys [silo root]} cwd env]
  (let [silos (all-silos cfg env)
        wiki-silos (into {} (filter (fn [[_ s]] (:llm-wiki s))) silos)]
    (cond silo (let [found (get silos (silo-name-key silo))]
                 (cond (nil? found) (throw (ex-info (str "Unknown silo: " silo)
                                                    {:type :validation,
                                                     :silos (keys wiki-silos)}))
                       (not (:llm-wiki found))
                         (throw (ex-info (str
                                           "Silo " silo
                                           " is not an llm-wiki silo; flag it"
                                             " with :llm-wiki true")
                                         {:type :validation,
                                          :silos (keys wiki-silos)}))
                       :else found))
          root (llm-wiki-layout {:name nil}
                                (fs/canonical (config/expand-home root env)))
          :else
            (or (when cwd
                  (some (fn [[_ s]] (when (contains-cwd? cwd s) s)) wiki-silos))
                (get wiki-silos (:default-llm-wiki-silo cfg))
                (throw (ex-info
                         "No llm-wiki silo selected and no default configured"
                         {:type :validation, :silos (keys wiki-silos)}))))))
