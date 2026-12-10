// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule

import androidx.annotation.StringRes
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.i18n.trPlural
import com.wangzan101.mika.settings.RecommendedTask
import com.wangzan101.mika.settings.TaskTemplate

/**
 * Shortcuts that can be put in the four fixed slots of the arc after tapping the capsule; [Saved] is one saved task and [MiniApp] is one mini app (both IDs are in [LaunchSlot.taskId]).
 * Only append: the stored form is matched by name, so old stored forms still read back.
 */
enum class LaunchEntry { AskScreen, Talk, Type, Favorites, NewChat, VoiceCall, Teach, OpenMika, Saved, MiniApp;
    /** This slot carries an ID ([LaunchSlot.taskId]): saved task, mini app. */
    val hasId: Boolean get() = this == Saved || this == MiniApp
}

/** A saved task was tapped: [Send] sends it directly, [Fill] first fills in its blanks in the card, then sends. */
enum class SavedAction { Send, Fill }

/**
 * Filling in a saved task's blanks in the card, same rules as the chat screen's TaskFillDialog: [fields] are the blanks in the prompt, at most
 * [TaskTemplate.MAX_FIELDS] of them (with [tooMany] none may be sent); [values] corresponds to [fields] one to one.
 * Only when every field is filled (spaces alone do not count) is there a [text], the filled-in prompt, which never goes out with `{{…}}`; otherwise null and the send key cannot be tapped.
 */
data class SavedFill(val task: RecommendedTask, val values: List<String> = List(shownFields(task).size) { "" }) {
    val fields: List<String> get() = shownFields(task)
    val tooMany: Boolean get() = TaskTemplate.fields(task.prompt).size > TaskTemplate.MAX_FIELDS
    val text: String? get() = TaskTemplate.render(task.prompt, fields.zip(values).toMap())

    fun with(index: Int, value: String): SavedFill = copy(values = values.toMutableList().also { it[index] = value })
}

private fun shownFields(task: RecommendedTask) = TaskTemplate.fields(task.prompt).take(TaskTemplate.MAX_FIELDS)

/** One of the four fixed slots: when [entry] is [LaunchEntry.Saved], [taskId] is that saved task's ID; when it is [LaunchEntry.MiniApp], it is the mini app's ID; otherwise null. */
data class LaunchSlot(val entry: LaunchEntry, val taskId: String? = null)

/** What holding the capsule does: [Talk] hold to talk; [Ignore] nothing ("Hold capsule to talk" is off); [Tap] treated as a tap as before (when talking is not possible anyway). */
enum class CapsuleLongPress { Talk, Ignore, Tap }

/** A button in the arc, from top to bottom: status shortcut (only when something is going on), unseen results, the four fixed slots, hide. */
sealed interface ArcItem {
    /** What the capsule is currently about: [title] is that item's title; [count] is only set for [CapsuleKind.Notice] (number of unseen notices). For the text see [CapsuleLauncher.statusLabel]. */
    data class Status(val kind: CapsuleKind, val title: String?, val count: Int = 0) : ArcItem

    /**
     * The finished, not-yet-seen one (see [CapsuleModel.unseen]): it stays even after the capsule has gone back to another look (idle, running a new one);
     * tapping opens the card for conversation [conversationId]. [kind] is done / didn't work out / stopped; text and icon match the status shortcut's "See result".
     */
    data class Result(val kind: CapsuleKind, val title: String?, val conversationId: String) : ArcItem {
        val status: Status get() = Status(kind, title)
    }

    /** One of the four fixed slots; [label] is the text shown next to the button (a saved task uses its title). */
    data class Slot(val slot: LaunchSlot, val label: String) : ArcItem

    /** Whether this is the "Ask about this screen" slot: only holding this slot enters region capture; the other shortcuts do not. */
    fun isAskScreen(): Boolean = this is Slot && slot.entry == LaunchEntry.AskScreen

    /** Hide the capsule. Cannot be swapped or removed. */
    data object Hide : ArcItem
}

/**
 * Pure logic of the arc shortcuts: how the four fixed slots are stored, which buttons are assembled right now, and which conversation the four fixed slots send to. No disk reads.
 */
object CapsuleLauncher {
    /** The four slots when never set or unreadable: Ask about this screen, Talk, Type, Saved tasks. */
    val DEFAULT: List<LaunchSlot> = listOf(LaunchEntry.AskScreen, LaunchEntry.Talk, LaunchEntry.Type, LaunchEntry.Favorites).map { LaunchSlot(it) }

