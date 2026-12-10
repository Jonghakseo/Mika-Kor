// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.miniapp

import android.app.Notification
import android.content.Context
import android.os.Bundle
import android.service.notification.StatusBarNotification
import android.util.Log
import com.wangzan101.mika.core.miniapp.ActionResult
import com.wangzan101.mika.core.miniapp.FeedDecl
import com.wangzan101.mika.core.miniapp.FeedState
import com.wangzan101.mika.core.miniapp.Feeds
import com.wangzan101.mika.core.miniapp.LocalMiniAppPort
import com.wangzan101.mika.core.miniapp.MiniAppEntry
import com.wangzan101.mika.core.miniapp.MiniAppManifest
import com.wangzan101.mika.core.miniapp.NoticeHit
import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.settings.MikaPause
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.modelFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Dispatch for notification data sources (design doc §9.2): the notification listener hands each notification it receives to this class, and they are handled one by one in the background:
 * pick the notification data sources that are on by package name and regex → get the parameters (named groups; when ai is set and some columns are still missing, the light model extracts once, filling optional ones too) → write through the then action,
 * with the source recorded as `feed:<data source id>`; ask_mika is not allowed.
 *
 * - [apps]: (mini app id, current manifest, registry entry); empty after quitting or when no notification data source is on. Only data sources with [FeedState.enabled] are considered.
 * - [paused]: during "Pause Mika" nothing is written and the model isn't asked; the notification isn't recorded as handled, so the same one arriving after resuming is written as usual.
 * - The same notification (the same key plus the same body) is handled only once; the latest [SEEN_MAX] are remembered, in memory only.
 * - Notification bodies are written by other apps: they are first cut to [MAX_TEXT] characters; each regex is time-limited to [matchBudgetMs] (regexes in the manifest may backtrack catastrophically, see [match]),
 *   and a timeout counts as no match; asking the model is limited to [extractTimeoutMs], and a timeout, no reply or a non-JSON reply all count as nothing extracted: if required parameters are incomplete the notification is not written; if they are complete it is written anyway.
 *
 * [onPosted] only puts the notification in the queue and returns, without blocking the listener's thread; when the queue is full the oldest is dropped (when too many come at once, better to miss a few than to pile up memory).
 */
