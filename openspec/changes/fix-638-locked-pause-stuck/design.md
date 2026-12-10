# Design: LockState polling self-heal (#638)

## Context

`DeviceStateWatcher` provides a `StateFlow<Boolean>` for "the main screen cannot be operated (screen off or locked)":
it rereads once when a broadcast (SCREEN_OFF / SCREEN_ON / USER_PRESENT) arrives;
when someone is subscribed and the snapshot is "screen on and locked", it polls and rereads every 500ms (introduced for #590/#627: on unlock,
USER_PRESENT comes before the lock screen goes away, and no broadcast follows, so only polling can fill the gap). `TaskGate` checks it before tools that change the screen;
if locked, it pauses as "Waiting for you to unlock" and suspends on `locked.first { !it }` waiting to resume automatically.

The gap exposed by #638: after the screen turns off the snapshot is `interactive=false`, so the polling guard `last.interactive && last.locked`
is always false; polling stops, and resuming can only rely on SCREEN_ON / USER_PRESENT. On HyperOS / Android 17, when the broadcasts
are not sent, `locked` stays stuck at true forever; a transient false positive of `isDeviceLocked` on that ROM is likewise never corrected.

## Goals / Non-Goals

**Goals:**
- When all broadcasts are lost (not a single SCREEN_ON / USER_PRESENT arrives), after screen on + unlock the task still continues automatically within about one polling period;
- A transient `isDeviceLocked` false positive no longer causes a permanent pause (the next read that sees unlocked resumes it);
- Do not change the pause judgment semantics or the pause/resume text, and do not touch the other gate reasons.

**Non-Goals:**
- Do not address the ROM lie "`isDeviceLocked` keeps returning true while already unlocked" (it needs another layer of arbitration, left to the maintainers);
- Do not add a manual "Continue" button to the LOCKED pause (unnecessary once polling self-heals; and it involves gate semantics);
- Do not tune the polling period or lower the frequency while the screen is off (500ms × one binder read, only during a pause, not worth the complexity).

## Decisions

1. **The guard becomes "poll whenever locked"**: `if (last.locked) refresh()`. Screen off (`!interactive`) also counts as locked,
   so polling keeps running while the screen is off; that is exactly what the self-heal needs: after a missed SCREEN_ON, the first poll that reads `interactive=true`
   brings the snapshot back to reality. Extra reads do no harm when the screen is really locked; the existing behavior of resuming immediately on reading unlocked is unchanged.
2. **Reread immediately when a subscription starts**: `collectLatest { watched -> if (watched) refresh(); while … }`.
   Making the wait suspended on the gate take up to 500ms before its first self-heal is wasteful; read once the moment it subscribes, and the old state is corrected right then.
   (With no subscribers it still does not read at all; the `noReadsWithoutSubscribers` case is kept.)
3. **Rewrite the comments**: remove the old convention "do not read while the screen is off, wait for SCREEN_ON", replace it with "reread whenever locked, broadcasts are only a speed-up signal",
   and write #638 into the comment, in the same style as the existing #590/#627 comments.
4. **Tests are written against behavior**, not against polling implementation details:
   - Rework `unlockSeenWithoutAnotherBroadcast`: it also reads while the screen is off (remove the "no reads while the screen is off" assertion),
     and when all broadcasts are lost polling sees screen on + unlocked;
   - Add `screenOnAndUnlockSeenWithoutAnyBroadcast`: starting from screen off and locked, change only the system state,
     never call `refresh()` even once, and the gate lets the task through within two ticks; the minimal reproduction of #638;
   - Add `staleStateHealsOnSubscribe`: reread as soon as the subscription starts, and a stuck old value is corrected at once.

## Risks / Trade-offs

- **Continuous binder reads while the screen is off**: one `isDeviceLocked` every 500ms, only when "someone is waiting for this state"
  (= a task paused waiting for unlock); compared with the user's loss from being stuck for an hour, the cost is negligible.
- **Under a real lock screen the pause is unchanged and resuming comes earlier**: the only externally visible change is for the better; if the system still reports locked briefly after the screen turns on
  (the window where USER_PRESENT comes before the lock screen goes away), polling still waits for `deviceLocked` to become false as before and does not let the task through early
  (the `unlockSeenWhenKeyguardClearsBeforeDevice` case still covers it).
- **Snapshot concurrency**: `last` is `@Volatile`; the read-modify-write between polling and the broadcast/subscription threads is still "last write wins",
  consistent with today; every write path reads the system's true value, so there is no source of hard-coded values.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
