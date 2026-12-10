// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.core.agent.RetryingChatModel
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.model.ModelSession
import com.wangzan101.mika.settings.ModelChoice
import com.wangzan101.mika.settings.Provider
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.effectiveRoles
import com.wangzan101.mika.settings.lightFallbackChain
import com.wangzan101.mika.settings.mainFallbackChain
import com.wangzan101.mika.settings.mainProviderId
import com.wangzan101.mika.settings.primaryModelFor
import com.wangzan101.mika.settings.untestedMainProvider
import com.wangzan101.mika.settings.usableMainChoice
import com.wangzan101.mika.settings.visionFallbackChain

/** The immutable model routing of one task; once the task has started, later changes to settings or conversation overrides do not change this instance. */
data class TaskModelSnapshot(
    val main: ChatModel?,
    val light: ChatModel?,
    val vision: ChatModel?,
    val mainFallbacks: List<ChatModel> = emptyList(),
    val mainProviderIds: List<String?> = emptyList(),
    val lightFallbacks: List<ChatModel> = emptyList(),
    val visionFallbacks: List<ChatModel> = emptyList(),
    val retestProvider: Provider? = null,
    val routeLightSeparately: Boolean = true,
    val conversationChoice: ModelChoice? = null,
) {
    /**
     * The models for one-off calls outside the task's main loop (titling, the wrap-up note, outcome judgment, memory extraction ...): they carry this role's fallback chain and retries,
     * the same setup as [com.wangzan101.mika.settings.modelFor]. The main loop manages its own fallback and uses [main] / [light] themselves.
     */
    val oneShotMain: ChatModel? get() = main?.let { RetryingChatModel(listOf(it) + mainFallbacks) }
    val oneShotLight: ChatModel? get() = light?.let { RetryingChatModel(listOf(it) + lightFallbacks) }

    companion object {
        /** Resolve the full routing once under the same ProviderStore lock, so a settings write cannot produce a half-new, half-old snapshot. */
        fun capture(
            store: ProviderStore,
            session: ModelSession,
            mainOverride: ModelChoice? = null,
            mainEffort: String? = null,
        ): TaskModelSnapshot =
            synchronized(store) {
                val choices = store.effectiveRoles(mainOverride, mainEffort)
                val (mainFallbacks, fallbackProviders) = store.mainFallbackChain(session, mainOverride, mainEffort)
                TaskModelSnapshot(
                    main = store.primaryModelFor(ModelRole.Main, session, mainOverride, mainEffort),
                    light = store.primaryModelFor(ModelRole.Light, session, mainOverride, mainEffort),
                    vision = store.primaryModelFor(ModelRole.Vision, session, mainOverride, mainEffort),
                    mainFallbacks = mainFallbacks.toList(),
                    mainProviderIds = (listOf(store.mainProviderId(mainOverride)) + fallbackProviders).toList(),
                    lightFallbacks = store.lightFallbackChain(session, mainOverride, mainEffort).toList(),
                    visionFallbacks = store.visionFallbackChain(session, mainOverride, mainEffort).toList(),
                    retestProvider = store.untestedMainProvider(mainOverride),
                    routeLightSeparately = !choices.sameModel(ModelRole.Main, ModelRole.Light),
                    conversationChoice = store.usableMainChoice(mainOverride),
                )
            }
    }
}
