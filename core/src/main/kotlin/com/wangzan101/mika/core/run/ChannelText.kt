// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.run

/**
 * Outbound text handling shared by the four chat channels: first convert the Markdown the model wrote into a format the channel can display,
 * then split it into several messages by that channel's per-message length cap. Every channel API goes through here before sending text, instead of each having its own copy.
 */
enum class ChannelMarkup {
    /** Discord supports Markdown natively; send it as is. */
    Markdown,

    /** Slack mrkdwn: single asterisks for bold, underscores for italics, `<url|text>` links. */
    SlackMrkdwn,

    /** Plain text with markup removed: WeChat, Telegram (parse_mode is not enabled, so markup would show verbatim). */
    Plain,
}

object ChannelText {

    /** Convert the format, then split; empty text returns an empty list. Only plain-text channels keep the indentation of the line after a cut (see [split]). */
    fun prepare(text: String, markup: ChannelMarkup, maxLen: Int): List<String> =
        split(format(text, markup), maxLen, keepIndent = markup == ChannelMarkup.Plain)

    fun format(text: String, markup: ChannelMarkup): String = when (markup) {
        ChannelMarkup.Markdown -> text
        ChannelMarkup.SlackMrkdwn -> convert(text, slack = true)
        ChannelMarkup.Plain -> convert(text, slack = false)
    }

    /**
     * Each piece is at most [maxLen] UTF-16 units. In the last 2/3 of the window, look in turn for: a blank line (paragraph), a newline,
     * sentence-ending punctuation (`。！？；!?` and a `.` followed by whitespace), a space; only if none is found, hard-cut, and a hard cut never splits a surrogate pair.
     * Whitespace at the cut does not go into the next piece; with [keepIndent], the indentation of the first line of the next piece is kept. Markdown channels don't keep it:
     * a cut doesn't reopen a code block fence, so indentation at the start of a line there may be taken as formatting.
     */
    fun split(text: String, maxLen: Int, keepIndent: Boolean = true): List<String> {
        require(maxLen > 1)
        val normalized = text.trim()
        if (normalized.isEmpty()) return emptyList()
        val out = mutableListOf<String>()
        var pos = 0
        while (pos < normalized.length) {
            if (normalized.length - pos <= maxLen) {
                out += normalized.substring(pos)
                break
            }
            val slice = normalized.substring(pos, pos + maxLen)
            val floor = maxLen / 3
            val cut = slice.lastIndexOf("\n\n").takeIf { it > floor }
                ?: slice.lastIndexOf('\n').takeIf { it > floor }
                ?: sentenceEnd(slice).takeIf { it > floor }
                ?: slice.lastIndexOf(' ').takeIf { it > floor }
                ?: if (slice[maxLen - 1].isHighSurrogate()) maxLen - 1 else maxLen
            out += normalized.substring(pos, pos + cut).trimEnd()
            pos += cut
            val skipFrom = pos
            while (pos < normalized.length && normalized[pos].isWhitespace()) pos++
            // When the skipped whitespace contains a newline, go back to just after the last newline: the indentation at the start of the next line (code, stack traces) is kept
            val lineStart = normalized.lastIndexOf('\n', pos - 1)
            if (keepIndent && lineStart >= skipFrom) pos = lineStart + 1
        }
        return out.filter { it.isNotEmpty() }
    }

    /** The position after the last sentence end (cut after the punctuation); -1 if none is found. */
    private fun sentenceEnd(slice: String): Int {
        for (i in slice.length - 1 downTo 0) {
            val c = slice[i]
            if (c in CJK_SENTENCE_END) return i + 1
            if (c in ASCII_SENTENCE_END && i + 1 < slice.length && slice[i + 1].isWhitespace()) return i + 1
        }
        return -1
    }

    private fun convert(text: String, slack: Boolean): String {
        val out = StringBuilder()
        var rest = text
        while (true) {
            val open = FENCE_OPEN.find(rest) ?: break
            out.append(convertProse(rest.substring(0, open.range.first), slack))
            val bodyStart = open.range.last + 1
            val close = FENCE_CLOSE.find(rest, bodyStart)
            val body = if (close == null) rest.substring(bodyStart) else rest.substring(bodyStart, close.range.first)
            // Code block contents are kept as is; Slack uses ``` fences without a language tag, plain text just drops the fences.
            if (slack) out.append("```").append(escapeSlack(body.trimEnd('\n'))).append("```")
            else out.append(body.trimEnd('\n'))
            if (close == null) { rest = ""; break }
            rest = rest.substring(close.range.last + 1)
        }
        out.append(convertProse(rest, slack))
        return out.toString()
    }

