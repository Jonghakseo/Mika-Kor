// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.selfcheck

import com.wangzan101.mika.core.run.record.Redactor

/**
 * One item of the compatibility self-check. The listed order is the run order; when any item in [needs] didn't pass (failed or skipped), this item is skipped, stating which item was missing.
 * [key] is the English name in the report, [timeoutMs] is the longest this item may run (the whole self-check has its own total limit, see [SelfCheckRunner.TOTAL_BUDGET_MS]).
 */
enum class SelfCheck(val key: String, val timeoutMs: Long) {
    /** Device model, system version, processor architecture, memory, screen, whether Wireless debugging exists, Mika's version. */
    DEVICE("device", 5_000),
    /** Accessibility service on and bound, notifications allowed, battery unrestricted. */
    PERMISSIONS("permissions", 5_000),
    /** The built-in helper is running, how it was started, and the round trip of one simple call. */
    HELPER("helper", 15_000),
    /** Mika's virtual display can be created; from Android 14, whether it has its own focus. */
    VIRTUAL_DISPLAY("virtual display", 10_000),
    /** Open Mika's own self-check page on the virtual display, then open system Settings (look only, no taps), confirming they open on Mika's display and not on the main screen. */
    APP_LAUNCH("app launch", 20_000),
    /** The self-check page's control tree can be read and the required controls are present; the virtual display's screenshot is not all black or all blank. */
    SCREEN_READING("screen reading", 10_000),
    /** Tap, type English and Chinese, scroll and go back on the self-check page, reading each one back to check. */
    ACTIONS("actions", 20_000),
    /** During the dozen or so seconds the self-check page keeps moving, the virtual display's frame keeps changing and the control tree stays readable. */
    STAYS_ALIVE("stays alive", 25_000),
    /** The top task on the main screen stays the same from start to finish. */
    MAIN_SCREEN("main screen", 5_000),
    /** The built-in browser opens a local web page (no network), reads its text, taps a button and checks again. */
    BROWSER("browser", 15_000),
    /** Run `echo ok` and one line of Python in the sandbox (only on arm64; a runtime environment that isn't prepared counts as partially available, and isn't installed on the spot). */
    SANDBOX("sandbox", 20_000),
    /** How many other users (app clones, work profiles) have apps that can be opened; only counted, apps not listed, Private Space not counted. */
    APP_COPIES("app copies", 10_000),
    ;

    /** The number in the report, starting from 1. */
    val number: Int get() = ordinal + 1

    /** The items that must pass first. */
    val needs: List<SelfCheck>
        get() = when (this) {
            DEVICE, PERMISSIONS, BROWSER, SANDBOX -> emptyList()
            HELPER -> listOf(DEVICE)
            VIRTUAL_DISPLAY -> listOf(HELPER)
            APP_LAUNCH -> listOf(PERMISSIONS, VIRTUAL_DISPLAY)
            SCREEN_READING -> listOf(APP_LAUNCH)
            ACTIONS -> listOf(SCREEN_READING)
            STAYS_ALIVE -> listOf(SCREEN_READING)
            MAIN_SCREEN -> listOf(VIRTUAL_DISPLAY)
            APP_COPIES -> listOf(HELPER)
        }
}

enum class CheckStatus {
    Pending, Running, Pass, Partial, Fail, Skipped;

    /** Passed: usable, or partially usable. Items depending on it still run. */
    val passed: Boolean get() = this == Pass || this == Partial

    /** Already has a conclusion (won't change again). */
    val final: Boolean get() = this != Pending && this != Running
}

/**
 * Which situation the one sentence to the user is about (the UI picks localized text by it; not written in the report). All are general wording: the reason plus a possible next step.
 */
enum class Advice {
    /** System version below Android 12; phone control can't be used. */
    PhoneTooOld,
    /** The system has no Wireless debugging: start through a computer over USB instead. */
    NoWirelessDebugging,
    /** In this environment there are neither developer options nor Wireless debugging, so apps on the phone can't be operated; chat, web, files and computation work as usual. */
    PhoneControlUnavailable,
    /** Accessibility service not turned on. */
    TurnOnAccessibility,
    /** Accessibility service turned on but not running: turn it off and on again. */
    RestartAccessibility,
    /** Notifications not allowed: progress and "Needs you" reminders can't be seen. */
    AllowNotifications,
    /** Battery restricted: the background may be stopped. */
    AllowBattery,
    /** The built-in helper isn't running: finish setting up phone control first. */
    SetUpPhoneControl,
    /** The virtual display can't be created. */
    DisplayFailed,
    /** The helper runs as root (uid 0): Android doesn't let root create virtual displays, so the helper must be started as shell. */
    RootHelper,
    /** Below Android 14 the virtual display has no focus of its own, so the main screen's input focus may be lost briefly during background operation. */
    FocusShared,
    /** The page didn't open on Mika's display. */
    LaunchFailed,
    /** System Settings opened on the main screen. */
    OpenedOnMainScreen,
    /** System Settings is in use on your main screen, so this step didn't open it. */
    SettingsInUse,
    /** The control tree can't be read or is missing controls. */
    ReadFailed,
    /** Screenshots are all black or all blank. */
    BlankFrames,
    /** Tap, typing, scroll or back didn't take effect. */
    ActionFailed,
    /** Keys such as Back were rejected by the system: the built-in helper lacks permission to inject keys (the debugging security setting in developer options is off, #1107). The UI adds the fix for each manufacturer. */
    KeyInjectDenied,
    /** The virtual display's frame stops moving after a while. */
    FramesStopped,
    /** The top task on the main screen changed. */
    MainScreenChanged,
    /** The system has no usable WebView. */
    NoWebView,
    /** The built-in browser didn't read it out or the tap didn't work. */
    WebFailed,
    /** The sandbox is only available on arm64 phones. */
    SandboxUnsupported,
    /** The runtime environment isn't prepared yet. */
    SandboxNotPrepared,
    /** The command didn't produce the expected result. */
    SandboxFailed,
    /** This item timed out. */
    TimedOut,
    /** This item hit an error. */
    Error,
    /** The time for the whole self-check ran out. */
    OutOfTime,
    /** The user cancelled. */
    Cancelled,
}

