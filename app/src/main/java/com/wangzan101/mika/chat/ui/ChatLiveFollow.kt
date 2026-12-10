// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui
import com.wangzan101.mika.chat.SharedFile
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.task.SteerNote
import com.wangzan101.mika.task.SteerState
import com.wangzan101.mika.task.unconsumed
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.wangzan101.mika.chat.ui.ChatReduce.actionsOf
import com.wangzan101.mika.chat.ui.ChatReduce.active
import com.wangzan101.mika.chat.ui.ChatReduce.needsUser
import com.wangzan101.mika.chat.ui.ChatReduce.reduce
import com.wangzan101.mika.chat.ui.ChatReduce.rows
import com.wangzan101.mika.chat.ui.ChatReduce.state
import com.wangzan101.mika.settings.ui.models.refresh

/** Follows the task of the conversation on screen: state, steps, files, where steers went; parks it when switching away, picks it up again when switching back. */
internal class ChatLiveFollow(private val vm: ChatViewModel, private val session: ChatSession) {
    private var autoReadKey by session::autoReadKey
    private val _ui = session._ui
    private val _deleted = session._deleted
    private val parked = session.parked
    private val parkedJobs = session.parkedJobs
    private var liveIndex by session::liveIndex
    private var lingerJob by session::lingerJob
    private var screenSeen by session::screenSeen
    private var pipClosed by session::pipClosed
    private val scope = vm.scope
    private val takeoverStage = vm.takeoverStage
    private val actions = vm.actions
    private val appLabel = vm.appLabel
    private val screenOpen = vm.screenOpen
    private val endedRunId = vm.endedRunId
    private val liveRunId = vm.liveRunId
    private val endedRunIds = vm.endedRunIds
    private val shownTask = vm.shownTask
    private val activeConversations = vm.activeConversations
    private val runGoal = vm.runGoal
    private val runState = vm.runState
    private val runNotes = vm.runNotes
    private val sharedFiles = vm.sharedFiles
    private val generatedAudios = vm.generatedAudios
    private val generatedPhotos = vm.generatedPhotos
    private val generatedVideos = vm.generatedVideos
    private val generatedMiniApps = vm.generatedMiniApps
    private val toolLabels = vm.toolLabels
    private val activities = vm.activities
    private val steers = vm.steers
    private val clock = vm.clock
    private val autoRead = vm.autoRead

    /** With auto read-aloud on, read a completed answer; the same one is read only once. The front desk path also comes here after it finishes a sentence (see [DeskChatOps]). */
    internal fun maybeAutoRead(ex: Exchange) {
        if (!autoRead.value) return
        val status = ex.status as? ExchangeStatus.Done ?: return
        val key = ex.runId ?: "${ex.startedAt}-${status.answer.hashCode()}"
        if (key == autoReadKey) return
        autoReadKey = key
        vm.speak(status.answer)
    }

    /** Park the question and answer the on-screen conversation is following (called before switching to another conversation). */
    fun parkLive() {
        val ui = _ui.value
        val id = ui.conversationId ?: return
        val live = ui.exchanges.getOrNull(liveIndex) ?: return
        if (!live.status.active() || id !in activeConversations.value) return
        parked[id] = Parked(live, screenSeen, pipClosed)
        parkedJobs.remove(id)?.cancel()
        val flow = runState(id) ?: return
        parkedJobs[id] = scope.launch {
            flow.collect { s ->
                if (!s.active()) {
                    if (s != TaskState.Idle) { parked.remove(id); parkedJobs.remove(id)?.cancel() }
                    return@collect
                }
                parked[id]?.let { p -> parked[id] = Parked(reduce(p.exchange, s, appLabel, toolLabels::label), p.screenSeen, p.pipClosed) }
            }
        }
    }

    fun unpark(id: String): Parked? {
        parkedJobs.remove(id)?.cancel()
        return parked.remove(id)
    }

    fun onActivities(list: List<RunEvent.Activity>) {
        if (liveIndex < 0) return
        _ui.update { ui ->
            val exchanges = ui.exchanges.toMutableList()
            if (liveIndex in exchanges.indices) {
                val ex = exchanges[liveIndex].copy(activities = list)
                exchanges[liveIndex] = ex.copy(
                    steps = rows(ex, toolLabels::label, appLabel),
                    stepActions = actionsOf(list, appLabel, toolLabels::label),
                )
            }
            ui.copy(exchanges = exchanges)
        }
    }

