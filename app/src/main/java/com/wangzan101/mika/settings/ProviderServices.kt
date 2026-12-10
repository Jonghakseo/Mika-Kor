// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import com.wangzan101.mika.core.model.ApiKeyText
import com.wangzan101.mika.core.model.KeyPoolManager
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.GeminiTtsModel
import com.wangzan101.mika.core.model.OpenAiSpeechModel
import com.wangzan101.mika.core.model.TtsCapabilities
import com.wangzan101.mika.core.model.TtsModel
import com.wangzan101.mika.core.model.GeminiImageModel
import com.wangzan101.mika.core.model.ImageCapabilities
import com.wangzan101.mika.core.model.ImageModel
import com.wangzan101.mika.core.model.OpenAiImagesModel
import com.wangzan101.mika.core.model.VideoEndpoint
import com.wangzan101.mika.core.model.VideoModel
import com.wangzan101.mika.core.model.ListFailure
import com.wangzan101.mika.core.model.ListedModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelCatalog
import com.wangzan101.mika.core.model.ModelEndpoint
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.ModelListResult
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.model.ModelSession
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.search.GoogleGroundingSearch
import com.wangzan101.mika.core.search.WebSearch
import com.wangzan101.mika.core.model.usage.ProactiveBudget
import com.wangzan101.mika.core.proactive.ProactiveCall
import com.wangzan101.mika.core.proactive.TargetedModel
import com.wangzan101.mika.core.proactive.TriageTarget
import com.wangzan101.mika.core.model.usage.Tariffs
import com.wangzan101.mika.core.model.usage.UsagePurpose
import com.wangzan101.mika.core.model.usage.UsageSource
import com.wangzan101.mika.core.model.usage.metered
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.TimeUnit
import com.wangzan101.mika.settings.ProviderStore.GroundingTarget
import com.wangzan101.mika.settings.ProviderStore.Companion.http
import com.wangzan101.mika.settings.ProviderStore.Companion.modelHttp
import com.wangzan101.mika.settings.ProviderStore.Companion.PROBE_ID
import com.wangzan101.mika.settings.ProviderStore.Companion.PROBE_SYSTEM
import com.wangzan101.mika.settings.ProviderStore.Companion.PROBE_TEXT
import com.wangzan101.mika.settings.ProviderStore.Companion.PROBE_TOOL
import com.wangzan101.mika.settings.ProviderStore.Companion.PROBE_MAX_TOKENS
import com.wangzan101.mika.settings.ProviderStore.Companion.adapterFor
import com.wangzan101.mika.settings.ProviderStore.Companion.get

// Provider store: Proactive metering, search grounding, speech and image models, probing and listing models
/**
 * Model used by Proactive: the light model, or the main model if there is none; usage is recorded under [UsagePurpose.Proactive].
 * Before each request only Proactive's own daily budget is checked (see [ProactiveBudget]); the provider's daily budget is neither checked nor consumed.
 */
fun ProviderStore.proactiveModel(session: ModelSession = ModelSession.fresh(), call: ProactiveCall = ProactiveCall.Triage): ChatModel? =
    proactiveTargeted(call, session)?.model

/** Provider and model [proactiveModel] would actually use (likewise light first, then main); builds no model and reads no key. The UI asks the user to approve based on it. */
fun ProviderStore.proactiveTarget(): TriageTarget? = proactiveConfig()?.let { (_, cfg) -> targetOf(cfg) }

/**
 * Proactive's model (same as [proactiveModel]), together with the provider and model of the config used to build it: both come from the same config read.
 * Approval is checked against this target before sending, so even if the model changes in between, notification text is never sent to one that was not approved.
 * [call] is which kind of request this is: the reply limit follows it (see [ProactiveModelSetup]). No default: if it is left out, the kinds with long replies would silently get the short limit.
 */
fun ProviderStore.proactiveTargeted(call: ProactiveCall, session: ModelSession = ModelSession.fresh()): TargetedModel? =
    proactiveConfig()?.let { (role, cfg) ->
        TargetedModel(targetOf(cfg), meteredWith(cfg, role, session, UsagePurpose.Proactive, ::checkProactiveBudget, call, ::checkProactiveRetry))
    }

