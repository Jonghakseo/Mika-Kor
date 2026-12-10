// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import android.content.Context
import android.content.SharedPreferences
import com.wangzan101.mika.capsule.CapsuleCardScale
import com.wangzan101.mika.capsule.CapsuleDock
import com.wangzan101.mika.capsule.CardDocking
import com.wangzan101.mika.capsule.CapsuleIdleOpacity
import com.wangzan101.mika.capsule.CapsuleLauncher
import com.wangzan101.mika.capsule.CapsuleMode
import com.wangzan101.mika.capsule.DockSide
import com.wangzan101.mika.capsule.LaunchSlot
import com.wangzan101.mika.core.agent.SpeedFlags
import com.wangzan101.mika.core.cap.phone.OperatingPace
import com.wangzan101.mika.core.learn.knowledge.GuideCatalog
import com.wangzan101.mika.chat.AutoArchive
import com.wangzan101.mika.core.model.usage.ProactiveBudget
import com.wangzan101.mika.core.model.usage.TokenBudgetLimits
import com.wangzan101.mika.task.ParallelCapability
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import java.time.LocalTime

/** Feature switches. Speed switches are stored in the [SpeedFlags.describe] format; the evaluation runner can override them with arguments. */
class FeatureFlags(private val prefs: SharedPreferences) {
    fun scheduledQuietHours(): ScheduledQuietHours {
        val parts = prefs.getString(SCHEDULED_QUIET_HOURS, null)?.split(',')
        if (parts?.size != 3) return ScheduledQuietHours.DEFAULT
        return runCatching {
            ScheduledQuietHours(parts[0].toBooleanStrict(), LocalTime.parse(parts[1]), LocalTime.parse(parts[2]))
        }.getOrDefault(ScheduledQuietHours.DEFAULT)
    }

    fun setScheduledQuietHours(hours: ScheduledQuietHours) {
        prefs.edit().putString(SCHEDULED_QUIET_HOURS, "${hours.enabled},${hours.start},${hours.end}").apply()
    }

    fun personalStart(): Boolean = prefs.getBoolean(PERSONAL_START, false)

    /** Automatically dismiss splash ads when the user opens an App themselves (Apps opened in Mika tasks always get them dismissed). On by default. */
    fun splashSkip(): Boolean = prefs.getBoolean(SPLASH_SKIP, true)

    fun setSplashSkip(on: Boolean) {
        prefs.edit().putBoolean(SPLASH_SKIP, on).apply()
    }

    fun setPersonalStart(on: Boolean) {
        prefs.edit().putBoolean(PERSONAL_START, on).apply()
    }

    /** Apply each default-value upgrade not yet done (see [SPEED_UPGRADES]) once; after an upgrade, if the user turns a switch off by hand it stays off. */
    fun speedFlags(): SpeedFlags {
        val flags = prefs.getString(SPEED_FLAGS, null)?.let { runCatching { SpeedFlags.parse(it) }.getOrNull() } ?: SpeedFlags.OFF
        val pending = SPEED_UPGRADES.filter { (key, _) -> !prefs.getBoolean(key, false) }
        if (pending.isEmpty()) return flags
        val upgraded = pending.fold(flags) { f, (_, upgrade) -> upgrade(f) }
        setSpeed(upgraded)
        return upgraded
    }

    fun setSpeed(flags: SpeedFlags) {
        val edit = prefs.edit().putString(SPEED_FLAGS, flags.describe())
        SPEED_UPGRADES.forEach { (key, _) -> edit.putBoolean(key, true) }
        edit.commit()
    }

    /** At most how many tasks operate the phone at once (phone seats, set by the user, 1-3); the actual number of seats also depends on the device, see ParallelCapability. */
    fun parallelMax(): Int = prefs.getInt(PARALLEL_MAX, ParallelCapability.DEFAULT_MAX)

    fun setParallelMax(max: Int) {
        prefs.edit().putInt(PARALLEL_MAX, max).commit()
    }

    /** Maximum steps per task; null means no limit. No limit by default; takes effect from the next task. */
    fun taskStepLimit(): Int? = prefs.getInt(TASK_STEP_LIMIT, 0).takeIf { it in 1..MAX_TASK_STEP_LIMIT }

    fun setTaskStepLimit(limit: Int?) {
        prefs.edit().putInt(TASK_STEP_LIMIT, (limit ?: 0).coerceIn(0, MAX_TASK_STEP_LIMIT)).commit()
    }

