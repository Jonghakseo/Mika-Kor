# Settings home page decluttering Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Implement the confirmed Settings home page prototype as single-line entry points, while keeping all dynamic status and error-handling information.

**Architecture:** Only change the home page's `ListRow` call sites and the parameters of the success status card, without changing shared components. Second- and third-level pages keep using their own subtitles as they are.

**Tech Stack:** Kotlin, Jetpack Compose, Android Compose UI instrumentation tests.

**Spec:** `docs/design/specs/2026-11-22-settings-home-clarity-design.md`

## Global Constraints

- Only change the Settings home page; do not touch other pages.
- Keep features, categories, navigation, dynamic values and explanations of error states.
- Do not delete string resources that are still used by other pages.
- Do not commit code unless the user asks for it separately.

## Review Focus

- The success status card should become concise, but error states still have problem details and a fix action; covered by the existing `statusCardTurnsIntoFixPrompt`.
- Even when all optional entry points appear at the same time, no static subtitle may remain; covered by the test added in this task.
- Dynamic values such as model, phone control, notifications, version, capsule and archiving must not disappear; covered by the existing status tests and new assertions.
- Home page tap and toggle behavior must not be affected by the visual trimming; covered by the existing `homeRowsOpenTheirPages`.
- The explanations on Task running and other subpages must not change; ensured by limiting the final diff to the expected files and call sites, and by running the whole `SettingsScreenTest`.

---

### Task 1: Trim static subtitles on the home page

**Files:**
- Modify: `app/src/main/java/com/wangzan101/mika/settings/ui/SettingsScreen.kt:477-580,714-727`
- Test: `app/src/androidTest/java/com/wangzan101/mika/settings/ui/SettingsScreenTest.kt`

**Interfaces:**
- Consumes: the existing `SettingsContent`, `StatusSummary`, `ListRow`, `StateCard` interfaces.
- Produces: no new or changed interfaces; only fewer optional subtitles passed in by the home page.

- [ ] **Step 1: Write the failing test**

Add `homeOmitsStaticEntrySubtitles`, which renders the home page with all optional callbacks, `onPersonalStart` and `autoArchiveDays = 7`. Assert that none of the following text is present: the success status detail, the Model contents list, the call mode, the WeChat explanation, the Proactive explanation, the Task running contents list, the capsule explanation, the persona explanation, the notifications explanation, the restatement of the Personal Assistant row, the Memory contents list, the backup explanation, the archiving explanation, the Saved tasks explanation, the App access explanation, the SMS login default state, and the Advanced contents list. Also assert that `DeepSeek`, "可用" (Available), "正常" (Normal), "7 天" (7 days) and the version value are still present.

- [ ] **Step 2: Run the test and confirm it fails**

Run:

```bash
ANDROID_SERIAL=A94VUT2C28001694 ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.wangzan101.mika.settings.ui.SettingsScreenTest
```

Expected: the new test fails because the home page still shows static subtitles.

- [ ] **Step 3: Implement the home page trimming**

In `SettingsContent`, omit the static subtitles of the Model, AI phone calls, WeChat, Proactive, Task running, Floating capsule, Persona, Notifications, Open Personal Assistant on launch, Memory & skills, Backup & data, Auto-archive chats, Saved tasks, App access, SMS login and Advanced entry points. Keep the `first`, callback, toggle and trailing parameters. When the success branch of `StatusSummary` calls `StateCard`, it no longer passes `settings_all_ready_detail`; the error branch is unchanged.

- [ ] **Step 4: Run the target tests and confirm they pass**

Run:

```bash
ANDROID_SERIAL=A94VUT2C28001694 ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.wangzan101.mika.settings.ui.SettingsScreenTest
```

Expected: all of `SettingsScreenTest` passes, including the new trimming test, the existing navigation test and the error state test.

- [ ] **Step 5: Check the scope of the change**

Run: `git diff --check` and `git diff --stat`, and confirm there are no whitespace errors, the product code only changes `SettingsScreen.kt`, the tests only change `SettingsScreenTest.kt`, and there are no changes to second- or third-level pages. Do not commit.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
