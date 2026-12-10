// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat

import com.wangzan101.mika.core.agent.AttachedPage
import com.wangzan101.mika.core.agent.SystemPrompt
import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.screen.user.UserScreenMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.Character.UnicodeScript

/**
 * The conversation title: the model is asked once when the first message is sent, and it is never changed afterwards. The model only gets the text of the first message (no screen, history or anything else);
 * if no title comes out (no model, error, timeout, a reply that doesn't look like a title), nothing is recorded and the UI keeps using the first message as before.
 */
object ConversationTitler {
    const val TIMEOUT_MS = 8_000L
    private const val MAX_TITLE_CJK = 16
    private const val MAX_TITLE_ALPHABETIC = 40
    private const val MAX_INPUT = 400

    /**
     * When conversation [id] has no title yet and has not stored any turn yet, make one from [first] and record it. [models] are tried in order (light model first, main model as the last resort).
     * No title is made when only a screen was sent with no text. Never throws (cancellation propagates as usual).
     */
    suspend fun ensure(
        store: ConversationStore,
        id: String,
        first: String,
        models: () -> List<ChatModel>,
        language: String? = null,
    ) {
        if (store.title(id) != null || store.turns(id).isNotEmpty()) return
        val title = generate(models(), first, language = language) ?: return
        store.setTitle(id, title)
    }

    suspend fun generate(
        models: List<ChatModel>,
        first: String,
        timeoutMs: Long = TIMEOUT_MS,
        language: String? = null,
    ): String? {
        // The web page description does not count as the first message; when only selected text is attached and nothing was written, the title is made from the selected text
        val page = AttachedPage.parse(first)
        val said = page.words.ifBlank { page.page?.selection.orEmpty() }
        val words = UserScreenMessage.parse(said).words.take(MAX_INPUT)
        if (words.isBlank()) return null
        val input = "<message>\n" + words.replace(TAG, "") + "\n</message>"
        val messages = listOf(Message(Role.User, listOf(Part.Text(input)), Author.User))
        val systemPrompt = SystemPrompt.withLanguage(Prompts.role("conversation_title"), language)
        for (m in models.distinct()) {
            val title = try {
                withTimeoutOrNull(timeoutMs) {
                    val reply = m.complete(systemPrompt, messages, emptyList())
                    clean(reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text })
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (title != null) return title
        }
        return null
    }

    private val TAG = Regex("</?\\s*message\\s*>", RegexOption.IGNORE_CASE)
    private val WRAP = "\"'“”‘’「」『』《》`*#".toSet()
    private val TAIL = "。.!！?？,，;；:：、 ".toSet()

    /** The first non-empty line of the reply becomes the title: quotes at both ends, trailing punctuation and a "标题:" (Title:) prefix are removed, and it is truncated when too long; null when empty. */
    fun clean(raw: String): String? {
        var t = raw.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
        t = t.replace(Regex("^(标题|title|제목)\\s*[:：]\\s*", RegexOption.IGNORE_CASE), "")
        t = t.trim { it in WRAP || it.isWhitespace() }.trimEnd { it in TAIL }.trim { it in WRAP || it.isWhitespace() }
        val maxTitle = if (hasCjk(t)) MAX_TITLE_CJK else MAX_TITLE_ALPHABETIC
        return t.take(maxTitle).takeIf(String::isNotBlank)
    }

    /** Identifies the script by code point, including CJK compatibility ideographs and Han characters outside the Basic Multilingual Plane. */
    private fun hasCjk(text: String): Boolean {
        var index = 0
        while (index < text.length) {
            val codePoint = Character.codePointAt(text, index)
            when (UnicodeScript.of(codePoint)) {
                UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA, UnicodeScript.HANGUL -> return true
                else -> Unit
            }
            index += Character.charCount(codePoint)
        }
        return false
    }
}
