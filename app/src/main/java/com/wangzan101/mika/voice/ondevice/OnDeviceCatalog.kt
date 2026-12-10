// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice.ondevice

import com.wangzan101.mika.voice.model.SttBinding
import com.wangzan101.mika.voice.model.SttProtocol
import com.wangzan101.mika.voice.model.VoiceAccount
import com.wangzan101.mika.voice.model.VoiceCapability
import com.wangzan101.mika.voice.model.VoiceModel
import com.wangzan101.mika.voice.model.VoiceModelOrigin
import com.wangzan101.mika.voice.model.VoiceModelRef
import com.wangzan101.mika.voice.model.VoiceService

/**
 * How installed voice packs look in the voice catalog: under the fixed service [SERVICE], one model per pack (the model id is the pack id).
 * Stored in the catalog snapshot like other models (not generated on the fly each time like android-system), so fallback chains and tidy rules need no special handling;
 * when files are missing the model and selections stay, and use reports [com.wangzan101.mika.voice.model.VoiceModelError.PackMissing].
 */
object OnDeviceCatalog {
    const val SERVICE_ID = "on-device"
    val SERVICE = VoiceService(SERVICE_ID, "On-device", VoiceAccount.None)

    fun model(entry: VoicePackEntry): VoiceModel = VoiceModel(
        serviceId = SERVICE_ID,
        id = entry.id,
        displayName = entry.displayName,
        stt = SttBinding(SttProtocol.OnDevice, endpoint = entry.id),
        origin = VoiceModelOrigin.Builtin,
    )

    fun ref(packId: String): VoiceModelRef = VoiceModelRef(SERVICE_ID, packId, VoiceCapability.STT)

    fun isOnDevice(ref: VoiceModelRef): Boolean = ref.serviceId == SERVICE_ID

    /**
     * Model families usable by AI calls: non-autoregressive models that decode a whole sentence at once (SenseVoice, CTC); a phone-bandwidth sentence decodes on a phone in
     * a fraction of a second. Token-by-token models like Whisper are too slow (about 4 seconds for 5 seconds of speech) and are not used in calls.
     */
    val CALL_FAMILIES = setOf("sense_voice", "dolphin")

    /** Pack id → model family; wired to the APK's voice pack manifest when the voice environment is built ([VoiceModelEnvironment]). null if not recognized. */
    @Volatile var familyOf: (packId: String) -> String? = { null }

    /** Whether this voice pack can do listening for AI calls (see [CALL_FAMILIES]). */
    fun callCapable(ref: VoiceModelRef): Boolean = isOnDevice(ref) && familyOf(ref.modelId) in CALL_FAMILIES
}
