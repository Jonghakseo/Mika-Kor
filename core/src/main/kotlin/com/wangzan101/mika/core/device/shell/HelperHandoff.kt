// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.device.shell

import com.wangzan101.mika.core.device.adb.AdbConnectPort
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The conventions both sides share when the helper process hands its Binder to Mika: the provider method names and Bundle keys, the helper's process name, the start command,
 * and the checks on Mika's side before accepting it.
 */
object HelperHandoff {
    const val SHELL_UID = 2000
    private const val PER_USER_RANGE = 100_000
    private const val FIRST_APP_UID = 10_000
    private const val LAST_APP_UID = 19_999
    const val METHOD_ATTACH = "attach"
    const val HELPER_CLASS = "com.wangzan101.mika.shell.HelperMain"

    // helper → Mika
    const val KEY_NONCE = "nonce"
    const val KEY_BINDER = "binder"
    const val KEY_UID = "uid"
    const val KEY_PID = "pid"
    const val KEY_APK = "apk"
    /** Record of the helper starting Mika (see [HelperRestoreReport]); omitted if it never did. */
    const val KEY_RESTORED_AT = "restoredAt"
    const val KEY_RESTORES = "restores"
    const val KEY_GAVE_UP_AT = "restoreGaveUpAt"

    // Mika → helper
    const val KEY_ACCEPTED = "accepted"
    const val KEY_NEXT = "next"
    const val KEY_TOKEN = "token"
    const val KEY_REASON = "reason"

    fun authority(packageName: String) = "$packageName.helper"

    /** The helper's process name (app_process's --nice-name); also used to recognize old helper instances. */
    fun processName(packageName: String) = "$packageName:helper"

    /**
     * The command run through adbd's exec: service (adbd runs it with `sh -c`). Once the stream closes, adbd kills the whole sh process group,
     * so the helper starts a new session with setsid; sh then waits on `read` until the app closes the stream after receiving the handoff,
     * so that sh doesn't exit before setsid takes effect and take the helper down with it.
     *
     * The nonce is kept off the command line (processes that are also shell can read /proc/<pid>/cmdline): after opening the stream the app writes one line [stdinLine],
     * sh reads it into a variable and passes it to the helper through a pipe with the builtin echo; the helper's standard input is that pipe, not the adb stream.
     * [certPin] is the fingerprint of Mika's signing certificate, not a secret, so it goes in the arguments.
     */
    fun command(apkPath: String, packageName: String, appUid: Int, certPin: String): String =
        "read n; (echo \"\$n\" | CLASSPATH=${quote(apkPath)} setsid app_process /system/bin " +
            "--nice-name=${quote(processName(packageName))} $HELPER_CLASS ${quote(packageName)} $appUid ${quote(certPin)} " +
            ">/dev/null 2>&1 &); read _"

    fun stdinLine(nonce: String): ByteArray = "$nonce\n".toByteArray(Charsets.UTF_8)

    const val ROOT_UID = 0

    /**
     * When the helper runs as root (uid 0) it has to drop to shell and start again: Android APIs such as creating a virtual display check that "the package belongs to the calling uid", and root owns no package;
     * Mika's handoff also only accepts shell. A helper started by Wireless debugging when adbd is root, and a UserService started by Shizuku in root mode, both follow this rule.
     */
    fun mustDropRoot(uid: Int): Boolean = uid == ROOT_UID

    /**
     * Arguments for starting the helper directly without sh (in a new session; the nonce is still passed as one line on standard input, and the caller puts CLASSPATH in the environment).
     * If it still comes up as root, the helper entry point drops to shell and starts once more by itself (see [mustDropRoot]).
     */
    fun helperArgs(packageName: String, appUid: Int, certPin: String): List<String> =
        listOf("setsid", "app_process", "/system/bin", "--nice-name=${processName(packageName)}", HELPER_CLASS, packageName, appUid.toString(), certPin)

    /**
     * The command passed to `su 2000 -c` when starting the helper through su: it first prints one line from `id -u`, and the app only writes the nonce after reading 2000 (su agreed and also switched to the shell identity);
     * after that it is the same as [command] (the nonce goes over standard input, and the app closes the stream after receiving the handoff). If su didn't agree there is no line at all, so the nonce is never written out.
     */
    fun rootCommand(apkPath: String, packageName: String, appUid: Int, certPin: String): String =
        "id -u; " + command(apkPath, packageName, appUid, certPin)

