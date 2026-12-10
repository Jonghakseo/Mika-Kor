// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.AlarmClock
import android.provider.MediaStore
import com.wangzan101.mika.core.learn.knowledge.AppKind
import com.wangzan101.mika.core.learn.knowledge.AppKindLookup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Ask the system which apps on this phone handle a given kind: standard app categories, and apps that can take this kind of action.
 * No vendor package names are written here; the phone decides. Which packages are visible is set by the `<queries>` in the manifest that lists launchable apps.
 */
class SystemAppKinds(private val context: Context) : AppKindLookup {
    override suspend fun holders(kind: AppKind): List<String> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        fun main(category: String) = Intent(Intent.ACTION_MAIN).addCategory(category)
        val intents = when (kind) {
            AppKind.CALCULATOR -> listOf(main(Intent.CATEGORY_APP_CALCULATOR))
            AppKind.CALENDAR -> listOf(main(Intent.CATEGORY_APP_CALENDAR))
            AppKind.CAMERA -> listOf(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
            AppKind.CLOCK -> listOf(Intent(AlarmClock.ACTION_SHOW_ALARMS))
            AppKind.GALLERY -> listOf(main(Intent.CATEGORY_APP_GALLERY))
            AppKind.CONTACTS -> listOf(main(Intent.CATEGORY_APP_CONTACTS))
            AppKind.DIALER -> listOf(Intent(Intent.ACTION_DIAL))
            AppKind.MESSAGES -> listOf(main(Intent.CATEGORY_APP_MESSAGING))
            AppKind.EMAIL -> listOf(main(Intent.CATEGORY_APP_EMAIL))
            AppKind.BROWSER -> listOf(main(Intent.CATEGORY_APP_BROWSER))
            AppKind.MAPS -> listOf(main(Intent.CATEGORY_APP_MAPS))
            AppKind.MUSIC -> listOf(main(Intent.CATEGORY_APP_MUSIC))
            AppKind.FILES -> if (Build.VERSION.SDK_INT >= 29) listOf(main(Intent.CATEGORY_APP_FILES)) else emptyList()
            AppKind.WEATHER -> if (Build.VERSION.SDK_INT >= 31) listOf(main(Intent.CATEGORY_APP_WEATHER)) else emptyList()
            AppKind.RECORDER -> listOf(Intent(MediaStore.Audio.Media.RECORD_SOUND_ACTION))
            // Notes only has a role (ROLE_NOTES), and a normal app can't check whether another app holds it: leave it to the display name layer
            AppKind.NOTES -> emptyList()
        }
        val byIntent = intents.flatMap { i -> runCatching { pm.queryIntentActivities(i, 0).map { it.activityInfo.packageName } }.getOrDefault(emptyList()) }
        byIntent.distinct()
    }
}
