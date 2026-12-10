// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.about

import com.wangzan101.mika.core.workspace.AtomicFiles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * One GitHub download mirror. [prefix] looks like `https://ghfast.top/`; the full URL is prefix + the official asset URL.
 * The user can rename, change the address, reorder, add and delete; official GitHub always comes last as the last resort and is not in this list.
 */
@Serializable
data class UpdateMirror(val id: String, val name: String, val prefix: String)

/** Mirror settings used for updates: the master switch and the list tried in order. */
@Serializable
data class MirrorSettings(val enabled: Boolean = false, val mirrors: List<UpdateMirror> = emptyList()) {
    companion object {
        val OFF = MirrorSettings()
    }
}

/** Why saving the mirror list did not go through. The UI changes the list only after the write succeeded. */
enum class UpdateMirrorError { InvalidName, InvalidPrefix, Duplicate, TooMany, SaveFailed, Unreadable }

/**
 * User-managed list of update mirrors. Mirror downloads are on by default. When the file does not exist yet, [UpdateMirrors.PRESETS] is written once;
 * a file saved by an older version (without [DEFAULT_ON_KEY]) turns the switch on once when read and records that; after that, if the user turns it off it stays off.
 * From then on, the user's adds, deletes, edits and reordering are this list itself, and an app upgrade does not overwrite the order the user changed.
 * When it can't be read, the original file is not overwritten until the user explicitly restores the defaults.
 *
 * 포크: 위의 「默认打开」와 옛 파일을 한 번 켜는 규칙은 원본의 동작이고, 이 포크에서는 아래와 같이 다르다.
 * 한국에서는 미러가 필요 없고, 켜면 업데이트 확인·다운로드 요청이 제3자 서버로도 나간다.
 * 그래서 새 설치는 기본으로 꺼 두고(프리셋 목록은 그대로 채운다), 옛 파일도 켜지 않고 저장된 값을 따른다.
 * 저장 형식([DEFAULT_ON_KEY] 포함)은 원본과 같게 둔다.
 */
