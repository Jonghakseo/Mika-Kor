## Context

`OverlayMotion` (`CapsuleCardContent.kt:272-314`) is the enter/exit motion shared by the capsule's two overlay windows: it only animates the scale/alpha of `graphicsLayer`, without changing layout or changing the window frame by frame. The close path has been hardened three times: `runOverlayClose` uses `withTimeoutOrNull((CARD_OUT_MS * scale) + CLOSE_GRACE_MS)` as a last resort against a frame stall (MotionDurationScale counted as at most 10x), and after the timeout does `snapTo(0f)` + `closed()`; on top of that there is a watchdog (97053397) and, after closing, the overlay root view is explicitly set invisible (ce037717). The open path (the `open = true` branch) has no timeout at all:

```kotlin
if (shown.value == 0f) repeat(SETTLE_FRAMES) { withFrameNanos { } }   // frame stall → suspended forever
opened()                                                                // cardOut=true, syncWindowVisibility
shown.animateTo(1f, tween(CARD_IN_MS, easing = MikaMotion.Decelerate)) // frame stall → stuck at an intermediate value
```

The card window's `onOpened` callback sets `cardOut` to true (based on which the edge window `CapsuleOverlay` stops drawing the ball) and syncs window visibility. A frame stall in the SETTLE phase → `opened()` doesn't run → the capsule at the edge keeps being drawn (the "floating ball hidden behind" in #323) and the window state is stuck at opening; a frame stall in the animateTo phase → the card stops at a scale between 0.6 and 1.0 with `transformOrigin` pointing at the docking edge (symptoms: incomplete picture, shrunk against the right edge). The same SETTLE wait in the edge window itself (`CapsuleOverlay`, always `open = true`) is affected the same way: on a frame stall the capsule never appears.

The reporting device is an Honor 30 Pro+ / HarmonyOS 4.2; the local real device, a Huawei Mate X2 / HarmonyOS 4.2, is in the same OS family and can be used for behavioral evidence (reproducing the frame stall is not required; at the state machine level the code proves it).

## Goals / Non-Goals

**Goals:**
- The open path gets the same level of anti-hang protection as the close path: whether or not the frame clock has stalled, the open branch of `OverlayMotion` reaches its final state (`shown = 1f`, `opened()` called) within a bounded time.
- The edge window's always-open branch is guarded as well.
- `OverlayMotionTest` mirrors four kinds of scenario (normal, animations off, missing frames timing out, slow-motion scale).
- Real-device evidence: a regression check for leftover frames after closing + the complete geometry of the open state (full size, centered, no clipping).

**Non-Goals:**
- Don't change the docking/centering geometry algorithms (`CardDocking`, `CapsuleDocking`).
- Don't change the existing protections of the close path, and don't touch window management (the semantics of `syncWindowVisibility`).
- Don't handle interaction races such as "the user taps the capsule again during the close animation" (current behavior is kept).
- Don't open issues for the other symptoms on the #323 reporter's device model (the hassle of reconnecting Wireless debugging).

## Decisions

1. **Make `runOverlayOpen` as a mirror of `runOverlayClose`, rather than wrapping the whole `LaunchedEffect` in a timeout.**
   The close side's `runOverlayClose(reduceMotion, animate)` already has a ready-made test pattern (`runTest` tests the suspend function directly, `awaitCancellation` simulates a frame stall), and the open side copies this shape: inside `runOverlayOpen(reduceMotion, animate)`, `withTimeoutOrNull((CARD_IN_MS * scale) + OPEN_GRACE_MS)` wraps the whole "SETTLE wait + `opened()` + `animateTo`" section. On timeout it returns false, and the call site does `snapTo(1f)` as the last resort and makes sure `opened()` is called only once to make up for it. The alternative (wrapping the whole LaunchedEffect in withTimeoutOrNull) would drag the reduceMotion branch in as well, and the timeout granularity would be mixed into the coroutine management layer, so it is less testable than a pure function.

2. **The timing of the `opened()` call stays "before the animation starts"; when the timeout catch-all kicks in it becomes "called afterwards, after the snap".**
   The normal path order is unchanged (SETTLE → `opened()` → animateTo): setting `cardOut` and syncing window visibility happen before the animation starts, as today. The timeout path first does `snapTo(1f)` and then makes the late `opened()` call: during a frame stall there is no next frame to draw anyway, so the order only affects state: first put `shown` back in place, then let the state machine settle, so that once frames resume the window is directly in its final state. A `var openedCalled` guarantees no duplicate call (the non-idempotent cost of `syncWindowVisibility` in `onOpened` should also happen only once).

3. **Timeout duration `CARD_IN_MS * scale + OPEN_GRACE_MS`, with `OPEN_GRACE_MS` reusing 500ms.**
   The open animation is 240ms, the same order of magnitude as the close animation's 180ms; the grace has the same value, and the system slow-motion scale is likewise `coerceAtMost(10f)`. The constants of the two paths are named independently and not shared, so that adjusting one side later doesn't drag the other along.

4. **The edge window branch reuses the same `runOverlayOpen`.**
   `OverlayMotion(open = true, …, onClosed = {})` of `CapsuleOverlay` shares the composable with the card; with the guard inside `OverlayMotion`, both places benefit automatically at the same time, without changing each call site separately. For this branch the timeout catch-all shows up as: the capsule appears directly at full size (the snapped start), which is acceptable, since it is supposed to be shown all the time anyway.

5. **Real-device evidence uses the existing pixel test + new geometry assertions, with no new dependencies.**
   `CapsuleWindowDeviceTest` already has a complete pattern of finding the overlay node through Mika's own accessibility service and comparing pixels with `UiAutomation.takeScreenshot`. The open-state geometry assertion follows the same pattern: after tapping the card open, take the bounds of the `capsule-card` node from the accessibility tree and assert (a) the node is on screen with symmetric left and right margins (horizontally centered, tolerance converted by density); (b) the visible height reaches the expected range for that scale level. This assertion guards against regressions like point 1 of #323, "half open/clipped", and does not depend on reproducing the frame stall.

## Risks / Trade-offs

- [On a real device the open animation occasionally exceeds 240ms+500ms (heavy load) and is wrongly judged as a timeout] → the timeout catch-all only does `snapTo(1f)`; the final state is exactly the same as when the animation ends naturally, and the only difference the user sees is the animation jumping to full size; getting the state machine settled is the point anyway.
- [`opened()` is called later on the timeout path than on the normal path, so the edge window draws a little longer] → strictly better than today (never settling); the capsule showing for about 500ms longer has no functional impact.
- [The reporting device's frame stall can't be reproduced locally] → the value of the guard is proven by the unit test's `awaitCancellation` scenario + the state machine code path; real-device evidence covers "the fix doesn't break normal open/close" and "the open final-state geometry is correct". The PR states truthfully that the original frame stall could not be reproduced.
- [Geometry assertions are fragile at different scale levels/in split screen] → the assertions only take the default level and the portrait main-screen scenario, consistent with the environment conventions of the existing device tests (`GestureTapTestActivity` + `CapsuleMode.Always`).

## Migration Plan

A single PR merged into main, no data migration; rollback = revert a single commit.

## Open Questions

(None: the guard parameters, call sites and test shape have all been settled by comparison with the close side.)

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
