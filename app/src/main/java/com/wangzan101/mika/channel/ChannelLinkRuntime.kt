// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.channel

import android.content.Context
import android.content.Intent
import android.util.Log
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.core.run.MemoryOwnerIdentity
import com.wangzan101.mika.core.run.OwnerIdentity
import com.wangzan101.mika.settings.FeatureFlags
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.min

/** Wait before reconnecting after a connection error: starts at 1 second and doubles, capped at [MAX_MS] for all four channels; starts over once connected. */
class ChannelBackoff(private val initialMs: Long = 1_000L, private val maxMs: Long = MAX_MS) {
    private var next = initialMs
    fun reset() { next = initialMs }
    fun nextDelay(): Long = next.also { next = min(next * 2, maxMs) }

    companion object {
        const val MAX_MS = 30_000L
    }
}

/**
 * Shared runtime for the long-lived connections of remote channels (long polling or WebSocket): gateway registration, starting/stopping the keep-alive service, reconnecting on network changes,
 * backoff on errors, switching to "needs rebinding" when credentials are invalidated, and the connection state all live here; the four channels only provide their own "run one session round".
 *
 * - [runSession]: run one round. For long polling it fetches updates once; for WebSocket it is a whole session and returns normally when the server asks for a reconnect.
 *   Call `connected()` once connected (or once this round's fetch succeeds). A thrown exception counts as a failure and reconnects with backoff; when [isRevoked] is true, stop and wait for rebinding.
 * - [sessionRestartMs]: how long to wait before reconnecting after a session ends normally (used by WebSocket; 0 for long polling).
 */
abstract class ChannelLinkRuntime(protected val context: Context) : ChannelRuntime {
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    protected val owners = MemoryOwnerIdentity()
    protected val app get() = context.applicationContext as MikaApp
    /** The identity the gateway recognizes: in a direct message, the bound owner; in a group round, the group switches decide (see [ChannelGroups]). */
    private val identity = object : OwnerIdentity {
        override fun isOwner(peer: ChannelPeer) =
            if (peer.group != null) groups?.accepts(peer) == true else owners.isOwner(peer)
    }
    private val taskGateway by lazy { channelTaskGateway(context, identity) { channel } }

    /** The @Mika switches and identity judgment for group chats and server channels; null for channels that do not support groups. */
    protected open val groups: ChannelGroups? = null

    /** Group switches; always all off for channels that do not support groups. */
    val groupPolicy: StateFlow<ChannelGroupPolicy> by lazy { groups?.policy ?: MutableStateFlow(ChannelGroupPolicy()).asStateFlow() }

    override fun allowsPhoneTasks(peer: ChannelPeer): Boolean = groups?.allowsPhoneTasks(peer) ?: (peer.group == null)

    override fun isOwnerSender(peer: ChannelPeer): Boolean = groups?.isOwner(peer) ?: (peer.group == null)

    /**
     * Change the group switches. When whether group messages are received changes, reconnect once: Discord's gateway intents and Slack's @ events are fixed at connect time.
     * Only a session that is currently listening is reconnected; the user's receive switch is left alone.
     */
    fun setGroupPolicy(policy: ChannelGroupPolicy) {
        val groups = groups ?: return
        val wasListening = groups.policy.value.allowGroupMentions
        groups.set(policy)
        if (groups.policy.value.allowGroupMentions != wasListening) restartMonitor()
    }

    private var registration: AutoCloseable? = null
    private var monitor: Job? = null
    private val network = ChannelNetworkWatch(context) { restartMonitor() }
    private val mutableState by lazy {
        MutableStateFlow<ChannelConnectionState>(
            if (isBound()) ChannelConnectionState.Off else ChannelConnectionState.NeedsBinding,
        )
    }
    val state: StateFlow<ChannelConnectionState> by lazy { mutableState.asStateFlow() }

    protected abstract val tag: String
    protected open val sessionRestartMs: Long = 0L

