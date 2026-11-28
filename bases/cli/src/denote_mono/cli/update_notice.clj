(ns denote-mono.cli.update-notice
  (:require [clojure.java.io :as io]
            [clojure.string :as str])
  (:import
    (java.lang ProcessBuilder$Redirect)
    (java.net HttpURLConnection URI)
    (java.nio.channels FileChannel)
    (java.nio.file Files LinkOption StandardOpenOption StandardCopyOption)
    (java.nio.file.attribute FileAttribute)))

(def worker-arg "--denote-release-check-worker")
(def ^:private release-url
  "https://github.com/unravel-team/denote-mono/releases/")
(def ^:private version-pattern #"[0-9]{1,10}\.[0-9]{1,10}\.[0-9]{1,10}")
(def ^:private no-follow (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))

(defn enabled?
  [version env]
  (and (re-matches version-pattern version)
       (not= "1" (get env "DENOTE_NO_UPDATE_CHECK"))))

(defn cache-dir
  [env]
  (let [absolute #(when (and % (.isAbsolute (io/file %))) %)]
    (when-let [base (or (absolute (get env "XDG_CACHE_HOME"))
                        (some-> (absolute (get env "HOME"))
                                (io/file ".cache")))]
      (io/file base "denote"))))

(defn- fresh?
  [^java.io.File file]
  (and (Files/isRegularFile (.toPath file) no-follow)
       (<= 0 (- (System/currentTimeMillis) (.lastModified file)) 86399999)))

(defn latest
  []
  (let [^HttpURLConnection connection
          (.openConnection (.toURL (URI. (str release-url "latest"))))]
    (try (.setRequestMethod connection "HEAD")
         (.setInstanceFollowRedirects connection false)
         (.setConnectTimeout connection 2000)
         (.setReadTimeout connection 2000)
         (when (<= 300 (.getResponseCode connection) 399)
           (let [url (or (.getHeaderField connection "Location") "")
                 prefix (str release-url "tag/v")]
             (when (str/starts-with? url prefix)
               (re-matches version-pattern (subs url (count prefix))))))
         (finally (.disconnect connection)))))

(defn- save!
  [dir file value]
  (let [tmp (Files/createTempFile (.toPath (io/file dir))
                                  "release-"
                                  ".tmp"
                                  (make-array FileAttribute 0))]
    (try (spit (.toFile tmp) value)
         (Files/move tmp
                     (.toPath (io/file file))
                     (into-array java.nio.file.CopyOption
                                 [StandardCopyOption/ATOMIC_MOVE
                                  StandardCopyOption/REPLACE_EXISTING]))
         (finally (Files/deleteIfExists tmp)))))

(defn refresh!
  [dir fetch]
  (try (when dir
         (let [file (io/file dir "release-check")]
           (.mkdirs (io/file dir))
           (with-open [channel (FileChannel/open
                                 (.toPath (io/file dir "release.lock"))
                                 (into-array java.nio.file.OpenOption
                                             [StandardOpenOption/CREATE
                                              StandardOpenOption/WRITE
                                              LinkOption/NOFOLLOW_LINKS]))]
             (when-let [lock (.tryLock channel)]
               (try (when-not (fresh? file)
                      (save! dir file "-")
                      (when-let [version (fetch)] (save! dir file version)))
                    (finally (.release lock)))))))
       (catch Exception _ nil)))

(defn show!
  [dir version argv]
  (try (when dir
         (let [file (io/file dir "release-check")]
           (if (fresh? file)
             (when (<= (.length file) 32)
               (let [cached (slurp file)
                     parts #(mapv parse-long (str/split % #"\."))]
                 (when (and (re-matches version-pattern cached)
                            (pos? (compare (parts cached) (parts version))))
                   (binding [*out* *err*]
                     (println (str "denote v"
                                   cached
                                   " is available. Run: denote update"))))))
             (-> (ProcessBuilder. ^java.util.List argv)
                 (.redirectInput (io/file "/dev/null"))
                 (.redirectOutput ProcessBuilder$Redirect/DISCARD)
                 (.redirectError ProcessBuilder$Redirect/DISCARD)
                 (.start)))))
       (catch Exception _ nil)))
