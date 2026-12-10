// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.safety.verify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * Three kinds of correct answers the catch-all wrongly rejected (the original wording from real-device records and the web page text read), each with counterexamples: evidence only proves what it can prove, and wrong answers are always stopped.
 * - Run clock: when the question or the evidence says "明天" (tomorrow) or "周二" (Tuesday), the day worked out from the clock;
 * - Simple arithmetic: a formula written out in the answer (a operator b = c), with a and b both matched in the evidence; rounding when it says explicitly it is approximate ("约", ≈);
 * - Truncation: when the answer itself shortens a quote with … and the line on screen is complete, it isn't truncation.
 */
class GroundingRecordedRunsTest {
    /** The day of the check in the record: 2026-10-24, a Saturday. */
    private val today = LocalDate.of(2026, 10, 24)

    private val beijingPage = listOf(
        "18:00更新 | 数据来源 中央气象台",
        "周末两天（10月24日至25日），我国华东沿海多地仍有降雨，其中今天雨势较强；同时，西北地区东部和华北等地降水增多。",
        "25日（明天） 小雨 12℃/9℃ <3级",
        "26日（后天） 阴转晴 16℃/6℃ <3级",
    ).joinToString("\n")
    private val beijingGoal = "用网页查一下明天北京的天气,告诉我最高和最低气温"
    private val beijingAnswer = "明天(10月25日,周日)北京天气已查到。\n\n- 天气:小雨\n- 最高气温:12℃\n- 最低气温:9℃\n\n" +
        "依据:中国天气网北京7天预报页面,「25日(明天)」一栏显示「小雨 12℃/9℃ <3级」,更新时间 18:00,数据来源中央气象台。"

    // Observed in web-weather-beijing: the page only says "25日(明天)" (25th (tomorrow)), and the answer's converted "10月25日" (Oct 25) was treated as a date not found
    @Test fun dateResolvedFromRunClockIsKnown() {
        val without = Grounding.check(beijingGoal, beijingAnswer, listOf(beijingPage))
        assertEquals(false, without.found)
        assertEquals(listOf("10月25日"), without.unmatched.map { it.text })
        assertEquals(true, Grounding.check(beijingGoal, beijingAnswer, listOf(beijingPage), today).found)
        // web-weather-three-cities: written with the year as "2026年10月25日" it works the same
        val cities = "中国天气网(weather.com.cn)明天(2026年10月25日)三城市最高气温如下:\n\n• 北京:最高 12℃(明天 小雨,12℃/9℃)\n\n" +
            "依据:中国天气网 7 天预报页面,北京显示\"25日(明天) 小雨 12℃/9℃\"。"
        assertEquals(true, Grounding.check("用网页查北京明天的最高气温", cities, listOf(beijingPage), today).found)
        // The page says "周二" (Tuesday): Tuesday is "10月27日" (Oct 27)
        val week = "27日（周二） 晴 16℃/2℃ <3级"
        assertEquals(true, Grounding.check("北京周二天气", "周二(10月27日)北京晴,最高气温:16℃\n依据:「晴 16℃/2℃」", listOf(week), today).found)
    }

