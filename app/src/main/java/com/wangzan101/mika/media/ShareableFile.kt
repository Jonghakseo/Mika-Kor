// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.media

import android.net.Uri

/** A file that can be handed to another app to read: content URI and MIME. */
class ShareableFile(val uri: Uri, val mime: String)
