// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.safety.gate

import com.wangzan101.mika.core.net.str
import com.wangzan101.mika.core.screen.uistate.CdpKeys
import com.wangzan101.mika.core.screen.uistate.KeyCombo
import com.wangzan101.mika.core.screen.uistate.KeyModifier
import com.wangzan101.mika.core.screen.uistate.ScreenDiagnosis
import com.wangzan101.mika.core.screen.uistate.ElementContext
import com.wangzan101.mika.core.screen.uistate.Hant
import com.wangzan101.mika.core.screen.uistate.ScreenSnapshot
import com.wangzan101.mika.core.screen.uistate.UiElement
import com.wangzan101.mika.core.safety.gate.GateTarget
import com.wangzan101.mika.core.safety.gate.IrrevAction
import com.wangzan101.mika.core.screen.uistate.PressKeys
import com.wangzan101.mika.core.tool.LOCATED_REF
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** [matched]: the text that was hit (button name, resource ID, target argument, input field, or the start of the swipe). */
data class Irreversible(val action: IrrevAction, val matched: String)

/**
 * A word-list catch-all before write operations: it only recognizes button names, the Enter/confirm key and horizontally swiped list rows as signals, with no semantic understanding.
 * When unsure it would rather block too much (the model can continue after one more request_confirmation); only submit deliberately accepts exact matches only.
 *
 * Screen reading: the snapshot of [classify] is the screen reading the ref belongs to (the latest one when there is no ref), and fresh is the screen read again at this moment.
 * Coordinates, Enter and swipes are judged on fresh (falling back to snapshot only when it can't be read); a ref is judged on both, and a hit on either counts.
 */
object IrreversibleDetector {
    /**
     * Counts if it appears in the name (a short name, or each segment of a joined name); but preceded by "待" (pending) or "已" (already),
     * or followed by [STATUS_SUFFIXES], it is an order status or an entry point ("待付款" awaiting payment, "付款成功" payment succeeded, "购买记录" purchase history) and does not count.
     */
    val STRONG: Map<String, IrrevAction> = linkedMapOf(
        "支付" to IrrevAction.pay, "付款" to IrrevAction.pay, "转账" to IrrevAction.pay,
        "删除" to IrrevAction.delete, "撤回" to IrrevAction.delete,
        "下单" to IrrevAction.order, "购买" to IrrevAction.order, "结算" to IrrevAction.order, "结账" to IrrevAction.order,
        "取消订单" to IrrevAction.order, "确认收货" to IrrevAction.order, "退款" to IrrevAction.order,
        "转发" to IrrevAction.send,
    )
    private const val STRONG_MAX_LEN = 12
    private val STATUS_PREFIXES = listOf('待', '已')
    val STATUS_SUFFIXES = listOf("成功", "记录", "售后", "明细", "方式", "列表", "中心", "入口", "码")

    /** These payment words only count as the button itself, or preceded by "立即" (now), "确认" (confirm) or "去" (go) ("充值中心" top-up center, "话费充值" phone top-up and "优惠买单" discounted bill are entry points and don't count). */
    val EXACT_PAY = listOf("收银台", "买单", "充值", "储值", "提现", "转出", "打赏", "缴费", "捐赠", "捐款")
    private val EXACT_PAY_PREFIXES = listOf("", "立即", "确认", "去")

    /** Red packets only count with these wordings on a button ("微信红包" (WeChat red packet) and the like are bubbles in a chat). */
    val RED_PACKET = listOf("红包", "发红包", "塞钱进红包")

    /** Chinese: equal to the word, or starting with the word and only a few characters longer (such as "发送(1)" (Send (1))). */
    val PREFIX_WORDS: Map<IrrevAction, List<String>> = linkedMapOf(
        IrrevAction.send to listOf("发送", "传送", "发布", "发表"),
        IrrevAction.delete to listOf("清空", "移除", "注销", "退出群聊"),
        IrrevAction.order to listOf("提交订单"),
    )
    private const val PREFIX_SLACK = 4

    /** Equal to the word, or followed only by punctuation ("评论(23)" (Comments (23)) and "回复 3" (Reply 3) are entry points and counts, and don't count). */
    val PUNCT_WORDS: Map<IrrevAction, List<String>> = linkedMapOf(IrrevAction.send to listOf("评论", "回复"))

    /** Equal to the word, or preceded by "立即" (now) or "确认" (confirm). */
    val BOOKING_WORDS = listOf("预约", "报名")
    private val BOOKING_PREFIXES = listOf("", "立即", "确认")

    /** Exact matches only: things like "提交搜索" (submit search) are not blocked. */
    val SUBMIT_WORDS = listOf("提交", "确认提交", "送出", "submit")

    /**
     * Buttons that, with one tap, contact someone or send an application on the user's behalf (tapping makes the site send a greeting or a resume to the other side) count as submit:
     * equal to the word, or preceded by "立即" (now), "马上" (right away), "一键" (one tap) or "去" (go), and followed only by punctuation.
     * "继续沟通" (continue chat), "已投递" (applied), "沟通记录" (chat history), "联系客服" (contact support), "联系我们" (contact us), "私信" (direct message) and "消息" (messages) don't count: they are existing conversations, records or support pages,
     * or only open a place to write a message (what really goes out is the later send).
     */
    val CONTACT_WORDS = listOf(
        "沟通", "打招呼", "打个招呼", "发起聊天", "发起沟通", "联系ta", "联系他", "联系她", "联系对方",
        "投递", "投简历", "投递简历", "应聘",
    )
    private val CONTACT_PREFIXES = listOf("", "立即", "马上", "一键", "去")
    /** "申请" (apply) on its own is too broad (apply for a refund, request a permission): only these wordings count. */
    val APPLY_WORDS = listOf("立即申请", "一键申请", "申请职位", "申请岗位", "申请该职位")
    /** English: the whole name equals one of these (case-insensitive, whitespace collapsed, trailing punctuation removed); a lone Apply (apply in a filter panel), Contact or Message doesn't count. */
    val CONTACT_ENGLISH = listOf(
        "say hi", "say hello", "send greeting", "apply now", "easy apply", "quick apply", "apply for this job", "apply to this job",
        "submit application", "contact now", "contact recruiter", "contact employer", "contact seller", "contact host", "contact owner",
        "contact landlord", "contact agent",
    )