/** The config Proactive uses and its role: the light model, or the main model if there is none. Reads the config only once. */
internal fun ProviderStore.proactiveConfig(): Pair<ModelRole, ProviderConfig>? =
    configFor(ModelRole.Light)?.let { ModelRole.Light to it } ?: configFor(ModelRole.Main)?.let { ModelRole.Main to it }

internal fun ProviderStore.targetOf(cfg: ProviderConfig) = TriageTarget(cfg.providerId, provider(cfg.providerId)?.name ?: cfg.name, cfg.model)

/** Builds a model from [cfg] (the config already picked for [role]) with metering. [effortOverride] is a group member's own thinking effort level. */
internal fun ProviderStore.meteredWith(
    cfg: ProviderConfig, role: ModelRole, session: ModelSession, purpose: UsagePurpose, beforeCall: (UsageSource) -> Unit,
    call: ProactiveCall = ProactiveCall.Triage,
    beforeRetry: (UsageSource, Int) -> Unit = { _, _ -> },
    effortOverride: String? = null,
    useRoleEffort: Boolean = true,
): ChatModel {
    val p = provider(cfg.providerId)
    val listed = listedOf(cfg)
    val source = UsageSource(cfg.providerId, p?.name ?: cfg.name, cfg.model, purpose,
        tariff = Tariffs.forEndpoint(adapterFor(cfg, listed?.endpoint).second))
    val settings = p?.contextSettings?.get(cfg.model)
    val configured = if (settings == null) cfg.copy(capabilities = cfg.capabilities.copy(
        compactionEveryRounds = TEMP_COMPACTION_EVERY_ROUNDS,
    )) else cfg.copy(capabilities = cfg.capabilities.copy(
        contextTokens = settings.windowTokens ?: cfg.capabilities.contextTokens,
        compactionTriggerTokens = settings.triggerTokens,
        compactionEveryRounds = TEMP_COMPACTION_EVERY_ROUNDS,
    ))
    val roleEffort = if (useRoleEffort) effortOverride ?: _roles.value.reasoningEffort(role) else effortOverride
    // Proactive: thinking takes the lowest level the provider states; the two request kinds with short replies get their own limit (see ProactiveModelSetup)
    val (effort, cap) = if (purpose == UsagePurpose.Proactive) {
        ProactiveModelSetup.of(adapterFor(cfg, listed?.endpoint).first, ReasoningOptions.of(cfg, listed), roleEffort, call)
    } else roleEffort to null
    return modelFactory(configured, apiKey(cfg.id), listed?.endpoint, ClientSetup(
        headers(p?.sessionHeader, session), maxOutputTokens = cap, reasoningEffort = effort,
        thinkingTypes = listed?.thinkingTypes, readTimeoutSeconds = settings?.readTimeoutSeconds,
        serviceTier = p?.requestedServiceTier(cfg.model, listed?.endpoint),
    )).metered(source, usage, beforeRetry = beforeRetry, beforeCall = beforeCall)
}

/**
 * Proactive calls check only Proactive's own daily budget: the hard cap on the whole (token cap, and the request-count cap computed from it, see [ProactiveBudget.check]).
 * Triage uses only part of it; that is [com.wangzan101.mika.proactive.TriageRunner] stopping early by itself, not here.
 */
@Suppress("UNUSED_PARAMETER")
internal fun ProviderStore.checkProactiveBudget(source: UsageSource) = ProactiveBudget.check(proactiveUsage(), proactiveLimit(), proactiveCalls())

/**
 * Before sending another request within the same call: the [started] requests this call already sent are not in the ledger yet, so add them and check again.
 * Otherwise, with only one request left in the allowance, a compatibility retry within one call would push past the count cap.
 */
@Suppress("UNUSED_PARAMETER")
internal fun ProviderStore.checkProactiveRetry(source: UsageSource, started: Int) =
    ProactiveBudget.check(proactiveUsage(), proactiveLimit(), proactiveCalls() + started)

