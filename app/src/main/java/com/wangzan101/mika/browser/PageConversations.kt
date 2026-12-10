// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.browser

import com.wangzan101.mika.chat.ConversationSummary
import com.wangzan101.mika.chat.PageOrigin
import com.wangzan101.mika.core.cap.web.WebUrlPolicy

/**
 * When asking Mika about a page in the browser page, which conversation to continue (pure logic). Rules:
 * 1. If asked on the same page (same URL, ignoring what follows `#`), continue the latest such conversation, no matter how long ago;
 * 2. Otherwise, if asked on the same site (same host name) within [SAME_SITE_MS], continue the latest one: clicking along through one site (search results -> product page -> cart)
 *    is still the same matter;
 * 3. Otherwise start a new conversation. The user can pick "New chat" at any time.
 * Coming back to another page of the same site after a long time is most likely a different matter, so rule 2 has a time limit; the same page has none, since returning to this page means continuing this page's matter.
 */
object PageConversations {
    /** Time limit for continuing on the same site: the last change is within this. */
    const val SAME_SITE_MS = 2 * 60 * 60 * 1000L

    /** [all] is the conversation list (most recently changed first, see [com.wangzan101.mika.chat.ConversationStore.list]); [url] is the page being viewed right now. */
    fun pick(all: List<ConversationSummary>, url: String, now: Long): ConversationSummary? {
        val page = pageKey(url)
        val host = WebUrlPolicy.host(url)
        val fromPages = all.filter { it.page != null }.sortedByDescending { it.updatedAt }
        return fromPages.firstOrNull { pageKey(it.page!!.url) == page }
            ?: fromPages.firstOrNull { host != null && it.page!!.host == host && now - it.updatedAt in 0..SAME_SITE_MS }
    }

    /** Origin of the conversation recorded for this page: URL, host name, title; null when it is not a web address. */
    fun origin(url: String, title: String): PageOrigin? {
        val host = WebUrlPolicy.host(url)?.takeIf { url.startsWith("http", ignoreCase = true) } ?: return null
        return PageOrigin(url, host, title.trim())
    }

    /** URL used to recognize "the same page": drops what follows `#` and the trailing slash. */
    fun pageKey(url: String): String = url.substringBefore('#').trimEnd('/')
}