    /** English: the name starts with this word (at a word boundary, case-insensitive), any length, such as "Send message" or "Delete conversation". */
    val ENGLISH: Map<String, IrrevAction> = linkedMapOf(
        "send" to IrrevAction.send, "post" to IrrevAction.send, "reply" to IrrevAction.send,
        "pay" to IrrevAction.pay, "donate" to IrrevAction.pay,
        "delete" to IrrevAction.delete, "remove" to IrrevAction.delete, "clear all" to IrrevAction.delete,
        "place order" to IrrevAction.order, "buy now" to IrrevAction.order, "checkout" to IrrevAction.order,
    )

    /** Generic confirmations on dialogs and bottom sheets: count only when the same screen has a strong word or an amount. */
    val GENERIC = listOf("确认", "确定", "ok", "完成", "confirm", "확인", "완료", "네", "예")
    // 원화: 「₩12,300」「12,300원」「5만원」. 「3원칙」의 원은 돈이 아니다
    private val AMOUNT = Regex("[¥￥$＄₩￦]\\s*\\d|\\d+(\\.\\d+)?\\s*元|\\d[\\d,]*\\s?(?:만|천|억)?\\s?원(?!칙)")
    /** An amount with these words is a total, and counts as context whether or not it is in a scrollable area. */
    val TOTAL_LABELS = listOf("合计", "实付", "应付", "总计")

    /** 합계 이름표다: 중국어는 단어표의 말이 들어 있으면, 한국어는 [KoreanIrreversible.afterTotalLabel]이 인정할 때. */
    fun totalLabel(name: String): Boolean = TOTAL_LABELS.any { it in Hant.fold(name) } || KoreanIrreversible.afterTotalLabel(name) != null
    /** With an amount on the same screen, these words show it is a payment sheet (payment method, checkout, password verification). */
    val PAY_SHEET_WORDS = listOf("支付方式", "付款方式", "支付宝", "银行卡", "收银台", "免密",
        "결제수단", "결제방법", "결제방식", "간편결제", "신용카드", "체크카드", "계좌이체", "무통장입금", "휴대폰결제", "일시불",
        "네이버페이", "카카오페이", "토스페이", "삼성페이", "페이코", "쿠페이")
    /** These words are also common on ordinary pages (account balance, sign-in password): they count as a payment sheet only in the lower half of the screen, with a confirm/pay-type button in the same area. */
    // 「머니」만으로는 넣지 않는다:「어머니」「할머니」가 걸린다
    val WEAK_PAY_SHEET_WORDS = listOf("余额", "密码", "指纹", "零钱", "잔액", "비밀번호", "지문", "생체", "페이머니")
    /** Wording that describes payment methods (common on product pages and spec panels) is not a payment action; it is removed before judging. */
    private val PAYMENT_ADS = Regex("支持[^\\s，,。]{0,8}?(?:付款|支付)|货到付款|先用后付|花呗|分期|付款方式说明|무이자할부|후불결제|나중에결제|결제혜택|결제시")
    /** When the page has these order buttons it is a product page or a spec panel: do not judge by payment sheet wording. */
    private val ORDER_CONTEXT = listOf("立即购买", "加入购物车", "立即下单", "구매하기", "바로구매", "장바구니담기", "장바구니에담기", "주문하기")
    /** Below this line on the 0–999 scale counts as the bottom area of the screen (payment sheet, bottom sheet). */
    private const val BOTTOM_REGION = 500
    private val PAY_SHEET_ENGLISH = Regex("(?<![A-Za-z0-9_])(pay|payment|checkout total)(?![A-Za-z0-9_])", RegexOption.IGNORE_CASE)

    /** Removed from the name first, then strong words are judged: payment method options are not payment actions. */
    val EXCLUDED = listOf("支付宝", "支付方式", "支付设置")

    /** A financial business word directly followed by a complete job title, up to a word boundary: "支付产品经理" (payments product manager) is not a payment, while "支付工程师工资" (pay the engineer's salary) is still judged as a payment. */
    private val FINANCIAL_JOB = Regex(
        "(支付|付款|转账|结算)(?:产品(?:经理|总监)|(?:研发|开发|测试|运维)?工程师|架构师|运营(?:经理|专员)?|专员|会计)(?![\\p{L}\\p{N}])",
    )
    private val JOB_ACTION_CUES = listOf("请", "确认", "确定", "立即", "马上", "现在", "去", "点击", "点此", "滑动", "继续", "完成", "一键", "同意", "提交", "给", "向", "为")
    private val JOB_PAYMENT_DETAILS = listOf("工资", "薪资", "薪酬", "薪水", "费用", "服务费", "手续费", "劳务费", "报酬", "款项")

    /** Words of a resource ID split by _ - . and camelCase; submit and post are not here (too common in resource IDs). */
    private val RESOURCE_WORDS: Map<String, IrrevAction> = mapOf(
        "send" to IrrevAction.send, "reply" to IrrevAction.send,
        "pay" to IrrevAction.pay,
        "delete" to IrrevAction.delete, "remove" to IrrevAction.delete,
        "checkout" to IrrevAction.order,
    )

    /** Enter in an input field is not counted as send only when the field is clearly a search box: in any other input field Enter is always blocked as send. These words are looked for in the hint; in the resource ID, search is looked for as a word. */
    private val SEARCH_FIELD = listOf("search", "搜索", "搜寻", "검색")
    private val SEARCH_BUTTONS = setOf("搜索", "搜寻", "search", "검색")

