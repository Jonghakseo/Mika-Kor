// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.miniapp.ui

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.wangzan101.mika.R
import com.wangzan101.mika.core.miniapp.FeedDecl
import com.wangzan101.mika.core.miniapp.FeedState
import com.wangzan101.mika.i18n.uiLocale
import com.wangzan101.mika.miniapp.MiniAppFeeds
import com.wangzan101.mika.miniapp.MiniApps
import com.wangzan101.mika.proactive.ListenerComponent
import com.wangzan101.mika.proactive.NoticeListenerService
import com.wangzan101.mika.task.ConfirmationNotifier
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.EmptyNote
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.MikaSwitch
import com.wangzan101.mika.ui.components.SearchField
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.format.TextStyle

/** What goes at the end of a data source row: the switch, or (for a notification source that is off, without notification access) "Turn on notification access". */
enum class FeedControl { Switch, GrantAccess }

/** Without notification access a notification data source can't be turned on, so the button becomes one to grant access; one that is already on still gets a switch, so it can be turned off. */
internal fun feedControl(notification: Boolean, enabled: Boolean, authorized: Boolean): FeedControl =
    if (notification && !enabled && !authorized) FeedControl.GrantAccess else FeedControl.Switch

/** Which apps a notification data source recognizes at this moment: those bound by the user first, otherwise those in the manifest (the same rule as notification dispatch); empty means any app. Empty for other kinds. */
internal fun shownApps(state: FeedState?, feed: FeedDecl): List<String> {
    val on = feed.on.notification ?: return emptyList()
    return state?.apps.orEmpty().ifEmpty { on.apps }
}

/** What the sheet needs: the current version's data sources, the switch state of each, notification access, and the names of the apps involved. */
private class FeedsView(val feeds: List<FeedDecl>, val states: Map<String, FeedState>, val authorized: Boolean, val labels: Map<String, String>)

/**
 * The "Data sources" sheet (design doc §9): one row each with title, kind and timing, and a switch. Tapping a notification row picks which apps' notifications to record;
 * without notification access it can't be turned on, and the end of the row becomes "Turn on notification access" (checked again on returning to the page). Switching happens in the background (scheduling plans, updating the registry), and nothing can be tapped meanwhile.
 */
@Composable
fun MiniAppFeedsSheet(appId: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val mini = remember { MiniApps.get(context) }
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    var resumes by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) resumes++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val view by produceState<FeedsView?>(null, reload, resumes) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val feeds = mini.store.manifest(appId).feeds
                val states = mini.store.entry(appId)?.feeds.orEmpty()
                val pkgs = feeds.flatMap { shownApps(states[it.id], it) }.distinct()
                val authorized = listenerAccess(context)
                FeedsView(feeds, states, authorized, pkgs.associateWith { ConfirmationNotifier.appLabel(context, it) })
            }.getOrNull()
        }
    }
    var busy by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf<FeedDecl?>(null) }

    /** Switching and changing apps both happen in the background; reread afterwards. */
    fun change(block: () -> Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching(block).getOrDefault(false) }
            if (!ok) Toast.makeText(context, R.string.miniapp_feed_enable_failed, Toast.LENGTH_SHORT).show()
            busy = false
            reload++
        }
    }

    MiniAppSheet(stringResource(R.string.miniapp_menu_feeds), "miniapp-feeds", onDismiss) {
        val v = view ?: return@MiniAppSheet
        if (v.feeds.isEmpty()) {
            EmptyNote(stringResource(R.string.miniapp_feeds_empty))
            return@MiniAppSheet
        }
        v.feeds.forEachIndexed { i, f ->
            val state = v.states[f.id]
            val enabled = state?.enabled == true
            val notification = f.on.notification != null
            val apps = shownApps(state, f)
            val c = MikaTheme.colors
            val (detail, detailColor) = when {
                notification && enabled && !v.authorized -> stringResource(R.string.miniapp_feed_no_access) to c.warn
                notification -> stringResource(R.string.miniapp_feed_pick_apps) to c.accent
                else -> null to c.ink3
            }
            ListRow(
                null, f.title, subtitle = describe(f, apps.map { v.labels[it] ?: it }), first = i == 0,
                detail = detail, detailColor = detailColor,
                onClick = if (notification && !busy) ({ picking = f }) else null,
                modifier = Modifier.testTag("miniapp-feed-${f.id}"),
            ) {
                when (feedControl(notification, enabled, v.authorized)) {
                    FeedControl.Switch -> MikaSwitch(
                        enabled,
                        { on ->
                            change {
                                if (on) MiniAppFeeds.enable(context, appId, f.id, state?.apps.orEmpty()).isSuccess
                                else true.also { MiniAppFeeds.disable(context, appId, f.id) }
                            }
                        },
                        Modifier.testTag("miniapp-feed-switch-${f.id}"),
                        enabled = !busy,
                    )
                    FeedControl.GrantAccess -> MikaButton(
                        stringResource(R.string.miniapp_feed_grant), { openListenerSettings(context) },
                        Modifier.testTag("miniapp-feed-grant-${f.id}"), kind = ButtonKind.Tonal, size = ButtonSize.Small,
                    )
                }
            }
        }
    }

    picking?.let { f ->
        val state = view?.states?.get(f.id)
        AppPickerSheet(
            chosen = shownApps(state, f),
            onDismiss = { picking = null },
            onDone = { apps ->
                picking = null
                change {
                    // If it is on, turn it on again (notification sources only update the registry); if it is off, just record it for the next time it is turned on
                    if (state?.enabled == true) MiniAppFeeds.enable(context, appId, f.id, apps).isSuccess
                    else true.also {
                        mini.store.update(appId) { e -> e.copy(feeds = e.feeds + (f.id to (e.feeds[f.id] ?: FeedState()).copy(apps = apps))) }
                    }
                }
            },
        )
    }
}

