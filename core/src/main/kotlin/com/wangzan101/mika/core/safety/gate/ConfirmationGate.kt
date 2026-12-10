// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.safety.gate

import com.wangzan101.mika.core.action.ConfirmChoice
import com.wangzan101.mika.core.safety.gate.IrrevAction
import com.wangzan101.mika.core.screen.uistate.Hant
import com.wangzan101.mika.core.screen.uistate.ScreenSnapshot
import com.wangzan101.mika.core.screen.uistate.UiElement
import java.math.BigDecimal
import kotlin.math.abs
import com.wangzan101.mika.core.tool.Verb

/** An operation that costs money, as declared by the model; fields are trimmed of leading and trailing whitespace and truncated, and shown in the UI as they are. [app] is the package name. */
data class ConfirmationRequest(val action: IrrevAction, val target: String, val content: String, val amount: String?, val app: String)

sealed interface DeclareResult {
    /** The declared app differs from the foreground app (or the foreground can't be read); not passed to the user. */
    data object Mismatch : DeclareResult
    /** The user has already declined an operation of the same kind in the same app during this task; do not ask again. */
    data object Declined : DeclareResult
    /** Payment does not go through here; it goes through takeover. */
    data object Unsupported : DeclareResult
    data object Pending : DeclareResult
}

sealed interface Permit {
    data object Allowed : Permit
    /** No approval. */
    data object NoGrant : Permit
    /** There is an approval, but it doesn't match this step (or has expired); this approval is now void. */
    data class Mismatch(val reason: String) : Permit
}

/**
 * The user's approval of one operation that costs money (in Ask mode only payments are asked about): lets through only the one matching operation right after it.
 * The approval is bound to the declaration: same foreground app, same kind of action, the target shown on screen (in the title bar when sending), the text to send equal to the declaration when sending,
 * and the declared amount on screen in a payable context; ordinary prices, pay and ranges on a page are not payable amounts and are not checked;
 * the next irreversible operation that is hit uses it up, whether it matches or not. A write operation other than typing in between (including back and opening an app),
 * or more than [MAX_STEPS] steps, voids the approval. It approves only this once; valid only within one task, [reset] at task start and end.
 * Exception: for a confirmation that offers "allow the same kind for this task" (see [com.wangzan101.mika.core.action.Risk.taskWide]), once the user chooses that,
 * the next step of the same kind ([sameKind]) is not asked again ([allowsForTask]), likewise until the task ends.
 * The task loop and the UI answer may be on different threads, so reads and writes are locked.
 */
class ConfirmationGate {
    private class Grant(val request: ConfirmationRequest, val step: Int)

    private var pending: ConfirmationRequest? = null
    private var grant: Grant? = null
    private val declined = mutableSetOf<Pair<IrrevAction, String>>()
    /** Whether the confirmation being asked can offer "allow the same kind for this task". */
    private var pendingTaskWide = false
    /** The kinds for which the user approved "allow the same kind" during this task. */
    private val taskGrants = mutableSetOf<SameKind>()

    /** [taskWide]: whether this confirmation offers "allow the same kind for this task" (see [com.wangzan101.mika.core.action.Risk.taskWide]). */
    @Synchronized fun declare(req: ConfirmationRequest, foregroundApp: String?, taskWide: Boolean = false): DeclareResult {
        if (req.action == IrrevAction.pay) return DeclareResult.Unsupported
        if (req.action to req.app in declined) return DeclareResult.Declined
        if (foregroundApp == null || foregroundApp != req.app) return DeclareResult.Mismatch
        pending = req
        pendingTaskWide = taskWide
        return DeclareResult.Pending
    }

    /** This step (a declaration a tool says must be asked) belongs to a kind the user already approved as "allow the same kind" during this task. */
    @Synchronized fun allowsForTask(ask: ConfirmationRequest): Boolean = sameKind(ask) in taskGrants

