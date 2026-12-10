// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

enum class ScreenState(val wire: String) {
    NORMAL("normal"),
    /** No window, or no readable elements. */
    BLANK("blank"),
    /** The UI keeps changing and has not finished loading. */
    LOADING("loading"),
    /** A screenshot-protected page, determined on clear evidence. */
    PROTECTED("protected"),
    /** The screen image stays unusable; black pixels alone cannot prove whether it is screenshot protection or the virtual display not compositing any content. */
    CAPTURE_UNAVAILABLE("capture_unavailable"),
    /** A page the user must handle themselves, such as sign-in, verification code or payment. */
    NEEDS_HUMAN("needs_human"),
}

/**
 * [takeoverReason] is the reason suggested for hand_to_user; [cause] is a short note on what the judgment was based on.
 * Exception: [ScreenDiagnosis.UNSUPPORTED_BROWSER] (the site rejects the built-in browser) needs no person; state is NORMAL and needsHuman is false; the route should change.
 */
data class ScreenCheck(
    val state: ScreenState,
    val currentApp: String?,
    val needsHuman: Boolean,
    val takeoverReason: String? = null,
    val cause: String? = null,
)

/**
 * Facts collected by the port. [blackFrames] holds, in time order, whether the frame was all black each time the UI was quiet; empty when no frame could be captured.
 * [hasWindow] means there is an app window whose root node can be read; [anyWindow] means there is an app window (even if its root node cannot be read).
 * [foregroundApp] is the foreground app known from the focused window or the top task when the window cannot be read; null when unknown.
 */
data class ScreenFacts(
    val currentApp: String?,
    val hasWindow: Boolean,
    val readableElements: Int,
    val changing: Boolean,
    val blackFrames: List<Boolean>,
    val texts: List<String>,
    val passwordField: Boolean,
    val anyWindow: Boolean = hasWindow,
    val foregroundApp: String? = null,
)

object ScreenDiagnosis {
    /** Not a single app window on the screen (this is how a freshly created virtual display looks). */
    const val NO_WINDOW = "no window"
    const val UNREADABLE_WINDOW = "unreadable window"
    const val DISPLAY_CAPTURE_UNAVAILABLE = "display_capture_unavailable"
    const val DISPLAY_CAPTURE = "display_capture"
    /** Web: the site does not support the built-in browser (asks to switch browsers or download the app). */
    const val UNSUPPORTED_BROWSER = "unsupported_browser"

    private val CAPTCHA = listOf(
        "captcha", "人机验证", "安全验证", "滑块验证", "拖动滑块", "向右滑动完成", "请完成验证", "verify you are human", "not a robot",
        // 한국어: 네이버·관공서의 자동입력 방지 문자, reCAPTCHA·Cloudflare 한국어 문구
        "자동입력 방지", "자동입력방지", "자동 입력 방지", "보안문자", "로봇이 아닙니다", "사람인지 확인", "캡차",
    )
    private val PAYMENT = listOf(
        "支付密码", "确认支付", "确认付款", "立即支付", "输入密码支付", "payment password", "confirm payment", "pay now",
        // 한국어: 주문서의 마지막 버튼과 결제 비밀번호 화면. 「결제수단」「결제 완료」「결제내역」은 메뉴·상태라 넣지 않는다
        "결제하기", "결제 비밀번호", "결제비밀번호",
    )
    private val SMS_CODE = listOf(
        "获取验证码", "发送验证码", "短信验证码", "get code", "send code", "verification code",
        // 한국어: 인증번호를 요청하거나 적는 화면의 버튼·입력칸. 「인증번호」만으로는 안 걸린다(문자 목록에 늘 보이는 말이다)
        "인증번호 받기", "인증번호받기", "인증번호 전송", "인증번호전송", "인증번호 요청", "인증번호요청",
        "인증번호 발송", "인증번호발송", "인증번호 재전송", "인증번호 다시 받기", "인증번호 입력",
    )

    /** The first payment wording in the on-screen text (confirm payment, payment password and the like); null if none. */
    fun paymentText(texts: List<String>): String? {
        val text = Hant.fold(texts.joinToString("\n")).lowercase()
        return PAYMENT.firstOrNull { it in text }
    }

    fun classify(f: ScreenFacts): ScreenCheck {
        val text = Hant.fold(f.texts.joinToString("\n")).lowercase()
        fun hit(words: List<String>) = words.firstOrNull { it in text }
        fun human(reason: String, cause: String) = ScreenCheck(ScreenState.NEEDS_HUMAN, f.currentApp, true, reason, cause)

        // The frame can also be all black briefly during a page transition: while the UI is still changing, treat it as loading
        if (f.changing && f.blackFrames.any { it }) {
            return ScreenCheck(ScreenState.LOADING, f.currentApp, false, cause = "black frame while the screen keeps changing")
        }
        val human = when {
            hit(CAPTCHA) != null -> "captcha" to "captcha text: ${hit(CAPTCHA)}"
            hit(PAYMENT) != null -> "payment" to "payment text: ${hit(PAYMENT)}"
            f.passwordField -> "login" to "password field"
            hit(SMS_CODE) != null -> "login" to "verification code text: ${hit(SMS_CODE)}"
            else -> null
        }
        // All black at both quiet moments only establishes that the frame is unusable. Black pixels cannot tell a secure window from a virtual display composition failure.
        // If the tree is good enough, fall back to controls; only when the tree has no information either does the user need to take over on their own screen.
        if ((f.hasWindow || f.anyWindow || f.foregroundApp != null) && f.blackFrames.size >= 2 && f.blackFrames.all { it }) {
            val needsHuman = human != null || f.readableElements == 0
            return ScreenCheck(
                ScreenState.CAPTURE_UNAVAILABLE,
                f.currentApp ?: f.foregroundApp,
                needsHuman,
                if (needsHuman) human?.first ?: DISPLAY_CAPTURE else null,
                "frames stay black; secure window and display rendering failure cannot be distinguished",
            )
        }
        human?.let { (reason, cause) -> return human(reason, cause) }
        // Event activity alone is not evidence that usable content is still loading:
        // animations, timers and video can keep emitting events indefinitely.
        if (f.changing && (!f.hasWindow || f.readableElements == 0)) {
            return ScreenCheck(ScreenState.LOADING, f.currentApp, false, cause = "screen keeps changing without readable content")
        }
        if (!f.hasWindow || f.readableElements == 0) {
            val cause = when {
                f.hasWindow -> "no readable elements"
                f.anyWindow || f.foregroundApp != null -> UNREADABLE_WINDOW
                else -> NO_WINDOW
            }
            return ScreenCheck(ScreenState.BLANK, f.currentApp ?: f.foregroundApp, false, cause = cause)
        }
        return ScreenCheck(ScreenState.NORMAL, f.currentApp, false)
    }
}
