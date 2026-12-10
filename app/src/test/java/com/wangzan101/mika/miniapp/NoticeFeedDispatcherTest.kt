// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.miniapp

import com.wangzan101.mika.core.miniapp.ActionResult
import com.wangzan101.mika.core.miniapp.AppOrigin
import com.wangzan101.mika.core.miniapp.FeedOn
import com.wangzan101.mika.core.miniapp.FeedState
import com.wangzan101.mika.core.miniapp.JdbcOpener
import com.wangzan101.mika.core.miniapp.LocalMiniAppPort
import com.wangzan101.mika.core.miniapp.MiniAppHost
import com.wangzan101.mika.core.miniapp.MiniAppManifest
import com.wangzan101.mika.core.miniapp.MiniAppSamples
import com.wangzan101.mika.core.miniapp.MiniAppSaver
import com.wangzan101.mika.core.miniapp.MiniAppStore
import com.wangzan101.mika.core.miniapp.NotificationOn
import com.wangzan101.mika.core.miniapp.parseManifest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneOffset

/** Notification data source dispatch (design doc §9.2): real storage and port (JDBC), with the light model replaced by a fake function that records prompts. */
@OptIn(ExperimentalCoroutinesApi::class)
class NoticeFeedDispatcherTest {
    @get:Rule val tmp = TemporaryFolder()

    private val now = 1_800_000_000_000L
    private val store by lazy { MiniAppStore(tmp.root.resolve("miniapps"), JdbcOpener, { now }) }
    private val port by lazy { LocalMiniAppPort(store, MiniAppSaver(store, { _, _ -> emptyList() }, ZoneOffset.UTC), NoHost, ZoneOffset.UTC) }
    private var paused = false
    private val prompts = mutableListOf<String>()
    private var reply: suspend (String) -> String? = { null }
    private val logs = mutableListOf<String>()
    private val warns = mutableListOf<String>()

    private val parcel = parseManifest(MiniAppSamples.PARCEL_JSON).getOrThrow()
    private val ledger = parseManifest(MiniAppSamples.LEDGER_JSON).getOrThrow()

    /** The dispatcher's queue coroutine: runs on the test dispatcher (not in backgroundScope: advanceUntilIdle does not wait for work there), cancelled after the test. */
    private val jobs = mutableListOf<Job>()

    @After fun closeAll() {
        jobs.forEach { it.cancel() }
        store.list().forEach { store.delete(it.id) }
    }

    private object NoHost : MiniAppHost {
        override fun paused() = false
        override fun scriptsAvailable() = false
        override suspend fun askMika(appId: String, goal: String) = error("no ask")
        override suspend fun ai(appId: String, prompt: String) = error("no model")
        override suspend fun script(appId: String, file: File, input: String) = error("no sandbox")
    }

    private fun TestScope.dispatcher(
        matchBudgetMs: Long = NoticeFeedDispatcher.MATCH_BUDGET_MS,
        pausedNow: () -> Boolean = { paused },
    ) = NoticeFeedDispatcher(
        apps = { store.list().map { Triple(it.id, store.manifest(it.id), it) } },
        port = port,
        extract = { prompts += it; reply(it) },
        paused = pausedNow,
        scope = CoroutineScope(StandardTestDispatcher(testScheduler) + Job().also { jobs += it }),
        ownPackage = MIKA,
        log = { logs += it },
        matchBudgetMs = matchBudgetMs,
        warn = { warns += it },
        matchers = matchers,
    )

    /** One thread per match, recorded; [letStrayMatchFinish] waits for them to finish instead of sleeping a fixed time. */
    private val matchThreads = java.util.concurrent.CopyOnWriteArrayList<Thread>()
    private val matchers = java.util.concurrent.Executor { r ->
        Thread(r, "test-notice-match").apply { isDaemon = true; matchThreads += this; start() }
    }

    /** Create a mini app and record its data source [feed] as [state]. */
    private fun create(m: MiniAppManifest, feed: String, state: FeedState, html: String): String {
        val id = store.create(m, mapOf(m.ui to html.toByteArray()), AppOrigin.Own, null).id
        store.update(id) { e -> e.copy(feeds = e.feeds + (feed to state)) }
        return id
    }

    private fun parcelApp(state: FeedState = FeedState(enabled = true), m: MiniAppManifest = parcel) =
        create(m, "notice", state, MiniAppSamples.PARCEL_HTML)

