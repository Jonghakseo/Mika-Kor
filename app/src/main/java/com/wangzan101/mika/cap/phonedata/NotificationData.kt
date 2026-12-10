// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phonedata

import android.app.Notification
import android.content.Context
import com.wangzan101.mika.MikaApp
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Notifications currently in the notification shade. When notification access is connected, they come straight from the listener service (regardless of whether Proactive is on); when it is not connected the built-in helper runs
 * `dumpsys notification --noredact` to get the raw text. Only when neither works is an error reported. notices_read (the past two days of records and digests collected by Proactive) is still there.
 */
internal class NotificationData(private val context: Context, private val shell: ShellBroker) {
    suspend fun read(args: JsonObject): JsonObject {
        val q = args.s("query")
        val pkg = args.s("key")
        val limit = args.limit(50)
        val active = runCatching { (context.applicationContext as MikaApp).proactive.activeNotifications() }.getOrNull()
        if (active != null) {
            val items = active.asSequence()
                .filter { pkg == null || it.packageName == pkg }
                .map { sbn ->
                    val e = sbn.notification.extras
                    Triple(sbn, e.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
                        (e.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: e.getCharSequence(Notification.EXTRA_TEXT))?.toString())
                }
                .filter { (_, t, x) -> q == null || listOfNotNull(t, x).any { it.contains(q, ignoreCase = true) } }
                .sortedByDescending { it.first.postTime }
                .take(limit)
                .map { (sbn, t, x) -> buildJsonObject {
                    put("app", sbn.packageName); put("time", iso(sbn.postTime))
                    t?.let { put("title", it) }; x?.let { put("text", it) }
                    put("ongoing", sbn.isOngoing); put("key", sbn.key)
                } }.toList()
            return okResult { put("source", "listener"); put("count", items.size); put("notifications", JsonArray(items)) }
        }
        val out = shell.run("dumpsys notification --noredact")?.takeIf { it.first == 0 }?.second
            ?: return failResult("notifications_unavailable",
                "Mika has no notification access and the built-in helper is not running. Pull down the notification shade on screen instead.")
        // The dumpsys format differs between vendors: split into sections at NotificationRecord and pick only the package name, title and text lines
        val items = out.split("NotificationRecord(").drop(1).mapNotNull { block ->
            val p = Regex("pkg=(\\S+)").find(block)?.groupValues?.get(1) ?: return@mapNotNull null
            val title = Regex("android\\.title=\\S+ \\((.*)\\)").find(block)?.groupValues?.get(1)
            val text = (Regex("android\\.bigText=\\S+ \\((.*)\\)").find(block) ?: Regex("android\\.text=\\S+ \\((.*)\\)").find(block))?.groupValues?.get(1)
            if (pkg != null && p != pkg) return@mapNotNull null
            if (q != null && listOfNotNull(title, text).none { it.contains(q, ignoreCase = true) }) return@mapNotNull null
            buildJsonObject { put("app", p); title?.let { put("title", it) }; text?.let { put("text", it) } }
        }.distinct().take(limit)
        return okResult { put("source", "shell"); put("count", items.size); put("notifications", JsonArray(items)) }
    }
}
