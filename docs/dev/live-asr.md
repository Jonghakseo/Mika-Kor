# Qwen real-time speech recognition: self-hosted service and Alibaba Cloud Bailian

This document has two parts:

- **If you want to deploy a recognition service yourself** (this is what "Deployment guide" on the settings page opens): read "How to deploy a self-hosted service" below.
- **If you want to understand or change how the app implements this**: read from "Entry point and configuration" on.

## How to deploy a self-hosted service

The app has only one requirement for a self-hosted service: it speaks the set of WebSocket messages in the section "Messages of the self-hosted service", and the phone can reach it (usually a machine with a GPU on the local network). No account or key is needed.

### Supported models

| Model | How to deploy |
|---|---|
| Fun-ASR-Nano (`FunAudioLLM/Fun-ASR-Nano-2512`) | Use the realtime service that ships with the Fun-ASR repository; works out of the box |
| Qwen3-ASR (`Qwen/Qwen3-ASR-1.7B`) | There is no ready-made service with the same protocol; you have to put your own front end in front of vLLM |

Both are filled in the same way in the app: on the Self-hosted tab enter "host:port" and tap "Connect and use". The app does not distinguish which model is on the other end; the UI calls both "Qwen (self-hosted)".

### Fun-ASR-Nano

Start the service with serve_realtime_ws.py from the [Fun-ASR repository](https://github.com/FunAudioLLM/Fun-ASR), and set up the environment following its docs/realtime_demo.md. The default port is 10095; when only the host is entered in the app, this port is added automatically.

### Qwen3-ASR + vLLM

Three steps: vLLM hosts the model, one change to the chat template, and a front end in front that speaks the app's set of messages. The parameters below have been run on vLLM 0.25.1.

**Step 1: start the model**

```sh
vllm serve Qwen/Qwen3-ASR-1.7B --host 127.0.0.1 --port 10098 \
  --max-model-len 4096 --gpu-memory-utilization 0.2 --chat-template chat_template.jinja
```

- `--max-model-len`: without it the default is 65536, which will not start with a small GPU memory allowance. 4096 fits about 5 minutes of audio (about 13 tokens per second), which is plenty when one utterance is taken to be at most 60 seconds.
- `--gpu-memory-utilization`: the weights take about 4 GB of GPU memory; the rest is cache for concurrent requests, so set it according to the size of the GPU.
- It listens only on the local machine; what faces outward is the front end from step 3.

**Step 2: make the chat template support "what the reply starts with"**

`chat_template.jinja` is the model's own chat template (the content of chat_template.json in the weights directory) plus two additions: in the loop that collects the system text, also accumulate the text of assistant messages; and when there is an assistant message at the end, write it verbatim as the start of the reply, without an end token.

```jinja
{%- elif m.role == "assistant" -%}
  {%- set ns.has_prefix = true -%}
  {%- set ns.prefix = ns.prefix + m.content -%}
{# …write the system and user parts as in the model's own template… #}
{%- if ns.has_prefix -%}
{{- "<|im_start|>assistant\n" + ns.prefix -}}
{%- elif add_generation_prompt -%}
{{- "<|im_start|>assistant\n" -}}
{%- endif -%}
```

Include `"add_generation_prompt": false, "continue_final_message": true` in the request body and put the assistant's opening text in the last message; what comes back is only the text that follows it.

**Step 3: write the front end**

Toward the app, the front end speaks the messages in "Messages of the self-hosted service"; toward vLLM, it calls the chat completions endpoint (/v1/chat/completions, with the whole audio clip in one user message). It has to do the following:

1. **Segmentation**: cut speech segments with a streaming VAD. A segment goes into `sentences` only once it is finished (a pause, `STOP` received, or 60 seconds without a pause).
2. **Preview** (one `partial` roughly every second): resend the whole audio of this segment up to this moment; take the previous result minus its last 5 or so tokens as the start of the reply, so the model only continues after it; the first two previews of each segment carry no start. This is the streaming approach of the model's official SDK, and earlier words do not flip back and forth. `partial_start_ms` stays at the start of this segment.
3. **Finalization**: after the segment ends, decode the whole segment once more without a start, and use that result.
4. **Language**: the model's reply begins with "language <language name>" plus an `<asr_text>` marker, which must be removed; a language name of None means no speech was heard and is treated as empty. Let the model judge the language itself first, and only when it differs from what `LANGUAGE:` specified, put the language marker in the start of the reply and decode again (forcing the language from the start makes silence get decoded as filler words).
5. **Hotwords**: put the words from `HOTWORDS:` into the system message.
6. **Don't cut stutters**: "因为因为因为" ("because because because") is what the speaker really said, so keep it as it is; only when the same short piece repeats dozens of times in a row is it taken as the model going in circles.
7. **The rest follows the protocol**: `START` may be repeated to start again; `LANGUAGE:` and `HOTWORDS:` may arrive before or after `START`; a `STOP` with no audio sent only gets `stopped` back; when the model service is unreachable, disconnect right away instead of making the app wait for a timeout.

**Why not use a ready-made interface directly**

| Ready-made interface | Problem found in testing |
|---|---|
| vLLM's own realtime interface (/v1/realtime, with the model architecture switched to Qwen3ASRRealtimeGeneration) | Fixed 5-second segments, each decoded separately, with no preceding context, and the language cannot be specified: text comes out only once every 5 seconds, words are broken or repeated at the seams, and about 30% is wrong on real human reading. Checked against vLLM main's source on 2026-11-18; the way it segments and decodes has not changed. |
| vLLM's transcription interface (/v1/audio/transcriptions) | Cuts the audio into 30-second pieces and joins them, adding extra punctuation at the joins. |
| The streaming interface of the official package qwen-asr (streaming_transcribe etc.) | It is an in-process Python interface, with no WebSocket and no segmentation. A thin conversion layer can connect it and the final results are accurate too, but the audio only grows and never shrinks, so after a few minutes of speech it exceeds the context length and errors out (with the context set to 4096, a 5-minute recording did not finish); when a language is specified, silence gets decoded as filler words; one preview every 2 seconds by default; the package (0.0.6) pins vLLM to 0.14.0. |

**Measurements**

Same set of recordings, same client, comparing Fun-ASR-Nano's realtime service with the Qwen3-ASR front end described above (several clips each of clear reading, reading with verbal tics, and casual multi-person chat, 30 to 50 seconds per clip):

| | Fun-ASR-Nano | Qwen3-ASR front end |
|---|---|---|
| Final result for clear reading | No wrong characters | No wrong characters |
| Preview lag behind audio | About 0.3 seconds | About 0.1 seconds |
| Preview rewriting earlier text | Up to a dozen or so times per clip | At most once per clip |

## Entry point and configuration

Under Settings > Model > Voice > Voice input, in the "Live speech services" group, the row below Doubao is "Qwen real-time speech recognition". Its settings page (`app/voice/ui/LiveSpeechSetup.kt`) has three tabs side by side at the top: "Self-hosted", "Bailian · Beijing" and "Bailian · Singapore", each with its own settings, and it opens on the one in use (or last used) (`FunAsrTab.of`). If it has never been set up, tapping the row opens the settings page; once set up, tapping the circle reuses the kind used last time (`SpeechSettings.lastLive`: the self-hosted address, or the model and workspace of one Bailian region; if that one can no longer be used, the settings page opens), and "Settings" on the right opens the page to change it. The row's second line says which kind is in use, such as "Self-hosted · 192.168.1.10:10095" or "Bailian · Beijing · fun-asr-realtime".

- **Self-hosted**: the page states that Fun-ASR-Nano and Qwen3-ASR are supported, and the "Deployment guide" row opens this document (`FunAsrProtocol.DEPLOY_GUIDE`). Enter the service address. When only "host" or "host:port" is written, it is completed with `ws://`, and a missing port gets 10095 (the default port of serve_realtime_ws.py in the Fun-ASR repository); `http(s)://` is changed to `ws(s)://`, and addresses with a username and password are rejected (`FunAsrProtocol.normalize`). The address is not a secret; it is stored in the selection JSON (`SpeechChoice.FunAsr`) and also recorded separately (`SpeechSettings.funAsrUrl`), so it is prefilled when you switch to something else and come back.
- **Bailian · Beijing / Bailian · Singapore**: API keys for Beijing and Singapore are not interchangeable, so each region stores its own key, last model and workspace ID. The key is encrypted with `KeyCipher` and stored separately (the same Keystore alias as the Doubao credentials, a different key name) and is not filled back into the field; when one is saved, leaving the field blank keeps it, so only the model or workspace changes. The model list offers `fun-asr-realtime` (default), `paraformer-realtime-v2` and `qwen-audio-3.1-asr-flash-message`, and other models using the same run-task protocol can also be entered by hand (only letters, digits and `.-_` are accepted). The workspace ID is optional: if filled in, it connects to the workspace's dedicated endpoint `wss://<workspace>.<region>.maas.aliyuncs.com/api-ws/v1/inference` (the region part is `cn-beijing` or `ap-southeast-1`; recommended by the documentation), and if not, it connects to the general endpoint `dashscope.aliyuncs.com` / `dashscope-intl.aliyuncs.com` (still available); the ID has whitespace removed and is lowercased, gets the `llm-` prefix added if it lacks it (IDs in the console start with it), and only letters, digits and hyphens are accepted (it is put into the host name, `BailianProtocol.workspace`); the page shows the address this will connect to. The selection JSON holds only the model, region and workspace ID (`SpeechChoice.Bailian`). When the key of a region is deleted while that region is in use, voice input is turned off.

All three tabs have a "Recognition language" group (`AsrLanguage`): Auto (default, nothing specified, the service decides), Chinese, English, Japanese, Cantonese, Korean; each tab keeps its own, stored as `language` in the selection JSON (an unknown code is treated as Auto rather than invalidating the whole selection). Which languages a self-hosted service can recognize depends on the model it runs (Fun-ASR-Nano has only Chinese, English, Japanese and Chinese dialects; the multilingual version and Qwen3-ASR have more).

On all three tabs, "Connect and use" first makes a test connection (`probeLiveAsr`): connect, send the opening message, and if the server replies "started" (address, authentication and model all accepted) it counts as working; it then sends the closing message and disconnects, and only then saves and selects it. The test connection sends no audio and incurs no recognition time; it does not wait for the server's closing response to the empty recognition. If it fails, the page states the reason (`SpeechOptions.probeFailure`: the key was rejected, the service refused the request (with only the error code), or it couldn't connect), without showing the server's own words.

