// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui

import android.graphics.Bitmap
import kotlinx.coroutines.flow.StateFlow
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.rememberSaveable

import com.wangzan101.mika.R
import com.wangzan101.mika.export.ExportConversationDialog
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.background
import com.wangzan101.mika.cap.sandbox.WorkspaceKey
import androidx.compose.runtime.mutableStateOf
import com.wangzan101.mika.chat.DeleteImpact
import com.wangzan101.mika.chat.Project
import com.wangzan101.mika.chat.ProjectDeleteImpact
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DrawerValue

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.chat.ConversationSearch
import com.wangzan101.mika.chat.ConversationSummary
import com.wangzan101.mika.settings.Prerequisites
import com.wangzan101.mika.ui.components.GlassBlurSupported
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import kotlin.math.roundToInt
import com.wangzan101.mika.ui.theme.MikaMotion
import com.wangzan101.mika.ui.theme.MikaTheme
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import com.wangzan101.mika.browser.ui.findActivity
import com.wangzan101.mika.ui.LocalAdaptiveLayout

/**
 * The chat screen and its sidebar: the menu at the top left slides the sidebar in from the left, with a scrim outside it; tapping the scrim, swiping left or pressing back closes it.
 * The conversation list is prewarmed and refreshed in the background. After going to another page and coming back, [reopen] restores the sidebar right away. [content] gets "open sidebar" to put on the menu button.
 */
