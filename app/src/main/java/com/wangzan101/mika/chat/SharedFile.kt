// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat

import kotlinx.serialization.Serializable

/** A file exported to "Download/Mika", shown in the conversation as a file card. [uri] is the MediaStore content URI, used to open it. */
@Serializable
data class SharedFile(val name: String, val size: Long = 0, val savedAs: String = "", val uri: String = "", val sha256: String? = null)
