// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.knowledge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

private fun entry(
    name: String, display: String = name, pkgs: List<String> = emptyList(), domains: List<String> = emptyList(),
    aliases: List<String> = emptyList(), body: String? = "正文$name", surface: Surface = Surface.Android,
) = KnowledgeEntry(name, display, surface, pkgs, domains, aliases, null, "", body)

class KnowledgeStoreTest {
    private val bundled by lazy { KnowledgeStore.loadBundled() }

    @Test fun byPackageFindsWechat() {
        val e = KnowledgeStore(bundled).byPackage("com.tencent.mm")
        assertNotNull(e); assertEquals("微信", e!!.display)
        assertTrue(e.body!!.contains("联系人"))
    }

    @Test fun userNotesAppendedAndLabelled() {
        val store = KnowledgeStore(bundled, mapOf("wechat" to "我的补充", "zhihu.com" to "网页补充"))
        val body = store.byPackage("com.tencent.mm")!!.body!!
        assertTrue(body.startsWith("## 是什么"))
        assertTrue(body.endsWith("${KnowledgeStore.NOTES_HEADER}\n我的补充"))
        assertTrue(store.byDomain("www.zhihu.com")!!.body!!.endsWith("网页补充"))
        // An entry without a body can still carry just the user's additions
        val bare = KnowledgeStore(listOf(entry("a", pkgs = listOf("p.a"), body = null)), mapOf("a" to "x"))
        assertEquals("${KnowledgeStore.NOTES_HEADER}\nx", bare.byPackage("p.a")!!.body)
    }

    @Test fun trialComesOnlyFromLearnedDraft() {
        val bundledA = listOf(entry("a", pkgs = listOf("p.a")))
        assertTrue(!KnowledgeStore(bundledA).byPackage("p.a")!!.trial)
        val trial = KnowledgeStore(bundledA, learnedNotes = mapOf("a" to LearnedNote("- 草稿", trial = true))).byPackage("p.a")!!
        assertTrue(trial.trial)
        assertTrue(trial.body!!.contains("- 草稿") && trial.body!!.contains("on trial"))
        val verified = KnowledgeStore(bundledA, learnedNotes = mapOf("a" to LearnedNote("- 已核实的补充", trial = false))).byPackage("p.a")!!
        assertTrue(!verified.trial && verified.body!!.contains("- 已核实的补充"))
        // Drafting self-learned additions looks at the built-in body itself, without the additions
        assertEquals(KnowledgeStore(bundledA).byPackage("p.a")!!.body, KnowledgeStore(bundledA, learnedNotes = mapOf("a" to LearnedNote("- x", true))).builtIn("a"))
    }

    @Test fun loadNotesReadsAppsAndSites() {
        val dir = Files.createTempDirectory("personal").toFile()
        java.io.File(dir, "apps/wechat").mkdirs(); java.io.File(dir, "apps/wechat/NOTES.md").writeText("  群聊先看置顶 \n")
        java.io.File(dir, "sites/zhihu.com").mkdirs(); java.io.File(dir, "sites/zhihu.com/NOTES.md").writeText("登录用扫码")
        java.io.File(dir, "apps/empty").mkdirs(); java.io.File(dir, "apps/empty/NOTES.md").writeText(" ")
        java.io.File(dir, "apps/none").mkdirs()
        assertEquals(mapOf("wechat" to "群聊先看置顶", "zhihu.com" to "登录用扫码"), KnowledgeStore.loadNotes(dir))
        assertTrue(KnowledgeStore.loadNotes(java.io.File(dir, "missing")).isEmpty())
    }

    @Test fun matchTaskByAlias() {
        val hit = KnowledgeStore(bundled).matchTask("帮我在 weixin 上给小王发消息")
        assertEquals("wechat", hit.first().name)
    }

    @Test fun matchTaskUsesWordBoundariesForAscii() {
        assertTrue(KnowledgeStore(listOf(entry("mm", aliases = listOf("mm")))).matchTask("run command now").isEmpty())
    }

    @Test fun matchTaskByDomainAndBodyFirst() {
        val store = KnowledgeStore(listOf(
            entry("stub", "某站", domains = listOf("example.com"), body = null, surface = Surface.Web),
            entry("full", "某站", domains = listOf("example.com"), surface = Surface.Web),
        ))
        assertEquals(listOf("full", "stub"), store.matchTask("打开 https://www.example.com/a", 5).map { it.name })
    }

    @Test fun packageForDisplayName() {
        val store = KnowledgeStore(bundled)
        assertEquals("com.xingin.xhs", store.packageFor("小红书"))
        assertEquals("com.tencent.mm", store.packageFor("微信"))
        assertNull(store.packageFor("不存在的应用"))
    }

