// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.miniapp

import android.content.Context
import com.wangzan101.mika.core.miniapp.FeedState
import com.wangzan101.mika.core.miniapp.Feeds
import com.wangzan101.mika.core.miniapp.MiniAppStore
import com.wangzan101.mika.core.trigger.TriggerDefinition
import com.wangzan101.mika.task.TriggerRuntime
import java.time.ZoneId
import java.util.UUID

/**
 * Switches a mini app's data sources on and off (design doc §9.1). Turning on a scheduled or web-condition source = scheduling one regular plan ([Feeds.trigger]), and the plan ID goes into [FeedState];
 * turning it off or deleting the mini app removes that plan. Notification sources only change [FeedState]; dispatch happens on the notification side ([NoticeFeedDispatcher]), and nothing is scheduled here;
 * after every switch, [NoticeFeedListener.sync] aligns the notification listener (enables the component and asks the system to bind it when a notification source is on).
 * One switch is several steps in order (schedule the plan, update the registry, remove the old plan), so the whole object is serialized.
 */
object MiniAppFeeds {
    /** Turns on data source [feedId] of [appId]; [apps] are the package names bound to a notification source (stored as is for other kinds, but unused). */
    @Synchronized fun enable(context: Context, appId: String, feedId: String, apps: List<String>): Result<Unit> =
        try { switch(context).enable(appId, feedId, apps) } finally { NoticeFeedListener.sync(context) }

    /** Turns off one data source: removes its plan; the bound apps stay, so they are still there the next time it is turned on. */
    @Synchronized fun disable(context: Context, appId: String, feedId: String) =
        try { switch(context).disable(appId, feedId) } finally { NoticeFeedListener.sync(context) }

    /** When a mini app is deleted (Task 23): removes all of its plans, including ones that can no longer be found in the registry. */
    @Synchronized fun removeAll(context: Context, appId: String) =
        try { switch(context).removeAll(appId) } finally { NoticeFeedListener.sync(context) }

    /**
     * After the current version changes (a new version saved, design doc §11.3; a successful rollback, §11.4; both through the save callback of [MiniApps]):
     * data sources that are on are rescheduled from the current version, and those the current version lacks are turned off; returns the IDs of data sources that could not be turned back on.
     */
    @Synchronized fun resync(context: Context, appId: String): List<String> =
        try { switch(context).resync(appId) } finally { NoticeFeedListener.sync(context) }

    private fun switch(context: Context): FeedSwitch {
        val app = context.applicationContext
        val mini = MiniApps.get(app)
        return FeedSwitch(
            mini.store,
            conversationFor = mini::conversationFor,
            schedule = { TriggerRuntime.schedule(app, it) },
            unschedule = { TriggerRuntime.remove(app, it) },
            planned = { TriggerRuntime.list(app) },
            zone = ZoneId.systemDefault(),
            newId = { "feed-" + UUID.randomUUID() },
        )
    }
}

/**
 * The rules of [MiniAppFeeds] themselves, without touching Android: scheduling, removing and listing plans and finding the bound conversation are all supplied by the caller.
 * [conversationFor] gives the conversation bound to the mini app (creating and binding one if there is none); the data source's Runs are written there.
 */
internal class FeedSwitch(
    private val store: MiniAppStore,
    private val conversationFor: (String) -> String?,
    private val schedule: (TriggerDefinition) -> Unit,
    private val unschedule: (String) -> Unit,
    private val planned: () -> List<TriggerDefinition>,
    private val zone: ZoneId,
    private val newId: () -> String,
) {
    fun enable(appId: String, feedId: String, apps: List<String>): Result<Unit> = runCatching {
        val entry = store.entry(appId) ?: throw NoSuchElementException("no mini app $appId")
        val feed = store.manifest(appId).feeds.firstOrNull { it.id == feedId }
            ?: throw IllegalArgumentException("mini app $appId has no feed $feedId")
        val old = entry.feeds[feedId] ?: FeedState()
        if (feed.on.notification != null) {
            store.update(appId) { e -> e.copy(feeds = e.feeds + (feedId to old.copy(enabled = true, apps = apps))) }
            return@runCatching
        }
        val thread = conversationFor(appId) ?: throw NoSuchElementException("no mini app $appId")
        val plan = Feeds.trigger(appId, feed, thread, newId(), store.clock(), zone)
        // Schedule the new one before updating the registry: a failure midway leaves at most one extra plan (deleting the mini app also sweeps it up by miniappId), never a registered source with no plan
        schedule(plan)
        try {
            store.update(appId) { e -> e.copy(feeds = e.feeds + (feedId to old.copy(enabled = true, apps = apps, triggerId = plan.id))) }
        } catch (e: Exception) {
            runCatching { unschedule(plan.id) }
            throw e
        }
        // Turned on again (time changed, version changed): remove the old plan
        old.triggerId?.takeIf { it != plan.id }?.let(unschedule)
    }

    fun disable(appId: String, feedId: String) {
        val state = store.entry(appId)?.feeds?.get(feedId)
        val ids = setOfNotNull(state?.triggerId) +
            planned().filter { it.miniappId == appId && it.miniappFeed == feedId }.map { it.id }
        ids.forEach(unschedule)
        if (state != null) updateIfPresent(appId) { e ->
            e.copy(feeds = e.feeds + (feedId to (e.feeds[feedId] ?: state).copy(enabled = false, triggerId = null)))
        }
    }

    fun removeAll(appId: String) {
        val entry = store.entry(appId)
        val ids = entry?.feeds?.values?.mapNotNull { it.triggerId }.orEmpty().toSet() +
            planned().filter { it.miniappId == appId }.map { it.id }
        ids.forEach(unschedule)
        if (entry != null) updateIfPresent(appId) { e ->
            e.copy(feeds = e.feeds.mapValues { (_, s) -> s.copy(enabled = false, triggerId = null) })
        }
    }

    /**
     * Align plans with the current version (after a new version is saved, design doc §11.3; after a rollback, §11.4 "data sources go back to that version"): a plan hard-codes that version's goal and time, so a version change needs rescheduling.
     * Sources that are on are first turned off, then turned on again from the current manifest (no old plan is kept even if the kind changed); those missing from the current manifest are only turned off, and the bound apps stay. Returns the IDs that could not be turned back on.
     */
    fun resync(appId: String): List<String> {
        val entry = store.entry(appId) ?: return emptyList()
        val declared = store.manifest(appId).feeds.map { it.id }.toSet()
        return entry.feeds.filterValues { it.enabled }.mapNotNull { (feedId, state) ->
            disable(appId, feedId)
            if (feedId !in declared) return@mapNotNull null
            feedId.takeIf { enable(appId, feedId, state.apps).isFailure }
        }
    }

    /** If the mini app was deleted in the meantime, let it go: the plan has already been removed. */
    private fun updateIfPresent(appId: String, f: (com.wangzan101.mika.core.miniapp.MiniAppEntry) -> com.wangzan101.mika.core.miniapp.MiniAppEntry) {
        try {
            store.update(appId, f)
        } catch (_: NoSuchElementException) {
        }
    }
}
