// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.calls

import com.wangzan101.mika.R

/** The phone app supplies the label. Exact aliases avoid treating names or button text as a category. */
enum class IncomingCallType(val title: Int, private vararg val labels: String) {
    // 한국어 표시는 전화 앱·스팸 차단 앱이 쓸 만한 말을 넣은 것이다. 실제 기기에서 나오는 문구는 아직 확인하지 않았다
    TAKEOUT(R.string.calls_type_takeout, "外卖", "外卖配送", "外卖送餐", "外卖骑手", "餐饮外卖", "送餐服务", "送餐",
        "배달", "음식 배달", "배달 기사", "배달기사", "배달원"),
    PARCEL(R.string.calls_type_parcel, "快递", "快递物流", "物流快递", "快递配送", "快递服务", "快递员",
        "택배", "택배 기사", "택배기사", "택배 배송", "배송 기사"),
    DELIVERY(R.string.calls_type_delivery, "配送", "物流", "物流电话", "快递送餐", "快递外卖", "快递/外卖", "快递／外卖", "快递/送餐", "快递、外卖", "快递或外卖", "Delivery",
        "배송", "물류", "퀵서비스"),
    SALES(R.string.calls_type_sales, "广告", "广告推销", "广告推销电话", "电话推销", "营销电话", "推销电话", "广告营销", "推销",
        "광고", "광고 전화", "홍보", "텔레마케팅", "판매 권유"),
    BROKER(R.string.calls_type_broker, "房产中介", "房产中介电话", "房地产中介", "中介", "中介电话",
        "부동산", "부동산 중개", "분양 홍보"),
    FINANCIAL_SALES(R.string.calls_type_financial_sales, "保险理财", "保险推销", "理财推销",
        "대출 권유", "대출권유", "보험 권유", "보험권유", "금융 상품 권유"),
    SPAM(R.string.calls_type_spam, "骚扰", "骚扰电话", "Spam", "Suspected spam",
        "스팸", "스팸 의심", "스팸 전화", "스팸 신고"),
    FRAUD(R.string.calls_type_fraud, "诈骗", "诈骗电话", "欺诈电话", "钓鱼", "钓鱼电话",
        "사기", "사기 의심", "보이스피싱", "보이스피싱 의심", "피싱", "피싱 의심", "스미싱"),
    HIGH_RISK(R.string.calls_type_high_risk, "高风险", "高风险电话", "高风险来电",
        "위험", "고위험", "위험 번호"),
    BUSINESS(R.string.calls_type_business, "银行", "银行客服", "银行服务", "运营商", "运营商客服", "运营商服务", "客服热线", "客服电话", "客服来电", "企业来电", "商家来电", "企业号码",
        "은행", "카드사", "통신사", "고객센터", "고객 센터"),
    TRANSPORT(R.string.calls_type_transport, "出租车", "网约车",
        "택시", "대리운전");

    companion object {
        private val byLabel = entries.flatMap { type -> type.labels.map { it.lowercase() to type } }.toMap()
        private const val count = "[0-9]{1,5}(?:位用户|个用户|人|次)"
        private val prefix = Regex("^(?:(?:该号码|此号码)?(?:已被|被|已有|已)?$count(?:标记|标注)(?:为|成)?|(?:号码标记|来电标记)[：:])\\s*[：:]?\\s*")
        private val suffix = Regex("\\s*(?:[（(]\\s*(?:$count(?:标记|标注)|[^（）()]{1,10}(?:标记|标注))\\s*[）)]|$count(?:标记|标注))$")
        private val bareSource = Regex("\\s*[（(][^（）()]{1,10}[）)]$")
        // 한국어: 표시 뒤에 신고 건수가 붙는 꼴(「스팸 신고 12건」「광고 3건 신고」)
        private val suffixKo = Regex("\\s*(?:신고\\s*)?[0-9]{1,5}\\s*(?:건|회|명)(?:\\s*신고)?$")

        internal fun fromLabel(text: String, requireMark: Boolean = false): IncomingCallType? {
            if (text.length !in 2..80) return null
            val raw = text.trim()
            var word = raw.replaceFirst(prefix, "")
            repeat(2) {
                word = word.replaceFirst(suffix, "").replaceFirst(suffixKo, "").trim()
                // Once the context is confirmed to be a tag, the trailing parenthesis is treated as source attribution and stripped too (without naming the specific source)
                if (word.contains(Regex("标记|标注"))) word = word.replaceFirst(bareSource, "").trim()
            }
            if (requireMark && word == raw) return null
            word = word.removeSurrounding("“", "”").removeSurrounding("「", "」").removeSurrounding("【", "】")
                .removeSurrounding("\"").trim().removePrefix("疑似").removePrefix("涉嫌")
            return byLabel[word.lowercase()]
        }
    }
}

/** Evidence belongs to one Telecom Call. Disagreement for that call is sticky until it ends. */
internal class IncomingTypeEvidence {
    private var key: String? = null
    private val types = mutableSetOf<IncomingCallType>()

    fun accept(number: String?, displayedNumbers: Set<String>, labels: Set<IncomingCallType>): Boolean {
        val current = CallPolicy.incomingMatchKey(number) ?: return false
        if (displayedNumbers.singleOrNull() != current || labels.isEmpty()) return false
        if (key != null && key != current) return false
        key = current
        return types.addAll(labels)
    }

    fun typeFor(number: String?): IncomingCallType? =
        types.singleOrNull()?.takeIf { key == CallPolicy.incomingMatchKey(number) }
}
