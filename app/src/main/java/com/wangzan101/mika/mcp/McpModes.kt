// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.mcp

import com.wangzan101.mika.settings.McpSettings
import com.wangzan101.mika.settings.McpUsbSettings
import com.wangzan101.mika.settings.RelaySettings

/**
 * Local listener shared by local network and USB: with local network on it binds all interfaces; with only USB on it binds loopback only.
 * The remote gateway uses a separate outbound channel and does not change the local listening scope; the three switches are independent, and "Turn off" in the notification turns them all off.
 * Doesn't touch Android APIs; tested on a computer.
 */
object McpModes {
    /** The computer turns on USB mode through adb (`am start-foreground-service -a`). */
    const val ACTION_USB_ON = "com.wangzan101.mika.mcp.USB_ON"
    /** The computer turns off USB mode through adb. */
    const val ACTION_USB_OFF = "com.wangzan101.mika.mcp.USB_OFF"
    /** "Turn off" in the notification: turns off both the local listener and the remote channel. */
    const val ACTION_TURN_OFF = "com.wangzan101.mika.mcp.TURN_OFF"

    enum class Listen { Off, LoopbackOnly, PrivateNetworks }

    fun listen(network: Boolean, usb: Boolean): Listen = when {
        network -> Listen.PrivateNetworks
        usb -> Listen.LoopbackOnly
        else -> Listen.Off
    }

    /** Which switch an action received by the service changes; other actions (including none) change nothing and just follow the current switches. */
    fun apply(action: String?, network: McpSettings, usb: McpUsbSettings, relay: RelaySettings? = null) {
        when (action) {
            ACTION_USB_ON -> usb.enable()
            ACTION_USB_OFF -> usb.disable()
            ACTION_TURN_OFF -> {
                try { network.setEnabled(false) }
                finally { try { usb.disable() } finally { relay?.setEnabled(false) } }
            }
        }
    }
}
