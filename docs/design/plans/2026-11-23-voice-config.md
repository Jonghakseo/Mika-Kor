# Voice configuration redesign implementation plan

Prototype: `docs/design/prototypes/2026-11-23-voice-config.html` (approved by the user on 11-23).

Goal: the "Voice" group on the models page has three rows (Voice input / Read replies aloud / Voice call) plus "Voice services"; the voice capabilities a chat account offers appear automatically; adding a service goes through presets; protocols appear only under "Advanced > Custom"; the calls page handles only what belongs to phone calls, and its voice follows "Voice call" by default.

Only the post-migration path (`legacyMigrationComplete`) changes. If the migration fails, the old pages stay as they are.

## Current state, key points

- In-app voice calls and AI phone calls (answering and placing) both read `selections.realtime`: "follow" is already how it works today; what is missing is "set separately for phone calls".
- The voice is stored twice: `RealtimeBinding.speaker` and `CallConfig.speaker`, synced both ways in `CallRuntime`.
- Chat accounts do not enter the catalog automatically; they have to be registered again by hand on the catalog page.
- The entry points are scattered: the read-aloud card in `RolesSection`, `SpeechSection`, `VoiceCatalogSection`, and "Voice services" / "Call configuration" on the calls page.

## A Data layer (pure Kotlin, tests first)

1. **`voice/model/ProviderVoiceOffers.kt`**: derives from a chat provider the voice models it can offer (only official addresses are recognized).
   - OpenAI (`api.openai.com`): transcription, synthesis, realtime voice.
   - Gemini: inline recognition, TTS.
   - Nothing is offered for a provider that does not match; the user can go through "Custom".
   - `adopt(offer)`: upserts the `provider:<id>` service and the matching model as needed, then returns the ref. The service id stays the same as the one the migration uses.
2. **`voice/model/VoiceVoices.kt`**: the list of voices available for each protocol (TTS + realtime). An already saved custom value is kept and shown as "Custom: xxx".
3. **Set separately for phone calls**: `VoiceSelections` gets `callRealtime: VoiceModelRef? = null`; null means follow. `RealtimeSelectionController` gets `callCurrent()` and `selectForCalls()`. `CallRuntime` switches to reading `callCurrent()`; in-app voice calls still read `current()`.

## B Voice group + three role pages

1. `ModelSetupScreen`: after migration, the read-aloud RoleCard, `SpeechSection` and `VoiceCatalogSection` are replaced by one `VoiceHubSection`, containing the three rows plus Voice services. Each row shows the current choice and its status (available / set up).
2. Voice input page: options = built into the phone + STT in the catalog + offers derived from chat accounts. Each option has tags (text as you speak / transcribed after you finish, free / paid), with "Say a sentence" next to it. Below is a group of presets you "can still add".
3. Read-aloud page: TTS options as above, with "Preview" next to them. The voice becomes a dropdown (from A2); speech rate, streaming read-aloud and automatic read-aloud are grouped under "When to read".
4. New voice call page: realtime voice options + voice dropdown + "Also uses this choice: AI calls".

## C Voice services + preset setup

1. The voice services page has two groups:
   - "From chat accounts": read-only, lists capabilities by offer.
   - "Voice only": built into the phone + VoiceOwned / None services in the catalog.
2. Presets on the add page: Volcengine (two columns, recognition and realtime), Alibaba Cloud Bailian (one key + region), OpenAI-compatible, self-hosted recognition service. The current catalog form moves to "Advanced > Custom".
3. After saving, each item is tested; every item on the test result page has a "Use for..." button.

## D Calls page

1. The "Voice and models" group is replaced by a single "Who speaks" row, which opens the phone call voice page: follow / set separately + voice.
2. The "Call configuration" dialog keeps only the opening line, default instructions and duration; the Voice ID and audio channel move out of it.
3. "This phone" group: phone call audio page (channel + two-way live test); when auto-answer is blocked, tapping it goes straight to the live test.
4. Remove the key dialog from the calls page (credentials belong to voice services). "Voice for this call" for a single outgoing call stays.

## E Wrap-up

- Add the new strings to all 12 values directories.
- Unit tests: `./gradlew :app:testDebugUnitTest --tests 'com.wangzan101.mika.voice.*' ... ui.*`.
- Build `compileDebugAndroidTestKotlin`, install on a real device and walk through it, using the perf package.

Each phase is committed separately.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
