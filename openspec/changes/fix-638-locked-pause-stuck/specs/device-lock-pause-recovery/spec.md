# device-lock-pause-recovery capability spec (new)

## ADDED Requirements

### Requirement: recovery from a lock-screen pause does not rely on broadcasts being delivered
After a task pauses at "Waiting for you to unlock" because the screen is off or locked, the recovery decision must be driven by actively re-reading the system state:
as long as a task is waiting on this state and the last reading was still "locked" (screen off or lock screen both count), keep re-reading at the set polling period;
broadcasts (SCREEN_ON / USER_PRESENT) only serve as a speed-up signal to re-read immediately and must not become the only way to recover.

#### Scenario: continues automatically even when all broadcasts are lost
- **WHEN** the task is paused waiting for unlock, the system then delivers no SCREEN_ON / USER_PRESENT broadcast at all, and the user wakes the screen and unlocks the phone
- **THEN** when the next poll reads "screen on and unlocked", the pause is lifted automatically and the task continues, without the user tapping any button

#### Scenario: polling does not stop while the screen is off
- **WHEN** the last reading was screen off (interactive=false)
- **THEN** polling still continues (otherwise no event would trigger a re-read after the screen turns on)

#### Scenario: no system reads when nobody is waiting
- **WHEN** no subscriber is waiting on this lock state
- **THEN** no periodic system reads are made

### Requirement: calibrate the old state when a subscription starts
When a new subscriber starts waiting on the lock state, the system state should be re-read once immediately, so that a stale old value is corrected as soon as the wait starts,
rather than after the first polling period.

#### Scenario: heals on subscribe
- **WHEN** the state holds an expired "locked", the system is actually already unlocked at this moment, and a subscriber starts waiting
- **THEN** a re-read happens right after the subscription starts, the state immediately becomes "not locked", and the waiter is let through at once

### Requirement: the recovery decision still follows the system's true state
Recovery only accepts the true value from a re-read (screen on and device not locked); it does not let the task through because a broadcast arrived or because the unlock flow claims success;
during a real lock screen (for example the window where the unlock broadcast arrives before the lock screen has gone away) it must not let the task through early.

#### Scenario: unlock broadcast arrives first, device still locked
- **WHEN** the re-read shows the screen on but `isDeviceLocked` is still true
- **THEN** stay paused until the device reads as truly unlocked

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