class UpdateMirrorStore(
    private val file: File,
    private val ids: () -> String = { UUID.randomUUID().toString() },
) {
    private val _mirrors = MutableStateFlow<List<UpdateMirror>>(emptyList())
    private val _enabled = MutableStateFlow(false)
    private val _unreadable = MutableStateFlow(false)
    private var loaded = false
    private var attempted = false

    val mirrors: StateFlow<List<UpdateMirror>> = _mirrors.asStateFlow()
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    /** An existing file can't be read. No adding, deleting or editing then, to avoid overwriting content not yet read with an empty list. */
    val unreadable: StateFlow<Boolean> = _unreadable.asStateFlow()

    @Synchronized
    fun ensureLoaded() {
        if (loaded || attempted) return
        attempted = true
        when (val read = read()) {
            Read.Missing -> {
                val seeded = presets()
                // Even when the write fails, put the presets in memory first: downloads and update checks still work, and the next change writes again.
                // 포크: 새 설치는 미러를 끈 채로 시작한다.
                write(false, seeded)
                publish(false, seeded)
            }
            // 포크: 옛 파일(표시 없음)도 한 번 켜지 않고 저장된 값을 그대로 따른다.
            is Read.Ok -> publish(read.enabled, read.mirrors)
            Read.Failed -> {
                _mirrors.value = emptyList()
                _enabled.value = false
                _unreadable.value = true
                loaded = true
            }
        }
    }

    /** Downloads and update checks take this copy: the switch and the list are read together, so both come from the same settings. */
    @Synchronized
    fun snapshot(): MirrorSettings {
        ensureLoaded()
        return MirrorSettings(_enabled.value, _mirrors.value)
    }

    @Synchronized
    fun setEnabled(on: Boolean): UpdateMirrorError? {
        guard()?.let { return it }
        if (_enabled.value == on) return null
        return commit(on, _mirrors.value)
    }

    @Synchronized
    fun add(name: String, prefix: String): UpdateMirrorError? {
        guard()?.let { return it }
        val prefixValue = UpdateMirrors.normalizePrefix(prefix) ?: return UpdateMirrorError.InvalidPrefix
        val nameValue = displayName(name, prefixValue) ?: return UpdateMirrorError.InvalidName
        if (_mirrors.value.size >= UpdateMirrors.MAX) return UpdateMirrorError.TooMany
        if (_mirrors.value.any { it.prefix.equals(prefixValue, ignoreCase = true) }) return UpdateMirrorError.Duplicate
        return commit(_enabled.value, _mirrors.value + UpdateMirror(ids(), nameValue, prefixValue))
    }

    @Synchronized
    fun update(id: String, name: String, prefix: String): UpdateMirrorError? {
        guard()?.let { return it }
        val prefixValue = UpdateMirrors.normalizePrefix(prefix) ?: return UpdateMirrorError.InvalidPrefix
        val nameValue = displayName(name, prefixValue) ?: return UpdateMirrorError.InvalidName
        val index = _mirrors.value.indexOfFirst { it.id == id }
        if (index < 0) return null
        if (_mirrors.value.anyIndexed { i, m -> i != index && m.prefix.equals(prefixValue, ignoreCase = true) }) {
            return UpdateMirrorError.Duplicate
        }
        return commit(
            _enabled.value,
            _mirrors.value.mapIndexed { i, mirror -> if (i == index) mirror.copy(name = nameValue, prefix = prefixValue) else mirror },
        )
    }

    @Synchronized
    fun delete(id: String): UpdateMirrorError? {
        guard()?.let { return it }
        if (_mirrors.value.none { it.id == id }) return null
        return commit(_enabled.value, _mirrors.value.filterNot { it.id == id })
    }

    /** Sorts by the full ID list seen when the drag started, so no mirror is lost to concurrent adds or deletes. */
    @Synchronized
    fun reorder(ids: List<String>): UpdateMirrorError? {
        guard()?.let { return it }
        val current = _mirrors.value
        if (ids.size != current.size || ids.toSet() != current.map { it.id }.toSet()) return UpdateMirrorError.SaveFailed
        val byId = current.associateBy { it.id }
        val reordered = ids.map { byId.getValue(it) }
        return if (reordered == current) null else commit(_enabled.value, reordered)
    }

    /** Called when the user explicitly wants the presets back; an unreadable old file is also replaced here. */
    @Synchronized
    fun resetDefaults(): UpdateMirrorError? = commit(_enabled.value, presets())

    private fun presets() = UpdateMirrors.PRESETS.map { UpdateMirror(ids(), it.name, it.prefix) }

    private fun guard(): UpdateMirrorError? {
        ensureLoaded()
        return if (_unreadable.value) UpdateMirrorError.Unreadable else null
    }

    private fun publish(enabled: Boolean, mirrors: List<UpdateMirror>) {
        _enabled.value = enabled
        _mirrors.value = mirrors
        _unreadable.value = false
        loaded = true
    }

    private fun commit(enabled: Boolean, mirrors: List<UpdateMirror>): UpdateMirrorError? {
        if (!write(enabled, mirrors)) return UpdateMirrorError.SaveFailed
        publish(enabled, mirrors)
        return null
    }

    private fun read(): Read {
        if (!file.exists()) return Read.Missing
        if (!file.isFile) return Read.Failed
        return try {
            val o = Json.parseToJsonElement(file.readText()) as? JsonObject ?: return Read.Failed
            val enabled = (o["enabled"] as? JsonPrimitive)?.booleanOrNull ?: false
            val array = o["mirrors"] as? JsonArray ?: JsonArray(emptyList())
            val mirrors = array.mapNotNull { element ->
                val m = element as? JsonObject ?: return@mapNotNull null
                val id = text(m, "id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val name = text(m, "name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val prefix = text(m, "prefix")?.let(UpdateMirrors::normalizePrefix) ?: return@mapNotNull null
                UpdateMirror(id, name, prefix)
            }.distinctBy { it.id }
            Read.Ok(enabled, mirrors, o.containsKey(DEFAULT_ON_KEY))
        } catch (_: SerializationException) {
            Read.Failed
        } catch (_: IOException) {
            Read.Failed
        }
    }

    private fun write(enabled: Boolean, mirrors: List<UpdateMirror>): Boolean {
        val parent = file.parentFile ?: return false
        if (!parent.isDirectory && !parent.mkdirs()) return false
        return try {
            val json = storageJson.encodeToString(Stored(enabled, mirrors))
            // Write a temp file first, then rename, so being killed halfway leaves no half-written file. Renaming fails when the target already exists; then overwrite it directly.
            AtomicFiles.write(file, json, durable = false, move = AtomicFiles.Move.Rename, fallback = AtomicFiles.Fallback.WriteDirect)
            file.isFile
        } catch (_: IOException) {
            false
        }
    }

    private sealed interface Read {
        data object Missing : Read
        data class Ok(val enabled: Boolean, val mirrors: List<UpdateMirror>, val defaultOnApplied: Boolean) : Read
        data object Failed : Read
    }

    /** An empty name uses the host name; a name that is too long returns null (the caller reports [UpdateMirrorError.InvalidName]). */
    private fun displayName(name: String, prefix: String): String? {
        val trimmed = name.trim()
        if (trimmed.codePointCount(0, trimmed.length) > UpdateMirrors.NAME_MAX) return null
        return trimmed.ifEmpty { UpdateMirrors.host(prefix) }
    }

    /** Storage format: [defaultOnApplied] means "on by default" has already been applied to this file. */
    @Serializable
    private data class Stored(val enabled: Boolean, val mirrors: List<UpdateMirror>, val defaultOnApplied: Boolean = true)

    companion object {
        const val FILE = "update-mirrors.json"
        private const val DEFAULT_ON_KEY = "defaultOnApplied"
        private val storageJson = Json { encodeDefaults = true }

        private fun text(o: JsonObject, key: String) = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

        private inline fun <T> List<T>.anyIndexed(predicate: (Int, T) -> Boolean): Boolean =
            indices.any { predicate(it, this[it]) }
    }
}

/** Rules and presets for mirror addresses, and the full list of URLs one update tries. */
object UpdateMirrors {
    /** More would make one check send out too many requests at once. */
    const val MAX = 8
    const val NAME_MAX = 40

    /**
     * Presets: services tested on 2026-11-15 that can download Mika release assets. Addresses keep only scheme, host and path, with a trailing slash added;
     * the full download URL is `prefix + https://github.com/...` and the first two also work for update checks (one through the API, one through the release page).
     */
    val PRESETS = listOf(
        UpdateMirror("preset-gh-proxy", "GH-Proxy", "https://gh-proxy.com/"),
        UpdateMirror("preset-ghfast", "GhFast", "https://ghfast.top/"),
        UpdateMirror("preset-ghproxy-net", "GhProxy.net", "https://ghproxy.net/"),
    )

    /**
     * Normalizes a mirror address typed by the user to `https://host[:port][/path]/`:
     * only HTTPS is accepted, without user name and password, query string or fragment; returns null when invalid.
     */
    fun normalizePrefix(raw: String): String? {
        val url = raw.trim().toHttpUrlOrNull() ?: return null
        if (!url.isHttps) return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        if (url.query != null || url.fragment != null) return null
        if (url.host.isBlank()) return null
        val base = url.newBuilder().query(null).fragment(null).build().toString()
        return base.trimEnd('/') + "/"
    }

    fun host(prefix: String): String = prefix.toHttpUrlOrNull()?.host.orEmpty()

    /**
     * The full URLs one update tries in order: the user's mirrors (when on, in list order) first, official GitHub always last.
     * With mirrors off or an empty list, only the official URL.
     */
    fun candidates(officialUrl: String, settings: MirrorSettings): List<String> = buildList {
        if (settings.enabled) settings.mirrors.forEach { add(it.prefix + officialUrl) }
        add(officialUrl)
    }.distinct()
}
