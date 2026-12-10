// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.mcp.ui

import com.wangzan101.mika.core.cap.mcp.McpCatalog
import com.wangzan101.mika.core.cap.mcp.McpPreset
import com.wangzan101.mika.settings.McpServerConfig
import com.wangzan101.mika.settings.McpServerStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Connection stages of guided setup. State machine for catalog browsing and connection orchestration; the UI only reads this state and does not assemble URL/header/argv itself. */
sealed interface McpConnectStage {
    /** Browsing the catalog (or no preset open). */
    data object Browsing : McpConnectStage

    /** A preset is open: filling fields / authorizing / confirming the stdio package / waiting for the connection. */
    data class Form(
        val preset: McpPreset,
        val values: Map<String, String>,
        val secretValues: Map<String, String>,
        val connecting: Boolean,
        val needsPackageConsent: Boolean,
        val error: String?,
    ) : McpConnectStage

    /** Connected and enabled; tools come from the real tool catalog. */
    data class Connected(val config: McpServerConfig, val tools: List<String>) : McpConnectStage
}

/**
 * Orchestrates catalog presets into the existing connection path of [McpServerStore]: fill fields -> (authorize/confirm package when needed) -> connect and read tools.
 * Secrets go only through the store's encrypted storage and never into any log or plain config outside this state.
 */
