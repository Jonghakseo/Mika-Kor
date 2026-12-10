// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.web

import android.util.Log
import com.wangzan101.mika.core.cap.web.WebUrlPolicy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.net.URI
import java.util.concurrent.Executors

/** Sign-in state as seen on the page. */
enum class LoginState { SignedIn, SignedOut, Unknown }

/**
 * Page signals used to judge sign-in state, taking only what is visible in the account area at the top of the page (header, nav bar, banner, or the topmost strip of the page):
 * [url] the current URL; [passwordVisible] there is a visible password field on the page; [account] text of visible links and buttons in the account area;
 * [avatars] visible avatars in the account area (those in comments, lists or articles don't count).
 */
data class LoginSignals(
    val url: String?,
    val passwordVisible: Boolean,
    val account: List<String>,
    val avatars: Int,
)

/**
 * Generic sign-in state judgment, not tied to any specific site:
 * - signed in: the account area shows a visible link like "退出登录" / "log out" (the whole text is it, or starts with it), or an entry like "个人中心" / "my account",
 *   and no visible sign-in entry;
 * - signed out: a visible password field, or the account area shows a visible "登录" / "sign in" entry and no account entry or avatar;
 * - avatars are only used to rule out "signed out" and can't on their own make the state signed in; no conclusion when the URL looks like a sign-in page (single sign-on, midway through a passport redirect).
 * Everything else is [LoginState.Unknown]: the registry is left alone.
 */
object LoginProbe {
    private val LOGIN_PATH = Regex("""(^|[/_.-])(log-?in|sign-?in|sign_in|logon|passport|sso|oauth|authorize|auth/login|account/login|user/login)([/_.?#-]|$)""", RegexOption.IGNORE_CASE)
    /** Counts only when the whole text is exactly it (too common; text starting with it usually means something else, such as "退出全屏" (exit full screen)). */
    private val LOGOUT_EXACT = setOf("退出", "注销", "logout", "signout")
    /** The whole text is it, or starts with it (followed by at most [LOGOUT_SLACK] more characters). */
    private val LOGOUT = listOf("退出登录", "退出账号", "安全退出", "注销登录", "log out", "sign out", "log off", "로그아웃")
    /** Text containing these is not a log-out link (account deletion instructions, help pages). */
    private val NOT_LOGOUT = listOf("说明", "帮助", "须知", "协议", "账号注销", "注销账号", "注销账户", "help", "how to", "delete account",
        "안내", "도움말", "방법", "약관", "탈퇴")
    private val SIGN_IN = listOf("登录", "登入", "请登录", "立即登录", "登录/注册", "注册/登录", "登录 / 注册", "注册 / 登录", "log in", "login", "sign in", "signin", "sign in / register", "sign up / log in",
        "로그인", "로그인하기", "로그인/회원가입", "회원가입/로그인", "로그인 / 회원가입", "회원가입 / 로그인", "로그인 · 회원가입",
        "로그인해 주세요", "로그인해주세요", "로그인이 필요합니다")
    private val ACCOUNT = listOf("个人中心", "我的账号", "我的账户", "账号设置", "账户设置", "my account", "your account", "account settings",
        // 한국어: 「마이페이지」는 로그아웃 상태에서도 보이는 사이트가 많아 넣지 않는다
        "내 계정", "계정 설정", "회원정보 수정")
    /** How many characters may follow a "log out"-type word and still count (e.g. "退出登录 >"; "Log out of Example" does not count, anything too long is a sentence). */
    private const val LOGOUT_SLACK = 4

    fun classify(s: LoginSignals): LoginState {
        val texts = s.account.map(::norm)
        val logout = texts.any(::isLogout)
        val account = texts.any { t -> ACCOUNT.any { t == it || t.startsWith(it) } }
        val signIn = texts.any { it in SIGN_IN }
        // Sign-in, single sign-on and authorization pages are mostly midway through a redirect: no conclusion, the registry is left alone
        if (loginUrl(s.url)) return LoginState.Unknown
        if (s.passwordVisible && !logout) return LoginState.SignedOut
        if ((logout || account) && !signIn && !s.passwordVisible) return LoginState.SignedIn
        if (signIn && !logout && !account && s.avatars == 0) return LoginState.SignedOut
        return LoginState.Unknown
    }

    private fun isLogout(t: String) =
        NOT_LOGOUT.none { t.contains(it) } &&
            (t in LOGOUT_EXACT || LOGOUT.any { w -> t == w || (t.startsWith(w) && t.length <= w.length + LOGOUT_SLACK) })

