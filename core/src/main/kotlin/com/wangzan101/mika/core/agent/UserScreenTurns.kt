// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.screen.user.UserScreen
import com.wangzan101.mika.core.screen.user.UserScreenMessage
import com.wangzan101.mika.core.screen.user.UserScreenPrompt
import com.wangzan101.mika.core.screen.user.UserScreenSource
import kotlinx.coroutines.CancellationException
import java.time.ZoneId

/**
 * Screens the user sent in a task: read out the description and screenshot, and turn the message carrying a screen into its form for the model (see [UserScreenPrompt]).
 * The screen in this message (the opening words, a steer) is given in full: the message, the screenshot (with [seesImages]), the details; those in earlier turns are reduced to one line.
 * Without [source] (this entry point has no user screens) that line is kept as is.
 */
internal class UserScreenTurns(
    private val source: UserScreenSource?,
    private val zone: ZoneId,
    private val seesImages: Boolean,
    /** Mentioned in the details when the vision model can be asked (view_user_screen and a vision model are present, and the main model can't see images). */
    private val canAskVision: Boolean,
    private val image: (ByteArray) -> Part.Image,
    /** A screen given in full in this message (recorded in the evidence ledger). */
    private val seen: (UserScreen) -> Unit = {},
) {
    /**
     * A converted message: [said] is the user's message (the words given to the model), [images] go inside it, [details] are the details right after it (source → body);
     * [words] is the text the user typed themselves (memory quotes, the intent check, the language hint and the answer's language check look only at it).
     */
    class Rendered(val said: String, val images: List<Part>, val details: List<Pair<String, String>>, val words: String)

    private val cache = HashMap<String, UserScreen?>()

    /** When this message carries a screen, turn it into its form for the model; null when it doesn't. */
    suspend fun render(raw: String): Rendered? {
        val p = UserScreenMessage.parse(raw)
        if (!p.hasScreen) return null
        val screens = p.screens.map { it to load(it) }
        screens.forEach { (_, s) -> s?.let(seen) }
        val said = screens.mapIndexed { i, (id, s) -> UserScreenPrompt.said(id, s, if (i == screens.lastIndex) p.words else "", zone) }
            .joinToString("\n")
        val images = if (!seesImages) emptyList() else screens.mapNotNull { (id, s) ->
            if (s == null || s.blocked) null else read { source?.image(id) }?.let(image)
        }
        val details = screens.mapNotNull { (_, s) ->
            s?.let { "user's screen · ${it.app}" to UserScreenPrompt.detail(it, p.words.isEmpty(), canAskVision && !it.blocked, zone) }
        }
        return Rendered(said, images, details, p.words)
    }

    /** What the user said in earlier turns (opening words and steers): the screen line is collapsed into a one-line description. */
    suspend fun collapse(turns: List<Turn>): List<Turn> {
        if (turns.none { t -> UserScreenMessage.has(t.userText) || t.steers.any(UserScreenMessage::has) }) return turns
        turns.flatMap { listOf(it.userText) + it.steers }.flatMap { UserScreenMessage.parse(it).screens }.distinct().forEach { load(it) }
        fun one(text: String) = UserScreenPrompt.collapse(text, { cache[it] }, zone)
        return turns.map { t -> t.copy(userText = one(t.userText), steers = t.steers.map(::one)) }
    }

    /** When the answer carries a screen (the capsule was double-tapped when Mika asked you): turn it into a passage of text; to see the screenshot, use the recall tool. */
    suspend fun asText(raw: String): String {
        val r = render(raw) ?: return raw
        return (listOf(r.said) + r.details.map { it.second }).joinToString("\n\n")
    }

    private suspend fun load(id: String): UserScreen? = cache.getOrPut(id) { read { source?.screen(id) } }

    private inline fun <T> read(block: () -> T?): T? =
        try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
}
