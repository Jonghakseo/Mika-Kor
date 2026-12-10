// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.capsule.CapsuleLauncher
import com.wangzan101.mika.capsule.LaunchEntry
import com.wangzan101.mika.capsule.LaunchSlot
import com.wangzan101.mika.capsule.launchIcon
import com.wangzan101.mika.chat.ui.ChatCopy
import com.wangzan101.mika.miniapp.MiniApps
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.settings.RecommendedTask
import com.wangzan101.mika.settings.ui.SettingsFocusKey
import com.wangzan101.mika.ui.components.ActionSheet
import com.wangzan101.mika.ui.components.FooterNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaSwitch
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.ReorderableRow
import com.wangzan101.mika.ui.components.SheetAction
import com.wangzan101.mika.ui.components.focusHighlightTarget
import com.wangzan101.mika.ui.components.rememberReorderableRowsState
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.voice.SpeechChoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

/**
 * Settings › Floating capsule › Capsule shortcuts:
 * at the top are the "Shows up on its own" status shortcut and Hide (grey text, not tappable); in the middle are the four fixed slots: tap a row to swap in a candidate, hold the handle and drag to reorder
 * (with a screen reader each row has "Move up" and "Move down"); at the bottom is "Hold capsule to talk". Changes are saved immediately and the capsule follows.
 */
@Composable
fun CapsuleEntriesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val flags = remember { FeatureFlags.get(context) }
    // Saved tasks are the same list as on the chat screen; if not read yet, read them once first (same as Settings › Saved tasks)
    val store = remember {
        (context.applicationContext as? MikaApp)?.recommendedTasks?.apply {
            ensureLoaded(seed = { ChatCopy.recommendationSeeds() }, retired = { ChatCopy.retiredRecommendationSeeds(context.applicationContext) })
        }
    }
    val saved by remember(store) { store?.tasks ?: MutableStateFlow(emptyList()) }.collectAsState()
    val slots by remember(flags) { flags.capsuleSlotsChanges() }.collectAsState(flags.capsuleSlots())
    val holdToTalk by remember(flags) { flags.capsuleHoldToTalkChanges() }.collectAsState(flags.capsuleHoldToTalk())
    // When voice is off the arc has no "Talk", and a deleted slot is not replaced with it either (same logic as the arc, see CapsuleLauncher.resolve)
    val speech by remember { (context.applicationContext as? MikaApp)?.speech?.choice ?: MutableStateFlow(SpeechChoice.Off) }.collectAsState()
    // Names of the mini apps pinned in the four slots: the registry is read once in the background only when such a slot exists; if it was not read (null), that slot falls back to "Mini app" and is not treated as deleted
    val hasMiniApp = slots.any { it.entry == LaunchEntry.MiniApp }
    val miniApps by produceState<Map<String, String>?>(null, hasMiniApp) {
        value = if (!hasMiniApp) null else withContext(Dispatchers.IO) {
            runCatching { MiniApps.get(context).store.list().associate { it.id to it.name } }.getOrNull()
        }
    }
    val shown = CapsuleLauncher.resolve(slots, saved, canTalk = speech != SpeechChoice.Off, miniApps = miniApps)
    var swapping by remember { mutableStateOf<Int?>(null) }
    val scroll = rememberScrollState()
    val reorder = rememberReorderableRowsState(
        ids = slots.map(CapsuleLauncher::key), scroll = scroll,
        onStart = {},
        onSave = { order ->
            // Map the dragged order back to the four slots; if it is not an arrangement of these four, reorder returns them unchanged, so nothing is saved with duplicates or missing slots
            flags.setCapsuleSlots(CapsuleLauncher.reorder(slots, order))
            true
        },
    )
    val c = MikaTheme.colors

    PageScaffold(stringResource(R.string.capsule_entries_title), onBack, scrollState = scroll,
        viewportModifier = Modifier.onGloballyPositioned { reorder.viewport = it.boundsInWindow() }) {
        GroupLabel(stringResource(R.string.capsule_entries_auto))
        GroupCard(note = stringResource(R.string.capsule_entries_auto_foot)) {
            ListRow(
                MikaIcons.Spark, stringResource(R.string.capsule_entries_status), stringResource(R.string.capsule_entries_status_detail),
                first = true, titleColor = c.ink3,
            )
            ListRow(MikaIcons.EyeOff, stringResource(R.string.capsule_arc_hide), stringResource(R.string.capsule_entries_hide_detail), titleColor = c.ink3)
        }

        GroupLabel(stringResource(R.string.capsule_entries_fixed))
        GroupCard(note = stringResource(R.string.capsule_entries_fixed_foot)) {
            slots.forEachIndexed { index, slot ->
                val id = CapsuleLauncher.key(slot)
                key(id) {
                    ReorderableRow(reorder, id, index, "capsule-entry-drag-$index") { first, dragHandle ->
                        val task = savedTask(slot, saved)
                        ListRow(
                            launchIcon(slot.entry), slotLabel(slot, task, miniApps),
                            // A deleted entry (saved task, mini app): state which shortcut the arc currently uses in its place
                            subtitle = shown.getOrNull(index)?.takeIf { slot.entry.hasId && it != slot }
                                ?.let { stringResource(R.string.capsule_entries_deleted_detail, slotLabel(it, savedTask(it, saved), miniApps)) },
                            first = first, titleMaxLines = 1,
                            onClick = { if (!reorder.busy) swapping = index },
                            modifier = Modifier.testTag("capsule-entry-$index"),
                        ) { dragHandle() }
                    }
                }
            }
        }

        GroupCard(note = stringResource(R.string.capsule_entries_hold_to_talk_foot)) {
            ListRow(
                MikaIcons.Mic, stringResource(R.string.capsule_entries_hold_to_talk), first = true,
                onClick = { flags.setCapsuleHoldToTalk(!holdToTalk) },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.CAPSULE_HOLD_TO_TALK),
            ) {
                MikaSwitch(holdToTalk, flags::setCapsuleHoldToTalk, Modifier.testTag("capsule-hold-to-talk"))
            }
        }
    }

    val index = swapping
    val current = index?.let(slots::getOrNull)
    if (index != null && current != null) {
        val title = stringResource(R.string.capsule_entries_swap, slotLabel(current, savedTask(current, saved), miniApps))
        val actions = CapsuleLauncher.candidates(slots, saved).map { candidate ->
            SheetAction(slotLabel(candidate, savedTask(candidate, saved)), launchIcon(candidate.entry)) {
                // The candidates exclude what is already in the four slots, so a swap always leaves four distinct ones (replace guards this once more)
                flags.setCapsuleSlots(CapsuleLauncher.replace(slots, index, candidate))
            }
        }
        ActionSheet(title, actions, onDismiss = { swapping = null })
    }
}

