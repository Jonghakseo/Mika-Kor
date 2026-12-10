# Design: per-app override of the operating pace (#574)

## Context

The current chain (explore findings):

```
Settings>Task running>Operating pace (single choice Fast/Standard/Human-like) FeatureFlags.operatingPace() (prefs "operating_pace")
  └─ TaskRun.kt:699  pace = evalHooks.operatingPace ?: setting value
       ├─ pace.appPacing() → AppPacing instance (FAST→Off; STANDARD→the normal two sets of limits; HUMAN→all CAREFUL limits)
       │    └─ PhoneCapability → AppDwell(pacing, pace=lambda)
       │         pace lambda = PlacePace.of(catalog.appPace(pkg))  ← app knowledge APP.md `pace: careful`
       │         CAREFUL → careful limits (longer dwell, reading time by character count, screen cap 24, slower typing)
       └─ pace.typing(placePace) → TypingPacing
```

Pain points: the careful list (eight built-in apps) is invisible to the user and cannot be changed; with the global "Fast", `AppPacing.Off` disables the careful judgment along with everything else; a single app cannot be slowed down or sped up on its own.

Precedents: `AppAccessStore` (JSON file + StateFlow) is the precedent for per-app settings storage; `AppAccessScreen` is the precedent for a per-app list page (`launchableApps` lists apps + search + ListRow/MikaDialog); `SettingsScreen` routes subpages with the `SettingsPage` enum.

## Goals / Non-Goals

**Goals:**
- Each app can be set independently to Fast/Standard/Human-like; apps without an override follow the global setting; the built-in careful list becomes the initial content of the list (visible, changeable, removable).
- The phone's dwell, typing and screen cap are all resolved by the "effective level"; the eval hook takes priority and is deterministic.
- Changes are concentrated in the inputs of the core pacing engine and in the app settings/wiring; web pages (sitePace) are not touched.

**Non-Goals:**
- No finer dimensions by task type/time window/network environment (the issue says explicitly these can come later).
- No change to web PagePacing or the site careful judgment.
- No change to the pacing of gestures themselves (GesturePacing is human-like at all three levels, orthogonal to this setting).

## Decisions

### D1: Resolving the effective level: "override ?: global", snapshotted at the same time as the global setting

Resolved once when the task starts: `effective(pkg) = overrides[pkg] ?: global`. This is consistent with the global level "taking effect from the next task"; changing the setting during a task does not affect the current one. When the eval hook sets a level, overrides are treated as empty (determinism).

### D2: All three levels are resolved per app; the AppPacing instance no longer changes shape with the global level

The instance is always `AppPacing.human(random)` (two sets: normal limits + careful limits), and the global level only goes into `effective()`:
- effective=FAST → no dwell for that app (the engine's off), typing Instant, screens not counted and no cap;
- effective=STANDARD → PlacePace.NORMAL (normal limits);
- effective=HUMAN → PlacePace.CAREFUL (careful limits + reading time + slower typing).

When everything is FAST (global FAST and no overrides), the `AppPacing.Off` fast path is kept, and behaviour is the same as today.
Alternative (keep the instance reshaping of `OperatingPace.appPacing()`) rejected: global HUMAN + a single app overridden to STANDARD cannot be expressed with one set of instance limits.

### D3: Decoupling the screen cap from "slow": the cap only follows "overridden to Human-like"

Currently: with global HUMAN all apps use CAREFUL limits, but only knowledge-careful apps have their screens counted against the cap. If effective=HUMAN were always mapped to PlacePace.CAREFUL, global HUMAN would suddenly subject all apps to the 24-screen cap (a behaviour regression). So the core side splits "how fast the pace is" and "whether screens are capped" into two inputs:
- pace: `AppTempo` (a new three-state FAST/NORMAL/CAREFUL, phone domain only; `PlacePace` stays two-state and unchanged, and the web side keeps using it);
- screen cap: `capped: (String) -> Boolean`, provided by the app layer as `overrides[pkg] == HUMAN`.

After seeding, capped comes only from user overrides; the eight built-in apps are preset to HUMAN → behaviour matches today's under STANDARD; removing a preset means no cap (consistent with "removed = follow the global setting").

### D4: Storage in SharedPreferences (a JSON string), lazy seed

The same prefs file as `FeatureFlags` gets a new `app_pace_overrides` (`{"pkg":"HUMAN",...}` JSON). On first read (empty value), `GuideCatalog.carefulApps()` (a new query) is written and returned; after that, the runtime no longer queries the knowledge. The list is expected to have <20 items, so prefs are enough; no file storage like AppAccessStore (that one has a complex classifications structure, which is absent here). Writes use `commit()` (consistent with the existing writes in FeatureFlags).

### D5: The core wiring keeps the default behaviour compatible

The default value of the per-app pace parameter in `TaskTools`/`PhoneCapability` is still resolved from app knowledge (`AppTempo.of(skills?.appPace(pkg))`, with capped from the same source), so core unit tests/the CLI default path are unchanged; `TaskRun` explicitly passes in the per-app resolution result. The parameter type of `AppDwell.pace` changes from `(String) -> PlacePace` to `(String?) -> AppTempo` (FAST is expressed inside the engine, so a separate off lambda is no longer needed).

### D6: UI: a settings subpage + an add dialog

`SettingsPage` gets `AppPace`, entered from a new entry point under the operating pace group in `DuringWorkScreen`. The subpage reuses the form of AppAccessScreen: each override is a ListRow (label + level; tapping it pops up a four-way choice of Fast/Standard/Human-like/Remove), and "Add an app" opens a MikaDialog (launchableApps + search, excluding apps already overridden). The new strings are filled in for all 11 language directories.

## Risks / Trade-offs

- [Careful apps added to app knowledge in the future no longer automatically enter existing users' lists] → explicitly accepted by the issue author ("there are no longer exceptions the user cannot override"); new installs still seed the latest list.
- [Parsing fails for hand-written/corrupted prefs JSON] → a parse failure is treated as empty (the next read seeds again), with no crash.
- [The AppDwell/AppPacing signature change affects existing unit tests] → update the semantics of the AppPacingTest/AppDwellTest cases accordingly (tempo/capped); the full core test suite is the safeguard.
- [The M3 RadioRow cannot be tapped via adb on some ROMs (a known pitfall in AGENTS)] → real-device verification relies on writing prefs directly + evidence of task behaviour, supplemented by UI screenshots.

## Migration Plan

No existing data to migrate: when prefs have no key, the first seed happens. Rollback = revert the commit; the extra key in prefs is read by no one and has no side effects.

## Open Questions

None: the issue already gives an acceptable simplified scope, and this design covers its full request (three levels, add/change/remove, built-in presets).

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