class McpConnectorState(
    private val store: McpServerStore,
    private val catalog: McpCatalog,
    private val scope: CoroutineScope,
) {
    private val _stage = MutableStateFlow<McpConnectStage>(McpConnectStage.Browsing)
    val stage: StateFlow<McpConnectStage> = _stage.asStateFlow()

    /** Connection/authorization job in progress; tests wait for it to settle with join, the UI aborts it with [cancel]. */
    internal var inFlight: Job? = null
        private set

    /** Opens a preset, showing only the fields it declares; stdio with a package not yet confirmed goes into pending confirmation. Reopening the same preset keeps the unsubmitted non-secret draft and discards the secret draft. */
    fun openPreset(id: String) {
        cancel()
        val preset = catalog.presets.find { it.id == id } ?: return
        val needsConsent = preset.packageSpec?.let { !store.packageAccepted(it) } == true
        val existing = _stage.value as? McpConnectStage.Form
        val savedValues = store.servers.value.firstOrNull { it.presetId == id }?.fieldValues.orEmpty()
        _stage.value = if (existing?.preset?.id == id) {
            existing.copy(connecting = false, error = null, needsPackageConsent = needsConsent, secretValues = emptyMap())
        } else {
            McpConnectStage.Form(
                preset = preset,
                values = savedValues,
                secretValues = emptyMap(),
                connecting = false,
                needsPackageConsent = needsConsent,
                error = null,
            )
        }
    }

    /** Updates a field: secret fields and plain fields are stored separately; secrets never go into plain config. */
    fun updateField(id: String, value: String) {
        val form = _stage.value as? McpConnectStage.Form ?: return
        val isSecret = form.preset.fields.any { it.id == id && it.secret }
        _stage.value = if (isSecret) {
            form.copy(secretValues = form.secretValues + (id to value), error = null)
        } else {
            form.copy(values = form.values + (id to value), error = null)
        }
    }

    /** Continues connecting after the stdio package (name + exact version + source) is confirmed. */
    fun confirmPackage() {
        val form = _stage.value as? McpConnectStage.Form ?: return
        form.preset.packageSpec?.let { store.acceptPackage(it) }
        _stage.value = form.copy(needsPackageConsent = false, error = null)
        connect()
    }

    /** Connection entry point for no auth / API Key / stdio (package confirmed). OAuth uses [authorize]. */
    fun connect() {
        val form = _stage.value as? McpConnectStage.Form ?: return
        val preset = form.preset
        val spec = preset.packageSpec
        if (spec != null && !store.packageAccepted(spec)) {
            _stage.value = form.copy(needsPackageConsent = true, error = null)
            return
        }
        launch(form) {
            store.connectPreset(preset.id, form.values, form.secretValues).fold(
                onSuccess = { result ->
                    val saved = store.servers.value.firstOrNull { it.presetId == preset.id }
                    if (saved != null) {
                        McpConnectStage.Connected(saved, result.tools)
                    } else {
                        store.presetConfig(preset.id, form.values).fold(
                            onSuccess = { config -> McpConnectStage.Connected(config, result.tools) },
                            onFailure = { form.copy(connecting = false, error = it.message) },
                        )
                    }
                },
                onFailure = { form.copy(connecting = false, error = it.message) },
            )
        }
    }

    /** OAuth: after saving the config, runs the existing discovery/registration/PKCE flow; once the callback gets a token, reads the tool catalog automatically. Retry/reauthorize reuses the same config id and creates no duplicate entries. */
    fun authorize(openBrowser: (String) -> Unit) {
        val form = _stage.value as? McpConnectStage.Form ?: return
        val preset = form.preset
        launch(form) {
            val config = store.presetConfig(preset.id, form.values).getOrElse {
                return@launch form.copy(connecting = false, error = it.message)
            }
            val saved = store.savePreset(config).getOrElse {
                return@launch form.copy(connecting = false, error = it.message)
            }
            store.authorize(saved, openBrowser).getOrElse {
                store.setEnabled(saved.id, false)
                return@launch form.copy(connecting = false, error = it.message)
            }
            store.test(saved).fold(
                onSuccess = { McpConnectStage.Connected(saved, it.tools) },
                onFailure = {
                    store.setEnabled(saved.id, false)
                    form.copy(connecting = false, error = it.message)
                },
            )
        }
    }

    /** Retry after a failure: uses the original preset's current fields and confirmation state. */
    fun retry() = connect()

    /**
     * Replaces secrets only for fields that are non-empty in [secrets]; an empty value keeps the existing secret. Writes only to encrypted storage, never to plain config.
     * Fields not declared in the preset snapshot are ignored, so that arbitrary keys can't be written as secrets.
     */
    fun replaceSecrets(config: McpServerConfig, secrets: Map<String, String>) {
        val declared = config.presetSnapshot?.fields?.filter { it.secret }?.map { it.id }?.toSet()
        secrets.forEach { (fieldId, value) ->
            if (value.isNotBlank() && (declared == null || fieldId in declared)) {
                store.setSecret(config.id, fieldId, value)
            }
        }
    }

    /** Cancels the connection/download in progress; the draft (non-secret input) is kept in Form. */
    fun cancel() {
        inFlight?.cancel()
        inFlight = null
        val form = _stage.value as? McpConnectStage.Form ?: return
        if (form.connecting) _stage.value = form.copy(connecting = false)
    }

    /** Back to catalog browsing. */
    fun close() {
        cancel()
        _stage.value = McpConnectStage.Browsing
    }

    private fun launch(form: McpConnectStage.Form, block: suspend () -> McpConnectStage) {
        if (form.connecting || inFlight?.isActive == true) return
        inFlight = scope.launch {
            _stage.value = form.copy(connecting = true, error = null)
            val result = try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Pre-check errors such as missing required fields are also shown as a failure state instead of bubbling up into a crash.
                form.copy(connecting = false, error = e.message ?: e.javaClass.simpleName)
            }
            _stage.value = if (result is McpConnectStage.Form) {
                // Fields stay editable while connecting; when it settles, bring back the current draft (non-secret values + secret values + package confirmation state), and don't overwrite edits with the stale snapshot from the moment of the tap.
                val current = _stage.value as? McpConnectStage.Form
                result.copy(
                    values = current?.values ?: result.values,
                    secretValues = current?.secretValues ?: result.secretValues,
                    needsPackageConsent = current?.needsPackageConsent ?: result.needsPackageConsent,
                )
            } else {
                result
            }
        }
    }
}
