// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.proactive

import com.wangzan101.mika.core.proactive.TopicPoolData
import com.wangzan101.mika.core.workspace.AtomicFiles
import com.wangzan101.mika.settings.KeyCipher
import java.io.File
import java.io.IOException

/**
 * The digested topic pool, encrypted whole into `proactive/topics.bin` (AES-GCM, in production `KeystoreKeyCipher("mika-proactive-topics")`).
 * It holds only topic names, kinds, counts and times, no notification text. Follows the approach of [com.wangzan101.mika.memory.EncryptedMemoryFile]:
 * write a temp file then rename it atomically; if really broken, rename it aside and start empty; if it can't be read right now (keystore busy, key error), throw as usual with the file untouched (what counts as broken: see [StoreCodec]).
 * The renamed old file can't be seen in the UI or read back, it is only kept as a record: deleted along with anything the user deletes ([dropBroken]), and deleted whole on "Clear all" ([wipe]).
 */
class TopicPoolFile(dir: File, private val cipher: KeyCipher, private val clock: () -> Long = System::currentTimeMillis) : TopicPoolStore {
    private val poolDir = File(dir, "proactive")
    private val file = File(poolDir, FILE)
    private val tmp = File(poolDir, "$FILE.tmp")

    /** Reads it; an empty pool if there is no file. Also an empty pool after a broken file is moved aside. */
    @Synchronized
    override fun load(): TopicPoolData {
        if (!file.exists()) return TopicPoolData()
        val bytes = file.readBytes() // Can't read: that is an IO failure, throw as usual
        return StoreCodec.read(bytes, cipher, TopicPoolData.serializer(), VERSION) ?: run {
            moveAside()
            TopicPoolData()
        }
    }

    @Synchronized
    override fun save(data: TopicPoolData) {
        poolDir.mkdirs()
        val bytes = cipher.encrypt(StoreCodec.write(TopicPoolData.serializer(), data, versionOf(data)))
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
        /**
         * The current format version of this stored file; a newer one that is read is left untouched (see [StoreCodec]). Increment it when the format changes such that old code reading it would fail or lose data.
         * Version 2: added merged topic names ([TopicPoolData.merged]). Code that only knows version 1 can read it, but drops them on the next save,
         * and the merged names would be started again as a separate topic.
         */
        const val VERSION = 2

        /** Which version to write this content as: with no merged names it is identical to what version 1 writes, so still write 1 (switching back to an old version still reads it as usual). */
        fun versionOf(data: TopicPoolData): Int = if (data.merged.isEmpty()) 1 else VERSION
        const val FILE = "topics.bin"
        const val KEY_ALIAS = "mika-proactive-topics"
    }
}
