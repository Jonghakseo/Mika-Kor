// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice.ondevice

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * All loaded on-device recognition models live here: each pack (id + version) is loaded only once, then stays resident;
 * released after [idleMs] idle or when system memory is low ([release]), and loaded again on next use.
 *
 * Loading runs in [scope], not tied to the caller: [prewarm] starts loading on press-to-talk, and if the caller cancels or times out, loading still finishes and is kept for use.
 * On release, a recognition in progress does not have its native object torn down; it is closed after that recognition ends. That one gets its text as usual, and only later use of the handle reports [OnDeviceSttException].
 * Recognition itself also runs in [scope] (see [Held.transcribe]): native decoding can't be cancelled, and the caller's timeout must be able to return immediately.
 */
class OnDeviceEngines(
    private val backends: OnDeviceBackends,
    private val scope: CoroutineScope,
    private val idleMs: Long = IDLE_MS,
    private val options: EngineOptions = EngineOptions.default(),
    private val loadDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /** Loading of one pack: once [ready] completes, it is a usable model. */
    private inner class Slot(val version: Int) {
        val ready = CompletableDeferred<Held>()
        @Volatile var held: Held? = null
        /** Someone waiting for this load hit the timeout; later callers don't wait in vain but report a timeout right away, until it really finishes loading. */
        @Volatile var timedOut = false
    }

    private val lock = Any()
    private val slots = HashMap<String, Slot>()

    /** Loads ahead in the background (called on press-to-talk) without waiting for the result; errors are left for [engine] to report. */
    fun prewarm(pack: InstalledVoicePack) {
        if (usable(pack)) slot(pack)
    }

    /** The loaded model of this pack; loads it if not loaded yet, waiting at most [OnDeviceTimeout.LOAD_TIMEOUT_MS]. */
    suspend fun engine(pack: InstalledVoicePack): OnDeviceSttEngine {
        if (!usable(pack)) throw OnDeviceSttException(OnDeviceSttException.Kind.Unsupported, "no backend for ${pack.entry.backend}/${pack.entry.family} on this device")
        val slot = slot(pack)
        val timeout = { OnDeviceSttException(OnDeviceSttException.Kind.Timeout, "loading ${pack.entry.id} took over ${OnDeviceTimeout.LOAD_TIMEOUT_MS} ms") }
        // A stuck load is still not done: don't wait a full limit every time; if it finishes later it is used as usual
        if (slot.timedOut && !slot.ready.isCompleted) throw timeout()
        val held = withTimeoutOrNull(OnDeviceTimeout.LOAD_TIMEOUT_MS) { slot.ready.await() }
            ?: run {
                slot.timedOut = true
                throw timeout()
            }
        held.touch()
        return held
    }

    /** Releases all models (called when system memory is low). */
    fun release() {
        val all = synchronized(lock) { slots.values.toList().also { slots.clear() } }
        all.forEach { retire(it, OnDeviceSttException.Kind.OutOfMemory) }
    }

    /** Releases one pack (called on deletion or version change). */
    fun release(packId: String) {
        synchronized(lock) { slots.remove(packId) }?.let { retire(it, OnDeviceSttException.Kind.Missing) }
    }

    private fun usable(pack: InstalledVoicePack): Boolean =
        backends.find(pack.entry.backend)?.let { it.supports(pack.entry.family) && it.abiSupported() } == true

    /** The load of the current version (in progress or done); starts one if none. An old version is released first so it doesn't occupy memory alongside the new one. */
    private fun slot(pack: InstalledVoicePack): Slot {
        var stale: Slot? = null
        var created = false
        val slot = synchronized(lock) {
            slots[pack.entry.id]?.takeIf { it.version == pack.entry.version }
                ?: Slot(pack.entry.version).also { stale = slots.put(pack.entry.id, it); created = true }
        }
        stale?.let { retire(it, OnDeviceSttException.Kind.Missing) }
        if (created) start(pack, slot)
        return slot
    }

    private fun start(pack: InstalledVoicePack, slot: Slot) {
        val backend = backends.find(pack.entry.backend)!!
        scope.launch(loadDispatcher) {
            val outcome = try {
                Result.success(backend.load(pack, options))
            } catch (e: CancellationException) {
                Result.failure(e)
            } catch (e: OnDeviceSttException) {
                Result.failure(e)
            } catch (e: OutOfMemoryError) {
                Result.failure(OnDeviceSttException(OnDeviceSttException.Kind.OutOfMemory, "out of memory loading ${pack.entry.id}", e))
            } catch (e: UnsatisfiedLinkError) {
                Result.failure(OnDeviceSttException(OnDeviceSttException.Kind.Unsupported, "native library unavailable", e))
            } catch (e: Throwable) {
                Result.failure(OnDeviceSttException(OnDeviceSttException.Kind.Corrupt, "failed to load ${pack.entry.id}: ${e.message}", e))
            }
            outcome.fold(
                onSuccess = { engine ->
                    val held = Held(pack.entry.id, slot, engine)
                    slot.held = held
                    // Released during loading: close it right away, don't keep it
                    if (slot.ready.complete(held)) held.touch() else engine.close()
                },
                onFailure = { error ->
                    // A failed load is not kept: try again on next use
                    synchronized(lock) { if (slots[pack.entry.id] === slot) slots.remove(pack.entry.id) }
                    slot.ready.completeExceptionally(error)
                },
            )
        }
    }

    /** One still loading is closed once loading finishes; one already loaded is closed after the recognitions in progress end. */
    private fun retire(slot: Slot, kind: OnDeviceSttException.Kind) {
        if (slot.ready.completeExceptionally(OnDeviceSttException(kind, "voice pack released"))) return
        slot.held?.retire(kind)
    }

    /** Idle time is up: release if not recognizing; a recognition in progress restarts the idle timer when it ends. */
    private fun idle(held: Held) {
        synchronized(lock) {
            if (slots[held.packId] === held.slot && held.retireIfIdle()) slots.remove(held.packId)
        }
    }

    /** Handle given to callers: tracks recognitions in progress, and on release waits for them to end before closing the native model. */
    private inner class Held(val packId: String, val slot: Slot, private val inner: OnDeviceSttEngine) : OnDeviceSttEngine {
        private var inFlight = 0
        /** Number of decodes the caller no longer waits for but native decoding has not finished. */
        private var abandoned = 0
        private var retired: OnDeviceSttException.Kind? = null
        private var idleJob: Job? = null

        /**
         * Native decoding holds its thread throughout (a JNI call, can't be cancelled), so it runs separately in [scope] and the caller only waits on it:
         * when the caller times out or cancels it returns immediately and decoding finishes in the background. [inFlight] counts until decoding really ends,
         * and release or idle both wait for it to end before closing the native model. While an abandoned decode has not finished, new recognitions report a timeout right away (switch to the next),
         * instead of queueing on the same lock or tying up more and more threads.
         */
        override suspend fun transcribe(pcm: ShortArray, language: String?): String {
            synchronized(this) {
                retired?.let { throw released(it) }
                if (abandoned > 0) {
                    throw OnDeviceSttException(OnDeviceSttException.Kind.Timeout, "an earlier recognition with $packId is still running")
                }
                inFlight++
                idleJob?.cancel()
            }
            val call = Call()
            val work = scope.async { decode(pcm, language) }
            work.invokeOnCompletion { finished(call) }
            val text = try {
                work.await()
            } catch (e: CancellationException) {
                synchronized(this) {
                    if (!work.isCompleted) {
                        call.gaveUp = true
                        abandoned++
                    }
                }
                throw e
            }.getOrThrow()
            // Text is handed over as usual even if released during decoding (deletion, version change, low memory): the native object is closed only after this decode ends,
            // the backend serializes decoding and closing, so the text is valid; only later recognitions report it released
            return text
        }

        /** One recognition: whether the caller abandoned it; only read and written inside synchronized(Held). */
        private inner class Call {
            var gaveUp = false
        }

        /** The actual decode; all errors go into the result instead of being thrown out of [scope]. */
        private suspend fun decode(pcm: ShortArray, language: String?): Result<String> = try {
            Result.success(inner.transcribe(pcm, language))
        } catch (e: CancellationException) {
            Result.failure(e)
        } catch (e: OnDeviceSttException) {
            Result.failure(e)
        } catch (e: OutOfMemoryError) {
            Result.failure(OnDeviceSttException(OnDeviceSttException.Kind.OutOfMemory, "out of memory transcribing with $packId", e))
        } catch (e: Throwable) {
            // The model loaded fine, so an unexpected decode error is not file corruption: report Failed, the UI only says "try again" and doesn't ask the user to download again
            Result.failure(OnDeviceSttException(OnDeviceSttException.Kind.Failed, "on-device model $packId failed to transcribe: ${e.message}", e))
        }

        /** One decode really ends (whether or not the caller is still waiting): if released and nothing else is running, close the native model; otherwise restart the idle timer. */
        private fun finished(call: Call) {
            val closeNow = synchronized(this) {
                inFlight--
                if (call.gaveUp) abandoned--
                if (retired == null) {
                    scheduleIdle()
                    false
                } else {
                    inFlight == 0
                }
            }
            if (closeNow) runCatching { inner.close() }
        }

        fun touch() = synchronized(this) { if (retired == null && inFlight == 0) scheduleIdle() }

        /** Releases and closes when no recognition is in progress, returning whether it released; check and release are one step, so it can't collide with a recognition that just started. */
        fun retireIfIdle(): Boolean {
            synchronized(this) {
                if (retired != null || inFlight > 0) return false
                retired = OnDeviceSttException.Kind.OutOfMemory
                idleJob?.cancel()
            }
            // Called in scope when idle time is up; an error in native close must not propagate
            runCatching { inner.close() }
            return true
        }

        fun retire(kind: OnDeviceSttException.Kind) {
            val closeNow = synchronized(this) {
                if (retired != null) return
                retired = kind
                idleJob?.cancel()
                inFlight == 0
            }
            // May be called on the main thread (onTrimMemory); an error in native close must not propagate
            if (closeNow) runCatching { inner.close() }
        }

        /**
         * Does nothing: this is a shared model, and a caller's `engine(pack).use {}` must not throw it away.
         * Release only happens through [OnDeviceEngines.release], `release(packId)` and the idle timer.
         */
        override fun close() = Unit

        private fun scheduleIdle() {
            idleJob?.cancel()
            idleJob = scope.launch {
                delay(idleMs)
                idle(this@Held)
            }
        }

        private fun released(kind: OnDeviceSttException.Kind) = OnDeviceSttException(kind, "on-device model $packId was released")
    }

    companion object {
        const val IDLE_MS = 5 * 60_000L

        /** The one shared instance in the app; `MikaApp.onTrimMemory` calls [release] when memory is low. */
        val shared: OnDeviceEngines by lazy {
            OnDeviceEngines(OnDeviceBackends(), CoroutineScope(SupervisorJob() + Dispatchers.Default))
        }
    }
}
