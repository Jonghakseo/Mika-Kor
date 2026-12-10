// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import com.wangzan101.mika.shell.IMikaShell

/** Reads and writes one global system setting; a null value means the setting was never set (writing null deletes it). */
interface GlobalSettingPort {
    fun read(key: String): String?
    fun write(key: String, value: String?): Boolean
}

/**
 * With WRITE_SECURE_SETTINGS (granted by the built-in helper), read and write directly in this process without relying on the helper being alive; without it, run the `settings` command through the helper.
 * Without the helper either, it can't read or write and returns null / false.
 */
class GlobalSettings(private val context: Context, private val shell: () -> IMikaShell?) : GlobalSettingPort {
    private val direct get() = context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    override fun read(key: String): String? =
        runCatching { Settings.Global.getString(context.contentResolver, key) }.getOrNull()

    override fun write(key: String, value: String?): Boolean {
        if (direct) {
            val ok = runCatching { Settings.Global.putString(context.contentResolver, key, value) }.getOrDefault(false)
            if (ok) return true
        }
        val s = shell() ?: return false
        require(key.all { it.isLetterOrDigit() || it == '_' }) { "bad key: $key" }
        val cmd = if (value == null) "settings delete global $key" else {
            require(value.all { it.isDigit() || it == '.' }) { "bad value: $value" }
            "settings put global $key $value"
        }
        return runCatching { s.runCommand(cmd).getInt("exitCode", -1) == 0 }.getOrDefault(false)
    }
}

/**
 * During a task, set system animations (window, transition, animator duration) to 0 so page switches don't wait for animations to finish; restore the user's original values after all tasks end.
 * Before changing them, write the original values to [store] (persisted synchronously): even if the process is killed or the helper disconnects, they can be restored at the next recovery.
 * If a record already exists (another task turned them off, or the last restore didn't happen), the original values are not overwritten. If the user already had them all off, nothing is recorded or touched.
 */
class AnimationHold(private val port: GlobalSettingPort, private val store: MarkerStore) {
    @Synchronized
    fun hold(): Boolean {
        if (store.load() == null) {
            val original = KEYS.associateWith { port.read(it) }
            if (original.values.all { it.isOff() }) return true
            store.save(original)
        }
        return KEYS.map { port.write(it, OFF) }.all { it }
    }

    /** Restore from the record; whatever can't be restored stays in the record to retry next time. No record counts as already restored. */
    @Synchronized
    fun restore(): Boolean {
        val saved = store.load() ?: return true
        // Leave alone what the user changed themselves during the task (no longer 0)
        val left = saved.filterNot { (key, value) -> !port.read(key).isOff() || port.write(key, value) }
        if (left.isEmpty()) store.clear() else store.save(left)
        return left.isEmpty()
    }

    val holding: Boolean get() = store.load() != null

    companion object {
        val KEYS = listOf(
            Settings.Global.WINDOW_ANIMATION_SCALE,
            Settings.Global.TRANSITION_ANIMATION_SCALE,
            Settings.Global.ANIMATOR_DURATION_SCALE,
        )
        const val OFF = "0"

        private fun String?.isOff() = this?.toFloatOrNull() == 0f
    }
}
