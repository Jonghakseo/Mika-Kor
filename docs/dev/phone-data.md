# Reading and writing phone data directly (phonedata)

Without opening an app, the model reads and writes Android's own data directly: SMS, call log, contacts, calendar, health (Health Connect), photos/files, the notification shade, the clipboard, device status, location, screen time, installed apps and system settings; it can also flip toggles, manage apps and send SMS.

## Tools

| Tool | Risk | What it does |
|---|---|---|
| `phone_data_read` | Read-only | `kind` picks one category: sms, sms_thread, call_log, contacts, contact, calendar, health, media, clipboard, device_status, location, app_usage, app_storage, apps, system_setting, notifications, system_audio |
| `phone_data_write` | Write | sms_insert / sms_mark_read / sms_delete, call_log_delete, contact_save / contact_delete, calendar_save / calendar_delete, health_write, clipboard, system_setting, toggle (wifi, bluetooth, mobile_data, airplane, location, nfc, dnd, auto_rotate), app (force_stop, clear_data, disable, enable, uninstall, grant, revoke), screen |
| `sms_send` | Write | Sends SMS with SmsManager and waits for the system's sent receipt, for at most 30 seconds |

- Deleting, uninstalling, clearing data and sending SMS always ask the user first; their approval level is Irreversible. The level of the other write operations is Change.
- Every write result carries read-back fields: `before` / `after` / `expected`, `changed`, `verified`, and `state_change_unconfirmed`, from which the model judges whether the change actually took effect.
- Verification codes are not masked; when reading `kind=sms`, the model just sets `from` to a few minutes ago.
- When `from` or `to` is only a date, it is interpreted in the phone's time zone: `from` starts at 0:00 that day, and `to` runs to the end of that day (`parseTimeEnd`). With `from` and `to` set to the same day, you read that whole day. Values with a time and timestamps are taken as is (those without a time zone are still interpreted in the phone's time zone).

## Notifications and system audio

- `kind=notifications` reads the notifications currently in the notification shade. When notification access is connected, it reads from the listener service, regardless of whether Proactive is turned on; when it is not connected, the built-in helper runs `dumpsys notification --noredact` to read them.
- `kind=system_audio` records the sound the phone is playing, with `seconds` from 1 to 600. The built-in helper, with the shell identity, asks the media_projection service for a projection (no dialog pops up) and records with AudioPlaybackCapture, while the speaker keeps playing as usual; when it cannot get a projection, it falls back to REMOTE_SUBMIX, and the speaker may be silent during recording. On a real Honor device with Android 14, the shell does not have MANAGE_MEDIA_PROJECTION, so it takes the REMOTE_SUBMIX path.
  - The recorded WAV is stored in "Music/Mika"; the model copies it into the workspace with copy_device_file and then hands it to audio_transcribe for transcription.
  - Apps that declare they must not be recorded (allowAudioPlaybackCapture=false) cannot have their sound recorded.

## Permissions: an enhancement, never a regression

- The manifest declares the required permissions (READ_SMS, SEND_SMS, call log, contacts, location, media, MANAGE_EXTERNAL_STORAGE, PACKAGE_USAGE_STATS, WRITE_SETTINGS, QUERY_ALL_PACKAGES, health.*).
- Before every call, `ShellBroker.ensure` has the built-in helper (the shell identity from Wireless debugging or Shizuku) fill in missing permissions with `pm grant` or `appops set`. Once granted, later calls no longer go through the helper.
- Settings > Phone control > Phone data > "Grant all at once" grants everything in one go and shows which groups were not granted.
- What the standard APIs cannot write is done by the helper with the shell identity instead, for example writing to the SMS database when Mika is not the default SMS app, `settings put`, `svc`, `pm`, `cmd`, `dumpsys notification`.
- When a permission cannot be granted and the helper is not available either, `permission_missing` / `shell_unavailable` is returned truthfully. The model then goes on operating the app's UI as before. None of the existing tools (phone_add_calendar_event, phone_system_command, notices_read, SMS login) was changed.

## Code

- core: `core/cap/phonedata/PhoneData.kt`, which contains the tools, PhoneDataPort and the capability description; the prompts are in `prompts/{tools,entries,capabilities}/phone*`.
- app: `cap/phonedata/`, where AndroidPhoneData does the dispatching, ShellBroker handles granting, and CommsData, CalendarData, HealthData, DeviceData and NotificationData each handle one category of data.
- Health data goes through Health Connect, which ships with Android 14, with no added dependency. The permission rationale page uses the activity-alias `.HealthPermissionsRationale`. When a vendor keeps its data only in its own app, the result is empty, and the model opens that app instead.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