    /** [step] is the step number the answer came at; expiry is counted from it. */
    fun decide(approved: Boolean, step: Int = 0) {
        decide(if (approved) ConfirmChoice.Once else ConfirmChoice.Deny, step)
    }

    /** Records a one-time approval according to the user's choice. */
    @Synchronized fun decide(choice: ConfirmChoice, step: Int) {
        val req = pending ?: return
        pending = null
        if (!choice.approved) {
            declined += req.action to req.app
            return
        }
        // Allow the same kind for this task: record it as this kind, without keeping a one-time approval too (otherwise this pass would not use it up, and it would linger onto another step that doesn't match)
        if (choice == ConfirmChoice.Task && pendingTaskWide) taskGrants += sameKind(req) else grant = Grant(req, step)
    }

    /**
     * [screen] is the current screen; [typing] is the text this step will type and submit with Enter (for type_text).
     * [seen] is the visible text that a point found by vision was rechecked and confirmed against: when the screen reading has no text (custom-drawn UI), the target can be checked against it,
     * and the text to send is not checked when it can't be read (text in an image can't be checked). When there is an approval it is used up whatever the result. Payment is never let through.
     */
    @Synchronized fun permits(hit: Irreversible, screen: ScreenSnapshot?, step: Int, typing: String? = null, seen: List<String> = emptyList()): Permit {
        val g = grant ?: return Permit.NoGrant
        grant = null
        val r = g.request
        val reason = when {
            hit.action == IrrevAction.pay -> "payment is never approved here"
            step - g.step > MAX_STEPS -> "the approval expired ($MAX_STEPS steps)"
            hit.action != r.action -> "approved ${r.action.name} but this step is ${hit.action.name}"
            screen?.packageName == null || screen.packageName != r.app -> "approved in ${r.app} but the screen shows ${screen?.packageName ?: "unknown"}"
            !targetShown(r, screen) && !(textless(screen) && seenShows(r, seen)) -> "the target \"${r.target}\" is not shown " + (if (r.action == IrrevAction.send) "in the title area" else "on the screen")
            r.action == IrrevAction.send && !contentMatches(r.content, screen, typing) && !(textless(screen) && seenShows(r, seen)) -> "the text to send is not exactly what was approved"
            amountBinds(hit, screen) && !amountShown(r.amount, screen, hit.matched) -> "the approved amount ${r.amount ?: "(none)"} is not on the screen"
            else -> return Permit.Allowed
        }
        return Permit.Mismatch(reason)
    }

    /**
     * A step not on the screen (a tool declared it must ask, such as a root command that changes things): the approval is for exactly this one, and it is let through only if the declaration matches word for word.
     * When there is an approval it is used up whatever the result.
     */
    @Synchronized fun permitsExactly(ask: ConfirmationRequest, step: Int): Permit {
        val g = grant ?: return Permit.NoGrant
        grant = null
        return when {
            step - g.step > MAX_STEPS -> Permit.Mismatch("the approval expired ($MAX_STEPS steps)")
            g.request != ask -> Permit.Mismatch("approved a different action than this one")
            else -> Permit.Allowed
        }
    }

    /** The screen reading has no element with text at all (custom-drawn UI, canvas). */
    private fun textless(s: ScreenSnapshot) = s.elements.none { it.name.isNotBlank() }

    /** The declared target appears in the visible text confirmed on recheck (at least two characters). */
    private fun seenShows(r: ConfirmationRequest, seen: List<String>): Boolean {
        val t = norm(r.target).take(MATCH_CHARS)
        return t.length >= 2 && seen.any { t in norm(it) }
    }

    /** A write operation was executed: typing and clearing an input field do not affect the approval; anything else (tapping elsewhere, swiping, back, opening an app) voids it. */
    /** There is an approved operation that has not been used up yet. */
    val hasGrant: Boolean @Synchronized get() = grant != null

    /** The operation the user approved that has not been used up yet; null if none. */
    val granted: ConfirmationRequest? @Synchronized get() = grant?.request

