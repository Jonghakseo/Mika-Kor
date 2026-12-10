// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import com.wangzan101.mika.core.agent.ContextLimits
import com.wangzan101.mika.core.model.chatgpt.ChatGptSession
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ClientHeaders
import com.wangzan101.mika.core.model.ListedModel
import com.wangzan101.mika.core.model.ModelEndpoint
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.ModelProtocol
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.model.OpenAiServiceTier
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * One model connection: which provider it belongs to ([providerId]), model name, capabilities. API type, address and name are taken from the owning provider (used when building the model);
 * the key is stored on the provider. This is an internal storage layer: configs are built as the user picks "which role uses which model" or adds a model to a group, and deleted once unused and in no group.
 */
data class ProviderConfig(
    val id: String,
    val kind: Kind,
    val baseUrl: String,
    val model: String,
    val capabilities: Capabilities,
    /** Name shown in the UI. */
    val name: String = "",
    /** id of the owning [Provider]; when empty, [ProviderStore.save] assigns it to the matching provider by API type, address and name. */
    val providerId: String = "",
) {
    /**
     * API type. [OpenAiResponses] is used when the model list states the Responses protocol for a model, for the "OpenAI" preset, and when chosen while adding a custom provider;
     * [ChatGpt] is the one signed in with a ChatGPT account and called on plan allowance: the credentials are the sign-in (see [ChatGptSession]), not an API key.
     * [Xai] is likewise an account sign-in (device code); the credentials are the sign-in, not an API key, and it calls xAI's own Responses API.
     */
    enum class Kind {
        OpenAiCompat, Anthropic, Gemini, OpenAiResponses, ChatGpt, Xai;

        /**
         * Which protocol requests of this API type use. Used to filter out models whose API states it isn't supported, see the trial call in
         * [com.wangzan101.mika.settings.ui.models.ModelSetupViewModel]. Both account sign-in providers (ChatGpt, Xai) use Responses; they don't go through that form's trial call (already checked at sign-in),
         * so here it only needs to be correct and doesn't affect what gets filtered.
         */
        val protocol: ModelProtocol
            get() = when (this) {
                OpenAiCompat -> ModelProtocol.ChatCompletions
                Anthropic -> ModelProtocol.Messages
                Gemini -> ModelProtocol.GenerateContent
                OpenAiResponses, ChatGpt, Xai -> ModelProtocol.Responses
            }

        companion object {
            /** Which API type's adapter a protocol assigned to a single model uses. */
            fun of(protocol: ModelProtocol): Kind = when (protocol) {
                ModelProtocol.ChatCompletions -> OpenAiCompat
                ModelProtocol.Messages -> Anthropic
                ModelProtocol.GenerateContent -> Gemini
                ModelProtocol.Responses -> OpenAiResponses
            }

            /** API types selectable when adding a custom provider (those that take an address and an API key). Responses comes last, matching the order in the README. */
            val withApiKey: List<Kind> = listOf(OpenAiCompat, Anthropic, Gemini, OpenAiResponses)
        }
    }
}

/**
 * A connected provider: name, API type, address; the key is encrypted and stored separately.
 * [models] are the models listed most recently (recorded at "Test and save" or refresh, stored in the same file as configs);
 * null means never listed, an empty list means listed but the service provides no list (or has none).
 * [sessionHeader] is the request header name in which it wants the conversation session ID (from the preset, see [ProviderPreset.sessionHeader]); null if not needed.
 * [verifiedModels] are model names that replied to a trial call at this provider (see [ProviderStore.probe]): for providers with no list, model names are typed in by hand,
 * and those not here were never verified (none from old versions, when providers with no list got no trial call).
 * [typedModels] are model names the user typed in and added after a passing trial call (not in the list, or this provider can't list models): kept across list refreshes, tagged "Typed in" when picking models.
 * [savedUntested] marks a provider the user saved directly, skipping the test (see [ProviderStore.connect]): it never listed models nor had a trial call,
 * so [models] is an empty list and [verifiedModels] is empty, but the claims that "this provider offers no list" don't hold for it.
 * Cleared after models are listed once successfully or a trial passes once (see [ProviderStore.rememberModels], [ProviderStore.markVerified]).
 */