    @Test fun appWithoutHandwrittenProfileUsesSkillBody() {
        val e = KnowledgeStore(bundled).byPackage("com.taobao.idlefish")
        assertNotNull(e); assertTrue(e!!.body!!.contains("二手"))
    }

    @Test fun handwrittenProfileBodyComesFirst() {
        val body = KnowledgeStore(bundled).byPackage("com.tencent.mm")!!.body!!
        assertTrue(body.startsWith("## 是什么"))
        assertTrue(body.contains("## 界面"))
    }

    @Test fun appAndSiteAreCrossLinked() {
        val store = KnowledgeStore(bundled)
        val app = store.byPackage("com.zhihu.android")!!
        val site = store.byDomain("www.zhihu.com")!!
        assertEquals(Surface.Android, app.surface); assertEquals(listOf("zhihu.com"), app.related)
        assertEquals(Surface.Web, site.surface); assertEquals(listOf("zhihu"), site.related)
        assertEquals("zhihu", site.service)
        // At the start of a task, only one copy per service
        assertEquals(1, store.matchTask("用知乎看今天的热榜", 5).count { it.service == "zhihu" })
    }

    @Test fun profileMergesStubAliases() {
        val e = KnowledgeStore(bundled).byPackage("com.xingin.xhs")!!
        assertNotNull(e.body); assertTrue("xhs" in e.aliases); assertEquals("android", e.surface.name.lowercase())
    }

    @Test fun genericAndNumericAliasesDoNotOverMatch() {
        val store = KnowledgeStore(bundled)
        assertTrue(store.matchTask("帮我设置一个闹钟", 5).none { it.name == "android-settings" })
        assertTrue(store.matchTask("付58元", 5).none { it.name == "58.com" })
        assertEquals("xiaohongshu", store.matchTask("打开小红书").first().name)
        assertTrue(store.matchTask("打开设置,报告安卓版本号", 5).any { it.name == "android-settings" })
    }

    @Test fun brandWordFollowedByAnotherAppNameDoesNotPickTheBrandsShopDoc() {
        val store = KnowledgeStore(bundled + listOf(
            entry("mi.com", "小米商城", domains = listOf("mi.com"), aliases = listOf("小米商城", "小米官网", "小米"), surface = Surface.Web),
            entry("market", "应用商店", pkgs = listOf("com.example.market"), aliases = listOf("应用商店")),
        ))
        val goal = "打开小米应用商店,搜索「哔哩哔哩」,告诉我评分"
        // When a brand word is followed by another app's name ("应用商店", app store), it means that app, not the brand's store
        assertTrue(store.matchTask(goal, 5).none { it.name == "mi.com" })
        assertTrue(store.matchTask(goal, 5, installed = listOf("com.example.market" to "应用商店")).none { it.name == "mi.com" })
        // Naming the store directly still matches as usual
        assertTrue(store.matchTask("小米商城上手环多少钱", 5).any { it.name == "mi.com" })
        assertTrue(store.matchTask("小米手机多少钱", 5).any { it.name == "mi.com" })
    }

    @Test fun installedLabelsAlsoCountAsAnotherAppName() {
        val store = KnowledgeStore(listOf(entry("brand", "某牌商城", aliases = listOf("某牌"), surface = Surface.Web)))
        assertTrue(store.matchTask("打开某牌乐园看看", 5).isNotEmpty())
        assertTrue(store.matchTask("打开某牌乐园看看", 5, installed = listOf("com.brand.fun" to "乐园")).isEmpty())
    }

    @Test fun installedAppsDocsComeFirst() {
        val store = KnowledgeStore(listOf(
            entry("a", "甲", pkgs = listOf("p.a"), aliases = listOf("购物助手甲")),
            entry("b", "乙乙", pkgs = listOf("p.b"), aliases = listOf("乙乙")),
        ))
        val text = "用乙乙比一下购物助手甲上的价格"
        assertEquals("a", store.matchTask(text, 1).single().name) // Longer match word
        assertEquals("b", store.matchTask(text, 1, installed = listOf("p.b" to "乙乙")).single().name)
    }

    @Test fun linksComeFromTheIndex() {
        val loader = fixtureLoader(mapOf(appMd("demo", listOf("com.example.app"),
            extra = "links: [\"扫一扫 | someapp://scan\", \"活动页 | https://m.example.com/a | com.example.app\"]\n")))
        val e = KnowledgeStore(KnowledgeStore.loadBundled(loader)).byPackage("com.example.app")!!
        assertEquals(listOf(Link("扫一扫", "someapp://scan"), Link("活动页", "https://m.example.com/a", "com.example.app")), e.links)
        assertEquals("正文demo", e.body)
    }