class NoticeFeedDispatcher(
    private val apps: () -> List<Triple<String, MiniAppManifest, MiniAppEntry>>,
    private val port: LocalMiniAppPort,
    private val extract: suspend (String) -> String?,
    private val paused: () -> Boolean,
    private val scope: CoroutineScope,
    /** Mika's own package name: notifications Mika posts itself don't count. */
    private val ownPackage: String? = null,
    private val log: (String) -> Unit = {},
    private val matchBudgetMs: Long = MATCH_BUDGET_MS,
    private val extractTimeoutMs: Long = EXTRACT_TIMEOUT_MS,
    /** What a person needs to see (a regex being disabled); same as [log] by default. */
    private val warn: (String) -> Unit = log,
    /** Thread pool that runs the regexes; tests swap in one they can wait on to finish. */
    private val matchers: Executor = MATCHERS,
) {
    private class Pending(val pkg: String, val key: String, val text: () -> String?)

    private val queue = Channel<Pending>(QUEUE_MAX, BufferOverflow.DROP_OLDEST)

    /** Notifications already handled (key + body digest), in order; read and written only in the one coroutine of [queue]. */
    private val seen = LinkedHashSet<String>()

    /**
     * The following three are keyed by (mini app id, data source id, regex) and read and written only in the queue coroutine:
     * [stray] the match abandoned on timeout that may still be running; [overruns] the number of consecutive timeouts (reset by one run that finishes in time);
     * [tooSlow] those that timed out [OVERRUNS_MAX] times in a row, which are no longer matched in this process.
     */
    private val stray = HashMap<String, FutureTask<*>>()
    private val overruns = HashMap<String, Int>()
    private val tooSlow = HashSet<String>()

    init {
        scope.launch {
            for (p in queue) {
                try {
                    handle(p)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // One notification failing doesn't block the ones after it
                    log("notice feed failed: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    /** One notification: [text] is the title, a newline, then the body. */
    fun onPosted(pkg: String, key: String, text: String) = enqueue(Pending(pkg, key) { text })

    private fun enqueue(p: Pending) {
        if (p.pkg == ownPackage) return
        queue.trySend(p)
    }

    private suspend fun handle(p: Pending) {
        if (paused()) return
        val text = p.text()?.take(MAX_TEXT)?.takeIf { it.isNotBlank() } ?: return
        val mark = p.key + "\u0000" + sha1(text)
        if (mark in seen) return
        var hit = false
        var wrote = false
        for ((id, manifest, entry) in apps()) {
            val feeds = manifest.feeds.mapNotNull { f ->
                entry.feeds[f.id]?.takeIf { it.enabled && f.on.notification != null }?.let { f to it }
            }
            for (pair in feeds) {
                val h = match(id, pair, p.pkg, text, manifest) ?: continue
                val (feed, state) = pair
                // An earlier data source may have waited on the model; before sending this notification body, make sure this source still has its original configuration.
                if (apps().none { (appId, current, enabled) ->
                        appId == id && enabled.version == entry.version && enabled.feeds[feed.id] == state && feed in current.feeds
                    }
                ) continue
                hit = true
                // Asking the model takes time, so Mika may be paused by the time it returns. If some data source has already written, record this notification as handled:
                // the same one arriving after resuming won't be written again (the remaining data sources that didn't get their turn miss it; better missed than duplicated)
                val full = complete(h, manifest, text) ?: continue
                if (paused()) {
                    if (wrote) remember(mark)
                    return
                }
                val result = port.runNoticeFeed(id, entry.version, state, full)
                if (result is ActionResult.Rejected) log("notice feed ${feed.id} of $id rejected: ${result.code}")
                if (result != null) wrote = true
            }
        }
        // If we returned midway because of a pause and nothing was written, don't record it: the same one arriving after resuming is written as usual. If no data source matched, don't record it either, so it doesn't take up a slot
        if (hit) remember(mark)
    }

    /**
     * One data source against this notification: the regex runs on a [MATCHERS] thread, waiting at most [matchBudgetMs] from when that thread starts running; a timeout counts as no match.
     * Android regexes run in native code and can't be interrupted, so a timed-out run can only be abandoned, not waited for. Therefore:
     * - if the run abandoned last time for the same regex is still going, no new one is started this time (each regex has at most one abandoned, unfinished thread), and it counts as no match;
     * - it is disabled in this process (reported via warn) only after [OVERRUNS_MAX] consecutive timeouts; an occasional slow run (busy phone, very long notification) doesn't count; one run finishing in time resets the count.
     * A changed regex (a new version saved) gets a separate record and is matched as usual.
     */
    private fun match(appId: String, pair: Pair<FeedDecl, FeedState>, pkg: String, text: String, manifest: MiniAppManifest): NoticeHit? {
        val name = "notice feed ${pair.first.id} of $appId"
        val slow = appId + "\u0000" + pair.first.id + "\u0000" + pair.first.on.notification?.match
        if (slow in tooSlow) return null
        stray[slow]?.let { prev ->
            if (!prev.isDone) {
                log("$name: last match still running, skipped")
                return null
            }
            stray.remove(slow)
        }
        val started = CountDownLatch(1)
        val task = FutureTask {
            started.countDown()
            Feeds.matchNotice(listOf(pair), pkg, text, manifest).firstOrNull()
        }
        matchers.execute(task)
        return try {
            // Queueing before the thread starts doesn't count toward the time limit
            started.await(START_WAIT_MS, TimeUnit.MILLISECONDS)
            task.get(matchBudgetMs, TimeUnit.MILLISECONDS).also { overruns.remove(slow) }
        } catch (_: TimeoutException) {
            // No cancel: after cancel, isDone becomes true and we can't tell whether that thread is still running (and the native regex can't be interrupted anyway)
            stray[slow] = task
            val n = (overruns[slow] ?: 0) + 1
            if (n >= OVERRUNS_MAX) {
                overruns.remove(slow)
                tooSlow += slow
                warn("$name: match ran over $matchBudgetMs ms $n times in a row, not used again")
            } else {
                overruns[slow] = n
                log("$name: match ran over $matchBudgetMs ms ($n)")
            }
            null
        } catch (e: ExecutionException) {
            log("$name: match failed: ${e.cause?.javaClass?.simpleName}")
            null
        }
    }

    /**
     * The parameters to write: when ai is set and some columns are still missing (required and optional both count, [NoticeHit.missing]), ask the model once to fill them; without ai, don't ask.
     * Null when required ones are incomplete (this notification is not written); when the required ones are complete and only optional ones weren't filled (the model didn't reply, the reply wasn't JSON), it is written anyway with the optional ones empty.
     */
    private suspend fun complete(hit: NoticeHit, manifest: MiniAppManifest, text: String): NoticeHit? {
        val asIs = hit.takeIf { it.complete }
        if (!hit.feed.ai || (hit.complete && hit.missing.isEmpty())) return asIs
        val action = manifest.actions[hit.feed.then] ?: return asIs
        val prompt = Feeds.extractPrompt(action, manifest, text)
        val reply = withTimeoutOrNull(extractTimeoutMs) { extract(prompt) } ?: run {
            log("notice feed ${hit.feed.id}: no extraction")
            return asIs
        }
        val extracted = Feeds.parseExtract(reply) ?: return asIs
        return Feeds.fillExtracted(hit, extracted, manifest).takeIf { it.complete }
    }

    private fun sha1(text: String): String =
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun remember(mark: String) {
        seen.remove(mark)
        seen.add(mark)
        while (seen.size > SEEN_MAX) seen.remove(seen.first())
    }

    companion object {
        /** At most this many characters of a notification body are looked at. */
        const val MAX_TEXT = 2_000
        /** The longest one data source's regex may run against one notification (counted from when the regex thread starts). A normal regex takes milliseconds on two thousand characters; this is generous to avoid false hits when the phone is busy. */
        const val MATCH_BUDGET_MS = 1_000L
        /** A regex is disabled only after this many consecutive timeouts. */
        const val OVERRUNS_MAX = 3
        /** The longest to wait for the regex thread to start; past that, the queueing counts toward the time limit too. */
        private const val START_WAIT_MS = 5_000L
        /** The longest to wait for the light model to fill in parameters. */
        const val EXTRACT_TIMEOUT_MS = 30_000L
        /** Number of handled notifications to remember. */
        const val SEEN_MAX = 500
        /** At most this many notifications wait in the queue. */
        private const val QUEUE_MAX = 64
        private const val TAG = "MiniAppNotice"

        /**
         * Threads that run the regexes: as many as needed, reclaimed when idle; daemon threads, so one abandoned on timeout doesn't keep the process from exiting.
         * Normal priority: at the lowest priority they can't get scheduled when the phone is busy, and normal regexes would also be counted as timeouts.
         */
        private val MATCHERS = ThreadPoolExecutor(0, Int.MAX_VALUE, 30L, TimeUnit.SECONDS, SynchronousQueue()) { r ->
            Thread(r, "miniapp-notice-match").apply {
                isDaemon = true
            }
        }

        @Volatile private var instance: NoticeFeedDispatcher? = null

        /**
         * The single instance in the process. Creating it doesn't read disk (constructing the mini app runtime only sets up objects); reading the registry and manifests and asking the model happen only when the work is done in the background.
         * [apps] is empty when the master switch is off, while fully quit, or when no notification data source is on (design doc: when turned off, notification dispatch doesn't write);
         * only mini apps with a data source that is on are listed; the others' manifests aren't read.
         */
        fun get(context: Context): NoticeFeedDispatcher = instance ?: synchronized(this) {
            instance ?: run {
                val app = context.applicationContext
                NoticeFeedDispatcher(
                    apps = { feedApps(app) },
                    port = MiniApps.get(app).port,
                    extract = { prompt -> extractWithLightModel(app, prompt) },
                    paused = { MikaPause.get(app).paused() },
                    scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
                    ownPackage = app.packageName,
                    log = { Log.i(TAG, it) },
                    warn = { Log.w(TAG, it) },
                )
            }.also { instance = it }
        }

        /**
         * One notification forwarded by the notification listener: Mika's own notifications are ignored; the title and body are read later in the background. Called on the listener's thread; this only enqueues and never throws.
         */
        fun post(context: Context, sbn: StatusBarNotification) {
            val pkg = sbn.packageName ?: return
            if (pkg == context.packageName) return
            val extras = sbn.notification?.extras
            get(context).enqueue(Pending(pkg, sbn.key ?: return) { noticeText(extras) })
        }

        /** Title + newline + body (long text preferred); null when there is none. */
        internal fun noticeText(title: CharSequence?, big: CharSequence?, text: CharSequence?): String? {
            val body = big?.takeIf { it.isNotBlank() } ?: text
            return listOfNotNull(title, body).map { it.toString().trim() }.filter { it.isNotEmpty() }
                .joinToString("\n").takeIf { it.isNotEmpty() }
        }

        private fun noticeText(extras: Bundle?): String? = extras?.let {
            noticeText(
                it.getCharSequence(Notification.EXTRA_TITLE),
                it.getCharSequence(Notification.EXTRA_BIG_TEXT),
                it.getCharSequence(Notification.EXTRA_TEXT),
            )
        }

        private fun feedApps(app: Context): List<Triple<String, MiniAppManifest, MiniAppEntry>> =
            feedApps({ NoticeFeedListener.keepBound(app) }, { MiniApps.get(app).store.list() }, { MiniApps.get(app).store.manifest(it) })

        /**
         * The mini apps notification dispatch must look at: empty when [on] (not quit, some notification data source on) doesn't hold, and then the registry isn't read either;
         * otherwise lists the mini apps with a data source that is on, with their manifests.
         */
        internal fun feedApps(on: () -> Boolean, entries: () -> List<MiniAppEntry>,
            manifest: (String) -> MiniAppManifest): List<Triple<String, MiniAppManifest, MiniAppEntry>> {
            // First check the in-memory "is any notification data source on" (quitting included): if not, don't read the registry for every notification
            if (!on()) return emptyList()
            return entries().filter { e -> e.feeds.values.any { it.enabled } }.mapNotNull { e ->
                // One mini app's unreadable manifest doesn't block the others
                runCatching { Triple(e.id, manifest(e.id), e) }.getOrNull()
            }
        }

        /** Extracts once with the light model (the main model if none is set); the prompt already wraps the notification, so the whole thing is sent as one message. Null when no model is configured. */
        private suspend fun extractWithLightModel(app: Context, prompt: String): String? {
            val providers = ProviderStore.get(app)
            val model = providers.modelFor(ModelRole.Light) ?: providers.modelFor(ModelRole.Main) ?: return null
            val reply = model.complete("", listOf(Message(Role.User, listOf(Part.Text(prompt)), Author.Mika)), emptyList())
            return reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
        }
    }
}
