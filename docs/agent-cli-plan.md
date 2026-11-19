# Agent-complete denote CLI

## Decision and scope

Replace internal agents with deterministic Clojure commands. The calling agent owns reasoning, source coverage, answers, and semantic review. Denote owns source preservation, identifiers, Folgezettel placement, provenance, explicit ingest records, index generation, and logs. No model configuration, subprocess agent, compatibility command, or model fallback remains.

Existing architecture decisions 0012, 0013, and 0019 describe historical approaches; the new decision supersedes 0019 rather than erasing its history.

## Review inventory (before implementation)

All paths below are relative to the repository; line numbers refer to baseline 09e850bc.

- `components/llm_wiki/src/denote_mono/llm_wiki/agent.clj:7-24`: constructs pi argv, selects explicit or configured model, appends instructions, selects read-only tools/session/interactive output. `:25-48` launches pi through process/run or run-interactive, propagates ingest environment and reports tool failure. This is the sole live model/agent execution boundary; no direct HTTP model SDK remains.
- `components/llm_wiki/src/denote_mono/llm_wiki/core.clj:310-383`: ingest scaffolds wiki, preserves original source and extracted text, selects/resumes pi session, snapshots notes and lint baseline, creates temporary run state, launches agent at :333, reads finish outcome, deletes temporary state, regenerates index, diffs notes, and logs source hash/metadata, session, changes and completion/handoff.
- `core.clj:161-213`: ingest prompt tells agent to read entire source, index and overlapping notes; extend existing notes; create focused notes under suitable parents; add Sources and bidirectional links; finish or hand off remaining work. Hub prompt at :42-74 permits reading other silos but never writing them; other wikis stay local.
- `core.clj:215-303`: skip complete unchanged sources, otherwise continue prior ingest. Old fallback to mtime/date and pi session selection are removed with orchestration; source hash and previous record remain inspectable evidence, not a reason to hide work.
- `core.clj:85-123`: new-note defaults source from environment-selected active run, assigns sequence/identifier and appends Sources.
- `core.clj:135-158`: finish requires environment-selected temporary run, checks wiki-root match, records remaining work or compares lint against baseline. Completion proves only no newly introduced structural lint problems, not semantic coverage.
- `core.clj:388-484`: query prompt reads index/relevant notes and requires cited, wiki-only answers; read-only-session launches pi at :459. `query --save` creates answer note under first cited note, appends cited Sources, refreshes index and logs query. Interactive queries cannot save a captured answer.
- `core.clj:488-502`: deep lint launches read-only pi to find contradictions, stale claims, duplication and incorrect parents, returning a Markdown report.
- `components/llm_wiki/src/denote_mono/llm_wiki/run.clj:1-47`: temporary run directory selected by `DENOTE_LLM_WIKI_RUN`; state and finish receipts disappear when launcher exits.
- `components/config/src/denote_mono/config/core.clj:13-14,32`: `:agent :model` and `:tools :pi` defaults; generated init config includes defaults.
- `bases/cli/src/denote_mono/cli/core.clj:693-708`: model, deep, interactive, print, fresh, save options. `:1022-1109` terminal/progress/session and multi-source orchestration; `:1129-1203` finish, query and deep-lint dispatch; `:1388-1416` pi health check. Top-level help/command tables also advertise agent paths.
- `components/llm_wiki/src/denote_mono/llm_wiki/scaffold.clj:16-75`: generated AGENTS instructions assume pi startup and direct edits. Update to refer to live skill and deterministic commands, but do not overwrite existing owner instructions.
- Hidden helper `.agents/skills/llm-wiki-capture/scripts/capture_to_llm_wiki.py:84-99,147-148,173-196` writes a conversation packet, invokes `denote llm-wiki ingest --print`, forwards `--model` and `--fresh`, and optionally runs lint after success. Its static `SKILL.md:8-34,54-61,118-119` teaches internal pi sessions. Final tracked-file inspection found this additional indirect launch path. Remove both obsolete files, including the Python helper. The main agent now writes its own source packet and follows the Clojure-delivered live guide.
- Tests in `components/llm_wiki/test/.../interface_test.clj` and `bases/cli/test/.../llm_wiki_test.clj` mock pi launches. Replace obsolete orchestration coverage with real CLI lifecycle and filesystem assertions. Preserve independent source, provenance, lint, scaffold and index tests.
- README, docs/{llm-wiki,configuration,installation,development,usage}.md describe internal agents and require updating. Historical ADRs remain historical. Build files contain no live model dependency; remove stale comments if found.