    @Test fun clockOnlyVouchesForRelativeDaysTheEvidenceMentions() {
        fun unmatched(answer: String, page: String = beijingPage, goal: String = beijingGoal) =
            Grounding.check(goal, answer, listOf(page), today).unmatched.map { it.text }
        // "周二" appears only in the answer: neither the question nor the page mentions Tuesday, so the clock doesn't vouch for it
        assertEquals(listOf("10月27日"), unmatched("周二(10月27日)北京晴,最高气温:12℃\n依据:「小雨 12℃/9℃ <3级」"))
        // The question and the page talk about tomorrow (the 25th) and the day after (the 26th): the 27th is wrong
        assertEquals(listOf("10月27日"), unmatched(beijingAnswer.replace("10月25日", "10月27日"), beijingPage + "\n29日 小雨 10月29日"))
        // No relative wording in the question or the page: even a date within the week isn't vouched for by the clock
        val plainPage = "25日 小雨 12℃/9℃ <3级"
        assertEquals(listOf("10月25日"), unmatched("明天(10月25日)北京小雨,最高气温:12℃\n依据:「小雨 12℃/9℃ <3级」", plainPage, "北京天气"))
        // When the answer says the date was read from the page (in a quote, in the basis), the clock doesn't vouch for it
        assertTrue("10月25日" in unmatched("明天北京「10月25日 小雨」,最高气温:12℃\n依据:「小雨 12℃/9℃ <3级」"))
        assertEquals(listOf("10月25日"), unmatched("明天(10月25日)北京小雨,最高气温:12℃\n依据:页面写着 10月25日 小雨 12℃/9℃"))
        // Times of day are never vouched for by the clock
        assertEquals(listOf("10:27"), unmatched("今天 10:27 更新,明天小雨,最高气温:12℃\n依据:「小雨 12℃/9℃ <3级」"))
        // A date far away
        assertEquals(listOf("11月5日"), unmatched(beijingAnswer.replace("10月25日", "11月5日")))
        // The clock only vouches for dates, not numbers: an invented temperature is still stopped
        assertEquals(listOf("31"), unmatched(beijingAnswer.replace("最高气温:12℃", "最高气温:31℃")))
    }

    private val riverPages = listOf(
        "长江，中国境内太平洋水系河流，最后注入东海。全长6363千米 [16]（一说有6236千米，一说6380千米，一说6397千米，一说 6403千米，一说6300余千米 [66]）。是中国、亚洲第一大河。",
        "黄河，是位于中国北方地区的大河，最后在东营市垦利区流入渤海。黄河全长约5464千米 [51]，流域面积约79.47万平方千米。",
        "web_navigate:网址 https://baike.example.com/cj,网页标题「长江（中国境内太平洋水系河流）_百科」",
        "web_navigate:网址 https://baike.example.com/hh,网页标题「黄河（中国北方独流入渤海水系河流）_百科」",
    )
    private val riverGoal = "用网页分别查一下长江和黄河的全长,告诉我哪条更长、大约长多少公里"
    private fun riverAnswer(diff: String) = "长江和黄河的全长都已在百度百科词条正文中查到:\n\n" +
        "- 长江:全长 6363 千米(词条还注明另有 6236、6380、6397、6403、6300 余千米等说法)。\n- 黄河:全长约 5464 千米。\n\n" +
        "对比结果:长江更长,$diff。\n\n" +
        "依据:百度百科「长江(中国境内太平洋水系河流)」词条正文「全长6363千米」;「黄河(中国北方独流入渤海水系河流)」词条正文「全长约5464千米」。"

    // Observed in web-rivers-length-compare: the difference 899 = 6363 − 5464 is naturally not on screen. It counts only with the formula written out and both operands in the evidence
    @Test fun explicitComputationOfGroundedNumbersIsGrounded() {
        assertEquals(true, Grounding.check(riverGoal, riverAnswer("6363−5464=899 公里"), riverPages).found)
        assertEquals(true, Grounding.check(riverGoal, riverAnswer("6363 千米 - 5464 千米 = 899 千米"), riverPages).found)
        // Rounding to trailing zeros happens only when approximation is stated explicitly (≈, "= 约")
        assertEquals(true, Grounding.check(riverGoal, riverAnswer("6363−5464≈900 公里"), riverPages).found)
        assertEquals(true, Grounding.check(riverGoal, riverAnswer("6363−5464=约900 公里"), riverPages).found)
        // Percentages: the result of ÷ is rounded to the decimal places written
        assertEquals(true, Grounding.check(riverGoal, riverAnswer("6363÷5464=116.5%"), riverPages).found)
        // Difference of prices
        val prices = listOf("手机 ¥1999", "耳机 ¥299")
        assertEquals(true, Grounding.check("比较价格", "手机 ¥1999,耳机 ¥299,¥1999 − ¥299 = ¥1700\n依据:「手机 ¥1999」", prices).found)
        // A single number stated as approximate equals the number in the evidence when rounded to the precision written
        assertEquals(emptyList<String>(), Grounding.check("多少钱", "售价约 2000元\n依据:「售价 1999元」", listOf("售价 1999元")).unmatched.map { it.text })
    }