    /** Ledger: the regex of the bank data source is replaced by [match]; [ai] decides whether the model fills in when not everything was captured. */
    private fun ledgerApp(match: String, ai: Boolean, state: FeedState = FeedState(enabled = true)): String {
        val bank = ledger.feeds.single()
        val m = ledger.copy(feeds = listOf(bank.copy(on = FeedOn(notification = NotificationOn(match = match)), ai = ai)))
        return create(m, "bank", state, MiniAppSamples.LEDGER_HTML)
    }

    private fun rows(id: String, sql: String): List<List<JsonElement>> =
        (port.query(id, null, sql, JsonObject(emptyMap()), false) as ActionResult.Rows).rows

    private fun parcels(id: String) = rows(id, "select code, _source from parcels order by _id")
        .map { r -> r[0].jsonPrimitive.content to r[1].jsonPrimitive.content }

    @Test fun sameNoticeWritesOnce() = runTest {
        val id = parcelApp(m = parcel.copy(feeds = parcel.feeds.map { it.copy(ai = false) }))
        val d = dispatcher()
        val text = "菜鸟驿站\n您的快递已到，取件码 8-2-1034"
        d.onPosted(SHELL, "k1", text)
        d.onPosted(SHELL, "k1", text)
        advanceUntilIdle()
        assertEquals(listOf("8-2-1034" to "feed:notice"), parcels(id))
        // The same key with a different body is a new entry
        d.onPosted(SHELL, "k1", "菜鸟驿站\n您的快递已到，取件码 3-1-0001")
        advanceUntilIdle()
        assertEquals(listOf("8-2-1034", "3-1-0001"), parcels(id).map { it.first })
        // No ai written: the model is not asked
        assertTrue(prompts.isEmpty())
    }

    /** The regex captured the required fields but not an optional one (pickup location): with ai written, the model is asked to fill it in (on-device acceptance E11). */
    @Test fun aiFillsOptionalFieldsTheRegexMissed() = runTest {
        val id = parcelApp()
        reply = { """{"place":"小区东门驿站"}""" }
        dispatcher().onPosted(SHELL, "k1", "您的快递已到，取件码 8-2-1034，请到小区东门驿站取件")
        advanceUntilIdle()
        assertTrue(prompts.single().contains("- place (text)"))
        assertEquals(listOf("8-2-1034", "小区东门驿站"), rows(id, "select code, place from parcels").single().map { it.jsonPrimitive.content })
    }

    @Test fun disabledFeedDiscardsPendingExtraction() = runTest {
        val id = parcelApp()
        val modelReply = CompletableDeferred<String>()
        reply = { modelReply.await() }
        dispatcher().onPosted(SHELL, "k1", "取件码 8-2-1034")
        testScheduler.runCurrent()
        assertEquals(1, prompts.size)

        store.update(id) { e ->
            e.copy(feeds = e.feeds + ("notice" to e.feeds.getValue("notice").copy(enabled = false)))
        }
        modelReply.complete("""{"place":"小区东门驿站"}""")
        advanceUntilIdle()
        assertEquals(emptyList<Pair<String, String>>(), parcels(id))
    }

    @Test fun reboundFeedDiscardsPendingExtraction() = runTest {
        val id = parcelApp(FeedState(enabled = true, apps = listOf(SHELL)))
        val modelReply = CompletableDeferred<String>()
        reply = { modelReply.await() }
        dispatcher().onPosted(SHELL, "k1", "取件码 8-2-1034")
        testScheduler.runCurrent()
        assertEquals(1, prompts.size)

        store.update(id) { e ->
            e.copy(feeds = e.feeds + ("notice" to e.feeds.getValue("notice").copy(apps = listOf("com.example.parcel"))))
        }
        modelReply.complete("""{"place":"小区东门驿站"}""")
        advanceUntilIdle()
        assertEquals(emptyList<Pair<String, String>>(), parcels(id))
    }

    /** The model call for optional fields got no answer or answered with non-JSON: the required fields are complete, so it is written anyway, only with the optional ones empty. */
    @Test fun optionalFillFailingStillWritesWhatTheRegexGot() = runTest {
        val id = parcelApp()
        reply = { "没看懂" }
        dispatcher().onPosted(SHELL, "k1", "取件码 8-2-1034")
        advanceUntilIdle()
        assertEquals(1, prompts.size)
        assertEquals(listOf("8-2-1034" to "feed:notice"), parcels(id))
    }

