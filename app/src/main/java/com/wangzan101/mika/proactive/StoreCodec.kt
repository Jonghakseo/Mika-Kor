// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.proactive

import com.wangzan101.mika.settings.KeyCipher
import java.io.IOException
import javax.crypto.AEADBadTagException
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * This stored file was written by a newer version: the current code doesn't understand its format. The reading layer leaves it as is: it is not read in, changed, or moved aside; switching back to the newer version can still read it.
 * (What the user asks to delete is still deleted: "Clear all" and the like delete an unreadable stored file whole, regardless of why it can't be read.)
 */
class NewerStoreVersion(val found: Int, val known: Int) : IOException("store written by a newer version: $found > $known")

/**
 * The reading logic shared by Proactive's four encrypted stores (topics, contacts, notification text, digests at each level): tells "the file really is broken" apart from "it can't be read right now".
 *
 * Only what comes with evidence counts as broken: authentication failed (the ciphertext was altered, or the key changed and it can never be decrypted), or too short to be a ciphertext.
 * Every other error counts as can't be read right now, and is thrown as usual with the file untouched:
 * - keystore busy, IO error while getting the key, not unlocked...: none of these show the ciphertext is broken;
 * - decrypted but not understood doesn't count as broken either: authentication passed, so it is the copy Mika itself wrote, and not understanding it most likely means another version wrote it
 *   (an enum value added by a newer version, a changed format); switching back to a version that can read it still reads it, while deleting it loses it for good.
 * The other way round (only a few exceptions count as "can't read", and everything else is deleted or moved aside as a broken file), one IO error while getting the key could delete two years of monthly digests.
 *
 * Version: each stored file has `version` at the top level ([write] always writes it, not relying on the data class default: defaults are omitted on serialization).
 * On read, check it first, then read into the data class: if newer than what is known, throw [NewerStoreVersion]. Without checking first, a newer version's file would most likely still read in
 * (unknown fields ignored), the next save would rewrite it in the old format, and what the newer version added would be lost. A missing version counts as 1.
 */
internal object StoreCodec {
    val json = Json { ignoreUnknownKeys = true }

    private const val VERSION = "version"

    /** The plaintext to store: the contents of [data], with [version] at the top level. */
    fun <T> write(serializer: SerializationStrategy<T>, data: T, version: Int): ByteArray {
        val body = json.encodeToJsonElement(serializer, data) as JsonObject
        return JsonObject(mapOf(VERSION to JsonPrimitive(version)) + (body - VERSION)).toString().toByteArray(Charsets.UTF_8)
    }

    /**
     * Reads it; null if the file really is broken (the caller deletes it or moves it aside). Can't-read-right-now throws as usual;
     * a version newer than [known] throws [NewerStoreVersion].
     */
    fun <T> read(bytes: ByteArray, cipher: KeyCipher, serializer: DeserializationStrategy<T>, known: Int): T? {
        val plain = try {
            cipher.decrypt(bytes)
        } catch (e: AEADBadTagException) {
            return null
        } catch (e: IllegalArgumentException) {
            // Too short to hold the IV and the authentication tag
            return null
        }
        // Not understood: throw as usual (SerializationException), file untouched
        val root = json.parseToJsonElement(plain.toString(Charsets.UTF_8)) as? JsonObject ?: throw SerializationException("store is not an object")
        val version = when (val v = root[VERSION]) {
            null -> 1
            else -> (v as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: throw SerializationException("store version is not a number")
        }
        if (version > known) throw NewerStoreVersion(version, known)
        return json.decodeFromJsonElement(serializer, root)
    }
}
