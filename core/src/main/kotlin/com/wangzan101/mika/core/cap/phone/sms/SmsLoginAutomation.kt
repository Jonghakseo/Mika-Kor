// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.phone.sms

import com.wangzan101.mika.core.screen.uistate.ScreenSnapshot
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable

/** Explicit, device-local authorization; never a model argument or tool result. One account per app. */
@Serializable
class SmsLoginProfile(
    val app: String, val signer: String, val sender: String, val signature: String,
    val account: String, val accountMarker: String,
    val accountField: String, val codeField: String, val sendButton: String, val loginButton: String,
    val successView: String, val successText: String, val successAccountView: String,
) {
    val scope get() = SmsLoginScope(sender, signature, accountMarker)
    val valid: Boolean get() = app.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z0-9_]+)+")) &&
        signer.matches(Regex("[a-f0-9]{64}")) && scope.valid && account.matches(Regex("[0-9]{4,11}")) &&
        account.endsWith(accountMarker) && successText.length in 2..80 &&
        listOf(accountField, codeField, sendButton, loginButton, successView, successAccountView).let { ids ->
            ids.distinct().size == ids.size && ids.all { it.startsWith("$app:id/") && it.length > app.length + 4 }
        }
}

enum class SmsLoginOutcome { Verified, Rejected, Pending, Unsafe }

/** All methods stay on device. Implementations check the same live authorization at each dispatch. */
interface SmsLoginDevice {
    suspend fun prepare(): Boolean
    suspend fun receive(request: suspend () -> Boolean): CharArray?
    suspend fun request(): Boolean
    suspend fun fill(code: CharArray): Boolean
    suspend fun submit(code: CharArray): Boolean
    suspend fun outcome(code: CharArray): SmsLoginOutcome
    fun resumeVerified(code: CharArray)
}

/** A single request, a single fill, at most one final login click, then affirmative account verification. */
class SmsLoginAutomation(private val device: SmsLoginDevice, private val authorized: () -> Boolean) {
    suspend fun run(): SmsLoginStatus {
        suspend fun allowed(): Boolean { currentCoroutineContext().ensureActive(); return authorized() }
        if (!allowed()) return SmsLoginStatus.REVOKED
        if (!device.prepare()) return SmsLoginStatus.TARGET_UNVERIFIED
        val code = device.receive { allowed() && device.request() } ?: return if (authorized()) SmsLoginStatus.NOT_FILLED else SmsLoginStatus.REVOKED
        try {
            if (!allowed()) return SmsLoginStatus.REVOKED
            if (!device.fill(code)) return SmsLoginStatus.NOT_FILLED
            var outcome = device.outcome(code)
            if (!allowed()) return SmsLoginStatus.REVOKED
            // Some apps submit automatically on input. Never click another control after that transition.
            if (outcome == SmsLoginOutcome.Pending) device.submit(code)
            var consecutive = 0
            repeat(40) {
                if (!allowed()) return SmsLoginStatus.REVOKED
                outcome = device.outcome(code)
                when (outcome) {
                    SmsLoginOutcome.Unsafe -> return SmsLoginStatus.LOGIN_UNVERIFIED
                    SmsLoginOutcome.Rejected -> return SmsLoginStatus.LOGIN_FAILED
                    SmsLoginOutcome.Pending -> consecutive = 0
                    SmsLoginOutcome.Verified -> {
                        consecutive++
                        if (consecutive >= 2) {
                            if (!allowed()) return SmsLoginStatus.REVOKED
                            device.resumeVerified(code)
                            return SmsLoginStatus.LOGGED_IN
                        }
                    }
                }
                delay(500)
            }
            return SmsLoginStatus.LOGIN_UNVERIFIED
        } finally { code.fill('\u0000') }
    }
}

