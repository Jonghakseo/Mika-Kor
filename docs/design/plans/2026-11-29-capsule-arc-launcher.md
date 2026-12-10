# Floating capsule arc launcher implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Tapping the capsule once opens an arc of shortcuts along the edge (status / Ask about this screen / Talk / Type / Saved tasks / Hide); when something is urgent, tapping the capsule goes straight to handling it; the shortcuts can be swapped and reordered in settings.

**Architecture:** Add pure-logic `CapsuleLauncher` (how the shortcuts are assembled, where they send things, what string they are stored as) and `ArcLayout` (where the buttons go), both unit-tested. `CapsuleController` gets one more overlay window `arcWindow` that draws the arc (`CapsuleArc.kt`), and taps go through `CapsuleArcOps.kt`; the chat card a shortcut opens is set by a new field `pinned` (a new conversation when a task is in progress), bypassing the selection in `CapsuleCards.of`. Double tap (`DoubleTap`) is removed. Settings get a page "Capsule shortcuts".

**Tech Stack:** Kotlin, Jetpack Compose, accessibility overlay (`cap/phone/a11y/OverlayHost`), SharedPreferences (`FeatureFlags`), JUnit4 (local unit tests in `app/src/test`), device tests in `app/src/androidTest`.

**Spec:** `docs/design/specs/2026-11-29-capsule-arc-launcher-design.md` (prototype: `docs/design/prototypes/2026-11-29-capsule-launcher.html`, see A, the arc)

## Global Constraints

- No new permissions, no `SYSTEM_ALERT_WINDOW`; the arc uses only **one** overlay window (`OverlayHost.open`), not one per button.
- Double tap is removed: a single tap opens the arc right away, without waiting for `ViewConfiguration.getDoubleTapTimeout()`.
- When something is urgent (`CapsuleKind.needsYou`) or `HandedOver`, tapping the capsule does `expand()` as it does now, with no arc; if it becomes urgent while the arc is open, the arc closes.
- Default order of the fixed four: Ask about this screen, Talk, Type, Saved tasks. Candidates: New chat, Voice call, Teach Mika, Open Mika, a specific saved task. The status shortcut and Hide cannot be swapped or removed.
- "Hold capsule to talk" is on by default.
- Where the fixed four send things: when no task is in progress (nothing with `CapsuleKind.active` counts), the conversation the idle card continues (`loadIdle()`); when a task is in progress, a new conversation (`CardView.Chat(null, fresh = true)`), not steering into that task. Hold to talk is not affected by this rule and works as it does now.
- Arc geometry (dp): button diameter 46; with ≤5 shortcuts radius 124, span 150°; with 6, radius 165, span 160°. The i-th button (from 0, top to bottom) has angle `θ = -span/2 + i·span/(n-1)`, the center is the capsule center, button center `x = cx ∓ cos θ·R` (minus when docked on the right, plus on the left), `y = cy + sin θ·R`. The label is on the side of the button towards the inside of the screen, spacing 8.
- Status shortcut text (zh / en):
  - `看进度 · %1$s` / `See progress · %1$s` (`Running`, `Held`)
  - `看结果 · %1$s · %2$s` / `See result · %1$s · %2$s` (`Done`, `Failed`, `Cancelled`; %2$s uses the existing `capsule_done` / `capsule_failed` / `capsule_stopped`)
  - `看后台网页` / `See background page` (`KeptPage`)
  - `看提醒 · %1$d 条` / `See reminders · %1$d` (`Notice`, using plurals)
