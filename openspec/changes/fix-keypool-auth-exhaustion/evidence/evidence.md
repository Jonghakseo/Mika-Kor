# fix-keypool-auth-exhaustion evidence

## 2026-11-20 local verification (JVM layer)

Baseline: `main` @ `0c258ac9` (#747 merged, not yet released); branch `fix/keypool-auth-exhaustion`.

1. **Locating the defect**
   - `grep -rn markExhausted --include="*.kt" core/ app/`: zero calls in production code (used only by `KeyPoolManagerTest`).
   - The two wiring points in `ProviderStore.buildModel` (OpenAiCompat/Gemini) call `markRateLimited` (60s default cooldown) for 429/401/403 without exception, so a bad key revives when the cooldown expires and is picked by rotation again and again.
   - The #747 commit message states "Automatically mark rate-limited **or exhausted** keys on HTTP 429, 401, 403", but the exhaustion semantics were never wired up.

2. **Tests after the fix** (`./gradlew` locally, JDK 17)
   - `:core:test --tests …KeyPoolManagerTest --tests …OpenAiCompatModelTest --tests …GeminiModelTest`: passed (5 new cases: 401→exhausted with no revival, 403→exhausted, 429→cooldown that recovers, OpenAi callback carries the status + switches key, Gemini callback carries the status + switches key).
   - `:app:testDebugUnitTest --tests …ProviderStoreTest`: 90/90 passed (new case with the real wiring `authFailureMarksKeyExhaustedThroughWiredModel`: MockWebServer returns 401/200, and it asserts that after `sk-bad` is marked exhausted `getActiveKey` has only `sk-good` left, and that the Authorization headers of the two requests are sk-bad and sk-good respectively).
   - Full regression: `:core:test :app:testDebugUnitTest`, `:core:cliTest`, `python3 -m unittest discover -s tools/i18n` (12 OK), `python3 tools/i18n/translations.py check` (3667 resources OK) all passed.

3. **Reproducing the behavior before the fix** (the semantics of the same cases on main)
   - On main no test covers this wiring at all; before the fix a 401 only went into the 60s cooldown (the behavior of `KeyPoolManagerTest.rateLimitedKeyBypassedAndAutoRecovers` holds equally for 401), and after it expires `getActiveKey` picks the bad key again.

## Notes

- The model HTTP layer is pure JVM code with no device-specific behavior, so no dedicated real-device check was done (the provider configuration on a real device is the user's everyday data and by convention is left untouched).
- It changes the same area as open PR #758 (the `requestWithKeyRotation` refactor) without overlapping: that PR keeps the two-parameter callback and does no routing by status; if it is merged first, a small rebase is needed.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
