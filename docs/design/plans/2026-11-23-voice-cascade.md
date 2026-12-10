# Voice cascade (listen → think → speak) implementation plan

Prototype: `docs/design/prototypes/2026-11-23-voice-listen-speak.html` (approved).

## Goals

- In-app voice calls and AI answering/placing phone calls both go through "listen (ASR) → think (text LLM) → speak (TTS)" by default; the realtime voice model is demoted to an advanced option.
- Two levels, provider → model: enter the credentials once per provider, and that brings along its listen / speak / realtime models.
- More than ten built-in providers, each asking only for the fields it needs.

## Integration points

Both kinds of call only accept `CallRealtimeSession` (PCM in, `VolcRealtimeEvent` out):

- AI calls: `CallRuntime.runWork` → `RealtimeSelectionController.callProvider()` → `provider.connect(...)` → `CallPcmBridge`.
- Voice call: `connect` of `VoiceCallOverlay` → `VoiceCallSession` (needs the `mika_request` tool).

The cascade is built as another `CallRealtimeSession` implementation, chosen by the provider factory according to the "call mode"; the event handling of `CallRuntime` / `CallPcmBridge` / `VoiceCallSession` is not changed.

## Modules (`voice/cascade/`)

| Class | Responsibility |
|---|---|
| `FeedRecorder` | `StreamingRecorder` implementation with PCM pushed in from outside; lets all existing STT sessions (upload-based, Doubao streaming, FunASR, Bailian) consume call audio |
| `Pcm16` | Byte/sample conversion, linear resampling, WAV parsing |
| `UtteranceDetector` | Splits utterances by volume: adaptive noise floor, speech-onset detection, end after N seconds of silence, per-utterance limit, lead-in buffer |
| `CascadeListener` | Opens one STT session per utterance and feeds it audio, releases it at the end, takes the Final |
| `SentenceSplitter` | Splits into sentences at commas and full stops, for segment-by-segment synthesis |
| `CascadeSpeaker` | Segment-by-segment TTS → PCM → 24 kHz, `Audio` events; can be interrupted |
| `CascadeBrain` | "Think": always uses `LlmBrain` (chat model + rolling history + tool loop). Phone calls give it `send_dtmf`; in-app gives it `mika_request` - the results that come back from routing are English instructions written for the model, which must pass through the model again before they can be spoken, so in-app does not read them out verbatim |
| `CascadeVoiceSession` | Orchestrates the pieces above and produces the same event sequence as the realtime model; rough interruption |
| `CascadeEngine` | Assembles listen / speak / think according to the selection, for both kinds of call |

Event conventions: the user starting to speak is `UserSpeaking`, the transcript is `UserTranscript(final, complete, current)`; an answer is `AssistantAudioStarted` → `AssistantTranscript` → `Audio`… → `AssistantTextEnded` → `AssistantAudioEnded`; interruption is `AssistantInterrupted`; `sendGreeting(text)` is synthesized verbatim.

## Catalog and selection

`VoiceSelections` gains:

- `engine` (standard / realtime, standard by default)
- `think` (light model / main model)
- `silenceMs` (1500 by default)
- `bargeIn` (on by default)
- Phone-only: `callEngine`, `callStt`, `callTts`, `callTtsVoice`; when null they follow the general setting

## Providers (`voice/vendors/`)

`VoiceVendors` registry: each provider gives its fields, models (listen / speak / realtime) and default voice, and a `VoicePresetPlan` is generated on save.

Multi-field credentials are mapped onto the three existing slots of `VoiceCredentials`, without changing the storage format:

- Tencent: SecretId → appId, SecretKey → apiKey
- iFlytek: APPID → appId, APIKey → apiKey, APISecret → accessKey
- Azure: the region is written into binding.region

New protocols:

| Capability | Protocols |
|---|---|
| Listen | ElevenLabs, Deepgram, Azure short audio, Tencent one-sentence recognition, iFlytek dictation |
| Speak | MiniMax T2A, Volcano TTS, Bailian Qwen TTS, ElevenLabs, Deepgram, Azure, Tencent, iFlytek |

The OpenAI-compatible ones (Groq, SiliconFlow, Zhipu) use `AudioTranscriptions` / `OpenAiSpeech` directly plus an endpoint.

## UI

- Voice: home page (1) Listen / Speak / Call mode / Voice services; (2) Listen, (3) Speak, (4) Call mode, (5) Realtime model, (6) provider list, (7) provider details, (8) add, (9) enter credentials, (10) result.
- Phone: (11) three tabs, answer calls / place calls / History, plus ⚙ and a readiness card; (12) listen/think/speak status during a call; (13) Setup checklist; (14) settings; (15) listen and speak for phone calls; (16) call audio; (17) rules; (18) Greeting; (19) record details.
- New strings complete in all 12 language directories.

## Order

1. Catalog selection and provider registry (JVM tests)
2. New protocols (JVM tests, following the official docs)
3. Cascade engine (JVM tests: utterance splitting, sentence splitting, event sequence, interruption)
4. Connect to both kinds of call, plus the readiness check
5. UI and strings
6. Full unit tests, perf package, walking through the pages and one voice call on a real device

## Known limitations

- The phone's built-in recognition can only listen to the microphone, so it cannot be used for "listen" in phone calls; the setup checklist points this out.
- The new realtime protocols (Bailian Omni, Gemini Live) are not connected in this round; realtime is still Volcano and OpenAI.
- Each provider's API is implemented from its public docs; those without a real key only have request/parsing unit tests.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