- Shortcut text: "问这一屏" / Ask about this screen, "说话" / Talk, "打字" / Type, "常用任务" (reuses `recommendations_title`), "隐藏" / Hide, "新对话" / New chat, "语音通话" / Voice call, "教 Mika" / Teach Mika, "打开 Mika" / Open Mika. Settings page title "点开胶囊后的入口" / `Capsule shortcuts`, switch "长按胶囊直接说话" / `Hold capsule to talk`, "自动出现" / `Shows up on its own`.
- New strings go into `res/values*/strings_capsule_launcher.xml`, in all 13 languages (follow what `strings_capsule.xml` does); `python3 tools/i18n/translations.py check` must pass.
- Code comments and commit messages are in Chinese; commit message format `feat(capsule): 问题 → 改法`. Branch `feat/floating-capsule` (already created); the design document, prototype and this plan go in with the first commit.
- New code goes into `capsule/` and `capsule/ui/`; no new top-level package.

## Review Focus

1. While the arc is open, a task changes to needing you (for example asking you to confirm a payment) → the arc closes right away, the capsule turns into an orange alert, and tapping it goes straight to that card. (Task 4 test `urgentClosesTheArc`)
2. A "specific saved task" swapped in through settings is later deleted → that slot falls back to the default shortcut for that position; the arc does not lose a button and does not crash. (Task 1 test `deletedSavedTaskFallsBackToDefault`)
3. The capsule is docked at the very top or very bottom of the screen with 6 shortcuts → every button lies entirely within the usable area, does not cover the status bar or navigation bar, and no two adjacent buttons overlap. (Task 2 tests `sixButtonsStayInsideNearTopAndBottom`, `adjacentButtonsDoNotOverlap`)
4. While a task is running, tap "Type" and send a message, then tap the capsule → both the new conversation's task and the original task are there; the card continues the conversation just sent to and shows the answer, and the original task was not steered. (Task 5 test `typingDuringARunStartsANewConversation`)
5. Voice input is set to off → the arc has no "Talk", a Talk shortcut swapped in through settings is not shown either, and the other shortcuts are laid out as usual with no gap. (Task 1 test `talkIsDroppedWhenVoiceIsOff`)

---

### Task 1: `CapsuleLauncher` shortcut list and storage

**Files:**
- Create: `app/src/main/java/com/wangzan101/mika/capsule/CapsuleLauncher.kt`
- Test: `app/src/test/java/com/wangzan101/mika/capsule/CapsuleLauncherTest.kt`

**Interfaces:**
- Produces:
  - `enum class LaunchEntry { AskScreen, Talk, Type, Favorites, NewChat, VoiceCall, Teach, OpenMika, Saved }`
  - `data class LaunchSlot(val entry: LaunchEntry, val taskId: String? = null)`: for `Saved`, `taskId` is the saved task's id.
  - `sealed interface ArcItem`: `data class Status(val kind: CapsuleKind, val title: String?, val count: Int = 0) : ArcItem`, `data class Slot(val slot: LaunchSlot, val label: String) : ArcItem`, `data object Hide : ArcItem`.
  - `object CapsuleLauncher`:
    - `val DEFAULT: List<LaunchSlot>`: four of them, order as in Global Constraints.
    - `fun parse(raw: String?): List<LaunchSlot>`, `fun format(slots: List<LaunchSlot>): String`: stored as `AskScreen,Talk,Type,Saved:<id>`; if it cannot be read, is not 4 items, or has duplicates, the whole thing falls back to `DEFAULT`.
    - `fun opensArc(kind: CapsuleKind): Boolean`: false for `needsYou` and `HandedOver`, true for everything else.
    - `fun items(view: CapsuleView.Shown, statusTitle: String?, slots: List<LaunchSlot>, saved: List<RecommendedTask>, canTalk: Boolean): List<ArcItem>`: status shortcut (none when `Idle`; for `Notice`, `count` comes from `view.count`) + the four slots + `Hide`. If a slot is `Saved` and `saved` does not have that id → it is replaced by the `DEFAULT` slot for that position; `Talk` (including one swapped in) is removed when `canTalk` is false. `Slot.label` is the text shown to people (`Saved` uses the task title).
    - `fun target(runs: List<CardRun>, idle: CardView.Chat): CardView.Chat`: if any run is `kind.active`, `CardView.Chat(null, fresh = true)`, otherwise `idle`.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun defaultsAreTheFixedFour()          // parse(null) == DEFAULT == [AskScreen, Talk, Type, Favorites]
