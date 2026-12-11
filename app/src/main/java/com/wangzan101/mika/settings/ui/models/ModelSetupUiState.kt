// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings.ui.models

import com.wangzan101.mika.R
import com.wangzan101.mika.core.model.chatgpt.signInWithChatGpt
import com.wangzan101.mika.core.model.ApiKeyText
import com.wangzan101.mika.core.model.ModelGroup
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.net.LocalHosts
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.settings.ModelOption
import com.wangzan101.mika.settings.ModelOptions
import com.wangzan101.mika.settings.Provider
import com.wangzan101.mika.settings.ProviderConfig
import com.wangzan101.mika.settings.ProviderConnection
import com.wangzan101.mika.settings.ProviderPreset
import com.wangzan101.mika.settings.ProviderPresets
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.RoleChoice
import com.wangzan101.mika.settings.RoleChoices
import com.wangzan101.mika.settings.SignInTarget
import com.wangzan101.mika.settings.configFor
import com.wangzan101.mika.settings.markVerified
import com.wangzan101.mika.settings.openRouterAccount
import com.wangzan101.mika.settings.rememberModels
import com.wangzan101.mika.voice.SpeechChoice
import com.wangzan101.mika.voice.SystemCapability
import com.wangzan101.mika.voice.model.VoiceCatalogSnapshot

/** Progress of listing models ("Test and save" or refreshing one provider). */
sealed interface ListState {
    data object Idle : ListState
    data object Running : ListState
    data class Failed(val message: String) : ListState
}

/** The account signed in with ChatGPT: [email] comes from the checked ID token (may be empty); [signedIn] is false after signing out. */
data class ChatGptAccount(val email: String, val signedIn: Boolean)

/**
 * The providers besides ChatGPT that sign in with an account: xAI / Grok uses a device code (short code checked in the browser), OpenRouter uses the official PKCE authorization (key exchanged at a local callback).
 * ChatGPT sign-in has its own flow (see [ModelSetupViewModel.signInWithChatGpt]) and sits alongside them in the UI.
 */
enum class AccountProvider(val target: SignInTarget) {
    Xai(SignInTarget.Xai), OpenRouter(SignInTarget.OpenRouter);

    companion object {
        fun of(target: SignInTarget): AccountProvider? = entries.firstOrNull { it.target == target }
    }
}

/** The account of one account sign-in. [label] is the human-readable account name (email etc., may be empty); [signedIn] is false after signing out. Null when this provider doesn't exist. */
data class SubscriptionAccount(val label: String, val signedIn: Boolean)

/**
 * The account sign-in in progress or just failed. [provider] is null when not signing in and nothing failed.
 * For device-code sign-in, [userCode] is the short code shown to the user, [openUrl] the verification page with a checked host, [expiresAtMs] when the short code expires.
 */
data class AccountSignInUi(
    val provider: AccountProvider? = null,
    val running: Boolean = false,
    val userCode: String = "",
    val openUrl: String = "",
    val expiresAtMs: Long = 0,
    val failure: String? = null,
)

/**
 * System capabilities needed for account sign-in: opening the authorization page in the browser, returning to Mika after sign-in, and the web page shown in the browser once the local callback is received.
 * Supplied by the UI (needs a Context); not supplied in tests, so sign-in isn't possible there.
 */
interface SignInBrowser {
    fun open(url: String)
    fun returnToApp()
    /** The web page returned to the browser after the callback is handled: a null [failure] means sign-in succeeded, otherwise it is the failure reason (the same sentence as in the UI). */
    fun page(failure: String?): String
}

/** Validates the provider API address: returns a hint when it is empty, the protocol isn't http/https, the Cloudflare account is missing, or the format is invalid. */
internal fun baseUrlProblem(raw: String): String? {
    val trimmed = raw.trim()
    return when {
        trimmed.isEmpty() -> tr(R.string.model_need_url)
        !trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true) ->
            tr(R.string.model_url_scheme)
        trimmed.contains("{account_id}") -> tr(R.string.model_url_account_id)
        Provider.cleanBaseUrl(trimmed) == null -> tr(R.string.provider_url_invalid)
        else -> null
    }
}

/**
 * The "Add provider" form. When [noList] is true the last test listed no models, and [model] can be filled in to continue configuring.
 * When [manual] is true the typed model name is shown too. [name] is the custom provider's name (only for custom, optional, see [providerName]).
 */
