// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.knowledge

/**
 * Apps users often name by "kind" (calculator, notes, camera...). The one each vendor ships has a different name and package name,
 * so only the kind and how people say it are recorded here; which one it is on this phone is asked of the system ([AppKindLookup]) or found by comparing with the app names on the phone.
 */
enum class AppKind(val words: List<String>) {
    CALCULATOR(listOf("计算器", "計算機", "calculator", "계산기")),
    CALENDAR(listOf("日历", "日曆", "行事曆", "calendar", "캘린더", "달력")),
    CAMERA(listOf("相机", "相機", "camera", "카메라")),
    CLOCK(listOf("闹钟", "鬧鐘", "时钟", "時鐘", "秒表", "alarm clock", "stopwatch", "알람", "시계", "스톱워치")),
    GALLERY(listOf("相册", "相簿", "图库", "圖庫", "gallery", "갤러리", "사진첩")),
    CONTACTS(listOf("通讯录", "通訊錄", "联系人", "聯絡人", "contacts", "연락처", "주소록")),
    DIALER(listOf("拨号", "撥號", "打电话", "打電話", "dialer", "전화 앱", "다이얼")),
    MESSAGES(listOf("短信", "簡訊", "sms", "문자")),
    EMAIL(listOf("邮件", "郵件", "邮箱", "電子郵件", "email", "이메일", "메일")),
    // 「인터넷」은 넣지 않는다:「인터넷에서 찾아줘」는 브라우저 앱을 열라는 말이 아니다
    BROWSER(listOf("浏览器", "瀏覽器", "browser", "브라우저")),
    MAPS(listOf("地图", "地圖", "지도")),
    MUSIC(listOf("音乐", "音樂", "music", "음악")),
    FILES(listOf("文件管理", "檔案管理", "file manager", "파일 관리", "내 파일")),
    NOTES(listOf("备忘录", "備忘錄", "记事本", "記事本", "便签", "便簽", "笔记", "筆記", "memo", "notes", "메모", "메모장", "노트")),
    WEATHER(listOf("天气", "天氣", "weather", "날씨")),
    RECORDER(listOf("录音", "錄音", "voice recorder", "녹음")),
}

/** Package names of the apps the system on this phone has registered as handling a kind (default app, role, apps that can take this kind of action); empty when none is found. */
fun interface AppKindLookup {
    suspend fun holders(kind: AppKind): List<String>
}

/**
 * At the start of a run, find the apps installed on this phone that the user's sentence may refer to, and hand them to the model as candidates (saving the turn that would first list all apps).
 * Only gives candidates, does not decide for the model, does not open anything; when none match or there are too many, none are given and the model lists them itself as usual.
 *
 * Two layers, sharing one set of rules for "does this stretch of text count as naming an app":
 * 1. the sentence contains the full display name of an installed app;
 * 2. the sentence contains a phrasing for a kind ([AppKind]): the apps the system registered for this kind, plus apps whose display name is itself a phrasing of this kind (e.g. saying "备忘录" (memo) when the app on the phone is called "笔记" (notes)).
 *
 * Rules: longer names win (the "微信" in "微信读书" does not count); a kind phrasing right after some app's name (with at most words like "里的" (in) between) does not count ("小红书笔记" means Xiaohongshu);
 * English words need word boundaries; overly generic display names (ones like "设置" (Settings) and "相机" (Camera)) don't count as display names and are left to the kind layer.
 */
object AppCandidates {
    data class Candidate(val label: String, val pkg: String, val kind: AppKind?)

    /** When a kind has more candidates than this, it counts as unsure and none are given. */
    internal const val MAX_PER_KIND = 3
    internal const val MAX_TOTAL = 5
    private const val HEADER = "Installed apps the request may refer to (matched from this phone's app names and the system's default apps; " +
        "launch one directly, or list apps if none fits): "

    private data class Span(val start: Int, val end: Int, val label: String?, val pkg: String?, val kind: AppKind?)

