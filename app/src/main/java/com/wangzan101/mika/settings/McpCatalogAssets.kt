// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import android.content.Context
import com.wangzan101.mika.core.cap.mcp.McpCatalog
import com.wangzan101.mika.core.cap.mcp.McpCatalogParser

/**
 * MCP server catalog bundled with the App: reads `assets/mcp/catalog.json`, parsed leniently (a single broken entry is skipped without blocking the others).
 * The catalog only holds declarative presets with no secrets; secrets are entered by the user only when connecting and delivered through encrypted storage.
 */
object McpCatalogAssets {
    const val ASSET_PATH = "mcp/catalog.json"

    /** UI languages the catalog text must cover; proper names of services are not translated. */
    val REQUIRED_LOCALES: List<String> = listOf("en", "zh", "zh-Hant", "ar", "fa", "ja", "ko", "es", "pt", "ru", "id", "tr", "vi")

    fun load(context: Context): McpCatalog = parse(
        context.assets.open(ASSET_PATH).use { it.readBytes().toString(Charsets.UTF_8) },
    )

    /** Lenient parsing; a single bad preset is skipped, catalog-level errors are thrown as usual. */
    fun parse(text: String): McpCatalog = McpCatalogParser.parseLenient(text)
}
