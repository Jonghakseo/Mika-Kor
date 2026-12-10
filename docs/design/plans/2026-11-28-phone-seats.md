# Phone seats implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Tasks from different conversations can be started at any time and run at the same time; only "operating the phone at the same time" is limited by device capability (seats). When no seat is free, the task waits at the step where it first takes the phone, and says which conversation it is waiting for.

**Architecture:** The allowance of the registry `TaskCenter` changes from "by device capability" to a wide constant total. A new `PhoneSeats` (held by the registry) manages holding seats and first-come-first-served waiting; a task takes a seat at the first step of `connectPhone` and releases it with `onEnded` when it finishes. Relocking only looks at tasks that hold a seat or are waiting for one. Every `parallel` branch in the chat screen and the service always takes the parallel path; the serial path and the `parallelTasks` switch are deleted.

**Tech Stack:** Kotlin, kotlinx.coroutines (`CompletableDeferred`), Jetpack Compose, JUnit4 (local unit tests in `app/src/test`).

**Spec:** `docs/design/specs/2026-11-28-phone-seats-design.md`

## Global Constraints

- Total cap: `4` on ordinary devices, `2` on low-memory devices (`ActivityManager.isLowRamDevice`).
- Seat count = `ParallelCapability.detect(sdk, lowRam, userMax)`: `sdk < 34` → 1; low memory → 1; otherwise `userMax.coerceIn(1, 3)`, default `2`. There is no `secondDisplayFailed` parameter any more.
- One task at a time per conversation and mutual exclusion within the same workspace (`sameWorkspaceActive`) stay unchanged.
- A seat is kept until the task finishes (it is not released while waiting for the user's answer or for a takeover).
- Waiting for a seat has no timeout, is first come first served, and can be interrupted by cancel or pause.
- Seat-wait text: `等「%1$s」用完手机`; when the conversation title cannot be obtained, `等另一个任务用完手机`. English `Waiting for “%1$s” to finish with the phone` / `Waiting for another task to finish with the phone`.
- Rename the setting: "同时操作手机的任务" / `Phone tasks at once`, subtitle "操作 App 的任务各用一块虚拟屏；只聊天、查网页的任务不占" / `Tasks that operate apps each use a virtual screen; chat and web-only tasks don't count`. Shown in all builds.
- Every new or changed string must exist in all 13 languages under `res/values*/` that already have that file (follow what `strings_pause.xml` does).
- Code comments and commit messages are in Chinese; commit message format `feat(task): 问题 → 改法 (#839)`.
- New code goes into the existing `task/` package; no new top-level package.
- Branch: create `feat/phone-seats` from `main`; this plan and the design document go in with the first commit.

## Review Focus

1. A task waiting for a seat is cancelled (tapping stop, "停止" (Stop) in WeChat) → it is removed from the wait queue and the ones behind it get seats as usual; the seat must not be handed to a cancelled waiter, which would leak the seat. (Task 1 test `cancelledWaiterDoesNotSwallowSeat`)
2. The same task's first attempt to take the phone fails (`PhoneUnavailable`, for example the helper is not connected) and the next step retries `connectPhone` → when it already holds a seat it returns immediately; it must not wait on itself and deadlock. (Task 1 test `holderTakingAgainReturnsImmediately`)
3. A phone task unlocks and finishes while another chat-only task is still running → relock as usual. (Task 2 test `phoneUsersIgnoreChatOnlyRuns`)
4. The user lowers the seats from 2 to 1 in settings while two tasks both hold seats → no seat is taken away; a newcomer waits until the number of holders drops below 1 before it gets one. (Task 1 test `shrinkingSeatsDoesNotPreemptButGatesNewTakers`)
5. The conversation holding the seat has no title (a new conversation whose title has not been saved yet after its first message) → use "Waiting for another task to finish with the phone", do not show empty quotes. (Task 3 test `seatWaitCopyFallsBackWithoutTitle`)

---

### Task 1: `PhoneSeats` seat allocation

**Files:**
- Create: `app/src/main/java/com/wangzan101/mika/task/PhoneSeats.kt`
- Test: `app/src/test/java/com/wangzan101/mika/task/PhoneSeatsTest.kt`

**Interfaces:**
- Produces:
  - `class PhoneSeats(private val count: () -> Int)`
  - `suspend fun take(owner: String, onWait: (holders: List<String>) -> Unit)`: returns directly if already held; takes a free seat immediately if there is one; otherwise calls `onWait(<current holders in seat-taking order>)` once, then suspends in the queue and returns when its turn comes. When cancelled it is removed from the queue (handled in `finally` under the same lock); if the seat had already been handed to it, it passes the seat on to the next one.
  - `fun release(owner: String)`: releases the seat (no error if it does not hold one), and hands the freed seats to waiters first come first served until the number of holders reaches `count()`.
  - `fun holders(): List<String>`, `fun waiting(): List<String>`, `fun holds(owner: String): Boolean`
  - All reads and changes are inside `synchronized(this)`; waking uses one `CompletableDeferred<Unit>` per waiter.

- [ ] **Step 1: Write the failing tests** (`runTest` + `launch`, advanced with `advanceUntilIdle()`)

```kotlin
@Test fun takesFreeSeatImmediately()            // count=2: take("a"), take("b") neither calls onWait; holders()==["a","b"]
@Test fun thirdWaitsUntilRelease()              // count=2: c calls onWait(["a","b"]) then suspends; after release("a") c returns; holders()==["b","c"]
@Test fun waitersAreServedInOrder()             // count=1: b, c wait in turn; release("a") → b gets it, c is still in waiting()
@Test fun holderTakingAgainReturnsImmediately() // count=1: take("a") twice, the second does not call onWait
@Test fun cancelledWaiterDoesNotSwallowSeat()   // count=1: b, c wait; cancel b's job; release("a") → c gets it; waiting() is empty
@Test fun releaseRacingCancelPassesSeatOn()     // count=1: b waits; release("a") and cancel(b) happen in the same dispatch round → in the end holders() is empty or ["b"], and a later take("c") can get it (no leak)
@Test fun shrinkingSeatsDoesNotPreemptButGatesNewTakers() // count 2→1 while a and b both hold; c waits; after release("a") c still waits; after release("b") c gets it
@Test fun releaseOfNonHolderIsNoop()
```

- [ ] **Step 2:** Run `./gradlew :app:testDebugUnitTest --tests '*PhoneSeatsTest'`; expect a compile failure (`PhoneSeats` does not exist).
- [ ] **Step 3:** Implement `PhoneSeats.kt` (the file header comment explains: a seat is an allowance for "operating the phone at the same time", see the design document).
- [ ] **Step 4:** Run the same command again; expect everything to PASS.
- [ ] **Step 5:** Commit (together with this plan and the design document): `feat(task): 加手机座位分配 PhoneSeats，先来先等、可取消 (#839)`

### Task 2: Registry switches to a total cap + seats; relocking only looks at tasks using the phone

**Files:**
- Modify: `app/src/main/java/com/wangzan101/mika/task/TaskRegistry.kt` (`TaskCenter`)
- Modify: `app/src/main/java/com/wangzan101/mika/task/ParallelCapability.kt`
- Modify: `app/src/main/java/com/wangzan101/mika/task/TaskQueueOps.kt:49-54` (`limit()`)
- Modify: `app/src/main/java/com/wangzan101/mika/task/TaskCenterState.kt:83-90`
- Modify: `app/src/main/java/com/wangzan101/mika/task/TaskRelockOps.kt:33`
- Modify: `app/src/main/java/com/wangzan101/mika/task/TaskService.kt` (delete the `parallel` field, `center` construction)
- Modify: `app/src/main/java/com/wangzan101/mika/task/TaskLaunchOps.kt:79,129` (delete the two `parallel = …`, fix outdated comments such as "the chat screen first waits for the service to be free")
- Test: `TaskRegistryTest.kt`, `ParallelCapabilityTest.kt`

**Interfaces:**
- Consumes: `PhoneSeats` (Task 1)
- Produces:
  - The `TaskCenter` constructor gets a new parameter `seatCount: () -> Int = { 1 }`, and a property `val seats = PhoneSeats(seatCount)`.
  - In `onEnded(run)`, add `seats.release(keyOf(run))` next to `resources.releaseOwner(keyOf(run))`; runs cancelled while queued (the `queued.removeAll` branch) do not involve seats.
  - `@Synchronized fun phoneUsers(ignore: R? = null): List<R>`: the entries of `runs()` whose key is in `seats.holders()` or `seats.waiting()` and that are not `ignore`.
  - `object TaskCapacity { const val TOTAL = 4; const val LOW_RAM = 2; fun max(lowRam: Boolean): Int }`, placed in `ParallelCapability.kt`.
  - `ParallelCapability.detect(sdk: Int, lowRam: Boolean, userMax: Int): ParallelLimit` (delete the fourth parameter, `SECOND_DISPLAY_FAILED` and the string `parallel_second_display_failed`).
  - `TaskService.limit(): ParallelLimit = ParallelLimit(TaskCapacity.max(lowRam), null)`; new `TaskService.seatLimit(): ParallelLimit` = `detect(...)` and writes `taskState._parallelLimit`; `center` passes `seatCount = { seatLimit().max }`.
  - `TaskCenterState` deletes `secondDisplayFailed` and `markSecondDisplayFailed()`; `_parallelLimit` stays, its meaning changes to the seat count (update the KDoc).
  - `TaskRelockOps.runsRemain()` becomes `center.phoneUsers(ignore).isNotEmpty()`.

- [ ] **Step 1: Write/change the failing tests**
  - `TaskRegistryTest`: existing allowance tests such as `overLimitQueues` stay (still using `limit`, which now means the total); add
    - `phoneUsersIgnoreChatOnlyRuns`: a and b both Started; `seats.take(a.key)`; `phoneUsers()` == `[a]`; `phoneUsers(ignore = a)` is empty.
    - `endingRunReleasesItsSeat`: seatCount=1, a holds a seat, b waits for one (`launch`); after `onEnded(a)` b gets the seat.
  - `ParallelCapabilityTest`: delete the "second display failed" case, change the rest to three parameters; add `TaskCapacity.max(false) == 4`, `max(true) == 2`.
- [ ] **Step 2:** `./gradlew :app:testDebugUnitTest --tests '*TaskRegistryTest' --tests '*ParallelCapabilityTest'`; expect a compile failure.
- [ ] **Step 3:** Change the code according to Interfaces. The `TaskRun` constructor still takes the `parallel` parameter until Task 3 deletes it; in this task `TaskService.center` passes `true`.
- [ ] **Step 4:** The same command PASSes; `./gradlew :app:compileDebugKotlin` passes.
- [ ] **Step 5:** Commit: `feat(task): 任务总数改成宽的常量上限，手机座位记在登记处；回锁只等用手机的任务 (#839)`

### Task 3: Take a seat when first taking the phone, and say who the seat wait is for

**Files:**
- Modify: `core/src/main/kotlin/com/wangzan101/mika/core/agent/TaskState.kt` (`GateReason` gets `ref`)
- Modify: `app/src/main/java/com/wangzan101/mika/task/RunPhoneStage.kt` (take a seat at the start of `connectPhone`; the branch where creating the second display fails)
- Modify: `app/src/main/java/com/wangzan101/mika/task/TaskRun.kt` (delete the `parallel` constructor parameter and its KDoc)
- Modify: `app/src/main/java/com/wangzan101/mika/task/RunAgentStage.kt:246`, `TaskQueueOps.kt:30` (the `parallel` branches take the parallel path: always refresh, always use `nextResultId()`; delete `ID_RESULT` if nothing references it any more)
- Create: `app/src/main/java/com/wangzan101/mika/task/SeatWaitCopy.kt`
- Modify: `app/src/main/res/values*/strings_task.xml` (add `task_waiting_seat`, `task_waiting_seat_other`; delete `parallel_second_display_failed`)
- Test: `app/src/test/java/com/wangzan101/mika/task/SeatWaitCopyTest.kt`

**Interfaces:**
- Consumes: `TaskCenter.seats` (Task 2)
- Produces:
  - `GateReason(code, why, resumable, needsYou, val ref: String? = null)`: `ref` is "which conversation tapping jumps to"; for now only the seat wait uses it.
  - `internal fun seatWaitCopy(title: String?): String` (`title.isNullOrBlank()` → `task_waiting_seat_other`, otherwise `task_waiting_seat`).
  - First line of `connectPhone` (after the SDK check, before `sharedShell.acquire()`):
    `service.center.seats.take(key) { holders -> publish(TaskState.Held(GateReason.queued(seatWaitCopy(title(holderConv))).copy(ref = holderConv))) }`,
    `holderConv` = the `conversationId` of the task matching `holders.first()` (`service.center.byKey`), and `title` uses `ConversationStore.shared(service).title(id)`. Once the seat is taken, publish the state from before the wait (follow how the `WAITING_DISPLAY` section does it: record `runState._state.value` before taking the seat).
  - The display-creation failure branch becomes: `if (!service.otherRunHasDisplay(this)) throw e`, no longer calling `markSecondDisplayFailed()`; the rest (waiting with `WAITING_DISPLAY` and then recreating) is unchanged.
  - `AndroidScreen(checkOtherTasks = true)`.

- [ ] **Step 1: Write the failing tests** `SeatWaitCopyTest`: `seatWaitCopyNamesHolder` ("买菜" → contains "买菜"), `seatWaitCopyFallsBackWithoutTitle` (null and "  " → equal to the other text). Get the strings the way the repository's other `tr()` unit tests do.
- [ ] **Step 2:** Run `--tests '*SeatWaitCopyTest'`; expect a failure.
- [ ] **Step 3:** Implement according to Interfaces; `./gradlew :core:test :app:compileDebugKotlin`.
- [ ] **Step 4:** `./gradlew :app:testDebugUnitTest --tests '*SeatWaitCopyTest' --tests '*TaskRegistryTest'` PASS.
- [ ] **Step 5:** Commit: `feat(task): 第一次接手机前取座位，没座位时停在「等「对话」用完手机」，第二块屏建失败不再永久退回一次一个 (#839)`

### Task 4: Tapping the seat-wait notice jumps to the conversation holding the seat

**Files:**
- Modify: `app/src/main/java/com/wangzan101/mika/task/TaskNotifications.kt` (the click intent of task notifications)
- Modify: the place on the chat screen that shows the task status line (the component under `chat/ui/` that renders the `Held` status line; find it with `grep -rn "GateReason\|\.why" app/src/main/java/com/wangzan101/mika/chat/ui`)
- Modify: the floating capsule tap (find the place that opens by conversation with `grep -rn "openApp(" app/src/main/java/com/wangzan101/mika`)

**Interfaces:**
- Consumes: `GateReason.ref` (Task 3)
- Produces: `internal fun TaskState.jumpTarget(own: String): String` = `(this as? TaskState.Held)?.reason?.ref ?: own` (placed next to `SeatWaitCopy.kt`); all three taps use it to decide which conversation to open.

- [ ] **Step 1:** Add `jumpTargetPrefersRef` to `SeatWaitCopyTest` (Held with a ref → ref; Running → own).
- [ ] **Step 2:** Run the test; expect a failure.
- [ ] **Step 3:** Implement `jumpTarget` and wire it into the three taps; the chat screen line is tappable when `ref != null`, and tapping it calls `switchTo(ref)`.
- [ ] **Step 4:** The test PASSes, `./gradlew :app:compileDebugKotlin` passes.
- [ ] **Step 5:** Commit: `feat(task): 点「等「对话」用完手机」跳到占着手机的那个对话 (#839)`

### Task 5: The chat screen keeps only the parallel path

**Files:**
- Modify: `app/src/main/java/com/wangzan101/mika/chat/ui/ChatSession.kt:112-127` (delete `parallelOn`, `parallel()`, `refreshParallel()`, `parallelFlag`; `ownTask()` becomes `shownTask.value?.first == _ui.value.conversationId`)
- Modify: `ChatViewModel.kt:102-103` (delete the `parallelFlag` parameter), `:355` (delete the collect that applies state without distinguishing conversations), `:356` (remove the `session.parallel()` condition), `:427` (delete `canSwitch()` and the greying-out logic in its callers; simplify the callers as "can always switch")
- Modify: `ChatConversationOps.kt` (`switchTo` deletes the serial fallback; `openConversation` directly does `return switchTo(id)` and the serial code after it is deleted, keeping `deskParent` and `clearUnnumberedMainChoice` at the start; `newConversation` keeps only the parallel branch; `:323` always `store.newConversation()`)
- Modify: `ChatSendOps.kt:307-…` (delete the whole "wait for the previous task to finish" section, and `pendingStart` if that makes it unused), `:428` (`act` keeps only the scoped path; delete the `serial` parameter and change all call sites)
- Modify: `ChatLiveFollow.kt:240` (always `unpark(id)`)
- Modify: `MikaApp.kt:581` (delete `parallelFlag = …`)
- Modify: delete `chat_wait_previous_task` in `res/values*/` (if nothing else references it)
- Modify: `DrawerBusyHint.kt`, added by PR #928, is not on main and is not involved; in the sidebar/top bar, `enabled` that depends on `canSwitch()` becomes always true or the parameter is deleted (`grep -rn "canSwitch" app/src/main`)
- Test: `ChatViewModelTest.kt`, `DeskChatOpsTest.kt`

**Interfaces:**
- Consumes: none (UI only)
- Produces: the `ChatViewModel` constructor loses `parallelFlag`; `act(scoped: (String) -> Unit)`.

- [ ] **Step 1:** Change the tests: delete cases that only test serial behavior (those with `parallelFlag = { false }` in the constructor, and those asserting "cannot switch/create while busy"); cases that had `parallelFlag = { true }` stay with that parameter removed. Add `switchingWhileAnotherConversationRunsKeepsItsTask` (do not add it if an equivalent parallel case already exists).
- [ ] **Step 2:** `./gradlew :app:testDebugUnitTest --tests '*ChatViewModelTest' --tests '*DeskChatOpsTest'`; expect a compile failure.
- [ ] **Step 3:** Delete the serial branches according to Files.
- [ ] **Step 4:** The same command PASSes; the full `./gradlew :app:testDebugUnitTest` PASSes.
- [ ] **Step 5:** Commit: `feat(chat): 任务进行中侧栏、新建按钮灰着点不动 → 聊天页只留按对话跟进任务的路径，切换、查看、新建随时可用 (#839)`

### Task 6: Settings and switches

**Files:**
- Modify: `core/src/main/kotlin/com/wangzan101/mika/core/agent/SpeedFlags.kt:10,19,51` (delete `parallelTasks`; the key in old storage is ignored when parsing)
- Modify: `app/src/main/java/com/wangzan101/mika/settings/ui/DeveloperOptionsScreen.kt:38` (delete the switch row); delete the strings `dev_parallel`, `dev_parallel_sub`
- Modify: `app/src/main/java/com/wangzan101/mika/settings/ui/SettingsScreen.kt:193,257-262` (`parallel` is always `ParallelSetting(parallelMax, detect(sdk, lowRam, parallelMax))`; delete the second-display check related to `runtimeLimit`)
- Modify: `parallel: ParallelSetting?` in `DuringWorkScreen.kt` becomes non-null (if this is its only caller)
- Modify: `settings_parallel` and `settings_parallel_sub` in `res/values*/strings_settings.xml` change to the text in Global Constraints; `parallel_needs_14` and `parallel_low_ram` in `strings_task.xml` change to talk about "operating the phone at the same time" (Chinese: "同时操作手机需要安卓 14 或更新的系统" (operating the phone for several tasks at once needs Android 14 or later), "这台手机内存较小，一次只操作一个 App" (this phone has little memory, so it operates one app at a time))
- Modify: the KDoc at `FeatureFlags.kt:60` changes to the seat meaning
- Test: `DeveloperSwitchesTest.kt`, the parsing test for `SpeedFlags` in core (if there is one)

- [ ] **Step 1:** Change the tests: remove `parallel-tasks` from `DeveloperSwitchesTest`; add `legacyParallelTasksKeyIsIgnored` in core (old JSON containing `"parallelTasks":true` can be parsed, with the other fields as before).
- [ ] **Step 2:** `./gradlew :core:test :app:testDebugUnitTest --tests '*DeveloperSwitchesTest'`; expect a failure.
- [ ] **Step 3:** Change according to Files. `grep -rn "parallelTasks" app core` should return nothing.
- [ ] **Step 4:** `./gradlew :core:test :app:testDebugUnitTest :app:lintDebug` passes.
- [ ] **Step 5:** Commit: `feat(settings): 「同时进行的任务」只在开发者开关里 → 改为所有版本都有的「同时操作手机的任务」，删除 parallelTasks 开关 (#839)`

### Task 7: Real-device regression and PR

Test phone: Android 14 (kept on with `svc power stayon true`, no screen lock, no PIN entry). After installing the debug build, go through the list below item by item and write the results into the PR description.

- [ ] Full single-task flow: send a message, the model asks a question and it is answered, confirm, take over, cancel, result notification, picture-in-picture: the same as before the change.
- [ ] Conversation A is operating an app; switch to conversation B and send a chat-only message → both proceed at the same time; switching back to A shows its progress.
- [ ] While a task is in progress, tap another conversation in the sidebar, New chat, new project, and new in the top bar → all of them open.
- [ ] Set seats to 1 in settings: while A is operating an app, have B open an app too → B shows "Waiting for 'A's title' to finish with the phone"; tapping this line jumps to A; after A finishes, B continues automatically.
- [ ] Stop B while it waits for a seat → B stops immediately, A is unaffected.
- [ ] Relocking the lock screen (needs the user present to authorize the unlock; we do not enter the PIN): if this cannot be arranged, state in the PR that it is unverified, and rely on the `phoneUsersIgnoreChatOnlyRuns` unit test for coverage.
- [ ] `./gradlew :app:testDebugUnitTest :core:test :app:lintDebug` all green; push `feat/phone-seats`, open a PR, and state in the body: #928 is closed without merging, the behavior change for release users, and that it was not verified on real devices below Android 14.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
