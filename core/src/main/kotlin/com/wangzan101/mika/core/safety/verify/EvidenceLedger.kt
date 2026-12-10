// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.safety.verify

import com.wangzan101.mika.core.model.takeLastWhole
import com.wangzan101.mika.core.model.takeWhole
import com.wangzan101.mika.core.screen.observation.InputHints
import com.wangzan101.mika.core.screen.observation.ObsKind
import com.wangzan101.mika.core.screen.observation.Observation
import com.wangzan101.mika.core.run.record.Redactor

/**
 * All the material the assistant actually read during one task (the evidence ledger): screen readings, web page reads, command output and files read, and facts in tool results.
 * The runtime verifier and the evaluation's check use the same ledger and the same selection rule ([forAnswer]), so the two never look at different things.
 *
 * - Redacted before entry ([Redactor.evidence]), each entry truncated by source; for identical text only the latest is kept (its origin is updated).
 *   After a takeover, text in input fields not typed by the assistant (filled in by the user during the takeover) is not recorded; lines of command output that appear verbatim in the command itself (echo) are not recorded.
 * - The total size has a cap ([capChars]): beyond it the oldest are dropped first. This is a memory safety cap that normal tasks never hit.
 * - Entries handed to the check ([forAnswer]): every entry containing some fact of the answer (none dropped), the latest entry for each app or URL those entries come from or the answer mentions
 *   (something read later may contradict the answer), and the [RECENT] most recently read. Ordered by when they were read. The code check looks at the full text of these entries;
 *   the verifier model sees only their excerpts ([excerpt]: the lines matching facts and a few lines around them, with a cap on the total size), with their origin (which step, which kind of source, which app or URL, web page title).
 *   Selection only decides what is shown; the check rule ([Grounding]) doesn't change: what was never read is not in the ledger, and no selection can prove it.
 * - Text the assistant typed into input fields doesn't vouch for the answer: the text in that input field, and suggestion lines starting with it while the field still has focus, are removed when selecting;
 *   result titles that happen to equal the search words are kept. When it's unknown which lines belong to input fields (old records), lines that equal the typed text as a whole are removed.
 */
class EvidenceLedger(private val capChars: Int = STORE_CHARS) {
    private val entries = ArrayDeque<Observation>()
    private val typed = mutableSetOf<String>()
    private var total = 0
    private var seq = 0
    private var afterTakeover = false

    val all: List<Observation> get() = entries.toList()
    val isEmpty: Boolean get() = entries.isEmpty()

    /**
     * Records one observation; nothing is recorded if it is empty after redaction and truncation. Returns the recorded entry (with ID, step and time filled in; [step] and [atMs] are the current ones).
     * [Observation.inputs] in the observation is the text in the input fields at that time; [Observation.authored] is what the assistant wrote itself (the command it ran): lines appearing verbatim in it are echo and are not recorded.
     */
    fun add(o: Observation, step: Int = o.step, atMs: Long = o.atMs): Observation? {
        val ins = o.inputs?.names?.map(::norm)?.filter { it.isNotEmpty() }
        var lines = Redactor.evidence(o.text).lines()
        // Text the user filled in during a takeover (not typed into the input field by the assistant) is not kept
        if (afterTakeover && ins != null) lines = lines.filterNot { l -> norm(l).let { n -> n in ins && typed.none { it in n } } }
        o.authored?.let(::norm)?.takeIf { it.isNotEmpty() }?.let { a -> lines = lines.filterNot { l -> norm(l).let { it.isNotEmpty() && it in a } } }
        val t = clip(o.kind, lines.joinToString("\n"))
        if (t.isBlank()) return null
        val place = o.place?.let { it.copy(name = Redactor.evidence(it.name)) }
        // The echo has already been removed, so the recorded entry no longer carries what the assistant wrote itself
        return insert(o.copy(text = t, place = place, step = step, atMs = atMs, id = ++seq, authored = null,
            inputs = ins?.let { InputHints(it, o.inputs.focused?.let(::norm)?.takeIf { f -> f.isNotEmpty() }) },
            title = o.title?.let(Redactor::evidence)?.takeIf { it.isNotBlank() }))
    }