data class Provider(
    val id: String,
    val name: String,
    val kind: ProviderConfig.Kind,
    val baseUrl: String,
    val models: List<ListedModel>? = null,
    val sessionHeader: String? = null,
    val verifiedModels: Set<String> = emptySet(),
    val typedModels: Set<String> = emptySet(),
    /**
     * Where the key came from: one obtained through account authorization (currently only [ProviderStore.OPENROUTER_SIGN_IN]) carries that provider's marker; one the user entered is null.
     * Marked providers show as account sign-ins in the details (sign out, delete the key on the other side's page), not "Change key".
     */
    val signIn: String? = null,
    val savedUntested: Boolean = false,
    /** Kept by model name, so it can be found again after a role switch. */
    val contextSettings: Map<String, ModelContextSettings> = emptyMap(),
    /** Whether the user says a model can see images (by model name): this outranks both the list and the preset initial values, see [ModelOptions.seesImages]. */
    val visionOverrides: Map<String, Boolean> = emptyMap(),
    /** This provider's daily reported-token budget across all models and roles; null means unlimited. */
    val dailyTokenBudget: Long? = null,
    /** Speed tiers for direct OpenAI and ChatGPT sign-in, stored by model name. */
    val serviceTiers: Map<String, OpenAiServiceTier> = emptyMap(),
    /** Model names the user marked as TTS, independent of chat roles and the provider's model list. */
    val ttsModels: Set<String> = emptySet(),
    /**
     * A note the user gives this account (such as "Work", "Personal"), only for display; the UI writes it as "Name (note)" (see ModelsCopy.providerName).
     * It doesn't go into [key] or the id, and plays no part in finding the same provider: changing the note never creates a new provider or touches the key. null if none; passed through [cleanNickname] before storing.
     */
    val nickname: String? = null,
) {
    val key: String get() = ProviderConnection.keyOf(kind, baseUrl, name)

    companion object {
        /** Maximum number of characters in a note (counted in code points). */
        const val MAX_NICKNAME = 32

        /** Notes are always cleaned this way: strip control characters and leading/trailing whitespace, cut to [MAX_NICKNAME] characters; empty counts as none (null). */
        fun cleanNickname(raw: String?): String? {
            val text = raw?.filterNot { it.isISOControl() }?.trim()?.ifEmpty { null } ?: return null
            val n = text.codePointCount(0, text.length)
            return if (n <= MAX_NICKNAME) text else text.substring(0, text.offsetByCodePoints(0, MAX_NICKNAME)).trimEnd()
        }

        /** Cleans a provider API address the user entered: strips leading/trailing whitespace and extra trailing slashes, and validates it as an http/https address with a host name and no query parameters or fragment; returns null if invalid. */
        fun cleanBaseUrl(raw: String): String? {
            val trimmed = raw.trim().ifEmpty { return null }
            if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return null
            if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) return null
            val afterScheme = trimmed.substringAfter("://")
            if (afterScheme.isEmpty() || afterScheme.startsWith("/") || afterScheme.startsWith("\\")) return null
            if (trimmed.contains("{account_id}")) return null
            val url = trimmed.toHttpUrlOrNull() ?: return null
            if (url.host.isBlank()) return null
            if (url.query != null || url.fragment != null) return null
            return url.toString().trimEnd('/')
        }
    }

    fun supportsServiceTier(model: String, endpoint: ModelEndpoint? = models?.firstOrNull { it.id == model }?.endpoint): Boolean {
        if (kind != ProviderConfig.Kind.OpenAiResponses && kind != ProviderConfig.Kind.ChatGpt) return false
        if (endpoint != null && endpoint.protocol != ModelProtocol.Responses) return false
        val url = (endpoint?.adapterBaseUrl ?: baseUrl).toHttpUrlOrNull()
        return url?.isHttps == true && url.host == "api.openai.com"
    }

    internal fun requestedServiceTier(model: String, endpoint: ModelEndpoint?): OpenAiServiceTier? =
        serviceTiers[model]?.takeIf { supportsServiceTier(model, endpoint) }

    /**
     * [model] has not passed a test at this provider yet: the provider has no usable list (offers none, or never listed when saved with the test skipped), the model name was typed in by hand, and it is not in
     * [verifiedModels]. Model names of the account sign-in providers are fixed, so they don't count. The provider page offers "Test again" for such models in use.
     */
    fun untested(model: String): Boolean =
        kind != ProviderConfig.Kind.ChatGpt && kind != ProviderConfig.Kind.Xai && models?.isEmpty() == true && model !in verifiedModels
}

/** Result of editing a provider's API address in place. */
enum class BaseUrlUpdate { Updated, Unchanged, Invalid, Unsupported, Duplicate, SaveFailed }

/** OkHttp converts the timeout to Int milliseconds, so the seconds must still fit after conversion. */
internal val MODEL_READ_TIMEOUT_SECONDS = 1..(Int.MAX_VALUE / 1_000)

/** Global default read timeout (seconds) for model requests; used when a model has no read timeout of its own. */
internal const val DEFAULT_MODEL_READ_TIMEOUT_SECONDS = 120

/** Maximum length of each role's fallback chain. Supports up to 8 levels of waterfall cascade (Waterfall Cascade). */
internal const val MAX_MAIN_FALLBACKS = 8
internal const val MAX_FALLBACKS = 8

