// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.AppLanguage
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.settings.VoiceSettings
import com.wangzan101.mika.ui.components.ActionSheet
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.SheetAction
import com.wangzan101.mika.ui.components.SheetTrailing
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.voice.SystemTtsDiscovery
import com.wangzan101.mika.voice.SystemTtsEngineInfo
import com.wangzan101.mika.voice.SystemTtsVoiceInfo
import com.wangzan101.mika.voice.model.TtsSelectionController
import com.wangzan101.mika.voice.model.VoiceModelEnvironment
import java.util.Locale

/**
 * Switch the engine used by system read-aloud: first write the engine into the catalog, and only once that succeeds reset the voice to the default (a voice name is valid only within one engine);
 * when the write fails, both engine and voice stay as they were. Choosing the current engine again leaves the voice alone.
 */
internal fun chooseSystemTtsEngine(tts: TtsSelectionController, settings: VoiceSettings, engine: String): Boolean {
    val changed = try {
        tts.setSystemEngine(engine)
    } catch (e: Exception) {
        // Catalog cannot be read or written (the checks of VoiceCatalogStore.commit) or system read-aloud is not registered: change nothing
        return false
    }
    if (changed) settings.setVoice("")
    return changed
}

/** Text of each item in the engine panel: engines with the same name get their package name appended, so one can tell which is which. */
internal fun engineLabels(engines: List<SystemTtsEngineInfo>): Map<String, String> {
    val duplicated = engines.groupBy { it.label }.filterValues { it.size > 1 }.keys
    return engines.associate { it.packageName to if (it.label in duplicated) "${it.label} (${it.packageName})" else it.label }
}

/**
 * The "Engine" and "Voice" rows of the built-in system read-aloud. Engine lists the speech synthesis engines registered on the phone, voice lists the installed voices of the chosen engine,
 * both looked up in the background; when nothing is found only "Default" is offered. Rows and panels only use the names given by public APIs, and no vendor's engine gets special handling.
 * When [onAudition] is given, each item in the voice panel has a preview button; playback belongs to the caller, and when the panel closes [onVoicesClosed] is called so it stops.
 */
@Composable
internal fun SystemTtsRows(
    voiceModels: VoiceModelEnvironment,
    settings: VoiceSettings,
    onChanged: () -> Unit,
    onAudition: ((SystemTtsVoiceInfo) -> Unit)? = null,
    auditioningVoice: String? = null,
    onVoicesClosed: () -> Unit = {},
) {
    val context = LocalContext.current
    val state by settings.state.collectAsState()
    val catalog by voiceModels.catalog.state.collectAsState()
    val engine = remember(catalog) { voiceModels.tts.systemEngine() }
    val engines by produceState(emptyList<SystemTtsEngineInfo>()) { value = SystemTtsDiscovery.engines(context) }
    val voices by produceState<List<SystemTtsVoiceInfo>?>(null, engine) {
        value = null
        val preferred = AppLanguage.resolved(context).speechTag?.let(Locale::forLanguageTag) ?: Locale.getDefault()
        value = SystemTtsDiscovery.voices(context, engine, preferred)
    }
    var enginesOpen by remember { mutableStateOf(false) }
    var voicesOpen by remember { mutableStateOf(false) }
    val labels = engineLabels(engines)

    ListRow(
        null, tr(R.string.voice_tts_engine), first = true, onClick = { enginesOpen = true },
        modifier = Modifier.testTag("tts-engine"),
    ) {
        RowValue(if (engine.isBlank()) tr(R.string.voice_engine_default) else labels[engine] ?: engine)
        RowChevron()
    }
    if (enginesOpen) {
        val actions = listOf(SheetAction(tr(R.string.voice_engine_default)) {
            if (chooseSystemTtsEngine(voiceModels.tts, settings, "")) onChanged()
        }) + engines.map { info ->
            SheetAction(labels[info.packageName] ?: info.label) {
                if (chooseSystemTtsEngine(voiceModels.tts, settings, info.packageName)) onChanged()
            }
        }
        ActionSheet(tr(R.string.voice_tts_engine), actions) { enginesOpen = false }
    }

    val current = voices?.firstOrNull { it.name == state.voice }
    ListRow(null, tr(R.string.voice_voice), onClick = { voicesOpen = true }, modifier = Modifier.testTag("tts-voice")) {
        RowValue(if (state.voice.isBlank()) tr(R.string.voice_voice_default) else current?.displayName ?: state.voice)
        RowChevron()
    }
    if (voicesOpen) {
        val actions = listOf(SheetAction(tr(R.string.voice_voice_default), searchable = false) {
            settings.setVoice("")
            onChanged()
        }) + voices.orEmpty().map { voice ->
            val playing = auditioningVoice == voice.name
            SheetAction(
                voice.displayName,
                trailing = onAudition?.let { play ->
                    SheetTrailing(
                        if (playing) MikaIcons.Stop else MikaIcons.Sound,
                        if (playing) tr(R.string.chat_audio_stop) else tr(R.string.voice_audition, voice.displayName),
                    ) { play(voice) }
                },
            ) {
                settings.setVoice(voice.name)
                onChanged()
            }
        }
        ActionSheet(tr(R.string.voice_voice), actions, searchHint = tr(R.string.search)) {
            voicesOpen = false
            onVoicesClosed()
        }
    }
}
