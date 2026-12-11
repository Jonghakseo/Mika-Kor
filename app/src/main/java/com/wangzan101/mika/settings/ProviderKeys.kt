// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import com.wangzan101.mika.core.model.KeyPoolManager
import kotlinx.coroutines.flow.StateFlow

// Provider store: adding and removing API keys, rotation and allowance connection
/** All configured keys of the provider (KeyPool). */
fun ProviderStore.providerKeys(providerId: String): List<String> {
    val raw = providerKey(providerId) ?: return emptyList()
    return KeyPoolManager.shared.parseKeys(raw)
}

/** Appends a new key to the provider's key pool. */
fun ProviderStore.addProviderKey(providerId: String, newKey: String) {
    synchronized(this) {
        val current = providerKeys(providerId)
        val added = KeyPoolManager.shared.parseKeys(newKey)
        val combined = (current + added).distinct()
        setKey(providerId, combined.joinToString(", "))
    }
}

/** Removes the given key from the provider's key pool. */
fun ProviderStore.removeProviderKey(providerId: String, keyToRemove: String) {
    synchronized(this) {
        val current = providerKeys(providerId)
        val remaining = current.filterNot { it == keyToRemove }
        setKey(providerId, remaining.joinToString(", "))
    }
}

/** The provider's currently active usable key (rotated automatically from the KeyPool first, avoiding rate-limited keys). */
fun ProviderStore.activeApiKey(providerId: String): String? {
    val raw = providerKey(providerId) ?: return null
    KeyPoolManager.shared.register(providerId, raw)
    return KeyPoolManager.shared.getActiveKey(providerId) ?: providerKeys(providerId).firstOrNull()
}

/**
 * Fetches a key fresh for each request and lets the pool rotate: if the pool has a usable key, that one is given; when all are in cooldown/exhausted, it falls back to the first and reports the error truthfully.
 * When the upstream rejects this key (see [com.wangzan101.mika.core.model.keyRejectionOf]), it is booked by status (429 cooldown, 401/403 exhausted). null when no key is stored.
 * Chat models and capabilities that don't go through chat (images, read aloud, video, decisions, search grounding) all get keys here, to avoid sending a comma/newline-joined string as one key.
 */
fun ProviderStore.keyRotation(providerId: String): ProviderKeyRotation? {
    if (providerKey(providerId) == null) return null
    return ProviderKeyRotation(
        nextKey = { activeApiKey(providerId) },
        onKeyRejected = { key, retryAfterMs, status -> KeyPoolManager.shared.markRejected(providerId, key, status, retryAfterMs) },
    )
}

/** The two things one request uses for key-pool rotation: fetching the next key fresh, and booking when that key is rejected. */
class ProviderKeyRotation(
    val nextKey: () -> String?,
    val onKeyRejected: (key: String, retryAfterMs: Long?, status: Int) -> Unit,
)

/** Key of the provider this model config belongs to. Dynamically returns a healthy active key from the KeyPool first. */
fun ProviderStore.apiKey(configId: String): String? =
    _configs.value.firstOrNull { it.id == configId }?.let { activeApiKey(it.providerId) }

/** The provider's raw key. If it can't be decrypted (for example the keystore was cleared by the system), treated as no key. */
fun ProviderStore.providerKey(providerId: String): String? {
    val enc = synchronized(this) { keys[providerId] } ?: return null
    return runCatching { String(cipher.decrypt(decode(enc))) }.getOrNull()
}

/** Gets a key only for a provider config that still matches this allowance query; when several are stored, only one from the pool is taken, never the whole string sent as one key. */
internal fun ProviderStore.allowanceKey(provider: Provider, revision: Long): String? = synchronized(this) {
    if (matchesAllowanceConnection(provider, revision)) providerKeys(provider.id).firstOrNull() else null }

internal fun ProviderStore.matchesAllowanceConnection(provider: Provider, revision: Long): Boolean {
    val current = provider(provider.id) ?: return false
    return current.baseUrl == provider.baseUrl && current.kind == provider.kind && current.signIn == provider.signIn &&
        (_providerKeyRevisions.value[provider.id] ?: 0L) == revision
}

/** Whether this provider has a stored key (local services may leave it empty). */
fun ProviderStore.hasKey(providerId: String): Boolean = synchronized(this) { providerId in keys }

/**
 * Keys in each provider's pool that the upstream rejected (401/403) and that no longer take part in the rotation in this run (provider id -> rejected keys);
 * gone once this provider's keys are saved again or enabled again. See [KeyPoolManager.rejected].
 */
val ProviderStore.rejectedProviderKeys: StateFlow<Map<String, Set<String>>> get() = KeyPoolManager.shared.rejected

/** Put this provider's rejected keys back into the rotation. */
fun ProviderStore.reactivateProviderKeys(providerId: String) = KeyPoolManager.shared.reactivate(providerId)

internal fun ProviderStore.setKey(providerId: String, apiKey: String) {
    keys = if (apiKey.isEmpty()) keys - providerId else keys + (providerId to encode(cipher.encrypt(apiKey.toByteArray())))
    writeAtomically(keyFile, keysJson())
    val revisions = _providerKeyRevisions.value
    _providerKeyRevisions.value = revisions + (providerId to ((revisions[providerId] ?: 0L) + 1))
    KeyPoolManager.shared.register(providerId, apiKey)
}

/** Replaces a provider's key (all its models use this one). */
fun ProviderStore.updateProviderKey(providerId: String, apiKey: String) {
    synchronized(this) {
        if (provider(providerId) != null) setKey(providerId, apiKey)
    }
}
