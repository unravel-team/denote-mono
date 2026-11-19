# 20. Keep one LLM wiki per body of work, with the default wiki as hub

Date: 2026-10-11

[<- Prev](0019-run-the-llm-wiki-agent-as-a-pi-session.md) | [Next ->](0021-expose-deterministic-wiki-commands-and-a-live-agent-skill.md)

## Status

Accepted

## Context

One wiki had come to hold several clients, personal projects, and
general technical notes under top-level sequences. That cannot be shared
with a client, archived when an engagement ends, or kept from leaking:
an ingest for one client reads, and freely cites, notes about another.
We want a wiki per client and per independently tracked project, created
on demand, and still want the connections between them to be found.

## Decision

We will make each body of work its own llm-wiki silo and treat the
`:default-llm-wiki-silo` as the hub.

`denote silo new NAME --path DIR [--llm-wiki]` registers a silo and
creates it. It edits the config file as text with rewrite-clj, so
comments and layout survive, loads and validates the result before
replacing the original, and refuses a directory that overlaps another
silo.

A session writes to exactly one wiki. An ingest into the hub is told
every other configured silo and may read them; an ingest into any other
wiki is told to stay inside it. Query and `lint --deep`, which write
nothing, may read every silo. Connections across silos are therefore
recorded in the hub, in prose naming the silo and the note.

Cross-silo links are deliberately not designed yet: `denote:` links
remain local to a wiki, and `lint` continues to treat an identifier it
cannot find as broken.

## Consequences

Positive: a client's wiki is one folder containing only that client,
and creating one is a single command an agent can run.

Negative: the reading rules are instructions in a prompt. pi has a shell
and the user's permissions, so separation holds only as far as the
model follows them; real confinement needs pi run in a container.
Connections written as prose are not checked by `lint` and do not
survive a note being retitled. Splitting an existing mixed wiki is
manual work.

Neutral: rewrite-clj joins the native image; `silo list` gains a column
marking llm-wiki silos.
