# RemoteMonitor Agent Handoff Protocol

This document defines how agents (including Hermes) communicate hand-offs and
proper completion of work in the RemoteMonitor repository. It is machine-readable
by design: `docs/handoff/manifest.json` is the source of truth, and each finished
task leaves a completion signal under `docs/handoff/completion-signals/`.

## Core Principles

1. **No hidden state.** Everything an agent needs to pick up another agent's work
   lives in `docs/handoff/`. A task is not "done" until its completion signal is
   written with verifiable evidence (file:line, command run, exit code, output).
2. **Single owner at a time.** A task has exactly one `owner`. An agent claims a
   task by setting `owner` and `status = "in_progress"`; it relinquishes by setting
   `status = "done"` (with a signal) or `status = "blocked"` (with a reason).
3. **Evidence over claims.** `PASS`/`done` must cite exact `file:line`, the exact
   command run, its exit code, and relevant output. Never mark complete from code
   reading alone.
4. **Statuses are honest.** Use `blocked` when something cannot be tested (device
   offline, server stopped, external dependency missing). Do not call it `done`.

## Directory Layout

```
docs/handoff/
├── protocol.md           # this file
├── manifest.json         # source of truth: task registry + current state
├── agents.json           # registered agents, capabilities, last_seen
├── completion-signals/   # one JSON file per finished task (<task-id>.json)
│   └── README.md
└── templates/
    └── task-template.json
```

## Task Lifecycle

```
claimed        in_progress       done / blocked
  |               |                 |
  v               v                 v
manifest: owner set   manifest: status   manifest: status + signal file
          + status=ip           = done     written under completion-signals/
```

### 1. Claim a task
- Pick a unique `task-id` (kebab-case, e.g. `distilled-hints-wiring`).
- Add an entry to `manifest.json` with `status = "claimed"`, `owner = <your-agent-id>`.
- Optionally set `status = "in_progress"` when work actually begins.

### 2. Do the work
- Edit files, run tests, run builds, probe live endpoints.
- Keep `manifest.json` current (`status = "in_progress"`, `notes` updated).

### 3. Proper completion
When the task is fully done:
- Set `manifest.json` entry `status = "done"`, `completed_at = <ISO-8601 UTC>`.
- Write `docs/handoff/completion-signals/<task-id>.json` containing:
  - `task-id`, `title`, `status`, `completed_at`
  - `evidence`: array of `{ file, line?, command, exit_code, output_snippet, status }`
  - `summary`: human-readable one-liner
  - `blockers`: [] (empty when done)
- Run `tools/handoff/validate-handoff.ps1` to confirm consistency.

### 4. Blocked
If work cannot proceed:
- Set `manifest.json` entry `status = "blocked"`.
- Write a completion signal with `status = "blocked"` and `blockers` listing exact
  root causes and the smallest safe fix.
- Another agent may unblock by resolving the blocker and repeating the lifecycle.

## Field Reference (manifest.json)

| Field | Type | Description |
|---|---|---|
| `task-id` | string | Unique kebab-case id |
| `title` | string | Human-readable title |
| `owner` | string | Agent id currently responsible |
| `status` | string | `claimed` \| `in_progress` \| `done` \| `blocked` |
| `created_at` | string | ISO-8601 UTC |
| `updated_at` | string | ISO-8601 UTC (touch on every change) |
| `completed_at` | string? | ISO-8601 UTC when status became `done`/`blocked` |
| `files` | string[] | Repo paths touched (absolute or repo-relative) |
| `evidence_ref` | string? | `completion-signals/<task-id>.json` |
| `blockers` | string[] | Reasons work is stuck (only for `blocked`) |
| `notes` | string | Free-form context for the next agent |

## Field Reference (completion signal)

| Field | Type | Description |
|---|---|---|
| `task-id` | string | Matches manifest entry |
| `title` | string | Matches manifest entry |
| `status` | string | `done` or `blocked` |
| `completed_at` | string | ISO-8601 UTC |
| `evidence` | array | Verifiable proof (see below) |
| `summary` | string | One-line summary for the next agent |
| `blockers` | array | Empty when `done`; reasons when `blocked` |

Each evidence item:
| Field | Type | Description |
|---|---|---|
| `file` | string | Repo path (e.g. `shared/src/analysis/DistilledHintsEngine.kt`) |
| `line` | int? | Relevant line number |
| `command` | string | Exact command run |
| `exit_code` | int | Exact exit code |
| `output_snippet` | string | Relevant output (truncated) |
| `status` | string | `PASS` / `FAIL` / `BLOCKED` |

## Validation

Run `tools/handoff/validate-handoff.ps1` from the repo root. It checks:
- Every `done`/`blocked` manifest entry has a matching signal file.
- Every signal file has a matching manifest entry.
- Evidence entries reference files that exist (where checkable).
- No two tasks share the same `owner` with `status = "in_progress"`.

## Example

See `docs/handoff/templates/task-template.json`.