    /**
     * Where each steer went is updated by ID on the question and answer it belongs to (after the task wraps up, that may no longer be the one being followed).
     * Steers sent elsewhere (floating capsule) to the followed task, which are not here yet, are attached under the followed question and answer.
     */
    fun onSteers(list: List<SteerNote>) {
        val byId = list.associateBy { it.id }
        _ui.update { ui ->
            val shown = ui.exchanges.flatMap { ex -> ex.steers.map { it.id } }.toSet()
            val added = list.filter { it.id !in shown }
            ui.copy(exchanges = ui.exchanges.mapIndexed { i, ex ->
                val updated = if (ex.steers.none { it.id in byId }) ex
                    else ex.copy(steers = ex.steers.map { n -> byId[n.id]?.let { n.copy(state = it.state, interrupted = it.interrupted ?: n.interrupted, finished = it.finished ?: n.finished) } ?: n })
                if (i == liveIndex && added.isNotEmpty() && ex.status.active()) updated.copy(steers = updated.steers + added) else updated
            })
        }
    }

    fun onAudios(audios: List<com.wangzan101.mika.core.agent.GeneratedAudio>) {
        if (liveIndex < 0) return
        _ui.update { ui ->
            val exchanges = ui.exchanges.toMutableList()
            if (liveIndex in exchanges.indices) exchanges[liveIndex] = exchanges[liveIndex].copy(audios = audios)
            ui.copy(exchanges = exchanges)
        }
    }

    fun onSharedFiles(files: List<SharedFile>) {
        if (liveIndex < 0) return
        _ui.update { ui ->
            val exchanges = ui.exchanges.toMutableList()
            if (liveIndex in exchanges.indices) exchanges[liveIndex] = exchanges[liveIndex].copy(files = files)
            ui.copy(exchanges = exchanges)
        }
    }

    fun onPhotos(photos: List<com.wangzan101.mika.core.agent.GeneratedPhoto>) {
        if (liveIndex < 0) return
        _ui.update { ui ->
            val exchanges = ui.exchanges.toMutableList()
            if (liveIndex in exchanges.indices) exchanges[liveIndex] = exchanges[liveIndex].copy(photos = photos)
            ui.copy(exchanges = exchanges)
        }
    }

    fun onVideos(videos: List<com.wangzan101.mika.core.agent.GeneratedVideo>) {
        if (liveIndex < 0) return
        _ui.update { ui ->
            val exchanges = ui.exchanges.toMutableList()
            if (liveIndex in exchanges.indices) exchanges[liveIndex] = exchanges[liveIndex].copy(videos = videos)
            ui.copy(exchanges = exchanges)
        }
    }

    fun onMiniApps(miniapps: List<com.wangzan101.mika.core.miniapp.MiniAppMark>) {
        if (liveIndex < 0) return
        _ui.update { ui ->
            val exchanges = ui.exchanges.toMutableList()
            if (liveIndex in exchanges.indices) exchanges[liveIndex] = exchanges[liveIndex].copy(miniapps = miniapps)
            ui.copy(exchanges = exchanges)
        }
    }

    fun onScreenOpened() {
        if (liveIndex < 0 || screenSeen) return
        screenSeen = true
        _ui.update { ui ->
            val live = ui.exchanges.getOrNull(liveIndex)
            if (live != null && live.status.active()) ui.copy(pip = session.gated(ui.pip.copy(visible = true))) else ui
        }
    }

    /**
     * Only accept state of the task of the conversation on screen; when the UI has just come up and has no conversation yet, pick up the running one (along with the turns saved in that conversation).
     * When the service switches to showing another conversation's task (one was just started elsewhere), if the task followed here is still running, make the service show it again, so it isn't left stopped halfway.
     */
    fun onShown(conversationId: String, s: TaskState) {
        // The task of a deleted conversation is stopping: don't put it on screen
        if (conversationId in _deleted.value) return
        val current = _ui.value.conversationId
        when {
            current == null -> {
                if (!s.active()) return
                _ui.update {
                    it.copy(
                        conversationId = conversationId,
                        exchanges = session.saved(conversationId),
                        projectId = session.projectFor(conversationId),
                    )
                }
            }
            current != conversationId -> {
                val live = _ui.value.exchanges.getOrNull(liveIndex)
                if (live != null && live.status.active() && current in activeConversations.value) actions.show(current)
                return
            }
        }
        onState(s)
    }

