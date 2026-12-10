// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

/**
 * Whether this screen's accessibility tree is good enough; when it is not, written into the screen-read result as treeQuality.
 * [Partial]: the tree is missing a part (most controls have no name, or there is a fair amount of on-screen text that the tree lacks); [Unusable]: almost nothing can be read from the tree;
 * [Protected]: a screenshot-protected page whose frame cannot be seen either (handled as protected, as before).
 */
internal enum class TreeQuality(val wire: String) {
    Adequate("adequate"), Partial("partial"), Unusable("unusable"), Protected("protected"),
}

/** One judgment. [quality] null: the tree alone cannot tell, and the on-screen text must be read to decide (it stays null if no text can be read); [reason] is why it is not good enough, and becomes the imageReason when a frame is attached. */
internal data class TreeCheck(val quality: TreeQuality?, val reason: String? = null) {
    /** The tree is missing things or unusable: the model has to fill in from the frame or the on-screen text. */
    val poor: Boolean get() = quality == TreeQuality.Partial || quality == TreeQuality.Unusable
}

/**
 * Judge first with the cheap tree, and if that cannot tell, read the on-screen text (OCR) and compare. Text is skipped only when the tree is "clearly good enough": enough named elements, most controls named,
 * and no large area without a single character in the app window (canvas, map, image, web page whose content cannot be read). Everything else that is uncertain reads the text, preferring one read too many.
 */
internal object TreeAdequacy {
    /** With fewer named elements than this it cannot tell: a simple page with only a few words looks the same as a tree missing a large part. */
    private const val ENOUGH_NAMED = 6
    /** Once named elements reach this number, the tree text is clearly good enough: even if clickable controls are not all named, it is not judged "missing a part" and does not switch to OCR because of that. */
    private const val RICH_NAMED = 20
    /** A node whose subtree has not a single character and covers this much of the screen (0–1) is a blind area. */
    private const val BLIND_AREA = 0.2
    /** A node with this many named elements inside it is just a backing layer underneath (background image, container) and does not count as a blind area. */
    private const val NAMED_INSIDE = 3
    /** If OCR adds this many lines of text not in the tree, the tree counts as missing a part. */
    private const val MISSING_LINES = 3
    private const val APPLICATION = "application"

    fun ofTree(s: ScreenSnapshot): TreeCheck {
        if (s.protected) return TreeCheck(TreeQuality.Protected)
        if (s.unreadableApp != null && s.elements.none { it.meaningful }) return TreeCheck(TreeQuality.Unusable, "unreadable_window")
        if (!s.hasWindow && s.web == null) return TreeCheck(TreeQuality.Adequate)
        if (s.elements.isEmpty()) return TreeCheck(TreeQuality.Unusable, "empty_elements")
        val named = s.elements.filter { it.name.isNotBlank() }
        val controls = s.elements.filter { it.clickable || it.editable }
        // resourceId is often an internal developer ID and cannot be treated as a control name the user would recognize.
        val namedControls = controls.count { it.name.isNotBlank() || !it.placeholder.isNullOrBlank() }
        // The tree already has enough named elements: the page is rich in text, the model can understand and operate by ref, so a few unnamed controls do not make it "missing a part"
        val richNamed = named.size >= RICH_NAMED
        if (!richNamed && controls.isNotEmpty() && (namedControls == 0 || (controls.size >= 4 && namedControls * 3 <= controls.size)))
            return TreeCheck(if (named.isEmpty()) TreeQuality.Unusable else TreeQuality.Partial, "unlabeled_controls")
        if (named.isEmpty()) return TreeCheck(TreeQuality.Unusable, "no_text")
        if (named.size < ENOUGH_NAMED || blindArea(s, named)) return TreeCheck(null)
        return TreeCheck(TreeQuality.Adequate)
    }

    /** When the tree cannot tell, decide from the text OCR added that is not in the tree ([missing], misrecognized lines already removed); if no text was read ([missing] is null), it still cannot tell. */
    fun withText(tree: TreeCheck, missing: List<VisibleTextLine>?): TreeCheck {
        if (tree.quality != null || missing == null) return tree
        return if (missing.size >= MISSING_LINES) TreeCheck(TreeQuality.Partial, "text_outside_tree") else TreeCheck(TreeQuality.Adequate)
    }

    /** The app window has a blind area: a subtree without a single character, large enough, and not a backing layer under named elements. */
    private fun blindArea(s: ScreenSnapshot, named: List<UiElement>): Boolean {
        var found = false
        // Returns whether this subtree has any text; a single pass, each node looked at only once
        fun visit(node: UiTreeNode): Boolean {
            var text = !node.text.isNullOrBlank() || !node.description.isNullOrBlank() || !node.hintText.isNullOrBlank()
            for (child in node.children) if (visit(child)) text = true
            if (!text && !found && area(node.bounds) >= BLIND_AREA && named.count { inside(it.bounds, node.bounds) } < NAMED_INSIDE) found = true
            return text
        }
        s.windows.filter { it.type == APPLICATION }.forEach { w -> w.nodes.forEach { visit(it) } }
        return found
    }

    private fun area(b: List<Int>): Double =
        if (b.size != 4) 0.0 else (b[2] - b[0]).coerceAtLeast(0).toDouble() * (b[3] - b[1]).coerceAtLeast(0) / (999.0 * 999.0)

    private fun inside(e: List<Int>, b: List<Int>): Boolean {
        if (e.size != 4 || b.size != 4) return false
        val x = (e[0] + e[2]) / 2; val y = (e[1] + e[3]) / 2
        return x in b[0]..b[2] && y in b[1]..b[3]
    }
}
