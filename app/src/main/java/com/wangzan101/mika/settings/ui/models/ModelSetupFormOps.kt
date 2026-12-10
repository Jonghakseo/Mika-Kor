// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings.ui.models

import com.wangzan101.mika.R
import com.wangzan101.mika.core.model.ApiKeyText
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.KeyPoolManager
import com.wangzan101.mika.core.model.ListFailure
import com.wangzan101.mika.core.model.ModelEndpoint
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.ModelListResult
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.i18n.ErrorReason
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.i18n.uiLocale
import com.wangzan101.mika.settings.ModelOptions
import com.wangzan101.mika.settings.ProbeResult
import com.wangzan101.mika.settings.Provider
import com.wangzan101.mika.settings.ProviderConfig
import com.wangzan101.mika.settings.ProviderPresets
import com.wangzan101.mika.settings.connect
import com.wangzan101.mika.settings.isMainModel
import com.wangzan101.mika.settings.listModels
import com.wangzan101.mika.settings.markTyped
import com.wangzan101.mika.settings.markVerified
import com.wangzan101.mika.settings.probe
import com.wangzan101.mika.settings.providerKeys
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import com.wangzan101.mika.settings.ui.models.ModelSetupViewModel.ProbeOutcome
import com.wangzan101.mika.settings.ui.models.ModelSetupViewModel.Companion.PROBE_TIMEOUT_MS
import com.wangzan101.mika.settings.ui.models.ModelSetupViewModel.Companion.MAX_NAME

// Model settings: add-provider form, test and save, and model probing
fun ModelSetupViewModel.openForm() = _state.update { it.copy(formOpen = true) }

fun ModelSetupViewModel.closeForm() {
    testJob?.cancel()
    _state.update { it.copy(formOpen = false, form = AddForm.of(ProviderPresets.all.first())) }
}

fun ModelSetupViewModel.selectPreset(label: String) {
    val p = AddForm.presetFor(label)
    if (p.label == _state.value.form.preset) return
    val form = _state.value.form
    edit { AddForm.of(p).copy(apiKey = form.apiKey, keyNotice = form.keyNotice) }
}

// After the API type or address changes, the previous "no models listed" no longer counts and the list must be fetched again
fun ModelSetupViewModel.setKind(kind: ProviderConfig.Kind) = edit { it.copy(kind = kind, noList = false) }

fun ModelSetupViewModel.setBaseUrl(url: String) = edit { it.copy(baseUrl = url, noList = false) }

fun ModelSetupViewModel.setAccountId(input: String) {
    val trimmed = input.trim()
    val accountId = when {
        trimmed.contains("/accounts/") -> trimmed.substringAfter("/accounts/").substringBefore("/").trim()
        trimmed.contains("dash.cloudflare.com/") -> trimmed.substringAfter("dash.cloudflare.com/").substringBefore("/").trim()
        else -> trimmed
    }
    val newUrl = if (accountId.isBlank()) {
        "https://api.cloudflare.com/client/v4/accounts/{account_id}/ai/v1"
    } else {
        "https://api.cloudflare.com/client/v4/accounts/$accountId/ai/v1"
    }
    setBaseUrl(newUrl)
}

/** Pasting or editing the key character by character: zero-width characters are removed; line breaks and other characters that can't go into a request header are kept as is and flagged immediately. */
fun ModelSetupViewModel.setApiKey(key: String) {
    val accepted = ApiKeyText.accept(key)
    edit { it.copy(apiKey = accepted.text, keyNotice = accepted.notice) }
}

fun ModelSetupViewModel.setModel(model: String) = edit { it.copy(model = model) }

/** "Enter a model name yourself": when on, shows the model name field; when collapsed, clears what was entered (when no models were listed that field is always there). */
fun ModelSetupViewModel.setManual(on: Boolean) = edit { it.copy(manual = on, model = if (on || it.noList) it.model else "") }

