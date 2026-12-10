package com.wangzan101.mika.i18n

import com.wangzan101.mika.R
import com.wangzan101.mika.core.agent.FailureCode
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.net.ProxyFailure
import com.wangzan101.mika.task.failureText

/**
 * 한국향 포크(Jonghakseo/Mika-Kor)에서 더한 파일. 오류를 화면의 한 줄(「…실패했어요: 사유」)에 넣을 때의 사유를 고른다.
 *
 * [ModelError]가 가진 글자는 중국어로 고정돼 있어서, 그대로 쓰면 다른 언어의 문장에 중국어가 섞인다
 * (「…실패했어요: API Key 无效或没有权限」). 중국어 화면에서는 그 글자를 그대로 쓰고(원본과 같다),
 * 그 밖의 언어에서는 오류의 종류에 맞는 화면 언어의 문구를 쓴다. 문구는 새로 만들지 않고 모든 언어에 이미 있는 것을 쓴다.
 * 키, 한도, 요청 수, 연결, 프록시는 모델 목록을 받지 못했을 때의 짧은 문구이고, 그 밖의 것은 작업이 실패했을 때의 문구다.
 */
object ErrorReason {
    /**
     * [e]를 화면에 보일 글자. [e]가 모델 오류이거나 모델 오류의 글자를 그대로 물려받은 오류이면 화면 언어의 사유이고
     * (음성 쪽의 VoiceModelError는 원인의 글자를 자기 글자로 쓴다), 그 밖에는 [e]가 가진 글자다. 글자가 없으면 null.
     */
    fun of(e: Throwable): String? {
        val model = e as? ModelError ?: (e.cause as? ModelError)?.takeIf { it.message == e.message }
        return if (model != null) ofModel(model) else e.message
    }

    /** [of]와 같되, 글자가 없으면 오류의 종류 이름을 준다. */
    fun text(e: Throwable): String = of(e) ?: e.javaClass.simpleName

    /** 모델 오류의 사유. */
    fun ofModel(e: ModelError): String {
        if (uiLocale().language == "zh") return e.message.orEmpty()
        return when (e) {
            is ModelError.Auth -> tr(R.string.model_list_fail_auth)
            is ModelError.QuotaExceeded -> tr(R.string.model_list_fail_quota)
            is ModelError.RateLimited -> tr(R.string.model_list_fail_rate_limited)
            is ModelError.Network -> tr(R.string.model_list_fail_network)
            is ModelError.Proxy ->
                tr(if (e.failure == ProxyFailure.AuthFailed) R.string.net_proxy_auth_failed else R.string.net_proxy_unreachable)
            // 여기로 오는 것은 한 번 해 본 호출이다. 「재시도해도 마찬가지」라고 하는 스트림 쪽 문구 대신 설정을 보라는 쪽을 쓴다
            is ModelError.BadResponse -> failureText(FailureCode.BadResponse(e.detail, inStream = false))
            else -> failureText(FailureCode.of(e))
        }
    }
}