    /**
     * Maximum minutes a scheduled task may run at a time (unattended: if it gets stuck nobody stops it); null means no limit. No limit by default; like the step limit, takes effect from the next trigger.
     * Only the levels in [TRIGGER_RUN_MINUTES] are accepted; any other stored value counts as no limit.
     */
    fun triggerRunMinutes(): Int? = prefs.getInt(TRIGGER_RUN_LIMIT, 0).takeIf { it in TRIGGER_RUN_MINUTES }

    fun setTriggerRunMinutes(minutes: Int?) {
        prefs.edit().putInt(TRIGGER_RUN_LIMIT, minutes?.takeIf { it in TRIGGER_RUN_MINUTES } ?: 0).commit()
    }

    /**
     * Maximum total minutes sandbox commands may run in one task (work like installing dependencies or compiling easily goes over); only the levels in [SANDBOX_BUDGET_MINUTES] are accepted,
     * unset or any other stored value uses the default (matching [SANDBOX_BUDGET_MS]); takes effect from the next task.
     */
    fun sandboxBudgetMinutes(): Int =
        prefs.getInt(SANDBOX_BUDGET_LIMIT, 0).takeIf { it in SANDBOX_BUDGET_MINUTES } ?: DEFAULT_SANDBOX_BUDGET_MINUTES

    fun setSandboxBudgetMinutes(minutes: Int) {
        prefs.edit().putInt(SANDBOX_BUDGET_LIMIT, minutes.takeIf { it in SANDBOX_BUDGET_MINUTES } ?: 0).commit()
    }

    /**
     * Maximum MB of a single uploaded file (chat attachments, WeChat images, files that come with tasks sent from a computer); only the levels in [ATTACHMENT_FILE_LIMIT_MB] are accepted,
     * unset or any other stored value uses the default (matching Attachments.MAX_BYTES); a change takes effect from the next import.
     */
    fun attachmentMaxMb(): Int =
        prefs.getInt(ATTACHMENT_FILE_LIMIT, 0).takeIf { it in ATTACHMENT_FILE_LIMIT_MB } ?: DEFAULT_ATTACHMENT_FILE_LIMIT_MB

    fun attachmentMaxBytes(): Long = attachmentMaxMb().toLong() shl 20

    fun setAttachmentMaxMb(mb: Int) {
        prefs.edit().putInt(ATTACHMENT_FILE_LIMIT, mb.takeIf { it in ATTACHMENT_FILE_LIMIT_MB } ?: 0).commit()
    }

    /**
     * Maximum GB one workspace (a conversation's sandbox directory) may take; only the levels in [WORKSPACE_LIMIT_GB] are accepted,
     * unset or any other stored value uses the default ([DEFAULT_WORKSPACE_LIMIT_GB]). Sandbox commands, file tools, chat attachments, channel images and files sent from a computer all judge the workspace's remaining room by it.
     */
    fun workspaceMaxGb(): Int =
        prefs.getInt(WORKSPACE_LIMIT, 0).takeIf { it in WORKSPACE_LIMIT_GB } ?: DEFAULT_WORKSPACE_LIMIT_GB

    fun workspaceMaxBytes(): Long = workspaceMaxGb().toLong() shl 30

    /** Size levels shared by chat attachments and device file import; every read gets the current setting. */
    fun attachmentLimits() = com.wangzan101.mika.cap.sandbox.AttachmentLimits(attachmentMaxBytes(), workspaceMaxBytes())

    fun setWorkspaceMaxGb(gb: Int) {
        prefs.edit().putInt(WORKSPACE_LIMIT, gb.takeIf { it in WORKSPACE_LIMIT_GB } ?: 0).commit()
    }

    /** Total reported input plus output Tokens allowed per task; null means no limit; takes effect from the next task. */
    fun taskTokenBudget(): Long? = prefs.getLong(TASK_TOKEN_BUDGET, 0L).takeIf(TokenBudgetLimits::valid)

    fun setTaskTokenBudget(limit: Long?) {
        prefs.edit().putLong(TASK_TOKEN_BUDGET, limit?.takeIf(TokenBudgetLimits::valid) ?: 0L).commit()
    }

    /** Reported Tokens Proactive may use per day (local calendar day, summed across providers); unset or invalid uses the default; there is no "no limit". */
    fun proactiveDailyTokenBudget(): Long =
        ProactiveBudget.limitOf(prefs.getLong(PROACTIVE_DAILY_TOKEN_BUDGET, 0L))

