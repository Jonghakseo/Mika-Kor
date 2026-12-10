## Why

#747 wired dynamic rotation into the key pool: `GeminiModel` / `OpenAiCompatModel` call back `onRateLimit` on HTTP 429, 401 and 403, and the `ProviderStore` wiring calls `KeyPoolManager.markRateLimited` without exception (automatic revival after a 60-second cooldown). But `KeyPoolManager.markExhausted` (permanently invalid on 401/403; the #747 commit message states "Automatically mark rate-limited **or exhausted** keys on HTTP 429, 401, 403") has **zero calls** in production code: a bad 401/403 key is only cooled down for 60 seconds, revives when that expires, is picked by rotation again, gets 401 again, in an endless loop.

Consequence: when an invalid key (expired, account deleted, copied wrong) gets mixed into a multi-key pool, every time its turn comes a request round trip is wasted; one round every 60 seconds, and it never heals itself. The callback signature `(key, retryAfterMs) -> Unit` carries no HTTP status, so the wiring could not tell the cases apart even if it wanted to.

## What Changes

- The callbacks of `GeminiModel` / `OpenAiCompatModel` carry the HTTP status code: `onRateLimit: ((key: String, retryAfterMs: Long?) -> Unit)?` becomes `onKeyRejected: ((key: String, retryAfterMs: Long?, status: Int) -> Unit)?` (#747 is unreleased, so the rename has no compatibility burden; the old name was misleading for 401/403 anyway). The trigger set is still 429/401/403, and the in-model retry with another key is unchanged.
- The `ProviderStore.buildModel` wiring routes by status: 429 → `markRateLimited(key, retryAfterMs)`; 401/403 → `markExhausted(key)`, so the "exhausted" semantics are actually wired up.

## Capabilities

### New Capabilities

- `key-pool-auth-exhaustion`: the key pool permanently marks a key exhausted on 401/403 (authentication failure/ban), instead of reviving it again and again through the 60-second rate-limit cooldown; on 429 the key is still avoided temporarily according to Retry-After or the default cooldown.

### Modified Capabilities

(None: #747 has not been released yet, so the external behavior of `key-pooling` is corrected before release, which does not count as a change to a released capability.)

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
