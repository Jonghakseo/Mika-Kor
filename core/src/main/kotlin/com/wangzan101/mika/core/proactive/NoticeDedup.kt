// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * Deduplication: for each notification key, records the post time seen and the time of the newest message seen, keeping [capacity] keys by most recent use.
 * Ordinary notifications are judged by (key, post time); a conversation-style notification counts as new only if it has messages newer than those seen last time.
 * Only times are recorded, not notification content; the key is not recorded verbatim either: it carries a tag chosen by the posting app (which may contain a conversation identifier),
 * so both in memory and in what [encode] writes out there is only the first [ID_HEX] hex digits of the key's SHA-256 ([idOf]), and the original key cannot be worked out from what is persisted.
 *
 * Message times are filled in by the posting app and cannot be fully trusted ([trusted]): going by time alone, one filled in with a future time would be recorded as the watermark as is, and real new messages afterwards would always be "older" than it;
 * when all are 0, or several are squeezed into the same millisecond, the later ones would never count as new either. So untrusted times do not go into the watermark, and when there is last time's content to compare, the content is compared:
 * whether this time's messages include any not seen last time. Each message's fingerprint is kept in memory only (not persisted: the persisted copy was agreed to hold only times),
 * so right after the process restarts there is nothing to compare the first time, only the time; and if the time is untrusted on that occasion too, it counts as seen.
 */
class NoticeDedup(private val capacity: Int = DEFAULT_CAPACITY) {
    /** [sigs] are the fingerprints of the messages seen last time (in memory only; absent when read back). */
    private data class Seen(val postedAtMs: Long, val lastMessageAtMs: Long, val sigs: Set<Long>? = null)

    /** The messages in an accepted notification seen for the first time this time (oldest to newest); empty if it is not conversation-style. */
    class Admitted(val newMessages: List<NoticeMessage>)

    private val seen = object : LinkedHashMap<String, Seen>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Seen>) = size > capacity
    }

    /** Whether [record] has new content; if so, records it and returns true. */
    fun accept(record: NoticeRecord): Boolean = admit(record) != null

    /** If [record] has new content, records it and says which of its messages are seen for the first time this time; null if there is no new content. */
    @Synchronized fun admit(record: NoticeRecord): Admitted? {
        val id = idOf(record.key)
        val before = seen[id]
        if (!record.conversation || record.messages.isEmpty()) {
            val fresh = before == null || record.postedAtMs != before.postedAtMs
            // Keep last time's message fingerprints: this time just carried no messages (or only empty ones), and when the next one does there must still be something to compare against
            if (fresh) seen[id] = Seen(record.postedAtMs, before?.lastMessageAtMs ?: Long.MIN_VALUE, before?.sigs)
            return if (fresh) Admitted(emptyList()) else null
        }
        // A recorded watermark later than this notification's post time cannot be real: treat it as absent
        val mark = before?.lastMessageAtMs?.takeIf { trusted(it, record.postedAtMs) || it < 1 } ?: Long.MIN_VALUE
        val sigs = record.messages.map(::fingerprint)
        val known = before?.sigs
        val new = when {
            before == null -> record.messages
            // Last time's content is there to compare: the messages this time that were not seen last time (neither the app pushing the oldest ones out of the list nor wrongly filled-in times cause a miscount)
            known != null -> record.messages.filterIndexed { i, _ -> sigs[i] !in known }
            // First time after a restart: only the time can be used, and only trusted times count
            else -> record.messages.filter { trusted(it.atMs, record.postedAtMs) && it.atMs > mark }
        }
        val newest = record.messages.filter { trusted(it.atMs, record.postedAtMs) }.maxOfOrNull { it.atMs }
        val fresh = before == null || new.isNotEmpty()
        // Record this time's content even if it is not new: so that next time there is something to compare
        seen[id] = Seen(if (fresh) record.postedAtMs else before!!.postedAtMs, maxOf(newest ?: Long.MIN_VALUE, mark), sigs.toSet())
        return if (fresh) Admitted(new) else null
    }

    @Synchronized fun clear() = seen.clear()

    @Synchronized fun size(): Int = seen.size

    /** `{"v":2,"seen":[[key id, post time, newest message time], …]}`, oldest to newest. */
    @Synchronized fun encode(): String = JsonObject(mapOf(
        "v" to JsonPrimitive(FORMAT),
        "seen" to JsonArray(seen.map { (id, v) ->
            JsonArray(listOf(JsonPrimitive(id), JsonPrimitive(v.postedAtMs), JsonPrimitive(v.lastMessageAtMs)))
        }),
    )).toString()

    companion object {
        const val DEFAULT_CAPACITY = 500
        /** Version of the stored format; data in any other version is read as empty. */
        const val FORMAT = 2
        const val ID_HEX = 16
        private const val HEX = "0123456789abcdef"

        /** Id of a notification key: the first [ID_HEX] lowercase hex digits of the SHA-256 of its UTF-8. Hex is written by hand, not with HexFormat, which only exists from Android 34. */
        fun idOf(key: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
            return buildString(ID_HEX) {
                for (i in 0 until ID_HEX / 2) {
                    val b = digest[i].toInt() and 0xff
                    append(HEX[b ushr 4]); append(HEX[b and 0x0f])
                }
            }
        }

        private fun isId(s: String) = s.length == ID_HEX && s.all { it in HEX }

        /** A message's time may be this much later than the notification's post time: the sending server's clock running a little ahead of the phone is common. */
        const val CLOCK_SKEW_MS = 2 * 60_000L

        /**
         * Whether a message's own time ([atMs], filled in by the posting app) can be trusted: it must be between 1 and the post time recorded by the system ([postedAtMs]);
         * a little later ([CLOCK_SKEW_MS]) also counts. Missing, 0, or much later than the notification was posted (filled in wrongly, or deliberately set in the future): all untrusted.
         * The notification journal also uses this to time its entries.
         */
        fun trusted(atMs: Long, postedAtMs: Long): Boolean = atMs in 1..postedAtMs + CLOCK_SKEW_MS

        /** Fingerprint of a message (who said it, what was said, what time): the first 8 bytes of SHA-256. Only used in memory to compare "seen last time or not". */
        private fun fingerprint(m: NoticeMessage): Long {
            val d = MessageDigest.getInstance("SHA-256").digest((m.sender.orEmpty() + "\u0000" + m.text + "\u0000" + m.atMs).toByteArray(Charsets.UTF_8))
            var out = 0L
            for (i in 0 until 8) out = (out shl 8) or (d[i].toLong() and 0xff)
            return out
        }

        /** Reads back the result of [encode]; anything unreadable (corrupt, another format version, ids that do not look like ids) is treated as empty. */
        fun decode(text: String?, capacity: Int = DEFAULT_CAPACITY): NoticeDedup {
            val d = NoticeDedup(capacity)
            if (text.isNullOrBlank()) return d
            runCatching {
                val o = Json.parseToJsonElement(text).jsonObject
                require(o.getValue("v").jsonPrimitive.int == FORMAT)
                val entries = o.getValue("seen").jsonArray.map { e ->
                    val a = e.jsonArray
                    val id = a[0].jsonPrimitive.content
                    require(a[0].jsonPrimitive.isString && isId(id))
                    id to Seen(a[1].jsonPrimitive.long, a[2].jsonPrimitive.long)
                }
                entries.forEach { (k, v) -> d.seen[k] = v }
            }.onFailure { d.seen.clear() }
            return d
        }
    }
}
