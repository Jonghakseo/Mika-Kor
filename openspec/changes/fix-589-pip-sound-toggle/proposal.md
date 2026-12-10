## Why

The sound button at the top left of the small view (AgentPip) is a "one-shot turn sound back on": after the task mutes automatically, the user can tap it once to let the current app's sound out, but tapping again afterwards has no reverse effect; the sound keeps playing, and it only stops when the user closes the whole small view and waits for the task to finish (issue #589, #588 is a duplicate). The root cause is that after `AppMuter.unmute()` puts the key into the `unmuted` set, there is no "mute again" entry point anywhere along the chain.

## What Changes

- `AppMuter` adds a symmetric user operation `muteAgain(packageName, user)`: when the user explicitly presses it, mute directly through `AudioMute.mute` (without going through the automatic mute's `wanted`/main screen visibility judgment), and the key moves from `unmuted` back to `muted`; at the same time the `unmuted` set is exposed as a `StateFlow` so the button can show the real state.
- `TaskRun` extends the overlay's `unmute()` into a toggle that switches based on the current state: when the user has already turned the target app's sound back on, take the "mute again" path, otherwise keep the existing "turn sound back on"; the takeover path goes through `TakeoverPort` in the off direction of `setSound(pkg, false)`. Add a public `StateFlow` for the small view's sound state (combining the target app and the unmuted records).
- The sound button of `AgentPip` switches its icon and label with the real state (`恢复声音` "Turn sound back on" / `静音` "Turn sound off"), and a tap toggles it; with no state information it keeps the current display "Turn sound back on".
- Add the `pip_mute` string, synced to 8 language directories alongside the existing `pip_unmute`.
- Unit tests: `AppMuterTest` adds the semantics of `muteAgain` (mutes directly, returns to automatic management, `restoreAll` at the finish still restores, no record is lost on failure).

Not changed: the automatic mute judgment rules (`wanted`, visible on the main screen, packages not to touch); the "Mute the app being used" switch in settings; the restore responsibility of `restoreAll` at the finish; the routing logic of the two paths, takeover and virtual display.

## Capabilities

### New Capabilities
- `pip-sound-toggle`: two-way toggle behavior of the small view's sound button; both the button's action and its displayed state are based on the real records in the task's mute ledger.

### Modified Capabilities

(None: the existing automatic mute requirements of `AppMuter` are unchanged; only an explicit reverse operation by the user is added.)

## Impact

- `app/src/main/java/com/wangzan101/mika/task/AppMuter.kt`: adds `muteAgain` and the `userUnmuted` StateFlow.
- `app/src/main/java/com/wangzan101/mika/task/TaskRun.kt`: `unmute()` becomes a toggle; adds the small view sound state flow.
- `app/src/main/java/com/wangzan101/mika/takeover/Takeover.kt` / `TakeoverPort`: the takeover path gets the off direction.
- `app/src/main/java/com/wangzan101/mika/ui/`: `ChatViewModel` (action and state), `ChatScreen`/`MainActivity` (wiring), `AgentPip.kt` (stateful button).
- `app/src/main/res/values*/strings_chat.xml`: adds `pip_mute`.
- `app/src/test/java/com/wangzan101/mika/task/AppMuterTest.kt`: adds test cases.
- Risk: the reverse mute is still per package (another instance of the same package on the main screen also goes silent), the same mechanism as the existing automatic mute, restored together at the finish; explicit user intent takes priority, symmetric with `unmute`.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
