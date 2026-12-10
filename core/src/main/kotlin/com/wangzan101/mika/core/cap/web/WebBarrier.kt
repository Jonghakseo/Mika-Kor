// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.web

import com.wangzan101.mika.core.screen.uistate.ScreenCheck
import com.wangzan101.mika.core.screen.uistate.ScreenDiagnosis
import com.wangzan101.mika.core.screen.uistate.ScreenFacts
import com.wangzan101.mika.core.screen.uistate.ScreenState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI

/**
 * Facts collected on a web page: [base] as on the phone (visible text, password fields, black frames…), plus the main document's HTTP status,
 * the URLs of frames in the page (cross-origin ones only), and the current page's host name.
 */
data class WebFacts(val base: ScreenFacts, val httpStatus: Int?, val frameUrls: List<String>, val host: String?)

/** Web obstacle judgment: first look at signs unique to web pages, then fall through to the same [ScreenDiagnosis.classify] as the phone. */
object WebBarrier {
    private val RISK_STATUS = setOf(403, 429, 503)
    private val RISK_WORDS = listOf("访问受限", "频繁", "异常", "blocked", "too many requests",
        // 한국어. 「잠시 후 다시 시도」는 점검·일시 오류에도 나오는 말이라 넣지 않는다
        "접근이 제한", "접속이 제한", "이용이 제한", "차단되었", "비정상적인", "요청이 너무 많")

    /** Frame hosts of CAPTCHA services (matched by domain suffix). */
    private val CAPTCHA_HOSTS = listOf(
        "recaptcha.net", "hcaptcha.com", "challenges.cloudflare.com", "geetest.com", "arkoselabs.com", "funcaptcha.com",
    )
    /** (host, path prefix) pairs where the host name itself is not dedicated to verification and the path tells it apart. */
    private val CAPTCHA_PATHS = listOf("google.com" to "/recaptcha", "gstatic.com" to "/recaptcha")
    private val CAPTCHA_HOST_WORDS = listOf("captcha")

    /**
     * Wording on risk-control block pages (the site thinks this visit is not human, or the environment is wrong); any one of them alone counts (matching ignores whitespace and case).
     * Recognized only when the page has little text: pages with long text (articles discussing such problems) do not count.
     */
    private val INTERSTITIAL_WORDS = listOf(
        "访问异常", "异常访问", "访问行为异常", "访问存在异常", "环境异常", "环境存在异常", "存在安全风险", "当前访问存在风险",
        "操作频繁", "操作过于频繁", "访问过于频繁", "请求过于频繁", "访问频繁",
        "unusualtraffic", "unusualactivity", "suspiciousactivity", "automatedqueries", "automatedrequests", "checkingyourbrowser",
        "accesstemporarilyrestricted", "requestwasblocked", "requesthasbeenblocked",
        // 한국어(공백을 뺀 꼴)
        "비정상적인접근", "비정상적인접속", "비정상적인요청", "비정상적인활동", "비정상적인트래픽", "비정상적인검색", "비정상적인이용",
        "자동화된접근", "자동화된요청", "매크로가감지", "접근이차단되었", "접속이차단되었", "접근이제한되었", "접속이제한되었",
        "이용이일시적으로제한", "일시적으로차단", "과도한요청", "과도한접속", "요청이너무많",
    )
    /** Those that are only titles ("安全提示" (security notice), "安全检查" (security check)) also need words such as "异常" (abnormal), "验证" (verify) or "频繁" (too frequent) on the same page. */
    private val INTERSTITIAL_TITLES = listOf("安全提示", "安全检查", "安全警告", "securitycheck", "securitynotice", "securityverification",
        "보안확인", "보안검사", "보안경고", "보안알림")
    private val INTERSTITIAL_CUES = listOf("异常", "验证", "频繁", "风险", "unusual", "verify", "suspicious", "robot", "automated",
        "비정상", "인증", "차단", "로봇", "매크로", "의심")
    /** Limits for "the page has little text": total character count of the visible text (whitespace removed) and number of text items. */
    private const val INTERSTITIAL_MAX_CHARS = 800
    private const val INTERSTITIAL_MAX_TEXTS = 40

    /** Wording in API responses meaning a block by risk control: the same kind as [INTERSTITIAL_WORDS], plus forms that APIs commonly use. */
    private val API_RISK_WORDS = INTERSTITIAL_WORDS + listOf(
        "环境存在风险", "账号存在风险", "请求异常", "访问受限", "abnormal", "riskcontrol", "toomanyrequests", "ratelimit",
        "비정상적인", "접근이제한", "이용이제한", "요청횟수를초과", "요청횟수초과",
    )
    /** Only these top-level message fields of the response are looked at (compared in lowercase). */
    private val API_MESSAGE_KEYS = setOf("message", "msg", "errmsg", "errormsg", "error_msg", "errormessage", "error", "tip", "tips", "toast", "reason")
    private const val API_MESSAGE_MAX = 200

