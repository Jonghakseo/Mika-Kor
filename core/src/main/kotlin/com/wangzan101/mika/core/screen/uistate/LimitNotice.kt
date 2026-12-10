// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

/**
 * A "limit reached" message newly shown on screen after an action: today's count is used up, too many operations, come back tomorrow, and the like.
 * Only short text that appears after the action counts (toasts, popups, page dialog text): what was on screen before the action (descriptions, help pages) doesn't,
 * and long paragraphs don't. Recognized by wording only, not by website or app.
 */
object LimitNotice {
    /** Whitespace is removed and case ignored when comparing. */
    val WORDS = listOf(
        "次数已用完", "次数用完", "机会已用完", "额度已用完", "已达上限", "已达到上限", "达到上限", "超过上限", "超出上限",
        "明天再来", "明日再来", "明天再试", "明日再试", "操作过于频繁", "操作太频繁", "操作频繁", "请求过于频繁", "访问过于频繁",
        "limitreached", "reachedthelimit", "reachedyourlimit", "reachedthedailylimit", "reachedyourdailylimit", "dailylimit",
        "tryagaintomorrow", "comebacktomorrow", "toomanyrequests", "doingthattoooften",
        // 한국어. 「잠시 후 다시 시도」는 통신 오류에도 나오는 말이라 넣지 않는다
        "내일다시시도", "내일다시이용", "요청이너무많", "너무많은요청", "너무자주", "활동이제한", "활동을제한", "일시적으로제한되었",
    )

    /** Wordings with a few characters in between, such as "已达到沟通上限" (chat limit reached) and "超过每日投递上限" (daily application limit exceeded). */
    private val REACHED = Regex("(已达|达到|超过|超出)[^，,。.!！?？]{0,6}上限")

    /**
     * 한국어는 어순이 반대다: 「일일 지원 한도를 초과했습니다」「횟수를 모두 사용했습니다」「제한에 도달했습니다」.
     * 「한도 초과 시 안내」 같은 메뉴 이름은 걸리지 않게, 이미 일어났다는 말투만 인정한다.
     */
    private val REACHED_KO = Regex("(한도|횟수|제한)[^，,。.!！?？]{0,6}(초과했|초과하였|초과하셨|초과되었|초과됐|도달했|도달하였|도달하셨|소진되었|소진됐|소진했|모두사용했|모두사용하였|모두사용하셨)")

    /** Upper limit for "short text" (character count with whitespace removed): a sentence or two in a toast or popup. */
    private const val MAX_CHARS = 120

    /** [before] is the screen before the action (null when it can't be read; then everything on screen counts as new); returns the newly shown sentence, null if none. */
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
