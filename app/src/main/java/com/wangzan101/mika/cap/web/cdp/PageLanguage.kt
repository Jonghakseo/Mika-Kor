// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.web.cdp

import com.wangzan101.mika.i18n.AppLanguage
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale

/**
 * Which language web pages are requested in. When the user picked a UI language in Mika, web pages ask for that one too (the Accept-Language request header,
 * and the engine makes navigator.language(s) follow it); when following the system nothing changes, and the engine sends the list the system gives.
 * Set through acceptLanguage of `Emulation.setUserAgentOverride`: on desktop it is added to the desktop identity ([withLanguage]);
 * on mobile it is replaced by an override that copies the default mobile identity and only adds the language ([mobileOverride]); UA and UA-CH stay the same.
 * JS Intl formatting is not changed (`Emulation.setLocaleOverride` is one per renderer process, tabs would fight over it, and one tab disconnecting clears it), so it follows the system.
 */
object PageLanguage {
    /**
     * Language list for a language tag (already filled in, such as en-Latn-US): with a region it is written as "language-region,language",
     * the script is left out (many websites only recognize "language-region"); without a region only the language is written. No other languages are appended.
     * Only the list, no q values: the engine sets navigator.languages from this list and adds q values to the request header item by item itself, so writing them would duplicate.
     * Android's Locale gives old codes for a few languages such as Indonesian (in), while websites recognize the current code (id); convert before writing.
     */
    fun acceptLanguage(tag: String): String {
        val l = Locale.forLanguageTag(tag)
        val lang = AppLanguage.modernCode(l.language.ifEmpty { return tag })
        return if (l.country.isEmpty()) lang else "$lang-${l.country},$lang"
    }

    /** Add the language to a UA override; returned unchanged when [acceptLanguage] is null (following the system). */
    fun withLanguage(override: JsonObject, acceptLanguage: String?): JsonObject =
        if (acceptLanguage == null) override else JsonObject(override + ("acceptLanguage" to JsonPrimitive(acceptLanguage)))

    /**
     * Mobile `Emulation.setUserAgentOverride` parameters. When following the system it is an empty UA, which clears the override and goes back to the default identity in the WebView settings;
     * with a chosen language it copies the default identity: [defaultUa] is the WebView's default UA, [metadata] is the default UA-CH taken before the settings changed (in CDP form).
     * When the system cannot give the default UA-CH (old WebView) only the UA is sent, and the UA-CH the page reads may then be incomplete.
     */
    fun mobileOverride(defaultUa: String, metadata: JsonObject?, acceptLanguage: String?): JsonObject = buildJsonObject {
        if (acceptLanguage == null || defaultUa.isEmpty()) {
            put("userAgent", "")
            return@buildJsonObject
        }
        put("userAgent", defaultUa)
        put("acceptLanguage", acceptLanguage)
        metadata?.let { put("userAgentMetadata", it) }
    }
}
