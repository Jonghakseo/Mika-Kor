# Mika project analysis: optimization directions and improvement plan (2026-12-07)

Scope: only the places where the project itself is incomplete, not done well enough or not adapted well enough; no new features or new directions. Based on commit `b5139e0e3` (0.1.56).

Method: read the code and open issues along six directions (engineering infrastructure and tests, core runtime, device model adaptation, UI and localization, peripheral capabilities, storage and background). Key items were spot-checked and match the code. Nothing was run on a real device and no build was run; items marked "speculative" need a real device or data to confirm.

Path abbreviations: `A/` = `app/src/main/java/com/wangzan101/mika/`, `C/` = `core/src/main/kotlin/com/wangzan101/mika/core/`.

Effort: small = within half a day, medium = one to three days, large = about a week.

## Overall assessment

Parts with a solid foundation that need no further investment:

- The amount of unit test code is close to 1:1 with the main code (core has 654 source files against 561 test files, app 1040 against 627); CI runs four jobs in parallel in about 10 minutes.
- Translations for 13 languages are complete (5077 strings, 0 missing), and plural forms and RTL are correct.
- Writes almost all go through atomic writes (`C/workspace/AtomicFiles.kt`), and files that read as corrupt are quarantined.
- Tablets, foldables, edge-to-edge, predictive back and dark mode are all handled; foreground service types are complete; native libraries are 16KB-aligned.
- The four adapters for conversation models have almost no special cases by model name; capabilities go through the shared `Capabilities`.
- There are no TODOs or FIXMEs in the main code, and no placeholder items in the UI.

The weak spots are concentrated in four places: the published package and the release process, the failure paths of model calls, two kinds of device adaptation (lock screen and input injection), and inconsistencies in peripheral capabilities such as channels and voice.

## First batch: urgent, small changes