@Test fun formatRoundTrips()                 // parse(format(listOf(NewChat, Talk, Saved("t1"), OpenMika))) comes back unchanged
@Test fun brokenStringFallsBackToDefault()   // parse("AskScreen,Talk") / parse("Talk,Talk,Type,Favorites") / parse("x,y,z,w") all == DEFAULT
@Test fun urgentDoesNotOpenTheArc()          // opensArc(NeedConfirm/NeedTakeover/NeedAnswer/NeedStep/HandedOver) == false;Running/Done/Notice/KeptPage/Idle == true
@Test fun idleHasNoStatusItem()              // view.kind=Idle → items are 4 Slots + Hide, 5 in total
@Test fun runningAddsStatusOnTop()           // kind=Running, statusTitle="订周六的票" → items[0] == Status(Running, "订周六的票"), 6 in total, the last is Hide
@Test fun noticeStatusCarriesCount()         // view.kind=Notice, view.count=3 → items[0] == Status(Notice, null, 3)
@Test fun deletedSavedTaskFallsBackToDefault() // slots[2]=Saved("gone"), not in saved → the 3rd slot is Type
@Test fun talkIsDroppedWhenVoiceIsOff()      // canTalk=false → no slot with entry==Talk, 4 in total when Idle
@Test fun targetIsFreshWhileATaskIsActive()  // runs has one Running → Chat(null, fresh=true); only Done → idle unchanged
```

- [ ] **Step 2: Run the tests and confirm they fail**

Run: `./gradlew :app:testDebugUnitTest --tests '*CapsuleLauncherTest*'`
Expected: compile failure, `CapsuleLauncher` is undefined.

- [ ] **Step 3: Write `CapsuleLauncher.kt` according to the Interfaces above**

- [ ] **Step 4: Run the tests and confirm they pass**

Run: `./gradlew :app:testDebugUnitTest --tests '*CapsuleLauncherTest*'`
Expected: PASS

- [ ] **Step 5: Commit** (the first commit, including the design document, the prototype and this plan)

```bash
git add app/src/main/java/com/wangzan101/mika/capsule/CapsuleLauncher.kt app/src/test/java/com/wangzan101/mika/capsule/CapsuleLauncherTest.kt docs/design/specs/2026-11-29-capsule-arc-launcher-design.md docs/design/plans/2026-11-29-capsule-arc-launcher.md docs/design/prototypes/2026-11-29-capsule-launcher.html
git commit -m "feat(capsule): 点胶囊只能展开一张卡片 → 先定扇形入口怎么拼、发给谁"
```

### Task 2: `ArcLayout` arc geometry

**Files:**
- Create: `app/src/main/java/com/wangzan101/mika/capsule/ArcLayout.kt`
- Test: `app/src/test/java/com/wangzan101/mika/capsule/ArcLayoutTest.kt`

**Interfaces:**
- Consumes: `DockSide` (`CapsuleDock.kt`).
- Produces:
  - `data class ArcSpot(val x: Int, val y: Int)`: button center, in pixels, screen coordinates.
  - `object ArcLayout`:
    - `const val BUTTON_DP = 46`
    - `fun radiusDp(n: Int): Int` (≤5 → 124, 6 → 165), `fun spanDeg(n: Int): Int` (≤5 → 150, 6 → 160)
    - `fun spots(n: Int, side: DockSide, cx: Int, cy: Int, top: Int, bottom: Int, density: Float): List<ArcSpot>`: computed with the formula in Global Constraints; then the whole set is shifted up or down so that the top edge of the topmost button is ≥ `top` and the bottom edge of the bottommost button is ≤ `bottom` (when it does not fit, `top` wins). `top`/`bottom` are the top and bottom edges of `DockArea` after making room for the system bars.

- [ ] **Step 1: Write the failing tests** (density=3f, screen 1080×2400, usable area top=120, bottom=2280, capsule center cx=1000)

```kotlin
@Test fun fiveAndSixUseDifferentRadius()       // radiusDp(5)==124, radiusDp(6)==165, spanDeg(5)==150, spanDeg(6)==160
@Test fun rightSideFansLeftward()              // side=Right, cy=1200 → every spot.x < cx; the middle one is the leftmost
@Test fun leftSideMirrors()                    // side=Left, cx=80 → each spot.x - cx == -(spot.x - 1000 for the same input on the right)
@Test fun adjacentButtonsDoNotOverlap()        // n=5 and n=6: the distance between adjacent centers >= 46*3
@Test fun sixButtonsStayInsideNearTopAndBottom() // cy=130 and cy=2270, n=6: every spot.y-69 >= 120 and spot.y+69 <= 2280
```

- [ ] **Step 2: Run the tests and confirm they fail**

Run: `./gradlew :app:testDebugUnitTest --tests '*ArcLayoutTest*'`
Expected: compile failure.

- [ ] **Step 3: Write `ArcLayout.kt`**

- [ ] **Step 4: Run the tests and confirm they pass** (same command as above, PASS)

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/wangzan101/mika/capsule/ArcLayout.kt app/src/test/java/com/wangzan101/mika/capsule/ArcLayoutTest.kt
git commit -m "feat(capsule): 扇形按钮在屏幕边上会被切掉 → 按边镜像、整体挪进可摆范围"
```