/** Returns a stored Gemini Developer API key (`Kind.Gemini` only). */
fun ProviderStore.geminiDeveloperApiKey(): String? = synchronized(this) { geminiDeveloperKey()?.second }

/**
 * When the decision model has no key of its own, borrows a Gemini provider's key pool: fetches one fresh, and on rejection books it and moves to the next.
 * Which provider to borrow from is decided in the same place as [geminiDeveloperApiKey]; null when no Gemini provider is usable.
 */
fun ProviderStore.geminiDeveloperKeyRotation(): ProviderKeyRotation? =
    synchronized(this) { geminiDeveloperKey()?.first }?.let(::keyRotation)

/**
 * Which key of which Gemini provider to borrow: if the main model's provider is Gemini, use it; otherwise the first one in order.
 * When several keys are stored (joined by commas, semicolons or newlines; the settings page and pasting may produce any of these), only one from the pool is taken,
 * never the whole string sent as one key; null when none is usable.
 * The key taken must also look like a real key (no spaces, tabs and the like): otherwise it is a pasted string that was never split,
 * and half of it must not be sent as one key, so this provider is not used.
 */
private fun ProviderStore.geminiDeveloperKey(): Pair<String, String>? {
    fun stored(providerId: String): String? =
        providerKeys(providerId).firstOrNull()?.takeIf { key -> key.all { ch -> ch.code in 33..126 } }
    val mainCfg = configFor(ModelRole.Main)
    if (mainCfg?.kind == ProviderConfig.Kind.Gemini) stored(mainCfg.providerId)?.let { return mainCfg.providerId to it }
    return _providers.value.asSequence()
        .filter { it.kind == ProviderConfig.Kind.Gemini }
        .firstNotNullOfOrNull { p -> stored(p.id)?.let { p.id to it } }
}

internal fun ProviderStore.resolveGrounding(): GroundingTarget? {
    val cfg = configFor(ModelRole.Main) ?: return null
    val p = provider(cfg.providerId)
    val providerName = p?.name?.ifBlank { null } ?: ProviderConnection.displayName(cfg)
    val endpoint = listedOf(cfg)?.endpoint
    val (kind, baseUrl) = adapterFor(cfg, endpoint)
    return when (kind) {
        ProviderConfig.Kind.Gemini -> {
            val key = apiKey(cfg.id)?.trim().orEmpty()
            val cleanModel = cfg.model.trim().removePrefix("models/").trim()
            val cleanBase = baseUrl.trim()
            val validUrl = cleanBase.isNotEmpty() &&
                cleanModel.isNotEmpty() &&
                (cleanBase.trimEnd('/') + "/v1beta/models/$cleanModel:generateContent").toHttpUrlOrNull() != null
            if (key.isBlank() || !ApiKeyText.isHeaderLegal(key) || !validUrl) {
                GroundingTarget.Unsupported(providerName)
            } else {
                GroundingTarget.Gemini(providerName, cleanBase, key, cfg.model, p?.sessionHeader, cfg.providerId)
            }
        }
        else -> GroundingTarget.Unsupported(providerName)
    }
}

/** Whether Google Search grounding is available for the active main model. */
fun ProviderStore.groundingStatus(): GroundingStatus = when (val target = resolveGrounding()) {
    null -> GroundingStatus(available = false, providerName = null)
    is GroundingTarget.Unsupported -> GroundingStatus(available = false, providerName = target.providerName)
    is GroundingTarget.Gemini -> GroundingStatus(available = true, providerName = target.providerName)
}

/** Builds a Google Search grounding client for the main model, or null when unsupported/unconfigured. */
fun ProviderStore.googleGroundingSearch(session: ModelSession = ModelSession.fresh()): WebSearch? =
    when (val target = resolveGrounding()) {
        null, is GroundingTarget.Unsupported -> null
        is GroundingTarget.Gemini -> {
            val pool = keyRotation(target.providerId)
            GoogleGroundingSearch.forGemini(
                baseUrl = target.baseUrl,
                apiKey = target.apiKey,
                model = target.model,
                client = http,
                headers = headers(target.sessionHeader, session),
                keySupplier = pool?.nextKey,
                onKeyRejected = pool?.onKeyRejected,
            )
        }
    }

