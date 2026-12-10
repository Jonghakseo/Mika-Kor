# Teach Mika auto-summary Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** As soon as a demonstration ends, automatically turn the trace into a skill: manual mechanical steps such as the home screen/icons/address bar are folded into Mika's direct way of doing it, and the summary page shows the finished skill directly for the user to accept.

**Architecture:** core gains a deterministic `TeachRoute.fold` (folds only launcher steps, fail-open when recognition fails); the prompt and `TeachDraft` receive the folded route and instruct the model to rewrite mechanical browser/search actions into direct actions; in the app layer, `TeachApps` uses system intents to recognize the home screen and the default browser, `TeachRuntime.end()` triggers the summary automatically, `TeachScreen` becomes a group of stateless pages (intro/demonstrating/summarizing/summary/learned), and the summary body reuses `SkillReadingView`.

**Tech Stack:** Kotlin, Jetpack Compose, JUnit4, Gradle (`:core` pure JVM, `:app` unit/androidTest).

**Spec:** `docs/design/specs/2026-11-22-teach-auto-summary-design.md`

## Global Constraints

- Generic across Android: look only at system intents and package names; hard-coding any launcher/browser/App package name is forbidden.
- Do not save the original text typed during the demonstration; password fields and sensitive hits keep using the existing redaction in `TeachTrace`, without loosening it.
- All new/changed strings are synced to the 12 language files (base en, zh, b+zh+Hant, ja, ko, ar, fa, es, pt, ru, in, tr); `StringResourcesTest` must be green.
- Develop on a worktree branch and do not touch main; do not change the version number outside a release.
- Unit tests use `./gradlew :app:testDebugUnitTest` (not a bare `:app:test`, which runs out of memory); core uses `./gradlew :core:test`.
- No new screenshots/screen recordings; do not touch robot execution or the "learn from past tasks" pipeline.

## Review Focus

1. With a third-party launcher (Nova, Lawnchair) or when the home screen cannot be recognized: the route must be kept as is, and steps inside the App must not be deleted by mistake.
2. When the demonstration starts inside an App (no home screen steps): a "启动" (launch) step must not be synthesized from the package name alone, and the skill's entry must still name the App correctly.
3. Switching Apps midway: each switch is folded into a single "改用"/"回到" (switch to / back to) step; home screen taps must not be written into the skill, and switch steps must not pile up repeatedly.
4. The draft is stored but the session has not been persisted to disk (the process is killed while summarizing): on recovery, reuse the existing pending draft by `learned_from=<traceId>`, without generating it again and without losing the trace.
5. No model, or the summary fails: the summary page gives a structured local skill with a clear explanation + retry/redo, and never falls back to the raw list of steps.

---

### Task 1: Interactive prototype confirmation (design gate, not code)

**Files:**
- Create: `/tmp/mika-teach-redesign.html` (local prototype, not checked in)

**Interfaces:**
- Consumes: the summary page content and copy in this spec.
- Produces: the user's verbal confirmation of the prototype; Task 5's UI implementation does not start before confirmation.

- [x] **Step 1: Build a five-state prototype**

A single HTML page reusing the existing Mika visual tokens (one light and one dark version, phone width): intro, demonstrating, summarizing, summary (with the folded note and the five-section body), learned. States can be switched by clicking.

- [x] **Step 2: Show it to the user and wait for confirmation**

Send screenshots + the local file path to the user; ask explicitly "Are the information hierarchy and actions of the summary page right?". Task 5 starts only after confirmation; Tasks 2–4 can start in parallel.

- [x] **Step 3: Record the confirmation**

Confirmed on 2026-11-22: intro/summarizing/summary/learned follow the prototype; demonstrating keeps the existing implementation (top hint + existing controls), and its layout is not redone. The prototype stays at `/tmp/mika-teach-redesign.html` and is not checked in.

---

### Task 2: Route folding (deterministic)

**Files:**
- Create: `core/src/main/kotlin/com/wangzan101/mika/core/learn/teach/TeachRoute.kt`
- Test: `core/src/test/kotlin/com/wangzan101/mika/core/learn/teach/TeachRouteTest.kt`