    /** File name of the "Start from a computer" script, placed in the app's external files directory (the computer reads it as shell through USB debugging). */
    const val USB_SCRIPT = "usb-start.sh"

    /** The primary user's external storage is also called /sdcard in shell; commands shown to the user use this short form. Other users get the actual path. */
    private const val PRIMARY_STORAGE = "/storage/emulated/0/"

    /**
     * The command to run on the computer. [scriptPath] is the script's actual path on the phone.
     * First `adb tcpip` opens this phone's adb port (it stays open until the next restart; restarting adbd takes the running helper down with it), then it waits for adbd to come back and starts the helper;
     * once the helper is up, Mika has this port accept its key, so afterwards whenever the helper stops or Mika is updated it can start the helper again through it.
     * When `adb tcpip` returns, adbd often hasn't restarted yet, so `wait-for-device` lets it through at once and the next command hits "closed": pause 3 seconds first
     * (bash, zsh and PowerShell all accept `sleep 3`). If `adb tcpip` fails it doesn't block anything: the commands are joined with semicolons, so the helper is started anyway.
     */
    fun usbCommand(scriptPath: String): String =
        "adb tcpip ${AdbConnectPort.TCPIP_PORT}; sleep 3; adb wait-for-device; " + usbScriptCommand(scriptPath)

    /** The part that only starts the helper and leaves this phone's port alone (also used where the script says "run this command again"). */
    fun usbScriptCommand(scriptPath: String): String =
        "adb shell sh " + (if (scriptPath.startsWith(PRIMARY_STORAGE)) "/sdcard/" + scriptPath.removePrefix(PRIMARY_STORAGE) else scriptPath)

    /**
     * The start script the computer runs through USB debugging: it starts the same helper as [command] with the same arguments, with the nonce replaced by [nonce] (written into the script, see [HandoffNonces.usbNonce]).
     * As soon as the adb shell session ends (the command finishes, the cable is unplugged), adbd kills its process group: the helper ignores the hangup signal with nohup, starts a new session with setsid, and is started inside a background subshell
     * (after the subshell exits it is adopted by init), with standard output and error discarded so it is no longer tied to the adb stream; the script then waits a moment for setsid to take effect,
     * and if the helper process is still there says "starting"; if not (most likely the nonce expired or Mika didn't accept it) it asks the user to open Mika and run it again.
     * On most phones a helper started this way keeps working after unplugging; some systems stop the helper on unplug, and then plugging the cable back in and running this command again recovers it; the script does not guarantee it works after unplugging.
     * Uses only commands available in stock Android sh and toybox. Does not start anything when not running as shell (not run through adb): Mika only accepts a helper handed over from shell.
     */
    fun usbScript(apkPath: String, packageName: String, appUid: Int, certPin: String, nonce: String, scriptPath: String): String {
        val name = quote(processName(packageName))
        val again = usbCommand(scriptPath)
        return """
            |#!/system/bin/sh
            |# Written by Mika. Starts Mika's phone helper from a computer: $again
            |if [ "${'$'}(id -u)" != "$SHELL_UID" ]; then
            |  echo "Run this from a computer over USB: $again"
            |  exit 1
            |fi
            |if [ ! -f ${quote(apkPath)} ]; then
            |  echo "Mika was updated or reinstalled. Open Mika once, then run this command again."
            |  exit 1
            |fi
            |n=${quote(nonce)}
            |(echo "${'$'}n" | CLASSPATH=${quote(apkPath)} nohup setsid app_process /system/bin --nice-name=$name $HELPER_CLASS ${quote(packageName)} $appUid ${quote(certPin)} >/dev/null 2>&1 &)
            |sleep 2
            |if pidof $name >/dev/null 2>&1; then
            |  echo "Mika helper starting... Open Mika to confirm phone control is ready."
            |  echo "On most phones it keeps running after you unplug the cable. After a phone restart, or if phone control stopped after unplugging, plug in and run this command again."
            |else
            |  echo "Mika helper did not start. Open Mika once, then run this command again."
            |  exit 1
            |fi
            |""".trimMargin()
    }

