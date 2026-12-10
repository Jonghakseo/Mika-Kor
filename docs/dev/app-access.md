# App access

Settings > App access controls Mika's standard phone tools by package name. New apps and apps whose permission has never been set are allowed by default, including finance apps. AI classifies apps by their main purpose; classification and classification failures do not change permissions. "Recommended to block" only takes effect after the user applies a specific list, and does not automatically block similar apps installed later. Clones of the same package name and work profile copies share the rule.

Once an app is blocked, the standard phone tools refuse to read or operate it automatically and return `app_blocked`. Changing the permission while a task is running also affects subsequent calls. After the model receives `app_blocked` it first re-evaluates the route: if there is another app, a share target or a web path, it continues; when the target app is required, it tells the user that the app is blocked in "Settings > App access" and that they can allow it themselves, and does not finish with the raw error code. Both the answer and the error explanation use the language of the user's message. When the block list is empty, nothing is refused because of a missing package name; when the list is not empty and ownership cannot be confirmed, it waits briefly and reads once more, and if the target's ownership still cannot be confirmed it returns `app_access_unverified` without changing permissions; a corrupted permission file returns `app_access_unavailable`, which can be explicitly reset in settings; sensitive authorization screens return `app_access_protected` and are handed to the user to operate.

When the App access page opens, it only reads the list of apps on this phone and does not send the contents to a model. When the user taps "Refresh app list" and there are still unclassified apps, it first asks for confirmation that app names and package names will be sent to the configured AI model for risk classification; content inside the apps is not sent. "Recommended to block" only lists finance apps that are still allowed; they can be blocked one by one or all at once; apps already blocked do not appear again.

Page text follows the UI language. Category names are provided by the UI, and core stores no Chinese; classification reasons are written in the UI language, old reasons stay as is after a language change and are updated at the next reclassification. A category that was changed manually is not overwritten by AI, and the UI shows it as "用户选择" / "Set by you".

When the user actively shares the screen of a blocked app, they can choose:

- **Allow screen sharing only**: the user can actively share this app's screen from now on, while automatic reading and operation stay blocked; this can be revoked on the App access page.
- **Remove from blocked**: restores normal calls and continues this share.
- **Cancel sharing**: nothing is captured, nothing is shared, and permissions are not changed.

An active share includes the image and the text on the same screen. The source is checked before capture, and the permission is checked again after capture and before sending; with multiple windows, every app involved must be covered. "Remove from blocked" clears the separate sharing permission, so after the app is blocked again, sharing has to be allowed again.

When the list is empty, app access does nothing extra: it does not check windows, and no app access rules are added to the system prompt. When the list is not empty, reading the screen cross-checks against the window ownership carried by that screen read itself; when the window has not changed, an immediately following read reuses the result of the previous check (for at most 1 second).

When opening an app with `wait` to wait for another task to release it, the target is checked before waiting: a blocked app returns `app_blocked` immediately, without waiting for it. Waiting only looks at the occupancy registry, does not read the screen, and does not go through the window check.

## Limits

This feature only constrains the standard phone tools; shell commands, the sandbox and computer access (MCP) are not limited by this gate. Arbitrary Android shell and Linux commands keep their existing capabilities and CommandSteer behaviour. Scripts that call the standard phone tool are still subject to the gate; arbitrary commands themselves and file access under the same UID are not isolation targets of this version, so we cannot claim that app access rules hold against bypasses along these paths. The prompt asks the AI to respect a block decision, but it is not an enforced block on the shell.

Third-party apps may still launch a blocked app. The package name check stops the standard tools from following up, but cannot withdraw input already submitted to Android, and does not promise zero races between the check and the input. History records and content already sent to a model are not deleted retroactively. Recognizing an app that was uninstalled and reinstalled depends on refreshing the list, and is not a guarantee of identity isolation.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