/**
 * Temporary: until on-device verification that "tasks still finish after folding", fold history every 16 turns for all models (once beyond keepRecent);
 * after verification passes, turn it into a setting or tune it per model, then delete this constant.
 */
internal const val TEMP_COMPACTION_EVERY_ROUNDS = 16

/** An empty window follows the selected model config, an empty trigger point is computed automatically by the core, and an empty read timeout uses the global default (120 seconds). */
data class ModelContextSettings(val windowTokens: Int? = null, val triggerTokens: Int? = null, val readTimeoutSeconds: Int? = null) {
    fun limits(modelWindow: Int): ContextLimits = ContextLimits.of(windowTokens ?: modelWindow, triggerTokens)

    fun validFor(modelWindow: Int): Boolean = (windowTokens == null || windowTokens > 0) &&
        (triggerTokens == null || (triggerTokens > 0 && triggerTokens == limits(modelWindow).trigger)) &&
        (readTimeoutSeconds == null || readTimeoutSeconds in MODEL_READ_TIMEOUT_SECONDS)
}

/** Conversation override of the main model: a specific model or a model group; null means follow global. */
sealed interface ModelChoice {
    data class Model(val configId: String) : ModelChoice
    data class Group(val groupId: String) : ModelChoice
}

/** What a role picked: a specific model, a model group, use the main model, or none (only vision can be none). */
sealed interface RoleChoice {
    /** Uses the model config [configId]. */
    data class Model(val configId: String) : RoleChoice
    /** Uses the model group [groupId] (routed by group members and strategy). */
    data class Group(val groupId: String) : RoleChoice
    data object SameAsMain : RoleChoice
    data object Off : RoleChoice
}

/**
 * What each of the three roles picked, all stated explicitly by the user; there is no default assignment inferred from capabilities.
 * [main] is the main model's config id, [mainGroup] is the main model group's id, at most one non-null; both null means nothing picked yet.
 * Vision defaults to none, light defaults to the main model. Every role (Main, Vision, Light) has its own fallback chain (Waterfall Chain).
 */