    @Test fun bundledProfilesKeepTheirLinks() {
        // After the built-in guides and the skill index are merged, the links in the guides are not lost (an empty list when there are none)
        bundled.forEach { e -> e.links.forEach { assertNull(com.wangzan101.mika.core.tool.LinkPolicy.check(null, it.uri, it.packageName)) } }
    }

    @Test fun domainMatchesRespectWordBoundaries() {
        val x = KnowledgeStore(listOf(entry("x", domains = listOf("x.com"))))
        assertTrue(x.matchTask("打开 https://x.com/home").any { it.name == "x" })
        assertTrue(x.matchTask("比较 xx.com 和 xxx.com").none { it.name == "x" })
        val zhihu = KnowledgeStore(listOf(entry("zhihu", domains = listOf("zhihu.com"))))
        assertTrue(zhihu.matchTask("看看 nzhihu.com").none { it.name == "zhihu" })
        assertTrue(zhihu.matchTask("打开 https://www.zhihu.com/question/1").any { it.name == "zhihu" })
    }

    @Test fun koreanNamesFindGlobalApps() {
        val store = KnowledgeStore(bundled)
        assertEquals("com.google.android.youtube", store.packageFor("유튜브"))
        assertEquals("com.instagram.android", store.packageFor("인스타"))
        assertEquals("com.google.android.apps.maps", store.packageFor("구글 지도"))
        assertEquals("com.twitter.android", store.packageFor("트위터"))
        assertEquals("youtube", store.matchTask("유튜브에서 고양이 영상 찾아 줘").first().name)
        assertEquals("android-settings", store.matchTask("휴대폰 설정에서 와이파이 꺼 줘").first().name)
        // 「설정」만으로는 설정 앱 지식을 붙이지 않는다:「알람 설정해 줘」는 설정 앱 얘기가 아니다
        assertTrue(store.matchTask("내일 7시 알람 설정해 줘").none { it.name == "android-settings" })
    }

    @Test fun koreanNamesFindKoreanApps() {
        val store = KnowledgeStore(bundled)
        assertEquals("com.kakao.talk", store.packageFor("카톡"))
        assertEquals("com.sampleapp", store.packageFor("배민"))
        assertEquals("com.towneers.www", store.packageFor("당근마켓"))
        assertEquals("kakaotalk", store.matchTask("카톡으로 엄마한테 메시지 보내 줘").first().name)
        // 쿠팡이츠는 쿠팡과 다른 앱이다
        assertEquals("com.coupang.mobile.eats", store.packageFor("쿠팡이츠"))
        assertEquals("com.coupang.mobile", store.packageFor("쿠팡"))
        // 없는 앱 이름은 찾지 않는다
        assertNull(store.packageFor("없는앱이름"))
    }

    @Test fun naverSubdomainsFindTheRightSite() {
        val store = KnowledgeStore(bundled)
        assertEquals("naver.com", store.byDomain("search.naver.com")!!.name)
        assertEquals("naver.com", store.byDomain("blog.naver.com")!!.name)
        // 지도는 하위 도메인이지만 따로 있는 네이버 지도 지식이 걸린다
        assertEquals("map.naver.com", store.byDomain("map.naver.com")!!.name)
        assertNull(store.byDomain("notnaver.com"))
    }

    /** 다른 뜻으로 더 흔히 쓰이는 이름(다음, 당근)은 「에서」「앱」이 붙어 서비스를 가리킬 때만 걸린다. */
    @Test fun koreanNamesThatAreAlsoEverydayWordsNeedANamingSuffix() {
        val store = KnowledgeStore(bundled)
        fun names(text: String) = store.matchTask(text, 10).map { it.name }
        // 다음: 포털 이름이자 「다음 주」의 다음
        assertTrue("daum.net" in names("다음에서 오늘 날씨 검색해 줘"))
        assertTrue("daum.net" in names("Daum에서 뉴스 봐 줘"))
        assertTrue("daum.net" in names("https://www.daum.net 열어 줘"))
        assertTrue("daum.net" !in names("다음 주 회의 일정 알려 줘"))
        assertTrue("daum.net" !in names("다음 달 카드값이 얼마인지 알려 줘"))
        assertTrue("daum.net" !in names("이건 다음에 하고 다음으로 넘어가 줘"))
        // 당근: 앱 이름이자 채소
        assertTrue("karrot" in names("당근에서 우리 동네 자전거 매물 찾아 줘"))
        assertTrue("karrot" in names("당근 앱 열어 줘"))
        assertTrue("karrot" in names("당근마켓에 올린 글 확인해 줘"))
        assertTrue("karrot" !in names("당근 케이크 레시피 찾아 줘"))
        names("쿠팡에서 당근 1kg 주문해 줘").let { hit ->
            assertTrue("coupang" in hit)
            assertTrue("karrot" !in hit)
        }
        // 「다음 앱」은 다음 차례의 앱일 수 있다. 「당근에 올려 줘」는 당근이다
        assertTrue("daum.net" !in names("이 앱 닫고 다음 앱으로 넘어가 줘"))
        assertTrue("daum.net" !in names("그다음에서 오른쪽으로 가"))
        assertTrue("karrot" in names("당근에 판매글 올려 줘"))
        assertTrue("karrot" in names("당근페이 잔액 알려 줘"))
        // 이름을 그대로 주고 패키지를 찾는 것은 전과 같다
        assertEquals("com.towneers.www", store.packageFor("당근"))
    }

