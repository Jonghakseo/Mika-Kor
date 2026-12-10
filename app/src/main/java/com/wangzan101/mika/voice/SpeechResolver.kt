// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice

import com.wangzan101.mika.settings.Provider

/**
 * Capability of the phone's built-in recognition: whether the system says it exists ([available]), whether recognition runs on this phone (no network),
 * and whether it responded to us when tried on this phone ([responsive]; if the system says it exists but a request gets no callback at all, it is recorded as false).
 */
data class SystemCapability(val available: Boolean, val onDevice: Boolean, val responsive: Boolean = true) {
    /** Actually usable for dictation: the system has it, and it isn't recorded as not responding. */
    val usable get() = available && responsive
}

/** The recognition engine actually used this time; if the chosen thing is gone, gives [Unavailable] with the reason for the UI to show. */
sealed interface SpeechEngineSpec {
    data class System(val onDevice: Boolean) : SpeechEngineSpec
    data class Provider(val provider: com.wangzan101.mika.settings.Provider, val model: String, val method: TranscribeMethod) : SpeechEngineSpec
    data class Doubao(val resourceId: String) : SpeechEngineSpec
    data class FunAsr(val url: String, val language: AsrLanguage = AsrLanguage.Auto) : SpeechEngineSpec
    data class Bailian(val model: String, val region: BailianRegion, val workspace: String = "", val language: AsrLanguage = AsrLanguage.Auto) : SpeechEngineSpec
    /** A vendor's own recognition API (upload per utterance). */
    data class Vendor(val model: String) : SpeechEngineSpec
    /** Offline recognition on this phone, using the installed voice pack [packId]. */
    data class OnDevice(val packId: String) : SpeechEngineSpec
    data class Unavailable(val why: Why) : SpeechEngineSpec
    /**
     * [SystemNoResponse]: the system says the phone's built-in recognition exists, but requests never get a response (recorded; cleared when the user chooses it again).
     * [SystemFailed]: the phone's built-in recognition failed to start and can be retried; this is not taken to mean the service doesn't exist or the mic is in use.
     * [VoicePackMissing]: the chosen local voice pack isn't installed (e.g. after restoring from a backup); once downloaded it works without choosing again.
     * [OnDeviceUnsupported]: this device can't run local recognition (processor architecture not supported), or this is a situation such as a call where it can't be used.
     */
    enum class Why {
        Off, NoSystemNoModel, SystemGone, SystemNoResponse, SystemFailed, ProviderGone, DoubaoNotConfigured, BailianNotConfigured,
        VoicePackMissing, OnDeviceUnsupported,
    }
}

/** Matches the user's choice, the phone's capabilities and the existing providers to decide which engine to use this time. Pure function, does not touch the system. */
object SpeechResolver {
    /**
     * [autoPack] is the installed voice pack that "Automatic" can fall back to (see [com.wangzan101.mika.voice.ondevice.OnDeviceAuto]);
     * used only when the phone's built-in recognition can't be used; other choices ignore it.
     */
    fun resolve(
        choice: SpeechChoice,
        system: SystemCapability,
        providers: List<Provider>,
        autoPack: String? = null,
    ): SpeechEngineSpec = when (choice) {
        SpeechChoice.Off -> SpeechEngineSpec.Unavailable(SpeechEngineSpec.Why.Off)
        is SpeechChoice.Doubao -> if (choice.resourceId in DoubaoProtocol.resources) SpeechEngineSpec.Doubao(choice.resourceId)
            else SpeechEngineSpec.Unavailable(SpeechEngineSpec.Why.DoubaoNotConfigured)
        is SpeechChoice.FunAsr -> SpeechEngineSpec.FunAsr(choice.url, choice.language)
        // Whether a Key is stored is checked by VoiceInput when it opens the session (the Key is not part of the choice); here it just follows the choice
        is SpeechChoice.Bailian -> SpeechEngineSpec.Bailian(choice.model, choice.region, choice.workspace, choice.language)
        // Use the built-in recognition if it works (text appears while speaking); otherwise fall back to an installed voice pack; if neither exists, say so truthfully and point to settings,
        // without quietly switching to a provider model that costs money
        SpeechChoice.Auto -> when {
            system.usable -> SpeechEngineSpec.System(system.onDevice)
            autoPack != null -> SpeechEngineSpec.OnDevice(autoPack)
            system.available -> SpeechEngineSpec.Unavailable(SpeechEngineSpec.Why.SystemNoResponse)
            else -> SpeechEngineSpec.Unavailable(SpeechEngineSpec.Why.NoSystemNoModel)
        }
        SpeechChoice.System -> when {
            system.usable -> SpeechEngineSpec.System(system.onDevice)
            system.available -> SpeechEngineSpec.Unavailable(SpeechEngineSpec.Why.SystemNoResponse)
            else -> SpeechEngineSpec.Unavailable(SpeechEngineSpec.Why.SystemGone)
        }
        is SpeechChoice.Provider -> {
            val p = providers.firstOrNull { it.id == choice.providerId }
            when {
                p == null -> SpeechEngineSpec.Unavailable(SpeechEngineSpec.Why.ProviderGone)
                else -> SpeechEngineSpec.Provider(p, choice.model, choice.method)
            }
        }
    }
}
