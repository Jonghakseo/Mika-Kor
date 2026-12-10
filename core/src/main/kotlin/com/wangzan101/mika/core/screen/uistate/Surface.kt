// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate


/**
 * A set of same-named verb tools for one kind of screen (phone, web...): names are `<id>_<verb>`, with the same parameter structure; descriptions and allowed values are given separately for each.
 * Each capability with a screen provides one set; when no port is attached the tools are still registered (findable by name), just not offered.
 */
class ScreenFamily(
    /** The capability's id, which is also the prefix of this set's tool names. */
    val id: String,
    /** The prefix of this screen's screen-read IDs; used to decide when it cannot be told which screen an ID belongs to. */
    val snapshotPrefix: String,
    /** The field in the screen-read result that reports "where". */
    val placeKey: String = APP_PLACE,
    /** Keys press_key can press; null means no restriction. */
    val keys: Set<Int>? = null,
    /** The note to the model when [keys] does not allow a key. */
    val keysHint: String? = null,
    /** Learned routes record its actions and replay them. */
    val routable: Boolean = false,
    /** Tools in this set whose results are text can be called by `mika phone` in the sandbox. */
    val sandboxCallable: Boolean = false,
    /** These verbs use this screen's own description (prompts/tools/<id>_<verb>.md); the rest use the shared template. */
    val ownPrompts: Set<String> = emptySet(),
    /** The note to the model when nothing has been opened on this screen yet (a feedback key). */
    val emptyHint: String = "empty_screen",
) {
    /** The name of the tool in this set that performs the [base] action. */
    fun tool(base: String) = "${id}_$base"

    companion object {
        const val APP_PLACE = "currentApp"
        const val SITE_PLACE = "currentSite"
    }
}

/** A screen with a port attached, provided by a capability that has a screen. */
class Surface(
    val family: ScreenFamily,
    /** Screen reads and actions on this screen go through it. */
    val screen: ScreenPort,
    /** How the app field of a confirmation declaration should be written on this screen: throws ArgError if wrong, returns the canonical form if right. */
    val declaredTarget: (String) -> String,
    /** What to write in the app field of a confirmation declaration on this screen (used in the tool parameter description). */
    val targetNote: String,
    /** The version of this screen right now, written into the run status (such as the mobile or desktop version of a web page); null if none. */
    val mode: (suspend () -> String?)? = null,
) {
    val id: String get() = family.id
}

/**
 * Which screen is being operated: while a call is in progress, the one it acts on ([enter] to [leave]); when no call is in progress, the one last operated successfully; at the start of a task, the first one.
 * Only used to get a default where no screen is named (confirmation, takeover, check evidence, waiting for the UI to settle); it does not forward any calls. Calls can nest (actions in page scripts).
 */
class SurfaceFocus(val surfaces: List<Surface>) {
    init {
        require(surfaces.isNotEmpty()) { "need at least one surface" }
    }

    /** The screen last operated successfully. */
    @Volatile private var settled: Surface = surfaces.first()
    private val acting = ArrayDeque<Surface>()

    val current: Surface get() = synchronized(acting) { acting.lastOrNull() } ?: settled

    operator fun get(id: String): Surface? = surfaces.firstOrNull { it.id == id }

    /** A call starts, acting on the screen [id]; if it is not a screen or not given, keep the current one. */
    fun enter(id: String?) {
        val s = id?.let(::get) ?: current
        synchronized(acting) { acting.addLast(s) }
    }

    /** That call ends; if [succeeded], its screen becomes the most recently operated screen; failed ones do not count. */
    fun leave(succeeded: Boolean) {
        val s = synchronized(acting) { acting.removeLastOrNull() } ?: return
        if (succeeded) settled = s
    }
}
