# On-device offline speech recognition design

> Date: 2026-11-26 · Status: implemented (2026-11-27; approved 2026-11-26) · Scope: offline recognition for voice input (hold to talk, capsule). Excludes read aloud, realtime calls and file transcription

## 1. Why

- **Voice input doesn't work on many Android phones.** Mika's voice input currently has only two sources:
  - The phone's built-in recognition service (`SystemSpeech`). Many phone models don't have this service, or have it but it doesn't respond.
  - Cloud models (`ProviderSpeech` and others). The user has to configure a provider themselves.

  When the phone has no usable recognition service and the user hasn't configured a speech model, `SpeechResolver` can only return `Why.NoSystemNoModel` or `Why.SystemNoResponse`, and voice input is entirely unavailable.
- **The fallback chain lacks an end that can't fail.** #880 added a voice input fallback chain, but every link in it is a cloud model, and they all hit network outages, rate limits and unpaid balances together. An on-device model works offline and has no rate limit, so it fits at the end of the chain.
- **Privacy.** The audio never leaves the phone.

**What it looks like when done**: any arm64 Android phone can download a voice pack of about 100–240 MB and then use hold to talk offline. The voice pack can be chosen on its own, or used only as a fallback.

## 2. Goals, non-goals, anti-goals

**Goals**
1. Add a new voice input source, "on-device offline model": hold to talk, and on release the whole utterance is recognized.
2. Voice packs are downloaded on demand, not bundled into the APK. The download sources are reliable, reachable from mainland China, and packs can be imported offline.
3. Every file is checked against a SHA-256 written into the APK; whatever its source, only files that pass the check are accepted.
4. Hook into the existing voice catalog:
   - It can be selected as the voice input model.
   - It can be put into the `sttFallbacks` fallback chain.
   - "Auto" mode uses it when the phone's built-in recognition is unavailable.
5. Cover all 13 of Mika's UI languages, with a recommended voice pack for each language.

**Non-goals (not in the first version)**
- Streaming offline recognition that shows words as you speak.
- Offline read aloud (TTS). System TTS is almost always present; low priority.
- Listening for realtime calls and AI calls that answer and place phone calls (`callStt`).
- Transcribing existing audio files (`batchModel`). Long audio has to be split into segments first; to be done separately.
- 32-bit devices (armeabi-v7a) and x86 devices.
- GPU and NPU acceleration.

**Anti-goals (if any of these happens it counts as a failure, even if the feature works)**
- Any model weights in the APK, or the APK size ballooning because of this (see the budget in §7).
- Downloading and loading executable code (`.so`, dex) from the network. The recognition library must ship with the APK.
- A file that failed the check gets loaded.
- Downloading hundreds of MB over mobile data without the user knowing.
- When the phone's built-in recognition works, "Auto" silently switches to the offline model and the experience gets worse.

## 3. Constraints

- **Generic Android**: use only public APIs, nothing targeted at any brand (CLAUDE.md).
- **Licenses**:
  - Each voice pack must ship with its own license file and attribution.
  - Register them in `licenses/THIRD_PARTY_NOTICES.md` and on the in-app open source licenses page.
  - The recognition library sherpa-onnx is Apache-2.0.
- **Release channel**:
  - Voice packs go in a dedicated Release of the `wangzan101/Mika` repository.
  - This Release **must not become the "latest release"**: in-app update reads `/releases/latest` (`MikaLinks.LATEST_RELEASE_API`, `UpdateProbe`). Mark it as a pre-release, or set `make_latest=false` when publishing.
- **Storage**:
  - Stored in the app's internal directory and excluded from backups. Currently `BackupEngine.excludedDirs` only has `sandbox` and `library-attachments`; the voice pack directory has to be added.
  - Check free space before downloading.

## 4. Approach (chosen)

| Option | How | Trade-offs |
|---|---|---|
| A. Connect directly to upstream | Download file by file from HuggingFace, or download sherpa-onnx's full bundle from GitHub | HuggingFace can't be reached directly from mainland China; the full bundle contains both fp32 and int8 sets plus test audio (the SenseVoice bundle is 1 GB while only about 230 MB is actually needed); it breaks when upstream renames things; licenses are scattered |
| B. Mika hosts it itself | Trimmed files go into a Release of our own repository, and the APK carries a manifest | Reuses the existing GitHub mirror chain and verification; the manifest has to be maintained, and we must confirm each model allows redistribution |
| **C. B as primary, plus backup sources and manual import (chosen)** | The same manifest lists several sources for each file: Mika Release (through the mirror chain) → official HuggingFace (pinned to a commit) → manual import | Trust is anchored only in the SHA-256 in the APK, so there can be many sources; there is a way out when the primary source is down or the phone is fully offline |

The maintainer chose C on 2026-11-26 and confirmed that the models can be hosted on a Release of our own repository.

## 5. Design

### 5.1 Voice packs and the manifest

