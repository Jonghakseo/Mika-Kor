// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.browser

import com.wangzan101.mika.core.workspace.AtomicFiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File

/**
 * Whether the browser page uses the mobile or desktop version of web pages:
 * - When the user browses alone, mobile by default; sites switched to desktop under "More" are recorded in [UserSiteModes] and use desktop next time too;
 * - For "Sign in for Mika" (opening a site not yet signed in from favorites) the whole tab uses the identity Mika uses when working ([agentMobile]),
 *   so the cookies left by signing in belong to the same version of the site Mika sees when working, and Mika is signed in on its side too.
 * The agent's own tabs don't look here; they keep the per-site setting as before (desktop by default).
 */
object BrowserIdentity {
    /** Returns true for the mobile version. */
    fun mobile(loginForMika: Boolean, agentMobile: Boolean, userDesktop: Boolean): Boolean =
        if (loginForMika) agentMobile else !userDesktop

    /** Opened from favorites: a site not signed in yet goes through "Sign in for Mika". */
    fun loginFlow(site: FavoriteSite): Boolean = !site.loggedIn
}

/**
 * Sites the user switched to desktop in the browser page (mobile by default). Recorded by host name, with a leading www. removed; subdomains follow their parent
 * (when example.com is recorded, m.example.com also uses desktop). Stored separately from the agent's copy; neither affects the other.
 * Stored in a JSON file in the app's private directory; starts from an empty table if it is corrupted.
 */
class UserSiteModes(dir: File) {
    private val file = File(dir, FILE)
    private val desktop = LinkedHashSet<String>()

    init {
        runCatching {
            if (file.isFile) {
                (Json.parseToJsonElement(file.readText()) as? JsonArray)?.forEach { e ->
                    (e as? JsonPrimitive)?.contentOrNull?.let(::key)?.let { desktop += it }
                }
            }
        }
    }

    @Synchronized
    fun isDesktop(host: String?): Boolean {
        var h = host?.let(::key) ?: return false
        while (true) {
            if (h in desktop) return true
            val dot = h.indexOf('.')
            if (dot < 0) return false
            h = h.substring(dot + 1)
        }
    }

    /** Records which version this site uses; when switching back to mobile, also removes the parent domain's record, otherwise the site would still follow its parent. */
    @Synchronized
    fun set(host: String, desktop: Boolean) {
        val k = key(host) ?: return
        if (desktop) this.desktop += k
        else this.desktop.removeAll { k == it || k.endsWith(".$it") }
        save()
    }

    private fun save() {
        runCatching {
            file.parentFile?.mkdirs()
            AtomicFiles.write(file, JsonArray(desktop.map(::JsonPrimitive)).toString(), durable = false, move = AtomicFiles.Move.Rename, fallback = AtomicFiles.Fallback.WriteDirect)
        }
    }

    private companion object {
        const val FILE = "browser_site_modes.json"

        fun key(host: String): String? =
            host.trim().trimEnd('.').lowercase().removePrefix("www.").takeIf { it.isNotEmpty() && ' ' !in it && '/' !in it }
    }
}