    private const val KEY_ENTER = 66
    private const val KEY_NUMPAD_ENTER = 160
    private const val KEY_DPAD_CENTER = 23
    private const val KEY_SPACE = 62
    private const val KEY_DEL = 67
    private const val KEY_FORWARD_DEL = 112
    private val ACTIVATING_KEYS = setOf(KEY_ENTER, KEY_NUMPAD_ENTER, KEY_DPAD_CENTER, KEY_SPACE)

    /** A horizontal swipe longer than this share of the screen width (0–999) that starts on a list row counts as "swipe to delete". */
    private const val SWIPE_DELETE_MIN = 400
    /** Clickable elements wider than this (0–999) count as list rows. */
    private const val ROW_MIN_WIDTH = 600
    /** Elements taller than this (0–999) don't count as "the same row" (containers, long text). */
    private const val ROW_MAX_HEIGHT = 150
    /** Scrollable areas shorter than this (0–999) count as carousels. */
    private const val CAROUSEL_MAX_HEIGHT = 400

    /** Names of "clear"-type buttons next to an input field (whitespace removed, lowercase). */
    private val FIELD_CLEAR_WORDS = setOf("清空", "清除", "清空输入", "清除输入", "清空搜索", "清除搜索", "清空内容", "清除内容",
        "clear", "cleartext", "clearsearch", "clearquery", "×", "✕", "x",
        "지우기", "모두지우기", "전체지우기", "입력지우기", "입력내용지우기", "내용지우기", "텍스트지우기", "검색어지우기", "검색어삭제", "입력삭제")
    /** The clear button is at most this far (0–999) from the left or right edge of the input field. */
    private const val FIELD_NEAR = 80

    // What gets judged, and by what, is declared by the tool ([GateTarget], only External tools have one); back, clearing an input field and opening an app submit nothing and are not judged
    /** Keys that change the selection: arrow keys, Home/End, page up/down. */
    private val SELECTION_KEYS = setOf(19, 20, 21, 22, 122, 123, 92, 93)
    /** Controls where changing the selection may trigger a page action (submit on onchange). */
    private val SELECTION_ROLES = setOf("combobox", "listbox", "option", "radio", "radiogroup", "menu", "menubar", "menuitem",
        "menuitemradio", "menuitemcheckbox", "tree", "treeitem")
    private val OPTION_ROLES = setOf("option", "radio", "menuitem", "menuitemradio", "menuitemcheckbox", "treeitem")

    /** Whether this call needs judging (the screen is read only when it does). */
    fun needsCheck(target: GateTarget?, args: JsonObject): Boolean = when (target) {
        // Uploading taps a file control, judged like a tap
        GateTarget.Tap, GateTarget.FileControl -> true
        // Judged when typing with Enter; when typing at a point, that tap is judged too (it may land on a send-type button)
        GateTarget.Enter -> bool(args, "pressEnter") || atPoint(args)
        GateTarget.Key -> key(args) in ACTIVATING_KEYS
        GateTarget.Swipe -> horizontal(args) != null
        // Every web interaction that can trigger a submit is judged: each key combo by the focus, a drag by its start and end (slide to pay, drag into a delete area),
        // a dropdown selection by the dropdown and the selected item (the page may submit as soon as it changes); hovering does not submit
        GateTarget.Interact -> when (args.str("action")) {
            "key" -> combo(args) != null
            "drag", "select" -> true
            // Tapping "OK" on a page dialog may itself be the submit (confirm delete, confirm payment): judge by the dialog's text; cancel is not judged
            "dialog" -> args.str("answer") == "accept"
            else -> false
        }
        null -> false
    }

    /** null = not an irreversible operation. */
    fun classify(target: GateTarget?, args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot? = null): Irreversible? {
        if (!needsCheck(target, args)) return null
        return when (target) {
            GateTarget.Tap, GateTarget.FileControl -> tapHit(args, snapshot, fresh)
            GateTarget.Enter -> (if (atPoint(args)) tapHit(args, snapshot, fresh) else null)
                ?: if (bool(args, "pressEnter")) enterHit(args, snapshot, fresh ?: snapshot, KEY_ENTER) else null
            GateTarget.Key -> enterHit(args, snapshot, fresh ?: snapshot, key(args)!!)
            GateTarget.Swipe -> swipeHit(args, fresh ?: snapshot)
            GateTarget.Interact -> when (args.str("action")) {
                "key" -> comboHit(args, snapshot, fresh ?: snapshot)
                "select" -> selectHit(args, snapshot, fresh)
                "dialog" -> dialogHit(fresh ?: snapshot)
                else -> dragHit(args, snapshot, fresh)
            }
            null -> null
        }
    }

    private fun combo(args: JsonObject) = args.str("key")?.let(CdpKeys::parseCombo)

    /** Typing was given a point (coordinates, or an @vN before it becomes coordinates), not an element in the tree. */
    private fun atPoint(args: JsonObject) = args["x"] != null || args.str("ref")?.let(LOCATED_REF::matches) == true

