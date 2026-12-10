// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import android.content.Context
import com.wangzan101.mika.core.agent.GroupWeights
import com.wangzan101.mika.core.agent.ModelHealthRegistry
import com.wangzan101.mika.core.agent.StickyTable
import com.wangzan101.mika.core.model.chatgpt.ChatGptAuth
import com.wangzan101.mika.core.model.chatgpt.ChatGptTokens
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.ClientHeaders
import com.wangzan101.mika.core.model.ModelCatalog
import com.wangzan101.mika.core.model.ModelEndpoint
import com.wangzan101.mika.core.model.ModelGroup
import com.wangzan101.mika.core.model.ModelListResult
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.net.NetProxy
import com.wangzan101.mika.core.model.oauth.AccountTokens
import com.wangzan101.mika.core.model.oauth.OpenRouterAuth
import com.wangzan101.mika.core.model.oauth.XaiAuth
import com.wangzan101.mika.core.model.usage.ProactiveBudget
import com.wangzan101.mika.core.model.usage.UsageSink
import com.wangzan101.mika.core.model.usage.metered
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient

/**
 * Storage of providers and model configs, and role choices. Configs are stored as a JSON file; API keys are encrypted with [KeyCipher] and stored in a separate file, one per provider.
 *
 * The user manages three layers: which providers are connected, which model or model group each role ([RoleChoices]) uses, and which models are in each model group.
 * Model configs ([ProviderConfig]) are an internal layer: built on the spot when a model is picked or added to a group, and deleted once no role or group uses them
 * (see [prune]; keys are stored per provider, so deleting a config doesn't touch keys). When a specific model is picked, its matching capability flag is recorded as true (see [choose]).
 *
 * Files from old versions, with only model configs and keys stored by config id, are grouped into providers by [ProviderConnection.keyOf] on load;
 * the key is taken from any one in the group, and keys stored by config id are cleared (see [migrate]); roles recorded only explicit assignments,
 * so on load the assignment then in effect is written out once (see [migrateRoles]). Already migrated data is left alone; running it again has no side effects.
 *
 * Models handed out for calling only leave through [modelFor], always wrapped in metering first (see [metered]), and every call is recorded to [usage]:
 * no caller has to keep its own books of who called and how many times.
 */
