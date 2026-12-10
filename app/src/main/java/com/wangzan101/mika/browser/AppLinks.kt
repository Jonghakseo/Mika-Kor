// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.browser

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import com.wangzan101.mika.core.cap.web.ExternalLink
import com.wangzan101.mika.core.cap.web.WebUrlPolicy

/**
 * What to do with links in the user's browser that jump to an app (intent:, custom schemes like weixin://, tel:, mailto:, app store links), resolved as a regular Android Intent:
 * an app handles it -> ask the user whether to open it; none -> if the site gave a fallback URL, open it in this tab; the link names a package -> ask whether to go to the app store; none of these -> tell the user it can't be opened.
 * The agent's tabs don't go through here (as before, no jump, and the model is told).
 */
internal object AppLinks {
    /** What to do. */
    sealed interface Plan {
        /** Ask the user whether to open it with [appName] (null = more than one app can handle it, and the system lets the user choose); [store] means going to the app store to install. */
        class Ask(val intent: Intent, val appName: String?, val store: Boolean) : Plan
        /** Open the fallback URL the site gave in this tab. */
        class Fallback(val url: String) : Plan
        /** Can't be opened. */
        data object None : Plan
    }

    fun plan(context: Context, link: ExternalLink): Plan {
        intentOf(link)?.let { i -> handlers(context, i)?.let { return Plan.Ask(i, it.ifEmpty { null }, store = false) } }
        WebUrlPolicy.fallbackUrl(link)?.let { return Plan.Fallback(it) }
        link.packageName?.let { pkg ->
            val store = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")).addCategory(Intent.CATEGORY_BROWSABLE)
            handlers(context, store)?.let { return Plan.Ask(store, it.ifEmpty { null }, store = true) }
        }
        return Plan.None
    }

    /**
     * The system Intent for the link. intent: is parsed by the system rules, and, following common browser practice, the specified component and selector are removed (a web page may only find apps by what the link means);
     * app store web URLs become market:// (otherwise the browser would take them itself); the rest are opened with VIEW.
     */
    private fun intentOf(link: ExternalLink): Intent? {
        val u = link.url.trim()
        val intent = when {
            u.startsWith("intent:", ignoreCase = true) -> runCatching { Intent.parseUri(u, Intent.URI_INTENT_SCHEME) }.getOrNull()
                ?.apply { component = null; selector = null }
            u.startsWith("http", ignoreCase = true) ->
                link.packageName?.let { Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$it")) }
            else -> Intent(Intent.ACTION_VIEW, Uri.parse(u))
        } ?: return null
        return intent.addCategory(Intent.CATEGORY_BROWSABLE)
    }

    /** Apps that can handle [intent] (not counting Mika itself): null when none; its name when there is only one; an empty string when there is more than one. */
    private fun handlers(context: Context, intent: Intent): String? {
        val pm = context.packageManager
        val apps = pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .filter { it.activityInfo.packageName != context.packageName }
        if (apps.isEmpty()) return null
        return if (apps.distinctBy { it.activityInfo.packageName }.size == 1) apps.first().loadLabel(pm).toString() else ""
    }
}
