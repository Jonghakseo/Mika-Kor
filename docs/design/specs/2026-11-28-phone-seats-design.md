# Phone seats: chat is unrestricted; only tasks operating the phone at the same time are limited

Date: 2026-11-28 · Related: #839

## Why

The release build currently does "while one task is running, everything else is locked": other conversations in the sidebar can't be opened, the new-chat button does nothing, and messages sent in other conversations can only wait until the previous task finishes. The root cause is that the limit sits on the wrong layer:
what is really limited is the resources for operating the phone (virtual display, focus, memory), but slots are currently counted per "task", so tasks that only chat, look up web pages or run in the sandbox also take up the only slot.

Goal: chatting, switching conversations, viewing and creating new chats are possible at any time, and tasks in different conversations can run at the same time; only "operating phone apps at the same time" is limited according to device capability, and when there isn't enough, the task waits at the step that uses the phone and says clearly what it is waiting for.

## How it works now (confirmed by reading the code)

- The phone is connected only when needed: a task doesn't connect to the phone when it starts; the built-in helper is connected and the virtual display created only the first time it needs to operate an app (`LazyPhoneScreen` / `LazyAgentDisplay` in `task/RunPhoneStage.kt`). A task that never touches the phone never creates a display from start to finish.
- The phone layer already has resource-level waiting and mutual exclusion: when creating a second display fails, the task enters `Held(queued(WAITING_DISPLAY))` and waits for another display to be released before creating it again; two tasks can't open the same app at the same time (`TaskRegistry.reserve`); there are also the clipboard lock and the main screen takeover queue (`ResourceScheduler`).
- Two gates that "count per task":
  1. Registry slots: `running.size < limit().max` in `TaskRegistry.tryStart`; `TaskService.limit()` is always 1 when the `parallelTasks` switch is off. The switch can only be turned on in the developer options of debug and perf builds.
  2. Serial mode on the chat screen: when `ChatSession.parallel()` is false, `ChatViewModel` applies the service's task state directly to the current page without distinguishing conversations (`taskState.collect { … live.onState(s) }`), so while busy it can only lock switching and creating new chats (`canSwitch()`). With parallel on, it takes the per-conversation following path (`shownTask` + `ChatLiveFollow.follow/unpark/parkLive`), which supports switching away, switching back and creating new chats.

## Goals / not doing / anti-goals

Goals
- Tasks in different conversations can start at any time and run at the same time; switching, viewing and creating new chats on the chat screen are always available.
- "Operating the phone" is limited by seats, with the number of seats set by device capability; when there is no seat, the task stops and waits at the first place it needs the phone, and the UI and notification say "Waiting for another task to finish with the phone".
- Release and debug builds behave the same, and the `parallelTasks` experimental switch is removed.

Not doing
- Running two things at the same time in the same conversation (still one at a time; later messages are queued as before).
- The mutual exclusion rule for tasks in the same workspace (same project) is unchanged (`sameWorkspaceActive`).
- Letting a task that is waiting for a person lend out its seat (decided: it keeps the seat the whole time, see below).
- Separate small patches such as "read-only browsing while busy": no longer needed once this design is done; PR #928 (show a hint when a greyed-out entry point is tapped) is closed accordingly without merging.

Anti-goals (count as failures even if they technically work)
- Two tasks fighting over the same display or the same focus and messing up each other's taps.
- After a task unlocks the phone, the phone takes a long time to lock again because another task that doesn't touch the phone is still running.
- A task silently stuck waiting, with the user unable to see what it is waiting for.
- After release-build users upgrade, the existing single-task flows (sending messages, takeover, confirmation, notifications) regress.

## Options compared

A. **Attach seats to the "create virtual display" step (adopted)**: the registry keeps only a loose overall limit; a seat is taken the first time the task needs to operate an app, when it is about to create a display, and if none is available it waits. Reuses the existing lazy display creation and the `WAITING_DISPLAY` wait; the UI uses the parallel path for everyone.
Changes are concentrated and the behavior is intuitive; the cost is that the parallel UI path becomes the default for all users, which needs careful regression testing on real devices.

B. Decide before registering whether a task "will use the phone" and only then whether it takes a slot: when a task starts it isn't known whether it will use the phone (the model decides midway); a wrong guess either blocks chat by mistake or over-allocates. Not adopted.

C. Keep the existing per-task slots and only raise the release build's default limit: pure chat would still be blocked by tasks operating the phone, and below Android 14 it would still be one at a time, so the problem isn't solved. Not adopted.

## Design (decided parts)

**Registry**
- `limit()` no longer looks at `parallelTasks`: the overall limit is a constant, for example 4 (2 on low-memory devices), only to keep memory and request volume from getting out of control; when the limit is reached, the task enters the capacity queue as before, with the status "The maximum number of tasks running at once has been reached; waiting for one of them to finish".
- The rules for the same conversation and the same workspace are unchanged.

