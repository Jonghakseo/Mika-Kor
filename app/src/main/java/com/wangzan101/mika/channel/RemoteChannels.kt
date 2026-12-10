// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.channel

import android.app.Service
import android.content.Context
import android.content.Intent
import com.wangzan101.mika.core.run.Channel
import com.wangzan101.mika.core.run.ChannelPeer

/**
 * A remote channel's (WeChat, Telegram...) runtime in the app: send/receive interface, keep-alive foreground service, whether it can remote unlock, start/stop.
 * Each channel manages its own binding, long polling and connection state; the task service, the unlock check, startup recovery and full quit find them only through [RemoteChannels].
 */
interface ChannelRuntime {
    val channel: Channel
    /** The channel name (string resource), for notice text. */
    val titleRes: Int
    /** The foreground service that keeps the long-lived connection alive; stopped through it on a full quit. */
    val service: Class<out Service>
    /** Whether this channel supports automatically waking and unlocking the screen for remote tasks (the current authorization is still checked with [canUnlock]). */
    val remoteUnlock: Boolean get() = false
    /** Re-checked on every actual unlock: the current binding, switch, owner and thread must all match. */
    fun canUnlock(peer: ChannelPeer): Boolean = false
    /**
     * Whether this party can have Mika do things with the phone and the owner's data (memory, profile cards, skills...). The owner in a direct message always can;
     * when someone else @Mikas in a group and the owner has not turned on "Allow phone tasks for others", they can't, and that round is chat only (see RunSpec.guest).
     */
    fun allowsPhoneTasks(peer: ChannelPeer): Boolean = peer.group == null
    /** Whether the sender of this message is the owner: always yes in a direct message; in a group, check whether the sender is the bound person. */
    fun isOwnerSender(peer: ChannelPeer): Boolean = peer.group == null
    /** Start the keep-alive service when bound and turned on; does nothing during a full quit. */
    fun ensureRunning()
    /** Called each time the keep-alive service starts: if bound, turned on and not quitting, start (or keep) listening and return true; otherwise return false so the service stops. */
    fun sync(): Boolean
    /** The user's receive switch (settings page, "Turn off" on the notification). Turning it off stops listening and stops the service. */
    fun setEnabled(enabled: Boolean)
    /** Stop listening and remove the gateway registration; the user's binding and switch stay unchanged. */
    fun stop()
    /** Target for proactive sends to the owner (pushed results, reminders, call summaries); null when not bound, not turned on, or not able to send yet. */
    fun ownerDeliveryPeer(): ChannelPeer? = null
}

/** One entry in the registry. The runtime is created on demand: looking up an id does not build the other channels' runtimes too. */
class RemoteChannel(val id: String, runtime: () -> ChannelRuntime) {
    val runtime: ChannelRuntime by lazy(runtime)
}

/**
 * Registry of all remote channels in the app (`MikaApp.channels`). Adding a channel only takes one more line in the registry;
 * finding the send/receive interface by channel id, asking whether it can unlock, starting at launch and stopping on a full quit all iterate over it, instead of hard-coding each channel.
 */
class RemoteChannels(val all: List<RemoteChannel>) {
    private fun find(id: String) = all.firstOrNull { it.id == id }

    fun channelFor(id: String): Channel? = find(id)?.runtime?.channel

    fun runtimeFor(id: String): ChannelRuntime? = find(id)?.runtime

    /** The string resource of the channel name; null for an unknown channel. */
    fun titleRes(id: String): Int? = find(id)?.runtime?.titleRes

    /**
     * When this channel can remote unlock, returns the check that re-verifies a peer's authorization through it; returns null for channels that do not support unlocking or are unknown,
     * and does not read any channel's authorization.
     */
    fun unlockCheck(channelId: String): ((ChannelPeer) -> Boolean)? =
        find(channelId)?.runtime?.takeIf { it.remoteUnlock }?.let { runtime -> runtime::canUnlock }

    /** Start each channel separately; an error in one does not block the ones after it. */
    fun ensureRunning() = all.forEach { runCatching { it.runtime.ensureRunning() } }

    /** Full quit: each channel stops listening, then its foreground service is stopped. */
    fun stopAll(stopService: (Class<out Service>) -> Unit) = all.forEach {
        runCatching { it.runtime.stop() }
        runCatching { stopService(it.runtime.service) }
    }
}

/**
 * Channel keep-alive services are all started from here. Android 12+ does not allow starting a foreground service from the background and throws:
 * it is caught here and handed to [onFailure] (the channel sets its state to failed accordingly), so the exception does not bubble up to startup or the settings page.
 */
fun Context.startChannelService(service: Class<out Service>, onFailure: (Throwable) -> Unit) {
    runCatching { startForegroundService(Intent(this, service)) }
        .onSuccess { if (it == null) onFailure(IllegalStateException("startForegroundService returned null")) }
        .onFailure(onFailure)
}
