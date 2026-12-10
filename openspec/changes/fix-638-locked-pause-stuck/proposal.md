# Proposal: the lock-screen pause no longer gets stuck; polling self-heals when broadcasts are lost (#638)

## Why

#638: after a task stopped at "Waiting for you to unlock", the user woke the screen, unlocked and used the phone normally, but the pause banner did not go away for 1 hour,
the promised "continue automatically after unlocking" did not happen, the UI had no "Continue" either, and the only option was to stop and resend. The root cause is deterministic:
the polling guard of `DeviceStateWatcher.LockState` re-read only when the previous snapshot showed `interactive && locked`,
and after the screen turned off the snapshot stayed at interactive=false; the code comment explicitly stated the convention "do not read while the screen is off, wait for SCREEN_ON".
Recovery depended entirely on the two broadcasts SCREEN_ON / USER_PRESENT; when a ROM (HyperOS / Android 17 and others) fails to send either one,
`locked` stays stuck at true forever, and no later event triggers a re-read. A transient false positive from `isDeviceLocked` on that ROM
(caught again ~50 seconds after recovering) also gets stuck under the current code, because nothing corrects it.

## What Changes

- The `LockState` polling guard changes from "re-read only when the screen is on and locked" to "re-read whenever locked" (screen off is one kind of locked):
  as long as the last reading was locked, keep re-reading the system state every 500ms, and resume immediately once it reads unlocked;
- When someone starts subscribing to this state, re-read once immediately (without waiting for the first 500ms), so a stale state heals at once;
- Update the class comments and `LockStateTest`: the old convention "do not read while the screen is off, wait for SCREEN_ON" is dropped,
  and a new regression case is added: "all broadcasts lost (not a single SCREEN_ON / USER_PRESENT arrives), and after waking the screen and unlocking, the task still continues automatically".

Not changed: the semantics of the pause decision (still `!interactive || deviceLocked`), the pause wording, the unattended unlock path,
other pause reasons (moved away / helper disconnected / user operating on the page).

## Capabilities

### New Capabilities
- `device-lock-pause-recovery`: after a task pauses because the screen is off or locked, how recovery is detected and the task continues automatically (without relying on broadcasts being delivered).

### Modified Capabilities

(None: this change does not alter any other requirement of existing specs.)

## Impact

- Code: `app/src/main/java/com/wangzan101/mika/task/DeviceStateWatcher.kt` (only the `LockState` polling and comments).
- Tests: `app/src/test/java/com/wangzan101/mika/task/LockStateTest.kt` (one case changed, two added).
- Cost: while the screen is off and someone is waiting, two extra system queries every 500ms (isInteractive is a local cache, isDeviceLocked is one binder call),
  only during "task paused waiting for unlock"; acceptable.
- Risk: under a real lock screen the pause is delayed by at most one polling period (<=0.5s), with no functional impact; if the ROM's `isDeviceLocked`
  keeps returning true (not just transiently) after unlocking, this fix does not solve it and the maintainers need to decide separately; the PR states this plainly.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