## Realtime path

`SpeechChoice.FunAsr` / `SpeechChoice.Bailian` → `SpeechResolver` → `VoiceInput` (Bailian takes the key by region and picks the endpoint by workspace) → `LiveSpeech` (`app/voice/LiveAsr.kt`). The chat screen's composer and the floating capsule share the same entry point, and where the text goes after release is the same as for the other engines: in the composer it is filled into the composer for the user to send, and in the capsule it is sent directly to whatever the capsule is pointed at. So the `Final` handed over must be the full text after the server has finished, never an intermediate result that has not been fully received.

- Both use "text control messages + binary PCM audio": `LiveAsrProtocol` only handles what to send at the opening, what to send at the close, and how to read the server's messages (read as `Started` / `Text(stable, tail)` / `Ended` / `None`; a server error throws `LiveAsrError`, carrying only the error code); connecting, uploading and waiting for the final result are all in `LiveSpeech`.
- `LiveAsrTransport` is a separate OkHttp WebSocket client: it does not follow redirects, sets no read timeout, and reads binary responses as UTF-8 text; a handshake 401/403 is reported as `ModelError.Auth`, 429 as rate limiting, and anything else counts as the network being unreachable, without carrying the server's own words. The request headers are only those meant for it (Bailian gets `Authorization: Bearer <Key>`; the self-hosted service gets none).
- `PcmRecorder(streaming = true)` provides 16 kHz mono PCM16 in 50 ms chunks, combined into 100 ms packets (little-endian). No audio is sent before the server replies "started"; the recording during that time stays in the recorder's queue (at most about 5 seconds). For Bailian, two packets are at least 50 ms apart (the official example sends one 100 ms packet in real time, and audio accumulated before connecting catches up at double speed); the self-hosted service has no rate limit.
- Each `Text` is a whole replacement, not concatenated; `stable` is the settled sentences and `tail` is the sentence still changing, and the UI draws according to `Partial(stable, tail)`. When joining sentences, a space is added only if the characters on both sides are Latin letters or digits (`joinAsr`).
- On release, recording stops, the remaining audio is sent (a tail shorter than a packet is sent as well), then the closing message, and the `Final` event is emitted only after the server says it has ended; a disconnect, an error or a final-result timeout (10 seconds) all count as failure, and an intermediate result is not taken as the final text. The handshake and the opening each wait 10 seconds; the whole session has no limit (`SpeechSession.unlimited`): you can hold as long as you like, without the 60-second cap of hold to talk and without a countdown, and the recorder sends as it records without keeping the whole recording (`unbounded` in `PcmRecorder`). When there is too much text, the card drops earlier finished sentences so the newest words always stay visible. The self-hosted service's final result is the server re-decoding the whole last segment (since the last pause), and the server outputs at most 512 tokens at a time, so when someone talks for a long time without pausing, this last segment may be cut short; a pause of about 3 seconds in between splits the sentence, and then it is not affected. Cancelling closes the events, the recording and the connection, and late results no longer pop up.