data class AddForm(
    val preset: String,
    val kind: ProviderConfig.Kind,
    val baseUrl: String,
    val apiKey: String,
    /**
     * Notice from the latest key edit: zero-width characters were removed, or characters that can't go into a request header remain (including line breaks).
     * With [ApiKeyText.Notice.IllegalCharacters] it can neither be tested nor saved.
     */
    val keyNotice: ApiKeyText.Notice = ApiKeyText.Notice.None,
    val test: ListState = ListState.Idle,
    val model: String = "",
    val noList: Boolean = false,
    val name: String = "",
    val manual: Boolean = false,
    val nickname: String = "",
) {
    /** Shows the "Model name" field: no models were listed, or the user wants to type one. */
    val showModel: Boolean get() = noList || manual

    /** The typed model name; doesn't count when that field isn't shown. */
    val typedModel: String get() = if (showModel) model.trim() else ""

    val isCloudflare: Boolean get() = preset == "Cloudflare Workers AI"

    val accountId: String
        get() = if (baseUrl.contains("/accounts/") && !baseUrl.contains("{account_id}")) {
            baseUrl.substringAfter("/accounts/").substringBefore("/").trim()
        } else ""

    val isCustom: Boolean get() = preset == ProviderPresets.custom.label

    /** A service running on the user's own machine (see [ProviderPreset.selfHosted]): the address is prefilled with the local default port and must be changeable to that machine's. */
    val isSelfHosted: Boolean get() = presetFor(preset).selfHosted

    /** The address must be entered or changed by the user: custom, a self-run service, or a preset whose address has parameters. Cloudflare shows a separate Account ID input. */
    val urlEditable: Boolean get() = (isCustom || isSelfHosted || presetFor(preset).urlEditable) && !isCloudflare

    val urlProblem: String?
        get() = baseUrlProblem(baseUrl)

    /** A plain http address that isn't local or on the local network: warn once, don't block (see [LocalHosts]). */
    val unencryptedWarning: String?
        get() = if (urlProblem == null && LocalHosts.unencryptedRemote(baseUrl)) tr(R.string.model_url_unencrypted) else null

    /** Self-run services and custom OpenAI-compatible APIs (mostly local services) may leave the key blank; all others need one. */
    val keyRequired: Boolean get() = !isSelfHosted && !(isCustom && kind == ProviderConfig.Kind.OpenAiCompat)

    /** The key still has characters that can't go into a request header: neither save action may send a request or store the key. */
    val keyRejected: Boolean get() = keyNotice == ApiKeyText.Notice.IllegalCharacters

    val canTest: Boolean get() =
        urlProblem == null && !keyRejected && (!keyRequired || apiKey.isNotBlank()) && test != ListState.Running && (!noList || model.isNotBlank())

    /** Can be saved without testing: the address format is valid, a key is present where one is needed, and the key fits in a request header. Unlike [canTest], it ignores test progress and doesn't require a model name. */
    val canSaveUntested: Boolean get() =
        urlProblem == null && !keyRejected && (!keyRequired || apiKey.isNotBlank()) && test != ListState.Running

    /** The custom entry is some provider's official address (the host name matches, see [ProviderPresets.forHost]): suggest switching to that preset. */
    val suggestedPreset: ProviderPreset? get() = if (isCustom && urlProblem == null) ProviderPresets.forHost(baseUrl) else null

    /** The address is exactly [suggestedPreset]'s address, but the selected API type differs from its: calls will certainly fail like this. */
    val presetKindMismatch: Boolean
        get() = suggestedPreset?.let { s -> ProviderPresets.forBaseUrl(baseUrl.trim()) == s && kind != s.kind } == true

    /** Which API type the model name examples follow: the matching preset if the address matches one, otherwise the selected API type. */
    val exampleKind: ProviderConfig.Kind get() = suggestedPreset?.kind ?: kind

    val defaultName: String
        get() = when {
            isCloudflare && accountId.isNotBlank() -> {
                val shortId = if (accountId.length >= 8) "${accountId.take(4)}…${accountId.takeLast(4)}" else accountId
                "$preset ($shortId)"
            }
            else -> ProviderConnection.nameForUrl(baseUrl)
        }

    /**
     * The name used when saving as a provider: a preset uses the preset name, custom uses the entered name, or [defaultName] if none was entered.
     * Providers are grouped by API type, address and name, so the same address under different names is two providers (for example two keys for the same relay).
     */
    val providerName: String
        get() = when {
            isCustom -> name.trim().ifEmpty { defaultName }
            isCloudflare -> name.trim().ifEmpty { defaultName }
            else -> preset
        }

    /** The request header name this provider uses for the session ID: the one declared by the selected preset; if a custom address matches a preset, that preset's is used too. */
    val sessionHeader: String? get() = presetFor(preset).sessionHeader ?: ProviderPresets.forBaseUrl(baseUrl.trim())?.sessionHeader

    /** Words in this provider's own model names (see [ProviderPreset.familyTokens]): those given by the selected preset, otherwise from the preset matching the address. */
    val familyTokens: List<String> get() = presetFor(preset).familyTokens.ifEmpty { ModelOptions.familyOf(baseUrl) }

    companion object {
        fun of(p: ProviderPreset) = AddForm(p.label, p.kind, p.baseUrl, "")
        fun presetFor(label: String): ProviderPreset = ProviderPresets.all.firstOrNull { it.label == label } ?: ProviderPresets.custom
    }
}