    /**
     * Puts back, as is, an observation already recorded at runtime (observed in the run record, already redacted, truncated and with echo removed, and with the ID from that time):
     * no more filtering; it only removes the same older entry as on entry and keeps the total cap. Used to rebuild the ledger offline, the same as the runtime ledger.
     */
    fun restore(o: Observation): Observation {
        seq = maxOf(seq, o.id)
        return insert(o)
    }

    private fun insert(stored: Observation): Observation {
        entries.indexOfFirst { it.text == stored.text && it.place == stored.place }.takeIf { it >= 0 }?.let { total -= entries.removeAt(it).text.length }
        entries.addLast(stored)
        total += stored.text.length
        while (total > capChars && entries.size > 1) total -= entries.removeFirst().text.length
        return stored
    }

    /** This text (after the same redaction and truncation as on entry) is already in the ledger. */
    fun has(kind: ObsKind, text: String): Boolean = clip(kind, Redactor.evidence(text)).let { t -> entries.any { it.text == t } }

    /** Text the assistant typed with type_text; only recorded when not in a password field. */
    fun noteTyped(text: String) {
        norm(text).takeIf { it.isNotEmpty() }?.let { typed += it }
    }

    /** Handed to the user for a takeover: afterwards, text in input fields of screen readings that the assistant didn't type no longer enters the ledger. */
    fun noteTakeover() {
        afterTakeover = true
    }

    /** A copy of the same ledger (used at runtime when handing the ledger to the verifier; later screen readings don't affect this copy). */
    fun copy(): EvidenceLedger = EvidenceLedger(capChars).also { c ->
        c.entries.addAll(entries); c.typed.addAll(typed); c.total = total; c.seq = seq; c.afterTakeover = afterTakeover
    }

    /** Entries handed to the check: see the class description. Input field echo is already removed from each; entries left with no text are not selected. */
    fun forAnswer(goal: String, answer: String): List<Observation> {
        val cands = entries.mapNotNull(::withoutEcho)
        val holds = cands.indices.filter { i -> Grounding.check(goal, answer, listOf(cands[i].text)).let { it.claims.size > it.unmatched.size } }
        val said = (goal + "\n" + answer).lowercase()
        val places = holds.mapNotNull { cands[it].where } + cands.mapNotNull { it.where }.filter { w -> placeNames(w).any { it in said } }
        val latest = places.distinct().map { w -> cands.indexOfLast { it.where == w } }
        val recent = (cands.size - RECENT until cands.size).filter { it >= 0 }
        return (holds + latest + recent).distinct().sorted().map { cands[it] }
    }

    /** The ID of the latest entry (0 if nothing has been entered yet); together with [readSince] it tells whether anything was read again after some moment. */
    val lastId: Int get() = seq

    /** Something was read after ID [id] (screen readings, web pages, command output and files; facts reported by tools don't count as reads). */
    fun readSince(id: Int): Boolean = entries.any { it.id > id && it.kind != ObsKind.Fact }

    /** Entries in which the answer's facts match (input field echo removed, in reading order); empty when the answer has no facts to check. The answer's sources are found with it. */
    fun supporting(goal: String, answer: String): List<Observation> =
        entries.mapNotNull(::withoutEcho).filter { e -> Grounding.check(goal, answer, listOf(e.text)).let { it.claims.size > it.unmatched.size } }

    private fun withoutEcho(e: Observation): Observation? {
        if (typed.isEmpty() || e.kind != ObsKind.Read) return e
        val lines = e.text.lines()
        val ins = e.inputs?.names
        val kept = if (ins == null) lines.filterNot { norm(it) in typed } else {
            // Each input field holding typed text removes one line (result titles with the same text are kept)
            val left = ins.filter { n -> typed.any { it in n } }.groupingBy { it }.eachCount().toMutableMap()
            // An input field that still has focus holds typed text: longer lines starting with that text are suggestions
            val suggesting = e.inputs?.focused?.let { f -> typed.filter { it in f } }.orEmpty()
            lines.filterNot { l ->
                val n = norm(l)
                val k = left[n] ?: 0
                if (k > 0) { left[n] = k - 1; true } else n !in ins && suggesting.any { n.startsWith(it) && n.length > it.length }
            }
        }
        return if (kept.size == lines.size) e else kept.joinToString("\n").takeIf { it.isNotBlank() }?.let { e.copy(text = it) }
    }

