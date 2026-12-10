// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task.ui

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import com.wangzan101.mika.settings.ui.models.use

class TaskReportExportTest {
    private val report = TaskReport(TimelineHeader("查询 <车票> & 时间", emptyList(), "已完成", verdict = "", duration = "2 分钟", modelCalls = 1),
        "## 结果\n\n**最低票价： **302 元。**正常粗体**\n\n| 车次 | 票价 |\n| --- | --- |\n| G6042 | ¥302 |\n\n- 中文项目\n- 第二项\n\n[来源](https://example.com/?a=1&b=2)\n\n```\na < b && c\nline2\n```", emptyList())

    @Test fun markdownAndPlainTextKeepFullAnswerAndUnicode() {
        val md = ByteArrayOutputStream().also { TaskReportExport.write(report, TaskReportExport.Format.Markdown, it) }.toString("UTF-8")
        assertTrue(md.contains("| **G6042** | **¥302** |"))
        assertTrue(md.contains("**最低票价：** **302 元**"))
        assertTrue(md.contains("**正常粗体**"))
        val txt = ByteArrayOutputStream().also { TaskReportExport.write(report, TaskReportExport.Format.Text, it) }.toString("UTF-8")
        assertTrue(txt.contains("G6042\t¥302"))
        assertTrue(txt.contains("中文项目")); assertFalse(txt.contains("**"))
        assertTrue(txt.contains("a < b && c\nline2"))
    }

