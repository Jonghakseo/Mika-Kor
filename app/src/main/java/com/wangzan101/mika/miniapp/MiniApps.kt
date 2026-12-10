// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.miniapp

import android.content.Context
import android.util.Log
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.capsule.CapsuleLauncher
import com.wangzan101.mika.core.agent.ContextBuilder
import com.wangzan101.mika.core.miniapp.AppOrigin
import com.wangzan101.mika.core.miniapp.ColType
import com.wangzan101.mika.core.miniapp.ColumnDecl
import com.wangzan101.mika.core.miniapp.DeskApps
import com.wangzan101.mika.core.miniapp.FileChange
import com.wangzan101.mika.core.miniapp.LocalMiniAppPort
import com.wangzan101.mika.core.miniapp.MiniAppEntry
import com.wangzan101.mika.core.miniapp.MiniAppIndex
import com.wangzan101.mika.core.miniapp.MiniAppJson
import com.wangzan101.mika.core.miniapp.MiniAppManifest
import com.wangzan101.mika.core.miniapp.MiniAppMark
import com.wangzan101.mika.core.miniapp.MiniAppPort
import com.wangzan101.mika.core.miniapp.MiniAppSaver
import com.wangzan101.mika.core.miniapp.MiniAppStore
import com.wangzan101.mika.core.miniapp.RollbackResult
import com.wangzan101.mika.core.miniapp.SaveOutcome
import com.wangzan101.mika.core.miniapp.SaveRequest
import com.wangzan101.mika.core.miniapp.SqlDbChecks
import com.wangzan101.mika.core.miniapp.Suggestions
import com.wangzan101.mika.core.miniapp.TableDecl
import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.memory.MemoryRuntime
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.settings.MikaPause
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.modelFor
import com.wangzan101.mika.voice.SpeechChoice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.time.ZoneId
import java.util.UUID

/**
 * The mini app runtime, one per process: storage (`files/miniapps/`, system SQLite), the single [MiniAppSaver], and the port.
 * Database connections and the action engine are fetched from [store] on every call (they change after a rollback or after a new version is saved); none are kept here.
 */
class MiniApps private constructor(context: Context) {
    private val app = context.applicationContext
    private val zone: ZoneId = ZoneId.systemDefault()

    val store = MiniAppStore(File(app.filesDir, ROOT), AndroidSqlOpener, System::currentTimeMillis)

    private val _changes = MutableStateFlow<Map<String, Long>>(emptyMap())

    /** Mini app id → data version number; an open UI refreshes when its own entry changes. */
    val changes: StateFlow<Map<String, Long>> = _changes.asStateFlow()

    // After a new version is saved or a rollback succeeds, data sources are rescheduled from the current manifest (design doc §11.3, §11.4); if rescheduling fails it is only logged, and the version still counts as changed
    private val saver = MiniAppSaver(store, WebUiProbe(app), zone, onVersionChanged = ::resyncFeeds)

    /** What the port needs the host to do; the UI's bridge also asks it whether this phone can run script actions (the buttons are greyed out when it can't). */
    val host = AndroidMiniAppHost(app)

    val port = LocalMiniAppPort(store, saver, host, zone, ::onSignals)

    /** Signals that arrive together queue up for drafting: two in a row both judged against the old registry would draft twice. */
    private val drafting = Mutex()

    init {
        store.onChange = { id -> _changes.update { it + (id to store.dataVersion(id)) } }
    }

    /**
     * The port for one task (see [MiniAppTaskPort]): like [port], but calls [onMark] after saving or writing, and the chat screen draws a card from it.
     * Used when wiring up model tools (RunToolStage), passing `run::addMiniApp`.
     */
    fun taskPort(onMark: (MiniAppMark) -> Unit): MiniAppPort =
        MiniAppTaskPort(port, { id -> runCatching { store.entry(id)?.name }.getOrNull() }, onMark, bound = ::boundTo)