    /** [verb]: the action of the write operation just executed; typing and clearing do not void the approval (what was approved is the step that types). */
    @Synchronized fun noteWrite(verb: Verb?) {
        if (verb !in KEEPS_GRANT) grant = null
    }

    @Synchronized fun reset() {
        pending = null
        grant = null
        declined.clear()
        taskGrants.clear()
    }

    /**
     * The target must be in non-editable text on the screen (what is typed in an input field doesn't count), at least two characters;
     * when sending, only the title bar at the top of the screen counts (where the chat partner's name is); for other actions anywhere on screen will do.
     */
    private fun targetShown(r: ConfirmationRequest, s: ScreenSnapshot): Boolean {
        val t = norm(r.target).take(MATCH_CHARS)
        if (t.length < 2) return false
        return s.elements.any { e ->
            !e.editable && t in norm(e.name) && (r.action != IrrevAction.send || (e.bounds.size == 4 && e.bounds[1] <= TITLE_BAND))
        }
    }

    /**
     * What is sent is exactly the approved text: when tapping send, the text in some input field equals it; when type_text presses Enter, the text to type equals it.
     * When the declaration was truncated (ends with …) the prefix is compared.
     */
    private fun contentMatches(content: String, s: ScreenSnapshot, typing: String?): Boolean {
        val capped = content.endsWith("…")
        val c = norm(content.removeSuffix("…"))
        fun same(x: String) = norm(x).let { if (capped) it.startsWith(c) else it == c }
        if (typing != null) return same(typing)
        return s.elements.any { it.editable && !it.hint && same(it.name) }
    }

    /**
     * Whether the amount takes part in this check uses the same payable context as risk classification. Explicit orders and tool-declared amount actions always require the amount;
     * ordinary submit and delete require it only when the screen has a total or a payment sheet, to avoid treating ranges or pay on the page as payments and asking for approval again and again.
     */
    private fun amountBinds(hit: Irreversible, s: ScreenSnapshot): Boolean = when (hit.action) {
        IrrevAction.order, IrrevAction.pay, IrrevAction.other -> true
        IrrevAction.send -> false
        IrrevAction.submit, IrrevAction.delete -> IrreversibleDetector.hasPayableAmount(s)
    }

    /**
     * The declared amount is compared only with numbers on screen that carry a currency (`¥`/`￥`, `元`, `$`): "已售25件" (25 sold) and "满25减3" (3 off over 25) don't count; numbers in input fields and hints don't count;
     * amounts right next to discount, minus, deduction, shipping, coupon, red packet, saved (or with a minus sign) don't count.
     * When there is a total ("合计"/"实付"/"应付"/"总计"): every total outside scrollable areas must equal the declared amount; when they are all inside scrollable areas the one nearest the button is used;
     * when a total label is present but its amount can't be read (not even by joining the following pieces on the same row) it is not let through.
     * Without a total it must equal the largest amount outside scrollable areas. A declaration with no number is not let through.
     */
    private fun amountShown(amount: String?, s: ScreenSnapshot, button: String): Boolean {
        val declared = amount?.let { currencyFree(it) }?.let { NUMBER.find(it)?.value }?.toBigDecimalOrNull() ?: return false
        fun same(x: BigDecimal) = x.compareTo(declared) == 0
        val shown = s.elements.filter { !it.editable && !it.hint }
        val scrollables = s.elements.filter { it.scrollable }
        fun outside(e: UiElement) = scrollables.none { inside(e, it) }
        val labels = shown.filter { e -> IrreversibleDetector.totalLabel(e.name) }
        if (labels.isNotEmpty()) {
            val totals = labels.map { it to totalOf(it, shown) }
            if (totals.any { it.second == null }) return false
            val out = totals.filter { outside(it.first) }
            if (out.isNotEmpty()) return out.all { same(it.second!!) }
            val b = shown.firstOrNull { it.name.trim() == button }
            val near = totals.minByOrNull { (e, _) -> if (b == null) -top(e) else abs(centerY(e) - centerY(b)) }!!
            return same(near.second!!)
        }
        val largest = shown.filter(::outside).flatMap { amounts(it.name) }.maxOrNull() ?: return false
        return same(largest)
    }

