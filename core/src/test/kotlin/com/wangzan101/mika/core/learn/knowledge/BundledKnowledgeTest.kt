// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.knowledge

import com.wangzan101.mika.core.agent.KNOWLEDGE_BODY_LIMIT
import com.wangzan101.mika.core.model.TokenEstimate
import com.wangzan101.mika.core.agent.KNOWLEDGE_TRUNCATED_HINT
import com.wangzan101.mika.core.agent.clipKnowledge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.wangzan101.mika.core.agent.GuideRecommender
import com.wangzan101.mika.core.cap.sandbox.FakeSandbox
import com.wangzan101.mika.core.tool.FakeScreen
import java.io.File
import com.wangzan101.mika.core.assembly.toolDispatcher

/** Knowledge and skills packaged with the app: runs the build-time validation again in a test and checks what is read at runtime. */
class BundledKnowledgeTest {
    private val bundled by lazy { KnowledgeStore.loadBundled() }
    private val catalog by lazy { GuideCatalog.loadBundled() }
    private val resources = File("src/main/resources")

    @Test fun bundledTreesPassValidationAndIndexIsCurrent() {
        val r = KnowledgeIndex.build(resources)
        assertTrue(r.errors.joinToString("\n"), r.errors.isEmpty())
        assertEquals(mapOf("app" to 76, "site" to 35, "skill" to 8), r.entries.groupingBy { it.kind }.eachCount())
        // The index on the classpath is the one generated from the current files
        assertEquals(r.entries, catalog.rows)
    }

    @Test fun appsCarryTheirSitesDomainsForWebLinks() {
        val yt = bundled.single { it.name == "youtube" }
        assertEquals(listOf("youtube.com", "youtu.be"), yt.webDomains)
        // Site entries do not carry them themselves (web links are only handed to apps to open)
        assertTrue(bundled.filter { it.surface == Surface.Web }.all { it.webDomains.isEmpty() })
        // Every app linked to a site gets the domains
        bundled.filter { it.surface == Surface.Android && it.related.isNotEmpty() }.forEach { assertTrue(it.name, it.webDomains.isNotEmpty()) }
    }

    @Test fun sitePaceFollowsTheSiteKnowledge() {
        assertEquals("careful", catalog.sitePace("www.zhipin.com"))
        assertEquals(null, catalog.sitePace("example.com"))
    }

    // An app's pace is looked up in app knowledge by package name: the few built-in apps that limit how fast they are browsed are careful, the others have no setting
    @Test fun appPaceFollowsTheAppKnowledgeByPackage() {
        val careful = listOf("xiaohongshu", "wechat", "douyin", "kuaishou", "weibo", "boss-zhipin", "xianyu", "xiaoheihe", "instagram", "tiktok")
        val apps = catalog.rows.filter { it.kind == KnowledgeIndex.APP }
        for (name in careful) {
            val row = apps.single { it.name == name }
            row.packages.forEach { assertEquals(name, "careful", catalog.appPace(it)) }
        }
        apps.filter { it.name !in careful }.flatMap { it.packages }.forEach { assertEquals(it, null, catalog.appPace(it)) }
        assertEquals(null, catalog.appPace("com.example.unknown"))
        // carefulApps provides the initial content of the per-app operating pace list in settings: exactly all the package names of these apps
        val carefulPkgs = careful.mapNotNull { n -> apps.singleOrNull { it.name == n } }.flatMap { it.packages }.sorted()
        assertEquals(carefulPkgs, catalog.carefulApps())
    }

    @Test fun everyEntryHasABody() {
        assertEquals(111, bundled.size)
        assertTrue(bundled.all { !it.body.isNullOrBlank() && it.body!!.length <= KnowledgeIndex.BODY_LIMIT })
        assertTrue(bundled.map { it.name }.containsAll(listOf("wechat", "xianyu", "android-settings", "github.com", "zhihu.com", "weixin.sogou.com")))
    }

    @Test fun onlyDocumentsAndManifestListedScripts() {
        val roots = listOf("knowledge/apps", "knowledge/sites", "skills").map { File(resources, it) }
        val others = roots.flatMap { r -> r.walkTopDown().filter { it.isFile && it.extension !in setOf("md", "json") }.toList() }
        assertTrue(others.toString(), others.all { it.parentFile.name == "scripts" && File(it.parentFile, "manifest.json").isFile })
        // English copies are no longer packaged with the app
        assertTrue(roots.none { r -> r.walkTopDown().any { it.name.endsWith(".en.md") } })
    }

