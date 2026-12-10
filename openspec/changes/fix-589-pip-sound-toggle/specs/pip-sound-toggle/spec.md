## ADDED Requirements

### Requirement: The small view's sound button toggles both ways

The sound button of the expanded small view MUST cover both directions, "turn sound back on" and "mute again": when the user has already turned the target app's sound back on, pressing it mutes the app again (reusing the task's mute ledger, restored as usual at the finish); otherwise pressing it turns the sound back on (keeping the current behavior). The button's icon and label MUST follow the real state: once the sound is back on it shows "Turn sound off", otherwise it shows "Turn sound back on".

#### Scenario: Pressing once more after turning sound back on mutes it again
- **WHEN** the user has turned the sound back on from the small view for a target app the task muted automatically, and presses the sound button once more
- **THEN** the app is muted again, and the button goes back to "Turn sound back on"

#### Scenario: The finish still restores after muting again
- **WHEN** the user mutes the sound that was turned back on, and the task then finishes normally
- **THEN** the unified restore at the finish returns the app's sound to the original mode from before the task started

#### Scenario: A failed mute-again can be retried
- **WHEN** "Turn sound off" is pressed but the mute operation fails (for example the shell is temporarily unavailable)
- **THEN** the button stays in the "Turn sound off" state, pressing it again retries, and the catch-all restore at the task's finish is unaffected

#### Scenario: The takeover path toggles the same way
- **WHEN** the task is in the takeover state "handed to the user", and the user turns the sound back on from the small view and presses once more
- **THEN** the taken-over app is likewise muted again, and the button state matches the virtual display path

#### Scenario: The state is shown truthfully
- **WHEN** the sound of the small view's current target app has not been turned back on by the user (including never muted and currently auto-muted)
- **THEN** the button shows "Turn sound back on", the same as before the change; pressing it once turns the sound back on and the button flips to "Turn sound off"

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
