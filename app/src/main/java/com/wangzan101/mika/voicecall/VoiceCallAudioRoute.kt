// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voicecall

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Output device of a voice call. Speaker is loudspeaker; Earpiece/Wired/Bluetooth are all "private listening devices" (the sound is not played out loud). */
enum class RouteDevice { Speaker, Earpiece, Wired, Bluetooth }

/**
 * Speakerphone routing decision, a pure function, testable for every combination.
 *
 * Policy, three-state [speakerRequested]:
 * - `true` (the user wants speakerphone): use the speaker if present, otherwise fall back to the best private device.
 * - `false` (the user turned speakerphone off): best private device, wired > Bluetooth > earpiece; the speaker stays only when there is no private device (tablet form factor).
 * - `null` (no preference yet, automatic): wired > Bluetooth > speaker. Plugged-in headphones were almost always just connected by the user, so they take over directly;
 *   nobody holds the phone to their ear to listen to the assistant, so the automatic state skips the earpiece.
 * The decision itself does not depend on the SDK: [sdkInt] only branches in the apply layer (API 31+ setCommunicationDevice, below that the speakerphone switch),
 * and the parameter stays in the signature so call sites need not write their own branch.
 */
fun chooseRoute(available: List<RouteDevice>, sdkInt: Int, speakerRequested: Boolean?): RouteDevice {
    val set = available.toSet()
    if (speakerRequested == true && RouteDevice.Speaker in set) return RouteDevice.Speaker
    when {
        RouteDevice.Wired in set -> return RouteDevice.Wired
        RouteDevice.Bluetooth in set -> return RouteDevice.Bluetooth
    }
    return when {
        speakerRequested == false && RouteDevice.Earpiece in set -> RouteDevice.Earpiece
        RouteDevice.Speaker in set -> RouteDevice.Speaker
        RouteDevice.Earpiece in set -> RouteDevice.Earpiece
        else -> RouteDevice.Speaker
    }
}

/**
 * Call speakerphone routing: applies the decision of [chooseRoute] to the system audio.
 *
 * - API 31+: the target is chosen only from the system communication devices ([AudioManager.availableCommunicationDevices]) and selected exactly with setCommunicationDevice;
 *   USB accessories and the like among media outputs are not valid communication devices and the system rejects them if chosen. On hang-up clearCommunicationDevice restores the default.
 * - API 29–30: the speakerphone switch (the system chooses among private devices automatically by connection state); on hang-up the switch state from before the call is restored.
 * - The selected state is always read from the system's actual communication device ([route] only reflects the system reading, it does not track our own intent).
 * - AudioDeviceCallback hot-plug: decide and apply again when devices are added or removed; API 31+ also has a communication device change listener to follow system reselection.
 *   Listeners carry a session generation; callbacks left over from an old session after reopening are simply ignored.
 *
 * Setup order: first let the call audio implementation enter MODE_IN_COMMUNICATION ([VoiceCallAudio.requestCallAudio]), then [begin];
 * on hang-up first [end] to restore routing, then abandonCallAudio to leave the mode. This class does not touch audio mode or focus (that is VoiceCallAudio's territory).
 */
// isSpeakerphoneOn/isWiredHeadsetOn/isBluetoothScoOn are deprecated, but they are the only apply path on API 29–30; 31+ does not go through here
@Suppress("DEPRECATION")
class VoiceCallAudioRoute(context: Context) {
    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(AudioManager::class.java)

    private val _route = MutableStateFlow(RouteDevice.Speaker)
    /** The output device currently in effect, read from the actual system state, not "the state we want". */
    val route: StateFlow<RouteDevice> = _route

    private val lock = Any()
    private var active = false
    private var speakerRequested: Boolean? = null // No preference: automatic. Plugged-in headphones take over, otherwise loudspeaker (see chooseRoute)
    private var legacySpeakerBefore = false

    /** API 31+: whether this call successfully set an explicit communication device override; used to clear the old override when a selection is rejected. */
    private var explicitOverride = false

    /** Incremented on each begin activation; callbacks left over from an old session after reopening are ignored by their old generation. */
    private var sessionGen = 0L

    /** Whether the hot-plug callback registered successfully; if not, end does not try to remove a listener that was never attached. */
    private var hotPlugRegistered = false

    /** Communication device change listener on API 31+; the handle is kept only when registration succeeds. */
    private var commListener: AudioManager.OnCommunicationDeviceChangedListener? = null

