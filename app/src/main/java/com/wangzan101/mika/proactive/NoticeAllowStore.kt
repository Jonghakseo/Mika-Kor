// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.proactive

import com.wangzan101.mika.core.workspace.AtomicFiles
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.*

/**
 * Which apps' notifications Proactive reads: a package-name allowlist in its own JSON file, replaced atomically as a whole. Empty by default: reads none.
 *
 * A file that can't be read (broken, or written by a newer version) counts as empty: better to read too little. But that doesn't mean the user selected none: [readable] is false then,
 * and nothing else may delete what has been gathered based on this empty list (see LearnRunner.poke). The next time the user changes the list it is written as usual, and from then on it can be read.
 *
 * When writing fails (storage full and the like), lean toward reading less: removing an app still takes effect in memory (it isn't read for the rest of this run), adding an app doesn't take effect;
 * both report truthfully that it wasn't saved ([setAllowed] returns false) and don't throw. A "remove" that wasn't saved must be redone after a restart, see [AllowEdits].
 */
class NoticeAllowStore(private val file: File) {
    /** Whether the list was really read (no file counts as read: it's just empty). */
    @Volatile var readable: Boolean = true
        private set

    private val mutable = MutableStateFlow(load())
    val state: StateFlow<Set<String>> = mutable.asStateFlow()

    fun current(): Set<String> = mutable.value

    /**
     * The in-memory list has fewer than the file (a "remove" wasn't saved): on the next list change, write it again whether or not anything changed.
     * The page uses this to ask the user to select again; it keeps asking until it has been written, regardless of whether the latest change succeeded.
     */
    @Volatile var dirty = false
        private set

    /**
     * Whether to read this app's notifications. Returns whether it is saved (if the list is already like that and the file matches, nothing needs writing, and it counts as saved).
     * When not saved: a removal still takes effect in memory, an addition is not made (an app already in the list is not affected and still counts as a success).
     */
    @Synchronized fun setAllowed(pkg: String, allowed: Boolean): Boolean {
        val now = current()
        val next = if (allowed) now + pkg else now - pkg
        if (next == now && !dirty) return true
        if (persist(next)) return true
        if (!allowed) {
            mutable.value = next
            dirty = true
            return false
        }
        // What failed to write was only the pending "remove" of other apps: this app was in the list already, and is in the file too
        return next == now
    }

    @Synchronized fun clear(): Boolean {
        if (persist(emptySet())) return true
        mutable.value = emptySet()
        dirty = true
        return false
    }

    /** Write the whole thing; replace the in-memory copy only on success. If writing fails (storage full, directory not writable), return false and leave memory alone. */
    private fun persist(next: Set<String>): Boolean {
        try {
            file.parentFile?.mkdirs()
            val json = buildJsonObject {
                put("version", 1)
                put("allowed", JsonArray(next.sorted().map(::JsonPrimitive)))
            }
            // Persist to disk first, then replace: a power loss won't leave an empty file in place of the original list
            AtomicFiles.write(file, json.toString(), durable = true)
        } catch (e: java.io.IOException) {
            return false
        } catch (e: SecurityException) {
            return false
        }
        readable = true
        dirty = false
        mutable.value = next
        return true
    }

    private fun load(): Set<String> {
        if (!file.exists()) return emptySet()
        return runCatching {
            val o = Json.parseToJsonElement(file.readText()).jsonObject
            require(o["version"]?.jsonPrimitive?.int == 1)
            o.getValue("allowed").jsonArray.map { it.jsonPrimitive.content }.toSet()
        }.getOrElse {
            readable = false
            emptySet()
        }
    }
}

/** Apps the user set to "don't read" whose list file failed to write (package names only): stored in preferences and applied first after a restart. */
interface AllowRevokes {
    var allowRevoked: Set<String>
}

/**
 * The two steps of changing the list: write the list file; when a "don't read" fails to write, record the app in [AllowRevokes].
 * Without the record, the app isn't read for the rest of this run, but it is still in the file, and after a process restart it is read again without the user knowing.
 *
 * This record is only best effort: if the list can't be written, storage is most likely full, and then the preferences most likely can't be written either (we don't know here whether it worked).
 * The real catch-all is the line on the page saying it wasn't saved and to select again; it stays as long as the list hasn't been written ([NoticeAllowStore.dirty]).
 */
internal object AllowEdits {
    /** Whether to read this app: returns whether the list file was saved (see [NoticeAllowStore.setAllowed]). */
    fun set(store: NoticeAllowStore, revokes: AllowRevokes, pkg: String, allowed: Boolean): Boolean {
        val saved = store.setAllowed(pkg, allowed)
        val pending = revokes.allowRevoked
        val next = when {
            !allowed && !saved -> pending + pkg
            saved -> pending - pkg
            else -> pending
        }
        if (next != pending) revokes.allowRevoked = next
        return saved
    }

    /** At startup: first remove from the in-memory list the "don't read" entries that weren't saved last time, then try writing again; those written successfully are no longer remembered. Call before reading any notification. */
    fun replay(store: NoticeAllowStore, revokes: AllowRevokes) {
        val pending = revokes.allowRevoked
        if (pending.isEmpty()) return
        val left = pending.filterNot { store.setAllowed(it, false) }.toSet()
        if (left != pending) revokes.allowRevoked = left
    }
}
