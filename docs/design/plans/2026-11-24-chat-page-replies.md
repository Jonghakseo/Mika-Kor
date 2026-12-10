# Chat screen replies redesign implementation plan

Prototype: `docs/design/prototypes/2026-11-24-chat-page-hifi.html` (approved by the user on 11-24).

Goal: the replies that follow one message (the front desk agreeing, the result of finished work, old-style answers) are all drawn as the same light grey block, with the result written in full; tasks in progress no longer insert cards into the conversation and are followed in the progress bar above the composer instead; when something needs you, a question card appears in the conversation; the small virtual display window also follows the tasks the front desk dispatched.

## Points the user decided

- The small window covering the question card: keep the current behavior (it can be dragged and closed).
- No "See how it went" under a result; it is reached from the ⋯ in the top right > "Tasks in this chat".
- When two tasks both have a screen image: the small window shows the one that moved most recently; when more than one task is in progress the small window says which one it is, and when only one is, it does not.
- The ⋯ in the top right also gets "Call settings" (the entry point in Settings stays).

## A What replies look like (`chat/ui`)

1. Front desk replies (`DeskReply`), report lines and old-style answers (the finished state of `StatusCard`) all use the same grey block: `colors.answer` + `MikaShapes.AnswerBubble`, with the body as full Markdown; short ones hug the text width, long ones fill the width.
2. Remove the "Mika · time taken · Token" header on answers (`TurnMeta`) and the row of buttons at the end (`ReplyActions`); the long-press menu stays as before (copy, quote, select text, branch).
3. Spacing between replies under the same message is 8; when two adjacent turns are more than 5 minutes apart, a time line goes between them (today "14:02", earlier "Yesterday 21:30" / a date).

## B Results written in full, less paraphrasing by the front desk

1. `DeskEvent.Succeeded.answer` is no longer truncated; only the copy shown to the front desk model is cut (`DESK_RESULT_MAX_CHARS`).
2. While the chat screen is open, a successful result does not go through the front desk model; its original text is written as a report line (`desk_report`). A task that didn't get done is still explained by the front desk (reason + next step). When something needs you, no extra sentence is said; a question card appears in the conversation.
3. The catch-all for when the screen is not open (`DeskNotifier`): start, progress and needs-you no longer write lines into the conversation; a successful task writes its original text, a task that didn't get done writes one sentence with the reason; notifications stay as before.
4. `front_desk.md`: in typed chat, replies are no longer capped at "one or two sentences"; questions it can answer directly are answered in full; brevity in voice is governed by `SPOKEN_STYLE`.

## C Progress bar and question card

1. `DeskTaskView` gains: `goal` (the user's own words handed to the background), `startedAt`, `steps` (one sentence + time per step, at most `DESK_STEPS_MAX` of them), `need` (what it is asking, the options, what kind of thing you need to do), `updatedAt`. The clock is injected by `FrontDesk`. `recent` is kept for the voice call screen.
2. `DeskTray` becomes what the prototype shows: collapsed, one line (status dot, name, the current step, time taken, `+N`, arrow); expanded, one section per task (name, phase capsule, the user's own words, steps on a vertical line with times; at the bottom "Stop" and "See the full process ›").
3. `DeskTaskCard` is no longer drawn in the conversation. Each task that needs you gets one `NeedCard` at the end of the conversation: pick one (question + options; tapping one answers that task directly) or take over / confirm ("Fix" goes to that task's conversation, "Stop this task").

## D Small window follows the front desk's tasks

When the conversation the front desk handles has no task of its own: among the tasks in progress (working / needs you) that have a screen image, take the one that moved most recently and have the service show it (the screen image switches with it); the small window is drawn green/orange according to its phase; when more than one task is in progress, the small window shows the task's name. Enlarging and closing are remembered in the page, separately per task.

## E The ⋯ in the top right

The pencil in the top right of the chat screen is replaced by ⋯: New chat, Call history (tapping an entry jumps to the start of that call), Tasks in this chat (lists every task the front desk dispatched; tapping one opens its run record, or its conversation if it has none), Call settings. The ⋯ is removed from the call screen (Call history is reached from the chat screen).

## F Wrap-up

Strings in 12 languages; `./gradlew :core:test :app:testDebugUnitTest --continue`, `:app:compileDebugAndroidTestKotlin`; update the front desk and chat screen notes in `docs/dev`; on a real device dispatch only harmless tasks and look through it; commit to main, do not push.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
