// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.mcp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable
import java.io.IOException

/** The session is invalid or the connection is lost, and the request did not reach the server: after reconnecting and redoing the handshake it can safely be resent once. */
class McpSessionLostException(message: String) : IOException(message)

/**
 * The "lost" state of one connection, shared by all three transports: marked when the read loop ends (SSE stream broken, stdio process exited) or the session is invalid (HTTP 404).
 * Mark first, then fail the pending requests; a new request checks once after it is added to the waiting table and before it is sent, and if lost it is not sent and does not wait until the timeout either.
 */
internal class McpLinkState {
    @Volatile var lost: Throwable? = null
        private set
    val alive: Boolean get() = lost == null

    fun markLost(cause: Throwable) {
        if (lost == null) lost = cause
    }

    fun ensureAlive() {
        lost?.let { throw McpSessionLostException("MCP connection lost: ${it.message ?: it.javaClass.simpleName}") }
    }
}

/** A transport that can send JSON-RPC directly and report whether the connection is still alive; [ResilientMcpEndpoint] relies on it to decide when to reconnect. */
interface McpRpcEndpoint : McpEndpoint, Closeable {
    val alive: Boolean
    suspend fun rpc(method: String, params: JsonObject): JsonObject

    override suspend fun call(name: String, arguments: JsonObject): McpResult = mcpCallTool(tools(), name, arguments, ::rpc)
    override suspend fun readResource(uri: String): McpResult = mcpRpcResult({ rpc("resources/read", buildJsonObject { put("uri", uri) }) }, ::mcpResourceResult)
    override suspend fun getPrompt(name: String, arguments: JsonObject): McpResult = mcpRpcResult({
        rpc("prompts/get", buildJsonObject {
            put("name", name)
            put("arguments", arguments)
        })
    }, ::mcpPromptResult)
}

/**
 * Keeps the connection usable during a task: when the current connection is lost (read loop ended, session invalid), reconnect and redo the handshake before sending;
 * when a request finds before sending that the connection is lost ([McpSessionLostException]), resend it once after reconnecting.
 * A request that was already sent and lost while waiting for the reply fails directly and is not resent (the result is unknown; avoid repeated side effects).
 * The catalog (tools/resources/prompts) is kept from the first connection, consistent with the contract of [McpEndpoint].
 */
class ResilientMcpEndpoint(
    first: McpRpcEndpoint,
    private val reconnect: suspend () -> McpRpcEndpoint,
) : McpRpcEndpoint {
    override val serverId: String = first.serverId
    override val instructions: String? = first.instructions
    private val tools = first.tools()
    private val resources = first.resources()
    private val prompts = first.prompts()
    private val mutex = Mutex()
    @Volatile private var current: McpRpcEndpoint = first
    @Volatile private var closed = false

    override val alive: Boolean get() = !closed
    override fun tools(): List<McpToolDescriptor> = tools
    override fun resources(): List<McpResourceDescriptor> = resources
    override fun prompts(): List<McpPromptDescriptor> = prompts

    override suspend fun rpc(method: String, params: JsonObject): JsonObject {
        val endpoint = current.let { if (it.alive) it else renew(it) }
        return try {
            endpoint.rpc(method, params)
        } catch (e: McpSessionLostException) {
            renew(endpoint).rpc(method, params)
        }
    }

    private suspend fun renew(stale: McpRpcEndpoint): McpRpcEndpoint = mutex.withLock {
        if (closed) throw McpClientException("MCP connection closed")
        if (current !== stale) return@withLock current
        runCatching { stale.close() }
        val fresh = try {
            reconnect()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw McpClientException("MCP server reconnect failed: ${e.message ?: e.javaClass.simpleName}", e)
        }
        current = fresh
        fresh
    }

    override fun close() {
        closed = true
        current.close()
    }
}

/** tools/call: shared by all three transports and [ResilientMcpEndpoint]; network and protocol errors become isError results and are not thrown into the task loop. */
internal suspend fun mcpCallTool(
    tools: List<McpToolDescriptor>,
    name: String,
    arguments: JsonObject,
    rpc: suspend (String, JsonObject) -> JsonObject,
): McpResult {
    if (tools.none { it.name == name }) return McpResult("unknown MCP tool: $name", isError = true)
    return mcpRpcResult({
        rpc("tools/call", buildJsonObject {
            put("name", name)
            put("arguments", arguments)
        })
    }, ::mcpToolResult)
}

internal suspend fun mcpRpcResult(request: suspend () -> JsonObject, parse: (JsonObject) -> McpResult): McpResult {
    val result = try {
        request()
    } catch (e: McpClientException) {
        return McpResult(e.message.orEmpty(), isError = true)
    } catch (e: IOException) {
        return McpResult("MCP server request failed: ${e.message ?: e.javaClass.simpleName}", isError = true)
    }
    return try {
        parse(result)
    } catch (e: Exception) {
        McpResult("MCP server returned an unreadable result: ${e.message ?: e.javaClass.simpleName}", isError = true)
    }
}