    /**
     * Pick up the running task of the conversation on screen (wherever it was started: here, the floating capsule, a scheduled task). If not following yet, first set up the question and answer
     * (the [p] parked when switching away, or a new one from the task's own words), then make the service show it, and fill in from what the service currently exposes.
     */
    fun follow(conversationId: String, p: Parked? = null) {
        val fresh = liveIndex < 0
        if (fresh) {
            // First set up this conversation's question and answer, then make the service show it: as soon as the service switches what it shows, state may arrive right then (onShown),
            // and the question and answer must already exist by then, otherwise another one without the user's words would be started
            val live = p?.exchange ?: Exchange(runGoal(conversationId).orEmpty(), emptyList(), ExchangeStatus.Working, live = true, startedAt = clock())
            screenSeen = p?.screenSeen ?: false
            pipClosed = p?.pipClosed ?: false
            _ui.update {
                liveIndex = it.exchanges.size
                it.copy(exchanges = it.exchanges + live, composer = ComposerMode.Busy, pip = session.gated(PipUi(visible = true)),
                    queued = it.queued.filterNot { q -> q.text == live.goal })
            }
        }
        actions.show(conversationId)
        val shown = shownTask.value?.takeIf { it.first == conversationId } ?: return
        // Don't end the followed question and answer with a finished state from the service (it may belong to the previous task)
        if (!fresh && !shown.second.active()) return
        // What the service exposes now all belongs to this task: fill in from it (state flows only emit on change, so switching over may not emit again)
        if (!screenSeen && screenOpen.value) screenSeen = true
        _ui.update { it.copy(takeoverStage = takeoverStage.value) }
        onSharedFiles(sharedFiles.value)
        onAudios(generatedAudios.value)
        onPhotos(generatedPhotos.value)
        onVideos(generatedVideos.value)
        onMiniApps(generatedMiniApps.value)
        onActivities(activities.value)
        onSteers(steers.value)
        onState(shown.second)
    }

    /**
     * When the chat screen becomes visible again (back to the foreground, back from another page): add turns saved elsewhere into the conversation on screen;
     * if this conversation has a running task (started from the floating capsule or a scheduled task) that isn't followed here, or the service now shows another task, pick it up.
     */
    fun refresh() {
        val id = _ui.value.conversationId ?: return
        syncSaved(id)
        if (id !in activeConversations.value) { actions.drainFollowUps(id); return }
        follow(id, unpark(id))
    }

    /**
     * This conversation changed in storage (a turn was saved after finishing elsewhere, a turn was edited): reorder the screen by the saved copy. Turns followed here are matched by run ID
     * (by the user's words when there is no ID) and the copy here is used (with steps and duration), without duplicates; ones not saved yet follow after; the followed question and answer stays last.
     */
    fun syncSaved(conversationId: String) = syncSaved(conversationId, session.saved(conversationId))

    /** [stored] is the saved entries of this conversation (can be read in the background first), merged with what is followed on screen. */
    fun syncSaved(conversationId: String, stored: List<Exchange>) {
        _ui.update { ui ->
            if (ui.conversationId != conversationId) return@update ui
            val live = ui.exchanges.getOrNull(liveIndex)
            val tracked = ui.exchanges.filterIndexed { i, ex -> ex.live && i != liveIndex }.toMutableList()
            // Match from the most recent backwards: when the same words were said several times, the most recent one is matched
            val merged = stored.asReversed().map { s ->
                val mine = tracked.lastOrNull { if (s.runId != null) it.runId == s.runId else it.runId == null && it.goal == s.goal }
                    ?: return@map s
                tracked.remove(mine)
                // The wrap-up note added after stopping is recorded in the saved copy
                val m = if (mine.status is ExchangeStatus.Cancelled && s.status is ExchangeStatus.Cancelled && s.status.summary != null) mine.copy(status = s.status) else mine
                // The kept-page record (the site kept, the reason it was later closed) is also only in the saved copy
                val k = if (s.keptPage != null) m.copy(keptPage = s.keptPage, keptPageClosed = s.keptPageClosed) else m
                if (k.goal.isEmpty()) k.copy(goal = s.goal) else k
            }.asReversed()
            val exchanges = merged + tracked + listOfNotNull(live)
            if (exchanges == ui.exchanges) return@update ui
            liveIndex = if (live != null) exchanges.lastIndex else -1
            ui.copy(exchanges = exchanges)
        }
    }

