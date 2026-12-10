// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.mcp.ui

/** Levels within the MCP servers page: [List] is the page's home, the others are the service catalog, guided connection, server management and custom server. */
internal enum class McpRoute { List, Catalog, Connect, Manage, Custom }

/**
 * Goes up one level. The top bar back button and the system back key both follow this table; [List] returns null, meaning going back again leaves this page.
 * [customFrom] is the level "Custom server" was entered from (list or catalog): going back returns there without skipping a level.
 */
internal fun McpRoute.up(customFrom: McpRoute): McpRoute? = when (this) {
    McpRoute.List -> null
    McpRoute.Catalog -> McpRoute.List
    McpRoute.Connect -> McpRoute.Catalog
    McpRoute.Manage -> McpRoute.List
    McpRoute.Custom -> customFrom
}

/** Level depth used by [com.wangzan101.mika.ui.NavSlide] to decide whether it is a push or a pop. */
internal fun McpRoute.depth(customFrom: McpRoute): Int = when (this) {
    McpRoute.List -> 0
    McpRoute.Catalog, McpRoute.Manage -> 1
    McpRoute.Connect -> 2
    McpRoute.Custom -> if (customFrom == McpRoute.List) 1 else 2
}
