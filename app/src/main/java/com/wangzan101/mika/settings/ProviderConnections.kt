// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import com.wangzan101.mika.core.model.ListedModel
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// Provider store: connecting, remembering models, verification state and removing providers
/**
 * Adds a model config or replaces the one with the same id (a new one must also be passed to [choose], otherwise nothing uses it and it is deleted at the next load).
 * The config is attached to the provider that [ProviderConfig.providerId] points to (API type, address and name follow the provider);
 * if none is given or it does not exist, the matching provider is found by API type, address and name, and a new one is created if none is found.
 * [apiKey] is that provider's key: null means unchanged, an empty string means clear.
 */
fun ProviderStore.save(cfg: ProviderConfig, apiKey: String?) {
    synchronized(this) {
        val p = provider(cfg.providerId) ?: findOrAddProvider(ProviderConnection.displayName(cfg), cfg.kind, cfg.baseUrl)
        val attached = cfg.copy(providerId = p.id, kind = p.kind, baseUrl = p.baseUrl, name = p.name)
        val list = _configs.value
        val i = list.indexOfFirst { it.id == cfg.id }
        if (attached.id in _roles.value.referenced && !attached.canUseForChat()) {
            require(list.getOrNull(i)?.let { it.providerId == p.id && it.model == attached.model } == true)
        }
        _configs.value = if (i >= 0) list.toMutableList().also { it[i] = attached } else list + attached
        if (apiKey != null) setKey(p.id, apiKey)
        writeConfig()
    }
}

/**
 * "Test and save" connected to a provider: stores it (name, API type, address, key) and the listed models.
 * If a provider with the same API type, address and name already exists, that one is updated (new key, new list) instead of adding a duplicate.
 * When [apiKey] is null the stored key is unchanged. [verified] holds the model names that replied to this trial call, recorded in [Provider.verifiedModels];
 * [typed] holds those the user typed in by hand, recorded in [Provider.typedModels].
 * [signIn] is where the key came from (see [Provider.signIn]): null for a key the user entered, the vendor's marker for an authorized one.
 * The two origins are separate providers (not merged even with the same address and name): authorization never replaces a key the user entered, and signing out only deletes the authorized key.
 * [untested] is true when the user skipped the test and saved directly (see [Provider.savedUntested]): no models listed and no trial call.
 * If this provider already exists and has listed models or been verified, this parameter does not mark it untested again.
 */
fun ProviderStore.connect(
    name: String, kind: ProviderConfig.Kind, baseUrl: String, apiKey: String?, models: List<ListedModel>,
    sessionHeader: String? = ProviderPresets.forBaseUrl(baseUrl)?.sessionHeader,
    verified: Set<String> = emptySet(),
    signIn: String? = null,
    typed: Set<String> = emptySet(),
    untested: Boolean = false,
    nickname: String? = null,
): Provider {
    return synchronized(this) {
        val found = findOrAddProvider(name, kind, baseUrl, signIn)
        // Skipping the test leaves no list to store: keep what this provider listed before, do not overwrite the existing list with an empty one
        val listed = if (untested && models.isEmpty()) found.models ?: models else models
        val p = found.copy(
            models = listed, sessionHeader = sessionHeader,
            verifiedModels = found.verifiedModels + verified, typedModels = found.typedModels + typed,
            // Only untested this time, with no verified models and no list ever, counts as "untested"; everything else counts as tested
            savedUntested = untested && verified.isEmpty() && found.verifiedModels.isEmpty() && listed.isEmpty(),
            // If no note was entered this time, keep the old one; the note plays no part in finding the same provider (see [Provider.nickname])
            nickname = Provider.cleanNickname(nickname) ?: found.nickname,
        )
        _providers.value = _providers.value.map { if (it.id == p.id) p else it }
        repairUnavailableReasoningEfforts()
        if (apiKey != null) setKey(p.id, apiKey)
        writeConfig()
        return p
    }
}

/** Changes this provider's note (see [Provider.nickname]); empty removes the note. Like other changes, done under the lock and written to the same config file. */
fun ProviderStore.setProviderNickname(providerId: String, nickname: String?) {
    synchronized(this) {
        val p = provider(providerId) ?: return
        val clean = Provider.cleanNickname(nickname)
        if (p.nickname == clean) return
        _providers.value = _providers.value.map {
            if (it.id == providerId) it.copy(nickname = clean) else it
        }
        writeConfig()
    }
}

/**
 * Whether this provider's API address can be edited in place: providers signed in with account authorization (ChatGPT, xAI, OAuth sign-ins such as OpenRouter) have their address managed by the sign-in flow and can't be edited.
 * [updateProviderBaseUrl] and whether the address row on the details page is tappable both look only here.
 */
val Provider.canEditBaseUrl: Boolean
    get() = kind != ProviderConfig.Kind.ChatGpt && kind != ProviderConfig.Kind.Xai && signIn == null

/**
 * Edits the API address of a saved provider in place; keeps the provider id, key pool, model choices, fallback chain, model groups and per-model settings,
 * clears the per-model endpoints bound on old cached model entries, and recomputes the preset session header from the new address.
 * For providers whose address can't be edited, see [canEditBaseUrl].
 */
