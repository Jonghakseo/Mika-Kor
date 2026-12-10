// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.sandbox

import android.content.Context
import android.content.Intent
import android.util.Log
import com.wangzan101.mika.core.cap.sandbox.SandboxStatus
import com.wangzan101.mika.sandbox.SandboxService
import com.wangzan101.mika.settings.FeatureFlags
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Prepares the runtime environment in the background: at app start, after a Mika upgrade, after a reset, when a task needs it and it isn't ready yet; also reinstalls packages left unfinished by an upgrade.
 * Invisible to the user, apart from a low-priority neutral notification during preparation ([SandboxForeground]).
 */
object RuntimePreparer {
    private const val TAG = "RuntimePreparer"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var job: Job? = null
    /** Preparation has failed in this process: no automatic retry at app start; only retried when a task needs it ([ensure] with retryFailed). */
    @Volatile private var failed = false

    /** The ongoing preparation; null when there is none. */
    val current: Job? get() = job?.takeIf { it.isActive }

    /** Starts preparation if needed and returns it (returns the existing one if already preparing); returns null when not needed. */
    @Synchronized
    fun ensure(context: Context, retryFailed: Boolean = false): Job? {
        if (FeatureFlags.get(context).quitRequested()) return null
        current?.let { return it }
        val app = context.applicationContext
        val state = SandboxState.get(app)
        if (!needsWork(
                state.status.value, state.installedVersion, BundledRuntime.VERSION,
                skipBroken = failed && !retryFailed, pendingPackages = state.pendingPackageRestore.isFile,
            )
        ) return null
        val j = scope.launch {
            try {
                RootfsInstaller.create(app).install { _, _ -> }
                failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = true
                Log.w(TAG, "runtime preparation failed", e)
            }
        }
        job = j
        // The foreground service keeps the process from being reclaimed during preparation and shows a neutral notification; in the background the system won't allow starting a foreground service, so it just prepares in-process
        try {
            SandboxForeground.start(app)
        } catch (e: Exception) {
            Log.i(TAG, "preparing without the foreground notification: $e")
        }
        return j
    }

    /** Full quit: cancels extraction and removes the preparation notification; the progress file is still kept by the installer under its atomic write rules, so preparation can resume next time it opens. */
    @Synchronized
    fun stop(context: Context) {
        job?.cancel()
        job = null
        context.applicationContext.stopService(Intent(context.applicationContext, SandboxService::class.java))
    }

    /** Whether preparation is needed: not installed, outdated version, an earlier error, or packages to reinstall once networked. */
    internal fun needsWork(
        status: SandboxStatus, installed: String?, bundled: String, skipBroken: Boolean, pendingPackages: Boolean = false,
    ): Boolean = when (status) {
        is SandboxStatus.Unsupported, is SandboxStatus.Installing -> false
        is SandboxStatus.Ready -> installed != bundled || (status.network && pendingPackages)
        SandboxStatus.NotInstalled -> true
        is SandboxStatus.Broken -> !skipBroken
    }
}
