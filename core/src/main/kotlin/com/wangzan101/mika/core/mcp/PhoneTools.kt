// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.mcp

import com.wangzan101.mika.core.calls.PhoneCallPort
import com.wangzan101.mika.core.device.DeviceAccess
import com.wangzan101.mika.core.miniapp.InstallResult
import com.wangzan101.mika.core.miniapp.MiniAppPort
import com.wangzan101.mika.core.miniapp.PackageContent
import com.wangzan101.mika.core.remote.refuseRemote
import com.wangzan101.mika.core.run.PauseFlag
import kotlinx.serialization.json.JsonObject

/**
 * Phone capabilities the computer can use directly outside tasks: wake/unlock, calls, mini apps. MCP (`mika_*` tools) and the HTTP API (`/api/v1/device`,
 * `/calls`, `/miniapps`, used by the CLI) call this same code, with the same parameter names, validation, results and refusal while paused; the two sides do not each have their own.
 * When a capability is not passed in (for example via the gateway without the screen capability), the matching tools do not exist.
 */
class PhoneTools(
    device: DeviceAccess? = null,
    calls: PhoneCallPort? = null,
    miniapps: MiniAppPort? = null,
    /** Installs a .mikaapp (the same path as the import page); when null there is no mika_miniapp_import. */
    miniappInstall: (suspend (PackageContent) -> InstallResult)? = null,
    private val paused: PauseFlag = PauseFlag.Never,
) {
    private val deviceTools = device?.let(::McpDeviceTools)
    private val callTools = calls?.let(::McpCallTools)
    private val miniAppTools = miniapps?.let { McpMiniAppTools(it, miniappInstall) }

    val tools: List<McpTaskTools.Tool> = deviceTools?.tools.orEmpty() + callTools?.tools.orEmpty() + miniAppTools?.tools.orEmpty()

    fun has(name: String) = tools.any { it.name == name }

    /** Bad arguments throw [McpTaskTools.ToolError]; while paused, the ones that act on the phone throw RemoteTaskError(UNAVAILABLE). */
    suspend fun call(name: String, args: JsonObject): JsonObject {
        // Device and call tools that act on the phone, and mini app writes: refused while paused, like the task tools; reading status, hanging up, handing back the handset, listing and querying mini apps work as usual
        if (name in PAUSE_REFUSED) paused.refuseRemote()
        return when {
            deviceTools?.tools?.any { it.name == name } == true -> deviceTools.call(name, args)
            callTools?.tools?.any { it.name == name } == true -> callTools.call(name, args)
            miniAppTools?.tools?.any { it.name == name } == true -> miniAppTools.call(name, args)
            else -> throw McpTaskTools.ToolError("Unknown tool: $name")
        }
    }

    companion object {
        /** Device, call and mini app write tools refused while paused (task tools are refused in RemoteTaskService and the task entry point). */
        private val PAUSE_REFUSED = setOf(McpDeviceTools.WAKE, McpDeviceTools.UNLOCK, McpCallTools.DIAL, McpCallTools.ANSWER,
            McpMiniAppTools.RUN, McpMiniAppTools.SAVE, McpMiniAppTools.IMPORT)

        /** Path on the HTTP API (under /api/v1) -> method and the MCP tool of the same name. */
        val HTTP_ROUTES: Map<String, Pair<String, String>> = mapOf(
            "/device/wake" to ("POST" to McpDeviceTools.WAKE),
            "/device/unlock" to ("POST" to McpDeviceTools.UNLOCK),
            "/calls" to ("GET" to McpCallTools.STATE),
            "/calls/dial" to ("POST" to McpCallTools.DIAL),
            "/calls/answer" to ("POST" to McpCallTools.ANSWER),
            "/calls/hangup" to ("POST" to McpCallTools.HANGUP),
            "/calls/takeover" to ("POST" to McpCallTools.TAKEOVER),
            "/miniapps" to ("GET" to McpMiniAppTools.LIST),
            "/miniapps/authoring" to ("GET" to McpMiniAppTools.AUTHORING),
            "/miniapps/open" to ("POST" to McpMiniAppTools.OPEN),
            "/miniapps/query" to ("POST" to McpMiniAppTools.QUERY),
            "/miniapps/run" to ("POST" to McpMiniAppTools.RUN),
            "/miniapps/save" to ("POST" to McpMiniAppTools.SAVE),
            "/miniapps/import" to ("POST" to McpMiniAppTools.IMPORT),
        )
    }
}
