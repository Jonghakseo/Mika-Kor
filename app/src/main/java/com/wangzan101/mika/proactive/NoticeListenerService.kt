// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.proactive

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.miniapp.NoticeFeedDispatcher
import com.wangzan101.mika.miniapp.NoticeFeedListener
import com.wangzan101.mika.settings.FeatureFlags
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * The notification listener shared by Proactive and the mini-app notification data sources. The component is disabled by default and only enabled when Proactive is turned on or a notification data source is enabled
 * (see [ListenerComponent]; only then does Mika appear in the system "Notification access" list).
 * This only forwards system callbacks to [ProactiveRuntime]; each newly posted notification is first handed to the mini-app data source dispatch (regardless of whether Proactive is on).
 * When Proactive is off and its runtime hasn't been built yet, these callbacks don't build it (see [runtimeOrNull]).
 */
class NoticeListenerService : NotificationListenerService() {
    private val app get() = application as MikaApp

    /** Give it when Proactive is on, or the runtime was already built (turned on and then off); otherwise null, since it wouldn't read anything then anyway. */
    private fun runtimeOrNull(): ProactiveRuntime? =
        if (app.proactiveCreated || FeatureFlags.get(app).proactive()) app.proactive else null

    override fun onListenerConnected() {
        current = this
        val runtime = runtimeOrNull()
        if (runtime != null) {
            runtime.onConnected(this)
            return
        }
        // No runtime: it used to be the one asking the system to unbind when it saw it wasn't watching; now the only question is whether the notification data sources need it connected (that reads the registry, so do it in the background)
        app.appScope.launch(Dispatchers.IO) {
            if (current === this@NoticeListenerService && !NoticeFeedListener.keepBound(app)) unbindQuietly()
        }
    }

    override fun onListenerDisconnected() {
        if (current === this) current = null
        // After disconnecting, no method of this listener may be called again; from then on only [ProactiveRuntime] can ask the system to rebind, through the static requestRebind
        runtimeOrNull()?.onDisconnected(this)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?, rankingMap: RankingMap?) {
        // Mini-app data sources: only enqueue and handle in the background, swallow any error, so the Proactive copy below is neither delayed nor blocked
        if (sbn != null) runCatching { NoticeFeedDispatcher.post(this, sbn) }
        if (sbn != null) runtimeOrNull()?.onPosted(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?, rankingMap: RankingMap?, reason: Int) {
        // User opened, swiped away or cleared it: it has been seen, remove it from the inbox; the app withdrawing it itself, a timeout and the like do not count
        if (sbn != null && reason in SEEN_REASONS) runtimeOrNull()?.onSeen(sbn.key, reason)
    }

    /** Asks the system to unbind; only works while connected, and calling it while not connected throws, which is swallowed here. Returns whether the request was sent. */
    fun unbindQuietly(): Boolean = runCatching { requestUnbind() }.isSuccess

    /**
     * The notifications currently in the notification shade; null if they can't be read: the system may return null or may throw (not yet connected, just disconnected).
     * Can't-read must be kept apart from "the shade is empty": with the former this catch-up achieved nothing and must be retried.
     */
    fun activeOrNull(): Array<StatusBarNotification>? = runCatching { activeNotifications }.getOrNull()

    /** The importance the system assigned to this notification (NotificationManager.IMPORTANCE_*); null if it can't be read (not yet connected, the system didn't provide it). */
    fun importanceOf(key: String): Int? = runCatching {
        val ranking = Ranking()
        if (currentRanking.getRanking(key, ranking)) ranking.importance else null
    }.getOrNull()

    companion object {
        val SEEN_REASONS = setOf(REASON_CLICK, REASON_CANCEL, REASON_CANCEL_ALL)

        /**
         * The one connected at this moment (recorded on connect, cleared on disconnect). When the Proactive runtime is built after the connection, it takes it over from here;
         * on "Quit Mika completely" it can also ask the system to unbind through this, even without a runtime.
         */
        @Volatile var current: NoticeListenerService? = null
            private set
    }
}
