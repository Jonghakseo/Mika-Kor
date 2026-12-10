// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.proactive

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.core.proactive.NoticeHints
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.task.TaskService
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.ListRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The "Worth a look" entry point: the count on the capsule comes from here; tapping the number on the capsule, or that row on the Proactive page, writes those notifications as one message from Mika in a conversation ([openTalk]).
 * Does not call the model and does not trigger the notification's own tap or reply action; what happens after it is written into the conversation (the user replies, a task starts) is the same as in any other conversation.
 */
object NoticeHintList {
    /** The unseen count; 0 while the Proactive switch is off, and Proactive isn't built for it (see [FeatureFlags.proactiveChanges]). No timer, it only follows changes. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun unseenCount(context: Context): Flow<Int> = FeatureFlags.get(context).proactiveChanges().flatMapLatest { on ->
        if (on) (context.applicationContext as MikaApp).proactive.hints.map { it.unseen } else flowOf(0)
    }.distinctUntilChanged()

    /**
     * The user opened the reminders: see [ProactiveRuntime.openHintTalk]. Returns the ID of the reminder conversation (already set as the current conversation); null when there is nothing to open or on error.
     * Only call it where the reminders can be seen (Proactive is on then).
     */
    suspend fun openTalk(context: Context): String? = try {
        (context.applicationContext as MikaApp).proactive.openHintTalk()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "could not open the notice talk: ${e.javaClass.simpleName}")
        null
    }

    private const val TAG = "MikaNoticeHint"
}

/**
 * The row on the Proactive page (the entry point when the capsule can't show reminders: its mode isn't "Always", or the user is inside Mika): "Worth a look (N)",
 * with two numbers below it: how many were seen and how many were handled without being seen; tapping it opens the same reminder conversation, inside Mika.
 */
@Composable
internal fun NoticeHintEntry(state: NoticeHints.State) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    GroupCard {
        ListRow(
            null, stringResource(R.string.notice_hint_entry, state.unseen),
            stringResource(R.string.notice_hint_feedback, state.seenTotal, state.dismissedUnseenTotal),
            first = true,
            onClick = {
                scope.launch {
                    val id = NoticeHintList.openTalk(context) ?: return@launch
                    runCatching { context.startActivity(TaskService.openAppIntent(context, id)) }
                }
            },
        )
    }
}
