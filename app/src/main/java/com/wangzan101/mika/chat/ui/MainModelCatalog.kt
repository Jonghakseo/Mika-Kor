// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui

import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.settings.ModelChoice
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.ReasoningOptions
import com.wangzan101.mika.settings.configFor
import com.wangzan101.mika.settings.effectiveRoles
import com.wangzan101.mika.settings.listedOf
import com.wangzan101.mika.settings.groupUsable
import com.wangzan101.mika.settings.usableMainChoice
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/** One item in the chat screen's model panel; [choice] may only be a concrete configuration or a model group. */
data class MainModelOption(
    val choice: ModelChoice,
    val title: String,
    val subtitle: String? = null,
    val group: Boolean = false,
    val memberCount: Int = 0,
)

/** Display state of the chip; an invalid [override] is kept for restore/audit, [label] shows the actual fallback. */
data class MainModelUi(
    val available: Boolean = false,
    val override: ModelChoice? = null,
    val label: String? = null,
    val group: Boolean = false,
    val fallback: Boolean = false,
    val globalLabel: String? = null,
    val options: List<MainModelOption> = emptyList(),
    /** The thinking level this conversation picked itself; null follows the global [globalEffort] (when that is also null, none is specified). */
    val effort: String? = null,
    val globalEffort: String? = null,
    /** Levels the current main model offers; empty means this model has no thinking levels, and the "+" panel does not show this row. */
    val efforts: List<String> = emptyList(),
)

interface MainModelCatalog {
    val changes: Flow<Unit>
    fun options(): List<MainModelOption>
    fun usable(choice: ModelChoice?): ModelChoice?
    fun label(choice: ModelChoice): String?
    fun globalLabel(): String?
    fun isGroup(choice: ModelChoice): Boolean
    /** Thinking levels available when the conversation uses [choice] (null for the global main model), the same as the main model item on the settings screen offers. */
    fun reasoningLevels(choice: ModelChoice?): List<String> = emptyList()
    /** Thinking level of the main model in global settings; null when not specified. */
    fun globalReasoningEffort(): String? = null
}

/** Read-only catalog over the global ProviderStore; any change to a configuration, group or role makes the current conversation recompute. */
class ProviderMainModelCatalog(private val store: ProviderStore) : MainModelCatalog {
    override val changes: Flow<Unit> =
        combine(store.providers, store.configs, store.groups, store.roles) { _, _, _, _ -> }

    override fun options(): List<MainModelOption> {
        val providerOrder = store.providers.value.withIndex().associate { (i, p) -> p.id to i }
        val groups = store.groups.value
            .filter { store.groupUsable(it, ModelRole.Main) }
            .sortedBy { it.name }
            .map { MainModelOption(ModelChoice.Group(it.id), it.name, group = true, memberCount = it.enabledMembers.size) }
        val models = store.configs.value
            .filter { cfg -> store.usableMainChoice(ModelChoice.Model(cfg.id)) != null }
            .sortedWith(compareBy(
                { providerOrder[it.providerId] ?: Int.MAX_VALUE },
                { if (it.capabilities.toolCalls) 0 else 1 },
                { it.model },
            ))
            .map { cfg -> MainModelOption(ModelChoice.Model(cfg.id), cfg.model, store.provider(cfg.providerId)?.name) }
        return groups + models
    }

    override fun usable(choice: ModelChoice?): ModelChoice? = store.usableMainChoice(choice)

    override fun label(choice: ModelChoice): String? = when (choice) {
        is ModelChoice.Model -> store.configs.value.firstOrNull { it.id == choice.configId }?.model
        is ModelChoice.Group -> store.groups.value.firstOrNull { it.id == choice.groupId }?.name
    }

    override fun globalLabel(): String? {
        val roles = store.roles.value
        roles.resolveGroup(ModelRole.Main)?.let { id ->
            store.groups.value.firstOrNull { it.id == id }?.name?.let { return it }
        }
        return roles.resolveConfig(ModelRole.Main)?.let { id -> store.configs.value.firstOrNull { it.id == id }?.model }
    }

    override fun isGroup(choice: ModelChoice): Boolean = choice is ModelChoice.Group

    override fun reasoningLevels(choice: ModelChoice?): List<String> {
        val cfg = store.configFor(ModelRole.Main, store.effectiveRoles(choice)) ?: return emptyList()
        return ReasoningOptions.of(cfg, store.listedOf(cfg))?.levels.orEmpty()
    }

    override fun globalReasoningEffort(): String? = store.roles.value.reasoningEffort(ModelRole.Main)
}
