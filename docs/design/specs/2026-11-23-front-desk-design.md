# Front desk layer (Front Desk) design

Date: 2026-11-23 · Status: direction settled, full text awaiting the user's review

## 1. Why do this

Today, when Mika receives a message, it hands the whole thing to the background task loop (`AgentLoop` / `TaskRun`) and runs it until there is a result before delivering anything. That is enough for plain conversation, but it no longer holds up in the three places below:

- **In-app voice calls reply slowly, and you can't chat while a task is running.** After the voice model calls `mika_request`, VoiceCallRoute.execute (deleted) blocks until the task reaches a terminal state; only one request is accepted at a time; the task is cancelled as soon as the user starts speaking (`onBargeIn → cancelTask`); when the task needs the user to answer something, all it says is "go look at the task page". The "think" step of standard mode (listen → think → speak) uses the main model or the light model, and playback only starts after the whole reply has been synthesized, so one delay stacks on top of another.
- **When typing in chat, the user can only stare at the task's progress.** Every message goes straight into the task loop; there is no layer in between that first catches the user and then dispatches the work. Steer messages still queue, and the user has to switch by hand (`FollowUpMode`).
- **During AI calls, the model on the call can't get the background to do anything.** It only has the dial-pad key tool, task information is read-only, it can't go back and look something up during the call, and the user can't pass it a message midway.

What the user wants: a resident, quick-to-respond "front desk" whose only job is to talk with people; it dispatches work to the background and reports progress now and then.

## 2. Positioning (decided by the user)