/** The saved task swapped into this slot; null when the slot is not a saved task or that task has been deleted. */
private fun savedTask(slot: LaunchSlot, saved: List<RecommendedTask>): RecommendedTask? =
    if (slot.entry == LaunchEntry.Saved) saved.firstOrNull { it.id == slot.taskId } else null

/**
 * A slot's name: a saved task uses its title, or "Deleted saved task" when it has been deleted; a mini app uses its name ("Mini app" while [miniApps] has not been read yet),
 * or "Deleted mini app" when the registry was read but it is not there.
 */
@Composable
private fun slotLabel(slot: LaunchSlot, task: RecommendedTask?, miniApps: Map<String, String>? = null): String = when (slot.entry) {
    LaunchEntry.MiniApp -> when (val name = miniAppSlotName(slot.taskId, miniApps)) {
        MiniAppSlotName.Loading -> CapsuleLauncher.label(slot.entry)
        is MiniAppSlotName.Named -> name.name
        MiniAppSlotName.Deleted -> stringResource(R.string.miniapp_capsule_deleted)
    }
    LaunchEntry.Saved -> task?.title ?: stringResource(R.string.capsule_entries_deleted)
    else -> CapsuleLauncher.label(slot.entry)
}

/** What a slot pinned to a mini app is called: the registry is not read yet, its name was read, or the registry was read but it is not there (deleted). */
internal sealed interface MiniAppSlotName {
    data object Loading : MiniAppSlotName
    data class Named(val name: String) : MiniAppSlotName
    data object Deleted : MiniAppSlotName
}

/** [miniApps] maps id → name from the registry; null while not read yet. */
internal fun miniAppSlotName(appId: String?, miniApps: Map<String, String>?): MiniAppSlotName = when {
    miniApps == null -> MiniAppSlotName.Loading
    else -> miniApps[appId]?.let(MiniAppSlotName::Named) ?: MiniAppSlotName.Deleted
}