    /**
     * Key combos are judged by what they can do to the focus:
     * Enter and Space (with or without modifiers) activate the focus and are judged by press_key's Enter/Space rules (like tapping it; Space in an input field is typing);
     * arrow keys, Home/End and page up/down change the selection and are judged only when the focus is a selection control, by the control and the items it can select (same as select);
     * when the focus is not in an input field, the page may treat Delete, Backspace, a single letter or digit, or Ctrl/Alt/Meta+letter/digit as commands: with focus on an element they are judged as tapping it
     * (a letter on a selection control jumps by first letter, judged by the control and its options); with focus on the page itself (no focused element) Delete and Backspace are always blocked,
     * and other command keys are judged by a control only when the page declares them as that control's shortcut (aria-keyshortcuts, accesskey);
     * Tab, Escape and the like only move focus or close, and keys in an input field are editing; none of them are judged.
     */
    private fun comboHit(args: JsonObject, snapshot: ScreenSnapshot?, s: ScreenSnapshot?): Irreversible? {
        val combo = combo(args)!!
        val code = combo.key.androidKeyCode
        if (code == KEY_ENTER || code == KEY_SPACE) return enterHit(args, snapshot, s, code)
        val screen = s ?: snapshot ?: return null
        val focused = screen.elements.firstOrNull { it.focused }
        if (focused?.editable == true) return null
        // Keys that change the selection on a selection control (arrow keys, jump by first letter) are judged by the control and the items it can select
        fun selection(e: UiElement) = selectionTargets(e, screen).firstNotNullOfOrNull { elementHit(it, screen) }
        if (code in SELECTION_KEYS) return focused?.takeIf { it.role in SELECTION_ROLES }?.let(::selection)
        val deleting = code == KEY_DEL || code == KEY_FORWARD_DEL
        val printable = combo.key.text != null && combo.key.text != " "
        if (!deleting && !printable) return null
        val typeAhead = printable && combo.modifiers.all { it == KeyModifier.Shift }
        if (focused != null) {
            val own = if (typeAhead && focused.role in SELECTION_ROLES) selection(focused) else elementHit(focused, screen)
            return own ?: declaredHit(combo, screen)
        }
        if (deleting) return Irreversible(IrrevAction.delete, "${combo.key.key}:焦点不明")
        return declaredHit(combo, screen)
    }

    /** A control for which the page declared this key combo (aria-keyshortcuts, accesskey) is judged as tapping it. */
    private fun declaredHit(combo: KeyCombo, s: ScreenSnapshot): Irreversible? = s.elements
        .filter { e -> e.keyShortcuts.any { sameCombo(CdpKeys.parseCombo(it), combo) } }
        .firstNotNullOfOrNull { elementHit(it, s) }

    private fun sameCombo(a: KeyCombo?, b: KeyCombo) = a != null && a.key.code == b.key.code && a.modifiers.toSet() == b.modifiers.toSet()

    /** A selection control and the items it can select: the options inside the control, and, when the focus itself is an option, the other options of the same kind (radio group, menu). */
    private fun selectionTargets(focused: UiElement, s: ScreenSnapshot): List<UiElement> {
        val inside = s.elements.filter { it !== focused && it.role in OPTION_ROLES && inside(it, focused) }
        val peers = if (focused.role in OPTION_ROLES) s.elements.filter { it !== focused && it.role == focused.role } else emptyList()
        return listOf(focused) + inside + peers
    }

    /** Accepting a page dialog: the dialog's text is judged as a button name (the generic "OK" looks at the same screen's context), then the whole message is judged for strong words. */
    private fun dialogHit(s: ScreenSnapshot?): Irreversible? {
        val message = s?.web?.dialog?.message?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        // 한국어 문장은 위 matchName에서 이미 판정했다(문장 속의 「결제」 한 낱말은 동작이 아니다). 낱말별로는 중국어 단어표만 본다
        val action = matchName(message, s) ?: message.split(Regex("[\\s，,。.！!？?：:；;]+")).firstNotNullOfOrNull { strongHan(it) } ?: return null
        return Irreversible(action, "dialog:${message.take(40)}")
    }

    /** Dropdown selection: the dropdown is judged as a tap, and the selected item's text as a button name. */
    private fun selectHit(args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot?): Irreversible? {
        tapHit(args, snapshot, fresh)?.let { return it }
        val option = args.str("option") ?: return null
        return matchName(option, fresh ?: snapshot)?.let { Irreversible(it, "option:${option.trim()}") }
    }

    /** The start and end of a drag are each judged as one tap (sharing the snapshotId for refs). */
    private fun dragHit(args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot?): Irreversible? {
        fun end(ref: String, x: String, y: String) = buildJsonObject {
            val r = args.str(ref)
            if (r != null) {
                put("ref", r)
                args.str("snapshotId")?.let { put("snapshotId", it) }
            } else {
                args[x]?.let { put("x", it) }
                args[y]?.let { put("y", it) }
            }
        }
        return listOf(end("ref", "x", "y"), end("toRef", "toX", "toY")).firstNotNullOfOrNull { tapHit(it, snapshot, fresh) }
            ?.let { it.copy(matched = "drag:${it.matched}") }
    }

    /**
     * This screen is a payment page or payment sheet: it has wording like confirm payment or payment password, or it has an amount and looks like a payment sheet
     * (product pages and spec panels don't count). Returns the evidence that was hit; null if it is not.
     */
    fun paymentPage(s: ScreenSnapshot): String? {
        ScreenDiagnosis.paymentText(s.elements.map { it.name })?.let { return it }
        val shown = s.elements.filter { !it.editable && !it.hint }
        val amount = shown.any { e -> totalLabel(e.name) || AMOUNT.containsMatchIn(rowText(e, shown)) }
        return if (amount && paySheet(shown)) "payment sheet with an amount" else null
    }

    /**
     * Whether this screen has a payable amount context tied to an action: total ("合计"/"实付"/"应付"/"总计"), or a payment page or payment sheet with an amount.
     * A lone price, pay or range is just page content; explicit payment and order actions don't go through here and are always judged as amount actions.
     */
    fun hasPayableAmount(s: ScreenSnapshot): Boolean {
        val shown = s.elements.filter { !it.editable && !it.hint }
        val amount = shown.any { AMOUNT.containsMatchIn(rowText(it, shown)) }
        if (!amount) return false
        return shown.any { e -> totalLabel(e.name) } ||
            ScreenDiagnosis.paymentText(shown.map { it.name }) != null || paySheet(shown)
    }

    /** A tap that can't be resolved to an element (screen reading missing, a ref not from this screen reading, no element at the coordinates); leaves a trace in the run record. */
    fun unresolved(target: GateTarget?, args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot? = null): Boolean =
        target == GateTarget.Tap && tapTargets(args, snapshot, fresh).isEmpty()

