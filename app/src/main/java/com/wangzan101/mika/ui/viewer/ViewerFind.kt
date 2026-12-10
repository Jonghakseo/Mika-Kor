// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.ui.viewer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.wangzan101.mika.ui.FIND_LIMIT
import com.wangzan101.mika.ui.MdBlock
import com.wangzan101.mika.ui.findRanges

/**
 * Find state of the viewer page: whether it is open, what is searched, how many matches, and which one is current.
 * Matches are computed by the view currently shown and reported back through [report]; the input field and the count bar only read from here.
 */
internal class FindState {
    var active by mutableStateOf(false)
        private set
    var query by mutableStateOf("")
        private set
    var count by mutableStateOf(0)
        private set
    var index by mutableStateOf(0)
        private set

    /** Too many matches; only the first [FIND_LIMIT] were counted. */
    var more by mutableStateOf(false)
        private set

    fun open() { active = true }

    fun close() {
        active = false
        query = ""
        count = 0
        index = 0
        more = false
    }

    /** A new search term starts from the first match; the count is filled in through [report] once the view has computed it. */
    fun updateQuery(value: String) {
        if (value == query) return
        query = value
        index = 0
    }

    fun next() { if (count > 0) index = (index + 1) % count }

    fun prev() { if (count > 0) index = (index + count - 1) % count }

    /** Reported by the view after it has computed this round's matches. */
    fun report(hits: Int, more: Boolean) {
        count = hits
        this.more = more
        if (index >= count) index = 0
    }
}

/** One match in a text file: [chunk] is the chunk number, range is the position within that chunk. */
internal data class TextHit(val chunk: Int, val range: IntRange)

/** All matches in a text file; also records whether they were cut off for being too many. */
internal class TextFinds(val hits: List<TextHit>, val more: Boolean) {
    /** Positions to highlight in each chunk, grouped by chunk, so the list hands out only the few visible chunks. */
    val byChunk: Map<Int, List<IntRange>> = hits.groupBy({ it.chunk }, { it.range })
}

/** Find [query] in text shown in chunks; positions are computed per chunk, so a jump can go straight to that chunk. */
internal fun findInChunks(chunks: List<String>, query: String): TextFinds {
    if (query.isEmpty()) return TextFinds(emptyList(), more = false)
    val hits = ArrayList<TextHit>()
    chunks.forEachIndexed { index, chunk ->
        findRanges(chunk, query, FIND_LIMIT + 1 - hits.size).forEach { hits += TextHit(index, it) }
        if (hits.size > FIND_LIMIT) return TextFinds(hits.take(FIND_LIMIT), more = true)
    }
    return TextFinds(hits, more = false)
}

/**
 * One match in Markdown: [block] is the top-level block number, [text] is the text piece containing the match itself,
 * and [occurrence] is which occurrence it is within that piece - these two are how the display recognizes "the current match".
 * [piece] is the position of this text piece within the block: two pieces with the same text in one block (two table cells both containing "是" (yes)) are still two different matches.
 */
internal data class BlockHit(val block: Int, val text: CharSequence, val occurrence: Int, val piece: Int)

/** All matches in Markdown; also records whether they were cut off for being too many. */
internal class BlockFinds(val hits: List<BlockHit>, val more: Boolean)

/** Find [query] in the text pieces of Markdown; matches are recorded on top-level blocks, and a jump scrolls to that block. */
internal fun findInBlocks(blocks: List<MdBlock>, query: String): BlockFinds {
    if (query.isEmpty()) return BlockFinds(emptyList(), more = false)
    val hits = ArrayList<BlockHit>()
    val pieces = ArrayList<CharSequence>()
    blocks.forEachIndexed { index, block ->
        pieces.clear()
        block.textPieces(pieces)
        pieces.forEachIndexed { at, piece ->
            findRanges(piece, query, FIND_LIMIT + 1 - hits.size).forEachIndexed { occurrence, _ ->
                hits += BlockHit(index, piece, occurrence, at)
            }
            if (hits.size > FIND_LIMIT) return BlockFinds(hits.take(FIND_LIMIT), more = true)
        }
    }
    return BlockFinds(hits, more = false)
}

/** The text pieces of Markdown in display order: paragraphs, headings, code, blocks inside quotes and lists, table cells. */
internal fun MdBlock.textPieces(out: MutableList<CharSequence>) {
    when (this) {
        is MdBlock.Para -> out += text
        is MdBlock.Heading -> out += text
        is MdBlock.Code -> out += code
        is MdBlock.Quote -> blocks.forEach { it.textPieces(out) }
        is MdBlock.ListBlock -> items.forEach { item -> item.forEach { it.textPieces(out) } }
        is MdBlock.Table -> {
            out += header
            rows.forEach { row -> out += row }
        }
        MdBlock.Rule -> Unit
    }
}