    @Test fun aliasMapsToItsOwnPackage() {
        val store = KnowledgeStore(bundled)
        assertEquals("com.taobao.idlefish", store.packageFor("闲鱼"))
        assertEquals("com.tencent.mm", store.packageFor("微信"))
    }

    @Test fun longBodyTruncatedWithHint() {
        // The limit is in tokens: after clipping, together with the truncation note, it stays within the limit and uses almost all of it
        val clipped = clipKnowledge("字".repeat(KNOWLEDGE_BODY_LIMIT * 2))
        assertTrue(clipped.startsWith("字".repeat(KNOWLEDGE_BODY_LIMIT)))
        assertTrue(clipped.endsWith("\n" + KNOWLEDGE_TRUNCATED_HINT))
        assertTrue("${TokenEstimate.of(clipped)}", TokenEstimate.of(clipped) in KNOWLEDGE_BODY_LIMIT - 5..KNOWLEDGE_BODY_LIMIT)
        assertEquals("短", clipKnowledge("短"))
    }

    @Test fun findSkillsMatchesTaskSkill() {
        val hits = catalog.find("发消息")
        assertTrue(hits.size <= 10)
        assertTrue(hits.any { it.kind == "skill" && it.name == "messaging" })
        assertTrue(catalog.find("微信", kind = "app").all { it.kind == "app" })
        assertTrue("wechat" in catalog.items.single { it.kind == "skill" && it.name == "messaging" }.apps)
        assertTrue("zhihu.com" in catalog.items.single { it.kind == "skill" && it.name == "info-research" }.sites)
    }

    @Test fun skillViewReturnsAttachment() {
        val v = catalog.view("site:weixin.sogou.com", "references/article-links.md") as GuideView.Found
        assertEquals("references/article-links.md", v.file)
        assertTrue(v.content.isNotBlank() && !v.truncated)
        val app = catalog.view("wechat") as GuideView.Found
        assertEquals("APP.md", app.file)
        assertTrue(app.content.contains("微信"))
        assertTrue(app.content.startsWith(UNAVAILABLE_TOOLS_NOTE + "\n"))
        assertFalse(app.content.contains("\n---\n"))
        val site = catalog.view("site:weixin.sogou.com") as GuideView.Found
        assertTrue("references/article-links.md" in site.info.files)
        assertTrue((catalog.view("weixin.sogou.com", "references/article-links.md") as GuideView.Found).content.isNotBlank())
        assertEquals("SKILL.md", (catalog.view("skill:messaging") as GuideView.Found).file)
    }

    @Test fun onlyAppSiteAndSkillKindsAnywhere() {
        assertEquals(setOf("app", "site", "skill"), catalog.rows.map { it.kind }.toSet())
        val defs = toolDispatcher(FakeScreen(), skills = catalog, sandbox = FakeSandbox()).definitions().joinToString("\n")
        val index = File(GuideCatalog::class.java.classLoader.getResource(KnowledgeIndex.RESOURCE)!!.toURI()).readText()
        val lines = GuideRecommender.index(catalog, "帮我回消息,顺便查下天气").orEmpty()
        for (text in listOf(defs, index, lines)) for (old in listOf("domain:", "domains/", "domain/", "\"domain\"", "device:", "devices/", "\"base\"")) {
            assertFalse("found $old", text.contains(old))
        }
        assertTrue(lines.contains("- skill:"))
        assertTrue(catalog.scriptFiles().keys.all { it.substringBefore('/') in setOf("apps", "sites", "skills") })
    }

    @Test fun skillViewUnknownIsError() {
        assertEquals("skill_not_found", (catalog.view("nope-nothing") as GuideView.Failed).error)
        assertEquals("skill_not_found", (catalog.view("site:wechat") as GuideView.Failed).error)
        assertEquals("file_not_found", (catalog.view("app:wechat", "../x.md") as GuideView.Failed).error)
    }

    @Test fun skillsAreNeverInjectedByTaskMatch() {
        val hit = KnowledgeStore(bundled).matchTask("帮我发微信", 10)
        assertTrue(hit.all { e -> catalog.items.any { it.kind in setOf("app", "site") && it.name == e.name } })
    }


