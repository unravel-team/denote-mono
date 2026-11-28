(ns build
  "Build tasks for the denote-mono Polylith workspace.

   Targets:
   * test
     - runs the root Clojure test alias
   * uberjar :project PROJECT
     - creates an uberjar for the given project

   Example:
     clojure -T:build uberjar :project denote-cli"
  (:refer-clojure :exclude [test])
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.tools.build.api :as b]
            [clojure.tools.deps :as t]
            [clojure.tools.deps.util.dir :refer [with-dir]]
            [org.corfield.build :as bb]))

(defn- project-name
  [project]
  (cond (string? project) project
        (keyword? project) (name project)
        (symbol? project) (name project)
        :else (str project)))

(defn- get-project-aliases
  []
  (let [edn-fn (juxt :root-edn :project-edn)]
    (-> (t/find-edn-maps)
        (edn-fn)
        (t/merge-edns)
        :aliases)))

(defn- ensure-project-root
  "Given a task name and a project, ensure the project exists."
  [task project]
  (let [project (project-name project)
        project-root (str (System/getProperty "user.dir") "/projects/" project)]
    (when-not (and project
                   (.exists (io/file project-root))
                   (.exists (io/file project-root "deps.edn")))
      (throw (ex-info (str task " task requires a valid :project option")
                      {:project project})))
    project-root))

(defn current-version
  "Return the build version; packaging requires complete Git history."
  [{:keys [project]}]
  (ensure-project-root "current-version" project)
  (let [{:keys [exit out err]} (b/process {:command-args ["bash"
                                                          "scripts/version.sh"
                                                          "build-version"],
                                           :out :capture,
                                           :err :capture})]
    (when-not (zero? exit) (throw (ex-info (str/trim err) {:exit exit})))
    (str/trim out)))

(defn uber-opts
  "Build the options map used by uberjar.

   The project's deps.edn must contain an :uberjar alias with:
   - :main
   - optional :java-opts"
  [{:keys [project]}]
  (let [project (project-name project)
        project-root (ensure-project-root "uberjar" project)
        aliases (with-dir (io/file project-root) (get-project-aliases))
        main (-> aliases
                 :uberjar
                 :main)
        java-opts (-> aliases
                      :uberjar
                      :java-opts)
        uber-version (current-version {:project project})
        class-dir "target/classes"
        lib (symbol "denote-mono" project)
        uber-file (str "target/" project "-" uber-version "-standalone.jar")]
    (when-not main
      (throw
        (ex-info
          (str
            "The "
            project
            " project's deps.edn file must specify :main in its :uberjar alias")
          {:aliases aliases})))
    (merge {:project-root project-root,
            :main main,
            :version uber-version,
            :class-dir class-dir,
            :lib lib,
            :uber-file uber-file,
            :compile-opts {:direct-linking true}}
           (when java-opts {:java-opts java-opts}))))

(defn test
  "Run unit tests through the root :dev:test aliases."
  [_]
  (let [{:keys [exit]} (b/process {:command-args ["clojure" "-M:dev:test"]})]
    (when-not (zero? exit) (throw (ex-info "Tests failed" {:exit exit}))))
  nil)

(defn clean
  "Delete generated build artifacts."
  [_]
  (doseq [path ["target" "projects/denote-cli/target"]]
    (b/delete {:path path})))

(defn- write-version-resources
  "Embed the computed version in the jar for `denote --version`, plus a
  native-image resource config so the file also lands in native binaries."
  [project-root class-dir version]
  (let
    [version-file (io/file project-root class-dir "denote_mono/version.txt")
     config-file
       (io/file
         project-root
         class-dir
         "META-INF/native-image/denote-mono/denote-cli/resource-config.json")]
    (io/make-parents version-file)
    (spit version-file version)
    (io/copy (io/file "install.sh")
             (io/file project-root class-dir "denote_mono/install.sh"))
    (io/make-parents config-file)
    (spit
      config-file
      (str
        "{\"resources\":{\"includes\":"
        "[{\"pattern\":\"denote_mono/version.txt\"},{\"pattern\":\"denote_mono/install.sh\"}]}}\n"))))

(defn uberjar
  "Build an uberjar for the specified project."
  [opts]
  (let [{:keys [project-root uber-file class-dir version], :as build-opts}
          (uber-opts opts)]
    (b/delete {:path (str project-root "/" class-dir)})
    (write-version-resources project-root class-dir version)
    (b/with-project-root project-root
                         (bb/uber build-opts)
                         (println "Uberjar is built:" uber-file)
                         build-opts)))