/**
 * Voice model: address, key and request headers come from this provider; the chat-model metering is not applied (read-aloud usage is recorded separately by the caller).
 * null when the provider doesn't exist or the address is invalid. Synthesis is slower than one sentence, so the read timeout is raised to 120 seconds.
 */
fun ProviderStore.ttsModel(choice: VoiceChoice, capabilities: TtsCapabilities): TtsModel? {
    val p = provider(choice.providerId) ?: return null
    val model = choice.model.trim()
    if (p.baseUrl.trim().toHttpUrlOrNull() == null) return null
    val client = modelHttp.newBuilder().readTimeout(120, TimeUnit.SECONDS).build()
    val header = headers(p.sessionHeader, ModelSession.fresh())
    // When the provider stores several keys, each synthesis fetches one from the pool fresh; on rejection (429/401/403) it is booked and the next one used
    val pool = keyRotation(p.id)
    val key = pool?.nextKey?.invoke() ?: providerKeys(p.id).firstOrNull()
    return when (choice.protocol) {
        TtsProtocol.OpenAiSpeech -> OpenAiSpeechModel(p.baseUrl, key, model, capabilities, client, header,
            keySupplier = pool?.nextKey, onKeyRejected = pool?.onKeyRejected)
        TtsProtocol.GeminiTts -> GeminiTtsModel(p.baseUrl, key.orEmpty(), model, capabilities, client, header,
            keySupplier = pool?.nextKey, onKeyRejected = pool?.onKeyRejected)
        TtsProtocol.AndroidSystem -> null
    }
}

/**
 * Model for image generation: address, key and request headers all come from this provider; the chat-model metering is not applied (image usage is recorded separately by the caller).
 * null when the provider, model or protocol is missing. Images are slower than one sentence, so the read timeout is raised to 180 seconds.
 */
fun ProviderStore.imageModel(choice: ImageChoice, capabilities: ImageCapabilities): ImageModel? {
    val p = provider(choice.providerId) ?: return null
    if (choice.model.isBlank()) return null
    val client = modelHttp.newBuilder().readTimeout(180, TimeUnit.SECONDS).build()
    val header = headers(p.sessionHeader, ModelSession.fresh())
    // When the provider stores several keys, each generation fetches one from the pool fresh; on rejection (429/401/403) it is booked and the next one used; a joined string of keys is never sent as one key
    val pool = keyRotation(p.id)
    val key = pool?.nextKey?.invoke() ?: providerKeys(p.id).firstOrNull()
    return when (choice.protocol) {
        ImageProtocol.OpenAiImages -> OpenAiImagesModel(p.baseUrl, key, choice.model, capabilities, client, header,
            keySupplier = pool?.nextKey, onKeyRejected = pool?.onKeyRejected)
        ImageProtocol.GeminiImage -> GeminiImageModel(p.baseUrl, key.orEmpty(), choice.model, capabilities, client, header,
            keySupplier = pool?.nextKey, onKeyRejected = pool?.onKeyRejected)
    }
}

/**
 * Model for video generation: built only when the choice matches a provider that can generate video ([VideoProviders.resolve] is Ready);
 * address, key and request headers come from this provider; protocol and model capabilities are decided by its [com.wangzan101.mika.core.model.VideoBackend].
 * The chat-model metering is not applied. null when there is no key or the key has characters that can't go into a request header. Submitting and polling are short requests; results are downloaded separately.
 */
fun ProviderStore.videoModel(choice: VideoChoice?): VideoModel? {
    val ready = VideoProviders.resolve(choice, providers.value) as? VideoSelection.Ready ?: return null
    val p = ready.target.provider
    val pool = keyRotation(p.id)
    val key = (pool?.nextKey?.invoke() ?: providerKeys(p.id).firstOrNull())
        ?.trim()?.takeIf { it.isNotEmpty() && ApiKeyText.isHeaderLegal(it) } ?: return null
    val client = modelHttp.newBuilder().readTimeout(60, TimeUnit.SECONDS).build()
    val header = headers(p.sessionHeader, ModelSession.fresh())
    return ready.target.backend.create(VideoEndpoint(p.baseUrl.trim(), key, ready.model, client, header, pool?.nextKey, pool?.onKeyRejected))
}

