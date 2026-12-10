// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.slack

import android.content.Context
import android.content.Intent
import android.util.Log
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.channel.ChannelConnectionState
import com.wangzan101.mika.channel.ChannelNetworkWatch
import com.wangzan101.mika.channel.ChannelLinkRuntime
import com.wangzan101.mika.channel.channelTaskGateway
import com.wangzan101.mika.channel.startChannelService
import com.wangzan101.mika.core.cap.slack.SlackApi
import com.wangzan101.mika.core.cap.slack.SlackAuthException
import com.wangzan101.mika.core.cap.slack.SlackBotIdentity
import com.wangzan101.mika.core.cap.slack.SlackMessage
import com.wangzan101.mika.core.cap.slack.SlackSocket
import com.wangzan101.mika.core.cap.slack.SlackSocketDisabledException
import com.wangzan101.mika.core.net.NetProxy
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.core.run.MemoryOwnerIdentity
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.settings.FeatureFlags
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import kotlin.math.min

data class SlackPairingSession(
    val code: String,
    val dmUrl: String,
)

/**
 * Slack app runtime for a single account that only takes the owner's DMs (Socket Mode). The long connection is kept alive by [SlackService],
 * tasks go to TaskService; routing, inbox rules, the keep-alive service and network switching use the set shared by all channels in `channel/`.
 */
