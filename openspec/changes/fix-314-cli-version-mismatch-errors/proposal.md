## Why

#314: a user installed Mika in an emulator and drove it remotely through the official CLI with a bridge program, and ran into two kinds of version mismatch, neither of whose errors was enough to pin down the problem: against an old app without the `task_recovery` capability, the new CLI only says "Update the phone app to submit a recoverable request". It doesn't name which capability is missing, doesn't report the phone's current version (even though `discover()` has already got `server_version` from `GET /api/v1`), and still less says that "dropping `--request-id` lets you submit as usual", a workaround that is available right away; the three gates for steer / export / task_files likewise only have one vague sentence, "update the phone app". The maintainer's triage (TRIAGE-2026-11-18 §2.3) has scoped this: only make **explicit errors** for these two mismatches, and don't touch the emulator scenario itself.

## What Changes

- When the CLI's four capability gates (`--request-id`→`task_recovery`, `steer`→`task_steer`, `export`→`run_export`, attachments/download→`task_files`) trigger `incompatible_api`, the error message is unified as "phone Mika version (when known) + missing capability name + an actionable remedy"; the remedy for `--request-id` must state that you can drop this argument and submit as usual.
- The error JSON (the `--json` output and the stderr with exit code 2) gains the structured fields `capability` and `server_version` (when known), from which a bridge program can downgrade automatically (the #314 reporter worked around it by branching on exactly the error code).
- The `incompatible_api` row in the error table of `companions/mika/SKILL.md` is updated to pairing guidance (capability → the phone app needs updating / or drop the argument and retry).
- The direction where an old CLI doesn't recognize `--request-id` (argparse rejects it): already released old CLIs can't be changed retroactively; this is only documented in the pairing notes in SKILL.md, with no code change.

## Capabilities

### New Capabilities
- `cli-capability-errors`: the error contract of the CLI when the phone app lacks a capability: errors must be diagnosable (including the phone version and capability name) and actionable (giving a remedy), and provide structured fields for machine callers.

### Modified Capabilities

(None: `openspec/specs/` has no main spec yet; this change writes the spec for this capability for the first time.)

## Impact

- `companions/mika/scripts/mika_cli.py`: add the helper function `incompatible(info, capability, remedy)`; replace the `CliError` construction of the 4 gates (`run_with_files`, the steer/export branches of `execute`, `require_files`). The two `discover()` paths, 404 / api_version mismatch, keep their original messages (there is no server_version to report at that point).
- `companions/mika/tests/test_mika_cli.py`: the existing 3 `incompatible_api` assertions gain message and structured field checks; add a message assertion for the export gate.
- `companions/mika/SKILL.md`: 1 row of the error table + 1 sentence of the `--request-id` paragraph.
- The app side (Kotlin) is not changed: the API already advertises capabilities correctly, and old APKs can't be changed retroactively; the happy path that `RemoteCliContractTest` takes is not affected.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
