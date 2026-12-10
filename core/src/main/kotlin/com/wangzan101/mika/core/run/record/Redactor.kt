// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.run.record

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import com.wangzan101.mika.core.tool.Verb

/**
 * Redaction of run records: text typed into password fields and strings that look like API keys are always recorded as `***`.
 * When a caller isn't sure whether the target is a password field, it should treat it as one (better to record less).
 */
object Redactor {
    const val MASK = "***"

    private val SK_KEY = Regex("""\bsk-[A-Za-z0-9_\-]{16,}""")
    private val BEARER = Regex("""\bBearer\s+[A-Za-z0-9._~+/=\-]{8,}""")
    private val GOOGLE_KEY = Regex("""\bAIza[0-9A-Za-z_\-]{30,}""")
    /** Google's new-format auth key: starts with `AQ.`, followed by a long run of base64url characters. */
    private val GOOGLE_AUTH_KEY = Regex("""\bAQ\.[0-9A-Za-z_\-]{20,}""")
    private val GITHUB_TOKEN = Regex("""\bgh[pousr]_[A-Za-z0-9]{20,}""")

    /** [secretField]: the port reported that the target of this input is a password field. */
    /** [verb]: the action performed by the called tool (null for unknown tools). */
    fun args(verb: Verb?, argsJson: String, secretField: Boolean): String {
        if (verb == Verb.MemorySave || verb == Verb.MemoryEdit) return maskFields(argsJson, MEMORY_ARGS)
        if (verb == Verb.Script) return script(argsJson)
        if (verb == Verb.PhoneCommand) return maskFields(argsJson, setOf("command"))
        // The text used to filter when reading notifications is mostly names of people and conversations from notifications: like the notification text read, it isn't recorded
        if (verb == Verb.NoticesRead) return maskFields(argsJson, setOf("query"))
        if (verb == Verb.PhoneRun) return phoneRun(argsJson)
        if (verb != Verb.TypeText || !secretField) return text(argsJson)
        val o = try {
            Json.parseToJsonElement(argsJson) as? JsonObject
        } catch (e: SerializationException) {
            null
        } ?: return MASK // If it can't be parsed, record none of it; better to lose information
        val masked = if ("text" in o) JsonObject(o + ("text" to JsonPrimitive(MASK))) else o
        return text(masked.toString())
    }

    /** Input in conditional phone commands may be a password, so the whole thing is masked by field. */
    private fun phoneRun(argsJson: String): String {
        val o = try { Json.parseToJsonElement(argsJson) as? JsonObject } catch (e: SerializationException) { null } ?: return MASK
        val commands = o["commands"] as? JsonArray ?: return text(argsJson)
        val hidden = JsonArray(commands.map { command ->
            val item = command as? JsonObject ?: return@map command
            if ("text" !in item || item["op"] != JsonPrimitive("type")) item
            else JsonObject(item + ("text" to JsonPrimitive(MASK)))
        })
        return text(JsonObject(o + ("commands" to hidden)).toString())
    }

