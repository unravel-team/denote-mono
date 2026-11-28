(ns denote-mono.cli.skill-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [denote-mono.cli.core :as cli])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

(defn- temp-dir
  []
  (str (Files/createTempDirectory "denote-skill-test"
                                  (make-array FileAttribute 0))))

(deftest config-independent-guide-and-install
  (let [root (temp-dir)
        harness {:env {"HOME" root}, :cwd root}
        run #(cli/run (into ["--config" (str root "/missing.edn") "skill"] %)
                      harness)
        guide (run ["show"])
        target (str root "/skills")
        file (str target "/denote/SKILL.md")]
    (is (= 0 (:exit guide)))
    (is (str/starts-with? (:out guide) "---\nname: denote\n"))
    (is (= 0 (:exit (run ["setup" "--target" target]))))
    (let [loader (slurp file)]
      (is (str/includes? loader "denote skill show"))
      (is (= 0 (:exit (run ["setup" "--target" target]))))
      (is (= loader (slurp file))))
    (is (= 0 (:exit (run ["setup"]))))
    (is (.isFile (java.io.File. (str root "/.agents/skills/denote/SKILL.md"))))
    (doseq [args [["show" "--target" target] ["show" "extra"] ["setup" "extra"]
                  ["setup" "--unknown"]]]
      (is (= 2 (:exit (run args)))))))

(deftest project-lifecycle
  (let [home (temp-dir)
        cwd (temp-dir)
        run #(cli/run ["skill" % "--project"] {:env {"HOME" home}, :cwd cwd})]
    (is (str/starts-with? (:out (run "status")) "Not installed:"))
    (is (zero? (:exit (run "setup"))))
    (is (str/starts-with? (:out (run "status")) "Installed:"))
    (let [link (.toPath (java.io.File. cwd ".claude/skills/denote"))]
      (is (= "../../.agents/skills/denote" (str (Files/readSymbolicLink link))))
      (is (zero? (:exit (run "remove"))))
      (is (not (Files/isSymbolicLink link))))
    (is (not (.exists (java.io.File. cwd ".agents/skills/denote"))))
    (is (not (.exists (java.io.File. home ".agents"))))))

(deftest setup-refuses-unrelated-and-modified-destinations
  (doseq [kind [:directory :file :symlink :modified :extra-file :child-symlink]]
    (let [root (temp-dir)
          dest (str root "/denote")
          harness {:env {"HOME" root}, :cwd root}
          setup #(cli/run ["skill" "setup" "--target" root] harness)
          outside (str root "/outside")]
      (.mkdirs (java.io.File. outside))
      (spit (str outside "/SKILL.md") "Keep outside untouched")
      (case kind
        :directory (do (.mkdirs (java.io.File. dest))
                       (spit (str dest "/SKILL.md") "Owner guide"))
        :file (spit dest "Owner file")
        :symlink (Files/createSymbolicLink (.toPath (java.io.File. dest))
                                           (.toPath (java.io.File. outside))
                                           (make-array FileAttribute 0))
        (:modified :extra-file :child-symlink)
          (do (is (= 0 (:exit (setup))))
              (case kind
                :modified (spit (str dest "/SKILL.md") "Owner modifications")
                :extra-file (spit (str dest "/notes.txt") "Keep extra")
                :child-symlink
                  (do (Files/delete (.toPath (java.io.File. (str dest
                                                                 "/SKILL.md"))))
                      (Files/createSymbolicLink
                        (.toPath (java.io.File. (str dest "/SKILL.md")))
                        (.toPath (java.io.File. (str outside "/SKILL.md")))
                        (make-array FileAttribute 0))))))
      (let [before
              (if (= kind :file) (slurp dest) (slurp (str dest "/SKILL.md")))]
        (is (= 4 (:exit (setup))) (str kind))
        (doseq [verb ["status" "remove"]]
          (is (= 4 (:exit (cli/run ["skill" verb "--target" root] harness)))
              (str kind)))
        (is (= before
               (if (= kind :file)
                 (slurp dest)
                 (slurp (str dest "/SKILL.md")))))))))
