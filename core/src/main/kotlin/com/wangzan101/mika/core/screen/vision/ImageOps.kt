// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.vision

/**
 * Image processing interface: input is encoded image bytes (screenshot PNG etc.), output is likewise encoded bytes.
 * Box coordinates [box] are [left, top, right, bottom], normalized to 0–999, the same convention as the bounds of screen-reading elements.
 */
interface ImageOps {
    fun size(img: ByteArray): Pair<Int, Int>

    /** 8×8 grayscale average hash; the smaller the [hamming] distance between two frames, the more alike they are. */
    fun aHash(img: ByteArray): Long

    /** Compress before sending to the model: the long side is at most [maxSide]. */
    fun toJpeg(img: ByteArray, maxSide: Int = 1280, quality: Int = 80): ByteArray

    /** Draw a red frame [expandPx] outside [box]. */
    fun drawFrame(img: ByteArray, box: IntArray, expandPx: Int = 3, strokePx: Int = 4): ByteArray

    fun crop(img: ByteArray, box: IntArray): ByteArray

    fun scale(img: ByteArray, factor: Double): ByteArray

    /** Per-pixel ARGB, row-major. */
    fun pixels(img: ByteArray): IntArray

    /** Almost entirely black: that is what a screenshot of a protected page looks like. */
    fun isMostlyBlack(img: ByteArray): Boolean
}

fun hamming(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)