/**
 * The conclusion of one finished item. [detail] is a one-line fact written into the report (English, no personal data: no accounts, app lists, user content or serial numbers);
 * [advice] lets the UI give one localized plain-language sentence; usually null on pass.
 */
data class CheckOutcome(val status: CheckStatus, val detail: String, val advice: Advice? = null) {
    companion object {
        fun pass(detail: String) = CheckOutcome(CheckStatus.Pass, detail)
        fun partial(detail: String, advice: Advice) = CheckOutcome(CheckStatus.Partial, detail, advice)
        fun fail(detail: String, advice: Advice) = CheckOutcome(CheckStatus.Fail, detail, advice)
        fun skipped(detail: String, advice: Advice? = null) = CheckOutcome(CheckStatus.Skipped, detail, advice)
    }
}

/**
 * Output attached when a command fails: the exit code alone doesn't show the cause. Only used for the output of the fixed commands the self-check itself runs;
 * exception messages still stay out of the report (they may carry personal data); only the class name is recorded.
 * First masked by the run record rules (API keys, Bearer, etc.), whitespace collapsed into one line, keeping only the last [MAX_TAIL] characters at most (errors are usually at the end).
 */
object SelfCheckDiagnostics {
    const val MAX_TAIL = 200
    private val SPACES = Regex("\\s+")

    fun tail(text: String?, max: Int = MAX_TAIL): String? {
        val line = text?.let(Redactor::text)?.replace(SPACES, " ")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (line.length <= max) return line
        var start = line.length - max
        // When the start falls in the middle of a surrogate pair, move one forward, so no half character is left
        if (line[start].isLowSurrogate() && line[start - 1].isHighSurrogate()) start++
        return "…" + line.substring(start)
    }
}

/** The current state of one item: not run yet, running, or a conclusion; [blockedBy] is the item whose failure caused it to be skipped. */
data class CheckResult(
    val check: SelfCheck,
    val status: CheckStatus = CheckStatus.Pending,
    val detail: String = "",
    val advice: Advice? = null,
    val blockedBy: SelfCheck? = null,
    val durationMs: Long = 0,
)

/**
 * Device facts for the report header, all from public system APIs; nothing that could identify a person, such as serial numbers or accounts.
 * [wirelessDebugging]: whether the system has the Wireless debugging item, null when it can't be read reliably; [developerOptionsPage]: whether the system can open the developer options page, null when unknown.
 * [phoneControlUnavailable] means this environment has no way to start the helper (the same judgment as the onboarding page).
 */
data class DeviceFacts(
    val manufacturer: String,
    val model: String,
    val androidRelease: String,
    val sdk: Int,
    val abis: List<String>,
    val ramBytes: Long,
    val screenWidth: Int,
    val screenHeight: Int,
    val wirelessDebugging: Boolean?,
    val appVersion: String,
    val appBuild: String,
    val developerOptionsPage: Boolean? = null,
    val phoneControlUnavailable: Boolean = false,
    /** System skin and version ([com.wangzan101.mika.core.device.DeviceProfile.rom]); not written when not given. */
    val rom: String? = null,
) {
    /** Device model: when the model already includes the manufacturer name, only write the model. */
    val modelName: String get() = if (model.startsWith(manufacturer, ignoreCase = true)) model.trim() else "$manufacturer $model".trim()

    val arm64: Boolean get() = ARM64 in abis

    companion object {
        const val ARM64 = "arm64-v8a"
        /** Minimum system version for phone control (Android 12). */
        const val MIN_PHONE_SDK = 31
        /** From Android 14 the virtual display can have its own focus. */
        const val OWN_FOCUS_SDK = 34
    }
}

/**
 * Android capabilities the self-check needs. The UI-side implementation is in app; unit tests swap in a fake.
 * Each item may be interrupted by a timeout or the user cancelling and must stop promptly; errors may be thrown directly, and the running side records them as failures.
 */
interface SelfCheckPort {
    /** Facts for the first item, "device" (only reads system APIs, fast). */
    suspend fun facts(): DeviceFacts

    /** Run one item (other than [SelfCheck.DEVICE]; that one is judged by [facts]). */
    suspend fun check(check: SelfCheck): CheckOutcome

    /** Release everything held during the run (virtual display, self-check page, web tab, helper connection). Called on completion, cancellation and error; may be called more than once. */
    suspend fun release()
}