// Truncate by character (code point), so an emoji is never cut in half
fun ModelSetupViewModel.setName(name: String) = edit {
    val n = name.codePointCount(0, name.length)
    it.copy(name = if (n <= MAX_NAME) name else name.substring(0, name.offsetByCodePoints(0, MAX_NAME)))
}

fun ModelSetupViewModel.setNickname(nickname: String) = edit { it.copy(nickname = nicknameInput(nickname)) }

/** When entering a nickname, truncate by character (code point) to [Provider.MAX_NICKNAME]; leading and trailing whitespace is only removed when saving (see [Provider.cleanNickname]). */
internal fun nicknameInput(text: String): String {
    val n = text.codePointCount(0, text.length)
    return if (n <= Provider.MAX_NICKNAME) text else text.substring(0, text.offsetByCodePoints(0, Provider.MAX_NICKNAME))
}

/** The connection details changed: the running test and the last failure reason are discarded. */
internal fun ModelSetupViewModel.edit(change: (AddForm) -> AddForm) {
    testJob?.cancel()
    _state.update { it.copy(form = change(it.form).copy(test = ListState.Idle)) }
}

/**
 * Test and save: if models can be listed, save this provider and the list. If they can't (no list offered, the list API errors, the list is empty):
 * with no model name entered, ask the user to enter one; with one entered, try calling that model, and if it works save anyway (if it fails, give the reason and don't save); [saveWithoutTest] can also save first.
 * When there is already a main model, only list models and send no chat request. With no main model yet (first setup, first provider), pick a candidate: the typed model name if any,
 * otherwise per [ModelOptions.defaultMain], failing that the first chat model (ones marked TTS don't count); have it call a tool once (see [verifyMain]);
 * if it works it becomes the main model; if not, the provider is saved anyway without a main model, the reason is explained and a "Choose main model" entry point is given ([ModelSetupUi.pickToProbe]).
 */
