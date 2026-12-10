// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

import kotlinx.coroutines.CancellationException

/**
 * The upstream rejected this key: the HTTP status (429 rate limit; 401/403 invalid or banned) and the cooldown it suggests.
 * With [record] false, only this request switches to the next untried key, without bookkeeping in the pool (no cooldown, no exhausted mark): this key may still work for other models.
 */
data class KeyRejection(val status: Int, val retryAfterMs: Long?, val record: Boolean = true)

/**
 * Rotates through the key pool for one logical request: when [rejectionOf] judges the result of [send] as "this key was rejected", ones to be recorded ([KeyRejection.record]) first go to [rejected]
 * (the wiring records a 429 cooldown or 401/403 exhaustion by status code), then it asks [nextKey] for the next key and resends; each key is tried at most once,
 * and when the pool has no other usable key the last result is returned as is. Budget, cancellation and network errors are not handled here.
 */
suspend fun <T> withKeyRotation(
    nextKey: () -> String?,
    rejected: ((key: String, retryAfterMs: Long?, status: Int) -> Unit)?,
    rejectionOf: (T) -> KeyRejection?,
    send: suspend (String?) -> T,
): T {
    var key = nextKey()
    val attempted = mutableSetOf(key)
    while (true) {
        val result = send(key)
        val rejection = rejectionOf(result) ?: return result
        if (key == null || rejected == null) return result
        if (rejection.record) rejected(key, rejection.retryAfterMs, rejection.status)
        val next = nextKey()
        if (next.isNullOrBlank() || !attempted.add(next)) return result
        key = next
    }
}

/**
 * The path for chat adapters: first maps HTTP errors into [ModelError] in the adapter's own terms ([mapError]), then lets [keyRejectionOf] judge whether this key was rejected.
 * If rejected and not a cooldown (429), the record carries the upstream status code as is.
 */
internal suspend fun requestWithKeyRotation(
    nextKey: () -> String?,
    rejected: ((String, Long?, Int) -> Unit)?,
    mapError: (status: Int, retryAfter: String?, body: String) -> ModelError,
    send: suspend (String?) -> RawResponse,
): RawResponse = withKeyRotation(nextKey, rejected, { response ->
    if (response.status in 200..299) null
    else keyRejectionOf(mapError(response.status, response.retryAfter, response.body))
        ?.let { if (it.status == 429) it else it.copy(status = response.status) }
}, send)

/**
 * The single judgment of "this key was rejected, switch to the next one"; every rotation entry point (chat adapters, image/read-aloud/video/decision/transcription, search grounding) goes through here.
 * Looks for [ModelError] along the cause chain: the speech layer wraps it once more before throwing.
 * - Auth failure [ModelError.Auth] (including Gemini's 400 + API_KEY_INVALID for an invalid key) -> 401, marked exhausted in the pool;
 * - Rate limit [ModelError.RateLimited], quota/balance used up [ModelError.QuotaExceeded], zero quota for this account on the model
 *   (429 [ModelError.ModelNotAvailable]) -> 429, cooled down in the pool: rate limits and quotas are per account, so switching keys may help, and it may also recover after a while;
 * - This account hasn't enabled or has no permission for this model (403 [ModelError.ModelNotAvailable]) -> this request switches to the next untried key (possibly another account),
 *   with no bookkeeping in the pool: this key still works for other models;
 * - 401/403/429 that a provider's mapping doesn't recognize and keeps with the status as is ([ModelError.Server]) are recorded by status.
 * A model that doesn't exist (404), wrong request parameters (400), network and server failures are not this key's problem, so no switch.
 */
fun keyRejectionOf(error: Throwable): KeyRejection? = generateSequence(error) { it.cause }
    .take(MAX_CAUSE_DEPTH)
    .firstNotNullOfOrNull { cause ->
        when (cause) {
            is ModelError.Auth -> KeyRejection(401, null)
            is ModelError.RateLimited -> KeyRejection(429, cause.retryAfterMs)
            is ModelError.QuotaExceeded -> KeyRejection(429, null)
            is ModelError.ModelNotAvailable -> when (cause.status) {
                429 -> KeyRejection(429, null)
                403 -> KeyRejection(403, null, record = false)
                else -> null
            }
            is ModelError.Server -> cause.status.takeIf { it in REJECTED_KEY_STATUSES }?.let { KeyRejection(it, null) }
            else -> null
        }
    }

private val REJECTED_KEY_STATUSES = setOf(401, 403, 429)
private const val MAX_CAUSE_DEPTH = 8

/**
 * Key pool rotation for calls that don't go through [RawResponse] and throw failures directly (image, read aloud, decision, video and so on):
 * when [keyRejectionOf] judges an exception thrown by [send] as "this key was rejected", it first goes to [rejected] for bookkeeping, then asks [nextKey] for the next key and resends;
 * each key is tried at most once, and when the pool has no other usable key the last exception is rethrown as is. Other exceptions (budget, cancellation, network, parameters) are thrown as usual.
 * With [mayRetry] false (for example streaming read-aloud has already delivered audio) keys are not switched for a resend, and the exception is thrown as is.
 */
suspend fun <T> withKeyRotationOnFailure(
    nextKey: () -> String?,
    rejected: ((key: String, retryAfterMs: Long?, status: Int) -> Unit)?,
    mayRetry: () -> Boolean = { true },
    send: suspend (String?) -> T,
): T {
    var key = nextKey()
    val attempted = mutableSetOf(key)
    while (true) {
        val failure = try {
            return send(key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            e
        }
        val rejection = keyRejectionOf(failure)
        if (rejection == null || key == null || rejected == null || !mayRetry()) throw failure
        if (rejection.record) rejected(key, rejection.retryAfterMs, rejection.status)
        val next = nextKey()
        if (next.isNullOrBlank() || !attempted.add(next)) throw failure
        key = next
    }
}
