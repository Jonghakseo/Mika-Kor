// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.memory

import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelJson
import com.wangzan101.mika.core.model.ModelJson.field
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.prompt.Prompts
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Suppress("EnumEntryName")
enum class NoteKind { added, updated, forgot, pending }

/**
 * One line under the result card. Carries only the kind and ID, not the memory content: conversation files are plain text, so the content is fetched fresh from the encrypted memory each time ([text]).
 * [undoToken] goes to [MemoryStore.undo]; [pendingId] is a how-to awaiting approval ("OK" = approve, "No thanks" = undo this change: for an edit of an existing item the original stays, a newly added one is deleted).
 */
@kotlinx.serialization.Serializable
data class MemoryNote(val kind: NoteKind, val memoryId: String, val undoToken: String?, val pendingId: String?) {
    /** [item] is the current item for [memoryId]; when it no longer exists (deleted, cleared), write "一条已删除的记忆" (a deleted memory). */
    fun text(item: MemoryItem?): String {
        val content = item?.content ?: DELETED
        return when (kind) {
            NoteKind.added -> "记住了:$content"
            NoteKind.updated -> "更新了:$content" + (item?.replaces?.let { "(原来:$it)" } ?: "")
            NoteKind.forgot -> if (item == null) "忘掉了一条记忆" else "忘掉了:$content"
            NoteKind.pending -> "要我以后都这样做吗?$content"
        }
    }

    companion object {
        const val DELETED = "一条已删除的记忆"
    }
}

/**
 * One separate call after a task ends (light model, no tools): looks only at what the user said this time and the related existing memories, and gives additions, edits and deletions.
 * Every item the model gives is validated again by code; when the model errs or its reply is not acceptable, nothing is done, and the task outcome is not affected.
 */
class MemoryExtractor(private val model: ChatModel) {
    suspend fun extract(utterances: List<String>, related: List<MemoryItem>, store: MemoryStore, source: (String) -> MemorySource): List<Change> {
        if (utterances.none { it.isNotBlank() }) return emptyList()
        val labels = related.take(MAX_RELATED).mapIndexed { i, m -> "#${i + 1}" to m }.toMap()
        val ops = try {
            ModelJson.completeParsed(model, PROMPT, listOf(Message(Role.User, listOf(Part.Text(request(utterances, labels))), Author.Mika)), ::parse)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return emptyList()
        val said = UserUtterances().apply { utterances.forEach(::add) }
        return ops.take(MAX_OPS).mapNotNull { apply(it, labels, said, store, source) }
    }

    private fun apply(o: JsonObject, labels: Map<String, MemoryItem>, said: UserUtterances, store: MemoryStore, source: (String) -> MemorySource): Change? {
        fun str(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()
        val quote = str("quote")?.takeIf { said.contains(it) } ?: return null
        val keywords = (o["keywords"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content } ?: emptyList()
        val target = str("target")?.let { t -> labels[t] ?: labels["#$t"] }
        fun fromUser(content: String) = (listOf(content) + keywords).all { said.unsupportedSpecifics(it, quote).isEmpty() }
        return when (str("op")) {
            "add" -> {
                val kind = MemoryKind.entries.find { it.name == str("kind") } ?: return null
                val content = str("content")?.takeIf(::fromUser) ?: return null
                store.add(kind, content, keywords, source(quote)).getOrNull()
            }
            "update" -> {
                val t = target ?: return null
                // A one-off parameter must not overwrite a long-term preference
                if (ONE_OFF.containsMatchIn(quote)) return null
                val content = str("content")?.takeIf(::fromUser) ?: return null
                store.update(t.id, content, keywords.takeIf { it.isNotEmpty() }, source(quote)).getOrNull()
            }
            "forget" -> {
                val t = target ?: return null
                if (!FORGET.containsMatchIn(quote)) return null
                store.forget(t.id).getOrNull()
            }
            else -> null
        }
    }

    private fun request(utterances: List<String>, labels: Map<String, MemoryItem>) = buildString {
        appendLine("用户本次说的话:")
        utterances.filter { it.isNotBlank() }.forEachIndexed { i, u -> appendLine("${i + 1}. $u") }
        appendLine()
        if (labels.isEmpty()) append("已有的相关记忆:无")
        else {
            appendLine("已有的相关记忆:")
            labels.forEach { (label, m) -> appendLine("$label [${m.kind.name}] ${m.content}") }
        }
    }.trimEnd()

    companion object {
        const val MAX_OPS = 5
        const val MAX_RELATED = 10
        // 한국어: 「잊어 줘」「잊자」「지워 줘」「지울래」「기억하지 마」「기억하지 않아도 돼」「기억 안 해 줘도 돼」「기억할 필요 없어」「기억에서 빼 줘」.
        // 「잊으면 안 돼」「잊어버리면 안 돼」「잊어선 안 돼」는 잊지 말라는 말이라 뺀다
        private val FORGET = Regex(
            "忘|别记|删|不用记|forget|잊(?:어|으|고|을|자)(?!\\s*(?:버리)?(?:면|선|서는)\\s*안)|지워|지우|지울|삭제" +
                "|기억하지\\s*(?:마|않아도)|기억\\s*안\\s*해\\s*(?:줘)?도|기억할\\s*필요\\s*(?:는|가)?\\s*없|기억에서\\s*빼",
            RegexOption.IGNORE_CASE,
        )
        // 한국어: 「이번에는」「이번만」「오늘만」「오늘은」. 「오늘부터는」「앞으로는」은 이번 한 번이 아니다
        private val ONE_OFF = Regex("这次|这一次|今天先|this time|이번에는|이번엔|이번만|이번\\s*한\\s*번|오늘만|오늘은", RegexOption.IGNORE_CASE)

        val PROMPT: String by lazy { Prompts.role("memory_extract") }

        /** Existing memories related to what was said this time (pending ones are given too, to avoid proposing the same how-to again). */
        fun related(utterances: List<String>, items: List<MemoryItem>): List<MemoryItem> =
            MemoryIndex(items).search(utterances.joinToString("\n"), MAX_RELATED, includePending = true).map { it.first }

        /** Turn the changes into notice lines under the result card. */
        fun notes(changes: List<Change>): List<MemoryNote> = changes.map { c ->
            when (c) {
                is Change.Added ->
                    if (c.item.status == MemoryStatus.pending) MemoryNote(NoteKind.pending, c.item.id, c.undoToken, c.item.id)
                    else MemoryNote(NoteKind.added, c.item.id, c.undoToken, null)
                is Change.Updated ->
                    if (c.item.status == MemoryStatus.pending) MemoryNote(NoteKind.pending, c.item.id, c.undoToken, c.item.id)
                    else MemoryNote(NoteKind.updated, c.item.id, c.undoToken, null)
                is Change.Forgot -> MemoryNote(NoteKind.forgot, c.before.id, c.undoToken, null)
            }
        }

        /** The first readable JSON object in the reply (see [ModelJson]); returns null if it does not qualify. */
        internal fun parse(text: String): List<JsonObject>? {
            val obj = ModelJson.firstObject(text) ?: return null
            return (obj.field("ops", "operations") as? JsonArray)?.mapNotNull { it as? JsonObject }
        }
    }
}
