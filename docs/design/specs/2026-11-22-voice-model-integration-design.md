# Unified voice model integration design

Date: 2026-11-22  
Status: approved (2026-11-22)  
Working branch: `worktree-voice-model-integration`

## 1. Goals and reasons

Mika's voice input, reading answers aloud and realtime voice calls should be nothing more than three ways of use:

```text
Voice input → STT: audio → text
Reading answers aloud → TTS: text → audio
Realtime call → Realtime: audio ↔ audio + events
```

The problem now is not that the features themselves are complex, but that the three kinds of model are each integrated in their own way:

- STT has different configuration shapes: chat provider models, streaming services with their own credentials, self-hosted services and system recognition; chat provider models also try several protocols in turn with one second of silence.
- TTS reuses chat providers, but requires writing a global "speech-only" flag on the provider's model, which affects chat, vision, fallback and model groups.
- Realtime has its own separate configuration, credentials, selection and test state.

This work does only one thing: **integrate STT, TTS and Realtime through one voice model catalog and adapter mechanism, and then have all three features take their models from there.**

The goal is that integrating a voice model in future is handled only once: configure the service, declare capabilities and protocols, test, be used by features. Feature code no longer knows about specific providers, and no longer guesses protocols.

## 2. Scope

### In scope

- Build unified data structures for voice services, voice models and model selection.
- Build a registration and creation mechanism for the three kinds of adapter: STT, TTS and Realtime.
- Migrate all existing voice models, protocols, credential references, selections and test states.
- Provide a unified voice model management page; the existing voice input, read aloud and realtime settings pages read from the same catalog.
- Remove automatic protocol guessing via silence and the global "speech-only" runtime rule.
- Also register Android system recognition and system TTS as built-in voice models; for system TTS, add a non-streaming adapter using the standard `TextToSpeech` API.
- Keep the actual request and response behavior of existing protocols, and add tests for configuration, migration, adapters and the settings pages.

### Out of scope

- Do not rewrite recording, the player, audio focus, Bluetooth routing or background services.
- Do not redo the logic of realtime calls, carrier calls, task execution or approval.
- Do not add new cloud providers.
- Do not build new features for local model download, wake words or continuous conversation.
- Do not fix, in passing, existing media bugs in ordinary read aloud and realtime calls; handle them in a separate task.
- Do not refactor the chat model's main loop, and do not merge chat or vision models into the voice catalog.

## 3. Choice of approach

### A. Keep extending the existing configuration

Keep the three write paths `SpeechChoice`, `VoiceChoice` and `CallVoiceProfile`, and only make one unified entry point in the UI.

Pros: few changes. Cons: underneath there are still three configurations and three sets of rules, a new model still has to be handled separately for each, and the global "speech-only" coupling remains. Not adopted.

### B. A separate voice catalog that reuses existing accounts and protocol implementations (adopted)

Create a new voice catalog that stores voice services, model capabilities, protocols and selections in one place. Existing chat providers can be referenced as an account source; voice-specific services are still stored by the voice catalog. The existing STT/TTS/Realtime protocol implementations are hooked up to a unified adapter registry step by step.

Pros: voice really has only one way of integrating models, and there is no need to rewrite the chat account system or existing protocols. Cons: it needs one complete migration of the old configuration, and migration compatibility code has to be kept for a while.

### C. Put all voice protocols into the chat `Provider`

Keep expanding the chat provider's protocol types and model roles.

Pros: on the surface, one fewer storage class. Cons: voice-specific protocols would in turn affect chat tests, model groups and role selection, which is exactly the source of the current coupling. Not adopted.

## 4. Core model

### 4.1 Separate services, models and selections

Three concepts are no longer mixed up in one `Choice`:

```text
VoiceService: who the service is, and where its account and credentials come from
VoiceModel: which model in this service, what it can do, and which protocol it uses for each
VoiceSelection: whom voice input, read aloud and realtime calls each currently select, plus usage preferences such as voice and language
```

The suggested data shapes are below; field names can be adjusted to the project's style during implementation:

```kotlin
enum class VoiceCapability { STT, TTS, REALTIME }

data class VoiceModelRef(
    val serviceId: String,
    val modelId: String,
    val capability: VoiceCapability,
)

data class VoiceService(
    val id: String,
    val name: String,
    val account: VoiceAccount,
)

sealed interface VoiceAccount {
    data class ExistingProvider(val providerId: String) : VoiceAccount
    data class VoiceOwned(val secretId: String) : VoiceAccount
    data object None : VoiceAccount
}

data class VoiceModel(
    val serviceId: String,
    val id: String,
    val displayName: String,
    val stt: SttBinding? = null,
    val tts: TtsBinding? = null,
    val realtime: RealtimeBinding? = null,
)
```

Capabilities follow directly from the non-null bindings; there is no separately stored set of booleans that could conflict with the protocols. One model can have STT, TTS and Realtime bindings at the same time, or only one of them. `VoiceModelRef` carries the capability, so when one model is used for different capabilities each still has a clear configuration.

### 4.2 Protocols are explicit configuration

Every binding contains an explicit protocol; it is no longer guessed from the model name or from probing results:

```text
SttBinding
├── AndroidSystem
├── AudioTranscriptions
├── ChatInputAudio (explicitly records the data format and whether a transcription instruction is attached)
├── GeminiInline
├── DoubaoStreaming
├── FunAsrStreaming
└── BailianStreaming

TtsBinding
├── AndroidSystem
├── OpenAiSpeech
└── GeminiTts

RealtimeBinding
├── VolcDuplex
└── OpenAiRealtime
```

The non-secret parameters a protocol needs are kept in the corresponding binding, for example the address, region, resource ID and workspace. Keys are provided only by the account source and do not go into `VoiceModel`.

The existing five `TranscribeMethod` values are each mapped to explicit configuration during migration, without probing again. If a custom chat audio protocol has different formats, the format is chosen explicitly in the advanced settings, with no automatic rotation.

### 4.3 Usage preferences are not part of the model definition

Voice, speech rate, recognition language, the auto read aloud switch and so on remain usage settings:

- `SpeechSettings` keeps the system health information and STT usage preferences; the current model becomes a `VoiceModelRef` selection.
- `VoiceSettings` keeps `enabled`, `autoRead`, `speakTool`, voice, speech rate, streaming preference and the character limit; the current model becomes a `VoiceModelRef`.
- Realtime calls keep their own usage policy and current Realtime selection.

These settings no longer store a copy of the protocol; the protocol is always taken from the model in the catalog.

## 5. Unified catalog and accounts

### 5.1 `VoiceCatalogStore`

Add a single voice catalog, responsible for:

- Creating, reading, updating and deleting services, models and account sources.
- Each model's connection test and capability verification state.
- Reading and saving the current STT, TTS and Realtime selections, or providing a unified read/write interface to the existing usage settings.
- Invalidating old verification states after a configuration change.
- Writing non-secret configuration atomically; secrets are still stored encrypted through the existing `KeyCipher`.
- Providing the same state flow to the settings pages and the adapter factory, so that different pages do not each read their own copy.

When the catalog is corrupted, it must not clear the old configuration or silently fall back to defaults. Before migration is complete, the old path stays in use; after migration is complete, corruption should show "voice configuration could not be read" and keep a way to repair it.

### 5.2 Reuse chat provider accounts, but not chat role rules

`ExistingProvider(providerId)` means using an existing chat provider's address, key, request headers and model catalog:

- The voice catalog does not copy that key.
- When adding a voice model, one can directly choose an existing provider, then choose the STT/TTS/Realtime capability and protocol.
- Saving a provider is separated from chat model testing. When only voice is configured, no chat tool-calling test is sent.
- After a chat provider is modified, the voice models that reference it use the new account information, and their verification states are invalidated by configuration fingerprint.
- Before a provider is deleted, the voice models that reference it are listed; once the user confirms, those voice models are deleted along with it, selections in use go back to a safe unconfigured state with a clear notice. No inexplicable dangling references are left.

