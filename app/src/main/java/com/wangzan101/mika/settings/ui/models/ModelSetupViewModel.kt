// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings.ui.models

import com.wangzan101.mika.settings.ChatGptSignIns
import com.wangzan101.mika.settings.ProviderPresets
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.SignInTarget
import com.wangzan101.mika.settings.accountSession
import com.wangzan101.mika.settings.chatGptProvider
import com.wangzan101.mika.settings.chatGptSession
import com.wangzan101.mika.settings.hasKey
import com.wangzan101.mika.settings.openRouterAccount
import com.wangzan101.mika.settings.providerKeys
import com.wangzan101.mika.settings.rejectedProviderKeys
import com.wangzan101.mika.settings.xaiProvider
import com.wangzan101.mika.voice.SpeechChoice
import com.wangzan101.mika.voice.SpeechSettings
import com.wangzan101.mika.voice.SystemCapability
import com.wangzan101.mika.voice.model.SttSelectionController
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * State and actions for configuring models. When adding a provider, "Test and save" saves it once models are listed; if there is no main model yet, the recommended one then gets a trial call and becomes the main model only if it works.
 * Changing the provider, address or key discards the test in progress. Roles: picked from the models remembered for all connected providers; the main model must pass a trial call first
 * (ones that passed before aren't tried again), vision, light and fallback take effect once picked; vision also offers "Use main model" and "None", light offers "Use main model".
 * Shared by first setup and Settings › Model.
 */
class ModelSetupViewModel(
    internal val store: ProviderStore,
    internal val scope: CoroutineScope,
    internal val io: CoroutineDispatcher = Dispatchers.IO,
    internal val browser: SignInBrowser? = null,
    /** Where sign-in runs: the UI passes the app-wide one (survives going to the background and UI recreation, with a foreground service meanwhile); tests use [scope]. */
    internal val signIns: ChatGptSignIns = ChatGptSignIns(scope),
    /** The speech-to-text choice; tests and the setup flow don't pass it, so the card doesn't appear. */
    internal val speech: SpeechSettings? = null,
    internal val systemSpeech: () -> SystemCapability = { SystemCapability(available = false, onDevice = false) },
    internal val stt: SttSelectionController? = null,
    /** Account management of the unified voice catalog: when deleting a provider, voice models that depend on it are cleared too; tests and the setup flow may omit it. */
    internal val voiceAccounts: com.wangzan101.mika.voice.model.VoiceAccountManager? = null,
) {
    internal val _state = MutableStateFlow(snapshot(ModelSetupUi(AddForm.of(ProviderPresets.all.first()))))
    val state: StateFlow<ModelSetupUi> = _state.asStateFlow()

    internal val _speechProbe = MutableStateFlow<Map<String, String>>(emptyMap())

    /** Provider id -> reason the trial transcription failed when its speech model was picked (using existing wording); cleared on a successful pick or when picking again. */
    val speechProbe: StateFlow<Map<String, String>> = _speechProbe.asStateFlow()

    internal var testJob: Job? = null
    internal val refreshJobs = mutableMapOf<String, Job>()

    init {
        // Follow along when storage is changed elsewhere (developer options etc.)
        scope.launch { merge(store.providers, store.configs, store.roles, store.groups, store.rejectedProviderKeys).collect { sync() } }
        speech?.let { s -> scope.launch { s.choice.collect { sync() } } }
        stt?.let { controller -> scope.launch { controller.catalog.state.collect { sync() } } }
        // Sign-in ended elsewhere (cancelled from the notification) or started before the UI was recreated: follow its progress
        scope.launch {
            signIns.running.collect { running ->
                val prompt = signIns.devicePrompt
                val target = signIns.target
                _state.update {
                    when {
                        running && target == SignInTarget.ChatGpt && it.chatGptSignIn == ListState.Idle ->
                            it.copy(chatGptSignIn = ListState.Running)
                        !running && it.chatGptSignIn == ListState.Running -> snapshot(it.copy(chatGptSignIn = ListState.Idle))
                        running && AccountProvider.of(target) != null -> it.copy(
                            accountSignIn = it.accountSignIn.copy(
                                provider = AccountProvider.of(target),
                                running = true,
                                userCode = prompt?.userCode ?: it.accountSignIn.userCode,
                                openUrl = prompt?.openUrl ?: it.accountSignIn.openUrl,
                                expiresAtMs = prompt?.expiresAtMs ?: it.accountSignIn.expiresAtMs,
                            ),
                        )
                        !running && it.accountSignIn.running -> snapshot(it.copy(accountSignIn = AccountSignInUi()))
                        else -> it
                    }
                }
            }
        }
        // The device code's short code may arrive only after the UI is recreated
        scope.launch {
            signIns.device.collect { prompt ->
                if (prompt == null) return@collect
                val provider = AccountProvider.of(signIns.target) ?: return@collect
                _state.update {
                    it.copy(accountSignIn = it.accountSignIn.copy(
                        provider = provider, running = true,
                        userCode = prompt.userCode, openUrl = prompt.openUrl, expiresAtMs = prompt.expiresAtMs,
                    ))
                }
            }
        }
        // Hand the account sign-in result to the current UI (the sign-in may have been started by the UI before recreation)
        scope.launch {
            signIns.outcome.collect { o ->
                if (o == null) return@collect
                val provider = AccountProvider.of(o.target) ?: return@collect
                _state.update {
                    if (o.providerId != null) snapshot(it.copy(accountSignIn = AccountSignInUi(), formOpen = false, signedInProvider = o.providerId))
                    else it.copy(accountSignIn = AccountSignInUi(provider = provider, failure = o.failure))
                }
                signIns.consumeOutcome(o)
            }
        }
    }

    internal fun snapshot(ui: ModelSetupUi): ModelSetupUi {
        val providers = store.providers.value
        return ui.copy(
            providers = providers, configs = store.configs.value, roles = store.roles.value, groups = store.groups.value,
            keyed = providers.filter { store.hasKey(it.id) }.map { it.id }.toSet(),
            providerKeyMap = providers.associate { it.id to store.providerKeys(it.id) },
            rejectedProviderKeys = store.rejectedProviderKeys.value,
            chatGptAccount = store.chatGptProvider()?.let { p ->
                store.chatGptSession(p.id).let { ChatGptAccount(it?.email.orEmpty(), it?.signedIn == true) }
            },
            xaiAccount = store.xaiProvider()?.let { p ->
                store.accountSession(p.id).let { SubscriptionAccount(it?.label.orEmpty(), it?.signedIn == true) }
            },
            openRouterAccount = store.openRouterAccount()?.let { p -> SubscriptionAccount("", store.hasKey(p.id)) },
            speech = speech?.choice?.value ?: SpeechChoice.Auto,
            systemSpeech = systemSpeech(),
            sttCatalog = stt?.takeIf { it.migrated }?.catalog?.state?.value,
        )
    }

    internal fun sync() = _state.update(::snapshot)

    // ---------- Add provider ----------

    /**
     * Result of a trial call: passed, [model] didn't call a tool, failed ([message] is the human-readable reason).
     */
    internal sealed interface ProbeOutcome {
        data object Passed : ProbeOutcome
        data class NoToolCall(val model: String) : ProbeOutcome
        data class Failed(val message: String) : ProbeOutcome
    }

    companion object {
        /** How long a trial call of a user-specified model waits at most. */
        const val PROBE_TIMEOUT_MS = 20_000L

        /** Maximum number of characters in a custom provider's name (fits on one row of the provider list). */
        const val MAX_NAME = 32
    }
}
