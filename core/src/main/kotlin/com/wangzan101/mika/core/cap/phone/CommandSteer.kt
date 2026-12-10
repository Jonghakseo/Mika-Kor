// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.phone

/**
 * When a system command does what a dedicated tool does (tap, swipe, type, press a key, open an App), the result reminds the model to switch back to that tool: dedicated tools act on Mika's screen
 * and verify the effect afterwards, while input sent by shell is not verified. The first time only reminds and still executes; after this task has been reminded, commands doing these kinds of things are not executed,
 * and only that reminder is returned ([refuses]). Sharing text via shell is never executed and points to the share-text tool. Commands that check state, read settings and the like are not affected.
 *
 * Typing ([Purpose.Type]) is an exception: for hidden input fields in self-drawn UIs such as Flutter/WebView, accessibility node actions cannot write into them, only shell `input text`
 * can; typing itself is also the safest and can be read back and checked, so it may run multiple times and is not refused because of [steered] (#371).
 */
internal object CommandSteer {
    enum class Purpose(val feedbackKey: String) {
        Gesture("system_command.use_tap"), Type("system_command.use_type"), Key("system_command.use_key"), Launch("system_command.use_launch"),
        Share("system_command.use_share"),
    }

    /** Whether a command with [purpose] is not executed this time: sharing never is; the rest are not after this task was already reminded ([steered]); typing ([Type]) is an exception and may run multiple times. */
    fun refuses(purpose: Purpose?, steered: Boolean): Boolean =
        purpose == Purpose.Share || (purpose != null && purpose != Purpose.Type && steered)

    /** The subcommand of each `input …` segment in the command (may be preceded by an input source and -d display number). */
    private val INPUT = Regex("""(?:^|[;&|(\s])input\s+(?:(?:touchscreen|touchpad|keyboard|mouse|stylus|trackball|dpad|gamepad|joystick|rotaryencoder|touchnavigation)\s+)?(?:-d\s+\S+\s+)?([a-z]+)""")
    private val LAUNCH = Regex("""(?:^|[;&|(\s])(?:am\s+(?:start|start-activity)\b|cmd\s+activity\s+start(?:-activity)?\b|monkey\s+(?:.*\s)?-p\s)""")
    private val GESTURES = setOf("tap", "swipe", "draganddrop", "motionevent", "press", "roll")
    /** What is launched is a share: the action written in full (android.intent.action.SEND) or just -a SEND. */
    private val SHARE = Regex("""(?:android\.intent\.action\.SEND|-a\s+["']?SEND)(?![A-Za-z_])""")
    /** What is shared is a file (with STREAM): the share-text tool cannot do it, so it counts as an ordinary launch. */
    private const val STREAM = "android.intent.extra.STREAM"

    /**
     * Which kind of dedicated tool the command imitates; null if none. When typing and tapping are in the same command, it counts as typing (what needs saying is what to use for typing);
     * sharing text comes first: it is never executed.
     */
    fun purpose(command: String): Purpose? {
        val subs = INPUT.findAll(command).map { it.groupValues[1] }.toSet()
        val launches = LAUNCH.containsMatchIn(command)
        return when {
            launches && SHARE.containsMatchIn(command) && STREAM !in command -> Purpose.Share
            "text" in subs -> Purpose.Type
            subs.any { it in GESTURES } -> Purpose.Gesture
            subs.any { it == "keyevent" || it == "keycombination" } -> Purpose.Key
            launches -> Purpose.Launch
            else -> null
        }
    }
}