**Interfaces:**
- Consumes: `TeachStep(id, atMs, packageName, window, kind, nodeName, viewId, insufficient, sensitiveOmitted, needsClarification, ...)`, `TeachKind`, the existing `teachLine(step)`.
- Produces:
  - `data class RouteStep(val app: String?, val text: String, val kind: TeachKind?)` — `kind == null` means a synthesized launch/switch step; `text` is for the prompt and for people to read.
  - `data class RouteApp(val packageName: String, val label: String, val browser: Boolean)`
  - `data class TeachRoute(val steps: List<RouteStep>, val apps: List<RouteApp>, val folded: List<String>)`
  - `object TeachRoute { fun fold(steps: List<TeachStep>, launcherPackages: Set<String>, browserPackages: Set<String>, label: (String) -> String): TeachRoute }`

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun foldsLauncherStepsIntoOneDirectLaunch() {
    val steps = listOf(
        step(0, "com.android.launcher3", TeachKind.Window, title = "桌面"),
        step(1, "com.android.launcher3", TeachKind.Click, node = "小红书"),
        step(2, "com.xingin.xhs", TeachKind.Window, title = "首页"),
        step(3, "com.xingin.xhs", TeachKind.Click, node = "搜索"),
    )
    val route = TeachRoute.fold(steps, setOf("com.android.launcher3"), emptySet()) { it }
    assertEquals(2, route.steps.size)
    assertTrue(route.steps[0].text.startsWith("启动"))
    assertTrue(route.steps[1].text.contains("点了「搜索」"))
    assertEquals(2, route.folded.size)
    assertTrue(route.folded.any { it.contains("小红书") })
    assertEquals(listOf("com.xingin.xhs"), route.apps.map { it.packageName })
}

@Test fun appSwitchMidDemoBecomesOneSwitchStep() { /* A → launcher → B ⇒ "改用 B"; consecutive home screen steps are folded only once */ }

@Test fun unknownLauncherLeavesEveryStepUntouched() {
    // launcherPackages is empty: the step count is kept and text lines correspond one to one, folded is empty
}

@Test fun demoStartedInsideAnAppDoesNotInventALaunchStep() { /* the first step is already inside an App ⇒ no launch step is synthesized */ }

@Test fun marksTheDefaultBrowserForThePrompt() { /* steps include a browser package ⇒ browser=true in apps */ }
```

- [ ] **Step 2: Run the tests to confirm they fail**

Run: `./gradlew :core:test --tests 'com.wangzan101.mika.core.learn.teach.TeachRouteTest'`
Expected: FAIL, `TeachRoute` is undefined.

- [ ] **Step 3: Implement `TeachRoute.fold`**

Rules: walk the steps; steps whose package name is in `launcherPackages` are dropped outright and recorded in `folded` (in the plain wording of `teachLine`, such as "桌面点了『小红书』" (tapped "Xiaohongshu" on the home screen)); when moving from the launcher to a non-launcher package that differs from the package of the previous kept step, insert a synthesized step before the kept step: "启动 <label>" (launch) the first time, "改用 <label>" (switch to) for a switch, and "回到 <label>" (back to) when returning to an earlier package; `apps` is de-duplicated in order of appearance, and `browser` is set from hits in `browserPackages`. `label` is supplied by the caller (an empty label falls back to the package name).

- [ ] **Step 4: Run the tests to confirm they pass**

Run: same as Step 2. Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add core/src/main/kotlin/com/wangzan101/mika/core/learn/teach/TeachRoute.kt core/src/test/kotlin/com/wangzan101/mika/core/learn/teach/TeachRouteTest.kt
git commit -m "feat(teach): fold launcher steps into direct app launches"
```

---

### Task 3: Prompt and draft use the folded route

**Files:**
- Modify: `core/src/main/kotlin/com/wangzan101/mika/core/learn/teach/Teach.kt:312-421`(`TeachDraft`)
- Modify: `core/src/main/resources/prompts/roles/teach_skill.md`
- Test: `core/src/test/kotlin/com/wangzan101/mika/core/learn/teach/TeachDraftTest.kt`

