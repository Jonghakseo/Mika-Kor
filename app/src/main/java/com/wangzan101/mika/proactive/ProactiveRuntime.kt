// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.proactive

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.text.format.DateUtils
import android.util.Log
import com.wangzan101.mika.R
import com.wangzan101.mika.core.proactive.CatchUp
import com.wangzan101.mika.device.MainScreen
import com.wangzan101.mika.core.proactive.GrantResult
import com.wangzan101.mika.core.proactive.ListenerGrant
import com.wangzan101.mika.core.proactive.LiveUpdates
import com.wangzan101.mika.core.proactive.NoticeDedup
import com.wangzan101.mika.core.proactive.NoticeFilter
import com.wangzan101.mika.core.proactive.NoticeHints
import com.wangzan101.mika.core.proactive.NoticeInbox
import com.wangzan101.mika.core.proactive.LearnLevel
import com.wangzan101.mika.core.proactive.SourceTier
import com.wangzan101.mika.core.proactive.NoticeRecord
import com.wangzan101.mika.core.proactive.NoticeShapes
import com.wangzan101.mika.core.proactive.NoticeView
import com.wangzan101.mika.core.proactive.NoticeSource
import com.wangzan101.mika.core.proactive.NoticeTalk
import com.wangzan101.mika.core.proactive.TriageConsent
import com.wangzan101.mika.core.proactive.TriageTarget
import com.wangzan101.mika.core.device.shell.ShellCommandRunner
import com.wangzan101.mika.i18n.AppLanguage
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.settings.KeystoreKeyCipher
import com.wangzan101.mika.settings.ui.classifierLanguage
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Proactive (entry point on the settings home page, off by default): reads notifications from the apps the user chose, filters and dedups them, and puts them in an in-memory inbox.
 * After the user approves which provider and which model notification text goes to (a light one, not the main model): [TriageRunner] judges them per app in batches as ignore, note, or
 * worth a look, with results kept only in memory; [LearnRunner] learns topics, contacts and the digests at each level from them, stored encrypted on this phone. If not approved, or if the provider
 * and model actually to be used differ from the approved ones, nothing is sent.
 *
 * Nothing is read while the screen is off or locked: on seeing it locked, record the time and ask the system to unbind the listener; after unlock, ask the system to rebind, and on connect catch up what was posted after locking and is still in the shade.
 * If a rebind was requested but it didn't connect (the system itself hadn't bound the listener, so the request has no effect on it), have the system register it again, see [ListenerReconnect].
 * The lock state is watched by [ProactiveLockWatch]: broadcasts are only taken as "time to look again", and the state is read from the system each time; with the screen off nothing runs on a timer, so the phone isn't woken for this feature.
 * All processing happens on one serial coroutine; system callbacks only hand the work over to it.
 */
