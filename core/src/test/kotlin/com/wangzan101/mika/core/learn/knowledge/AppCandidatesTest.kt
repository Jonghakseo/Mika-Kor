// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.knowledge

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppCandidatesTest {
    private val phone = listOf(
        "com.hihonor.calculator" to "计算器",
        "com.hihonor.notepad" to "笔记",
        "com.hihonor.deskclock" to "时钟",
        "com.android.settings" to "设置",
        "com.tencent.mm" to "微信",
        "com.tencent.weread" to "微信读书",
        "com.xingin.xhs" to "小红书",
        "com.hihonor.camera" to "相机",
        "com.gorgeous.lite" to "轻颜",
        "com.tencent.zebra" to "天天P图",
        "com.example.longcat" to "长猫记账",
    )

    /** Default apps of each kind registered with the system (as on a phone: the camera kind has several). */
    private val system = AppKindLookup { kind ->
        when (kind) {
            AppKind.CALCULATOR -> listOf("com.hihonor.calculator")
            AppKind.CLOCK -> listOf("com.hihonor.deskclock")
            AppKind.CAMERA -> listOf("com.hihonor.camera", "com.gorgeous.lite", "com.tencent.zebra")
            AppKind.NOTES -> emptyList() // This phone has no notes role registered
            else -> emptyList()
        }
    }

    private suspend fun pkgs(text: String, lookup: AppKindLookup? = system, covered: Set<String> = emptySet(), others: List<String> = emptyList()) =
        AppCandidates.resolve(text, phone, lookup, covered, others).map { it.pkg }

    @Test fun kindResolvedBySystem() = runTest {
        assertEquals(listOf("com.hihonor.calculator"), pkgs("用手机自带的计算器算 98765 除以 25"))
    }

    /** Says "备忘录" (memo), the phone calls it "笔记" (notes), and the system has not registered one either: found by the display name belonging to this kind. */
    @Test fun kindWordDiffersFromLabel() = runTest {
        assertEquals(listOf("com.hihonor.notepad"), pkgs("在手机自带的备忘录里新建一条笔记"))
        assertEquals(listOf("com.hihonor.notepad"), pkgs("新建一条笔记"))
    }

    /** "设置一个闹钟" (set an alarm) does not mean opening Settings; display names that are too generic do not count as names. */
    @Test fun genericLabelIsNotAName() = runTest {
        assertEquals(listOf("com.hihonor.deskclock"), pkgs("帮我设置一个明早七点的闹钟"))
        assertEquals(listOf("com.hihonor.deskclock"), pkgs("设置闹钟"))
    }

    @Test fun longerNameWins() = runTest {
        assertEquals(listOf("com.tencent.weread"), pkgs("打开微信读书看看书架"))
        assertEquals(listOf("com.tencent.mm"), pkgs("给妈妈发微信"))
    }

    /** "小红书笔记" (Xiaohongshu note) means something inside Xiaohongshu, not a notes app. */
    @Test fun wordRightAfterAnotherAppNameBelongsToIt() = runTest {
        assertEquals(listOf("com.xingin.xhs"), pkgs("发一条小红书笔记"))
        // Names known from elsewhere (knowledge entries) count too: even if not installed, the words after it are not taken as a kind
        assertEquals(emptyList<String>(), pkgs("看看豆瓣笔记", others = listOf("豆瓣")))
        // With "里的" (in) in between, it is also something inside that app
        assertEquals(listOf("com.xingin.xhs"), pkgs("打开小红书里的笔记看看"))
        // With other words in between, the kind word still counts
        assertEquals(listOf("com.tencent.mm", "com.hihonor.calculator"), pkgs("打开微信和计算器"))
    }

    /** Two app names said right next to each other each count on their own. */
    @Test fun adjacentAppNamesBothCount() = runTest {
        assertEquals(listOf("com.xingin.xhs", "com.tencent.mm"), pkgs("小红书微信都看一下"))
    }

    /** When a kind has several (camera), all are listed for the model to choose from; more than the limit gives none. */
    @Test fun severalOfAKindAreAllListedUpToTheLimit() = runTest {
        assertEquals(listOf("com.hihonor.camera", "com.gorgeous.lite", "com.tencent.zebra"), pkgs("用相机拍张照"))
        val crowded = AppKindLookup { if (it == AppKind.CAMERA) phone.map { p -> p.first } else emptyList() }
        assertEquals(emptyList<String>(), pkgs("用相机拍张照", crowded))
    }

    @Test fun thirdPartyLabelNotInKnowledge() = runTest {
        assertEquals(listOf("com.example.longcat"), pkgs("在长猫记账里记一笔午饭 30 元"))
    }

    @Test fun alreadyCoveredOrNothingMatchedGivesNothing() = runTest {
        assertEquals(emptyList<String>(), pkgs("打开小红书", covered = setOf("com.xingin.xhs")))
        assertEquals(emptyList<String>(), pkgs("今天天气怎么样"))
        assertNull(AppCandidates.line(emptyList()))
    }

    /** When the system cannot be queried (not connected, or an error), search only by display name, without reporting an error. */
    @Test fun lookupFailureFallsBackToLabels() = runTest {
        val broken = AppKindLookup { error("no") }
        assertEquals(listOf("com.hihonor.calculator"), pkgs("用计算器算一下", broken))
        assertEquals(listOf("com.hihonor.calculator"), pkgs("用计算器算一下", null))
    }

    @Test fun englishNeedsWordBoundary() = runTest {
        val en = listOf("com.example.notes" to "Notes", "com.example.calc" to "Calculator")
        assertEquals(listOf("com.example.calc"), AppCandidates.resolve("open the calculator", en, null).map { it.pkg })
        assertEquals(emptyList<String>(), AppCandidates.resolve("check the denotes field", en, null).map { it.pkg })
    }

    @Test fun lineNamesLabelPackageAndKind() = runTest {
        val line = AppCandidates.line(AppCandidates.resolve("用计算器算一下", phone, system))!!
        assertTrue(line, line.endsWith("计算器 (com.hihonor.calculator, calculator)"))
    }

    private val galaxy = listOf(
        "com.sec.android.app.popupcalculator" to "계산기",
        "com.samsung.android.app.notes" to "Samsung Notes",
        "com.sec.android.app.clockpackage" to "시계",
        "com.android.settings" to "설정",
        "com.kakao.talk" to "카카오톡",
        "com.nhn.android.search" to "네이버",
        "com.samsung.android.calendar" to "캘린더",
        "com.sec.android.app.myfiles" to "내 파일",
    )
    private val galaxySystem = AppKindLookup { kind ->
        when (kind) {
            AppKind.CALCULATOR -> listOf("com.sec.android.app.popupcalculator")
            AppKind.CLOCK -> listOf("com.sec.android.app.clockpackage")
            AppKind.NOTES -> listOf("com.samsung.android.app.notes")
            AppKind.CALENDAR -> listOf("com.samsung.android.calendar")
            else -> emptyList()
        }
    }
    private suspend fun ko(text: String) = AppCandidates.resolve(text, galaxy, galaxySystem).map { it.pkg }

    @Test fun koreanKindWords() = runTest {
        assertEquals(listOf("com.sec.android.app.popupcalculator"), ko("계산기로 98765 나누기 25 계산해 줘"))
        assertEquals(listOf("com.sec.android.app.clockpackage"), ko("내일 아침 7시에 알람 맞춰 줘"))
        assertEquals(listOf("com.samsung.android.app.notes"), ko("메모에 장 볼 것 적어 줘"))
        assertEquals(listOf("com.samsung.android.calendar"), ko("캘린더에 회의 일정 넣어 줘"))
        // 이름이 그 종류 말인 앱은 시스템에 등록돼 있지 않아도 찾는다
        assertEquals(listOf("com.sec.android.app.myfiles"), ko("내 파일에서 계약서 찾아 줘"))
    }

    /** 「알람 설정해 줘」는 설정 앱을 열라는 말이 아니다. */
    @Test fun koreanGenericLabelIsNotAName() = runTest {
        assertEquals(listOf("com.sec.android.app.clockpackage"), ko("7시 알람 설정해 줘"))
        assertEquals(emptyList<String>(), ko("설정 좀 바꿔 줘"))
    }

    /** 종류 말 뒤에 한글이 이어지면 다른 낱말이다: 메모리는 메모가 아니고 노트북은 노트가 아니다. */
    @Test fun koreanKindWordInsideAnotherWordIsNotAKind() = runTest {
        assertEquals(emptyList<String>(), ko("메모리 부족하다는데 정리해 줘"))
        assertEquals(emptyList<String>(), ko("노트북 최저가 찾아 줘"))
        assertEquals(emptyList<String>(), ko("문자열 뒤집는 코드 짜 줘"))
    }

    /** 앱 이름 바로 뒤의 종류 말은 그 앱 안의 것이다(「네이버 지도」「카카오톡의 캘린더」). */
    @Test fun koreanKindWordAfterAnAppNameBelongsToIt() = runTest {
        assertEquals(listOf("com.nhn.android.search"), ko("네이버 메모에 적어 둔 것 보여 줘"))
        assertEquals(listOf("com.kakao.talk"), ko("카카오톡의 캘린더 일정 알려 줘"))
        // 사이에 다른 말이 있으면 둘 다 가리킨다
        assertEquals(listOf("com.kakao.talk", "com.samsung.android.calendar"), ko("카카오톡 메시지를 보고 캘린더에 넣어 줘"))
    }

    /**
     * 종류 말 앞에 한글이 붙어 있으면 다른 낱말이다(손목시계, 특수문자). 뒤에 붙는 조사도 받침에 맞아야 한다:
     * 「음악가」의 「가」는 받침 뒤에 올 수 없으니 조사가 아니다. 「지도하는」은 가르친다는 말이다(2차 리뷰).
     */
    @Test fun koreanKindWordNeedsWordBoundariesOnBothSides() = runTest {
        val apps = galaxy + listOf("com.nhn.android.nmap" to "네이버 지도", "com.samsung.android.messaging" to "Samsung Messages", "com.sec.android.app.music" to "Samsung Music")
        val system = AppKindLookup { kind ->
            when (kind) {
                AppKind.CLOCK -> listOf("com.sec.android.app.clockpackage")
                AppKind.MESSAGES -> listOf("com.samsung.android.messaging")
                AppKind.MUSIC -> listOf("com.sec.android.app.music")
                AppKind.MAPS -> listOf("com.nhn.android.nmap")
                else -> emptyList()
            }
        }
        suspend fun pk(text: String) = AppCandidates.resolve(text, apps, system).map { it.pkg }
        assertEquals(emptyList<String>(), pk("손목시계 최저가 찾아 줘"))
        assertEquals(emptyList<String>(), pk("비밀번호에 특수문자를 넣어 줘"))
        assertEquals(emptyList<String>(), pk("학생 진로 지도하는 방법 찾아 줘"))
        assertEquals(emptyList<String>(), pk("음악가 베토벤 전기 찾아 줘"))
        // 낱말로 쓰인 것은 전과 같이 찾는다. 조사는 받침에 맞는 것이 붙는다
        assertEquals(listOf("com.sec.android.app.clockpackage"), pk("시계 앱에서 타이머 맞춰 줘"))
        assertEquals(listOf("com.sec.android.app.clockpackage"), pk("알람을 7시로 맞춰 줘"))
        assertEquals(listOf("com.samsung.android.messaging"), pk("엄마한테 문자 보내 줘"))
        assertEquals(listOf("com.samsung.android.messaging"), pk("문자로 주소 보내 줘"))
        assertEquals(listOf("com.nhn.android.nmap"), pk("지도에서 강남역 찾아 줘"))
        assertEquals(listOf("com.sec.android.app.music"), pk("음악이 듣고 싶어, 음악 틀어 줘"))
        assertEquals(listOf("com.samsung.android.app.notes"), pk("이거 메모해 줘"))
    }
}
