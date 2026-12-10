// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import android.graphics.Bitmap
import com.wangzan101.mika.cap.phone.display.PipInput
import com.wangzan101.mika.chat.SharedFile
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.agent.GeneratedAudio
import com.wangzan101.mika.core.agent.GeneratedPhoto
import com.wangzan101.mika.core.cap.image.SavedImage
import com.wangzan101.mika.core.agent.GeneratedVideo
import com.wangzan101.mika.core.miniapp.MiniAppMark
import com.wangzan101.mika.core.model.SavedAudio
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.takeover.Takeover
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The UI-visible state of one task: 14 [Mirrored] state flows + the publish lock + the ended flag.
 * The state machine of the original TaskRun moved here as a whole; [shownRef] replaces the original `service.taskState.shownRun === this@TaskRun` check.
 * Fields are exposed with [internal] so TaskRun in the same module and its split-off sub-objects can read and write them directly (a pure move, with no new encapsulation).
 */
internal class TaskRunState(
    private val service: TaskService,
    private val conversationId: String,
    private val env: TaskEnvironment,
    private val shownRef: () -> Boolean,
) {
    internal inner class Mirrored<T>(initial: T, private val shown: MutableStateFlow<T>) {
        private val own = MutableStateFlow(initial)
        val flow: StateFlow<T> = own.asStateFlow()
        var value: T
            get() = own.value
            set(v) {
                synchronized(service.taskState.shownLock) {
                    own.value = v
                    if (shownRef()) shown.value = v
                }
            }
        fun copyOut() { shown.value = own.value }
    }

    internal val _runId = Mirrored<String?>(null, service.taskState._runId)
    internal val _sharedFiles = Mirrored<List<SharedFile>>(emptyList(), service.taskState._sharedFiles)
    internal val _audios = Mirrored<List<GeneratedAudio>>(emptyList(), service.taskState._audios)
    internal val _photos = Mirrored<List<GeneratedPhoto>>(emptyList(), service.taskState._photos)
    internal val _videos = Mirrored<List<GeneratedVideo>>(emptyList(), service.taskState._videos)
    internal val _miniapps = Mirrored<List<MiniAppMark>>(emptyList(), service.taskState._miniapps)
    internal val _state = Mirrored<TaskState>(TaskState.Running(0, TaskService.PREPARING), service.taskState._state)
    /** The same state tagged with the conversation ID, written together with [_state]: the UI uses it to only take the state of the conversation on screen. */
    internal val _tagged = Mirrored<Pair<String, TaskState>?>(conversationId to _state.value, service.taskState._shownTask)
    internal val _takeoverStage = Mirrored(Takeover.Stage.None, service.taskState._takeoverStage)
    internal val _frames = Mirrored<Bitmap?>(null, service.taskState._frames)
    /** The Personal Assistant's thumbnail only takes phone frames that this task is allowed to show. */
    internal val _phoneFrames = MutableStateFlow<Bitmap?>(null)
    internal val _activities = Mirrored<List<RunEvent.Activity>>(emptyList(), service.taskState._activities)
    /** Activities are append-only; what gets published is a read-only view of the first n, so existing ones aren't copied for each new one. */
    internal val activityLog = ArrayList<RunEvent.Activity>()
    internal val _steers = Mirrored<List<SteerNote>>(emptyList(), service.taskState._steers)
    internal val _displayId = Mirrored(-1, env.agentDisplayId)
    /** Handle for direct input on the small view: only present once the display is created, cleared on release. */
    internal val _pipInput = Mirrored<PipInput?>(null, service.taskState._pipInput)
    /** The user has turned the sound of the small view's target app back on (the button switches to "Turn sound off"); follows the real audio record, back to false when the phone side clears it. */
    internal val _pipSoundOn = Mirrored(false, service.taskState._pipSoundOn)
    /** An app has been opened on the virtual display: only then does picture-in-picture appear (with just an empty display created and no app opened, there is no frame). */
    internal val _appShown = Mirrored(false, env.agentAppShown)
    /** Using the built-in browser: picture-in-picture shows the web page frame instead. */
    internal val _webOpen = Mirrored(false, env.webScreenOpen)

    val state: StateFlow<TaskState> = _state.flow
    val runId: StateFlow<String?> = _runId.flow
    /** Files this task exported; saved into the conversation with this turn when it ends. */
    val sharedFiles: StateFlow<List<SharedFile>> = _sharedFiles.flow
    /** Audio this task generated and kept in the workspace; saved into the conversation with this turn when it ends. */
    val audios: StateFlow<List<GeneratedAudio>> = _audios.flow
    /** Images this task generated and kept in the workspace; saved into the conversation with this turn when it ends. */
    val photos: StateFlow<List<GeneratedPhoto>> = _photos.flow
    /** Videos this task generated and kept in the workspace; saved into the conversation with this turn when it ends. */
    val videos: StateFlow<List<GeneratedVideo>> = _videos.flow
    /** Mini apps this task saved and the batches it wrote into mini apps; saved into the conversation with this turn when it ends. */
    val miniapps: StateFlow<List<MiniAppMark>> = _miniapps.flow
    val takeoverStage: StateFlow<Takeover.Stage> = _takeoverStage.flow
    val frames: StateFlow<Bitmap?> = _frames.flow
    val phoneFrames: StateFlow<Bitmap?> = _phoneFrames.asStateFlow()
    /** This task's activities so far (things it actually did); the floating capsule's card takes them per task, not only from the shown one. */
    val activities: StateFlow<List<RunEvent.Activity>> = _activities.flow
    /** This task's virtual display ID; the display is only created when a system command, an event tool or the first app open needs it, and the ID is -1 before that and after release. */
    val displayId: StateFlow<Int> = _displayId.flow
    val pipInput: StateFlow<PipInput?> = _pipInput.flow
    val pipSoundOn: StateFlow<Boolean> = _pipSoundOn.flow
    val webOpen: StateFlow<Boolean> = _webOpen.flow
    /** Steer messages added while this task runs and where they went; the floating capsule's conversation card takes them per task. */
    val steers: StateFlow<List<SteerNote>> = _steers.flow

    /** The copy with the conversation ID is written first: when the state without the ID is received, the ID read is already this task's. */
    private val mirrored = listOf(_runId, _sharedFiles, _audios, _photos, _videos, _miniapps, _tagged, _state, _takeoverStage, _frames, _displayId, _pipInput, _pipSoundOn, _appShown, _webOpen, _activities, _steers)

    /** Publishing and finishing are mutually exclusive; after [ended] no state is written, so a late publish can't overwrite the final state or take the lock again. */
    internal val publishLock = Any()
    internal var ended = false

    internal fun setState(s: TaskState) = synchronized(service.taskState.shownLock) {
        _tagged.value = conversationId to s
        _state.value = s
    }

    /** When becoming the shown task, copy its own items to the service's public flows. */
    internal fun copyOut() = synchronized(service.taskState.shownLock) {
        mirrored.forEach { it.copyOut() }
    }

    /** The state to show right now; null after the finish, so the notification is no longer redrawn. */
    internal fun shownState(): TaskState? = synchronized(publishLock) { if (ended) null else _state.value }

    internal fun logView(n: Int): List<RunEvent.Activity> = object : AbstractList<RunEvent.Activity>() {
        override val size = n
        override fun get(index: Int): RunEvent.Activity = synchronized(activityLog) { activityLog[index] }
    }

    /** The sandbox exported a file (share_file or `mika share`). */
    fun addShared(f: SharedFile) = synchronized(service.taskState.shownLock) { _sharedFiles.value = _sharedFiles.value + f }

    /** The audio capability generated an audio clip (called back by the port when it is written to the workspace). */
    fun addAudio(a: GeneratedAudio) = synchronized(service.taskState.shownLock) {
        _audios.value = _audios.value + a
    }

    /** The video capability generated a video (called back by the port when it is written to the workspace). */
    fun addVideo(v: GeneratedVideo) = synchronized(service.taskState.shownLock) {
        _videos.value = _videos.value + v
    }

    /** A mini app was saved, or a batch was written into it (called back by the mini app port after the call succeeds, see MiniApps.taskPort). */
    fun addMiniApp(m: MiniAppMark) = synchronized(service.taskState.shownLock) {
        _miniapps.value = _miniapps.value + m
    }

    /** The audio capability saved an audio clip to the music library: treated as a file exported in this turn, and a card appears in the chat. */
    fun addSavedAudio(s: SavedAudio) {
        addShared(SharedFile(s.savedAs.substringAfterLast('/'), s.bytes, s.savedAs, s.uri))
    }

    /** The image capability generated an image (called back by the port when it is written to the workspace). */
    fun addPhoto(p: GeneratedPhoto) = synchronized(service.taskState.shownLock) {
        _photos.value = _photos.value + p
    }

    /** The image capability saved an image to the photo album: treated as a file exported in this turn, and a "Saved to album" card appears in the chat. */
    fun addSaved(s: SavedImage) {
        addShared(SharedFile(s.savedAs.substringAfterLast('/'), s.bytes, s.savedAs, s.uri))
    }

    fun clearTakeoverStage() { _takeoverStage.value = Takeover.Stage.None }

    fun draftText(): String? = (_state.value as? TaskState.Running)?.preview?.takeIf(String::isNotBlank)

    fun hasStopMaterial(draft: String?): Boolean = synchronized(activityLog) { activityLog.isNotEmpty() } || !draft.isNullOrBlank()
}
