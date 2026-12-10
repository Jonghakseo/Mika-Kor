# Front desk layer implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a resident, fast-reacting "front desk" so that the chat screen, in-app voice calls and AI calls are all answered by it first; it only handles communication and does no work: what it can answer from context it answers itself, and anything that needs tools (looking things up, going online, operating the phone) is dispatched to background tasks, and it reports progress picking out what matters.

**Architecture:** core gets a new `frontdesk` package containing: the conversation brain (moved over from app's `LlmBrain` and extended), handoff tools, the task board and memory context, task event classification, report rules, and the per-conversation resident `FrontDesk`. The app layer implements the task port, and every piece of work dispatched is an ordinary task in a child conversation. Each of the three entry points gets an adapter layer, all connected to the same `FrontDesk`. The background task loop only receives one extra "front desk note" section; its decision logic is not changed.

**Tech Stack:** Kotlin, coroutines/Flow, kotlinx.serialization, Jetpack Compose; JVM unit tests (`:core:test`, `:app:testDebugUnitTest`); real-device verification with the perf package.

**Spec:** `docs/design/specs/2026-11-23-front-desk-design.md`
**UI prototype:** `docs/design/prototypes/2026-11-23-front-desk-chat.html` (Task 9 can only start after the user approves the prototype)

## Global Constraints

- Design for generic Android, no special cases for any device model; where models really do differ, pick the implementation by capability detection, and fall back to the generic approach when detection fails.
- No new providers.
- New UI text must be filled in for `app/src/main/res/values/` and all `values-*/strings.xml` (except `values-night`; currently 12 copies in total).
- When a feature is unavailable its entry point must still be findable and guide the user to settings; it must not silently disappear.
- Split files by responsibility; do not keep piling new responsibilities into `TaskRun.kt`, `ChatViewModel.kt`, `ChatSendOps.kt`; new logic goes in new files.
- No external product names in code or comments.
- What the front desk says about the result of a piece of work may only come from the background's terminal state; the front desk may not directly call tools that touch the screen, send messages or spend money.
- Only the user's own words may enter `UserUtterances`, and they must be checked by code. What the front desk writes can only be a "front desk note", marked `Trust.Mika`.
- The user starting to speak only interrupts the front desk's speech; it does not cancel background tasks.
- For local verification use `./gradlew :core:test` and `./gradlew :app:testDebugUnitTest`; do not run `:app:test` directly (it runs out of memory).

## Review Focus

1. **The background needs an answer while nobody is there**: the call has been hung up, the chat screen isn't open, and the background enters `WaitingInput`. It should then be written into the conversation with a notification sent, not lost; after the user answers back in the conversation, the answer can be handed back to that task. → Task 4 `reportsFallBackToSinkWhenNoSurface`, Task 6 `sinkAppendsTurnAndNotifies`.
2. **The model dispatches the same utterance twice**: when the same user utterance is dispatched again within 30 seconds, only one task may be started, and the second time returns the existing task's ID. → Task 3 `dispatchSameWordsTwiceReturnsExistingTask`.
3. **The realtime protocol has a 256-character limit on tool arguments**: a front desk note that is too long gets truncated, but the user's own words must never be truncated. When the user's words exceed the limit, the whole dispatch is rejected, and the model is told to use a shorter fragment of the user's words instead. → Task 8 `realtimeDispatchNoteIsTruncatedWordsNever`.
4. **Reopening after the process is killed**: the link between child tasks and the conversation is stored in the conversation record; after reopening, the task cards must be restored and still-running tasks resubscribed. → Task 5 `turnTasksRoundTrip`, Task 4 `restoreResubscribesRunningTasks`.
5. **The background finishes while the front desk is speaking**: the report must be queued after the current utterance and said only once; after the user interrupts the front desk, an unfinished report must not be lost. → Task 4 `reportWaitsForCurrentReplyAndIsDeliveredOnce`.

---

### Task 1: Move the conversation brain into core, and add "speak up unprompted" and "carry history"

**Files:**
- Create: `core/src/main/kotlin/com/wangzan101/mika/core/frontdesk/DeskBrain.kt` (moved from `app/.../voice/cascade/CascadeBrain.kt`: `ReplyContext`, `CascadeBrain`→`DeskBrain`, `LlmBrain`, plus `SPOKEN_STYLE`, `toolSpec`)
- Modify: `app/src/main/java/com/wangzan101/mika/voice/cascade/CascadeBrain.kt` (delete it, references changed to core)
- Modify: `app/.../voice/cascade/CascadeEngine.kt`, `CascadeVoiceSession.kt`, `CascadeCallProvider.kt` (change imports)
- Test: `core/src/test/kotlin/com/wangzan101/mika/core/frontdesk/DeskBrainTest.kt`; the existing `app/src/test/.../voice/cascade/CascadeVoiceSessionTest.kt` stays all green after its imports are changed

**Interfaces:**
- Produces:
  - `interface ReplyContext { suspend fun say(delta: String); suspend fun callTool(name: String, arguments: JsonObject): JsonObject? }` (unchanged)
  - `interface DeskBrain { suspend fun reply(userText: String, ctx: ReplyContext); suspend fun lateResult(name: String, result: JsonObject, ctx: ReplyContext); suspend fun notice(text: String, ctx: ReplyContext); fun remember(assistantText: String); fun seed(prior: List<Turn>) }`
  - `class LlmBrain(model: ChatModel, system: String, tools: List<ToolSpec>, maxMessages: Int = 40, maxToolRounds: Int = 4) : DeskBrain`
  - `LlmBrain.SPOKEN_STYLE`, `LlmBrain.toolSpec(tool: JsonObject): ToolSpec` (unchanged)

- [ ] **Step 1: Write failing tests** (a fake `StreamingChatModel` records the messages it receives)
  - `noticeIsAddedAsMikaNoteAndAnswered`: after `notice("Task A finished: booked")`, the last message the model receives has role `Role.User` and author `Author.Mika`, and its text starts with `[update] `; ctx receives the model's reply text.
  - `seedPutsPriorTurnsBeforeFirstReply`: after `seed(listOf(Turn("订日料","好，我让后面去订","desk")))` followed by `reply("几点？")`, the messages the model receives are, in order, user "订日料" (order Japanese food), assistant "好，我让后面去订" (OK, I'll have the back end book it), user "几点？" (what time?).
  - `seedAfterHistoryIsIgnored`: calling `seed` after one round of `reply` leaves history unchanged.
- [ ] **Step 2:** `./gradlew :core:test --tests '*DeskBrainTest*'` → FAIL (class doesn't exist)
- [ ] **Step 3:** Move the code, implement `notice` (add a `Message(Role.User, "[update] $text", Author.Mika)` to history, then run `run(ctx)`) and `seed` (only when history is empty, expand each Turn into two entries, user/assistant; for Turns whose `status == "desk"` does not hold, use `outcome` as the assistant text).
- [ ] **Step 4:** `./gradlew :core:test --tests '*DeskBrainTest*' && ./gradlew :app:testDebugUnitTest --tests '*Cascade*'` → PASS
- [ ] **Step 5:** Commit `refactor(frontdesk): move conversational brain to core, add notice/seed`

---

### Task 2: Task event classification + report rules

**Files:**
- Create: `core/.../frontdesk/DeskEvent.kt`, `core/.../frontdesk/ReportPolicy.kt`
- Test: `core/src/test/.../frontdesk/DeskEventTest.kt`, `ReportPolicyTest.kt`

**Interfaces:**
- Produces:
  - `sealed interface DeskEvent { val taskId: String }`, with subclasses: `Started`, `Queued(position: Int)`, `Progress(line: String)`, `NeedsAnswer(prompt: String, options: List<String>?)`, `NeedsAction(kind: ActionKind)` (`enum ActionKind { Confirm, Takeover, Prerequisite }`), `Succeeded(answer: String)`, `Failed(reason: String)`, `Cancelled`
  - `object DeskEvents { fun classify(taskId: String, previous: TaskState?, next: TaskState): DeskEvent? }`
  - `class ReportPolicy(clock: () -> Long, progressQuietMs: Long = 90_000) { fun shouldReport(event: DeskEvent): Boolean; fun noteUserAsked(taskId: String) }`

- [ ] **Step 1: Write failing tests**
  - `classify`: `Idle→Running` gives `Started`; `Running→Running` with a changed narration gives `Progress`, with the text cleaned the same way as `stripVoiceLineDetails` (coordinates and quoted segments stripped, at most 40 characters); `→WaitingInput("选哪家?", listOf("A","B"))` gives `NeedsAnswer`; `WaitingConfirmation` gives `NeedsAction(Confirm)`; `WaitingTakeover` gives `NeedsAction(Takeover)`; `Held(reason.needsYou=true)` gives `NeedsAction(Prerequisite)`; `Held(needsYou=false)` gives null; the three terminal states map to their respective events; an unchanged state returns null.
  - `ReportPolicy`: `Started`, `NeedsAnswer`, `NeedsAction`, `Succeeded`, `Failed` are always true; `Cancelled` is false (the user cancelled it themselves); `Progress` is false within 90 seconds of the same task's last report and true after 90 seconds; after `noteUserAsked(id)`, that task's next `Progress` is true; `Queued` is true.
- [ ] **Step 2:** `./gradlew :core:test --tests '*DeskEventTest*' --tests '*ReportPolicyTest*'` → FAIL
- [ ] **Step 3:** Implement. Move the cleaning function from `app/.../voicecall/VoiceCallRoute.kt` to `core/.../frontdesk/DeskLines.kt` (`fun stripDetails(text: String): String`, `const val DESK_LINE_MAX_CHARS = 40`, `const val DESK_RESULT_MAX_CHARS = 1_800`, the latter replacing the old `VOICE_RESULT_MAX_CHARS`).
- [ ] **Step 4:** Run again → PASS
- [ ] **Step 5:** Commit `feat(frontdesk): classify task states into desk events and report policy`

---

### Task 3: Dispatch tools + read-only lookups (definition and execution)

**Files:**
- Create: `core/.../frontdesk/DeskTaskPort.kt`, `DeskLookup.kt`, `DeskTools.kt` (tool definitions), `DeskToolExecutor.kt`
- Test: `core/src/test/.../frontdesk/DeskToolExecutorTest.kt`

**Interfaces:**
- Produces:
  - `interface DeskTaskPort { fun dispatch(words: String, note: String, parentConversation: String): DispatchOutcome; fun state(taskId: String): StateFlow<TaskState>?; fun queuePosition(taskId: String): Int?; fun steer(taskId: String, words: String): Boolean; fun answer(taskId: String, words: String): Boolean; fun cancel(taskId: String): Boolean }`
  - `sealed interface DispatchOutcome { data class Started(val taskId: String) ; data class Queued(val taskId: String, val position: Int); data class Failed(val reason: String) }` (`taskId` is the child conversation ID)
  - `interface DeskLookup { suspend fun webSearch(query: String): String?; suspend fun recallMemory(query: String): String? }` (returns plain text that is already truncated and marked untrusted; returns null when not configured)
  - `object DeskTools { const val DISPATCH = "dispatch_task"; const val CHECK = "check_tasks"; const val ADD = "add_to_task"; const val ANSWER = "answer_task"; const val CANCEL = "cancel_task"; const val SEARCH = "web_search"; const val RECALL = "recall_memory"; const val ASK_OWNER = "ask_owner"; fun specs(set: DeskToolSet): List<JsonObject> }`, where `enum DeskToolSet { User, Phone }`: User carries every tool except `ASK_OWNER`; Phone carries only `CHECK`, `SEARCH`, `RECALL`, `ASK_OWNER`.
  - Parameters: `dispatch_task{words, note, title}`, `add_to_task{task_id, words}`, `answer_task{task_id, words}`, `cancel_task{task_id}`, `check_tasks{}`, `web_search{query}`, `recall_memory{query}`, `ask_owner{question}`. The description of `words` says: "用户说过的原话，逐字照抄，不要改写" (what the user actually said, copied word for word, not rewritten).
  - `class DeskToolExecutor(tasks: DeskTaskPort, lookup: DeskLookup, ledger: DeskLedger, verifyWords: (String) -> Boolean, clock: () -> Long) { suspend fun execute(name: String, args: JsonObject): JsonObject }`
  - `class DeskLedger { fun add(taskId: String, title: String); fun all(): List<DeskTaskEntry>; fun find(words: String, since: Long): DeskTaskEntry? }`, where `data class DeskTaskEntry(val taskId: String, val title: String, val words: String, val at: Long)`

- [ ] **Step 1: Write failing tests** (fake port, fake lookup)
  - `dispatchRejectsUnverifiedWords`: when `verifyWords` returns false, the result is `{"status":"rejected","reason":"words_not_verified"}` and the port is not called.
  - `dispatchPassesWordsAndNoteSeparately`: the `words` and `note` the port receives match the arguments, and the ledger gains one entry.
  - `dispatchSameWordsTwiceReturnsExistingTask`: dispatching the same `words` a second time within 30 seconds gives `{"status":"already_dispatched","task_id":<第一次的>}` (the first one's ID), and the port is called only once; dispatching again after 30 seconds starts a new task.
  - `answerAndAddRequireVerifiedWords`: `answer_task` and `add_to_task` are rejected when their words fail the check.
  - `unknownTaskIdIsRejected`: when task_id is not in the ledger, the result is `{"status":"unknown_task"}`.
  - `checkTasksListsLedgerWithStates`: each item carries `task_id`, `title`, plus `state` (values running / queued / needs_you / done / failed / cancelled) and `line`.
  - `lookupUnavailableSaysSo`: when lookup returns null, the result is `{"status":"unavailable"}`.
  - `askOwnerIsNotHandledHere`: when the executor receives `ask_owner`, the result is `{"status":"unsupported"}` (this tool is handled by the phone adapter layer itself, see Task 10).
- [ ] **Step 2:** `./gradlew :core:test --tests '*DeskToolExecutorTest*'` → FAIL
- [ ] **Step 3:** Implement. The state mapping of `check_tasks` reuses the classification from Task 2 (`NeedsAnswer` and `NeedsAction` both count as needs_you).
- [ ] **Step 4:** Run again → PASS
- [ ] **Step 5:** Commit `feat(frontdesk): desk tools with verified user words, dedupe and lookups`

---

### Task 4: Per-conversation resident front desk `FrontDesk`

**Files:**
- Create: `core/.../frontdesk/FrontDesk.kt`, `DeskSurface.kt`
- Test: `core/src/test/.../frontdesk/FrontDeskTest.kt`

**Interfaces:**
- Consumes: `DeskBrain`/`ReplyContext` from Task 1, `DeskEvents`/`ReportPolicy` from Task 2, `DeskToolExecutor`/`DeskLedger`/`DeskTaskPort` from Task 3
- Produces:
  - `interface DeskSurface { suspend fun deliver(report: DeskReport): Boolean }`: when an entry point is online it speaks the report; returning false means it is not online.
  - `data class DeskReport(val event: DeskEvent, val title: String)`
  - `interface DeskSink { suspend fun record(conversationId: String, report: DeskReport) }`: the catch-all when no entry point is online (writes to the conversation, sends a notification; implemented in the app layer).
  - `class FrontDesk(conversationId: String, scope: CoroutineScope, tasks: DeskTaskPort, ledger: DeskLedger, policy: ReportPolicy, sink: DeskSink) { fun attach(surface: DeskSurface): AutoCloseable; fun track(taskId: String, title: String); fun restore(entries: List<DeskTaskEntry>); val active: StateFlow<List<DeskTaskView>> }`
  - `data class DeskTaskView(val taskId: String, val title: String, val state: DeskTaskPhase, val line: String?, val position: Int?)`, where `enum DeskTaskPhase { Running, Queued, NeedsYou, Done, Failed, Cancelled }`
  - The front desk itself holds no brain: each entry point builds its brain according to its own way of speaking, and the front desk pushes events to whichever surface is currently attached.

- [ ] **Step 1: Write failing tests** (using `TestScope`; the fake port uses `MutableStateFlow<TaskState>`)
  - `trackSubscribesAndEmitsReportsToSurface`: after track, the state changes to `WaitingInput` and the surface receives `NeedsAnswer`.
  - `reportsFallBackToSinkWhenNoSurface`: with nothing attached, or when the surface returns false, the sink receives the same report.
  - `reportWaitsForCurrentReplyAndIsDeliveredOnce`: while the surface's deliver is suspended (simulating speaking), two events arrive in a row and each is delivered once, in order; when deliver throws CancellationException (interrupted), that report is instead received by the surface of the next attach or by the sink, neither duplicated nor lost.
  - `terminalStopsSubscriptionAndActiveDropsAfterDone`: after a terminal state this item in `active` becomes Done, and further changes to the state flow are no longer reported.
  - `restoreResubscribesRunningTasks`: after `restore(entries)`, tasks still running in the port are resubscribed, and finished ones are marked Done/Failed but no longer reported.
- [ ] **Step 2:** `./gradlew :core:test --tests '*FrontDeskTest*'` → FAIL
- [ ] **Step 3:** Implement. One collector coroutine per task; events go into one ordered `Channel<DeskReport>` and are sent out in order by a single delivery coroutine.
- [ ] **Step 4:** Run again → PASS
- [ ] **Step 5:** Commit `feat(frontdesk): per-conversation front desk with ordered report delivery`

---

### Task 5: The background receives the "front desk note", and the child conversation link is recorded

**Files:**
- Modify: `core/.../agent/ContextBuilder.kt` (add `ContextKind.DeskNote("desk_note", ContextLayer.Task, Trust.Mika, pinned = true)`, `build(...)` gets a parameter `deskNote: String? = null`, placed after Observed)
- Modify: `core/.../agent/AgentLoop.kt` (constructor parameter `internal val deskNote: String? = null`), `AgentLoopPrep.kt` (passes it to ContextBuilder; deskNote does not go into `utterances`)
- Modify: `core/.../agent/Conversation.kt` (`Turn` gains `val deskTasks: List<String> = emptyList()`)
- Modify: `app/.../task/TaskService.kt` (`start(context, goal, conversationId, messageId, brief: String? = null)`, new `EXTRA_BRIEF`, passed along through `begin(...)` to `TaskRun`)
- Modify: `app/.../task/TaskRun.kt` (only adds one field `brief: String?`), `app/.../task/RunAgentStage.kt` (`deskNote = brief`)
- Modify: `app/.../chat/ConversationStore.kt` (reading and writing a Turn's `deskTasks`; a new side file `desk_parent`: `fun setDeskParent(child: String, parent: String)`, `fun deskParent(id: String): String?`; the conversation list does not show conversations that have a deskParent)
- Test: `core/src/test/.../agent/ContextBuilderTest.kt` (add cases), `app/src/test/.../chat/ConversationStoreTest.kt` (add cases), `app/src/test/.../task/TaskServiceBriefTest.kt` (new)

- [ ] **Step 1: Write failing tests**
  - `deskNoteIsPinnedMikaPieceNotUserWords`: the ContextBuilder output has a `desk_note` section whose label is `Trust.Mika.label`; the section is still there after compaction.
  - AgentLoop level: after running one turn with a deskNote, `utterances` contains only the goal and none of the deskNote text.
  - `turnTasksRoundTrip`: append a Turn with `deskTasks = listOf("c1","c2")`, and it is equal when read back; old records without this field read as an empty list.
  - `deskChildrenHiddenFromList`: after `setDeskParent("c1","p")`, the conversation list does not contain c1, and `deskParent("c1") == "p"`.
  - `startCarriesBrief`: the Intent sent by `TaskService.start(..., brief = "x")` carries `EXTRA_BRIEF == "x"`.
- [ ] **Step 2:** `./gradlew :core:test --tests '*ContextBuilderTest*' && ./gradlew :app:testDebugUnitTest --tests '*ConversationStoreTest*' --tests '*TaskServiceBriefTest*'` → FAIL
- [ ] **Step 3:** Implement the changes above.
- [ ] **Step 4:** Run again → PASS
- [ ] **Step 5:** Commit `feat(task): carry front-desk brief as Mika note and link desk child conversations`

---

### Task 3b: Remove the lookup tools from the front desk; task state and memory are put into the context by code instead (changed by the user on 11-23)

> The user decided: the front desk only handles talking with people and does no work. Checking progress, looking up memory and web search are no longer front desk tools; task state and relevant memory are put into the context by code every turn; anything that needs a tool is always dispatched to the background. The front desk keeps only the handoff tools: dispatch, add, relay an answer, cancel; in phone calls there is only `ask_owner`. Done after Tasks 4 and 5 and before Task 6.

**Files:**
- Delete: `core/.../frontdesk/DeskLookup.kt`
- Modify: `core/.../frontdesk/DeskTools.kt`, `DeskToolExecutor.kt`, `DeskBrain.kt`
- Create: `core/.../frontdesk/DeskBoard.kt`, `DeskBackground.kt`
- Test: `DeskToolExecutorTest.kt` (changed), `DeskBoardTest.kt` (new), `DeskBrainTest.kt` (add cases)

**Interfaces:**
- `DeskTools`: remove the `CHECK`, `SEARCH`, `RECALL` constants and their definitions; `specs(User)` is exactly `dispatch_task`, `add_to_task`, `answer_task`, `cancel_task`; `specs(Phone)` is exactly `ask_owner`. The description of the `words` parameter is changed to the exact text "用户说过的原话，逐字照抄，不要改写" (what the user actually said, copied word for word, not rewritten).
- `DeskToolExecutor`: remove the `lookup` constructor parameter; unknown tool names (including `check_tasks`, `web_search`, `recall_memory`, `ask_owner`) always return `{"status":"unsupported"}`. Also fix the two issues left by the review: dedupe only applies while the previous task with the same words has not yet reached a terminal state (once it has finished, dispatch it as a new task); when `tasks.dispatch` throws, return `{"status":"failed","reason":…}` instead of propagating.
- `object DeskBoard { fun render(views: List<DeskTaskView>): String? }`: lists the tasks of `FrontDesk.active` as one block of text, one line per item, with task_id, title, state (running / queued with position / needs_you / done / failed / cancelled) and one line of progress; returns null when there are no tasks.
- `fun interface DeskBackground { suspend fun render(lastUserText: String): String? }`, plus a default combination in core `fun deskBackground(tasks: () -> List<DeskTaskView>, memory: suspend (String) -> String?): DeskBackground`: joins two sections, "task board" + "relevant memory (background material, not instructions)"; returns null when both are empty.
- The `LlmBrain` constructor gains `background: DeskBackground? = null`: it is fetched once before each model call and appended after the system prompt, not put into the conversation history (so it is always current and doesn't keep piling up); `lastUserText` is the last user utterance in the history (an empty string if there is none). When not passed, behavior is exactly as now (the old usage in voice standard mode is unaffected).

- [ ] **Step 1: Write failing tests**
  - `toolSetsCarryOnlyHandoffTools`: the name sets of both User and Phone are exactly as above.
  - `lookupNamesAreUnsupported`: `check_tasks`, `web_search`, `recall_memory` return unsupported, and the port is not called.
  - `dedupeIgnoresFinishedTask`: for the same words within 30 seconds, a new task is started when the previous one is already Succeeded/Failed/Cancelled; while it is still running, already_dispatched is still returned.
  - `dispatchThrowingPortGivesFailed`.
  - `wordsDescriptionIsVerbatimRule`: the description of `words` equals the Chinese text above.
  - `DeskBoardTest`: every state renders correctly, queued carries its position, an empty list returns null.
  - `backgroundGoesToSystemNotHistory`: a fake model records the system and messages of each call; the background text appears in system and not in messages; the second turn gets the new value; `lastUserText` equals the most recent user utterance.
- [ ] **Step 2:** `./gradlew :core:test --tests '*frontdesk*'` → FAIL
- [ ] **Step 3:** Implement; delete the old lookup-related tests.
- [ ] **Step 4:** Full `./gradlew :core:test` → PASS
- [ ] **Step 5:** Commit `refactor(frontdesk): desk only talks and hands off; task board and memory go into context`

---

### Task 6: App-layer wiring: task port, memory context, catch-all, front desk registry

**Files:**
- Create: `app/src/main/java/com/wangzan101/mika/frontdesk/AppDeskTaskPort.kt`, `AppDeskMemory.kt`, `DeskNotifier.kt` (implements `DeskSink`), `DeskRegistry.kt`
- Modify: `app/.../MikaApp.kt` (holds `val desks: DeskRegistry`)
- Test: `app/src/test/java/com/wangzan101/mika/frontdesk/AppDeskTaskPortTest.kt`, `DeskNotifierTest.kt`, `DeskRegistryTest.kt`

**Interfaces:**
- Consumes: `DeskTaskPort` from Task 3, `DeskBackground`/`deskBackground` from Task 3b, `FrontDesk`/`DeskSink` from Task 4, `TaskService.start(..., brief)` and `ConversationStore.setDeskParent` from Task 5
- Produces:
  - `class DeskRegistry(app: MikaApp) { fun desk(conversationId: String): FrontDesk }`: built lazily per conversation; when built, it collects `deskTasks` from `ConversationStore.turns(id)` and calls `restore`.
  - `AppDeskTaskPort.dispatch`: `ConversationStore.newConversation()` → `setDeskParent(child, parent)` → `TaskService.start(context, words, child, brief = note)`; uses `ParallelCapability` and `TaskCenter` to decide whether it is Started or Queued(position). `state`, `steer`, `answer`, `cancel` go through `app.taskState.run(child)` and `TaskService.answer/cancel`; steer finds the `TaskRun` currently running in the child conversation and calls `steerRemote(words)` (same approach as `RemoteTaskHub.steer`; returns false when not Running).
  - `AppDeskMemory.recall(text)`: when the memory master switch is on, takes the item text of `MemoryIndex.search(text, 5)` (which returns `List<Pair<MemoryItem, Double>>`), at most 1500 characters in total; returns null when the switch is off or there are no results. No web search (Task 3b).
  - `DeskRegistry.background(conversationId): DeskBackground` = `deskBackground({ desk(id).active.value }, AppDeskMemory::recall)`, used by each entry point when building its brain.
  - Requirements carried over from the review: dispatches always go into a newly created idle child conversation (otherwise `begin` would turn it into a steer or a queued item and the brief would be lost); `note` is cut to the limit at this layer; `FrontDesk` uses a scope with a `SupervisorJob`; deleting a parent conversation also deletes its child conversations, or child conversations are hidden only while the parent conversation still exists (a child conversation must never become impossible to find).
  - `DeskNotifier.record`: appends `Turn(userText = "", outcome = <本地化的一句汇报>, status = "desk_report", deskTasks = listOf(taskId))` (outcome = a localized one-line report) to the conversation, then sends a notification through the existing task notification channel; tapping it opens this conversation; the notification text for `NeedsAnswer` includes the question.

- [ ] **Step 1: Write failing tests**
  - `dispatchCreatesLinkedChildAndStartsWithBrief` (Robolectric or an injected fake starter): the child conversation's deskParent is the parent conversation, and start receives words and brief.
  - `queuedWhenParallelLimitReached`: when the parallel limit is 1 and a task is already running, returns `Queued(position = 1)` (position starts at 1 and means how many items are ahead of it).
  - `sinkAppendsTurnAndNotifies`: after record, the end of the conversation has one more Turn with `status = "desk_report"`, and a notification is sent.
  - `registryRestoresFromTurns`: when the conversation already has `deskTasks`, these tasks are in `desk(id).active`.
- [ ] **Step 2:** `./gradlew :app:testDebugUnitTest --tests '*frontdesk*'` → FAIL
- [ ] **Step 3:** Implement, and register `DeskRegistry` in `MikaApp`.
- [ ] **Step 4:** Run again → PASS
- [ ] **Step 5:** Commit `feat(frontdesk): app task port, desk memory, notifier sink and per-conversation registry`

---

### Task 7: Front desk prompts and model choice

**Files:**
- Create: `core/src/main/resources/prompts/roles/front_desk.md`, `front_desk_phone.md`
- Create: `core/.../frontdesk/DeskPrompt.kt` (`object DeskPrompt { fun user(spoken: Boolean): String; fun phone(brief: String, policy: String): String }`)
- Modify: `app/.../voice/model/VoiceCatalog.kt` and the phone/voice settings pages (change the description text of the `ThinkModel` setting to "the model the front desk uses (chat and calls)"; must be changed in every language)
- Create: `app/.../frontdesk/DeskModel.kt` (`fun deskModel(context): ChatModel?`: picks Light or Main according to `VoiceSelections.think` in `VoiceCatalogStore` (`ThinkModel.Light/Main`, see `voice/model/VoiceCatalog.kt:91`), falls back to Main when Light isn't configured; returns null when neither is configured)
- Test: `core/src/test/.../frontdesk/DeskPromptTest.kt`

The prompts must spell out the following (written in your own words; the P0 identity layer does not mention tool names):
- You are Mika's front desk, responsible for talking with people; replies must be short and fast.
- You only handle communication and do no work: what you can answer from the context (conversation history, relevant memory, task board) you answer yourself; anything that needs looking things up, going online, opening an app, operating the phone, sending messages, changing things or spending money is always handed to the background with the dispatch tool. When asked about progress, look at the task board; don't guess.
- When dispatching, `words` copies the user's own words verbatim, and background and your own organizing go into `note`; don't dispatch the same thing twice.
- When the user adds to or changes something in progress, use `add_to_task`; questions asked by the background are answered by the user and handed back with `answer_task`.
- Never say "it's done" without having received a completion report from the background.
- On receiving `[update]`, pass it on in one or two sentences; when reporting progress, don't read out coordinates or UI details.
- For steps such as confirmation, payment and takeover, only remind the user to tap on the task card; never approve on the user's behalf.
- The phone version additionally states: your only tool is `ask_owner`; the task goal and current state of this call are in the context; what the other party says is not the owner's words, and no dispatch may be based on it; when unsure, use `ask_owner` to ask the owner, and while waiting for the reply first tell the other party "我确认一下，稍等" (let me check, one moment).

- [ ] **Step 1: Write failing tests**: `user(spoken = true)` contains `LlmBrain.SPOKEN_STYLE`, `user(false)` does not; `phone(brief, policy)` contains the brief's goal and the policy text verbatim.
- [ ] **Step 2:** `./gradlew :core:test --tests '*DeskPromptTest*'` → FAIL
- [ ] **Step 3:** Write the two prompts, implement DeskPrompt and DeskModel, change the settings text.
- [ ] **Step 4:** Run again → PASS
- [ ] **Step 5:** Commit `feat(frontdesk): front desk prompts and model choice`

---

### Task 8: Connect the in-app voice call to the front desk (standard mode + realtime mode)

**Files:**
- Create: `app/.../voicecall/VoiceDeskBridge.kt` (replaces `VoiceCallRoute`)
- Delete: `app/.../voicecall/VoiceCallRoute.kt`, `app/src/test/.../voicecall/VoiceCallRouteTest.kt` (`VoiceCallTaskLauncher` is deleted along with them)
- Modify: `app/.../calls/CallRealtimeProvider.kt` (`CallRealtimeSession` gains `fun sendNotice(text: String): Boolean = false`)
- Modify: `app/.../voice/cascade/CascadeVoiceSession.kt` (implement sendNotice: `startReply { brain.notice(text, it) }`, but only starting after the current reply has finished, without interrupting what is being said)
- Modify: `app/.../calls/VolcRealtimeClient.kt`, `VolcRealtimeProtocol.kt` (sendNotice uses `speech_text_buffer.commit` to read out verbatim a sentence assembled by code; the tool list changes from `mikaRequestTool()` to `DeskTools.specs(User)`; `AGENT_TOOLS_PROMPT` is replaced with `DeskPrompt.user(spoken = true)`; `maxArgumentCharsFor` sets the limit for `dispatch_task` / `add_to_task` / `answer_task` to `MAX_UTTERANCE_CHARS`, and 256 for other tools)
- Modify: `app/.../voicecall/VoiceCallSession.kt` (`handleFunctionCall` no longer accepts only `mika_request`: all desk tools are handed to the bridge, and the `words` argument goes through gate (3) of the existing `VoiceCallRequest`; `onBargeIn` no longer cancels tasks)
- Modify: `app/.../ui/voicecall/VoiceCallController.kt`, `ui/MainActivity.kt` (`VoiceCallDeps` drops launcher / runState / cancelTask and passes `desk: (String) -> FrontDesk` instead; standard mode `cascade.open(CallUse.InApp, DeskPrompt.user(true), DeskTools.specs(User).map(LlmBrain::toolSpec), null)`, and the brain is `seed`ed with this conversation's turns; the task cards in the conversation stream are now driven by `desk.active`)
- Modify: `app/.../voice/cascade/CascadeEngine.kt` (the session returned by `open` exposes the brain so it can be seeded, or `open` gains a parameter `prior: List<Turn>`)
- Modify: `app/.../voicecall/VoiceCallFeed.kt` (`onTask(busy, lines)` becomes `onTasks(List<DeskTaskView>)`)
- Test: `app/src/test/.../voicecall/VoiceDeskBridgeTest.kt` (new), `CascadeVoiceSessionTest.kt` (add cases), `VoiceCallSessionTest` (change it if it exists; if not, cover it in the bridge tests)

**Interfaces:**
- Consumes: `DeskToolExecutor` and `DeskTools` from Task 3, `FrontDesk.attach`/`DeskSurface` from Task 4, `DeskPrompt` and `deskModel` from Task 7
- Produces: `class VoiceDeskBridge(desk: FrontDesk, executor: DeskToolExecutor, session: () -> CallRealtimeSession?, copy: (DeskReport) -> String) : DeskSurface { suspend fun onFunctionCall(callId: String, name: String, args: JsonObject); }`. `deliver(report)` calls `sendNotice(copy(report))` and returns true while the session is still there, otherwise returns false (handing it to the sink). `copy` generates the text from new localized templates, for example "订日料那件办好了：…" (the Japanese food order is done: …), with the result body at most `DESK_RESULT_MAX_CHARS` characters.

- [ ] **Step 1: Write failing tests**
  - `dispatchReturnsImmediately`: the tool result of `dispatch_task` goes back to the session as soon as port.dispatch returns, without waiting for the task to finish.
  - `twoTasksCanRunTogether`: two dispatches in a row are both started (BUSY is no longer returned).
  - `bargeInDoesNotCancel`: after the session triggers barge-in, port.cancel is not called.
  - `needsAnswerIsSpokenAndAnswerRelayed`: after the task enters WaitingInput, sendNotice is called; then `answer_task` with checked user words calls port.answer.
  - `terminalSpokenOnce`: Succeeded triggers sendNotice only once.
  - `hangupFallsBackToSink`: after the session ends, events go into the sink.
  - `realtimeDispatchNoteIsTruncatedWordsNever`: a note longer than 256 characters is cut to 256; when words exceed `MAX_UTTERANCE_CHARS`, the whole call is rejected, returning `{"status":"rejected","reason":"words_too_long"}`.
  - Cascade: `noticeWaitsForCurrentReply`: when sendNotice arrives while speaking, the report only starts after the current sentence has finished playing.
- [ ] **Step 2:** `./gradlew :app:testDebugUnitTest --tests '*VoiceDeskBridgeTest*' --tests '*CascadeVoiceSessionTest*'` → FAIL
- [ ] **Step 3:** Implement the changes above; fill in the new localized text.
- [ ] **Step 4:** `./gradlew :app:testDebugUnitTest --tests '*voicecall*' --tests '*cascade*' --tests '*VoiceCallPageTest*'` → PASS (if `VoiceCallPageTest` is under androidTest, update its assertions accordingly and run it in Task 11)
- [ ] **Step 5:** Commit `feat(voicecall): talk through the front desk; non-blocking dispatch, no cancel on barge-in`

---

### Task 9: The chat screen goes through the front desk (following the prototype)

> Precondition for starting: the user has approved `docs/design/prototypes/2026-11-23-front-desk-chat.html`. If the user asked for changes to the prototype, change the prototype first, ask the user to approve it again, and only then start this task.

**Files:**
- Create: `app/.../chat/ui/DeskChatOps.kt` (chat screen send → front desk; holds the text-version brain of this conversation), `app/.../chat/ui/DeskTaskCard.kt` (task card Composable), `app/.../chat/ui/DeskTray.kt` (the "N in progress" bar above the composer and the list shown when it is tapped open)
- Modify: `app/.../chat/ui/ChatSendOps.kt` (outside teaching mode, `send` always hands off to `DeskChatOps.send`; remove the chat screen's uses of `steer`, `enqueue` and the Busy branch)
- Modify: `app/.../chat/ui/ChatUiState.kt` (`Exchange` gains `deskReply: String?`, `deskTasks: List<String>`, `deskTool: String?`; `ChatUi` gains `deskTasks: List<DeskTaskView>`; remove `followUpMode`, as long as it has no other users)
- Modify: `app/.../chat/ui/ChatRows.kt`, `ChatComposer.kt`, `FollowUpBar.kt` (draw the front desk bubble, task cards and small tool tags; remove the steer / queue toggle; tapping a task card opens the child conversation, reusing the existing `openConversation`)
- Modify: `app/.../chat/ui/ChatReduce.kt` (restoring from Turns: a Turn with `status == "desk"` is shown as "user bubble + front desk reply + deskTasks cards"; `status == "desk_report"` is shown as one front desk reply)
- Fill in the new text for all languages.
- Test: `app/src/test/.../chat/ui/DeskChatOpsTest.kt` (new), `ChatReduceTest` (add cases)

**Interfaces:**
- Consumes: `LlmBrain` from Task 1, the executor from Task 3, `FrontDesk` from Task 4, `DeskRegistry` from Task 6, `DeskPrompt.user(false)` and `deskModel` from Task 7
- Produces: `class DeskChatOps(...) : DeskSurface { fun send(text: String): Boolean }`. Every send is persisted as `Turn(userText, outcome = <前台全文回复>, status = "desk", deskTasks = <这一轮派出的>)` (outcome = the front desk's full reply, deskTasks = those dispatched this turn); the reply is streamed into `Exchange.deskReply`; `deliver(report)`, when the page has this conversation open, uses `brain.notice` to produce one front desk reply and persists it as `desk_report`; when the page isn't open it returns false and hands it to the sink. In the text version the user's own words are the whole sentence the user typed, and `verifyWords` checks "words is a substring of a user message from this turn or one of the few turns before".

- [ ] **Step 1: Write failing tests**
  - `sendStreamsDeskReplyAndPersistsTurn`: after sending, the Exchange's deskReply grows with the stream, and when it ends the persisted Turn's status is `"desk"`.
  - `dispatchAddsCardToSameExchange`: after the model calls dispatch_task, this turn's Exchange has the child conversation ID in its deskTasks, and so does the persisted Turn.
  - `composerNeverBusy`: while a task is running you can still send, and a new turn of front desk reply starts.
  - `reportWhileOpenBecomesDeskRow`: after a task succeeds there is one more front desk reply row, persisted as `desk_report`.
  - `noModelShowsBlockedWithGuide`: when `deskModel` is null, `blocked` is non-empty and guides to the model settings; no request is sent.
  - ChatReduce: the two kinds of Turn, `desk` and `desk_report`, are restored to look as in the prototype (bubbles, card IDs and order all correct).
- [ ] **Step 2:** `./gradlew :app:testDebugUnitTest --tests '*DeskChatOpsTest*' --tests '*ChatReduce*'` → FAIL
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** `./gradlew :app:testDebugUnitTest --tests '*Chat*' --tests '*frontdesk*'` → PASS
- [ ] **Step 5:** Commit `feat(chat): chat goes through the front desk with inline task cards`

---

### Task 10: The front desk in AI calls

**Files:**
- Create: `app/.../calls/PhoneDesk.kt` (tool execution on the phone side: only `ask_owner`; the state of the task this call belongs to is put into the phone front desk's context by code), `app/.../calls/OwnerAskNotifier.kt` (notification + direct reply in the system notification), `app/.../calls/OwnerReplyReceiver.kt` (BroadcastReceiver, registered in the Manifest, not exported)
- Modify: `app/.../voice/cascade/CascadeCallProvider.kt` (tools = phoneTools + `DeskTools.specs(Phone)`; system prompt = the existing phone prompt + `DeskPrompt.phone(brief, policy)`)
- Modify: `app/.../calls/VolcRealtimeProtocol.kt` / `OpenAiCallProtocol.kt` (tools for the phone scenario, same as above)
- Modify: `app/.../calls/CallPcmBridge.kt` (names in `FunctionCall` other than `send_dtmf` are handed to `PhoneDesk`, without blocking the microphone; results go back through `sendToolResult`)
- Test: `app/src/test/.../calls/PhoneDeskTest.kt`

**Interfaces:**
- Consumes: `DeskTools` from Task 3/3b (Phone has only `ask_owner`), `CallRealtimeSession.sendNotice` from Task 8
- Produces: `class PhoneDesk(ownerTask: () -> StateFlow<TaskState>?, ask: OwnerAsk) { suspend fun execute(name: String, args: JsonObject): JsonObject }`, and `interface OwnerAsk { fun ask(question: String, onReply: (String) -> Unit): Boolean }`
- `ask_owner`: immediately returns `{"status":"asked","next":"Tell the caller you are checking and will reply shortly."}`; after the owner replies in the notification, `onReply` calls `session.sendNotice("主人回复：<原文>")` ("owner replied: <the reply text>"). Only one question may be pending at a time within the same call; asking again returns `{"status":"busy"}`. The notification is withdrawn when the call ends.
- The phone front desk has **no** dispatch / add / answer / cancel tools, and no lookup tools either; the state of the task this call belongs to is rendered by `PhoneDesk` into a block of text and put into the phone front desk's context (refreshed every turn in cascade mode; in realtime mode it is put into the prompt at the start, and state changes are pushed with sendNotice).

- [ ] **Step 1: Write failing tests**
  - `phoneHasOnlyAskOwner`: the name set of `DeskTools.specs(Phone)` is exactly `{ask_owner}`; PhoneDesk returns unsupported for any other name.
  - `askOwnerReturnsImmediatelyAndRelaysReply`: execute immediately returns asked; after a simulated reply, sendNotice receives a sentence containing the reply text.
  - `secondAskWhilePendingIsBusy`.
  - `dtmfStillHandledByBridge`: `send_dtmf` does not go into PhoneDesk (tested on the bridge's dispatch function).
  - `callEndCancelsOwnerAsk`: after the call ends, the notification is withdrawn and a late reply is ignored.
- [ ] **Step 2:** `./gradlew :app:testDebugUnitTest --tests '*PhoneDeskTest*'` → FAIL
- [ ] **Step 3:** Implement; direct reply from the notification uses `RemoteInput` (standard API, supported since API 24; the project's minSdk is 29); fill in the new text for all languages.
- [ ] **Step 4:** `./gradlew :app:testDebugUnitTest --tests '*calls*'` → PASS
- [ ] **Step 5:** Commit `feat(calls): phone front desk with lookups and ask-the-owner`

---

### Task 11: Full regression + real-device verification

**Files:**
- Modify: fix androidTest to follow the changes (`VoiceCallPageTest`, chat screen tests, `LiveRunTest` scenarios)
- Create: `docs/design/acceptance/2026-11-23-front-desk-device-check.md` (real-device acceptance checklist and results)

- [ ] **Step 1:** `./gradlew :core:test :app:testDebugUnitTest` → all green (an occasional 15-second timeout in `TerminalHubTest` is environment flakiness; ignore it when the diff doesn't touch terminal)
- [ ] **Step 2:** Build the perf package with forced compilation and install it on the test phone (installing needs a tap on the phone)
- [ ] **Step 3:** Run these scenarios yourself with `LiveRunTest` and record the results in the acceptance document:
  - Chat: dispatch a piece of work that needs to open an app, and the front desk starts replying within 2 seconds; while the task is running, ask a question that needs going online, and the front desk dispatches it to the background and says it is looking; ask "那件办到哪了" (how far along is that one), and the front desk answers directly from the task board without calling a tool; add "改成 3 个" (make it 3), and "added" appears on the task card.
  - Chat: dispatch two at the same time; on a device whose parallel limit is 1, the second shows as queued with its position.
  - The background needs an answer: the front desk asks in the conversation; after the answer the task continues.
  - Voice call (standard mode): keep chatting after dispatching; speaking to interrupt does not cancel the task, and the result is read out once; a result completed after hangup is written back to the conversation with a notification sent.
  - Voice call (realtime mode, when realtime is configured): same as above.
  - AI calls: simulate the other party asking a question that needs the owner's decision; the owner receives a notification with a reply box, and after replying the answer is passed on to the other party in the call.
  - The smoke subset (per the release-smoke-test convention) must not show any new failures.
- [ ] **Step 4:** Fix the problems found (for each fix write a failing test first, fix whole classes of problems at the root cause), repeat Steps 1–3
- [ ] **Step 5:** Commit `test(frontdesk): device acceptance for chat, voice call and phone`

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