    private fun convertProse(text: String, slack: Boolean): String {
        if (text.isEmpty()) return text
        // Replace inline code with placeholders first, so the asterisks and square brackets inside are not converted; match triple backticks before single backticks.
        val codes = mutableListOf<String>()
        var s = INLINE_TRIPLE_CODE.replace(text) { m ->
            codes += m.groupValues[1]
            "\u0000${codes.size - 1}\u0000"
        }
        s = INLINE_CODE.replace(s) { m ->
            codes += m.groupValues[1]
            "\u0000${codes.size - 1}\u0000"
        }
        if (slack) s = escapeSlack(s)
        val links = mutableListOf<String>()
        s = LINK.replace(s) { m ->
            val label = m.groupValues[1]
            val url = m.groupValues[2]
            links += if (slack) "<$url|$label>" else if (label.isBlank() || label == url) url else "$label ($url)"
            "\u0002${links.size - 1}\u0002"
        }
        s = HEADING.replace(s) { m -> if (slack) "\u0001${m.groupValues[1].trim()}\u0001" else m.groupValues[1].trim() }
        s = BOLD.replace(s) { m -> if (slack) "\u0001${m.groupValues[1].ifEmpty { m.groupValues[2] }}\u0001" else m.groupValues[1].ifEmpty { m.groupValues[2] } }
        s = ITALIC.replace(s) { m -> if (slack) "_${m.groupValues[1]}_" else m.groupValues[1] }
        s = STRIKE.replace(s) { m -> if (slack) "~${m.groupValues[1]}~" else m.groupValues[1] }
        s = RULE.replace(s, "")
        s = BULLET.replace(s) { m -> "${m.groupValues[1]}• " }
        if (!slack) s = QUOTE.replace(s, "")
        s = s.replace('\u0001', '*')
        s = LINK_TOKEN.replace(s) { m -> links[m.groupValues[1].toInt()] }
        return CODE_TOKEN.replace(s) { m ->
            val code = codes[m.groupValues[1].toInt()]
            if (slack) "`${escapeSlack(code)}`" else code
        }
    }

    /** Slack requires escaping & < >; a > at the start of a line is a quote marker and is kept. */
    private fun escapeSlack(s: String): String = s.split('\n').joinToString("\n") { line ->
        val quote = if (line.startsWith(">")) ">" else ""
        quote + line.substring(quote.length).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    }

    private const val CJK_SENTENCE_END = "。！？；…"
    private const val ASCII_SENTENCE_END = ".!?;"
    // Recognize fenced code blocks per CommonMark: opening and closing fences both at the start of a line (at most 3 spaces of indentation); an inline ```x``` counts as inline code.
    private val FENCE_OPEN = Regex("(?m)^ {0,3}```[^\\n`]*(?:\\r?\\n|\\z)")
    private val FENCE_CLOSE = Regex("(?m)^ {0,3}```[ \\t]*(?=\\r?\\n|\\z)")
    private val INLINE_TRIPLE_CODE = Regex("```((?:(?!```)[^\\n])+?)```")
    private val INLINE_CODE = Regex("`([^`\\n]+)`")
    private val LINK = Regex("!?\\[([^\\]\\n]*)]\\((\\S+?)\\)")
    private val HEADING = Regex("(?m)^#{1,6}[ \\t]+(.+?)[ \\t#]*$")
    private val BOLD = Regex("\\*\\*(?=\\S)(.+?)(?<=\\S)\\*\\*|__(?=\\S)(.+?)(?<=\\S)__")
    private val ITALIC = Regex("(?<![\\w*])\\*(?=\\S)([^*\\n]+?)(?<=\\S)\\*(?![\\w*])")
    private val STRIKE = Regex("~~(?=\\S)(.+?)(?<=\\S)~~")
    private val BULLET = Regex("(?m)^([ \\t]*)[-*+][ \\t]+")
    private val RULE = Regex("(?m)^[ \\t]*([-*_])(?:[ \\t]*\\1){2,}[ \\t]*$")
    private val QUOTE = Regex("(?m)^>[ \\t]?")
    private val LINK_TOKEN = Regex("\u0002(\\d+)\u0002")
    private val CODE_TOKEN = Regex("\u0000(\\d+)\u0000")
}
