// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.memory

import com.wangzan101.mika.core.run.record.Redactor
import java.text.Normalizer
import java.time.DateTimeException
import java.time.LocalDate

/**
 * 记忆与技能草稿的敏感信息关卡:命中就不存。
 * 手机号、地址、生日、家人称呼不在此列——它们是办事常用的事实。
 */
object SensitiveFilter {
    /** 한국어 키워드. 「비번」은 비밀번호의 준말이다. */
    private const val KO_KEYWORDS = "비밀번호|비번|패스워드|암호|인증\\s?번호|인증\\s?코드|보안\\s?코드|확인\\s?코드|핀\\s?번호"
    private const val KEYWORDS =
        "支付密码|密码|口令|验证码|校验码|动态码|安全码|安全问题|$KO_KEYWORDS|" +
            "(?<![A-Za-z])(?:password|passcode|passwd|cvv|cvc|verification code|security code|security question|one-time code)(?![A-Za-z])"
    // 这两个词太短,常见于普通英文(pinned、hotpot),只在后面跟数字时才算
    private const val DIGIT_KEYWORDS = "(?<![A-Za-z])(?:pin|otp)(?![A-Za-z])"
    private const val GAP = "[\\s:：=,，是为叫]{0,4}(?:(?:is|was|are)\\s+)?"
    private const val OWNER = "\\s*(?:就是|是|为)(?:我的|我|用户的)?\\s*"
    // 关键词和密码之间包着一层的引号
    private const val OPEN_QUOTE = "[\"'“‘「『]"
    private const val CLOSE_QUOTE = "[\"'”’」』]"
    // 密码里的符号:ASCII 可见字符,除字母、数字和引号(撇号是英文缩写 don't / can't 的一部分,不算)
    private const val SYMBOL = "[!#-&(-/:-@\\[-`{-~]"
    /**
     * 带符号的一段密码:字母或数字开头,夹着符号,字母数字合计至少 4 个、至少 1 个字母(P@ssw0rd、Abc@1234、my_pass123)。
     * 不以字母数字开头的不算（`$DB_PASSWORD`、`<your-password>` 是变量和占位符）;没有字母的不算(「密码为 12-32 位」)。
     * 各项都用前瞻看,本体只认开头那一个字母数字。
     */
    private const val SYMBOL_SECRET =
        "(?=(?:$SYMBOL*[A-Za-z0-9]){4})(?=[A-Za-z0-9$SYMBOL]*[A-Za-z])[A-Za-z0-9](?=[A-Za-z0-9]*$SYMBOL)"

    /**
     * 한국어는 키워드와 값 사이에 조사가 끼어든다(「비밀번호는 abcd1234」「1234가 내 비밀번호」).
     * 조사 뒤에는 보통 말도 많이 오므로(「비밀번호는 iCloud 키체인에 있다」) 숫자가 하나라도 섞인 값만 인정한다.
     */
    private const val KO_PARTICLE = "\\s?(?:은|는|이|가|을|를|로)\\s{0,2}"
    private const val KO_OWNER = "\\s?(?:이|가|은|는)\\s?(?:내|제|나의|저의|우리\\s?집|우리)?\\s?"
    private const val WITH_DIGIT = "(?=[A-Za-z0-9]*[0-9])[A-Za-z0-9]{4,}"

    // 关键词与 4 位以上数字/字母串之间只允许很短的连接(「是」「:」「 is 」),免得一句普通话里的数字被误判
    private val KEYWORD_RULES = listOf(
        Regex("(?:$KEYWORDS)$GAP[A-Za-z0-9]{4,}", RegexOption.IGNORE_CASE),
        Regex("(?<![A-Za-z0-9])[A-Za-z0-9]{4,}$OWNER(?:$KEYWORDS)", RegexOption.IGNORE_CASE),
        Regex("$DIGIT_KEYWORDS$GAP[0-9]{4,}", RegexOption.IGNORE_CASE),
        Regex("(?<![A-Za-z0-9])[0-9]{4,}$OWNER$DIGIT_KEYWORDS", RegexOption.IGNORE_CASE),
        // 包在引号里的、带符号的密码:上面前两条只认紧跟关键词的连续字母数字,这两种写法漏过去
        Regex("(?:$KEYWORDS)$GAP$OPEN_QUOTE[A-Za-z0-9]{4,}", RegexOption.IGNORE_CASE),
        Regex("(?<![A-Za-z0-9])[A-Za-z0-9]{4,}$CLOSE_QUOTE$OWNER(?:$KEYWORDS)", RegexOption.IGNORE_CASE),
        Regex("(?:$KEYWORDS)$GAP$OPEN_QUOTE?$SYMBOL_SECRET", RegexOption.IGNORE_CASE),
        Regex("(?<![A-Za-z0-9])(?=(?:$SYMBOL*[A-Za-z0-9]){4})(?=[A-Za-z0-9$SYMBOL]*[A-Za-z])[A-Za-z0-9](?:[A-Za-z0-9]*$SYMBOL)+[A-Za-z0-9$SYMBOL]*$CLOSE_QUOTE?$OWNER(?:$KEYWORDS)", RegexOption.IGNORE_CASE),
        // 한국어: 조사를 사이에 둔 두 어순과, 기호가 섞인 비밀번호
        Regex("(?:$KO_KEYWORDS)$KO_PARTICLE$OPEN_QUOTE?$WITH_DIGIT", RegexOption.IGNORE_CASE),
        Regex("(?<![A-Za-z0-9])$WITH_DIGIT$CLOSE_QUOTE?$KO_OWNER(?:$KO_KEYWORDS)", RegexOption.IGNORE_CASE),
        Regex("(?:$KO_KEYWORDS)$KO_PARTICLE$OPEN_QUOTE?$SYMBOL_SECRET", RegexOption.IGNORE_CASE),
    )
    private val ID_NUMBER = Regex("(?<![0-9])[1-9][0-9]{16}[0-9Xx](?![0-9A-Za-z])")
    // 数字之间允许单个空格或连字符(卡号常分组书写)
    private val CARD_LIKE = Regex("(?<![0-9])[0-9](?:[ -]?[0-9]){12,18}(?![0-9])")
    private val SPACES = Regex("\\s+")
    private val ID_WEIGHTS = intArrayOf(7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2)
    private const val ID_CHECK = "10X98765432"

