# Foldable support

The main UI and the standalone file viewer are laid out according to the window's available space and the separating fold reported by Jetpack WindowManager. When the window is not separated by a fold and uses a single pane, the system bars and the keyboard are still handled by the original page.

| Window | Layout |
| --- | --- |
| Available width under 640dp or height under 480dp | The original single-pane page and chat drawer are used |
| Available width ≥ 640dp and height ≥ 480dp | The conversation list on the left; on the right, the chat or what is selected in the sidebar: scheduled tasks, memory & skills, browser. The center line can be dragged; the left side is at least 280dp and the right side at least 320dp |
| One vertical separating hinge, with at least 280dp on the left and 360dp on the right, height ≥ 480dp | The hinge is the fixed boundary, including a zero-width fold |
| Horizontal half-fold, multiple hinges, or one side of the hinge too narrow | Laid out within the largest complete area |

**Screen being operated.** Two-pane chat puts the running screen image on the left. The menu switches back to the conversation list, and "Show the live screen" in the list brings the preview back. The phone's virtual display is resized to the preview's available space, changing the size, density and the Surface that receives frames on the same displayId. The long edge is at most 2048px, the preview rotates with the app's orientation and is scaled proportionally to at most 720px on the short edge. A newly created ordinary background screen keeps the main screen's size, with the preview's short edge at most 360px. Web pages keep the browser's own viewport policy.

**Control.** Tap the status at the top, or tap the screen during automatic operation for the first time, to request a takeover. After the current action finishes, taps, swipes, Back and typing inside the screen image are sent to this run's target. Tap the status at the top again to hand back, and Mika observes again and continues. Old coordinates are rejected when the size changes. After switching to a narrow screen a small floating window is used, and a task that was taken over can also be handed back from "Continue" in the chat.

**Regression verification.** JVM cases cover the size breakpoints, hinges, coordinate conversion and mutual exclusion of control. On an unfolded real device, `SidebarDestinationsDeviceTest` covers switching pages from the sidebar and switching between narrow and wide windows, and `InlineScreenControlDeviceTest` verifies on a real virtual display dragging the pane divider, keeping the displayId, tapping and typing, and handing back. The latter case needs the phone helper and the accessibility service to be connected; the input check uses a native page shipped with the test package.

**Physical posture acceptance.** `PhysicalFoldDeviceTest` is skipped by default and runs only when `physicalFold=true` is passed explicitly. It applies to devices where `dumpsys device_state` names the physical postures `OPENED`, `CLOSED` and `HALF_OPENED`. First unfold in landscape, then follow the prompts in the `adb logcat -s PhysicalFoldCheck` log to, in turn, close the device and unlock the outer screen, hold a half-fold at about 90°, and unfold in landscape again; each posture waits at most three minutes. The case keeps an unsent draft and checks the single pane on the outer screen, that the title and the composer do not cross the hinge when half-folded, and that two panes come back after unfolding. It reads the physical state and rejects state overrides, and does not call the simulated fold command. Screenshots are written to `fold-verification/` in the app's external files directory.

```sh
adb shell am instrument -w -r --no-window-animation \
  -e physicalFold true \
  -e class com.wangzan101.mika.ui.PhysicalFoldDeviceTest \
  com.wangzan101.mika.test/androidx.test.runner.AndroidJUnitRunner
```

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