    private const val SLOTS = 4

    /** Read back the stored four slots (format see [format]); if unreadable, not exactly four, or with duplicates, return [DEFAULT] as a whole, never a partial set. */
    fun parse(raw: String?): List<LaunchSlot> {
        val slots = raw?.split(',')?.map { slot(it) ?: return DEFAULT } ?: return DEFAULT
        return if (slots.size == SLOTS && slots.distinct().size == SLOTS) slots else DEFAULT
    }

    /** Stored as `AskScreen,Talk,Type,Saved:<ID>`; a mini app slot is `MiniApp:<ID>`. */
    fun format(slots: List<LaunchSlot>): String =
        slots.joinToString(",") { if (it.entry.hasId) "${it.entry.name}:${it.taskId}" else it.entry.name }

    private fun slot(token: String): LaunchSlot? {
        val name = token.substringBefore(':')
        val id = token.substringAfter(':', missingDelimiterValue = "")
        val entry = LaunchEntry.entries.firstOrNull { it.name == name } ?: return null
        return when {
            entry.hasId -> if (id.isBlank()) null else LaunchSlot(entry, id)
            ':' in token -> null
            else -> LaunchSlot(entry)
        }
    }

    /**
     * What the screen reader announces for "tap the capsule": when a sentence is flashing on the capsule and tapping opens Mika, it is Open Mika; in the arc-opening look ([opensArc]) it is Open shortcuts;
     * for urgent items and when the app is handed to you, it is still expanding to see that item.
     */
    fun tapLabel(kind: CapsuleKind, noteOpensMika: Boolean): String = when {
        noteOpensMika -> tr(R.string.capsule_voice_open)
        opensArc(kind) -> tr(R.string.capsule_arc_open_shortcuts)
        else -> tr(R.string.capsule_expand)
    }

    /** Whether tapping the capsule opens the arc: for urgent items, or when the app has been handed to you, it still expands the card directly. */
    fun opensArc(kind: CapsuleKind): Boolean = !kind.needsYou && kind != CapsuleKind.HandedOver

    /**
     * The buttons in the arc right now: status shortcut (none for [CapsuleKind.Idle]; for [CapsuleKind.Notice] it carries the number of unseen notices) + unseen results ([unseen],
     * not repeated when the capsule is currently about that one) + the four slots ([resolve]) + hide.
     * When [canTalk] is false (voice not enabled) "Talk" is removed.
     * [miniApps] are the mini apps that exist now (ID → name); null means not read yet, in which case the mini app slot stays, labelled "Mini apps" as the default.
     */
    fun items(view: CapsuleView.Shown, statusTitle: String?, slots: List<LaunchSlot>, saved: List<RecommendedTask>, canTalk: Boolean,
              miniApps: Map<String, String>? = null, unseen: List<CardRun> = emptyList()): List<ArcItem> {
        val status = if (view.kind == CapsuleKind.Idle) null
        else ArcItem.Status(view.kind, statusTitle, if (view.kind == CapsuleKind.Notice) view.count else 0)
        val results = unseen.filter { it.run.key != view.runKey }
            .map { ArcItem.Result(it.kind, oneLineTitle(it.run.goal), it.run.conversationId) }
        val four = resolve(slots, saved, canTalk, miniApps).mapNotNull { slot ->
            when (slot.entry) {
                LaunchEntry.Saved -> saved.firstOrNull { it.id == slot.taskId }?.let { ArcItem.Slot(slot, it.title) }
                LaunchEntry.MiniApp -> ArcItem.Slot(slot, miniApps?.get(slot.taskId)?.takeIf { it.isNotBlank() } ?: label(slot.entry))
                else -> ArcItem.Slot(slot, label(slot.entry))
            }
        }.filter { canTalk || it.slot.entry != LaunchEntry.Talk }
        return listOfNotNull(status) + results + four + ArcItem.Hide
    }

    /** Squash the task goal into one line as the title on the shortcut; null when blank. */
    fun oneLineTitle(goal: String): String? = goal.replace(Regex("\\s+"), " ").trim().takeIf { it.isNotEmpty() }

