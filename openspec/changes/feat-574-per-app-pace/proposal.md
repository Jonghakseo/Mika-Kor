# Operating pace can be set per app (#574)

## Why

"Operating pace" has only one global level (Fast/Standard/Human-like), while app knowledge holds a separate `pace: careful` list (eight built-in apps) that the user can neither see nor change: apps with strict risk controls actually get sped up under the global "Fast", and the user cannot slow down or speed up a single app on its own. Issue #574 asks to turn this hidden judgment into a visible, editable and revocable per-app list, with apps not on the list following the global level.

## What Changes

- Add per-app operating pace overrides: each app can be set to "Fast / Standard / Human-like" on its own, and apps without an override follow the global level; effective level = override ?: global (snapshotted when the task starts, consistent with the existing "takes effect from the next task").
- The eight apps with built-in `pace: careful` are preset to "Human-like" when the list is first initialized, and after that the run no longer looks up the pace in app knowledge (deleting a preset entry returns to following the global level, and there are no more exceptions the user cannot override); the pace judgment of site knowledge (web pages) is unchanged.
- Add a "Per-app pace" entry point under Settings > Task running > Operating pace: the list shows each app's current level, and entries can be added (picked from installed apps, with search), changed to another level and deleted.
- The core pacing engine supports three per-app states: Fast = no dwell for that app, text typed in one go, no screen-count cap; Standard/Human-like = the existing normal/careful dwell and typing. The screen-count cap (the page_limit gate) follows only "overridden to Human-like": a global Human-like no longer implicitly adds a cap to every app (keeping current behavior: the cap only goes to apps that limit how fast they are browsed).
- When the evaluation hook sets an operating pace, it stays deterministic: per-app overrides are ignored and everything runs at the hook's level.

## Capabilities

### New Capabilities

- `per-app-pace`: resolves the operating pace per app: override storage and initialization, effective level/cap judgment, and the rules for combining with the global level and the evaluation hook.

### Modified Capabilities

(No existing spec directory, not applicable.)

## Impact

- core: the pace parameter of `AppPacing`/`AppDwell` changes from `PlacePace` to a per-app three-state value plus a separate cap judgment (`PlacePace` itself is untouched, and the web side is not affected); `PhoneCapability`/`TaskTools` get the matching pass-through parameters; `GuideCatalog` gets a query for the careful app list; `OperatingPace` gets a typing-pace helper per level.
- app: new override storage (SharedPreferences), the three wiring points in `TaskRun` change to per-app resolution, the settings page gets a new entry point and a per-app subpage, and new strings × 11 languages.
- Behavior change: under the global "Fast", apps overridden to "Human-like" are slowed down (exactly what the issue asks for); careful apps newly added to app knowledge no longer get into existing users' lists automatically (which the issue explicitly accepts).

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
