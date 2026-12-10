# fix-323-capsule-open-stall evidence timeline (2026-11-14)

## Code and unit tests (local)

- `OverlayMotionTest`: 8/8 passed (the four close scenarios already existed; the four open scenarios are new in this change:
  `reducedMotionSkipsTheOpenAnimation`, `normalAnimationFinishesBeforeOpenTimeout`,
  `missingFramesCannotKeepTheOverlayOpeningForever`, `openSystemSlowMotionGetsEnoughTimeToFinish`).
  Result file: `overlay-motion-unit-tests.xml`.
- `./gradlew :app:testDebugUnitTest :core:test`: all passed (BUILD SUCCESSFUL).
- `./gradlew :app:compileDebugAndroidTestKotlin`, `:app:assembleDebug`: passed.

## Real device (Huawei Mate X2 / TET-AN50 / HarmonyOS 4.2 / API 31, USB)

Goal: run `CapsuleWindowDeviceTest` (the close leftover-frame regression + the new open-geometry assertion). **Could not be run, blocked by the environment**; what happened is recorded truthfully:

1. First `connectedDebugAndroidTest` (class filter CapsuleWindowDeviceTest): both test cases failed with
   `IllegalStateException: Mika accessibility service is not enabled` (DeviceSupport.kt:50).
   This matches the documentation in DeviceSupport: instrumentation start force-stops the app, the accessibility service is recorded as crashed and is no longer rebound automatically,
   and normally the rebind should be triggered by the "remove and put back" in `rebindAccessibility()`.
2. Manual rebind attempts (none worked):
   - writing back with `settings put secure enabled_accessibility_services`; note that the first time it was mistakenly written in the short form
     `com.wangzan101.mika/.a11y.MikaAccessibilityService`, later changed to the full form
     `com.wangzan101.mika/com.wangzan101.mika.a11y.MikaAccessibilityService` (DeviceSupport does string matching on the full form);
   - remove -> force-stop -> put back; a full off/on cycle; cycles with longer intervals (5s/15s);
   - going through the system Settings UI (screenshots + navigation by a vision model): Accessibility > Downloaded services > Mika (status "Service stopped") >
     the "Use Mika" toggle > system confirmation dialog "Allow Mika to use the accessibility service?" > Allow.
3. The system state stayed at `Bound services:{} / Binding services:{com.wangzan101.mika/...MikaAccessibilityService}` the whole time,
   with `Crashed services:{}` empty; the app process was alive (`dumpsys activity services` had no ServiceRecord for the service,
   that is, the binding never reached the app side), and logcat showed no sign of a retry.
4. Assessment of ways to recover: a reboot would very likely clear the pending binding, but this phone has a PIN lock that adb cannot unlock (known, see AGENTS.md),
   and a reboot would lock out all later sessions, so it was not done.
5. In the meantime the connected tests were re-run three times and failed in the same way when service() fetched the instance (an environment problem, not introduced by this change:
   the first failure happened on a freshly installed package before any source change was installed, and the change does not touch the accessibility/service path).
6. Along the way a test infrastructure bug was located and fixed (shipped with this PR): the app's own recovery logic
   (`PermissionCommands.accessibilityService` in `core/device/shell/RecoveryPermissions.kt`) writes
   `enabled_accessibility_services` in the short form (`<package name>/.a11y.MikaAccessibilityService`), while
   `DeviceSupport.rebindAccessibility()` only does string matching on the full form, so on every device where the app's automatic repair had run,
   the rebind was silently skipped (the SPMN log on this phone confirms the app rewrites it right at startup; the maintainer also mentioned in 41468b39 that "this pixel test has not yet finished running in
   the required accessibility environment", suspected to be the same cause). DeviceSupport now accepts both forms (and strips both when removing).
   The pending binding problem on this phone is independent of that bug: after the fix the match works and the rebind cycle runs as usual, but the binding pending on the system side still does not clear,
   and on this phone the test still does not get to its assertions.

Conclusion: this real device does not meet the environment conditions for running this device test (the accessibility binding gets stuck after the instrumentation force-stop,
and the ROM does not retry). The device test (including the new `openedCardReachesFullCenteredGeometry`) has to be run on a device where the accessibility service can be rebound
normally; upstream CI / the maintainer's real devices have been running CapsuleWindowDeviceTest all along (51bd6d8f and a0c1ea33
fixed this test twice), so their results are authoritative. The PR description states this truthfully.

## Appendix: the original #323 symptoms mapped to the code

- Reporter (Honor 30 Pro+ / HarmonyOS 4.2, v0.1.33–0.1.37): tapping the floating ball shows the expanded app view incomplete (shrunken, off toward the docking edge);
  tapping × moves the whole card right and leaves half of it behind; the capsule hides behind the leftover card, and tapping it goes back to half-open, in a loop.
- Mapped to the code: the close path of `OverlayMotion` has a timeout catch-all (`runOverlayClose`) + a watchdog (97053397) + forced invisibility after close
  (ce037717) + a pixel regression test; on the open path, `repeat(SETTLE_FRAMES){ withFrameNanos{} }` and `animateTo(1f)`
  have no protection at all, so when frames stop it is stuck at an intermediate value forever, and `opened()` (-> `cardOut`, window visibility sync) does not run while the edge-window capsule keeps being drawn;
  all three symptoms can be explained by the single cause "open stuck in an intermediate state" (scaled toward the docking edge ≈ an intermediate scale value with transformOrigin pointing at the docking edge).
- This fix does not depend on reproducing the bug: the guard is proven by the `awaitCancellation` (frames stopped) scenario in the unit test, and the only behavioral effect is the snapTo(1f) catch-all after the timeout,
  whose end state is the same as when the animation completes naturally.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
