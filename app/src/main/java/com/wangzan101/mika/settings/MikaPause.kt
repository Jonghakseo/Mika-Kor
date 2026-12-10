// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import android.content.Context
import com.wangzan101.mika.core.run.PauseFlag
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persistent flag for "Pause Mika", one per process. This is the single source of truth: the task service, schedules, channels, tasks from a computer, workflows,
 * the built-in helper's watchdog and handoff, auto repair and pairing notifications all only read it ([paused]) and don't store their own copy; the built-in helper's Paused state is just a projection of it.
 * It is changed only through [set]: written to disk synchronously first, and the in-memory value updated only once the write succeeds, so whenever the process is killed, after restart it reads the last successful write.
 * [set] waits on the disk, so don't call it on the main thread (the pause page switches to the IO thread via [com.wangzan101.mika.task.MikaPauseControl]).
 */
class MikaPause internal constructor(initial: Boolean, private val persist: (Boolean) -> Boolean) : PauseFlag {
    private val _state = MutableStateFlow(initial)
    /** For places that need to follow it (the UI, auto repair's "can it act right now"). */
    val state: StateFlow<Boolean> = _state.asStateFlow()

    override fun paused(): Boolean = _state.value

    /** Returns false if the disk write fails; the in-memory value stays unchanged. */
    @Synchronized
    fun set(paused: Boolean): Boolean {
        if (_state.value == paused) return true
        if (!persist(paused)) return false
        _state.value = paused
        return true
    }

    companion object {
        private const val PREFS = "mika_pause"
        private const val KEY_PAUSED = "paused"

        @Volatile private var instance: MikaPause? = null

        fun get(context: Context): MikaPause = instance ?: synchronized(this) {
            instance ?: run {
                val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                MikaPause(prefs.getBoolean(KEY_PAUSED, false)) { prefs.edit().putBoolean(KEY_PAUSED, it).commit() }
            }.also { instance = it }
        }
    }
}
