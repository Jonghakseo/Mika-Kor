// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.channel

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network

/** Tell the channels to reconnect when the default network changes (restored after a disconnect, switching between Wi-Fi and mobile data); the callback on first registration does not count. */
class ChannelNetworkWatch(context: Context, private val onChanged: () -> Unit) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private var active = false
    private var seen = false
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (seen) onChanged()
            seen = true
        }
    }

    @Synchronized fun start() {
        if (active || manager == null) return
        seen = false
        active = runCatching { manager.registerDefaultNetworkCallback(callback); true }.getOrDefault(false)
    }

    @Synchronized fun stop() {
        if (!active || manager == null) return
        active = false
        runCatching { manager.unregisterNetworkCallback(callback) }
    }
}
