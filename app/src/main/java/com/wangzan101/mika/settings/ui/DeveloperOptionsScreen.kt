// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings.ui

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.wangzan101.mika.core.agent.SpeedFlags
import com.wangzan101.mika.ui.components.FooterNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaSwitch
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.task.ui.RunMetricsCopy
import com.wangzan101.mika.task.ui.TraceSettingsRows

/** One engineering switch: [id] is used as the test tag, [change] computes the whole set of switches after this item is changed. */
data class DevSwitch(
    val id: String, val title: String, val subtitle: String, val checked: Boolean, val change: (Boolean) -> SpeedFlags,
)

/** The two groups in developer options: speed (verified, mostly on by default) and experiments (off by default). Switch values and storage ([SpeedFlags]) are unchanged. */
object DeveloperSwitches {
    fun speed(flags: SpeedFlags): List<DevSwitch> = listOf(
        DevSwitch("adaptive-vision", tr(R.string.dev_adaptive), tr(R.string.dev_adaptive_sub), flags.adaptiveVision) { flags.copy(adaptiveVision = it) },
        DevSwitch("inline-screen", tr(R.string.dev_inline), tr(R.string.dev_inline_sub), flags.inlineScreen) { flags.copy(inlineScreen = it) },
        DevSwitch("batch-steps", tr(R.string.dev_batch), tr(R.string.dev_batch_sub), flags.batchSteps) { flags.copy(batchSteps = it) },
        DevSwitch("deep-links", tr(R.string.dev_deep_links), tr(R.string.dev_deep_links_sub), flags.deepLinks) { flags.copy(deepLinks = it) },
        DevSwitch("light-steps", tr(R.string.dev_light), tr(R.string.dev_light_sub), flags.lightSteps) { flags.copy(lightSteps = it) },
    )

    fun experimental(flags: SpeedFlags): List<DevSwitch> = listOf(
        DevSwitch("replay", tr(R.string.dev_replay), tr(R.string.dev_replay_sub), flags.replay) { flags.copy(replay = it) },
        DevSwitch("tables-at-birth", tr(R.string.dev_screen_tables), tr(R.string.dev_screen_tables_sub), flags.tablesAtBirth) { flags.copy(tablesAtBirth = it) },
    )
}

/** The "How Mika works" group: the global Ask / Autonomous switch on the Task running page. */
object AutonomyCopy {
    val GROUP: String get() = tr(R.string.dev_group)
    val TITLE: String get() = tr(R.string.dev_autonomy)
    val SUBTITLE: String get() = tr(R.string.dev_autonomy_sub)
}

val DEVELOPER_NOTE: String get() = tr(R.string.dev_note)

/** "Vision grounding verified" for the current vision model: [model] is its model name. */
data class GroundingSetting(val model: String, val verified: Boolean)

object GroundingCopy {
    val GROUP: String get() = tr(R.string.cap_vision)
    val TITLE: String get() = tr(R.string.dev_grounding)

    fun subtitle(model: String) = tr(R.string.dev_grounding_sub, model)
}

/**
 * Settings › Advanced › Developer options: the speed and experiment switch groups;
 * when there is a vision model, also its "Vision grounding verified" (hidden when [grounding] is null); last, the entry point to "Run stats" (hidden when [onOpenRunStats] is null).
 * [scrollState] is passed in by the side that switches pages, so that coming back from "Run stats" or the device directory lands at the previous position.
 */
