// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

import kotlin.math.hypot

/**
 * Features used to recognize "the same element" on a new screen. [context] is the nearest named element before it in traversal order,
 * so that a same-named button elsewhere that moves up after scrolling is not mistaken for it. [hint]: the name is the input field's hint/preset text (which rotates);
 * [inList]: the element is in a list container (list items are reused, so the same position may switch to another entry).
 */
data class ElementLocator(
    val role: String,
    val name: String,
    val resourceId: String?,
    val centerX: Int,
    val centerY: Int,
    val context: String?,
    val hint: Boolean = false,
    val inList: Boolean = false,
)

sealed interface Relocation {
    /** [index] is the index in the new list. */
    data class Found(val index: Int) : Relocation
    /** Still there, but the context changed or it moved too far. */
    data object Moved : Relocation
    /** No name and no resource ID, or several identical ones. */
    data object Ambiguous : Relocation
    /** No longer on the new screen. */
    data object Gone : Relocation
}

/** Maximum center shift allowed when relocating: this fraction of the screen's short side. */
const val RELOCATE_MAX_SHIFT = 0.15

/** Shift limit for "still in place": this fraction of the screen's short side. */
const val SAME_SPOT_SHIFT = 0.02

/**
 * After a ref expires, finds the unique counterpart of [previous] in [after]. It counts as found only when all of these hold: same type, name and resource ID,
 * and it is the only one in both the old list [before] and the new list; same context; center moved no more than [RELOCATE_MAX_SHIFT] of the short side.
 *
 * When the page as a whole hasn't moved (see [stationary]), two things are relaxed, to cope with pages where only a part changes, such as carousels and countdowns:
 * - context changed but the element is still in place and not in a list container (list items are reused): still counts as found;
 * - name changed, but old and new have the same resource ID and type, are still in place and alone in that spot, and the names differ only in digits and whitespace
 *   ("跳过 3" → "跳过 2", Skip 3 → Skip 2), or the old name is a rotating preset text of an input field (hint): also counts as found.
 *   Changes of meaning such as "关注" (Follow) → "已关注" (Following) or "下一步" (Next) → "确认支付" (Confirm payment) do not count.
 */
fun relocate(previous: ElementLocator, before: List<ElementLocator>, after: List<ElementLocator>, shortSide: Int): Relocation {
    if (previous.name.isBlank() && previous.resourceId.isNullOrBlank()) return Relocation.Ambiguous
    val spot = shortSide * SAME_SPOT_SHIFT
    val still by lazy { stationary(before, after, spot) }
    fun same(e: ElementLocator) = e.role == previous.role && e.name == previous.name && e.resourceId == previous.resourceId
    val candidates = after.withIndex().filter { same(it.value) }
    if (candidates.isEmpty()) {
        if (previous.resourceId.isNullOrBlank() || !still) return Relocation.Gone
        val inPlace = after.withIndex().filter { (_, e) ->
            e.role == previous.role && e.resourceId == previous.resourceId && shift(e, previous) <= spot
        }
        val found = inPlace.singleOrNull() ?: return Relocation.Gone
        val renamedAlike = previous.hint || stripDigits(found.value.name) == stripDigits(previous.name)
        return if (renamedAlike) Relocation.Found(found.index) else Relocation.Gone
    }
    if (candidates.size > 1 || before.count(::same) > 1) return Relocation.Ambiguous
    val (index, found) = candidates.single()
    val moved = shift(found, previous)
    if (moved > shortSide * RELOCATE_MAX_SHIFT) return Relocation.Moved
    if (found.context != previous.context && !(still && moved <= spot && !previous.inList)) return Relocation.Moved
    return Relocation.Found(index)
}

private fun stripDigits(s: String) = s.filterNot { it.isDigit() || it.isWhitespace() }

private fun shift(a: ElementLocator, b: ElementLocator) =
    hypot((a.centerX - b.centerX).toDouble(), (a.centerY - b.centerY).toDouble())

/**
 * The page as a whole hasn't moved: at least 2 named elements appear uniquely both before and after (pages like splash screens have very few elements), and over 80% of them are still in place.
 * Scrolling a list or changing page moves or removes most elements, so it doesn't hold.
 */
