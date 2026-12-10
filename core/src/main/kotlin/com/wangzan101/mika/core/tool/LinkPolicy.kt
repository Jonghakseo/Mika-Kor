// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.tool


/**
 * What open_link can open. The dispatcher checks once before execution, and the shell service checks again before starting.
 * Settings pages only accept the public `android.settings.*` actions of stock Android; links refuse file and script schemes,
 * and web links must specify an app (otherwise they would land in the browser).
 */
object LinkPolicy {
    const val APP_DETAILS = "android.settings.APPLICATION_DETAILS_SETTINGS"

    val SETTINGS_ACTIONS: Set<String> = setOf(
        "android.settings.SETTINGS", "android.settings.WIFI_SETTINGS", "android.settings.BLUETOOTH_SETTINGS",
        "android.settings.DISPLAY_SETTINGS", "android.settings.SOUND_SETTINGS", "android.settings.BATTERY_SAVER_SETTINGS",
        APP_DETAILS, "android.settings.APPLICATION_SETTINGS", "android.settings.DATE_SETTINGS",
        "android.settings.LOCALE_SETTINGS", "android.settings.DEVICE_INFO_SETTINGS", "android.settings.LOCATION_SOURCE_SETTINGS",
        "android.settings.INTERNAL_STORAGE_SETTINGS", "android.settings.ACCESSIBILITY_SETTINGS",
    )

    /** Refused schemes; on-device tests check against this table one by one that the shell side blocks them too. */
    val BLOCKED_SCHEMES: Set<String> = setOf("intent", "file", "content", "javascript", "data", "about", "blob")
    private val SCHEME = Regex("^([A-Za-z][A-Za-z0-9+.-]*):")
    /** The shape of an Android package name; the dispatcher also uses it to check package / app arguments. */
    val PACKAGE = Regex("^[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+$")
    private const val MAX_URI = 2000

    /**
     * Whether [uri] is a web link on one of the (package name, domain) pairs in [sites], specified to open with that package: http(s), the host is that domain or a subdomain of it,
     * with no username or port. It only checks "is this the service's own URL"; whether that app accepts this URL is judged by the system from its declared link scope when opening
     * (the shell queries with the package name, and if nobody accepts it returns link_unresolved, never landing in the browser).
     */
    fun onSite(uri: String?, pkg: String?, sites: Set<Pair<String, String>>): Boolean {
        if (uri == null || pkg == null || sites.isEmpty()) return false
        val u = runCatching { java.net.URI(uri) }.getOrNull() ?: return false
        if (u.scheme?.lowercase() !in setOf("http", "https") || u.rawUserInfo != null || u.port != -1) return false
        val host = u.host?.lowercase()?.removeSuffix(".")?.takeIf { it.isNotEmpty() } ?: return false
        return sites.any { (p, d) ->
            val domain = d.trim().lowercase().removeSuffix(".")
            p == pkg && domain.isNotEmpty() && (host == domain || host.endsWith(".$domain"))
        }
    }

    /** null = allowed; otherwise an error explanation for the model. */
    fun check(action: String?, uri: String?, pkg: String?): String? {
        if (action == null && uri == null) return "Give uri, or action for an Android settings page."
        if (pkg != null && !PACKAGE.matches(pkg)) return "package must be an Android package name."
        if (uri != null && (uri.length > MAX_URI || uri.any { it.isWhitespace() || it.isISOControl() })) {
            return "uri must be at most $MAX_URI characters without spaces."
        }
        if (action != null) {
            if (action !in SETTINGS_ACTIONS) return "action must be one of the Android settings actions: ${SETTINGS_ACTIONS.joinToString()}."
            if (pkg != null) return "package is not used with action."
            if (action == APP_DETAILS) {
                val target = uri?.takeIf { it.startsWith("package:") }?.removePrefix("package:")
                if (target == null || !PACKAGE.matches(target)) return "$APP_DETAILS needs uri package:<package name>, e.g. package:com.example.app."
            } else if (uri != null) return "Only $APP_DETAILS takes a uri; open other settings pages with action alone."
            return null
        }
        val scheme = SCHEME.find(uri!!)?.groupValues?.get(1)?.lowercase() ?: return "uri must start with a scheme, e.g. https:// or app://."
        if (scheme in BLOCKED_SCHEMES) return "$scheme: links are not supported by phone_open_link."
        if (scheme == "package") return "package: uris are only for action $APP_DETAILS."
        if ((scheme == "http" || scheme == "https") && pkg == null) {
            return "A web link needs package (the app that should open it); otherwise it would open in a browser."
        }
        return null
    }
}