    private val hotPlug = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = refresh()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = refresh()
    }

    /** Call start: take over routing and register the hot-plug and communication device change listeners. Can be called repeatedly (idempotent); [speaker] is only given by the speakerphone switch in the UI. */
    fun begin(speaker: Boolean? = null) {
        synchronized(lock) {
            if (!active) {
                active = true
                val gen = ++sessionGen
                explicitOverride = false
                legacySpeakerBefore = manager.isSpeakerphoneOn
                // Registering a system listener may throw; do not let it break through the main thread's state collector. A failed registration only means a missing callback, and routing is applied as usual
                hotPlugRegistered = runCatching {
                    manager.registerAudioDeviceCallback(hotPlug, null)
                }.isSuccess
                if (Build.VERSION.SDK_INT >= 31) {
                    // When the system reselects the communication device, only read it back and publish, without deciding again, to avoid fighting the user's / system's choice; callbacks of an old generation are simply ignored
                    val listener = AudioManager.OnCommunicationDeviceChangedListener { device ->
                        synchronized(lock) {
                            if (!active || gen != sessionGen) return@synchronized
                            routeOf(device)?.let { _route.value = it }
                        }
                    }
                    commListener = runCatching {
                        manager.addOnCommunicationDeviceChangedListener(appContext.mainExecutor, listener)
                        listener
                    }.getOrNull()
                }
            }
            speakerRequested = speaker
        }
        refresh()
    }

    /** Speakerphone switch: request the loudspeaker or go back to a private device. */
    fun setSpeakerRequested(requested: Boolean) {
        synchronized(lock) { speakerRequested = requested }
        refresh()
    }

    /** Hang-up: restore the routing from before the call and remove the listeners. Can be called repeatedly (idempotent); each step has its own safeguard, so one failed step does not skip the rest of the cleanup. */
    fun end() {
        synchronized(lock) {
            if (!active) return
            // Set to false first: late hot-plug / communication device callbacks after end return immediately and never choose a device again
            active = false
            sessionGen++
            explicitOverride = false
            if (hotPlugRegistered) {
                runCatching { manager.unregisterAudioDeviceCallback(hotPlug) }
                hotPlugRegistered = false
            }
            commListener?.let { listener ->
                if (Build.VERSION.SDK_INT >= 31) {
                    runCatching { manager.removeOnCommunicationDeviceChangedListener(listener) }
                }
                commListener = null
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= 31) {
                    manager.clearCommunicationDevice()
                } else {
                    manager.isSpeakerphoneOn = legacySpeakerBefore
                }
            }
        }
    }

    /** After hot-plug or an external routing change: decide again, apply, and refresh [route] with the system's actual selected state. */
    private fun refresh() {
        val decision = synchronized(lock) {
            if (!active) return
            val available = availableDevices()
            available to chooseRoute(available, Build.VERSION.SDK_INT, speakerRequested)
        }
        applyLocked(desired = decision.second, available = decision.first)
    }

    private fun applyLocked(desired: RouteDevice, available: List<RouteDevice>) {
        if (Build.VERSION.SDK_INT >= 31) {
            if (routeOf(manager.communicationDevice) != desired) {
                // Look for the target only among system communication devices: USB accessories and the like among media outputs are not valid communication devices and setCommunicationDevice would reject them
                val target = manager.availableCommunicationDevices.firstOrNull { routeOf(it) == desired }
                // The device may be unplugged between enumeration and setting, or the system may reject the selection: do not crash even if IllegalArgumentException is thrown
                val selected = target != null && runCatching { manager.setCommunicationDevice(target) }.getOrDefault(false)
                synchronized(lock) {
                    if (selected) {
                        explicitOverride = true
                    } else if (explicitOverride) {
                        // An explicit override was set before and this selection was rejected: clear the old override and leave it to the system default, rather than staying on the wrong device
                        if (runCatching { manager.clearCommunicationDevice() }.isSuccess) explicitOverride = false
                    }
                }
            }
        } else {
            val wantSpeaker = desired == RouteDevice.Speaker
            if (manager.isSpeakerphoneOn != wantSpeaker) {
                runCatching { manager.isSpeakerphoneOn = wantSpeaker }
            }
        }
        synchronized(lock) {
            if (active) _route.value = readSystemRoute(available)
        }
    }

    /** The system's actual current communication device; when no communication device can be read, keep the last value instead of guessing earpiece/speaker from the available set. */
    private fun readSystemRoute(available: List<RouteDevice>): RouteDevice {
        if (Build.VERSION.SDK_INT >= 31) {
            return routeOf(manager.communicationDevice) ?: _route.value
        }
        return when {
            manager.isSpeakerphoneOn -> RouteDevice.Speaker
            manager.isWiredHeadsetOn -> RouteDevice.Wired
            manager.isBluetoothScoOn -> RouteDevice.Bluetooth
            RouteDevice.Earpiece in available -> RouteDevice.Earpiece
            else -> RouteDevice.Speaker
        }
    }

    /** Devices that can take part in the decision: API 31+ only accepts system communication devices; API 29–30 uses all media outputs (behavior unchanged). */
    private fun availableDevices(): List<RouteDevice> =
        if (Build.VERSION.SDK_INT >= 31) {
            manager.availableCommunicationDevices.mapNotNull { routeOf(it) }.distinct()
        } else {
            manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).mapNotNull { routeOf(it) }.distinct()
        }

    private companion object {
        fun routeOf(device: AudioDeviceInfo?): RouteDevice? = when (device?.type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> RouteDevice.Speaker
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> RouteDevice.Earpiece
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            -> RouteDevice.Wired
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_HEARING_AID,
            -> RouteDevice.Bluetooth
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_ACCESSORY,
            -> RouteDevice.Wired
            else -> null
        }
    }
}
