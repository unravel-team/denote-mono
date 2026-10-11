(ns denote-mono.config.interface
  "Config load/merge/validation."
  (:require [denote-mono.config.core :as core]))

(defn default-config [] core/default-config)

(defn config-path [env] (core/config-path env))

(defn expand-home [path env] (core/expand-home path env))

(defn load-config [opts] (core/load-config opts))

(defn merge-cli [config cli-opts] (core/merge-cli config cli-opts))

(defn init-plan
  "Plan first-run initialization: {:config-path :silo-name :silo-path
  :llm-wiki-path :env} -> {:config-path :config-text :dirs}. Pure."
  [opts]
  (core/init-plan opts))

(defn init-apply!
  "Create an init plan's directories and write its config file."
  [plan]
  (core/init-apply! plan))

(defn add-silo-text
  "Text of config file TEXT with silo SILO-KEY (ENTRY) added to :silos;
  comments and layout are preserved."
  [text silo-key entry]
  (core/add-silo-text text silo-key entry))

(defn new-config-text
  "Annotated text of a fresh config file holding the map ACTIVE."
  [active]
  (core/new-config-text active))

(defn validate [config] (core/validate config))
