// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat

import android.content.Context
import android.util.Log
import android.widget.Toast
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.core.screen.user.CapturedScreen
import com.wangzan101.mika.core.screen.user.UserScreenMessage
import com.wangzan101.mika.i18n.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Sends a screen captured by the user together with a note, shared by the floating capsule and the default digital assistant: first check whether the app on that screen still allows sharing, store it in the conversation this message is going to
 * ([conversationId] is only read at this point; a new conversation gets its ID right then), check again after storing, and turn it into a message with a screen ([UserScreenMessage]) handed to [submit].
 * If sharing is no longer allowed, show a notice and call [onExpired]; if it can't be stored, nothing is sent. Call on the main thread; [scope] is on the main thread too.
 */
object UserScreenSend {
    private const val TAG = "MikaUserScreenSend"

    fun send(
        context: Context,
        scope: CoroutineScope,
        shot: CapturedScreen,
        words: String,
        conversationId: () -> String,
        onExpired: () -> Unit,
        submit: (text: String, conversationId: String) -> Unit,
    ) {
        val app = context.applicationContext as MikaApp
        val access = app.appAccess.current()
        if (shot.sourcePackages.isEmpty() || shot.sourcePackages.any { !access.canShare(it) }) {
            expired(context, onExpired)
            return
        }
        val id = conversationId()
        scope.launch {
            val saved = runCatching { app.userScreens.save(id, shot) }
                .onFailure { Log.w(TAG, "could not save the screen", it) }.getOrNull() ?: return@launch
            val latest = app.appAccess.current()
            if (shot.sourcePackages.any { !latest.canShare(it) }) {
                expired(context, onExpired)
                return@launch
            }
            submit(UserScreenMessage.compose(saved.id, words), id)
        }
    }

    private fun expired(context: Context, onExpired: () -> Unit) {
        onExpired()
        Toast.makeText(context, tr(R.string.appaccess_share_expired), Toast.LENGTH_SHORT).show()
    }
}
