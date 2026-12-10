# Default digital assistant

The user can choose Mika as the "default digital assistant" in Android's system settings. After that, long-pressing the power button / home button (or each vendor's gesture such as swiping up from a corner) brings up Mika, and the system hands over the current screen at the same time, without the floating capsule. This is an **extra entry point**: the capsule, "Ask about this screen" in the capsule's arc, hold to talk and the phone's built-in speech recognition all work as before, whether or not Mika is the default digital assistant.

## Components

- **Entry points** (`app/assist/`; the full names registered in the manifest must not change):
  - `MikaVoiceInteractionService`: the assistant service the system recognizes; it does nothing itself and is only a declaration (`res/xml/voice_interaction.xml`: session service, recognition service, `supportsAssist`; not brought up on the lock screen).
  - `MikaVoiceSessionService`: creates a new `AssistantSession` each time it is brought up.
  - `MikaRecognitionService`: a placeholder recognition service. Android requires the assistant to come with a recognition service as well, and when it is chosen as the assistant the system switches the "default voice recognition" to it too. It does not recognize anything and returns a client error directly.
- **Features** (`app/assistant/`):
  - `AssistantSession`: the session itself, drawn in the session window the system provides (no overlay permission needed); the UI is in `assistant/ui/AssistantPanel.kt`.
  - `AssistScreen`: turns the screen handed over by the system into a `CapturedScreen`, the same as the capsule's.
  - `AssistantRole` / `ui/AssistantRoleRow.kt`: that row in settings.

## After it is brought up

1. `onPrepareShow` checks whether the system is providing the screen structure (`SHOW_WITH_ASSIST`) and a screenshot (`SHOW_WITH_SCREENSHOT`) this time, and once both have arrived (or after waiting at most 2.5 seconds) it starts putting the screen together. When the user has turned off "Use text from screen / Use screenshot" in system settings, these two are not provided.
2. Putting it together (`AssistScreen.build`):
   - App: the `activityComponent` of the foreground window, or the package name the system provided if there is none; if it is Mika itself, no screen is attached.
   - Screenshot: if the system did not provide one, or it is almost entirely black (a protected page), it is treated as "can't see this screen", the same as when the capsule can't capture. The image is saved as JPEG.
   - Text: first the text and descriptions are taken level by level from `AssistStructure` and converted to absolute positions on screen (window offset + node position − parent node scroll), the center points are converted to 0–999, and password fields (input type or autofill hint is password) are only marked as a password without taking their text. The pure logic is in `core/screen/user/AssistScreenText.kt`, sharing `UserScreenText.lines` with the capsule.
   - When no text can be obtained (many apps don't fill in the structure), it reads the UI tree the way the capsule does (`MainScreenCapture.build`) if the accessibility service is on, and otherwise runs on-phone text recognition on the screenshot (at most 4 seconds).
   - When this app is not open to Mika (app access rules), the panel asks directly whether to allow it, with the same set of choices as the capsule.
3. Panel: a thumbnail labelled "The X screen will be sent", with "Don’t send" to tap. Below are the composer, the microphone and Send. A tap on the microphone dictates into the composer, holding it for about 300 ms is hold to talk and sends on release; dictation uses the same `CapsuleTalk` as the capsule, and the messages about permissions, the recognition service not responding and so on are the same ones the capsule uses.
4. Sending (`CapsuleController.handIn`, in `capsule/CapsuleHandIn.kt`): sends to the conversation in the card that `expand()` would expand (the card opened by the status shortcut in the arc, or by tapping the capsule when something is urgent), the same as sending a message with the screen attached via the screenshot button in that card (a steer while a task is running, an answer when Mika is asking you, and when idle it continues the most recent conversation or starts a new one). This differs from "Ask about this screen" in the arc: that one opens a new conversation when a task has not finished yet, and does not steer into that task. When the card is not taking input at this moment (takeover, confirming), the assistant path sends to the conversation that would be used when idle. When a screen is attached, the image is saved, access is re-checked and the message is assembled through `chat/UserScreenSend.kt`, and the capsule was changed to call it for this part too. When Mika is paused or learning a skill, it is blocked with the capsule's messages. After sending, the panel closes and a light toast says where it was sent.

## Relationship with speech recognition

Once chosen as the assistant, the system's "default voice recognition" becomes Mika's placeholder service. So that Mika's own dictation is not affected:

- Both `SystemSpeech.services` and `SpeechServiceMic` leave out Mika's own service.
- When the default recognition is Mika itself (`SystemSpeech.defaultIsSelf`, reading `voice_recognition_service` from `Settings.Secure`), `SystemSpeech.attempts` does not try the default entry point and instead tries by name the other services registered on the phone (even if there is only one), so the phone's built-in recognition still works as usual.
- Known limitation: when **other apps** use the system default recognition they fail outright, until the user switches the assistant back or picks another default recognition in the system.

## Settings

A "Default digital assistant" group at the bottom of the floating capsule settings page: it shows whether Mika is currently the assistant (`RoleManager.isRoleHeld(ROLE_ASSISTANT)`, re-checked when returning to the page), and tapping it opens the system's "Assist & voice input", or "Default apps" if that is not available, or else the main Settings page. Ordinary apps cannot request this role themselves; when the built-in helper (shell) is connected and the role is not set yet, there is an extra row "Set it with the built-in helper", which runs `cmd role add-role-holder android.app.role.ASSISTANT <package name>`, with the same effect as the user choosing it in the system.

## Not done

- Content that an app actively hands to the assistant (URLs, structured data) is not used.
- Not brought up on the lock screen; no hotword wake-up.
- The `voice-interaction-service` in the manifest has no attribute to switch "screen structure / screenshot" on or off separately; whether they are provided is decided by how it is brought up and by the system settings.

## Verification

```sh
adb shell cmd role add-role-holder android.app.role.ASSISTANT com.wangzan101.mika
adb shell cmd role get-role-holders android.app.role.ASSISTANT
adb shell cmd voiceinteraction show      # or long-press the power button / home button
adb shell cmd role remove-role-holder android.app.role.ASSISTANT com.wangzan101.mika
```

After removing it, the system's default voice recognition does not necessarily switch back to the original one automatically; pick it again in system settings when needed.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