    /**
     * What the four slots actually are right now (same length as [slots]): a slot whose swapped-in saved task has been deleted becomes the first default shortcut not yet in the four slots ([DEFAULT]),
     * and once all defaults are present, another shortcut ([EXTRA]), so it never collides with another slot and no slot is missing; when [canTalk] is false it does not become the unusable "Talk".
     * The settings row that says what it was replaced with is computed the same way. The mini app slot likewise: when [miniApps] has been read (not null) and does not contain it, it counts as deleted;
     * while not read yet, it is left alone.
     */
    fun resolve(slots: List<LaunchSlot>, saved: List<RecommendedTask>, canTalk: Boolean, miniApps: Map<String, String>? = null): List<LaunchSlot> {
        fun gone(slot: LaunchSlot) = when (slot.entry) {
            LaunchEntry.Saved -> saved.none { it.id == slot.taskId }
            LaunchEntry.MiniApp -> miniApps != null && slot.taskId !in miniApps
            else -> false
        }
        val taken = slots.filterNot(::gone).toMutableSet()
        return slots.map { slot ->
            if (!gone(slot)) slot
            else (DEFAULT + EXTRA).firstOrNull { it !in taken && (canTalk || it.entry != LaunchEntry.Talk) }?.also { taken += it } ?: slot
        }
    }

    /**
     * The stored four slots after mini app [appId] is deleted: the slot pinning it becomes the shortcut [resolve] would put in a deleted slot (a default shortcut not yet in the four slots, then another shortcut);
     * other slots are untouched; returned as is when it was not pinned.
     */
    fun unpin(slots: List<LaunchSlot>, appId: String, canTalk: Boolean): List<LaunchSlot> {
        val mine = LaunchSlot(LaunchEntry.MiniApp, appId)
        if (mine !in slots) return slots
        val taken = slots.filter { it != mine }.toMutableSet()
        return slots.map { slot ->
            if (slot != mine) slot
            else (DEFAULT + EXTRA).firstOrNull { it !in taken && (canTalk || it.entry != LaunchEntry.Talk) }?.also { taken += it } ?: slot
        }
    }

    /** Text next to the status shortcut: See progress, See result (with done / didn't work out / stopped), See background page, or the number of notices. When the task name is unavailable (blank) that part is left out. */
    fun statusLabel(item: ArcItem.Status): String {
        val title = item.title?.takeIf { it.isNotBlank() }
        fun progress() = if (title == null) tr(R.string.capsule_arc_progress_untitled) else tr(R.string.capsule_arc_progress, title)
        fun result(@StringRes state: Int) = if (title == null) tr(R.string.capsule_arc_result_untitled, tr(state))
            else tr(R.string.capsule_arc_result, title, tr(state))
        return when (item.kind) {
            CapsuleKind.Running, CapsuleKind.Held -> progress()
            CapsuleKind.Done -> result(R.string.capsule_done)
            CapsuleKind.Failed -> result(R.string.capsule_failed)
            CapsuleKind.Cancelled -> result(R.string.capsule_stopped)
            CapsuleKind.KeptPage -> tr(R.string.capsule_arc_kept_page)
            CapsuleKind.Notice -> trPlural(R.plurals.capsule_arc_notices, item.count)
            // Urgent items and handed-to-you do not open the arc ([opensArc]), and idle has no status shortcut ([items]): never reached here, so treat as See progress
            CapsuleKind.HandedOver, CapsuleKind.NeedTakeover, CapsuleKind.NeedConfirm, CapsuleKind.NeedAnswer,
            CapsuleKind.NeedStep, CapsuleKind.Idle -> progress()
        }
    }

    /** While the arc is open, the capsule changed to a look where tapping expands the card directly (urgent item, handed to you): the arc collapses, so it does not cover that item. */
    fun closesOnChange(open: Boolean, kind: CapsuleKind): Boolean = open && !opensArc(kind)

    /** Which conversation the four fixed slots send to: while a task has not ended, open a new conversation instead of cutting into it; otherwise the one the idle card continues ([idle]). */
    fun target(runs: List<CardRun>, idle: CardView.Chat): CardView.Chat = busyTarget(runs) ?: idle

    /** Know the target without reading disk: while a task has not ended it is a new conversation (see [target]); otherwise null, and the one the idle card continues must be read first. */
    fun busyTarget(runs: List<CardRun>): CardView.Chat? =
        if (runs.any { it.kind.active }) CardView.Chat(null, fresh = true) else null