### Messages of the self-hosted service (`FunAsrProtocol`)

Text `START` → the server replies `{"event":"started"}`; after that audio is sent while held, and roughly every half second the server replies with the full text up to that moment `{"sentences":[{"text","start","end"}],"partial":"…","partial_start_ms","duration_ms","is_final":false}` (`sentences` are the settled sentences cut by the VAD, `partial` is the sentence being spoken, and each reply is a whole copy); text `STOP` → first the final result with `is_final` true (at which point `partial` is merged into `sentences`), then `{"event":"stopped"}`, and it ends only when `stopped` is received. If no audio was sent, the server gives no final result and replies `stopped` directly, which is treated as nothing heard clearly (empty string).

When a recognition language is specified, `LANGUAGE:<Chinese language name>` is sent before `START` ("中文", "英文", "日文", "粤语", "韩文"; Fun-ASR's server puts it into the prompt "语音转写成…" ("transcribe the speech into…")), and the server replies `language_set`; with Auto it is not sent. Acknowledgements such as `hotwords_set` and `language_set` do not change the text. Each hold to talk uses a new connection. Fun-ASR's server model decodes serially, so several people using it at once will queue.

**How the preview of long sentences is stitched (`PartialStitch`)**

When an utterance is long with no pause in it (the VAD has not split it yet), Fun-ASR's server decodes `partial` using only the last 15 seconds (server parameter `--partial-window-sec`); earlier words drop out of `partial` and go into `sentences` as a whole only once this segment is finished. So when `partial_start_ms` grows while `sentences` stays the same, the app stitches the successive `partial`s into the full text up to this moment:

1. Find where in the text already shown the start of the new piece falls: comparing only letters and digits, align the first 12 characters at each position, and the position with the most matches wins, allowing an occasional character to have been rewritten; if fewer than half or fewer than 3 match, estimate by time proportion.
2. For the overlapping part, its first 8 characters keep what was already shown (the start of the new piece is the very front of the window, where the preceding context was cut off, so it is the most likely to be decoded wrongly or repeated); further on, it switches to the new piece only at a point where both pieces have two identical characters in a row, never in the middle of an English word; if no such point is found, the whole piece is replaced from the start of the window.
3. When the server puts this segment into `sentences`, the retained characters are dropped and the server's sentences are used instead.

This only affects the preview while held; the final text uses only the server's final result.

### Bailian's messages (`BailianProtocol`)

After connecting, it sends `run-task` (`header.action/task_id/streaming=duplex`, `payload.task_group=audio, task=asr, function=recognition, model, parameters{format=pcm, sample_rate=16000}, input{}`, with task_id freshly generated each time as 32 hex digits) and waits for `task-started` before sending audio. In `result-generated`, `payload.output.sentence` is a whole replacement of the same sentence by `sentence_id`; when `sentence_end` is true the sentence is settled, and late intermediate results with the same ID no longer change it after that; those with `heartbeat` true are skipped. After all audio is sent it sends `finish-task` (same task_id) and ends only on `task-finished`; without waiting, the last sentence would be lost. `task-failed` takes only `error_code`, and authentication or billing errors (InvalidApiKey, AccessDenied, Arrearage, etc.) are reported as the key being rejected. The message version of Tongyi dictation (`qwen-audio-*`) gives no intermediate results by default, so `intermediate_result_enabled=true` is added for it at the opening; this is the only place that differs by model name (without it, text cannot appear while speaking). When a recognition language is specified, `parameters.language_hints` gets only one language code (zh, en, ja, yue, ko; fun-asr-realtime recognizes only the first), and with Auto it is not passed.

## Verification and limits

`FunAsrProtocolTest`, `PartialStitchTest`, `BailianProtocolTest`, `LiveSpeechTest`, `LiveAsrTransportTest` and `LiveSpeechSettingsTest` cover: message samples for both (the self-hosted service's samples are taken from a real service's responses, including all responses to an utterance of over 40 seconds without a pause, `app/src/test/resources/voice/funasr-long-utterance.jsonl`: with punctuation removed, every preview is a prefix of the final result), address normalization, no audio before acknowledgement, whole replacement, the tail packet, `Final` only after the end event, failure on disconnect and timeout, cancellation, the test connection, request headers, a rejected handshake not carrying the server's words, encrypted storage, retrieval and deletion of the key, reading and writing the selection with bad data falling back to Auto, "Deployment guide" pointing at the document in the repository, and the wording of the settings page. The WebSocket tests connect only to a local MockWebServer.

```sh
./gradlew :app:testDebugUnitTest --tests 'com.wangzan101.mika.voice.*'
```

Verified on a real device: self-hosted (a Fun-ASR-Nano realtime service on the local network) with hold to talk shows text while speaking, and after release the text goes into the composer; Bailian Beijing passed the test connection after entering the key and workspace ID, and hold to talk shows text the same way. Bailian's charges, latency and accuracy depend on what the account actually gets.

## References

Checked on 2026-11-07:

- [Fun-ASR repository](https://github.com/FunAudioLLM/Fun-ASR) (serve_realtime_ws.py, docs/realtime_demo.md)
- [Qwen3-ASR repository](https://github.com/QwenLM/Qwen3-ASR) (streaming example examples/example_qwen3_asr_vllm_streaming.py; checked on 2026-11-18)
- [Bailian real-time speech recognition](https://help.aliyun.com/zh/model-studio/real-time-speech-recognition-user-guide), [Fun-ASR real-time speech recognition WebSocket API](https://help.aliyun.com/zh/model-studio/fun-asr-realtime-websocket-api)

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
