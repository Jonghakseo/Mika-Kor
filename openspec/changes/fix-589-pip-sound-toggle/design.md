## Context

The existing chain for sound in the small view: the task mutes automatically (`AppMuter`, appops mutes per "package + user", the original mode is recorded in a persisted ledger) → the user taps "Turn sound back on" in the small view (`ChatViewModel.unmutePip` → `ChatActions.unmuteIn` → `TaskRun.unmute()` → `restorePipSound()` routing) → during a takeover it goes through `Takeover.unmute()` → `TakeoverPort.unmute` → `AppMuter.unmute()`; otherwise it goes to the target app on the virtual display → `AppMuter.unmute()`. The latter puts the key into the `unmuted` set (this task no longer mutes it automatically), and the whole chain has no reverse operation. `AudioMute.mute()` itself is a safe entry point for muting again: when the key is not in the ledger it first records the current (already restored) original mode, so `restoreAll` at the finish can still restore it as before.

## Goals / Non-Goals

**Goals:**
- The sound button in the small view can turn sound on and off: after sound has been turned back on, pressing it once more mutes the target app again, and the icon/label switch with the real state.
- The virtual display path and the takeover path behave the same.
- Muting in reverse reuses the existing ledger mechanism, and the task's finish still restores the sound (the recovery logic for a process killed midway covers it as well).

**Non-Goals:**
- Do not change the automatic mute judgment (`wanted`, main screen visibility, "packages not to touch") or the settings switch.
- No fine-grained control per media stream/volume; still mute per package (the same mechanism as today).
- Do not change the semantics of the core `TaskState`/main loop.

## Decisions

1. **The state source is the `unmuted` set of `AppMuter`, exposed as a `StateFlow<Set<String>>`**: it is the real ledger of "the user explicitly turned sound back on", and the button state flips based on it, keeping to the principle of "do not fake switch states unrelated to the real audio". The alternative "query the actual appops mode at render time" was rejected: an asynchronous shell call, it cannot refresh reactively, and the target app switches often.

2. **`AppMuter.muteAgain()` calls `audio.mute(key)` directly, without going through the `wanted()`/main screen visibility judgment**: symmetric with `unmute()` calling `audio.restore(key)` directly; both are explicit user intent, which takes priority over heuristics. On success the key moves from `unmuted` back to `muted` (back under automatic management); on failure it stays in `unmuted` (the button stays at "Turn sound off" so it can be retried, and `restoreAll` at the finish is the catch-all), symmetric with the failure semantics of `unmute()`.

3. **`TaskRun.unmute()` becomes a toggle `togglePipSound()`**: current target key ∈ `unmuted` → take the "mute again" path, otherwise keep the existing "turn sound back on". For the takeover path, add `muteAgain(packageName)` to `TakeoverPort` (the anonymous implementation in TaskRun calls `p.audio.muteAgain` directly), and add a symmetric `muteBack()` to `Takeover`; do not borrow `setSound(pkg, false)`: its current implementation maps to `opened()`, which in the takeover scenario would be rejected by the "visible on the main screen, do not mute" judgment and falsely report "may make sound".

4. **State wiring follows the side-channel StateFlow pattern of `frames`/`pipInput`**: inside `TaskRun`, `combine(target app flow, userUnmuted flow)` gives `pipSoundOn: StateFlow<Boolean>`, exposed through TaskService (following the task being shown), received by ChatScreen as a parameter and by `AgentPip` as `soundOn: Boolean`. It does not go into `PipUi`/`TaskState`: that would leak the appops mute concept into the core published state.

5. **With no record, the button stays at "Turn sound back on"**: when automatic muting is off and the target was never muted, the key ∉ `unmuted` and the button looks the same as today; pressing it once enters `unmuted` (current behavior), after which it can be reversed. No separate form for "never muted" is added, to avoid introducing a second kind of switch state.

## Risks / Trade-offs

- [Muting again is still per package, so the copy of the same package visible on the main screen also goes silent] → The same mechanism as the existing automatic mute; it only happens when the user explicitly presses the button, and the finish/recovery catch-all restores it, so the risk window is only during the task.
- [`unmuted` lives only in `AppMuter` memory and is lost when the process restarts, and the button goes back to "Turn sound back on"] → After a restart the task also rebuilds the mute state in the recovery flow, consistent with today; no persistence is added (today `unmuted` is not persisted either).
- [The state lags briefly when the target app switches quickly] → `combine` of two reactive flows recomputes on every switch; no debounce is added.
- [Muting again during a takeover affects the sound of the main screen app in the user's hands] → That is exactly what the user asks for by pressing the button; the label "Turn sound off" makes it explicit.

## Migration Plan

A purely additive behavior change, no data migration. Rolling back means reverting the code; the mute-again records in the ledger are cleaned up as usual by `restoreAll` at the finish / the recovery at startup, leaving no dirty state.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
