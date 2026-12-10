// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.skills

import com.wangzan101.mika.core.assembly.knownTools
import com.wangzan101.mika.core.learn.knowledge.GuideCatalog
import com.wangzan101.mika.core.learn.knowledge.SkillPlaces
import com.wangzan101.mika.core.screen.observation.Place
import com.wangzan101.mika.core.run.record.RunEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** It only counts if it was followed; when places are declared, there must be a successful action that happened in that place. */
class SkillFollowTest {
    private val tools = knownTools()
    private fun read(name: String, at: Long) = RunEvent.SkillUsed(at, name, "viewed")
    private fun act(at: Long, tool: String = "phone_tap", ok: Boolean = true) =
        RunEvent.ToolResult(at, 1, tool, if (ok) """{"ok":true}""" else """{"ok":false}""", ok, null)
    private fun saw(at: Long, place: Place) = RunEvent.Observed(at, 1, "界面", place = place)
    private fun followed(events: List<RunEvent>, places: Map<String, SkillPlaces> = emptyMap()) =
        SkillFollow.followed(events, events.filterIsInstance<RunEvent.SkillUsed>(), tools) { places[it] }

    @Test fun readThenActedCountsWhenNoAppsAreDeclared() {
        assertEquals(setOf("s"), followed(listOf(read("s", 10), act(20))))
    }

    @Test fun readingAfterTheWorkOrOnlyFailedActionsDoNotCount() {
        assertTrue(followed(listOf(act(5), read("s", 10))).isEmpty())
        assertTrue(followed(listOf(read("s", 10), act(20, ok = false))).isEmpty())
        // Reading the screen or looking up a skill is not acting
        assertTrue(followed(listOf(read("s", 10), act(20, tool = "phone_observe"), act(21, tool = "skill_read"))).isEmpty())
    }

    @Test fun actionMustMatchDeclaredAppAfterReading() {
        val wechat = mapOf("s" to SkillPlaces(packages = setOf("com.tencent.mm")))
        val inWechat = act(20).copy(resultJson = """{"ok":true,"actionApp":"com.tencent.mm"}""")
        assertEquals(setOf("s"), followed(listOf(read("s", 10), inWechat), wechat))
        assertTrue(followed(listOf(read("s", 10), act(20), saw(21, Place.app("com.tencent.mm"))), wechat).isEmpty())
        // Entering WeChat was before reading the skill, and after reading it acted elsewhere
        assertTrue(followed(listOf(saw(5, Place.app("com.tencent.mm")), read("s", 10), act(20)), wechat).isEmpty())
    }

    @Test fun visitingSkillAppDoesNotAttributeAnActionInAnotherApp() {
        val wechat = mapOf("s" to SkillPlaces(packages = setOf("com.tencent.mm")))
        val unrelated = act(20).copy(resultJson = """{"ok":true,"screen":{"currentApp":"com.android.settings"}}""")
        assertTrue(followed(listOf(read("s", 10), saw(15, Place.app("com.tencent.mm")), unrelated), wechat).isEmpty())
    }

    @Test fun declaredSiteMatchesSubdomainsAndPages() {
        val bili = mapOf("s" to SkillPlaces(domains = setOf("bilibili.com")))
        val page = act(20, "web_navigate").copy(resultJson = """{"ok":true,"url":"https://m.bilibili.com/video/1"}""")
        assertEquals(setOf("s"), followed(listOf(read("s", 10), page), bili))
        val unrelated = page.copy(resultJson = """{"ok":true,"url":"https://notbilibili.com/video/1"}""")
        assertTrue(followed(listOf(read("s", 10), unrelated), bili).isEmpty())
    }

