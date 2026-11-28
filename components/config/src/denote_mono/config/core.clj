(ns denote-mono.config.core
  "Configuration loading, merging, and validation for denote-mono."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [rewrite-clj.node :as n]
            [rewrite-clj.zip :as z]))

(def default-config
  {:default-silo nil,
   :default-llm-wiki-silo nil,
   :silos {},
   :filename {:components-order [:identifier :signature :title :keywords],
              :sort-keywords? true,
              :identifier-delimiter-always? false,
              :file-type :org},
   :files {:excluded-directories-regex nil,
           :excluded-files-regex nil,
           :follow-symlinks? true,
           :skip-backups? true},
   :front-matter {:present-even-if-empty [:title :keywords :date :identifier],
                  :date-format nil,
                  :rename-mode :sync},
   :links {:rename-id-guard :denote-compatible},
   :sequence {:scheme :numeric},
   :tools {:fd ["fd"],
           :rg ["rg"],
           :fzf ["fzf"],
           :pdftotext ["pdftotext"],
           :editor nil}})

(defn config-path
  "Path of the user config file: $XDG_CONFIG_HOME/denote-mono/config.edn,
  falling back to ~/.config/denote-mono/config.edn."
  [env]
  (let [base (or (get env "XDG_CONFIG_HOME") (str (get env "HOME") "/.config"))]
    (str base "/denote-mono/config.edn")))

(defn expand-home
  [path env]
  (if (str/starts-with? path "~/") (str (get env "HOME") (subs path 1)) path))

(defn- deep-merge
  [a b]
  (if (and (map? a) (map? b)) (merge-with deep-merge a b) b))

(defn load-config
  "Read the EDN config at :path (default: config-path of :env) and
  deep-merge it over the defaults. A missing file yields the defaults; a
  file that fails to parse throws ex-info {:type :validation} naming it."
  [{:keys [path env]}]
  (let [implicit? (nil? path)
        path (or path (config-path env))
        f (io/file path)]
    (if (.isFile f)
      (deep-merge default-config
                  (try (edn/read-string (slurp f))
                       (catch Exception e
                         (throw (ex-info (str "Could not parse config file "
                                                path
                                              ": " (ex-message e))
                                         {:type :validation, :path path}
                                         e)))))
      (if (and implicit? (not (.exists f)) (not (str/blank? (get env "HOME"))))
        (assoc default-config
          :default-silo :notes
          :silos {:notes {:path "~/Documents/notes"}})
        default-config))))

(defn merge-cli
  "Deep-merge CLI-OPTS (already shaped like config) over CONFIG."
  [config cli-opts]
  (deep-merge config cli-opts))

(defn- render-config-text
  "Annotated config.edn body: the ACTIVE map as real EDN followed by every
  default as a commented-out EDN line, so all knobs are discoverable by
  opening the file. edn/read-string of the whole text yields ACTIVE."
  [active]
  (str ";; denote-mono configuration (EDN).\n"
       ";; Copy a commented default below into this map (dropping the"
       " \";;\")\n"
       ";; and edit it to override.\n"
       "{"
       (str/join ",\n " (for [[k v] active] (str (pr-str k) " " (pr-str v))))
       "}\n\n;; Defaults:\n"
       (str/join "\n"
                 (for [[k v] (dissoc default-config
                               :default-silo
                               :default-llm-wiki-silo
                               :silos)]
                   (str ";; " (pr-str k) " " (pr-str v))))
       "\n"))

(defn init-plan
  "Pure plan for first-run initialization (ADR 6: plan-then-apply).
  Takes {:config-path :silo-name :silo-path :llm-wiki-path :env} and
  returns {:config-path :config-text :dirs}. Silo paths are stored in the
  config text exactly as given; :dirs carries them home-expanded so apply
  can create them."
  [{:keys [silo-name silo-path llm-wiki-path env], path :config-path}]
  (let [silo-key (keyword silo-name)
        active
          (cond-> {:default-silo silo-key, :silos {silo-key {:path silo-path}}}
            llm-wiki-path (-> (assoc-in [:silos :wiki]
                                        {:path llm-wiki-path, :llm-wiki true})
                              (assoc :default-llm-wiki-silo :wiki)))]
    {:config-path (or path (config-path env)),
     :config-text (render-config-text active),
     :dirs (mapv #(expand-home % env)
             (cond-> [silo-path]
               llm-wiki-path (conj (str llm-wiki-path "/wiki")
                                   (str llm-wiki-path "/raw"))))}))

