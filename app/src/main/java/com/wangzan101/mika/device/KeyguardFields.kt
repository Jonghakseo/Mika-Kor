// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.device

import com.wangzan101.mika.core.device.CredentialKind

/**
 * General rule: only accept input fields with the password flag in SystemUI; edit fields are told apart by input type as PIN (numeric) or password (non-numeric).
 * The stock Android lock screen draws its own PIN field (`pinEntry` / `PasswordTextView`); whether or not it declares editable, only this set of stock names is recognized as PIN.
 * When an edit field declares no input type (TYPE_NULL, the page draws its own keyboard), check whether the same window has a complete set of 0-9 digit keys: if so it is a PIN page, otherwise a password page.
 * All other non-editable controls and SIM PIN are rejected; when not sure, nothing is typed.
 */
internal object KeyguardFields {
    fun matches(kind: CredentialKind, id: String, className: String, password: Boolean, editable: Boolean, numeric: Boolean,
        untyped: Boolean = false, digitPad: Boolean = false): Boolean {
        if (!password || !id.startsWith("com.android.systemui:id/") || "sim" in id.lowercase()) return false
        val pinView = id == "com.android.systemui:id/pinEntry" &&
            (className == "com.android.keyguard.PasswordTextView" || digitPad && (editable || untyped))
        val pinField = numeric || untyped && digitPad
        return when (kind) {
            CredentialKind.Pin -> pinView || editable && pinField
            // On some systems the stock PIN field reports editable but not a numeric type; it is still only a PIN field and must not match both kinds.
            CredentialKind.Password -> editable && !pinField && !pinView
        }
    }

    /** When a control's text or description is a single digit (optionally with letters, like "2 ABC"), return that digit; used to recognize number pad keys. */
    fun digitKey(text: String?, description: String?): Char? =
        listOfNotNull(text, description).firstNotNullOfOrNull { s ->
            s.trim().takeIf { it.isNotEmpty() && it[0] in '0'..'9' && (it.length == 1 || !it[1].isLetterOrDigit()) }?.get(0)
        }

    /** It counts as a number pad only when 0-9 all have keys. */
    fun isDigitPad(keys: Set<Char>): Boolean = ('0'..'9').all { it in keys }
}