    @Test fun inventedNumberIsStillRejected() {
        fun unmatched(goal: String, answer: String, screens: List<String>) = Grounding.check(goal, answer, screens).unmatched.map { it.text }
        // No formula written: the difference is just "not on screen"
        assertEquals(listOf("899"), unmatched(riverGoal, riverAnswer("比黄河长约 899 公里"), riverPages))
        assertEquals(listOf("1234"), unmatched(riverGoal, riverAnswer("比黄河长 1234 公里"), riverPages))
        // The formula is wrong
        assertEquals(listOf("999"), unmatched(riverGoal, riverAnswer("6363−5464=999 公里"), riverPages))
        // An approximation can't be so coarse that it matches a wide range of numbers: 1000 is more than 10% away from 899
        assertEquals(listOf("1000"), unmatched(riverGoal, riverAnswer("6363−5464≈1000 公里"), riverPages))
        // The operands are not in the evidence
        assertEquals(listOf("5063", "1300"), unmatched(riverGoal, riverAnswer("6363−5063=1300 公里"), riverPages))
        // Exactly the difference of the two prices, but no formula written: words like "共" (total) and "相差" (difference) don't count as evidence
        val prices = listOf("手机 ¥1999", "耳机 ¥299")
        assertEquals(listOf("1700"), unmatched("比较价格", "手机 ¥1999,耳机 ¥299,共 ¥1700\n依据:「手机 ¥1999」", prices))
        assertEquals(listOf("1700"), unmatched("比较价格", "手机 ¥1999,耳机 ¥299,平板 ¥1700\n依据:「手机 ¥1999」", prices))
        // Invented percentages: 96% is neither 100% nor 40%
        assertTrue("100" in unmatched("电量多少", "电量:100%\n依据:「电量 96%」", listOf("电量 96%")))
        assertTrue("40" in unmatched("电量多少", "电量 96%,已用约 40%\n依据:「电量 96%」", listOf("电量 96%")))
        // Not stated as approximate: 1999 yuan is not 2000 yuan
        assertEquals(listOf("2000"), unmatched("多少钱", "售价 2000元\n依据:「售价 1999元」", listOf("售价 1999元")))
        // A result computed from numbers given in the question must still be read on screen (calculator task: the screen only shows the expression, not the result)
        assertEquals(listOf("3950.6"), unmatched("用计算器算 98765 除以 25", "98765÷25=3950.6\n依据:计算器屏上「98765÷25」", listOf("98765÷25")))
    }

    // Observed in web-rivers-length-compare: the 899 inside the URL hash of an image on the page was taken as a number on screen
    @Test fun numbersOnScreenMustBeWholeTokens() {
        val hash = "https://bkimg.cdn.bcebos.com/smart/d50735fae6cd7b899e51bc8a177c55a7d933c895a038-bkimg-process,v_1"
        val answer = riverAnswer("比黄河长约 899 公里")
        assertEquals(listOf("899"), Grounding.check(riverGoal, answer, riverPages + hash).unmatched.map { it.text })
        assertEquals(emptyList<String>(), Grounding.check(riverGoal, answer, riverPages + "长江比黄河长约 899 公里").unmatched.map { it.text })
        // Numbers inside ids and version numbers stuck to letters don't count; units written attached (128GB), decimals and thousands separators still count
        assertEquals(false, Grounding.check("编号", "编号是 899 号码\n依据:「订单」", listOf("订单 a3f899c")).found)
        assertEquals(true, Grounding.check("存储多少", "存储:128GB\n依据:「存储 128GB」", listOf("存储 128GB")).found)
        assertEquals(true, Grounding.check("价格", "价格:1,299.50元\n依据:「价格」", listOf("价格 ¥1,299.50")).found)
        // A code embedded among letters is compared as one word: G7541 matches, an invented G9999 is stopped
        assertEquals(emptyList<String>(), Grounding.check("车次", "车次:G7541\n依据:「预订G7541次车」", listOf("预订G7541次车05:52从上海虹桥出发")).unmatched.map { it.text })
        assertEquals(listOf("G9999"), Grounding.check("车次", "车次 G9999 05:52 出发\n依据:「预订G7541次车」", listOf("预订G7541次车05:52从上海虹桥出发")).unmatched.map { it.text })
        // Dates likewise: the 1025 in a URL is not "10月25日"
        assertEquals(listOf("10月25日"), Grounding.check("哪天", "日期是 10月25日\n依据:「图片」", listOf("图片 https://x.cn/p/img10x25b.jpg")).unmatched.map { it.text })
    }