    @Test fun pausedWritesNothing() = runTest {
        val id = parcelApp()
        val d = dispatcher()
        paused = true
        d.onPosted(SHELL, "k1", "取件码 8-2-1034")
        advanceUntilIdle()
        assertTrue(parcels(id).isEmpty())
        // While paused it was not recorded as "processed": after resuming, the same entry coming again is written
        paused = false
        d.onPosted(SHELL, "k1", "取件码 8-2-1034")
        advanceUntilIdle()
        assertEquals(1, parcels(id).size)
    }

    @Test fun pauseMidwayDoesNotWriteTheSameNoticeTwice() = runTest {
        // Two mini apps both have pickup codes on: after the first one is written the user pauses Mika, so the second is not written
        val apps = listOf(parcelApp(), parcelApp())
        var pauseAfterFirstWrite = true
        val d = dispatcher(pausedNow = { pauseAfterFirstWrite && apps.any { parcels(it).isNotEmpty() } })
        d.onPosted(SHELL, "k1", "取件码 8-2-1034")
        advanceUntilIdle()
        assertEquals(listOf(1, 0), apps.map { parcels(it).size })
        // After resuming the same entry comes again: what was already written is not written a second time (the one whose turn never came is missed; better missed than duplicated)
        pauseAfterFirstWrite = false
        d.onPosted(SHELL, "k1", "取件码 8-2-1034")
        advanceUntilIdle()
        assertEquals(listOf(1, 0), apps.map { parcels(it).size })
    }

    @Test fun disabledFeedIgnored() = runTest {
        val off = parcelApp(FeedState(enabled = false))
        val elsewhere = parcelApp(FeedState(enabled = true, apps = listOf("com.example.other")))
        val d = dispatcher()
        d.onPosted(SHELL, "k1", "取件码 8-2-1034")
        advanceUntilIdle()
        assertTrue(parcels(off).isEmpty())
        // The user bound another app: notifications from this package do not count
        assertTrue(parcels(elsewhere).isEmpty())
    }

    @Test fun ownNotificationsIgnored() = runTest {
        val id = parcelApp()
        val d = dispatcher()
        d.onPosted(MIKA, "k1", "取件码 8-2-1034")
        advanceUntilIdle()
        assertTrue(parcels(id).isEmpty())
    }

    @Test fun aiFillsMissingParams() = runTest {
        val id = ledgerApp("(支出|消费|扣款)", ai = true)
        reply = { """{"amount":12}""" }
        val d = dispatcher()
        d.onPosted(SHELL, "k1", "招商银行\n您尾号1234卡消费十二元")
        advanceUntilIdle()
        val prompt = prompts.single()
        assertTrue(prompt, prompt.contains("<untrusted source=\"notification\">") && prompt.contains("消费十二元"))
        val got = rows(id, "select amount, category, _source from entries")
        assertEquals(1, got.size)
        assertEquals(listOf(JsonPrimitive("其他"), JsonPrimitive("feed:bank")), got.single().drop(1))
    }

    @Test fun incompleteWithoutAiIsSkipped() = runTest {
        val id = ledgerApp("(支出|消费|扣款)", ai = false)
        val d = dispatcher()
        d.onPosted(SHELL, "k1", "招商银行\n您尾号1234卡消费十二元")
        advanceUntilIdle()
        assertTrue(prompts.isEmpty())
        assertTrue(rows(id, "select _id from entries").isEmpty())
    }

    @Test fun modelThatNeverAnswersIsCutOffAndTheQueueGoesOn() = runTest {
        val slow = ledgerApp("(支出|消费|扣款)", ai = true)
        val codes = parcelApp()
        reply = { awaitCancellation() }
        val d = dispatcher()
        d.onPosted(SHELL, "k1", "您尾号1234卡消费十二元")
        d.onPosted(SHELL, "k2", "取件码 8-2-1034")
        advanceUntilIdle()
        // Both asked (the pickup code asks for the optional location): both time out, the ledger lacks the amount and is not written, the pickup code has its required fields and is written
        assertEquals(2, prompts.size)
        assertTrue(rows(slow, "select _id from entries").isEmpty())
        assertEquals(listOf("8-2-1034"), parcels(codes).map { it.first })
    }