    /** Values outside the [TokenBudgetLimits] range (including null) are stored as "unset" and read back as the default. */
    fun setProactiveDailyTokenBudget(limit: Long?) {
        prefs.edit().putLong(PROACTIVE_DAILY_TOKEN_BUDGET, limit?.takeIf(TokenBudgetLimits::valid) ?: 0L).commit()
    }

    /** Keep the screen on while working; on by default, the user can turn it off. */
    fun keepScreenOn(): Boolean = prefs.getBoolean(KEEP_SCREEN_ON, true)

    fun setKeepScreenOn(on: Boolean) {
        prefs.edit().putBoolean(KEEP_SCREEN_ON, on).commit()
    }

    /** Hide this activity in Recents; changing it is synchronized with the system by RecentsExclusion. */
    fun excludeFromRecents(): Boolean = prefs.getBoolean(EXCLUDE_FROM_RECENTS, false)

    fun setExcludeFromRecents(on: Boolean): Boolean = prefs.edit().putBoolean(EXCLUDE_FROM_RECENTS, on).commit()

    /** Whether run records keep the screen-reading frames (JPGs in the screens directory, stored in plaintext in the App's private directory); when turned off, new runs no longer store them and existing ones are deleted (#241). */
    fun keepRunScreens(): Boolean = prefs.getBoolean(KEEP_RUN_SCREENS, true)

    fun setKeepRunScreens(on: Boolean) {
        prefs.edit().putBoolean(KEEP_RUN_SCREENS, on).apply()
    }

    fun showTaskCost(): Boolean = prefs.getBoolean(SHOW_TASK_COST, false)

    fun setShowTaskCost(on: Boolean) {
        prefs.edit().putBoolean(SHOW_TASK_COST, on).apply()
    }

    /** Mute the App being operated while working; on by default, the user can turn it off. */
    fun muteTarget(): Boolean = prefs.getBoolean(MUTE_TARGET, true)

    fun setMuteTarget(on: Boolean) {
        prefs.edit().putBoolean(MUTE_TARGET, on).commit()
    }

    /**
     * Turn off system animations while working and restore them afterwards (see [com.wangzan101.mika.task.AnimationHold]); off by default, the user can turn it on.
     * System animations are shared by the whole phone: while a task runs on a background screen the user is still using the phone, and with this on, the user's own page switches have no animation either.
     */
    fun animationsOffInTasks(): Boolean = prefs.getBoolean(ANIMATIONS_OFF, false)

    fun setAnimationsOffInTasks(on: Boolean) {
        prefs.edit().putBoolean(ANIMATIONS_OFF, on).commit()
    }

    /** Pace of operating in Apps: fast (default), standard, human-like (see [OperatingPace]). */
    fun operatingPace(): OperatingPace = OperatingPace.parse(prefs.getString(OPERATING_PACE, null)) ?: OperatingPace.DEFAULT

    fun setOperatingPace(pace: OperatingPace) {
        prefs.edit().putString(OPERATING_PACE, pace.name).commit()
    }

    /**
     * Per-App operating pace overrides (package name -> level). If the list has never been initialized, first preset the Apps marked careful in the built-in App knowledge to "Human-like"
     * (see [GuideCatalog.carefulApps]); after that, runs only look at this list, and the pace in App knowledge no longer plays a part.
     * A parse failure is treated as not initialized (the next read presets again).
     */
    fun appPaceOverrides(): Map<String, OperatingPace> {
        val stored = prefs.getString(APP_PACE_OVERRIDES, null)
        if (stored != null) {
            val parsed = runCatching { parseAppPaceOverrides(stored) }.getOrNull()
            if (parsed != null) return parsed
        }
        val seeded = GuideCatalog.loadBundled().carefulApps().associateWith { OperatingPace.HUMAN }
        setAppPaceOverrides(seeded)
        return seeded
    }