    @Test fun docxContainsValidPackageUnicodeStylesListsAndTables() {
        val bytes = ByteArrayOutputStream().also { TaskReportExport.write(report, TaskReportExport.Format.Word, it) }.toByteArray()
        val parts = mutableMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) { val entry = zip.nextEntry ?: break; parts[entry.name] = zip.readBytes() }
        }
        assertEquals(setOf("[Content_Types].xml", "_rels/.rels", "word/document.xml", "word/styles.xml", "word/_rels/document.xml.rels"), parts.keys)
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        parts.forEach { (_, bytes) -> factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes)) }
        val document = factory.newDocumentBuilder().parse(ByteArrayInputStream(parts.getValue("word/document.xml")))
        val text = document.documentElement.textContent
        assertTrue(text.contains("查询 <车票> & 时间"))
        assertTrue(text.contains("中文项目")); assertTrue(text.contains("https://example.com/?a=1&b=2"))
        val ns = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        assertEquals(1, document.getElementsByTagNameNS(ns, "tbl").length)
        assertTrue(document.getElementsByTagNameNS(ns, "b").length > 0)
        assertTrue(document.getElementsByTagNameNS(ns, "br").length > 0)
    }
    @Test fun copiedPlainTextKeepsHeaderAndAnswerWithoutMarkup() {
        val text = TaskReportExport.text(report)
        assertTrue(text.startsWith("查询 <车票> & 时间"))
        assertTrue(text.contains("已完成 · 2 分钟"))
        assertTrue(text.contains("G6042"))
        assertTrue(text.contains("中文项目"))
        assertFalse(text.contains("**"))
        assertFalse(text.contains("## "))
    }

    @Test fun literalMarkdownInsideCodeIsNeverRewritten() {
        val source = "`**原样： **`\n\n```text\n**原样： **\n```"
        assertEquals(source, TaskReportExport.displayMarkdown(source))
    }

    @Test fun requestedFactsAreEmphasizedWithoutChangingLinksOrExistingBold() {
        val source = "**结论：**优先 G6042，11月12日 18:18，¥302。[链接](https://example.com/18:18)"
        val display = TaskReportExport.displayMarkdown(source, "找最低价车票，告诉我出发时间")
        assertTrue(display.contains("**结论：** 优先 **G6042**"))
        assertTrue(display.contains("**11月12日** **18:18**，**¥302**"))
        assertTrue(display.contains("https://example.com/18:18"))
        assertFalse(display.contains("****"))
    }

    /** 한국어 과제: 값을 물었으면 원화 금액을, 시간·일정을 물었으면 날짜·시각·열차 번호를 굵게 한다. 묻지 않았으면 그대로 둔다. */
    @Test fun koreanFactsAreEmphasizedWhenTheGoalAsksForThem() {
        val source = "**결론:** KTX 107이 가장 싸요. 12월 25일 오전 9시 30분 출발, 59,800원이에요. [링크](https://example.com/09:30)"
        val display = TaskReportExport.displayMarkdown(source, "부산 가는 기차표 가격이랑 출발 시간 알려 줘")
        assertTrue(display, display.contains("**KTX 107**"))
        assertTrue(display, display.contains("**12월 25일** **오전 9시 30분**"))
        assertTrue(display, display.contains("**59,800원**"))
        assertTrue(display.contains("https://example.com/09:30"))
        assertFalse(display.contains("****"))
        // 걸린 시간(3시간)은 시각이 아니다. 값이나 일정을 묻지 않은 과제에서는 아무것도 굵게 하지 않는다
        assertFalse(TaskReportExport.displayMarkdown("서울에서 부산까지 3시간 걸려요", "부산 가는 기차 시간 알려 줘").contains("**"))
        assertEquals(source.replace("**결론:**KTX", "**결론:** KTX"), TaskReportExport.displayMarkdown(source, "메모 정리해 줘"))
    }

    /** The goal taken out of the app by copy, share or save to file is the original text: mini app page value marks are removed. */
    @Test fun exportedGoalDropsPageValueMarks() {
        val asked = report.copy(header = report.header.copy(goal = "查 " + com.wangzan101.mika.core.miniapp.PageValues.mark("牛奶")))
        val md = TaskReportExport.markdown(asked)
        assertTrue(md.startsWith("# 查 牛奶\n"))
        assertFalse(md.any { it == com.wangzan101.mika.core.miniapp.PageValues.OPEN || it == com.wangzan101.mika.core.miniapp.PageValues.CLOSE })
    }

    /** 한국향 포크(5차 리뷰 반영): 단위를 이어 쓴 한국어 금액은 통째로 굵게 한다. */
    @Test fun koreanAmountsWithChainedUnitsAreEmphasizedWhole() {
        fun shown(answer: String) = TaskReportExport.displayMarkdown(answer, "전세 가격 알려 줘")
        assertEquals("월세는 **3만 5천원**이에요", shown("월세는 3만 5천원이에요"))
        assertEquals("보증금 **2천만 원**", shown("보증금 2천만 원"))
        assertEquals("매매가 **1억 2천만 원**", shown("매매가 1억 2천만 원"))
        assertEquals("관리비 **3만5000원**, 배송비 **3,000원**", shown("관리비 3만5000원, 배송비 3,000원"))
        // 수량 뒤의 금액은 금액만, 「3원색」은 금액이 아니다
        assertEquals("성인 2 **3만원**", shown("성인 2 3만원"))
        assertEquals("3원색 인쇄", shown("3원색 인쇄"))
    }

    /** 한국향 포크(5차 리뷰 반영): 한글이 없는 목표에서는 한국어용 강조가 돌지 않는다. 영어 목표의 동작은 원본 그대로다. */
    @Test fun goalsWithoutHangulAreNotTouchedByTheKoreanRules() {
        val subtitle = "The first line starts at 00:01:05 and costs 3,000원"
        assertEquals(subtitle, TaskReportExport.displayMarkdown(subtitle, "Fix the sync of movie.srt"))
        val train = "KTX 107 leaves at 09:30"
        assertEquals(train, TaskReportExport.displayMarkdown(train, "Book KTX 107 to Busan"))
        // 한국어 목표에서는 열차 이름을 대문자로 쓴 것만 본다
        assertTrue(TaskReportExport.displayMarkdown(train, "부산 가는 KTX 알려 줘").contains("**KTX 107**"))
        assertFalse(TaskReportExport.displayMarkdown("자막 파일은 12:30에 끝나요", "movie.srt 자막 고쳐 줘").contains("**"))
    }
}
