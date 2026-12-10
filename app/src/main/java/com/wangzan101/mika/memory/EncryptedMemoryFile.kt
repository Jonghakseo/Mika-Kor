// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.memory

import android.security.keystore.UserNotAuthenticatedException
import com.wangzan101.mika.core.learn.memory.MemoryItem
import com.wangzan101.mika.core.learn.memory.MemoryPersistence
import com.wangzan101.mika.core.workspace.AtomicFiles
import com.wangzan101.mika.settings.KeyCipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyStoreException
import java.security.ProviderException

/**
 * The whole memory encrypted as `memory/memory.bin` (AES-GCM; the key is given by the caller, in production `KeystoreKeyCipher("mika-memory")`).
 * Writes a temp file and then renames it atomically, so the file is either complete ciphertext or unchanged.
 * When it can't be decrypted (key lost) or the content is corrupt: it is not overwritten but renamed and set aside, starting from empty; [brokenNotice] is for the UI's notice.
 */
class EncryptedMemoryFile(
    dir: File,
    private val cipher: KeyCipher,
    private val clock: () -> Long,
) : MemoryPersistence {
    private val memDir = File(dir, "memory")
    private val file = File(memDir, FILE)
    private val tmp = File(memDir, "$FILE.tmp")
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(MemoryItem.serializer())

    private val _brokenNotice = MutableStateFlow<String?>(null)
    /** Name of the corrupt file set aside; null = no problem so far. */
    val brokenNotice: StateFlow<String?> = _brokenNotice.asStateFlow()

    @Synchronized
    override fun load(): List<MemoryItem> {
        if (!file.exists()) return emptyList()
        val bytes = file.readBytes() // Failing to read is an IO fault: thrown as usual, not treated as a corrupt file
        return try {
            json.decodeFromString(serializer, cipher.decrypt(bytes).toString(Charsets.UTF_8))
        } catch (e: Exception) {
            // The keystore being temporarily unavailable (not unlocked, busy) doesn't mean the file is corrupt: throw, read again next time, never set it aside
            if (e is UserNotAuthenticatedException || e is KeyStoreException || e is ProviderException) throw e
            // Key invalidated, authentication failed, truncated, bad JSON: all set aside, so the next write doesn't overwrite it
            moveAside()
            emptyList()
        }
    }

    @Synchronized
    override fun save(items: List<MemoryItem>) {
        memDir.mkdirs()
        val bytes = cipher.encrypt(json.encodeToString(serializer, items).toByteArray(Charsets.UTF_8))
        // Persist to disk first, then rename: a power loss can't leave a renamed but empty file
        AtomicFiles.write(file, bytes, durable = true, temp = tmp)
    }

    /** "Clear all": deletes the memory file (including corrupt files set aside). The caller rebuilds the key after deleting the alias. */
    @Synchronized
    fun wipe() {
        memDir.listFiles()?.forEach { it.delete() }
        _brokenNotice.value = null
    }

    private fun moveAside() {
        _brokenNotice.value = AtomicFiles.quarantine(file, AtomicFiles.Quarantine.MoveBroken, now = clock())!!.name
    }

    private companion object {
        const val FILE = "memory.bin"
    }
}