**Interfaces:**
- Consumes: Task 2's `TeachRoute / RouteStep / RouteApp`.
- Produces:
  - `TeachDraft.request(session: TeachSession, route: TeachRoute): String`
  - `TeachDraft.assemble(session: TeachSession, route: TeachRoute, name: String): String`
  - `TeachDraft.draft(session: TeachSession, route: TeachRoute, model: ChatModel?, toolNames: Set<String>, scriptTool: String?, runnableScripts: Set<String>, nameTaken: (String) -> Boolean, nowMs: Long): PersonalSkill?`
  - The new `TeachSkill.PREFIX` usage is unchanged.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun requestTellsTheModelToUseDirectLaunchesAndLinks() {
    val req = TeachDraft.request(session(), route())
    assertTrue(req.contains("启动 com.xingin.xhs"))
    assertTrue(req.contains("直接打开"))
    assertTrue(req.contains("不要写") && req.contains("桌面"))
}

@Test fun requestCarriesTheFoldedHumanSteps() {
    assertTrue(TeachDraft.request(session(), route()).contains("已按 Mika 的直达能力省掉"))
}

@Test fun localAssemblyNeverMentionsTheDesktop() {
    val md = TeachDraft.assemble(session(), route(), "xhs-search")
    assertFalse(md.contains("桌面"))
    assertTrue(md.contains("启动 com.xingin.xhs"))
}

@Test fun localAssemblyKeepsTheEvidenceCaveats() {
    val md = TeachDraft.assemble(session(), route(), "xhs-search")
    assertTrue(md.contains(TeachSkill.NOT_ABSENT))
    assertTrue(md.contains(TeachSkill.NOT_TRIAL_RUN))
    assertTrue(md.contains(TeachSkill.STOP_IF_UNMATCHED))
}
```

- [ ] **Step 2: Run the tests to confirm they fail**

Run: `./gradlew :core:test --tests 'com.wangzan101.mika.core.learn.teach.TeachDraftTest'`
Expected: FAIL (compile error: signature mismatch).

- [ ] **Step 3: Change `request` and `assemble`**

- `request`: output "目标" (goal), "App: <label>(<pkg>)<浏览器? 是>" (App: label (package) <browser? yes>), "已按 Mika 的直达能力省掉:<folded>" (left out thanks to Mika's direct actions: <folded>) and the route steps (synthesized steps use their text); remove the output of the raw launcher steps; keep "输入的文字没有保存" (the typed text was not saved).
- `assemble`: the entry section becomes "Mika 直接启动 <首个 app>" (Mika launches <first app> directly); steps use `route.steps`; the success criterion still takes the package name/window of the last kept step; caveats are kept as is; "桌面"/"图标" (home screen/icon) no longer appear anywhere from start to end.
- `draft`: takes an extra `route` parameter and passes it to both.

- [ ] **Step 4: Rewrite the rules section of the prompt `teach_skill.md`**

Append after the existing output format and five requirements (replacing the "not a step-by-step macro" item with a more specific one):

```
Some of the demonstrator's actions happen only because a person is doing it, and do not count as knowledge:
- Going back to the home screen, finding the icon, tapping the App open → write it as "launch/open <App>"; do not write about the home screen or icons.
- Opening the browser, tapping the address bar, typing, tapping search → write it as "open <link>" or "search on <site>"; the specific link/keywords are supplied by the request and were not saved in the demonstration.
- Tapping an input field, typing, submitting → combine into one step "enter <content> and submit".
Keep what really decides the result: the entry, the specific buttons, options, criteria, and when to stop.
Do not write waiting on the same screen, repeated scrolling, or pointless going back.
```

- [ ] **Step 5: Run the tests to confirm they pass**

Run: same as Step 2. Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add core/src/main/kotlin/com/wangzan101/mika/core/learn/teach/Teach.kt core/src/main/resources/prompts/roles/teach_skill.md core/src/test/kotlin/com/wangzan101/mika/core/learn/teach/TeachDraftTest.kt
git commit -m "feat(teach): summarize demonstrated routes with direct actions"
```

---

### Task 4: Automatic summary and accepting

**Files:**
- Create: `app/src/main/java/com/wangzan101/mika/teach/TeachApps.kt`
- Modify: `app/src/main/java/com/wangzan101/mika/teach/TeachRuntime.kt`
- Modify: `app/src/main/java/com/wangzan101/mika/teach/ui/TeachScreen.kt` (only the call sites change, to keep it compiling; the layout is redone in Task 5)
- Create: `core/src/main/kotlin/com/wangzan101/mika/core/learn/teach/TeachPending.kt`
- Test: `core/src/test/kotlin/com/wangzan101/mika/core/learn/teach/TeachPendingTest.kt`

