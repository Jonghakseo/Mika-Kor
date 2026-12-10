// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice.ondevice

import com.wangzan101.mika.about.DownloadPhase
import com.wangzan101.mika.about.MirrorSettings
import com.wangzan101.mika.about.UpdateMirror
import com.wangzan101.mika.download.VerifiedDownload
import com.wangzan101.mika.voice.model.VoiceCatalogBackend
import com.wangzan101.mika.voice.model.VoiceCatalogStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Voice pack download, import and deletion. Download URLs are built as for real (mirror, Release, upstream) and pass the allowlist as for real;
 * the test HTTP client redirects requests to MockWebServer and replies with content by "host + path".
 */
class VoicePackInstallerTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var server: MockWebServer
    /** The original URL the client actually requested (before redirection). */
    private val requested = Collections.synchronizedList(mutableListOf<String>())
    /** "host + path" -> what to reply; anything missing replies 404. */
    private val routes = Collections.synchronizedMap(mutableMapOf<String, () -> MockResponse>())

    private val root by lazy { File(tmp.root, "voice-models") }
    private var free = 10L * 1024 * 1024 * 1024
    private val store by lazy { VoicePackStore(root, freeSpace = { free }) }
    private val catalogBackend = MemoryBackend()
    private val voiceCatalog = VoiceCatalogStore(catalogBackend)
    private var metered = false
    private var mirrors = MirrorSettings.OFF
    private var abi = true

    private val modelData = "MODELDATA!".toByteArray() // 10
    private val tokensData = "tok\n".toByteArray() // 4
    private val licenseData = "MIT".toByteArray() // 3

    private val http by lazy {
        OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            requested += url.toString()
            chain.proceed(chain.request().newBuilder().url(server.url("/" + url.host + url.encodedPath)).build())
        }.build()
    }

    @Before fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                routes[request.path!!.removePrefix("/")]?.invoke() ?: MockResponse().setResponseCode(404)
        }
        server.start()
    }

    @After fun tearDown() {
        server.shutdown()
        root.walkTopDown().forEach { it.setWritable(true) }
    }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private val commitA = "a".repeat(40)
    private val commitB = "b".repeat(40)

    private fun entry(version: Int = 2) = VoicePackEntry(
        id = "pk", version = version, backend = "fake", family = "f", displayName = "Pack",
        languages = listOf("en"), recommendedFor = listOf("en"),
        files = listOf(
            VoicePackFile("model.onnx", "model", modelData.size.toLong(), sha(modelData)),
            VoicePackFile("tokens.txt", "tokens", tokensData.size.toLong(), sha(tokensData)),
            VoicePackFile(
                "LICENSE", "license", licenseData.size.toLong(), sha(licenseData),
                url = "https://raw.githubusercontent.com/o/r/$commitB/LICENSE",
            ),
        ),
        license = VoicePackLicense("MIT", "LICENSE", "x"),
        upstream = "https://huggingface.co/o/r/resolve/$commitA/",
    )

    private val release = "https://github.com/wangzan101/Mika/releases/download/voice-models-v1/"
    private fun catalog(e: VoicePackEntry = entry()) = VoicePackCatalog(release, listOf(e))

    private fun data(f: VoicePackFile) = when (f.name) {
        "model.onnx" -> modelData
        "tokens.txt" -> tokensData
        else -> licenseData
    }

    /** Each file's Release URL replies with the correct content. */
    private fun serveRelease(e: VoicePackEntry = entry()) {
        e.files.forEach { f ->
            val path = "github.com/wangzan101/Mika/releases/download/voice-models-v1/${e.id}--${f.name}"
            routes[path] = { MockResponse().setBody(okio.Buffer().write(data(f))) }
        }
    }

    private fun backends() = OnDeviceBackends(listOf(object : OnDeviceSttBackend {
        override val id = "fake"
        override fun supports(family: String) = family == "f"
        override fun abiSupported() = abi
        override fun load(pack: InstalledVoicePack, options: EngineOptions): OnDeviceSttEngine =
            FakeEngine(pack.entry.version).also { loaded += it }
    }))

    private class FakeEngine(val version: Int) : OnDeviceSttEngine {
        @Volatile var closed = false
        override suspend fun transcribe(pcm: ShortArray, language: String?) = "hi"
        override fun close() { closed = true }
    }

    private val loaded = Collections.synchronizedList(mutableListOf<FakeEngine>())

    private fun installer(
        scope: CoroutineScope,
        e: VoicePackEntry = entry(),
        engines: OnDeviceEngines = OnDeviceEngines(backends(), scope),
    ) = VoicePackInstaller(
        catalog = catalog(e),
        store = store,
        download = VerifiedDownload(http, scope),
        mirrors = { mirrors },
        metered = { metered },
        voiceCatalog = voiceCatalog,
        engines = engines,
        backends = backends(),
    )

    private fun hasModel() = voiceCatalog.state.value.models.any { it.serviceId == OnDeviceCatalog.SERVICE_ID && it.id == "pk" }
    private fun stagingOf(e: VoicePackEntry) = File(root, ".staging/${e.id}-${e.version}")
    private fun versionDir(version: Int) = File(root, "pk/$version")

    /** Writes the files of [e] into `pk/<version>` per the manifest contents (installs an old version). */
    private fun installManually(version: Int) {
        val dir = versionDir(version).apply { mkdirs() }
        entry(version).files.forEach { File(dir, it.name).writeBytes(data(it)) }
    }

    private fun waitFor(ms: Long = 5_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) {
            check(System.currentTimeMillis() < end) { "timed out" }
            Thread.sleep(10)
        }
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            entries.forEach { (name, bytes) ->
                z.putNextEntry(ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun input(name: String, bytes: ByteArray) = VoicePackInstaller.ImportInput(name) { bytes.inputStream() }

    // ---- Sources ----

    @Test fun sourcesOrderMirrorsReleaseUpstream() = runTest {
        val e = entry()
        mirrors = MirrorSettings(true, listOf(
            UpdateMirror("1", "One", "https://m1.example.com/"),
            UpdateMirror("2", "Two", "https://m2.example.com/"),
        ))
        val i = installer(this)
        val rel = release + "pk--model.onnx"
        assertEquals(
            listOf("https://m1.example.com/$rel", "https://m2.example.com/$rel", rel, e.upstream + "model.onnx"),
            i.sources(e, e.files[0]),
        )
        // The upstream of the license file is its own raw URL at a pinned commit
        assertEquals("https://raw.githubusercontent.com/o/r/$commitB/LICENSE", i.sources(e, e.files[2]).last())
        mirrors = mirrors.copy(enabled = false)
        assertEquals(listOf(rel, e.upstream + "model.onnx"), i.sources(e, e.files[0]))
    }

    @Test fun untrustedMirrorIsDropped() = runTest {
        val e = entry()
        mirrors = MirrorSettings(true, listOf(UpdateMirror("1", "Plain", "http://plain.example.com/")))
        val rel = release + "pk--model.onnx"
        assertEquals(listOf(rel, e.upstream + "model.onnx"), installer(this).sources(e, e.files[0]))
    }

    @Test fun downloadUrlsListsReleaseUrls() = runTest {
        assertEquals(
            listOf("model.onnx", "tokens.txt", "LICENSE").joinToString("\n") { release + "pk--$it" },
            installer(this).downloadUrls(entry()),
        )
    }

    // ---- Pre-download checks ----

    @Test fun preflightUnsupportedDeviceFirst() = runTest {
        abi = false
        free = 0
        metered = true
        assertEquals(VoicePackInstaller.Preflight.UnsupportedDevice, installer(this).preflight(entry()))
    }

    @Test fun preflightNoSpaceBeforeMetered() = runTest {
        val e = entry()
        free = 100
        metered = true
        assertEquals(
            VoicePackInstaller.Preflight.NoSpace(e.totalBytes + VoicePackStore.SPACE_MARGIN, 100),
            installer(this).preflight(e),
        )
    }

    @Test fun preflightMeteredAsksWithSize() = runTest {
        val e = entry()
        metered = true
        assertEquals(VoicePackInstaller.Preflight.ConfirmMetered(e.totalBytes), installer(this).preflight(e))
        metered = false
        assertEquals(VoicePackInstaller.Preflight.Ready, installer(this).preflight(e))
    }

    // ---- Download ----

    @Test fun downloadCommitsAndRegistersModel() = runTest {
        val e = entry()
        serveRelease(e)
        val i = installer(this)
        assertTrue(i.download(e))
        advanceUntilIdle()
        assertEquals(DownloadPhase.Ready, i.progress(e).value.phase)
        assertNotNull(store.installed(e))
        assertTrue(hasModel())
        assertFalse(stagingOf(e).exists())
        assertFalse(i.busy(e))
        assertTrue(requested.all { it.startsWith(release) })
    }

    @Test fun releaseFailureFallsBackToUpstream() = runTest {
        val e = entry()
        serveRelease(e)
        routes.remove("github.com/wangzan101/Mika/releases/download/voice-models-v1/pk--model.onnx")
        routes["huggingface.co/o/r/resolve/$commitA/model.onnx"] = { MockResponse().setBody(okio.Buffer().write(modelData)) }
        val i = installer(this)
        i.download(e)
        advanceUntilIdle()
        assertEquals(DownloadPhase.Ready, i.progress(e).value.phase)
        assertTrue(requested.contains(e.upstream + "model.onnx"))
    }

    @Test fun failedDownloadAbandonsStagingAndFreesThePack() = runTest {
        val e = entry()
        val i = installer(this)
        assertTrue(i.download(e))
        advanceUntilIdle()
        assertEquals(DownloadPhase.Failed, i.progress(e).value.phase)
        assertFalse(stagingOf(e).exists())
        assertNull(store.installed(e))
        assertFalse(hasModel())
        assertFalse(i.busy(e))
        // Can retry after a failure
        serveRelease(e)
        assertTrue(i.download(e))
        advanceUntilIdle()
        assertEquals(DownloadPhase.Ready, i.progress(e).value.phase)
    }

    /** Renaming into the install directory fails (equivalent to an error at commit): the old version keeps being used, staging is cleared, the catalog is unchanged. */
    @Test fun killedDuringCommitKeepsOldVersion() = runTest {
        installManually(1)
        val e = entry(2)
        serveRelease(e)
        val idDir = File(root, "pk")
        idDir.setWritable(false)
        assumeFalse("needs a non-root user", idDir.canWrite())
        val i = installer(this, e)
        i.download(e)
        advanceUntilIdle()
        idDir.setWritable(true)
        assertEquals(DownloadPhase.Failed, i.progress(e).value.phase)
        assertEquals(versionDir(1), store.installedAny(e)?.dir)
        assertNull(store.installed(e))
        assertFalse(stagingOf(e).exists())
        assertFalse(hasModel())
    }

    /** The new version has already been renamed into effect and an error occurs while deleting the old version: commit throws, but the pack is installed, so it counts as success. */
    @Test fun commitThrowingAfterInstallCountsAsInstalled() = runTest {
        installManually(1)
        val e = entry(2)
        serveRelease(e)
        versionDir(1).setWritable(false)
        assumeFalse("needs a non-root user", versionDir(1).canWrite())
        val i = installer(this, e)
        i.download(e)
        advanceUntilIdle()
        versionDir(1).setWritable(true)
        assertEquals(DownloadPhase.Ready, i.progress(e).value.phase)
        assertEquals(versionDir(2), store.installed(e)?.dir)
        assertTrue(hasModel())
        assertFalse(stagingOf(e).exists())
    }

    // ---- Slow download: cancel, delete, only one operation per pack ----

    private fun serveSlowModel(e: VoicePackEntry) {
        serveRelease(e)
        routes["github.com/wangzan101/Mika/releases/download/voice-models-v1/pk--model.onnx"] = {
            MockResponse().setBody(okio.Buffer().write(modelData)).throttleBody(1, 1, TimeUnit.SECONDS)
        }
    }

    private fun withRealScope(block: suspend (CoroutineScope) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            runBlocking { block(scope) }
        } finally {
            scope.cancel()
        }
    }

    @Test fun cancelAbandonsStaging() = withRealScope { scope ->
        val e = entry()
        serveSlowModel(e)
        val i = installer(scope)
        assertTrue(i.download(e))
        waitFor { i.progress(e).value.doneBytes > 0 }
        i.cancel(e)
        assertEquals(DownloadPhase.Idle, i.progress(e).value.phase)
        waitFor { !i.busy(e) }
        assertFalse(stagingOf(e).exists())
        assertFalse(hasModel())
    }

    @Test fun onePackOneOperationAtATime() = withRealScope { scope ->
        val e = entry()
        serveSlowModel(e)
        val i = installer(scope)
        assertTrue(i.download(e))
        assertTrue(i.busy(e))
        assertFalse("second download of the same pack", i.download(e))
        val zip = zip(*e.files.map { it.name to data(it) }.toTypedArray())
        assertEquals(VoicePackInstaller.ImportResult.Busy, i.import(e, listOf(input("pk.zip", zip))))
        i.cancel(e)
        waitFor { !i.busy(e) }
        assertEquals(VoicePackInstaller.ImportResult.Installed, i.import(e, listOf(input("pk.zip", zip))))
    }

    @Test fun deleteDuringDownloadCancelsAndCleans() = withRealScope { scope ->
        installManually(1)
        voiceCatalog.installVoicePack(entry(1))
        val e = entry(2)
        serveSlowModel(e)
        val i = installer(scope, e)
        assertTrue(i.download(e))
        waitFor { i.progress(e).value.doneBytes > 0 }
        i.delete(e)
        assertEquals(DownloadPhase.Idle, i.progress(e).value.phase)
        assertFalse(i.busy(e))
        assertFalse(stagingOf(e).exists())
        assertFalse(File(root, "pk").exists())
        assertEquals(VoicePackStatus.NotInstalled, store.status(e))
        assertFalse(hasModel())
    }

    // ---- Import ----

    @Test fun importZipWithAndWithoutSubdir() = runTest {
        val e = entry()
        val i = installer(this)
        val withDir = zip(*e.files.map { "pk/${it.name}" to data(it) }.toTypedArray())
        assertEquals(VoicePackInstaller.ImportResult.Installed, i.import(e, listOf(input("pk.zip", withDir))))
        assertNotNull(store.installed(e))
        assertTrue(hasModel())

        i.delete(e)
        assertNull(store.installed(e))
        val flat = zip(*e.files.map { it.name to data(it) }.toTypedArray())
        assertEquals(VoicePackInstaller.ImportResult.Installed, i.import(e, listOf(input("whatever.zip", flat))))
        assertNotNull(store.installed(e))
        assertFalse(stagingOf(e).exists())
    }

    /** Several separately chosen files: both manifest names and Release asset names (`<pack id>--<file name>`) are recognized. */
    @Test fun importSeparateFilesIncludingReleaseNames() = runTest {
        val e = entry()
        val i = installer(this)
        val result = i.import(e, listOf(
            input("model.onnx", modelData),
            input("pk--tokens.txt", tokensData),
            input("pk--LICENSE", licenseData),
        ))
        assertEquals(VoicePackInstaller.ImportResult.Installed, result)
        assertNotNull(store.installed(e))
    }

    @Test fun importReportsMissingAndMismatchByName() = runTest {
        val e = entry()
        val i = installer(this)
        assertEquals(
            VoicePackInstaller.ImportResult.Missing(listOf("tokens.txt")),
            i.import(e, listOf(input("model.onnx", modelData), input("LICENSE", licenseData))),
        )
        assertFalse(stagingOf(e).exists())
        assertEquals(
            VoicePackInstaller.ImportResult.Mismatch("tokens.txt"),
            i.import(e, listOf(input("model.onnx", modelData), input("tokens.txt", "TOK\n".toByteArray()), input("LICENSE", licenseData))),
        )
        assertFalse(stagingOf(e).exists())
        assertNull(store.installed(e))
        assertFalse(hasModel())
        assertFalse(i.busy(e))
    }

    @Test fun importIgnoresExtraFiles() = runTest {
        val e = entry()
        val i = installer(this)
        val z = zip(
            "README.md" to "hi".toByteArray(),
            "pk/" to ByteArray(0),
            *e.files.map { "pk/${it.name}" to data(it) }.toTypedArray(),
            "other.bin" to ByteArray(100),
        )
        assertEquals(VoicePackInstaller.ImportResult.Installed, i.import(e, listOf(input("pk.zip", z), input("notes.txt", "x".toByteArray()))))
        assertEquals(setOf("model.onnx", "tokens.txt", "LICENSE"), store.installed(e)!!.dir.list()!!.toSet())
    }

    /** Entries in the zip with `..`, absolute paths or other subdirectories are never recognized, and nothing is written outside staging. */
    @Test fun zipSlipEntriesAreIgnored() = runTest {
        val e = entry()
        val i = installer(this)
        val bad = "EVIL".toByteArray()
        val z = zip(
            "../model.onnx" to bad,
            "../../evil.txt" to bad,
            "/tokens.txt" to bad,
            "pk/../LICENSE" to bad,
            "other/pk/model.onnx" to bad,
            "pk/sub/model.onnx" to bad,
            "..\\model.onnx" to bad,
            "model.onnx" to modelData,
            "LICENSE" to licenseData,
        )
        assertEquals(VoicePackInstaller.ImportResult.Missing(listOf("tokens.txt")), i.import(e, listOf(input("pk.zip", z))))
        assertFalse(File(root, "model.onnx").exists())
        assertFalse(File(root, ".staging/model.onnx").exists())
        assertFalse(File(tmp.root, "evil.txt").exists())
        assertFalse(File(root, "evil.txt").exists())
    }

    /** An entry larger than the manifest says: writing stops at the manifest size and a mismatch is reported (guards against zip bombs). */
    @Test fun oversizedEntryIsMismatch() = runTest {
        val e = entry()
        val i = installer(this)
        val z = zip(
            "model.onnx" to ByteArray(5_000_000),
            "tokens.txt" to tokensData,
            "LICENSE" to licenseData,
        )
        assertEquals(VoicePackInstaller.ImportResult.Mismatch("model.onnx"), i.import(e, listOf(input("pk.zip", z))))
        assertFalse(stagingOf(e).exists())
        assertEquals(VoicePackInstaller.ImportResult.Mismatch("model.onnx"),
            i.import(e, listOf(input("model.onnx", ByteArray(11)), input("tokens.txt", tokensData), input("LICENSE", licenseData))))
    }

    @Test fun importNeedsSpace() = runTest {
        val e = entry()
        free = 10
        val result = installer(this).import(e, listOf(input("model.onnx", modelData)))
        assertEquals(VoicePackInstaller.ImportResult.NoSpace(e.totalBytes + VoicePackStore.SPACE_MARGIN, 10), result)
    }

    @Test fun importUnreadableZipFailsAndCleans() = runTest {
        val e = entry()
        val i = installer(this)
        val broken = VoicePackInstaller.ImportInput("pk.zip") { throw java.io.IOException("gone") }
        assertTrue(i.import(e, listOf(broken)) is VoicePackInstaller.ImportResult.Failed)
        assertFalse(stagingOf(e).exists())
        assertFalse(i.busy(e))
    }

    // ---- Review fixes ----

    /** Re-registration at startup: packs whose files are installed but that have no model in the catalog are added; the selection is untouched; nothing is written for ones already registered or not installed. */
    @Test fun startupRestoresInstalledPackMissingFromCatalog() {
        installManually(1)
        val e = entry(2)
        val other = e.copy(id = "absent")
        voiceCatalog.setSttSelection(com.wangzan101.mika.voice.model.SttSelection.Off)
        val before = voiceCatalog.state.value.selections
        VoicePackInstaller.restoreInstalled(VoicePackCatalog(release, listOf(e, other)), store, voiceCatalog)
        assertTrue(hasModel())
        assertFalse(voiceCatalog.state.value.models.any { it.id == "absent" })
        assertEquals(before, voiceCatalog.state.value.selections)
        val writes = catalogBackend.writes
        VoicePackInstaller.restoreInstalled(VoicePackCatalog(release, listOf(e, other)), store, voiceCatalog)
        assertEquals("nothing missing: no catalog write", writes, catalogBackend.writes)
    }

    /** After an upgrade installs the new version, the loaded old-version model is released immediately, so it does not occupy memory alongside the new one. */
    @Test fun upgradeReleasesTheLoadedOldEngine() {
        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            installManually(1)
            val e = entry(2)
            serveRelease(e)
            val engines = OnDeviceEngines(backends(), engineScope, idleMs = 3_600_000)
            runBlocking { engines.engine(InstalledVoicePack(entry(1), versionDir(1))) }
            assertFalse(loaded.single().closed)
            runTest {
                val i = installer(this, e, engines)
                i.download(e)
                advanceUntilIdle()
                assertEquals(DownloadPhase.Ready, i.progress(e).value.phase)
            }
            waitFor { loaded.single().closed }
        } finally {
            engineScope.cancel()
        }
    }

    /**
     * An installed pack has the right size but broken contents (loading reports "The voice pack is damaged"), and "Download again" is tapped on the card: the same version is downloaded again and committed,
     * the selection and the model in the voice catalog stay (no deletion involved), the loaded copy of the model is released, and the new files are loaded the next time it is used.
     */
    @Test fun sameVersionRedownloadKeepsSelectionAndReleasesTheEngine() {
        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val e = entry(2)
            installManually(2)
            voiceCatalog.installVoicePack(e)
            voiceCatalog.setSttSelection(com.wangzan101.mika.voice.model.SttSelection.Model(OnDeviceCatalog.ref("pk")))
            val before = voiceCatalog.state.value.selections
            // Same size, wrong contents: store.status only checks the size, so it is still Installed
            File(versionDir(2), "model.onnx").writeBytes("XXXXXXXXXX".toByteArray())
            assertEquals(VoicePackStatus.Installed, store.status(e))
            serveRelease(e)
            val engines = OnDeviceEngines(backends(), engineScope, idleMs = 3_600_000)
            runBlocking { engines.engine(InstalledVoicePack(e, versionDir(2))) }
            assertFalse(loaded.single().closed)
            runTest {
                val i = installer(this, e, engines)
                assertTrue(i.download(e))
                advanceUntilIdle()
                assertEquals(DownloadPhase.Ready, i.progress(e).value.phase)
            }
            assertTrue(modelData.contentEquals(File(versionDir(2), "model.onnx").readBytes()))
            assertFalse(File(root, "pk/2.previous").exists())
            assertTrue(hasModel())
            assertEquals(before, voiceCatalog.state.value.selections)
            waitFor { loaded.single().closed }
        } finally {
            engineScope.cancel()
        }
    }

    /** Same version downloaded again and the rename fails: the old copy is moved back and keeps being used, but this is a failure and must not count as installed. */
    @Test fun sameVersionRedownloadRenameFailureIsFailure() = runTest {
        installManually(2)
        val e = entry(2)
        serveRelease(e)
        val stagingRoot = File(root, ".staging")
        val last = "github.com/wangzan101/Mika/releases/download/voice-models-v1/pk--LICENSE"
        // When the last file starts downloading, make .staging read-only: files are still written into staging's own directory, but staging can't be renamed out
        routes[last] = {
            stagingRoot.setWritable(false)
            MockResponse().setBody(okio.Buffer().write(licenseData))
        }
        val i = installer(this, e)
        assertTrue(i.download(e))
        advanceUntilIdle()
        val readOnly = !stagingRoot.canWrite()
        stagingRoot.setWritable(true)
        assumeTrue("needs a non-root user", readOnly)
        assertEquals(DownloadPhase.Failed, i.progress(e).value.phase)
        assertEquals(versionDir(2), store.installed(e)?.dir)
        assertFalse(hasModel())
        assertFalse(i.busy(e))
    }

    /** The scope is cancelled before the task starts running: the lock is still released, no staging is left behind, and it can be downloaded again afterwards. */
    @Test fun cancelledScopeDoesNotLeakThePackLock() = runTest {
        val e = entry()
        serveRelease(e)
        val dead = CoroutineScope(kotlinx.coroutines.Job().apply { cancel() })
        val i = installer(dead, e, OnDeviceEngines(backends(), this))
        assertTrue(i.download(e))
        assertFalse(i.busy(e))
        assertFalse(stagingOf(e).exists())
        assertTrue(i.download(e))
        assertFalse(i.busy(e))
    }

    /** Staging is created inside the download task (in the background), not on the thread calling download: it does not exist yet when the call returns. */
    @Test fun stagingIsPreparedInsideTheJob() = runTest {
        val e = entry()
        serveRelease(e)
        // Leftover files from last time: they must be cleared by stagingDir in the task, not skipped as already verified
        stagingOf(e).mkdirs()
        File(stagingOf(e), "model.onnx").writeBytes(modelData)
        val i = installer(this, e)
        assertTrue(i.download(e))
        assertTrue("stale staging untouched until the job runs", File(stagingOf(e), "model.onnx").exists())
        advanceUntilIdle()
        assertEquals(DownloadPhase.Ready, i.progress(e).value.phase)
        assertEquals(3, requested.size)
        assertNotNull(store.installed(e))
    }

    private class MemoryBackend : VoiceCatalogBackend {
        private var value: String? = null
        var writes = 0
        override fun read(): String? = value
        override fun write(value: String): Boolean {
            writes++
            this.value = value
            return true
        }
    }
}
