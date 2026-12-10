// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.i18n

import android.content.res.Resources
import com.wangzan101.mika.R
import java.util.Locale
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes

/**
 * Where UI text comes from. In the app it is Android resources in the app language ([ResourceTexts]); in JVM unit tests it is replaced with an implementation that reads the resource files directly.
 * In Compose, use stringResource as usual where you can; this is for code that computes text outside the UI (status text, notifications, services, floating capsule data).
 */
interface UiTexts {
    fun string(@StringRes id: Int, args: Array<out Any?>): String
    fun plural(@PluralsRes id: Int, count: Int, args: Array<out Any?>): String
}

/** The [UiTexts] the process uses at this moment: installed at app startup. */
object UiText {
    @Volatile
    var source: UiTexts? = null

    internal fun require(): UiTexts = source ?: error("UiText.source is not installed")
}

/** Gets one UI string; with [args], fills them in by format (same as Resources.getString). */
fun tr(@StringRes id: Int, vararg args: Any?): String = UiText.require().string(id, args)

/** Gets a UI string that varies with quantity; without [args], [count] is filled in as the only argument. */
fun trPlural(@PluralsRes id: Int, count: Int, vararg args: Any?): String = UiText.require().plural(id, count, args)

/** Android resource implementation; [resources] is fetched each time, so it follows a language change. */
class ResourceTexts(private val resources: () -> Resources) : UiTexts {
    override fun string(id: Int, args: Array<out Any?>): String =
        if (args.isEmpty()) resources().getString(id) else resources().getString(id, *args)

    override fun plural(id: Int, count: Int, args: Array<out Any?>): String =
        resources().getQuantityString(id, count, *(if (args.isEmpty()) arrayOf(count) else args))
}

/** The Locale for the UI language: weekday and month names are written in it. */
fun uiLocale(): Locale = Locale.forLanguageTag(tr(R.string.ui_locale))
