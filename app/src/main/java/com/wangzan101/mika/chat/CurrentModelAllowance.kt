// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat

import com.wangzan101.mika.core.model.ModelGroup
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.settings.ModelChoice
import com.wangzan101.mika.settings.Provider
import com.wangzan101.mika.settings.ProviderConfig
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.RoleChoices
import com.wangzan101.mika.settings.effectiveRoles

/**
 * What the "Current model" section of the usage panel shows: the display name of the main model, and the providers related to it (balances are looked up per provider).
 */
data class CurrentModelAllowance(
    val modelLabel: String,
    val providers: List<Provider>,
)

/**
 * When the main model is a specific model, show its model identifier (same convention as the model rows in settings, see [com.wangzan101.mika.settings.ui.models.ModelsCopy.modelLine];
 * in configs built by `use()`, `ProviderConfig.name` is the provider name and cannot be used as the model name), and look up only its provider's balance;
 * when it is a model group, show the group name and show balances deduplicated by the providers of the enabled members. When no main model is chosen, or the referenced config or provider
 * is gone (Key deleted, config pruned), returns null and the panel does not show this section.
 */
fun currentModelAllowance(
    roles: RoleChoices, configs: List<ProviderConfig>, groups: List<ModelGroup>, providers: List<Provider>,
): CurrentModelAllowance? {
    val configId = roles.resolveConfig(ModelRole.Main)
    if (configId != null) {
        val config = configs.firstOrNull { it.id == configId } ?: return null
        val provider = providers.firstOrNull { it.id == config.providerId } ?: return null
        return CurrentModelAllowance(config.model, listOf(provider))
    }
    val groupId = roles.resolveGroup(ModelRole.Main) ?: return null
    val group = groups.firstOrNull { it.id == groupId } ?: return null
    val used = group.enabledMembers
        .mapNotNull { member -> configs.firstOrNull { it.id == member.configId } }
        .mapNotNull { config -> providers.firstOrNull { it.id == config.providerId } }
        .distinctBy { it.id }
    if (group.name.isBlank() && used.isEmpty()) return null
    return CurrentModelAllowance(group.name, used)
}

/**
 * This conversation's main model at this moment: [mainOverride] is the choice the conversation stores itself (the main model entry point above the composer); it goes through the same
 * resolution entry point as task start (`ProviderStore.effectiveRoles`): the model the panel shows must match what this conversation's next task
 * really uses; when the choice is no longer valid (config deleted, group unavailable), it falls back to the global main model.
 */
fun currentModelAllowance(store: ProviderStore, mainOverride: ModelChoice? = null): CurrentModelAllowance? =
    currentModelAllowance(store.effectiveRoles(mainOverride), store.configs.value, store.groups.value, store.providers.value)
