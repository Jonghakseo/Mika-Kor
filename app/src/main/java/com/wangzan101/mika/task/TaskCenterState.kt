// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import android.graphics.Bitmap
import com.wangzan101.mika.chat.SharedFile
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.remote.RemoteSteer
import com.wangzan101.mika.takeover.Takeover
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn

/**
 * What the user adds in the same conversation while a task is running: [Pending] just sent, not yet delivered to the task; [Received] accepted by the task's inbox (handled on the next step);
 * [Joined] handed to the current task's model; [Next] the task has finished and it becomes the next one; [Cancelled] a remote steer that went unused when stopped or when the current task finished; [Withdrawn] withdrawn by the user.
 */
enum class SteerState { Pending, Received, Joined, Next, Cancelled, Withdrawn }

/** Steer messages not yet handed to the model (they become the next one if the task finishes now, voided when stopped). */
val SteerState.unconsumed: Boolean get() = this == SteerState.Pending || this == SteerState.Received

/**
 * [interrupted] is the text the user already saw in the part of the reply this steer message withdrew; [finished] is the reply already completed and shown before this steer message was handed to the model.
 * Both are shown above the steer message; null when absent.
 */
data class SteerNote(
    val id: String, val text: String, val state: SteerState, val interrupted: String? = null, val finished: String? = null,
    val remote: Boolean = false,
)

/** The computer only sees where its own added messages went, without the messages steered on the phone or their text; remote steers can't be withdrawn (`RunInbox.withdrawSteer`), [SteerState.Withdrawn] exists only for exhaustiveness and is reported as unused. */
internal fun remoteSteers(notes: List<SteerNote>, finished: Boolean = false): List<RemoteSteer> = notes.filter { it.remote }.map {
    RemoteSteer(it.id, when (it.state) {
        SteerState.Pending, SteerState.Received -> if (finished) "not_applied" else "received"
        SteerState.Joined -> "joined"
        SteerState.Next, SteerState.Cancelled, SteerState.Withdrawn -> "not_applied"
    })
}

/**
 * The order in run events when steer messages are handed to the model: `reply_interrupted` ([interrupted]) or `reply_finished_before_steer` ([finished]) comes first,
 * followed by one `steer_received` per message of this batch; that text is attached only to the first of them ([joined]).
 */
class SteerJoin {
    @Volatile private var cut: String? = null
    @Volatile private var done: String? = null

    fun interrupted(text: String) { cut = text }

    fun finished(text: String) { done = text }

    /** Message [id] has been handed to the model: mark it [SteerState.Joined], and attach the text just recorded if there is any (cleared once used). */
    fun joined(notes: List<SteerNote>, id: String): List<SteerNote> {
        val c = cut.also { cut = null }
        val d = done.also { done = null }
        return notes.map {
            if (it.id == id) it.copy(state = SteerState.Joined, interrupted = c ?: it.interrupted, finished = d ?: it.finished) else it
        }
    }
}

/** Display state of the in-process TaskCenter, held by the app container; the Service is only the host that writes to it. [lowRam] means a low-memory device, and the limit on the total number of tasks is set by it. */
class TaskCenterState(lowRam: Boolean) {
    val shownLock = Any()
    @Volatile var shownRun: TaskRun? = null

    val _runs = MutableStateFlow<List<TaskRun>>(emptyList())
    val runs: StateFlow<List<TaskRun>> = _runs.asStateFlow()
    val _activeConversations = MutableStateFlow<List<String>>(emptyList())
    val activeConversations: StateFlow<List<String>> = _activeConversations.asStateFlow()
    val _shownTask = MutableStateFlow<Pair<String, TaskState>?>(null)
    val shownTask: StateFlow<Pair<String, TaskState>?> = _shownTask.asStateFlow()
    fun run(conversationId: String): TaskRun? = _runs.value.firstOrNull { it.conversationId == conversationId }
    fun show(conversationId: String) { run(conversationId)?.show() }

    /**
     * Limit on the total number of tasks (not the number of phone seats): from creation it is this device's limit ([TaskCapacity]), and the task service writes it again each time it decides between starting and queueing;
     * the front desk uses it to predict whether dispatched work starts or queues, and it is this number too before the task service has registered any task.
     */
    val _parallelLimit = MutableStateFlow(ParallelLimit(TaskCapacity.max(lowRam), null))
    val parallelLimit: StateFlow<ParallelLimit> = _parallelLimit.asStateFlow()