    /** The URL is a sign-in, single sign-on or authorization page: recognized by path (login mentioned in the query string doesn't count). */
    fun loginUrl(url: String?): Boolean {
        val path = url?.let { runCatching { URI(it.trim()).rawPath }.getOrNull() } ?: return false
        return LOGIN_PATH.containsMatchIn(path)
    }

    private fun norm(t: String) = t.trim().lowercase().replace(Regex("\\s+"), " ")

    /** Parses the result of [SCRIPT] returned through evaluateJavascript (a JSON string literal); null when it can't be read. */
    fun parse(raw: String?): LoginSignals? {
        val inner = runCatching { (Json.parseToJsonElement(raw ?: return null) as? JsonPrimitive)?.contentOrNull }.getOrNull() ?: return null
        val o = runCatching { Json.parseToJsonElement(inner) as? JsonObject }.getOrNull() ?: return null
        return LoginSignals(
            url = (o["url"] as? JsonPrimitive)?.contentOrNull,
            passwordVisible = (o["pw"] as? JsonPrimitive)?.booleanOrNull == true,
            account = (o["account"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content },
            avatars = (o["avatars"] as? JsonPrimitive)?.intOrNull ?: 0,
        )
    }

    /**
     * Read-only script that collects signs in the page's main frame: it only reads the DOM, never changes the page or sends requests. It walks at most [SCAN_BUDGET] elements in document order;
     * the account area is what sits in the page header / navigation / banner, or whose top edge is within the top 160 pixels of the page; avatars in comments, list items or articles do not count.
     */
    val SCRIPT = """(function(){try{
var out={url:location.href,pw:false,account:[],avatars:0},budget=$SCAN_BUDGET;
function vis(e){var r=e.getBoundingClientRect();if(r.width<2||r.height<2)return null;var c=getComputedStyle(e);return c.display!=='none'&&c.visibility!=='hidden'&&+c.opacity>0.05?r:null;}
function top(e,r){return r.top+scrollY<160||!!e.closest('header,nav,[role=banner],[role=navigation]');}
var w=document.createTreeWalker(document.body||document.documentElement,NodeFilter.SHOW_ELEMENT),e,n=0;
while((e=w.nextNode())&&n++<budget){var t=e.tagName,r;
if(t==='INPUT'){var y=(e.getAttribute('type')||'').toLowerCase();if(y==='password'&&!out.pw&&vis(e))out.pw=true;if(y!=='submit'&&y!=='button')continue;}
if(t==='A'||t==='BUTTON'||t==='INPUT'||e.getAttribute('role')==='button'||e.getAttribute('role')==='link'||e.getAttribute('role')==='menuitem'){
if(out.account.length>=60)continue;var s=String(e.innerText||e.value||e.getAttribute('aria-label')||e.getAttribute('title')||'').replace(/\s+/g,' ').trim();
if(s&&s.length<=24&&(r=vis(e))&&top(e,r))out.account.push(s);continue;}
if(t==='IMG'&&out.avatars<3){var k=(e.className&&typeof e.className==='string'?e.className:'')+' '+(e.getAttribute('alt')||'')+' '+(e.getAttribute('src')||'');
if(/avatar|头像/i.test(k)&&(r=vis(e))&&top(e,r)&&!e.closest('article,li,[class*=comment],[class*=list],[class*=feed]'))out.avatars++;}}
return JSON.stringify(out);}catch(x){return null;}})()"""

    private const val SCAN_BUDGET = 4000
    private const val TAG = "MikaLoginProbe"
    /** Parsing, judging and writing the registry all run on it, off the main thread. */
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "mika-login-probe").apply { isDaemon = true } }

    /**
     * Called on the main thread: takes a look at the sign-in state of the current page in [tab] (the script runs in the page); parsing and judging run on a background thread, and the callback (site host name, state) is also on a background thread.
     * No callback when the tab is no longer usable, is still loading, can't be read, or has moved to another site while reading.
     */
    fun probe(tab: WebTab, onResult: (String, LoginState) -> Unit) {
        if (tab.destroyed || tab.crashed || tab.loading) return
        val host = tab.view.url?.takeIf { it.startsWith("http") }?.let(WebUrlPolicy::host) ?: return
        tab.view.evaluateJavascript(SCRIPT) { raw ->
            worker.execute {
                val signals = parse(raw) ?: return@execute
                if (signals.url?.let(WebUrlPolicy::host) != host) return@execute
                val state = classify(signals)
                Log.i(TAG, "login probe $host: $state")
                onResult(host, state)
            }
        }
    }
}
