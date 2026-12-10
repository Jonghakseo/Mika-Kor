// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import android.content.Context
import com.wangzan101.mika.cap.web.WebProxy
import com.wangzan101.mika.core.net.NetProxy
import com.wangzan101.mika.core.net.ProxyAddress
import com.wangzan101.mika.core.workspace.AtomicFiles
import java.io.File

/**
 * Settings › Network proxy, in the form `http://[user:password@]host:port`; an empty string means none, connect directly.
 * The address may include an account and password, so like provider Keys it is encrypted with [KeyCipher] and stored in its own file, not in plaintext preferences, and never written to logs.
 *
 * Who uses it: Mika's own connections (calling models, listing models, token exchange in account sign-in, downloading updates, the built-in browser) go through [NetProxy], with this phone's and local network addresses connecting directly;
 * commands in Files & computing environment get it through environment variables when network access is allowed (see `AndroidSandbox`).
 *
 * It used to be only for the container, stored in `container-proxy.bin` (a different key): on the first read it's decrypted with [legacyCipher], stored the new way, and then the old file is deleted.
 */
class NetProxyStore(
    private val dir: File,
    private val cipher: KeyCipher,
    private val legacyCipher: KeyCipher? = null,
    /** Called after a new value is stored (so established connections reconnect with the new setting). */
    private val onChange: () -> Unit = {},
) {
    private val file = File(dir, FILE)
    private val legacy = File(dir, LEGACY_FILE)
    @Volatile private var cached: String? = null

    /** The stored proxy; an empty string if there's none or it can't be decrypted (phone changed, key gone). */
    @Synchronized fun get(): String {
        cached?.let { return it }
        migrate()
        val stored = runCatching { if (file.isFile) String(cipher.decrypt(file.readBytes()), Charsets.UTF_8) else "" }.getOrDefault("")
        return stored.also { cached = it }
    }

    /** Store [proxy] (trimmed at both ends); empty deletes the file. The caller checks it with [valid] first. */
    fun set(proxy: String) {
        synchronized(this) {
            val v = proxy.trim()
            require(valid(v)) { "not a proxy address" }
            if (v.isEmpty()) file.delete() else write(v)
            legacy.delete()
            cached = v
        }
        onChange()
    }

    /** The copy stored by the old version when it was only for the container: if it can be decrypted, store it the new way; if the new one already exists or it can't be decrypted, leave it alone, and it is deleted along with the next save of a new value. */
    private fun migrate() {
        val old = legacyCipher ?: return
        if (file.isFile || !legacy.isFile) return
        val v = runCatching { String(old.decrypt(legacy.readBytes()), Charsets.UTF_8) }.getOrNull() ?: return
        runCatching {
            if (v.isNotBlank()) write(v.trim())
            legacy.delete()
        }
    }

    private fun write(v: String) {
        dir.mkdirs()
        AtomicFiles.write(file, cipher.encrypt(v.toByteArray(Charsets.UTF_8)), durable = false)
    }

    companion object {
        private const val FILE = "net-proxy.bin"
        private const val LEGACY_FILE = "container-proxy.bin"
        private const val KEY_ALIAS = "mika-net-proxy"
        private const val LEGACY_KEY_ALIAS = "mika-container-proxy"

        /** An empty string (none), or a proxy address with scheme, host and port (http, https, socks5, socks5h), with no path after it. */
        fun valid(proxy: String): Boolean = ProxyAddress.valid(proxy)

        /** The human-readable form: without account and password (that line is visible on the settings page at any time). */
        fun display(proxy: String): String = ProxyAddress.parse(proxy)?.display.orEmpty()

        @Volatile private var instance: NetProxyStore? = null

        /** The instance used in the product; on first access [NetProxy.shared] is hooked up to it. */
        fun get(context: Context): NetProxyStore = instance ?: synchronized(this) {
            instance ?: NetProxyStore(
                File(context.applicationContext.filesDir, "settings"), KeystoreKeyCipher(KEY_ALIAS), KeystoreKeyCipher(LEGACY_KEY_ALIAS),
                onChange = { NetProxy.shared.changed(); WebProxy.apply(context.applicationContext) },
            ).also { store ->
                instance = store
                NetProxy.sharedSource = store::get
            }
        }
    }
}