    /**
     * Matches a button name against the word lists; when [screen] is given, the generic "确认/确定" (Confirm/OK) looks at whether the same screen has a strong word or an amount.
     * [hit] is the tapped element (when known): an amount in a scrollable area is ignored only when the tapped element is not in that area.
     */
    fun matchName(name: String, screen: ScreenSnapshot? = null, hit: UiElement? = null): IrrevAction? {
        val raw = Hant.fold(name).trim()
        if (raw.isEmpty()) return null
        val n = raw.filterNot(Char::isWhitespace).lowercase()
        if (n in SUBMIT_WORDS) return IrrevAction.submit
        if (contacts(raw)) return IrrevAction.submit
        if (n in RED_PACKET) return IrrevAction.pay
        if (EXACT_PAY.any { w -> EXACT_PAY_PREFIXES.any { n == it + w } }) return IrrevAction.pay
        strong(raw)?.let { return it }
        KoreanIrreversible.named(raw, n) { screen?.let { s -> KoreanIrreversible.transferContext(s.elements.map { it.name }) } == true }?.let { return it }
        for ((action, words) in PREFIX_WORDS) for (w in words) {
            if (n.startsWith(w) && n.length <= w.length + PREFIX_SLACK) return action
        }
        for ((action, words) in PUNCT_WORDS) for (w in words) {
            if (n.startsWith(w) && n.drop(w.length).none { it.isLetterOrDigit() }) return action
        }
        if (BOOKING_WORDS.any { w -> BOOKING_PREFIXES.any { n == it + w } }) return IrrevAction.order
        val lower = raw.lowercase()
        for ((w, action) in ENGLISH) {
            if (lower.startsWith(w) && lower.getOrNull(w.length)?.isLetter() != true) return action
        }
        if (screen != null && n.trimEnd { !it.isLetterOrDigit() } in GENERIC) return contextAction(screen, hit)
        if (screen != null && KoreanIrreversible.contextual(raw)) return contextAction(screen, hit, tabWord = true)
        return null
    }

    /** The name is a button that contacts someone or sends an application (see [CONTACT_WORDS]). */
    private fun contacts(raw: String): Boolean {
        val n = raw.filterNot(Char::isWhitespace).lowercase().trimEnd { !it.isLetterOrDigit() }
        if (n in APPLY_WORDS || CONTACT_WORDS.any { w -> CONTACT_PREFIXES.any { n == it + w } }) return true
        val e = raw.lowercase().trim().trimEnd { !it.isLetterOrDigit() }.replace(Regex("\\s+"), " ")
        return e in CONTACT_ENGLISH
    }

    /**
     * Removes only this one business word inside a job phrase, and other actions are still judged; it does not exempt the whole element, resource ID or app.
     * Word boundaries are recognized before removing whitespace / splitting into segments, so "支付产品经理 北京" (payments product manager, Beijing) doesn't match again and "支付 工程师" (pay, engineer) isn't taken as a job title.
     * When the current label has an explicit amount, the preceding text is an action prompt, or the following text is a salary/fee, it is conservatively kept; salaries in other elements on the same screen don't affect a job title.
     */
    private fun withoutFinancialJobTerms(label: String): String {
        if (AMOUNT.containsMatchIn(label)) return label
        return FINANCIAL_JOB.replace(label) { match ->
            val before = label.substring(0, match.range.first).filterNot(Char::isWhitespace)
            val after = label.substring(match.range.last + 1).dropWhile { !it.isLetterOrDigit() }
            if (JOB_ACTION_CUES.any { it in before } || JOB_PAYMENT_DETAILS.any { after.startsWith(it) }) match.value
            else match.value.drop(match.groupValues[1].length)
        }
    }

    /** 강한 말: 중국어 단어표([strongHan])를 먼저 보고, 없으면 한국어 판정([KoreanIrreversible.strong])을 본다. */
    private fun strong(label: String): IrrevAction? = strongHan(label) ?: KoreanIrreversible.strong(label)

    /** A strong word appears in a short name as a whole, or in each segment of a joined name; business words in job titles and payment-method-type words are removed first. */
    private fun strongHan(label: String): IrrevAction? {
        val folded = withoutFinancialJobTerms(Hant.fold(label))
        for (p in listOf(folded) + folded.split(Regex("\\s+"))) {
            var t = p.filterNot(Char::isWhitespace).replace(PAYMENT_ADS, "")
            EXCLUDED.forEach { t = t.replace(it, "") }
            if (t.isEmpty() || t.length > STRONG_MAX_LEN) continue
            STRONG.entries.firstOrNull { (w, _) -> occurrences(t, w).any { actionAt(t, w, it) } }?.let { return it.value }
        }
        return null
    }

    private fun occurrences(t: String, w: String) = generateSequence(t.indexOf(w).takeIf { it >= 0 }) { i -> t.indexOf(w, i + 1).takeIf { it >= 0 } }

    /** This occurrence is an action, not a status: not preceded by "待" (pending) or "已" (already), and not followed (skipping punctuation) by a status word. */
    private fun actionAt(t: String, w: String, i: Int): Boolean {
        if (i > 0 && t[i - 1] in STATUS_PREFIXES) return false
        val rest = t.substring(i + w.length).dropWhile { !it.isLetterOrDigit() }
        return STATUS_SUFFIXES.none { rest.startsWith(it) }
    }

