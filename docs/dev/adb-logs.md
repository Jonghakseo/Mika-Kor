# Reading full run logs on a USB-connected phone

`./gradlew :app:assembleLogs` builds the local inspection package `app-logs.apk`, with the display name
**Mika Logs** and package name `com.wangzan101.mika.logs`. It is signed with the local debug key,
installs side by side with official Mika, and does not overwrite the original app's conversations, keys or settings.

This build turns on Android `debuggable`, so a computer that has been authorized for USB debugging can
read this app's private directory via `adb run-as`; it does not change the access permissions of other apps.
Detailed traces are on by default and can also be turned off in Mika's settings. After a run ends, the existing debug build
logic also mirrors `run.json`, `events.jsonl` and screenshots to the external files directory `runs/`.

After installing and configuring the model and the phone helper, run a task once, then pull the records:

```sh
adb -s SERIAL install -r app/build/outputs/apk/logs/app-logs.apk
adb -s SERIAL shell run-as com.wangzan101.mika.logs ls files/runs
python3 tools/pull-logs.py --device SERIAL --output mika-logs.tar
```

An adb that is not on PATH can be specified with `--adb /absolute/path/to/adb`.
The archive only contains `files/runs` (summaries, tool arguments and results, screenshots) and
`no_backup/harness-traces` (the recorded detailed traces); it does not export model keys or the whole app data.
To get consistent records, export after the task has finished. Traces keep the existing redaction, length limits and storage quota,
and do not include the model's hidden thinking; requests and responses that were not recorded before the run cannot be recovered afterwards.

The official build and the local package have different signatures, so one cannot be installed directly over the other. This package also cannot read old tasks in the official build's private directory.
The debug flag, trace default and package name of other build types keep their existing configuration.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
