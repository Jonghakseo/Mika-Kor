## ADDED Requirements

### Requirement: Per-app override of the operating pace

The user can set an operating pace level (Fast / Standard / Human-like) for a single app in settings. When a task runs, each app's effective level SHALL be "that app's override, or the global level when there is no override", resolved once when the task starts (consistent with the existing semantics of the global level, "takes effect from the next task").

#### Scenario: Override takes precedence over global

- **WHEN** the global operating pace is "Standard" and the user overrides an app to "Human-like"
- **THEN** in the task that app runs with the "Human-like" dwell and typing pace, and other apps without an override still run at "Standard"

#### Scenario: Deleting the override returns to following global

- **WHEN** the user deletes an app's override entry and the global level is "Fast"
- **THEN** that app runs at "Fast" in later tasks and no longer has any pace of its own

### Requirement: Built-in careful list as the initial content of the list

When the per-app list is first initialized, the built-in apps marked `pace: careful` in app knowledge SHALL be preset to "Human-like". After initialization, the pace judgment for phone control SHALL look only at the per-app list and the global level, and no longer query the pace in app knowledge at run time; the pace judgment of site (web page) knowledge is not affected.

#### Scenario: First use presets the built-in list

- **WHEN** the per-app list has never been initialized (storage is empty)
- **THEN** after initialization the built-in careful apps (WeChat, Xiaohongshu, Douyin and others, 8 in total) all appear in the list at the "Human-like" level, and behavior is the same as before the preset

#### Scenario: A deleted preset entry is not pulled back by knowledge

- **WHEN** the user deletes the override entry of one of the preset careful apps and the global level is "Standard"
- **THEN** that app runs at the global "Standard", even though app knowledge still marks it careful

### Requirement: Per-app semantics of the Fast level

When an app's effective level is "Fast", that app SHALL have no dwell between actions, text typed in one go, and no screen-count cap; at "Human-like" it SHALL use the careful dwell (longer, reading by character count, slower typing) and have a screen-count cap; "Standard" uses the normal dwell. A global "Fast" no longer makes apps overridden to "Human-like" lose their slowdown.

#### Scenario: Under global Fast an app overridden to Human-like is still slowed down

- **WHEN** the global operating pace is "Fast" and an app is overridden to "Human-like"
- **THEN** that app runs with the careful dwell and typing pace, and the other apps have no dwell

#### Scenario: The screen-count cap follows only the Human-like override

- **WHEN** the global level is "Human-like" and there are no overrides
- **THEN** all apps use the careful dwell and typing, but only apps overridden to "Human-like" count screens and are bound by the cap (same as current behavior: the cap only goes to apps that limit how fast they are browsed)

### Requirement: Per-app settings screen

Under Settings > Task running > Operating pace there SHALL be a "Per-app pace" entry point: the list shows the current level of each overridden app, and supports adding from installed apps (with search), changing the level and deleting an override; it explains that apps not on the list follow the global level.

#### Scenario: Changing the level is written immediately

- **WHEN** in the per-app list the user changes an app from "Human-like" to "Fast" and confirms
- **THEN** the list shows the update to "Fast", and from the next task that app runs at "Fast"

### Requirement: Evaluation hook stays deterministic

When the evaluation/acceptance hook sets an operating pace, per-app overrides SHALL be ignored and all apps run at the hook's level.

#### Scenario: Evaluation overrides the per-app list

- **WHEN** the evaluation hook sets the operating pace to "Fast" and the user's per-app list has a "Human-like" override
- **THEN** in that evaluation run all apps run at "Fast"

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
