// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.proactive

import com.wangzan101.mika.core.proactive.ContactPoolData
import com.wangzan101.mika.core.workspace.AtomicFiles
import com.wangzan101.mika.settings.KeyCipher
import java.io.File
import java.io.IOException

/**
 * Learned contacts, encrypted as a whole into `proactive/contacts.bin` (AES-GCM; in production `KeystoreKeyCipher("mika-proactive-contacts")`),
 * kept apart from the topic pool ([TopicPoolFile]), each with its own key. It holds other people's display names (notification titles), votes for type and relationship, days, linked topic ids,
 * and the identity ids that are "no longer recorded" after deletion; no message text. Same approach as [com.wangzan101.mika.memory.EncryptedMemoryFile]:
 * write a temp file, then rename atomically; a file that is really broken is renamed aside and we start empty; one that can't be read right now (keystore busy, key fetch error) throws as usual and the file is left alone (what counts as broken: see [StoreCodec]).
 * The renamed old files, like those of [TopicPoolFile], are deleted together when the user deletes things.
 */
class ContactPoolFile(dir: File, private val cipher: KeyCipher, private val clock: () -> Long = System::currentTimeMillis) : ContactPoolStore {
    private val poolDir = File(dir, "proactive")
    private val file = File(poolDir, FILE)
    private val tmp = File(poolDir, "$FILE.tmp")

    /** Read it; empty when there is no file. Also empty after a broken file is renamed aside. */
    @Synchronized
    override fun load(): ContactPoolData {
        if (!file.exists()) return ContactPoolData()
        val bytes = file.readBytes() // Can't read: that is an IO failure, throw as usual
        return StoreCodec.read(bytes, cipher, ContactPoolData.serializer(), VERSION) ?: run {
            moveAside()
            ContactPoolData()
        }
    }

    @Synchronized
    override fun save(data: ContactPoolData) {
        poolDir.mkdirs()
        val bytes = cipher.encrypt(StoreCodec.write(ContactPoolData.serializer(), data, VERSION))
        AtomicFiles.write(file, bytes, durable = true, temp = tmp)
    }

    /** Delete the old files renamed aside (`$FILE.broken-…`). */
    @Synchronized
    override fun dropBroken() {
        poolDir.listFiles { f -> f.name.startsWith("$FILE.broken-") }.orEmpty().forEach(::delete)
    }

    /** Delete everything: the file, the temp file, the old files renamed aside. */
    @Synchronized
    override fun wipe() {
        delete(file)
        delete(tmp)
        dropBroken()
    }

    private fun delete(f: File) {
        if (f.exists() && !f.delete()) throw IOException("could not delete ${f.name}")
    }

    private fun moveAside() {
        AtomicFiles.quarantine(file, AtomicFiles.Quarantine.MoveBroken, now = clock())
    }

    companion object {
        /** The version of the current on-disk format; a newer one read from disk is left alone (see [StoreCodec]). Bump it when a format change would make old code fail or lose data. */
        const val VERSION = 1
        const val FILE = "contacts.bin"
        const val KEY_ALIAS = "mika-proactive-contacts"
    }
}