    // Numbers in the question are recognized by value: the question says 1000.0, the answer writes 1000, and it isn't treated as a value to find on screen
    @Test fun goalNumbersAreKnownByValue() {
        assertEquals(true, Grounding.check("用计算器算 1000.0 除以 8", "1000 除以 8 等于 125.0\n依据:计算器屏上「125」", listOf("125")).found)
    }

    private val trainRows = listOf(
        "预订G7541次车05:52从上海虹桥出发，06:51到杭州东,当日到达历时00:59的车票",
        "预订G1321次车06:07从上海虹桥出发，06:56到杭州东,当日到达历时00:49的车票",
        "预订G7331次车06:13从上海虹桥出发，07:07到杭州东,当日到达历时00:54的车票",
    ).joinToString("\n")
    private val trainAnswer = "明天(2026-10-25)上海到杭州的高铁车次:\n\n| G7541 | 上海虹桥 05:52 | 杭州东 06:51 |\n| G1321 | 上海虹桥 06:07 | 杭州东 06:56 |\n\n" +
        "依据:12306 官网余票页查询结果列表,页面元素逐条显示\"预订G7541次车05:52从上海虹桥出发,06:51到杭州东…\"\"预订G1321次车06:07从上海虹桥出发,06:56到杭州东…\"等车次信息。"

    // Observed in web-12306-trains: the answer itself left out the second half of a quote with …, the rows on screen were complete, and it was judged as a truncated basis
    @Test fun agentEllipsisOnCompleteLineIsNotTruncation() {
        assertFalse(Grounding.builtOnTruncated(trainAnswer, listOf(trainRows)))
        val pass = Verification(Verdict.Pass, listOf(CriterionCheck("列出至少三个车次号", "met", "预订G7541次车05:52从上海虹桥出发")), "屏上有")
        assertEquals(Verdict.Pass, Verifier.backstop(pass, "在 12306 上查明天上海到杭州的高铁", trainAnswer, listOf(trainRows), imageSent = false, today).verdict)
    }

    @Test fun truncatedScreenLineIsStillTruncation() {
        // The line on screen is itself truncated (ends with …), and the answer's quote runs right up to the cut: only part of it was seen
        val cut = "预订G7541次车05:52从上海虹桥出发，06:51到杭州东…\n预订G1321次车06:07从上海虹桥出发，06:56到杭州东…"
        assertTrue(Grounding.builtOnTruncated(trainAnswer, listOf(cut)))
        // The quote starts with …, and the first part of the line on screen is cut off
        assertTrue(Grounding.builtOnTruncated("标题是「…到杭州东,当日到达」", listOf("…到杭州东,当日到达")))
        assertFalse(Grounding.builtOnTruncated("标题是「…到杭州东,当日到达」", listOf(trainRows)))
    }

    // ---------- Literal check only: a correct answer is not blocked for its wording (real-device record emu-web-smoke-2), a wrong one is still blocked ----------

    private val doubanRows = listOf("1", "肖申克的救赎 / The Shawshank Redemption", "9.7 3353059人评价", "4", "阿甘正传 / Forrest Gump", "9.5 2465343人评价",
        "5", "千与千寻 / 千と千尋の神隠し", "9.4 2577773人评价").joinToString("\n")