    /**
     * The mini app bound to conversation [conversationId] (design doc §11.2); a front desk conversation and the child conversations it dispatches count as one conversation (see [boundInDesk]).
     * Appending its card after the opening index and opening the miniapp group in advance at the start both go by it. Reads disk; call in the background.
     */
    fun boundTo(conversationId: String): String? {
        val conversations = (app as MikaApp).conversations
        return boundInDesk(store.list(), conversationId, conversations::deskParent)
    }

    /**
     * The line shown in conversations and notifications for a data source Run (goal [goal]) of mini app [appId]: the data source's name, read fresh from the manifest
     * (see [com.wangzan101.mika.core.miniapp.Feeds.runTitle]); null when [goal] is not a data source's goal. Reads disk.
     */
    fun feedRunTitle(appId: String, goal: String): String? =
        com.wangzan101.mika.core.miniapp.Feeds.runTitle(appId, runCatching { store.manifest(appId) }.getOrNull(), goal)

    /**
     * The conversation bound to the mini app (design doc §11.2): "Ask Mika", "Edit" and a suggestion's "OK" all go into this one; if none is bound yet, a new one is opened and bound.
     * The check and the binding happen under the registry's lock, so two concurrent calls bind only one. Null when the mini app is gone.
     */
    fun conversationFor(appId: String): String? {
        val fresh = (app as MikaApp).conversations.newConversation()
        return try {
            store.update(appId) { e -> if (e.conversationId != null) e else e.copy(conversationId = fresh) }
            store.entry(appId)?.conversationId
        } catch (_: NoSuchElementException) {
            null
        }
    }

    /** "Use this version" in the versions panel: queues with saves (see [MiniAppSaver.rollback]); once rolled back, the data sources are rescheduled to match. Reads and writes disk; call in the background. */
    suspend fun rollback(id: String, version: Int, useSnapshot: Boolean): RollbackResult =
        saver.rollback(id, version, useSnapshot)

    /** Mini apps from an import or a directory download ([MiniAppTransfer.install]): queue with saves and pass the same manifest checks and probe run. Reads and writes disk; call in the background. */
    suspend fun install(m: MiniAppManifest, files: Map<String, ByteArray>, origin: AppOrigin, note: String): SaveOutcome =
        saver.install(m, files, origin, note)

    /** Reschedules the data sources that are on from the current version and turns off those the current version lacks; failures are only logged. */
    private fun resyncFeeds(id: String) {
        runCatching { MiniAppFeeds.resync(app, id) }
            .onSuccess { if (it.isNotEmpty()) Log.w(TAG, "feeds of $id not re-planned for the new version: $it") }
            .onFailure { Log.w(TAG, "re-plan feeds of $id", it) }
    }

    /**
     * Deletes a mini app ("Delete" on the management page, confirmed by the user): remove all its plans → disable the home screen shortcut → take it off the capsule's four slots → delete storage.
     * If removing the plans fails, nothing is deleted (throws): otherwise the plans would keep running again and again for a mini app that is "gone"; failures for the shortcut or the capsule slot are only logged,
     * since those already fall back to "gone" when tapped. Reads and writes disk; call in the background.
     */
    fun delete(id: String) {
        deleteSteps(
            removeFeeds = { MiniAppFeeds.removeAll(app, id) },
            disableShortcut = { MiniAppShortcuts.remove(app, id) },
            unpin = {
                val flags = FeatureFlags.get(app)
                val canTalk = (app as? MikaApp)?.speech?.choice?.value?.let { it != SpeechChoice.Off } ?: false
                val slots = flags.capsuleSlots()
                val next = CapsuleLauncher.unpin(slots, id, canTalk)
                if (next != slots) flags.setCapsuleSlots(next)
            },
            deleteStore = { store.delete(id) },
        )?.let { Log.w(TAG, "unpin $id from the capsule", it) }
    }

