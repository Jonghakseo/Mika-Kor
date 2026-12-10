// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.web

import android.content.Context
import android.webkit.WebView
import android.webkit.WebViewDatabase

/** Settings page operations on the site registry; the registry is the process's single one (provided by App, shared by the settings page and the tab pool). */
object WebSites {
    fun registry(context: Context): SiteRegistry = WebOwner.of(context).webSites

    /** Sign-out operation for the settings page: Cookies and web storage of the mika web profile. Called on the main thread. */
    fun login(context: Context): WebLogin = WebLogin(WebTab.cookieManager(), WebTab.webStorage(), registry(context))

    /**
     * "Sign out of all and clear web data" on the settings page: the cache must be cleared even without open tabs, so a temporary invisible tab with the same profile is opened to clear it and closed afterwards. Called on the main thread.
     */
    fun logoutAll(context: Context) {
        login(context).logoutAll(database = WebViewDatabase.getInstance(context))
        clearCache(context)
    }

    /**
     * Clears the cache of the mika web profile. The cache is shared by the whole profile, so giving one view clears all of it: if [open] has an open one, use it;
     * otherwise a temporary invisible tab with the same profile is opened to clear it and closed afterwards. Called on the main thread.
     */
    fun clearCache(context: Context, open: List<WebView> = emptyList()) {
        open.firstOrNull()?.let {
            runCatching { it.clearCache(true) }
            return
        }
        val tmp = WebTab(context.applicationContext, "clear", "settings")
        try {
            runCatching { tmp.view.clearCache(true) }
        } finally {
            tmp.destroy()
        }
    }
}
