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

(defn lifecycle
  [action target env cwd]
  (let [home (get env "HOME")
        _ (when (and (not target) (str/blank? home))
            (throw (ex-info "HOME is unset; supply --target PATH"
                            {:type :validation})))
        target (or target (str home "/.agents/skills"))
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
        path (.toPath dest)]
    (when (and (exists-no-follow? path) (not (managed? dest)))
      (throw (ex-info (str "Refusing unrelated or modified skill destination: "
                           dest)
                      {:type :collision})))
    (case action
      "status"
        (str (if (exists-no-follow? path) "Installed: " "Not installed: ") dest)
      "remove" (if (exists-no-follow? path)
                 (do (doseq [name ["SKILL.md" marker]]
                       (Files/delete (.resolve path ^String name)))
                     (Files/delete path)
                     (str "Removed: " dest))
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
            (str "Installed denote skill loader: " dest "/SKILL.md")))))
