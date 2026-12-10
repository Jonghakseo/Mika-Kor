// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

/**
 * 动作之后界面上新出现的「到上限了」的说法:今天的次数用完了、操作太频繁、明天再来一类。
 * 只认动作之后才出现的短文字(提示条、弹窗、页面弹框的话):动作前就在屏上的(说明文字、帮助页)不算,
 * 长段落不算。不按网站、App 认,只按说法认。
 */
object LimitNotice {
    /** 比对时去掉空白、不分大小写。 */
    val WORDS = listOf(
        "次数已用完", "次数用完", "机会已用完", "额度已用完", "已达上限", "已达到上限", "达到上限", "超过上限", "超出上限",
        "明天再来", "明日再来", "明天再试", "明日再试", "操作过于频繁", "操作太频繁", "操作频繁", "请求过于频繁", "访问过于频繁",
        "limitreached", "reachedthelimit", "reachedyourlimit", "reachedthedailylimit", "reachedyourdailylimit", "dailylimit",
        "tryagaintomorrow", "comebacktomorrow", "toomanyrequests", "doingthattoooften",
        // 한국어. 「잠시 후 다시 시도」는 통신 오류에도 나오는 말이라 넣지 않는다
        "내일다시시도", "내일다시이용", "요청이너무많", "너무많은요청", "너무자주", "활동이제한", "활동을제한", "일시적으로제한되었",
    )

    /** 「已达到沟通上限」「超过每日投递上限」这样中间夹着几个字的说法。 */
    private val REACHED = Regex("(已达|达到|超过|超出)[^，,。.!！?？]{0,6}上限")

    /**
     * 한국어는 어순이 반대다: 「일일 지원 한도를 초과했습니다」「횟수를 모두 사용했습니다」「제한에 도달했습니다」.
     * 「한도 초과 시 안내」 같은 메뉴 이름은 걸리지 않게, 이미 일어났다는 말투만 인정한다.
     */
    private val REACHED_KO = Regex("(한도|횟수|제한)[^，,。.!！?？]{0,6}(초과했|초과하였|초과하셨|초과되었|초과됐|도달했|도달하였|도달하셨|소진되었|소진됐|소진했|모두사용했|모두사용하였|모두사용하셨)")

    /** 算「短文字」的上限(去掉空白后的字数):提示条、弹窗里的一两句话。 */
    private const val MAX_CHARS = 120

    /** [before] 是动作前的一屏(读不到为 null,这时屏上的都算新出现的);返回新出现的那句话,没有为 null。 */
    fun find(before: ScreenSnapshot?, after: ScreenSnapshot?): String? {
        after ?: return null
        val earlier = before?.let(::texts).orEmpty().map(::compact).toSet()
        return texts(after).firstOrNull { t ->
            val c = compact(t)
            c.length <= MAX_CHARS && c !in earlier && (WORDS.any { it in c } || REACHED.containsMatchIn(c) || REACHED_KO.containsMatchIn(c))
        }?.trim()
    }

    private fun texts(s: ScreenSnapshot): List<String> =
        s.elements.filter { !it.editable && !it.hint && it.name.isNotBlank() }.map { it.name } + listOfNotNull(s.web?.dialog?.message)

    private fun compact(t: String) = t.filterNot(Char::isWhitespace).lowercase()
}
