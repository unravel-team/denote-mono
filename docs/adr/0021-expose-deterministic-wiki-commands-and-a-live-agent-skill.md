# 21. Expose deterministic wiki commands and a live agent skill

Date: 2026-11-19

[<- Prev](0020-keep-one-llm-wiki-per-body-of-work-with-the-default-wiki-as-hub.md)

## Status

Accepted

Supersedes [19. Run the llm-wiki agent as a pi session](0019-run-the-llm-wiki-agent-as-a-pi-session.md)

## Context

The calling agent already owns a conversation, its model access, and its tools.
An internal pi session creates a second agent lifecycle and configuration surface.
Its temporary environment-selected ingest state prevents another session from finishing the work.
Source preservation, note identity, provenance, indexing, and lint do not require model access.

## Decision

We will expose deterministic Clojure commands for every bookkeeping step.
The calling agent supplies source coverage judgments, note bodies, answers, and semantic audits.
Persistent UUID records make ingest state explicit through `--run ID`.
Start captures the source, note snapshot, and structural lint baseline.
Finish records changes and completion or a handoff.
One ingest stays open per wiki because a whole-wiki snapshot cannot attribute concurrent edits.

We will remove internal ingest/query orchestration, deep lint, pi launch code, and model configuration without compatibility aliases.
Existing note search and sequence commands remain available.
The new wiki commands cover start, status, read, new, update, link, finish, history, index, log, and lint.
Saved answers use new with validated `denote:` citations.

We will deliver the workflow through `denote skill show`.
Skill setup installs a stable discovery loader that requests the live guide from the executing CLI.
It refuses unrelated or modified destinations instead of replacing them.
Neither skill command loads application configuration.

## Consequences

The CLI no longer needs an agent executable, model credentials, or a parallel model configuration.
Separate agent sessions can inspect and finish the same explicit ingest record.
Tests exercise real CLI commands and files instead of simulating pi behavior.

The caller must now perform the editorial workflow and decide whether source coverage is complete.
Successful finish proves only that the run introduced no new structural lint problems.
Locks coordinate denote commands, not arbitrary editor writes.
Run records are local bookkeeping, not authorization or a transaction across all wiki files.

Existing owner instructions remain unchanged because scaffold only creates missing files.
Agents must read the live skill to learn the new commands.
Historical records remain evidence rather than an automatic skip or conversation-resume mechanism.
