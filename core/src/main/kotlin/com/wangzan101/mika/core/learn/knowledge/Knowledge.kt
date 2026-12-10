// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.knowledge

enum class Surface { Android, Web, Desktop }

/** Knowledge for one app (APP.md, [Surface.Android]) or site (SITE.md, [Surface.Web]). */
data class KnowledgeEntry(
    val name: String,
    val display: String,
    val surface: Surface,
    val packages: List<String>,
    val domains: List<String>,
    val aliases: List<String>,
    val open: String?,
    val description: String,
    val body: String?,
    /** When one app has several package names, the mapping from aliases to their package names (e.g. "美团外卖" (Meituan Waimai) -> the separate food delivery package). */
    val packageAliases: Map<String, String> = emptyMap(),
    /** Pages verified on a real device that open_link can go to directly; the header is written as `links: ["name | uri", "name | uri | package name", ...]`. */
    val links: List<Link> = emptyList(),
    /** Entry name of the same service on the other surface: an app entry writes its site, a site entry writes its app. */
    val related: List<String> = emptyList(),
    /**
     * App entry: domains of its related sites (taken from the domains of those SITE.md). https links on these domains can be set to open in this app;
     * whether it takes them is decided by the system on the spot from the link scope the app itself declares (see LinkPolicy.onSite); empty for site entries.
     */
    val webDomains: List<String> = emptyList(),
    /** Site command declarations (only sites have them); script bodies are fetched by [GuideCatalog.siteCommands]. */
    val commands: List<SiteCommandDecl> = emptyList(),
    /** The body has an app knowledge trial draft attached that Mika learned itself and has not verified yet. */
    val trial: Boolean = false,
) {
    /** Name shared by the app and site of the same service: when the site is related to an app, the app's name is used. */
    val service: String get() = if (surface == Surface.Web) related.firstOrNull() ?: name else name
}

/** A link that can be opened directly; a web link must carry [packageName] (which app opens it). */
data class Link(val name: String, val uri: String, val packageName: String? = null)
