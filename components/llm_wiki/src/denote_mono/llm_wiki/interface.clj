(ns denote-mono.llm-wiki.interface
  "LLM-maintained wiki silos: scaffolding, index and log upkeep, lint
  checks, and the pi sessions that ingest, query, and audit."
  (:require [denote-mono.llm-wiki.core :as core]
            [denote-mono.llm-wiki.index :as index]
            [denote-mono.llm-wiki.lint :as lint]
            [denote-mono.llm-wiki.scaffold :as scaffold]
            [denote-mono.llm-wiki.source :as source]))

(defn scaffold [context] (scaffold/scaffold context))

(defn regenerate-index [context] (index/regenerate-index context))

(defn append-log [context entry] (scaffold/append-log context entry))

(defn sha256 [text] (source/sha256 text))

(defn prepare-source
  [context source-path opts]
  (source/prepare-source context source-path opts))

(defn ingest-history
  [context source-path]
  (scaffold/ingest-history context source-path))

(defn lint [context opts] (lint/lint context opts))

(defn new-note
  "Create a wiki note from {:title :keywords :parent :body :sources}."
  [context note]
  (core/new-note context note))

(defn finish
  "Close the agent's ingest run, or report what blocks that."
  [context opts]
  (core/finish context opts))

(defn validate-source! [source-path] (core/validate-source! source-path))

(defn ingest [context source-path opts] (core/ingest context source-path opts))

(defn ingest-prepared
  [context prepared opts]
  (core/ingest-prepared context prepared opts))

(defn query [context question opts] (core/query context question opts))

(defn deep-lint [context opts] (core/deep-lint context opts))
