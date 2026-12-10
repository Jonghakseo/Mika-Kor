// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.a11y

import com.wangzan101.mika.core.safety.gate.IrreversibleDetector
import com.wangzan101.mika.core.screen.uistate.Hant
import kotlin.math.hypot

/**
 * Pure-logic criteria for the click fallback (ClickFallback) when the first click channel has no effect:
 * - [mayBeOutward]: when the button text or resource ID looks like send, submit, pay, delete, confirm or another outward or irreversible action, do not retry through the second channel; better to try only once;
 * - [pickTarget]: when a coordinate tap gets no reaction, among the clickable targets containing (x, y) pick the smallest one within the full-screen share limit and switch to a node click.
 */
internal object ClickFallback {
    /** When looking up clickable nodes by coordinates, the target area is at most this share of the full screen and the height at most this share of the screen height (excluding full- or half-screen background containers). */
    const val MAX_AREA_SHARE = 0.35
    const val MAX_HEIGHT_SHARE = 0.50
    private const val MAX_BUTTON_LABEL_LEN = 24

    private val CONFIRM_WORDS = setOf(
        "确认", "确定", "完成", "好", "好的", "允许", "同意",
        "확인", "완료", "네", "예", "허용", "동의", "알겠습니다",
        "ok", "okay", "confirm", "done", "yes", "allow", "agree",
    )
    private val OUTWARD_ID_WORDS = setOf(
        "send", "submit", "pay", "payment", "checkout", "order",
        "delete", "remove", "confirm", "post", "publish", "reply",
    )

    /**
     * Toggle buttons: a second tap through the second channel would switch a just-enabled state back off (favorite, follow, like, mute),
     * or start something again (answer, dial). When a custom-drawn icon only changes color, the frame differs by fewer than 3 cells and the tree doesn't change, so only the name can stop it.
     */
    private val STATEFUL_CJK = setOf("关注", "订阅", "收藏", "点赞", "喜欢", "静音", "接听", "拨打", "挂断")
    private val STATEFUL_EN = setOf(
        "follow", "following", "unfollow", "like", "liked", "favorite", "favourite",
        "subscribe", "subscribed", "mute", "muted",
    )
    /**
     * 한국어 개폐 버튼. 뒤에 개수만 붙거나(「좋아요 12」) 앞에 대상이 붙는(「게시물 좋아요」) 것까지 본다.
     * 포함으로 보지 않는 까닭:「찜」은 음식 이름(찜닭, 갈비찜)에 흔하고,「구독」은「구독 혜택 안내」같은 메뉴에도 들어 있다.
     */
    private val STATEFUL_KO = setOf("좋아요", "팔로우", "팔로잉", "구독", "즐겨찾기", "북마크", "스크랩", "음소거")
    /** 한 글자이거나 뒤에 다른 말이 붙으면 뜻이 달라지는 것: 그 말 자체이거나 뒤에 개수만 붙을 때만 본다. */
    private val STATEFUL_KO_EXACT = setOf(
        "찜", "찜하기", "구독중", "좋아요취소", "구독취소", "팔로우취소", "전화받기", "전화걸기", "통화종료",
    )
    private val ID_SPLIT = Regex("(?=[A-Z])|[/_\\-.:]+")

    /** Clickable candidate containing a point: [item] the caller's object, [left]/[top]/[right]/[bottom] the pixel bounds clipped to the screen. */
    data class Candidate<T>(
        val item: T,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val label: String? = null,
        val resourceId: String? = null,
        val scrollable: Boolean = false,
        val webView: Boolean = false,
    ) {
        val width: Int get() = (right - left).coerceAtLeast(0)
        val height: Int get() = (bottom - top).coerceAtLeast(0)
        val area: Long get() = width.toLong() * height
        val centerX: Int get() = (left + right) / 2
        val centerY: Int get() = (top + bottom) / 2
        fun contains(x: Int, y: Int): Boolean = x in left until right && y in top until bottom
    }

    /**
     * Returns true when the name or resource ID looks like a send, submit, pay, delete or confirm button, or a toggle button,
     * so the second channel is not tapped automatically: better that this tap does nothing than switch a just-enabled state back or start something again.
     * When [clickable] is true (the default), [label] covers the same kind of names as the irreversibility check before the tap (elementHit in IrreversibleDetector):
     * the tapped node, its clickable ancestors, candidates; a clickable container without a name uses the joined text of its children. Irreversible words then ignore total length, as over there:
     * English buttons often carry an object ("Send message to ..."), and container names often carry an amount ("立即支付 ¥1,299.00 (含运费…)" (Pay now, incl. shipping)).
     * Passing false is for non-clickable body text in the tapped area; only text within [MAX_BUTTON_LABEL_LEN] characters is checked.
     */
    fun mayBeOutward(label: String?, resourceId: String?, clickable: Boolean = true): Boolean {
        val trimmed = label?.trim().orEmpty()
        val short = trimmed.isNotEmpty() && trimmed.length <= MAX_BUTTON_LABEL_LEN
        if ((short || (clickable && trimmed.isNotEmpty())) && IrreversibleDetector.matchName(trimmed) != null) return true
        // Confirm words and English toggle words are compared as whole strings, Chinese toggle words by containment ("点赞(12)" (Like (12))); they easily appear in long body text, so only short text is checked
        if (short) {
            val norm = Hant.fold(trimmed).filterNot(Char::isWhitespace).lowercase().trimEnd { !it.isLetterOrDigit() }
            if (norm in CONFIRM_WORDS) return true
            if (STATEFUL_CJK.any { it in norm } || norm in STATEFUL_EN || statefulKorean(norm)) return true
        }
        if (!resourceId.isNullOrBlank()) {
            val tail = resourceId.substringAfterLast('/')
            val words = tail.split(ID_SPLIT).map { it.lowercase() }.filter { it.isNotEmpty() }
            if (words.any { it in OUTWARD_ID_WORDS || it in STATEFUL_EN }) return true
        }
        return false
    }

    private fun statefulKorean(norm: String): Boolean {
        fun own(w: String) = norm == w || (norm.startsWith(w) && norm.drop(w.length).none(Char::isLetter))
        return STATEFUL_KO_EXACT.any(::own) || STATEFUL_KO.any { own(it) || norm.endsWith(it) }
    }

    /**
     * From the candidates, pick the smallest clickable target that contains ([x], [y]), is not a scroll container, not a WebView, not an outward action and not too large;
     * when areas are equal, pick the one whose center is closest to ([x], [y]).
     */
    fun <T> pickTarget(
        x: Int,
        y: Int,
        screenWidth: Int,
        screenHeight: Int,
        candidates: Iterable<Candidate<T>>,
    ): T? {
        if (screenWidth <= 0 || screenHeight <= 0) return null
        val maxArea = (screenWidth.toLong() * screenHeight * MAX_AREA_SHARE).toLong()
        val maxHeight = (screenHeight * MAX_HEIGHT_SHARE).toInt()
        return candidates
            .filter { c ->
                !c.scrollable && !c.webView &&
                    c.width > 0 && c.height in 1..maxHeight &&
                    c.area in 1..maxArea &&
                    c.contains(x, y) &&
                    !mayBeOutward(c.label, c.resourceId)
            }
            .minWithOrNull(
                compareBy<Candidate<T>> { it.area }
                    .thenBy { hypot((it.centerX - x).toDouble(), (it.centerY - y).toDouble()) }
            )?.item
    }
}