@Composable
fun DeveloperOptionsScreen(
    speed: SpeedFlags,
    onSpeed: (SpeedFlags) -> Unit,
    onBack: () -> Unit,
    grounding: GroundingSetting? = null,
    onGrounding: (Boolean) -> Unit = {},
    onOpenRunStats: (() -> Unit)? = null,
    deviceFiles: Boolean = false,
    onDeviceFiles: (Boolean) -> Unit = {},
    onDeviceDirectories: (() -> Unit)? = null,
    /** "Mini app self-test": returns the failed items, empty means all passed; the row is hidden when null. */
    onMiniAppSelfTest: (suspend () -> List<String>)? = null,
    /** "Install sample mini apps": once installed, it opens the expense tracker; when it throws, this row shows the reason. Hidden when null. */
    onInstallMiniAppSamples: (suspend () -> Unit)? = null,
    scrollState: ScrollState = rememberScrollState(),
) {
    val scope = rememberCoroutineScope()
    var selfTest by remember { mutableStateOf<String?>(null) }
    var samples by remember { mutableStateOf<String?>(null) }
    PageScaffold(tr(R.string.settings_developer), onBack, scrollState = scrollState) {
        GroupLabel(tr(R.string.dev_speed))
        SwitchGroup(DeveloperSwitches.speed(speed), onSpeed)
        GroupLabel(tr(R.string.dev_experiments))
        SwitchGroup(DeveloperSwitches.experimental(speed), onSpeed) {
            ListRow(null, tr(R.string.dev_device_files), note = tr(R.string.dev_device_files_sub), onClick = { onDeviceFiles(!deviceFiles) }) {
                MikaSwitch(deviceFiles, onDeviceFiles, Modifier.testTag("dev-device-files"))
            }
            if (onDeviceDirectories != null) {
                ListRow(null, tr(R.string.device_dirs_entry), onClick = onDeviceDirectories) { RowChevron() }
            }
            if (onMiniAppSelfTest != null) {
                val running = tr(R.string.dev_miniapp_selftest_running)
                val passed = tr(R.string.dev_miniapp_selftest_passed)
                val failed = tr(R.string.dev_miniapp_selftest_failed)
                ListRow(
                    null, tr(R.string.dev_miniapp_selftest), selfTest ?: tr(R.string.dev_miniapp_selftest_sub),
                    onClick = {
                        if (selfTest != running) {
                            selfTest = running
                            scope.launch {
                                val fails = runCatching { onMiniAppSelfTest() }.getOrElse { listOf("self-test crashed: $it") }
                                selfTest = if (fails.isEmpty()) passed else failed.format(fails.size, fails.joinToString("; "))
                            }
                        }
                    },
                    modifier = Modifier.testTag("dev-miniapp-selftest"),
                ) { RowChevron() }
            }
            if (onInstallMiniAppSamples != null) {
                val running = tr(R.string.dev_miniapp_selftest_running)
                val failed = tr(R.string.dev_miniapp_samples_failed)
                ListRow(
                    null, tr(R.string.dev_miniapp_samples), samples ?: tr(R.string.dev_miniapp_samples_sub),
                    onClick = {
                        if (samples != running) {
                            samples = running
                            scope.launch {
                                samples = runCatching { onInstallMiniAppSamples() }.exceptionOrNull()?.let { failed.format(it.message ?: it.toString()) }
                            }
                        }
                    },
                    modifier = Modifier.testTag("dev-miniapp-samples"),
                ) { RowChevron() }
            }
        }
        if (grounding != null) {
            GroupLabel(GroundingCopy.GROUP)
            GroupCard {
                ListRow(null, GroundingCopy.TITLE, GroundingCopy.subtitle(grounding.model), first = true, onClick = { onGrounding(!grounding.verified) }) {
                    MikaSwitch(grounding.verified, onGrounding, Modifier.testTag("dev-grounding-verified"))
                }
            }
        }
        GroupLabel(tr(R.string.dev_run_log))
        GroupCard(note = DEVELOPER_NOTE) {
            TraceSettingsRows()
            if (onOpenRunStats != null) {
                ListRow(null, RunMetricsCopy.STATS_TITLE, onClick = onOpenRunStats) { RowChevron() }
            }
        }
    }
}

@Composable
private fun SwitchGroup(switches: List<DevSwitch>, onSpeed: (SpeedFlags) -> Unit, extra: @Composable () -> Unit = {}) {
    GroupCard {
        switches.forEachIndexed { i, s ->
            // The whole row is tappable: the switch is small, the row is big
            ListRow(null, s.title, s.subtitle, first = i == 0, onClick = { onSpeed(s.change(!s.checked)) }) {
                MikaSwitch(s.checked, { onSpeed(s.change(it)) }, Modifier.testTag("dev-${s.id}"))
            }
        }
        extra()
    }
}
