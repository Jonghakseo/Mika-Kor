// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import android.content.Context
import com.wangzan101.mika.core.model.decision.DecisionModel
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.model.ModelSession
import com.wangzan101.mika.settings.DecisionSettings
import com.wangzan101.mika.settings.ModelChoice
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.lightFallbackChain
import com.wangzan101.mika.settings.modelFor
import com.wangzan101.mika.settings.visionFallbackChain
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine

/**
 * What a task gets from the app: where models come from, evaluation hooks, whether the displayed task has a screen frame at this moment. One per process, provided by the app;
 * tests replace the model sources and hooks in it.
 */
class TaskEnvironment {
    /** Virtual display ID of the displayed task; -1 when there is no task, or no display has been built yet (built only when system commands or event tools are used, or an app is first opened). */
    val agentDisplayId = MutableStateFlow(-1)
    /** The displayed task has already opened an app on the virtual display (a display that has merely been created does not count: when only system commands run, the display is empty). */
    val agentAppShown = MutableStateFlow(false)
    /** The displayed task is using the built-in browser (the picture-in-picture has to show the web frame). */
    val webScreenOpen = MutableStateFlow(false)
    /** The picture-in-picture has a frame to show: an app was opened on the virtual display, or the built-in browser is in use. A task that only built an empty display does not count. */
    val previewOpen: Flow<Boolean> = combine(agentAppShown, webScreenOpen) { app, web -> app || web }

    // The ModelSession of the three factories is the conversation this call belongs to (ModelSession.of(conversation id)): models built in the same conversation all get the same one,
    // and providers that need a session ID route and reuse caches by it

    /** The main model comes from the model config in settings; tests can swap in a scripted model. */
    @Volatile var modelFactory: (Context, ModelSession) -> ChatModel? = defaultModelFactory
    /** Light model (listing success criteria, etc.); when empty the main model does the job too. Tests replace it along with the main model, so as not to call the real model in settings. */
    @Volatile var lightModelFactory: (Context, ModelSession) -> ChatModel? = defaultLightModelFactory
    /** Vision model (looks at screenshots during checks); empty when settings have no model that can see images. */
    @Volatile var visionModelFactory: (Context, ModelSession) -> ChatModel? = defaultVisionModelFactory
    /** Vision model fallback chain */
    @Volatile var visionFallbackFactory: (Context, ModelSession) -> List<ChatModel> = defaultVisionFallbackFactory
    /** Light model fallback chain */
    @Volatile var lightFallbackFactory: (Context, ModelSession) -> List<ChatModel> = defaultLightFallbackFactory
    /** A separate decision interface that does not take up the main/vision/light roles. Tests can inject it; replacing the main model does not implicitly call the real decision service. */
    @Volatile var decisionModelFactory: (Context) -> DecisionModel? = defaultDecisionModelFactory

    fun decisionModel(context: Context): DecisionModel? =
        if (modelFactory !== defaultModelFactory && decisionModelFactory === defaultDecisionModelFactory) null
        else decisionModelFactory(context)

    /**
     * The one model snapshot at task start. The default source resolves per-conversation overrides; tests/evaluations that replace the main model don't touch the real ProviderStore at all
     * and only use the other factories injected explicitly, so the default factories don't quietly call back into the providers in settings.
     */
    fun modelSnapshot(
        context: Context,
        session: ModelSession,
        mainOverride: ModelChoice? = null,
        mainEffort: String? = null,
    ): TaskModelSnapshot {
        if (modelFactory !== defaultModelFactory) {
            return TaskModelSnapshot(
                main = modelFactory(context, session),
                light = if (lightModelFactory !== defaultLightModelFactory) lightModelFactory(context, session) else null,
                vision = if (visionModelFactory !== defaultVisionModelFactory) visionModelFactory(context, session) else null,
                lightFallbacks = if (lightFallbackFactory !== defaultLightFallbackFactory) lightFallbackFactory(context, session).toList() else emptyList(),
                visionFallbacks = if (visionFallbackFactory !== defaultVisionFallbackFactory) visionFallbackFactory(context, session).toList() else emptyList(),
                routeLightSeparately = true,
                conversationChoice = mainOverride,
            )
        }
        val captured = TaskModelSnapshot.capture(ProviderStore.get(context), session, mainOverride, mainEffort)
        return captured.copy(
            light = if (lightModelFactory !== defaultLightModelFactory) lightModelFactory(context, session) else captured.light,
            vision = if (visionModelFactory !== defaultVisionModelFactory) visionModelFactory(context, session) else captured.vision,
            lightFallbacks = if (lightFallbackFactory !== defaultLightFallbackFactory) lightFallbackFactory(context, session).toList() else captured.lightFallbacks,
            visionFallbacks = if (visionFallbackFactory !== defaultVisionFallbackFactory) visionFallbackFactory(context, session).toList() else captured.visionFallbacks,
        )
    }

    /** Hooks used by the evaluation runner; all default values in the product. */
    val evalHooks = EvalHooks()

    /** The Application that provides the single instance in the process. */
    interface Owner {
        val tasks: TaskEnvironment
    }

    companion object {
        val defaultModelFactory: (Context, ModelSession) -> ChatModel? = { c, s -> ProviderStore.get(c).modelFor(ModelRole.Main, s) }
        val defaultLightModelFactory: (Context, ModelSession) -> ChatModel? = { c, s -> ProviderStore.get(c).modelFor(ModelRole.Light, s) }
        val defaultVisionModelFactory: (Context, ModelSession) -> ChatModel? = { c, s -> ProviderStore.get(c).modelFor(ModelRole.Vision, s) }
        val defaultVisionFallbackFactory: (Context, ModelSession) -> List<ChatModel> = { c, s -> ProviderStore.get(c).visionFallbackChain(s) }
        val defaultLightFallbackFactory: (Context, ModelSession) -> List<ChatModel> = { c, s -> ProviderStore.get(c).lightFallbackChain(s) }
        val defaultDecisionModelFactory: (Context) -> DecisionModel? = { c -> DecisionSettings.get(c).createModel() }

        fun of(context: Context): TaskEnvironment = (context.applicationContext as Owner).tasks
    }
}