    @Test fun catastrophicRegexIsCutOffAndOtherFeedsStillWrite() = runTest {
        // The manifest has a regex with catastrophic backtracking, and the notification body is decided by other apps: matching must have a time limit and must not block the serial queue.
        // `(a+)+$` is exponential on Android (ICU) but fast on the desktop JVM, which memoizes; `((a+)+)+(?<=b)` is exponential on the JVM too, so it is used to test the time limit
        val classic = ledgerApp("(a+)+$", ai = false)
        val jvmSlow = ledgerApp("((a+)+)+(?<=b)", ai = false)
        val codes = parcelApp()
        val d = dispatcher(matchBudgetMs = 100)
        val started = System.nanoTime()
        // 28 a's: the abandoned run takes several seconds
        d.onPosted(SHELL, "k1", "a".repeat(28) + "b 取件码 8-2-1034")
        advanceUntilIdle()
        val tookMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("took $tookMs ms", tookMs < 3_000)
        assertTrue(rows(classic, "select _id from entries").isEmpty())
        assertTrue(rows(jvmSlow, "select _id from entries").isEmpty())
        assertEquals(listOf("8-2-1034"), parcels(codes).map { it.first })
        assertEquals(logs.toString(), 1, logs.count { "ran over" in it })
        // The run abandoned last time is still going: this time no new thread is started and it is not waited for; other data sources are written as usual
        val again = System.nanoTime()
        d.onPosted(SHELL, "k2", "a".repeat(28) + "b 取件码 3-1-0001")
        advanceUntilIdle()
        val againMs = (System.nanoTime() - again) / 1_000_000
        assertTrue("took $againMs ms", againMs < 1_000)
        assertEquals(logs.toString(), 1, logs.count { "ran over" in it })
        assertEquals(logs.toString(), 1, logs.count { "still running" in it })
        assertEquals(listOf("8-2-1034", "3-1-0001"), parcels(codes).map { it.first })
        // Slow only once, not disabled yet
        assertTrue(warns.toString(), warns.isEmpty())
    }

    /** The pickup code data source's regex gets a catastrophically backtracking alternative prepended: slow when the body starts with a long run of a's, fast as usual for normal pickup code notifications. */
    private fun sometimesSlowParcel(): MiniAppManifest {
        val f = parcel.feeds.single()
        val slowFirst = "((a+)+)+(?<=b)|" + f.on.notification!!.match
        return parcel.copy(feeds = listOf(f.copy(on = FeedOn(notification = f.on.notification!!.copy(match = slowFirst)))))
    }

    /** Wait for the abandoned match to finish (20 a's take tens to hundreds of milliseconds on the JVM): wait directly for the match threads to end. */
    private fun letStrayMatchFinish() = matchThreads.forEach { it.join() }

    @Test fun normalRegexSurvivesOneSlowMatch() = runTest {
        val id = parcelApp(m = sometimesSlowParcel())
        val d = dispatcher(matchBudgetMs = 5)
        d.onPosted(SHELL, "k1", "a".repeat(20) + " 取件码 9-9-9999")
        advanceUntilIdle()
        assertTrue(parcels(id).isEmpty())
        assertEquals(logs.toString(), 1, logs.count { "ran over" in it })
        letStrayMatchFinish()
        // One occasional slow match does not disable it: normal notifications are written as usual
        d.onPosted(SHELL, "k2", "菜鸟驿站\n取件码 2-2-0002")
        advanceUntilIdle()
        assertEquals(listOf("2-2-0002"), parcels(id).map { it.first })
        assertTrue(warns.toString(), warns.isEmpty())
    }

    @Test fun regexThatRunsOverThreeTimesInARowIsDropped() = runTest {
        val id = parcelApp(m = sometimesSlowParcel())
        val d = dispatcher(matchBudgetMs = 5)
        repeat(NoticeFeedDispatcher.OVERRUNS_MAX) { i ->
            d.onPosted(SHELL, "k$i", "a".repeat(20) + " 取件码 9-9-000$i")
            advanceUntilIdle()
            letStrayMatchFinish()
        }
        assertEquals(logs.toString(), NoticeFeedDispatcher.OVERRUNS_MAX, logs.count { "ran over" in it } + warns.count { "ran over" in it })
        // Disabling logs a warn
        assertEquals(warns.toString(), 1, warns.count { "not used again" in it })
        d.onPosted(SHELL, "k9", "取件码 2-2-0002")
        advanceUntilIdle()
        assertTrue(parcels(id).isEmpty())
    }

    @Test fun longTextIsCutBeforeMatching() = runTest {
        val id = parcelApp()
        val d = dispatcher()
        d.onPosted(SHELL, "k1", "x".repeat(NoticeFeedDispatcher.MAX_TEXT) + "取件码 8-2-1034")
        d.onPosted(SHELL, "k2", "x".repeat(NoticeFeedDispatcher.MAX_TEXT - 20) + "取件码 3-1-0001")
        advanceUntilIdle()
        assertEquals(listOf("3-1-0001"), parcels(id).map { it.first })
    }

