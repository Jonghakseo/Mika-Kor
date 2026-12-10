// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.eval

/**
 * Obstacles visible on the screen: the wording of sign-in walls and human verification (sign-in boxes, verification code input, sign-in-again buttons...).
 * The evaluation only accepts an obstacle reported by the model ([RunFacts.takeoverBarrier]) when such wording is really on the screen, not just on the model's word.
 */
object BarrierSignals {
    private val SIGNALS = mapOf(
        "login" to listOf(
            "获取验证码", "发送验证码", "短信验证码", "请输入密码", "密码登录", "验证码登录", "手机号登录", "扫码登录",
            "重新登录", "欢迎登录", "登录后查看", "sign in", "log in",
        ),
        "captcha" to listOf("人机验证", "安全验证", "滑块验证", "拖动滑块", "请完成验证", "验证您是真人", "captcha", "verify you are human", "not a robot"),
    )

    /** Whether [texts] (the element texts of one screen) contain the wording of obstacle [kind]; false for an unknown obstacle kind. */
    fun shows(kind: String, texts: List<String>): Boolean {
        val words = SIGNALS[kind] ?: return false
        val text = texts.joinToString("\n").lowercase()
        return words.any { it in text }
    }
}