;;;; Adding a silo to an existing config file
;;
;; The file is hand-written, so it is edited as text: comments, key order,
;; and layout all survive; only the new entry is inserted.

(defn- multi-line? [zloc] (str/includes? (z/string zloc) "\n"))

(defn- append-entry
  "Append K V to the map at MAP-LOC, on a line of its own aligned with the
  existing keys when the map already spans lines. Returns the map zloc."
  [map-loc k v]
  (let [first-key (z/down map-loc)]
    (if (and first-key (multi-line? map-loc))
      (let [indent (dec (second (z/position first-key)))]
        ;; Raw inserts land immediately right of the last value, so they
        ;; are made in reverse order.
        (-> (reduce z/insert-right*
                    (z/rightmost first-key)
                    [(n/coerce v) (n/spaces 1) (n/coerce k) (n/spaces indent)
                     (n/newlines 1)])
            z/up))
      (z/assoc map-loc k v))))

(defn add-silo-text
  "TEXT of a config file with silo SILO-KEY (ENTRY, e.g. {:path \"~/x\"})
  added to its :silos map. Everything else in TEXT is kept byte for byte.
  Throws ex-info {:type :validation} when TEXT is not a config map or
  already names that silo."
  [text silo-key entry]
  (let [root (z/of-string text {:track-position? true})]
    (when-not (and root (z/map? root))
      (throw (ex-info "Config file does not hold a map" {:type :validation})))
    (let [silos (z/get root :silos)]
      (when (and silos (not (z/map? silos)))
        (throw (ex-info ":silos must be a map" {:type :validation})))
      (when (and silos (z/get silos silo-key))
        (throw (ex-info (str "Silo " (name silo-key) " is already configured")
                        {:type :validation, :silo silo-key})))
      (z/root-string (if silos
                       (append-entry silos silo-key entry)
                       (append-entry root :silos {silo-key entry}))))))

(defn new-config-text
  "Annotated text of a fresh config file whose only content is ACTIVE."
  [active]
  (render-config-text active))

(defn init-apply!
  "Apply an init PLAN: create the silo directories (mkdir -p semantics)
  and write the config file, creating its parent directories. Returns the
  plan."
  [{:keys [config-path config-text dirs], :as plan}]
  (doseq [dir dirs] (.mkdirs (io/file dir)))
  (io/make-parents config-path)
  (spit config-path config-text)
  plan)

(defn validate
  "Validate CONFIG, returning it unchanged or throwing ex-info with
  {:type :validation}."
  [config]
  (let [silos (:silos config)
        default-silo (:default-silo config)
        default-wiki (:default-llm-wiki-silo config)]
    (when-not (map? silos)
      (throw (ex-info ":silos must be a map" {:type :validation})))
    (doseq [[name silo] silos]
      (when-not (string? (:path silo))
        (throw (ex-info (str "Silo " name " needs a string :path")
                        {:type :validation, :silo name})))
      (when (and (contains? silo :llm-wiki) (not (boolean? (:llm-wiki silo))))
        (throw (ex-info (str "Silo " name " :llm-wiki must be a boolean")
                        {:type :validation, :silo name}))))
    (when (and default-silo (not (contains? silos default-silo)))
      (throw (ex-info
               (str ":default-silo " default-silo " is not a configured silo")
               {:type :validation, :silos (keys silos)})))
    (when default-wiki
      (when-not (contains? silos default-wiki)
        (throw (ex-info (str ":default-llm-wiki-silo "
                             default-wiki
                             " is not a configured silo")
                        {:type :validation, :silos (keys silos)})))
      (when-not (true? (get-in silos [default-wiki :llm-wiki]))
        (throw (ex-info (str ":default-llm-wiki-silo " default-wiki
                             " is not an llm-wiki silo; flag it with"
                               " :llm-wiki true")
                        {:type :validation, :silo default-wiki}))))
    config))
