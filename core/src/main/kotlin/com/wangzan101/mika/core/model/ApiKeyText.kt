// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

import okhttp3.Request

/**
 * How a pasted API key is taken.
 *
 * OkHttp 4.12's `Headers.checkValue` only accepts tab and U+0020..U+007E. `\n`, `\r`, other control characters below 0x20,
 * and any character above 0x7E (Chinese, emoji, full-width symbols) throw [IllegalArgumentException] when the Request is built,
 * and this happens before the request is sent, so the caller's network try/catch doesn't cover it.
 *
 * Invisible characters such as zero-width ones and the BOM are removed outright, and what remains can still be used as a normal key. Newlines (`\n`, `\r`) and other characters that can't go in a request header
 * are left as they are and marked [Notice.IllegalCharacters] by [Accepted.notice]; the caller must not send or save them.
 */
object ApiKeyText {
    enum class Notice {
        /** Nothing was removed, and all characters fit in a request header. */
        None,
        /** Only invisible characters such as zero-width ones and the BOM were removed; what remains is a usable key. */
        InvisibleRemoved,
        /** Still contains characters that can't go in a request header (including newlines). These characters were not changed. */
        IllegalCharacters,
    }

    data class Accepted(val text: String, val notice: Notice)

    /**
     * Takes the key per input (a paste or an edit): removes invisible zero-width characters / BOM and changes no other character.
     * `\n` and `\r` stay in the text and, like Chinese characters and emoji, count as not fitting in a request header.
     * Leading and trailing whitespace is kept and handled by `trim()` on save; ordinary spaces in the middle are kept too and sent to the provider as before.
     */
    fun accept(raw: String): Accepted {
        var removedInvisible = false
        val kept = StringBuilder(raw.length)
        for (c in raw) {
            if (isInvisible(c)) removedInvisible = true else kept.append(c)
        }
        val text = kept.toString()
        val notice = when {
            !isHeaderLegal(text) -> Notice.IllegalCharacters
            removedInvisible -> Notice.InvisibleRemoved
            else -> Notice.None
        }
        return Accepted(text, notice)
    }

    /**
     * Whether all of [value] can go into an OkHttp header value. An empty string is fine; tab and U+0020..U+007E are fine;
     * other control characters and non-ASCII are not. Checks the whole value that will go into the header (including the `Bearer ` prefix).
     */
    fun isHeaderLegal(value: String): Boolean = value.all { c -> c == '\t' || c.code in 0x20..0x7E }

    /** Zero-width characters, the BOM, and format characters that change text direction. These often come along when pasting and are not part of the key. */
    private fun isInvisible(c: Char): Boolean = when (c) {
        '\u061C', // ARABIC LETTER MARK
        '\u180E', // MONGOLIAN VOWEL SEPARATOR
        '\uFEFF', // BOM / ZERO WIDTH NO-BREAK SPACE
        -> true
        in '\u200B'..'\u200F', // ZWSP, ZWNJ, ZWJ, LRM, RLM
        in '\u202A'..'\u202E', // Bidi embedding / override
        in '\u2060'..'\u2069', // Word joiner, invisible operators, bidi isolates
        -> true
        else -> false
    }
}

/**
 * Puts [value] into the header named [name]. When invalid, throws [ModelError.IllegalHeader] without calling OkHttp
 * (the message of the [IllegalArgumentException] it throws contains the header's raw text, which would write the key into the logs).
 */
fun Request.Builder.headerOrReject(name: String, value: String): Request.Builder {
    if (!ApiKeyText.isHeaderLegal(value)) throw ModelError.IllegalHeader(name)
    return header(name, value)
}
