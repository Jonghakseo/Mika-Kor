// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

/**
 * Recognizes the "back" control among the interactive elements of a screen, for the fallback when injecting back doesn't work.
 *
 * Recognition order (earlier is more reliable): name matches a back word exactly → name contains a back word → unnamed icon-like control in the top-left corner.
 * If nothing is recognized it returns null and lets the caller decide whether to tap anyway; no blind tapping here.
 */
object BackAffordance {
    private val EXACT = setOf(
        "返回", "后退", "回退", "返回键", "向上导航",
        "back", "navigate up", "previous",
        "←", "↩", "‹", "＜",
        "뒤로", "뒤로가기", "뒤로 가기", "이전", "이전으로", "이전 화면", "위로 이동", "위로 탐색", "상위 메뉴로 이동",
    )
    // Does not contain "back": as a substring it would wrongly hit feedback/backup/background
    private val CONTAINS = listOf("返回", "后退", "回退", "向上导航", "previous", "navigate up")
    // 한국어는 이름이 이 말로 시작할 때만 본다(「뒤로가기 버튼」). 중간에 든 것은 다른 버튼이다:
    // 「10초 뒤로 가기」(되감기),「맨 위로 이동」(목록 맨 위로). 「뒤로」「이전」만으로는 넣지 않는다:「이전 곡」「이전 페이지」가 걸린다
    private val STARTS_KO = listOf("뒤로가기", "뒤로 가기", "위로 이동", "위로 탐색", "상위 메뉴로 이동")
    private val ICON_ROLES = setOf("ImageButton", "AppCompatImageButton", "ImageView", "Image")
    // Last segment of the back control's resource id (package name and /id/ prefix removed)
    private val RESOURCE_SEGMENTS = setOf("back", "navigate_up", "arrow_back", "btn_back", "toolbar_back", "action_bar_up")

    fun find(elements: List<UiElement>, screenWidth: Int, screenHeight: Int): UiElement? {
        if (screenWidth <= 0 || screenHeight <= 0) return null
        val clickable = elements.filter { it.clickable }
        clickable.firstOrNull { isExact(it.name) }?.let { return it }
        clickable.firstOrNull { isBackResource(it.resourceId) }?.let { return it }
        clickable.firstOrNull { isBackLike(it.name) }?.let { return it }
        return clickable.firstOrNull { it.name.isBlank() && isTopLeftIcon(it, screenWidth, screenHeight) }
    }

    private fun isExact(name: String): Boolean {
        val n = name.trim().lowercase()
        return n.isNotEmpty() && n in EXACT
    }

    private fun isBackLike(name: String): Boolean {
        val n = name.trim().lowercase()
        return n.isNotEmpty() && (CONTAINS.any { n.contains(it) } || STARTS_KO.any { n.startsWith(it) })
    }

    private fun isBackResource(id: String?): Boolean {
        if (id == null) return false
        return id.substringAfterLast('/').lowercase() in RESOURCE_SEGMENTS
    }

    private fun isTopLeftIcon(e: UiElement, screenWidth: Int, screenHeight: Int): Boolean =
        e.role in ICON_ROLES &&
            e.centerX <= screenWidth * TOP_LEFT_X &&
            e.centerY <= screenHeight * TOP_LEFT_Y

    private const val TOP_LEFT_X = 0.2
    private const val TOP_LEFT_Y = 0.15
}