fun ModelSetupViewModel.testAndSave() {
    val f = _state.value.form
    if (!f.canTest) return
    val key = headerKey(f.apiKey) ?: return rejectKey()
    testJob?.cancel()
    _state.update { it.copy(form = it.form.copy(test = ListState.Running), probeNote = null, pickToProbe = null) }
    testJob = scope.launch {
        val baseUrl = Provider.cleanBaseUrl(f.baseUrl) ?: f.baseUrl.trim()
        val typed = f.typedModel
        val listed = listSafely { store.listModels(f.kind, baseUrl, key.ifEmpty { null }, f.sessionHeader) }
        val models = (listed as? ModelListResult.Ok)?.models.orEmpty()
        // Models can't be listed: no list offered, the list API errors, or the list is empty, all treated the same. If a model name was typed, don't get stuck on the list,
        // try calling the typed one directly and save anyway if it works (manual adding works whenever any provider fails to list models); if none was typed, stop here and ask the user to enter one
        var typedProbe: ProbeOutcome? = null
        if (models.isEmpty()) {
            if (typed.isEmpty()) {
                _state.update {
                    it.copy(form = if (listed is ModelListResult.Failed && listed.reason != ListFailure.NotSupported) {
                        it.form.copy(test = ListState.Failed(listMessage(listed)), manual = true)
                    } else it.form.copy(test = ListState.Idle, noList = true))
                }
                return@launch
            }
            val caps = ProviderPresets.forBaseUrl(baseUrl)?.capabilities ?: AddForm.presetFor(f.preset).capabilities
            val outcome = probeModel(f.kind, baseUrl, key.ifEmpty { null }, f.sessionHeader, typed, null, caps, f.exampleKind)
            if (outcome is ProbeOutcome.Failed) {
                _state.update { it.copy(form = it.form.copy(test = ListState.Failed(outcome.message))) }
                return@launch
            }
            typedProbe = outcome
        }
        val saved = try {
            withContext(io) {
                store.connect(
                    f.providerName, f.kind, baseUrl, key, models, f.sessionHeader,
                    verified = setOfNotNull(typed.takeIf { typedProbe != null }),
                    typed = setOfNotNull(typed.takeIf { it.isNotEmpty() && models.none { model -> model.id == it } }),
                    nickname = f.nickname,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(form = it.form.copy(test = ListState.Failed(listFailureText(e)))) }
            return@launch
        }
        var note: String? = null
        if (!store.roles.value.hasMain && typedProbe != null) {
            // The model typed when listing failed was just tried: if it can call tools it becomes the main model, no second try
            if (typedProbe == ProbeOutcome.Passed) {
                val options = ModelOptions.ofProvider(saved, store.list())
                withContext(io) { store.provider(saved.id)?.let { use(ModelRole.Main, it, typed, options) } }
            } else {
                note = tr(R.string.model_saved_no_main, tr(R.string.model_probe_no_tools_pick, typed))
            }
        } else if (!store.roles.value.hasMain) {
            val options = ModelOptions.ofProvider(saved, store.list())
            // If the typed one is listed as unusable by Mika (not in options), don't try it
            val candidate = typed.takeIf { t -> t.isNotBlank() && (models.none { it.id == t } || options.any { it.id == t }) }
                ?: ModelOptions.defaultMain(options, f.familyTokens) ?: options.firstOrNull()?.id
            if (candidate != null) {
                val problem = verifyMain(saved, candidate)
                if (problem == null) {
                    withContext(io) { store.provider(saved.id)?.let { use(ModelRole.Main, it, candidate, options) } }
                } else {
                    note = tr(R.string.model_saved_no_main, problem)
                }
            }
        }
        _state.update {
            snapshot(it.copy(
                form = AddForm.of(ProviderPresets.all.first()), formOpen = false,
                probeNote = note, pickToProbe = saved.id.takeIf { note != null },
            ))
        }
    }
}

/**
 * Save directly without testing: save this provider only from the entered API type, address and key, without listing models or trying a call (see [AddForm.canSaveUntested]).
 * The saved provider carries [Provider.savedUntested], and the provider page offers an entry point to refresh the catalog.
 *
 * When a model name was typed ([AddForm.typedModel]), it is only recorded as typed by hand; it isn't lost on a list refresh even if the list doesn't have it or this provider can't list models.
 *
 * The list argument is an empty list ("listed but nothing there") rather than null: that way "no models listed" together with [Provider.savedUntested]
 * distinguishes the two cases: there really is no list, or listing wasn't attempted this time.
 */
fun ModelSetupViewModel.saveWithoutTest() {
    val f = _state.value.form
    if (!f.canSaveUntested) return
    val key = headerKey(f.apiKey) ?: return rejectKey()
    testJob?.cancel()
    _state.update { it.copy(form = it.form.copy(test = ListState.Running), probeNote = null, pickToProbe = null) }
    testJob = scope.launch {
        val baseUrl = Provider.cleanBaseUrl(f.baseUrl) ?: f.baseUrl.trim()
        val typed = f.typedModel
        try {
            withContext(io) {
                store.connect(
                    f.providerName, f.kind, baseUrl, key.ifEmpty { null }, emptyList(), f.sessionHeader, untested = true,
                    nickname = f.nickname,
                ).also { p -> if (typed.isNotEmpty()) store.markTyped(p.id, typed) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(form = it.form.copy(test = ListState.Failed(listFailureText(e)))) }
            return@launch
        }
        _state.update {
            snapshot(it.copy(
                form = AddForm.of(ProviderPresets.all.first()), formOpen = false,
                probeNote = tr(R.string.model_saved_untested, f.providerName),
            ))
        }
    }
}

/**
 * The key to put in the request header: accepted once more (zero-width removed), leading and trailing whitespace removed. A line break counts as not fitting in a header.
 * Null when it still contains characters that can't go into a header; the caller must not send a request or save.
 */
internal fun ModelSetupViewModel.headerKey(raw: String): String? {
    val accepted = ApiKeyText.accept(raw)
    if (accepted.notice == ApiKeyText.Notice.IllegalCharacters) return null
    val key = accepted.text.trim()
    if (key.isEmpty()) return ""
    val parsed = KeyPoolManager.shared.parseKeys(key)
    return if (parsed.isNotEmpty() && parsed.all { ApiKeyText.isHeaderLegal(it) }) key else null
}

/** The key on the form can't go into a request header: mark it red, stay on the form, send no request. */
internal fun ModelSetupViewModel.rejectKey() {
    _state.update { it.copy(form = it.form.copy(keyNotice = ApiKeyText.Notice.IllegalCharacters, test = ListState.Idle)) }
}

/** List models. If OkHttp still throws on the header value, turn it into a failed result so the exception doesn't escape the coroutine and kill the process. The message doesn't include the raw header. */
internal suspend fun ModelSetupViewModel.listSafely(block: suspend () -> ModelListResult): ModelListResult = try {
    withContext(io) { block() }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    listFailure(e)
}

internal fun ModelSetupViewModel.listFailure(e: Exception): ModelListResult.Failed = when (e) {
    is ModelError.IllegalHeader, is IllegalArgumentException -> ModelListResult.Failed(ListFailure.IllegalKey)
    else -> ModelListResult.Failed(ListFailure.of(e), e.message.orEmpty())
}

internal fun ModelSetupViewModel.listMessage(r: ModelListResult.Failed): String = ModelsCopy.listFailure(r)

/** A human-readable line for failures other than model listing. When the header value is invalid, the raw exception (which may contain the key) is not exposed. */
internal fun ModelSetupViewModel.listFailureText(e: Exception): String = when (e) {
    is ModelError.IllegalHeader, is IllegalArgumentException -> tr(R.string.model_key_illegal_chars)
    else -> e.message.orEmpty()
}

/**
 * 한국향 포크: 「제공업체 응답: …」 자리에 넣을 글자. 서버가 한 말이 있으면 그 말이다. 없으면 HTTP 상태를 적는다
 * (그 자리에 Mika의 문장을 넣으면 제공업체가 한 말처럼 보인다). 상태도 모르면 화면 언어의 사유다.
 * 중국어 화면은 원본처럼 오류가 가진 글자를 쓴다.
 */
internal fun providerSaid(e: ModelError.ModelNotAvailable): String = when {
    e.detail.isNotEmpty() -> e.detail
    e.status != 0 && uiLocale().language != "zh" -> "HTTP ${e.status}"
    else -> ErrorReason.ofModel(e)
}

/**
 * Has [model] call a tool once, through the same model-building path as a real task (same request headers and session ID): a wrong key, a missing header the provider needs,
 * a wrong model name, or a model that can't call tools shows up here instead of at the first task. No answer within [PROBE_TIMEOUT_MS] counts as failure; server errors are passed through as is;
 * when the model isn't found, says which one, with model name examples for the [exampleKind] type of API.
 */
internal suspend fun ModelSetupViewModel.probeModel(
    kind: ProviderConfig.Kind, baseUrl: String, key: String?, sessionHeader: String?,
    model: String, endpoint: ModelEndpoint?, caps: Capabilities, exampleKind: ProviderConfig.Kind,
    providerId: String = "",
): ProbeOutcome {
    val result = try {
        withContext(io) {
            withTimeout(PROBE_TIMEOUT_MS) {
                store.probe(kind, baseUrl, key, sessionHeader, model, endpoint, caps, providerId)
            }
        }
    } catch (e: TimeoutCancellationException) {
        return ProbeOutcome.Failed(tr(R.string.model_probe_timeout, model, (PROBE_TIMEOUT_MS / 1000).toInt()))
    }
    return when (result) {
        ProbeResult.ToolCalled -> ProbeOutcome.Passed
        ProbeResult.NoToolCall -> ProbeOutcome.NoToolCall(model)
        is ProbeResult.Failed -> when (val e = result.error) {
            is ModelError.ModelNotAvailable -> {
                ProbeOutcome.Failed(tr(R.string.model_probe_not_available, model, providerSaid(e)))
            }
            is ModelError.ToolsUnsupported -> ProbeOutcome.Failed(tr(R.string.model_probe_no_tools_pick, model))
            is ModelError.ModelNotFound -> ProbeOutcome.Failed(
                tr(R.string.model_probe_not_found, model, ModelSetupCopy.modelExample(exampleKind)),
            )
            // A problem in the proxy leg: say it's the proxy, not that the model or provider is broken
            is ModelError.Proxy -> ProbeOutcome.Failed(tr(R.string.model_probe_failed, model, proxyReason(e)))
            is ModelError.IllegalHeader -> ProbeOutcome.Failed(tr(R.string.model_key_illegal_chars))
            // 한국향 포크: 모델 오류의 글자는 중국어뿐이라 화면 언어의 사유로 바꾼다
            else -> ProbeOutcome.Failed(tr(R.string.model_probe_failed, model, ErrorReason.ofModel(e)))
        }
    }
}

/**
 * Try calling [model] on an already connected provider: with the stored key and request headers, capabilities from the existing config or preset.
 */
internal suspend fun ModelSetupViewModel.probeSaved(p: Provider, model: String): ProbeOutcome {
    val stored = store.provider(p.id)
        ?: return ProbeOutcome.Failed(tr(R.string.model_probe_not_found, model, ModelSetupCopy.modelExample(p.kind)))
    val options = ModelOptions.ofProvider(stored, store.list())
    val caps = options.firstOrNull { it.id == model }?.capabilities ?: ModelOptions.baseOf(stored)
    val listed = stored.models?.firstOrNull { it.id == model }
    val example = ProviderPresets.forHost(stored.baseUrl)?.kind ?: stored.kind
    return probeModel(
        stored.kind, stored.baseUrl, store.providerKeys(p.id).firstOrNull(), stored.sessionHeader, model, listed?.endpoint, caps, example,
        providerId = stored.id,
    )
}

/**
 * Check before setting the main model: have [model] call a tool once; replying without calling a tool also fails (the main model must be able to call tools).
 * [Provider.verifiedModels] only shows it has replied and isn't grounds for skipping; one that is already the main model isn't tested again.
 * On success it is recorded as verified. Returns the reason for failing, or null on success.
 */
internal suspend fun ModelSetupViewModel.verifyMain(p: Provider, model: String): String? {
    // verifiedModels only shows it has replied (transcription and replies without tools count too), which doesn't prove it can call tools; only one that is already the main model isn't tested again
    if (store.isMainModel(p.id, model)) return null
    return when (val outcome = probeSaved(p, model)) {
        ProbeOutcome.Passed -> {
            withContext(io) { store.markVerified(p.id, model) }
            null
        }
        is ProbeOutcome.NoToolCall -> tr(R.string.model_probe_no_tools_pick, model)
        is ProbeOutcome.Failed -> outcome.message
    }
}

/**
 * For a model name typed on the picker page, vision, light and fallback also try calling that model first (the main model goes through [verifyMain]): a typo shows up here instead of as a failed task.
 * Replying without calling a tool also fails, except for vision (vision doesn't rely on tools). On success (including a vision model that only replies) it is recorded as verified. Returns the reason for failing, or null on success.
 */
internal suspend fun ModelSetupViewModel.verifyTyped(p: Provider, model: String, role: ModelRole): String? =
    when (val outcome = probeSaved(p, model)) {
        ProbeOutcome.Passed -> {
            withContext(io) { store.markVerified(p.id, model) }
            null
        }
        is ProbeOutcome.NoToolCall -> if (role == ModelRole.Vision) {
            withContext(io) { store.markVerified(p.id, model) }
            null
        } else tr(R.string.model_probe_no_tools_pick, model)
        is ProbeOutcome.Failed -> outcome.message
    }