class ProactiveRuntime(
    context: Context,
    private val flags: FeatureFlags,
    val allowed: NoticeAllowStore,
    /** What "App access" looks like at this moment; while it can't be read, Proactive stops entirely (see [AppGate]). */
    private val access: () -> AppGate,
    /** Emits once whenever "App access" changes (gives the current value first on collect): after an app is disabled, what was already accepted from it is removed too; when it becomes readable again after being unreadable, look at everything again. */
    private val accessChanges: Flow<AppGate>,
    /** The shell command channel used by "Let Mika's helper grant it"; only obtained when the user taps the button, so phone capabilities aren't touched while the feature is off. */
    private val shellRunner: () -> ShellCommandRunner,
    /** The model, usage and "a task is running" that triage needs; not touched while triage is off. */
    private val triageHooks: TriageHooks,
    /**
     * Something else (the mini app notification data source) needs the listener connected right now: when true, this does not ask the system to unbind (which it otherwise would while the feature is off or the screen is locked),
     * and only keeps not reading as before: nothing is accepted while off; while locked, skip, and catch up after unlock. See [com.wangzan101.mika.miniapp.NoticeFeedListener].
     */
    private val keepBound: () -> Boolean = { false },
) {
    private val app = context.applicationContext
    private val prefs = ProactivePrefs(app.getSharedPreferences(ProactivePrefs.FILE, Context.MODE_PRIVATE))
    // Apps set to "Not read" last time whose list file wasn't written: carry that out first, before anything else (no step below reads the list before this)
    init { AllowEdits.replay(allowed, prefs) }
    private val mainScreen = MainScreen(app)
    private val keyguard = app.getSystemService(KeyguardManager::class.java)
    private val component = ComponentName(app, NoticeListenerService::class.java)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val lock = ProactiveLockWatch({ ProactiveLockWatch.Reading(mainScreen.on, keyguard.isKeyguardLocked) }, scope)

    val inbox = NoticeInbox()
    private val dedup: NoticeDedup = NoticeDedup.decode(prefs.dedup)
    /** Status displays that an app reposts over and over (navigation announcements and the like) are not accepted once recognized; kept only in memory. */
    private val live = LiveUpdates()
    private val policy = ProactiveLockPolicy(prefs.lastLockedAtMs)

    private val _enabled = MutableStateFlow(false)
    /** The main switch (available on this version and turned on). Triage and digests look only at it and [consent]. */
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    private val _consent = MutableStateFlow(prefs.consent)
    /** The provider and model the user approved sending notification text to (shared by triage and digests); without it nothing is sent. */
    val consent: StateFlow<TriageConsent?> = _consent.asStateFlow()
    private val _triageLimit = MutableStateFlow(flags.proactiveDailyTokenBudget())
    /** Proactive's daily token limit. */
    val triageLimit: StateFlow<Long> = _triageLimit.asStateFlow()
    /** Shared by triage and digests: Proactive sends only one background request at a time. */
    private val requests = RequestSlot()
    private val triage = TriageRunner(
        inbox, triageHooks,
        on = { _enabled.value },
        consent = { _consent.value },
        budgetLimit = flags::proactiveDailyTokenBudget,
        language = ::triageLanguage,
        log = { Log.i(TAG, it) },
        surfaceCap = { _learnLevel.value.surfaceCap },
        suspended = { !access().known },
        slot = requests,
    )
    val triageState = triage.state

    private val _learnOptOut = MutableStateFlow(prefs.learnOptOut)
    /** Apps whose source level is "Low": their notifications are read, but not digested. */
    val learnOptOut: StateFlow<Set<String>> = _learnOptOut.asStateFlow()
    private val _learnSensitive = MutableStateFlow(prefs.learnSensitive)
    /** The "Sensitive inferences" switch; off by default. */
    val learnSensitive: StateFlow<Boolean> = _learnSensitive.asStateFlow()
    private val _learnLevel = MutableStateFlow(LearnLevel.ofWire(prefs.learnLevel))
    /** How far Mika goes (defaults to the most cautious level). */
    val learnLevel: StateFlow<LearnLevel> = _learnLevel.asStateFlow()
    private val _learnHigh = MutableStateFlow(prefs.learnHigh)
    /** Apps whose source level is set to "High". */
    val learnHigh: StateFlow<Set<String>> = _learnHigh.asStateFlow()
    private val _learnDigest = MutableStateFlow(prefs.learnDigest)
    /** The "Daily digest" switch (off by default): while on, notification text is stored encrypted on this phone, for at most two days. */
    val learnDigest: StateFlow<Boolean> = _learnDigest.asStateFlow()
    private val learn = LearnRunner(
        triageHooks,
        on = { _enabled.value },
        consent = { _consent.value },
        budgetLimit = flags::proactiveDailyTokenBudget,
        language = ::triageLanguage,
        eligible = { pkg -> BlockedApps.learnEligible(pkg, allowed.current(), _learnOptOut.value, access().blocked) },
        suspended = { !access().known },
        slot = requests,
        sensitive = { _learnSensitive.value },
        store = TopicPoolFile(app.filesDir, KeystoreKeyCipher(TopicPoolFile.KEY_ALIAS)),
        digest = { _learnDigest.value },
        journalStore = NoticeJournalFile(app.filesDir, KeystoreKeyCipher(NoticeJournalFile.KEY_ALIAS)),
        digestStore = DigestFile(app.filesDir, KeystoreKeyCipher(DigestFile.KEY_ALIAS)),
        appLabel = { com.wangzan101.mika.task.ConfirmationNotifier.appLabel(app, it) },
        contactStore = ContactPoolFile(app.filesDir, KeystoreKeyCipher(ContactPoolFile.KEY_ALIAS)),
        purges = prefs,
        log = { Log.i(TAG, it) },
    )
    val learnState = learn.state
    val learnTopics = learn.topics
    val learnTopicsBlocked = learn.topicsBlocked
    val learnDigestRemoved = learn.digestRemoved
    val learnDigestRemovedDays = learn.digestRemovedDays
    val learnContactsView = learn.contactsView
    /** The lines gathered by the daily digest (segment digests). */
    val learnDigestNotes = learn.digestNotes
    /** The daily digest of each day, newest first. */
    val learnDigestDays = learn.digestDays
    val learnDigestWeeks = learn.digestWeeks
    val learnDigestMonths = learn.digestMonths

    @Volatile private var service: NoticeListenerService? = null

    /** The notifications currently in the notification shade (for phone_data_read kind=notifications); null when the listener service isn't connected. */
    fun activeNotifications(): Array<StatusBarNotification>? = service?.let { runCatching { it.activeNotifications }.getOrNull() }
    private val connected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = connected.asStateFlow()

    init {
        // While Proactive was off, the notification data source may already have connected the listener, and the runtime is only built later (when Proactive is turned on):
        // take over the connected one as it is: for a listener that is already bound, a rebind request does nothing and no further connected callback will come
        NoticeListenerService.current?.let {
            service = it
            connected.value = true
        }
    }

    /** Whether the "App access" settings can be read (for the status card on the settings page; accurate even when not watching). While they can't be read, Proactive stops entirely. */
    val accessKnown: Flow<Boolean> = accessChanges.map { it.known }.distinctUntilChanged()
    fun accessKnownNow(): Boolean = access().known
    /** The watch that exists only while running (feature on, and not during "Quit Mika completely"): lock-screen broadcasts and state collection. */
    private var watching: Job? = null
    private var receiver: BroadcastReceiver? = null
    /** When the main screen turns off while another display group is awake, there is no SCREEN_OFF: make up for it by watching the main screen's own state changes. */
    private var unwatchMain: (() -> Unit)? = null
    /** The one-off check, after a rebind was requested, of whether it connected (see [reconnectLater]). */
    private var reconnecting: Job? = null

    /** The main switch: its entry point is on the settings home page, visible and possible to turn off on every version. */
    private fun wanted(): Boolean = flags.proactive()

    /**
     * Called once while the feature is on, when the process starts or when the user comes back from "Quit Mika completely" (MikaApp only calls it when the switch is on).
     * When [paused] is true (during Quit Mika completely), only align the component state with the switch, without starting to watch.
     */
    fun start(paused: Boolean) {
        val on = wanted()
        _enabled.value = on
        if (on) enableComponent()
        if (on && !paused) scope.launch { begin() }
    }

    /**
     * Called on "Quit Mika completely": stop watching and ask the system to unbind, leaving the switch and the allowlist untouched. If the system later starts the process for another service
     * and binds the listener again, [onConnected] sees it is not watching and unbinds again; when the user opens Mika again, [start] resumes.
     */
    fun pause() {
        scope.launch {
            end()
            unbind()
        }
    }

    /**
     * The main switch on the settings page: the only entry point that changes the switch. When turning on, [target] is the provider and model shown to the user in the confirmation dialog, and approval is recorded against it
     * (null when no model is configured: start receiving without sending anything, and confirm on the page once a model is configured). Turning off clears the approval too: turning on again needs a new confirmation.
     * Turning off does not delete what was already digested (topics, contacts, digests at each level): the user clears those; notification text and unprocessed in-memory items are cleared.
     */
    fun setEnabled(on: Boolean, target: TriageTarget? = null) {
        flags.setProactive(on)
        setConsent(TriageConsent.afterSwitch(on, target, _consent.value))
        _enabled.value = on
        scope.launch {
            if (on) {
                // Accept none of the backlog already in the notification shade before turning on
                prefs.enabledAtMs = System.currentTimeMillis()
                enableComponent()
                begin()
            } else {
                // Turning off only asks the system to unbind, without disabling the component: on a real device (Android 16), as soon as the component is disabled the system revokes notification access,
                // and turning on again requires the user to grant it again. After unbinding the system no longer delivers notifications; when the system rebinds it after a process restart, [onConnected] unbinds again.
                end()
                unbind()
                inbox.clear()
                triage.clear()
                learn.clear()
                dedup.clear()
                live.clear()
                prefs.clearDedup()
            }
        }
    }

    /**
     * Whether the system settings grant Mika notification access. Ask the notification service itself, not the `enabled_notification_listeners` setting:
     * on a real device that setting still holds the old value after access is revoked.
     */
    fun authorized(): Boolean = runCatching {
        app.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(component)
    }.getOrDefault(false)

    private val granting = Mutex()

    /**
     * Called after the user taps "Let Mika's helper grant it" on the Proactive page and confirms: grants the listener notification access as the shell, via the built-in helper (or a paired connection).
     * Triggered only by the user, never automatically in the background; it runs to completion even if the user leaves the page (once the grant takes effect, a rebind is needed). Only one runs at a time (later ones queue; if already authorized when their turn comes, they count as success).
     * Once in effect, ask the system to rebind the same way as on unlock, without leaving the page. The log records only the result category and truncated command output, no notification content.
     */
    suspend fun grantViaHelper(): GrantResult = execScope.async { granting.withLock { grantLocked() } }.await()

    private suspend fun grantLocked(): GrantResult {
        val command = ListenerGrant.command(component.packageName, component.className)
        val r = ListenerGrant.run(
            command,
            // Calls on the command channel block and ignore cancellation: run them in a separate coroutine, so a timeout only gives up waiting, without waiting for the call to return
            exec = { cmd -> execScope.async { shellRunner().exec(cmd) }.await() },
            authorized = ::authorized,
            ensureEnabled = ::enableComponent,
            onGranted = { scope.launch { if (watching != null && !connected.value) run(listOf(ProactiveLockPolicy.Action.Rebind)) } },
        )
        when (r) {
            is GrantResult.Refused -> Log.i(TAG, "helper grant refused: ${r.output}")
            else -> Log.i(TAG, "helper grant: ${r.javaClass.simpleName}")
        }
        return r
    }

    private val execScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // ---- Triage ----

    /** The provider and model triage would actually use; null if no model is configured. Only fetched by this page while Proactive is on. */
    fun triageTarget(): TriageTarget? = triageHooks.target()

    /**
     * The user approved sending notifications to [target] in the confirmation dialog (main switch on but never approved, or after the provider or model changed): record the approval against it,
     * and triage and digests continue.
     */
    fun confirmModel(target: TriageTarget) {
        setConsent(TriageConsent.of(target))
        scope.launch { triage.poke(); learn.poke() }
    }

    private fun setConsent(consent: TriageConsent?) {
        prefs.consent = consent
        _consent.value = consent
    }

    /**
     * Whether this app's notifications are read and, if so, at which level: [tier] null means not read (removed from the list, level reset too); otherwise it is added to the list and set to this level.
     * When set to not read, or to "Low", its accepted events, stored text and lines in digests at each level based on it are all removed, even while the main switch is off.
     *
     * Returns whether the list was saved. If not saved (storage full and the like): an app to be added to the list is not added, and the level and stored data are left untouched;
     * "Not read" still takes effect and what should be deleted is still deleted (that is what the user asked for, regardless of whether the file was written), and it is recorded to be redone after a restart. The page uses this to prompt a retry.
     */
    fun setAppReading(packageName: String, tier: SourceTier?): Boolean {
        val saved = AllowEdits.set(allowed, prefs, packageName, tier != null)
        if (!saved && tier != null) return false
        storeTier(packageName, tier ?: SourceTier.Mid)
        scope.launch { if (tier == null || tier == SourceTier.Low) learn.forgetApps(setOf(packageName)) else learn.poke() }
        return saved
    }

    /** The "Sensitive inferences" switch; when turning it off with [deleteExisting] true, delete the stored sensitive topics (otherwise keep them, but add no more). */
    fun setLearnSensitive(on: Boolean, deleteExisting: Boolean = false) {
        prefs.learnSensitive = on
        _learnSensitive.value = on
        scope.launch { if (!on && deleteExisting) learn.deleteSensitive() }
    }

    /**
     * The "from notifications" section to include in this task (the daily digest, and what qualifies from what Mika knows about the user); null when Proactive or digests are off, at the most cautious level,
     * or when nothing qualifies. Reads what was gathered, without calling a model; read on the serial coroutine.
     */
    suspend fun observedForTasks(): String? {
        if (!FeatureFlags.get(app).proactive()) return null
        // A task start must not be held up by Proactive's serial coroutine: if it is busy (reading or writing files), wait briefly, and if that runs out, leave the section out this time
        return kotlinx.coroutines.withTimeoutOrNull(OBSERVED_WAIT_MS) { scope.async { learn.observed(_learnLevel.value, ::learnTier) }.await() }
    }

    /**
     * The source a task uses to read the last two days of notifications (the notices_read tool). If any of Proactive, digests or "Daily digest" is off, or How far Mika goes is at the most cautious level: null,
     * and the tool does not appear. At read time, filter again by the switches and level at that moment (the user may have changed settings while the task was running).
     */
    fun noticeSource(): NoticeSource? {
        if (!tasksMayReadNotices(_enabled.value && FeatureFlags.get(app).proactive(), _learnDigest.value, _learnLevel.value)) return null
        return object : NoticeSource {
            override val zone: java.time.ZoneId get() = java.time.ZoneId.systemDefault()
            override fun appLabel(packageName: String) = com.wangzan101.mika.task.ConfirmationNotifier.appLabel(app, packageName)
            // Waited too long, the stored copy can't be read, or turned off while the task was running: null, and the tool reports it can't be read (not "nothing received")
            override suspend fun read(fromMs: Long, toMs: Long): NoticeView? =
                kotlinx.coroutines.withTimeoutOrNull(NOTICES_WAIT_MS) {
                    scope.async { learn.notices(fromMs, toMs, _learnLevel.value, ::learnTier) }.await()
                }
            override suspend fun digests(level: com.wangzan101.mika.core.proactive.DigestLevel): com.wangzan101.mika.core.proactive.DigestsView? =
                kotlinx.coroutines.withTimeoutOrNull(NOTICES_WAIT_MS) {
                    scope.async { learn.digests(level, _learnLevel.value, ::learnTier) }.await()
                }
        }
    }

    /** How far Mika goes: only swaps a set of thresholds; what was already gathered is left alone. */
    fun setLearnLevel(level: LearnLevel) {
        prefs.learnLevel = level.wire
        _learnLevel.value = level
    }

    /** This app's source level: Low if it is in "don't digest from it", High if it was raised, Medium otherwise. */
    fun learnTier(packageName: String): SourceTier = when (packageName) {
        in _learnOptOut.value -> SourceTier.Low
        in _learnHigh.value -> SourceTier.High
        else -> SourceTier.Mid
    }

    /** Record the level (update the state flows first, then do the work on the serial coroutine: it reads the updated values). */
    private fun storeTier(packageName: String, tier: SourceTier) {
        val high = if (tier == SourceTier.High) _learnHigh.value + packageName else _learnHigh.value - packageName
        prefs.learnHigh = high
        _learnHigh.value = high
        val low = if (tier == SourceTier.Low) _learnOptOut.value + packageName else _learnOptOut.value - packageName
        prefs.learnOptOut = low
        _learnOptOut.value = low
    }

    /** The "Daily digest" switch; turning it off also deletes the stored notification text (lines already digested and the digests at each level stay); done on the serial coroutine. */
    fun setLearnDigest(on: Boolean) {
        prefs.learnDigest = on
        _learnDigest.value = on
        scope.launch { learn.poke() }
    }

    /** Actions on the digest page (reading the topic pool, deleting topics and the like) are handed to the serial coroutine. */
    internal fun onLearn(block: LearnRunner.() -> Unit) {
        scope.launch { learn.block() }
    }

    /** For the page: which notifications a segment digest line was written from. Waiting too long (the serial coroutine busy reading or writing files) counts as can't be read. */
    internal suspend fun learnRaw(note: com.wangzan101.mika.core.proactive.DigestNote): RawNotices =
        kotlinx.coroutines.withTimeoutOrNull(NOTICES_WAIT_MS) { scope.async { learn.rawFor(note) }.await() } ?: RawNotices.Unavailable

    fun retryTriage() {
        scope.launch { triage.retryFailed() }
    }

    fun setTriageBudget(limit: Long) {
        flags.setProactiveDailyTokenBudget(limit)
        _triageLimit.value = flags.proactiveDailyTokenBudget()
        scope.launch { triage.budgetChanged(); learn.budgetChanged() }
    }

    /** The tokens and requests Proactive has used today. */
    fun triageUsage(): Pair<Long, Long> = triageHooks.tokensToday() to triageHooks.callsToday()

    fun usageVersion(): StateFlow<Long> = triageHooks.usageVersion()

    /** Reasons are written in the UI language (the same approach as app categorization). */
    private fun triageLanguage(): String {
        val tag = runCatching { AppLanguage.current(app).tag }.getOrNull()
        val locale = tag?.let(java.util.Locale::forLanguageTag) ?: app.resources.configuration.locales[0]
        return classifierLanguage(locale)
    }

    // ---- Callbacks forwarded from the service ----

    internal fun onConnected(s: NoticeListenerService) = scope.launch {
        service = s
        connected.value = true
        if (watching == null) {
            // The feature is off, or the system started us during Quit Mika completely: don't read, ask the system to unbind
            unbind()
            return@launch
        }
        run(policy.connected(readLocked(), System.currentTimeMillis()))
    }

    internal fun onDisconnected(s: NoticeListenerService) = scope.launch {
        if (service === s) {
            service = null
            connected.value = false
        }
    }

    internal fun onPosted(sbn: StatusBarNotification) = scope.launch {
        if (watching == null) return@launch
        if (readLocked()) {
            run(policy.ignoredWhileLocked(sbn.postTime, connected.value))
            return@launch
        }
        ingest(sbn)
    }

    internal fun onSeen(key: String, reason: Int) = scope.launch {
        hintBoard.dismissed(key)
        inbox.remove(key)
        learn.removed(key, reason)
        // The user dealt with this one: the next one with the same key counts from scratch, not as "the same one being reposted" (see [LiveUpdates.ended])
        live.ended(key)
    }

    // ---- Internal ----

    private fun begin() {
        if (watching != null) return
        val r = object : BroadcastReceiver() {
            // Broadcasts arrive on the main thread: hand them to the serial coroutine to read, so they don't run concurrently with polling and [readLocked]
            override fun onReceive(context: Context, intent: Intent) {
                scope.launch { lock.refresh() }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            app.registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            app.registerReceiver(r, filter)
        }
        receiver = r
        unwatchMain = mainScreen.watch { scope.launch { lock.refresh() } }
        lock.start()
        var handled = lock.locked.value
        run(policy.start(handled, connected.value))
        watching = scope.launch {
            // Only handle values that differ from the last one: changes after watching starts but before collecting begins are not missed either
            launch { lock.locked.collect { locked ->
                if (locked == handled) return@collect
                handled = locked
                run(if (locked) policy.locked(System.currentTimeMillis(), connected.value) else policy.unlocked(connected.value))
            } }
            // For an unchecked app, its accepted records are removed too
            launch {
                allowed.state.collect { set ->
                    inbox.removePackages { it in set }
                    // The triage batch being sent for an unchecked app is canceled too (same as disabling it in "App access")
                    triage.dropApps { it in set }
                    learn.poke()
                }
            }
            // For apps disabled in "App access", their accepted records, pending triage and pending digests are removed too, and in-flight requests are canceled.
            // When that setting can't be read, nothing is deleted (it isn't known which are disabled); triage and digests are only made to look again: they stop in-flight requests and wait
            launch { accessChanges.collect { gate -> BlockedApps.accessChanged(gate, inbox, triage, learn) } }
            // Triage runs only while watching; the lock state is the same one the watch uses
            launch { triage.watch(lock.locked) { readLocked() } }
            launch { learn.watch(lock.locked) { readLocked() } }
        }
    }

    private fun end() {
        reconnecting?.cancel()
        reconnecting = null
        watching?.cancel()
        watching = null
        lock.stop()
        receiver?.let { runCatching { app.unregisterReceiver(it) } }
        receiver = null
        unwatchMain?.invoke()
        unwatchMain = null
    }

    private fun readLocked(): Boolean {
        lock.refresh()
        return lock.locked.value
    }

    private fun run(actions: List<ProactiveLockPolicy.Action>) {
        for (a in actions) when (a) {
            is ProactiveLockPolicy.Action.PersistLockedAt -> prefs.lastLockedAtMs = a.atMs
            ProactiveLockPolicy.Action.Unbind -> unbind()
            ProactiveLockPolicy.Action.Rebind -> {
                runCatching { NotificationListenerService.requestRebind(component) }
                    .onFailure { Log.i(TAG, "rebind refused: ${it.javaClass.simpleName}") }
                reconnectLater()
            }
            ProactiveLockPolicy.Action.CatchUp -> catchUp()
        }
    }

    /**
     * A while after requesting a rebind, check again: if still not connected, most likely the system itself hadn't bound it (see [ListenerReconnect]) and the request has no effect on it,
     * so switch to unbinding by component name first and then rebinding. Each rebind request gets only this one follow-up; if that fails too, wait for the next unlock or for Mika to be opened.
     */
    private fun reconnectLater() {
        reconnecting?.cancel()
        reconnecting = scope.launch {
            delay(ListenerReconnect.WAIT_MS)
            val step = ListenerReconnect.next(watching != null, readLocked(), connected.value, authorized(), Build.VERSION.SDK_INT)
            // The second condition is the same as the one in [ListenerReconnect.next]; it is repeated here only so the compile-time version check can see it
            if (step != ListenerReconnect.Step.Reregister || Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return@launch
            runCatching {
                NotificationListenerService.requestUnbind(component)
                NotificationListenerService.requestRebind(component)
            }.onSuccess { Log.i(TAG, "listener not bound after rebind, asked the system to register it again") }
                .onFailure { Log.i(TAG, "re-register refused: ${it.javaClass.simpleName}") }
        }
    }

    /**
     * Once the unbind request is sent the system delivers no more callbacks, and the disconnect callback may arrive late: treat it as disconnected as soon as the request is sent,
     * so that an unlock in the meantime isn't taken as "still connected" and the rebind skipped.
     * When something else needs the listener connected ([keepBound]), don't unbind: it is still connected, [connected] truthfully stays as it is, and on unlock it catches up directly as "still connected".
     */
    private fun unbind() {
        if (runCatching(keepBound).getOrDefault(false)) return
        val s = service ?: return
        if (s.unbindQuietly()) {
            service = null
            connected.value = false
        }
    }

    private fun catchUp() {
        // Listener not connected, or the notification shade can't be read: this catch-up didn't happen and is still owed (retry on the next unlock, connect, or new notification)
        val s = service ?: return
        val active = s.activeOrNull() ?: return Unit.also { Log.i(TAG, "catch-up read failed, still owed") }
        // The notification shade was read: first reconcile it with the inbox. The listener was unbound while locked, and notifications dealt with, withdrawn or timed out got no callback;
        // without reconciling, they would stay in the inbox and in the notice count forever, and opening would still write a notice about something long gone.
        // Reconcile against all keys in the shade (not just those of the apps we read); what is removed this way doesn't count as the user "opening" or "dismissing" it, and is not recorded for digests
        try {
            val dropped = inbox.retainKeys(active.mapNotNullTo(HashSet()) { it.key })
            if (dropped > 0) Log.i(TAG, "catch-up dropped $dropped records no longer in the shade")
            val records = active.mapNotNull { sbn -> gatedRecord(sbn) }
            // Leave a few seconds before the lock time: callbacks that were queued before unbinding and dropped by the system can also be caught up; duplicates are blocked by dedup
            CatchUp.select(records, prefs.enabledAtMs, policy.lockedAtMs - CATCH_UP_SLACK_MS).forEach(::admit)
        } finally {
            // What is owed is "read the notification shade once": once it was read, it is paid. An error while accepting one entry must not keep it owed forever (retried on every new notification, getting stuck on the same entry each time)
            policy.caughtUp()
        }
    }

    /** [sbn] arrived while not locked (the caller already checked the lock state). */
    private fun ingest(sbn: StatusBarNotification) {
        try {
            val r = gatedRecord(sbn) ?: return
            // Real-time notifications also respect "nothing from before turning on" (the system occasionally reposts old notifications)
            if (r.postedAtMs > prefs.enabledAtMs) admit(r)
        } finally {
            // The previous catch-up failed to read and is still owed: while a notification is arriving and the listener is connected, try again (accept the new one first; duplicates are blocked by dedup)
            if (policy.catchUpOwed) run(policy.retry(locked = false, connected = connected.value))
        }
    }

    /** The package name check comes before reading notification content: for apps not on the allowlist (or Mika itself, or disabled in app access) not even the content is read. */
    private fun gatedRecord(sbn: StatusBarNotification): NoticeRecord? {
        val pkg = sbn.packageName ?: return null
        if (!BlockedApps.readable(pkg, allowed.current(), access())) return null
        return NoticeMapper.read(sbn)?.copy(importance = service?.importanceOf(sbn.key))?.toRecord()
    }

    private fun admit(raw: NoticeRecord) {
        inbox.noteReceived()
        // After cleaning, split out the conversation, the sender and the message according to how each app writes them (QQ, WeChat; see [NoticeShapes]); everything after uses the split result
        val r = NoticeShapes.apply(NoticeFilter.sanitize(raw))
        if (!BlockedApps.admits(r, allowed.current(), access())) return
        // Status displays that an app reposts over and over (navigation announcements and the like) are not accepted; when first recognized, the entries accepted before it are removed too (see [LiveUpdates])
        when (live.observe(r)) {
            LiveUpdates.Verdict.Normal -> {}
            LiveUpdates.Verdict.Live -> return
            LiveUpdates.Verdict.BecameLive -> {
                // Log only which app and whether it makes a sound, not the content
                Log.i(TAG, "status display, not taken: ${r.packageName} silent=${r.silent}")
                hintBoard.withdraw(r.key)
                inbox.remove(r.key)
                learn.dropLive(r.key, r.packageName, r.postedAtMs - LiveUpdates.WINDOW_MS)
                return
            }
        }
        val admitted = dedup.admit(r) ?: return
        prefs.dedup = dedup.encode()
        inbox.add(r)
        // Digests take the messages seen for the first time this round (messaging-style notifications), not just the notification body
        learn.capture(r, admitted.newMessages)
    }

    /**
     * The listener component is disabled by default in the manifest (for people who never used this feature, Mika is not in the system's "Notification access" list); it is enabled the first time the feature is turned on,
     * and never disabled afterwards (disabling makes the system revoke access, see [setEnabled]). Shares [ListenerComponent] with the mini app notification data source.
     */
    private fun enableComponent() = ListenerComponent.enable(app)

    // ---- Worth a look (see [NoticeHints]): in memory only, the capsule only shows the count; written as a Mika message in a conversation only when opened (see [NoticeTalks]) ----

    private val hintBoard = NoticeHints()
    /** The entries judged worth a look that are still in the inbox, and the count not yet seen. */
    val hints: StateFlow<NoticeHints.State> = hintBoard.state

    private val talks = NoticeTalks(com.wangzan101.mika.chat.ConversationStore.shared(app), prefs)

    /**
     * The user opened the notice (the number on the overlay, or the row on the Proactive page): write the unseen entries as one Mika message in today's notice conversation,
     * set it as the current conversation, and mark these entries as seen (see [NoticeTalks.open]). Returns that conversation's ID; null if there is nothing to open or it can't be written. No model is called.
     */
    suspend fun openHintTalk(): String? {
        val now = System.currentTimeMillis()
        return try {
            talks.open(hintBoard, now) { fresh ->
                NoticeTalk.compose(fresh.map { talkItem(it, now) }, talkCopy())?.let {
                    NoticeTalks.Draft(
                        it.text, tr(R.string.notice_talk_title, DateUtils.formatDateTime(app, now, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_YEAR)),
                        shown = it.shown,
                    )
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "could not open the notice talk: ${e.javaClass.simpleName}")
            null
        }
    }

    /** The app name is read from the system by package name (not the text in the notification); for times on the same day only the hour and minute are written. */
    private fun talkItem(h: com.wangzan101.mika.core.proactive.NoticeHint, now: Long) = NoticeTalk.Item(
        app = com.wangzan101.mika.task.ConfirmationNotifier.appLabel(app, h.packageName),
        time = DateUtils.formatSameDayTime(h.postedAtMs, now, java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).toString(),
        title = h.title, text = h.text, reason = h.reason,
    )

    private fun talkCopy() = NoticeTalk.Copy(
        intro = { tr(R.string.notice_talk_intro, it) },
        reason = { tr(R.string.notice_hint_reason, it) },
        more = { tr(R.string.notice_talk_more, it) },
        outro = tr(R.string.notice_talk_outro),
    )

    init {
        // Reconcile only when the inbox, triage results or main switch change; no timer
        scope.launch {
            combine(inbox.state, triage.state, _enabled) { box, t, on -> Triple(box.records, t.marks, on) }
                .collect { (records, marks, on) -> hintBoard.sync(records, marks, on) }
        }
    }

    companion object {
        /** How long a task start waits at most for the "from notifications" section. */
        private const val OBSERVED_WAIT_MS = 2_000L
        /** How long a task waits at most when reading notifications (reading files and decrypting happen on Proactive's coroutine). */
        private const val NOTICES_WAIT_MS = 5_000L

        /** Whether a task may have the notification-reading tool: Proactive and "Daily digest" both on, and How far Mika goes not at the most cautious level. */
        internal fun tasksMayReadNotices(proactive: Boolean, digest: Boolean, level: LearnLevel): Boolean =
            proactive && digest && level.intoTasks.isNotEmpty()
        private const val TAG = "MikaProactive"
        private const val CATCH_UP_SLACK_MS = 5_000L

        fun create(
            context: Context, access: () -> AppGate, accessChanges: Flow<AppGate>, triage: TriageHooks,
            keepBound: () -> Boolean,
            shellRunner: () -> ShellCommandRunner,
        ) = ProactiveRuntime(
            context, FeatureFlags.get(context),
            NoticeAllowStore(File(context.applicationContext.filesDir, "proactive-allow.json")), access, accessChanges, shellRunner, triage,
            keepBound,
        )
    }
}
