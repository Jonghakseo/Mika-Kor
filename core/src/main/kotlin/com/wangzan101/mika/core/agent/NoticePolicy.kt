// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.safety.guard.DIAGNOSTIC_VERBS
import com.wangzan101.mika.core.screen.observation.Place
import com.wangzan101.mika.core.screen.observation.PlaceKind
import com.wangzan101.mika.core.prompt.Feedback
import com.wangzan101.mika.core.tool.Verb

/** The reference material to look up based on a tool result, after that result. */
internal sealed interface KnowledgeLookup {
    /** Material for the foreground app. */
    data class App(val pkg: String) : KnowledgeLookup
    /** Material for a website; [host] is already lowercased with www. removed, and each site is looked up only on first entry. */
    data class Site(val host: String) : KnowledgeLookup
}

/**
 * What follows a tool result: which note goes with the attached image, and which reference material to look up for where we arrived. Pure function.
 */
internal object NoticePolicy {
    /** Looking at the UI, reading the page or opening a web page on a website: arrived at that site. */
    private val SITE_RESULT_VERBS = setOf(Verb.Observe, Verb.ListElements, Verb.Navigate, Verb.ReadPage)

    /** The note for the image attached to a result; [offScreen] true means it is an image file read by a tool that does not touch the screen, not a screen frame. */
    fun imageNote(verb: Verb?, offScreen: Boolean): String = when {
        // Images re-sent on recall are placed here; for pruning they are new images
        verb == Verb.ViewPastScreens -> Feedback["recalled_note"]
        offScreen -> Feedback["file_image_note"]
        verb in DIAGNOSTIC_VERBS -> Feedback["screenshot_note"]
        // The frame attached automatically after a successful action; only it is the latest, and earlier frames are replaced by placeholders that can be recalled
        else -> Feedback["action_frame_note"]
    }

    /**
     * The reference material to look up after arriving at [place]: looking at an app's UI looks up that app's; looking at the UI, reading the page or opening a web page on a website looks up that site's by domain.
     * Whether the same site has already been looked up is tracked by the caller. [ok] is whether this call succeeded.
     */
    fun knowledgeAfter(verb: Verb?, place: Place?, ok: Boolean): List<KnowledgeLookup> = when {
        place == null -> emptyList()
        // Looking at the UI, listing elements, or opening an app: having arrived at that app, look up its material. If it was not in the top 3 at the start when opened, it is added here (the same material is not injected twice).
        place.kind == PlaceKind.App && (verb == Verb.Observe || verb == Verb.ListElements || verb == Verb.LaunchApp) -> listOf(KnowledgeLookup.App(place.name))
        place.kind == PlaceKind.Site && verb in SITE_RESULT_VERBS && ok -> listOf(KnowledgeLookup.Site(place.name.lowercase().removePrefix("www.")))
        else -> emptyList()
    }
}
