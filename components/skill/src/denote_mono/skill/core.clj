(ns denote-mono.skill.core
  "Install a stable loader, never overwrite an unrelated or modified skill."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [denote-mono.filesystem.interface :as fs]
            [denote-mono.skill.guide :as guide])
  (:import (java.nio.file Files LinkOption)))

(def ^:private loader
  (str
    "---\nname: denote\ndescription: Manage Denote notes and source-backed wikis with the denote CLI.\n---\n\n"
    "Run `denote skill show` before using denote. Read and follow the full guide.\n"
    "If the command fails, report the failure. Do not invent instructions.\n"))

(def ^:private marker ".denote-skill-setup")
(def ^:private ownership "Installed by denote skill setup\n")

(defn show [] guide/content)

(defn- exists-no-follow?
  [^java.nio.file.Path path]
  (Files/exists path (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])))

(defn- managed?
  [^java.io.File dest]
  (and (not (Files/isSymbolicLink (.toPath dest)))
       (.isDirectory dest)
       (= #{"SKILL.md" marker} (set (.list dest)))
       (every? (fn [[name expected]]
                 (let [file (io/file dest name)]
                   (and (Files/isRegularFile
                          (.toPath file)
                          (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))
                        (= expected (slurp file)))))
               [["SKILL.md" loader] [marker ownership]])))

(defn- project-link
  [cwd]
  (doseq [dir [".agents" ".agents/skills" ".claude" ".claude/skills"]]
    (when (Files/isSymbolicLink (.toPath (io/file cwd dir)))
      (throw (ex-info (str "Refusing project symlink: " dir)
                      {:type :collision}))))
  (.toPath (io/file cwd ".claude/skills/denote")))

(defn lifecycle
  [action {:keys [project target]} env cwd]
  (let [home (get env "HOME")
        _ (when (and (not project) (not target) (str/blank? home))
            (throw (ex-info "HOME is unset; supply --target PATH"
                            {:type :validation})))
        target (or target
                   (when project ".agents/skills")
                   (str home "/.agents/skills"))
        _ (when (str/blank? target)
            (throw (ex-info "--target must not be empty" {:type :validation})))
        target (if (or (= target "~") (str/starts-with? target "~/"))
                 (if (str/blank? home)
                   (throw (ex-info "HOME is unset" {:type :validation}))
                   (str home (subs target 1)))
                 target)
        parent (io/file (fs/canonical (if (.isAbsolute (io/file target))
                                        target
                                        (str cwd "/" target))))
        dest (io/file parent "denote")
        path (.toPath dest)
        link (when project (project-link cwd))
        relative (.toPath (io/file "../../.agents/skills/denote"))
        installed? (exists-no-follow? path)
        linked? (and project (exists-no-follow? link))
        files (str (io/file dest "SKILL.md")
                   ", "
                   (io/file dest marker)
                   (when project (str ", " link)))]
    (when (and linked?
               (not (and (Files/isSymbolicLink link)
                         (= relative (Files/readSymbolicLink link))
                         installed?)))
      (throw (ex-info (str "Refusing unrelated project loader: " link)
                      {:type :collision})))
    (when (and (exists-no-follow? path) (not (managed? dest)))
      (throw (ex-info (str "Refusing unrelated or modified skill destination: "
                           dest)
                      {:type :collision})))
    (case action
      "status" {:installed (boolean installed?),
                :directory (str dest),
                :project-link (when linked? (str link)),
                :message (str (cond (not installed?) "Not installed: "
                                    (and project (not linked?))
                                      "Missing project link: "
                                    :else "Installed: ")
                              files)}
      "remove" (if (exists-no-follow? path)
                 (do (when linked? (Files/delete link))
                     (doseq [name ["SKILL.md" marker]]
                       (Files/delete (.resolve path ^String name)))
                     (Files/delete path)
                     (str "Removed: " files))
                 (str "Not installed: " dest))
      "setup"
        (do (when-not (exists-no-follow? path)
              (Files/createDirectories
                (.toPath parent)
                (make-array java.nio.file.attribute.FileAttribute 0))
              (let [staging (Files/createTempDirectory
                              (.toPath parent)
                              ".denote-skill-"
                              (make-array java.nio.file.attribute.FileAttribute
                                          0))]
                (try (spit (str staging "/SKILL.md") loader)
                     (spit (str staging "/" marker) ownership)
                     (Files/move staging
                                 path
                                 (make-array java.nio.file.CopyOption 0))
                     (finally
                       (Files/deleteIfExists (.resolve staging "SKILL.md"))
                       (Files/deleteIfExists (.resolve staging ^String marker))
                       (Files/deleteIfExists staging)))))
            (when (and project (not linked?))
              (Files/createDirectories
                (.getParent ^java.nio.file.Path link)
                (make-array java.nio.file.attribute.FileAttribute 0))
              (Files/createSymbolicLink
                link
                relative
                (make-array java.nio.file.attribute.FileAttribute 0)))
            (str (if (and installed? (or (not project) linked?))
                   "Unchanged: "
                   "Installed denote skill loader: ")
                 files)))))
