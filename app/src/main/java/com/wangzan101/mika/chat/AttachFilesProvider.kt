// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat

import android.content.ContentValues
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider

/**
 * content:// URIs for chat-screen attachments (see res/xml/attach_files.xml); not exported, only granted temporarily when used:
 * - camera/: photos taken by the system camera are written here (the camera app is granted write access to that one file when taking the photo), then copied into the conversation workspace on send;
 * - viewing/: a copy made from the workspace when a sent photo or file is opened, handed read-only to the in-app viewer (or another app the user picks).
 * The workspace itself is not exposed. Read-only except camera/; no deleting, no inserting.
 */
class AttachFilesProvider : FileProvider() {
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r" && uri.pathSegments.firstOrNull() != CAMERA) throw SecurityException("read-only")
        return super.openFile(uri, mode)
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        /** Matches the name in attach_files.xml: the first segment of the URI. */
        const val CAMERA = "camera"

        fun authority(packageName: String) = "$packageName.attachfiles"
    }
}
