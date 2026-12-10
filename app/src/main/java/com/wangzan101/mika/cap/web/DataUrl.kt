// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.web

import java.io.ByteArrayOutputStream
import java.util.Base64

/**
 * Content of a data: URL: the type in the header, followed by a Base64 or percent-encoded body.
 * Before decoding, the limit is checked by length (in Base64 every 4 characters are 3 bytes, in percent encoding each byte is at least 1 character), and anything over it is not decoded;
 * while decoding, the decoded size is checked after each written chunk and decoding stops at once when it goes over, instead of decoding everything before rejecting; the actual size is checked again at the end.
 * Undecodable content (bad Base64, incomplete percent escapes) gives [BAD].
 */
internal object DataUrl {
    /** Same wording as the reasons recorded on the download side. */
    const val TOO_LARGE = WebDownloads.TOO_LARGE
    const val BAD = "bad_data_url"

    /** The output buffer starts with this many reserved, instead of reserving the full length of the URL's body at once (the body can be up to 60 MiB). */
    private const val INITIAL_CAPACITY = 65_536
    /** Unescaped plain characters are written in chunks of this many, so a long body doesn't first get encoded into one big temporary UTF-8 array. */
    private const val PLAIN_CHUNK = 8_192

    sealed interface Content {
        data class Ok(val mime: String?, val bytes: ByteArray) : Content

        /** [mime] is parsed from the header when possible, used to name the failure record. */
        data class Failed(val mime: String?, val error: String) : Content
    }

    fun decode(url: String, maxBytes: Long): Content {
        val comma = url.indexOf(',')
        val header = if (comma < 0) "" else url.substring(0, comma)
        // The scheme name may be in any case (the download listener usually gives data:); strip it before taking the type
        val meta = header.dropWhile { it != ':' }.drop(1)
        val mime = meta.substringBefore(';').ifBlank { null }
        val base64 = header.endsWith(";base64", true)
        val payloadLength = if (comma < 0) 0L else (url.length - comma - 1).toLong()
        val limit = if (base64) maxBytes * 4 / 3 + 8 else maxBytes * 3
        if (payloadLength > limit) return Content.Failed(mime, TOO_LARGE)
        val bytes = try {
            if (base64) {
                Base64.getDecoder().decode(if (comma < 0) "" else url.substring(comma + 1))
            } else {
                // Read by range directly from the whole URL, without making another copy for the body
                decodePayload(url, if (comma < 0) url.length else comma + 1, url.length, maxBytes)
            }
        } catch (_: TooLarge) {
            return Content.Failed(mime, TOO_LARGE)
        } catch (_: Exception) {
            return Content.Failed(mime, BAD)
        }
        if (bytes.size > maxBytes) return Content.Failed(mime, TOO_LARGE)
        return Content.Ok(mime, bytes)
    }

    /** Went over the limit midway through decoding: [decode] records it as [TOO_LARGE], kept distinct from bad content. */
    private class TooLarge : Exception()

    /**
     * Non-Base64 content: + and spaces are kept as is, %HH gives one byte directly, unescaped Unicode is encoded as UTF-8.
     * The body runs from [from] up to [to] (exclusive); the size is checked after each written chunk, and decoding stops at once when it exceeds [maxBytes].
     */
    private fun decodePayload(url: String, from: Int, to: Int, maxBytes: Long): ByteArray {
        fun hex(c: Char) = when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> -1
        }
        val out = ByteArrayOutputStream(minOf(to - from, INITIAL_CAPACITY))
        fun check() {
            if (out.size().toLong() > maxBytes) throw TooLarge()
        }
        fun write(bytes: ByteArray) {
            out.write(bytes)
            check()
        }
        var start = from
        while (start < to) {
            if (url[start] != '%') {
                val end = url.indexOf('%', start).let { if (it < 0 || it > to) to else it }
                var i = start
                while (i < end) {
                    var j = minOf(end, i + PLAIN_CHUNK)
                    // Don't split surrogate pairs: if split, each half is encoded as ?
                    if (j < end && Character.isHighSurrogate(url[j - 1]) && Character.isLowSurrogate(url[j])) j++
                    write(url.substring(i, j).toByteArray(Charsets.UTF_8))
                    i = j
                }
                start = end
            } else {
                require(start + 2 < to) { "incomplete percent escape" }
                val high = hex(url[start + 1])
                val low = hex(url[start + 2])
                require(high >= 0 && low >= 0) { "invalid percent escape" }
                write(byteArrayOf(((high shl 4) or low).toByte()))
                start += 3
            }
        }
        return out.toByteArray()
    }
}