    /** Whitespace is removed for matching: "请下载 App 继续" and "请下载App继续" (download the app to continue) match the same. */
    private val UNSUPPORTED_WORDS = listOf(
        "请在浏览器中打开", "当前浏览器不支持", "不支持此浏览器", "请下载app继续", "browserisnotsupported", "browsernotsupported",
        // 한국어: 브라우저를 거부하거나 앱에서만 된다는 말. 「앱에서 열기」 같은 권유 배너는 넣지 않는다
        "지원하지않는브라우저", "지원되지않는브라우저", "브라우저를지원하지않", "브라우저는지원하지않",
        "앱에서만이용가능", "앱에서만이용할수있", "앱에서만확인가능", "앱에서만확인할수있", "앱에서만볼수있",
    )

    fun classify(f: WebFacts): ScreenCheck {
        // The phone's rules already judged it as needing a person (password field, verification code wording, payment); go with that
        val base = ScreenDiagnosis.classify(f.base)
        if (base.state == ScreenState.NEEDS_HUMAN) return base
        val text = f.base.texts.joinToString("\n").lowercase()
        val compact = text.filterNot(Char::isWhitespace)
        val app = f.base.currentApp ?: f.host
        if (f.httpStatus in RISK_STATUS) {
            RISK_WORDS.firstOrNull { it in text }?.let {
                return ScreenCheck(ScreenState.NEEDS_HUMAN, app, true, "access_blocked", "HTTP ${f.httpStatus} with text: $it")
            }
        }
        f.frameUrls.firstOrNull { captchaFrame(it, f.host) }?.let {
            return ScreenCheck(ScreenState.NEEDS_HUMAN, app, true, "captcha", "verification frame from ${WebUrlPolicy.host(it)}")
        }
        interstitial(f.base.texts, compact)?.let {
            return ScreenCheck(ScreenState.NEEDS_HUMAN, app, true, "access_blocked", "risk-control page: \"$it\"")
        }
        UNSUPPORTED_WORDS.firstOrNull { it in compact }?.let {
            return ScreenCheck(ScreenState.NORMAL, app, false, ScreenDiagnosis.UNSUPPORTED_BROWSER,
                "the site refuses this embedded browser (\"$it\"): switch route to the app if it is installed, or end_not_done")
        }
        return base
    }

    /** The risk-control block page wording on a page with little text; null if not. */
    private fun interstitial(texts: List<String>, compact: String): String? {
        if (texts.size > INTERSTITIAL_MAX_TEXTS || compact.length > INTERSTITIAL_MAX_CHARS) return null
        INTERSTITIAL_WORDS.firstOrNull { it in compact }?.let { return it }
        val title = INTERSTITIAL_TITLES.firstOrNull { it in compact } ?: return null
        return INTERSTITIAL_CUES.firstOrNull { it in compact }?.let { "$title … $it" }
    }

    /**
     * Whether the API response [body] the page itself received says it was blocked by risk control: that kind of wording in the top-level message fields of a JSON object (message, msg, error…).
     * Returns that wording (shortened); null if not JSON, no such field, or it doesn't say so.
     */
    fun apiRisk(body: String?): String? {
        val text = body?.trim()?.takeIf { it.startsWith("{") } ?: return null
        val o = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
        for ((k, v) in o) {
            if (k.lowercase() !in API_MESSAGE_KEYS) continue
            val s = (v as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
            val compact = s.lowercase().filterNot(Char::isWhitespace)
            if (compact.length > API_MESSAGE_MAX) continue
            if (API_RISK_WORDS.any { it in compact }) return s.trim().take(API_MESSAGE_MAX)
        }
        return null
    }

    /** A frame that is cross-origin (host name differs from the page's) and points to a CAPTCHA service. */
    private fun captchaFrame(url: String, pageHost: String?): Boolean {
        val h = WebUrlPolicy.host(url) ?: return false
        if (pageHost != null && h == pageHost.lowercase().removePrefix("www.")) return false
        fun under(d: String) = h == d || h.endsWith(".$d")
        val path = runCatching { URI(url.trim()).rawPath }.getOrNull().orEmpty()
        return CAPTCHA_HOSTS.any(::under) || CAPTCHA_PATHS.any { (d, p) -> under(d) && path.startsWith(p) } ||
            CAPTCHA_HOST_WORDS.any { it in h }
    }
}
