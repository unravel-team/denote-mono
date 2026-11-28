(ns denote-mono.cli.update-notice-test
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is]]
            [denote-mono.cli.update-notice :as notice])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)
           (java.util.concurrent TimeUnit)))

(defn- temp-dir
  []
  (.toFile (Files/createTempDirectory "denote-notice"
                                      (make-array FileAttribute 0))))

(deftest cached-checks
  (let [dir (temp-dir)
        file (io/file dir "release-check")
        calls (atom 0)
        failed #(do (swap! calls inc) (throw (ex-info "offline" {})))
        stderr (java.io.StringWriter.)]
    (notice/refresh! dir failed)
    (notice/refresh! dir failed)
    (is (= 1 @calls))
    (is (.setLastModified file 1))
    (notice/refresh! dir (constantly "1.10.0"))
    (is (= ""
           (with-out-str (binding [*err* stderr]
                           (notice/show! dir "1.9.0" [])))))
    (is (re-find #"1.10.0.*denote update" (str stderr)))
    (is (not (notice/enabled? "dev" {})))
    (is (not (notice/enabled? "1.2.3" {"DENOTE_NO_UPDATE_CHECK" "1"})))
    (is (= (io/file dir "denote")
           (notice/cache-dir {"XDG_CACHE_HOME" (str dir)})))))

;; Separate foreground process so the test observes real OS pipe EOF.
(defn -main
  [dir]
  (notice/show! (io/file dir)
                "1.2.3"
                ["/bin/sh" (str (io/file dir "slow.sh")) dir])
  (println "done"))

(deftest slow-worker-does-not-retain-command-pipes
  (let [dir (temp-dir)
        stop (io/file dir "stop")]
    (spit
      (io/file dir "slow.sh")
      "touch \"$1/started\"; i=0; while [ ! -f \"$1/stop\" ] && [ $i -lt 20 ]; do sleep 1; i=$((i+1)); done; exit 1\n")
    (let [proc (.start (ProcessBuilder.
                         ^java.util.List
                         [(str (io/file (System/getProperty "java.home")
                                        "bin/java")) "-cp"
                          (System/getProperty "java.class.path") "clojure.main"
                          "-m" "denote-mono.cli.update-notice-test" (str dir)]))
          stdout (future (slurp (.getInputStream proc)))
          stderr (future (slurp (.getErrorStream proc)))]
      (try (is (.waitFor proc 30 TimeUnit/SECONDS))
           (is (= "done\n" (deref stdout 2000 :open)))
           (is (= "" (deref stderr 2000 :open)))
           (is (.exists (io/file dir "started")))
           (finally (spit stop "done") (.destroy proc))))))
