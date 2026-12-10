## Context

The CLI (`companions/mika/scripts/mika_cli.py`, pure Python standard library) discovers the phone's capabilities through `GET /api/v1`: `server_version` + `capabilities` (`tasks` / `task_recovery` / `task_steer` / `run_export` / `task_files`…). Four gates throw `CliError("incompatible_api", …)` when a capability is missing, but the message is only one sentence, "update the phone app", and carries no structured fields; the bridge user in #314 could only guess the downgrade path blindly from the error code.

Constraints: **don't touch the emulator scenario itself** (as scoped by the maintainer's triage); don't touch the app side (old APKs can't be changed retroactively, and the capabilities advertisement of the new app is already correct); the CLI is aimed at agents/bridges, so the existing conventions that errors stay in English and stdout carries only JSON are unchanged.

## Goals / Non-Goals

- Goals: errors from the four gates are diagnosable (version + capability name) and actionable (a remedy sentence); the `--json` error object carries the structured fields `capability` / `server_version`; the error table in SKILL.md is updated to match.
- Non-Goals: don't change exit codes (a gate failure stays = 2); don't put a CLI/app version mapping table into the code (the capability advertisement already is the contract, the version number is only for humans to read); don't change argparse behavior (old CLIs rejecting `--request-id` can't be changed retroactively, it is only documented in SKILL.md).

## Decisions

1. **A single helper function `incompatible(info, capability, remedy)`** builds all four errors, instead of inline string building at each site; this guarantees the three elements "version (when known) + capability name + remedy" are never left out. `server_version` is written into the message and the field only when it is a non-empty string.
2. **Remedy sentences differ by operation**: the `--request-id` case says "you can drop this argument and submit as usual" (the task will run, it only loses recovery after a disconnect); steer/export/files have no argument to drop, so they only point to "update Mika on the phone". This comes from the two ways out that the #314 reporter actually needed.
3. **Structured fields go through `CliError(details)`** (existing mechanism: `**exc.details` is merged into the error object), so bridges need zero text parsing. The field names are simply `capability` / `server_version`, the same names as the fields the API advertises.
4. **The two `discover()` paths, 404 and api_version mismatch, are left unchanged**: at that point there is no server_version available, and the existing message ("install a build with CLI support") is already the right guidance; adding a version there would only add an empty value.
5. **Test assertions use the existing fake server** (`api(respond)` + `DISCOVERY`, whose `server_version` is `"test"`): assert that the message contains the capability name, `"test"` and the key remedy words; assert the values of the `error.capability` / `error.server_version` fields. Don't assert the whole sentence (to avoid brittle message tests).

## Risks / Trade-offs

- [Nobody reviews the message wording] → keep the same style as the existing English errors (imperative, short sentences), and attach real output samples to the PR description for the maintainer to look at.
- [New fields in the `--json` output may surprise callers with a strict schema] → only new keys are added, existing keys are not changed; the error object already has precedents of being extended through details (`http_status`, `task_id`).
- [SKILL.md is documentation distributed with the skill] → only change 1 line of the error table and 1 sentence of the `--request-id` section, without restructuring.

## Migration Plan

A pure CLI single-file change, stateless, with no protocol change; neither the app nor old CLIs need to do anything. Rollback = revert a single commit.

## Open Questions

None.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
