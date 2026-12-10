// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.knowledge

/**
 * Which site knowledge a host name belongs to: by the entry's domains, a host name equal to a domain or a subdomain of it matches;
 * when several match, the one with the longest matching domain wins (most specific, e.g. shop.example.com beats example.com).
 * Used both for injecting site knowledge (KnowledgeStore.byDomain) and for finding site commands (GuideCatalog.siteCommands), so both recognize the same one.
 */
object SiteMatch {
    /** Length of the longest domain in [domains] that [host] matches; null when none matches. */
    fun score(host: String, domains: List<String>): Int? {
        val h = host.lowercase().removePrefix("www.")
        return domains.map { it.lowercase() }.filter { h == it || h.endsWith(".$it") }.maxOfOrNull { it.length }
    }

    /** The most specific ones in [items] matching [host] (ties all kept, order unchanged); empty when none match. */
    fun <T> best(host: String, items: List<T>, domains: (T) -> List<String>): List<T> {
        val scored = items.mapNotNull { i -> score(host, domains(i))?.let { i to it } }
        val top = scored.maxOfOrNull { it.second } ?: return emptyList()
        return scored.filter { it.second == top }.map { it.first }
    }
}
