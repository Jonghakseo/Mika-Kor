## 1. CLI error implementation

- [x] 1.1 Add `incompatible(info, capability, remedy)` to `mika_cli.py`: take `server_version` from `info` (when it is a non-empty string), build a message containing capability name + version (when known) + remedy, `CliError("incompatible_api", …, capability=…, server_version=…)`
- [x] 1.2 Switch the four gates to this function: explicit `--request-id` in `run_with_files` (remedy = drop the argument and submit as usual), the steer branch of `execute`, the export branch, `require_files`
- [x] 1.3 Keep the `discover()` 404 / api_version mismatch paths as they are, and confirm there is no regression

## 2. Tests

- [x] 2.1 Add assertions to `test_explicit_request_id_never_downgrades_on_an_old_phone`: the message contains `task_recovery`, `"test"` (the DISCOVERY version) and `without --request-id`; the `error.capability`/`error.server_version` fields are correct
- [x] 2.2 Add assertions to `test_steer_requires_capability_and_never_falls_back_to_run`: the message contains `task_steer`, and `error.capability` is correct
- [x] 2.3 Add an export gate assertion (attached to the first part of the existing `test_export_requires_capability_and_unknown_id_is_explicit`): the message contains `run_export`
- [x] 2.4 Add/extend the scenario without `server_version`: the field and the version phrase don't appear, the guidance is still there
- [x] 2.5 Run the full `companions/mika` CLI tests (the existing `RemoteCliContractTest` is covered by cliTest)

## 3. Docs and verification

- [x] 3.1 `companions/mika/SKILL.md`: change the `incompatible_api` row of the error table to pairing guidance; add one sentence to the `--request-id` section: "when the phone reports incompatible_api, you can drop this argument and submit as usual"
- [x] 3.2 Run the four corresponding CI groups locally: `python3 -m unittest discover -s companions/mika`, `:core:test`, `:core:cliTest` (cliTest covers the real CLI × real service contract)
- [ ] 3.3 Open the branch `fix/314-cli-version-mismatch-errors`, commit in Chinese, link the PR to #314, and attach samples of the real error output to the description

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
