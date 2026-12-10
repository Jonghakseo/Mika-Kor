// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.export

import com.wangzan101.mika.core.run.record.Redactor

/**
 * Redaction before export. Secret-like patterns are always handled with the run record rules ([Redactor.text]);
 * phone numbers, emails and private paths are only handled when the user picks [RedactionLevel.SecretsAndPii], so that the body is not damaged by default.
 */
object ExportRedactor {
    private const val MASK = "***"

    private val EMAIL = Regex("""\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b""")
    private val PHONE_CN = Regex("""(?<!\d)1[3-9]\d{9}(?!\d)""")
    private val PHONE_INTL = Regex("""\+\d[\d ()-]{7,}\d""")
    /** 한국 휴대전화(010 등, 구분자 없어도 인정)와 구분자가 있는 유선·070·050 번호. 1588 같은 대표번호는 개인 정보가 아니라 두었다. */
    private val PHONE_KR_MOBILE = Regex("""(?<!\d)01[016789][-. ]?\d{3,4}[-. ]?\d{4}(?!\d)""")
    private val PHONE_KR_LINE = Regex("""(?<!\d)0(?:2|[3-6]\d|70|50\d)[-. ]\d{3,4}[-. ]\d{4}(?!\d)""")
    private val PRIVATE_PATH = Regex("""(?<![\w])(?:/data/user/\d+/|/storage/emulated/\d+/|/sdcard/)[^\s"'<>]+""")

    fun apply(text: String, level: RedactionLevel): String {
        var out = Redactor.text(text)
        if (level == RedactionLevel.SecretsAndPii) {
            out = EMAIL.replace(out, MASK)
            out = PHONE_CN.replace(out, MASK)
            out = PHONE_INTL.replace(out, MASK)
            out = PHONE_KR_MOBILE.replace(out, MASK)
            out = PHONE_KR_LINE.replace(out, MASK)
            out = PRIVATE_PATH.replace(out, MASK)
        }
        return out
    }
}
