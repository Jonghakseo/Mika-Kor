// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.memory

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One change; passing [undoToken] to [MemoryStore.undo] restores the state before the change. */
sealed interface Change {
    val undoToken: String

    data class Added(val item: MemoryItem, override val undoToken: String) : Change
    data class Updated(val item: MemoryItem, val before: MemoryItem, override val undoToken: String) : Change
    data class Forgot(val before: MemoryItem, override val undoToken: String) : Change
}

/** Reads and writes the whole file; encrypted persistence to disk is implemented in the app layer. */
interface MemoryPersistence {
    fun load(): List<MemoryItem>
    fun save(items: List<MemoryItem>)
}

/** [code]: `sensitive`|`too_long`|`memory_full`|`not_found`|`duplicate_id`|`unavailable` (the memory file can't be read for now). */
class MemoryRejected(val code: String) : Exception(code)

/**
 * The single write entry point for memory. All write methods share one lock: writes from parallel tasks are serialized.
 * Writes go through [SensitiveFilter] first; every change persists the whole file to disk; undo tokens are kept in memory only, the latest [UNDO_KEEP] of them.
 */
class MemoryStore(
    private val persistence: MemoryPersistence,
    val clock: () -> Long,
    private val ids: () -> String,
    val limit: Int = 500,
    /**
     * When the user asks Mika to remember something and the content contains specific values the user did not say: false (default) rejects it; true saves it as is, with the source recorded as `inferred`
     * (see [MemorySource]). Set by the switch in "Memory & skills"; read fresh on every save.
     */
    val inferenceAllowed: () -> Boolean = { false },
) {
    private val lock = Any()
    // When it can't be read (the keystore is briefly unavailable), use it as empty for now, but do not allow writes: a write would overwrite the real memory file with an empty list
    @Volatile private var loaded = false
    private val _items = MutableStateFlow(tryLoad() ?: emptyList())
    val items: StateFlow<List<MemoryItem>> = _items.asStateFlow()

    /** Whether the memory file was read this time; when false every write is rejected (`unavailable`), and [reloadIfNeeded] tries again next time. */
    val available: Boolean get() = loaded

    /** If it was not read before, read it again (called at the start of every task and before every write); returns true if it was read. */
    fun reloadIfNeeded(): Boolean = synchronized(lock) {
        if (loaded) return true
        val got = tryLoad() ?: return false
        _items.value = got
        true
    }

    private fun tryLoad(): List<MemoryItem>? = try {
        persistence.load().also { loaded = true }
    } catch (e: Exception) {
        null
    }

    // Insertion order is age order; when over the limit the oldest is dropped
    private val undos = LinkedHashMap<String, Change>()

    fun add(kind: MemoryKind, content: String, keywords: List<String>, source: MemorySource): Result<Change.Added> = synchronized(lock) {
        if (!reloadIfNeeded()) return Result.failure(MemoryRejected("unavailable"))
        val text = clean(content)
        val kws = cleanKeywords(keywords)
        check(text, kws, source)?.let { return Result.failure(it) }
        if (_items.value.size >= limit) return Result.failure(MemoryRejected("memory_full"))
        val now = clock()
        val id = ids()
        if (_items.value.any { it.id == id }) return Result.failure(MemoryRejected("duplicate_id"))
        val item = MemoryItem(
            id = id, kind = kind, content = text, keywords = kws, source = source,
            status = if (kind == MemoryKind.procedure) MemoryStatus.pending else MemoryStatus.active,
            createdAt = now, updatedAt = now,
        )
        commit(_items.value + item)
        Result.success(remember { Change.Added(item, it) })
    }

    /**
     * When [keywords]/[source] is null the original value is kept. A how-to whose content is changed by a new non-manual source (model extraction, memory_save / memory_edit) needs approval again;
     * changing only the keywords does not count. Changes made by the user in settings (manual) or without a source keep the current status.
     */
    fun update(id: String, content: String, keywords: List<String>?, source: MemorySource?): Result<Change.Updated> = synchronized(lock) {
        if (!reloadIfNeeded()) return Result.failure(MemoryRejected("unavailable"))
        val matches = _items.value.filter { it.id == id }
        if (matches.size > 1) return Result.failure(MemoryRejected("duplicate_id"))
        val before = matches.singleOrNull() ?: return Result.failure(MemoryRejected("not_found"))
        val text = clean(content)
        val kws = keywords?.let(::cleanKeywords) ?: before.keywords
        val src = source ?: before.source
        check(text, kws, src)?.let { return Result.failure(it) }
        val reapprove = before.kind == MemoryKind.procedure && source != null && source.type != "manual" && text != before.content
        val item = before.copy(
            content = text, keywords = kws, source = src, updatedAt = clock(),
            // Edited again while still pending: replaces stays the last approved version (a new item has none, so null): "No thanks" only goes back to approved content
            replaces = when {
                before.status == MemoryStatus.pending -> before.replaces
                text != before.content -> before.content
                else -> before.replaces
            },
            status = if (reapprove) MemoryStatus.pending else before.status,
        )
        commit(_items.value.map { if (it.id == id) item else it })
        Result.success(remember { Change.Updated(item, before, it) })
    }

    fun forget(id: String): Result<Change.Forgot> = synchronized(lock) {
        if (!reloadIfNeeded()) return Result.failure(MemoryRejected("unavailable"))
        val matches = _items.value.filter { it.id == id }
        if (matches.size > 1) return Result.failure(MemoryRejected("duplicate_id"))
        val before = matches.singleOrNull() ?: return Result.failure(MemoryRejected("not_found"))
        commit(_items.value.filter { it.id != id })
        Result.success(remember { Change.Forgot(before, it) })
    }

    /**
     * Unknown, expired or already used token -> false. Undoing an update only happens if the item still looks as this change left it (changed/forgotten again since -> false),
     * so that later changes are not wiped out along with it. Throws if persisting to disk fails; the token is kept so it can be retried.
     */
    fun undo(token: String): Boolean = synchronized(lock) {
        val change = undos[token] ?: return false
        val cur = _items.value
        val next = when (change) {
            is Change.Added -> cur.filter { it.id != change.item.id }
            is Change.Updated -> {
                // Only look at the fields this change touched; later use counts and pinning do not count as "changed again", and are kept on restore
                val now = cur.find { it.id == change.item.id }
                if (now == null || now.content != change.item.content || now.keywords != change.item.keywords || now.source != change.item.source) return false
                val restored = change.before.copy(useCount = now.useCount, lastUsedAt = now.lastUsedAt, pinned = now.pinned)
                cur.map { if (it.id == restored.id) restored else it }
            }
            is Change.Forgot -> cur.filter { it.id != change.before.id } + change.before
        }
        commit(next)
        undos.remove(token)
        true
    }

    fun approve(id: String): Boolean = synchronized(lock) {
        if (!loaded) return false
        val cur = _items.value
        if (cur.none { it.id == id && it.status == MemoryStatus.pending }) return false
        commit(cur.map { if (it.id == id) it.copy(status = MemoryStatus.active) else it })
        true
    }

    /**
     * The user rejects a pending edit: restore the content to the version in [MemoryItem.replaces] and keep it active, instead of deleting the whole item.
     * Only works for pending existing items (with replaces); a new pending item has no old content, returns false.
     */
    fun revertPending(id: String): Boolean = synchronized(lock) {
        if (!loaded) return false
        val cur = _items.value
        val item = cur.singleOrNull { it.id == id } ?: return false
        if (item.status != MemoryStatus.pending) return false
        val previous = item.replaces?.takeIf { it.isNotBlank() } ?: return false
        commit(cur.map {
            if (it.id == id) it.copy(content = previous, replaces = null, status = MemoryStatus.active, updatedAt = clock()) else it
        })
        true
    }

    /**
     * "No thanks" on a how-to pending approval (shared by the result card and "To review" in settings). If the item is no longer pending (approved elsewhere): leave it alone,
     * and do not undo even if the undo token is still valid. [token] is the undo token of that add or edit: while still valid (no restart since), undo it;
     * once expired (tokens live only in memory), go by whether the item has old content: an edit of an existing item restores the original and keeps it in effect ([revertPending]); only a brand-new item is deleted.
     */
    fun rejectPending(id: String, token: String?): Boolean = synchronized(lock) {
        if (_items.value.none { it.id == id && it.status == MemoryStatus.pending }) return false
        if (token != null && undo(token)) return true
        revertPending(id) || forget(id).isSuccess
    }

    fun setPinned(id: String, pinned: Boolean): Unit = synchronized(lock) {
        if (!loaded) return
        val cur = _items.value
        if (cur.none { it.id == id }) return
        commit(cur.map { if (it.id == id) it.copy(pinned = pinned) else it })
    }

    fun markUsed(ids: List<String>): Unit = synchronized(lock) {
        if (ids.isEmpty() || !loaded) return
        val set = ids.toSet()
        val now = clock()
        commit(_items.value.map { if (it.id in set) it.copy(useCount = it.useCount + 1, lastUsedAt = now) else it })
    }

    /** The user wants to clear everything: an unreadable original file is also overwritten with an empty list, which is exactly what the user means. */
    fun clearAll(): Unit = synchronized(lock) {
        undos.clear()
        loaded = true
        commit(emptyList())
    }

    private fun check(content: String, keywords: List<String>, source: MemorySource): MemoryRejected? {
        if (content.isEmpty() || content.length > MAX_CONTENT) return MemoryRejected("too_long")
        val texts = listOf(content) + keywords + listOfNotNull(source.quote)
        if (texts.any { SensitiveFilter.hit(it) != null }) return MemoryRejected("sensitive")
        return null
    }

    private fun cleanKeywords(keywords: List<String>) =
        keywords.map(::clean).filter { it.isNotEmpty() }.distinct().take(MAX_KEYWORDS)

    private fun commit(next: List<MemoryItem>) {
        // Last-resort safeguard: no write may happen without the original file having been read
        check(loaded) { "memory not loaded" }
        persistence.save(next)
        _items.value = next
    }

    private fun <C : Change> remember(make: (String) -> C): C {
        val change = make(ids())
        undos[change.undoToken] = change
        while (undos.size > UNDO_KEEP) undos.remove(undos.keys.first())
        return change
    }

    companion object {
        const val MAX_CONTENT = 200
        const val MAX_KEYWORDS = 8
        const val UNDO_KEEP = 50
        private val WHITESPACE = Regex("\\s+")

        // Line breaks and runs of whitespace are collapsed to one space: the memory block numbers items by line, so content cannot contain line breaks
        private fun clean(content: String) = WHITESPACE.replace(content.trim(), " ")

        /** The character count in the input field is computed as it would be stored (after [clean]), so it does not disagree with whether it can actually be saved. */
        fun storedLength(content: String): Int = clean(content).length
    }
}