    @Test fun eachSkillIsJudgedOnItsOwn() {
        val places = mapOf("wx" to SkillPlaces(packages = setOf("com.tencent.mm")), "dy" to SkillPlaces(packages = setOf("com.ss.android.ugc.aweme")))
        val tap = act(20).copy(resultJson = """{"ok":true,"actionApp":"com.tencent.mm","screen":{"currentApp":"com.ss.android.ugc.aweme"}}""")
        val events = listOf(read("dy", 10), read("wx", 11), tap)
        assertEquals(setOf("wx"), followed(events, places))
    }

    // When not a single character of the UI can be read there is no screen-read record: the currentApp / currentSite reported in call results still counts as having been there
    @Test fun currentAppInToolResultsCountsAsVisiting() {
        val wechat = mapOf("s" to SkillPlaces(packages = setOf("com.tencent.mm")))
        val result = RunEvent.ToolResult(20, 1, "phone_tap", """{"ok":true,"screen":{"currentApp":"com.tencent.mm","full":false}}""", true, null)
        assertEquals(setOf("s"), followed(listOf(read("s", 10), result), wechat))
        val bili = mapOf("s" to SkillPlaces(domains = setOf("bilibili.com")))
        val page = RunEvent.ToolResult(20, 1, "web_navigate", """{"ok":true,"currentSite":"m.bilibili.com"}""", true, null)
        assertEquals(setOf("s"), followed(listOf(read("s", 10), page), bili))
        // Results before reading the skill don't count
        assertTrue(followed(listOf(result.copy(atMs = 5), read("s", 10), act(20)), wechat).isEmpty())
    }

    // A skill header may name a knowledge name, alias or display name (hand-written), or a package name (self-learned): whatever can be recognized is turned into package names and domains
    @Test fun catalogResolvesKnowledgeNamesAliasesAndKeepsRawPackages() {
        val skills = InMemoryPersonalSkills(
            personalSkill("by-name", extraMeta = "apps: [\"wechat\"]\nsites: [\"bilibili.com\"]\n"),
            personalSkill("by-alias", extraMeta = "apps: [\"微信\", \"WeChat\"]\n"),
            personalSkill("by-package", extraMeta = "apps: [com.example.app]\n"),
            personalSkill("unknown", extraMeta = "apps: [\"一个不存在的 App\", \"wechatt\"]\n"),
            personalSkill("plain"),
        )
        val catalog = GuideCatalog.withPersonal(GuideCatalog.loadBundled(), skills)
        val byName = catalog.skillPlaces("by-name")!!
        assertTrue("com.tencent.mm" in byName.packages)
        assertTrue("bilibili.com" in byName.domains)
        assertEquals(setOf("com.tencent.mm"), catalog.skillPlaces("by-alias")!!.packages)
        assertTrue("com.example.app" in catalog.skillPlaces("by-package")!!.packages)
        // Unrecognized and not looking like a package name: doesn't count as declared, otherwise this skill would never be recognized as followed
        assertEquals(false, catalog.skillPlaces("unknown")!!.declared)
        assertEquals(false, catalog.skillPlaces("plain")!!.declared)
        assertNull(catalog.skillPlaces("missing"))
    }

    // App and site knowledge registered with each other count together: if the skill names a site and the task is done in its app, it also counts as followed
    @Test fun appAndSiteKnowledgeAreLinked() {
        val skills = InMemoryPersonalSkills(personalSkill("bili", extraMeta = "sites: [\"bilibili.com\"]\n"))
        val places = GuideCatalog.withPersonal(GuideCatalog.loadBundled(), skills).skillPlaces("bili")!!
        val biliApp = GuideCatalog.loadBundled().rows.first { it.name == "bilibili" && it.packages.isNotEmpty() }.packages.first()
        assertTrue(biliApp in places.packages)
        val events = listOf(read("bili", 10), act(20).copy(resultJson = """{"ok":true,"actionApp":"$biliApp"}"""))
        assertEquals(setOf("bili"), SkillFollow.followed(events, events.filterIsInstance<RunEvent.SkillUsed>(), tools) { places })
    }
}
