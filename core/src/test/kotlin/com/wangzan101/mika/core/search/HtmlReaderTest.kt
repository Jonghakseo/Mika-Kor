// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.search

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Reads a web page as text for the model: a pre inside a table cell is that cell's text and doesn't break the table row;
 * a pre outside tables is still its own block, with indentation kept.
 */
class HtmlReaderTest {
    private fun text(html: String) = HtmlReader.read(Jsoup.parse(html)).text

    @Test fun preformattedTextInsideACellKeepsTheRowOnOneLine() {
        assertEquals("a | c | b", text("<table><tr><td>a</td><td><pre><code>c</code></pre></td><td>b</td></tr></table>"))
    }

    @Test fun multilinePreformattedTextInACellKeepsTheSeparatorsWithTheirCells() {
        assertEquals("a | x\ny | b", text("<table><tr><td>a</td><td><pre>x\n    y</pre></td><td>b</td></tr></table>"))
    }

    /** When a cell nests a block element (div), it breaks lines by itself (with or without pre); pre must not break the cell one more time. */
    @Test fun preformattedTextNestedInACellReadsLikeTheSameCellWithoutPre() {
        fun row(cell: String) = text("<table><tr><td>a</td><td>$cell</td><td>b</td></tr></table>")
        assertEquals(row("<div>c</div>"), row("<div><pre><code>c</code></pre></div>"))
    }

    @Test fun preformattedTextOutsideTablesStaysItsOwnBlock() {
        assertEquals("Before\n\nif x:\n    run()\n\nAfter", text("<p>Before</p><pre>if x:\n    run()</pre><p>After</p>"))
    }
}