    /** Write back the whole table (called after the settings page adds, removes or edits); an empty table is persisted too (the user deleting everything = explicitly no longer per App, so don't preset again). */
    fun setAppPaceOverrides(overrides: Map<String, OperatingPace>) {
        val json = overrides.toSortedMap().entries.joinToString(prefix = "{", postfix = "}") { (pkg, pace) ->
            "\"${pkg.replace("\\", "\\\\").replace("\"", "\\\"")}\":\"${pace.name}\""
        }
        prefs.edit().putString(APP_PACE_OVERRIDES, json).commit()
    }

    private fun parseAppPaceOverrides(json: String): Map<String, OperatingPace> =
        kotlinx.serialization.json.Json.parseToJsonElement(json).let { o ->
            buildMap {
                for ((k, v) in (o as kotlinx.serialization.json.JsonObject)) {
                    OperatingPace.parse((v as kotlinx.serialization.json.JsonPrimitive).content)?.let { pace -> put(k, pace) }
                }
            }
        }

    /** UI color scheme: follow system, always light, always dark (see [ThemeMode]). The UI switches immediately following [themeModeChanges], without recreation. */
    fun themeMode(): ThemeMode = ThemeMode.parse(prefs.getString(THEME_MODE, null))

    /** Current appearance value, then again on every change (whether changed on the settings page or in a task). */
    fun themeModeChanges(): Flow<ThemeMode> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == THEME_MODE) trySend(themeMode())
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        send(themeMode())
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    fun setThemeMode(mode: ThemeMode) {
        prefs.edit().putString(THEME_MODE, mode.name).commit()
    }

    /** Accent color (see [ThemeAccent]), blue by default. Like appearance, it switches immediately following [themeAccentChanges], without recreation. */
    fun themeAccent(): ThemeAccent = ThemeAccent.parse(prefs.getString(THEME_ACCENT, null))

    /** Current accent color value, then again on every change. */
    fun themeAccentChanges(): Flow<ThemeAccent> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == THEME_ACCENT) trySend(themeAccent())
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        send(themeAccent())
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    fun setThemeAccent(accent: ThemeAccent) {
        prefs.edit().putString(THEME_ACCENT, accent.name).commit()
    }

    /** How the background image is shown (see [SkinSpec]); stored values out of range are pulled back into range. Switches immediately following [skinChanges], without recreation. */
    fun skin(): SkinSpec = SkinSpec(
        version = prefs.getLong(SKIN_VERSION, 0L),
        scrim = prefs.getInt(SKIN_SCRIM, SkinSpec.DEFAULT_SCRIM).coerceIn(SkinSpec.MIN_SCRIM, SkinSpec.MAX_SCRIM),
        blur = SkinBlur.parse(prefs.getString(SKIN_BLUR, null)),
        focus = prefs.getFloat(SKIN_FOCUS, 0f).coerceIn(-1f, 1f),
        accentFromImage = prefs.getBoolean(SKIN_ACCENT_FOLLOW, true),
        hue = if (prefs.contains(SKIN_HUE)) prefs.getFloat(SKIN_HUE, 0f) else null,
    )

    fun skinChanges(): Flow<SkinSpec> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key in SKIN_KEYS) trySend(skin())
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        send(skin())
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    fun setSkin(spec: SkinSpec) {
        prefs.edit()
            .putLong(SKIN_VERSION, spec.version)
            .putInt(SKIN_SCRIM, spec.scrim.coerceIn(SkinSpec.MIN_SCRIM, SkinSpec.MAX_SCRIM))
            .putString(SKIN_BLUR, spec.blur.name)
            .putFloat(SKIN_FOCUS, spec.focus.coerceIn(-1f, 1f))
            .putBoolean(SKIN_ACCENT_FOLLOW, spec.accentFromImage)
            .also { e -> if (spec.hue == null) e.remove(SKIN_HUE) else e.putFloat(SKIN_HUE, spec.hue) }
            .commit()
    }

    /** Version number of the custom logo (image in `files/logo/`, see `ui/theme/LogoImage.kt`); 0 is the default logo. */
    fun logoVersion(): Long = prefs.getLong(LOGO_VERSION, 0L)

    fun logoVersionChanges(): Flow<Long> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == LOGO_VERSION) trySend(logoVersion())
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        send(logoVersion())
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    fun setLogoVersion(version: Long) {
        prefs.edit().putLong(LOGO_VERSION, version).commit()
    }

    /**
     * Allow Mika to change its own settings (see SelfConfig in core): models and Keys, and deleting data, are not allowed.
     * Off by default; only when it's on do tasks have the two tools settings_list and settings_set.
     */
    fun selfConfig(): Boolean = prefs.getBoolean(SELF_CONFIG, false)

    fun setSelfConfig(on: Boolean) {
        prefs.edit().putBoolean(SELF_CONFIG, on).commit()
    }

    /**
     * Allow Mika to operate its own UI (see SelfPort in core): open Mika's pages, open workspace files in the in-App viewer,
     * post notifications, write the clipboard. Off by default; the model can't change this switch.
     */
    fun selfOperate(): Boolean = prefs.getBoolean(SELF_OPERATE, false)

    fun setSelfOperate(on: Boolean) {
        prefs.edit().putBoolean(SELF_OPERATE, on).commit()
    }

    /**
     * Allow the user to operate directly in the virtual display's small view in the conversation (tap / swipe / back), without moving the whole App to the main screen.
     * Off by default: when on, tapping the frame after the small view expands really injects into the virtual display, and one slip of the finger may knock the AI's running task off course.
     */
    fun pipOperate(): Boolean = prefs.getBoolean(PIP_OPERATE, false)

    fun setPipOperate(on: Boolean) {
        prefs.edit().putBoolean(PIP_OPERATE, on).commit()
    }

    /**
     * Allow external scripts to create scheduled tasks via broadcast (com.wangzan101.mika.SCHEDULE); off by default.
     * When on, it is still rate-limited (a few per minute) and the source is marked as "external script", so incidents can be traced.
     */
    fun externalSchedule(): Boolean = prefs.getBoolean(EXTERNAL_SCHEDULE, false)

    fun setExternalSchedule(on: Boolean) {
        prefs.edit().putBoolean(EXTERNAL_SCHEDULE, on).commit()
    }

    /** Device file import is an experimental feature, off by default; takes effect from the next task. */
    fun deviceFiles(): Boolean = prefs.getBoolean(DEVICE_FILES, false)

    fun setDeviceFiles(on: Boolean) {
        prefs.edit().putBoolean(DEVICE_FILES, on).commit()
    }

    /** Auto-archive: conversations with no new messages for this long are archived automatically; 0 means off (default). */
    fun autoArchiveDays(): Int = prefs.getInt(AUTO_ARCHIVE_DAYS, 0).takeIf { it in AutoArchive.DAYS } ?: 0

    fun setAutoArchiveDays(days: Int) {
        prefs.edit().putInt(AUTO_ARCHIVE_DAYS, days.takeIf { it in AutoArchive.DAYS } ?: 0).commit()
    }

    /** Proactive (see [com.wangzan101.mika.proactive.ProactiveRuntime]): reads notifications of the selected Apps; off by default. */
    fun proactive(): Boolean = prefs.getBoolean(PROACTIVE, false)

    fun setProactive(on: Boolean) {
        prefs.edit().putBoolean(PROACTIVE, on).commit()
    }

    /** Current value of the Proactive switch, then again on every change (the capsule only fetches the "Worth a look" count based on it; when off, Proactive isn't built). */
    fun proactiveChanges(): Flow<Boolean> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == PROACTIVE) trySend(proactive())
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        send(proactive())
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    /** Persona: on by default. The switch is kept so it can be turned off as a whole if something goes wrong (when off, the UI hides the entry point and tasks don't read the binding on the conversation). */
    fun persona(): Boolean = prefs.getBoolean(PERSONA, true)

    fun setPersona(on: Boolean) {
        prefs.edit().putBoolean(PERSONA, on).commit()
    }
    /** Floating capsule: off, shown while there are tasks (default), always shown. */
    fun capsuleMode(): CapsuleMode = CapsuleMode.parse(prefs.getString(CAPSULE_MODE, null))

    fun setCapsuleMode(mode: CapsuleMode) {
        val previous = capsuleMode()
        val edit = prefs.edit().putString(CAPSULE_MODE, mode.name)
        val resume = if (mode != CapsuleMode.Off) mode else previous
        if (resume != CapsuleMode.Off) edit.putString(CAPSULE_RESUME_MODE, resume.name)
        edit.commit()
    }

    /** Quick Settings restores the user's previous non-off mode. */
    fun toggleCapsule() {
        val saved = CapsuleMode.parse(prefs.getString(CAPSULE_RESUME_MODE, null))
        setCapsuleMode(if (capsuleMode() == CapsuleMode.Off) saved.takeIf { it != CapsuleMode.Off } ?: CapsuleMode.Always else CapsuleMode.Off)
    }

    fun capsuleHideAtEdge(): Boolean = prefs.getBoolean(CAPSULE_HIDE_AT_EDGE, false)
    fun setCapsuleHideAtEdge(on: Boolean) { prefs.edit().putBoolean(CAPSULE_HIDE_AT_EDGE, on).commit() }
    fun capsuleHideAtEdgeChanges(): Flow<Boolean> = booleanChanges(CAPSULE_HIDE_AT_EDGE, ::capsuleHideAtEdge)

    fun capsuleHideFullscreen(): Boolean = prefs.getBoolean(CAPSULE_HIDE_FULLSCREEN, false)
    fun setCapsuleHideFullscreen(on: Boolean) { prefs.edit().putBoolean(CAPSULE_HIDE_FULLSCREEN, on).commit() }
    fun capsuleHideFullscreenChanges(): Flow<Boolean> = booleanChanges(CAPSULE_HIDE_FULLSCREEN, ::capsuleHideFullscreen)

    private fun booleanChanges(prefKey: String, value: () -> Boolean): Flow<Boolean> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changedKey ->
            if (changedKey == null || changedKey == prefKey) trySend(value())
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        send(value())
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    /** Current value of the capsule switch, then again on every change. */
    fun capsuleModeChanges(): Flow<CapsuleMode> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            // key is null when all settings are cleared
            if (key == null || key == CAPSULE_MODE) trySend(capsuleMode())
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        send(capsuleMode())
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    /** Capsule opacity after it sits idle; only 20/40/70/100 are accepted, default 40. */
    fun capsuleIdleOpacity(): CapsuleIdleOpacity = CapsuleIdleOpacity.parse(prefs.getInt(CAPSULE_IDLE_OPACITY, CapsuleIdleOpacity.DEFAULT.percent))

    fun setCapsuleIdleOpacity(opacity: CapsuleIdleOpacity) {
        prefs.edit().putInt(CAPSULE_IDLE_OPACITY, opacity.percent).commit()
    }

    fun capsuleIdleOpacityChanges(): Flow<CapsuleIdleOpacity> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == CAPSULE_IDLE_OPACITY) trySend(capsuleIdleOpacity())
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        send(capsuleIdleOpacity())
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    /** Overall scale level of the expanded capsule card; only 85/100/115/130 are accepted, default 100 (Standard). */
    fun capsuleCardScale(): CapsuleCardScale = CapsuleCardScale.parse(prefs.getInt(CAPSULE_CARD_SCALE, CapsuleCardScale.DEFAULT.percent))

    fun setCapsuleCardScale(scale: CapsuleCardScale) {
        prefs.edit().putInt(CAPSULE_CARD_SCALE, scale.percent).commit()
    }

    fun capsuleCardScaleChanges(): Flow<CapsuleCardScale> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == CAPSULE_CARD_SCALE) trySend(capsuleCardScale())
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        send(capsuleCardScale())
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    /** The four swappable slots in the arc after tapping the capsule, ordered top to bottom; if never saved or saved corrupted, the default four. */
    fun capsuleSlots(): List<LaunchSlot> = CapsuleLauncher.parse(prefs.getString(CAPSULE_SLOTS, null))

    fun setCapsuleSlots(slots: List<LaunchSlot>) {
        prefs.edit().putString(CAPSULE_SLOTS, CapsuleLauncher.format(slots)).commit()
    }

    fun capsuleSlotsChanges(): Flow<List<LaunchSlot>> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == CAPSULE_SLOTS) trySend(capsuleSlots())
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        send(capsuleSlots())
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    /** Long-press the capsule to talk directly; on by default. */
    fun capsuleHoldToTalk(): Boolean = prefs.getBoolean(CAPSULE_HOLD_TO_TALK, true)
    fun setCapsuleHoldToTalk(on: Boolean) { prefs.edit().putBoolean(CAPSULE_HOLD_TO_TALK, on).commit() }
    fun capsuleHoldToTalkChanges(): Flow<Boolean> = booleanChanges(CAPSULE_HOLD_TO_TALK, ::capsuleHoldToTalk)

    /**
     * The user tapped "Quit Mika completely", in effect until the next time Mika's UI is opened ([com.wangzan101.mika.MikaQuit]).
     * Meanwhile the process may be started again by the accessibility service: the capsule isn't drawn, background services aren't brought back, and no auto-resume happens, until the user opens the App themselves.
     */
    fun quitRequested(): Boolean = prefs.getBoolean(QUIT_REQUESTED, false)

    /** [keepSchedules]: an auto quit after a scheduled task finishes; the scheduled tasks' alarms stay set and it resumes by itself when due ([com.wangzan101.mika.MikaQuit.exitAfterSchedule]). */
    fun setQuitRequested(on: Boolean, keepSchedules: Boolean = false) {
        prefs.edit().putBoolean(QUIT_REQUESTED, on).putBoolean(QUIT_KEEPS_SCHEDULES, on && keepSchedules).commit()
    }

    /** This quit kept the scheduled tasks' alarms (an auto quit after a scheduled task finished). */
    fun quitKeepsSchedules(): Boolean = prefs.getBoolean(QUIT_KEEPS_SCHEDULES, false)

    /** Whether the scheduled tasks' alarms should be cancelled right now: only when the user tapped "Quit Mika completely", not on the auto quit after a scheduled task finishes. */
    fun schedulesSuspended(): Boolean = quitRequested() && !quitKeepsSchedules()

    /** Quit Mika automatically once a scheduled task finishes and there's nothing else at hand; off by default (#962). */
    fun exitAfterScheduled(): Boolean = prefs.getBoolean(EXIT_AFTER_SCHEDULED, false)
    fun setExitAfterScheduled(on: Boolean) { prefs.edit().putBoolean(EXIT_AFTER_SCHEDULED, on).commit() }

    /** Current value of the quit flag, then again on every change. */
    fun quitChanges(): Flow<Boolean> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == QUIT_REQUESTED) trySend(quitRequested())
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        send(quitRequested())
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    /** Where the capsule docks: left or right side, and height as a fraction of the placeable range; top right if never dragged. */
    fun capsuleDock(): CapsuleDock = CapsuleDock(
        if (prefs.getString(CAPSULE_SIDE, null) == DockSide.Left.name) DockSide.Left else DockSide.Right,
        prefs.getFloat(CAPSULE_HEIGHT, 0f).coerceIn(0f, 1f),
    )

    fun setCapsuleDock(dock: CapsuleDock) {
        prefs.edit().putString(CAPSULE_SIDE, dock.side.name).putFloat(CAPSULE_HEIGHT, dock.fraction).apply()
    }

    /**
     * Where the expanded card docks: its top edge as a fraction of the placeable range (see [com.wangzan101.mika.capsule.CardDocking.release]); if never recorded, the tallest card is centered.
     * Fractions recorded earlier for the fixed-height card are exactly its top-edge fraction, so they are read just the same.
     */
    fun capsuleCardFraction(): Float = prefs.getFloat(CAPSULE_CARD_HEIGHT, CardDocking.DEFAULT_FRACTION).coerceIn(0f, 1f)

    fun setCapsuleCardFraction(fraction: Float) {
        prefs.edit().putFloat(CAPSULE_CARD_HEIGHT, fraction.coerceIn(0f, 1f)).apply()
    }

    companion object {
        const val PREFS = "feature_flags"
        private const val SCHEDULED_QUIET_HOURS = "scheduled_quiet_hours"
        /** Maximum value the per-task step limit can be set to; 0/null means no limit. */
        const val MAX_TASK_STEP_LIMIT = 500
        /** Levels (minutes) available for the maximum run time of a scheduled task. */
        val TRIGGER_RUN_MINUTES = listOf(15, 30, 60, 120)
        /** Levels (minutes) available for the per-task total sandbox command time. */
        val SANDBOX_BUDGET_MINUTES = listOf(30, 60, 120, 240)
        /** Used when the per-task total sandbox command time is unset (or a value outside the levels is stored); matches [SANDBOX_BUDGET_MS] in core. */
        val DEFAULT_SANDBOX_BUDGET_MINUTES = (com.wangzan101.mika.core.cap.sandbox.SANDBOX_BUDGET_MS / 60_000L).toInt()
        /** Levels (MB) available for the size of a single uploaded file. */
        val ATTACHMENT_FILE_LIMIT_MB = listOf(200, 512, 1024, 2048)
        /** Used when the single-file limit is unset (or a value outside the levels is stored); matches Attachments.MAX_BYTES. */
        val DEFAULT_ATTACHMENT_FILE_LIMIT_MB = (com.wangzan101.mika.cap.sandbox.Attachments.MAX_BYTES shr 20).toInt()
        /** Levels (GB) available for the space of a single workspace. */
        val WORKSPACE_LIMIT_GB = listOf(4, 8, 16, 32)
        /** Used when the workspace limit is unset (or a value outside the levels is stored); taken from [SANDBOX_WORKSPACE_MAX_BYTES] in core. */
        val DEFAULT_WORKSPACE_LIMIT_GB = (com.wangzan101.mika.core.cap.sandbox.SANDBOX_WORKSPACE_MAX_BYTES shr 30).toInt()
        private const val SPEED_FLAGS = "speed_flags"
        /**
         * Upgrades of the speed switch defaults, each done once in order (a key records whether it's been done): v2 turns on tiered screen reading, consecutive actions, vision on demand;
         * v3 turns on experience replay (routes can only be recorded once learning switched to outcome judgment); v4 turns on the large/small model split (idles when no light model is configured, saves money when one is);
         * v5 turns on compacting UI elements into a table (repeated fields are compacted into columns on the first screen, saving tokens).
         */
        private val SPEED_UPGRADES: List<Pair<String, (SpeedFlags) -> SpeedFlags>> = listOf(
            "speed_defaults_applied_v2" to { f -> f.copy(inlineScreen = true, batchSteps = true, adaptiveVision = true) },
            "speed_defaults_applied_v3" to { f -> f.copy(replay = true) },
            "speed_defaults_applied_v4" to { f -> f.copy(lightSteps = true) },
            "speed_defaults_applied_v5" to { f -> f.copy(tablesAtBirth = true) },
        )
        private const val PARALLEL_MAX = "parallel_max"
        private const val TASK_STEP_LIMIT = "task_step_limit"
        private const val TRIGGER_RUN_LIMIT = "trigger_run_limit_minutes"
        private const val SANDBOX_BUDGET_LIMIT = "sandbox_budget_limit_minutes"
        private const val ATTACHMENT_FILE_LIMIT = "attachment_file_limit_mb"
        private const val WORKSPACE_LIMIT = "workspace_limit_gb"
        private const val TASK_TOKEN_BUDGET = "task_token_budget"
        private const val PROACTIVE_DAILY_TOKEN_BUDGET = "proactive_daily_token_budget"
        private const val KEEP_SCREEN_ON = "keep_screen_on"
        private const val EXCLUDE_FROM_RECENTS = "exclude_from_recents"
        private const val KEEP_RUN_SCREENS = "keep_run_screens"
        private const val SHOW_TASK_COST = "show_task_cost"
        private const val MUTE_TARGET = "mute_target"
        private const val ANIMATIONS_OFF = "animations_off_in_tasks"
        private const val OPERATING_PACE = "operating_pace"
        private const val APP_PACE_OVERRIDES = "app_pace_overrides"
        private const val AUTO_ARCHIVE_DAYS = "auto_archive_days"
        private const val SELF_CONFIG = "self_config"
        private const val SELF_OPERATE = "self_operate"
        private const val DEVICE_FILES = "device_files"
        private const val PIP_OPERATE = "pip_operate"
        private const val EXTERNAL_SCHEDULE = "external_schedule"
        private const val PROACTIVE = "proactive"
        private const val PERSONA = "persona"
        private const val THEME_MODE = "theme_mode"
        private const val PERSONAL_START = "personal_start"
        private const val SPLASH_SKIP = "splash_skip"
        private const val THEME_ACCENT = "theme_accent"
        private const val SKIN_VERSION = "skin_version"
        private const val SKIN_SCRIM = "skin_scrim"
        private const val SKIN_BLUR = "skin_blur"
        private const val SKIN_FOCUS = "skin_focus"
        private const val SKIN_ACCENT_FOLLOW = "skin_accent_follow"
        private const val SKIN_HUE = "skin_hue"
        private const val LOGO_VERSION = "logo_version"
        private val SKIN_KEYS = setOf(SKIN_VERSION, SKIN_SCRIM, SKIN_BLUR, SKIN_FOCUS, SKIN_ACCENT_FOLLOW, SKIN_HUE)
        private const val CAPSULE_MODE = "capsule_mode"
        private const val CAPSULE_RESUME_MODE = "capsule_resume_mode"
        private const val CAPSULE_HIDE_AT_EDGE = "capsule_hide_at_edge"
        private const val CAPSULE_HIDE_FULLSCREEN = "capsule_hide_fullscreen"
        private const val CAPSULE_IDLE_OPACITY = "capsule_idle_opacity"
        private const val CAPSULE_CARD_SCALE = "capsule_card_scale"
        private const val CAPSULE_SLOTS = "capsule_slots"
        private const val CAPSULE_HOLD_TO_TALK = "capsule_hold_to_talk"
        private const val QUIT_REQUESTED = "quit_requested"
        private const val QUIT_KEEPS_SCHEDULES = "quit_keeps_schedules"
        private const val EXIT_AFTER_SCHEDULED = "exit_after_scheduled"
        private const val CAPSULE_SIDE = "capsule_side"
        private const val CAPSULE_HEIGHT = "capsule_height"
        private const val CAPSULE_CARD_HEIGHT = "capsule_card_height"

        fun get(context: Context) = FeatureFlags(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE))
    }
}