### Task 3: Storing and reading the shortcut settings

**Files:**
- Modify: `app/src/main/java/com/wangzan101/mika/settings/FeatureFlags.kt` (next to the capsule entries, around lines 384–440)

**Interfaces:**
- Consumes: `CapsuleLauncher.parse/format`, `LaunchSlot` (Task 1).
- Produces (on `FeatureFlags`):
  - `fun capsuleSlots(): List<LaunchSlot>`, `fun setCapsuleSlots(slots: List<LaunchSlot>)`, `fun capsuleSlotsChanges(): Flow<List<LaunchSlot>>`, key `CAPSULE_SLOTS`.
  - `fun capsuleHoldToTalk(): Boolean` (default true), `fun setCapsuleHoldToTalk(on: Boolean)`, `fun capsuleHoldToTalkChanges(): Flow<Boolean>`, key `CAPSULE_HOLD_TO_TALK`, using the existing `booleanChanges`.
  - Written like the `capsuleCardScale` group: `commit()`, `callbackFlow` + `distinctUntilChanged()`.

- [ ] **Step 1: Add these two groups the way `capsuleCardScale` / `capsuleHideAtEdge` are written** (the logic is all tested in Task 1; no separate unit test here)

- [ ] **Step 2: Compile**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/com/wangzan101/mika/settings/FeatureFlags.kt
git commit -m "feat(capsule): 扇形入口没处存 → 记下四格的顺序和长按说话开关"
```

### Task 4: Arc overlay and taps

**Files:**
- Create: `app/src/main/java/com/wangzan101/mika/capsule/CapsuleArc.kt` (the arc's Compose UI)
- Create: `app/src/main/java/com/wangzan101/mika/capsule/CapsuleArcOps.kt` (opening, closing, placing the window)
- Modify: `CapsuleController.kt` (fields, `capsuleWindowVisibility`, the double-tap paragraph in the class comment), `CapsuleGestures.kt:19-56` (`tapCapsule`, delete `tap`), `CapsuleRender.kt` (`openWindows`, `hide`, `render`). The screen-reader custom action "send screen" on the capsule (`onSendScreen`) is not a double tap and stays.
- Delete: `app/src/main/java/com/wangzan101/mika/capsule/DoubleTap.kt`, and the cases in `ScreenSendTest.kt` that test `DoubleTap`
- Test: `app/src/test/java/com/wangzan101/mika/capsule/CapsuleWindowVisibilityTest.kt`, `CapsuleLauncherTest.kt` (add `urgentClosesTheArc`)
- Test (device): `app/src/androidTest/java/com/wangzan101/mika/capsule/CapsuleArcTest.kt`

**Interfaces:**
- Consumes: `CapsuleLauncher.items/opensArc` (Task 1), `ArcLayout.spots` (Task 2), `flags.capsuleSlots()` (Task 3), `MikaApp.recommendedTasks.tasks`.
- Produces (on `CapsuleController`):
  - `internal var arcWindow: OverlayWindow?`, `internal var arcOpen by mutableStateOf(false)`, `internal var arcItems by mutableStateOf<List<ArcItem>>(emptyList())`, `internal var arcPage by mutableStateOf(ArcPage.Fan)`, `enum class ArcPage { Fan, Saved }` (`Saved` is for the saved task list in Task 5).
  - `internal fun CapsuleController.openArc()`, `internal fun CapsuleController.closeArc()`, `internal fun CapsuleController.onArcItem(item: ArcItem)` (in this task only `Status` → `closeArc(); expand()` and `Hide` → `closeArc(); actions.hideCapsule()` are wired; the rest are wired in Task 5).
  - Add `fun closesOnChange(open: Boolean, kind: CapsuleKind): Boolean = open && !opensArc(kind)` to `CapsuleLauncher` (pure logic, used in `render`).
  - `capsuleWindowVisibility(expanded: Boolean, cardOut: Boolean, closing: Boolean, arcOpen: Boolean)`: the capsule window is invisible while `arcOpen`.
  - `@Composable internal fun CapsuleController.ArcOverlay()`: draws buttons and labels from `arcItems`, positioned at `ArcLayout.spots` minus the window's top-left corner; the status shortcut has an accent-color background (green background when done), "Ask about this screen" is solid accent color, Hide is the faintest; tapping anywhere outside the buttons → `closeArc()`; for the screen reader each button is `Role.Button` with the full label text as `contentDescription`, traversed in list order; with `MikaTheme.reduceMotion` the opening animation is not played.

- [ ] **Step 1: Write the failing tests**

```kotlin
// CapsuleWindowVisibilityTest
@Test fun capsuleHidesWhileArcIsOpen()   // capsuleWindowVisibility(false, false, false, arcOpen=true).capsule == false
// CapsuleLauncherTest
@Test fun urgentClosesTheArc()           // closesOnChange(true, NeedConfirm) == true;closesOnChange(true, Running) == false;closesOnChange(false, NeedConfirm) == false
```

- [ ] **Step 2: Run the tests and confirm they fail**

Run: `./gradlew :app:testDebugUnitTest --tests '*CapsuleWindowVisibilityTest*' --tests '*CapsuleLauncherTest*'`
Expected: compile failure.

- [ ] **Step 3: Change `capsuleWindowVisibility`, add `closesOnChange`, and run the tests until they PASS**

- [ ] **Step 4: Wire up the arc window**
  - `openWindows`: after the card window, add `arcWindow = overlays.open(OverlayPlacement(Gravity.TOP or Gravity.LEFT), ::closeArc) { ArcOverlay() }`; if it cannot be added, give up on the whole set, as with the card window. Normally `setVisible(false)`. In `hide()` and when the service changes (at the start of `render`), tear it down along with the others and set `arcOpen = false`.
  - `openArc()`: reading `loadIdle()` is not needed; take the one-line form of `run.goal` of the run the capsule is currently showing (the one matching `view.runKey`) in `model.cardRuns()` as `statusTitle`, and assemble `arcItems`; place the window over the bounding box of `ArcLayout.spots` (plus label width on the inner side; when the label width cannot be measured, reserve 160dp for now), `setVisible(true)`, `arcOpen = true`, `syncWindowVisibility()`.
  - `closeArc()`: `arcOpen = false`, `arcPage = ArcPage.Fan`, window `setVisible(false)`, `syncWindowVisibility()`.
  - `render`: `if (CapsuleLauncher.closesOnChange(arcOpen, shown.kind)) closeArc()`; while the arc is open, `arcItems` is reassembled from the new state (for example when progress changes or the task finishes).
  - `tapCapsule`: the hint-bar section stays; then `resetTaps()`; if `arcOpen` → `closeArc()`; otherwise if `opensArc(v.kind)` → `openArc()`, else `expand()`. Delete `tap(touch)`, `taps`, `tapJob`, `Touch`, `capsuleTouch` (keep `resetTaps()` and change it to clear only the pending long-press state, or delete it entirely and change its call sites; decide by whichever needs fewer changes when reading the code).
  - Delete `DoubleTap.kt` and its test cases; change the paragraph about double tap in the class comment to describe the arc.

- [ ] **Step 5: Device test `CapsuleArcTest`** (written like `CapsuleContentTest`, rendering the content part of `ArcOverlay` directly)

```kotlin
@Test fun idleShowsFiveButtonsInOrder()     // screen-reader nodes in order are Ask about this screen, Talk, Type, Saved tasks, Hide
@Test fun tappingBlankSpaceCloses()         // tap the blank space between two buttons → onClose is called once, no button callback
@Test fun statusLabelIsReadInFull()         // Running + "订周六的票" → there is a node with contentDescription == "看进度 · 订周六的票"
```

- [ ] **Step 6: Run the local unit tests and compile the device tests**

Run: `./gradlew :app:testDebugUnitTest --tests '*Capsule*' :app:assembleDebugAndroidTest`
Expected: PASS, BUILD SUCCESSFUL

- [ ] **Step 7: Commit**

```bash
git add -A app/src/main/java/com/wangzan101/mika/capsule app/src/test/java/com/wangzan101/mika/capsule app/src/androidTest/java/com/wangzan101/mika/capsule
git commit -m "feat(capsule): 点胶囊要等双击时限再展开一张卡片 → 单击马上沿边展开扇形，急事照旧直达"
```

### Task 5: Where each shortcut goes when tapped

**Files:**
- Modify: `CapsuleArcOps.kt` (the remaining branches of `onArcItem`), `CapsuleArc.kt` (the saved task list for `ArcPage.Saved`), `CapsuleController.kt` (field `pinned`), `CapsuleRender.kt:38` (`card = …`), `resetCard` in `CapsuleRender.kt`, `CapsuleInputOps.kt` (`previewScreen`, `submit`), `CapsuleTalkOps.kt` (`sendSpoken`)
- Test: `app/src/test/java/com/wangzan101/mika/capsule/CapsuleLauncherTest.kt`

**Interfaces:**
- Consumes: `CapsuleLauncher.target` (Task 1), `arcPage`/`closeArc` (Task 4), `MikaApp.recommendedTasks.tasks`, `actions.voiceChat/teach/hideCapsule`, `open(null)`.
- Produces:
  - `internal var pinned: CardView.Chat?`: the chat card set by a shortcut. In `render`, `card = if (expanded) pinned ?: CapsuleCards.of(...) else null`; `resetCard()` clears it; it is cleared after `startIn` (the card then follows the answer with `follow`).
  - Add `fun savedAction(task: RecommendedTask): SavedAction` to `CapsuleLauncher`, `enum class SavedAction { Send, Fill }`: `Fill` when `fillIn` is true.
  - `internal var talkInto: CardView.Chat?`: where the speech started from the arc's "Talk" is sent when finished; null for hold to talk.
  - `internal fun CapsuleController.previewScreen(into: CardView.Chat? = null)`, `internal fun CapsuleController.sendSpoken(text: String, into: CardView.Chat? = null)`: when `into` is given it is used, instead of picking with `CapsuleCards.of`.
  - `internal suspend fun CapsuleController.launchTarget(): CardView.Chat = CapsuleLauncher.target(model.cardRuns(), loadIdle())`

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun savedTaskWithoutBlanksIsSentStraightAway()  // savedAction(RecommendedTask("t","查快递","查快递", fillIn=false)) == Send
@Test fun savedTaskWithBlanksOpensTheCardToFill()      // fillIn=true → Fill
@Test fun typingDuringARunStartsANewConversation()     // the target property of target(runs=[Running in c1], idle=Chat("c1", current=true)) == null (open a new one); == "c1" when runs is empty
```

