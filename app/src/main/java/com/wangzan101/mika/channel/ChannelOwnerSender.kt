// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.channel

import android.content.Context
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.core.cap.channel.ChannelOwnerPort
import com.wangzan101.mika.core.cap.channel.ChannelOwnerResult
import com.wangzan101.mika.core.run.Channel
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.core.run.DeliveryState
import com.wangzan101.mika.core.run.Outbox
import kotlinx.coroutines.launch
import java.security.MessageDigest

/**
 * The time each channel's owner last sent a message, used only to pick "which one to send to when no channel is specified": the most recently active bound channel comes first.
 * Stored in SharedPreferences; if it is lost, the default channel just falls back to registry order.
 */
object ChannelActivity {
    private const val PREFS = "channel_activity"

    fun touch(context: Context, channelId: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(channelId, System.currentTimeMillis()).apply()
    }

    fun lastActive(context: Context): Map<String, Long> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all
            .mapNotNull { (k, v) -> (v as? Long)?.let { k to it } }.toMap()
}

/** Channel targets where the owner can receive messages now, ordered by [lastActive] from most to least recent (those without a record come after them, in registry order). */
fun RemoteChannels.ownerTargets(lastActive: Map<String, Long>): List<ChannelPeer> =
    all.mapIndexedNotNull { index, entry ->
        runCatching { entry.runtime.ownerDeliveryPeer() }.getOrNull()?.let { Triple(it, lastActive[entry.id] ?: Long.MIN_VALUE, index) }
    }.sortedWith(compareByDescending<Triple<ChannelPeer, Long, Int>> { it.second }.thenBy { it.third }).map { it.first }

/**
 * Outlet for pushing results to the owner: snapshots the available targets at construction and re-reads and compares them on send. A rebind, a disable or an invalid thread mid-run is judged
 * unavailable, and nothing is sent at all. Delivery goes through [Outbox]: the same text in the same run is sent only once, and an uncertain outcome is not resent automatically.
 */
class AndroidChannelOwnerPort internal constructor(
    private val targets: () -> List<ChannelPeer>,
    private val channelFor: (String) -> Channel?,
    private val outbox: Outbox,
    private val runKey: String,
) : ChannelOwnerPort {
    constructor(app: MikaApp, runKey: String) : this(
        { app.channels.ownerTargets(ChannelActivity.lastActive(app)) }, app.channels::channelFor, app.outbox, runKey,
    )

    private val expected: List<ChannelPeer> = targets()

    override fun channels(): List<String> = expected.map { it.channelId }

    override suspend fun send(text: String, channel: String?): ChannelOwnerResult {
        val peer = if (channel == null) expected.firstOrNull() else expected.firstOrNull { it.channelId == channel }
        if (peer == null) {
            return ChannelOwnerResult(ChannelOwnerResult.Status.Unavailable,
                if (channel == null) "No messaging chat is bound to the owner; nothing was sent."
                else "The owner has no bound $channel chat; nothing was sent. Bound: ${channels().joinToString().ifEmpty { "none" }}.")
        }
        val sink = channelFor(peer.channelId)
        if (sink == null || peer !in targets()) {
            return ChannelOwnerResult(ChannelOwnerResult.Status.Unavailable,
                "The ${peer.channelId} binding changed or was paused during this run; nothing was sent.")
        }
        val id = "owner-send:$runKey:${sha256(peer.channelId + peer.threadId + text)}"
        val record = outbox.deliver(sink, peer, Delivery.Result(id, peer.threadId, text))
        return when (record.state) {
            DeliveryState.Delivered -> ChannelOwnerResult(ChannelOwnerResult.Status.Delivered, "Sent via ${peer.channelId}.")
            DeliveryState.Uncertain -> ChannelOwnerResult(ChannelOwnerResult.Status.Uncertain,
                "The message was handed to ${peer.channelId} but delivery was not confirmed; it was not resent.")
            else -> ChannelOwnerResult(ChannelOwnerResult.Status.Failed,
                "The ${peer.channelId} channel did not accept the message.")
        }
    }
}

/**
 * Proactive push that does not go through the model (scheduled reminders, call summaries): sent only if the owner has bound a channel, to [preferred] (while it can still be sent to) or to the default channel;
 * does nothing when nothing is bound, and the notification on this phone works as usual. The same [key] is sent only once.
 */
fun pushToOwnerChannel(context: Context, key: String, text: String, preferred: ChannelPeer? = null) {
    val app = context.applicationContext as MikaApp
    app.appScope.launch {
        runCatching {
            val targets = app.channels.ownerTargets(ChannelActivity.lastActive(app))
            val peer = preferred?.let { p -> targets.firstOrNull { it.channelId == p.channelId } } ?: targets.firstOrNull()
                ?: return@launch
            val channel = app.channels.channelFor(peer.channelId) ?: return@launch
            app.outbox.deliver(channel, peer, Delivery.Notice("owner-push:$key:${peer.channelId}", peer.threadId, text))
        }
    }
}

private fun sha256(text: String): String = MessageDigest.getInstance("SHA-256")
    .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(16)