    fun onState(s: TaskState) {
        if (liveIndex < 0) {
            // The task was not started here (e.g. it was already running before the UI was recreated): keep showing it, just without the user's sentence
            if (!s.active()) return
            screenSeen = screenOpen.value
            pipClosed = false
            _ui.update {
                liveIndex = it.exchanges.size
                // The user's words and files are taken per conversation: this state belongs to the task of the conversation on screen
                val goal = it.conversationId?.let(runGoal).orEmpty()
                val files = if (session.ownTask()) sharedFiles.value else emptyList()
                val audios = if (session.ownTask()) generatedAudios.value else emptyList()
                val photos = if (session.ownTask()) generatedPhotos.value else emptyList()
                val videos = if (session.ownTask()) generatedVideos.value else emptyList()
                val miniapps = if (session.ownTask()) generatedMiniApps.value else emptyList()
                val ex = Exchange(goal, emptyList(), ExchangeStatus.Working, live = true, files = files, audios = audios, photos = photos, videos = videos,
                    miniapps = miniapps, startedAt = clock())
                it.copy(exchanges = it.exchanges + ex,
                    queued = it.queued.filterNot { q -> q.text == goal })
            }
        }
        _ui.update { ui ->
            val old = ui.exchanges[liveIndex]
            val ex = reduce(withGoal(old, ui.conversationId), s, appLabel, toolLabels::label).let {
                if (it.status.active() || !old.status.active()) {
                    // Attach the ID of this conversation's task while running, so "How it went" is available right away; the moment it ends still goes through the branch below
                    val live = if (it.status.active() && it.runId == null) ui.conversationId?.let(liveRunId) else null
                    if (live != null) it.copy(runId = live) else it
                }
                // Steers not yet handed to the task at wrap-up: the service treats them as the next thing for this conversation
                else session.withSummarizing(session.withNotes(it.copy(runId = endedRunFor(ui.conversationId), elapsedMs = elapsedOf(old),
                    steers = it.steers.map { n -> if (n.state.unconsumed) n.copy(state = SteerState.Next) else n }), runNotes.value))
            }
            val exchanges = ui.exchanges.toMutableList().also { it[liveIndex] = ex }
            ui.copy(
                exchanges = exchanges,
                pip = session.gated(pipFor(ui.pip, old.status, ex)),
                composer = when {
                    ex.status is ExchangeStatus.NeedsInput -> ComposerMode.Answer
                    ex.status.active() -> ComposerMode.Busy
                    else -> ComposerMode.Idle
                },
            )
        }
        _ui.value.exchanges.getOrNull(liveIndex)?.let(::maybeAutoRead)
        if (!s.active() && s != TaskState.Idle) {
            liveIndex = -1
            // This turn may already have been saved into the conversation first and added to the screen: merge into one by run ID
            _ui.value.conversationId?.let(::syncSaved)
            if (s is TaskState.Succeeded) {
                lingerJob = scope.launch {
                    delay(ChatViewModel.DONE_LINGER_MS)
                    _ui.update { it.copy(pip = it.pip.copy(visible = false, expanded = false)) }
                }
            }
        }
    }

    /** The followed question and answer has no user's words yet (not yet registered when picking up a task started elsewhere): fill them in from the task of the conversation on screen. */
    fun fillGoal() = _ui.update { ui ->
        val ex = ui.exchanges.getOrNull(liveIndex) ?: return@update ui
        val filled = withGoal(ex, ui.conversationId)
        if (filled === ex) ui else ui.copy(exchanges = ui.exchanges.toMutableList().also { it[liveIndex] = filled })
    }

    private fun withGoal(ex: Exchange, conversationId: String?): Exchange {
        if (ex.goal.isNotEmpty() || !ex.status.active()) return ex
        return conversationId?.let(runGoal)?.takeIf(String::isNotEmpty)?.let { ex.copy(goal = it) } ?: ex
    }

    private fun elapsedOf(ex: Exchange): Long? = ex.startedAt.takeIf { it > 0 }?.let { (clock() - it).coerceAtLeast(0) }

    private fun endedRunFor(conversationId: String?): String? {
        // Without a conversation ID (picking up a task that was running before the UI was recreated) only the shown one can be used
        val byConversation = endedRunIds ?: return endedRunId.value
        return if (conversationId == null) endedRunId.value else byConversation.value[conversationId]
    }

    private fun pipFor(old: PipUi, before: ExchangeStatus, ex: Exchange): PipUi {
        val st = ex.status
        return when (st) {
            is ExchangeStatus.Done -> PipUi(true, PipMode.Done, false)
            is ExchangeStatus.Failed, is ExchangeStatus.Cancelled -> PipUi()
            else -> {
                val needs = st.needsUser()
                // Expand automatically only when a takeover has just started (questions and pauses need the composer and card buttons in view); collapse when the takeover ends;
                // within the same takeover, once the user collapses it, don't pop it open again
                val takeover = st is ExchangeStatus.NeedsTakeover
                val wasTakeover = before is ExchangeStatus.NeedsTakeover
                val expanded = when {
                    takeover && !wasTakeover -> true
                    !takeover && wasTakeover -> false
                    else -> old.expanded
                }
                PipUi(true, if (needs) PipMode.NeedsYou else PipMode.Running, expanded)
            }
        }
    }
}
