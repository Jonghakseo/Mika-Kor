# Doubao streaming speech recognition 2.0

## Entry point and configuration

Under Settings > Model > Voice > Voice input, the "Live speech services" group has two rows: "Doubao streaming ASR 2.0" and "Qwen real-time speech recognition" (for the latter see [live-asr.md](live-asr.md)). While no credentials are saved, the Doubao row is marked "Not set" and tapping it opens a separate settings page (`app/voice/ui/SpeechModelScreen.kt`); once credentials are saved, tapping the circle selects it, and "Settings" on the right opens the page to change the credentials, switch the billing plan or delete them. At the top of the settings page a segmented switch chooses between the "New console" (speech service API key) and the "Legacy console" (App ID + Access Token); for billing, choose the Duration plan `volc.seedasr.sauc.duration` or the Concurrency plan `volc.seedasr.sauc.concurrent`, and the account must have the corresponding service activated first. When only the billing plan is changed without re-entering credentials, the saved credentials are kept. The Ark chat provider, the chat model list and their credentials take no part in this flow.

Saving only stores encrypted data on this phone; it does not call the online service and does not mark the configuration as verified. A connection is opened and audio sent only while the microphone is held down, which may incur service charges. The credentials can be deleted on their own; deleting the Doubao credentials currently in use turns voice input off. System recognition and the existing whole-clip audio transcription keep their own paths and are not switched to the paid service automatically.

The credentials are encrypted with the existing `KeyCipher` / Android Keystore under a separate alias, and the selection JSON contains only the resource ID. Input fields do not fill the saved key back in, and no persistable Compose state is used. Diagnostics record only the engine and resource ID; server error messages are not shown directly, to avoid accidentally echoing credentials or audio content.

## Realtime path

`SpeechChoice.Doubao` → `SpeechResolver` → `VoiceInput` → `DoubaoSpeech`. The chat composer and the floating capsule share the same entry point.

- `PcmRecorder(streaming = true)` provides 16 kHz, mono, PCM16 samples in real time; the existing non-streaming mode can still return a whole recording.
- `DoubaoTransport` uses a separate OkHttp WebSocket client to connect to `wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_async`. Credentials are sent only to the fixed official endpoint; the production client does not follow redirects.
- After the handshake it first sends a gzip JSON initialization and waits for the server's first acknowledgement before sending audio. 50 ms sample chunks are merged into 200 ms audio packets; buffered audio is also sent at 200 ms intervals. PCM is little-endian; the protocol's lengths and optional sequence numbers are big-endian.
- Sending audio and receiving results run in parallel. It requests `result_type=full`, so each `Partial` replaces the whole earlier text instead of being concatenated and causing duplicates. `definite` is a flag that a sentence segment is stable and cannot be used as the condition for the whole session ending.
- On release, recording stops, samples already queued are kept, and the last packet is sent (flag 2, containing the tail audio shorter than 200 ms, or an empty final packet); it then keeps waiting for the server's final flag/negative sequence number before emitting the `Final` event. A disconnect without the final packet fails, and incomplete text is not taken as the final result.
- Cancelling closes the events, the audio stream and the connection, and suppresses late results. When recording ends automatically, the final packet is sent as well. The handshake and initialization get 10 seconds each, after the final packet is sent it waits at most 10 seconds, and the whole session lasts at most 75 seconds; the existing UI's hold-to-record limit is still 60 seconds.
- The audio queue holds at most about 5 seconds, and the network send queue and the response queue are also bounded. Exceeding a limit fails and releases the microphone instead of silently dropping audio. Responses after gzip decoding are limited to 1 MiB.

The device IMEI/MAC, chat history and images are not sent. The bidirectional interface handles language with the service's default recognition capability, and `audio.language`, which only the unidirectional interface supports, is not forced into it.

## Verification and limits

Added `DoubaoProtocolTest`, `DoubaoSpeechTest`, `DoubaoTransportTest` and `DoubaoSettingsTest`, covering protocol samples, realtime upload, full-text replacement, the tail packet, timeouts, cancellation, both generations of request headers, authentication failure, and saving/restoring/deleting credentials with AES/GCM. All fixtures are simulated samples and fake credentials; the WebSocket tests connect only to a local MockWebServer.

A normal Android development environment can run:

```sh
./gradlew :app:testDebugUnitTest --tests 'com.wangzan101.mika.voice.*'
./gradlew :app:assembleDebug
```

Permissions, charges, latency and accuracy with a real Volcano Engine account need to be verified by someone who has an account; without an account you can only confirm the settings page, saving and deleting credentials, and the failure messages.

## References and implementation sources

Official protocol as checked on 2026-11-01:

- [Large-model streaming speech recognition API (binary frames)](https://docs.volcengine.com/docs/doubao-voice/large-model-streaming-automatic-speech-recognition-api-1?lang=zh)
- [Real-time speech recognition (current parameters and 2.0 resources)](https://docs.volcengine.com/docs/doubao-voice/bidirectional-streaming-automatic-speech-recognition-websocket?lang=zh)

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
