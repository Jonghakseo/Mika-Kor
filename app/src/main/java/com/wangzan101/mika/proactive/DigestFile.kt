// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.proactive

import com.wangzan101.mika.core.proactive.DigestData
import com.wangzan101.mika.core.workspace.AtomicFiles
import com.wangzan101.mika.settings.KeyCipher
import java.io.File
import java.io.IOException

/**
 * Lines gathered by the daily digest (see [com.wangzan101.mika.core.proactive.DigestPool]), encrypted as a whole into `proactive/digest.bin`
 * (AES-GCM; in production `KeystoreKeyCipher("mika-proactive-digest")`). The lines are written by the model from notifications and are about what other people sent:
 * like the notification journal, a file that is really broken is deleted outright, not renamed aside; one that can't be read right now (keystore busy, key fetch error) throws as usual and the file is left alone;
 * what counts as broken: see [StoreCodec].
 */
class DigestFile(dir: File, private val cipher: KeyCipher) : DigestStore {
    private val poolDir = File(dir, "proactive")
    private val file = File(poolDir, FILE)
    private val tmp = File(poolDir, "$FILE.tmp")

    @Synchronized
    override fun load(): DigestData {
        if (!file.exists()) return DigestData()
        val bytes = file.readBytes() // Can't read: that is an IO failure, throw as usual
        return StoreCodec.read(bytes, cipher, DigestData.serializer(), VERSION) ?: run {
            wipe()
            DigestData()
        }
    }

    @Synchronized
    override fun save(data: DigestData) {
        poolDir.mkdirs()
        val bytes = cipher.encrypt(StoreCodec.write(DigestData.serializer(), data, VERSION))
        AtomicFiles.write(file, bytes, durable = true, temp = tmp)
    }

    @Synchronized
    override fun wipe() {
        for (f in listOf(file, tmp)) if (f.exists() && !f.delete()) throw IOException("could not delete ${f.name}")
    }

    companion object {
        /** The version of the current on-disk format; a newer one read from disk is left alone (see [StoreCodec]). Bump it when a format change would make old code fail or lose data. */
        const val VERSION = 1
        const val FILE = "digest.bin"
        const val KEY_ALIAS = "mika-proactive-digest"
    }
}
