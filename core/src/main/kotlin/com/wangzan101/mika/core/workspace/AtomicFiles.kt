// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.workspace

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * "Write a temp file first, then swap it onto the target" for small files, and "keep the bad file as evidence" when it can't be read.
 *
 * The call sites originally had different write-to-disk policies; this only puts the code in one place, **the policy is passed in by each call site unchanged**:
 * - [durable]: fsync before the rename (so a power loss doesn't leave a renamed but empty file). Not passed means not synced to disk.
 * - [Move]: how the temp file is swapped onto the target. `renameTo` only returns false on failure, `Files.move` throws on failure.
 * - [Fallback]: what to do when the swap fails (report to the caller / overwrite the target directly / delete the target and rename once more).
 *
 * Doesn't create parent directories: call sites that need them create them (those that didn't before still fail when the parent directory is missing).
 */
object AtomicFiles {
    enum class Move {
        /** `File.renameTo`; returns false on failure. */
        Rename,
        /** `Files.move(ATOMIC_MOVE, REPLACE_EXISTING)`; throws on failure. */
        Atomic,
        /** First `Files.move(ATOMIC_MOVE, REPLACE_EXISTING)`; if it throws, try `renameTo` once more. */
        AtomicThenRename,
    }

    enum class Fallback {
        /** No remedy: returns false, and the temp file is left for the caller to handle. */
        None,
        /** Overwrite the target directly (falling back to a non-atomic write), then delete the temp file. */
        WriteDirect,
        /** Delete the target and rename once more; the result of that attempt is the return value. */
        DeleteAndRetry,
    }

    /** Default temp file: `<name>.tmp` next to the target. */
    fun tempFor(target: File): File = File(target.parentFile, target.name + ".tmp")

    /**
     * Writes [bytes] to [temp], then swaps it onto [target] according to [move]; when the swap fails, handles it according to [fallback].
     * Returns whether the content is now on [target]. Errors writing the temp file, and a failed swap with [Move.Atomic], are thrown as usual.
     */
    fun write(
        target: File,
        bytes: ByteArray,
        durable: Boolean,
        move: Move = Move.Atomic,
        fallback: Fallback = Fallback.None,
        temp: File = tempFor(target),
    ): Boolean {
        if (durable) FileOutputStream(temp).use { out -> out.write(bytes); out.fd.sync() }
        else temp.writeBytes(bytes)
        if (replace(temp, target, move)) return true
        return when (fallback) {
            Fallback.None -> false
            Fallback.WriteDirect -> { target.writeBytes(bytes); temp.delete(); true }
            Fallback.DeleteAndRetry -> { target.delete(); temp.renameTo(target) }
        }
    }

    /** Text is written as UTF-8; otherwise the same as [write]. */
    fun write(
        target: File,
        text: String,
        durable: Boolean,
        move: Move = Move.Atomic,
        fallback: Fallback = Fallback.None,
        temp: File = tempFor(target),
    ): Boolean = write(target, text.toByteArray(Charsets.UTF_8), durable, move, fallback, temp)

    private fun replace(temp: File, target: File, move: Move): Boolean = when (move) {
        Move.Rename -> temp.renameTo(target)
        Move.Atomic -> {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            true
        }
        Move.AtomicThenRename -> try {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            true
        } catch (_: Exception) {
            temp.renameTo(target)
        }
    }

    /** How a bad file is kept as evidence. Names are always `<original name>.<tag>-<time>`; with [dedupe], when the name already exists `-1`, `-2`... are added. */
    enum class Quarantine(internal val tag: String) {
        /** Copies it to `.corrupt-<ms>`, leaving the original file in place (it is then rewritten as usual). Throws if the copy fails. */
        CopyCorrupt("corrupt"),
        /** Renames it to `.corrupt-<ms>`. Returns null if the rename fails. */
        RenameCorrupt("corrupt"),
        /** Renames it to `.bad-<ms>`. Returns null if the rename fails. */
        RenameBad("bad"),
        /** Moves it to `.broken-<yyyyMMddHHmmss>` (local time zone) with `Files.move(ATOMIC_MOVE)`. Throws if it can't be moved. */
        MoveBroken("broken"),
    }

    /**
     * Keeps [file] as evidence according to [style] and returns the copy kept; returns null when the rename fails for [Quarantine.RenameCorrupt] or [Quarantine.RenameBad].
     * When [dedupe] is false, name clashes are not checked (if the name already exists, `renameTo` handles it per system behavior); used by call sites that never checked.
     */
    fun quarantine(file: File, style: Quarantine, now: Long = System.currentTimeMillis(), dedupe: Boolean = true): File? {
        val stamp = if (style == Quarantine.MoveBroken) SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(now) else now.toString()
        val base = "${file.name}.${style.tag}-$stamp"
        var backup = File(file.parentFile, base)
        var n = 1
        if (dedupe) while (backup.exists()) backup = File(file.parentFile, "$base-${n++}")
        return when (style) {
            Quarantine.CopyCorrupt -> { file.copyTo(backup); backup }
            Quarantine.RenameCorrupt, Quarantine.RenameBad -> backup.takeIf { file.renameTo(it) }
            Quarantine.MoveBroken -> { Files.move(file.toPath(), backup.toPath(), StandardCopyOption.ATOMIC_MOVE); backup }
        }
    }
}
