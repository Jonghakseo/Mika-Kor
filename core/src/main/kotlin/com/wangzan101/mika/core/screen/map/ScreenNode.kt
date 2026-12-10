// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.map

import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Where an action took the map: changed screen / same screen changed state / no change / jumped to another app / unknown. */
enum class TransitionEffect { NAVIGATED, STATE_CHANGED, NONE, LEFT_APP, UNKNOWN }

/**
 * A tap navigation edge: on some screen, perform [action] (target element [target]) → arrive at screen [to].
 * [count] is how many times it worked, [offTrack] how many times the tap did not lead where expected. The same edge is deduplicated by [key].
 */
@Serializable
data class Transition(
    val action: String,
    val target: String?,
    val effect: TransitionEffect,
    val to: String?,
    val count: Int = 0,
    val offTrack: Int = 0,
) {
    /** Dedup key: the same (action, target, effect, destination screen) is one edge; counts and off-track runs are tracked separately. */
    fun key(): String = "$action\u0000${target ?: ""}\u0000${effect.name}\u0000${to ?: ""}"
}

/**
 * A structural page (screen). Its identity is self-described by the skeleton anchors [anchors]; the name/level fields are left empty in this version, to be labeled later.
 * Keys of [transitions] are [Transition.key], values are the edges.
 */
@Serializable
data class ScreenNode(
    val id: String,
    val app: String,
    val name: String = "",
    val anchors: Map<String, Int> = emptyMap(),
    val levels: Map<String, Int> = emptyMap(),
    val transitions: Map<String, Transition> = emptyMap(),
    val visits: Int = 0,
    val status: String = "provisional",
)

/** Deterministic screen id: the same (app, skeleton signature) always gives the same id, so a full rebuild is byte-identical. */
object ScreenId {
    fun of(app: String, signature: String): String {
        val bytes = MessageDigest.getInstance("SHA-256")
            .digest((app + "\u0000" + signature).toByteArray(Charsets.UTF_8))
        return bytes.take(8).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    /** Skeleton anchor signature: the stable skeleton texts, deduplicated, sorted and joined. Map building and self-check share the same definition. */
    fun signature(texts: List<String>): String = texts.distinct().sorted().joinToString("\u0000")
}

object ScreenNodeCodec {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    fun encode(n: ScreenNode): String = json.encodeToString(ScreenNode.serializer(), n)
    fun decode(s: String): ScreenNode = json.decodeFromString(ScreenNode.serializer(), s)
}
