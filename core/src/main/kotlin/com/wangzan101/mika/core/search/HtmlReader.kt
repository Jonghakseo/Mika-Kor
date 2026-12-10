// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.search

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/**
 * Read a page of HTML into text for the model: title, body (headings prefixed with #, list items with -) and the links in the page.
 * Scripts, styles, navigation, footers, sidebars and forms are removed; when the page has only one article only that is read, otherwise main if there is one, and the whole body if there is neither.
 */
internal object HtmlReader {
    data class Read(val title: String, val text: String, val links: List<String>)

    private const val MAX_LINKS = 50
    private val DROP = "script, style, noscript, template, svg, canvas, iframe, nav, footer, aside, form, button, select, " +
        "[hidden], [aria-hidden=true], [role=navigation], [role=banner], [role=contentinfo]"
    private val BLOCKS = setOf(
        "p", "div", "section", "article", "main", "header", "blockquote", "figure", "figcaption", "table", "thead", "tbody",
        "tr", "ul", "ol", "dl", "dt", "dd", "hr", "address", "details", "summary",
    )

    fun read(doc: Document): Read {
        val title = doc.title().trim()
        doc.select(DROP).remove()
        val articles = doc.select("article")
        val root = articles.singleOrNull() ?: doc.selectFirst("main, [role=main]") ?: doc.body() ?: return Read(title, "", emptyList())
        val prose = StringBuilder()
        val blocks = mutableListOf<String>()
        render(root, prose, blocks)
        flushProse(prose, blocks)
        val links = root.select("a[href]").map { it.absUrl("href") }
            .filter { it.startsWith("http://") || it.startsWith("https://") }.distinct().take(MAX_LINKS)
        return Read(title, blocks.joinToString("\n\n"), links)
    }

    /** [cell] true means we are inside a table cell (see the pre branch). */
    private fun render(node: Node, out: StringBuilder, blocks: MutableList<String>, cell: Boolean = false) {
        when (node) {
            is TextNode -> out.append(node.text())
            is Element -> {
                val tag = node.normalName()
                when {
                    tag == "br" -> out.append('\n')
                    tag.length == 2 && tag[0] == 'h' && tag[1] in '1'..'6' -> {
                        out.append("\n\n").append("#".repeat(tag[1] - '0')).append(' ')
                        node.childNodes().forEach { render(it, out, blocks, cell) }
                        out.append("\n\n")
                    }
                    // No blank lines between list items: each item only breaks a line before it; the list itself is a block and breaks a line when it ends
                    tag == "li" -> {
                        out.append("\n- ")
                        node.childNodes().forEach { render(it, out, blocks, cell) }
                    }
                    tag == "pre" -> {
                        val pre = node.wholeText()
                        if (pre.isNotBlank()) {
                            // A pre inside a cell is the text of that cell: join it into the body flow so the following " | " connects; making it a block of its own would break the row apart
                            if (cell) out.append(pre)
                            else {
                                flushProse(out, blocks)
                                blocks += pre
                            }
                        }
                    }
                    tag == "td" || tag == "th" -> {
                        node.childNodes().forEach { render(it, out, blocks, cell = true) }
                        out.append(" | ")
                    }
                    tag in BLOCKS -> {
                        out.append('\n')
                        node.childNodes().forEach { render(it, out, blocks, cell) }
                        out.append('\n')
                    }
                    else -> node.childNodes().forEach { render(it, out, blocks, cell) }
                }
            }
        }
    }

    /** Body text has blank lines and spaces tidied as usual; preformatted blocks are kept separately. */
    private fun flushProse(prose: StringBuilder, blocks: MutableList<String>) {
        val text = tidy(prose)
        if (text.isNotEmpty()) blocks += text
        prose.clear()
    }

    /** Trim leading and trailing whitespace on each line, and merge consecutive blank lines into one. */
    private fun tidy(raw: CharSequence): String {
        val lines = raw.lines().map { it.replace(SPACES, " ").trim().removeSuffix(" |").trim() }
        val out = StringBuilder()
        var blank = false
        for (line in lines) {
            if (line.isEmpty()) {
                blank = out.isNotEmpty()
                continue
            }
            if (blank) out.append('\n')
            if (out.isNotEmpty()) out.append('\n')
            out.append(line)
            blank = false
        }
        return out.toString()
    }

    private val SPACES = Regex("[ \\t\\u00A0]+")
}
