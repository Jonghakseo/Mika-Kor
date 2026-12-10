// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.web

import android.content.Context
import com.wangzan101.mika.cap.web.cdp.WebDevtools

/** The process's single DevTools session entry point for web pages, the site registry, the limit on total tabs and the page kept in the background: provided by App, shared by the settings page and all tasks. */
interface WebOwner {
    val webDevtools: WebDevtools
    val webSites: SiteRegistry
    /** Cap on the total number of tabs, shared by the tab pools of all tasks. */
    val tabBudget: TabBudget
    /** The page that keeps running in the background after the task ends (at most one page globally). */
    val pageKeeper: PageKeeper

    companion object {
        fun of(context: Context): WebOwner = context.applicationContext as? WebOwner
            ?: error("the Application (${context.applicationContext.javaClass.name}) must implement WebOwner to give the browser's shared state")
    }
}
