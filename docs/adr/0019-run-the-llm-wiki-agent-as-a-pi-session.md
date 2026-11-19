# 19. Run the llm-wiki agent as a pi session

Date: 2026-10-11

[<- Prev](0018-split-an-llm-wiki-into-raw-and-wiki-folders.md) | [Next ->](0020-keep-one-llm-wiki-per-body-of-work-with-the-default-wiki-as-hub.md)

## Status

Superseded by [21. Expose deterministic wiki commands and a live agent skill](0021-expose-deterministic-wiki-commands-and-a-live-agent-skill.md)

Supersedes [12. Run the llm-wiki agent in-process with deterministic tools](0012-run-the-llm-wiki-agent-in-process-with-deterministic-tools.md)

Supersedes [13. Run the llm-wiki agent on DSCloj ReAct](0013-run-the-llm-wiki-agent-on-dscloj-react.md)

## Context

ADR 12 kept the agent inside `denote`: a ReAct loop over five tools the
executor implemented, so the model could never choose a file name, a
sequence, or a path. That made the invariants unbreakable, and it made
the agent weak. It saw the extracted source once, as one prompt; it
could replace a note's body but not edit it; it had a fixed round
budget and a hand-built handoff when the budget ran out; and nobody
could watch it work, correct it, or ask it to redo a note. Ingesting a
substantial source is a working session, and the tool we already use
for working sessions is the pi coding agent. The loop also cost us
DSCloj and litellm in the native image and a provider configuration
parallel to the one pi already has.

## Decision

We will run ingest, query, and `lint --deep` as pi sessions started in
the wiki root, and keep in `denote` only what is deterministic.

Before the session, `denote` prepares the source, preserves it under
`raw/` (with the extracted text of a PDF or page beside it), and decides
skip or resume. After it, `denote` compares the notes with a snapshot
taken beforehand to learn what was created, changed, or deleted,
regenerates the index, and writes the log entry.

During the session the invariants are kept by commands and by a gate
rather than by an executor. The conventions live in `AGENTS.md` at the
wiki root, which pi loads itself. Notes are created with `denote
llm-wiki new`, which assigns file name, identifier, and sequence and
writes the Sources section. The agent ends an ingest with `denote
llm-wiki finish`, which lints the wiki and refuses while the session has
introduced a problem that was not there when it began; only a passed
gate makes the ingest `complete`. A run reaches these commands through
the `DENOTE_LLM_WIKI_RUN` environment variable, which names a directory
holding the pre-session lint baseline.

An ingest opens pi interactively on a terminal and unattended (`pi
--print`) otherwise; a query or an audit prints its reply and runs
without the edit and write tools. Each ingest has a named pi session,
recorded in the log, and an unfinished ingest resumes it. The `llm`
component, DSCloj, and the `:llm` config are removed; the model is pi's,
optionally overridden by `:agent :model`.

## Consequences

Positive: the agent can read the source piecemeal, search, edit in
place, and be steered by a person mid-run; resuming continues the actual
conversation; the binary sheds the LLM client stack; and providers and
credentials are configured in one place.

Negative: the invariants are now detected instead of prevented. An agent
with a shell can write a badly named file, edit `index.md`, or touch
`raw/`; the gate catches what `lint` can see, and nothing catches an
edit to `raw/`. `denote llm-wiki` now requires pi, a separately
installed program whose flags we depend on. Tests no longer script model
turns: they substitute the process runner and play the agent through the
same `denote` commands, which leaves pi's own behaviour untested here.

Neutral: unattended runs give no progress beyond pi's own stderr; a
session's transcript lives in pi's session store, outside the wiki.