/**
 * All state shared by "Set up a model" (during setup) and Settings › Model: connected providers, the add-provider form, the three roles.
 * [providers], [configs], [roles] are snapshots of [ProviderStore], [keyed] is the ids of providers with a stored key;
 * [listing] is each provider's list refresh progress (by provider id).
 */
data class ModelSetupUi(
    val form: AddForm,
    val formOpen: Boolean = false,
    val providers: List<Provider> = emptyList(),
    val configs: List<ProviderConfig> = emptyList(),
    val roles: RoleChoices = RoleChoices(),
    val groups: List<ModelGroup> = emptyList(),
    val keyed: Set<String> = emptySet(),
    val providerKeyMap: Map<String, List<String>> = emptyMap(),
    /** Keys in each provider's pool that the upstream rejected (401/403) and that no longer take part in the rotation in this run, by provider id. */
    val rejectedProviderKeys: Map<String, Set<String>> = emptyMap(),
    val listing: Map<String, ListState> = emptyMap(),
    /** The ChatGPT provider's account; null when that provider doesn't exist. */
    val chatGptAccount: ChatGptAccount? = null,
    /** Progress of signing in with ChatGPT. */
    val chatGptSignIn: ListState = ListState.Idle,
    /** After the first successful sign-in, explains once "You're using your ChatGPT plan"; tapping "Got it" closes it. */
    val chatGptWelcome: Boolean = false,
    /** On sign-out, ChatGPT's side didn't confirm the sign-out (the local token has been cleared). */
    val chatGptRevokeUnconfirmed: Boolean = false,
    /** The connected Grok subscription; null when that provider doesn't exist. */
    val xaiAccount: SubscriptionAccount? = null,
    /** The provider connected through OpenRouter account authorization; null when there is none. */
    val openRouterAccount: SubscriptionAccount? = null,
    /** Sign-in progress for xAI and OpenRouter. */
    val accountSignIn: AccountSignInUi = AccountSignInUi(),
    /** The id of the provider just signed in with an account: the UI opens its details page (see the account and models, set the main model), and it is cleared once opened. */
    val signedInProvider: String? = null,
    /**
     * Explanation when a provider is saved: there is no main model yet and the recommended one didn't pass the trial call (see [ModelSetupViewModel.testAndSave]),
     * or this provider was saved without testing (see [ModelSetupViewModel.saveWithoutTest]). Cleared when a main model is picked.
     */
    val probeNote: String? = null,
    /** The id of the provider just saved whose recommended model didn't pass the trial call: the UI offers a "Choose main model" entry point; cleared once one is picked. */
    val pickToProbe: String? = null,
    /**
     * Progress of saving a model from the picker page or the "Use as" sheet, by provider id. Setting the main model needs a trial call first (see [ModelSetupViewModel.pick]),
     * during which it is [ListState.Running]; on failure it is [ListState.Failed].
     */
    val manualPick: Map<String, ListState> = emptyMap(),
    /** Test progress on the provider page, by provider id and model name. */
    val retest: Map<Pair<String, String>, ListState> = emptyMap(),
    /** The current speech-to-text choice, and this phone's built-in recognition capability (for the role card and the picker page). */
    val speech: SpeechChoice = SpeechChoice.Auto,
    val systemSpeech: SystemCapability = SystemCapability(available = false, onDevice = false),
    /** The voice catalog after migration; null means the old settings are still used. */
    val sttCatalog: VoiceCatalogSnapshot? = null,
    /** The id of the provider whose trial transcription of a short recording is running; null when none. */
    val speechTesting: String? = null,
) {
    /** The form is always expanded when there are no providers yet. */
    val showForm: Boolean get() = formOpen || providers.isEmpty()

    /** "Next" is available once a main model is picked. */
    val canNext: Boolean get() = roles.hasMain

    /** The config this role actually uses (for "Use main model", the main model's; for a group, the first enabled member). */
    fun configFor(role: ModelRole): ProviderConfig? =
        (roles.resolveConfig(role) ?: groups.firstOrNull { it.id == roles.resolveGroup(role) }?.enabledMembers?.firstOrNull()?.configId)
            ?.let { id -> configs.firstOrNull { it.id == id } }

    /** The config for a config id; used by group members and the picker page. */
    fun configOf(id: String): ProviderConfig? = configs.firstOrNull { it.id == id }

    /** Whether a group can be used for this role (the main model requires every member to support tools, vision requires at least one that can see images). */
    fun usable(group: ModelGroup, role: ModelRole): Boolean =
        group.usableFor(role) { id -> configOf(id)?.capabilities }

    fun providerOf(cfg: ProviderConfig): Provider? = providers.firstOrNull { it.id == cfg.providerId }

    /** Models selectable for chat roles. Provider details also show TTS models. */
    fun options(p: Provider): List<ModelOption> = ModelOptions.ofProvider(p, configs)

    /** All of a provider's models, the ones in use first, the rest in their original order. */
    fun sortedOptions(p: Provider): List<ModelOption> = ModelOptions.ofProvider(p, configs, includeTts = true)
        .sortedBy { if (rolesOf(p.id, it.id).isNotEmpty()) 0 else 1 }

    /** The roles actually using this model (including those following via "Use main model"), in the order main, vision, light. */
    fun rolesOf(providerId: String, model: String): List<ModelRole> =
        ModelRole.entries.filter { role -> configFor(role)?.let { it.providerId == providerId && it.model == model } == true }

    /** The roles actually using this provider. */
    fun rolesOf(p: Provider): List<ModelRole> = ModelRole.entries.filter { configFor(it)?.providerId == p.id }

    /** Chat models this provider is currently used for, including each role's fallbacks. */
    fun usedChatModels(p: Provider): List<String> =
        roles.referenced.mapNotNull { id -> configs.firstOrNull { it.id == id && it.providerId == p.id }?.model }
            .distinct().filter { it.isNotBlank() }

    /** Typed models in use that have no model list and aren't verified. */
    fun unverified(p: Provider): List<String> = usedChatModels(p).filter(p::untested)

    /**
     * This provider was saved directly without testing (see [ModelSetupViewModel.saveWithoutTest]): it has neither listed models nor had any model pass a trial call.
     * The provider page uses this to say "not tested yet" rather than the generic "No model list", which would be wrong for it.
     * It no longer counts once models have been listed or a trial call has passed (see [ProviderStore.rememberModels], [ProviderStore.markVerified]).
     */
    fun untested(p: Provider): Boolean = p.savedUntested

    /** This account-sign-in provider has been signed out (ChatGPT's and xAI's tokens cleared, OpenRouter's key deleted). */
    fun signedOut(p: Provider): Boolean = when {
        p.kind == ProviderConfig.Kind.ChatGpt -> chatGptAccount?.signedIn != true
        p.kind == ProviderConfig.Kind.Xai -> xaiAccount?.signedIn != true
        p.signIn != null -> p.id !in keyed
        else -> false
    }

    /** Whether this role explicitly picked this model ("Use main model" doesn't count). */
    fun picked(role: ModelRole, providerId: String, model: String): Boolean {
        val id = (roles[role] as? RoleChoice.Model)?.configId ?: return false
        return configs.firstOrNull { it.id == id }?.let { it.providerId == providerId && it.model == model } == true
    }
}