    /**
     * 주민등록번호·외국인등록번호: 생년월일 6자리 + 성별 자리(1–8)로 시작하는 7자리.
     * 하이픈이 있으면 생년월일만 맞아도 인정한다. 2020년 10월 이후 발급분은 뒷자리가 임의 번호라 검증 자리가 맞지 않을 수 있다.
     * 하이픈 없이 13자리가 붙어 있으면 주문번호와 가르기 위해 검증 자리까지 맞아야 한다. 「주민번호」라고 적혀 있으면 검증 자리를 보지 않는다.
     */
    private val KR_ID_HYPHEN = Regex("(?<![0-9])([0-9]{6})\\s?-\\s?([1-8][0-9]{6})(?![0-9])")
    private val KR_ID_PLAIN = Regex("(?<![0-9])([0-9]{6})([1-8][0-9]{6})(?![0-9])")
    private val KR_ID_LABELED = Regex("(?:주민\\s?(?:등록)?\\s?번호|외국인\\s?등록\\s?번호)[\\s:：=은는이가]{0,4}([0-9]{6})\\s?-?\\s?([1-8][0-9]{6})(?![0-9])")
    private val KR_ID_WEIGHTS = intArrayOf(2, 3, 4, 5, 6, 7, 8, 9, 2, 3, 4, 5)

    /** 命中的类别名(`api_key`|`id_number`|`card_number`|`password`);未命中 null。 */
    fun hit(text: String): String? {
        // 全角数字字母、兼容字符先统一;关键词规则再对去掉空白的文本查一遍(「验证码 1 2 3 4」)
        val t = Normalizer.normalize(text, Normalizer.Form.NFKC)
        val compact = SPACES.replace(t, "")
        return when {
            Redactor.text(t) != t -> "api_key"
            ID_NUMBER.findAll(t).any { validId(it.value) } || koreanId(t) -> "id_number"
            CARD_LIKE.findAll(t).any { luhn(it.value.filter(Char::isDigit)) } -> "card_number"
            KEYWORD_RULES.any { it.containsMatchIn(t) || it.containsMatchIn(compact) } -> "password"
            else -> null
        }
    }

    /** 出生日期段是真实日期,末位符合 ISO 7064 MOD 11-2。 */
    private fun validId(id: String): Boolean {
        val birth = try {
            LocalDate.of(id.substring(6, 10).toInt(), id.substring(10, 12).toInt(), id.substring(12, 14).toInt())
        } catch (e: DateTimeException) {
            return false
        }
        if (birth.year < 1900) return false
        val sum = (0 until 17).sumOf { (id[it] - '0') * ID_WEIGHTS[it] }
        return ID_CHECK[sum % 11] == id[17].uppercaseChar()
    }

    private fun koreanId(t: String): Boolean {
        fun parts(m: MatchResult) = m.groupValues[1] to m.groupValues[2]
        return KR_ID_LABELED.findAll(t).any { parts(it).let { (a, b) -> koreanBirth(a, b) } } ||
            KR_ID_HYPHEN.findAll(t).any { parts(it).let { (a, b) -> koreanBirth(a, b) } } ||
            KR_ID_PLAIN.findAll(t).any { parts(it).let { (a, b) -> koreanBirth(a, b) && koreanCheckDigit(a + b) } }
    }

    /** 앞 6자리가 실제 날짜다. 세기는 뒷자리 첫 숫자로 정한다(1·2·5·6은 1900년대, 3·4·7·8은 2000년대). */
    private fun koreanBirth(front: String, back: String): Boolean {
        val century = if (back[0] in "1256") 1900 else 2000
        return try {
            LocalDate.of(century + front.substring(0, 2).toInt(), front.substring(2, 4).toInt(), front.substring(4, 6).toInt())
            true
        } catch (e: DateTimeException) {
            false
        }
    }

    private fun koreanCheckDigit(id: String): Boolean {
        val sum = (0 until 12).sumOf { (id[it] - '0') * KR_ID_WEIGHTS[it] }
        return (11 - sum % 11) % 10 == id[12] - '0'
    }

    private fun luhn(digits: String): Boolean {
        if (digits.length !in 13..19) return false
        var sum = 0
        digits.reversed().forEachIndexed { i, c ->
            var d = c - '0'
            if (i % 2 == 1) { d *= 2; if (d > 9) d -= 9 }
            sum += d
        }
        return sum % 10 == 0
    }
}