/** Registered landing-page evidence, with exact account identity and no remaining login/code controls. */
object SmsLoginEvidence {
    fun outcome(profile: SmsLoginProfile, screen: ScreenSnapshot, code: CharArray): SmsLoginOutcome {
        if (!profile.valid || screen.packageName != profile.app || screen.protected || screen.changedDuringRead || !screen.hasWindow ||
            screen.windows.any { it.type == "application" && it.packageName != profile.app }) return SmsLoginOutcome.Unsafe
        val text = screen.elements.joinToString(" ") { it.name + " " + it.placeholder.orEmpty() } + screen.windows.toString()
        if (Regex("验证码错误|验证码已过期|验证码失效|登录失败|incorrect code|invalid code|expired code", RegexOption.IGNORE_CASE).containsMatchIn(text)) return SmsLoginOutcome.Rejected
        if (Regex("支付|付款|转账|改密|重置密码|找回密码|身份核验|安全验证|风险验证|payment|password reset", RegexOption.IGNORE_CASE).containsMatchIn(text)) return SmsLoginOutcome.Unsafe
        // 한국향 포크: 한국어 화면의 같은 문구. 돈이 움직이는 말은 원본의 「支付」「转账」처럼 로그인 화면에 있어도 위험으로 본다
        if (REJECTED_KO.containsMatchIn(text)) return SmsLoginOutcome.Rejected
        if (UNSAFE_MONEY_KO.containsMatchIn(text)) return SmsLoginOutcome.Unsafe
        if (screen.elements.any { it.resourceId == profile.codeField || it.resourceId == profile.loginButton || it.secret } || containsCode(text, code)) return SmsLoginOutcome.Pending
        // 한국향 포크: 비밀번호 찾기·재설정과 본인인증은 한국 앱의 로그인 화면에 링크나 안내로 흔히 있다. 이 판정은 인증번호를 넣은
        // 직후의 로그인 화면에서도 돌기 때문에, 이 말들은 로그인 화면을 벗어난 뒤(위의 줄을 지난 뒤)에만 위험으로 본다
        if (UNSAFE_AFTER_LOGIN_KO.containsMatchIn(text)) return SmsLoginOutcome.Unsafe
        val success = screen.elements.filter { it.resourceId == profile.successView }.singleOrNull()
        val account = screen.elements.filter { it.resourceId == profile.successAccountView }.singleOrNull()
        return if (success?.name == profile.successText && account != null && profile.scope.accountMatches(account.name)) SmsLoginOutcome.Verified else SmsLoginOutcome.Pending
    }
    fun containsCode(text: String, code: CharArray): Boolean = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC).filter(Char::isDigit).contains(String(code))

    // 이미 일어난 일을 말하는 문장만 거절로 본다. 「인증번호 만료 시간 3분」, 「인증 시간 초과 시 재전송」, 「로그인 실패 시 문의」 같은
    // 안내는 로그인 화면에 처음부터 있는 글자라서 거절이 아니다
    private val REJECTED_KO = Regex(
        "인증\\s?(?:번호|코드)(?:가|를|이)?\\s?(?:일치하지\\s?않|올바르지\\s?않|맞지\\s?않|틀렸|틀립니다|잘못\\s?입력|잘못되었|잘못됐|만료되었|만료됐)" +
            "|인증\\s?시간(?:이)?\\s?(?:초과|만료)(?:되었|됐|하였|했)|로그인(?:에)?\\s?실패(?:했|하였)",
    )
    private val UNSAFE_MONEY_KO = Regex("결제|송금|이체")
    private val UNSAFE_AFTER_LOGIN_KO = Regex("비밀번호\\s?(?:재설정|변경|찾기)|본인\\s?인증|추가\\s?인증|보안\\s?인증")
    private val REQUEST_BUTTON = Regex(
        "获取验证码|发送验证码|重新获取|重新发送|send.?code|resend|" +
            "인증\\s?번호\\s?(?:받기|요청|전송|발송|재전송|재발송|다시\\s?받기)|인증\\s?요청|재전송|재발송|다시\\s?받기",
        RegexOption.IGNORE_CASE,
    )
    private val LOGIN_BUTTON = Regex("^(?:登录|登 录|登入|sign in|log in|로그인)$", RegexOption.IGNORE_CASE)

    /** 인증번호를 보내 달라는 버튼의 이름이다. 원본의 중국어·영어 이름(app의 SmsLogin에 있던 것)에 한국어를 더했다. */
    fun requestsCode(name: String): Boolean = REQUEST_BUTTON.containsMatchIn(name)

    /** 로그인 버튼의 이름이다. 그 말 자체일 때만 인정한다(「간편 로그인」「로그인 유지」는 아니다). */
    fun logsIn(name: String): Boolean = LOGIN_BUTTON.matches(name.trim())
}
