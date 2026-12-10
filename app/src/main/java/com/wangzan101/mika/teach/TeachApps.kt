// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.teach

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import com.wangzan101.mika.task.ConfirmationNotifier

/**
 * Identify the home screen launcher and default browser by system intents, without recognizing brands or hard-coding package names.
 * If any step can't be looked up, return an empty set / fallback package name: folding therefore fails open and does not wrongly delete steps.
 */
internal object TeachApps {
    fun launchers(context: Context): Set<String> = runCatching {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        context.packageManager.queryIntentActivities(home, 0).map { it.activityInfo.packageName }.toSet()
    }.getOrDefault(emptySet())

    fun defaultBrowsers(context: Context): Set<String> = runCatching {
        val view = Intent(Intent.ACTION_VIEW).apply { data = Uri.parse("http://") }
        context.packageManager.queryIntentActivities(view, PackageManager.MATCH_DEFAULT_ONLY)
            .map { it.activityInfo.packageName }.toSet()
    }.getOrDefault(emptySet())

    fun label(context: Context, packageName: String): String =
        runCatching { ConfirmationNotifier.appLabel(context, packageName) }.getOrDefault(packageName)
}
