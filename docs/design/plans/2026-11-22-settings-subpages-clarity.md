# Trimming subtitles on second- and third-level Settings pages — implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans (inline) to implement task-by-task, TDD per task.

**Goal:** Following the confirmed high-fidelity demo (`.superpowers/sdd/settings-secondary-demo.html`), delete the subtitles on six second- and third-level Settings pages that "restate the title / list the contents / show a static default", move "current value / count / status" into the trailing value of the row, and keep "risk consequence / trigger condition / differences between options / system path".

**Architecture:** Every change happens inside existing Compose components, either "passing one fewer subtitle argument" or "moving the subtitle argument to a trailing RowValue"; no interface is changed and no string is added.

**Tech Stack:** Jetpack Compose, Kotlin, stringResource / tr multilingual resources (`values*/strings_*.xml`).

**Spec:** `docs/design/specs/2026-11-22-settings-home-clarity-design.md` (home page design); the visual decisions for the second-level pages are in the demo file.

## Global Constraints

- Do not change categories, icons, features or hierarchy; only touch subtitles and trailing values.
- **This plan adds no strings at all** ("shortening subtitles" and "folding the recovery page", which need new copy, are in the Ruling at the end and handled separately).
- Do not commit (following the repository rule: commit only when explicitly asked).
- Tests run on the physical device `A94VUT2C28001694` (`ANDROID_SERIAL=A94VUT2C28001694`), not an emulator.

## Decision criteria (confirmed in the demo)

- **Delete**: restating the title, listing the detail page's contents, static default values.
- **Move right**: current value, count, toggle/connection status.
- **Keep**: risk consequence, trigger condition, differences between options, system path.

## Task breakdown

### Task 1: Phone control (`SettingsSubPages.kt` `PhoneOpsScreen`)
- Delete `settings_a11y_sub` (the Accessibility service subtitle).
- Delete `phone_repair_sub` (the repair connection subtitle).
- Show the Shizuku diagnosis `phone_shizuku_detail` only when it is not ready.
- System version: when normal, the trailing value changes from "Meets requirement" to the version number (`settings_android`) and the subtitle is cleared; the `tooOld`/`focusWarning` branches are untouched.
- **Keep**: the built-in helper `statusLine` (dynamic diagnosis), `phone_unpair_sub` (dangerous consequence).

### Task 2: Task running (`SettingsSubPages.kt` `DuringWorkScreen`)
- Delete `settings_keep_on_sub`, `settings_mute_sub`, `settings_show_task_cost_sub`, `settings_pip_operate_sub`.
- The four current values of step limit / time limit for scheduled tasks / sandbox time limit / Token budget: move from the subtitle slot → trailing `RowValue` + `RowChevron`.
- **Keep**: Autonomous mode (payment risk), Pocket touch protection (trigger condition), the differences between the three Operating pace levels, the Per-app pace explanation, the reason for parallel tasks.

### Task 3: Floating capsule (`SettingsSubPages.kt` `CapsuleScreen`)
- Delete `capsule_idle_opacity_detail`, `capsule_card_size_detail`.
- **Keep**: the explanation of the differences between the three modes, the two footer risk notes.

### Task 4: Notifications (`SettingsSubPages.kt` `NotificationsScreen`)
- Delete the master toggle subtitle (`NOTIF_APP_SUBTITLE_ON/OFF`).
- Delete `settings_scheduled_quiet_detail`.
- **Keep**: when each of the three channels fires, the NOTIF_FOOTER system path.

### Task 5: Recovery & repair (`RecoverySection.kt` `RecoverySection`)
- Delete `rec_default_on` ("On by default"); `WORKING` (feedback while busy) is kept.

### Task 6: Advanced (`SettingsScreen.kt` `AdvancedSettingsContent`)
- Delete `web_search_row_sub`.
- **Keep**: the Network proxy `proxyNote` (dynamic scope explanation), Root `rootEntryLine` (combined status, see Ruling), `quit_row_sub` (consequence).

## Ruling (decision record, written into the ledger during execution)

- **R1** Keep the built-in helper `statusLine`: it is a dynamic diagnosis (connected/failure reason), not a static restatement.
- **R2** Keep Root `rootEntryLine`: it is a combined summary of "auto-start helper + root command status", too wide to squeeze into a trailing value.
- **R3** Keep the Network proxy `proxyNote`: it dynamically explains which connections it covers and whether the browser supports it.
- **R4** The four "shorten subtitle" cases (`pocket_completion_lock_summary`, `settings_self_config_sub`, `settings_self_operate_sub`, `settings_external_schedule_sub`) are postponed: they need new copy ×12 languages, done separately.
- **R5** On the recovery page, "fold the four paragraphs of explanation into expandable details" is postponed: it needs new copy ×12 languages + fold state, done separately.

## Review Focus

- System version row: when `tooOld` (below Android 12) it must still show "Not supported"; deleting the subtitle must not lose the "Not supported" signal.
- Shizuku row: the diagnosis must still appear when it is not ready and is hidden only when ready; hiding it across the board would leave error states with no hint.
- Recovery page `busy` state: the "Working…" feedback while flipping a toggle must not disappear together with the deleted "On by default".
- The four Task running values: after the values move from the subtitle to the right, tapping must still open the dialog to change them (keep `onClick`).
- Notifications master toggle: when `o.appAllowed` is false, the "Turn on" link must still be tappable.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
