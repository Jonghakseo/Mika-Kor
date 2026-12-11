// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

import com.wangzan101.mika.core.prompt.Feedback
import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.screen.observation.Untrusted
import com.wangzan101.mika.core.trigger.ConditionNotify
import com.wangzan101.mika.core.trigger.TriggerDefinition
import com.wangzan101.mika.core.trigger.TriggerSource
import com.wangzan101.mika.core.trigger.nextCalendarAt
import com.wangzan101.mika.core.trigger.normalizedCalendarTimes
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.ZoneId

/**
 * One data source hit by a notification: [params] is fill plus the values the regex captured; when [complete] is true, all required parameters of the then action are present.
 * [missing] are the columns insert accepts that still have no value and no default (required and optional alike): when ai is set the light model fills them in, otherwise they are written empty forever.
 */
data class NoticeHit(val feed: FeedDecl, val params: JsonObject, val complete: Boolean, val missing: List<String> = emptyList())

/**
 * Core rules of data sources (design doc §9): scheduled and web-condition sources become an ordinary plan ([trigger]), and an unattended Run carries out [goal];
 * notifications pick data sources and extract parameters by package name and regex ([matchNotice]); when the regex does not capture everything, the light model extracts ([extractPrompt], [parseExtract]).
 * Scheduling plans, listening for notifications and the actual writes happen on the App side.
 */
object Feeds {
    // Placeholder marker used when computing the fixed ending; never appears in the template
    private const val MARK = "\u0000"

    /**
     * The plan scheduled when a scheduled or web-condition data source is turned on: goal is built by [goal], the source is recorded as the user (the user flipped the switch),
     * and it carries the owning mini app [appId] and the data source id. The plan page's "Part of <name>" is looked up fresh by the App from miniappId, so it stays right after a rename; that is why no name is stored here.
     *
     * Scheduled: if dailyAt is set, repeat at that local clock time in [zone] (weekdays limits the days of the week, empty means every day), otherwise at the everyMinutes interval,
     * the first time one interval after [nowMs]; when both are set dailyAt wins (a plan can only have one kind of repeat).
     * Web condition: check condition at the everyMinutes interval and act every time it is met ([ConditionNotify.EachTimeMet]), each time with a new value.
     * Notification sources get no plan; passing one in throws IllegalArgumentException.
     */
    fun trigger(appId: String, feed: FeedDecl, threadId: String, id: String, nowMs: Long, zone: ZoneId): TriggerDefinition {
        val base = TriggerDefinition(id = id, threadId = threadId, goal = goal(appId, feed), nextAtMs = nowMs,
            source = TriggerSource.User, miniappId = appId, miniappFeed = feed.id)
        feed.on.schedule?.let { s ->
            if (s.dailyAt.isNotEmpty()) {
                val clocks = normalizedCalendarTimes(s.dailyAt)
                val days = s.weekdays.distinct().sorted()
                return base.copy(
                    nextAtMs = nextCalendarAt(clocks, zone.id, days, nowMs),
                    calendarTime = clocks.first(),
                    calendarTimes = clocks.takeIf { it.size > 1 }.orEmpty(),
                    calendarZone = zone.id,
                    calendarDays = days,
                )
            }
            val interval = requireNotNull(s.everyMinutes) { "feed ${feed.id}: schedule needs everyMinutes or dailyAt" } * 60_000L
            return base.copy(nextAtMs = nowMs + interval, intervalMs = interval)
        }
        feed.on.webCheck?.let { w ->
            val interval = w.everyMinutes * 60_000L
            return base.copy(nextAtMs = nowMs + interval, intervalMs = interval, conditionGoal = w.condition,
                notifyWhen = ConditionNotify.EachTimeMet)
        }
        throw IllegalArgumentException("feed ${feed.id}: only schedule and webCheck feeds become plans")
    }

    /**
     * The goal for the unattended Run: the goal the data source wrote plus a fixed ending (`miniapp.feed_goal`),
     * saying that once fetched it writes through the then action of [appId] via miniapp_run, and if it cannot fetch, it explains why and writes nothing.
     */
    fun goal(appId: String, feed: FeedDecl): String {
        val own = requireNotNull(feed.goal?.takeIf { it.isNotBlank() }) { "feed ${feed.id} has no goal" }
        return Feedback.format("miniapp.feed_goal", "goal" to own, "id" to appId, "then" to feed.then)
    }