    /**
     * When to rewrite the "Start from a computer" script: when the helper arrives or leaves, and when the nonces are invalidated as a whole ([HandoffNonces.resets], for example on unpairing);
     * the emitted value is whether the helper is there right now. In the latter case the helper may never be there, and without rewriting on it the script would keep an invalidated nonce.
     */
    fun usbScriptWrites(helper: Flow<Any?>, resets: Flow<Int>): Flow<Boolean> = combine(helper, resets) { h, _ -> h != null }

    /**
     * The script to write right now: when the helper is connected ([connected]) write the nonce-free [usbStub] without asking for a nonce; otherwise write [usbScript] with a fresh nonce.
     * [certPin] and [nonce] are only fetched when writing a script that carries a nonce.
     */
    fun usbFile(
        connected: Boolean, apkPath: String, packageName: String, appUid: Int, certPin: () -> String, nonce: () -> String, scriptPath: String,
    ): String =
        if (connected) usbStub(packageName, scriptPath)
        else usbScript(apkPath, packageName, appUid, certPin(), nonce(), scriptPath)

    /** The script swapped in while the helper is connected: no nonce, it just prints one line. If the process is gone (for example the phone restarted and Mika hasn't been opened yet) it asks the user to open Mika first. */
    fun usbStub(packageName: String, scriptPath: String): String {
        val name = quote(processName(packageName))
        return """
            |#!/system/bin/sh
            |# Written by Mika. The phone helper is connected, so this file holds no start code.
            |if pidof $name >/dev/null 2>&1; then
            |  echo "Mika helper is already running. Nothing to do."
            |else
            |  echo "Mika helper is not running. Open Mika once, then run this command again: ${usbCommand(scriptPath)}"
            |  exit 1
            |fi
            |""".trimMargin()
    }

    /** SHA-256 fingerprint of the signing certificate (DER); with several signers, sorted and joined with commas. Returns null if there is no certificate. */
    fun certPin(certs: List<ByteArray>?): String? {
        if (certs.isNullOrEmpty()) return null
        return certs.map { c -> MessageDigest.getInstance("SHA-256").digest(c).joinToString("") { "%02x".format(it) } }
            .sorted().joinToString(",")
    }

    private fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"

    enum class CallerClass { Root, Shell, ShellOtherUser, OrdinaryApp, Other }

    /** Keeps only the caller category needed to troubleshoot handoffs, without writing the actual UID into diagnostics. */
    fun callerClass(uid: Int): CallerClass {
        val appId = uid % PER_USER_RANGE
        return when {
            uid == ROOT_UID -> CallerClass.Root
            uid == SHELL_UID -> CallerClass.Shell
            appId == SHELL_UID -> CallerClass.ShellOtherUser
            appId in FIRST_APP_UID..LAST_APP_UID -> CallerClass.OrdinaryApp
            else -> CallerClass.Other
        }
    }

    enum class Reject {
        /** The caller is not shell (uid 2000). */
        NotShell,
        /** The uid/pid the helper reports doesn't match the caller that Binder sees. */
        IdMismatch,
        /** The helper isn't running the currently installed APK (Mika was updated): tell it to exit and start a new one. */
        StaleApk,
        NoBinder,
        BadNonce,
        /** The process the Binder lives in is not the one doing the handoff. */
        BinderElsewhere,
        /** The user has paused Mika: accept no helper at all (including ones started before the pause and late handoffs); a rejected helper exits by itself. */
        Paused,
    }

    /** Checks that can be done without touching the Binder; returns null if they pass. The nonce is checked separately by [HandoffNonces]. */
    fun check(
        callingUid: Int, callingPid: Int, reportedUid: Int, reportedPid: Int,
        helperApk: String?, appApk: String, hasBinder: Boolean,
    ): Reject? = when {
        callingUid != SHELL_UID -> Reject.NotShell
        reportedUid != callingUid || reportedPid != callingPid -> Reject.IdMismatch
        helperApk != appApk -> Reject.StaleApk
        !hasBinder -> Reject.NoBinder
        else -> null
    }
}

/** The handoff rejection for the current start attempt; after a new start, a successful handoff or unpairing, the previous reason is no longer shown. */
class HandoffDiagnostics {
    @Volatile var lastRejection: String? = null
        private set

    @Synchronized fun launchStarted() { lastRejection = null }