data class RoleChoices(
    val main: String? = null,
    val mainGroup: String? = null,
    val vision: RoleChoice = RoleChoice.Off,
    val light: RoleChoice = RoleChoice.SameAsMain,
    /** Fallback config ids of the main model (item 3), in takeover order; whether to switch when the main model fails is decided by Failover's decision table. */
    val mainFallbacks: List<String> = emptyList(),
    /** Fallback config ids of the vision model, in takeover order. */
    val visionFallbacks: List<String> = emptyList(),
    /** Fallback config ids of the light model, in takeover order. */
    val lightFallbacks: List<String> = emptyList(),
    /** Stored per role, so the same model can have different levels in different roles; "Use main model" follows the main model together with its level. */
    val reasoningEfforts: Map<ModelRole, String> = emptyMap(),
) {
    /** Gets the fallback config list of the given role */
    fun fallbacks(role: ModelRole): List<String> = when (role) {
        ModelRole.Main -> mainFallbacks
        ModelRole.Vision -> visionFallbacks
        ModelRole.Light -> lightFallbacks
    }

    /** Updates the fallback config list of the given role */
    fun withFallbacks(role: ModelRole, list: List<String>): RoleChoices = when (role) {
        ModelRole.Main -> copy(mainFallbacks = list)
        ModelRole.Vision -> copy(visionFallbacks = list)
        ModelRole.Light -> copy(lightFallbacks = list)
    }

    /** Whether a main model is picked: a specific model or a model group both count. */
    val hasMain: Boolean get() = main != null || mainGroup != null

    /** This role's choice; null when no main model is picked. */
    operator fun get(role: ModelRole): RoleChoice? = when (role) {
        ModelRole.Main -> mainGroup?.let(RoleChoice::Group) ?: main?.let(RoleChoice::Model)
        ModelRole.Vision -> vision
        ModelRole.Light -> light
    }

    /** Config id this role actually uses: "Use main model" takes the main model's; null for a group, none, or when no main model is picked yet. */
    fun resolveConfig(role: ModelRole): String? = when (val c = get(role)) {
        is RoleChoice.Model -> c.configId
        RoleChoice.SameAsMain -> resolveConfig(ModelRole.Main)
        is RoleChoice.Group, RoleChoice.Off, null -> null
    }

    /** Whether two roles resolve to the same config or the same model group; not the same if either role is unset. */
    fun sameModel(first: ModelRole, second: ModelRole): Boolean {
        resolveConfig(first)?.let { return it == resolveConfig(second) }
        val g = resolveGroup(first) ?: return false
        return g == resolveGroup(second)
    }

    /** Group id this role actually uses: "Use main model" takes the main model's; null for a specific model, none, or when no main model is picked yet. */
    fun resolveGroup(role: ModelRole): String? = when (val c = get(role)) {
        is RoleChoice.Group -> c.groupId
        RoleChoice.SameAsMain -> resolveGroup(ModelRole.Main)
        is RoleChoice.Model, RoleChoice.Off, null -> null
    }

    /** Config ids used by some role; other configs are unused and will be deleted. */
    val referenced: Set<String> get() = ModelRole.entries.mapNotNull(::resolve).toSet() + mainFallbacks + visionFallbacks + lightFallbacks

    /** Compatibility for old callers: the config id this role actually uses. */
    fun resolve(role: ModelRole): String? = resolveConfig(role)

    /** Changes one role; returns null for a choice this role doesn't accept (the main model can only be a specific model or a group, light can't be none). */
    fun with(role: ModelRole, choice: RoleChoice): RoleChoices? = (when (role) {
        ModelRole.Main -> when (choice) {
            is RoleChoice.Model -> copy(main = choice.configId, mainGroup = null)
            is RoleChoice.Group -> copy(main = null, mainGroup = choice.groupId)
            RoleChoice.SameAsMain, RoleChoice.Off -> null
        }
        ModelRole.Vision -> copy(vision = choice)
        ModelRole.Light -> if (choice == RoleChoice.Off) null else copy(light = choice)
    })?.let { next ->
        if (get(role) == choice) next else next.copy(reasoningEfforts = reasoningEfforts - role)
    }

    fun reasoningEffort(role: ModelRole): String? = when (get(role)) {
        is RoleChoice.Model, is RoleChoice.Group -> reasoningEfforts[role]
        RoleChoice.SameAsMain -> reasoningEfforts[ModelRole.Main]
        else -> null
    }

    /**
     * Choices pointing outside [validConfigs] / [validGroups] go back to the default: main model becomes unselected, vision none, light uses the main model.
     * When a group is empty or has no usable members, the caller removes it from [validGroups].
     */
    fun keepOnly(validConfigs: Set<String>, validGroups: Set<String> = emptySet()): RoleChoices {
        fun RoleChoice.gone() = when (this) {
            is RoleChoice.Model -> configId !in validConfigs
            is RoleChoice.Group -> groupId !in validGroups
            else -> false
        }
        val mainModel = main?.takeIf { it in validConfigs }
        val mainGroupId = mainGroup?.takeIf { it in validGroups }
        return RoleChoices(
            main = mainModel,
            mainGroup = if (mainModel == null) mainGroupId else null,
            vision = if (vision.gone()) RoleChoice.Off else vision,
            light = if (light.gone()) RoleChoice.SameAsMain else light,
            mainFallbacks = mainFallbacks.filter { it in validConfigs },
            visionFallbacks = visionFallbacks.filter { it in validConfigs },
            lightFallbacks = lightFallbacks.filter { it in validConfigs },
            reasoningEfforts = reasoningEfforts.filterKeys { role ->
                when (val c = get(role)) {
                    is RoleChoice.Model -> c.configId in validConfigs
                    is RoleChoice.Group -> c.groupId in validGroups
                    else -> false
                }
            },
        )
    }
}

/**
 * Extras given when building a model client: [headers] go with every request (client identity, session ID, see [ClientHeaders]);
 * [maxOutputTokens] limits reply length (for connection tests and short Proactive replies), null uses the adapter default (the limit stated in model facts or a default, see [com.wangzan101.mika.core.model.OutputLimit]); [reasoningEffort] is the thinking effort picked for this role;
 * [thinkingTypes] are the thinking types the model list states this model accepts (see [ListedModel.thinkingTypes]), null if not stated;
 * [readTimeoutSeconds] is this config's own read timeout, can be raised for slow local inference (#295), null uses the global default (120 seconds).
 */
data class ClientSetup(
    val headers: Map<String, String> = emptyMap(),
    val maxOutputTokens: Int? = null,
    val reasoningEffort: String? = null,
    val thinkingTypes: List<String>? = null,
    val readTimeoutSeconds: Int? = null,
    val serviceTier: OpenAiServiceTier? = null,
)

/** Result of the "Test and save" trial call (see [ProviderStore.probe]). */
sealed interface ProbeResult {
    /** The model called the trial tool: the API works and it can call tools. */
    data object ToolCalled : ProbeResult
    /** The API works, but the model only replied with text and called no tool: Mika works through tools, so this model can't be the main model. */
    data object NoToolCall : ProbeResult
    /** The request failed; [error] carries the server's error. */
    data class Failed(val error: ModelError) : ProbeResult
}