**Interfaces:**
- Consumes: Task 2/3; `PersonalSkills.drafts()[id]`, `approve(id)`, `reject(id)`; `ConfirmationNotifier.appLabel(context, pkg)`.
- Produces:
  - `object TeachApps { fun launchers(context: Context): Set<String>; fun defaultBrowsers(context: Context): Set<String>; fun label(context: Context, packageName: String): String }`
  - `object TeachPending { fun find(drafts: Map<String, PersonalSkill>, traceId: String): Pair<String, PersonalSkill>? }` (matches `learned_from == TeachSkill.PREFIX + traceId`)
  - `TeachUi(session, notice, hint, draft: PersonalSkill? = null, folded: List<String> = emptyList(), basic: Boolean = false, acceptedName: String? = null)`
  - `TeachSession(..., acceptedName: String? = null)`
  - `TeachRuntime.end()` summarizes automatically; `TeachRuntime.accept()`; remove `generate()/annotate()/remove()`.

- [ ] **Step 1: Write the failing `TeachPending` tests**

```kotlin
@Test fun findsTheDraftAlreadyStoredForTheSameTrace() {
    val drafts = mapOf("d1" to skill(learnedFrom = "teach:t-1", name = "a"), "d2" to skill(learnedFrom = "teach:t-2", name = "b"))
    assertEquals("d1", TeachPending.find(drafts, "t-1")?.first)
}
@Test fun ignoresDraftsFromOtherTraces() { assertNull(TeachPending.find(mapOf("d1" to skill(learnedFrom = "teach:t-2")), "t-1")) }
```

Run: `./gradlew :core:test --tests '*TeachPendingTest'` → FAIL; implement → PASS.

- [ ] **Step 2: Implement `TeachApps`**

`launchers`: `queryIntentActivities(intent, 0)` for `ACTION_MAIN + CATEGORY_HOME`, falling back to an empty set on an exception. `defaultBrowsers`: `queryIntentActivities(intent, MATCH_DEFAULT_ONLY)` for `ACTION_VIEW` + `http://`; an empty set is valid. `label` forwards directly to `ConfirmationNotifier.appLabel`. Everything is `internal`.

- [ ] **Step 3: Change `TeachRuntime`**

- `end()`: after setting the phase to `Drafting`, immediately `scope.launch { summarize(snapshot) }` instead of stopping at Reviewing.
- `summarize` = the body of the old `generate()`: first reuse via `TeachPending.find(skills.drafts(), snapshot.id)`, otherwise `build(snapshot)`; `build` uses `TeachRoute.fold(snapshot.steps, TeachApps.launchers(app), TeachApps.defaultBrowsers(app), { TeachApps.label(app, it) })`; when done, phase `Reviewing`, `draftId` is persisted to disk, and `_ui` carries `draft/folded/basic` (basic = no model configured).
- `accept()`: check the draft still exists → `skills.approve(draftId)` → write `acceptedName` into the session, phase `Saved`, save and publish; on failure give `TeachNotice.DraftFailed`.
- `recover()`: `Drafting`, and "`Reviewing` without a draftId", summarize again; `Reviewing` with a draftId fetches it back from `drafts()` and publishes it; if the draft cannot be found → stay in `Reviewing` + TeachNotice.DraftFailed.
- Remove `generate()/annotate()/remove()` and the UI references to `TeachEdit`; `discard()` still rejects the draft and deletes the trace.

- [ ] **Step 4: Change the call sites in `TeachScreen` (interim version)**

Remove the calls to `generate()`/`annotate()`/`remove()` and the per-step editor; `Drafting` shows "summarizing", and `Reviewing` with a draft for now directly shows `SkillReadingView` and an "Accept" button (minimally usable; Task 5 then rearranges the layout and copy according to the prototype).

- [ ] **Step 5: Compile**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 6: Commit**

```bash
git add app/src/main/java/com/wangzan101/mika/teach/TeachApps.kt app/src/main/java/com/wangzan101/mika/teach/TeachRuntime.kt app/src/main/java/com/wangzan101/mika/teach/ui/TeachScreen.kt core/src/main/kotlin/com/wangzan101/mika/core/learn/teach/TeachPending.kt core/src/test/kotlin/com/wangzan101/mika/core/learn/teach/TeachPendingTest.kt
git commit -m "feat(teach): summarize automatically after demonstration"
```