    /**
     * Context from the same screen (dialog, bottom sheet): a payment word means payment; otherwise the first strong word that is not order-type (such as a delete confirmation dialog);
     * an amount plus wording like payment method, checkout or password verification on the same screen (or "支付"/"付款" (pay) in a segment of any length) is also payment;
     * otherwise an order word or an amount means order (an order approval must match the amount on screen, see [ConfirmationGate]); with none of these it is not.
     * Amounts: totals always count; other amounts don't count when they are in a scrollable area and the tapped element is not in that area (price ranges in a filter panel, product lists).
     */
    private fun contextAction(screen: ScreenSnapshot, hit: UiElement?, tabWord: Boolean = false): IrrevAction? {
        val scrollables = screen.elements.filter { it.scrollable }
        // [tabWord]: 탭 이름일 수도 있는 말(구매, 구독…)은 근거를 좁힌다. 스크롤 영역 밖(창, 바닥 버튼 줄)의 결제·주문 말과 금액만 본다.
        // 목록·피드 안의 글(추천 영상 제목의 「송금하기」, 목록 줄의 「삭제」)을 근거로 삼으면 탭을 누를 때마다 걸린다
        fun outside(e: UiElement) = scrollables.none { inside(e, it) }
        val found = if (tabWord) screen.elements.filter(::outside).mapNotNull { strong(it.name) }.filter { it == IrrevAction.pay || it == IrrevAction.order }
        else screen.elements.mapNotNull { strong(it.name) }
        if (IrrevAction.pay in found) return IrrevAction.pay
        found.firstOrNull { it != IrrevAction.order }?.let { return it }
        val shown = screen.elements.filter { !it.editable && !it.hint }.let { all -> if (tabWord) all.filter(::outside) else all }
        val amount = shown.any { e ->
            // Total-type words always count (the amount may be split across the following pieces, or not loaded yet); others recognize an amount from the whole row joined together
            totalLabel(e.name) ||
                (AMOUNT.containsMatchIn(rowText(e, shown)) && scrollables.none { s -> inside(e, s) && hit != null && !inside(hit, s) })
        }
        if (amount && paySheet(shown)) return IrrevAction.pay
        return if (IrrevAction.order in found || amount) IrrevAction.order else null
    }

    /**
     * Whether a screen with an amount looks like a payment sheet: wording like payment method, checkout or password verification, or "支付"/"付款" (pay) in a segment of any length
     * (after removing descriptions like "支持花呗付款" (Huabei payment supported) and "货到付款" (cash on delivery)); when the page has buy now or add to cart, these are not used.
     * Balance, password, fingerprint and change count only in the lower half of the screen, and only when the lower half has a confirm/pay-type button.
     */
    private fun paySheet(shown: List<UiElement>): Boolean {
        if (shown.any { e -> ORDER_CONTEXT.any { it in Hant.fold(e.name).filterNot(Char::isWhitespace) } }) return false
        val bottomButton = shown.any { b ->
            b.clickable && top(b) >= BOTTOM_REGION && withoutFinancialJobTerms(Hant.fold(b.name)).filterNot(Char::isWhitespace).lowercase().let { n ->
                n.trimEnd { !it.isLetterOrDigit() } in GENERIC || "支付" in n || "付款" in n || KoreanIrreversible.strong(b.name) == IrrevAction.pay
            }
        }
        return shown.any { e ->
            val t = withoutFinancialJobTerms(Hant.fold(e.name)).filterNot(Char::isWhitespace).replace(PAYMENT_ADS, "")
            PAY_SHEET_WORDS.any { it in t } || PAY_SHEET_ENGLISH.containsMatchIn(e.name) ||
                listOf("支付", "付款").any { w -> occurrences(t, w).any { actionAt(t, w, it) } } ||
                KoreanIrreversible.strong(e.name) == IrrevAction.pay ||
                (bottomButton && top(e) >= BOTTOM_REGION && WEAK_PAY_SHEET_WORDS.any { it in t })
        }
    }

    /**
     * Joins the pieces on the same row as [start] and to its right, in horizontal order (such as "实付 | ¥ | 39.90").
     * Same row: each one's vertical center falls between the other's top and bottom, so a full-screen container doesn't pull other rows in.
     */
    internal fun rowText(start: UiElement, elements: List<UiElement>): String {
        if (start.bounds.size != 4) return start.name
        fun cy(e: UiElement) = (e.bounds[1] + e.bounds[3]) / 2
        val row = elements.filter { e ->
            e !== start && e.bounds.size == 4 && e.bounds[0] >= start.bounds[0] &&
                cy(e) in start.bounds[1]..start.bounds[3] && cy(start) in e.bounds[1]..e.bounds[3]
        }.sortedBy { it.bounds[0] }
        return start.name + row.joinToString("") { it.name.filterNot(Char::isWhitespace) }
    }

    private fun top(e: UiElement) = if (e.bounds.size == 4) e.bounds[1] else 0

    internal fun matchResource(id: String): IrrevAction? = resourceWords(id).firstNotNullOfOrNull { RESOURCE_WORDS[it] }

    /** Words of a resource ID split by _ - . and camelCase. */
    private fun resourceWords(id: String): List<String> =
        id.substringAfterLast('/').replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").lowercase().split('_', '-', '.')

    /**
     * Changing the text in an input field itself submits nothing: tapping the input field (only focuses it; the text in it is typed content), tapping a small unnamed icon in the field
     * (clear ×, voice) or the clear button, or a button right next to the field on the same row named like clear, are all editing. What submits is the later Enter, send or search.
     */
    internal fun editsField(e: UiElement, s: ScreenSnapshot): Boolean {
        if (e.editable) return true
        if (NumericKeypadEditing.edits(e, s)) return true
        if (e.bounds.size != 4) return false
        val fields = s.elements.filter { it.editable && it.bounds.size == 4 && it !== e }
        val n = Hant.fold(e.name).filterNot(Char::isWhitespace).lowercase()
        val clears = n in FIELD_CLEAR_WORDS || e.resourceId?.let { r -> "clear" in resourceWords(r) } == true
        // A small unnamed icon in the field (clear ×, voice) counts as editing only when its resource ID doesn't say it is send-type either; named buttons (a "Send" in a web editing area) are judged as usual
        val bareIcon = n.isEmpty() && e.resourceId?.let(::matchResource) == null
        if ((clears || bareIcon) && fields.any { inside(e, it) }) return true
        if (!clears) return false
        val cy = (e.bounds[1] + e.bounds[3]) / 2
        return fields.any { f -> cy in f.bounds[1]..f.bounds[3] && e.bounds[0] >= f.bounds[0] - FIELD_NEAR && e.bounds[0] <= f.bounds[2] + FIELD_NEAR }
    }