    /** There is a bound account. */
    protected abstract fun isBound(): Boolean
    /** Bound, and the user has turned receiving on. */
    protected abstract fun isEnabled(): Boolean
    protected abstract fun saveEnabled(enabled: Boolean)
    /** The bound owner's peer, registered with the gateway as the owner identity. */
    protected abstract fun ownerPeer(): ChannelPeer?
    /** Default: when bound and receiving is on, the direct message to the owner is [ownerPeer]. Channels whose sessions keep a separate thread override this. */
    override fun ownerDeliveryPeer(): ChannelPeer? = if (isBound() && isEnabled()) ownerPeer() else null
    /** Clear the binding (called on unbind). */
    protected abstract fun clearBinding()
    protected abstract suspend fun runSession(connected: () -> Unit)
    protected abstract fun isRevoked(e: Exception): Boolean
    protected open suspend fun onSessionFailure(e: Exception) {}
    protected open fun failureMessage(e: Exception): String = e.message ?: e::class.simpleName.orEmpty()
    /** Called before each (re)start of listening; the channel clears the previous round's resume state here. */
    protected open fun onMonitorStart() {}

    /** The question the task is waiting on, for the channel's inbox rules. */
    protected fun activeAsk(threadId: String): Delivery.Ask? = app.taskState.run(threadId)?.activeAsk

    /** Notices the inbox rules send back to the owner go through the outbox, on the same retry path as task results. */
    protected suspend fun reportNotice(peer: ChannelPeer, notice: Delivery.Notice) {
        app.outbox.deliver(channel, peer, notice)
    }

    protected fun setState(value: ChannelConnectionState) { mutableState.value = value }

    @Synchronized override fun sync(): Boolean {
        if (FeatureFlags.get(context).quitRequested()) return false
        if (!isBound() || !isEnabled()) {
            setState(if (isBound()) ChannelConnectionState.Off else ChannelConnectionState.NeedsBinding)
            return false
        }
        if (registration == null) {
            ownerPeer()?.let(owners::bind)
            registration = taskGateway.start(channel)
        }
        network.start()
        if (monitor?.isActive != true) launchMonitor()
        return true
    }

    @Synchronized override fun stop() {
        network.stop()
        monitor?.cancel()
        monitor = null
        registration?.close()
        registration = null
        // When the credentials became invalid the state was already set to "needs rebinding"; the service is then destroyed and calls here again, so don't overwrite it back to "Off"
        setState(if (!isBound() || state.value == ChannelConnectionState.NeedsBinding)
            ChannelConnectionState.NeedsBinding else ChannelConnectionState.Off)
    }

    @Synchronized override fun ensureRunning() {
        if (FeatureFlags.get(context).quitRequested() || !isBound() || !isEnabled()) return
        // Already connected, so don't start it again: every return to the foreground reaches here, and the connected state must not drop back to "Connecting"
        if (monitor?.isActive == true && registration != null) return
        context.startChannelService(service) { setState(ChannelConnectionState.Failed(it.message ?: it::class.simpleName.orEmpty())) }
    }

    override fun setEnabled(enabled: Boolean) {
        saveEnabled(enabled)
        if (enabled) ensureRunning() else {
            stop()
            context.stopService(Intent(context, service))
        }
    }

    open fun unbind() {
        stop()
        ownerPeer()?.let(owners::unbind)
        clearBinding()
        groups?.clear()
        context.stopService(Intent(context, service))
        setState(ChannelConnectionState.NeedsBinding)
    }

    /** Network changed or account switched: if listening, drop the current connection and reconnect immediately. */
    @Synchronized protected fun restartMonitor() {
        if (!isEnabled() || monitor?.isActive != true) return
        monitor?.cancel()
        launchMonitor()
    }

    private fun launchMonitor() {
        setState(ChannelConnectionState.Connecting)
        onMonitorStart()
        monitor = scope.launch { monitorLoop() }
    }

    private suspend fun monitorLoop() {
        val backoff = ChannelBackoff()
        while (currentCoroutineContext().isActive && isEnabled()) {
            try {
                runSession {
                    setState(ChannelConnectionState.Connected)
                    backoff.reset()
                }
                if (sessionRestartMs > 0) {
                    setState(ChannelConnectionState.Connecting)
                    delay(sessionRestartMs)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isRevoked(e)) {
                    // Credentials revoked or invalidated: retrying won't help. Turn receiving off, switch to "needs rebinding", stop the keep-alive service
                    Log.w(tag, "Credentials rejected: ${e.message}")
                    saveEnabled(false)
                    setState(ChannelConnectionState.NeedsBinding)
                    context.stopService(Intent(context, service))
                    return
                }
                Log.w(tag, "Connection failed", e)
                onSessionFailure(e)
                setState(ChannelConnectionState.Failed(failureMessage(e)))
                delay(backoff.nextDelay())
            }
        }
    }
}