---

### Task 5: Page redesign and copy

**Files:**
- Rewrite: `app/src/main/java/com/wangzan101/mika/teach/ui/TeachScreen.kt`
- Modify: `app/src/main/res/values*/strings_teach.xml` (12 files)
- Test: `app/src/androidTest/java/com/wangzan101/mika/ui/TeachScreenTest.kt` (new)

**Interfaces:**
- Consumes: Task 4's `TeachUi`, `TeachRuntime.accept/discard/resume/end/pause`; `SkillReadingView(markdown)`, `skillPreviewBody(markdown)`, `FrontMatter.parse`.
- Produces (stateless, testable):
  - `internal data class TeachSummaryView(val display: String, val description: String, val body: String, val folded: List<String>, val basic: Boolean)`
  - `internal fun TeachSummaryPage(view, onAccept, onRedo, onDiscard)`
  - `internal fun TeachIntroPage(goal, hint, notice, onGoal, onStart)`
  - `internal fun TeachDonePage(name, description, onBackToChat, onTeachAgain)`
  - `TeachScreen` only does state dispatch and runtime calls.

- [ ] **Step 1: Write the failing UI tests**

```kotlin
@Test fun summaryShowsTheSkillSectionsAndFoldedNote() {
    compose.setContent { MikaTheme { TeachSummaryPage(fixture(), {}, {}, {}) } }
    compose.onNodeWithText("入口").assertIsDisplayed()
    compose.onNodeWithText("怎样算办成").assertIsDisplayed()
    compose.onNodeWithText("已自动省掉 2 个只用手的步骤").assertIsDisplayed()
    compose.onNodeWithTag("teach-accept").assertHasClickAction()
}
@Test fun summaryWithoutFoldedStepsHidesTheNote() { /* folded = emptyList ⇒ the node does not exist */ }
@Test fun summaryWithoutModelExplainsTheLocalSummary() { /* basic = true ⇒ the local summary note appears */ }
@Test fun acceptButtonCallsBack() { /* tap teach-accept ⇒ callback fires once */ }
@Test fun introStartCallsBack() { /* tap teach-start ⇒ callback */ }
@Test fun donePageOffersChatAndTeachAgain() { /* both buttons are shown */ }
```

Run: `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.wangzan101.mika.ui.TeachScreenTest`
Expected: FAIL (TeachSummaryPage is undefined).

- [ ] **Step 2: Write the copy (zh baseline)**

Add/replace (`strings_teach.xml`):
- `teach_intro_body` "你先完整做一遍,我在旁边看。做完自动整理成技能,下次直接用。" (Do it all the way through once while I watch. When you finish, it is automatically turned into a skill you can use directly next time.)
- `teach_disclosure_short` "只看这台手机上的操作;密码、验证码、支付内容不记录。详细说明" (Only actions on this phone are read; passwords, verification codes and payment details are not recorded. Details)
- `teach_summarizing` "正在整理成技能…" (Writing this into a skill…)
- `teach_summary_head` "按 Mika 自己的做法整理,不是把你的操作重放一遍。" (Written the way Mika would do it, not a replay of your actions.)
- `teach_folded_n` "已自动省掉 %1$d 个只用手的步骤" (%1$d manual-only steps left out automatically)
- `teach_basic_note` "这次没接模型,按本机规则整理。配好模型后能理解得更细。" (No model was connected this time, so it was written by local rules. With a model set up it can understand in more detail.)
- `teach_accept` "收下这个技能" (Keep this skill)
- `teach_redo` "再示范一次" (Demonstrate again)
- `teach_retry` "再整理一次" (Write it again)
- `teach_accepted_title` "学会了" (Learned)
- `teach_accepted_body` "『%1$s』已经能用。下次说类似的事,我会先想到它。" ("%1$s" is ready to use. Next time you ask for something similar, I will think of it first.)
- `teach_back_chat` "回对话" (Back to chat)
- `teach_teach_again` "再教一件" (Teach another)
- `teach_no_steps_again` "这次没看到操作,再来一次?" (No actions were seen this time. Try again?)
- Delete the no-longer-used `teach_review`, `teach_generate`, `teach_correct`, `teach_clarify`, `teach_remove`, `teach_insufficient_note`, `teach_draft_ready`, `teach_open_drafts`.

