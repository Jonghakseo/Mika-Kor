// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.remote

import com.wangzan101.mika.core.device.DeviceAccess
import com.wangzan101.mika.core.mcp.McpRpc
import com.wangzan101.mika.core.mcp.McpTaskTools
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Every HTTP and MCP request builds the task service from the same authenticated ownership, so no protocol path bypasses task, file or export permissions.
 * The read-only web console ([RemoteCompanion]) sits next to the task API and goes through the same authentication entry point here.
 */
class RemoteEndpoints(
    private val tasks: RemoteTasks,
    private val serverVersion: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val device: DeviceAccess? = null,
    private val history: RemoteHistory? = null,
    private val records: RunExportSource? = null,
    private val calls: com.wangzan101.mika.core.calls.PhoneCallPort? = null,
    private val companion: RemoteCompanion? = null,
    /** The user paused Mika: the MCP and CLI interfaces share this one flag ([refuseRemote]). */
    private val paused: com.wangzan101.mika.core.run.PauseFlag = com.wangzan101.mika.core.run.PauseFlag.Never,
    /** Remote task log: one entry for each task the computer starts (by which route, from where, what to do). */
    private val log: RemoteTaskLog? = null,
    /** Mini apps (design doc §13): fetched fresh on each request; null when the master switch is off, and then none of the mika_miniapp_* tools appear. */
    private val miniapps: () -> com.wangzan101.mika.core.miniapp.MiniAppPort? = { null },
    /** Installs a .mikaapp (the same path as the import page); when null there is no mika_miniapp_import. */
    private val miniappInstall: (suspend (com.wangzan101.mika.core.miniapp.PackageContent) -> com.wangzan101.mika.core.miniapp.InstallResult)? = null,
) {
    private val companionApi = companion?.let(::CompanionApi)
    private val clients = LinkedHashMap<String, Long>()
    private val mutable = MutableStateFlow(RemoteActivity())
    val activity = mutable.asStateFlow()

    fun handle(req: HttpRequest, deviceAccess: Boolean = true, historyAccess: Boolean = true): HttpResponse {
        // Relay adapters do not carry the phone's bearer token. They still get one isolated task namespace,
        // never the internal unscoped view and never local history.
        val owner = req.accessOwner ?: "relay"
        val scopedTasks = tasks.scope(owner).let { scoped ->
            log?.let { RemoteTaskLog.origin(req).let { (via, from) -> LoggedRemoteTasks(scoped, it, via, from) } } ?: scoped
        }
        val service = RemoteTaskService(scopedTasks, records = records?.scope(owner), paused = paused)
        // Wake/calls/mini apps: MCP tools and HTTP endpoints use the same instance
        val phone = com.wangzan101.mika.core.mcp.PhoneTools(device.takeIf { deviceAccess }, calls.takeIf { deviceAccess }, miniapps(), miniappInstall, paused)
        val rpc = McpRpc(McpTaskTools(service, phone), serverVersion) { _, name -> seen(req, name) }
        if (req.path == McpRpc.PATH) return rpc.handle(req)
        if (req.path == RemoteTaskApi.ROOT || req.path.startsWith("${RemoteTaskApi.ROOT}/")) {
            seen(req, req.header("x-mika-client")?.take(64))
            if (companionApi != null && CompanionApi.owns(req.path)) return companionApi.handle(req)
            val api = RemoteTaskApi(service, serverVersion, device.takeIf { deviceAccess }, history.takeIf { historyAccess }, companion = companion != null, phone = phone)
            return api.handle(req)
        }
        return RemoteTaskApi.error(404, "not_found", "No such endpoint")
    }

    /**
     * Recent connections are counted by "where from": for the local listener it is the peer address; for gateway-forwarded requests it is the caller the gateway saw ([HttpRequest.source], `relay|…`),
     * the same way the remote task log identifies the source, so different callers each count as one client instead of all piling onto the same fake address.
     */
    private fun seen(req: HttpRequest, name: String?) {
        val now = clock()
        synchronized(this) {
            val who = req.source
            val key = if (name != null) "$who|$name" else clients.keys.lastOrNull { it.startsWith("$who|") } ?: "$who|"
            clients.remove(key); clients[key] = now
            clients.entries.removeAll { now - it.value > RemoteHost.RECENT_MS }
            mutable.value = RemoteActivity(clients.size, now)
        }
    }
}