A **voice pack** is the set of files of one model. The first version prepares four, of which `whisper-small-int8` is an optional pack:

| Pack id | Model | Files (int8 only) | Size (including license file) | Recommended for which UI languages | License |
|---|---|---|---|---|---|
| `sensevoice-small-int8` | SenseVoice Small (FunAudioLLM / Alibaba) | `model.int8.onnx`, `tokens.txt` | 240 MB | zh-Hans, zh-Hant, en, ja, ko (also recognizes Cantonese) | FunASR Model License 1.1: may be used, copied, modified and shared; attribution to the source and authors is required and the model name must be kept |
| `dolphin-base-ctc-int8` | Dolphin base CTC (DataoceanAI) | `model.int8.onnx`, `tokens.txt` | 104 MB | vi (limited quality), fa (not tested, limited quality) | Apache-2.0 |
| `whisper-base-int8` | Whisper base (OpenAI) | `base-encoder.int8.onnx`, `base-decoder.int8.onnx`, `base-tokens.txt` | 161 MB | id; es, pt, ru, tr, ar (limited quality); and the catch-all for every language | MIT (OpenAI whisper) |
| `whisper-small-int8` | Whisper small (OpenAI) | `small-encoder.int8.onnx`, `small-decoder.int8.onnx`, `small-tokens.txt` | 375 MB | None for now. Optional pack: more accurate, but slower and uses more memory (see §8.1) | MIT (OpenAI whisper) |

The table above has been revised according to the measurements in §8 (2026-11-26). "Limited quality" means the measurement did not reach the accuracy requirement in §7, but it is the best of the first three packs. The exact repositories, commits, file sizes and hashes are in §8.

The **manifest** is `app/src/main/assets/voice-models/catalog.json`; it ships with the APK and is the trust anchor. Actual format (generated by `tools/voice-models/publish.py` from `packs.json`; parsing is in `voice/ondevice/VoicePackCatalog.kt`):

```json
{
  "schema": 1,                       // manifest structure version; a mismatch is a packaging error
  "release": "https://github.com/wangzan101/Mika/releases/download/voice-models-v1/",  // Release download prefix, shared by all packs
  "packs": [
    {
      "id": "sensevoice-small-int8",
      "version": 1,
      "backend": "sherpa-onnx",         // which inference backend runs it (§5.4.1)
      "family": "sense_voice",          // model type within the backend; in sherpa-onnx it maps to the offline recognition model config
      "displayName": "SenseVoice Small",
      "languages": ["zh", "en", "ja", "ko", "yue"],      // languages the model can recognize (ISO 639 language part)
      "recommendedFor": ["zh-Hans", "zh-Hant", "en", "ja", "ko"],  // app UI language codes, same as AppLanguage (Indonesian is id, not in)
      "files": [
        { "name": "model.int8.onnx", "role": "model", "size": 239233841, "sha256": "c71f0ce0…cd51" },
        { "name": "tokens.txt", "role": "tokens", "size": 315894, "sha256": "f449eb28…a1dc" },
        { "name": "LICENSE", "role": "license", "size": 5306, "sha256": "7dba975a…84f8",
          "url": "https://raw.githubusercontent.com/modelscope/FunASR/58830eca4012644aac0c3218c3ccc7d98f003fda/MODEL_LICENSE" }
      ],
      "license": { "name": "FunASR Model License 1.1", "file": "LICENSE", "attribution": "SenseVoice Small by FunAudioLLM (Tongyi Lab, Alibaba Group), …" },
      "upstream": "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07/"
    }
  ]
}
```

- The Release URL is the top-level `release` plus `<pack id>--<file name>`. The upstream URL is the pack's `upstream` plus the file name; when a file isn't there (license files), that file gets its own `url`, likewise pinned to a commit.
- The license file is itself listed as a file in `files`, checked along with the others and placed in the install directory with them.
- The manifest is only updated when a new app version is released. The app does not read the manifest from the network, so nobody else can change what it downloads.
- To change a model or fix a hash, release a new app version.

**Publish script** `tools/voice-models/publish.py` (a development script, kept in `tools/`):
1. Fetch the required files from HuggingFace at the pinned commit, and check them against the SHA-256 given by upstream.
2. Attach the license files.
3. Upload to the `voice-models-v1` Release, marked as a pre-release, or with `make_latest=false`.
4. Generate the sizes and hashes in `catalog.json`.

Release file names carry the pack id as a prefix (such as `sensevoice-small-int8--model.int8.onnx`), because GitHub Release attachments don't support directories.

### 5.2 Download

Reuse the download mechanism in `about/`: the approach of `ProxiedApkDownload`, the user mirror list of `UpdateMirrors`, and the `NetProxy` app proxy. Extract a **generic verifying downloader** shared by app updates and voice packs, instead of writing a separate one for voice.