- [ ] **Step 2: Run the tests and confirm they fail**

Run: `./gradlew :app:testDebugUnitTest --tests '*CapsuleLauncherTest*'`
Expected: compile failure.

- [ ] **Step 3: Add `savedAction` and run until PASS**

- [ ] **Step 4: Wire the remaining branches of `onArcItem`** (each first calls `closeArc()`, then in `scope.launch` does `val t = launchTarget()`)
  - `AskScreen` → `previewScreen(into = t)` (the logic that hides the overlays before taking the screenshot is unchanged; in `previewScreen`, set `pinned = t` before `open()`).
  - `Talk` → set `talkInto = t`, `beginTalk(byTouch = false)`; in `spoken`, clear it after `sendSpoken(text, into = talkInto)`. Hold to talk does not set `talkInto` and works as before.
  - `Type` → `pinned = t; open(); refresh(); openInput()`.
  - `NewChat` → same as `Type`, but `pinned = CardView.Chat(null, fresh = true)`.
  - `Favorites` → `arcPage = ArcPage.Saved` (the arc window is not closed; it is replaced in place by a list: each row is a task title, with "Send now" or "Fill in first" on the right; when there are no saved tasks, a row "No saved tasks yet" and a way to settings → `open(null)` into Mika). Tapping a row: `Send` → `submit(t, CardInputKind.Start, task.prompt, t.target)`, `showNote(CapsuleVoice.sent(CardInputKind.Start, task.title), …)`; `Fill` → `pinned = t; open(); inputUi = inputUi.copy(draft = task.prompt); refresh(); openInput()`.
  - `Saved` (the one swapped in through settings) → same as tapping a row above.
  - `VoiceCall` → `actions.voiceChat()`; `Teach` → `actions.teach()`; `OpenMika` → `open(null)`.
  - In `submit`, the `CardInputKind.Start` branch sets `pinned = null` after `startIn`.

