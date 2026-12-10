// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.setup

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.util.Log
import com.wangzan101.mika.core.device.adb.AdbConnectPort
import com.wangzan101.mika.core.device.adb.AdbConnection
import com.wangzan101.mika.core.device.adb.ConnectCandidates
import com.wangzan101.mika.core.device.adb.AdbPairing
import com.wangzan101.mika.core.device.adb.AdbServiceTypes
import com.wangzan101.mika.core.device.adb.AdbTls
import com.wangzan101.mika.core.device.adb.LocalPortScan
import com.wangzan101.mika.core.device.adb.NioPortScanner
import com.wangzan101.mika.core.device.adb.PortCache
import com.wangzan101.mika.core.device.shell.BuiltinShellEngine
import com.wangzan101.mika.core.device.shell.BuiltinShellFailure
import com.wangzan101.mika.core.device.shell.BuiltinShellPlatform
import com.wangzan101.mika.core.device.shell.HelperHandoff
import com.wangzan101.mika.core.device.shell.PermissionCommands
import com.wangzan101.mika.core.device.shell.RecoveryCapability
import com.wangzan101.mika.core.device.shell.RecoveryConsent
import com.wangzan101.mika.core.device.shell.WirelessDebuggingAutoOn
import com.wangzan101.mika.core.device.shell.ShellCommandRunner
import com.wangzan101.mika.core.device.shell.ShellTransport
import com.wangzan101.mika.core.device.shell.ShizukuPlatformState
import com.wangzan101.mika.core.device.shell.SuAnswer
import com.wangzan101.mika.core.device.shell.SuProbe
import com.wangzan101.mika.cap.phone.shell.HelperHub
import com.wangzan101.mika.cap.phone.shell.adb.AndroidAdb
import com.wangzan101.mika.cap.phone.shell.adb.NsdAdbServiceFinder
import com.wangzan101.mika.settings.MikaPause
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference

/**
 * The real implementation of the built-in helper: pairing, starting the helper through the local adbd or su, the watchdog. [com.wangzan101.mika.cap.phone.PhoneServices] builds one instance,
 * and [start] begins watching the helper when the app starts; [hub] is where the helper delivers its Binder; [consent] is the user's choice for those capabilities ("Turn on Wireless debugging automatically" reads it).
 */
class BuiltinShellManager(context: Context, private val hub: HelperHub, private val consent: () -> RecoveryConsent) {
    private val app = context.applicationContext
    private var started = false

    private val _scanningPorts = MutableStateFlow(false)
    /** Scanning this phone for the Wireless debugging port (the setup guide shows "Looking for the Wireless debugging port on this phone…"). */
    val scanningPorts: StateFlow<Boolean> = _scanningPorts.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The two switches on a rooted phone, "Start the phone helper with root" and "Allow Mika to run root commands"; when they change, the watchdog tries again under the new conditions. */
    val root = RootControl(app, scope) { engine.rootChanged() }

    /** Official Shizuku API channel: check install/running/authorization and bind the UserService. */
    val shizuku = ShizukuController(app, hub, scope) { engine.shizukuChanged() }

