(ns denote-mono.skill.interface
  "Version-matched agent guidance and safe loader installation."
  (:require [denote-mono.skill.core :as core]))

(defn show [] (core/show))
(defn lifecycle [action target env cwd] (core/lifecycle action target env cwd))