- [ ] **Step 5: Compile + local unit tests**

Run: `./gradlew :app:testDebugUnitTest --tests '*Capsule*' :app:assembleDebug`
Expected: PASS, BUILD SUCCESSFUL

- [ ] **Step 6: Commit**

```bash
git add -A app/src/main/java/com/wangzan101/mika/capsule app/src/test/java/com/wangzan101/mika/capsule
git commit -m "feat(capsule): 扇形入口点了没反应 → 问这一屏、说话、打字、常用任务接上，任务在跑时另开新对话"
```

### Task 6: Hold-to-talk switch and the settings page "Capsule shortcuts"

**Files:**
- Create: `app/src/main/java/com/wangzan101/mika/capsule/ui/CapsuleEntriesScreen.kt`
- Create: `app/src/main/res/values*/strings_capsule_launcher.xml` (13 languages)
- Modify: `applyDrag()` in `CapsuleLayout.kt` (the long press is attached only when `canTalk() && flags.capsuleHoldToTalk()`), `CapsuleController.start()` (collect `capsuleHoldToTalkChanges()` → `applyDrag()`; collect `capsuleSlotsChanges()` → reassemble while the arc is open)
- Modify: `capsule/ui/CapsuleSettingsScreen.kt` (add a row that opens the new page), `settings/ui/SettingsScreen.kt` (`SettingsPage.CapsuleEntries`), `settings/ui/SettingsSearchIndex.kt`, `settings/ui/SettingsFocusKey.kt`
- Test (device): `app/src/androidTest/java/com/wangzan101/mika/capsule/CapsuleEntriesScreenTest.kt`