`VoiceOwned` is for voice-specific accounts, such as the existing standalone streaming ASR and Realtime configurations. These are still managed by the voice catalog, without a separate settings entry point.

`None` is for Android system models and self-hosted services that need no credentials.

## 6. Unified adapters

### 6.1 One registry, three session interfaces

Add `VoiceAdapterRegistry`, which finds adapters by "capability + protocol". Callers submit only the model reference and the parameters for this use:

```text
STT adapter     → creates the existing SpeechSession
TTS adapter     → creates the existing TtsModel / StreamingTtsModel
Realtime adapter → creates the existing CallRealtimeSession
```

The three interfaces stay different; there is no do-everything interface containing all methods. What is unified is configuration, registration, creation, testing and error classification.

The existing `VoiceInput`, `ReadAloud` and Realtime sessions no longer choose implementations by provider or model name; instead:

```text
Current VoiceModelRef
→ VoiceCatalogStore reads the model and account
→ VoiceAdapterRegistry finds the adapter
→ returns the original session/model object
→ follows the existing feature logic
```

When a system capability has no RecognitionService or TTS engine, the model still stays in the catalog, but its state is unavailable and it offers setup guidance; it must not silently disappear, nor quietly switch to a paid model.

### 6.2 Migrating the existing implementations

- STT: keep `SystemSpeech`, `ProviderSpeech`, `DoubaoSpeech`, `LiveSpeech` and the existing protocol parsing. `Transcriber`'s request construction is reused according to the explicit protocol, and `detect` is no longer called.
- TTS: keep the existing OpenAI Speech, Gemini TTS and streaming capability. Add a system TTS adapter.
- Realtime: keep the existing two realtime protocols, events and session implementations, and hook the connection configuration up to the unified adapter factory.

The first version of system TTS uses `TextToSpeech.synthesizeToFile` + `UtteranceProgressListener` to produce a complete WAV, which is then handed to the existing `VoicePlayer`. This does not introduce a second playback path, nor change the existing read aloud logic. Initialization, missing language data, a missing engine, synthesis failure, cancellation and `shutdown` are all handled inside the adapter; the streaming capability is declared false.

## 7. Unified testing and errors

### 7.1 Distinguish saving, connection testing and capability verification

- **Saving**: only local validation; it can be saved as "Unverified", without requiring a network connection.
- **Connection test**: only proves that the address, authentication and protocol handshake work; the UI must not present it as "voice is working".
- **Capability verification**: real verification according to the model type.

Capability verification methods:

- STT: the user holds and says a sentence, and the real transcript is shown. Determining the protocol automatically with one second of silence is forbidden.
- TTS: synthesize a test sentence and start playback on the real playback path; synthesis failure and playback failure get separate messages.
- Realtime: a successful connection records only the connection state; audio verification keeps using the existing real-device verification records and cannot be replaced by the handshake.

After the configuration, account or protocol changes, it goes back to unverified. The existing Realtime audio verification records are kept and migrated by the new model reference.

### 7.2 Unified error classification

At the adapter boundary, existing errors are mapped to general voice categories:

```text
Incomplete configuration / missing credentials / authentication failed / model or capability not supported /
network failure / timeout / rate limited / protocol response error /
system capability unavailable / cancelled by user
```

Each protocol keeps the server's original error for diagnosis, but feature pages handle only the unified categories. Cancellation does not count as a failure. A recognition service not responding, the microphone being in use and authentication failure must not all be lumped together as "microphone unavailable".

## 8. Settings pages

Add a "Speech models" catalog page, grouped by service, with model rows directly showing the `STT`, `TTS` and `Realtime` capabilities.

When adding or editing, the fields for each capability are shown accordingly:

1. Choose an existing provider account, or create a new voice-specific service.
2. Fill in the model and declare one or more capabilities.
3. Explicitly choose a protocol for each capability; preset services fill in the default protocol, and custom services can change it in the advanced settings.
4. Save as unverified, or run the corresponding test.

The selection pages for voice input, read aloud and realtime calls still exist, but are only responsible for "which available model to choose + usage preferences", and no longer each create their own service configuration.

