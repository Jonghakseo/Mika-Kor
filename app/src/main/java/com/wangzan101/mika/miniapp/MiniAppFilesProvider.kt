// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.miniapp

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import java.io.File
import java.util.UUID

/**
 * "Share" or "Open" on a file under data/files in a mini app page: copy it to `cache/miniapp-share/<random>/` first, then hand out a read-only URI,
 * so the mini app's own data directory is never exposed directly. Copies are cleared when the system clears the cache, and [copy] also deletes those older than a day along the way.
 */
class MiniAppFilesProvider : FileProvider() {
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r") throw SecurityException("read-only")
        return super.openFile(uri, mode)
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        private const val DIR = "miniapp-share"
        private const val KEEP_MS = 24 * 60 * 60 * 1000L

        /**
         * Copies [file] and returns a read-only URI to hand out; the copy is named [name] (the original name by default; .txt is added when it is to be viewed as text);
         * throws [java.io.FileNotFoundException] when the file does not exist.
         */
        fun copy(context: Context, file: File, name: String = file.name): Uri {
            if (!file.isFile) throw java.io.FileNotFoundException(file.name)
            return write(context, name) { file.copyTo(it) }
        }

        /** Has [fill] write a file named [name] in a new random directory and returns its read-only URI (exported packages go through here too). */
        fun write(context: Context, name: String, fill: (File) -> Unit): Uri {
            val root = File(context.cacheDir, DIR)
            val cutoff = System.currentTimeMillis() - KEEP_MS
            root.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.deleteRecursively() }
            val out = File(root, UUID.randomUUID().toString()).apply { mkdirs() }.resolve(name)
            fill(out)
            return getUriForFile(context, "${context.packageName}.miniappfiles", out)
        }
    }
}
