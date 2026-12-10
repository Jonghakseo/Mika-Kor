// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.media

import android.graphics.Bitmap
import java.nio.ByteBuffer

/**
 * Copies one ImageReader frame (RGBA_8888) into the bitmap [target], allocated by row stride (rowStride / pixelStride).
 * The last row may lack alignment padding, making the buffer shorter than the whole bitmap: then it is first padded into a buffer of equal length before copying, so copyPixelsFromBuffer doesn't throw.
 * [scratch] is the buffer used for padding last time; returns the one used this time (possibly new), which the caller stores and passes back for the next frame.
 */
fun copyStridedFrame(target: Bitmap, src: ByteBuffer, scratch: ByteBuffer?): ByteBuffer? {
    src.rewind()
    val needed = target.byteCount
    if (src.remaining() >= needed) {
        target.copyPixelsFromBuffer(src)
        return scratch
    }
    val s = scratch?.takeIf { it.capacity() == needed } ?: ByteBuffer.allocateDirect(needed)
    s.clear()
    s.put(src)
    s.rewind()
    target.copyPixelsFromBuffer(s)
    return s
}
