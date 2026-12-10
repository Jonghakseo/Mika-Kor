# In-app realtime voice call Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Full-duplex realtime voice conversation with the assistant inside the app + getting things done by voice (strict safety gate) + composer/capsule entry points, all done in one go.

**Architecture:** Reuse the existing engine (`VolcRealtimeClient` dual protocol, `CallPlaybackQueue` generations, `PcmRecorder` streaming, `PlaybackTickets`, `CallVoiceProfileStore`), add a `voicecall/` package (orchestration/safety gate/routing/transcript/foreground service/audio routing) and a full-screen Compose call page. From the reference implementation take only the design semantics, not the code.

**Tech Stack:** Kotlin, coroutines/Flow, Compose, AudioRecord/AudioTrack, the existing calls/voice foundation.

**Spec:** `docs/design/specs/2026-11-22-voice-call-design.md`

## Global Constraints

- Generic AOSP, no brand-specific special cases; no external project name may appear in code/comments/docs/commit messages.
- Every new user-visible string must be present in all 12 directories: values, values-zh, values-b+zh+Hant, values-ar/es/fa/in/ja/ko/pt/ru/tr. New file `strings_voicecall.xml`.
- Regression command: `./gradlew :core:test :app:testDebugUnitTest` (bare `:app:test` is forbidden, OOM). In Gradle output you must look for "BUILD SUCCESSFUL/FAILED"; do not trust `$?` after a pipe.
- Golden file regeneration must use both filters: `./gradlew :core:test --tests '*PromptSurface*' --tests '*PromptLayoutTest*' -PupdateSnapshots`.
- minSdk 29: `AudioRecord.isClientSilenced()` (API 29) can be used directly, no capability check needed; `setCommunicationDevice` needs an API 31 check.
- Zero engine rewrites: `VolcRealtimeProtocol` already has session.create/append/update(tools)/item.create/greeting/mute/close and all the event constants; `CallRealtimeSession` already has sendPcm16/sendGreeting/setMuted/sendToolResult/close. Only add what is missing.
- androidTest fake-engine pattern: a hand-written fake implementing the interface is passed in as a parameter (see VoiceHoldTest), not through DI; `ChineseUi()` rule.
- TaskState subscription: because tasks run in parallel, the state must be fetched per conversationId with `runState(id)`; collecting the global taskState directly is forbidden.

## Review Focus

