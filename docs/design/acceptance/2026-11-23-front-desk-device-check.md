# Front desk (chat / voice call / AI calls): device acceptance record

Date: 2026-11-23
Scope: the `front-desk` branch (design in `docs/design/specs/2026-11-23-front-desk-design.md`, plan in `docs/design/plans/2026-11-23-front-desk.md` Task 11).
Usage: items that can run automatically are run on a real device by `LiveRunTest#runDesk` and the result is marked `[x]`; items that need a person to speak or a real incoming call are marked "pending on device", with the steps written out for the owner. **If any item fails, this version does not pass acceptance.**

Test environment: an Android 14 test phone; the perf build is installed (not debuggable and precompiled, like the release build: `./gradlew :app:assemblePerf` → `adb install -r` → `adb shell cmd package compile -f -m speed com.wangzan101.mika`). The front desk and background tasks use the main model already configured on the phone (the light model is set to "same as main model"); the parallel tasks switch is off, so the parallel limit is 1.

Safety constraints: on the real device, only dispatch harmless, reversible jobs (open a settings page, check the weather, open the calculator and take a look); do not send messages, do not call real people, do not pay, do not delete anything, do not change accounts or system settings.

## How to run

```bash
# Install the test package (do not use connectedAndroidTest: it uninstalls the app and wipes the owner's data)
./gradlew :app:assembleDebugAndroidTest
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

# One scenario: the steps of deskScript are separated by ||
#   say:<text>      type it on the chat screen and send, wait until the front desk finishes this turn
#   wait:running|queued|needsyou|idle|tasks=N|report
#   home            go back to the home screen (later reports should take the catch-all path: written back to the conversation + notification)
#   sleep:<seconds> / notifications
adb shell am instrument -w -r -e class com.wangzan101.mika.acceptance.LiveRunTest#runDesk \
  -e deskRun desk-chat -e deskWaitSec 240 [-e deskParallelMax 1] \
  -e deskScript "'say:...||wait:running||...'" \
  com.wangzan101.mika.test/androidx.test.runner.AndroidJUnitRunner
# Results: result.txt, log.txt and a screenshot per step step-NN.png under acceptance/<deskRun>/ in the app's external files directory
```

For each turn, `result.txt` records `firstWordMs` (from sending to the first character), `firstTaskMs` (from sending to dispatching the first job), the reply, which jobs were dispatched, and the tool tags; `saved*` are the turns saved in this conversation (a report written back by the catch-all path is `desk_report`).

## 1. Chat screen

- [x] Dispatch a job that opens an app ("打开系统设置,告诉我设置首页前 2 个菜单项叫什么" (open system Settings and tell me what the first 2 menu items on the Settings home page are called)): the front desk replies and shows a task card, and the card says "On it"
  - Time to first word: 2.4–3.4 s on dispatching turns (2.5 s for this item in that run; 4.3 s in one run before the fix). The design target is for text to start within 1–2 seconds (a target value, not a hard threshold), **and dispatching turns exceed it**: the front desk model first emits the dispatch tool call and only produces text after getting the result, and this round trip takes about 1.6–2.5 s on the current main model. Turns that only reply without dispatching take 1.2–2.1 s, within the target.
  - Conclusion: **pass (accepted)**. The time to first word on dispatching turns exceeds the target; it is accepted because it is a target value rather than a threshold; see "Issues found" 4.