class ProviderStore(
    dir: File,
    internal val cipher: KeyCipher,
    internal val usage: UsageSink = UsageSink { _, _ -> },
    /** Queries this provider's reported tokens for the current local day live before each request; no daily limit by default. */
    internal val dailyUsage: (String) -> Long = { 0L },
    internal val newId: () -> String = { UUID.randomUUID().toString() },
    /** User-Agent sent to model services; the app gives `Mika/<version>`. */
    internal val userAgent: String = "Mika",
    /** Listing models: API type, address, key, and headers sent with every request. */
    internal val modelLister: suspend (ProviderConfig.Kind, String, String?, Map<String, String>) -> ModelListResult = ::listAvailable,
    /** Authorization service for "Sign in with ChatGPT" (token exchange, refresh, revoke). */
    val chatGptAuth: ChatGptAuth = defaultChatGptAuth,
    /** xAI subscription sign-in (device code, refresh). */
    val xaiAuth: XaiAuth = defaultXaiAuth,
    /** OpenRouter account authorization (exchanged for a key). */
    val openRouterAuth: OpenRouterAuth = defaultOpenRouterAuth,
    /** Proactive's reported tokens today (all providers combined), its daily budget, and requests sent today; read live before each request. */
    internal val proactiveUsage: () -> Long = { 0L },
    internal val proactiveLimit: () -> Long = { ProactiveBudget.DEFAULT_DAILY_LIMIT },
    internal val proactiveCalls: () -> Long = { 0L },
    /** External references that still own configs besides roles and groups; the composition root only provides the id set, so the settings layer doesn't depend on chat or UI. */
    internal val externalConfigReferences: () -> Set<String> = { emptySet() },
    /**
     * Builds a callable model: config, key, the endpoint the provider list assigns to this model (null if none, then the config's API type and address), request headers, etc.
     * When null, uses the built-in adapters (replaced by fakes in tests).
     */
    modelFactory: ((ProviderConfig, String?, ModelEndpoint?, ClientSetup) -> ChatModel)? = null,
) {
    internal val modelFactory: (ProviderConfig, String?, ModelEndpoint?, ClientSetup) -> ChatModel = modelFactory ?: ::buildModel
    /** One per ChatGPT provider: only one token exchange at a time. */
    internal val chatGptTokens = mutableMapOf<String, ChatGptTokens>()
    /** One per subscription account; like ChatGPT, only one token exchange at a time. */
    internal val accountTokens = mutableMapOf<String, AccountTokens>()
    internal val configFile = File(dir, CONFIG_FILE)
    internal val keyFile = File(dir, KEY_FILE)
    internal val chatGptHostFile = File(dir, CHATGPT_HOST_FILE)
    internal val json = Json { ignoreUnknownKeys = true }

    internal val _providers = MutableStateFlow<List<Provider>>(emptyList())
    /** Connected providers, in connection order. */
    val providers: StateFlow<List<Provider>> = _providers.asStateFlow()

    // Changing a key may leave the provider list unchanged; the allowance page uses the revision number to invalidate stale results.
    internal val _providerKeyRevisions = MutableStateFlow<Map<String, Long>>(emptyMap())
    internal val providerKeyRevisions = _providerKeyRevisions.asStateFlow()

    internal val _configs = MutableStateFlow<List<ProviderConfig>>(emptyList())
    val configs: StateFlow<List<ProviderConfig>> = _configs.asStateFlow()

    internal val _roles = MutableStateFlow(RoleChoices())
    /** What each of the three roles picked; the configs they point to are all in [configs]. */
    val roles: StateFlow<RoleChoices> = _roles.asStateFlow()

    internal val _groups = MutableStateFlow<List<ModelGroup>>(emptyList())
    /** Model groups, in order of creation/saving. */
    val groups: StateFlow<List<ModelGroup>> = _groups.asStateFlow()

    /** Health state of group members, shared within the process: one cooldown is enough for the same model of the same provider. */
    internal val health = ModelHealthRegistry()
    /** Members pinned per conversation, in process; cleared on restart. */
    internal val sticky = StickyTable()
    /** Running totals for weighted round-robin, shared per group; carried over each time a task builds a new pool. */
    internal val weights = GroupWeights()

    /** Provider id → encrypted key. */
    internal var keys: Map<String, String> = emptyMap()

    init {
        dir.mkdirs()
        load()
    }

    fun list(): List<ProviderConfig> = _configs.value

    fun provider(id: String): Provider? = _providers.value.firstOrNull { it.id == id }

    internal fun ProviderConfig.canUseForChat(): Boolean = model.isNotBlank()

    internal sealed interface GroundingTarget {
        val providerName: String

        class Gemini(
            override val providerName: String,
            val baseUrl: String,
            val apiKey: String,
            val model: String,
            val sessionHeader: String?,
            /** Which provider this key came from: search grounding rotates through its key pool. */
            val providerId: String,
        ) : GroundingTarget

        class Unsupported(override val providerName: String) : GroundingTarget
    }

    internal fun JsonObject.str(k: String) = this[k]!!.jsonPrimitive.content
    internal fun JsonObject.positiveInt(k: String) = (this[k] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }
    internal fun JsonObject.positiveLong(k: String) = (this[k] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }

    /** The Application that provides the single instance in the process. */
    interface Owner {
        val providers: ProviderStore
    }

    /**
     * Saves the model role the user picked.
     */
    @Synchronized
    fun use(role: ModelRole, providerId: String, model: String, caps: Capabilities): Boolean {
        val p = provider(providerId) ?: return false
        val name = model.trim()
        if (name.isEmpty()) return false
        val existing = _configs.value.firstOrNull { it.providerId == p.id && it.model == name }
        val config = existing ?: ProviderConfig(newId(), p.kind, p.baseUrl, name, caps, p.name, p.id)
        val selected = if (role == ModelRole.Main) config.copy(capabilities = config.capabilities.copy(toolCalls = true)) else config
        var roles = _roles.value.with(role, RoleChoice.Model(config.id)) ?: return false
        roles.main?.let { roles = roles.copy(mainFallbacks = roles.mainFallbacks - it) }
        val configs = if (existing == null) _configs.value + selected else _configs.value.map {
            if (it.id == existing.id) selected else it
        }
        // Configs not referenced by any role, group or conversation are deleted (same as [prune])
        val used = roles.referenced + _groups.value.flatMap { g -> g.members.map { it.configId } } + externalConfigReferences()
        return saveRoleSelection(_providers.value, configs.filter { it.id in used }, roles)
    }

    companion object {
        internal const val CONFIG_FILE = "providers.json"
        internal const val KEY_FILE = "provider-keys.json"
        internal const val CHATGPT_HOST_FILE = "chatgpt-host.json"

        /** Old context default that the presets kept; after a preset changes its default, configs storing this value are brought up to date by [repairStaleContextDefaults]. */
        internal const val LEGACY_DEFAULT_CONTEXT_TOKENS = 64_000

        /** `use` of each role in `uses`: a specific model (plus `config`), a model group (plus `group`), use the main model, or none. Files from old versions only have `roles`. */
        internal const val USE_MODEL = "model"
        internal const val USE_GROUP = "group"
        internal const val USE_MAIN = "main"
        internal const val USE_NONE = "none"

        // All clients to providers are built through NetProxy: they go through Settings › Network proxy, and local and local-network addresses (local models) connect directly
        internal val http by lazy { NetProxy.shared.client(OkHttpClient.Builder().readTimeout(DEFAULT_MODEL_READ_TIMEOUT_SECONDS.toLong(), TimeUnit.SECONDS)) }

        /** Connection pool shared with chat models; other requests to the same provider (such as speech transcription) use it too. */
        val modelHttp: OkHttpClient get() = http

        /** For listing models and account sign-in token exchange: a shorter read timeout, also through the network proxy. */
        internal val shortHttp by lazy { NetProxy.shared.client(OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS)) }

        internal val catalog by lazy { ModelCatalog(shortHttp) }

        internal val defaultChatGptAuth by lazy { ChatGptAuth(shortHttp) }
        internal val defaultOpenRouterAuth by lazy { OpenRouterAuth(shortHttp) }
        internal val defaultXaiAuth by lazy { XaiAuth(shortHttp) }

        /** Name of the ChatGPT provider (a brand name, does not change with UI language). */
        const val CHATGPT_NAME = "ChatGPT"
        /** Name of the provider signed in with an xAI account (a brand name, does not change with UI language). Not the same provider as the key-based "xAI" preset. */
        const val XAI_NAME = "xAI / Grok"
        /** Provider authorized with an OpenRouter account: same name as the preset, [Provider.signIn] is marked with this. */
        const val OPENROUTER_NAME = "OpenRouter"
        const val OPENROUTER_SIGN_IN = "openrouter"
        /** How error messages refer to this provider's sign-in. */
        internal const val XAI_ACCOUNT = "xAI"

        /**
         * Trial call: the temporary config id, system prompt, the message, the trial tool, and the reply limit.
         * The limit leaves enough for one tool call, plus thinking for models that must think first (Messages and generateContent count thinking within the limit).
         */
        internal const val PROBE_ID = "probe"
        internal const val PROBE_SYSTEM = "This is a connection test. Call the get_time tool now. Do not answer with text."
        internal const val PROBE_TEXT = "What time is it? Use the get_time tool."
        internal val PROBE_TOOL = ToolSpec("get_time", "Returns the current time.", """{"type":"object","properties":{}}""")
        internal const val PROBE_MAX_TOKENS = 1024

        /**
         * Model-listing APIs: OpenAI-compatible, Responses, ChatGPT and xAI are all `GET {base}/models` (Bearer; for subscription sign-ins [apiKey] is the access token).
         * [headers] go with every request (see [ClientHeaders]).
         */
        suspend fun listAvailable(kind: ProviderConfig.Kind, baseUrl: String, apiKey: String?, headers: Map<String, String>): ModelListResult =
            when (kind) {
                ProviderConfig.Kind.OpenAiCompat, ProviderConfig.Kind.OpenAiResponses, ProviderConfig.Kind.ChatGpt, ProviderConfig.Kind.Xai ->
                    catalog.openAiCompat(baseUrl, apiKey, headers)
                ProviderConfig.Kind.Anthropic -> catalog.anthropic(baseUrl, apiKey.orEmpty(), headers)
                ProviderConfig.Kind.Gemini -> catalog.gemini(baseUrl, apiKey.orEmpty(), headers)
            }

        /**
         * Which adapter calls this model and what Base URL it gets. Building models ([buildModel]) and offering thinking effort levels ([ReasoningOptions]) both follow it.
         * Subscription sign-in (xAI) always uses this provider's own API, not another protocol stated in the model list, so the subscription is not routed to a different API.
         */
        internal fun adapterFor(cfg: ProviderConfig, endpoint: ModelEndpoint?): Pair<ProviderConfig.Kind, String> =
            if (endpoint == null || cfg.kind == ProviderConfig.Kind.Xai) cfg.kind to cfg.baseUrl
            else ProviderConfig.Kind.of(endpoint.protocol) to endpoint.adapterBaseUrl

        /** The instance in the product (built by the app): configs under files/settings, keys encrypted with the Android keystore, usage recorded to [usage]. */
        fun create(
            context: Context, usage: UsageSink, userAgent: String, dailyUsage: (String) -> Long = { 0L },
            proactiveUsage: () -> Long = { 0L }, proactiveLimit: () -> Long = { ProactiveBudget.DEFAULT_DAILY_LIMIT },
            proactiveCalls: () -> Long = { 0L }, externalConfigReferences: () -> Set<String> = { emptySet() },
        ): ProviderStore =
            ProviderStore(File(context.applicationContext.filesDir, "settings"), KeystoreKeyCipher(), usage,
                dailyUsage = dailyUsage, userAgent = userAgent, proactiveUsage = proactiveUsage, proactiveLimit = proactiveLimit,
                proactiveCalls = proactiveCalls, externalConfigReferences = externalConfigReferences)

        /** The instance shared in the app (provided through [Owner]). */
        fun get(context: Context): ProviderStore = (context.applicationContext as? Owner)?.providers
            ?: error("the Application (${context.applicationContext.javaClass.name}) must implement ProviderStore.Owner to give the model settings")
    }
}
