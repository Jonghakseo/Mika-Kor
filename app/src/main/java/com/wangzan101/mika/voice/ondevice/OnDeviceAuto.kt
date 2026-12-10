// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice.ondevice

import com.wangzan101.mika.i18n.AppLanguage
import com.wangzan101.mika.voice.model.VoiceModelEnvironment
import java.util.Locale

/**
 * Which voice pack "Automatic" picks when the phone's built-in recognition can't be used: the one recommended for this recognition language if installed,
 * otherwise the first installed one in the manifest (the model itself judges when it doesn't support the language), null if none is installed.
 * Only asked when the phone's built-in recognition can't be used (see [com.wangzan101.mika.voice.SpeechResolver]).
 */
object OnDeviceAuto {

    /**
     * [speechTag] is the recognition language (BCP-47), converted to a UI language to find the recommendation; when not given, uses [app] (the system language when following the system).
     * [installed] decides whether a pack can be used directly.
     */
    fun pick(
        speechTag: String?,
        app: AppLanguage,
        catalog: VoicePackCatalog,
        installed: (VoicePackEntry) -> Boolean,
    ): VoicePackEntry? {
        val language = speechTag?.takeIf { it.isNotBlank() }?.let { OnDeviceLanguage.appLanguageFor(Locale.forLanguageTag(it)) } ?: app
        val recommended = OnDeviceLanguage.recommended(catalog, language)
        if (recommended != null && installed(recommended)) return recommended
        return catalog.packs.firstOrNull(installed)
    }

    /**
     * What "installed" means in the app: files present (an old version counts, it still works), the device can run its engine, and it is registered in the voice catalog.
     * Only checks the directory and file sizes, no checksum, since the UI calls this every time it gets a card label. null without a voice pack environment (tests) or when the manifest can't be read.
     */
    fun installedPack(environment: VoiceModelEnvironment, speechTag: String?): String? {
        val store = environment.voicePacks ?: return null
        val backends = environment.voicePackBackends ?: return null
        val catalog = try {
            environment.voicePackCatalog?.invoke()
        } catch (_: Exception) {
            null
        } ?: return null
        val registered = environment.catalog.state.value.models
            .filter { it.serviceId == OnDeviceCatalog.SERVICE_ID }
            .mapTo(HashSet()) { it.id }
        return pick(speechTag, AppLanguage.System, catalog) { entry ->
            entry.id in registered &&
                backends.find(entry.backend)?.abiSupported() == true &&
                store.installedAny(entry) != null
        }?.id
    }
}