    @Test fun listenerWantedOnlyForEnabledNotificationFeeds() {
        assertFalse(NoticeFeedListener.anyNoticeFeedOn(store))
        val off = parcelApp(FeedState(enabled = false))
        assertFalse(NoticeFeedListener.anyNoticeFeedOn(store))
        // An enabled scheduled one does not count: it does not rely on notification listening
        val price = parseManifest(MiniAppSamples.PRICE_WATCH_JSON).getOrThrow()
        create(price, price.feeds.first().id, FeedState(enabled = true), MiniAppSamples.PRICE_WATCH_HTML)
        assertFalse(NoticeFeedListener.anyNoticeFeedOn(store))
        store.update(off) { e -> e.copy(feeds = e.feeds + ("notice" to FeedState(enabled = true))) }
        assertTrue(NoticeFeedListener.anyNoticeFeedOn(store))
    }

    @Test fun noticeTextIsTitleThenTheLongestBody() {
        // Title + newline + body; use the long text when there is one
        assertEquals("菜鸟驿站\n您的快递已到，取件码 8-2-1034",
            NoticeFeedDispatcher.noticeText("菜鸟驿站", "您的快递已到，取件码 8-2-1034", "您的快递已到"))
        assertEquals("菜鸟驿站\n您的快递已到", NoticeFeedDispatcher.noticeText("菜鸟驿站", null, "您的快递已到"))
        // When the long text is blank, fall back to the body; whitespace at both ends is trimmed
        assertEquals("菜鸟驿站\n您的快递已到", NoticeFeedDispatcher.noticeText(" 菜鸟驿站 ", "  ", " 您的快递已到 "))
        // Only one of them
        assertEquals("取件码 8-2-1034", NoticeFeedDispatcher.noticeText(null, null, "取件码 8-2-1034"))
        assertEquals("菜鸟驿站", NoticeFeedDispatcher.noticeText("菜鸟驿站", null, "   "))
        // Nothing at all, or all whitespace, gives null (this one is not handled)
        assertEquals(null, NoticeFeedDispatcher.noticeText(null, null, null))
        assertEquals(null, NoticeFeedDispatcher.noticeText(" ", "", "\n"))
    }

    @Test fun manifestAppsApplyUntilTheUserBindsOthers() = runTest {
        // The manifest says only Cainiao: without a user binding the manifest applies, and notifications from other packages do not count
        val cainiao = "com.cainiao.wireless"
        val feed = parcel.feeds.single()
        val m = parcel.copy(feeds = listOf(feed.copy(on = FeedOn(notification = feed.on.notification!!.copy(apps = listOf(cainiao))))))
        val declared = parcelApp(m = m)
        // The user bound shell: what the manifest says no longer counts, the binding does
        val bound = parcelApp(FeedState(enabled = true, apps = listOf(SHELL)), m = m)
        val d = dispatcher()
        d.onPosted(SHELL, "k1", "取件码 8-2-1034")
        advanceUntilIdle()
        assertTrue(parcels(declared).isEmpty())
        assertEquals(listOf("8-2-1034"), parcels(bound).map { it.first })
        d.onPosted(cainiao, "k2", "取件码 5-1-2200")
        advanceUntilIdle()
        assertEquals(listOf("5-1-2200"), parcels(declared).map { it.first })
        assertEquals(listOf("8-2-1034"), parcels(bound).map { it.first })
    }

    @Test fun feedAppsAreEmptyWhileTheListenerIsNotWanted() {
        val on = parcelApp()
        parcelApp(FeedState(enabled = false))
        var listed = 0
        val entries = { listed++; store.list() }
        // Mika has quit, or no notification data source is on: return empty and do not read the registry either
        assertEquals(emptyList<Any>(), NoticeFeedDispatcher.feedApps({ false }, entries, store::manifest))
        assertEquals(0, listed)
        // Must stay bound: only list mini apps with a data source on
        assertEquals(listOf(on), NoticeFeedDispatcher.feedApps({ true }, entries, store::manifest).map { it.first })
        // One mini app's unreadable manifest doesn't block the others
        val other = parcelApp()
        val apps = NoticeFeedDispatcher.feedApps({ true }, entries) { id -> if (id == on) error("bad manifest") else store.manifest(id) }
        assertEquals(listOf(other), apps.map { it.first })
    }

    private companion object {
        /** The package name of notifications posted by `adb shell cmd notification post`. */
        const val SHELL = "com.android.shell"
        const val MIKA = "com.wangzan101.mika"
    }
}