The current `ProxiedApkDownload` is "one file, only one download at a time per process, and `start` cancels the previous one", so this step is a **rework**, not just a move. After the rework it must satisfy:
- One job can download several files.
- App updates and voice packs are each independent jobs and don't cancel each other.
- Only one job at a time per voice pack.

- **Source order**:
  1. The user's GitHub mirrors (`UpdateMirrors`, in the user's order) plus the Release URL.
  2. The official Release URL.
  3. The HuggingFace URL pinned to a commit.

  If a source fails or its file fails the check, move on to the next one.

- **URL check**: `ApkIntegrity.requireTrustedDownloadUrl` currently only accepts URLs ending in `.apk`. It needs to be generalized, or a separate equally strict version written, that only accepts URLs from the manifest and "mirror prefix + manifest URL".
- **File-by-file download**: write `<file>.part` first, and rename only when both size and SHA-256 match. Each file switches sources independently; the whole pack doesn't have to come from the same source.
- **Whole pack takes effect atomically**:
  1. Download into `voice-models/.staging/<pack id>-<version>/`.
  2. Once every file has passed, rename it to `voice-models/<pack id>/<version>/`.
  3. Then delete the old version.

  There is no separate "installed" record file: if the version directory exists and every file in the manifest is present with a matching size, it counts as installed (see "When to verify" in §5.2).

  On failure midway, the staging directory is cleaned up, and the installed old version is unaffected.
- **Network**: a voice pack download only starts when the user taps "Download"; it never downloads automatically in the background, so it is **not bound to Wi-Fi**. Same as a manual app update download: go through `NetProxy` and don't bind to a network.
  - Before starting, check with `ConnectivityManager.isActiveNetworkMetered()`: on a metered network (mobile data, hotspot, etc.), first show a dialog stating the size, and download only after the user confirms.
  - Not binding to Wi-Fi lets users with a SOCKS app proxy download too (the Wi-Fi-bound path doesn't accept SOCKS; see `wifiBoundClient` in `ProxiedApkDownload.kt`).
- **Space**: check free space before downloading; it must be at least the pack size plus some margin (the exact value is up to the implementer). If there isn't enough, say so right away and don't start the download.
- **Progress and interruption**: the settings page shows progress and allows cancelling. If the process is killed, it counts as a failure and the user can retry. Whether to support `Range` resumable downloads is up to the implementer; the first version may skip it.
- **When to verify**: verify once right after the download. After that, each load only checks sizes and doesn't recompute the hash every time, because 230 MB is too slow. When loading fails, show "The voice pack is damaged. Please download it again."

### 5.3 Manual import

For users who are fully offline, or for whom no source downloads.

- The voice pack card on the settings page has "Import from files".
- Use the system file picker to choose a zip containing the pack's files, with or without a pack id subdirectory. Choosing several files separately is also possible; the interaction is up to the implementer.
- On import, check each file's name, size and SHA-256 against the manifest. Install only if everything matches; installation goes through the same staging and rename flow as §5.2.
- Files not in the manifest are ignored; a missing file or a wrong hash rejects the import and says which file it was.
- The card offers "Copy download links", so the user can download on a computer and then copy the files to the phone.

### 5.4 Recognition engine

- **Dependency**: sherpa-onnx's Android AAR, at a pinned version (the latest when this design was written is v2.0.3).
  - Choose the "statically linked onnxruntime" build and keep only `arm64-v8a`.
  - The AAR isn't on Maven: put it in the repository (for example `app/libs/`) and record its SHA-256, or build it from source. Up to the implementer, but the version must be pinned and reproducible.
  - Add it to `THIRD_PARTY_NOTICES.md`.
- **Non-arm64 devices**: this source isn't offered, and the UI says "This device doesn't support offline recognition". Follow how the sandbox handles arm64 (the comments in `app/build.gradle.kts`).
- **Usage**: sherpa-onnx's offline recognizer (`OfflineRecognizer`), with the `sense_voice`, `whisper` or `dolphin` model config chosen by the manifest's `family` field; files are matched to positions in the config by `role`, not by file name. Input is 16 kHz mono PCM; `PcmRecorder` and `Wav` already use this format, to be confirmed during implementation.
- **Language parameter**:
  - SenseVoice and Whisper support specifying a language, and also automatic detection.
  - What is passed in at runtime is the recognition language tag (for example `zh-CN`, from `SystemSpeech.speechTag(...)` in `VoiceInput`), not the UI language code.
  - Take the language part of the tag (`zh`, `en`, ...) and compare it with the manifest's `languages`: if it is listed, specify that language; if not, use automatic detection.
- **Timeout**: the existing whole-utterance recognition waits at most 30 seconds each time (`ProviderSpeech.TRANSCRIBE_TIMEOUT_MS`), and a timeout is recorded as `ModelError.Network`. On-device recognition can't reuse this, or slow phones would show a false "can't connect", or be switched to a cloud model when offline.
  - On-device recognition uses its own limit: 3 times the audio duration, at least 30 seconds.
  - The time to load the model the first time doesn't count toward the limit. Loading starts in the background as soon as the user presses to talk, in parallel with recording.
  - A timeout is recorded as an on-device error (see "Failure classification" in §5.5), not a network error.
- **Loading and memory**:
  - The model is loaded on a background thread on first use, and stays resident after that.
  - It is released after being idle for a while, or on the system's `onTrimMemory`. How long the idle time is is up to the implementer.
  - A load failure (corrupt file, out of memory) is turned into a `VoiceModelError`.
- **Threads**: recognition runs on `Dispatchers.Default`, with the thread count set to "the smaller of the number of CPU cores and 4". The implementer may tune it further based on the measurements in §8.

### 5.4.1 Extensible: can plug in any speech-to-text model

The first version ships only three packs, but the structure isn't tied to these three. Adding a new model falls into three cases, with larger changes the further down the list:

| New model | What to change |
|---|---|
| A type sherpa-onnx already supports (besides the three packs there are Paraformer, Zipformer, Moonshine, FireRedASR, NeMo and others) | Only add an entry to `catalog.json` and release a new app version; no code |
| A type sherpa-onnx supports but that isn't hooked up here yet | Add a config mapping for one `family` in `SherpaOnnxBackend` (one branch) |
| Another inference library (for example whisper.cpp, Vosk) | Write a new `OnDeviceSttBackend` implementation and register it in the registry; the library ships with the APK (anti-goal: no downloading executable code) |

**Interfaces** (all in the `voice/ondevice/` package of `app`; the pure Kotlin parts can be tested on the JVM):

```kotlin
/** An inference backend, for example sherpa-onnx. Found by the manifest's backend field. */
interface OnDeviceSttBackend {
    val id: String                                   // "sherpa-onnx"
    fun supports(family: String): Boolean            // whether this backend recognizes this kind of model
    fun abiSupported(): Boolean                      // whether this device can run it (arm64 check)
    /** Loads an installed, verified pack; throws OnDeviceSttException on failure. May be slow; call it on a background thread. */
    fun load(pack: InstalledVoicePack, options: EngineOptions): OnDeviceSttEngine
}

/** One loaded model, resident in memory until close. */
interface OnDeviceSttEngine : AutoCloseable {
    /** 16 kHz mono PCM in, text out. language is the ISO 639 language part; null means automatic detection. */
    suspend fun transcribe(pcm: ShortArray, language: String?): String
}

data class EngineOptions(val threads: Int)

/** A pack from the manifest plus its install location; file paths are looked up by role. */
data class InstalledVoicePack(val entry: VoicePackEntry, val dir: File) {
    fun file(role: String): File
}
```

- `OnDeviceBackends` is the backend registry, done the same way as `VoiceAdapterRegistry`: the list is passed in at construction, and tests swap in fakes.
- `OnDeviceSttAdapter` (§5.5) only knows these two interfaces and doesn't know sherpa-onnx exists.
- When parsing the manifest, packs whose `backend` isn't in the registry, or for which `supports(family)` is false, are not shown (so an older app reading a newer manifest doesn't crash).
- **Not in the first version**: users themselves importing models that aren't in the manifest (custom models). That would require the user to vouch for the files' trustworthiness, so the trust anchor would no longer be only the hashes in the APK; it needs a separate design. The interfaces don't block this path: a custom pack is also a `VoicePackEntry`, just from a different source.