    /** Writes the WAL of each mini app database back into the main database (before a backup or export); one failure doesn't block the others. */
    fun checkpointAll() {
        store.list().forEach { e ->
            runCatching { store.db(e.id).checkpoint() }.onFailure { Log.w(TAG, "checkpoint ${e.id} failed", it) }
        }
    }

    /** Before a backup restore swaps files: closes all database connections (open connections would keep reading and writing the old, replaced files), and no one can open a database until [restored]. */
    fun releaseForRestore() = store.beginRestore()

    /**
     * After a backup restore (finished, or failed halfway): allows opening databases again; open UIs reread from the databases on disk and fetch connections again;
     * the notification listener is aligned with the restored registry. Data source plans (`triggers-v3.json`) are in the same backup as the registry, so the IDs already match and no rescheduling is needed.
     */
    fun restored() {
        try {
            store.endRestore()
        } finally {
            NoticeFeedListener.sync(app)
        }
    }

    /**
     * The mini app index in the opening context (design doc §10.2). When [scope] is given, only that one is listed;
     * otherwise all are listed, followed by the bound mini app's card when this conversation has one.
     */
    fun index(task: String, conversationId: String, scope: String?): String? {
        val now = store.clock()
        if (scope != null) return ContextBuilder.miniAppIndex(port.list().filter { it.id == scope }, task, now)
        val bound = boundTo(conversationId)
        val lines = ContextBuilder.miniAppIndex(port.list(), task, now, bound = bound) ?: return null
        val card = bound?.let(port::card) ?: return lines
        return "$lines\n\n$card"
    }

    /**
     * The mini app list for the front desk ([MiniAppIndex.desk]): names and forMika, ordered by what the user just said, [said]. The front desk needs it before every model call,
     * so it only reads the registry without opening databases to count rows, and caches manifests by version instead of rereading them ([DeskApps]); a manifest that can't be read still gets its name listed. Null when there are no mini apps. Reads disk; call in the background.
     */
    fun deskIndex(said: String): String? = MiniAppIndex.desk(deskApps.list(), said, store.clock())

    private val deskApps by lazy { DeskApps(store) }

    /**
     * Improvement signals (design doc §11.5): after the answer is delivered, draft one suggestion in the background. Skipped while paused; failures are only logged.
     * Signals don't carry what the user said this time, so the user's words in the prompt are left empty (the core's [com.wangzan101.mika.core.miniapp.MiniAppPort.signals] only passes the id and the signals).
     */
    private fun onSignals(id: String, signals: Set<String>) {
        if (signals.isEmpty() || MikaPause.get(app).paused()) return
        MemoryRuntime.of(app).scope.launch(Dispatchers.IO) {
            try {
                drafting.withLock { draft(id, signals) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "drafting a suggestion for $id failed", e)
            }
        }
    }

    /** The signals due for drafting go to the model together in one call, and only one suggestion is drafted; the drafting time is recorded for each of those signal kinds. */
    private suspend fun draft(id: String, signals: Set<String>) {
        val now = store.clock()
        val entry = store.entry(id) ?: return
        val todo = Suggestions.shouldDraft(entry, signals, now)
        if (todo.isEmpty()) return
        val providers = ProviderStore.get(app)
        val model = providers.modelFor(ModelRole.Light) ?: providers.modelFor(ModelRole.Main) ?: return
        val prompt = Suggestions.prompt(store.manifest(id), port.card(id).orEmpty(), todo, userWords = "")
        val reply = withTimeoutOrNull(DRAFT_TIMEOUT_MS) {
            // The prompt already wraps the card and the user's words, so the whole thing is sent as one message
            model.complete("", listOf(Message(Role.User, listOf(Part.Text(prompt)), Author.Mika)), emptyList())
        } ?: run {
            Log.w(TAG, "drafting a suggestion for $id timed out")
            return
        }
        val text = reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
        val primary = PRIMARY.firstOrNull { it in todo } ?: todo.first()
        val suggestion = Suggestions.parse(text, primary, now, "s-" + UUID.randomUUID().toString().take(8))
            ?: run {
                Log.w(TAG, "the suggestion reply for $id was unusable")
                return
            }
        store.update(id) { e ->
            val added = Suggestions.add(e, suggestion)
            added.copy(drafted = added.drafted + todo.associateWith { maxOf(added.drafted[it] ?: now, now) })
        }
    }