/** Kind and timing: "Scheduled · daily at 09:00", "Web check · checks every 60 min", "Notifications · from WeChat". */
@Composable
internal fun describe(f: FeedDecl, appLabels: List<String>): String {
    val kind: String
    val detail: String
    val schedule = f.on.schedule
    val web = f.on.webCheck
    when {
        schedule != null -> {
            kind = stringResource(R.string.miniapp_feed_kind_schedule)
            detail = when {
                schedule.dailyAt.isEmpty() -> stringResource(R.string.miniapp_feed_every, schedule.everyMinutes ?: 0)
                schedule.weekdays.isEmpty() -> stringResource(R.string.miniapp_feed_daily, schedule.dailyAt.joinToString(", "))
                else -> stringResource(R.string.miniapp_feed_weekly, days(schedule.weekdays), schedule.dailyAt.joinToString(", "))
            }
        }
        web != null -> {
            kind = stringResource(R.string.miniapp_feed_kind_web)
            detail = stringResource(R.string.miniapp_feed_web_every, web.everyMinutes)
        }
        else -> {
            kind = stringResource(R.string.miniapp_feed_kind_notification)
            detail = if (appLabels.isEmpty()) stringResource(R.string.miniapp_feed_apps_all)
            else stringResource(R.string.miniapp_feed_apps, appLabels.joinToString(", "))
        }
    }
    return "$kind · $detail"
}

/** Days of the week (1..7 for Monday to Sunday) as short names in the UI language. */
private fun days(weekdays: List<Int>): String = weekdays.filter { it in 1..7 }.distinct().sorted()
    .joinToString(", ") { DayOfWeek.of(it).getDisplayName(TextStyle.SHORT, uiLocale()) }

/**
 * Whether Mika has notification access. Asks the notification service directly (the same check as ProactiveRuntime.authorized),
 * not through `MikaApp.proactive`: that would build the Proactive runtime, and just glancing at a sheet shouldn't have that side effect.
 */
private fun listenerAccess(context: Context): Boolean = runCatching {
    context.getSystemService(NotificationManager::class.java)
        .isNotificationListenerAccessGranted(ComponentName(context, NoticeListenerService::class.java))
}.getOrDefault(false)

/**
 * Goes to the system's notification access page. Enables the listener component first: it is disabled by default, and if Proactive was never turned on, Mika isn't listed on that page. Enabling is just one component state change,
 * doesn't read disk, and is done on the thread of the button tap.
 */
private fun openListenerSettings(context: Context) {
    ListenerComponent.enable(context)
    runCatching {
        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** One item in the app picker sheet. */
private class PickApp(val pkg: String, val label: String)

/**
 * Picks which apps' notifications to record: apps that can be opened on the phone (plus those already picked), sorted by name, searchable; tap one to check or uncheck it;
 * "Any app" clears the selection (back to the manifest's apps when the manifest names some). Takes effect only on "Done". The app list is read in the background.
 */
@Composable
private fun AppPickerSheet(chosen: List<String>, onDismiss: () -> Unit, onDone: (List<String>) -> Unit) {
    val context = LocalContext.current
    var picked by remember { mutableStateOf(chosen) }
    var query by remember { mutableStateOf("") }
    val apps by produceState<List<PickApp>?>(null) {
        value = withContext(Dispatchers.IO) { runCatching { launcherApps(context, chosen) }.getOrDefault(emptyList()) }
    }
    MiniAppSheet(stringResource(R.string.miniapp_feed_apps_title), "miniapp-feed-apps", onDismiss) {
        val c = MikaTheme.colors
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            SearchField(query, { query = it }, stringResource(R.string.search), onClear = { query = "" })
        }
        ListRow(
            null, stringResource(R.string.miniapp_feed_apps_any), first = true,
            onClick = { picked = emptyList() }, modifier = Modifier.testTag("miniapp-feed-apps-any"),
        ) {
            if (picked.isEmpty()) Icon(MikaIcons.Check, null, Modifier.size(20.dp), tint = c.accent)
        }
        val q = query.trim()
        apps.orEmpty().filter { q.isEmpty() || it.label.contains(q, ignoreCase = true) || it.pkg.contains(q, ignoreCase = true) }.forEach { a ->
            val on = a.pkg in picked
            ListRow(
                null, a.label, subtitle = a.pkg,
                onClick = { picked = if (on) picked - a.pkg else picked + a.pkg },
                modifier = Modifier.testTag("miniapp-feed-app-${a.pkg}"),
            ) {
                if (on) Icon(MikaIcons.Check, null, Modifier.size(20.dp), tint = c.accent)
            }
        }
        Box(Modifier.fillMaxWidth().padding(16.dp)) {
            MikaButton(stringResource(R.string.done), { onDone(picked) }, Modifier.fillMaxWidth().testTag("miniapp-feed-apps-done"))
        }
    }
}

/** Apps that can be opened from the home screen (excluding Mika itself) plus those in [chosen], sorted by name. */
private fun launcherApps(context: Context, chosen: List<String>): List<PickApp> {
    val pm = context.packageManager
    val launchable = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .map { it.activityInfo.packageName }
    return (launchable + chosen).distinct().filter { it != context.packageName }
        .map { PickApp(it, ConfirmationNotifier.appLabel(context, it)) }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
}
