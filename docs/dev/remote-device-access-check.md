# Remote wake and unlock verification

Date: 2026-10-31. Based on main commit `65e82c0d01ac0f016db76cde4c76cb9a3c03183c` (0.1.16).

## Scope and layering

- On the phone, remote wake/unlock is off by default, and the credentials can only be configured locally on the computer connection settings page.
- `core/device/DeviceAccess.kt` handles the serialized preparation flow and the check of the actual state; platform input and recognition are provided by the Android adapter.
- `app/settings/DeviceAccessSettings.kt` uses atomic storage encrypted with a separate Keystore key, keeps the non-secret state, and does not cache decrypted credentials.
- `McpDeviceTools` provides the status, wake and unlock interfaces, rejects all arguments and reuses the existing MCP authentication; it does not go into the model's tool catalog or the task history.
- `TaskGate` keeps its existing logic and lets tasks through automatically once the phone is really unlocked. Management of the main screen device is separate from the agent's virtual display.
- The settings page uses the existing group, row, button and input components, with matching Chinese and English resources; it does not restore or show old credentials, and sets the no-screenshot flag while editing.

## Automated verification

Build environment: JDK 17, Android SDK 36, and the Gradle/AGP/Kotlin versions already in the repository.

```sh
./gradlew :core:test :app:testDebugUnitTest \
  :app:assembleDebug :app:assembleDebugAndroidTest
```

Final result: 2416 tests in core and 977 JVM tests in app, with no failures and no errors; 2 existing core tests were skipped. This covers dependency direction, documentation consistency, Chinese and English resources, the existing regression tests and the tests for the new feature.

The new verification covers: off by default, no helper, the first-unlock boundary, idempotent wake, a command that succeeds while the screen does not actually wake, a locked screen with no credentials, PIN/password flows, erasing after input, a persistent pause after wrong credentials, concurrent calls, cancellation, manual unlock/revoked permission while waiting, encrypted storage and a lost key, a credential update invalidating older requests, MCP argument/authentication restrictions, the custom-drawn PIN control of the stock lock screen, and excluding SIM/unknown controls.

## Android 16 test device

Verified through a separate Mika Dev (application ID `com.wangzan101.mika.dev`, a debug build with the application ID changed locally, not part of this change), so the original release build and its data were kept. The dev build's USB MCP uses a separate port, 18765; the original build's model keys and other private data were not copied.

The user configured the real screen lock credential only on the phone, and the test script neither read nor printed the credential. The record contains only the following non-secret states:

| Stage | interactive | keyguard_showing | device_locked | ready |
| --- | --- | --- | --- | --- |
| Start | true | false | false | true |
| Screen off and locked | false | true | true | false |
| Remote wake returned awake | true | true | true | false |
| Remote PIN unlock returned unlocked | true | false | false | true |

The persistent placeholder written before submission was observed, and it was cleared after success, which proves that the credential submission path was actually taken, rather than merely detecting an already unlocked state.

The `pinEntry` of the stock Android lock screen is the custom-drawn `com.android.keyguard.PasswordTextView`, which does not declare itself editable. The recognition rule lets it through by the stock ID, class name and password flag; otherwise it only accepts edit fields that carry the password flag and a matching input type, and there are regression tests for this; it does not tap blindly by coordinates, and it does not read the control's text.

`DeviceAccessSectionTest` passed on the real device: confirmation by entering twice, the save conditions, and not showing the entered value after saving. The test used only mock data in a separate cache and did not overwrite the real configuration. On the first run the test page did not come to the foreground; after terminating it, it was rerun with the dev build in the foreground, and the result was OK (1 test). The test package was removed after verification.

## Parts explicitly not verified

- The real-device verification used the user's existing PIN; the phone's screen lock type was not changed. So the no-password/swipe and password scenarios are covered by automated tests but have not yet been verified separately by switching on that real device.
- Passwords support 4–64 printable ASCII characters, and PINs 4–16 digits; patterns, SIM PINs and unknown vendor credential pages are not supported.
- Starting the existing Mika MCP after a reboot but before the first unlock is not supported.
- The real-device record above predates the change "credential key presses are injected only into the SystemUI window" (`ShellService.injectTo`); after this change, PIN unlock needs to be rerun on a real device, and it must be verified that when another window is on top of the lock screen, `input_failed` is returned and nothing is typed.
- A wrong PIN was not deliberately submitted on the real device; stopping retries after a failure is checked by automated tests.
- The existing payment/confirmation policy of tasks was not changed, and no model was configured and no outward app task was run for this verification.

For the steps on the phone, see [Computer connection guide](../mcp.en.md).

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