    /** Runs the database contract [SqlDbChecks] against [AndroidSqlOpener] on a real device (developer menu "Mini app self-test"); returns the failures. */
    internal fun selfTest(): List<String> = SqlDbChecks.run(AndroidSqlOpener, File(app.cacheDir, SELF_TEST_DIR))

    /**
     * Developer menu "Install sample mini apps": saves the skill's three examples (core resources `skills/miniapp-authoring/examples/`) through [port],
     * skipping any that already exist under the same name; the newly created expense tracker gets a few rows from different sources (recorded by Mika, recorded automatically, imported), so the per-row source marks and "Undo this" can be seen.
     * Returns the expense tracker's id; throws if saving fails, with the save result's verbatim message.
     */
    internal suspend fun installSamples(): String {
        val existing = store.list().associateBy { it.name }
        var ledger: String? = null
        SAMPLES.forEach { name ->
            val path = "$SAMPLES_DIR/$name.json"
            val text = MiniApps::class.java.classLoader?.getResourceAsStream(path)?.use { it.readBytes().toString(Charsets.UTF_8) }
                ?: error("missing resource $path")
            val example = Json.parseToJsonElement(text).jsonObject
            val manifest = example.getValue("manifest").jsonObject
            val appName = manifest.getValue("name").jsonPrimitive.content
            val id = existing[appName]?.id ?: run {
                val files = example.getValue("files").jsonArray.map { MiniAppJson.decodeFromJsonElement(FileChange.serializer(), it) }
                val note = (example["note"] as? JsonPrimitive)?.content.orEmpty()
                val req = SaveRequest(null, null, manifest, null, files, note, confirmDestructive = false, conversationId = null)
                when (val r = port.save(req)) {
                    is SaveOutcome.Saved -> r.entry.id.also { if (name == LEDGER) seedLedger(it) }
                    else -> error("$name: $r")
                }
            }
            if (name == LEDGER) ledger = id
        }
        return ledger ?: error("no ledger sample")
    }

    private fun seedLedger(id: String) {
        val engine = store.engine(id, zone)
        listOf(
            "mika:ask" to """{"amount": 18.5, "category": "吃饭", "note": "午饭"}""",
            "feed:bank" to """{"amount": 42, "category": "购物", "note": "银行扣款"}""",
            "import" to """{"amount": 6, "category": "交通", "note": "地铁"}""",
        ).forEach { (source, params) -> engine.run("add", Json.parseToJsonElement(params).jsonObject, source) }
    }

