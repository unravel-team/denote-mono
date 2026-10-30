(ns denote-mono.rename.interface-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [denote-mono.rename.interface :as rename])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

(def ^:dynamic *root* nil)

(defn- rename-fixture
  [f]
  (let [root (str (Files/createTempDirectory "denote-rename-test"
                                             (make-array FileAttribute 0)))]
    (spit (str root "/20240101T000000--alpha__one.org")
          (str "#+title:      alpha\n"
               "#+date:       [2024-01-01 Mon 00:00]\n" "#+filetags:   :one:\n"
               "#+identifier: 20240101T000000\n" "\nBody\n"))
    (spit (str root "/20240102T000000--beta__two.org") "no front matter\n")
    (spit (str root "/plain-note.org") "plain\n")
    (binding [*root* (.getCanonicalPath (java.io.File. root))] (f))))

(use-fixtures :each rename-fixture)

(defn- context [] {:silo {:name :test, :path *root*}, :config {}})

(deftest plan-rename-title-test
  (let [file (str *root* "/20240101T000000--alpha__one.org")
        plan (rename/plan-rename file {:title "New Alpha"} (context) {})]
    (testing "destination renames only the title component"
      (is (str/ends-with? (:destination plan)
                          "/20240101T000000--new-alpha__one.org")))
    (testing "old and new components are recorded"
      (is (= "alpha" (get-in plan [:old :title])))
      (is (= "New Alpha" (get-in plan [:new :title]))))
    (testing "front matter sync plans a title line change"
      (is (some #(= :title (:component %))
                (get-in plan [:content-change :actions]))))))

(deftest plan-rename-keep-and-remove-test
  (let [file (str *root* "/20240101T000000--alpha__one.org")]
    (testing "omitted components are kept"
      (let [plan (rename/plan-rename file {:title "x"} (context) {})]
        (is (= ["one"] (get-in plan [:new :keywords])))))
    (testing "explicit empty string removes the component"
      (let [plan (rename/plan-rename file {:title ""} (context) {})]
        (is (nil? (get-in plan [:new :title])))
        (is (str/ends-with? (:destination plan)
                            "/20240101T000000__one.org"))))))

(deftest plan-rename-generates-id-test
  (testing "file without identifier gets one from --date"
    (let [plan (rename/plan-rename (str *root* "/plain-note.org")
                                   {:date "2024-12-09 10:55:50",
                                    :title "plain note"}
                                   (context)
                                   {:front-matter :none})]
      (is (= "20241209T105550" (get-in plan [:new :identifier])))
      (is (str/ends-with? (:destination plan)
                          "/20241209T105550--plain-note.org"))))
  (testing "plain filenames keep their stem as the default title"
    (let [file (str *root* "/Vedang_Manerikar_Pancard.pdf")
          _ (spit file "pdf")
          plan (rename/plan-rename file
                                   {:date "2017-09-06 11:07:31"}
                                   (context)
                                   {:front-matter :none})]
      (is (= "Vedang_Manerikar_Pancard" (get-in plan [:new :title])))
      (is (str/ends-with? (:destination plan)
                          "/20170906T110731--vedang-manerikar-pancard.pdf"))))
  (testing "valid Denote files without titles keep no title"
    (let [file (str *root* "/20240103T000000.org")
          _ (spit file "content")
          plan (rename/plan-rename file {} (context) {:front-matter :none})]
      (is (nil? (get-in plan [:new :title])))
      (is (str/ends-with? (:destination plan) "/20240103T000000.org")))))

