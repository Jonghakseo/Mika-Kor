## ADDED Requirements

### Requirement: The open motion reaches its end state within a bounded time
The open motion of the floating capsule overlay (card opening, edge window appearing) SHALL reach its end state within a bounded time: the animation value reaches 1 and the open-complete callback has been called. A stalled frame clock (the suspension point that waits for a frame never returns) MUST NOT leave the open state at an intermediate value or keep the open-complete callback from ever running.

#### Scenario: The open still settles when frames stall
- **WHEN** the frame clock stalls while the overlay is opening (the suspension point that waits for a frame never resumes)
- **THEN** once the time limit derived from the animation duration and the system animation speed multiplier has passed, the animation value snaps straight to 1 and the open-complete callback is called exactly once

#### Scenario: A normal open is not affected
- **WHEN** the frame clock is normal and the system has not slowed animations down
- **THEN** the open animation plays to the end naturally with its original duration, the animation value reaches 1, the open-complete callback is called as usual before the animation starts, and the catch-all does not step in

#### Scenario: Enough time under system slow motion
- **WHEN** the system animation speed multiplier is greater than 1 (slow motion)
- **THEN** the catch-all time limit is scaled by the multiplier (a very large multiplier counts as 10x at most), and a normal slow-motion open is not interrupted by the catch-all

#### Scenario: In place immediately when animations are turned off
- **WHEN** the system has turned animations off (reduce motion)
- **THEN** the open plays no animation, goes straight into place and calls the open-complete callback, without taking the timeout path

### Requirement: The card geometry is complete in the open end state
The visible state of the card after it has finished opening SHALL match the designed geometry: the card takes the full width for its scale level, is horizontally centered on the main screen, and is neither clipped at the edge nor left at a half-open scale.

#### Scenario: The card is complete and centered after opening
- **WHEN** with the main screen in portrait and the default scale level, the floating capsule's card is opened and the open is allowed to finish
- **THEN** the whole card area is within the screen, the left and right margins are roughly symmetric (centered), and the visible height is not below the lower bound of the expected height for that level

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