    /**
     * web_script source: text to be typed in a script can be written in any form (passed to mika.type, stored in a variable first, concatenated),
     * and as with type_text it isn't known whether the target is a password field, so it is always treated as one: every string literal in the source is masked, keeping only the quote type (template strings keep the positions of `${…}`).
     */
    private fun script(argsJson: String): String {
        val o = try { Json.parseToJsonElement(argsJson) as? JsonObject } catch (e: SerializationException) { null } ?: return MASK
        val code = (o["code"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return text(argsJson)
        val masked = STRING_LITERAL.replace(code) { m ->
            val q = m.value.first()
            val body = m.value.substring(1, m.value.length - 1)
            if (body.isEmpty()) m.value
            else if (q == '`') "`" + TEMPLATE_HOLE.findAll(body).joinToString("") { h -> MASK + STRING_LITERAL.replace(h.value) { "'$MASK'" } } + MASK + "`"
            else "$q$MASK$q"
        }
        return text(JsonObject(o + ("code" to JsonPrimitive(masked))).toString())
    }

    private val NOTICE_TEXT_FIELDS = setOf("chat", "sender", "text")

    /** Before tool results go into the run record: the contents of memories and the notes the user wrote when handing back are not recorded (IDs and kinds are). */
    fun result(verb: Verb?, content: JsonObject): JsonObject = when (verb) {
        Verb.MemorySearch -> (content["memories"] as? JsonArray)?.let { arr ->
            JsonObject(content + ("memories" to JsonArray(arr.map { m ->
                (m as? JsonObject)?.let { if ("content" in it) JsonObject(it + ("content" to JsonPrimitive(MASK))) else it } ?: JsonPrimitive(MASK)
            })))
        } ?: content
        // Notification text read and sentences written from it don't go into the run record (this phone keeps it only two days, and the record must not be a way to keep it longer): time, app and counts are recorded
        Verb.NoticesRead -> JsonObject(content.mapValues { (k, v) ->
            if ((k == "items" || k == "notes") && v is JsonArray) JsonArray(v.map { item ->
                (item as? JsonObject)?.let { o -> JsonObject(o.mapValues { (f, x) -> if (f in NOTICE_TEXT_FIELDS) JsonPrimitive(MASK) else x }) } ?: JsonPrimitive(MASK)
            }) else v
        })
        // The content of a notification-reminder turn (marked notice by history_read) is another app's notification text: like what notices_read reads, it doesn't go into the run record
        // (turn number, state and time are recorded). Without masking, looking back at that turn during a task would leave the notification text in an exportable record
        Verb.HistoryRead -> noticeOutcomeMasked(content).let { top ->
            (top["turns"] as? JsonArray)?.let { arr ->
                JsonObject(top + ("turns" to JsonArray(arr.map { t -> (t as? JsonObject)?.let(::noticeOutcomeMasked) ?: t })))
            } ?: top
        }
        Verb.HandToUser -> if ("userNote" in content) JsonObject(content + ("userNote" to JsonPrimitive(MASK))) else content
        Verb.PhoneCommand -> if ("output" in content) JsonObject(content + ("output" to JsonPrimitive(MASK))) else content
        else -> content
    }

    private fun noticeOutcomeMasked(o: JsonObject): JsonObject =
        if ((o["notice"] as? JsonPrimitive)?.booleanOrNull == true && "outcome" in o) JsonObject(o + ("outcome" to JsonPrimitive(MASK))) else o

    private fun maskFields(argsJson: String, fields: Set<String>): String {
        val o = try {
            Json.parseToJsonElement(argsJson) as? JsonObject
        } catch (e: SerializationException) {
            null
        } ?: return MASK
        return text(JsonObject(o.mapValues { (k, v) -> if (k in fields) JsonPrimitive(MASK) else v }).toString())
    }

    private val STRING_LITERAL = Regex("""'(?:\\.|[^'\\])*'|"(?:\\.|[^"\\])*"|`(?:\\.|[^`\\])*`""")
    /** ${…} in template strings: the expression is not a literal, so its position is kept and the text around it is masked. */
    private val TEMPLATE_HOLE = Regex("""\$\{[^}]*\}""")
    private val MEMORY_ARGS = setOf("content", "quote", "keywords")

    /** Words of the one-time code kind. */
    private val CODE_WORD = Regex(
        """验证|校验码|动态码|动态密码|确认码|安全码|短信|口令|(?i:\b(?:code|otp|passcode|pin|2fa)\b)""" +
            // 한국어:「인증」만으로는 너무 넓어(본인인증 완료 뒤의 주문번호까지 가린다) 번호·코드가 붙은 말만 넣는다
            """|인증\s?번호|인증\s?코드|보안\s?코드|확인\s?코드|본인\s?확인|비밀번호|일회용""",
    )
    /** 4–8 digits, optionally separated by single spaces or hyphens ("4 8 2 9 1 3", "482-913"). */
    private val CODE_DIGITS = Regex(
        """(?<![\d.¥$€£])(?<!\d,)(?<![¥$€£] )\d(?:[ \-]?\d){3,7}(?!\d)(?!\.\d)(?!,\d{3}(?!\d))""" +
            // Followed by a unit, a year or a currency it is a quantity, not a code
            """(?!\s*(?:年|元|块|角|分钟|小时|秒|天|月|日|号|次|个|人|件|条|米|公里|千米|克|公斤|千克|斤|吨|度|℃|°|%|‰|[¥$€£]|(?i:km|kg|mb|gb|kb|ms|cm|mm|mah|rmb|usd|cny)\b""" +
            // 한국어 단위는 한 글자라 다음 낱말의 첫 글자와 겹친다(「123456 개인정보」「123456 회원님」): 단위 뒤에 한글이 이어지지 않을 때만 양으로 본다
            """|(?:년|원|개|명|건|회|점|호|장|권|쪽|걸음|포인트|칼로리)(?![가-힣])))""",
    )
    /** At most how many characters between the code and such a word (on either side). */
    private const val CODE_WINDOW = 24

    /**
     * Material for the evidence ledger (screen reading, web pages, command output) goes through this before entering it: besides the keys [text] recognizes, one-time codes are masked too:
     * 4–8 digit numbers with a word like "验证" (verify), "短信" (SMS) or "code" within [CODE_WINDOW] characters before or after. Password field text never enters the screen-reading text in the first place.
     */
    fun evidence(s: String): String {
        val t = text(s)
        val words = CODE_WORD.findAll(t).map { it.range }.toList()
        if (words.isEmpty()) return t
        return CODE_DIGITS.replace(t) { m ->
            val near = words.any { w -> m.range.first - w.last in 1..CODE_WINDOW + 1 || w.first - m.range.last in 1..CODE_WINDOW + 1 }
            if (near) MASK else m.value
        }
    }

    fun text(s: String): String {
        var out = s
        for (re in listOf(SK_KEY, GOOGLE_KEY, GOOGLE_AUTH_KEY, GITHUB_TOKEN)) out = re.replace(out, MASK)
        return BEARER.replace(out, "Bearer $MASK")
    }

    // ---------- Web page network data ----------

    data class Network(val url: String?, val body: String?, val headers: Map<String, String>?)

    /**
     * Web page network data (URL, response body, headers) always goes through this before leaving the network record: what goes to the model, into check evidence and into the run record is the same copy.
     * Values of query parameters, JSON/form fields and headers whose names look like credentials are recorded as `***` (judged by word: author and keyword don't count);
     * code and state in OAuth redirects are masked as well; JWTs, long mixed strings (upper and lower case letters plus digits) and keys [text] recognizes are masked too.
     */
    fun network(url: String? = null, body: String? = null, headers: Map<String, String>? = null): Network = Network(
        url = url?.let { values(maskUrl(it), slash = false) },
        body = body?.let { values(maskBody(it), slash = true) },
        headers = headers?.mapValues { (k, v) -> if (secretName(k)) MASK else values(v, slash = true) },
    )

    /**
     * Data read from the page by read scripts and site commands (JSON): the same rules as network response bodies (fields with credential names, JWTs, long mixed strings, keys),
     * except that long strings are not matched across slashes (results often contain URLs, and each path segment is looked at separately).
     */
    fun pageData(s: String): String = values(maskBody(s), slash = false)

    private val SECRET_WORDS = setOf(
        "token", "tokens", "secret", "password", "passwd", "pwd", "passcode", "session", "sessionid", "sessid", "sid",
        "auth", "authorization", "csrf", "xsrf", "signature", "sig", "otp", "cookie", "credential", "credentials",
        "apikey", "jwt", "bearer", "pin", "privatekey",
    )
    private val SECRET_COMPOUNDS = setOf("apikey", "accesskey", "secretkey", "privatekey", "clientsecret", "sessionkey", "authkey")
    private val CASE_BOUNDARY = Regex("(?<=[a-z0-9])(?=[A-Z])")
    private val WORD_SPLIT = Regex("[^A-Za-z0-9]+")

    /** After splitting the name into words (camel case, underscores, hyphens), one of them looks like a credential. */
    internal fun secretName(name: String): Boolean {
        val words = name.split(WORD_SPLIT).flatMap { it.split(CASE_BOUNDARY) }.map { it.lowercase() }.filter { it.isNotEmpty() }
        return words.any { it in SECRET_WORDS } || words.joinToString("") in SECRET_COMPOUNDS
    }

    private val OAUTH_MARKERS = setOf("state", "redirect_uri", "client_id", "code_verifier")
    private val OAUTH_RESULTS = setOf("code", "state")

    /** a=b&c=d in a query string or fragment: values with credential names are masked; for ones that look like an OAuth redirect (with state etc., and carrying code or a credential), code and state are masked too. [bareKey]: a lone key also counts as a credential. */
    private fun maskParams(q: String, bareKey: Boolean): String {
        val parts = q.split('&')
        val names = parts.map { it.substringBefore('=').lowercase() }
        val oauth = names.any { it in OAUTH_MARKERS } && (names.contains("code") || names.any { secretName(it) })
        return parts.joinToString("&") { p ->
            val eq = p.indexOf('=')
            if (eq <= 0) return@joinToString p
            val name = p.substring(0, eq)
            val n = name.lowercase()
            val hide = secretName(name) || (bareKey && n == "key") || (oauth && n in OAUTH_RESULTS)
            if (hide) "$name=$MASK" else p
        }
    }

    private fun maskUrl(u: String): String {
        val hash = u.indexOf('#')
        val beforeHash = if (hash >= 0) u.substring(0, hash) else u
        val fragment = if (hash >= 0) u.substring(hash + 1) else null
        val q = beforeHash.indexOf('?')
        val base = if (q >= 0) beforeHash.substring(0, q + 1) + maskParams(beforeHash.substring(q + 1), bareKey = true) else beforeHash
        return if (fragment == null) base else base + "#" + if ('=' in fragment) maskParams(fragment, bareKey = true) else fragment
    }

    private val JSON_PAIR = Regex(""""((?:[^"\\]|\\.){1,100})"(\s*:\s*)("(?:[^"\\]|\\.)*"|-?\d[\d.eE+\-]*|true|false|null)""")
    private val FORM = Regex("""^[^\s{}\[\]"<>]+=[^\s]*$""")

    private fun maskBody(b: String): String {
        if (FORM.matches(b)) return maskParams(b, bareKey = false)
        return JSON_PAIR.replace(b) { m ->
            if (secretName(m.groupValues[1])) "\"${m.groupValues[1]}\"${m.groupValues[2]}\"$MASK\"" else m.value
        }
    }

    private val JWT = Regex("""\beyJ[A-Za-z0-9_\-]{8,}\.[A-Za-z0-9_\-]{8,}\.[A-Za-z0-9_\-]{8,}""")
    private val LONG_WITH_SLASH = Regex("""[A-Za-z0-9_\-+/=]{32,}""")
    private val LONG = Regex("""[A-Za-z0-9_\-+=]{32,}""")

    /** JWTs, long mixed strings and keys of known formats in a value. In URLs they are not matched across slashes (each path segment is looked at separately). */
    private fun values(s: String, slash: Boolean): String {
        var out = JWT.replace(s, MASK)
        out = (if (slash) LONG_WITH_SLASH else LONG).replace(out) { m ->
            val v = m.value
            if (v.any(Char::isUpperCase) && v.any(Char::isLowerCase) && v.any(Char::isDigit)) MASK else v
        }
        return text(out)
    }
}