class SlackRuntime(
    context: Context,
    val store: SlackStore = SlackStore(context),
    client: OkHttpClient? = null,
) : ChannelLinkRuntime(context) {
    private val http = client ?: NetProxy.shared.client(
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS),
    )
    /** The same proxy settings and connection pool; the long-lived connection has no read timeout and is kept alive by ping. */
    private val socketHttp = http.newBuilder().readTimeout(0, TimeUnit.SECONDS).pingInterval(30, TimeUnit.SECONDS).build()
    private val api = SlackApi(http)
    private val socket = SlackSocket(socketHttp)

    override val channel = SlackChannel(
        api = api,
        store = store,
        images = androidSlackImages(context, api) { FeatureFlags.get(context).attachmentMaxBytes() },
        imageDownloadLimit = { FeatureFlags.get(context).attachmentMaxBytes() },
        imageFailureText = { tr(R.string.slack_image_download_failed) },
        activeAsk = ::activeAsk,
        reportImageFailure = ::reportNotice,
    )

    val account: StateFlow<SlackAccount?> = store.account
    val unlockAllowed: StateFlow<Boolean> = store.unlockAllowed

    override val service = SlackService::class.java
    override val remoteUnlock = true
    override val titleRes = R.string.slack_title
    override fun canUnlock(peer: ChannelPeer) = store.canUnlock(peer)
    override val groups get() = store.groups

    override val tag = TAG
    override val sessionRestartMs = SESSION_RESTART_MS
    override fun isBound() = store.current() != null
    override fun isEnabled() = store.current()?.enabled == true
    override fun saveEnabled(enabled: Boolean) = store.setEnabled(enabled)
    override fun ownerPeer() = store.current()?.let { ChannelPeer(SlackChannel.ID, it.ownerUserId, it.dmChannelId) }
    override fun clearBinding() = store.clear()
    override fun isRevoked(e: Exception) = e is SlackAuthException
    override fun failureMessage(e: Exception) =
        if (e is SlackSocketDisabledException) SOCKET_DISABLED else super.failureMessage(e)

    fun setUnlockAllowed(allowed: Boolean) = store.setUnlockAllowed(allowed)

    override suspend fun runSession(connected: () -> Unit) {
        val account = store.current()?.takeIf { it.enabled } ?: return
        val catchUpFrom = store.catchUpCursor()
        coroutineScope {
            val wakeInbox = Channel<Unit>(Channel.CONFLATED)
            val inbox = launch {
                var replayPending = true
                for (signal in wakeInbox) {
                    // The first round of every connection first catches up on messages from the offline period; failing to catch up does not block live receiving
                    if (replayPending) try { channel.catchUp(account, catchUpFrom) } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { Log.w(tag, "Slack catch-up failed", e) }
                    channel.drainIncoming(account, replayPending)
                    replayPending = false
                }
            }
            try {
                // Only receive @Mika events in channels when the group chat switch is on; reconnect as soon as the switch changes (setGroupPolicy)
                socket.runSession(api.openSocketConnection(account.appToken),
                    includeMentions = groupPolicy.value.allowGroupMentions) { event ->
                    when (event) {
                        is SlackSocket.Event.Connected -> connected()
                        is SlackSocket.Event.Message -> channel.stageIncoming(event.message, account)
                    }
                    wakeInbox.trySend(Unit)
                }
            } finally {
                inbox.cancel()
            }
        }
    }

    suspend fun verifyTokens(rawBotToken: String, rawAppToken: String): SlackBotIdentity = withContext(Dispatchers.IO) {
        val identity = api.authTest(rawBotToken)
        api.openSocketConnection(rawAppToken)
        identity
    }

    fun generatePairingSession(identity: SlackBotIdentity): SlackPairingSession {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val rnd = SecureRandom()
        val code = buildString(6) { repeat(6) { append(alphabet[rnd.nextInt(alphabet.length)]) } }
        return SlackPairingSession(
            code = code,
            dmUrl = SlackApi.dmDeepLink(identity.teamId, identity.userId),
        )
    }

    /**
     * Wait for the user to send the pairing code in a DM. Slack may send a disconnect at any time to end the session normally (refreshing the connection); then keep connecting
     * until the pairing code arrives. Connection errors (token rejected, Socket Mode not enabled, etc.) are thrown straight to the caller, so it never hangs waiting.
     */
    suspend fun awaitPairing(
        rawBotToken: String,
        rawAppToken: String,
        identity: SlackBotIdentity,
        code: String,
        confirmationText: String,
    ): SlackAccount = withContext(Dispatchers.IO) {
        val botToken = SlackApi.sanitizeToken(rawBotToken)
        val appToken = SlackApi.sanitizeToken(rawAppToken)
        val paired = CompletableDeferred<SlackMessage>()
        val listener = launch {
            pairingSessions(appToken) { message ->
                if (message.userId != identity.userId && SlackApi.extractPairCode(message.text, code)) paired.complete(message)
            }
        }
        val message = paired.await()
        listener.cancel()
        val account = SlackAccount(
            botToken = botToken,
            appToken = appToken,
            botUserId = identity.userId,
            botName = identity.user.ifBlank { "Mika" },
            teamId = identity.teamId.ifBlank { message.teamId },
            teamName = identity.team,
            ownerUserId = message.userId,
            dmChannelId = message.channelId,
            enabled = true,
        )
        stop()
        store.saveAccount(account)
        store.acknowledge(message.eventId)
        runCatching { api.postMessage(botToken, message.channelId, confirmationText, message.threadTs) }
        ensureRunning()
        account
    }

    private suspend fun pairingSessions(appToken: String, onMessage: (SlackMessage) -> Unit) {
        while (currentCoroutineContext().isActive) {
            socket.runSession(api.openSocketConnection(appToken)) { event ->
                if (event is SlackSocket.Event.Message) onMessage(event.message)
            }
            delay(SESSION_RESTART_MS)
        }
    }

    suspend fun sendTestMessage(text: String) = withContext(Dispatchers.IO) {
        val account = checkNotNull(store.current()) { "Slack account not bound" }
        api.postMessage(account.botToken, account.dmChannelId, text)
    }

    companion object {
        private const val TAG = "MikaSlack"
        private const val SESSION_RESTART_MS = 1_000L
        /** Description for [ChannelConnectionState.Failed]: Socket Mode was turned off in the app; the settings page tells the user to turn it on, and after that the backoff retry connects by itself. */
        const val SOCKET_DISABLED = "socket_mode_disabled"
    }
}