    /**
     * Probe run self-test: a page with a console.error, a form referencing a nonexistent column, and an image and a WebSocket that need the network without net being declared;
     * the probe run should report all of them; WebRTC must not be reachable on the page window or in iframes the page adds itself, and links inserted into the document must no longer be preconnects.
     * Returns a description when it doesn't match (including what the probe run actually collected), empty when it does.
     */
    internal suspend fun probeSelfTest(): List<String> {
        val m = MiniAppManifest(
            name = "Probe self-test",
            tables = mapOf("entries" to TableDecl(mapOf("note" to ColumnDecl(ColType.text)))),
        )
        val page = """
            <!doctype html><html><head><meta charset="utf-8">
            <link rel="stylesheet" href="https://lib.mika.local/1/mika-ui.css">
            <script src="https://lib.mika.local/1/mika-ui.js"></script>
            <link rel="preconnect" href="https://example.com/" id="static-hint"></head>
            <body><mika-form table="entries" fields="nope"></mika-form>
            <mika-list query="SELECT note FROM entries"></mika-list>
            <img src="https://example.com/probe.png" alt="">
            <script>
              console.error('$PROBE_MARK');
              try { new WebSocket('wss://example.com/probe-ws'); } catch (e) { console.error('websocket threw: ' + e); }
              function leak(where, w) { try { if (w && (w.RTCPeerConnection || w.webkitRTCPeerConnection)) console.error('$RTC_LEAK ' + where); } catch (e) {} }
              leak('window', window);
              // 页面自己加的同源 iframe：各种插入写法、从 iframe 借来的原始方法
              var f = document.createElement('iframe');
              document.body.appendChild(f);
              leak('appendChild', f.contentWindow);
              var holder = document.createElement('div');
              holder.innerHTML = '<iframe></iframe>';
              document.body.appendChild(holder);
              leak('innerHTML', window.frames[window.frames.length - 1]);
              document.body.insertAdjacentHTML('beforeend', '<iframe></iframe>');
              leak('insertAdjacentHTML', window.frames[window.frames.length - 1]);
              var g = document.createElement('iframe');
              try { f.contentWindow.Node.prototype.appendChild.call(document.body, g); } catch (e) {}
              leak('borrowed', window.frames[window.frames.length - 1]);
              var h = document.createElement('iframe');
              // srcdoc 的文档换掉了插入时那个窗口：它自己的脚本里也不该拿得到
              h.srcdoc = '<script>if (window.RTCPeerConnection || window.webkitRTCPeerConnection) console.error("$RTC_LEAK srcdoc-inner")<\/script>';
              document.body.append(h);
              leak('srcdoc', window.frames[window.frames.length - 1]);
              // 预连接不归 CSP 管：几种写法插进文档的 link 都不该还带着 preconnect、dns-prefetch
              function hint(where, el) { var r = el && el.getAttribute('rel'); if (r && /preconnect|dns-prefetch/i.test(r)) console.error('$HINT_LEAK ' + where); }
              var l1 = document.createElement('link'); l1.rel = 'preconnect'; l1.href = 'https://example.com/'; document.head.appendChild(l1); hint('append', l1);
              var l2 = document.createElement('link'); document.head.appendChild(l2); l2.setAttribute('rel', 'dns-prefetch'); hint('setAttribute', l2);
              var l3 = document.createElement('link'); document.head.appendChild(l3); l3.relList.add('preconnect'); hint('relList', l3);
              holder.innerHTML = '<link rel=preconnect href=https://example.com/>'; hint('innerHTML', holder.querySelector('link'));
              hint('static', document.getElementById('static-hint'));
              // 已有的 iframe 被搬动（Range.surroundContents、execCommand）是一个新窗口；和框架一起插进来的脚本、自定义元素
              // 回调、同步派发的 input 在插入方法返回之前就运行：经 window[n] 取，这些时候都不该拿得到
              (function () {
                var ran = '';
                window.__peek = function (where) { ran += where + ' '; for (var i = 0; i < window.length; i++) leak(where + '-inside', window[i]); };
                try {
                  var before = window.length;
                  var box = document.createElement('div'); document.body.appendChild(box);
                  box.appendChild(document.createElement('iframe'));
                  var rg = document.createRange(); rg.selectNode(box.firstChild); rg.surroundContents(document.createElement('section'));
                  if (window.length !== before + 1) throw new Error('no moved frame');
                  leak('surroundContents', window[before]);
                  var fs = document.createDocumentFragment(); var sf = document.createElement('iframe'); sf.srcdoc = '<p>s</p>'; fs.appendChild(sf);
                  var sc = document.createElement('script'); sc.textContent = '__peek("script")'; fs.appendChild(sc);
                  document.body.appendChild(fs);
                  customElements.define('probe-peek', class extends HTMLElement { connectedCallback() { __peek('custom-element'); } });
                  var fc = document.createDocumentFragment(); var cf = document.createElement('iframe'); cf.srcdoc = '<p>c</p>'; fc.appendChild(cf);
                  fc.appendChild(document.createElement('probe-peek')); document.body.appendChild(fc);
                  if (ran.indexOf('script') < 0 || ran.indexOf('custom-element') < 0) throw new Error('peeks did not run: ' + ran);
                  // execCommand 没有焦点时可能什么也不做：那样就没有新窗口，下面照样查
                  var ed = document.createElement('div'); ed.contentEditable = 'true'; document.body.appendChild(ed);
                  ed.appendChild(document.createTextNode('x')); ed.appendChild(document.createElement('iframe')); ed.appendChild(document.createTextNode('y'));
                  var onInput = function () { __peek('input'); };
                  window.addEventListener('input', onInput, true);
                  ed.focus(); var sel = getSelection(); var er = document.createRange(); er.selectNodeContents(ed); sel.removeAllRanges(); sel.addRange(er);
                  document.execCommand('formatBlock', false, 'h1');
                  window.removeEventListener('input', onInput, true);
                  for (var j = before; j < window.length; j++) leak('moved', window[j]);
                } catch (e) { console.error('$MOVE_THREW: ' + e); }
              })();
              // 页面先改坏内建原型（tagName、querySelectorAll、数组方法、addEventListener、Object.prototype.get）再插 iframe，
              // 经 window[n] 取（不走包过的 contentWindow）也不该拿得到；查完马上还原，免得影响后面组件异步渲染
              (function () {
                var EP = Element.prototype, DP = Document.prototype, FP = DocumentFragment.prototype, AP = Array.prototype;
                var saved = [Object.getOwnPropertyDescriptor(EP, 'tagName'), EP.querySelectorAll, DP.querySelectorAll, FP.querySelectorAll,
                             AP.forEach, AP.concat, AP.slice, EventTarget.prototype.addEventListener];
                try {
                  Object.defineProperty(EP, 'tagName', { configurable: true, get: function () { return 'X'; } });
                  var none = function () { return document.createDocumentFragment().childNodes; };
                  EP.querySelectorAll = none; DP.querySelectorAll = none; FP.querySelectorAll = none;
                  AP.forEach = function () {}; AP.concat = function () { return []; }; AP.slice = function () { return []; };
                  EventTarget.prototype.addEventListener = function () {};
                  Object.prototype.get = function () {};
                  var before = window.length;
                  var frag = document.createDocumentFragment(); frag.appendChild(document.createElement('iframe'));
                  document.body.appendChild(frag);
                  if (window.length !== before + 1) throw new Error('no new frame');
                  var t = window[before];
                  leak('tampered', t);
                  var td = t.document; td.body.appendChild(td.createElement('iframe'));
                  if (!t[0]) throw new Error('no nested frame');
                  leak('tampered-nested', t[0]);
                } catch (e) { console.error('tampered case threw: ' + e); }
                finally {
                  delete Object.prototype.get;
                  Object.defineProperty(EP, 'tagName', saved[0]);
                  EP.querySelectorAll = saved[1]; DP.querySelectorAll = saved[2]; FP.querySelectorAll = saved[3];
                  AP.forEach = saved[4]; AP.concat = saved[5]; AP.slice = saved[6]; EventTarget.prototype.addEventListener = saved[7];
                }
              })();
            </script></body></html>
        """.trimIndent()
        val got = WebUiProbe(app).probe(m, mapOf(m.ui to page.toByteArray()))
        Log.i(TAG, "probe self-test collected: $got")
        // To be reported: the page's own console.error, the nonexistent column, the image and the WebSocket blocked without net;
        // must not happen: on the page window or in iframes the page adds itself (several insertion styles, after moving, before an insert method returns, after built-in prototypes are broken)
        // WebRTC being reachable; preconnects still present; the moving part or the breaking part throwing (a throw means the check didn't finish, which also counts as a failure)
        val expected = listOf(PROBE_MARK, "no_column", "example.com/probe.png", "wss://example.com/probe-ws")
        val missing = expected.filter { e -> got.none { e in it } }
        val leaks = got.filter { RTC_LEAK in it || HINT_LEAK in it || TAMPER_THREW in it || MOVE_THREW in it }
        return if (missing.isEmpty() && leaks.isEmpty()) emptyList()
        else listOf("probe: missing $missing, WebRTC or preconnect left $leaks, collected $got")
    }

