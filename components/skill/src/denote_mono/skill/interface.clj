(ns denote-mono.skill.interface
  "Version-matched agent guidance and safe loader installation."
  (:require [denote-mono.skill.core :as core]))

(defn show [] (core/show))
(defn setup [target env cwd] (core/setup target env cwd))