    @Test fun singleAsciiLetterDoesNotMatchEveryName() {
        assertTrue(catalog.find("a").isEmpty())
        assertTrue(catalog.find("z").isEmpty())
        assertTrue(catalog.find("微信", kind = "app").any { it.name == "wechat" })
        assertTrue(catalog.find("微").any { it.name == "wechat" })
    }

    @Test fun koreanQueriesFindBundledSkills() {
        fun top(query: String) = catalog.find(query, among = SKILL_KINDS).firstOrNull()?.name
        assertEquals("messaging", top("메시지 보내기"))
        assertEquals("messaging", top("카톡 답장"))
        assertEquals("info-research", top("후기 조사"))
        assertEquals("content-transcribe", top("영상 요약"))
        assertEquals("documents", top("PDF 합치기"))
        assertEquals("miniapp-authoring", top("가계부 만들기"))
        assertEquals("skill-authoring", top("스킬로 저장"))
        assertEquals("configure-mika", top("다크 모드"))
        // 유튜브는 앱·사이트 지식에서 찾는다
        assertTrue(catalog.find("유튜브", among = KNOWLEDGE_KINDS).any { it.name == "youtube" })
    }

    /**
     * 시작할 때 주는 지식 색인도 한국어의 흔한 낱말을 가려야 한다(2차 리뷰에서 나온 것).
     * 「다음 주」에 다음 포털이, 「이번 달」의 「달」에 배달의민족이, 「앱」에 설정 앱이, 「토스트」에 토스가 나오면 안 된다.
     */
    @Test fun openingIndexDoesNotListKnowledgeForEverydayKoreanWords() {
        fun listed(task: String) = GuideRecommender.index(catalog, task).orEmpty().lines().filter { it.startsWith("- app:") || it.startsWith("- site:") }
        assertEquals(emptyList<String>(), listed("다음 주 회의 일정 알려 줘"))
        assertEquals(emptyList<String>(), listed("이번 달 전기요금 알려 줘"))
        assertEquals(emptyList<String>(), listed("당근 케이크 레시피 찾아 줘"))
        assertEquals(emptyList<String>(), listed("근처 토스트 맛집 찾아 줘"))
        assertTrue(listed("당근 앱 열어 줘").none { "android-settings" in it || "app:naver(" in it })
        // 서비스를 가리킬 때는 나온다
        assertTrue(listed("다음에서 오늘 날씨 검색해 줘").any { it.startsWith("- site:daum.net") })
        assertTrue(listed("당근에서 자전거 매물 찾아 줘").any { it.startsWith("- app:karrot") })
        assertTrue(listed("토스로 엄마한테 5만 원 보내 줘").any { it.startsWith("- app:toss") })
        assertTrue(listed("배민에서 치킨 시켜 줘").any { it.startsWith("- app:baemin") })
        assertTrue(listed("카톡으로 메시지 보내 줘").any { it.startsWith("- app:kakaotalk") })
        // 모델이 이름으로 직접 찾을 때(knowledge_search)는 그 말만 줘도 찾는다
        assertTrue(catalog.find("다음").any { it.name == "daum.net" })
        assertTrue(catalog.find("당근").any { it.name == "karrot" })
    }

    /** 시작 색인: 「당근 앱」「당근에 올려 줘」는 당근이다(낱말 하나가 아니라 문장 전체에서 본다). 모델의 검색은 전과 같다(3차 리뷰). */
    @Test fun openingIndexSeesTheWholeSentenceForKoreanNames() {
        fun listed(task: String) = GuideRecommender.index(catalog, task).orEmpty().lines().filter { it.startsWith("- app:") || it.startsWith("- site:") }
        assertTrue(listed("당근 앱 열어 줘").any { it.startsWith("- app:karrot") })
        assertTrue(listed("당근에 판매글 올려 줘").any { it.startsWith("- app:karrot") })
        assertTrue(listed("당근 케이크 레시피 찾아 줘").isEmpty())
        // 모델이 한 음절로 찾는 것(knowledge_search)은 원본과 같이 이름 안에서도 찾는다
        assertTrue(catalog.find("앱").isNotEmpty())
    }
}
