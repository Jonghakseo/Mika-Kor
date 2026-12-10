## 1. Model callbacks carry the HTTP status

- [x] 1.1 `GeminiModel`: `onRateLimit: ((String, Long?) -> Unit)?` becomes `onKeyRejected: ((key: String, retryAfterMs: Long?, status: Int) -> Unit)?`, and the two callback sites in complete / completeStreaming pass the actual status code; the retry with another key is left untouched.
- [x] 1.2 `OpenAiCompatModel`: same as 1.1 (two call sites in total, in complete / completeStreaming).

## 2. The wiring routes by status

- [x] 2.1 `KeyPoolManager.markRejected(providerId, key, status, retryAfterMs)`: 429 → `markRateLimited`, 401/403 → `markExhausted`; the two wiring points in `ProviderStore.buildModel` now call it.
- [x] 2.2 The current behavior where `activeApiKey` falls back to the first key when the whole pool is exhausted is kept (a single bad key reports the error truthfully; the test `authFailureMarksKeyExhaustedThroughWiredModel` does not change that path).

## 3. Tests

- [x] 3.1 `:core` model layer: MockWebServer returns 401/403/429, asserting that the callback receives the matching status code and retries with another key (OpenAiCompatModelTest +2, GeminiModelTest +1).
- [x] 3.2 `:app` wiring layer: `ProviderStoreTest.authFailureMarksKeyExhaustedThroughWiredModel`: the real buildModel goes through MockWebServer, and after the 401 only the good key is left in the pool.
- [x] 3.3 Regression: `./gradlew :core:test :app:testDebugUnitTest :core:cliTest` + the 12 `tools/i18n` checks + `translations.py check` all green.

## 4. Verification and wrap-up

- [x] 4.1 Evidence of the mock endpoint behavior is recorded in `evidence/evidence.md` (the model HTTP layer is pure JVM code, so there is no dedicated real-device check).
- [ ] 4.2 Commit the branch, push to the fork, open a PR (title following the "current state → change" convention), and wait for all four CI groups to go green.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
