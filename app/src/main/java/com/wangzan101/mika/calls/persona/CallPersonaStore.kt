// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.calls.persona

import android.content.Context
import com.wangzan101.mika.settings.KeystoreKeyCipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Base64
import java.util.UUID

internal interface CallPersonaBackend {
    fun read(): String?
    fun write(value: String): Boolean
}

/** Call persona and owner details. The details hold personal information such as the phone number and address, so like call instructions they are stored encrypted on this phone. */
class CallPersonaStore internal constructor(
    private val backend: CallPersonaBackend,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val mutable = MutableStateFlow(CallPersonaConfig())
    val state = mutable.asStateFlow()
    private val failed = MutableStateFlow(false)
    /** The saved settings cannot be read: they are not overwritten and the UI shows a note; calls treat the persona as off. */
    val loadFailed = failed.asStateFlow()
    private var loaded = false

    @Synchronized fun load(): Boolean {
        if (loaded) return true
        return try {
            val raw = backend.read()
            require(raw == null || raw.length <= MAX_STORAGE_CHARS)
            val config = raw?.let { json.decodeFromString<CallPersonaConfig>(it) } ?: CallPersonaConfig()
            require(valid(config))
            mutable.value = config
            loaded = true
            failed.value = false
            true
        } catch (_: Exception) {
            failed.value = true
            false
        }
    }

    /** Taken once when a call starts; null when it cannot be read (the persona counts as off). */
    fun snapshot(): CallPersonaConfig? = if (load()) mutable.value else null

    /** Changes the settings. Throws [IllegalArgumentException] when, after tidying, they exceed the limits or are invalid, and [IllegalStateException] when the old data cannot be read. */
    @Synchronized fun update(change: (CallPersonaConfig) -> CallPersonaConfig) {
        check(load()) { "Call persona settings could not be read; not overwriting them." }
        val next = normalized(change(mutable.value))
        require(valid(next)) { "Invalid call persona settings." }
        if (next == mutable.value) return
        check(runCatching { backend.write(json.encodeToString(next)) }.getOrDefault(false)) { "Call persona settings could not be saved." }
        mutable.value = next
    }

    /** Creates or edits a card: an empty id means a new card, added at the end. */
    fun saveCard(card: PersonaCard) = update { c ->
        val row = card.copy(id = card.id.ifBlank(newId))
        if (c.personas.any { it.id == row.id }) c.copy(personas = c.personas.map { if (it.id == row.id) row else it })
        else c.copy(personas = c.personas + row)
    }

    /** Deletes a card; the last card cannot be deleted, and deleting the card in use switches to the first one (see [normalized]). */
    fun deleteCard(id: String) = update { c -> if (c.personas.size <= 1) c else c.copy(personas = c.personas.filterNot { it.id == id }) }

    /** When [index] is null the item is added at the end. */
    fun saveOwner(index: Int?, item: OwnerItem) = update { c ->
        if (index == null || index !in c.owner.indices) c.copy(owner = c.owner + item)
        else c.copy(owner = c.owner.mapIndexed { i, o -> if (i == index) item else o })
    }

    fun deleteOwner(index: Int) = update { c -> c.copy(owner = c.owner.filterIndexed { i, _ -> i != index }) }

    private fun normalized(c: CallPersonaConfig): CallPersonaConfig {
        val seen = HashSet<String>()
        val cards = c.personas.ifEmpty { PersonaDefaults.cards }.map { p ->
            val fixed = p.copy(name = p.name.trim(), who = p.who.trim(), examples = p.examples.trim(), hear = p.hear.trim(),
                wait = p.wait.trim(), whoami = p.whoami.trim(), thinking = p.thinking.trim(), okay = p.okay.trim())
            if (fixed.id.isBlank() || !seen.add(fixed.id)) fixed.copy(id = newId()).also { seen.add(it.id) } else fixed
        }
        return c.copy(
            ownerName = c.ownerName.trim(),
            personas = cards,
            activeId = cards.firstOrNull { it.id == c.activeId }?.id ?: cards.first().id,
            owner = c.owner.map { it.copy(key = it.key.trim(), value = it.value.trim()) },
        )
    }

    companion object {
        const val MAX_CARDS = 12
        const val MAX_OWNER_ITEMS = 30
        const val MAX_NAME_CHARS = 20
        const val MAX_WHO_CHARS = 600
        const val MAX_EXAMPLES_CHARS = 1_200
        const val MAX_LINE_CHARS = 60
        const val MAX_KEY_CHARS = 20
        const val MAX_VALUE_CHARS = 200
        private const val MAX_STORAGE_CHARS = 100_000

        private fun valid(c: CallPersonaConfig): Boolean =
            c.ownerName.length <= MAX_NAME_CHARS &&
                c.personas.size in 1..MAX_CARDS && c.personas.map { it.id }.distinct().size == c.personas.size &&
                c.personas.all(::validCard) &&
                c.owner.size <= MAX_OWNER_ITEMS &&
                c.owner.all { it.key.isNotBlank() && it.key.length <= MAX_KEY_CHARS && it.value.length <= MAX_VALUE_CHARS }

        private fun validCard(p: PersonaCard): Boolean =
            Regex("[A-Za-z0-9_-]{1,100}").matches(p.id) &&
                p.name.isNotBlank() && p.name.length <= MAX_NAME_CHARS &&
                p.who.isNotBlank() && p.who.length <= MAX_WHO_CHARS && p.examples.length <= MAX_EXAMPLES_CHARS &&
                listOf(p.hear, p.wait, p.whoami, p.thinking, p.okay).all { it.length <= MAX_LINE_CHARS }

        fun create(context: Context): CallPersonaStore {
            val prefs = context.applicationContext.getSharedPreferences("mika_call_persona", Context.MODE_PRIVATE)
            val cipher = KeystoreKeyCipher("mika-call-persona")
            return CallPersonaStore(object : CallPersonaBackend {
                override fun read(): String? {
                    val encoded = prefs.getString("encrypted_persona_v1", null) ?: return null
                    require(encoded.length <= 500_000)
                    val plain = cipher.decrypt(Base64.getDecoder().decode(encoded))
                    return try { plain.toString(Charsets.UTF_8) } finally { plain.fill(0) }
                }
                override fun write(value: String): Boolean {
                    val plain = value.toByteArray(Charsets.UTF_8)
                    return try {
                        prefs.edit().putString("encrypted_persona_v1", Base64.getEncoder().encodeToString(cipher.encrypt(plain))).commit()
                    } finally { plain.fill(0) }
                }
            })
        }
    }
}