- **The front desk is Mika's single entry point.** Chat, in-app voice calls and AI calls are all answered by the front desk first. All three are the same front desk; only the person it faces and the way it speaks differ.
- **The front desk only communicates with people and does no work itself (changed by the user on 11-23).** What it does is small talk, offering suggestions, responding, and relaying progress. What it needs to know (this conversation's history, relevant memories, the current state of each task) is put into the context by code on every turn; the front desk does not look these up itself. Anything that requires calling a tool, including web search, reading web pages and looking up information, as well as operating the phone (opening apps, tapping the screen, sending messages, changing things, spending money), is always dispatched to the background. The front desk only holds tools for "communicating with the user and handing over to the background": dispatch, add instructions, relay an answer, cancel, plus asking the user during a phone call.
- **Architecture option A:** a separate front desk layer, with the background keeping the existing task system. We did not choose "let AgentLoop double as the front desk", because it is too heavy to reply quickly; nor "the front desk as a resident main task with the background as subagents", because the main task would hold a task lifecycle and a virtual display, which conflicts with being "always online".

## 3. Goals / non-goals / anti-goals

**Goals**
1. For every message the user says, the front desk gives a first response quickly (text starts streaming, voice starts playing). The target is to start within 1–2 seconds for text and 2–3 seconds for voice (target values, not hard thresholds).
2. While the background is running, the user can keep chatting with the front desk, dispatch new work, add to or change the requirements, and also cancel. Speaking by itself no longer cancels a task.
3. One conversation can have several background tasks attached at the same time, subject to the existing parallel limit (`ParallelCapability`). Beyond the limit, tasks queue, and the front desk tells the user their place in the queue.
4. The front desk picks which key points of the background to report: started, stuck, needs you to answer or confirm, finished. Everything else stays in the task card.
5. When the background needs the user to answer (`WaitingInput`), the front desk asks the user in the conversation and passes the answer back. Confirmation and takeover (`WaitingConfirmation` / `WaitingTakeover`) still go through the existing cards and safety gates; the front desk only reminds and points the way, and never approves on the user's behalf.
6. Chat, voice calls and phone calls share this one front desk implementation; each only writes its own adapter layer.

**Non-goals (not in this round)**
- Proactive tasks, scheduled triggers, the WeChat channel, the remote MCP entry point (`startTrigger` / `startChannel` / `startMcp`). For now they still go straight into the background as before; whether they should go through the front desk will be decided later.
- Changes to the background task loop itself. Event outlets and interfaces are added only where needed; its decision logic is not changed.
- A redesign of the safety policy. The confirmation gate and the risk levels stay as they are.

**Anti-goals (technically workable, but building it this way counts as failure)**
- The front desk becomes slow: it carries so many tools or so much context that one reply takes five or six seconds.
- The front desk becomes chatty: it announces every progress step, interrupts the user, or reads out coordinates and UI details.
- The front desk pretends the work is done: the background has no terminal state yet, and the front desk already says "it's been sent / it's booked". Anything the front desk says about the result of the work may only come from the background's terminal state.
- The front desk bypasses the background and acts itself: the front desk can directly call tools that operate the screen, send messages or spend money.
- Ending up with three copies: chat, voice and phone calls each write their own "dispatch — wait — report" logic.

## 4. Structure

```
 User / other party
    │  text or voice
 ┌──▼───────────────────────────┐
 │ Entry adapter layer (Surface) │  chat screen · voice call (standard/realtime) · AI calls
 └──┬───────────────────────────┘
    │  user's words ↓   what the front desk says ↑
 ┌──▼───────────────────────────┐
 │ Front desk FrontDesk (core)   │  a lightweight conversation loop
 │  - history (this conversation)│
 │  - context: memory, task state (put in by code)│
 │  - dispatch tools: dispatch/check progress/add/ │
 │    cancel/relay answer        │
 │  - report policy: which background events to say │
 └──┬──────────────▲────────────┘
    │ dispatch/add/cancel │ background events (started/stuck/needs answer/terminal state)
 ┌──▼──────────────┴────────────┐
 │ Background: existing TaskService/TaskRun │  each dispatched job is one task
 └──────────────────────────────┘
```

### 4.1 Front desk loop

- It lives in core and is a new lightweight loop; it does not reuse `AgentLoop`. The lower-level parts are reused directly: model calls (`ModelCaller`), failover (`Failover`), context compaction, language detection (`ReplyLanguage`), and prompt layering.
- There are two kinds of input: a message from the user, or a background event. Both trigger one turn of front desk reply; a background event can be judged as "say nothing".
- Each turn calls tools at most a few times (there is a cap, similar to `LlmBrain.maxToolRounds`). Tool calls do not block on the background: the dispatch tool returns immediately after dispatching, without waiting for the task to finish.
- **Lifecycle (decided by the user)**: the front desk follows the conversation, not any single call. It resides in the app layer, one front desk per conversation. During a call, the front desk can see this conversation's earlier chat history (compacted). After hanging up, dispatched work keeps running; the later "needs you to answer" prompts and the final results are written back into this conversation by the front desk, and a notification is sent. The chat screen uses this same front desk.
- When the user speaks again while the front desk is in the middle of replying, the front desk's current turn is discarded (voice playback must also stop), but background tasks that have already been dispatched are not affected.

### 4.2 Front desk tools

**No query tools (changed by the user on 11-23)**: the front desk does not carry tools such as web search, memory lookup or progress lookup.
- Task state: on every turn, code puts the current state of each task in this conversation (ID, title, running / place in queue / needs you / ended, one-line progress) into the front desk's context, and the front desk speaks from that.
- Memory: every time the user says something, code searches for relevant memories based on that message and puts them into the context (marked as background material, not instructions).
- Anything that requires looking up information or going online is dispatched to the background.

The only **dispatch tools** left are for handing over to the user and the background:

| Tool | What it does | Maps to existing mechanism |
|---|---|---|
| Dispatch | Write a complete task goal, hand it to the background, return the task ID immediately | `TaskService.start(...)`, same as VoiceCallTaskLauncher (deleted) |
| Add instructions | Pass what the user just said to a running task | `SteerCoordinator.steer` |
| Cancel | Cancel a task | `TaskService.cancel(runKey)` |
| Relay answer | Hand the user's answer to a background question back | the existing `WaitingInput` answer entry point |

The goal must be written in full when dispatching (bringing along the context from the front desk conversation), because the background task cannot see the front desk's conversation.

**Who counts as the author of the goal (my decision)**: the background treats the task goal as the user's own words (`UserUtterances`); memory quote checks and `skill_save` both rely on it; the voice safety gate ③ also requires the request to be a substring of what the user said in the current turn's transcript. So the dispatch tool has to be split into two fields:
- `用户原话` (the user's own words): sentences the user actually said, possibly several, taken by code from the front desk conversation by ID; the model is not allowed to rewrite them. Only this part goes into `UserUtterances`, and only it has to pass gate ③.
- `前台补充` (front desk notes): background and organisation written by the front desk; when it goes into the task context it is clearly marked "the front desk's explanation, not the user's own words".

Relaying a `WaitingInput` answer follows the same rule: what is handed back must be the user's own words. This way the existing trust boundary is not loosened at all. `TaskService.start` and the task assembly interface need to change.

### 4.3 Background events → front desk

- The front desk subscribes to each task's own `TaskState` by task ID, just like the old VoiceCallRoute (deleted), and never subscribes to the global state stream.
- State changes are first sorted in code into a few kinds of events: **started, phase progress (throttled), stuck and needs you to handle it, needs you to answer, succeeded, failed, cancelled**, and then handed to the front desk.
- **The report policy is a code rule, not left to the model to decide on the fly.** Started, needs an answer, needs handling and terminal states are always reported; phase progress is not reported by default, only when the user asks or there has been no news for a long time. The front desk model is responsible for putting what has to be reported into plain human language.
- Progress text reuses cleanup of the `stripVoiceLineDetails` kind: coordinates are removed, and details inside quotes are not spoken.

### 4.4 Several tasks attached to one conversation

- Today `TaskCenter.byConversation` assumes one task per conversation by default. Each job the front desk dispatches has to be distinguishable from the front desk's own conversation while still attaching back to it. **How is left to the implementation**: each job can open its own child conversation attached to the front desk conversation (the old VoiceCallRoute created a new conversation), or TaskCenter can be extended to allow several tasks per conversation. Either way, the chat screen must be able to attach each task's card back to the front desk conversation.
- The parallel limit stays `ParallelCapability`; beyond it, tasks queue, and the front desk tells the user the queue information.

### 4.5 Entry adapters

- **Chat screen**: the bubbles in the conversation become the front desk's words, and background tasks appear interleaved in the conversation as task cards; tapping one opens the existing task details and progress. The manual "steer / queue" switch is removed and the front desk decides instead. **The UI must first be built as a local HTML prototype, and only implemented after the user confirms it.**
- **In-app voice call**: in standard mode, `LlmBrain` is replaced by the front desk; the old VoiceCallRoute's blocking dispatch is taken apart and replaced by the front desk's dispatch tools. **Realtime mode (third-party realtime voice model, decided by the user)**: the realtime model itself acts as the front desk, responsible for speaking and judging. All of the core front desk's dispatch tools are opened to it (dispatch, add instructions, cancel, relay); task progress is pushed to it as system messages, and relevant memories are put into its prompt at the start; the old `mika_request` and the "stay silent, only forward the user's own words" prompt (`AGENT_TOOLS_PROMPT`) are replaced by a front desk role prompt. Event classification and the report policy are still the same code in core; background events are pushed back to the realtime model as tool results or system messages, depending on what each protocol supports. The acceptance checklist for realtime mode is exactly the same as for standard mode. The user speaking only interrupts the front desk's speech; it does not cancel tasks.
- **Confirmation and takeover during a call (my decision)**: no confirmation card is added to the call screen in this round. The front desk says "this step needs you to tap something on the phone", the user switches to the task card to handle it, and the call is kept alive in the background by the existing foreground service (`VoiceCallService`). Acceptance must confirm that audio and the call do not drop after switching away; a confirmation card embedded in the call screen is left for later, and a prototype comes first when that time comes.
- **AI calls**: it faces a third party; the rules are in 5.1.

### 4.6 Model and speed

- The front desk uses the light model (`ModelRole.Light`) by default and falls back to the main model when none is configured. The user can change it in settings (my decision).
- On the voice path: the reply is generated as a stream, split into sentences, and each sentence is synthesized and played immediately one by one (the existing `SentenceSplitter`); providers that support streaming synthesis use streaming. Slow synthesis is handled by detecting each provider's capabilities and using the matching implementation; if nothing is detected, it falls back to whole-sentence synthesis.

### 4.7 Prompts

- Following the existing layering, add a front desk role layer (new, under `prompts/roles/`). Contents: Mika's identity; the front desk's scope of duties (only communicate, do no work: answer by itself what it can from the context, always dispatch anything that needs a tool, never speak for the background about results); how to write a complete goal when dispatching; how to pick the key points when reporting progress. For voice, `SPOKEN_STYLE` is layered on top.
- Once the front desk judges "answer it myself or dispatch it", the background task's `IntentGate` becomes redundant. It is left untouched in this round; whether to turn it off will be evaluated after the front desk is stable.

## 5. Scope (decided by the user: no phases, done in one go)

Chat screen, in-app voice calls and AI calls are done together in one plan. The chat screen UI is first built as a local HTML prototype and implemented after the user confirms it.

Acceptance:
- **Voice call**: after dispatching, the conversation can continue; two jobs can be attached at the same time; the user speaking does not cancel a task; when the background needs an answer, it is asked during the call; the task's terminal state is spoken, and only once.
- **Chat screen**: the front desk visibly starts replying within a second or two; background tasks appear as cards interleaved in the conversation; the manual steer / queue switch is removed and the front desk decides instead; results of tasks that finish after the call is hung up are written back into the conversation.
- **AI calls**: see 5.1.

Following project convention, run the unit tests locally first (`:core:test :app:testDebugUnitTest`), then install the perf build and verify on a real device (`LiveRunTest` run by ourselves).

### 5.1 The front desk in AI calls (my decision)

The other end of the line is a third party, and what they say is not the user's words, so:
- The phone front desk **cannot dispatch work that acts on the phone based on what the other party says**. It has only one tool: **ask the user**. The goal, rules and current state of the task this call belongs to are put into its context by code; it carries no memory search and no web search.
- **Ask the user**: the front desk writes the question into the conversation this call belongs to and sends a notification at the same time. The user answers in the conversation, the answer is pushed back into the call as a hint, and the front desk passes it on to the other party. Until the user answers, the front desk tells the other party "let me check, one moment", or wraps up according to `CallPolicy`.
- The existing dial-pad key tool, duration limit and farewell line stay as before.

## 6. Constraints

- Design for generic Android; no special cases for any device model (CLAUDE.md).
- No new providers.
- New UI text must be filled in for all UI languages.
- When a feature is unavailable, its entry point must still be findable and must guide the user to settings; it must not silently disappear (for example, when no light model is configured, fall back to the main model and show a notice).
- Split changes into files by responsibility; do not keep piling into already very large files such as `TaskRun` / `ChatViewModel`.

## 7. Options considered

| Option | Trade-offs | Conclusion |
|---|---|---|
| A Separate front desk layer, background keeps the existing tasks | One more new layer, and the chat screen has to change; but replies are fast, the background barely changes, and all three places share it | **Chosen (decided by the user)** |
| B Let AgentLoop double as the front desk | Context, memory and prompts are all ready-made; but it is too heavy, with preparation, intent check and review all on the path, so replies are slow, and the two roles mixed together are hard to separate | Not chosen |
| C Front desk as a resident main task, background as subagents (SpawnAgent) | Structurally closest to the existing code; but the main task would hold a task lifecycle and a virtual display, and subagents would also have to change to dispatch-without-waiting; once changed, it is really just A wrapped in a heavier shell | Not chosen |

## 8. Left to the implementation

- The exact names and parameters of the dispatch tools.
- Several tasks per conversation: child conversations or extending TaskCenter (4.4).
- The details of event classification and the progress throttling duration.
- The length and compaction strategy of the front desk conversation history.
- How background events are injected into the realtime model in realtime mode (tool results or system messages), decided by what each protocol supports.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