### 5.5 Hooking into the voice catalog

- **New protocol**: add `OnDevice` to `SttProtocol` (with a fixed serialized name).
- **Service and models are stored in the catalog snapshot**:
  - When a voice pack is installed, write into the catalog snapshot (`VoiceCatalogSnapshot`):
    - The fixed service `VoiceService("on-device", …, VoiceAccount.None)`, written on the first install.
    - The `VoiceModel` for this pack: `stt = SttBinding(SttProtocol.OnDevice, endpoint = pack id)`, `origin = Builtin`.
  - They are stored in the snapshot like every other model, so `requireModel`, `backupsFor` and the cleanup logic of `VoiceCatalogStore` (`fallbackUsable`, `pruneSelections`) need no special handling.
  - They can't be generated on the fly each time like `android-system`: that way every cleanup would remove them from the fallback chain.
- **When the files are missing** (restored from a backup: the snapshot was backed up but `voice-models/` isn't; or the files were deleted or corrupted):
  - The model and the selections in the snapshot are **kept, not silently deleted**.
  - On use, report "voice pack not installed": `VoiceModelError.IncompleteConfig`, carrying a reason the UI can tell apart.
  - The UI marks it "Needs download" in the selection list and on the voice pack card; after downloading, the user can use it directly without selecting it again.
- **When the user deletes a voice pack on its card**: delete the files, and delete the corresponding model from the snapshot.
  - If it was the selected one: go back to "Auto", **not** "Off" as the existing model deletion does (`VoiceCatalogStore.pruneSelections` currently sets it to `SttSelection.Off`).
  - Reason: the existing rule sets Off so as not to silently switch to a provider that costs money; "Auto" only uses the phone's built-in recognition or another on-device voice pack, which costs nothing and doesn't leave the phone.
  - So a special case is added here, pinned by a test.
  - Where it is in a fallback chain, it is removed under the existing rule.
- **Adapter**: add an `OnDeviceSttAdapter` to `SttAdapters`.
  - `utterance()` returns a "WAV in, text out" transcription, so it automatically works with `transcribeChain` and `VoiceFallbacks`.
  - `start()` uses `ProviderSpeech` (`PcmRecorder` records, transcription on release), consistent with the existing whole-utterance recognition.
  - When recognition returns empty text, it is handled as the existing "didn't catch that".
- **Fallback chain**: add `OnDevice` to `UTTERANCE_STT_PROTOCOLS`, so it can be both the head of the chain and a fallback. It doesn't go through the key pool, because it is `VoiceAccount.None`.
- **Failure classification**: every on-device failure moves on to the next model (`VoiceFailover.canTryNext` is true). Reason: when the on-device model is the head of the chain and the user has configured cloud fallbacks, they want something to take over when on-device fails.

  | On-device failure | Mapped to | Move on to the next? |
  |---|---|---|
  | Voice pack not installed or files missing | `VoiceModelError.PackMissing` (category `INCOMPLETE_CONFIG`) | Yes (existing rule: `INCOMPLETE_CONFIG` is true) |
  | Corrupt file, model load failure, out of memory | `VoiceModelError.OnDeviceFailed` (category `SYSTEM_UNAVAILABLE`) | Yes (existing rule is true) |
  | Recognition timeout (§5.4) | Same as above, **not** `ModelError.Network` | Yes |
  | Recognition returns empty text | Does not count as a failure; handled as "didn't catch that" | No |

  When it is at the end of the chain, a failure shows this error to the user. When it isn't the head, `VoiceFailover.run` skips that link before trying it if its configuration is incomplete, which is also existing behavior.
- **"Auto" doesn't use the fallback chain**: keep it as it is. `backupsFor` only returns a fallback chain when a specific model is selected. The fallback chain belongs to the "specific model selected" usage; "Auto" already picks between the phone's built-in recognition and on-device voice packs by itself.
- **Calls don't use on-device voice packs** (first version):
  - Like `SYSTEM_STT_REF`, exclude `OnDevice` models in `CascadeEngine.listenRef`.
  - Voice packs are not shown in the listening model selection lists for in-app calls and AI calls that answer and place phone calls.
  - Reason: Whisper takes about 4 seconds to produce text for every 5 seconds of speech, which is too much latency in a call. Users who only have an offline voice pack will get `StandardBlocker.NoListenModel` in calls, the same as users who only use the phone's built-in recognition today. Once measured speed is good enough, this will be opened up separately.
- **Order for "Auto"**: change the `SpeechChoice.Auto` branch of `SpeechResolver`, and the model that Auto maps to when `VoiceInput` opens a session.
  1. If the phone's built-in recognition works → use it (unchanged; it shows words as you speak).
  2. Otherwise, if there is an installed voice pack recommended for the current recognition language → use it.
  3. Otherwise, if there is any installed voice pack → use it (with automatic detection when the model doesn't support this language).
  4. Otherwise, keep the current behavior (`Why.SystemNoResponse` or `Why.NoSystemNoModel`), but add an entry point to the hint: "Download an offline voice pack".

  To satisfy the anti-goal: only take the offline model when the phone's built-in recognition can't be used.

### 5.6 UI

- **Voice settings** (`voice/ui/`) gets a new "Offline voice packs" section, with one card per pack. The card shows:
  - Name, supported languages, size, license.
  - Status: Not downloaded / Downloading (progress, cancel) / Installed (version, space used, delete) / Damaged (download again).
  - "Import from files", "Copy download links".
  - The pack recommended for the current UI language is listed first and labeled "Recommended".
- **In the voice input model selection list**, installed packs appear alongside other models, labeled "On-device · offline".
- **In the hints for `Why.NoSystemNoModel` / `Why.SystemNoResponse`**, add a direct entry point.
- **Don't push the download at first launch.**
- **Copy**: must be translated into all 13 languages and pass `python3 tools/i18n/translations.py check`.
- **Accessibility**: progress and status must all be readable by screen readers.

### 5.7 Storage location and cleanup

- Install directory: `filesDir/voice-models/<pack id>/<version>/`; the staging directory is `filesDir/voice-models/.staging/`.
- Add `voice-models` to `BackupEngine.excludedDirs`, and note in the backup description "Voice packs are large and aren't backed up; download them again after restoring".
- At app startup, clean up leftover staging directories and directories of non-current versions.
- When the version of a pack in the manifest goes up, the installed old version still works as usual; the card shows "New version available", and the user decides whether to update. No automatic download.

## 6. Tests

- **Unit tests (JVM)**
  - Manifest parsing, and the manifest's own consistency:
    - Every pack carries a license file, and hashes are 64 hexadecimal digits.
    - The `recommendedFor` of all packs together cover all 13 UI language codes of `AppLanguage` (`zh-Hans`, `id`, etc.).
  - Mapping from recognition language tags (`zh-CN`, `id-ID`, etc.) to model languages.
  - The on-device recognition timeout, and the failure classification (the table in §5.5).
  - After restoring from a backup, the referenced voice pack is missing: the selection is kept and "Needs download" is shown.
  - Deleting the selected voice pack goes back to "Auto"; calls exclude voice packs.
  - Downloader: switching through sources in order; a failed check counts as that source failing; atomicity of staging and rename; cancel; insufficient space.
  - Import: missing files, extra files, wrong hash, with or without a subdirectory.
  - The URL check only lets through manifest URLs and "mirror prefix + manifest URL".
  - Catalog hookup: selections and fallback chains are cleaned up after uninstall; `eligible` includes `OnDevice`; the four-step order of Auto.
  - Backup exclusion.
- **Instrumented tests (real device)**
  - State transitions of the voice pack card and the screen reader text.
  - Run "WAV in, text out" once with a small test fixture model or a real model.
  - In a fallback chain, the cloud model at the head deliberately fails and the offline model takes over.
- **Publish script**: unit tests for `tools/voice-models`, covering hash checking and file name assembly.

## 7. Budget and acceptance

- **APK size**: the arm64 package grows by ≤ 20 MB (the arm64 part of the statically linked onnxruntime); measure it during implementation and write it into the PR. When the universal package carries only the arm64 `.so`, the increase is the same.
- **Recognition speed** (mid-range arm64 phone, roughly Snapdragon 7 series or equivalent): 5 seconds of speech produces text in ≤ 1.5 seconds on SenseVoice and ≤ 4 seconds on Whisper base (the time to load the model the first time is counted separately). If this isn't reached, write the measured data in the PR, then decide whether to change the model or accept it.
- **Memory**: resident memory after loading grows by ≤ 400 MB (SenseVoice int8). On low-memory devices it may be reclaimed by the system; the load failure hint is the catch-all for that.
- **Accuracy**: for each UI language, record 10 everyday commands (for example "打开设置" (open Settings), "给妈妈发消息说晚点到" (text Mom that I'll be late)); the recommended pack should mostly recognize them correctly. For a language that doesn't meet the bar, recommend a different pack, or mark it "limited quality".

## 8. Verification to do before implementation

1. The actual quality of Dolphin for vi, in, ar, fa, tr, ru, and of Whisper base for es, pt. Revise the recommendation table in §5.1 based on the results.
2. Get the exact HuggingFace repositories and pinned commits for the three packs, along with the exact file lists and sizes.
3. Confirm the actual size of the arm64 part of the statically linked sherpa-onnx v2.0.3 AAR, and whether its Kotlin API is indeed `OfflineRecognizer` plus `OfflineModelConfig`.
4. Confirm what form SenseVoice outputs for Traditional Chinese (Simplified or Traditional). If conversion is needed, the first version won't convert; explain it in the PR.

### 8.1 Verification results (2026-11-26)

**How it was tested**
- No real human recordings. Run on a Mac with the sherpa-onnx 2.0.3 Python package, 4 threads.
- Audio was synthesized with macOS `say` and converted to 16 kHz mono WAV. One system voice per language.
- 10 everyday commands per language, with the same meaning (open Settings, text Mom that I'll be late, turn on Bluetooth...).
- Chinese, Japanese and Korean are scored by character error rate (CER), other languages by word error rate (WER). Before comparing, punctuation is removed and case is normalized; for Chinese, both sides are first converted to Simplified.
- "Nearly correct" means a sentence has no more than 20% errors. At least 7 of 10 sentences nearly correct counts as meeting the bar.
- **Synthesized speech is cleaner than real human speech, so real results will be worse.** Speed and memory on the phone aren't measured in this step; that is left to real-device testing during implementation.

**1. Quality per language** (each cell: error rate / number of nearly correct sentences; bold is the recommended pack)

| UI language | SenseVoice | Dolphin | Whisper base | Conclusion |
|---|---|---|---|---|
| zh-Hans | **0.00 / 10** | 0.00 / 10 | 0.06 / 8 | Meets the bar |
| zh-Hant | **0.00 / 10** | 0.00 / 10 | 0.04 / 8 | Meets the bar, but the output is Simplified (see 4) |
| en | **0.02 / 10** | Not supported | 0.00 / 10 | Meets the bar |
| ja | **0.03 / 10** | 0.10 / 9 | 0.17 / 7 | Meets the bar |
| ko | **0.04 / 9** | 0.18 / 6 | 0.11 / 7 | Meets the bar |
| id | Not supported | 0.26 / 5 | **0.16 / 7** | Meets the bar |
| ru | Not supported | 0.33 / 5 | **0.21 / 6** | Limited quality |
| es | Not supported | Not supported | **0.33 / 5** | Limited quality |
| pt | Not supported | Not supported | **0.33 / 4** | Limited quality |
| tr | Not supported | Not supported | **0.32 / 4** | Limited quality |
| vi | Not supported | **0.21 / 5** | 0.34 / 4 | Limited quality |
| ar | Not supported | 0.73 / 1 | **0.61 / 0** | Limited quality, mostly recognized wrong |
| fa | — | — | — | Not tested: macOS has no Persian voice, and none of the three model repositories has Persian sample audio |

- Dolphin is recommended for fa: Dolphin's official language table includes fa, and it was trained with Middle Eastern languages in mind. Not tested; marked "limited quality".
- Dolphin actually doesn't support en, es, pt, tr. When recognizing these languages its output is garbage, so it can't be their catch-all.
- Whisper base's errors are mostly mishearing similar-sounding words, not truncation.
- Whisper small was also tested (int8, 375 MB, included in the first version as the optional pack `whisper-small-int8`): es 0.10 / 8, pt 0.06 / 9, ru 0.09 / 9, vi 0.11 / 7, all meeting the bar; tr 0.29 / 5 and ar 0.55 / 0 still don't. On the Mac it is about 2.7 times slower than base; on a phone 5 seconds of speech is estimated to take around 10 seconds. For now it isn't recommended for any language; whether es, pt, ru, vi switch to recommending it is decided by real-device speed tests during implementation.
- Real-device measurement during implementation (arm64 flagship-class processor, 4 threads): 5 seconds of speech takes 2.0–2.9 seconds with Whisper small (es 2.7, pt 2.0, ru 2.9, vi 2.7); on the same set of sentences es 0.04 / 9, pt 0.09 / 8, ru 0.09 / 9, vi 0.09 / 8, clearly better than Whisper base (es 0.33, pt 0.26, ru 0.21) and Dolphin (vi 0.21). But process memory during recognition grows by about 0.85 GB (budget 400 MB; Whisper base is about 0.42 GB, also slightly over), and speed on mid-range phones wasn't tested. **Decision**: the default recommendations stay unchanged; es, pt, ru still recommend Whisper base, and vi still recommends Dolphin; Whisper small stays an optional pack, not recommended for any language. Whether to switch recommendations to it later is the maintainer's decision; a capability check by memory size (recommend it only on phones with enough memory) could be considered.

**2. Repositories and files** (all are exports by sherpa-onnx author csukuangfj on HuggingFace, pinned to the commits below)

| Pack id | Repository | Commit | Files (bytes) |
|---|---|---|---|
| `sensevoice-small-int8` | `csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17` | `2365baeacb507f821a0c8120fcee3d484dba7a07` | `model.int8.onnx` 239,233,841; `tokens.txt` 315,894 |
| `dolphin-base-ctc-int8` | `csukuangfj/sherpa-onnx-dolphin-base-ctc-multi-lang-int8-2025-04-02` | `1f3a53d0ecf658f8b0974e2cfde368eee40732fa` | `model.int8.onnx` 103,729,802; `tokens.txt` 504,662 |
| `whisper-base-int8` | `csukuangfj/sherpa-onnx-whisper-base` | `bb53ee204431c90d314c1cc08d28d23e5b7927cc` | `base-encoder.int8.onnx` 29,120,534; `base-decoder.int8.onnx` 130,672,026; `base-tokens.txt` 816,730 |
| `whisper-small-int8` (optional; more accurate, but slower and uses more memory; not recommended for any language) | `csukuangfj/sherpa-onnx-whisper-small` | `8f3c18b358db4d1f2fc1eae49d75cd20989e4309` | `small-encoder.int8.onnx` 112,442,483; `small-decoder.int8.onnx` 262,226,114; `small-tokens.txt` 816,730 |

- Each was checked after download: the large model files match the LFS SHA-256 given by HuggingFace, and the small files match the git blob hash. The SHA-256 of every file is written into the manifest by the publish script.
- SenseVoice also has a `…-int8-2025-09-09` repository. It is a version fine-tuned by ASLP-lab on Cantonese data (WSYue-ASR), not the official general-purpose version; not used.
- **The license files aren't in the HuggingFace repositories**; they have to be taken from the models' original repositories, pinned to a commit:
  - SenseVoice: `MODEL_LICENSE` from `modelscope/FunASR`, commit `58830eca4012644aac0c3218c3ccc7d98f003fda`. The `LICENSE` in the HuggingFace repository is just a one-line link and can't serve as the license file.
  - Dolphin: `LICENSE` (Apache-2.0) from `DataoceanAI/Dolphin`, commit `bb70b9c0cab1235b8458141819c0ba92773d3b41`.
  - Whisper: `LICENSE` (MIT) from `openai/whisper`, shared by both Whisper packs, commit `6e3be77e1a105e59086e3e21ff5f609fd6fa89a5`.
  - So the license files have no backup source on HuggingFace. The publish script has to record a source URL per file, rather than appending them all to `upstream`.

**3. sherpa-onnx AAR**
- v2.0.3 is the latest stable release at the moment (2026-11-22). The statically linked build's file name is `sherpa-onnx-static-link-onnxruntime-2.0.3.aar`, 39,999,115 bytes, SHA-256 `7744a3a8f08f017d59c2d8ed8d9b700345561f5abe9f4e06dc6eaef3a0b977b4` (matching what GitHub gives).
- arm64-v8a has only one `libsherpa-onnx-jni.so`, 24,914,464 bytes, already stripped. Compressed it is about 9.3 MB. Mika uses `useLegacyPackaging = true`, so `.so` files are compressed in the APK, and the arm64 package grows by about 9–10 MB, within the 20 MB in §7.
- The AAR also carries libraries for armeabi-v7a, x86 and x86_64 (about 30 MB compressed in total); they have to be excluded at packaging time, keeping only arm64-v8a.
- The Kotlin API matches the design, package name `com.k2fsa.sherpa.onnx`:
  - `OfflineRecognizer(assetManager = null, config)`, loading from file paths. The constructor throws if the config is wrong.
  - `createStream()`, `decode(stream)`, `getResult(stream).text`, `release()`.
  - `OfflineStream.acceptWaveform(samples: FloatArray, sampleRate)`: it wants floats from -1 to 1, not `kotlin.ShortArray`; the conversion has to be done ourselves.
  - `OfflineModelConfig` has `senseVoice`, `whisper`, `dolphin`, and the shared `tokens` and `numThreads`.
  - `senseVoice.language`: an empty string means automatic; it can also be zh, en, ja, ko, yue. `whisper.language`: an empty string means automatic. `dolphin` has no language parameter and is always automatic.
- **Whisper needs a stream option**: by default v2.0.3 outputs at most 6 tokens per second of speech, which truncates short commands. Call `setOption("max_tokens_per_second", "25")` on each stream before `decode`. The table above was measured this way.
- Two of Whisper's language codes differ from ISO: Hebrew is `iw`, Javanese is `jw`.

**4. Traditional Chinese**: SenseVoice and Dolphin both output Simplified, for all 10 sentences. As originally planned, the first version doesn't convert; this is explained in the PR. With zh specified, Whisper base outputs a mix of Simplified and Traditional.

**Speed reference** (Mac, for reference only): processing time per second of speech is about 0.015 seconds for SenseVoice, about 0.008 seconds for Dolphin, about 0.08 seconds for Whisper base, and about 0.23 seconds for Whisper small.

## 9. Decisions made after review (the designer's judgment; the maintainer may overrule)

After reading it through from an implementer's point of view, the reviewer raised 6 questions; the designer settled all of them following the conventions of the existing code, and they are written into the corresponding sections above:

1. Voice pack models are stored in the catalog snapshot, not generated on the fly; when the files are missing, the selection is kept and marked "Needs download" (§5.5).
2. Deleting the selected voice pack goes back to "Auto", rather than following the existing model deletion rule of setting it to "Off" (§5.5).
3. In the first version, calls don't use voice packs (§5.5).
4. On-device recognition has its own timeout (audio duration × 3, at least 30 seconds, excluding loading), and a timeout isn't recorded as a network error (§5.4).
5. Downloads aren't bound to Wi-Fi, metered networks ask for confirmation first, and SOCKS proxies still work (§5.2).
6. "Auto" doesn't use the fallback chain (§5.5).

In addition, three places were corrected according to the code:
- Language codes changed to `zh-Hans`, `id`.
- The classification of on-device failures now spells out the mapping, instead of saying "per the existing rules".
- The downloader needs to be reworked, not just extracted.

## 10. Left to the implementer

- How the generic downloader is extracted from `about/`, and which package it goes in (app layer, for example `net/` or `download/`).
- Whether the AAR is checked into the repository or built from source.
- Naming rules for Release attachments, resumable downloads, the space margin, the idle release time, and the recognition thread count.
- The exact import interaction: choosing a single zip, or choosing several files.
- The exact layout of the voice pack card, reusing existing components such as `ListRow(…)`.

## 11. Documentation

- During implementation, update §16 "Voice input" of `docs/dev/architecture.md`: add the offline source, the voice pack manifest, download and import, and the Auto order.
- Add sherpa-onnx and the three models to `licenses/THIRD_PARTY_NOTICES.md`.
- Write an "Offline voice packs" section in the user documentation: where to download, how to import, how much space it takes.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