    /**
     * The goal the data source wrote itself, taken from [text]: strip the fixed ending [goal] added (`miniapp.feed_goal`, English, with the mini app id, not the user's words);
     * text without that ending is returned as is. The start of the ending is computed from the template each time (the three placeholders are replaced with markers, and the part between the first and second marker is taken), so it follows template changes.
     */
    fun ownGoal(text: String): String {
        val ending = Feedback.format("miniapp.feed_goal", "goal" to MARK, "id" to MARK, "then" to MARK)
            .split(MARK).getOrNull(1)?.takeIf { it.isNotBlank() } ?: return text
        return if (ending in text) text.substringBeforeLast(ending) else text
    }

    /**
     * The line shown to people for a data source's Run in conversations and notifications: whichever data source in [manifest] has [goal] equal to [text], use its name;
     * if not found (manifest unreadable, the source no longer there, blank name) use the goal it wrote itself ([ownGoal]). Null when [text] is not a data source goal, in which case the original text is shown as before.
     */
    fun runTitle(appId: String, manifest: MiniAppManifest?, text: String): String? {
        manifest?.feeds?.firstOrNull { f -> runCatching { goal(appId, f) }.getOrNull() == text }
            ?.title?.takeIf { it.isNotBlank() }?.let { return it }
        return ownGoal(text).takeIf { it != text && it.isNotBlank() }
    }

    /**
     * Title shown on the plan page: the own name of the data source that scheduled this plan ([FeedDecl.title]). The goal stored in the plan is for the unattended Run,
     * carrying the fixed ending of `miniapp.feed_goal` and the mini app id, and is not shown to people; the plan page marks "Part of <name>" separately.
     * Null for plans that are not from a data source, when [manifest] cannot be read, or when the manifest no longer has this data source (or the name is blank); the caller then shows goal as before.
     */
    fun planTitle(plan: TriggerDefinition, manifest: MiniAppManifest?): String? {
        val feedId = plan.miniappFeed ?: return null
        if (plan.miniappId == null) return null
        return manifest?.feeds?.firstOrNull { it.id == feedId }?.title?.takeIf { it.isNotBlank() }
    }

    /**
     * Which notification data sources in [manifest] a notification (package [pkg], text [text]) hits; only those with notification are considered,
     * whether they are on ([FeedState.enabled]) is filtered by the caller first, not here.
     *
     * Package: the user's bound [FeedState.apps] come first (apps in the manifest are a binding and are cleared on export); without a binding use the apps the manifest lists; if both are empty, every package counts.
     * Text: match finds the first match with a Kotlin regex (the whole text need not match); no match means no hit.
     * Parameters: first put fill (defaults and fixed values), then overwrite with the values the regex named groups captured (all strings); groups that took no part in the match do not overwrite.
     * Only columns the then action accepts are taken; other named groups only help locate (such as the last digits of a card number) and do not go into the parameters.
     * [NoticeHit.complete]: all required parameters of the then action are present and not null or blank; [NoticeHit.missing]: columns still missing (see [gaps]).
     */
    fun matchNotice(feeds: List<Pair<FeedDecl, FeedState>>, pkg: String, text: String, manifest: MiniAppManifest): List<NoticeHit> =
        feeds.mapNotNull { (feed, state) ->
            val on = feed.on.notification ?: return@mapNotNull null
            val apps = state.apps.ifEmpty { on.apps }
            if (apps.isNotEmpty() && pkg !in apps) return@mapNotNull null
            // The manifest check already rejects broken regexes; if one slips through, treat it as no hit
            val match = runCatching { Regex(on.match) }.getOrNull()?.find(text) ?: return@mapNotNull null
            val action = manifest.actions[feed.then]
            val accepted = action?.let { acceptedColumns(it, manifest) }.orEmpty().toSet()
            val params = LinkedHashMap<String, JsonElement>(feed.fill)
            // Only take columns the then action accepts: groups that help locate, like `尾号(?<card>\d{4})`, are not parameters, and passing them to the action would get the whole call rejected as unknown parameters.
            // Group names are scanned from the regex source; wrongly scanned names, such as a `(?<x>` inside a character class, cannot be read and are skipped
            groupNames(on.match).filter { it in accepted }.forEach { name ->
                runCatching { match.groups[name] }.getOrNull()?.let { params[name] = JsonPrimitive(it.value) }
            }
            val required = action?.let { requiredParams(it, manifest) }
            NoticeHit(feed, JsonObject(params), required != null && required.all { present(params[it]) }, action?.let { gaps(it, manifest, params) }.orEmpty())
        }