    // Measured in web-douban-top-five: once the next line's list number was removed, "9.5" and the next line's "千与千寻" were joined into "9.5千"; the read date written in the basis was taken as a date to check
    @Test fun answerLinesAreNotJoinedAndBasisProseIsNotAClaim() {
        val a = "前五如下:\n\n1. 肖申克的救赎 — 评分 9.7\n4. 阿甘正传 — 评分 9.5\n5. 千与千寻 — 评分 9.4\n\n" +
            "依据:网页正文「1 肖申克的救赎 … 9.7 3353059人评价」「4 阿甘正传 … 9.5 2465343人评价」「5 千与千寻 … 9.4 2577773人评价」(movie.douban.com/top250,2026-10-24 读取)。"
        val g = Grounding.check("豆瓣 Top250 前五的电影名和评分", a, listOf(doubanRows), today)
        assertEquals(g.unmatched.toString(), true, g.found)
        assertFalse(g.claims.toString(), g.claims.any { "千" in it.text && it.kind == Grounding.Kind.Number })
        // Quotes in the basis are still checked: a made-up count or a wrongly quoted title is blocked
        assertEquals(false, Grounding.check("豆瓣前五", a.replace("2577773人评价", "2577999人评价"), listOf(doubanRows), today).found)
        assertEquals(false, Grounding.check("豆瓣前五", a.replace("「5 千与千寻", "「5 天空之城"), listOf(doubanRows), today).found)
    }

    // Measured in web-rivers-length-compare: "黄河:全长约 5464 千米(词条正文「…」)" was taken as "label: value", and the whole passage was required to be on screen
    @Test fun unquotedLabelValuesAreNotLiteralClaims() {
        val a = "- 黄河:全长约 5464 千米(词条正文「全长约5464千米 [51],流域面积约79.47万平方千米」)\n依据:黄河词条「全长约5464千米 [51],流域面积约79.47万平方千米」"
        assertEquals(true, Grounding.check(riverGoal, a, riverPages).found)
        assertEquals(listOf("5465"), Grounding.check(riverGoal, a.replaceFirst("5464 千米", "5465 千米"), riverPages).unmatched.map { it.text })
    }

    // Measured in web-github-trending-top: in "今日 +N", N stands for a number the answer itself wrote; it is not text on the screen
    @Test fun quoteThatNamesTheAnswersOwnWordingIsNotAScreenClaim() {
        val page = listOf("## cloudflare / security-audit-skill", "JavaScript 43,250 2,699 Built by", "2,271 stars today")
        val a = "1. cloudflare / security-audit-skill — 43,250 颗星(今日 +2,271)\n说明:「今日 +N」是当天新增星标数。\n依据:「2,271 stars today」"
        assertEquals(true, Grounding.check("GitHub Trending 前三", a, page).found)
        // No matching number in the answer: the quote still has to be on screen; a made-up quote is blocked too
        assertEquals(false, Grounding.check("GitHub Trending 前三", a.replace("(今日 +2,271)", ""), page).found)
        assertEquals(false, Grounding.check("GitHub Trending 前三", a.replace("「今日 +N」", "「Top N」"), page).found)
    }

    // Measured in settings-android-version: split over two lines on screen; a digit wedged between letters in the quote (AQ3A) is not taken as a separate number
    @Test fun basisQuoteAcrossTwoLinesOfOneEntryLocates() {
        val about = listOf("当前 App:com.android.settings\nAndroid 版本\n15 AQ3A.240829.003")
        val a = "安卓版本是 Android 15(系统版本号 AQ3A.240829.003)。\n依据:关于手机页显示「Android 版本：15 AQ3A.240829.003」"
        assertEquals(true, Grounding.check("安卓版本", a, about).found)
        // The parts of a quote have to be in one place: parts split across two reads do not count as located
        val split = listOf("当前 App:com.android.settings\nAndroid 版本\n16", "15 AQ3A.240829.003")
        assertEquals(false, Grounding.check("安卓版本", a, split).found)
    }
}