## Replacement surface

Existing find/grep/links/backlinks/seq commands supply discovery. Add the following under `llm-wiki`:

- `start SOURCE`: prepare local file/PDF/URL, scaffold, preserve immutable raw copy and extracted text, record source metadata, note snapshot and lint baseline in `<wiki-root>/.denote/ingests/UUID.edn`; print EDN with run ID, source paths and previous ingest evidence. One source per command; caller controls batching.
- `status --run ID`: print persisted EDN state. No environment-selected run and no hidden singleton; use explicit ID on all run-aware commands. A wiki permits one open ingest at a time because a whole-wiki snapshot cannot attribute concurrent edits.
- `read FILE_OR_ID`: return a note or contained raw/scaffold file as text. Sources from start are readable without shell-dependent path interpretation. Binary originals should be read via their extracted sidecar.
- `new --title TITLE --body-file FILE [--parent SEQ] [--source REF]... [--run ID]`: preserve existing deterministic creation. Explicit run can supply source; otherwise sources are mandatory. Support validated denote: sources for agent-authored saved answers, removing internal query entirely.
- `update NOTE --body-file FILE [--source REF]... [--run ID]`: replace body while retaining front matter and merging existing Sources with explicit/run provenance. Never write raw or machine-maintained files through note mutation commands.
- `link NOTE --to ID`: append a validated note link without duplicating an existing target. Run twice for reciprocal links. No invented identifiers.
- `finish --run ID [--remaining TEXT]`: regenerate index, compare lint to start baseline, refuse new problems; otherwise persist terminal completion/handoff with note diff and append ingest log. Retried terminal finish must not append another entry. Closed runs stay readable and cannot authorize writes. Handoff is a terminal incomplete record; start the same source again to continue with prior evidence.
- `index`: regenerate index explicitly.
- `log --operation NAME --title TITLE [--detail TEXT]...`: append an explicit human/agent-authored activity, including query/audit results. Escape multiline input to avoid injected log records.
- `history SOURCE`: print previous ingest evidence (source hashes, changes, handoff).
- `lint [--fix]`: structural checks only. Semantic audit is the caller's job, taught by skill; `--deep` is removed.

Remove ingest/query agent commands and every model/session/interactive option rather than keep aliases. Ordinary note management is unchanged. Explicit records and logs are bookkeeping, not authentication or a transactional rollback facility. Completion does not certify source coverage. Mutations retain existing silo canonical-path containment.

## Skill delivery

`denote skill show` prints a bundled full guide, without loading config. `denote skill setup [--target PATH]` installs one discovery loader under PATH/denote/SKILL.md; default PATH is ~/.agents/skills. It calls `denote skill show` so guidance always matches the executing binary. Use regular files with an exact managed marker and loader verification; refuse unrelated directories, modified loaders and final symlinks. Repeated setup is idempotent. Tests install only in temporary directories, never user skill directories.

Guide teaches source trust boundaries, reading raw in full, start/status/history/finish, note creation and body replacement, Folgezettel placement, Sources, reciprocal links, finding existing notes, query citation/save using new, semantic audit, machine-only index/log, handoff, structural vs editorial completion and separate silo boundaries. No pi dependency or credentials.

## Commit and verification sequence

1. This review/design plan.
2. Deterministic lifecycle and CLI replacement, removal of internal agent/config; focused CLI and retained domain tests.
3. Skill show/setup and install safety CLI tests.
4. README, guides and ADR update; architecture outputs documenting implemented code.
5. Final validation/build adjustments if needed, then empty jj change.

Run `make format`, `make check`, `make test`, and `make native`. Inspect the native executable's `--help` and `skill show` output. Keep the binary in `projects/denote-cli/target` for validation without installing the binary or skill.

Track the architecture diagrams, HTML pages, and README. The diagram authoring tools are not included.