    /** The amount after a total label: first look at the label itself, then join the pieces to its right on the same row in horizontal order and look at that. */
    private fun totalOf(label: UiElement, shown: List<UiElement>): BigDecimal? {
        fun after(text: String) = (TOTAL_LABELS.mapNotNull { w -> text.indexOf(w).takeIf { it >= 0 }?.let { text.substring(it + w.length) } } +
            listOfNotNull(KoreanIrreversible.afterTotalLabel(text)))
            .firstNotNullOfOrNull { amounts(it).firstOrNull() }
        return after(Hant.fold(label.name)) ?: after(Hant.fold(IrreversibleDetector.rowText(label, shown)))
    }

    /** 천 단위 쉼표를 뺀다. 「5만원」「1만 2천원」은 숫자만으로 바꾼다. 신청한 금액과 화면의 금액에 똑같이 쓴다. */
    private fun currencyFree(t: String) = KoreanIrreversible.plainWon(t.replace(THOUSANDS, ""))

    /** Amounts with a currency, dropping those right next to discount-type words or with a minus sign. */
    private fun amounts(name: String): List<BigDecimal> {
        val t = currencyFree(Hant.fold(name))
        return CURRENCY.findAll(t).filter { m ->
            val before = t.substring(maxOf(0, m.range.first - DISCOUNT_WINDOW), m.range.first)
            DISCOUNTS.none { it in before } && !before.trimEnd().endsWith("-")
        }.mapNotNull { m -> m.groupValues[1].ifEmpty { m.groupValues[2] }.toBigDecimalOrNull() }.toList()
    }

    private fun top(e: UiElement) = if (e.bounds.size == 4) e.bounds[1] else 0
    private fun centerY(e: UiElement) = if (e.bounds.size == 4) (e.bounds[1] + e.bounds[3]) / 2 else 0

    private fun inside(c: UiElement, p: UiElement): Boolean {
        val a = c.bounds; val b = p.bounds
        return a.size == 4 && b.size == 4 && a[0] >= b[0] && a[1] >= b[1] && a[2] <= b[2] && a[3] <= b[3]
    }


    private fun norm(s: String) = s.filterNot { it.isWhitespace() }.lowercase()

    /** "Same kind": the same action, the same app (or capability), the same target; content does not count (the file name saved or the text sent may differ each time). */
    data class SameKind(val action: IrrevAction, val app: String, val target: String)

    companion object {
        fun sameKind(r: ConfirmationRequest) = SameKind(r.action, r.app, r.target.trim())

        /** The approval is void if still unused after this many steps. */
        const val MAX_STEPS = 3
        const val MATCH_CHARS = 20
        /** The send target must be above this line (0–999): the title bar in the top ~15% of the screen. */
        const val TITLE_BAND = 150
        private val NUMBER = Regex("\\d+(\\.\\d+)?")
        private val CURRENCY = Regex("[¥￥$＄₩￦]\\s*(\\d+(?:\\.\\d+)?)|(\\d+(?:\\.\\d+)?)\\s*(?:元|원)")
        private val THOUSANDS = Regex("(?<=\\d),(?=\\d{3}(?!\\d))")
        private val TOTAL_LABELS = IrreversibleDetector.TOTAL_LABELS
        private val DISCOUNTS = listOf("优惠", "减", "抵扣", "运费", "券", "红包", "已省",
            "할인", "쿠폰", "적립", "포인트", "배송비", "배달팁", "배달비", "캐시백", "절약", "혜택")
        private const val DISCOUNT_WINDOW = 4
        private val KEEPS_GRANT = setOf(Verb.TypeText, Verb.ClearText)
    }
}