When the model list endpoint has explicit modality information, it can be used for display; when it does not, manual entry is allowed. Capabilities must not be decided by model name, and multiple protocols must not be called one after another to determine capabilities.

## 9. Migrating the old configuration

Use a one-time, retryable migration with an atomic commit:

1. Read the existing `SpeechChoice`, `VoiceChoice`, `CallVoiceProfile` and their account information.
2. Create the new services and models. Those sharing a chat account use `ExistingProvider`; voice-specific configurations use `VoiceOwned` and migrate their credentials safely.
3. Stably keep the original IDs or generate deterministic migration IDs, so that retries do not create duplicate services.
4. The original STT protocols are mapped value by value; TTS keeps the protocol, voice, speech rate and streaming preference; Realtime keeps all configuration, the current selection, connection tests and audio verification records.
5. Only after the new catalog, selections and migration marker have all been written successfully does the runtime switch to the new path.
6. If any step fails, the old path stays in use and the migration is retried at the next launch; it must never happen that half the features use the new configuration while the other half quietly fall back to defaults.
7. After migration, the old data is kept as a read-only rollback copy and is no longer written. After the new version has been verified, the compatibility code and old data are deleted in a separate cleanup task.

After migration is complete:

- `Provider.ttsModels` serves only as migration input for reading old data, and no longer takes part in chat, vision, fallback, model group or voice runtime decisions.
- Whether a chat model is usable is decided by chat capability information and actual chat tests; whether a voice model is usable is decided by the voice catalog's declarations and verification.
- `Transcriber.detect` and the silence-probing path are no longer called by the settings pages or the runtime.

## 10. Acceptance

### 10.1 Catalog and migration

- One service can register models of all three kinds, STT, TTS and Realtime, and one model can also declare several capabilities.
- After each existing kind of STT, TTS and Realtime configuration is migrated, the protocol request parameters and current selection are the same as before migration.
- Multiple Realtime configurations, standalone credentials, region configuration and audio verification records are all kept.
- An interrupted migration can be retried, without duplicates, without losing selections, and without leaking plaintext keys.
- Account modification, deletion, catalog corruption and missing references all have clearly defined behavior.

### 10.2 Integration and use

- Add a TTS-only service; no chat test request is sent at any point, and after saving it can be used for read aloud.
- When adding an STT model, only the protocol the user explicitly chose is used; no silence probing or multi-protocol rotation happens.
- All three usage entry points create their implementations through the same catalog and adapter factory, with no branching by model name.
- The existing golden request/response tests of the protocols keep passing.
- When a capability is not supported, it is blocked before selection or clearly marked in the catalog, rather than waiting until runtime to report an error of unclear meaning.

### 10.3 System models and real devices

- When system TTS is available, read aloud works without a key; a missing engine, missing language data and synthesis failure all come with setup guidance.
- System recognition and system TTS are both detected by public capabilities, with no branches by vendor or build number.
- Verify on a real Android device with the release performance build: integration and selection migration for system STT, system TTS, one batch STT, one streaming STT, one streaming TTS and the existing Realtime.
- This work verifies only integration and basic functions; it does not replace the full acceptance of audio routing, interruption and long calls.

## 11. Suggested implementation breakdown

The detailed task plan will be written separately after the design is approved, in this fixed order:

1. Voice catalog, model references, adapter registry and tests.
2. Hook up the existing STT/TTS/Realtime adapters; the runtime reads only the new catalog.
3. Atomic migration of the old configuration and fallback to the old path.
4. Unified settings page, and separation of account saving from testing.
5. Built-in system TTS adapter.
6. Remove silence probing and the global "speech-only" runtime rule, and clean up the old path only after regression testing is complete.

Every step stays revertible; do not squash all changes into one big unverifiable commit. Implementers may adjust class names and file locations, but may not change the following settled directions: a unified voice catalog, three kinds of adapter, explicit protocols, reusing accounts without reusing chat role rules, lossless migration of the old configuration, and no rewrite of the media and realtime call logic.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
