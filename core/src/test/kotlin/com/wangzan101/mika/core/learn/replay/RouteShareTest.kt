// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.replay

import com.wangzan101.mika.core.tool.ToolIndex
import com.wangzan101.mika.core.tool.ToolInfo
import com.wangzan101.mika.core.tool.Verb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteShareTest {
    private val tap = RouteStep("phone_tap", """{"ref":"@e1","snapshotId":"snap1"}""",
        Selector("button", "签到", "jd:id/sign", listOf(10, 20, 30, 40), 0, uniqueAtRecord = true),
        Anchors("com.jingdong", listOf("我的")), Anchors("com.jingdong", listOf("签到成功")))
    private val type = RouteStep("phone_type_text", """{"text":"{1}"}""",
        Selector("edittext", "", "jd:id/search", listOf(0, 0, 900, 60), 0),
        Anchors("com.jingdong", listOf("首页")), Anchors("com.jingdong", listOf("首页")))

    private fun route(vararg steps: RouteStep) = Route(
        id = "r1", template = "去京东签到", slots = 0, packages = listOf("com.jingdong"),
        appVersions = mapOf("com.jingdong" to "12.0"), steps = steps.toList(), lastUsedMs = 0L,
    )

    private val tools = ToolIndex(listOf(
        info("phone_tap", Verb.Tap, routable = true),
        info("phone_type_text", Verb.TypeText, routable = true),
        info("phone_run", Verb.PhoneRun, routable = false),
    ))

    private fun info(name: String, verb: Verb, routable: Boolean) = object : ToolInfo {
        override val name = name
        override val verb = verb
        override val capability = "phone"
        override val batchable = false
        override val routable = routable
        override val label = null
    }

    /** The fingerprint's notion of "the same route" matches [samePath]: anchors don't count; tools/args/targets do. */
    @Test fun fingerprintIgnoresAnchorsAndAgreesWithSamePath() {
        val a = route(tap)
        val otherAnchors = a.copy(steps = listOf(
            tap.copy(before = Anchors("com.jingdong", listOf("首页")), after = Anchors("com.jingdong", listOf("已签")))))
        assertEquals(RouteFingerprint.of(a), RouteFingerprint.of(otherAnchors))
        assertTrue(samePath(a, otherAnchors))
        // If any of template, args, target or app differs, it differs
        assertNotEquals(RouteFingerprint.of(a), RouteFingerprint.of(a.copy(template = "京东签到")))
        assertNotEquals(RouteFingerprint.of(a), RouteFingerprint.of(a.copy(steps = listOf(tap.copy(argsJson = "{}")))))
        assertNotEquals(RouteFingerprint.of(a), RouteFingerprint.of(a.copy(steps = listOf(
            tap.copy(target = tap.target!!.copy(ordinal = 1))))))
        assertNotEquals(RouteFingerprint.of(a), RouteFingerprint.of(a.copy(packages = listOf("com.jd"))))
        // Package name order doesn't affect the fingerprint
        assertEquals(RouteFingerprint.of(a.copy(packages = listOf("a", "b"))), RouteFingerprint.of(a.copy(packages = listOf("b", "a"))))
    }

    @Test fun roundtripKeepsContentAndPassesLint() {
        val share = RouteShare.of(route(tap, type), "京东签到", "打开京东,点签到")
        val back = RouteShare.decode(share.encode())
        assertEquals(share, back)
        assertEquals(share.fingerprint, RouteFingerprint.of(back.route))
        assertEquals(emptyList<String>(), RouteShareLint.check(back, tools))
    }

    @Test fun lintRejectsUnknownNonRoutableAndTamperedContent() {
        val unknown = RouteShare.of(route(tap.copy(tool = "no_such_tool")), "x")
        assertEquals(listOf("step 1: unknown tool no_such_tool"), RouteShareLint.check(unknown, tools))
        val notRoutable = RouteShare.of(route(tap.copy(tool = "phone_run")), "x")
        assertEquals(listOf("step 1: phone_run is not a replayable action"), RouteShareLint.check(notRoutable, tools))
        // Content was altered but the fingerprint wasn't recomputed with it: refuse
        val tampered = RouteShare.decode(RouteShare.of(route(tap), "x").encode().replace("签到", "已签"))
        assertTrue(RouteShareLint.check(tampered, tools).any { it.startsWith("fingerprint") })
        // Disabled ones, empty templates, args that are not a JSON object
        val disabled = RouteShare.of(route(tap).copy(disabled = true), "x")
        assertTrue(RouteShareLint.check(disabled, tools).any { it.contains("disabled") })
        val blank = RouteShare.of(route(tap).copy(template = " "), "x")
        assertTrue(RouteShareLint.check(blank, tools).any { it.contains("template") })
        val badArgs = RouteShare.of(route(tap.copy(argsJson = "not json")), "x")
        assertTrue(RouteShareLint.check(badArgs, tools).any { it.contains("not a JSON object") })
    }

    /** The apps a route actually touches are taken from the anchors; review uses them to check that "the steps don't go outside the declared apps". */
    @Test fun touchedPackagesComesFromAnchors() {
        val share = RouteShare.of(route(tap, type), "京东签到")
        assertEquals(setOf("com.jingdong"), RouteShareLint.touchedPackages(share))
        val extra = share.copy(route = share.route.copy(steps = listOf(
            tap, type.copy(before = Anchors("com.other", listOf("首页"))))))
        assertEquals(setOf("com.jingdong", "com.other"), RouteShareLint.touchedPackages(extra))
        // The last step jumps into another app after the tap (e.g. tapping share): before this step it is in the original app, after it in another app, with no steps following; the other app also counts as touched
        val jumps = share.copy(route = share.route.copy(steps = listOf(
            type, tap.copy(target = tap.target!!.copy(name = "分享"), after = Anchors("com.other", listOf("分享到"))))))
        assertEquals(setOf("com.jingdong", "com.other"), RouteShareLint.touchedPackages(jumps))
    }

    @Test fun lintRejectsOversizedShares() {
        val big = RouteShare.of(route(tap.copy(argsJson = """{"pad":"${"x".repeat(MAX_ROUTE_BYTES)}"}""")), "x")
        val problems = RouteShareLint.check(big, tools)
        assertTrue(problems.any { it.contains("exceeds") })
    }

    @Test fun unknownSchemaIsRejected() {
        val current = RouteShare.of(route(tap), "x")
        assertEquals(current, RouteShare.decode(current.encode()))
        try {
            RouteShare.decode(current.encode().replace("\"schema\":1", "\"schema\":99"))
            org.junit.Assert.fail("unknown schema must be rejected")
        } catch (e: IllegalArgumentException) {
            // An unrecognized version is not accepted
        }
    }
}
