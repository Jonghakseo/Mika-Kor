// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.miniapp

import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.capsule.CapsuleLauncher
import com.wangzan101.mika.capsule.LaunchEntry
import com.wangzan101.mika.capsule.LaunchSlot
import com.wangzan101.mika.capsule.launchIcon
import com.wangzan101.mika.chat.ui.ChatCopy
import com.wangzan101.mika.core.miniapp.MiniAppEntry
import com.wangzan101.mika.core.miniapp.MiniAppManifest
import com.wangzan101.mika.core.miniapp.MiniAppStore
import com.wangzan101.mika.core.miniapp.Suggestion
import com.wangzan101.mika.i18n.AppLanguage
import com.wangzan101.mika.miniapp.ui.MiniAppFeedsSheet
import com.wangzan101.mika.miniapp.ui.MiniAppLogSheet
import com.wangzan101.mika.miniapp.ui.MiniAppMenuItem
import com.wangzan101.mika.miniapp.ui.MiniAppScaffold
import com.wangzan101.mika.miniapp.ui.MiniAppVersionsSheet
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.settings.MikaPause
import com.wangzan101.mika.task.TaskService
import com.wangzan101.mika.ui.MainActivity
import com.wangzan101.mika.ui.components.ActionSheet
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.SheetAction
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaRadius
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import com.wangzan101.mika.ui.theme.animationsOff
import com.wangzan101.mika.ui.theme.appearanceDark
import com.wangzan101.mika.ui.theme.systemBarsFor
import com.wangzan101.mika.ui.viewer.FileViewer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The UI of one mini app (design doc §8): the frame is [MiniAppScaffold], inside it a WebView runs the current version's page, and the page uses data through [MiniAppBridge].
 * Each mini app has its own slot in recent tasks (intents are told apart by id); when the mini app is gone, it shows a short notice and closes.
 * Saving a new version, a change of dark/light or accent color, or the render process dying all swap in a new WebView; a data change only tells the page to query again.
 */
class MiniAppActivity : ComponentActivity() {
    private val mini by lazy { MiniApps.get(this) }
    private lateinit var appId: String

    /** Incremented on onResume: on returning to the foreground, the registry is read again (a suggestion may have been drafted in the background). */
    private var resumes by mutableIntStateOf(0)