    @Synchronized fun clear() { lastRejection = null }

    @Synchronized fun reject(why: HelperHandoff.Reject, callingUid: Int) {
        lastRejection = if (why == HelperHandoff.Reject.NotShell) {
            "${why.name}(caller=${HelperHandoff.callerClass(callingUid).name})"
        } else why.name
    }
}

/**
 * The persisted nonces: [resume] is for the running helper's next handoff, [launch] is for a new helper just started from adbd,
 * [launchAt] is when [launch] was issued (milliseconds since boot); [usb] is written into the "Start from a computer" script,
 * and [usbAt] is when it was issued (wall-clock milliseconds: the script has to keep working across a restart).
 */
data class NonceSlots(
    val resume: String? = null, val launch: String? = null, val launchAt: Long = 0,
    val usb: String? = null, val usbAt: Long = 0,
)

interface NonceStore {
    fun load(): NonceSlots
    fun save(slots: NonceSlots)
}

/**
 * Single-use handoff nonces generated by Mika. Once any one of them is used, all of them are invalidated and a new [NonceSlots.resume] is issued to the accepted helper;
 * they are stored so that after the Mika process is killed, the new process recognizes the nonce a still-living helper brings when it hands off again.
 * [clock] measures the lifetime of launch nonces (since boot), [wallClock] the lifetime of "Start from a computer" nonces.
 */
class HandoffNonces(
    private val store: NonceStore,
    private val clock: () -> Long,
    private val wallClock: () -> Long = clock,
    private val random: () -> String = ::randomNonce,
) {
    @Synchronized
    fun issueLaunch(): String = random().also { store.save(store.load().copy(launch = it, launchAt = clock())) }

    /**
     * The nonce written into the "Start from a computer" script. If the current one is still fresh (more than half its lifetime left) keep using it, so it isn't swapped while the computer is running the script;
     * otherwise issue a new one. Like the other nonces it is invalidated after one use (see [accept]).
     */
    @Synchronized
    fun usbNonce(): String {
        val s = store.load()
        val age = wallClock() - s.usbAt
        if (s.usb != null && age in 0..USB_TTL_MS / 2) return s.usb
        return random().also { store.save(s.copy(usb = it, usbAt = wallClock())) }
    }

    @Synchronized
    fun matches(nonce: String?): Boolean {
        if (nonce == null) return false
        val s = store.load()
        val age = clock() - s.launchAt
        // A launch nonce is only valid during the handoff wait; one left unused expires
        val launch = s.launch?.takeIf { age in 0..LAUNCH_TTL_MS }
        // The script's nonce waits for the user to plug in and run the command, so it gets a longer lifetime; expired or with the clock gone backwards, it is rejected
        val usb = s.usb?.takeIf { wallClock() - s.usbAt in 0..USB_TTL_MS }
        return same(nonce, s.resume) or same(nonce, launch) or same(nonce, usb)
    }

    /** If the nonce is right, use it up and return the newly issued nonce; if not, return null. */
    @Synchronized
    fun accept(nonce: String?): String? {
        if (!matches(nonce)) return null
        return random().also { store.save(NonceSlots(resume = it)) }
    }

    private val _resets = MutableStateFlow(0)
    /** How many times the nonces were invalidated as a whole ([clear]): a change means the nonces written out (such as the one in the script) can no longer be used. */
    val resets: StateFlow<Int> = _resets.asStateFlow()

    @Synchronized
    fun clear() {
        store.save(NonceSlots())
        _resets.value++
    }

    private fun same(a: String, b: String?) =
        b != null && MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    companion object {
        /** Covers the total time of the app holding the stream open waiting for the handoff plus the engine waiting one more round for it. */
        const val LAUNCH_TTL_MS = 30_000L
        /**
         * Lifetime of the "Start from a computer" nonce: after the script is written, the user may only plug in and run the command a while later (or run it again after a restart).
         * Mika rewrites the script every time it opens, finds no helper, or opens the guide page, and swaps in a new one once half the lifetime is used.
         */
        const val USB_TTL_MS = 24 * 60 * 60_000L
        private val rng = SecureRandom()
        fun randomNonce(): String = ByteArray(32).also(rng::nextBytes).joinToString("") { "%02x".format(it) }
    }
}