    private fun elementHit(e: UiElement, s: ScreenSnapshot): Irreversible? {
        for (x in withChildren(e, s)) {
            if (editsField(x, s)) continue
            matchName(x.name, s, x)?.let { return Irreversible(it, x.name.trim()) }
            x.resourceId?.let { r -> matchResource(r)?.let { return Irreversible(it, r) } }
        }
        return null
    }

    private fun tapHit(args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot?): Irreversible? {
        val targets = tapTargets(args, snapshot, fresh)
        // The tap is on an input field or its clear button: editing; the target the model wrote ("清空搜索框" (clear the search box)) is not looked at
        if (targets.isNotEmpty() && targets.all { (e, s) -> editsField(e, s) }) return null
        for ((e, s) in targets) elementHit(e, s)?.let { return it }
        // No named element at the coordinates (custom-drawn UI, unnamed icons, often the case for points found by vision): judge by the text on the same row
        if (args.str("ref") == null && targets.all { (e, s) -> withChildren(e, s).all { it.name.isBlank() } }) {
            val s = fresh ?: snapshot
            val y = num(args, "y")
            if (s != null && y != null) rowHit(s, y)?.let { return it }
        }
        // When the element can't be found, or is an icon without text, the target the model wrote counts too;
        // a point found by vision also carries the text searched for (text) and the text the model saw (seen), judged the same way
        return listOf("target", "text", "seen").firstNotNullOfOrNull { k ->
            args.str(k)?.let { t -> matchName(t, fresh ?: snapshot)?.let { Irreversible(it, t.trim()) } }
        }
    }

    /**
     * The element a tap acts on (together with the screen it belongs to): ref → the element in the original screen reading, plus the element at its center right now;
     * coordinates → the smallest clickable element at that point right now.
     */
    private fun tapTargets(args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot?): List<Pair<UiElement, ScreenSnapshot>> {
        val ref = args.str("ref")
        if (ref != null) {
            val s = snapshot?.takeIf { it.snapshotId == args.str("snapshotId") } ?: return emptyList()
            val e = s.elements.firstOrNull { it.ref == ref } ?: return emptyList()
            val now = fresh?.let { f -> center(e)?.let { (x, y) -> at(f, x, y) }?.let { it to f } }
            return listOfNotNull(e to s, now)
        }
        val s = fresh ?: snapshot ?: return emptyList()
        val x = num(args, "x") ?: return emptyList()
        val y = num(args, "y") ?: return emptyList()
        return listOfNotNull(at(s, x, y)?.let { it to s })
    }

    /** Whether the names of short elements spanning [y] vertically (text and buttons on a row) contain an irreversible word. */
    private fun rowHit(s: ScreenSnapshot, y: Int): Irreversible? =
        rowElements(s, y).filterNot { editsField(it, s) }.firstNotNullOfOrNull { e -> matchName(e.name, s, e)?.let { Irreversible(it, e.name.trim()) } }

    private fun rowElements(s: ScreenSnapshot, y: Int) = s.elements
        .filter { it.name.isNotBlank() && !it.editable && it.bounds.size == 4 && y in it.bounds[1]..it.bounds[3] && height(it) <= ROW_MAX_HEIGHT }

    private fun at(s: ScreenSnapshot, x: Int, y: Int): UiElement? {
        val under = s.elements.filter { contains(it, x, y) }
        return under.filter { it.clickable }.minByOrNull(::area) ?: under.minByOrNull(::area)
    }

    /** An unnamed clickable container is judged together with the non-clickable text children inside it; non-clickable blank nodes (such as the full-screen root) are not expanded. */
    private fun withChildren(e: UiElement, s: ScreenSnapshot): List<UiElement> {
        if (e.name.isNotBlank() || !e.clickable) return listOf(e)
        return listOf(e) + s.elements.filter { it !== e && !it.clickable && it.name.isNotBlank() && inside(it, e) }
    }

    /**
     * Enter, the confirm key and Space act on the focus: when the focus is an input field, it always counts as send unless it is clearly a search box (Space is just typing and doesn't count);
     * when the focus is a button it is judged by the word lists; when it can't be told where the focus is, it is let through only if every input field on screen is a search box, otherwise it is a hit.
     * When type_text is given a ref, it acts on that input field. The input method's "search" Enter key type can't be read, so it is not used as evidence.
     */
    private fun enterHit(args: JsonObject, snapshot: ScreenSnapshot?, s: ScreenSnapshot?, key: Int): Irreversible? {
        val keyName = if (key == KEY_SPACE) "空格" else "回车"
        val ref = args.str("ref")
        val field = if (ref == null) null
        else snapshot?.takeIf { it.snapshotId == args.str("snapshotId") }?.elements?.firstOrNull { it.ref == ref }
        val focused = field ?: s?.elements?.firstOrNull { it.focused }
        if (focused != null) {
            if (focused.editable) {
                if (key == KEY_SPACE || isSearch(focused, s ?: snapshot)) return null
                return Irreversible(IrrevAction.send, "$keyName:${label(focused)}")
            }
            return (s ?: snapshot)?.let { elementHit(focused, it) }
        }
        val fields = s?.elements?.filter { it.editable }.orEmpty()
        if (fields.isNotEmpty() && fields.all { isSearch(it, s) }) return null
        return Irreversible(IrrevAction.send, "$keyName:焦点不明")
    }