@Composable
fun ChatWithDrawer(
    vm: ChatViewModel,
    check: Prerequisites.Check,
    reduceMotion: Boolean,
    conversations: () -> List<ConversationSummary>,
    /** Conversations changed in storage (see `ConversationStore.changes`); while the sidebar is open, conversations saved from elsewhere are listed right away too. */
    conversationChanges: Flow<String> = emptyFlow(),
    /** The title a conversation already got; it can be named even when the current conversation is not yet saved in the list (the task just started). */
    conversationTitle: (String) -> String? = { null },
    /** Index for sidebar search; without it the sidebar shows no search field. */
    search: ConversationSearch? = null,
    onPersonal: () -> Unit = {},
    onPlans: () -> Unit = {},
    onMemory: () -> Unit = {},
    onBrowser: () -> Unit = {},
    onTeach: () -> Unit = {},
    onCalls: () -> Unit = {},
    onScreens: () -> Unit = {},
    onSettings: () -> Unit,
    onAbout: () -> Unit = {},
    /** A new version is available: "About Mika" in the sidebar gets a small red dot. */
    updateAvailable: Boolean = false,
    /** A page entered from the sidebar was just left: open the sidebar right away, back to how it was before going in. */
    reopen: Boolean = false,
    onReopened: () -> Unit = {},
    frames: StateFlow<Bitmap?>? = null,
    operationRun: (String) -> com.wangzan101.mika.task.TaskRun? = { null },
    chatActive: Boolean = true,
    onRegularChat: () -> Unit = {},
    /** Changes when something outside jumps back to the chat screen: if the sidebar was left open because of the back key, close it right away. */
    resetKey: Int = 0,
    content: @Composable (openDrawer: () -> Unit) -> Unit,
) {
    // The chat screen uses a plain white background; Mika's answers are white bubbles raised by a shadow
    val chatColors = MikaTheme.colors.let { base -> androidx.compose.runtime.remember(base) { base.forChat() } }
    androidx.compose.runtime.CompositionLocalProvider(
        com.wangzan101.mika.ui.theme.LocalMikaColors provides chatColors,
        com.wangzan101.mika.ui.LocalMarkdownLook provides androidx.compose.runtime.remember(chatColors) { chatMarkdownLook(chatColors) },
    ) {
    val adaptive = LocalAdaptiveLayout.current
    val permanent = adaptive.hasNavigation
    val ui by vm.ui.collectAsState()
    val runId = ui.exchanges.lastOrNull()?.runId
    var preferConversations by rememberSaveable(ui.conversationId, runId) { mutableStateOf(false) }
    val screenAvailable = chatActive && permanent && frames != null && ui.pip.visible
    val screenDocked = screenAvailable && !ui.pip.closed && !preferConversations
    // When returning from a sidebar page, create it already open, keeping the first-frame behavior fixed upstream.
    val drawer = rememberChatDrawerState(if (reopen && !permanent) DrawerValue.Open else DrawerValue.Closed)
    val backProgress = remember { Animatable(0f) }
    var drawerWidthPx by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(reopen, permanent) {
        if (permanent) drawer.snapTo(DrawerValue.Closed)
        if (reopen) {
            preferConversations = true
            onReopened()
        }
    }
    val others by vm.otherRunning.collectAsState()
    fun close(then: () -> Unit = {}) {
        scope.launch {
            if (reduceMotion) drawer.snapTo(DrawerValue.Closed) else drawer.close()
        }
        then()
    }
    /** Go to another page: close the sidebar right away first, so it is closed on return. */
    fun leave(go: () -> Unit) {
        scope.launch { drawer.snapTo(DrawerValue.Closed) }
        go()
    }
    // Prepare the list as soon as the finger starts dragging, instead of jumping from blank to history halfway through; clear search and other state only once fully closed.
    val open by remember(drawer, permanent) {
        derivedStateOf {
            permanent || drawer.targetValue == DrawerValue.Open || drawer.isOpen ||
                (drawerWidthPx > 0 && drawer.currentOffset.isFinite() && drawer.currentOffset > -drawerWidthPx + 0.5f)
        }
    }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(open, permanent) {
        if (open && !permanent) {
            focus.clearFocus()
            keyboard?.hide()
        }
    }
    /** Text in the search field and the results already received; cleared when the sidebar closes. */
    var query by remember { mutableStateOf("") }
    var searchOutcome by remember { mutableStateOf<SearchOutcome?>(null) }
    /** Archive filter of the search results; back to "All" when the sidebar closes. */
    var searchFilter by remember { mutableStateOf(SearchArchiveFilter.All) }
    /** Multi-select mode: once in, each row can be checked and the bottom becomes an action bar for batch deletion; exits when the sidebar closes. */
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    /** Archive view: the list switches to archived conversations; exits when the sidebar closes. */
    var archivedView by remember { mutableStateOf(false) }
    /** Batch deletion waiting for the user's confirmation (conversation IDs). */
    var confirmingMany by remember { mutableStateOf<List<String>?>(null) }
    val deleteBatch by vm.deleteBatch.collectAsState()
    /** Result of a batch archive; stays at the bottom for a few seconds. */
    var archiveBatch by remember { mutableStateOf<ArchiveBatch?>(null) }
    LaunchedEffect(archiveBatch) {
        if (archiveBatch != null) {
            delay(3_000)
            archiveBatch = null
        }
    }
    /** The entry just archived; the bottom offers "Undo" for a few seconds. */
    var archiveUndo by remember { mutableStateOf<ArchiveUndo?>(null) }
    LaunchedEffect(archiveUndo) {
        if (archiveUndo != null) {
            delay(4_000)
            archiveUndo = null
        }
    }
    /** Archives one entry and offers one "Undo"; no notice if archiving did not succeed (a task is running). */
    fun archiveWithUndo(id: String, title: String) {
        if (vm.archiveConversation(id)) archiveUndo = ArchiveUndo(id, title)
    }
    // The deletion result stays at the bottom for a few seconds; left alone until the next batch starts
    LaunchedEffect(deleteBatch) {
        val batch = deleteBatch ?: return@LaunchedEffect
        if (batch.finished) {
            delay(if (batch.failed == 0) 2_500L else 5_000L)
            vm.clearDeleteBatch()
        }
    }
    LaunchedEffect(open, search) {
        if (!open) {
            query = ""
            searchOutcome = null
            searchFilter = SearchArchiveFilter.All
            selecting = false
            selected = emptySet()
            archivedView = false
            archiveBatch = null
            archiveUndo = null
            // The full-text index is only useful while the sidebar is open; release it on close so long use does not keep the text of every conversation in memory
            search?.clear()
        }
    }
    // Back first exits multi-select/archive/search, then closes the sidebar. When closed it goes back to the system; back is not treated as opening the menu.
    // The chat screen's own back handling for panels, picture-in-picture and so on is in an inner layer and is handled before this.
    val activity = LocalContext.current.findActivity()
    val context = LocalContext.current
    val nestedDrawerView = selecting || archivedView || query.isNotEmpty()
    BackHandler(enabled = open && nestedDrawerView) {
        when {
            selecting -> {
                selecting = false
                selected = emptySet()
            }
            archivedView -> archivedView = false
            query.isNotEmpty() -> query = ""
            else -> close()
        }
    }
    // When swiping left from the edge on the chat screen showing on the right, the system may take over back first. Follow the back progress directly,
    // instead of suddenly starting another close animation only when the finger lifts; a cancelled back returns smoothly to the open position.
    PredictiveBackHandler(enabled = !permanent && open && !nestedDrawerView) { progress ->
        try {
            progress.collect { backProgress.snapTo(it.progress) }
            if (reduceMotion) drawer.snapTo(DrawerValue.Closed) else drawer.close()
            backProgress.snapTo(0f)
        } catch (cancelled: CancellationException) {
            scope.launch {
                if (reduceMotion) backProgress.snapTo(0f)
                else backProgress.animateTo(0f, tween(180, easing = MikaMotion.Decelerate))
            }
            throw cancelled
        }
    }
    var revision by remember { mutableIntStateOf(0) }
    LaunchedEffect(conversationChanges) { conversationChanges.collect { revision++ } }
    val deleted by vm.deleted.collectAsState()
    /** The long-pressed entry and its position in the window; the menu is open (cleared only after the close animation finishes). */
    var acting by remember { mutableStateOf<Pair<DrawerConversation, Rect>?>(null) }
    var actingProject by remember { mutableStateOf<Pair<Project, Rect>?>(null) }
    var creatingProject by remember { mutableStateOf(false) }
    var renamingProject by remember { mutableStateOf<Project?>(null) }
    var envProject by remember { mutableStateOf<Project?>(null) }
    var confirmingProject by remember { mutableStateOf<Pair<Project, ProjectDeleteImpact>?>(null) }
    /** Progress of the menu appearing: 0 is none, 1 is fully shown; with animations off it jumps straight there. */
    val lift = remember { Animatable(0f) }
    LaunchedEffect(adaptive) {
        acting = null
        actingProject = null
        lift.snapTo(0f)
    }
    LaunchedEffect(acting, actingProject) {
        if (acting != null || actingProject != null) {
            if (reduceMotion) lift.snapTo(1f) else lift.animateTo(1f, tween(MENU_IN_MS, easing = MikaMotion.Decelerate))
        }
    }
    /** Close the menu: play the appear animation backwards, then clear it; [then] runs right away (the rename and delete dialogs do not wait for the menu to finish closing). */
    fun closeMenu(then: () -> Unit = {}) {
        then()
        scope.launch {
            if (reduceMotion) lift.snapTo(0f) else lift.animateTo(0f, tween(MENU_OUT_MS, easing = MikaMotion.Decelerate))
            acting = null
            actingProject = null
        }
    }
    /** The entry being renamed. */
    var renaming by remember { mutableStateOf<DrawerConversation?>(null) }
    var exporting by remember { mutableStateOf<DrawerConversation?>(null) }
    /** The entry to delete and what deleting it takes along; the confirmation dialog is open. */
    var confirming by remember { mutableStateOf<Pair<DrawerConversation, DeleteImpact>?>(null) }
    var lastReset by remember { mutableIntStateOf(resetKey) }
    LaunchedEffect(resetKey) {
        if (resetKey != lastReset) {
            lastReset = resetKey
            acting = null
            actingProject = null
            creatingProject = false
            renamingProject = null
            confirmingProject = null
            renaming = null
            confirming = null
            selecting = false
            selected = emptySet()
            archivedView = false
            confirmingMany = null
            archiveBatch = null
            archiveUndo = null
            query = ""
            searchOutcome = null
            searchFilter = SearchArchiveFilter.All
            drawer.snapTo(DrawerValue.Closed)
        }
    }
    val menuOpen = acting != null || actingProject != null
    val projects by vm.projects.collectAsState()
    val collapsedProjects by vm.collapsedProjects.collectAsState()
    val drawerColors = MikaTheme.colors
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds().background(MikaTheme.colors.bg)) {
        // Takes 85% of the phone width, matching the reference; a narrow window still keeps at least 48dp for tapping/swiping left to close.
        val drawerWidth = minOf(DrawerWidth, maxWidth * 0.85f, (maxWidth - 48.dp).coerceAtLeast(0.dp))
        AdaptiveChatNavigation(
            layout = adaptive,
            // While the menu is open, the whole screen behind it (chat screen and sidebar) is blurred (Android 12 and later; earlier versions only dim), and accessibility reads only the menu
            modifier = if (!menuOpen) Modifier else Modifier
                .then(
                    if (GlassBlurSupported) Modifier.graphicsLayer {
                        val r = MenuBlur.toPx() * lift.value
                        renderEffect = if (r >= 0.5f) BlurEffect(r, r, TileMode.Clamp) else null
                    } else Modifier,
                )
                .clearAndSetSemantics {},
            drawerContent = {
                // Prewarm the list on the IO thread ahead of time and keep the latest snapshot after that; the first frame of a drag no longer walks the conversation files synchronously.
                val readHistory by rememberUpdatedState(conversations)
                val history by produceState(emptyList<ConversationSummary>(), open, revision) {
                    value = withContext(Dispatchers.IO) { readHistory() }
                }
                val drafts by vm.draftConversations.collectAsState()
                val cached by produceState(emptyList<ConversationSummary>(), history, drafts, revision) {
                    // Draft metadata is merged in the background too; while typing a draft only the snapshot is merged, without walking the conversation directory again for every character.
                    value = withContext(Dispatchers.IO) { vm.withDrafts(history) }
                }
                val all = remember(open, cached) { if (open) cached else emptyList() }
                val readTitle by rememberUpdatedState(conversationTitle)
                val stored by produceState<String?>(null, open, revision, ui.conversationId) {
                    val id = ui.conversationId
                    value = if (open && id != null) withContext(Dispatchers.IO) { readTitle(id) } else null
                }
                val last = ui.exchanges.lastOrNull()
                val running = vm.busy()
                val current = CurrentConversation(
                    ui.conversationId, running,
                    stored ?: ChatCopy.title(ui.exchanges),
                    if (running) ChatCopy.subtitle(last, last?.let(vm::livePlace))?.first.orEmpty() else "",
                )
                // Search candidates: titles changed to how the sidebar shows them (without attachment lines and web page notes), matching what the row shows; then filtered by archive state.
                // Whether there are conversations to search looks at all of them, not the current filter: when the filter leaves nothing, the search field and filter bar must stay, or there is no way back
                val searchable = remember(all, deleted) { all.any { it.id !in deleted } }
                val candidates = remember(all, deleted, searchFilter) { drawerSearchCandidates(all, deleted, searchFilter) }
                val engine = search
                LaunchedEffect(open, query, revision, candidates, engine) {
                    val q = query.trim()
                    if (engine == null || !open || q.isEmpty()) {
                        searchOutcome = null
                        return@LaunchedEffect
                    }
                    // No searchable conversations under this filter: give an empty result directly, so the UI does not stay on "Searching" forever
                    if (candidates.isEmpty()) {
                        searchOutcome = SearchOutcome(q, emptyList(), searching = false)
                        return@LaunchedEffect
                    }
                    // Title matches do not wait for the full text and are listed first; replaced as a whole once the full text is scanned
                    searchOutcome = SearchOutcome(q, engine.titleMatches(q, candidates), searching = true)
                    delay(180)
                    val result = withContext(Dispatchers.IO) { engine.search(q, candidates) }
                    searchOutcome = SearchOutcome(q, result.hits, searching = false, truncated = result.truncated)
                }
                val byId = remember(candidates) { candidates.associateBy { it.id } }
                val now = System.currentTimeMillis()
                val runningIds = remember(others, ui.conversationId, running) {
                    (others + listOfNotNull(ui.conversationId?.takeIf { running })).toSet()
                }
                val projectNames = remember(projects) { projects.associate { it.id to it.name } }
                val searchView = searchOutcome?.takeIf { it.query == query.trim() }?.let { outcome ->
                    DrawerSearch(
                        outcome.hits.mapNotNull { hit ->
                            val s = byId[hit.id] ?: return@mapNotNull null
                            val time = if (s.updatedAt != 0L) conversationTime(s.updatedAt, now) else ""
                            drawerEntry(
                                s, ui.conversationId, running = hit.id in runningIds,
                                time = time, subtitle = hit.snippet.orEmpty(), target = hit.target,
                                projectName = s.projectId?.let(projectNames::get),
                            )
                        },
                        outcome.searching,
                        outcome.truncated,
                    )
                }
                // Deleted conversations are not listed right away, without waiting for the background deletion to finish
                val sections = remember(all, current, others, deleted, projects) {
                    drawerSections(all.filter { it.id !in deleted }, current, others.filter { it !in deleted }, vm::runningGoal, System.currentTimeMillis(), projects = projects)
                }
                // Rows in the archive view: newest archive time first, so the most recently archived come first; the subtitle states the project and how long ago it was archived
                val archivedRows = remember(all, current, deleted, runningIds, projectNames) {
                    val now = System.currentTimeMillis()
                    all.filter { it.id !in deleted && it.archivedAt != null }
                        .sortedByDescending { it.archivedAt }
                        .map { s ->
                            drawerEntry(
                                s, current.id, running = s.id in runningIds,
                                time = if (s.updatedAt != 0L) conversationTime(s.updatedAt, now) else "",
                                subtitle = s.archivedAt?.let { archivedAgo(it, now) }.orEmpty(),
                                projectName = s.projectId?.let(projectNames::get),
                            )
                        }
                }
                // What can be checked is the conversations listed in the sidebar right now; when something is deleted elsewhere or the list changes, checked ones that no longer exist are removed right away. In the archive view it is the archived conversations instead
                val selectableIds = remember(sections, archivedRows, archivedView) {
                    drawerSelectableIds(sections, archivedRows, archivedView)
                }
                LaunchedEffect(selectableIds) { selected = selected intersect selectableIds }
                // Switching between the normal sidebar and the archive view does not carry the checks over
                LaunchedEffect(archivedView) {
                    selecting = false
                    selected = emptySet()
                }
                ChatDrawer(
                    check, sections,
                    modifier = (if (permanent) Modifier else Modifier.width(drawerWidth)).onSizeChanged { drawerWidthPx = it.width }.offset {
                        val offset = drawer.currentOffset
                        val reveal = if (offset.isFinite()) (drawerWidthPx + offset).coerceIn(0f, drawerWidthPx.toFloat()) else 0f
                        IntOffset(-(reveal * backProgress.value).roundToInt(), 0)
                    },
                    // Shares the background with the outer layer so the outer shadow at the top and bottom corners of the chat card shows in full.
                    containerColor = Color.Transparent,
                    permanent = permanent,
                    open = open,
                    onShowScreen = if (screenAvailable) ({ preferConversations = false; vm.expandPip() }) else null,
                    onPersonal = { leave(onPersonal) },
                    onPlans = { leave(onPlans) },
                    onMemory = { leave(onMemory) },
                    onBrowser = { leave(onBrowser) },
                    onTeach = { leave(onTeach) },
                    onCalls = { leave(onCalls) },
                    query = query,
                    onQueryChange = { query = it },
                    search = searchView,
                    canSearch = searchable,
                    searchFilter = searchFilter,
                    onSearchFilterChange = { searchFilter = it },
                    onNew = { close { vm.newConversation(); onRegularChat() } },
                    onSettings = { leave(onSettings) },
                    onScreens = { leave(onScreens) },
                    onAbout = { leave(onAbout) },
                    aboutDot = updateAvailable,
                    onActions = { item, bounds -> if (item.id != null) acting = item to bounds },
                    onOpen = { item ->
                        close {
                            onRegularChat()
                            val id = item.id
                            when {
                                id == null -> Unit
                                item.target != null -> vm.openConversationAt(id, item.target)
                                id == ui.conversationId -> Unit
                                item.running -> vm.switchTo(id)
                                else -> vm.openConversation(id)
                            }
                        }
                    },
                    selecting = selecting,
                    selected = selected,
                    onExitSelect = {
                        selecting = false
                        selected = emptySet()
                    },
                    onToggleSelect = { item ->
                        item.id?.let { id -> selected = if (id in selected) selected - id else selected + id }
                    },
                    onSelectAll = {
                        selected = if (selectableIds.isNotEmpty() && selectableIds.all { it in selected }) emptySet() else selectableIds
                    },
                    onDeleteSelected = {
                        val ids = selectableIds.filter { it in selected }
                        if (ids.isNotEmpty()) confirmingMany = ids
                    },
                    onUnarchiveSelected = {
                        val ids = selectableIds.filter { it in selected }
                        if (ids.isNotEmpty()) {
                            selecting = false
                            selected = emptySet()
                            vm.unarchiveConversations(ids)
                        }
                    },
                    onArchiveSelected = {
                        val ids = selectableIds.filter { it in selected }
                        if (ids.isNotEmpty()) {
                            selecting = false
                            selected = emptySet()
                            val archived = vm.archiveConversations(ids)
                            archiveBatch = ArchiveBatch(archived, ids.size - archived)
                        }
                    },
                    deleteBatch = deleteBatch,
                    archiveBatch = archiveBatch,
                    archiveUndo = archiveUndo,
                    onUndoArchive = {
                        val undo = archiveUndo
                        archiveUndo = null
                        undo?.let { vm.unarchiveConversation(it.id) }
                    },
                    archived = archivedRows,
                    archivedView = archivedView,
                    onOpenArchive = { archivedView = true },
                    onExitArchive = {
                        archivedView = false
                        selecting = false
                        selected = emptySet()
                    },
                    showProjectsSection = true,
                    collapsedProjects = collapsedProjects,
                    onToggleProject = vm::toggleProjectCollapsed,
                    onNewProject = { creatingProject = true },
                    onNewInProject = { pid -> close { vm.newConversation(pid); onRegularChat() } },
                    onProjectActions = { project, bounds -> actingProject = project to bounds },
                )
            },
            sideContent = if (screenDocked) ({
                val run = ui.conversationId?.let(operationRun)
                val liveFrame by (run?.frames ?: frames!!).collectAsState()
                var lastFrame by remember(ui.conversationId, runId) { mutableStateOf<Bitmap?>(null) }
                LaunchedEffect(liveFrame) { liveFrame?.let { lastFrame = it } }
                val previewFrame = liveFrame ?: lastFrame.takeIf { ui.pip.mode == PipMode.Done }
                val showConversations = { preferConversations = true }
                val closeScreen = { preferConversations = true; vm.closePip() }
                if (run != null) InteractiveOperationScreen(run, previewFrame, ui.pip.mode, showConversations, closeScreen)
                else OperationScreenPane(previewFrame, ui.pip.mode, showConversations, closeScreen)
            }) else null,
            drawerGesturesEnabled = chatActive,
            compactContent = { navigation, detail ->
                ChatNavigationDrawer(
                    drawerContent = navigation,
                    drawerState = drawer,
                    contentOffset = {
                        val offset = drawer.currentOffset
                        val reveal = if (offset.isFinite()) (drawerWidthPx + offset).coerceIn(0f, drawerWidthPx.toFloat()) else 0f
                        reveal * (1f - backProgress.value)
                    },
                    onDismiss = { close() },
                    // On the chat screen, swiping from left to right pulls out the sidebar (following the drag); content that scrolls sideways (wide tables, code blocks and so on) scrolls first.
                    // The screen edge is left for system back; with the sidebar open, back closes it, and when closed it goes back to the system.
                    gesturesEnabled = !menuOpen,
                ) { detail() }
            },
        ) {
            // Uses the same live offset as the drawer, so the chat screen keeps its width and moves with the finger together with the sidebar; it cannot just play an animation after release.
            // offset mirrors RTL automatically, matching the start edge of the Material drawer.
            Box(
                (if (permanent) Modifier else Modifier.offset {
                    val offset = drawer.currentOffset
                    val push = if (offset.isFinite()) (drawerWidthPx + offset).coerceIn(0f, drawerWidthPx.toFloat()) else 0f
                    IntOffset((push * (1f - backProgress.value)).roundToInt(), 0)
                }.fillMaxSize().graphicsLayer {
                    val offset = drawer.currentOffset
                    val progress = if (drawerWidthPx > 0 && offset.isFinite())
                        ((drawerWidthPx + offset) / drawerWidthPx).coerceIn(0f, 1f) * (1f - backProgress.value) else 0f
                    // The current Kimi chat screen recedes into a floating card: shortened slightly only vertically, so text is not squeezed horizontally.
                    scaleY = 1f - 0.04f * progress
                    shape = DrawerCardShape(progress)
                    clip = progress > 0f
                    shadowElevation = 16.dp.toPx() * progress
                    // The reference image has a soft shadow all around, so weaken the heavy downward shadow that Android casts by default.
                    ambientShadowColor = drawerColors.floatShadow
                    spotShadowColor = drawerColors.floatShadow.copy(alpha = 0.18f)
                }.background(MikaTheme.colors.bg).drawWithContent {
                    drawContent()
                    val offset = drawer.currentOffset
                    val progress = if (drawerWidthPx > 0 && offset.isFinite())
                        ((drawerWidthPx + offset) / drawerWidthPx).coerceIn(0f, 1f) * (1f - backProgress.value) else 0f
                    // Shadows barely show in the dark theme, so the theme's thin outline keeps the card edge.
                    if (drawerColors.isDark && progress > 0f) drawRoundRect(
                        color = drawerColors.edge.copy(alpha = drawerColors.edge.alpha * progress),
                        cornerRadius = CornerRadius(32.dp.toPx() * progress, 32.dp.toPx() * progress / (1f - 0.04f * progress)),
                        style = Stroke(1.dp.toPx()),
                    )
                }
                    .then(if (open) Modifier.clearAndSetSemantics {} else Modifier)
                    .testTag("drawer-chat")).fillMaxSize(),
            ) {
                CompositionLocalProvider(LocalOperationScreenDocked provides screenDocked) {
                    content {
                        preferConversations = true
                        if (!permanent) scope.launch { if (reduceMotion) drawer.snapTo(DrawerValue.Open) else drawer.open() }
                    }
                }
                // Fade the chat content with the finger so the visual focus stays on the sidebar; the offset is read in the draw phase so the whole page does not recompose every frame.
                if (!permanent) Box(Modifier.fillMaxSize().drawBehind {
                    val offset = drawer.currentOffset
                    val progress = if (drawerWidthPx > 0 && offset.isFinite())
                        ((drawerWidthPx + offset) / drawerWidthPx).coerceIn(0f, 1f) * (1f - backProgress.value) else 0f
                    drawRect(color = drawerColors.bg, alpha = 0.45f * progress)
                })
            }
        }
        acting?.let { (item, bounds) ->
            val id = item.id ?: return@let
            ConversationMenu(
                item, bounds, progress = { lift.value },
                onPin = { closeMenu { vm.setPinned(id, !item.pinned) } },
                onArchive = { closeMenu { archiveWithUndo(id, item.title) } },
                onUnarchive = { closeMenu { vm.unarchiveConversation(id) } },
                onRename = { closeMenu { renaming = item } },
                onTerminal = { closeMenu { activity?.let { a -> com.wangzan101.mika.ui.terminal.TerminalLauncher.open(a, id, item.title) } } },
                onExport = { closeMenu { exporting = item } },
                onDelete = { closeMenu { confirming = item to vm.deleteImpact(id) } },
                onSelect = { closeMenu { archiveUndo = null; selecting = true; selected = setOf(id) } },
                onDismiss = { closeMenu() },
            )
        }
        actingProject?.let { (project, bounds) ->
            ProjectMenu(
                project, bounds, progress = { lift.value },
                onNewChat = { closeMenu { close { vm.newConversation(project.id); onRegularChat() } } },
                onRename = { closeMenu { renamingProject = project } },
                onEnv = { closeMenu { envProject = project } },
                onTerminal = {
                    closeMenu {
                        activity?.let { a ->
                            com.wangzan101.mika.ui.terminal.TerminalLauncher.openWorkspace(a, WorkspaceKey.Project(project.id), project.name)
                        }
                    }
                },
                onDelete = { closeMenu { confirmingProject = project to vm.projectDeleteImpact(project.id) } },
                onDismiss = { closeMenu() },
            )
        }
    }
    if (creatingProject) {
        ProjectNameDialog(
            title = stringResource(R.string.drawer_project_new_title),
            initial = "",
            confirmTag = "confirm-create-project",
            onSave = { name ->
                creatingProject = false
                vm.createProject(name)?.getOrNull()?.let { p ->
                    close { vm.newConversation(p.id); onRegularChat() }
                }
            },
            onDismiss = { creatingProject = false },
        )
    }
    renamingProject?.let { project ->
        ProjectNameDialog(
            title = stringResource(R.string.drawer_project_rename_title),
            initial = project.name,
            confirmTag = "confirm-rename-project",
            onSave = { name ->
                renamingProject = null
                vm.renameProject(project.id, name)
            },
            onDismiss = { renamingProject = null },
        )
    }
    envProject?.let { project ->
        (context.applicationContext as? com.wangzan101.mika.MikaApp)?.projectEnv?.let { store ->
            ProjectEnvDialog(project, store, onDismiss = { envProject = null })
        }
    }
    confirmingProject?.let { (project, impact) ->
        DeleteProjectDialog(
            project = project,
            impact = impact,
            onConfirm = {
                confirmingProject = null
                vm.deleteProject(project.id)
            },
            onDismiss = { confirmingProject = null },
        )
    }
    renaming?.let { item ->
        RenameConversationDialog(
            item.title,
            onSave = { t ->
                renaming = null
                item.id?.let { vm.renameConversation(it, t) }
            },
            onDismiss = { renaming = null },
        )
    }
    confirming?.let { (item, impact) ->
        DeleteConversationDialog(
            item.title, impact,
            onConfirm = {
                confirming = null
                item.id?.let(vm::deleteConversation)
            },
            onDismiss = { confirming = null },
        )
    }
    confirmingMany?.let { ids ->
        // The dialog states how many tasks will stop and how many scheduled tasks are kept; computing it once on open is enough
        val impacts = remember(ids) { ids.map(vm::deleteImpact) }
        DeleteManyConversationsDialog(
            count = ids.size,
            runningTasks = impacts.count { it.runningTask },
            schedules = impacts.sumOf { it.schedules },
            keptChildren = impacts.sumOf { it.keptChildren },
            onConfirm = {
                confirmingMany = null
                selecting = false
                selected = emptySet()
                vm.deleteConversations(ids)
            },
            onDismiss = { confirmingMany = null },
        )
    }
    exporting?.let { item ->
        item.id?.let { id -> ExportConversationDialog(id, item.title, onDismiss = { exporting = null }) }
    }
}
}