    /**
     * [installed] is (package name, display name); [covered] holds package names already given elsewhere (the channel line of app knowledge), not given again.
     */
    suspend fun resolve(
        text: String, installed: List<Pair<String, String>>, lookup: AppKindLookup?, covered: Set<String> = emptySet(),
        otherNames: List<String> = emptyList(),
    ): List<Candidate> {
        val t = text.lowercase()
        val labels = installed.filter { it.second.trim().length >= 2 }
        // Overly generic display names are not used as names; that stretch of text is left to the kind layer ("新建一条笔记" (create a note) is looked up by the kind "笔记" (notes))
        val named = labels.filter { it.second.trim().lowercase() !in GENERIC_LABELS }
        // All stretches that might count: names of installed apps, names recognized elsewhere (knowledge entries), kind phrasings
        val raw = mutableListOf<Span>()
        // The length of a stretch is measured on the lowercased form (a few letters get longer when lowercased, such as Turkish İ)
        named.forEach { (pkg, label) ->
            val term = label.trim().lowercase()
            occurrences(t, term).forEach { raw += Span(it, it + term.length, label.trim(), pkg, null) }
        }
        otherNames.map { it.trim().lowercase() }.filter { it.length >= 2 }.distinct()
            .forEach { n -> occurrences(t, n).forEach { raw += Span(it, it + n.length, null, null, null) } }
        AppKind.entries.forEach { k -> k.words.forEach { w -> w.lowercase().let { term -> occurrences(t, term, kindWord = true).forEach { raw += Span(it, it + term.length, null, null, k) } } } }
        // Longer first; at equal length, a specific app name comes before a kind phrasing
        val accepted = mutableListOf<Span>()
        for (s in raw.sortedWith(compareBy({ -(it.end - it.start) }, { it.pkg == null }, { it.start }))) {
            if (accepted.any { it.start < s.end && s.start < it.end }) continue
            accepted += s
        }
        // A kind phrasing right after an app name ("小红书笔记", "小红书里的笔记") means something inside that app;
        // two app names next to each other ("淘宝京东比价", compare prices on Taobao and JD.com) each count on their own
        val kept = accepted.filter { s ->
            s.kind == null || accepted.none { it.kind == null && it.end <= s.start && t.substring(it.end, s.start).let { gap -> gap.length <= MAX_INSIDE && gap.all { c -> c in INSIDE } } }
        }

        val out = LinkedHashMap<String, Candidate>()
        kept.filter { it.pkg != null }.sortedBy { it.start }
            .forEach { out.putIfAbsent(it.pkg!!, Candidate(it.label!!, it.pkg, null)) }
        val byPkg = installed.toMap()
        for (kind in kept.mapNotNull { it.kind }.distinct()) {
            val system = try {
                lookup?.holders(kind).orEmpty()
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }.filter { it in byPkg }
            val byName = labels.filter { (_, l) -> kind.words.any { w -> l.trim().lowercase().contains(w.lowercase()) } }.map { it.first }
            val pkgs = (system + byName).distinct()
            if (pkgs.isEmpty() || pkgs.size > MAX_PER_KIND) continue
            pkgs.forEach { out.putIfAbsent(it, Candidate(byPkg.getValue(it), it, kind)) }
        }
        return out.values.filter { it.pkg !in covered }.take(MAX_TOTAL)
    }

    /** The line for the model; null when there are no candidates. */
    fun line(candidates: List<Candidate>): String? {
        if (candidates.isEmpty()) return null
        return HEADER + candidates.joinToString(" | ") { c ->
            "${c.label} (${c.pkg}" + (c.kind?.let { ", ${it.name.lowercase().replace('_', ' ')}" } ?: "") + ")"
        }
    }

    private fun occurrences(text: String, term: String, kindWord: Boolean = false): List<Int> {
        if (term.isEmpty()) return emptyList()
        val out = mutableListOf<Int>()
        var from = 0
        while (true) {
            val i = text.indexOf(term, from)
            if (i < 0) return out
            val before = text.getOrNull(i - 1)
            val after = text.getOrNull(i + term.length)
            val leftOk = !term.first().isAsciiAlnum() || before == null || !before.isAsciiAlnum()
            val rightOk = !term.last().isAsciiAlnum() || after == null || !after.isAsciiAlnum()
            // 한국어 종류 말은 앞뒤에 한글이 이어지면 다른 낱말이기 쉽다(손목시계, 특수문자, 메모리, 노트북, 문자열):
            // 앞은 한글이 아니어야 하고, 뒤는 조사나 「해」「앱」이 올 때만 인정한다
            val koreanOk = !kindWord || !hangul(term.last()) ||
                ((before == null || !hangul(before)) && (after == null || !hangul(after) || koFollows(text, i + term.length, term.last())))
            if (leftOk && rightOk && koreanOk) out += i
            from = i + 1
        }
    }