1. A forged `function_call` (no transcript for the current turn / cross-turn replay / arguments that don't match the transcript) must always be refused execution, and an unconsumed transcript must not linger - Task 3 tests.
2. The assistant's own voice during playback, taken by the server VAD as a user transcript → the echo guard discards it and it does not trigger execution - Task 3/4 tests.
3. After barge-in, audio from an old generation never reaches the ear (after invalidate the writer checks `isCurrent`) - Task 4 tests.
4. On the limit/an incoming call/audio focus being taken/hangup, the FGS, audio focus, AudioTrack and WebSocket are all released (state machine wrap-up is idempotent, external cancellation is not rethrown) - Task 4 tests.
5. Progress status lines are at most 12 lines and must not contain details such as coordinates/calendar event titles - Task 5 tests.

---

### Task 1: Parameterize PcmRecorder (inputSource / chunkMs / silence reading)

**Files:**
- Modify: `app/src/main/java/com/wangzan101/mika/voice/PcmRecorder.kt`
- Test: `app/src/test/java/com/wangzan101/mika/voice/PcmRecorderTest.kt` (add cases if it already exists)

**Interfaces:**
- Produces: `class PcmRecorder(maxMs: Int = 60_000, streaming: Boolean = false, unbounded: Boolean = false, inputSource: Int = MediaRecorder.AudioSource.MIC, chunkMs: Int = 50) : StreamingRecorder`, new `val silenced: StateFlow<Boolean>` (reads `AudioRecord.isClientSilenced()` on every chunk). Existing three-parameter callers behave unchanged (voice input is not affected).

- [ ] **Step 1: Write failing tests** - the inputSource/chunkMs defaults match current behavior (320 samples per chunk at 20ms, 800 samples at 50ms); silenced starts false. Run `./gradlew :app:testDebugUnitTest --tests '*PcmRecorder*' -q` to confirm red (the parameters don't exist).
- [ ] **Step 2: Implement** - add the two parameters to the constructor, compute the chunk length from chunkMs instead of `Wav.RATE / 20`; update `_silenced` after recording each chunk. The logic that falls back to MIC when VOICE_COMMUNICATION fails to initialize does not go here (it goes in the Task 4 orchestration layer).
- [ ] **Step 3: Run green** + full `./gradlew :app:testDebugUnitTest --tests '*Voice*' -q` to confirm zero regressions in the existing voice paths.
- [ ] **Step 4: Commit** `feat(voicecall): PcmRecorder 参数化采集源/块长/静音读数`

### Task 2: Complete the protocol - mika_request registration and agentTools config

**Files:**
- Modify: `app/src/main/java/com/wangzan101/mika/calls/VolcRealtimeProtocol.kt`
- Modify: `app/src/main/java/com/wangzan101/mika/calls/VolcRealtimeClient.kt`
- Test: `app/src/test/java/com/wangzan101/mika/calls/VolcRealtimeAgentToolsTest.kt`

**Interfaces:**
- Consumes: the existing `enablePhoneTools` (template for the session.update tools frame), `VolcRealtimeConfig`, `sendToolResult` (function result already exists, use it directly).
- Produces: `VolcRealtimeConfig` gains `agentTools: Boolean = false`; `VolcRealtimeProtocol.mikaRequestTool(): JsonObject` (tool definition: mika_request, parameter `utterance` string, required); after SESSION_CREATED, when agentTools=true, a session.update registering it is sent automatically. **The functionResult/synthesize/response.done in the spec are no longer added** (sendToolResult/sendGreeting/AssistantAudioEnded already cover them) - this is the narrowing ruling after the inventory.

- [ ] **Step 1: Write failing tests (MockWebServer fake realtime server)** - with agentTools=true, a session.update containing mika_request is received after connecting; with false it is not sent; the tool definition JSON has utterance as required. Run to confirm red.
- [ ] **Step 2: Implement** - follow the frame construction and send timing of enablePhoneTools; the description of mika_request says "hand this complete request from the user to the task system to execute" (in English, same style as the existing tool frames). Also: when agentTools=true, append a constraint section to the session instructions (the model calls only one mika_request per complete utterance and stays silent, and repeats the result only once) - the instructions resource goes into prompts, not hard-coded in code; a test pins that the instructions contain the constraint section.
- [ ] **Step 3: Run green** `./gradlew :app:testDebugUnitTest --tests '*VolcRealtime*' -q`.
- [ ] **Step 4: Commit** `feat(voicecall): 实时会话 mika_request 工具注册与配置开关`

### Task 3: VoiceCallRequest execution safety gate (pure logic)

**Files:**
- Create: `app/src/main/java/com/wangzan101/mika/voicecall/VoiceCallRequest.kt`
- Test: `app/src/test/java/com/wangzan101/mika/voicecall/VoiceCallRequestTest.kt`

**Interfaces:**
- Produces:
  - `class VoiceCallRequest(private val echoWindow: RingBuffer<String> /* 助手已说内容,容量 500 字 */)`
  - `fun onUserTranscript(text: String)`: records the current turn's final+complete user transcript (overwritten each turn, only the latest is kept)
  - `fun offer(callId: String, utterance: String): VoiceCallDecision`
  - `sealed interface VoiceCallDecision { data class Accept(val text: String) : VoiceCallDecision; data object Reject : VoiceCallDecision }`
- Rules (all testable): (1) no transcript for the current turn → Reject; (2) callId already seen (including replay on reconnect) → Reject; (3) after normalization (strip whitespace/punctuation/case), neither the utterance nor the current turn's transcript is a substring of the other → Reject, and the transcript is not consumed; (4) the utterance is a substring of the assistant content in the echo window or the other way round → Reject; (5) passes → Accept (the transcript), and the transcript is consumed once (offering again in the same turn → Reject).

- [ ] **Step 1: Write failing tests** - positive and negative cases for each of the 5 rules + cross-turn replay + a second offer in the same turn after consumption + the ring boundary of the 500-character echo window. Run to confirm red (class doesn't exist).
- [ ] **Step 2: Implement VoiceCallRequest.kt** - all written from scratch, the normalization function is file-level private.
- [ ] **Step 3: Run green** `./gradlew :app:testDebugUnitTest --tests '*VoiceCallRequest*' -q`.
- [ ] **Step 4: Commit** `feat(voicecall): 语音请求执行安全闸(防伪造/防重放/防回声)`

### Task 4: VoiceCallSession call orchestration (state machine core)

**Files:**
- Create: `app/src/main/java/com/wangzan101/mika/voicecall/VoiceCallSession.kt`
- Create: `app/src/main/java/com/wangzan101/mika/voicecall/VoiceCallAudio.kt` (AudioRecord/AudioTrack abstraction, easy to fake)
- Create: `app/src/main/java/com/wangzan101/mika/voicecall/VoiceCallTone.kt` (local two-tone cue synthesis, a pure function that outputs PCM)
- Test: `app/src/test/java/com/wangzan101/mika/voicecall/VoiceCallSessionTest.kt`, `VoiceCallToneTest.kt`

**Interfaces:**
- Consumes: Task 1 PcmRecorder, Task 2 agentTools, `CallRealtimeSession`, `CallPlaybackQueue`, Task 3 VoiceCallRequest.
- Produces:
  - `sealed interface VoiceCallState { data object Connecting; data object MicCheck; data class Active(val startedAt: Long); data class Ended(val reason: EndReason); data class Failed(val error: VoiceCallError, val attempt: Int) }`;`enum class EndReason { Hangup, Notification, IncomingCall, TimeLimit, Background }`;`enum class VoiceCallError { Auth, ConnectTimeout, Disconnected, RateLimited, Provider, MicSilent, AudioFocus, Playback, Busy }`
  - `class VoiceCallSession(...)`, `val state: StateFlow<VoiceCallState>`, `fun hangup()`, `fun retry()`, `val micLevel/speakerLevel: StateFlow<Float>`.
  - `VoiceCallAudio` interface: capture/playback/focus/mode all abstracted, with both a production implementation and a test fake.

- [ ] **Step 1: Write failing tests** - every state machine transition (Connecting→MicCheck→Active→Ended; attempt++ on every Failed path; external cancellation is not rethrown); the 3-second RESUMED timeout; the mic-open check (first chunk empty/silenced for 3s → MicSilent); fallback to MIC when VOICE_COMMUNICATION fails to initialize; the 10-minute limit; after barge-in the writer checks isCurrent and drops old chunks; idempotent wrap-up (hanging up twice in a row doesn't crash). Cue tone: 720/960Hz sine, 65ms each, with envelope, not counted in the level. Run to confirm red.
- [ ] **Step 2: Implement** - enum state machine (booleans forbidden); the echo guard uses the echoWindow from Task 3; the greeting goes through `sendGreeting` (cloud synthesis), once per session; the playback writer reuses CallPlaybackQueue (20s limit); errors are classified and mapped to VoiceCallError.
- [ ] **Step 3: Run green** `./gradlew :app:testDebugUnitTest --tests '*VoiceCall*' -q`.
- [ ] **Step 4: Commit** `feat(voicecall): 通话编排状态机与音频管线`

### Task 5: VoiceCallRoute task routing + VoiceCallTranscript transcript persistence

**Files:**
- Create: `app/src/main/java/com/wangzan101/mika/voicecall/VoiceCallRoute.kt`
- Create: `app/src/main/java/com/wangzan101/mika/voicecall/VoiceCallTranscript.kt`
- Test: `app/src/test/java/com/wangzan101/mika/voicecall/VoiceCallRouteTest.kt`, `VoiceCallTranscriptTest.kt`

**Interfaces:**
- Consumes: `VoiceCallDecision.Accept` from Task 3, `TaskState` (core), `sendToolResult`.
- Produces:
  - `fun interface VoiceCallTaskLauncher { fun launch(goal: String): String }` (returns conversationId; at assembly it is wired to the same task entry point of TaskService as ChatViewModel uses)
  - `class VoiceCallRoute(launcher, runState: (String) -> StateFlow<TaskState>?, sendResult: (String, String) -> Unit)`: `suspend fun execute(callId, text)` - one-shot destination (first come, first served), subscribes to runState per conversationId, an interruption cancels a task that was started but has not finished, the result goes back through sendResult.
  - `fun TaskState.toVoiceLine(): String?` - short status line (≤40 characters, stripped of details such as coordinates/calendar event titles); the status line buffer is capped at 12 lines.
  - `class VoiceCallTranscript`: `fun onUser(text)`/`fun onAssistant(text)`; `fun turns(): List<Turn>`; `data class Turn(val question: String, val answer: String, val at: Long)`; when the session ends, a finally block (NonCancellable) writes them back in a batch to the originating conversation.

- [ ] **Step 1: Write failing tests** - routing is first come, first served (two competing callIds, only one executes); the 12-line status cap and detail stripping; task Held/WaitingConfirmation → "go look on the task page"; interruption → cancel the unfinished task; Succeeded → result text goes back through sendResult; the transcript aggregates question/answer/time and is written back once (ending again does not write again). Run to confirm red.
- [ ] **Step 2: Implement** - all written from scratch; writing back to the conversation goes through the same storage entry point as chat.
- [ ] **Step 3: Run green** `./gradlew :app:testDebugUnitTest --tests '*VoiceCall*' -q`.
- [ ] **Step 4: Commit** `feat(voicecall): 语音任务路由与转写落地`

### Task 6: VoiceCallService (microphone foreground service) + VoiceCallAudioRoute (speakerphone)

**Files:**
- Create: `app/src/main/java/com/wangzan101/mika/voicecall/VoiceCallService.kt`
- Create: `app/src/main/java/com/wangzan101/mika/voicecall/VoiceCallAudioRoute.kt`
- Modify: `app/src/main/AndroidManifest.xml` (service declaration, foregroundServiceType="microphone")
- Test: `app/src/test/java/com/wangzan101/mika/voicecall/VoiceCallAudioRouteTest.kt`

**Interfaces:**
- Produces: `VoiceCallService` (CATEGORY_CALL ongoing notification + hang-up action; `select` races the call coroutine against hang-up from the notification); `enum class RouteDevice { Speaker, Earpiece, Wired, Bluetooth }`; `fun chooseRoute(available: List<RouteDevice>, sdkInt: Int, speakerRequested: Boolean): RouteDevice` (pure function: wired/Bluetooth take priority over the earpiece; with no private device it stays on the speaker); `class VoiceCallAudioRoute` (API 31+ setCommunicationDevice, below that speakerphone; AudioDeviceCallback for hot-plugging; restored on hangup).

- [ ] **Step 1: Write failing tests** - every combination for chooseRoute (speaker only/earpiece/wired/Bluetooth/all present × speakerphone requested or not × SDK 30/31). Run to confirm red.
- [ ] **Step 2: Implement** the two files + the Manifest.
- [ ] **Step 3: Run green** `./gradlew :app:testDebugUnitTest --tests '*VoiceCall*' -q`.
- [ ] **Step 4: Commit** `feat(voicecall): 麦克风前台服务与免提音频路由`

### Task 7: VoiceCallOverlay full-screen UI + entry points + strings

**Files:**
- Create: `app/src/main/java/com/wangzan101/mika/voicecall/ui/VoiceCallOverlay.kt`
- Modify: `app/src/main/java/com/wangzan101/mika/chat/ui/ChatScreen.kt` (phone-handset call button in the composer)
- Modify: `app/src/main/java/com/wangzan101/mika/capsule/CapsuleController.kt` + `CapsuleCardContent.kt` (menu item "Voice chat")
- Modify: `app/src/main/java/com/wangzan101/mika/ui/MainActivity.kt` (EXTRA_OPEN_VOICE_CALL opens it directly)
- Create: `app/src/main/res/values*/strings_voicecall.xml` (×12 directories)
- Test: `app/src/androidTest/java/com/wangzan101/mika/voicecall/ui/VoiceCallPageTest.kt`

**Interfaces:**
- Consumes: `VoiceCallState`/`micLevel/speakerLevel` from Task 4, the status line flow from Task 5, the speakerphone from Task 6.
- Produces: `@Composable fun VoiceCallOverlay(session: VoiceCallSession, route: VoiceCallRoute, audioRoute: VoiceCallAudioRoute, onCollapse: () -> Unit)` - full-screen Dialog (`usePlatformDefaultWidth=false`, `decorFitsSystemWindows=false`, tapping outside does not dismiss it), opaque and dark; a self-drawn breathing orb (follows the level, reuses the VoiceWave visual language but self-drawn with parameterized size, not copying the fixed 22dp version); status lines scroll, ≤12; mm:ss; red hang-up button; speakerphone; collapse; a text input field (typing and speaking take the same path, through the session's text channel); permission button flow (request/open settings/set up).

- [ ] **Step 1: androidTest smoke (fake runCall injected, a hand-written fake following VoiceHoldTest)** - the whole chain connect→listen→playback animation→interrupt→hang up→retry→limit; permission denied → Open settings button.
- [ ] **Step 2: Implement the UI + both entry points + EXTRA direct open**.
- [ ] **Step 3: Fill in strings ×12 directories (greeting localized)**.
- [ ] **Step 4: Run** `./gradlew :app:testDebugUnitTest -q` + `./gradlew :app:assembleDebugAndroidTest -q` (androidTest compiles; running on a real device is left to acceptance).
- [ ] **Step 5: Commit** `feat(voicecall): 全屏通话页与输入栏/胶囊入口`

### Task 8: Full regression + real-device acceptance checklist

- [ ] **Step 1:** `./gradlew :core:test :app:testDebugUnitTest --console=plain -q` all green (look for BUILD SUCCESSFUL); when only TerminalHubTest fails and the diff doesn't touch app/terminal, treat it as the known environment flakiness.
- [ ] **Step 2:** Golden file check: `./gradlew :core:test --tests '*PromptSurface*' --tests '*PromptLayoutTest*' -q` (zero diff if there are no prompt changes).
- [ ] **Step 3:** Write `docs/design/acceptance/2026-11-22-voice-call-device-matrix.md`: speaker/earpiece/Bluetooth × interruption/echo, isSilenced, hot-plugging, incoming calls, audio focus taken, lock screen, the full chain of getting things done by voice, the four anti-misexecution items (forgery/replay/echo/cross-turn) - one checkbox per item, checked off one by one during real-device verification.
- [ ] **Step 4: Commit** `test(voicecall): 全量回归与真机验收清单`

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
