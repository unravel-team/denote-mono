(ns denote-mono.llm-wiki.interface
  "Deterministic wiki bookkeeping for a caller-owned editorial workflow."
  (:require [denote-mono.llm-wiki.core :as core]
            [denote-mono.llm-wiki.index :as index]
            [denote-mono.llm-wiki.lint :as lint]
            [denote-mono.llm-wiki.migration :as migration]
            [denote-mono.llm-wiki.run :as run]
            [denote-mono.llm-wiki.scaffold :as scaffold]
            [denote-mono.llm-wiki.source :as source]))

(defn scaffold [context] (scaffold/scaffold context))
(defn regenerate-index [context] (index/regenerate-index context))
(defn append-log [context entry] (scaffold/append-log context entry))
(defn record-log [context entry] (core/append-log context entry))
(defn sha256 [text] (source/sha256 text))
(defn prepare-source
  [context path opts]
  (source/prepare-source context path opts))
(defn ingest-history [context path] (scaffold/ingest-history context path))
(defn migrate-sources [context opts] (migration/migrate-sources context opts))
(defn lint [context opts] (lint/lint context opts))
(defn new-note [context opts] (core/new-note context opts))
(defn update-note [context ref opts] (core/update-note context ref opts))
(defn link-note [context ref target] (core/link-note context ref target))
(defn read-file [context ref] (core/read-file context ref))
(defn finish [context opts] (core/finish context opts))
(defn start [context path opts] (core/start context path opts))
(defn status [context id] (run/read-state context id))
(defn with-lock [context f] (core/with-lock context f))