internal fun stationary(before: List<ElementLocator>, after: List<ElementLocator>, spot: Double): Boolean {
    fun key(e: ElementLocator) = Triple(e.role, e.name, e.resourceId)
    val afterByKey = after.filter { it.name.isNotBlank() }.groupBy(::key)
    var shared = 0
    var inPlace = 0
    for ((k, list) in before.filter { it.name.isNotBlank() }.groupBy(::key)) {
        val a = afterByKey[k]?.singleOrNull() ?: continue
        if (list.size != 1) continue
        shared++
        if (shift(list[0], a) <= spot) inPlace++
    }
    return shared >= 2 && inPlace >= shared * 0.8
}

/** Input field read/write. [read] returns the actual text visible to the user (empty string while the hint shows), null when it can't be read (password field, node gone). */
interface TextField {
    fun read(): String?
    fun write(text: String): Boolean
    /** Retry over another channel when the read-back after the first write doesn't match; fields without another channel write again the same way by default. */
    fun retry(text: String): Boolean = write(text)
}

/** Remove all whitespace before comparing: input fields may add spaces to group phone numbers. */
private fun normText(s: String) = s.filterNot { it.isWhitespace() }

/**
 * Whether the read-back has the ambiguous form "original hint + whitespace + target text".
 * It may be the control joining the label and the body, or the user's body text may really start with the label; don't strip the prefix or judge it a match: the caller should stop retrying and report UNKNOWN.
 */
fun ambiguousFieldReadback(shown: String, placeholder: String?, typing: String?): Boolean {
    val label = placeholder?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val wanted = typing?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val value = shown.trim()
    if (!value.startsWith(label) || !value.endsWith(wanted)) return false
    val separatorLength = value.length - label.length - wanted.length
    if (separatorLength <= 0) return false
    return value.substring(label.length, label.length + separatorLength).all { it.isWhitespace() }
}

/**
 * Writes [text] and reads it back to check, retrying on mismatch, up to [attempts] times; [settle] waits for the input field to update after each write.
 * Only accepts "the text read after writing is exactly the target"; if it is already the target before writing, it is cleared first; if it can't be cleared, there's no telling whether the write went in, so UNKNOWN is returned.
 * An empty string means clear; an empty read-back is a MATCH.
 * Some input fields always report the same text to accessibility (such as the hint), so the read-back never matches: when every read-back equals the one before writing,
 * at least one write succeeded, and [reacted] says new text containing the typed text appeared on screen after input (suggestions etc.),
 * the app did receive the input, and UNKNOWN is returned rather than MISMATCH.
 * [secret] (password field) writes once, with no retry and no read-back: a password field can't be read back, and retrying would only write the same text into the field again.
 */
suspend fun typeAndVerify(
    field: TextField,
    text: String,
    attempts: Int = 2,
    settle: suspend () -> Unit = {},
    reacted: () -> Boolean = { false },
    secret: Boolean = false,
): Verification {
    if (secret) {
        return if (field.write(text)) Verification.UNKNOWN else Verification.MISMATCH
    }
    val want = normText(text)
    var baseline = field.read() ?: run {
        // If it can't be read, still write once as usual, but it can't be checked; a write that is itself rejected must not be reported as unknown
        return if (field.write(text)) Verification.UNKNOWN else Verification.MISMATCH
    }
    if (want.isNotEmpty() && normText(baseline) == want) {
        val cleared = field.write("")
        settle()
        baseline = field.read() ?: return if (cleared) Verification.UNKNOWN else Verification.MISMATCH
        if (normText(baseline) == want) {
            return if (field.write(text)) Verification.UNKNOWN else Verification.MISMATCH
        }
    }
    var stuck = true
    var wrote = false
    repeat(attempts) { attempt ->
        val accepted = if (attempt == 0) field.write(text) else field.retry(text)
        if (!accepted) return@repeat
        wrote = true
        settle()
        val actual = field.read() ?: return Verification.UNKNOWN
        if (normText(actual) == want) return Verification.MATCH
        if (actual != baseline) stuck = false
    }
    return if (wrote && stuck && reacted()) Verification.UNKNOWN else Verification.MISMATCH
}
