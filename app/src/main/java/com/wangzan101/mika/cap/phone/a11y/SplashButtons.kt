// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.a11y

import android.content.Context
import com.wangzan101.mika.core.screen.uistate.SplashMemory
import java.util.concurrent.ConcurrentHashMap

/**
 * Splash screen "Skip" button ids of each app, remembered on this phone (see [SplashMemory]), stored in a small local SharedPreferences,
 * keyed by package name, with newline-separated ids as values. Mika's screen and the user's own screen share one copy; what has been read stays in memory, so opening an app doesn't touch the disk.
 */
internal class SplashButtons private constructor(context: Context) : SplashMemory {
    private val prefs = context.getSharedPreferences("splash_buttons", Context.MODE_PRIVATE)
    private val cache = ConcurrentHashMap<String, List<String>>()

    override fun ids(pkg: String): List<String> = cache.getOrPut(pkg) {
        prefs.getString(pkg, null)?.split('\n')?.filter(String::isNotBlank).orEmpty()
    }

    override fun remember(pkg: String, id: String) {
        val now = (listOf(id) + ids(pkg)).distinct().take(MAX_IDS)
        if (now == ids(pkg)) return
        cache[pkg] = now
        prefs.edit().putString(pkg, now.joinToString("\n")).apply()
    }

    companion object {
        /** At most how many to remember per app: the same app rotates among several ad SDKs, each with a different button id; remembering more means more lookups per round. */
        const val MAX_IDS = 3

        @Volatile private var instance: SplashButtons? = null
        fun of(context: Context): SplashButtons =
            instance ?: synchronized(this) { instance ?: SplashButtons(context.applicationContext).also { instance = it } }
    }
}
