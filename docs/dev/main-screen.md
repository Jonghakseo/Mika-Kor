# Picking up the app on the user's screen

When the user says "help me on this page..." or "in this app...", the model calls `phone_take_user_app`. It moves the whole task of the topmost app on the user's screen (the main screen, display 0) into Mika's virtual display, staying on the page the user is looking at, without reopening it. After that the model reads the screen, taps and types as usual, and the user's screen is freed up for them to keep using.

## Flow

1. **`phone_take_user_app`**: uses the built-in helper to look up the topmost task on the main screen and its package name, skipping the home screen, the system UI and Mika itself. It then calls `moveTask(task, Mika's display)`, waits for it to reach the top, and sets it as this task's target app (`_target`).
2. **Catch-all**: when the system does not allow the move, or the task has just gone away, it falls back to the current approach and opens the same app on Mika's display as usual (`openApp`), with the result stating "it may not be on the page the user was on". When there is no app at all on the main screen, it returns `no_user_app`, and the model asks the user which app they want.
3. **When done**: the prompt requires the model to ask the user with `ask_user`, "Put it back on your screen?". If the user says yes, it calls `phone_present_to_user`. This step first drops the target (so that the "target moved away" watch doesn't pull it back), then moves the task to the top of the main screen; if it can't be moved, the target is restored and the error is reported truthfully.
4. **Not putting it back**: when the user does not want it put back, the app is handled at the end of the task by the keep-or-close rule of `phone_app_after_task` as before, staying in the background by default.

## Code

- core: `cap/phone/UserScreenTools.kt` (TakeUserApp, PresentToUser); `ScreenPort.takeUserApp` / `presentToUser` are unsupported by default. AppAccessScreenPort and LazyPhoneScreen pass them through unchanged.
- app: `cap/phone/a11y/UserAppHandoff.kt`, held by AndroidScreen.
- None of the existing paths were touched: `hand_to_user` (temporarily handing over to the user and taking it back), ScreenSpill pulling back apps that Mika itself popped onto the main screen, and finishDisplay at the end of a task.

## Not done yet

Operating in place on the main screen (tapping the user's screen directly without moving the task). Right now all actions target Mika's virtual display; making them work on display 0 would mean changing AgentDisplay and the whole screenshot and screen-reading chain, so this time the only catch-all is "open it on Mika's display as usual".

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
