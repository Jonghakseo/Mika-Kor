// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.proactive

import com.wangzan101.mika.core.proactive.NoticeJournal
import com.wangzan101.mika.core.proactive.NoticeJournalData
import com.wangzan101.mika.core.workspace.AtomicFiles
import com.wangzan101.mika.settings.KeyCipher
import java.io.File
import java.io.IOException

/**
 * The notification journal (notification text for the daily digest, see [com.wangzan101.mika.core.proactive.NoticeJournal]), encrypted as a whole into
 * `proactive/journal.bin` (AES-GCM; in production `KeystoreKeyCipher("mika-proactive-journal")`), with a key separate from the topic pool's and the contacts'.
 * It holds notification titles and bodies, kept for at most two days. Written to a temp file, then renamed atomically.
 *
 * One difference from the topic pool: a file that is really broken is **deleted outright**, not renamed aside. This is text other people sent, so no hidden copy that can't be deleted is kept.
 * One that can't be read right now (keystore busy, key fetch error) throws as usual and the file is left alone (what counts as broken: see [StoreCodec]); if it stays unreadable and the file hasn't been written for two days, it is deleted.
 */
class NoticeJournalFile(dir: File, private val cipher: KeyCipher, private val clock: () -> Long = System::currentTimeMillis) : NoticeJournalStore {
    private val poolDir = File(dir, "proactive")
    private val file = File(poolDir, FILE)
    private val tmp = File(poolDir, "$FILE.tmp")

    /** Read it; null when there is no file, or the file was broken (and deleted). */
    @Synchronized
    override fun load(): NoticeJournalData? {
        if (!file.exists()) return null
        val data = try {
            StoreCodec.read(file.readBytes(), cipher, NoticeJournalData.serializer(), VERSION)
        } catch (e: Exception) {
            // Can't read right now: leave the file alone and throw as usual. But the text should only be kept for two days: if this file hasn't been written for two days, everything in it has expired,
            // and it can't be left lying around just because it stays unreadable: delete it
            if (clock() - file.lastModified() > NoticeJournal.KEEP_MS) wipe()
            throw e
        }
        if (data == null) wipe()
        return data
    }

    @Synchronized
    override fun save(data: NoticeJournalData) {
        poolDir.mkdirs()
        val bytes = cipher.encrypt(StoreCodec.write(NoticeJournalData.serializer(), data, VERSION))
        AtomicFiles.write(file, bytes, durable = true, temp = tmp)
    }

    /** Delete everything (the file and the temp file); works even when it can't be read. */
    @Synchronized
    override fun wipe() {
        for (f in listOf(file, tmp)) if (f.exists() && !f.delete()) throw IOException("could not delete ${f.name}")
    }

    companion object {
        /** The version of the current on-disk format; a newer one read from disk is left alone (see [StoreCodec]). Bump it when a format change would make old code fail or lose data. */
        const val VERSION = 1
        const val FILE = "journal.bin"
        const val KEY_ALIAS = "mika-proactive-journal"
    }
}
