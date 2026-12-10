// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

/**
 * Cut to at most [max] UTF-16 units without splitting a character in two: supplementary characters such as emoji are a surrogate pair taking two units; when the cut falls in the middle, step back one -
 * half a surrogate becomes `3F` when encoded to UTF-8 before a request or writing to disk, and both the model and the user see a question mark. Don't step back when that would leave nothing ([max] is 1 and the text starts with an emoji).
 */
fun String.takeWhole(max: Int): String = substring(0, wholeEnd(0, max))

/** End (exclusive) of at most [max] units starting at [from]; when the cut falls inside a surrogate pair, step back one (see [takeWhole]). */
fun String.wholeEnd(from: Int, max: Int): Int {
    val end = from + max.coerceIn(0, (length - from).coerceAtLeast(0))
    return if (end - 1 > from && end < length && this[end - 1].isHighSurrogate() && this[end].isLowSurrogate()) end - 1 else end
}

/** Take at most [max] trailing UTF-16 units; when the start falls inside a surrogate pair, step forward one (symmetric with [takeWhole]). */
fun String.takeLastWhole(max: Int): String {
    val start = length - max.coerceIn(0, length)
    val whole = if (start in 1 until length && this[start].isLowSurrogate() && this[start - 1].isHighSurrogate()) start + 1 else start
    return substring(whole)
}
