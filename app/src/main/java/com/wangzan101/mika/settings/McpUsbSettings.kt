// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import com.wangzan101.mika.core.mcp.McpUsb
import com.wangzan101.mika.core.remote.RemoteOwnership
import com.wangzan101.mika.core.workspace.AtomicFiles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.security.SecureRandom
import java.util.Base64

/**
 * Switch and token for the computer connection over USB (the kind the computer opens with adb). Independent of the local network kind ([McpSettings]), each with its own token.
 *
 * - Turning on generates a new token; turning on while already on keeps the existing one (the computer rerunning the command doesn't break what's already set up).
 * - Once listening, [publish] writes the connection info to [infoFile] (external files directory; since Android 11 only Mika and shell can read it).
 * - Turning off forgets the token (a new one the next time it's turned on) and deletes the connection info file.
 * - Doesn't survive reboots: the switch records which boot ([bootId]) turned it on; after a different boot it counts as off, and files left over from last time are cleared along the way.
 *
 * The token is also written in plaintext in the connection info file (the computer has to read it), so it's stored in plaintext in the App's own private directory too, without separate encryption.
 */
class McpUsbSettings(
    private val dir: File,
    private val bootId: () -> String,
    private val infoFile: () -> File?,
    private val random: SecureRandom = SecureRandom(),
    migrateTaskOwner: (String) -> Unit = {},
) {
    private val file = File(dir, "mcp-usb.json")
    private val _enabled = MutableStateFlow(false)
    @Volatile private var token: String? = null

    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    init {
        val o = runCatching { Json.parseToJsonElement(file.readText()) as? JsonObject }.getOrNull()
        val boot = (o?.get("boot") as? JsonPrimitive)?.content
        val t = (o?.get("token") as? JsonPrimitive)?.content?.takeIf { it.length >= MIN_TOKEN }
        // Old versions used the token digest as ownership; migrate its tasks before clearing the token from the previous boot.
        if (t != null) migrateTaskOwner(RemoteOwnership.of(t))
        if (boot != null && boot == bootId() && t != null) {
            token = t
            _enabled.value = true
        } else {
            file.delete()
            runCatching { infoFile()?.delete() }
        }
    }

    /** The token while on; null when off. */
    fun token(): String? = token

    /** Turn on; if already on, keep the existing token. Returns the current token. */
    @Synchronized fun enable(): String {
        token?.let { return it }
        val t = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
        dir.mkdirs()
        AtomicFiles.write(file, buildJsonObject { put("boot", bootId()); put("token", t) }.toString(), durable = false)
        token = t
        _enabled.value = true
        return t
    }

    /** Turn off: the token is voided immediately and the connection info file deleted. */
    @Synchronized fun disable() {
        token = null
        _enabled.value = false
        file.delete()
        unpublish()
    }

    /** Listening has started: write the connection info for the computer (write a temp file first, then rename, so the computer never reads half a file while reading). Does nothing when off. */
    @Synchronized fun publish(port: Int) {
        val t = token ?: return
        val f = infoFile() ?: return
        f.parentFile?.mkdirs()
        val ok = AtomicFiles.write(f, McpUsb.info(port, t, bootId()), durable = false,
            move = AtomicFiles.Move.Rename, fallback = AtomicFiles.Fallback.DeleteAndRetry)
        check(ok) { "rename failed" }
    }

    /** Not listening (didn't start, turned off): delete the connection info file so the script on the computer side knows it didn't start. */
    @Synchronized fun unpublish() {
        runCatching { infoFile()?.delete() }
    }

    private companion object {
        const val MIN_TOKEN = 32
    }
}
