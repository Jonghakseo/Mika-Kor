## ADDED Requirements

### Requirement: errors for a missing capability must be diagnosable and actionable
When the capabilities advertised by the Mika app on the phone lack a capability the current operation needs and the CLI throws `incompatible_api`, the error message MUST contain all of: the name of the missing capability (`task_recovery` / `task_steer` / `run_export` / `task_files`), the `server_version` the phone has advertised (if and only if `GET /api/v1` has returned that field), and one actionable remedy (update Mika on the phone, or drop the corresponding argument and run as usual).

#### Scenario: an explicit --request-id meets an old app without task_recovery
- **WHEN** `mika task run --request-id UUID` and the capabilities returned by `GET /api/v1` don't include `task_recovery` (with `server_version` present)
- **THEN** exit with `incompatible_api` (without sending the POST); the error message contains the capability name `task_recovery` and that `server_version`, and states that you can drop `--request-id` and retry to submit as usual

#### Scenario: steer meets an old app without task_steer
- **WHEN** `mika task steer` and the capabilities don't include `task_steer`
- **THEN** the `incompatible_api` error message contains the capability name `task_steer` and remedy guidance

#### Scenario: export / attachment download meets a missing corresponding capability
- **WHEN** `mika task export` without `run_export`, or with attachments/`download` without `task_files`
- **THEN** the `incompatible_api` error message contains `run_export` / `task_files` respectively, plus remedy guidance

### Requirement: error output carries structured capability fields
The JSON output of an `incompatible_api` error (stdout with `--json` and the stderr document on a non-zero exit) MUST carry a `capability` field (the name of the missing capability); when the phone has advertised a version it MUST carry a `server_version` field, so that bridge programs can downgrade automatically by field.

#### Scenario: a bridge program downgrades by structured field
- **WHEN** a missing capability triggers `incompatible_api` and the output is `--json`
- **THEN** the output `error` object contains `capability` (and `server_version` when available), with no need to parse free text

### Requirement: keep explicit guidance when there is no version to report
When `GET /api/v1` returns 404 (an old APK without the task API) or the `api_version` doesn't match, the error message MUST keep the "install a build with CLI support" guidance, and MUST NOT drop the remedy or throw an undefined error because `server_version` is missing.

#### Scenario: old APK 404
- **WHEN** `GET /api/v1` returns 404
- **THEN** report `incompatible_api` and guide the user to install a build with CLI support; no version field appears and nothing crashes

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
