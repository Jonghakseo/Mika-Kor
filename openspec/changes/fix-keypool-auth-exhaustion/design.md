## Context

#747 (not yet released) introduced the key pool: `KeyPoolManager` separates two kinds of failure, 429 rate-limit cooldown (`markRateLimited`, automatically thawed after 60 seconds by default) and 401/403 permanent exhaustion (`markExhausted`). On the model side, `GeminiModel` / `OpenAiCompatModel` call back `onRateLimit(key, retryAfterMs)` on all three statuses 429/401/403 and retry once in place with the next key; `ProviderStore.buildModel` wires the callback to `KeyPoolManager.shared.markRateLimited`, so all three statuses get a cooldown without exception.

`markExhausted` has therefore become dead code (called only by tests). An invalid key revives after 60 seconds → is picked by rotation → 401 → cooldown again, in an endless loop. The callback has no HTTP status parameter, so the wiring cannot route by status.

kkkaqi's open PR #758 refactors the in-model "retry with another key" into `requestWithKeyRotation`, but the callback still has two parameters and still calls `markRateLimited` for everything; this gap has not been claimed. This change is implemented independently on top of main; if #758 is merged first, the status parameter just needs to be carried into its new helper during the rebase (the change points are the same, so the merge is mechanical).

## Goals / Non-Goals

**Goals:**
- A 401/403 key is marked `Exhausted` in the pool and no longer revives automatically; 429 behavior is unchanged.
- The callback carries the HTTP status code and is named truthfully (`onKeyRejected`).
- Unit tests in `:core` and `:app` cover: 429→cooldown, 401/403→exhausted, and with a single key a 401 still throws the error truthfully.

**Non-Goals:**
- Do not change the rotation/thaw/re-registration strategy (kkkaqi is working on it in #757).
- Do not change the structure of the in-model retry with another key (kkkaqi is working on it in #758).
- Do not add a speculative "quota used up also becomes permanent" classification for 429; Retry-After semantics stay as they are.

## Decisions

1. **Add `status: Int` to the callback and rename it `onKeyRejected`**: #747 is unreleased, so there is no compatibility burden; the old name `onRateLimit` is misleading for 401/403.
2. **Route at the `ProviderStore` wiring** (429 → `markRateLimited`, 401/403 → `markExhausted`); the model side only reports the status truthfully and applies no policy. This keeps the `:core` model classes decoupled from the pool policy, and the existing 401→exhausted case in `KeyPoolManagerTest` is exactly this contract.
3. **Keep the current revival path for `Exhausted`** (when the configuration is saved again and the key text is unchanged, the state is kept): this matches the direction of #757 ("re-registration keeps state"); when all keys are exhausted, `activeApiKey` falls back to the first key and reports the error as it actually is, the same behavior as a single bad key.

## Risks / Trade-offs

- **Text conflicts with #758**: the same set of functions; if it is merged first, a small rebase is needed. The changes are small and orthogonal in direction (it refactors the retry structure, this change only changes the callback signature and the wiring), so conflicts can be resolved mechanically.
- **An occasional 401 from some gateways** (a flaky auth backend) will mark a key permanently: this is consistent with the semantics documented by `KeyPoolManager` itself ("401 Unauthorized / Invalid Key → permanently Exhausted"), and the user can reset it by saving the key again or reopening settings; in exchange an invalid key no longer poisons rotation every minute, so the net benefit is positive.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
