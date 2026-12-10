# Tasks: per-app operating pace overrides (#574)

## 1. core: pacing engine supports three per-app states and a separate screen cap

- [x] 1.1 Add `AppTempo` (FAST/NORMAL/CAREFUL, parsed with `of("careful")`), placed in `core/cap/phone`; the pace parameter of `AppPacing.noteAction`/`capReached` is replaced by tempo + a capped judgment (FAST records no dwell; only capped counts/caps screens), keeping the Off fast path
- [x] 1.2 Replace `pace: (String) -> PlacePace` in `AppDwell` with `tempo: (String?) -> AppTempo` + `capped: (String) -> Boolean`; `before` neither waits nor gates for FAST
- [x] 1.3 `PhoneCapability`/`TaskTools` pass the new parameters through, with defaults still resolved from app knowledge (`AppTempo.of(skills?.appPace(pkg))`, capped from the same source)
- [x] 1.4 `OperatingPace` gets a typing-pace helper per tempo (FAST→Instant, CAREFUL→CAREFUL typing); `GuideCatalog` gets `carefulApps()` (the list of package names of built-in apps with pace=careful)
- [x] 1.5 core unit tests: AppPacing/AppDwell FAST does not wait, CAREFUL+capped counts and caps screens, NORMAL does not count screens; GuideCatalog.carefulApps returns the 8 built-in package names; rewrite the existing cases affected by the signature change

## 2. app: override storage and task wiring

- [x] 2.1 `FeatureFlags` gets `appPaceOverrides()` (prefs JSON; when empty, seed `GuideCatalog.carefulApps()`→HUMAN and persist to disk) and `setAppPace(pkg, OperatingPace?)`; on a parse failure, seed again as if empty
- [x] 2.2 Add pure resolution functions `effective(pkg)=overrides[pkg]?:global`, `capped(pkg)=overrides[pkg]==HUMAN` and an all-FAST judgment (shared by unit tests and TaskRun)
- [x] 2.3 The three wiring points in `TaskRun`: `appPacing` (all FAST→Off, otherwise human(random)), `appPace` (tempo/capped by resolution), `typing` (by effective); when the evaluation hook sets a level, overrides are treated as empty
- [x] 2.4 app unit tests: each branch of the resolution functions (override/global/cap/all fast), seeding persisted on first use, and fallback on corrupted data

## 3. UI: settings entry point and per-app subpage

- [x] 3.1 `SettingsPage` gets an `AppPace` route; a "Per-app pace" entry row is added under the operating pace group in `DuringWorkScreen`
- [x] 3.2 `AppPaceScreen`: list of override entries (label + level), a four-choice dialog (Fast/Standard/Human-like/Remove), an add dialog (launchableApps + search, excluding already overridden apps)
- [x] 3.3 Fill in the new strings in values and all 11 language directories

## 4. Verification and wrap-up

- [x] 4.1 Full local test run: `./gradlew :core:test :core:cliTest :app:testDebugUnitTest`
- [x] 4.2 Real-device verification: with global Fast + one app overridden to Human-like, that app's step interval is noticeably longer while the rest are fast; changing levels does not let the screen cap wrongly hit the task; evidence goes into evidence/
- [x] 4.3 Commit (Chinese commit message), push to the fork, open a PR linked to #574, wait for CI to pass

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