    /** Whether a tapped shortcut still counts once the disk read finishes: not when the capsule is gone ([kind] is null) or has become urgent or handed to you (a look that does not open the arc). */
    fun keepsLaunch(kind: CapsuleKind?): Boolean = kind != null && opensArc(kind)

    /** What to do when a saved task is tapped: fill in first only if it is marked for filling ([RecommendedTask.fillIn]) and the prompt really has blanks; otherwise send directly (same choice as the chat screen). */
    fun savedAction(task: RecommendedTask): SavedAction =
        if (task.fillIn && TaskTemplate.fields(task.prompt).isNotEmpty()) SavedAction.Fill else SavedAction.Send

    /** Shortcuts that can be swapped into the four fixed slots but are not among the default four (saved tasks are counted separately, see [candidates]). */
    private val EXTRA = listOf(LaunchEntry.NewChat, LaunchEntry.VoiceCall, LaunchEntry.Teach, LaunchEntry.OpenMika).map { LaunchSlot(it) }

    /**
     * What a slot tapped in settings can be swapped to: New chat, voice call, Teach Mika, Open Mika, each saved task ([saved]), and those of the default four not currently in the slots.
     * Those already in the four slots (including the tapped slot itself) are not listed, so a swap never collides with another slot.
     */
    fun candidates(slots: List<LaunchSlot>, saved: List<RecommendedTask>): List<LaunchSlot> =
        (EXTRA + saved.map { LaunchSlot(LaunchEntry.Saved, it.id) } + DEFAULT).filter { it !in slots }.distinct()

    /** Replace slot [index] with [slot]. Returned as is when [slot] is already in another slot or [index] is not one of the four: what is stored is always four distinct ones (otherwise [parse] would return the whole default). */
    fun replace(slots: List<LaunchSlot>, index: Int, slot: LaunchSlot): List<LaunchSlot> {
        if (index !in slots.indices || slots.withIndex().any { (i, s) -> i != index && s == slot }) return slots
        return slots.toMutableList().also { it[index] = slot }
    }

    /** A slot's key in the settings list (for drag reordering), the same as its stored form, e.g. `Type`, `Saved:<ID>`, `MiniApp:<ID>`; the four slots are distinct, so the keys are too. */
    fun key(slot: LaunchSlot): String = format(listOf(slot))

    /** Reorder the four slots by the dragged order [keys] (see [key]); returned as is when [keys] is not a permutation of these four slots. */
    fun reorder(slots: List<LaunchSlot>, keys: List<String>): List<LaunchSlot> {
        val byKey = slots.associateBy(::key)
        if (keys.size != slots.size || keys.toSet() != byKey.keys) return slots
        return keys.map(byKey::getValue)
    }

    /** What holding the capsule does: when talking is not possible ([canTalk] is false) it is a tap as before; when it is, it depends on whether "Hold capsule to talk" is on ([holdToTalk]); when off it does nothing. */
    fun longPress(canTalk: Boolean, holdToTalk: Boolean): CapsuleLongPress = when {
        !canTalk -> CapsuleLongPress.Tap
        holdToTalk -> CapsuleLongPress.Talk
        else -> CapsuleLongPress.Ignore
    }

    /** Name of a shortcut in the four fixed slots (shared by settings and the arc); [LaunchEntry.Saved] should use that saved task's title, this only gives a default. */
    fun label(entry: LaunchEntry): String = when (entry) {
        LaunchEntry.AskScreen -> tr(R.string.capsule_arc_ask_screen)
        LaunchEntry.Talk -> tr(R.string.capsule_arc_talk)
        LaunchEntry.Type -> tr(R.string.capsule_arc_type)
        LaunchEntry.Favorites -> tr(R.string.recommendations_title)
        LaunchEntry.NewChat -> tr(R.string.capsule_arc_new_chat)
        LaunchEntry.VoiceCall -> tr(R.string.capsule_arc_voice_call)
        LaunchEntry.Teach -> tr(R.string.capsule_arc_teach)
        LaunchEntry.OpenMika -> tr(R.string.capsule_arc_open_mika)
        // A saved task slot uses the task title, see [items]; reaching here means the caller did not pass a title
        LaunchEntry.Saved -> tr(R.string.recommendations_title)
        // A mini app slot uses its name, see [items]; this is used while the name has not been read yet
        LaunchEntry.MiniApp -> tr(R.string.miniapp_flag_title)
    }
}