    companion object {
        private const val TAG = "MiniApps"
        private const val ROOT = "miniapps"
        private const val SELF_TEST_DIR = "miniapp-selftest"
        private const val PROBE_MARK = "probe-selftest-marker"
        private const val RTC_LEAK = "probe-selftest-rtc-reachable"
        private const val HINT_LEAK = "probe-selftest-preconnect-left"
        private const val TAMPER_THREW = "tampered case threw"
        private const val MOVE_THREW = "moved case threw"
        private const val DRAFT_TIMEOUT_MS = 60_000L
        private const val SAMPLES_DIR = "skills/miniapp-authoring/examples"
        private const val LEDGER = "ledger"
        private val SAMPLES = listOf(LEDGER, "price-watch", "parcel-codes")

        /** Signals recorded as the cause when drafting: rejected parameters take priority over using read-only SQL. */
        private val PRIMARY = listOf("rejected_params", "raw_sql")

        /** Origins where the user is present (design doc §10.2): the opening index lists all mini apps. */
        private val USER_PRESENT = setOf(RunOrigin.Ui, RunOrigin.Channel, RunOrigin.Mcp)

        /**
         * Whether this run gets the mini app index at the start (design doc §10.2): origins where the user is present (Ui, Channel, Mcp) do; a data source Run ([scope] not null)
         * gets its own one; ordinary scheduled runs, subtasks and condition checks get none.
         */
        fun indexWanted(origin: RunOrigin, scope: String?, conditionCheck: Boolean): Boolean =
            !conditionCheck && (scope != null || origin in USER_PRESENT)

        /** Whether this task gets the mini app tools (design doc §10.1): not for condition checks; everything else (subtasks and scheduled tasks included) does. */
        fun toolsWanted(conditionCheck: Boolean): Boolean = !conditionCheck

        /**
         * The steps of [delete] and their order: remove plans → disable the shortcut → take it off the capsule → delete storage. If removing plans throws, stop there (rethrow, delete nothing);
         * failing to take it off the capsule slot doesn't block deletion; the error is handed back for the caller to log. The shortcut step swallows its own errors.
         */
        internal fun deleteSteps(removeFeeds: () -> Unit, disableShortcut: () -> Unit, unpin: () -> Unit,
            deleteStore: () -> Unit): Throwable? {
            removeFeeds()
            disableShortcut()
            val unpinError = runCatching(unpin).exceptionOrNull()
            deleteStore()
            return unpinError
        }

        /**
         * The mini app bound to [conversationId]: first one bound to it directly; otherwise one bound within the same front desk conversation (the front desk conversation itself and the child conversations it dispatched;
         * [parentOf] gives the front desk conversation a child conversation belongs to), taking the last one in the registry (the most recently created or bound).
         * A mini app created in a front desk conversation is bound to the child conversation that created it; "Edit" opens the front desk conversation it belongs to, and what the user says there is handled by a new child conversation the front desk opens,
         * so that new child conversation is also this mini app's iteration conversation. The registry is not changed; the binding stays recorded on the original conversation (the data source's Runs are still written there).
         */
        internal fun boundInDesk(entries: List<MiniAppEntry>, conversationId: String, parentOf: (String) -> String?): String? {
            entries.lastOrNull { it.conversationId == conversationId }?.let { return it.id }
            val desk = parentOf(conversationId) ?: conversationId
            return entries.lastOrNull { e -> e.conversationId?.let { (parentOf(it) ?: it) == desk } == true }?.id
        }

        @Volatile private var instance: MiniApps? = null

        fun get(context: Context): MiniApps = instance ?: synchronized(this) {
            instance ?: MiniApps(context).also { instance = it }
        }
    }
}