/**
 * After the user confirms testing the given model, builds [model] with the same adapter and request headers as real tasks,
 * gives it one parameterless tool ([PROBE_TOOL]) and asks it to call it; the reply is kept very short (if the protocol allows, see [buildModel]).
 * A tool call back gives [ProbeResult.ToolCalled], text only gives [ProbeResult.NoToolCall], and a failed request returns the server's error as is.
 * Not metered: these few tokens belong to no role. Uses a new session ID, belonging to no conversation. Timeouts are up to the caller.
 */
suspend fun ProviderStore.probe(
    kind: ProviderConfig.Kind, baseUrl: String, apiKey: String?, sessionHeader: String?,
    model: String, endpoint: ModelEndpoint?, caps: Capabilities,
    providerId: String = "",
): ProbeResult {
    val probeKey = apiKey?.let { KeyPoolManager.shared.parseKeys(it).firstOrNull() ?: it }
    val cfg = ProviderConfig(PROBE_ID, kind, baseUrl, model, caps.copy(toolCalls = true), providerId = providerId)
    val m = modelFactory(cfg, probeKey, endpoint, ClientSetup(headers(sessionHeader, ModelSession.fresh()), PROBE_MAX_TOKENS))
    return try {
        val reply = m.complete(PROBE_SYSTEM, listOf(Message(Role.User, listOf(Part.Text(PROBE_TEXT)), Author.Mika)), listOf(PROBE_TOOL))
        if (reply.parts.any { it is Part.ToolCall }) ProbeResult.ToolCalled else ProbeResult.NoToolCall
    } catch (e: ModelError) {
        ProbeResult.Failed(e)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ProbeResult.Failed(ModelError.BadResponse(e.message.orEmpty(), e))
    }
}

/** This model as the provider listed it most recently (its own endpoint, stated thinking type, etc.); looked up fresh each time a model is built, so a re-list takes effect. */
internal fun ProviderStore.listedOf(cfg: ProviderConfig): ListedModel? =
    provider(cfg.providerId)?.models?.firstOrNull { it.id == cfg.model }

/** Lists this provider's available models (see [ModelCatalog]); belongs to no conversation, and providers that declare a session header get a new session ID. */
suspend fun ProviderStore.listModels(kind: ProviderConfig.Kind, baseUrl: String, apiKey: String?, sessionHeader: String? = null): ModelListResult {
    val probeKey = apiKey?.let { KeyPoolManager.shared.parseKeys(it).firstOrNull() ?: it }
    return modelLister(kind, baseUrl, probeKey, headers(sessionHeader, ModelSession.fresh()))
}

/** Re-lists the models of a connected provider: uses the stored key; subscription sign-ins use the access token (refreshed first if about to expire). */
suspend fun ProviderStore.listModels(p: Provider): ModelListResult {
    if (p.kind != ProviderConfig.Kind.ChatGpt && p.kind != ProviderConfig.Kind.Xai) {
        val key = activeApiKey(p.id) ?: providerKeys(p.id).firstOrNull()
        return listModels(p.kind, p.baseUrl, key, p.sessionHeader)
    }
    val token = try {
        if (p.kind == ProviderConfig.Kind.ChatGpt) tokensFor(p.id).get(fresh = false) else accountTokensFor(p.id).get(fresh = false)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: ModelError.SignInExpired) {
        return ModelListResult.Failed(ListFailure.Auth)
    } catch (e: ModelError) {
        return ModelListResult.Failed(if (e is ModelError.Network || e is ModelError.Proxy) ListFailure.of(e) else ListFailure.Server)
    }
    val base = provider(p.id)?.baseUrl ?: p.baseUrl
    return listModels(p.kind, base, token, p.sessionHeader)
}