    /**
     * The characters for "in some app": when they sit between an app name and a kind phrasing, the kind phrasing is still something inside that app.
     * 한국어는 띄어 쓰므로 공백도 넣는다(「네이버 지도」「카카오톡의 캘린더」「유튜브에서 음악」).
     */
    private const val INSIDE = "里的中内上 의에서안내속"
    private const val MAX_INSIDE = 3

    private fun hangul(c: Char) = c in '\uAC00'..'\uD7A3'
    /** 종류 말 바로 뒤에 붙어도 되는 조사와 말: 받침과 관계없는 것. 「하」는 넣지 않는다(「지도하는 방법」은 가르친다는 말이다). */
    private val KO_FOLLOW = listOf("에", "의", "도", "만", "하고", "한테", "부터", "까지", "요", "야", "해", "좀", "앱", "어플")
    /** 받침 있는 말 뒤에만 오는 조사(알람이, 달력을, 메모장으로)와 받침 없는 말 뒤에만 오는 조사(지도가, 문자를, 시계로). */
    private val KO_AFTER_FINAL = listOf("이", "은", "을", "과", "으로")
    private val KO_AFTER_VOWEL = listOf("가", "는", "를", "와", "로", "랑")
    private const val FINAL_RIEUL = 8

    /** [at]부터 조사가 온다. [last]는 종류 말의 마지막 음절이다: 「음악가」의 「가」는 받침 뒤라서 조사가 아니다. */
    private fun koFollows(text: String, at: Int, last: Char): Boolean {
        val final = (last.code - 0xAC00) % 28
        // ㄹ 받침 뒤에는 「으로」가 아니라 「로」가 온다(달력으로, 연필로)
        val byFinal = if (final == 0) KO_AFTER_VOWEL else if (final == FINAL_RIEUL) KO_AFTER_FINAL + "로" else KO_AFTER_FINAL
        return (KO_FOLLOW + byFinal).any { text.startsWith(it, at) }
    }

    private fun Char.isAsciiAlnum() = this in 'a'..'z' || this in '0'..'9'

    /** Display names that are too generic and often used as ordinary words in a sentence: they don't count as display names ("设置一个闹钟" (set an alarm) is not asking to open Settings). */
    private val GENERIC_LABELS = setOf(
        "设置", "設定", "settings", "相机", "相機", "camera", "电话", "電話", "phone", "信息", "訊息", "messages", "文件", "檔案", "files",
        "手机", "手機", "音乐", "音樂", "music", "视频", "影片", "videos", "主题", "主題", "themes", "工具", "tools", "健康", "health",
        "日历", "日曆", "calendar", "时钟", "時鐘", "clock", "天气", "天氣", "weather", "笔记", "筆記", "notes", "相册", "相簿", "gallery",
        "邮件", "郵件", "email", "地图", "地圖", "maps", "计算器", "計算機", "calculator", "录音机", "浏览器", "瀏覽器", "browser",
        "联系人", "聯絡人", "contacts", "通讯录", "短信", "store", "应用市场", "应用商店", "钱包", "wallet", "搜索", "search",
        // 한국어 기본 앱 이름:「알람 설정해 줘」는 설정 앱을 열라는 말이 아니다
        "설정", "카메라", "전화", "메시지", "파일", "내 파일", "휴대전화", "음악", "동영상", "테마", "도구", "건강", "캘린더", "시계", "날씨",
        "노트", "메모", "갤러리", "이메일", "지도", "계산기", "음성 녹음", "인터넷", "연락처", "스토어", "지갑", "검색",
    )
}
