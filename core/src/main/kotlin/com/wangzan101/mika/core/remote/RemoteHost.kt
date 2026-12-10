// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.remote

import com.wangzan101.mika.core.device.DeviceAccess
import java.net.InetAddress
import java.net.InetSocketAddress

/** The little bit of activity shown on the settings page: how many clients connected recently, and when the last request was. */
data class RemoteActivity(val recentClients: Int = 0, val lastRequestAtMs: Long? = null)

/**
 * Combined entry point of the computer connection: shares the HTTP listener and authentication, with the plain task API and MCP both attached to the same [RemoteTaskService].
 * Listens only on [port]; when [allowAllInterfaces] is false it binds only to local loopback 127.0.0.1 (computer connection over USB, tests), when true it binds to all interfaces,
 * but only accepts connections where both ends are private addresses (local network, private network); connections from public addresses are dropped immediately.
 * [token] is accepted from connections from anywhere; [loopbackToken] only from local loopback (a computer coming in via `adb forward` arrives as loopback).
 */
class RemoteHost(
    tasks: RemoteTasks,
    private val token: () -> String?,
    private val port: Int,
    private val allowAllInterfaces: Boolean,
    serverVersion: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onError: (Throwable) -> Unit = {},
    loopbackToken: () -> String? = { null },
    device: DeviceAccess? = null,
    history: RemoteHistory? = null,
    records: RunExportSource? = null,
    private val endpoints: RemoteEndpoints = RemoteEndpoints(tasks, serverVersion, clock, device, history, records),
) {
    private val access = RemoteAccess(token, clock, loopbackToken = loopbackToken)
    val activity get() = endpoints.activity
    private var server: MiniHttpServer? = null

    val boundPort: Int get() = server?.port ?: -1

    fun handle(req: HttpRequest): HttpResponse = access.handle(req, endpoints::handle)

    /** Start listening; throws if binding fails, for example because the port is in use. */
    fun start() {
        val s = MiniHttpServer(bindAddress(allowAllInterfaces, port), ::handle, accept = { local, remote ->
            RemoteAccess.privateAddress(local) && RemoteAccess.privateAddress(remote)
        }, onError = onError)
        s.start()
        server = s
    }

    fun stop() {
        server?.stop()
        server = null
    }

    companion object {
        const val RECENT_MS = 10 * 60_000L

        /**
         * The listen address: all interfaces, or only the IPv4 loopback 127.0.0.1. Loopback is hard-coded to IPv4: on Android `InetAddress.getLoopbackAddress()` may give ::1,
         * while `adb forward` connects to 127.0.0.1.
         */
        fun bindAddress(allowAllInterfaces: Boolean, port: Int): InetSocketAddress =
            if (allowAllInterfaces) InetSocketAddress(port) else InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port)
    }
}