    private var picking: CompletableDeferred<Uri?>? = null
    private val picker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        picking?.complete(uri)
        picking = null
    }

    // On Android 12 and earlier, apply the language chosen in the app; from 13 the system applies it
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val entry = intent.getStringExtra(EXTRA_APP)?.let(mini.store::entry)
        if (entry == null) {
            gone()
            return
        }
        appId = entry.id
        setTaskDescription(ActivityManager.TaskDescription(entry.name))
        // "Recently used": opening counts as using (each data fetch in the page refreshes it, throttled by the minute, through the port)
        lifecycleScope.launch(Dispatchers.IO) { runCatching { mini.store.update(appId) { it.copy(usedMs = mini.store.clock()) } } }
        setContent {
            val dark = appearanceDark()
            LaunchedEffect(dark) { systemBarsFor(dark) }
            MikaTheme(dark = dark, reduceMotion = animationsOff(this)) {
                Screen(entry, dark)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumes++
    }

    override fun onDestroy() {
        picking?.complete(null)
        super.onDestroy()
    }

    /** Can't open any more (the home screen shortcut or capsule slot is still there, but the mini app has been deleted): say that this mini app no longer exists. */
    private fun gone() {
        Toast.makeText(this, R.string.miniapp_unavailable, Toast.LENGTH_SHORT).show()
        finishAndRemoveTask()
    }

    @Composable
    private fun Screen(first: MiniAppEntry, dark: Boolean) {
        var entry by remember { mutableStateOf(first) }
        val version = mini.changes.collectAsState().value[appId]
        LaunchedEffect(version, resumes) {
            val now = withContext(Dispatchers.IO) { mini.store.entry(appId) }
            if (now == null) gone() else entry = now
        }
        LaunchedEffect(entry.name) { setTaskDescription(ActivityManager.TaskDescription(entry.name)) }
        val paused by MikaPause.get(this).state.collectAsState()
        val look = look()
        MiniAppScaffold(
            title = entry.name,
            paused = paused,
            suggestion = entry.suggestions.firstOrNull(),
            menu = menuItems(entry),
            onBack = ::finish,
            onAsk = { askMika(entry.name) },
            onEdit = ::openIteration,
            onAccept = ::acceptSuggestion,
            onDismiss = { s -> dropSuggestion(s) { entry = it } },
        ) {
            Page(entry.version, dark, look)
        }
        capsulePick?.let { pick ->
            ActionSheet(getString(R.string.miniapp_capsule_pick), pick.actions, onDismiss = { capsulePick = null })
        }
        when (manage) {
            Manage.Feeds -> MiniAppFeedsSheet(appId) { manage = null }
            Manage.Versions -> MiniAppVersionsSheet(appId) { manage = null }
            Manage.Log -> MiniAppLogSheet(appId) { manage = null }
            Manage.Delete -> DeleteDialog(entry.name)
            Manage.Export -> ActionSheet(
                getString(R.string.miniapp_menu_export),
                listOf(
                    // Without data comes first and is the default
                    SheetAction(getString(R.string.miniapp_export_plain), MikaIcons.Share) { export(withData = false) },
                    SheetAction(getString(R.string.miniapp_export_with_data), MikaIcons.Archive) { askExportData() },
                ),
                onDismiss = { if (manage == Manage.Export) manage = null },
            )
            null -> Unit
        }
        exportRows?.let { ExportDataDialog(it) }
    }

    /** Management page opened from the menu (Task 23); one at a time. */
    private enum class Manage { Feeds, Versions, Log, Delete, Export }

    private var manage by mutableStateOf<Manage?>(null)

    /**
     * Top bar menu: data sources, versions, change log (Task 23), export (Task 25), add to home screen, pin to capsule (Task 21), with delete (Task 23) last.
     */
    private fun menuItems(entry: MiniAppEntry): List<MiniAppMenuItem> = listOf(
        MiniAppMenuItem(getString(R.string.miniapp_menu_feeds), MikaIcons.Refresh, "miniapp-menu-feeds") { manage = Manage.Feeds },
        MiniAppMenuItem(getString(R.string.miniapp_menu_versions), MikaIcons.Archive, "miniapp-menu-versions") { manage = Manage.Versions },
        MiniAppMenuItem(getString(R.string.miniapp_menu_log), MikaIcons.Lines, "miniapp-menu-log") { manage = Manage.Log },
        MiniAppMenuItem(getString(R.string.miniapp_menu_export), MikaIcons.Share, "miniapp-menu-export") { manage = Manage.Export },
        MiniAppMenuItem(getString(R.string.miniapp_add_to_home), MikaIcons.Desktop, "miniapp-menu-home") { addToHome(entry) },
        MiniAppMenuItem(getString(R.string.miniapp_pin_capsule), MikaIcons.Pin, "miniapp-menu-capsule") { pinToCapsule(entry) },
        MiniAppMenuItem(getString(R.string.miniapp_menu_delete), MikaIcons.Trash, "miniapp-menu-delete", destructive = true) { manage = Manage.Delete },
    )

    // ---- Delete ----

    /** Asks before deleting (it can't be undone); the buttons can't be tapped while deleting. */
    @Composable
    private fun DeleteDialog(name: String) {
        var deleting by remember { mutableStateOf(false) }
        MikaDialog(
            onDismissRequest = { if (!deleting) manage = null },
            modifier = Modifier.testTag("miniapp-delete"),
            title = { Text(getString(R.string.miniapp_delete_title, name)) },
            text = { Text(getString(R.string.miniapp_delete_body)) },
            confirmButton = {
                TextButton(
                    { if (!deleting) { deleting = true; delete(name) } },
                    Modifier.testTag("miniapp-delete-yes"), enabled = !deleting,
                ) { Text(getString(R.string.miniapp_menu_delete), color = MikaTheme.colors.bad) }
            },
            dismissButton = { TextButton({ manage = null }, enabled = !deleting) { Text(getString(R.string.cancel)) } },
        )
    }

    /** After the user confirms, deletes in the background ([MiniApps.delete]: plans, home screen shortcut, capsule slot, storage), then closes this page and its recent tasks slot. */
    private fun delete(name: String) {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { mini.delete(appId) }.onFailure { Log.w(TAG, "delete $appId", it) }.isSuccess
            }
            manage = null
            if (!ok) {
                Toast.makeText(this@MiniAppActivity, R.string.miniapp_delete_failed, Toast.LENGTH_SHORT).show()
                return@launch
            }
            Toast.makeText(this@MiniAppActivity, getString(R.string.miniapp_deleted, name), Toast.LENGTH_SHORT).show()
            finishAndRemoveTask()
        }
    }

    // ---- Export ----

    /** Total row count stated in the confirmation dialog for exporting with data; not shown when null. */
    private var exportRows by mutableStateOf<Int?>(null)

    private var exporting = false

    /** Before exporting with data, counts the rows in the background first, then asks (the data and the links in it will all be given out). */
    private fun askExportData() {
        manage = null
        lifecycleScope.launch {
            val rows = withContext(Dispatchers.IO) {
                runCatching { MiniAppTransfer.dataRows(this@MiniAppActivity, appId) }.onFailure { Log.w(TAG, "count rows of $appId", it) }.getOrNull()
            }
            if (rows == null) Toast.makeText(this@MiniAppActivity, R.string.miniapp_export_failed, Toast.LENGTH_SHORT).show()
            else exportRows = rows
        }
    }

    @Composable
    private fun ExportDataDialog(rows: Int) {
        MikaDialog(
            onDismissRequest = { exportRows = null },
            modifier = Modifier.testTag("miniapp-export-data"),
            title = { Text(getString(R.string.miniapp_export_data_title)) },
            text = { Text(getString(R.string.miniapp_export_data_body, rows)) },
            confirmButton = {
                TextButton({ exportRows = null; export(withData = true) }, Modifier.testTag("miniapp-export-data-yes")) {
                    Text(getString(R.string.miniapp_export_data_confirm))
                }
            },
            dismissButton = { TextButton({ exportRows = null }) { Text(getString(R.string.cancel)) } },
        )
    }

    /** Packs in the background ([MiniAppTransfer.export]); on success hands it to the system share sheet; when over the limit, says so clearly. */
    private fun export(withData: Boolean) {
        manage = null
        if (exporting) return
        exporting = true
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { MiniAppTransfer.export(this@MiniAppActivity, appId, withData) } }
            exporting = false
            result.onSuccess { uri ->
                // Mika's own "Add mini app" is not listed in the share sheet: the exported file is in Mika's own content provider, which that screen by design does not accept (prevents confused-deputy abuse)
                val self = listOf(ComponentName(this@MiniAppActivity, MiniAppImportActivity::class.java))
                FileViewer.share(this@MiniAppActivity, uri, uri.lastPathSegment.orEmpty(), exclude = self)
            }.onFailure { e ->
                Log.w(TAG, "export $appId", e)
                val text = if (e is MiniAppTransfer.TooLarge) R.string.miniapp_export_too_large else R.string.miniapp_export_failed
                Toast.makeText(this@MiniAppActivity, text, Toast.LENGTH_LONG).show()
            }
        }
    }

    // ---- Add to home screen, pin to capsule ----

    /** "Add to home screen": reads the icon in the background and asks the launcher to add a shortcut; once the launcher accepts the request, it is recorded as added (used to disable it when the mini app is deleted). When the launcher doesn't support it, shows a short notice. */
    private fun addToHome(entry: MiniAppEntry) {
        lifecycleScope.launch {
            val icon = withContext(Dispatchers.IO) { MiniAppShortcuts.icon(mini.store, entry.id) }
            if (!MiniAppShortcuts.pin(this@MiniAppActivity, entry, icon)) {
                Toast.makeText(this@MiniAppActivity, R.string.miniapp_shortcut_failed, Toast.LENGTH_SHORT).show()
                return@launch
            }
            withContext(Dispatchers.IO) { runCatching { mini.store.update(entry.id) { it.copy(shortcut = true) } } }
        }
    }

    /** Which slot "Pin to capsule" replaces: one item for each of the four slots (name and icon the same as in Settings > shortcuts after opening the capsule). */
    private class CapsulePick(val actions: List<SheetAction>)

    private var capsulePick by mutableStateOf<CapsulePick?>(null)

    /**
     * "Pin to capsule": if it is already in the four slots, say so; otherwise list the four slots for the user to pick one to replace with this mini app, the same path as replacing a slot in settings
     * ([CapsuleLauncher.replace], then stored in [FeatureFlags.setCapsuleSlots]), and the capsule follows. Slot names are read in the background.
     */
    private fun pinToCapsule(entry: MiniAppEntry) {
        val flags = FeatureFlags.get(this)
        val mine = LaunchSlot(LaunchEntry.MiniApp, entry.id)
        val slots = flags.capsuleSlots()
        if (mine in slots) {
            Toast.makeText(this, R.string.miniapp_capsule_already, Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            val labels = withContext(Dispatchers.IO) { slotLabels(slots) }
            capsulePick = CapsulePick(slots.mapIndexed { index, slot ->
                SheetAction(labels[index], launchIcon(slot.entry)) {
                    val now = flags.capsuleSlots()
                    // The four slots may have been changed in settings while picking: replace based on the four slots at this moment; if it is already pinned, don't pin it twice
                    if (mine !in now) flags.setCapsuleSlots(CapsuleLauncher.replace(now, index, mine))
                    Toast.makeText(this@MiniAppActivity, R.string.miniapp_capsule_pinned, Toast.LENGTH_SHORT).show()
                }
            })
        }
    }

    /** Name of each of the four slots: saved tasks use the title, mini apps their name (both read from disk, call in the background); when not found, the shortcut's generic name. */
    private fun slotLabels(slots: List<LaunchSlot>): List<String> {
        val app = applicationContext as? MikaApp
        val saved = if (slots.none { it.entry == LaunchEntry.Saved }) emptyList()
        else app?.recommendedTasks?.run {
            ensureLoaded(seed = { ChatCopy.recommendationSeeds() }, retired = { ChatCopy.retiredRecommendationSeeds(applicationContext) })
            tasks.value
        }.orEmpty()
        val names = if (slots.none { it.entry == LaunchEntry.MiniApp }) emptyMap()
        else runCatching { mini.store.list().associate { it.id to it.name } }.getOrDefault(emptyMap())
        return slots.map { slot ->
            when (slot.entry) {
                LaunchEntry.Saved -> saved.firstOrNull { it.id == slot.taskId }?.title
                LaunchEntry.MiniApp -> names[slot.taskId]
                else -> null
            } ?: CapsuleLauncher.label(slot.entry)
        }
    }

    /** Colors, corner radii and fonts (`--mika-*`) the current theme gives the page, and the fixed text in components (`window.mikaStrings`). */
    @Composable
    private fun look(): MiniAppWebSetup.Look {
        val c = MikaTheme.colors
        return remember(c.bg, c.ink, c.accent) {
            MiniAppWebSetup.Look(
                vars = mapOf(
                    "--mika-bg" to css(c.bg),
                    "--mika-fg" to css(c.ink),
                    "--mika-accent" to css(c.accent),
                    "--mika-radius" to "${MikaRadius.Chip.value.toInt()}px",
                    "--mika-font" to "system-ui, sans-serif",
                ),
                strings = STRINGS.mapValues { getString(it.value) },
            )
        }
    }

    @Composable
    private fun Page(version: Int, dark: Boolean, look: MiniAppWebSetup.Look) {
        var generation by remember { mutableIntStateOf(0) }
        val manifest = remember(version) { runCatching { mini.store.manifest(appId) }.onFailure { Log.w(TAG, "manifest of $appId", it) }.getOrNull() }
        if (manifest == null) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(getString(R.string.miniapp_ui_load_failed), style = MikaType.Body, color = MikaTheme.colors.ink2)
            }
            return
        }
        val bg = MikaTheme.colors.bg
        key(version, look, generation) {
            AndroidView(
                factory = { newPage(manifest, dark, look, bg) { generation++ } },
                modifier = Modifier.fillMaxSize(),
                onRelease = { it.release() },
            )
        }
    }

    /**
     * Creates the WebView for a new page. It is built with a dark or light theme context, so prefers-color-scheme in the page follows the app's appearance setting,
     * not the system's (the component library's lines and chart colors pick dark or light by it).
     */
    private fun newPage(manifest: MiniAppManifest, dark: Boolean, look: MiniAppWebSetup.Look, bg: Color, onGone: () -> Unit): PageView {
        val theme = if (dark) android.R.style.Theme_DeviceDefault_NoActionBar else android.R.style.Theme_DeviceDefault_Light_NoActionBar
        val web = PageView(ContextThemeWrapper(this, theme))
        web.setBackgroundColor(bg.toArgb())
        val bridge = MiniAppBridge(
            appId, mini.port, web.scope, post = web::post, ui = screen,
            scriptsAvailable = mini.host::scriptsAvailable, page = web.touch,
        )
        bridge.watch(mini.changes)
        MiniAppWebSetup.install(web, appId, mini.store.uiDir(appId), manifest, bridge, probeMode = false, look = look, onRenderGone = onGone)
        if (BuildConfig.DEBUG) web.webChromeClient = ConsoleToLog(appId)
        web.loadUrl(MiniAppWebSetup.entryUrl(manifest))
        return web
    }

    /**
     * WebView of a mini app page: the bridge's coroutines go with it and are cancelled together when it is torn down.
     * When the user really taps this page it is recorded in [touch] (needed for the page to start ask_mika, see [PageTouch]): finger down, finger up,
     * confirm keys (external keyboard, D-pad), the accessibility service (TalkBack double tap) clicking an element in the page. Page scripts can't fake these.
     */
    private class PageView(context: Context) : WebView(context) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val touch = PageTouch()
        private var released = false
        private var a11y: ClickNoting? = null

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            // Both down and up count: the page's click handler runs after up, and some pages call the bridge already in touchstart or pointerdown
            if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_UP) touch.touched()
            return super.dispatchTouchEvent(event)
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode in CONFIRM_KEYS) touch.touched()
            return super.dispatchKeyEvent(event)
        }

        /** Elements in the page are WebView virtual nodes; accessibility clicks don't go through touch events but through this provider's performAction. */
        override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider? {
            val inner = super.getAccessibilityNodeProvider() ?: return null
            a11y?.takeIf { it.inner === inner }?.let { return it }
            return ClickNoting(inner, touch).also { a11y = it }
        }

        /** Hands the script back to the main thread to run; doesn't run it if already torn down. */
        fun post(script: String) {
            post { if (!released) evaluateJavascript(script, null) }
        }

        fun release() {
            if (released) return
            released = true
            scope.cancel()
            stopLoading()
            destroy()
        }
    }

    /** Passes everything through to the WebView's own provider unchanged, only noting a tap first on an accessibility click. */
    private class ClickNoting(val inner: AccessibilityNodeProvider, private val touch: PageTouch) : AccessibilityNodeProvider() {
        override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? = inner.createAccessibilityNodeInfo(virtualViewId)

        override fun addExtraDataToAccessibilityNodeInfo(virtualViewId: Int, info: AccessibilityNodeInfo, extraDataKey: String, arguments: Bundle?) =
            inner.addExtraDataToAccessibilityNodeInfo(virtualViewId, info, extraDataKey, arguments)

        override fun findAccessibilityNodeInfosByText(text: String, virtualViewId: Int): MutableList<AccessibilityNodeInfo>? =
            inner.findAccessibilityNodeInfosByText(text, virtualViewId)

        override fun findFocus(focus: Int): AccessibilityNodeInfo? = inner.findFocus(focus)

        override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
            if (action == AccessibilityNodeInfo.ACTION_CLICK) touch.touched()
            return inner.performAction(virtualViewId, action, arguments)
        }
    }

    /** In debug builds the page's console output is logged (for checking on real devices); release builds don't log it, since the page may contain user data. */
    private class ConsoleToLog(private val appId: String) : WebChromeClient() {
        override fun onConsoleMessage(m: ConsoleMessage): Boolean {
            Log.i(TAG, "$appId console ${m.messageLevel()}: ${m.message()} (${m.sourceId()}:${m.lineNumber()})")
            return true
        }
    }

    // ---- Top bar and suggestion bar ----

    /** "Ask Mika": opens a new chat in the main UI, with the composer prefilled with "About <name>: ". */
    private fun askMika(name: String) {
        startActivity(
            Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_DRAFT_TEXT, getString(R.string.miniapp_ask_about, name)),
        )
    }

    /** "Edit": opens the bound conversation (if there is none, opens a new one and binds it, §11.2). */
    private fun openIteration() {
        lifecycleScope.launch {
            val conversation = withContext(Dispatchers.IO) { mini.conversationFor(appId) } ?: return@launch gone()
            openConversation(conversation)
        }
    }

    /** "OK" on a suggestion: sends the suggested goal as the user's message in the bound conversation, then opens that conversation; this suggestion is done with. Not sent while paused. */
    private fun acceptSuggestion(s: Suggestion) {
        if (MikaPause.get(this).paused()) return
        lifecycleScope.launch {
            val conversation = withContext(Dispatchers.IO) {
                mini.conversationFor(appId)?.also { removeSuggestion(s) }
            } ?: return@launch gone()
            TaskService.start(this@MiniAppActivity, s.goal, conversation)
            openConversation(conversation)
        }
    }

    /** "No thanks" on a suggestion: deletes this one; the draft time (drafted) is left as is, so the same signal isn't drafted again within 7 days. */
    private fun dropSuggestion(s: Suggestion, shown: (MiniAppEntry) -> Unit) {
        lifecycleScope.launch {
            val now = withContext(Dispatchers.IO) {
                removeSuggestion(s)
                mini.store.entry(appId)
            } ?: return@launch gone()
            shown(now)
        }
    }

    private fun removeSuggestion(s: Suggestion) {
        runCatching { mini.store.update(appId) { e -> e.copy(suggestions = e.suggestions.filterNot { it.id == s.id }) } }
    }

    private fun openConversation(id: String) {
        startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_CONVERSATION, id))
    }

    // ---- What the page needs the UI to do ----

    private val screen = object : MiniAppBridge.Ui {
        override suspend fun toast(text: String) = withContext(Dispatchers.Main) {
            Toast.makeText(this@MiniAppActivity, text.take(MAX_TOAST), Toast.LENGTH_SHORT).show()
        }

        override suspend fun shareText(text: String) = withContext(Dispatchers.Main) {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            try {
                startActivity(Intent.createChooser(send, null))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this@MiniAppActivity, R.string.viewer_no_share_app, Toast.LENGTH_SHORT).show()
            }
        }

        override suspend fun shareFile(path: String) {
            val file = dataFile(path)
            val uri = withContext(Dispatchers.IO) { MiniAppFilesProvider.copy(this@MiniAppActivity, file) }
            withContext(Dispatchers.Main) { FileViewer.share(this@MiniAppActivity, uri, file.name) }
        }

        override suspend fun openFile(path: String, asText: Boolean) {
            val file = dataFile(path)
            // Content that runs things, such as web pages and SVG, is renamed to .txt, so the viewer shows it only as text and it isn't handed to a web view or another app
            val name = if (asText) "${file.name}.txt" else file.name
            val uri = withContext(Dispatchers.IO) { MiniAppFilesProvider.copy(this@MiniAppActivity, file, name) }
            withContext(Dispatchers.Main) { FileViewer.open(this@MiniAppActivity, uri, name) }
        }

        override suspend fun head(path: String): ByteArray = withContext(Dispatchers.IO) {
            val file = dataFile(path)
            if (!file.isFile) return@withContext ByteArray(0)
            file.inputStream().use { input ->
                val buf = ByteArray(MiniAppBridge.ACTIVE_SNIFF)
                var n = 0
                while (n < buf.size) {
                    val r = input.read(buf, n, buf.size - n)
                    if (r < 0) break
                    n += r
                }
                buf.copyOf(n)
            }
        }

        override suspend fun pickFile(accept: String?): String? {
            val wait = withContext(Dispatchers.Main) {
                picking?.complete(null)
                CompletableDeferred<Uri?>().also {
                    picking = it
                    picker.launch(accept?.takeIf { a -> '/' in a } ?: "*/*")
                }
            }
            val uri = wait.await() ?: return null
            return withContext(Dispatchers.IO) { keepPicked(uri) }
        }
    }

    private fun dataFile(path: String): File = mini.store.filesDir(appId).resolve(path)

    /** Copies the file the user picked into data/files/, named by time plus the original name (only safe characters kept); returns the relative path. Files that are too large are rejected. */
    private fun keepPicked(uri: Uri): String {
        val display = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }.orEmpty()
        val safe = display.replace(UNSAFE, "_").trim('.', '_').takeLast(MAX_NAME).ifEmpty { "file" }
        val rel = "${System.currentTimeMillis()}-$safe"
        MiniAppStore.pathIssue(rel)?.let { error("bad file name: $it") }
        val out = mini.store.filesDir(appId).apply { mkdirs() }.resolve(rel)
        val input = contentResolver.openInputStream(uri) ?: error("cannot read the chosen file")
        try {
            input.use { src ->
                out.outputStream().use { dst ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = src.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_PICK_BYTES) error("the file is larger than ${MAX_PICK_BYTES / (1024 * 1024)} MB")
                        dst.write(buf, 0, n)
                    }
                }
            }
        } catch (e: Exception) {
            out.delete()
            throw e
        }
        return rel
    }

    companion object {
        private const val TAG = "MiniAppActivity"
        const val EXTRA_APP = "app"
        private const val MAX_TOAST = 200
        private const val MAX_NAME = 80
        private const val MAX_PICK_BYTES = 50L * 1024 * 1024
        private val UNSAFE = Regex("[^A-Za-z0-9_.-]")

        /** Keys that count as "a tap" on the page: Enter, Space, D-pad center. */
        private val CONFIRM_KEYS = setOf(
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_DPAD_CENTER,
        )

        /** Component library FALLBACK keys -> string resources; in the page it is `window.mikaStrings`. */
        internal val STRINGS = mapOf(
            "submit" to R.string.miniapp_ui_submit,
            "saved" to R.string.miniapp_ui_saved,
            "delete" to R.string.miniapp_ui_delete,
            "confirmDelete" to R.string.miniapp_ui_confirm_delete,
            "deleted" to R.string.miniapp_ui_deleted,
            "undo" to R.string.miniapp_ui_undo,
            "undone" to R.string.miniapp_ui_undone,
            "empty" to R.string.miniapp_ui_empty,
            "byMika" to R.string.miniapp_ui_by_mika,
            "auto" to R.string.miniapp_ui_auto,
            "imported" to R.string.miniapp_ui_imported,
            "asked" to R.string.miniapp_ui_asked,
            "loadFailed" to R.string.miniapp_ui_load_failed,
            "failed" to R.string.miniapp_ui_failed,
            "chooseFile" to R.string.miniapp_ui_choose_file,
            "other" to R.string.miniapp_ui_other,
            "prevMonth" to R.string.miniapp_ui_prev_month,
            "nextMonth" to R.string.miniapp_ui_next_month,
            "done" to R.string.miniapp_ui_done,
            "cannotRun" to R.string.miniapp_ui_cannot_run,
            "needsTap" to R.string.miniapp_ui_needs_tap,
            "busy" to R.string.miniapp_ui_busy,
            "aiTimeout" to R.string.miniapp_ui_ai_timeout,
        )

        /**
         * Opens the mini app [appId]; one recent tasks slot per mini app. When the system looks for an existing document task (intoExisting), it compares data,
         * not identifier, so data is distinct per mini app; see [documentData].
         */
        fun intent(context: Context, appId: String): Intent =
            Intent(context, MiniAppActivity::class.java).setData(Uri.parse(documentData(appId)))
                .putExtra(EXTRA_APP, appId).setIdentifier("miniapp:$appId")

        /** The data of the mini app UI intent: one per mini app and the same every time, so the system uses it to put it back into its own recent tasks slot. */
        internal fun documentData(appId: String): String = "mika-miniapp://app/$appId"

        /**
         * Opens [appId] from an entry point (list page, conversation card, capsule): starts a new task when not opened from within the UI (the capsule is in a service).
         * When the mini app is gone, the UI itself shows a notice and closes.
         */
        fun open(context: Context, appId: String) {
            val intent = intent(context, appId)
            if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }.onFailure { Log.w(TAG, "open $appId", it) }
        }

        /** Writes a color as `#rrggbb` or `rgba(…)` that CSS recognizes. */
        internal fun css(c: Color): String {
            val argb = c.toArgb()
            val r = (argb shr 16) and 0xff
            val g = (argb shr 8) and 0xff
            val b = argb and 0xff
            val a = (argb ushr 24) and 0xff
            return if (a == 0xff) "#%02x%02x%02x".format(r, g, b) else "rgba($r, $g, $b, ${"%.3f".format(java.util.Locale.ROOT, a / 255f)})"
        }
    }
}
