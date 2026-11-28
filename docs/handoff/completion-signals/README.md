# Completion Signals

One JSON file per finished or blocked task, named `<task-id>.json`. Each signal is
the verifiable evidence that backs a `done` or `blocked` status in
`docs/handoff/manifest.json`.

## Naming

`<task-id>.json` where `task-id` is kebabe-case (e.g. `distilled-hints-wiring.json`).

## Invariant

Every `done` or `blocked` entry in `manifest.json` MUST have a matching signal
file here, and every signal file here MUST have a matching manifest entry.
Run `tools/handoff/validate-handoff.ps1` to enforce this.

## Signal Fields

See `docs/handoff/protocol.md` for the full field reference. The `evidence` array
is the most important part: each item must cite an exact `file`, optional `line`,
the exact `command` run, its `exit_code`, an `output_snippet`, and a `status`
(`PASS` / `FAIL` / `BLOCKED`).

## When to write a signal

- When a task moves to `done`: write the signal BEFORE updating the manifest to
  `done` (so evidence exists first).
- When a task moves to `blocked`: write the signal with `blockers` populated.
- Never delete a signal; it is the historical record of what was verified.