| # | Problem | Location | Approach | Effort |
|---|---|---|---|---|
| 1 | In realtime voice calls, all tool calls are rejected (#1192) | `A/calls/VolcRealtimeClient.kt:479,733,537` | See 6.1 | Medium |
| 2 | The OpenAI read-aloud model is retired on 2027-01-06 (#1097) | `A/voice/model/ProviderVoiceOffers.kt:74`, `VoiceVendors.kt:212` | See 6.2 | Small to medium |
| 3 | The release docs are outdated; following them ships a debug-signed package | `.github/CONTRIBUTING.md:79`, `CONTRIBUTING.zh-CN.md:79` | See 1.3 | Small |
| 4 | With the Anthropic protocol and thinking off, the output limit is hard-coded at 4096 | `C/model/AnthropicModel.kt:64,384` | See 2.1 | Medium |
| 5 | One bad frame in the stream ends the whole task | `C/model/ModelError.kt:103` | See 2.2 | Small |
| 6 | When unlocking fails on a channel other than WeChat, the message says "check the WeChat settings" | `A/task/RunPhoneStage.kt:318` | Pass the channel name as a parameter in the text | Small |
| 7 | A backup over 128MB cannot be exported at all | `A/backup/BackupEngine.kt:122,126` | First exclude `runs/*/screens` and `personal/replays` | Small |
| 8 | Two APK workflows point to a deleted branch; five Python tests are not in CI | `.github/workflows/test-apk.yml`, `mika-test-apk.yml`, `ci.yml:63-73` | Delete one and keep only the manual trigger on the other; hook the tests into the cli job | Small |

## 1. Release package and engineering infrastructure

### 1.1 R8 is not enabled for the release package

- Evidence: `app/build.gradle.kts` contains no `minify`, `shrink` or `proguard`. The arm64 release package is 144,424,394 bytes, of which dex is 58.7MB (stored uncompressed), rootfs 60.7MB, sherpa 9.3MB and resources.arsc 7.3MB. The dex holds 46,228 classes, 23,563 of them Mika's own.
- Impact: downloads and in-app updates are both 144MB; Compose gets no R8 optimization either.
- Approach: turn on `isMinifyEnabled` and `isShrinkResources` for `release`, and add `app/proguard-rules.pro` (kotlinx.serialization, protobuf-lite, Shizuku, AIDL, sherpa JNI, ML Kit). Run a regression on a real device with the `perf` package first. Add one `assemblePerf` to the CI app job; at present CI does not compile the release variant at all.
- Effort: medium. How much it saves is speculative; dex is estimated to shrink by more than half.

### 1.2 Large files go straight into git

- Evidence: `app/src/main/assets/runtime/rootfs.tar.xz` has 6 historical versions (growing from 31MB to 60.7MB); `.git` is 470MB; `app/libs/sherpa-onnx-2.0.3-static.aar` is 40MB; there is no LFS. The comment at `ci.yml:101` still says "the 31MB rootfs".
- Impact: every rebuild of the runtime environment adds another 60MB; `pipx install git+…#subdirectory=companions/mika`, which installs a pure-Python CLI, also has to pull all of this.
- Approach: at build time, download from GitHub Release according to `tools/sandbox/sources.lock` or a checksum, and cache it. Offline voice packs already do the same (`tools/voice-models/publish.py`).
- Effort: medium.

### 1.3 Release process

- `.github/CONTRIBUTING.md:79` and the Chinese version still say "build the release package with the `perf` build type"; in fact this has changed to `assembleRelease` plus the release key (`docs/dev/release.md`). Following the old docs ships a debug-signed package that existing users cannot upgrade over.
- The `release.py` and `test_release.py` used for releases live in `.claude/skills/mika-release/`, but `.gitignore` ignores `.claude/`, so they exist on only one machine and the tests are not in CI.
- Approach: move the script and tests to `tools/release/`, and have the skill keep only the judgment and call the script; point the steps in `release.md` to the script; delete that section of CONTRIBUTING and replace it with one sentence pointing to `release.md`.
- Effort: small.

### 1.4 Installation blocked (#1085, #1051)

- Evidence: both issues report versions 0.1.52 and 0.1.53, with no labels and no replies. 0.1.54 and earlier were signed with the debug certificate; only 0.1.55 switched to the release key. The manifest declares SMS permissions, the accessibility service and notification listening at the same time. The FAQ and README say nothing about this.
- Approach: ask the reporters to retry with 0.1.55 or later, to confirm whether the debug certificate is the main cause; add "when it is blocked, use `adb install` from a computer" to the Chinese and English FAQ and to the release notes template; appeal to Play Protect with a package signed with the release key (an external submission, done by the maintainer personally).
- Effort: small. The specific reason for the blocking is speculative.

### 1.5 Dependencies are somewhat old, with no automatic updates

- Evidence (`gradle/libs.versions.toml`): AGP 8.7.3 (the highest officially supported compileSdk is 35, the project uses 36), Compose BOM 2024.12.01, activity-compose 1.9.3, serialization-json 1.7.3, okhttp 4.12.0, Gradle 8.11.1. `app/build.gradle.kts` already has one patch for the old BOM. There is no dependabot or renovate.
- Approach: manually upgrade AGP, Gradle and the Compose BOM once; add `dependabot.yml` (gradle and github-actions, weekly, merged in groups). Leave okhttp 5 for later.
- Effort: medium.

### 1.6 Device tests are compiled but not run

- Evidence: `ci.yml:101-103` only runs `compileDebugAndroidTestKotlin`. androidTest has 208 files and 31,204 lines in total, of which about 101 are pure UI tests of the `createComposeRule` kind. In the last 30 days, 199 commits touched androidTest.
- Approach: add an emulator job (API 34 or 35) that runs only the Compose tests under `*/ui/*`, excluding real-device cases by annotation. Start by running it nightly or only on main.
- Effort: medium. The first run may expose a batch of cases that no longer work (speculative).

### 1.7 CI does not run Lint

- Evidence: none of the four workflows contains `lint`; `app/lint.xml` turns off only one rule.
- Approach: add `:app:lintDebug` to the app job, generating `lint-baseline.xml` first to freeze the existing issues. Don't add detekt or ktlint for now.
- Effort: small.

### 1.8 Other

- **Tests using real time**: `StepTimerTest.kt:16-34`, `LegacySseMcpClientTest.kt:219,251` (sleeps 10 seconds), `NoticeFeedDispatcherTest.kt:300`, `RemoteConversationReaderTest.kt:28`. Change only these four places to inject a clock. Small.
- **Packages with few tests**: in app, `teach` (8 files against 1 test), `skills`, `telegram`, `slack`, `discord`, `assistant` (0); in core, `general`, `export`, `assembly`. The three channel packages share the same structure, so write one shared set of channel contract tests. Medium.
- **Evals leave no record of results**: `eval/README.md` says results do not go into the repository, and no summary of any run can be found in docs. Add a numbers-only ledger under `eval/` (date, commit, model, number passed, duration, cost). Small.
- **Companion program versions**: the version of `companions/mika` is fixed at 0.1.0 and written in two places; the CLI is tested only on ubuntu with Python 3.12, yet claims support for 3.10 and Windows; the relay has no version and no prebuilt image. Make the version single-sourced, and merge the CLI tests into the feishu matrix. Medium.
- **Issue templates**: there is only `device-report.yml`, no bug template and no `config.yml`. Empty reports such as #1180 and #293 cannot be stopped. Small.
- **Repository hygiene**: `docs/design/prototypes` is 98MB; `openspec/` has 109 files and 6.7MB and has not been touched since 11-25; `docs/dev/` contains dated one-off documents (two triage docs, `flashphone-*`, `miniapps-acceptance-*`); `docs/backup-export-import.en.md` and `docs/granted-folders.en.md` lack a matching Chinese/English pair. Small.

## 2. Core runtime

### 2.1 The model's "max output" is not modelled

- Evidence: `C/model/AnthropicModel.kt:64,383-385`, `DEFAULT_MAX_TOKENS = 4096` when thinking is off. In tasks `maxOutputTokens` is null; only the connection test passes a value. `OpenAiCompatModel` and Gemini send no limit. `models/catalog.json` has only four fields per model: c, r, t, v. `C/agent/AgentLoop.kt:622-628`: three truncated tool calls in a row end the task.
- Impact: with the Anthropic protocol and thinking off, long answers and tool calls with large arguments (writing files, saving mini apps) get truncated and the task fails. Other protocols rely on the server's default, so behaviour varies by provider.
- Approach: add a "max output" field to the catalog, and have the four adapters take it from one place; the output reserve in `ContextLimits` uses the same number; cover the side calls (intent check, outcome judgment, summaries) as well.
- Effort: medium.

### 2.2 Response parse failures are not retried and do not switch to the fallback

- Evidence: `transient` in `C/model/ModelError.kt:103-108` covers only rate limiting, network, dropped streams, 5xx and unreachable proxy. `BadResponse` ("流式响应不是合法 JSON" (the streaming response is not valid JSON), "流式响应没有内容" (the streaming response has no content)) is not among them. `AgentLoop.kt:559-565` ends on any model exception.
- Approach: classify format errors in the stream and empty streams as retryable, and switch to the fallback once retries are exhausted. A deterministic format mismatch in a non-streaming response is still not retried. Change all four adapters together.
- Effort: small.

### 2.3 Content read before compaction is lost

- Evidence: `C/agent/ContextCompressor.kt:285-295` keeps only one line per step, with the action and its outcome; at `:212` the model's text is not kept. `C/agent/HistoryPruner.kt:38,157` writes `obsIds`, but nothing consumes them. `structuredCompaction = false` at `SpeedFlags.kt:11`, and its `FACT_KEYS` hold only currentApp, url and path.
- Impact: in long tasks such as collecting page by page, comparing prices or compiling lists, after compaction the model either reads again or makes things up from memory.
- Approach: when folding, keep the key points each step read, within a budget, or provide a read-only tool that fetches the original text by `obsIds`. Once `structuredCompaction` is completed, turn it on by default, or delete it.
- Effort: medium.

### 2.4 Of parallel tool calls, only the first is executed

- Evidence: `C/agent/AgentLoop.kt:119-120`; `C/agent/ReplyCalls.kt:32-40` answers the rest with `parallel_tool_call_skipped`. Neither `parallel_tool_calls` nor `disable_parallel_tool_use` can be found in core.
- Impact: when a model sends read-only calls in parallel by default, every time it wastes a round of output and sends them again.
- Approach: first, send the parameter that turns off parallel calls on the protocols that support it (small); better, execute read-only calls that don't occupy the screen side by side within the same turn (medium).

### 2.5 "Content refused" is handled inconsistently

- Evidence: `GeminiModel.kt:338-343` throws `ContentRefused` for non-streaming, while `:412-416` for streaming falls through to `Other`. `content_filter` in `OpenAiCompatModel` and `refusal` in `AnthropicModel` both fall through to `Other`, which becomes an empty reply and one more retry.
- Approach: map the streaming and non-streaming paths of all four adapters uniformly to `ContentRefused`.
- Effort: small.

### 2.6 Fallback has two implementations

- Evidence: `C/agent/FallbackChatModel.kt:20-74` is used by the front desk and only switches to the next model, with no retry and no waiting on rate limits; `A/frontdesk/DeskModel.kt:40-44` doesn't even have this layer when there is only one model.
- Impact: a front desk conversation reports an error on a single 429, while the same error inside a task is retried.
- Approach: extract "retry transient errors plus switch to the fallback" from `ModelCaller` into a shared wrapper.
- Effort: medium.

### 2.7 Too many model calls outside the main loop

- Evidence: `AgentLoop.kt:577-592` makes an extra intent check before the first tool call that is not a lookup, and when it judges the message to be discussion, asks the main model again without tools; `A/task/RunTeardown.kt:114-117` judges every successful outcome, even pure Q&A.
- Approach: judge the outcome only when the task actually took action; when the judgment changes to discussion, reuse the text from the first reply.
- Effort: small to medium. The share of cost has not been quantified.

### 2.8 Dead code and half-wired code

- `C/model/CircuitBreaker.kt` (about 141 lines) is not referenced anywhere in the main code.
- Since `reviewFinalAnswer = false`, `C/safety/verify/Verifier.kt` (317 lines), `C/agent/AnswerReview.kt` and the second half of `AgentLoopFinish.conclude` cannot be reached in the product, and `Verifier(` is constructed only in tests. `Grounding` and `EvidenceLedger` are still in use.
- Approach: delete them, or put them in the roadmap as items to restore and state the conditions for restoring them. Small.

### 2.9 Other

- **Invalid tool argument JSON in history**: Anthropic and Gemini replace it with `{}`, while OpenAI-compatible and Responses pass it back as is, which on providers with strict validation may make every later request fail with 400 (speculative). Fix it once, uniformly, before it reaches the adapters. Small.
- **Task cost is implemented only for DeepSeek**: `C/model/usage/DeepSeekPricing.kt`; the field in `RunEvent.kt:271` and `RunMetrics.kt:67` is called `deepSeekCost`. Change it to a general "price list plus usage". Medium.
- **A single model action has no overall time limit**: `actionCapMs = null` at `C/action/Origin.kt:75,80`. Give it a generous value; the timeout text already exists. Small.
- **The whole context estimate is recomputed on every attempt**: `ModelCaller.attemptMember`. Cache the system prompt and tool table by content. Small; the time cost has not been measured.
- **When a light model reply is rejected, the whole call is discarded**: adapt based on the rejection rate within the run. Small; first compute the rejection rate from run records.
- **Structure**: the `AgentLoop` constructor has more than 40 parameters; `A/task/TaskRun.kt:649` has already been forced by the ART verifier to split functions. Gather the parameters into a few groups by responsibility. Medium.

## 3. Device model and system version adaptation

Open issues grouped by root cause:

| Root cause | Issue | Notes |
|---|---|---|
| The shell identity is downgraded by the debugging security switch | #1107, earlier #622, #789, #278, #430 | The back key failing, recovery permissions failing to be granted, and writing secure settings failing are the same kind |
| Recognizing the screen lock credential page | #1083, earlier #307, #453, #570, #337, #834, #881, #1055 | Each time one more rule is added for one system |
| Call audio held by the system | #870 | Currently only a notice after the fact |
| Not enough information in reports | #283, #291, #293, #80, #1180 | #1180 and #293 are actually not compatibility problems |

### 3.1 Key injection refused by the system is not recognized

- Evidence: `A/cap/phone/shell/ShellInputOps.kt:36-45` catches all exceptions and only logs them, without telling "refused" apart from "no window to receive it". #789 contains the original text `SecurityException … requires INJECT_EVENTS`. `A/cap/phone/a11y/ScreenActions.kt:155-162` gives the back key only two levels of fallback. `A/cap/phone/setup/ShellGrantHints.kt:17-22` already knows the switches on Xiaomi-family and OPPO-family phones, but uses them only when granting the recovery permissions fails. `docs/setup-guide.en.md` does not mention these two switches.
- Impact: the back key, `phone_press_key`, paced swipes and pasting into custom-drawn input fields all go through injection. Taps and ordinary swipes have accessibility gestures as a catch-all, so the self-check only sees back failing.
- Approach: the helper reports injection refusal back as a separate kind of result; the self-check and `phone_diagnose` say so plainly; once the helper is up, probe once, and if it is refused, give a "turn on the debugging security switch" step on the settings page. For brand adaptation, reuse the table in `ShellGrantHints` and add the vivo family and others; give a generic hint for brands it can't recognize.
- Effort: medium. The root cause is speculative (the evidence is fairly strong); first compare with that option on and off on a Xiaomi phone. The two earlier rounds of fixes based on the "key routing" hypothesis didn't solve it.

### 3.2 The lock screen does not support patterns, and recognition hard-codes resource names

- Evidence: `A/device/KeyguardFields.kt:14` only accepts the `com.android.systemui:id/` prefix; `CredentialKind` in `C/device/DeviceAccess.kt:13` has only Pin and Password.
- Impact: on phones locked with a pattern, scheduled tasks and remote tasks always end with `unsupported_keyguard` while the screen is locked.
- Approach: add patterns (inject one stroke targeted at SystemUI's pattern area). Change recognition from the resource name prefix to a set of generic features: "package of the lock screen's focused window, the password flag, the geometry of the numeric keypad", with resource names only as a bonus. On pages that put biometrics first, known per-system entry points can be given for the switch-over button.
- Effort: medium to large. The user in #1083 also mentioned that "after the update the lock screen doesn't unlock at all", which may be a recent regression; follow it up separately.

### 3.3 Running while locked is unavailable on Android 12, and the UI does not explain it

- Evidence: `A/cap/phone/shell/ShellService.kt:740-752` does not set the trusted display flag below Android 13; `A/device/AndroidDeviceAccess.kt:55,92,186` returns `api_below_33` for unlocking; `A/device/ui/DeviceAccessSection.kt` and `A/task/ui/ScreenOffSetup.kt` have no version check.
- Approach: depending on the system version, state plainly "This phone can't run while locked", and don't let the user save credentials that can't be used; add the difference to the FAQ.
- Effort: small.

### 3.4 Vendor detection is scattered, with no device profile layer

- Evidence: `DeveloperOptionsProfiles.kt`, `ShellGrantHints.kt:25`, `A/calls/CallAudioConflicts.kt:15,35` and `A/voice/SystemSpeech.kt:152` each maintain their own list along the lines of `xiaomi/redmi/poco`; core has no device profile layer. The header of the self-check report has only the manufacturer, model and Android version, without the name and version of the system skin, although `DeveloperOptionsProfiles.kt:97-140` can already read them.
- Approach: put a pure-logic `DeviceProfile` under `C/device/` (vendor family, system skin name, major version), which is `Generic` when nothing is recognized. Change all of the places above to look it up, and add one ROM line each to the self-check and the diagnostic info.
- Effort: medium.

### 3.5 Vendor background restrictions

- Evidence: the whole repository has only one generic hint (`capsule_settings_background`); for the battery, only the stock allowlist is checked. On systems with their own background management, the self-check's "permissions" item passes, while the process, the boot broadcast and alarms can still be blocked.
- Approach: infer it from the results. If, at the first start after boot, the boot broadcast turns out not to have run, or alarms fire much later than scheduled, judge it as "background restricted by the system" and give guidance. Per vendor, jump to the "auto-start, background running" settings page, falling back to the app info page if that can't be opened.
- Effort: medium.

### 3.6 Self-check

- Three items are missing: the injection channel, the recovery capability (whether `WRITE_SECURE_SETTINGS` has taken effect), and whether the screen lock type is within the supported range.
- Not enough failure detail: actions only reports "back failed", and the actual channel is only in the helper's logcat; a virtual display failure only reports the exception class name; the back test runs right after the Chinese input test and is disturbed by the input method's state.
- When no trusted display is available (falling back to an ordinary virtual display), the user is not told: the self-check's "Virtual display" item should state `trusted yes/no` directly.
- About 130 hidden-API reflections in the helper each have their own fallback, with no summary: maintain a capability table (available, using the backup path, unavailable) that the self-check and diagnostics output.
- Effort: small to medium per item.

### 3.7 Other

- **The virtual display size is taken from the main screen at the moment the display is created**: `A/task/PhoneRuntime.kt:278-281`. If the phone is held landscape when the task starts, portrait apps on Android 12 and 13 are stretched to landscape; when a foldable is unfolded, the app uses the large-screen layout, which does not match the learned paths. Normalise the display size to portrait at creation, and default to phone proportions on large-screen devices. Medium; the effect on success rate is a guess.
- **Huawei and HarmonyOS 4 have no Wireless debugging entry point**: `DeveloperOptionsProfiles.kt:139` falls back to the aosp profile, and the computer start card only appears after 45 seconds. When the toggle cannot be found, offer the two paths (computer start and Shizuku) immediately. Small to medium.
- **The version range of the Developer options assistance is hard-coded**: `DeveloperOptionsProfiles.kt:108-134`; a new major version automatically loses the assistance, and OxygenOS has none at all. Beyond the range, first try the profile of the nearest version. Small.
- **Call audio conflicts are only recognized for Xiaomi**: `A/calls/CallAudioConflicts.kt:13-16`. On failure, split "uplink device is empty" and "occupied" into two conclusions, and switch to redirect mode automatically for the former; move the "one-way" judgment forward to the step that confirms two-way audio. Medium.
- **Non-arm64 devices download the wrong package**: the README and release notes list the universal package first. Small.

Current state of brand-specific adaptation:

| Brand / system | Developer options guidance | Debugging security toggle hint | Call audio hint | Background guidance |
|---|---|---|---|---|
| Stock Android, Pixel | Yes | Generic | Generic | None |
| Xiaomi, Redmi, POCO | Yes | Yes | Yes | None |
| OPPO, OnePlus, realme | Yes (none on OxygenOS) | Yes | Generic | None |
| vivo, iQOO | Yes | None | Generic | None |
| Honor | Yes | None | Generic | None |
| Samsung | Yes | None | Generic | None |
| Huawei, HarmonyOS 4 | None | None | Generic | None |
| ZTE, nubia, Meizu, Motorola, Transsion and others | None | None | Generic | None |

## 4. Diagnosability, storage and background

### 4.1 No crash records

- Evidence: a search of the whole repository finds no `UncaughtExceptionHandler` and no `ApplicationExitInfo`. The entry points that are started again automatically are channel keep-alive, MCP, incoming-call standby (all `START_STICKY`), accessibility service rebinding and helper start; only the helper side has rate limiting.
- Approach: install a global handler that writes the stack trace to `files/crash/`; at startup read `getHistoricalProcessExitReasons` to add ANRs, native crashes and low-memory kills; count with the same record, and on repeated crashes within a short time skip `channels.ensureRunning`, `proactive.start` and `mcp.ensureRunning`; and feed it into `DiagnosticsCollector`. This also fills the gap in known issue no. 2 of the roadmap.
- Effort: small to medium.

### 4.2 Users of the release build cannot export the record of a failed task

- Evidence: `A/task/ui/RunTimelineScreen.kt:213` only has "Export usage records"; `mirrorToExternal` is only in DEBUG; `tools/pull-logs.py` can only read the separately installed logs package; diagnostics only include a summary of the last 3 runs.
- Approach: add "Export this run record" to "See how it went", reusing `RunStore.copyTo` and the redaction in `C/remote/RunRecordExport.kt`, packed into a zip and sent through the system share sheet.
- Effort: medium.

### 4.3 Failures are silently swallowed, and logs only go to logcat

- Evidence: 1548 `runCatching` sites, 321 of which do not look at the result; all 399 `Log.*` sites only go to logcat; there is no file log.
- Approach: do not change them one by one. Add an in-process ring log that periodically persists the most recent few hundred warnings and errors to `files/logs/`, and carry it along with exports and diagnostics.
- Effort: small.

### 4.4 Backup

- **128MB limit, and everything goes into memory**: `A/backup/BackupEngine.kt:126,173,196,448`; import also reads the whole ZIP into a byte array. First exclude large regenerable directories (item 7 of the first batch), then switch to per-file streaming. Medium.
- **Import ignores the app version**: the manifest records `appVersionCode`, but import does not use it. If it is higher than the current version, refuse and tell the user to upgrade first. Small.
- **Gaps in scope**: `app_webview` (sign-in state of the built-in browser) and `databases/` are not backed up, and the docs do not say so. Add a sentence explaining this. Small.
- **Encrypted files are registered in two hand-maintained tables** (`BackupEngine.kt:96-119`, `BackupPrefs.kt:41-68`); a new encrypted store that is not registered will go into the package as ciphertext. Add a unit test that checks the set of Keystore aliases. Small.
- **Background writers are not stopped after a restore**, and may write the old data back (a guess). End the process directly after a successful import. Small.

### 4.5 Growing data volume will inevitably slow things down

- **The conversation list is rescanned in full**: `A/chat/ConversationStore.kt:174-198` lists the directory every time and reads about 8 side files per conversation, holding the lock throughout; `A/chat/ui/ChatWithDrawer.kt:255` triggers it on any conversation write. The same cause also applies to `CapsuleThreadOps.kt:37`, `ChatConversationOps.kt:106,269`, `ProjectDeleter.kt:70`, and `ConversationStore.kt:512,603,384,987`. Approach: maintain an in-process summary table in the store, updated in place by write operations. Medium.
- **The delivery and subtask ledgers only grow**: `A/task/FileOutboxStore.kt:86` and `FileChildRunStore.kt:23` rewrite the whole file and fsync on every state change; the run ledger already fixed the same kind of problem with `retainRecent` (`FileRunStateStore.kt:128`). Apply the same function. Small.
- **Every change to a single conversation reads and writes the whole file**: `ConversationStore.kt:900-918,946`; reading and writing use two hand-written field tables (about 30 fields), with no version number. First replace the two hand-written tables with a single `@Serializable` codec. Medium.
- **Run records are only kept as "the last 30"**: `A/record/RunStore.kt:51`. Users with many channel messages roll them off within a day, while users with many phone tasks may reach hundreds of MB. Change to keeping whichever is wider of a day count and a run count, plus a byte limit, using the same quota scheme as Trace. Small.

### 4.6 Other

- **No storage usage overview and no unified cleanup entry point**: each sandbox workspace has a 4GiB limit, and WebView data can only be cleared inside the built-in browser. Add a per-directory total list to the "Backup & data" page, each item paired with an existing cleanup action. Medium.
- **Auxiliary services are not resumed automatically after an app update**: the manifest has no `MY_PACKAGE_REPLACED`. Add it to the same receiver and take the same path as boot. Small; the actual impact needs verification on a real device.
- **Cold start is not measured**: `A/MikaApp.kt:760-813` has a chain of synchronous disk reads and decryptions on the main thread. Add measurement first, and decide which items to move once there is data; `sharedDrafts.cleanup()` can be moved straight into the existing IO block. Small.
- **Channel listening has no CPU wake lock with the screen off** (a guess): add it to the real-device verification checklist first.

Summary of where data is stored:

| Data | Location | Format | Backed up | Cleanup |
|---|---|---|---|---|
| Conversations | `files/conversations/` | Plaintext JSON plus about 12 kinds of side files | Yes | Deleted by the user |
| Providers and keys | `files/settings/` | JSON, keys AES-GCM | Yes | None |
| Other settings | about 40 in `shared_prefs/` | XML | Yes | None |
| Memory, profile | `files/memory/` | Whole-file AES-GCM | Yes | Cleared in Settings |
| Run records | `files/runs/<id>/` | JSON, JSONL, JPEG | Yes | Last 30 |
| Run, delivery and subtask ledgers | `files/*-v3.json` | JSON, rewritten whole | Yes | runs keeps 500 entries; the other two none |
| Detailed Trace | `no_backup/harness-traces` | protobuf | No | 100MiB quota |
| Mini apps | `files/miniapps/` | Files plus SQLite | Yes | Deleted by the user |
| Computer task inbox | `databases/` | SQLite | No | By time and count |
| Sandbox | `files/sandbox/` | Files | No | 4GiB limit per workspace |
| Offline voice packs | `files/voice-models/` | Model files | No | Managed in Settings |
| WebView data | `app_webview/` | Chromium | No | Cleared in the built-in browser |

## 5. UI and localization

### 5.1 Task failure reasons are Chinese hard-coded in core

- Evidence: `C/agent/StopRules.kt` has `TaskState.Failed("中文…")` in many places; `C/model/ModelError.kt` has 16 Chinese messages. `A/chat/ui/ChatReduce.kt:111` puts them into the failed state as is, and `ChatCards.kt:178` displays them directly. `A/task/TaskFailureCopy.kt` only recognizes one, `FailureCode.ModelRateLimited`; for the rest, `null -> return state`.
- Impact: in the 12 non-Chinese UI languages, the failure card, the floating capsule and the front desk result are all in Chinese.
- Approach: add every case of StopRules and ModelError to the `FailureCode` enum (with parameters), and replace them uniformly in `localizeTaskFailure`.
- Effort: medium.

### 5.2 Action feedback and end reasons of AI calls

- Evidence: about 208 lines of Chinese under `A/calls/` sit in `ok()`, `fail()`, `report()` and `CallProblem()`; `A/calls/ui/CallSettingsScreen.kt:468,339` displays them directly. Only 10 constants in the call log switch language. `A/personal/PersonalRuntime.kt:44-83` is the same kind.
- Approach: results carry a resource id or an enum code plus parameters; records store the code, not the text, and old records fall back to the existing constants.
- Effort: medium to large, mechanical.

### 5.3 Four ways of getting UI text coexist

- Evidence: the proper way is `stringResource` and `tr()`; there are also `A/ui/ToolLabels.kt:21` (about 120 entries of "Chinese label to resource"), `localizedCallResult` and `PersonalSystemText`. Three of them use "the original Chinese text as the key", so if core changes a single punctuation mark, the UI falls back to Chinese.
- Approach: core provides stable keys (tool names, enum codes), app looks up resources by key, and the original Chinese text is only the last resort. Do this together with 5.1 and 5.2.
- Effort: medium.

### 5.4 Other

- **The description on the open-source licenses page is hard-coded Chinese**: `A/about/ui/LicensesScreen.kt:36-42`. Move it into `strings_about.xml`. Small.
- **The skill reading page picks icons by Chinese subheadings**: `A/skills/ui/SkillReadingView.kt:54-60`. Split skill drafts into sections with fixed structural keys. Small to medium.
- **The Chinese prompt for call summaries hard-codes the follow-up draft as "WeChat"**: `A/calls/CallSummaryGenerator.kt:97`; the English version uses a generic wording. Small.
- **Calls and other pages do not use the global components**: there are 67 `MaterialTheme.` sites in the whole app, 60 of them in `calls/ui/`; 25 native `AlertDialog` sites (file library, plugins, calls) against 138 `MikaDialog` sites; 11 native `OutlinedTextField` sites. Replace them category by category. Medium.
- **Pages not in a `ui/` subpackage**: three pages in `proactive/`, two in `export/`, `teach/TeachChip.kt`, 11 at the root of `capsule/`; `DiagnosticsSheet.kt` and `ToolLabels.kt` at the root of `ui/`, and the Screen files in `ui/terminal/` and `ui/viewer/`. Activities registered in the manifest are not moved. A pure move, one PR. Small.
- **`MikaRoot` is a single 620-line function** (`A/ui/MainActivity.kt:533-1155`): move the assembly of each Route to the feature package it belongs to. Medium.
- **The Settings home page reads and writes storage directly, with 59 callback parameters** (`A/settings/ui/SettingsScreen.kt`): extract state holder classes by group. Medium.
- **The "What Mika has gathered" page has its own set of cards and subpage navigation** (`A/proactive/ProactiveLearnScreen.kt`): lift the lazily loaded group cards into `ui/components/`. Small to medium.
- **The export dialog is a single 445-line function** (`A/export/ExportConversationDialog.kt:129-574`): extract the flow into a state holder class. Small to medium.
- **Form text being edited uses `remember`**: it is lost after the process is reclaimed (a guess). Make this whole category `rememberSaveable`. Small.
- **8 places hard-code the 24-hour clock for time display**: lift the format function in `A/task/ui/PlanTimeFormat.kt` into a globally shared one. Small.
- **16 clickable icons have touch targets smaller than 40dp**: use `BarIconButton` and `FieldClearButton` throughout. Small.
- **The arc of shortcuts has a fixed four slots** (the remaining part of #1084): `A/capsule/CapsuleLauncher.kt:73,78`. Relax it to 1 to 4. Small to medium.

## 6. Models, voice, channels and other peripheral capabilities

### 6.1 Realtime voice tool calls are always rejected (#1192)

- Root cause A: `unresolvedAnonymousTurn` is only set to true at `A/calls/VolcRealtimeClient.kt:479,733`, and nothing ever clears it; `:537` merges it into `hasUnresolvedPriorTurn`. Once it is triggered, no transcript is recorded for any turn for the rest of the session, and `A/voicecall/VoiceCallRequest.kt:72` rejects directly.
- Root cause B: `VoiceCallRequest.kt:80` requires the `words` given by the model to be a substring of the provider's transcript. The realtime model listens to the audio, so a different way of writing a number or an omitted word leads to rejection.
- Paths of the same kind: the farewell judgment for carrier phone calls (`A/calls/CallPcmBridge.kt:152`); the same gate in the front desk executor (`C/frontdesk/DeskToolExecutor.kt:162,171,177`); non-official OpenAI-compatible endpoints do not send the transcription model (`A/calls/OpenAiCallProtocol.kt:22,46`).
- Approach: settle the flag per turn; make the `words` check tolerate rewording, or simply hand the whole transcript of the turn to the tool; use the same implementation for the three gates.
- Effort: medium.

### 6.2 Voice model retirement and diverging lists (#1097)

- Evidence: `A/voice/model/RetiredVoiceModels.kt:9-11` handles transcription and realtime, but read-aloud is not in the table. The default read-aloud model is still `gpt-4o-mini-tts` (`ProviderVoiceOffers.kt:74`, `VoiceVendors.kt:212`, `A/voice/ui/VoiceServicesScreen.kt:583`). Gemini read-aloud is `gemini-2.5-flash-preview-tts` in `ProviderVoiceOffers.kt:77` and `gemini-3.8-flash-tts` in `VoiceVendors.kt:220`.
- Approach: define the default models in only one place; let the retirement table support "no replacement with the same interface: switch to system read-aloud and notify the user".
- Effort: small to medium.

### 6.3 Channels

- **Non-image messages are silently dropped**: all four inbound channels drop them (`C/cap/wechat/WechatApi.kt:134-141` and others); outbound, `A/task/ResultDelivery.kt:14` only recognizes image extensions. First add a unified "unsupported message type, reply with one sentence" in `ChannelInbox` (small); sending and receiving files is medium to large.
- **Only "the owner starts, results come back"**: scheduled tasks do not carry channelPeer (`A/task/TaskService.kt:192-200`); the only proactive outlet, `wechat_send_owner`, exists only for WeChat; channel tasks cannot create scheduled tasks (`A/task/RunToolStage.kt:220-221`). Approach: generalize it to "send to the owner of a bound channel", have scheduled tasks record the channel that created them, and route call summaries and proactive reminders through the same outlet. Medium.
- **Inconsistent send semantics**: Discord and Slack count every exception as a failure, while WeChat and Telegram count IO exceptions as uncertain; WeChat does not split long text, while the other three each wrote their own splitter; none of the four converts Markdown. The shared layer provides exception mapping, a splitter with a limit parameter, and format conversion. The first two items are small.
- **Discord and Slack lose messages sent while offline**: there is no history-fetch interface. After reconnecting, catch up from the last acknowledged message id. Medium.
- **The four channels are two pairs of copies**: WeChat does not use the shared layer (its own network listener, backoff cap 30 seconds versus 60 seconds for the other three); Discord and Slack are more than 80% identical line for line; the shared layer `A/channel/` is only about 400 lines. Image limits, broken-image handling and images in quoted messages all differ. Merge into a long-connection base class and lift the image policy into one place. Medium.
- **Capabilities decided by source are scattered over a dozen-plus checks**: 8 `origin == RunOrigin.Ui` checks in `A/task/RunToolStage.kt`. Collect them into a "source to capability" table; which ones to open up is for the maintainers to decide. Medium.

Channel feature matrix:

| Feature | WeChat | Telegram | Discord | Slack | Feishu (computer connector) |
|---|---|---|---|---|---|
| Send and receive text, images | Yes | Yes | Yes | Yes | Text only |
| Send and receive files, voice | No | No | No | No | No |
| Catch up offline messages | Yes | Yes | No | No | Not verified |
| Long message splitting | No | Yes | Yes | Yes | Yes |
| Task progress | No | No | No | No | Partial |
| Commands | Stop only | Stop only | Stop only | Stop only | 5 |

### 6.4 External MCP connections

- **No recovery from mid-run failure**: after the SSE or stdio read loop ends, "disconnected" is not recorded, and every later call waits out the full timeout (up to 600 seconds, 3600 seconds); Streamable HTTP does not redo the handshake after a 404; the OAuth token is only refreshed once, at the start of the task. Unify all three transports on "connection state plus request headers fetched fresh for every request". Medium.
- **Images, audio and binary data in tool results only become placeholder text**: `C/cap/mcp/McpProtocol.kt:51-64`. Write them into the workspace uniformly and return the path. Medium.

### 6.5 Computer connection

- MCP and CLI capabilities are not on par: the CLI has attachment upload, result file download and record export, which MCP lacks; MCP has wake-and-unlock, calls and mini app tools, which the CLI lacks.
- The cancellation return fields have opposite meanings: MCP returns `cancelled`, HTTP returns `accepted`.
- Task ownership is bound to the token: after the token is changed on the local network, all old tasks return 404, while USB has a migration.
- Exports through the gateway path return 502 above 1MiB.
- Approach: bring the two adapters to parity item by item against `RemoteTaskService`, unify the ownership rules, and export in chunks. Medium.

### 6.6 Registration of models and voice

- **Two separate registrations for text and voice**: the same key has to be configured twice. The only bridge, `ProviderVoiceOffers.kt:21-36`, recognizes three vendors by hard-coded host. Make it data-driven: voice vendors declare which text preset's host they correspond to. This is the real root cause of #1118. Medium.
- **Inconsistent failover coverage**: the fallback chain is only wired into tasks and the front desk; one-off call sites such as call summaries, mini apps, Teach Mika and app classification do not have it. Make the return value of `modelFor` carry its own fallback chain. Medium.
- **The realtime voice abstraction is half-done**: the Volcano and OpenAI dialects share `VolcRealtimeClient`, told apart by 34 `openAi` branches; the protocol enum exists in two copies. Split the event parsing of the OpenAI dialect into a separate adapter. Medium to large.
- **Voice fallback**: whole-clip recognition and read-aloud have a fallback chain; streaming recognition and realtime calls do not.
- **Special cases by model-name prefix** (all in voice): `Transcriber.kt:159` (`gpt-transcribe`), `BailianProtocol.kt:40` (`qwen-audio`), `VendorStt.kt:141` (`qwen3-asr`), `VoiceVoices.kt:35` (`seed-tts-1`).
- **Vendor attributes are scattered over four places**: presets, `AllowanceRoute`, `ProviderKeySites`, `tools/models/refresh-catalog.py`.

### 6.7 Other

- **Workflows can only be started manually from the UI**: `TriggerDefinition` has a mini app field but no workflow field. Reuse the mini app path. Medium.
- **Plugins**: the manifest's `permissions` is only validated, not acted on; `annotations`, `maxCostUnits` and `author` are never read; the sample `com.example.feishu/manifest.full.json` cannot be installed under the current validation; the details page hard-codes the file name `persona.conf`; an upgrade replaces the whole directory and loses configuration the user changed. Small to medium.
- **Interfaces exist but are not wired up**: `Delivery.Progress` is never constructed; no channel produces `ChannelInput.Confirm` or `Stop`; the MCP connector's budget only deducts non-standard fields; `C/mcp/McpServer.kt` is only used by tests; the model group's `GroupLimits` and `raceReadOnly` are only stored, never enforced. Wire up or delete each one.

## 7. Documentation

- **`docs/dev/architecture.md`**: 680 lines, 360,000 bytes, 32 lines longer than 2000 characters, the longest line 13,142 characters; 111 commits changed it in the last 30 days. A PR diff does not show what changed, and parallel edits to the same line are bound to conflict. Split overly long entries into one item per line, and move sections 6, 15, 16 and 19 into topic documents. `DocsConsistencyTest` reads this file, so adjust it along with the split. Medium.
- **architecture does not match the code**: `:363` says there are two ways to connect (there are actually three); `:374` is missing `mika_steer_task`; `:77` only mentions Markdown and JSON for export; `:171` says the four channels share the network layer (WeChat does not use it); there are no sections on plugins, the Personal Assistant or backup.
- **`docs/features.en.md`**: Proactive, the Personal Assistant, plugins, Telegram, Discord, Slack, skills, model groups, environment variables and conversation export are not described.
- **`docs/dev/roadmap.md:47`** still lists "chat channels other than WeChat" as a future plan. The four built-in channels have no user documentation.
- **`docs/models.en.md`** has no user explanation of model groups and no list of voice vendors; `docs/cli.en.md` is missing export and the paging parameters.

## Decisions for the maintainers

- Whether OpenDesign Go and OpenCode Go in the presets, which are aggregation or subscription platforms, fit the rule of "no relay platforms".
- Whether to allow Android 11: the threshold comes only from wireless pairing; starting via computer, root or Shizuku does not need Android 12.
- Which capabilities each source, such as channels and schedules, may use.
- Whether to delete the verification-related code (`Verifier`, `AnswerReview`) or keep it for a later restore.
- Whether to keep `openspec/`.
- Whether Proactive should use the model group's failover (it currently only takes the first-ranked member).

## Suggested order

1. The 8 items of the first batch.
2. The three diagnosability items (4.1, 4.2, 4.3): only once they are done is there evidence to investigate the other problems.
3. Model failure paths (2.1, 2.2, 2.5, and sending the switch that turns off parallel calls from 2.4): needless failures of long tasks will drop by a good margin.
4. The two roots of device adaptation (3.1 injection, 3.2 screen lock) plus the device profile layer (3.4).
5. Release package (1.1 R8, 1.2 moving large files out of the repository, 1.5 dependencies).
6. Localization keyed by codes (5.1 to 5.3).
7. Channels (6.3) and what compaction keeps (2.3).
8. The remaining structural cleanup, done along the way with related changes.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
