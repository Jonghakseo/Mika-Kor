// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import com.wangzan101.mika.core.remote.RemoteOwnership
import com.wangzan101.mika.core.workspace.AtomicFiles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.security.SecureRandom
import java.util.Base64

/**
 * Settings for the computer connection (MCP): switch and port stored as a small JSON file (unreadable means off);
 * the access token, like provider Keys, is encrypted with [KeyCipher] and stored in a separate file, generated the first time it's needed.
 * Off by default.
 */
class McpSettings(
    private val dir: File, private val cipher: KeyCipher, private val random: SecureRandom = SecureRandom(),
    /** Old versions recorded task ownership by token digest: at startup hand over the current token's digest, to migrate it to the network token slot (same as [McpUsbSettings]). */
    migrateTaskOwner: (String) -> Unit = {},
) {
    private val file = File(dir, "mcp.json")
    private val tokenFile = File(dir, "mcp-token.bin")
    private val _enabled: MutableStateFlow<Boolean>
    private val _historyEnabled: MutableStateFlow<Boolean>
    @Volatile private var cachedToken: String? = null

    /** The listening port; [DEFAULT_PORT] if the file doesn't say. */
    val port: Int get() = portValue

    @Volatile private var portValue: Int

    init {
        val o = runCatching { Json.parseToJsonElement(file.readText()) as? JsonObject }.getOrNull()
        _enabled = MutableStateFlow((o?.get("enabled") as? JsonPrimitive)?.booleanOrNull ?: false)
        _historyEnabled = MutableStateFlow((o?.get("historyEnabled") as? JsonPrimitive)?.booleanOrNull ?: false)
        portValue = (o?.get("port") as? JsonPrimitive)?.intOrNull?.takeIf { it in PORT_RANGE } ?: DEFAULT_PORT
        if (tokenFile.isFile) runCatching { token() }.getOrNull()?.let { migrateTaskOwner(RemoteOwnership.of(it)) }
    }

    /** Switch to another listening port (when the computer connection is on, the caller rebinds and rewrites the connection info); [port] must be within [PORT_RANGE]. */
    @Synchronized fun setPort(port: Int) {
        require(port in PORT_RANGE) { "port must be in $PORT_RANGE" }
        if (port == portValue) return
        portValue = port
        save()
    }

    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    val historyEnabled: StateFlow<Boolean> = _historyEnabled.asStateFlow()

    /** Applies to authenticated USB and private-network clients; older settings grant no history access. */
    @Synchronized fun setHistoryEnabled(on: Boolean) {
        _historyEnabled.value = on
        save()
    }

    @Synchronized fun setEnabled(on: Boolean) {
        _enabled.value = on
        save()
    }

    /** The current access token; if there's none yet (or it can't be read), generate one and store it. */
    @Synchronized fun token(): String {
        cachedToken?.let { return it }
        val stored = runCatching { if (tokenFile.isFile) String(cipher.decrypt(tokenFile.readBytes()), Charsets.UTF_8) else null }.getOrNull()
        return stored?.takeIf { it.length >= MIN_TOKEN }?.also { cachedToken = it } ?: regenerate()
    }

    /** Switch to a new token: the old one is invalidated immediately, and connected computers must switch to the new one to keep using it; tasks already handed in still belong to the network token slot, so the new token still sees them. */
    @Synchronized fun regenerate(): String {
        val bytes = ByteArray(32).also(random::nextBytes)
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        dir.mkdirs()
        AtomicFiles.write(tokenFile, cipher.encrypt(token.toByteArray(Charsets.UTF_8)), durable = false)
        cachedToken = token
        return token
    }

    @Synchronized private fun save() {
        dir.mkdirs()
        AtomicFiles.write(file, buildJsonObject {
            put("enabled", _enabled.value); put("port", port); put("historyEnabled", _historyEnabled.value)
        }.toString(), durable = false)
    }

    companion object {
        const val DEFAULT_PORT = 8765
        /** Allowed port range; the same for reading and writing. */
        val PORT_RANGE = 1024..65535
        private const val MIN_TOKEN = 32
    }
}