    companion object {
        /** The safety cap on the ledger's total characters. */
        const val STORE_CHARS = 400_000
        /** The target cap on the total characters of excerpts given to the verifier model (entries containing the answer's facts are never dropped; when they don't fit, each is shortened further). */
        const val EXCERPT_CHARS = 6_000
        /** How many lines to keep before and after each line matching a fact in an excerpt (reduced step by step to 0 when it doesn't fit). */
        const val EXCERPT_CONTEXT = 2
        /** Entries that match no fact (the latest one for a place, the most recently read) get only this many leading characters. */
        const val HEAD_CHARS = 600
        /** When it doesn't fit, each excerpt keeps at least this many characters. */
        const val MIN_EXCERPT = 300
        /** How many of the most recent entries are handed to the check. */
        const val RECENT = 1
        /** At most this many characters per screen reading, web page or answer from another AI. */
        const val READ_CHARS = 6_000
        /** At most this many characters per command output, file content or tool fact (truncated keeping head and tail). */
        const val OUTPUT_CHARS = 4_000

        private val WS = Regex("\\s+")
        private fun norm(s: String) = s.replace(WS, "")
        private val PLACE_SPLIT = Regex("[^\\p{L}\\p{N}]+")
        private val PLACE_NOISE = setOf("com", "cn", "net", "org", "www", "http", "https", "android", "app", "html", "m")

        /** Words of an app or URL that a goal or answer may mention (segments of package names and domains; too short or too common ones don't count). */
        private fun placeNames(where: String): List<String> =
            where.lowercase().split(PLACE_SPLIT).filter { it.length >= 3 && it !in PLACE_NOISE }

        /**
         * An excerpt for the verifier model: the [hits] lines of [text] plus [context] lines before and after each, with a line "[省略 N 行]" ([N lines omitted]) where things are left out; when no line matches
         * (or with [withHead]) the first [HEAD_CHARS] characters are given as well.
         * [cap] is the maximum characters for this entry (cut by line, and what is cut is marked the same way).
         */
        fun excerpt(text: String, hits: Set<Int>, context: Int, cap: Int = Int.MAX_VALUE, withHead: Boolean = false): String {
            val ls = text.lines()
            var size = 0
            val head = ls.indices.takeWhile { i -> (size < HEAD_CHARS).also { size += ls[i].length + 1 } }.toSet()
            val near = hits.flatMap { h -> (h - context)..(h + context) }.filter { it in ls.indices }.toSet()
            val keep = if (hits.isEmpty() || withHead) head + near else near
            val out = StringBuilder()
            var skipped = 0
            fun flush() { if (skipped > 0) { out.append("[省略 $skipped 行]\n"); skipped = 0 } }
            var room = cap
            for (i in ls.indices) {
                if (i !in keep || room <= 0) { skipped++; continue }
                flush()
                val l = ls[i]
                if (l.length <= room) { out.append(l).append('\n'); room -= l.length + 1 }
                else { out.append(l.take(room)).append("[本行后面省略 ${l.length - room} 字]\n"); room = 0 }
            }
            flush()
            return out.toString().trimEnd()
        }

        private fun clip(kind: ObsKind, t: String): String = when (kind) {
            ObsKind.Read, ObsKind.Reply, ObsKind.UserSaid, ObsKind.Attachment -> t.take(READ_CHARS)
            ObsKind.Output, ObsKind.Fact ->
                if (t.length <= OUTPUT_CHARS) t else t.takeWhole(OUTPUT_CHARS * 3 / 4) + "\n…(中间省略)…\n" + t.takeLastWhole(OUTPUT_CHARS / 4)
        }
    }
}
