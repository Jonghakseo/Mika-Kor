# Compose real-device tests fail during input initialization

The first time the two test cases of [Personal Assistant reply copying #644](https://github.com/wangzan101/Mika/issues/644) ran, both reported `NoSuchMethodException: android.hardware.input.InputManager.getInstance` during the `Espresso.onIdle` initialization phase. No tap or long press had happened yet, so this result cannot be taken as a failure of the copy feature.

When diagnosing, check the Espresso version resolved by the **test APK**. The 3.5.0 pulled in indirectly by the Compose tests this time took an unusable reflection entry point on the SDK 37 real device; [the Espresso 3.7.0 release notes](https://developer.android.com/jetpack/androidx/releases/test#espresso-3.7.0) list a fix for this. Pin the fixed version only in `androidTestImplementation`, rebuild, install the test APK over the old one, and run the same test case again; there is no need to change the phone's hidden API policy.

Verified once: on the same SDK 37 device with the same Dev app, after replacing only the test package, `PersonalReplyCopyTest` went from two initialization failures to two passes, including the clipboard assertions for long press, drag selection, select all and copying the full text.

Applicability: the stack trace above appears before the test case runs. A different failure happens at **clipboard read-back** right after installing over the old version: on the same phone the clipboard (`ClipboardManager`) allows writes, but refuses reads because the test window has not yet gained focus, so the assertion gets null. After `PersonalReplyCopyTest` waits for `Activity.hasWindowFocus()`, a retest with "install over the old one → start the test immediately" passed. This timing problem has nothing to do with Espresso initialization; if text was read but the range is wrong, check the reply component's selection.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
