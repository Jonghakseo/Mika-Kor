## Why

#323 (Honor 30 Pro+ / HarmonyOS 4.2): the card expanded by tapping the floating ball stops half-open: the view is shrunken and off toward the docking edge ("the opened app view is not full screen"); tapping the × in the top-right corner shrinks the whole card toward the docking edge but leaves half of it on screen; the capsule at the edge is still drawn behind the leftover card, and tapping it goes back to half-open. The three symptoms loop, and the reporter's retest on v0.1.37 still showed them. The close path already has three layers of protection against getting stuck (the `runOverlayClose` frame-stall timeout, the 97053397 finishing watchdog, ce037717 forced invisibility after close + a real-device pixel comparison test), but **the open path has no guard of this kind at all**: in `OverlayMotion`, `repeat(SETTLE_FRAMES) { withFrameNanos {} }` and `animateTo(1f)` both hang on the frame clock, so as soon as the overlay receives no frames it suspends forever: `opened()` does not run, `cardOut` is not set (the capsule at the edge keeps being drawn), the window visibility state machine is stuck in opening, and the card stays at an intermediate scale value.

## What Changes

- Add a frame-stall guard `runOverlayOpen` to the open path of `OverlayMotion`, symmetric with the close path: the timeout is scaled by `MotionDurationScale`, and when frames stall it falls back to `snapTo(1f)` and calls `opened()` afterwards, so the state machine (`cardOut`, `syncWindowVisibility`) always settles.
- The same `SETTLE_FRAMES` wait in the edge window (`CapsuleOverlay`, always `open = true`) is also put under the guard: the capsule cannot stay invisible forever because frames stall.
- Unit tests mirrored in `OverlayMotionTest`: four kinds of scenario, normal animation, animation turned off, missing-frame timeout and the system slow-motion multiplier.
- Evidence on a real device (Huawei Mate X2 / HarmonyOS 4.2, the same OS family as the reporter's phone): run the existing `CapsuleWindowDeviceTest.closedCardLeavesNoPixelsBehind` (close leftover-frame regression), and add an open-state geometry assertion: the card's visible size reaches the full size for the scale level, it is horizontally centered, and it is not clipped at the edge (the cross-section of point 1 of #323).

## Capabilities

### New Capabilities
- `capsule-overlay-motion`: frame-stall protection for the motion of the floating capsule overlay (card open/close, edge window appearing): both the open path and the close path must settle to their end state within a bounded time, and a stalled frame clock must not leave the state machine stuck in the middle.

### Modified Capabilities

(None: `openspec/specs/` has no main spec yet; this change writes the first spec for this capability.)

## Impact

- `app/src/main/java/com/wangzan101/mika/capsule/CapsuleCardContent.kt` (`OverlayMotion`, new `runOverlayOpen`)
- `app/src/test/java/com/wangzan101/mika/capsule/OverlayMotionTest.kt` (new test cases)
- `app/src/androidTest/java/com/wangzan101/mika/capsule/CapsuleWindowDeviceTest.kt` (new open-state geometry assertion; used for the real-device evidence)
- Does not change the docking geometry, does not touch the pure functions `CardDocking`/`CapsuleDocking`, and does not involve any other overlay behavior.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