**Interfaces:**
- Consumes: `flags.capsuleSlots/setCapsuleSlots/capsuleHoldToTalk/setCapsuleHoldToTalk` (Task 3), `LaunchEntry` (Task 1), `MikaApp.recommendedTasks.tasks`.
- Produces: `@Composable fun CapsuleEntriesScreen(onBack: () -> Unit)`:
  - A top group "Shows up on its own": the status shortcut and Hide, with grey explanatory text, not tappable.
  - A middle group with the fixed four slots: each row is icon + name + drag handle; long-press the handle and drag up or down to reorder (for the screen reader each row has two custom actions, "Move up" and "Move down"); tapping a row pops up the candidates (New chat, Voice call, Teach Mika, Open Mika, each saved task, and those of the four default shortcuts not currently in the four slots); choosing one replaces this slot; ones already in another slot are not listed.
  - A switch row at the bottom, "Hold capsule to talk".
  - Changes are saved immediately with `setCapsuleSlots`.

- [ ] **Step 1: Write the device tests**

```kotlin
@Test fun showsFixedFourInSavedOrder()   // preset slots=[Type, AskScreen, Talk, Favorites] → the four rows in order are Type, Ask about this screen, Talk, Saved tasks
@Test fun swappingASlotSavesIt()         // tap "Type" → pick "New chat" → flags.capsuleSlots()[0] == LaunchSlot(NewChat)
@Test fun moveDownActionReorders()       // the screen-reader custom action "Move down" on the first row → the first two slots swap
@Test fun holdToTalkSwitchSaves()        // tap the switch → flags.capsuleHoldToTalk() == false
```