    /**
     * Prompt for the light model when the regex did not capture everything (`roles/miniapp_extract.md`): lists the parameters the then action [action] accepts, their column types and which are required;
     * the notification text [text] is wrapped in `<untrusted source="notification">`, and only one JSON object may be output.
     */
    fun extractPrompt(action: ActionDecl, manifest: MiniAppManifest, text: String): String {
        val table = action.table?.let { manifest.tables[it] }
        val required = requiredParams(action, manifest).toSet()
        val fields = acceptedColumns(action, manifest).joinToString("\n") { col ->
            val d = table?.columns?.get(col)
            val type = when {
                d == null -> "text"
                d.type == ColType.enum -> "enum: " + d.values.joinToString(" | ")
                else -> d.type.name
            }
            "- $col${if (col in required) "*" else ""} ($type)"
        }
        return Prompts.fill(Prompts.role("miniapp_extract"), mapOf("fields" to fields, "notice" to Untrusted.wrap(text, "notification")))
    }

    /** The first JSON object in the light model's reply (possibly wrapped in explanation or a code block); null if none. */
    fun parseExtract(reply: String): JsonObject? = firstJsonObject(reply)

    /**
     * Fills the parameters [hit] lacks with [extracted] from the light model and recomputes [NoticeHit.complete] and [NoticeHit.missing]: only fills what is still missing (or null, blank);
     * values captured by the regex and fill are not overwritten; only columns the then action accepts are taken, and extra keys from the model are dropped (passing them to the action would get the whole call rejected as unknown parameters).
     */
    fun fillExtracted(hit: NoticeHit, extracted: JsonObject, manifest: MiniAppManifest): NoticeHit {
        val action = manifest.actions[hit.feed.then] ?: return hit
        val accepted = acceptedColumns(action, manifest).toSet()
        val params = LinkedHashMap<String, JsonElement>(hit.params)
        extracted.forEach { (k, v) -> if (k in accepted && !present(params[k]) && present(v)) params[k] = v }
        return hit.copy(
            params = JsonObject(params),
            complete = requiredParams(action, manifest).all { present(params[it]) },
            missing = gaps(action, manifest, params),
        )
    }

    /**
     * Columns still missing: columns insert accepts that have no value and no default. update does not count (a column not given is left unchanged), delete only needs `_id`;
     * for those two only [NoticeHit.complete] matters.
     */
    private fun gaps(action: ActionDecl, manifest: MiniAppManifest, params: Map<String, JsonElement>): List<String> {
        if (action.kind != ActionKind.insert) return emptyList()
        val columns = action.table?.let { manifest.tables[it] }?.columns.orEmpty()
        return acceptedColumns(action, manifest).filter { col -> !present(params[col]) && columns[col]?.default == null }
    }

    /** Named groups in the regex `(?<name>`; Java group names can only be letters and digits starting with a letter. A `\(` preceded by a backslash is a literal parenthesis and does not count. */
    internal fun groupNames(pattern: String): List<String> = GROUP_NAME.findAll(pattern).map { it.groupValues[1] }.distinct().toList()

    private val GROUP_NAME = Regex("(?<!\\\\)\\(\\?<([a-zA-Z][a-zA-Z0-9]*)>")

    /** Which columns a write action accepts: for insert and update it is params (the whole table's columns if not set); delete accepts no columns. */
    internal fun acceptedColumns(action: ActionDecl, manifest: MiniAppManifest): List<String> = when (action.kind) {
        ActionKind.insert, ActionKind.update ->
            action.params ?: action.table?.let { manifest.tables[it] }?.columns?.keys?.toList().orEmpty()
        else -> emptyList()
    }

    /**
     * Parameters whose absence gets the call rejected, consistent with the action engine: for insert, the table's required columns without a default; update and delete need `_id`;
     * other kinds are not write actions a data source can feed into, so none.
     */
    internal fun requiredParams(action: ActionDecl, manifest: MiniAppManifest): List<String> = when (action.kind) {
        ActionKind.insert -> action.table?.let { manifest.tables[it] }?.columns.orEmpty()
            .filter { (_, d) -> d.required && d.default == null }.keys.toList()
        ActionKind.update, ActionKind.delete -> listOf("_id")
        else -> emptyList()
    }

    private fun present(v: JsonElement?): Boolean = when (v) {
        null, JsonNull -> false
        is JsonPrimitive -> !v.isString || v.content.isNotBlank()
        else -> true
    }
}