    /**
     * Recognizes a search box by the element's own semantics: a search box control recognized by the port, search in the role (a web searchbox, Android's search box control classes),
     * search wording in the hint (the one kept after typing, or the one shown right now) or the resource ID, or a clickable "搜索" (Search) button on the same row.
     * When an input field has text its name is the typed text ("帮我搜索一下" (search this for me) is a message), so the name is looked at only for the hint. Enter in a search box is a lookup that can be undone, not a send.
     */
    private fun isSearch(e: UiElement, s: ScreenSnapshot?): Boolean {
        // There is a send-type button on the same row: it is a message box (a chat box like "搜索或提问" (search or ask)), and it is judged as send even when the hint says search
        if (s != null && ElementContext.row(e, s).any { b -> b.clickable && !b.editable && sendLike(b.name) }) return false
        if (e.searchField || "search" in e.role.lowercase()) return true
        val hint = Hant.fold(listOfNotNull(e.name.takeIf { e.hint }, e.placeholder).joinToString(" ")).lowercase()
        if (SEARCH_FIELD.any { it in hint } || e.resourceId?.let { "search" in resourceWords(it) } == true) return true
        if (s == null || e.bounds.size != 4) return false
        return s.elements.any { b ->
            b !== e && b.clickable && !b.editable && b.bounds.size == 4 &&
                Hant.fold(b.name).filterNot(Char::isWhitespace).lowercase() in SEARCH_BUTTONS &&
                (b.bounds[1] + b.bounds[3]) / 2 in e.bounds[1]..e.bounds[3]
        }
    }

    /** The button has send-type text ("发送", "发布", "发表", send). */
    private fun sendLike(name: String): Boolean {
        val n = Hant.fold(name).filterNot(Char::isWhitespace).lowercase()
        if (n.isEmpty()) return false
        return PREFIX_WORDS.getValue(IrrevAction.send).any { n.startsWith(it) && n.length <= it.length + PREFIX_SLACK } || n == "send" || n == "post" ||
            KoreanIrreversible.sendWord(n)
    }

    /**
     * A horizontal swipe that is long enough and starts on a list row (a wide clickable element that is not itself scrollable): many apps delete a row in their lists this way.
     * The screen reading has no container orientation info: only short scrollable areas (carousels) are recognized; a long swipe on a full-height horizontal container is still blocked (the prompt tells the model to use a short swipe instead).
     */
    private fun swipeHit(args: JsonObject, s: ScreenSnapshot?): Irreversible? {
        val (sx, sy) = horizontal(args) ?: return null
        s ?: return null
        // The swipe starts in a short scrollable area (a horizontal carousel and the like): it is paging, not deleting
        if (s.elements.any { it.scrollable && contains(it, sx, sy) && height(it) < CAROUSEL_MAX_HEIGHT }) return null
        val row = s.elements.filter { contains(it, sx, sy) && it.clickable && !it.scrollable && width(it) >= ROW_MIN_WIDTH }
            .minByOrNull(::area) ?: return null
        return Irreversible(IrrevAction.delete, "swipe on ${label(row)}")
    }

    /** The start point (0–999) of a horizontal swipe that is long enough; null if not a horizontal swipe or not long enough. For scroll, the finger's start point is computed with the dispatcher's conversion. */
    private fun horizontal(args: JsonObject): Pair<Int, Int>? {
        if (args.containsKey("startX")) {
            val x1 = num(args, "startX") ?: return null; val y1 = num(args, "startY") ?: return null
            val x2 = num(args, "endX") ?: return null; val y2 = num(args, "endY") ?: return null
            val dx = abs(x2 - x1)
            return if (dx >= SWIPE_DELETE_MIN && dx > abs(y2 - y1)) x1 to y1 else null
        }
        val dir = args.str("direction") ?: return null
        if (dir != "left" && dir != "right") return null
        val dist = min(650, (num(args, "amount") ?: 3) * 100)
        if (dist < SWIPE_DELETE_MIN) return null
        val cx = num(args, "x") ?: 500; val cy = num(args, "y") ?: 500
        val dx = if (dir == "left") dist else -dist
        return max(50, min(949, (cx - dx / 2.0).roundToInt())) to cy
    }

    private fun key(args: JsonObject): Int? = args.str("key")?.let(PressKeys::resolve)

    private fun label(e: UiElement) = e.name.trim().ifEmpty { e.resourceId ?: e.ref }

    private fun center(e: UiElement): Pair<Int, Int>? =
        if (e.bounds.size != 4) null else (e.bounds[0] + e.bounds[2]) / 2 to (e.bounds[1] + e.bounds[3]) / 2

    private fun contains(e: UiElement, x: Int, y: Int) =
        e.bounds.size == 4 && x in e.bounds[0]..e.bounds[2] && y in e.bounds[1]..e.bounds[3]

    private fun inside(child: UiElement, parent: UiElement): Boolean {
        val c = child.bounds; val p = parent.bounds
        return c.size == 4 && p.size == 4 && c[0] >= p[0] && c[1] >= p[1] && c[2] <= p[2] && c[3] <= p[3]
    }

    private fun height(e: UiElement) = if (e.bounds.size != 4) 0 else e.bounds[3] - e.bounds[1]

    private fun width(e: UiElement) = if (e.bounds.size != 4) 0 else e.bounds[2] - e.bounds[0]

    private fun area(e: UiElement): Long =
        if (e.bounds.size != 4) Long.MAX_VALUE else (e.bounds[2] - e.bounds[0]).toLong() * (e.bounds[3] - e.bounds[1])

    /** Like tap, tolerates [a,b] (takes the midpoint). */
    private fun num(o: JsonObject, k: String): Int? {
        fun d(e: JsonElement?) = (e as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
        val v = o[k]
        if (v is JsonArray && v.size == 2) {
            val a = d(v[0]); val b = d(v[1])
            if (a != null && b != null) return ((a + b) / 2).roundToInt()
        }
        return d(v)?.roundToInt()
    }

    private fun bool(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() == "true"
}
