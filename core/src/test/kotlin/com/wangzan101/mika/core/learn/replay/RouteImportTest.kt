// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.replay

import com.wangzan101.mika.core.tool.ToolIndex
import com.wangzan101.mika.core.tool.ToolInfo
import com.wangzan101.mika.core.tool.Verb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class RouteImportTest {
    private val tap = RouteStep("phone_tap", """{"ref":"@e1"}""",
        Selector("button", "签到", "jd:id/sign", listOf(10, 20, 30, 40), 0, uniqueAtRecord = true),
        Anchors("com.jingdong", listOf("我的")), Anchors("com.jingdong", listOf("签到成功")))

    private val mine = Route(
        id = "r1", template = "去京东签到", slots = 0, packages = listOf("com.jingdong"),
        appVersions = mapOf("com.jingdong" to "12.0"), steps = listOf(tap),
        successes = 7, consecutiveMisses = 1, missStep = 0, disabled = true, lastUsedMs = 123L,
    )

    private val tools = ToolIndex(listOf(object : ToolInfo {
        override val name = "phone_tap"
        override val verb = Verb.Tap
        override val capability = "phone"
        override val batchable = false
        override val routable = true
        override val label = null
    }))

    /** Exported text imported back: path, apps and template unchanged; one's own usage records are not carried out, and on accepting it gets a new ID and its name is taken from the title. */
    @Test fun exportThenImportRoundtrips() {
        val text = RouteImport.export(mine).encode()
        // Forwarded from a chat app it often has text before and after
        val share = RouteImport.parse("看看这条:\n$text\n好用", tools)
        assertEquals("去京东签到", share.title)
        val local = RouteImport.toLocal(share, "new", nowMs = 9L)
        assertEquals("new", local.id)
        assertEquals("去京东签到", local.title)
        assertEquals(mine.template, local.template)
        assertEquals(mine.packages, local.packages)
        assertEquals(mine.appVersions, local.appVersions)
        assertEquals(mine.steps, local.steps)
        assertEquals(0, local.successes)
        assertEquals(0, local.consecutiveMisses)
        assertNull(local.missStep)
        assertEquals(false, local.disabled)
        assertEquals(9L, local.lastUsedMs)
        assertEquals(RouteFingerprint.of(mine), RouteFingerprint.of(local))
        // When one with a name is exported again, the name goes with it
        assertEquals("京东签到 (2)", RouteImport.parse(RouteImport.export(local.copy(title = "京东签到 (2)")).encode(), tools).title)
    }

    /** Not a route, an unrecognized version, content that fails validation: each gives its reason and is not accepted. */
    @Test fun brokenContentFailsWithReason() {
        fun kind(text: String) = try {
            RouteImport.parse(text, tools); fail("should not parse: $text"); null
        } catch (e: RouteImportException) {
            e
        }
        val good = RouteImport.export(mine).encode()
        assertEquals(RouteImportException.Kind.NotRoute, kind("hello")!!.kind)
        assertEquals(RouteImportException.Kind.NotRoute, kind("{not json}")!!.kind)
        assertEquals(RouteImportException.Kind.NotRoute, kind("""{"a":1}""")!!.kind)
        assertEquals(RouteImportException.Kind.NotRoute, kind(good.take(good.length / 2) + "}")!!.kind)
        assertEquals(RouteImportException.Kind.NotRoute, kind(good.replace("\"fingerprint\"", "\"fp\""))!!.kind)
        assertEquals(RouteImportException.Kind.Unsupported, kind(good.replace("\"schema\":1", "\"schema\":2"))!!.kind)
        // Content was altered and the fingerprint wasn't updated with it
        val tampered = kind(good.replace("签到成功", "已签").replace("\"name\":\"签到\"", "\"name\":\"退出\""))!!
        assertEquals(RouteImportException.Kind.Invalid, tampered.kind)
        assertEquals(true, tampered.problems.any { it.startsWith("fingerprint") })
        // A tool this version doesn't know
        val unknown = kind(RouteImport.export(mine.copy(steps = listOf(tap.copy(tool = "no_such")))).encode())!!
        assertEquals(RouteImportException.Kind.Invalid, unknown.kind)
    }

    /** The same template counts as a duplicate; a saved copy is named with the first free number, and one that already has a number continues from it. */
    @Test fun duplicatesAndCopyNames() {
        val imported = RouteImport.toLocal(RouteImport.parse(RouteImport.export(mine).encode(), tools), "x", 0L)
        assertEquals(listOf(mine), RouteImport.duplicates(imported, listOf(mine, mine.copy(id = "r2", template = "去淘宝签到"))))
        assertEquals("京东签到", RouteImport.copyName("京东签到", setOf("去京东签到")))
        assertEquals("去京东签到 (2)", RouteImport.copyName("去京东签到", setOf("去京东签到")))
        assertEquals("去京东签到 (4)", RouteImport.copyName("去京东签到", setOf("去京东签到", "去京东签到 (2)", "去京东签到 (3)")))
        assertEquals("去京东签到 (3)", RouteImport.copyName("去京东签到 (2)", setOf("去京东签到", "去京东签到 (2)")))
    }

    /** Learning the same template again after accepting (putReplacing): the name given on import is kept. */
    @Test fun relearningKeepsImportedTitle() {
        val relearned = mine.copy(id = "r9", title = null)
        assertEquals("京东签到", replacing(relearned, listOf(mine.copy(title = "京东签到"))).title)
    }
}