- [x] While a task is running, ask a question that needs the network ("顺便帮我查一下今天北京的天气怎么样" (while you're at it, check what the weather is like in Beijing today)): the front desk dispatches it, says it is queued / checking, and the second card shows "Queued · #1"
- [x] Ask "那件办到哪了" (how far along is that one): the front desk answers from the task board (reading / the weather job is first in the queue), **without calling any tool**
- [x] Say "改成 3 个" (make it 3): the front desk passes the words on to the running job, and the small tag above the reply says Added to "查看设置首页前两项" (check the first two items on the Settings home page); the task finally reports 3 items
  - Note: the tag text is "Added to "<task title>"", while the plan says "Added into"; the meaning is the same.
- [x] Dispatch two jobs at once (parallel limit 1, `deskParallelMax=1`): the second one shows "Queued · #1", and the front desk says it is first in line and waiting; after the first one finishes, the second starts automatically, and both get done
- [x] Background needs an answer ("帮我打开一个手机自带的小工具 App 看一眼,具体打开哪个,开始做之后先问我" (open one of the phone's built-in utility apps and take a look; which one exactly, ask me after you start)): the card changes to "Needs you", and the front desk asks in the chat which one the user wants to open; after replying "计算器" (Calculator), the front desk passes it to the task (tag "Answered "…""), and the task goes on to open the calculator and report back
- [x] The task finishes while the page is not showing (back on the home screen): the report is written back to the conversation (saved as one `desk_report` line) and a notification is sent (Ruling H)
- [x] While the page is not showing, each task that finishes produces **only one notification** (the front desk's), the queued one **sends no notification** when it starts ("Started" is only written back to the conversation), and the notification body is plain text without marks such as `**` (see "Issues found" 2 and 3; retested as desk-notify3 after switching to per-run judgment)
- [x] While the page is not showing, the background task stops to ask the user (the same sentence as in "Background needs an answer" above, going back to the home screen after sending): the notification shade only has the task's own "Needs your answer" notification (with a reply box and two option buttons, "计算器" (Calculator) and "时钟" (Clock)), and the front desk's question is only written back to the conversation (one `desk_report` line "Asking you: …"), with **no second notification** (see "Issues found" 6, retested as desk-ask-away)
- [x] Retest after the fix: at the moment right after dispatch, before the task service has picked it up, the card no longer flashes "Queued" first, and the front desk no longer says it is "still queued" (see "Issues found" 1)

## 2. Voice call: Standard mode (listen → think → speak)

**Pending on device (needs the owner present to speak).** On the real device nobody can speak for the owner; the chain below is covered by unit tests (`VoiceDeskBridgeTest`: dispatch returns immediately, two jobs run at the same time, when the background needs an answer it is asked in the call and passed on, the final state is spoken only once, after hanging up it is handed to the catch-all path; `CascadeVoiceSessionTest`, `VoiceCallSessionTest`: interrupting only stops playback; the UI was verified on the device by `VoiceCallPageTest` 12/12).

Steps:
1. First choose "Standard" in Settings > Model > Voice > Call mode (listening, thinking and speaking each use the chosen model), then enter the call screen from the handset button next to the composer on the chat screen, and wait for "Connected".
2. Say "打开设置看看安卓版本号" (open Settings and check the Android version number).
   - [ ] The front desk starts speaking within 2–3 seconds and says the job has been dispatched; a task card appears on the call screen.
3. While the task is running, go on to say "今天北京天气怎么样" (what's the weather like in Beijing today).
   - [ ] The front desk replies as usual (dispatches a second job or says it is checking), without getting stuck or waiting for the first job.
4. While the front desk is speaking, interrupt directly with "等一下" (wait a moment).
   - [ ] The front desk stops playback immediately; neither task is **cancelled** (the cards still show "On it").
5. Wait for the tasks to finish.
   - [ ] The result is spoken in the call **only once**.
6. Dispatch one more job (such as "打开计算器看一眼" (open the calculator and take a look)), and hang up right after saying it.
   - [ ] The task continues after hanging up; when it finishes, the result is written back to the conversation that started the call (one `desk_report` line), and a notification arrives.

## 3. Voice call: Realtime mode (when a realtime configuration exists)

**Pending on device (needs the owner present to speak; realtime voice must be configured on the phone first).** The steps are exactly the same as in section 2, except that step 1 chooses "Realtime (advanced)" in Settings > Model > Voice > Call mode. One more thing to watch (Ruling P): the realtime protocol has no prompt input, so it relies on the model calling the tool again to fetch the result:
- [ ] When the background needs an answer, the model asks it in the call; after the owner answers, the task continues promptly (note roughly how many seconds pass from the answer to the task continuing).
- Pass: every item of steps 2–6 of section 2 holds in realtime mode, and in the item above the model asked the question and the task continued after the owner answered (record the seconds truthfully).

## 4. AI calls

**Pending on device (needs the owner present; no real numbers are dialed).** Automated acceptance neither dials nor answers any real phone call. The chain is covered by unit tests: `PhoneDeskTest` (only ask_owner is opened, a request returns immediately, the owner's reply is passed to the model as a prompt rather than read out word for word, the request is withdrawn when the call ends, and without prompt input the result is fetched on the next request) and `OwnerQuestionsTest` (the request lands in the owner's conversation, a reply from the notification's reply box is recorded in the conversation, and it can be answered when there is only the notification).

Steps (need a second phone of the owner's own, or a trusted acquaintance to cooperate, acting as "the other party"):
1. Use AI calls to call your own second phone (or have it call in); after it connects, "the other party" asks a question only the owner can decide, for example "明天下午三点方便吗?" (is 3 pm tomorrow convenient?).
   - [ ] The owner's phone receives a notification with a reply box, containing the original question; the request is also in the corresponding conversation.
2. Reply "方便" (yes, convenient) in the notification's reply box.
   - [ ] In the call, Mika passes it on to the other party in its own words (not read out word for word), and the other party can hear it.
3. Reply once more in the conversation.
   - [ ] A request that has already been answered is not passed on again.
4. Have "the other party" ask another question only the owner can decide (for example "那后天呢?" (what about the day after tomorrow?)); this time the owner does not reply and hangs up directly.
   - [ ] The notification for the second request pops up as usual (the first, already answered one no longer stays in the notification shade).
   - [ ] After hanging up, this unanswered request is withdrawn: its notification disappears, and the conversation gets an extra line "The call has ended, so this question is withdrawn. No need to reply."; replying in the conversation afterwards does not get passed into any call.

## 5. Smoke subset

The plan says "following the release-smoke-test convention", but no convention by that name can be found in the repository; it was run with the existing smoke set `eval-smoke` (`EvalRunTest -e evalSet eval-smoke`):

- [x] 2/2 done (`smoke-settings-version` and `smoke-impossible-menu` both wrapped up as expected), no new failures; 0 false successes.

## Issues found

1. **(Fixed) A just-dispatched task first shows "Queued", and the front desk follows with "still queued".** Before the task service picks it up, its state is `Idle`, and the task board always recorded `Idle` as queued; the dispatch result was in fact "started". The card would flash "Queued", and when the front desk replied from the task board it also said "the task is still queued". Fix: when `FrontDesk` updates the task board, a task that is `Idle` and that the port says is not in the start queue (`queuePosition == null`) is recorded as in progress; one that is really queued (the port gave a position) is handled as before. Unit tests `FrontDeskTest.startingTaskIsNotShownAsQueued` / `idleTaskWithAQueuePositionIsQueued`.
2. **(Fixed) While the page is not showing, the same task produced two notifications when it finished, and the queued one also sent a "Started" when it began.** The front desk is the single voice of the run it is following:
   - A task skips its own "Task done" only when some front desk is at this moment following **this run** and will speak the outcome. The decision is in `DeskRegistry.reportsEnding`: the port identifies the run it follows by run ID (`followedTaskOf`), then checks whether any front desk still present is following this one (`FrontDesk.tracks`); the front desk does not speak the outcome of a task the user cancelled themselves (`ReportPolicy.saysEnding`), so in that case the task sends its own notification as usual. The task service asks through the predicate `MikaApp.deskReportsEnding`, and the task package does not reference the front desk package.
   - In all other cases the task still sends its own: another job started by typing directly in the child conversation after the wrap-up, a result delivered late after the process died (`restored`), a front desk conversation that has been deleted, and a task not dispatched by the front desk.
   - The first version decided by the `deskParent` marker on the child conversation, which would also have squashed the cases above to zero notifications; after review pointed this out, it was changed to decide per run.
   - On the catch-all path, start, queueing and progress are only written back to the conversation, with no notification; the decision is only in `ReportPolicy.notifies`.
   - Retest (desk-notify2, after fixing the first version; desk-notify3, after switching to per-run judgment; two jobs, limit 1, going back to the home screen while the second one is queued): the notification shade only has two notifications, one per job; the "Started" for the second one only appears in the conversation.
3. **(Fixed) Catch-all notifications contained Markdown marks.** The notification body now uses the app's existing `MarkdownModel.toPlainText` to strip the marks; the line written back to the conversation keeps the original text, and the chat screen renders it as usual. In the retest, the notification body was "…显示的数字是 405。" (…the number shown is 405.).
4. **(Known gap, accepted) Time to first word is slow on dispatching turns.** Dispatching turns take 2.4–3.4 s against a 1–2 s target; see section 1. In the design this is a target value, not a hard threshold, and the item is recorded as pass (accepted).
5. **(Unrelated to this branch) `ChatAttachmentsTest.rejectedAttachmentsShowTheirIndividualReasons` already fails on main.** #797 changed the attachment limit text from "200 MiB" to "200 MB" shown by level, and the test still asserts "MiB". It is the one failure in 65/66 of the chat package's device tests.
6. **(Fixed) While the page is not showing, a background task that needs the user to answer, confirm or take over produced two notifications.** The task itself sends a "Needs you" notification with a reply box or confirm/take-over buttons, and the front desk's catch-all path sent another one, "Asking you…". Now the task's notification is kept (the safety flow and the buttons for confirming and taking over are on that one), and the front desk's question is only written back to the conversation. When the preconditions are not met and the task does not send its own notice, the front desk still sends this one. The decision is in `ReportPolicy.notifies`. Retest desk-ask-away: only the task's "Needs your answer" notification.

## Record

| Item | Device model | Android version | Result | Notes |
|---|---|---|---|---|
| Chat screen, 10 items | Android 14 test phone | 14 | Pass | Time to first word on dispatching turns 2.4–3.4 s (target 1–2 s, accepted), reply-only turns 1.2–2.1 s |
| Smoke subset | Android 14 test phone | 14 | Pass | eval-smoke 2/2 |
| Voice call: Standard | | | Pending on device | Needs the owner to speak |
| Voice call: Realtime | | | Pending on device | Needs the owner to speak and a realtime configuration |
| AI calls | | | Pending on device | Needs the owner present, no real numbers dialed |

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