    private val _transport = MutableStateFlow(
        ShellTransport.parse(app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_TRANSPORT, null)),
    )
    val transport: StateFlow<ShellTransport> = _transport.asStateFlow()

    private val platform: AndroidPlatform by lazy {
        AndroidPlatform(
            app, hub, root, shizuku, scope,
            { _transport.value = it },
            { lastConnectCandidates = it },
            { _scanningPorts.value = it },
            { lastHelperLaunchStage = it },
        )
    }

    /** How many candidates each source gave in the latest search for a connect port (for diagnostics); null if this process hasn't connected yet. */
    @Volatile var lastConnectCandidates: ConnectCandidates? = null
        private set

    /** The last definite stage reached by the latest helper launch; contains no passcode, address, command line or raw exception text. */
    @Volatile var lastHelperLaunchStage: String? = null
        private set

    /** Turn on Wireless debugging for the user when the helper needs to start: only the app itself writes the system setting (when the helper needs to start, no other connection is available). */
    val wirelessAutoOn: WirelessDebuggingAutoOn by lazy {
        WirelessDebuggingAutoOn(
            wants = { consent().wants(RecoveryCapability.AutoWirelessDebugging) },
            canWrite = { app.checkSelfPermission(PermissionCommands.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED },
            read = platform::wirelessDebugging,
            write = { DeveloperSettings.writeWirelessDebuggingOn(app.contentResolver) },
            writeOff = { DeveloperSettings.turnOffWirelessDebugging(app.contentResolver) },
        )
    }

    /** Pairing client + watchdog. */
    val engine: BuiltinShellEngine by lazy {
        BuiltinShellEngine(
            platform, hub.shell, scope, Dispatchers.IO, autoOn = wirelessAutoOn,
            pausedFlag = MikaPause.get(app)::paused,
        )
    }

    /**
     * Used by recovery and the permission switches: when the helper is running, run through it (a helper started from a computer over USB works without a paired connection too);
     * only when it isn't, connect to the paired adbd separately for each command and disconnect when done.
     */
    val commandRunner = ShellCommandRunner { command ->
        withContext(Dispatchers.IO) {
            if (hub.shell.value == null && engine.shizukuStart) {
                engine.need()
                withTimeoutOrNull(SHIZUKU_COMMAND_WAIT_MS) { hub.shell.first { it != null } }
            }
            val running = hub.shell.value
            if (running != null) {
                running.runCommand(command)?.getString("output").orEmpty()
            } else if (engine.transport == ShellTransport.Shizuku) {
                throw IOException("Shizuku helper is not running")
            } else {
                platform.connect().use { it.exec(command).readText() }
            }
        }
    }

    /** Script for "Start from a computer": rewritten as the helper comes and goes. */
    val usbScript = UsbStartScript(app, hub)

    /** Someone needs the helper but there is none: the watchdog starts one (only if paired before), and the script is prepared for the computer as well. */
    fun need() {
        engine.need()
        usbScript.refresh()
    }

    /** Refresh the Shizuku state; notify the engine immediately if it changed. */
    fun refreshShizuku(): ShizukuPlatformState {
        val before = shizuku.state.value
        val after = shizuku.refresh()
        if (after != before) engine.shizukuChanged()
        return after
    }

    /** Refresh the Shizuku state on a background thread; notify the engine immediately if it changed. */
    fun refreshShizukuAsync() {
        scope.launch(Dispatchers.IO) { refreshShizuku() }
    }

    /** The user entered the Wireless debugging port in the setup guide: the next connection uses it (only this once; once connected it is recorded as the cache), then retry. */
    suspend fun connectWithPort(port: Int) {
        platform.manualPort.set(port)
        engine.retry()
    }

    @Synchronized
    fun start() {
        if (started || Build.VERSION.SDK_INT < MIN_SDK) return
        started = true
        usbScript.start()
        root.refresh()
        refreshShizukuAsync()
        val e = engine
        // Try to reconnect as soon as Wireless debugging is turned on; when it is turned off, the status changes to "Wireless debugging off" right away
        app.contentResolver.registerContentObserver(
            DeveloperSettings.wirelessDebuggingUri, false,
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) = e.wirelessDebuggingChanged()
            },
        )
        // When stuck at "No Wi-Fi" or with Wireless debugging off, try again as soon as any Wi-Fi connects (internet access not required)
        runCatching {
            app.getSystemService(ConnectivityManager::class.java).registerNetworkCallback(
                NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) = e.wifiAvailable()
                },
            )
        }
        e.start()
        shizuku.start(refreshNow = false)
    }

    private class AndroidPlatform(
        private val app: Context,
        private val hub: HelperHub,
        private val root: RootControl,
        private val shizuku: ShizukuController,
        private val scope: CoroutineScope,
        private val onTransportChanged: (ShellTransport) -> Unit,
        private val candidates: (ConnectCandidates) -> Unit,
        private val scanning: (Boolean) -> Unit,
        private val launchStage: (String) -> Unit,
    ) : BuiltinShellPlatform {
        /** The port the user entered; taken by the next connection. */
        val manualPort = AtomicReference<Int?>(null)
        private val scan = LocalPortScan(NioPortScanner(), ::localHosts, { LocalPortScan.parseRange(portRangeText()) })
        private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        private val finder = NsdAdbServiceFinder(app)
        private val portCache = object : PortCache {
            override fun load() = prefs.getInt("port", 0).takeIf { it > 0 }
            override fun save(port: Int) { prefs.edit().putInt("port", port).apply() }
        }

        override fun paired() = Build.VERSION.SDK_INT >= MIN_SDK && prefs.getBoolean("paired", false)

        override fun setPaired(paired: Boolean) {
            prefs.edit().putBoolean("paired", paired).apply()
        }

        override fun rootStart() = root.rootStart()

        override fun setRootAnswer(answer: SuAnswer?) = root.setStartAnswer(answer)

        override fun requestRootStart(): Boolean {
            root.requestStart()
            return true
        }

        override fun transport(): ShellTransport =
            ShellTransport.parse(prefs.getString(KEY_TRANSPORT, null))

        override fun setTransport(transport: ShellTransport) {
            prefs.edit().putString(KEY_TRANSPORT, transport.name).apply()
            onTransportChanged(transport)
        }

        override fun shizukuState(): ShizukuPlatformState = shizuku.state.value

        override suspend fun launchHelperViaShizuku(): BuiltinShellFailure? {
            shizuku.launchHelper()?.let { return it }
            dropRootShizukuHelper()
            return null
        }

        /**
         * In Shizuku's root mode the UserService runs as uid 0 and can't create a virtual display (see [HelperHandoff.mustDropRoot]).
         * Ask it to start a built-in helper: that helper, as when adbd is root, first drops to shell and then starts, handing off through the provider (passcode, APK and signature checked as before).
         * Once the handoff arrives, release this Shizuku one; if it didn't start or the handoff didn't arrive, keep using the root one as before.
         */
        private suspend fun dropRootShizukuHelper() {
            val bound = withTimeoutOrNull(HANDOFF_WAIT_MS) { hub.shell.first { it != null } } ?: return
            val uid = runCatching { bound.identity()[0] }.getOrNull() ?: return
            if (!HelperHandoff.mustDropRoot(uid)) return
            val started = runCatching {
                bound.startShellHelper(app.applicationInfo.sourceDir, app.packageName, Process.myUid(), ownCertPin(app), hub.issueLaunchNonce())
            }.getOrDefault(false)
            if (!started) {
                Log.w(TAG, "shizuku runs as root and could not start a shell helper; keeping the root one")
                return
            }
            if (withTimeoutOrNull(HANDOFF_WAIT_MS) { hub.shell.first { it != null && it !== bound } } == null) {
                Log.w(TAG, "shell helper from shizuku root did not hand off; keeping the root one")
                return
            }
            Log.i(TAG, "shizuku runs as root: switched to a shell helper")
            shizuku.stopHelper()
        }

        /**
         * Start the same helper as shell through su: `su 2000 -c '<id -u; the same command as for Wireless debugging>'`. Only after reading 2000 (su agreed and switched to shell)
         * is the passcode written to stdin; the handoff checks are exactly the same as for a Wireless-debugging start (shell identity, APK, passcode, signature fingerprint).
         * Close stdin once the handoff arrives (or times out), and sh exits when it reads the end; the helper is in a separate session from setsid and is not affected.
         */
        override suspend fun launchHelperAsRoot(): SuAnswer? {
            val su = RootShell.su() ?: return null.also { root.suGone() }
            val command = HelperHandoff.rootCommand(app.applicationInfo.sourceDir, app.packageName, Process.myUid(), ownCertPin(app))
            val p = RootShell.start(SuProbe.shellArgs(su, command))
            val before = hub.shell.value
            try {
                val uid = try {
                    runInterruptible { RootShell.readUid(p, ROOT_ASK_MS) }
                } catch (e: TimeoutException) {
                    return SuAnswer.NoAnswer
                } catch (e: ExecutionException) {
                    return SuAnswer.Denied
                }
                when (uid) {
                    null -> return SuAnswer.Denied
                    HelperHandoff.SHELL_UID -> Unit
                    else -> return SuAnswer.WrongUid
                }
                p.outputStream.apply {
                    write(HelperHandoff.stdinLine(hub.issueLaunchNonce()))
                    flush()
                }
                withTimeoutOrNull(HANDOFF_WAIT_MS) { hub.shell.first { s -> s != null && s !== before } }
                return SuAnswer.Granted
            } finally {
                runCatching { p.outputStream.close() }
                if (!p.waitFor(2, TimeUnit.SECONDS)) p.destroy()
            }
        }

        override fun localPortAuthorized() = prefs.getBoolean(KEY_LOCAL_PORT, false)

        override fun setLocalPortAuthorized(on: Boolean) {
            prefs.edit().putBoolean(KEY_LOCAL_PORT, on).apply()
        }

        override suspend fun launchHelperViaLocalPort() {
            val tls = AndroidAdb.tls(AndroidAdb.identity(app))
            launchOver { AdbConnection.open(LOCALHOST, AdbConnectPort.TCPIP_PORT, tls, timeoutMs = LOCAL_PORT_TIMEOUT_MS) }
        }

        override suspend fun authorizeLocalPort(): Boolean = runCatching {
            val tls = AndroidAdb.tls(AndroidAdb.pairingIdentity(app))
            AdbConnection.open(LOCALHOST, AdbConnectPort.TCPIP_PORT, tls, timeoutMs = LOCAL_PORT_TIMEOUT_MS, offerKey = true).close()
            Log.i(PAIRING_TAG, "local adb port accepted our key")
            true
        }.getOrElse {
            Log.i(PAIRING_TAG, "local adb port not authorized: ${it.message}")
            false
        }

        override fun usbStarted() = prefs.getBoolean("usbStarted", false)

        override fun setUsbStarted(on: Boolean) {
            prefs.edit().putBoolean("usbStarted", on).apply()
        }

        // Reads null when this setting was never written: when unclear, don't block
        override fun wirelessDebugging(): Boolean? =
            Settings.Global.getString(app.contentResolver, DeveloperSettings.ADB_WIFI_ENABLED)?.let { it == "1" }

        override fun wifiConnected(): Boolean = runCatching {
            val cm = app.getSystemService(ConnectivityManager::class.java)
            @Suppress("DEPRECATION")
            cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
        }.getOrDefault(true)

        override suspend fun findPairingPorts(timeoutMs: Long): List<Int> =
            finder.findPorts(AdbServiceTypes.PAIRING, timeoutMs)
                .also { Log.i(PAIRING_TAG, if (it.isNotEmpty()) "found pairing ports $it" else "no pairing window within $timeoutMs ms") }

        override fun pair(port: Int, code: String) {
            AdbPairing(AndroidAdb.tls(AndroidAdb.pairingIdentity(app))).pair(LOCALHOST, port, code)
        }

        override suspend fun launchHelper() {
            launchStage("preparing")
            val tls = AndroidAdb.tls(AndroidAdb.identity(app))
            launchOver { connect(tls) }
        }

        /** Start the helper once a connection to adbd is obtained: shared by Wireless debugging and the local adb tcpip port. */
        private suspend fun launchOver(open: suspend () -> AdbConnection) {
            // The helper checks Mika's signature before every handoff
            val command = HelperHandoff.command(app.applicationInfo.sourceDir, app.packageName, Process.myUid(), ownCertPin(app))
            launchStage("adb_connecting")
            val connection = open()
            launchStage("adb_connected")
            // sh keeps waiting while the stream is open; close it once the handoff arrives (or times out); the engine still judges the handoff result from HelperHub
            val before = hub.shell.value
            connection.use {
                val stream = it.exec(command)
                launchStage("exec_opened")
                stream.write(HelperHandoff.stdinLine(hub.issueLaunchNonce()))
                launchStage("launch_nonce_written")
                val handedOff = withTimeoutOrNull(HANDOFF_WAIT_MS) { hub.shell.first { s -> s != null && s !== before } }
                launchStage(if (handedOff != null) "handoff_received" else "handoff_timeout")
            }
        }

        suspend fun connect(tls: AdbTls = AndroidAdb.tls(AndroidAdb.identity(app))): AdbConnection =
            AdbConnectPort(
                ::tlsPort, finder, portCache, report = candidates, scan = scan, manual = { manualPort.getAndSet(null) }, scanning = scanning,
            ).connect { host, port -> AdbConnection.open(host, port, tls) }

        /** Port scans only scan this phone itself: 127.0.0.1 and the IPv4 addresses on Wi-Fi. */
        private fun localHosts(): List<String> = listOf(LOCALHOST) + runCatching {
            val cm = app.getSystemService(ConnectivityManager::class.java)
            @Suppress("DEPRECATION")
            cm.allNetworks.filter { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
                .flatMap { cm.getLinkProperties(it)?.linkAddresses.orEmpty() }
                .mapNotNull { (it.address as? Inet4Address)?.hostAddress }
        }.getOrDefault(emptyList())

        /** The range the system assigns ephemeral ports from; some systems don't let apps read it, and when it can't be read a default range is scanned. */
        private fun portRangeText(): String? = runCatching { File(PORT_RANGE_FILE).readText() }.getOrNull()

        override fun stopHelper() {
            val remaining = hub.shell.value
            hub.detachShizuku(remaining)
            val unbind = shizuku.prepareStop()
            if (unbind || remaining != null) {
                scope.launch(Dispatchers.IO) {
                    if (unbind) shizuku.unbindService()
                    // destroy makes the helper process exit immediately, so this call most likely ends with a DeadObjectException
                    if (remaining != null) runCatching { remaining.destroy() }
                }
            }
        }

        override fun forget() {
            root.turnOffStart()
            hub.forget()
            AndroidAdb.forget(app)
            prefs.edit().remove("port").remove(KEY_LOCAL_PORT).apply()
        }

        @SuppressLint("PrivateApi")
        private fun tlsPort(): Int? = runCatching {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
                .invoke(null, TLS_PORT_PROPERTY) as String?
        }.getOrNull()?.trim()?.toIntOrNull()
    }

    companion object {
        /** The built-in helper is enabled from Android 12; older systems use a compatibility path without the newer screen flags. */
        const val MIN_SDK = Build.VERSION_CODES.S
        private const val PREFS = "builtin_shell"
        private const val KEY_TRANSPORT = "transport"
        private const val SHIZUKU_COMMAND_WAIT_MS = 5_000L
        /** The same tag as the other pairing parts (PairingCoordinator, PairingCodeReader), so one command shows the whole pairing process. */
        private const val PAIRING_TAG = "MikaPairing"
        private const val TAG = "MikaBuiltinShell"
        /** Stock Android adbd writes the Wireless debugging connect port into this system property; when it can't be read, rely on the cache, mDNS, scanning local ports and the port the user entered. */
        private const val TLS_PORT_PROPERTY = "service.adb.tls.port"
        private const val LOCALHOST = AdbConnectPort.LOCALHOST
        private const val KEY_LOCAL_PORT = "localPortAuthorized"
        private const val LOCAL_PORT_TIMEOUT_MS = 3_000
        private const val PORT_RANGE_FILE = "/proc/sys/net/ipv4/ip_local_port_range"
        private const val HANDOFF_WAIT_MS = 15_000L
        /** How long the watchdog waits for su to answer when starting the helper through su (answers right away if already authorized; gives the user some time when an authorization dialog must pop up). */
        private const val ROOT_ASK_MS = 45_000L
    }
}