- [ ] **Step 2: Write `CapsuleEntriesScreen` and the strings, and wire it into settings**

- [ ] **Step 3: Compile the device tests and run the translation check**

Run: `./gradlew :app:assembleDebugAndroidTest && python3 tools/i18n/translations.py check`
Expected: BUILD SUCCESSFUL; the translation check reports nothing missing.

- [ ] **Step 4: Commit**

```bash
git add -A app/src/main/java/com/wangzan101/mika/capsule app/src/main/java/com/wangzan101/mika/settings app/src/main/res app/src/androidTest/java/com/wangzan101/mika/capsule
git commit -m "feat(capsule): 扇形入口没法换 → 设置里加「点开胶囊后的入口」，长按说话可关"
```

### Task 7: Documentation and overall verification

**Files:**
- Modify: `docs/features.en.md`, `docs/features.en.md` (change the capsule section to the arc of shortcuts), `docs/dev/capsule-controls.md` (delete the sentence about double tap, add the arc and the shortcut settings)

- [ ] **Step 1: Update the three documents**

- [ ] **Step 2: Full local verification**

Run:
```bash
./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
python3 tools/i18n/translations.py check
```
Expected: all PASS / BUILD SUCCESSFUL.

- [ ] **Step 3: Real-device acceptance** (do it when a phone can be connected; if not, state at delivery that it was not done)
  - Capsule docked on the right and on the left, each at the top, middle and bottom of the screen: with 5 and with 6 shortcuts, all are entirely on screen and do not overlap.
  - Dark and light themes; with the system "Remove animations" on, it appears directly.
  - TalkBack: reads in order from top to bottom, and the status shortcut reads out the task name.
  - Each shortcut goes to the right place when tapped; tapping blank space in the arc closes it, and the app underneath is not tapped.
  - While a task is running, tap "Type" and send a message: one new conversation appears, and the original task was not steered.
  - Trigger a confirmation request while the arc is open: the arc closes, the capsule turns orange, and tapping it goes straight to the confirmation card.
  - After hiding, it can be brought back from both the Quick Settings tile and the settings page.

- [ ] **Step 4: Commit**

```bash
git add docs/features.md docs/features.en.md docs/dev/capsule-controls.md
git commit -m "docs(capsule): 文档还写着双击和展开卡片 → 改成扇形入口和入口设置"
```

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