fun ProviderStore.updateProviderBaseUrl(providerId: String, rawBaseUrl: String): BaseUrlUpdate {
    val clean = Provider.cleanBaseUrl(rawBaseUrl) ?: return BaseUrlUpdate.Invalid
    return synchronized(this) {
        val current = provider(providerId) ?: return BaseUrlUpdate.Unsupported
        if (!current.canEditBaseUrl) return BaseUrlUpdate.Unsupported
        if (ProviderConnection.normalizeUrl(current.baseUrl) == clean) {
            return BaseUrlUpdate.Unchanged
        }
        val oldHost = current.baseUrl.trim().toHttpUrlOrNull()?.host
        val newHost = clean.toHttpUrlOrNull()?.host
        val updatedName = if (oldHost != null && newHost != null && current.name == oldHost) newHost else current.name
        val nextKey = ProviderConnection.keyOf(current.kind, clean, updatedName)
        if (_providers.value.any { it.id != providerId && it.key == nextKey && it.signIn == current.signIn }) {
            return BaseUrlUpdate.Duplicate
        }
        val updatedModels = current.models?.map { if (it.endpoint != null) it.copy(endpoint = null) else it }
        val updatedSessionHeader = ProviderPresets.forBaseUrl(clean)?.sessionHeader
        val updatedProvider = current.copy(
            baseUrl = clean,
            name = updatedName,
            models = updatedModels,
            sessionHeader = updatedSessionHeader,
        )
        val updatedProviders = _providers.value.map { if (it.id == providerId) updatedProvider else it }
        val updatedConfigs = _configs.value.map { c ->
            if (c.providerId == providerId) c.copy(baseUrl = clean, name = updatedName) else c
        }
        try {
            writeAtomically(configFile, configJson(providers = updatedProviders, configs = updatedConfigs))
        } catch (_: Exception) {
            return BaseUrlUpdate.SaveFailed
        }
        _providers.value = updatedProviders
        _configs.value = updatedConfigs
        health.clearProvider(providerId)
        BaseUrlUpdate.Updated
    }
}

/** Records the models the provider listed most recently. Once listed, "untested" no longer holds (a provider saved with the test skipped has the mark cleared here). */
fun ProviderStore.rememberModels(providerId: String, models: List<ListedModel>) {
    synchronized(this) {
        if (provider(providerId) == null) return
        _providers.value = _providers.value.map {
            if (it.id == providerId) it.copy(models = models, savedUntested = false) else it
        }
        repairUnavailableReasoningEfforts()
        writeConfig()
    }
}

/**
 * Records that [model] replied to a trial call at this provider (see [Provider.verifiedModels]).
 * Passing the trial means "untested" no longer holds, so a provider saved with the test skipped has the mark cleared here; this applies even when the model is already
 * in [Provider.verifiedModels], so it can't just return early.
 */
fun ProviderStore.markVerified(providerId: String, model: String) {
    synchronized(this) {
        val p = provider(providerId) ?: return
        if (model in p.verifiedModels && !p.savedUntested) return
        _providers.value = _providers.value.map {
            if (it.id == providerId) it.copy(verifiedModels = it.verifiedModels + model, savedUntested = false) else it
        }
        writeConfig()
    }
}

/** Records a [model] the user typed in by hand at this provider (see [Provider.typedModels]). */
fun ProviderStore.markTyped(providerId: String, model: String) {
    synchronized(this) {
        val p = provider(providerId) ?: return
        if (model in p.typedModels) return
        _providers.value = _providers.value.map { if (it.id == providerId) it.copy(typedModels = it.typedModels + model) else it }
        writeConfig()
    }
}

/**
 * Deletes a provider: its model configs and key go with it. Roles using it go back to the default (main model becomes unselected, vision unused, light uses the main model);
 * the UI already says which roles need choosing again before deleting. When ChatGPT is deleted, the registered client_id is forgotten too (the local identifier stays):
 * the next sign-in registers again and can use a different account.
 */
fun ProviderStore.removeProvider(providerId: String) {
    synchronized(this) {
        if (provider(providerId)?.kind == ProviderConfig.Kind.ChatGpt) {
            writeAtomically(chatGptHostFile, buildJsonObject { put("hostId", chatGptRegistration().first) }.toString())
        }
        _providers.value = _providers.value.filterNot { it.id == providerId }
        val gone = _configs.value.filter { it.providerId == providerId }.map { it.id }.toSet()
        _configs.value = _configs.value.filterNot { it.providerId == providerId }
        // Groups lose these members; groups left with no members are deleted and roles using them go back to the default
        _groups.value = _groups.value
            .map { g -> g.copy(members = g.members.filterNot { it.configId in gone }) }
            .filter { it.members.isNotEmpty() }
        repairGroupRoles()
        _roles.value = _roles.value.keepOnly(_configs.value.map { it.id }.toSet(), usableGroupIds())
        prune()
        if (providerId in keys) setKey(providerId, "")
        _providerKeyRevisions.value -= providerId
        writeConfig()
    }
}

internal fun ProviderStore.findOrAddProvider(name: String, kind: ProviderConfig.Kind, baseUrl: String, signIn: String? = null): Provider {
    val key = ProviderConnection.keyOf(kind, baseUrl, name)
    _providers.value.firstOrNull { it.key == key && it.signIn == signIn }?.let { return it }
    val p = Provider(newId(), name.trim(), kind, baseUrl.trim(), signIn = signIn)
    _providers.value = _providers.value + p
    return p
}