    val _state = MutableStateFlow<TaskState>(TaskState.Idle)
    val state: StateFlow<TaskState> = _state.asStateFlow()
    val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()
    val _takeoverStage = MutableStateFlow(Takeover.Stage.None)
    val takeoverStage: StateFlow<Takeover.Stage> = _takeoverStage.asStateFlow()
    val _conversationId = MutableStateFlow<String?>(null)
    val conversationId: StateFlow<String?> = _conversationId.asStateFlow()
    val _runId = MutableStateFlow<String?>(null)
    val _sharedFiles = MutableStateFlow<List<SharedFile>>(emptyList())
    val sharedFiles: StateFlow<List<SharedFile>> = _sharedFiles.asStateFlow()
    /** Audio generated so far by the displayed task; saved into the conversation with this turn when it ends. */
    val _audios = MutableStateFlow<List<com.wangzan101.mika.core.agent.GeneratedAudio>>(emptyList())
    val audios: StateFlow<List<com.wangzan101.mika.core.agent.GeneratedAudio>> = _audios.asStateFlow()
    /** Images generated so far by the displayed task; saved into the conversation with this turn when it ends. */
    val _photos = MutableStateFlow<List<com.wangzan101.mika.core.agent.GeneratedPhoto>>(emptyList())
    val photos: StateFlow<List<com.wangzan101.mika.core.agent.GeneratedPhoto>> = _photos.asStateFlow()
    /** Videos generated so far by the displayed task; saved into the conversation with this turn when it ends. */
    val _videos = MutableStateFlow<List<com.wangzan101.mika.core.agent.GeneratedVideo>>(emptyList())
    val videos: StateFlow<List<com.wangzan101.mika.core.agent.GeneratedVideo>> = _videos.asStateFlow()
    val _miniapps = MutableStateFlow<List<com.wangzan101.mika.core.miniapp.MiniAppMark>>(emptyList())
    val miniapps: StateFlow<List<com.wangzan101.mika.core.miniapp.MiniAppMark>> = _miniapps.asStateFlow()
    val _endedRunId = MutableStateFlow<String?>(null)
    val endedRunId: StateFlow<String?> = _endedRunId.asStateFlow()
    val _endedRunIds = MutableStateFlow<Map<String, String?>>(emptyMap())
    val endedRunIds: StateFlow<Map<String, String?>> = _endedRunIds.asStateFlow()
    /** Activities of the displayed task so far (things actually done, taken from run events). */
    val _activities = MutableStateFlow<List<RunEvent.Activity>>(emptyList())
    val activities: StateFlow<List<RunEvent.Activity>> = _activities.asStateFlow()
    /** Steer messages received by the displayed task and where they went. */
    val _steers = MutableStateFlow<List<SteerNote>>(emptyList())
    val steers: StateFlow<List<SteerNote>> = _steers.asStateFlow()
    /** Runs (run IDs) whose wrap-up note is being written after a stop; removed once it is written into the conversation, or when it can't be written. */
    val _summarizing = MutableStateFlow<Set<String>>(emptySet())
    val summarizing: StateFlow<Set<String>> = _summarizing.asStateFlow()
    val _frames = MutableStateFlow<Bitmap?>(null)
    val frames: StateFlow<Bitmap?> = _frames.asStateFlow()
    /** Small-view input of the displayed task: only present when a virtual display was built and the "Operate the small view directly" switch is on; back to null after the display is released. */
    val _pipInput = MutableStateFlow<com.wangzan101.mika.cap.phone.display.PipInput?>(null)
    val pipInput: StateFlow<com.wangzan101.mika.cap.phone.display.PipInput?> = _pipInput.asStateFlow()
    /** Whether the user has restored the sound of the small view's target for the displayed task: the button shows "Turn sound back on" or "Turn sound off" based on it. */
    val _pipSoundOn = MutableStateFlow(false)
    val pipSoundOn: StateFlow<Boolean> = _pipSoundOn.asStateFlow()
}

/** Conversations of the tasks that have a virtual display (or an open web page) at this moment; not followed when nobody is watching. Task cards on the calls page use it to show "View screen". */
@OptIn(ExperimentalCoroutinesApi::class)
fun TaskCenterState.screenConversations(scope: CoroutineScope): StateFlow<Set<String>> =
    runs.flatMapLatest { list ->
        if (list.isEmpty()) flowOf(emptySet())
        else combine(list.map { run ->
            combine(run.displayId, run.webOpen) { display, web -> run.conversationId.takeIf { display >= 0 || web } }
        }) { ids -> ids.filterNotNull().toSet() }
    }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptySet())