    /** 「토스」는 「토스트」의 앞부분이기도 하다: 바로 뒤에 한글이 이어지면 조사일 때만 걸린다. */
    @Test fun koreanNameAtTheStartOfALongerWordIsNotAHit() {
        val store = KnowledgeStore(bundled)
        fun names(text: String) = store.matchTask(text, 10).map { it.name }
        assertTrue("toss" in names("토스로 엄마한테 5만 원 보내 줘"))
        assertTrue("toss" in names("토스 송금 내역 보여 줘"))
        assertTrue("toss" in names("토스에서 이번 달 카드값 확인해 줘"))
        assertTrue("toss" in names("이번 달 카드값 얼마인지 봐 줘, 토스"))
        assertTrue("toss" in names("토스뱅크 잔액 알려 줘"))
        assertTrue("toss" !in names("근처 토스트 맛집 찾아 줘"))
        assertTrue("toss" !in names("이삭토스트 메뉴 알려 줘"))
        // 앞에 한글이 붙은 것도 다른 낱말이다
        assertTrue("toss" !in names("프로토스 빌드 알려 줘"))
        assertTrue("toss" !in names("에토스와 파토스의 뜻 알려 줘"))
        assertEquals("viva.republica.toss", store.packageFor("토스"))
    }

    /** 줄임말과 바뀐 이름으로 불러도 그 앱을 찾는다(휴대폰에 보이는 앱 이름과 사람들이 부르는 이름이 다른 앱들). */
    @Test fun koreanNicknamesAndRenamedAppsFindTheApp() {
        val store = KnowledgeStore(bundled)
        fun first(text: String) = store.matchTask(text, 10).map { it.name }
        assertTrue("nol" in first("야놀자에서 이번 주말 강릉 숙소 찾아 줘"))
        assertTrue("starbucks-korea" in first("스벅에서 아이스 아메리카노 사이렌 오더로 주문해 줘"))
        assertTrue("coupang-play" in first("쿠플에서 오늘 축구 중계 일정 알려 줘"))
        assertTrue("bunjang" in first("번장에서 아이패드 미니 시세 알아봐 줘"))
        assertTrue("everytime" in first("에타에서 오늘 시간표 알려 줘"))
        assertTrue("naver-webtoon" in first("네웹에서 오늘 요일 웹툰 알려 줘"))
        assertTrue("cgv" in first("CGV에서 주말 상영 시간표 보여 줘"))
        assertTrue("samsung-wallet" in first("삼성페이에 등록된 카드 알려 줘"))
        assertTrue("samsung-internet" in first("삼성 인터넷으로 이 주소 열어 줘"))
        assertTrue("samsung-notes" in first("삼성 노트에 장 볼 것 적어 줘"))
        assertTrue("samsung-health" in first("삼성 헬스에서 오늘 걸음 수 알려 줘"))
        assertTrue("smartthings" in first("스마트싱스로 거실 에어컨 켜 줘"))
        // 패키지: 이름이 바뀐 앱은 패키지가 그대로이고, CGV는 새 앱이 먼저다
        assertEquals("com.cultsotry.yanolja.nativeapp", store.packageFor("야놀자"))
        assertEquals("co.kr.cgv.cjcgv", store.packageFor("CGV"))
        assertEquals("com.samsung.android.spay", store.packageFor("삼성페이"))
        assertNotNull(store.byPackage("com.cgv.android.movieapp"))
        // 「에타」가 다른 낱말 안에 든 것은 아니다
        assertTrue("everytime" !in first("영화 피에타 줄거리 알려 줘"))
        assertTrue("everytime" !in first("베타 테스트 일정 알려 줘"))
    }
}
