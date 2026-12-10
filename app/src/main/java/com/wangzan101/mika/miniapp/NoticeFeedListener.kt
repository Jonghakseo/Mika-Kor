// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.miniapp

import android.content.Context
import android.os.Build
import android.service.notification.NotificationListenerService
import android.util.Log
import com.wangzan101.mika.core.miniapp.MiniAppStore
import com.wangzan101.mika.proactive.ListenerComponent
import com.wangzan101.mika.proactive.NoticeListenerService
import com.wangzan101.mika.settings.FeatureFlags

/**
 * Whether notification data sources need the notification listener connected (design doc §9.2 "regardless of whether Proactive is on; notification access is the same one").
 *
 * Needed: not "quit completely" and at least one notification data source on. Then the listener component is enabled ([ListenerComponent],
 * not through the Proactive runtime) and the system is asked to bind it; the Proactive side asks [keepBound] and, when true, doesn't ask the system to unbind (which it would otherwise do when it is off or the screen is locked),
 * while it still doesn't read anything itself (when off it doesn't receive; when locked it skips).
 * No longer needed: when Proactive is off, the system is asked to unbind (Android 14+ has an API to unbind by component name; on older systems Proactive unbinds the next time it connects);
 * when Proactive is on, it manages this by its own rules. The component is not disabled (see [ListenerComponent]).
 *
 * "Is any notification data source on" requires reading the registry and manifests, so it is kept in memory; it is recomputed through [sync] after switching data sources, deleting mini apps or changing versions.
 */
object NoticeFeedListener {
    private const val TAG = "MiniAppNotice"

    /** Whether any notification data source is on; null when not computed yet. */
    @Volatile private var feedsOn: Boolean? = null
    /** Whether it should be connected as of the last [sync]. */
    @Volatile private var wanted = false

    /** Whether the notification listener should be connected at this moment (asked by Proactive before unbinding). The first call reads the registry once. */
    fun keepBound(context: Context): Boolean {
        val app = context.applicationContext
        if (FeatureFlags.get(app).quitRequested()) return false
        return feedsOn ?: recompute(app)
    }

    /**
     * Recomputes and aligns the listener: when needed, enables the component and asks the system to bind it (the request does nothing when already bound);
     * when it goes from needed to not needed while Proactive is off, asks the system to unbind. Reads disk; call in the background; never throws.
     * Switching data sources and coming back from quit may call it at the same time; only one runs at a time (the read-then-write of [wanted] must not interleave).
     */
    @Synchronized
    fun sync(context: Context) {
        val app = context.applicationContext
        runCatching {
            recompute(app)
            val want = keepBound(app)
            val before = wanted
            wanted = want
            if (want) {
                ListenerComponent.enable(app)
                runCatching { NotificationListenerService.requestRebind(ListenerComponent.of(app)) }
                    .onFailure { Log.i(TAG, "rebind refused: ${it.javaClass.simpleName}") }
            } else if (before && !FeatureFlags.get(app).proactive() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                runCatching { NotificationListenerService.requestUnbind(ListenerComponent.of(app)) }
                    .onFailure { Log.i(TAG, "unbind refused: ${it.javaClass.simpleName}") }
            }
        }.onFailure { Log.w(TAG, "could not sync the notification listener", it) }
    }

    /**
     * Called on "quit completely" (by then [keepBound] is already false): when Proactive is off and the listener is connected for data sources, asks the system to unbind;
     * when Proactive is on, it unbinds by itself. Doesn't read disk; never throws. On coming back, [sync] binds it again as usual.
     */
    @Synchronized
    fun release(context: Context) {
        val app = context.applicationContext
        runCatching {
            if (FeatureFlags.get(app).proactive()) return
            if (NoticeListenerService.current?.unbindQuietly() == true) return
            if (wanted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                runCatching { NotificationListenerService.requestUnbind(ListenerComponent.of(app)) }
                    .onFailure { Log.i(TAG, "unbind refused: ${it.javaClass.simpleName}") }
            }
        }.onFailure { Log.w(TAG, "could not release the notification listener", it) }
    }

    private fun recompute(app: Context): Boolean =
        runCatching { anyNoticeFeedOn(MiniApps.get(app).store) }.getOrDefault(false).also { feedsOn = it }

    /** Whether any mini app has a notification data source on (the kind is judged from the current version's manifest); a mini app whose manifest can't be read doesn't count. */
    internal fun anyNoticeFeedOn(store: MiniAppStore): Boolean = store.list().any { e ->
        val on = e.feeds.filterValues { it.enabled }.keys
        on.isNotEmpty() && runCatching { store.manifest(e.id).feeds.any { it.id in on && it.on.notification != null } }.getOrDefault(false)
    }
}