The other 11 languages are translated with the same meaning; for Arabic, watch the plural forms, and keep all `%1$s/%1$d` placeholders consistent.

- [ ] **Step 3: Rewrite `TeachScreen.kt`**

- Intro: top bar + small explanatory card + goal input (the App's existing input style) + `开始示范`; after starting, `moveTaskToBack` stays as it is.
- Demonstrating and interrupted: keep the existing `Live`/`Interrupted` layout and buttons (confirmed not to be redone), and show no list of steps.
- Summarizing: explanatory text + cancel, and show no list of steps.
- Summary: TeachSummaryPage(view, onAccept, onRedo, onDiscard); `display/description` are taken from `FrontMatter.parse(draft.markdown)`, and the body uses `skillPreviewBody`.
- Learned: TeachDonePage(name, description, onBackToChat, onTeachAgain); back to chat uses `onBack`.
- Demonstrate again: `runtime.discard()`, then `prefill` the goal back into the intro.
- `testTag`: `teach-form/teach-goal/teach-start/teach-summary/teach-folded/teach-accept/teach-redo/teach-discard/teach-done`.

- [ ] **Step 4: Run the tests and i18n**

Run: `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.wangzan101.mika.ui.TeachScreenTest` → PASS.
Run: `./gradlew :app:testDebugUnitTest` → PASS (including `StringResourcesTest`).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/wangzan101/mika/teach/ui/TeachScreen.kt app/src/main/res/values*/strings_teach.xml app/src/androidTest/java/com/wangzan101/mika/ui/TeachScreenTest.kt
git commit -m "feat(teach): show an auto-written skill instead of raw steps"
```

---

### Task 6: Real-device end to end and regression

**Files:** No code changes (unless a bug is found).

**Interfaces:**
- Consumes: everything produced by the first five tasks.
- Produces: device verification conclusions; bugs found go back to the corresponding task to be fixed.

- [x] **Step 1: Install and run a demonstration on a real device**

`./gradlew :app:installDebug`; on A94VUT2C28001694, start from Teach Mika and demonstrate "open Xiaohongshu → search for `装修` (home renovation) → open the first post → save it to favorites → done". Confirm with screenshots: the first step of the summary is "启动 小红书" (launch Xiaohongshu), with no "桌面"/"图标" (home screen/icon); the folded note's count is reasonable; the body has all five sections.

- [x] **Step 2: Accepting and usability**

Tap "Keep this skill" → the learned page; go to Settings > Memory > Skills and confirm it exists in the trial state; go back to the chat and say "用刚才学的技能再搜一次" (search again with the skill you just learned), and confirm the skill can be found/read.

- [ ] **Step 3: Web example (limited on this phone, could not be completed on the real device)**

Demonstrate a web operation once more (a search in the default browser), and confirm the summary is written as "open/search" without address bar steps; if the model did not rewrite it, record the prompt evidence and fix Task 3.

Measured on this phone: taps inside Edge/WebView pages produce no TYPE_VIEW_CLICKED, so when only the browser is demonstrated every captured step is a Window step; after folding there are no real actions, and the page reports "No steps were kept" (a window-only unit test has been added to lock in this behavior). The browser rewrite rules are currently covered only by `TeachDraftTest`; add this real-device item once the capture layer can receive WebView events.

- [x] **Step 4: Failure and recovery**

- 0 steps: end immediately after starting → shows "No actions were seen" and can be redone.
- Killed while summarizing: press back/force-kill Mika while summarizing, then reopen Teach Mika → it automatically continues summarizing or shows retry, and the trace is not lost.
- No model: temporarily switch to a profile without a configured model? If that is costly, substitute Task 3's local summary unit tests + code review, and on the real device only check the path with a model.

- [x] **Step 5: Regression**

Run: `./gradlew :core:test :app:testDebugUnitTest` → PASS.
Run: `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.wangzan101.mika.ui.TeachScreenTest,com.wangzan101.mika.chat.ui.ChatAttachmentsTest` → PASS.
Run: `./gradlew :app:compileDebugKotlin :app:compileDebugAndroidTestKotlin` → PASS.
Do not run the full connectedAndroidTest.

- [x] **Step 6: Commit (if there are small fixes)**

```bash
git add -A
git commit -m "fix(teach): device-test follow-ups"
```

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