(deftest plan-rename-partial-names-test
  (doseq [[source expected]
            [["implement-opentelemetry-extension__inprogress"
              "20241209T105550--implement-opentelemetry-extension__inprogress"]
             ["plain__two_one.org" "20241209T105550--plain__one_two.org"]
             ["plain==1a.org" "20241209T105550==1a--plain.org"]
             ["plain@@custom.org" "@@custom--plain.org"]
             ["20240103T000000plain.org" "20240103T000000--plain.org"]
             ["plain==1a__one@@custom.org" "@@custom==1a--plain__one.org"]
             ["plain@@custom__one==1a.org" "@@custom==1a--plain__one.org"]
             ["20240103T000000plain==1a__one.org"
              "20240103T000000==1a--plain__one.org"]
             ["plain__one.org.gpg" "20241209T105550--plain__one.org.gpg"]
             ["plain__one.org.age" "20241209T105550--plain__one.org.age"]
             ["plain__one_two_.org" "20241209T105550--plain__one_two.org"]
             ["plain==a+b.org" "20241209T105550==ab--plain.org"]
             ["__one.org" "20241209T105550__one.org"]
             ["==1a.org" "20241209T105550==1a.org"]
             ["@@custom.org" "@@custom.org"]
             ["--explicit__one.org" "20241209T105550--explicit__one.org"]]]
    (testing source
      (let [file (str *root* "/" source)
            _ (spit file "Body\n")
            plan (rename/plan-rename file
                                     {:date "2024-12-09 10:55:50"}
                                     (context)
                                     {:front-matter :none})]
        (is (= (str *root* "/" expected) (:destination plan)))))))

(deftest plan-rename-partial-name-overrides-test
  (let [file (str *root* "/plain==1a__one@@custom.org")]
    (spit file "Body\n")
    (doseq [[changes expected]
              [[{:keywords [], :signature "", :identifier "new"}
                "@@new--plain.org"]
               [{:keywords ["two"], :signature "2b", :identifier "new"}
                "@@new==2b--plain__two.org"]
               [{:title "replacement"} "@@custom==1a--replacement__one.org"]
               [{:title ""} "@@custom==1a__one.org"]]]
      (testing (str changes)
        (is (= (str *root* "/" expected)
               (:destination (rename/plan-rename file
                                                 changes
                                                 (context)
                                                 {:front-matter :none}))))))))

(deftest plan-rename-containment-test
  (testing "file outside the silo is rejected"
    (is (thrown? Exception
                 (rename/plan-rename "/etc/hosts" {:title "x"} (context) {})))))

(deftest apply-plan-test
  (let [file (str *root* "/20240101T000000--alpha__one.org")
        plan (rename/plan-rename file {:title "Renamed"} (context) {})
        applied (rename/apply-plan (rename/validate-plan plan {}) {})]
    (is (:applied applied))
    (is (.exists (java.io.File. ^String (:destination plan))))
    (testing "front matter was rewritten in the new file"
      (is (str/includes? (slurp (:destination plan)) "#+title:      Renamed")))
    (testing "body preserved"
      (is (str/includes? (slurp (:destination plan)) "Body")))))

(deftest validate-plan-collision-test
  (let [file (str *root* "/20240102T000000--beta__two.org")
        ;; alpha's filename already exists
        plan (rename/plan-rename file
                                 {:identifier "20240101T000000",
                                  :title "alpha",
                                  :keywords ["one"]}
                                 (context)
                                 {:front-matter :none})]
    (is (thrown? Exception (rename/validate-plan plan {})))))

(deftest front-matter-none-mode-test
  (let [file (str *root* "/20240102T000000--beta__two.org")
        plan (rename/plan-rename file
                                 {:title "Gamma"}
                                 (context)
                                 {:front-matter :none})]
    (is (nil? (:content-change plan)))))

(deftest apply-batch-stops-on-failure-test
  (spit (str *root* "/20240103T000000--x__two.org") "occupied")
  (let [file-a (str *root* "/20240101T000000--alpha__one.org")
        file-b (str *root* "/20240102T000000--beta__two.org")
        plan-a (rename/plan-rename file-a
                                   {:title "ok"}
                                   (context)
                                   {:front-matter :none})
        ;; plan-b collides with the occupied path at apply time
        plan-b (rename/plan-rename file-b
                                   {:identifier "20240103T000000", :title "x"}
                                   (context)
                                   {:front-matter :none})
        {:keys [applied failed]} (rename/apply-batch [plan-a plan-b] {})]
    (is (= 1 (count applied)))
    (is failed)))
