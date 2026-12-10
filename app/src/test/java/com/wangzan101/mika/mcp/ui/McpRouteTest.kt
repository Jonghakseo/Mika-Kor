// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.mcp.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Back navigation inside the MCP server page: each back goes up only one level, and only the list leaves this page; a custom server goes back to the level it was entered from. */
class McpRouteTest {
    @Test
    fun backGoesUpOneLevelAtATime() {
        assertNull(McpRoute.List.up(McpRoute.List))
        assertEquals(McpRoute.List, McpRoute.Catalog.up(McpRoute.List))
        assertEquals(McpRoute.Catalog, McpRoute.Connect.up(McpRoute.List))
        assertEquals(McpRoute.List, McpRoute.Manage.up(McpRoute.List))
    }

    @Test
    fun customServerReturnsToWhereItWasOpened() {
        assertEquals(McpRoute.Catalog, McpRoute.Custom.up(McpRoute.Catalog))
        assertEquals(McpRoute.List, McpRoute.Custom.up(McpRoute.List))
        // When creating/editing from the server management page, editing is not null and the caller passes Manage
        assertEquals(McpRoute.Manage, McpRoute.Custom.up(McpRoute.Manage))
    }

    @Test
    fun depthReflectsHierarchy() {
        assertEquals(0, McpRoute.List.depth(McpRoute.List))
        assertEquals(1, McpRoute.Catalog.depth(McpRoute.List))
        assertEquals(2, McpRoute.Connect.depth(McpRoute.List))
        assertEquals(1, McpRoute.Manage.depth(McpRoute.List))
        assertEquals(1, McpRoute.Custom.depth(McpRoute.List))
        assertEquals(2, McpRoute.Custom.depth(McpRoute.Catalog))
        assertEquals(2, McpRoute.Custom.depth(McpRoute.Manage))
    }
}