**Phone seats**
- Number of seats = device capability: 1 below Android 14 or on low memory (virtual displays have no independent focus / memory is tight); otherwise the "Phone tasks at once" value in settings, 1–3, default 2. This is the current `ParallelCapability.detect`, with its meaning changed from "number of tasks" to "number of seats".
- **When to take a seat: at the step where the task touches the phone for the first time** (implementer's judgment: raised during the builder's check). `AndroidSelfPort` only navigates within Mika's own UI and posts notifications; it doesn't touch the phone screen and doesn't take a seat (confirmed by reading the code while writing the plan). Any tool that connects to the phone through `LazyPhoneScreen` counts (opening an app, system commands, event tools), i.e. the seat is taken at the first step of `connectPhone`, before passing the phone gate (the `onPhone` branch of `TaskGate`, including unattended unlock) and before creating the virtual display. That way unlocking, actions on the main screen and display creation are all inside the seat, and below Android 14 (one seat) two tasks never move the main screen at the same time. Cost: a task that only runs one system command also holds a seat until it finishes; accepted.
- Checking and taking are done under the same lock in the registry (written the same way as `reserve(pkg)`), so that two tasks can't pass the check at the same time. Seats are recorded in the registry (who holds one, who is waiting), and are no longer inferred from `displayId >= 0`.
- When no seat is available: publish `Held(queued(…))`, with text saying which conversation holds it, such as "Waiting for "<conversation title>" to finish with the phone"; tapping this line in the notification, the capsule or the chat screen jumps to that conversation (implementer's judgment: the wait has no time limit, so people need to know where to go to deal with it). It suspends and waits; when a seat is released, waiters are woken in the order they started waiting, and once it gets a seat it continues as usual. The wait has no timeout (same as the takeover wait), and can be interrupted normally by cancel or pause.
- **A seat is kept until the task ends** (decided by the user): when a task stops to wait for the user's answer or for a takeover, it doesn't release its seat, because the apps it has open and its progress are all on this display. When the display is released (the task finishes), the seat is released with it.
- Failure to create a second display: there is no longer a process-wide permanent latch (`secondDisplayFailed`). This time, following the existing logic, wait for another display to be released before creating it; later tasks still try according to the number of seats, and each failure just waits again.

**Relocking only looks at tasks that use the phone** (implementer's judgment: raised during the builder's check)
- Currently, after a task unlocks the phone, relocking waits until "all tasks" in the registry have ended (`runsRemain` in `TaskRelockOps`). When only one task ran at a time, the two were equivalent; with parallel tasks, keeping it as is would let one long chat task keep the phone unlocked the whole time, which is a security regression.
- Change it to look only at tasks that hold a seat or are waiting for one: once they have all ended, relock as usual. Pure chat tasks don't extend the unlocked time.
- The keep-screen-on hold (`KeepAwake`) is already taken and released by each task itself; it is held a little longer only when handing over to the next task in the capacity queue, and it doesn't extend across tasks; unchanged (confirmed by reading the code while writing the plan).

**Everything else that depends on the switch always takes the "parallel" path**
- `TaskRun.parallel` is always true: before opening an app, check whether another task is using it (`checkOtherTasks`), refresh the notification when the takeover queue changes, and result notifications use their own IDs rather than the shared `ID_RESULT`.
- Chat screen: `ChatSession.parallel()` is always true and the serial branches are deleted: the serial paths of `switchTo`/`openConversation`/new chat/`act`, the "wait for the previous task to finish before starting" part of `ChatSendOps`, and the collect in `ChatViewModel` that applies state without distinguishing conversations; `canSwitch()` is always true, and the sidebar and top bar no longer have greyed-out entry points.
- Settings: remove "Run different conversations at the same time" from the developer options; on the "Task running" page, "Tasks running at once" becomes "Phone tasks at once", shown in all builds; when device capability isn't enough, it still states the reason and is locked at 1 as before. The `parallelTasks` field in `FeatureFlags` is deleted (ignored when reading old storage).

## Left to the implementer

- The exact value of the overall limit (4 / 2 on low memory is the suggestion).
- How the seat wait is implemented (lock + condition wait, or the existing polling `delay` style) and the details of wake-up order, as long as it is first come first served and cancellable.
- How picture-in-picture, the capsule and notifications each display while waiting for a seat: reusing the existing display of `Held(queued(…))` is enough.
- Adjusting the related tests after the serial path is deleted.

## Risks and verification

- The biggest risk is that the parallel UI path has so far only been used in debug and perf builds, and now becomes everyone's default. Acceptance must cover on real devices: no regression in the full single-task flow (sending messages, asking and answering questions, confirmation, takeover, cancel, notifications, picture-in-picture); two conversations running at the same time, one chatting and one operating the phone; when both need the phone, the second stops at "Waiting for "…" to finish with the phone" and continues automatically after the first finishes; the same holds on a device with one seat; with the screen locked, the phone task unlocks, and after it finishes the phone relocks as usual even if another chat task is still running.
- The test phone at hand is Android 14, so the one-seat path has to be simulated by setting the seats to 1 in settings; there is no real device below Android 14, so unit tests cover `detect` and seat allocation.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
