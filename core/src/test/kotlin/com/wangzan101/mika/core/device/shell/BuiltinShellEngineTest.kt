// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.device.shell

import com.wangzan101.mika.core.device.adb.AdbConnectionException
import com.wangzan101.mika.core.device.adb.AdbKeyUnreadableException
import com.wangzan101.mika.core.device.adb.AdbPairingException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BuiltinShellEngineTest {
    private val helper = MutableStateFlow<Any?>(null)
    private var paused = false

    private inner class FakePlatform : BuiltinShellPlatform {
        var pairedFlag = false
        var wireless: Boolean? = true
        var wifi = true
        var pairingPorts = listOf(37000)
        val pairingSearches = mutableListOf<Long>()
        var discoverPairing: suspend (Long) -> List<Int> = { timeoutMs ->
            pairingPorts.ifEmpty { delay(timeoutMs); emptyList() }
        }
        var pairError: AdbPairingException.Reason? = null
        val pairErrors = mutableMapOf<Int, AdbPairingException.Reason>()
        /** Result of each helper start: null = success and handoff, otherwise the matching exception is thrown; always succeeds once used up. */
        val launchResults = ArrayDeque<AdbConnectionException.Reason?>()
        var deliverOnLaunch = true
        var keyUnreadable = false
        val calls = mutableListOf<String>()

        override fun paired() = pairedFlag
        override fun setPaired(paired: Boolean) { pairedFlag = paired; calls += "paired=$paired" }
        override fun wirelessDebugging() = wireless
        override fun wifiConnected() = wifi
        override suspend fun findPairingPorts(timeoutMs: Long): List<Int> {
            pairingSearches += timeoutMs
            return discoverPairing(timeoutMs)
        }
        override fun pair(port: Int, code: String) {
            calls += "pair $port $code"
            (pairErrors[port] ?: pairError)?.let { throw AdbPairingException(it, "x") }
        }
        override suspend fun launchHelper() {
            calls += "launch"
            if (keyUnreadable) throw AdbKeyUnreadableException("cannot unwrap adbkey.bin")
            launchResults.removeFirstOrNull()?.let { throw AdbConnectionException(it, "x") }
            if (deliverOnLaunch) helper.value = "binder"
        }
        override fun stopHelper() { calls += "stop"; helper.value = null }
        override fun forget() { calls += "forget" }
        var usb = false
        override fun usbStarted() = usb
        override fun setUsbStarted(on: Boolean) { usb = on }
        var localPort = false
        var localPortAccepts = false
        var localPortAnswer: CompletableDeferred<Boolean>? = null
        var localPortResult: AdbConnectionException.Reason? = null
        override fun localPortAuthorized() = localPort
        override fun setLocalPortAuthorized(on: Boolean) { localPort = on }
        override suspend fun authorizeLocalPort(): Boolean {
            calls += "authorizeLocal"
            return localPortAnswer?.await() ?: localPortAccepts
        }
        override suspend fun launchHelperViaLocalPort() {
            calls += "local"
            localPortResult?.let { throw AdbConnectionException(it, "x") }
            helper.value = "local"
        }

        /** "Start the phone helper with root": whether it was requested, whether su exists, the explicit answer su recorded; [suAnswers] are su's answers each time the helper is started via su, and once used up su always agrees. */
        var rootOn = false
        var suPresent = true
        var answered: SuAnswer? = null
        val suAnswers = ArrayDeque<SuAnswer>()
        fun enableRoot() {
            rootOn = true
            answered = SuAnswer.Granted
        }
        override fun rootStart() = RootStart.of(rootOn, suPresent, answered)
        override suspend fun launchHelperAsRoot(): SuAnswer? {
            calls += "su"
            if (!suPresent) return null
            val a = suAnswers.removeFirstOrNull() ?: SuAnswer.Granted
            if (a == SuAnswer.Granted && deliverOnLaunch) helper.value = "root"
            return a
        }
        override fun setRootAnswer(answer: SuAnswer?) { answered = answer }
        override fun requestRootStart(): Boolean {
            calls += "ask"
            answered = SuAnswer.Granted
            return true
        }

        var transportMode: ShellTransport = ShellTransport.Auto
        var shizuku = ShizukuPlatformState.Unavailable
        val shizukuResults = ArrayDeque<BuiltinShellFailure?>()
        var deliverOnShizukuLaunch = true

        override fun transport() = transportMode
        override fun setTransport(transport: ShellTransport) {
            transportMode = transport
            calls += "transport=$transport"
        }
        override fun shizukuState() = shizuku
        override suspend fun launchHelperViaShizuku(): BuiltinShellFailure? {
            calls += "shizuku"
            val failure = shizukuResults.removeFirstOrNull()
            if (failure != null) return failure
            if (deliverOnShizukuLaunch) helper.value = "shizuku"
            return null
        }
    }

    private val platform = FakePlatform()

    private fun TestScope.engine(
        backoff: Backoff = Backoff(baseMs = 1_000, maxMs = 8_000, maxAttempts = 3),
        autoOn: WirelessDebuggingAutoOn? = null,
    ) =
        BuiltinShellEngine(
            // Not backgroundScope: advanceUntilIdle does not wait for background jobs, so the watchdog's retries would be skipped
            platform, helper, CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)),
            StandardTestDispatcher(testScheduler), backoff,
            graceMs = 3_000, handoffTimeoutMs = 10_000, autoOn = autoOn, pausedFlag = { paused },
        )

    /** Turning on Wireless debugging for the user: writes the fake platform's switch; when [revert] is true, the system flips it back right after the write, like on a Wi-Fi network that is not allowed. */
    private var wants = true
    private var revert = false
    private var switchWrites = 0

    private fun TestScope.autoOn() = WirelessDebuggingAutoOn(
        wants = { wants }, canWrite = { true },
        read = { platform.wireless.also { if (revert) platform.wireless = false } },
        write = { switchWrites++; platform.wireless = true; true },
        now = { testScheduler.currentTime },
    )

    private fun launches() = platform.calls.count { it == "launch" }
    private fun suCalls() = platform.calls.count { it == "su" }
    private fun shizukuCalls() = platform.calls.count { it == "shizuku" }

    @Test
    fun backoffDoublesAndStops() {
        val b = Backoff(baseMs = 1_000, maxMs = 5_000, maxAttempts = 4)
        assertEquals(listOf(1_000L, 2_000L, 4_000L, null), (1..4).map { b.delayAfter(it) })
        assertEquals(5_000L, Backoff(baseMs = 1_000, maxMs = 5_000, maxAttempts = 10).delayAfter(6))
    }

    @Test
    fun failureReasonsMapToWhatTheUserShouldDo() {
        assertEquals(BuiltinShellFailure.WrongCode, BuiltinShellFailures.ofPairing(AdbPairingException.Reason.WRONG_CODE))
        assertEquals(BuiltinShellFailure.PairingWindowClosed, BuiltinShellFailures.ofPairing(AdbPairingException.Reason.CONNECT_FAILED))
        assertEquals(BuiltinShellFailure.Unknown, BuiltinShellFailures.ofPairing(AdbPairingException.Reason.TLS_FAILED))
        assertEquals(BuiltinShellFailure.NotLocal, BuiltinShellFailures.ofPairing(AdbPairingException.Reason.NOT_LOCAL))
        assertEquals(BuiltinShellFailure.AuthorizationRevoked, BuiltinShellFailures.ofConnection(AdbConnectionException.Reason.UNAUTHORIZED))
        assertEquals(BuiltinShellFailure.ConnectFailed, BuiltinShellFailures.ofConnection(AdbConnectionException.Reason.CONNECT_FAILED))
        assertEquals(BuiltinShellFailure.ConnectFailed, BuiltinShellFailures.ofConnection(AdbConnectionException.Reason.TLS_FAILED))
        assertEquals(BuiltinShellFailure.NotLocal, BuiltinShellFailures.ofConnection(AdbConnectionException.Reason.NOT_LOCAL))
        assertEquals(false, BuiltinShellFailures.retryable(BuiltinShellFailure.NotLocal))
    }

    @Test
    fun notPairedNeverLaunches() = runTest {
        val e = engine()
        e.start()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.NotPaired, e.status.value)
        e.need()
        advanceUntilIdle()
        assertEquals(0, launches())
    }

    @Test
    fun pairingThenLaunchEndsRunning() = runTest {
        val e = engine()
        e.startPairing("123456", null)
        assertEquals(listOf("pair 37000 123456", "paired=true", "launch"), platform.calls)
        assertEquals(BuiltinShellStatus.Running, e.status.value)
    }

    @Test
    fun pairingFailuresAreReported() = runTest {
        val e = engine()
        platform.pairError = AdbPairingException.Reason.WRONG_CODE
        e.startPairing("123456", 40000)
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.WrongCode), e.status.value)
        assertEquals(false, platform.pairedFlag)
        platform.pairingPorts = emptyList()
        platform.pairErrors[40000] = AdbPairingException.Reason.CONNECT_FAILED
        e.startPairing("123456", null)
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.PairingWindowClosed), e.status.value)
    }

    @Test
    fun pairingTriesOtherPortsFromTheSameDiscovery() = runTest {
        val e = engine()
        platform.pairingPorts = listOf(37000, 38000)
        platform.pairErrors[37000] = AdbPairingException.Reason.CONNECT_FAILED
        e.startDiscovery()
        runCurrent()
        e.startPairing("123456", 37000)

        assertEquals(listOf(600_000L), platform.pairingSearches)
        assertEquals(listOf("pair 37000 123456", "pair 38000 123456", "paired=true", "launch"), platform.calls)
        assertEquals(PairingDiscovery.Idle, e.pairingDiscovery.value)
        assertEquals(BuiltinShellStatus.Running, e.status.value)
    }

    @Test
    fun staleCachedAndSuppliedPortsTriggerFreshDiscovery() = runTest {
        val e = engine()
        platform.pairErrors[36000] = AdbPairingException.Reason.CONNECT_FAILED
        platform.pairErrors[37000] = AdbPairingException.Reason.CONNECT_FAILED
        e.startDiscovery()
        runCurrent()
        platform.pairingPorts = listOf(36000, 37000, 38000)
        e.startPairing("123456", 36000)

        assertEquals(listOf(600_000L, 5_000L), platform.pairingSearches)
        assertEquals(listOf("pair 36000 123456", "pair 37000 123456", "pair 38000 123456", "paired=true", "launch"), platform.calls)
        assertEquals(BuiltinShellStatus.Running, e.status.value)
    }

    @Test
    fun wrongCodeKeepsOnlyTheRespondingPortWithoutTryingAnother() = runTest {
        val e = engine()
        platform.pairingPorts = listOf(37000, 38000, 39000)
        platform.pairErrors[37000] = AdbPairingException.Reason.CONNECT_FAILED
        platform.pairErrors[38000] = AdbPairingException.Reason.WRONG_CODE
        e.startPairing("123456", null)

        assertEquals(listOf(5_000L), platform.pairingSearches)
        assertEquals(listOf("pair 37000 123456", "pair 38000 123456"), platform.calls)
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.WrongCode), e.status.value)
        assertEquals(PairingDiscovery.Found(38000), e.pairingDiscovery.value)
        assertFalse(platform.pairedFlag)
    }

    /**
     * After a wrong code, the pairing dialog is closed and reopened (the port changed): returning to the pairing step searches again as usual. Until found, keep the port that just answered (the input field in the notification does not go away);
     * once the new port is found it replaces it, and the next submit goes straight to the new port instead of waiting in vain on the old one first.
     */
    @Test
    fun afterAWrongCodeReturningToPairingFindsTheReopenedDialogsPort() = runTest {
        val e = engine()
        platform.pairingPorts = listOf(38000)
        platform.pairErrors[38000] = AdbPairingException.Reason.WRONG_CODE
        e.startPairing("111111", null)
        assertEquals(PairingDiscovery.Found(38000), e.pairingDiscovery.value)

        val reopened = CompletableDeferred<List<Int>>()
        platform.discoverPairing = { reopened.await() }
        e.startDiscovery()
        runCurrent()
        assertEquals(PairingDiscovery.Found(38000), e.pairingDiscovery.value)
        reopened.complete(listOf(40000))
        runCurrent()
        assertEquals(PairingDiscovery.Found(40000), e.pairingDiscovery.value)

        e.startPairing("222222", null)
        assertEquals(listOf("pair 38000 111111", "pair 40000 222222", "paired=true", "launch"), platform.calls)
        assertEquals(BuiltinShellStatus.Running, e.status.value)
    }

    @Test
    fun nonLocalRejectionDoesNotTryAnotherPortOrDiscover() = runTest {
        val e = engine()
        platform.pairingPorts = listOf(37000, 38000)
        platform.pairErrors[36000] = AdbPairingException.Reason.NOT_LOCAL
        e.startDiscovery()
        runCurrent()
        e.startPairing("123456", 36000)

        assertEquals(listOf(600_000L), platform.pairingSearches)
        assertEquals(listOf("pair 36000 123456"), platform.calls)
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.NotLocal), e.status.value)
        assertEquals(PairingDiscovery.Idle, e.pairingDiscovery.value)
    }

    @Test
    fun failedPairingClearsStaleDiscoveryBeforeTheNextSubmission() = runTest {
        val e = engine()
        platform.pairErrors[37000] = AdbPairingException.Reason.CONNECT_FAILED
        e.startDiscovery()
        runCurrent()
        e.startPairing("123456")

        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.PairingWindowClosed), e.status.value)
        assertEquals(PairingDiscovery.Idle, e.pairingDiscovery.value)
        assertFalse(platform.pairedFlag)

        platform.pairingPorts = listOf(38000)
        e.startDiscovery()
        runCurrent()
        assertEquals(PairingDiscovery.Found(38000), e.pairingDiscovery.value)
        e.startPairing("654321")
        assertEquals(listOf(600_000L, 5_000L, 600_000L), platform.pairingSearches)
        assertEquals(listOf("pair 37000 123456", "pair 38000 654321", "paired=true", "launch"), platform.calls)
        assertEquals(BuiltinShellStatus.Running, e.status.value)
    }

    @Test
    fun pairingWaitsForBackgroundDiscoveryCleanup() = runTest {
        val e = engine()
        val cleaningUp = CompletableDeferred<Unit>()
        val cleanedUp = CompletableDeferred<Unit>()
        platform.discoverPairing = { timeoutMs ->
            if (timeoutMs == 5_000L) {
                assertTrue(cleanedUp.isCompleted)
                listOf(38000)
            } else {
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        cleaningUp.complete(Unit)
                        cleanedUp.await()
                    }
                }
            }
        }
        e.startDiscovery()
        runCurrent()
        val pair = launch { e.startPairing("123456") }
        cleaningUp.await()
        e.startDiscovery()
        assertEquals(listOf(600_000L), platform.pairingSearches)
        cleanedUp.complete(Unit)
        pair.join()

        assertEquals(listOf(600_000L, 5_000L), platform.pairingSearches)
        assertEquals(listOf("pair 38000 123456", "paired=true", "launch"), platform.calls)
        assertEquals(PairingDiscovery.Idle, e.pairingDiscovery.value)
    }

    @Test
    fun cancellationDuringRediscoveryRestoresThePairingStatus() = runTest {
        val e = engine()
        val searching = CompletableDeferred<Unit>()
        platform.pairErrors[37000] = AdbPairingException.Reason.CONNECT_FAILED
        platform.discoverPairing = {
            searching.complete(Unit)
            awaitCancellation()
        }
        val pair = launch { e.startPairing("123456", 37000) }
        searching.await()
        pair.cancelAndJoin()

        assertEquals(listOf("pair 37000 123456"), platform.calls)
        assertEquals(PairingDiscovery.Idle, e.pairingDiscovery.value)
        assertEquals(BuiltinShellStatus.NotPaired, e.status.value)
    }

    @Test
    fun pausingDuringRediscoveryStopsPairingBeforeTheNextPort() = runTest {
        val e = engine()
        platform.pairErrors[37000] = AdbPairingException.Reason.CONNECT_FAILED
        platform.discoverPairing = {
            paused = true
            e.pauseChanged()
            listOf(38000)
        }
        e.startPairing("123456", 37000)

        assertEquals(listOf("pair 37000 123456", "stop"), platform.calls)
        assertEquals(PairingDiscovery.Idle, e.pairingDiscovery.value)
        assertEquals(BuiltinShellStatus.Paused, e.status.value)
        assertFalse(platform.pairedFlag)
    }

    /** The latest error, for diagnostics: exception category, reason and description; cleared after connecting. */
    @Test
    fun lastErrorRecordedAndClearedOnSuccess() = runTest {
        val e = engine()
        platform.pairError = AdbPairingException.Reason.WRONG_CODE
        e.startPairing("123456", 40000)
        assertEquals("AdbPairingException(WRONG_CODE): x", e.lastError)
        platform.pairError = null
        platform.launchResults += AdbConnectionException.Reason.UNAUTHORIZED
        e.startPairing("123456", 40000)
        assertEquals("AdbConnectionException(UNAUTHORIZED): x", e.lastError)
        e.retry()
        assertEquals(BuiltinShellStatus.Running, e.status.value)
        assertEquals(null, e.lastError)
    }

    @Test
    fun startupWaitsForRedeliveryBeforeLaunching() = runTest {
        platform.pairedFlag = true
        val e = engine()
        e.start()
        runCurrent()
        assertEquals(BuiltinShellStatus.Connecting, e.status.value)
        advanceTimeBy(2_000)
        // A helper that is still alive handed over within the grace period: no need to start one via adbd again
        helper.value = "old"
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Running, e.status.value)
        assertEquals(0, launches())
    }

    @Test
    fun startupLaunchesAfterGraceWhenNobodyDelivers() = runTest {
        platform.pairedFlag = true
        val e = engine()
        e.start()
        advanceTimeBy(2_999)
        assertEquals(0, launches())
        advanceUntilIdle()
        assertEquals(1, launches())
        assertEquals(BuiltinShellStatus.Running, e.status.value)
    }

    @Test
    fun deathIsFollowedByRestartWithBackoff() = runTest {
        platform.pairedFlag = true
        helper.value = "first"
        val e = engine()
        e.start()
        runCurrent()
        assertEquals(BuiltinShellStatus.Running, e.status.value)
        platform.launchResults += listOf(AdbConnectionException.Reason.CONNECT_FAILED, AdbConnectionException.Reason.CONNECT_FAILED)
        helper.value = null
        runCurrent()
        assertEquals(BuiltinShellStatus.Connecting, e.status.value)
        advanceTimeBy(1_001)
        assertEquals(1, launches())
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.ConnectFailed), e.status.value)
        // Wait 1 s after the 1st failure, 2 s after the 2nd failure
        advanceTimeBy(1_001)
        assertEquals(2, launches())
        advanceTimeBy(1_000)
        assertEquals(2, launches())
        advanceUntilIdle()
        assertEquals(3, launches())
        assertEquals(BuiltinShellStatus.Running, e.status.value)
    }

    @Test
    fun retriesStopAfterMaxAttemptsUntilAskedAgain() = runTest {
        platform.pairedFlag = true
        platform.launchResults += List(10) { AdbConnectionException.Reason.CONNECT_FAILED }
        val e = engine()
        e.start()
        advanceUntilIdle()
        assertEquals(3, launches())
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.ConnectFailed), e.status.value)
        e.retry()
        assertEquals(4, launches())
    }

    @Test
    fun unreadableKeyAsksToPairAgainAndIsNotRetried() = runTest {
        platform.pairedFlag = true
        platform.keyUnreadable = true
        val e = engine()
        e.retry()
        advanceUntilIdle()
        assertEquals(1, launches())
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.KeyUnreadable, BuiltinShellFix.RePair), e.status.value)
        assertTrue(e.lastError!!.startsWith("AdbKeyUnreadableException"))
    }

    @Test
    fun notLocalIsNotRetriedAsANetworkFailure() = runTest {
        platform.pairedFlag = true
        platform.wifi = false // Must not be classified a second time as NoWifi either
        platform.launchResults += AdbConnectionException.Reason.NOT_LOCAL
        val e = engine()
        e.retry()
        advanceUntilIdle()
        assertEquals(1, launches())
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.NotLocal), e.status.value)
    }

    @Test
    fun revokedKeyAndMissingWifiAreNotRetriedAutomatically() = runTest {
        platform.pairedFlag = true
        platform.launchResults += AdbConnectionException.Reason.UNAUTHORIZED
        val e = engine()
        e.retry()
        advanceUntilIdle()
        assertEquals(1, launches())
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.AuthorizationRevoked, BuiltinShellFix.RePair), e.status.value)

        platform.wifi = false
        platform.launchResults += AdbConnectionException.Reason.CONNECT_FAILED
        e.retry()
        advanceUntilIdle()
        assertEquals(2, launches())
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.NoWifi), e.status.value)
    }

    @Test
    fun wifiComingBackRetriesAfterNoWifi() = runTest {
        platform.pairedFlag = true
        platform.wifi = false
        platform.launchResults += AdbConnectionException.Reason.CONNECT_FAILED
        val e = engine()
        e.retry()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.NoWifi), e.status.value)

        platform.wifi = true
        e.wifiAvailable()
        advanceUntilIdle()
        assertEquals(2, launches())
        assertEquals(BuiltinShellStatus.Running, e.status.value)
    }

    @Test
    fun wifiComingBackIgnoredUnlessWaitingForWifi() = runTest {
        platform.pairedFlag = true
        platform.launchResults += AdbConnectionException.Reason.UNAUTHORIZED
        val e = engine()
        e.retry()
        advanceUntilIdle()
        e.wifiAvailable()
        advanceUntilIdle()
        assertEquals(1, launches())
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.AuthorizationRevoked, BuiltinShellFix.RePair), e.status.value)
    }

    @Test
    fun wirelessDebuggingOffWaitsForTheSwitch() = runTest {
        platform.pairedFlag = true
        platform.wireless = false
        val e = engine()
        e.start()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.WirelessDebuggingOff, e.status.value)
        assertEquals(0, launches())
        platform.wireless = true
        e.wirelessDebuggingChanged()
        advanceUntilIdle()
        assertEquals(1, launches())
        assertEquals(BuiltinShellStatus.Running, e.status.value)
    }

    @Test
    fun wirelessDebuggingOffIsTurnedOnWhenTheHelperIsNeeded() = runTest {
        platform.pairedFlag = true
        platform.wireless = false
        val e = engine(autoOn = autoOn())
        e.start()
        advanceUntilIdle()
        assertEquals(1, switchWrites)
        assertEquals(1, launches())
        assertEquals(BuiltinShellStatus.Running, e.status.value)
    }

    @Test
    fun revertedOnThisWifiStopsAndSaysSoUntilWifiChanges() = runTest {
        platform.pairedFlag = true
        platform.wireless = false
        revert = true
        val e = engine(autoOn = autoOn())
        e.start()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.WifiNotAllowed), e.status.value)
        assertEquals(1, switchWrites)
        assertEquals(0, launches())

        // The helper is needed and the switch changed again: no more writes (every write makes the system show a dialog)
        e.need()
        e.wirelessDebuggingChanged()
        advanceUntilIdle()
        assertEquals(1, switchWrites)
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.WifiNotAllowed), e.status.value)

        // Switched to a Wi-Fi network that was allowed before: write once more, and this time it stays on
        revert = false
        e.wifiAvailable()
        advanceUntilIdle()
        assertEquals(2, switchWrites)
        assertEquals(BuiltinShellStatus.Running, e.status.value)
    }

    @Test
    fun userRetryWritesAgainAfterARevert() = runTest {
        platform.pairedFlag = true
        platform.wireless = false
        revert = true
        val e = engine(autoOn = autoOn())
        e.retry()
        assertEquals(1, switchWrites)
        // The user allowed it in the system dialog and then tapped retry
        revert = false
        e.retry()
        assertEquals(2, switchWrites)
        assertEquals(BuiltinShellStatus.Running, e.status.value)
    }

    @Test
    fun switchOffInMikaNeverWrites() = runTest {
        platform.pairedFlag = true
        platform.wireless = false
        wants = false
        val e = engine(autoOn = autoOn())
        e.start()
        advanceUntilIdle()
        e.wifiAvailable()
        e.need()
        advanceUntilIdle()
        assertEquals(0, switchWrites)
        assertEquals(BuiltinShellStatus.WirelessDebuggingOff, e.status.value)
    }

    @Test
    fun withoutWifiWaitsAndTurnsOnWhenWifiComesBack() = runTest {
        platform.pairedFlag = true
        platform.wireless = false
        platform.wifi = false
        val e = engine(autoOn = autoOn())
        e.start()
        advanceUntilIdle()
        assertEquals(0, switchWrites)
        assertEquals(BuiltinShellStatus.WirelessDebuggingOff, e.status.value)

        platform.wifi = true
        e.wifiAvailable()
        advanceUntilIdle()
        assertEquals(1, switchWrites)
        assertEquals(BuiltinShellStatus.Running, e.status.value)
    }

    @Test
    fun launchedButNeverHandedOffIsHelperStartFailed() = runTest {
        platform.pairedFlag = true
        platform.deliverOnLaunch = false
        val e = engine(Backoff(maxAttempts = 1))
        e.retry()
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.HelperStartFailed), e.status.value)
    }

    @Test
    fun needLaunchesOnceEvenIfCalledRepeatedly() = runTest {
        platform.pairedFlag = true
        val e = engine()
        e.need()
        e.need()
        advanceUntilIdle()
        assertEquals(1, launches())
    }

    @Test
    fun unpairStopsHelperAndForgets() = runTest {
        platform.pairedFlag = true
        helper.value = "h"
        val e = engine()
        e.start()
        runCurrent()
        e.unpair()
        advanceUntilIdle()
        assertTrue(platform.calls.containsAll(listOf("stop", "forget", "paired=false")))
        assertEquals(BuiltinShellStatus.NotPaired, e.status.value)
        assertEquals(0, launches())
    }

    /** A helper started by the computer over USB is accepted even without pairing: the status is running and it is recorded as "started by the computer"; phone control works the same as when paired. */
    @Test
    fun usbStartedHelperRunsWithoutPairing() = runTest {
        val e = engine()
        e.start()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.NotPaired, e.status.value)
        helper.value = "usb"
        runCurrent()
        assertEquals(BuiltinShellStatus.Running, e.status.value)
        assertTrue(platform.usb)
        assertEquals(false, e.paired)
        assertEquals(0, launches())
    }

    /** A helper started by the computer arrives: also ask the local port to accept the key; once accepted, remember it, so it is asked only once. */
    @Test
    fun usbHandoffAsksLocalPortOnce() = runTest {
        platform.localPortAccepts = true
        val e = engine()
        e.start()
        helper.value = "usb"
        advanceUntilIdle()
        assertTrue(platform.localPort)
        assertEquals(HelperRestart.LocalPort, e.restart)
        helper.value = null
        advanceUntilIdle()
        helper.value = "usb"
        advanceUntilIdle()
        assertEquals(1, platform.calls.count { it == "authorizeLocal" })
    }

    @Test
    fun aNewUsbHandoffCanRetryFailedLocalAuthorization() = runTest {
        val e = engine()
        e.start()
        helper.value = "first-usb"
        runCurrent()
        assertFalse(platform.localPort)
        assertEquals(1, platform.calls.count { it == "authorizeLocal" })

        helper.value = null
        advanceUntilIdle()
        platform.localPortAccepts = true
        helper.value = "second-usb"
        advanceUntilIdle()

        assertTrue(platform.localPort)
        assertEquals(HelperRestart.LocalPort, e.restart)
        assertEquals(2, platform.calls.count { it == "authorizeLocal" })
    }

    @Test
    fun aSecondHandoffDoesNotDuplicateAnAuthorizationInProgress() = runTest {
        val answer = CompletableDeferred<Boolean>()
        platform.localPortAnswer = answer
        val e = engine()
        e.start()
        helper.value = "first-usb"
        runCurrent()
        helper.value = "second-usb"
        runCurrent()
        assertEquals(1, platform.calls.count { it == "authorizeLocal" })

        answer.complete(false)
        runCurrent()
        assertEquals(1, platform.calls.count { it == "authorizeLocal" })
    }

    /** The local port has accepted the key, no pairing: when the helper stops, Mika starts it again itself through the port; if the port is gone (after a reboot), ask the user to run the command again. */
    @Test
    fun localPortRestartsHelperAndFallsBackToUsbCommand() = runTest {
        platform.localPort = true
        val e = engine()
        e.start()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Running, e.status.value)
        assertEquals(1, platform.calls.count { it == "local" })
        assertEquals(0, launches())

        platform.localPortResult = AdbConnectionException.Reason.CONNECT_FAILED
        helper.value = null
        advanceUntilIdle()
        assertEquals(BuiltinShellFailure.UsbHelperStopped, (e.status.value as BuiltinShellStatus.Failed).reason)
        assertEquals(0, launches())
    }

    /** Without pairing, the helper started by the computer stopped: do not treat it as never set up; say it stopped; Mika does not start it itself (it cannot). */
    @Test
    fun usbHelperStoppingSaysSoAndDoesNotLaunch() = runTest {
        val e = engine()
        e.start()
        helper.value = "usb"
        runCurrent()
        helper.value = null
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.UsbHelperStopped), e.status.value)
        e.need()
        e.retry()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.UsbHelperStopped), e.status.value)
        assertEquals(0, launches())
        // Run the command again, not pair Wireless debugging
        assertEquals(BuiltinShellFix.RunUsbCommand, (e.status.value as BuiltinShellStatus.Failed).fix)
        assertEquals(HelperRestart.UsbCommand, e.restart)
    }

    /** Dropped in the middle of use (for example the helper is swapping in a new one to hand over): first show connecting, and only say it stopped if it is still not back after a while. */
    @Test
    fun usbHelperDropMidRunGetsAGraceBeforeStopped() = runTest {
        val e = engine()
        e.start()
        helper.value = "usb"
        runCurrent()
        helper.value = null
        runCurrent()
        assertEquals(BuiltinShellStatus.Connecting, e.status.value)
        advanceTimeBy(2_000)
        assertEquals(BuiltinShellStatus.Connecting, e.status.value)
        // Swap completed: the new helper hands over, and it never flashes "Stopped"
        helper.value = "usb2"
        runCurrent()
        assertEquals(BuiltinShellStatus.Running, e.status.value)
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Running, e.status.value)
        assertEquals(0, launches())
    }

    /** What brings the helper back after it stops: not set up, only ever started with the USB command, paired with Wireless debugging (paired takes precedence, even if last time it was started with the command). */
    @Test
    fun restartRouteFollowsHowTheHelperCameUp() = runTest {
        val e = engine()
        e.start()
        advanceUntilIdle()
        assertEquals(HelperRestart.None, e.restart)
        helper.value = "usb"
        runCurrent()
        assertEquals(HelperRestart.UsbCommand, e.restart)
        platform.pairedFlag = true
        assertEquals(HelperRestart.Wireless, e.restart)
    }

    /** After a restart (new process) the helper has not handed over: wait a while first (one still alive will come by itself), and say it stopped only if it never arrives. */
    @Test
    fun afterRestartUsbHelperGetsAGraceThenStopped() = runTest {
        platform.usb = true
        val e = engine()
        assertEquals(BuiltinShellStatus.Connecting, e.status.value)
        e.start()
        advanceTimeBy(2_000)
        assertEquals(BuiltinShellStatus.Connecting, e.status.value)
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.UsbHelperStopped), e.status.value)
        assertEquals(0, launches())
    }

    @Test
    fun usbHelperComingBackWithinGraceIsRunning() = runTest {
        platform.usb = true
        val e = engine()
        e.start()
        advanceTimeBy(1_000)
        helper.value = "usb"
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Running, e.status.value)
    }

    /** If paired, the watchdog restarts it over Wireless debugging as before, without prompting to run the command. */
    @Test
    fun pairedUsbHelperIsRestartedWireless() = runTest {
        platform.usb = true
        platform.pairedFlag = true
        val e = engine()
        e.start()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Running, e.status.value)
        assertEquals(1, launches())
    }

    /** Unpairing also forgets "started by the computer": afterwards it is not set up, not "stopped". */
    @Test
    fun unpairForgetsUsbStart() = runTest {
        val e = engine()
        e.start()
        helper.value = "usb"
        runCurrent()
        e.unpair()
        advanceUntilIdle()
        assertEquals(false, platform.usb)
        assertEquals(BuiltinShellStatus.NotPaired, e.status.value)
    }

    @Test
    fun discoveryReportsFoundPort() = runTest {
        val e = engine()
        e.startDiscovery()
        assertEquals(PairingDiscovery.Searching, e.pairingDiscovery.value)
        advanceUntilIdle()
        assertEquals(PairingDiscovery.Found(37000), e.pairingDiscovery.value)
        e.stopDiscovery()
        assertEquals(PairingDiscovery.Idle, e.pairingDiscovery.value)
    }

    /** Starting again while still searching (the user came back to pairing): the search time limit restarts from now, instead of ending at the time based on the first start. */
    @Test
    fun startingDiscoveryAgainRestartsTheSearchTime() = runTest {
        val e = engine()
        platform.pairingPorts = emptyList()
        e.startDiscovery()
        advanceTimeBy(9 * 60_000L)
        e.startDiscovery()
        advanceTimeBy(9 * 60_000L)
        assertEquals(PairingDiscovery.Searching, e.pairingDiscovery.value)
        advanceTimeBy(2 * 60_000L)
        assertEquals(PairingDiscovery.Idle, e.pairingDiscovery.value)
    }

    /** "Start the phone helper with root" is on: even without pairing, the watchdog starts the helper via su without touching Wireless debugging; it is not recorded as "started by the computer". */
    @Test
    fun rootStartLaunchesWithoutPairing() = runTest {
        platform.enableRoot()
        platform.wireless = false
        val e = engine()
        assertEquals(BuiltinShellStatus.Connecting, e.status.value)
        assertTrue(e.rootStart)
        e.start()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Running, e.status.value)
        assertEquals(1, suCalls())
        assertEquals(0, launches())
        assertEquals(false, platform.usb)
    }

    /** When the helper dies (or after a reboot), the watchdog starts it again itself via su, with no pairing and no computer. */
    @Test
    fun rootRestartsTheHelperAfterItDies() = runTest {
        platform.enableRoot()
        val e = engine()
        e.start()
        advanceUntilIdle()
        helper.value = null
        runCurrent()
        assertEquals(BuiltinShellStatus.Connecting, e.status.value)
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Running, e.status.value)
        assertEquals(2, suCalls())
    }

    /** When several routes are available, root goes first; if root cannot start it (here a handoff timeout) and it has been paired, Wireless debugging is next. */
    @Test
    fun rootIsPreferredAndWirelessIsTheFallback() = runTest {
        platform.enableRoot()
        platform.pairedFlag = true
        val e = engine()
        e.start()
        advanceUntilIdle()
        assertEquals(listOf("su"), platform.calls)
        helper.value = null
        platform.deliverOnLaunch = false
        advanceTimeBy(1_000)
        runCurrent()
        platform.deliverOnLaunch = true
        advanceUntilIdle()
        // Second time: su agreed but no handoff came, so it is started over Wireless debugging instead
        assertEquals(listOf("su", "su", "launch"), platform.calls)
        assertEquals(BuiltinShellStatus.Running, e.status.value)
    }

    /** su refused: record it, report "Root access was denied", and from then on do not ask su by itself (not even when the helper is needed) until the user taps retry. */
    @Test
    fun rootDenialIsRecordedAndNotRetriedUntilTheUserAsks() = runTest {
        platform.enableRoot()
        platform.suAnswers += SuAnswer.Denied
        val e = engine()
        e.start()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.RootDenied), e.status.value)
        assertEquals(SuAnswer.Denied, platform.answered)
        assertEquals(false, e.rootStart)
        e.need()
        advanceTimeBy(120_000)
        advanceUntilIdle()
        assertEquals(1, suCalls())
        assertEquals(BuiltinShellFix.Retry, (e.status.value as BuiltinShellStatus.Failed).fix)
        // The user tapped retry: the platform requests authorization again asynchronously; the helper is not started directly yet
        e.retry()
        assertEquals(BuiltinShellStatus.Connecting, e.status.value)
        assertEquals(1, suCalls())
        assertEquals("ask", platform.calls.last())
        // Only after authorization completes does the platform notify the engine, which then starts according to the new answer
        e.rootChanged()
        advanceUntilIdle()
        assertEquals(2, suCalls())
        assertEquals(BuiltinShellStatus.Running, e.status.value)
    }

    /** su not answering, or failing to switch to the shell identity, likewise stops repeated asking, and each reports its own reason. */
    @Test
    fun rootNoAnswerAndWrongUidStopAndSaySo() = runTest {
        platform.enableRoot()
        platform.suAnswers += SuAnswer.NoAnswer
        val e = engine()
        e.start()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.RootNoAnswer), e.status.value)
        platform.suAnswers += SuAnswer.WrongUid
        e.retry()
        e.rootChanged()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.RootNoShellUid), e.status.value)
        e.need()
        advanceUntilIdle()
        assertEquals(2, suCalls())
    }

    /** When paired and su refuses, go over Wireless debugging; the status is running (the root problem is shown on its item in settings). */
    @Test
    fun rootDeniedButPairedRunsOverWireless() = runTest {
        platform.enableRoot()
        platform.pairedFlag = true
        platform.suAnswers += SuAnswer.Denied
        val e = engine()
        e.start()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Running, e.status.value)
        assertEquals(listOf("su", "launch"), platform.calls)
        helper.value = null
        advanceUntilIdle()
        // No more asking su after a refusal
        assertEquals(listOf("su", "launch", "launch"), platform.calls)
    }

    /** "Start the phone helper with root" is on but su is gone: when not paired, say root can no longer be used. */
    @Test
    fun rootGoneSaysSo() = runTest {
        platform.enableRoot()
        platform.suPresent = false
        val e = engine()
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.RootUnavailable), e.status.value)
        e.start()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.RootUnavailable), e.status.value)
        assertEquals(0, suCalls())
    }

    /** Having only recorded that the user wants it still does not allow asking su automatically; there must already be an explicit authorization answer. */
    @Test
    fun rootStartNeverAsksWithoutStoredAuthorization() = runTest {
        platform.rootOn = true
        platform.answered = null
        val e = engine()
        e.start()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.NotPaired, e.status.value)
        assertEquals(0, suCalls())
    }

    /** The user authorizes or stops auto-start in settings: when the helper is absent, act on the new situation right away. */
    @Test
    fun rootSwitchChangesTakeEffectRightAway() = runTest {
        val e = engine()
        e.start()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.NotPaired, e.status.value)
        platform.enableRoot()
        e.rootChanged()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Running, e.status.value)
        assertEquals(1, suCalls())
        platform.rootOn = false
        helper.value = null
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.NotPaired, e.status.value)
        assertEquals(1, suCalls())
    }

    // ---- Shizuku transport and switching ----

    @Test
    fun shellTransportParseDefaultsToAuto() {
        assertEquals(ShellTransport.Auto, ShellTransport.parse(null))
        assertEquals(ShellTransport.Auto, ShellTransport.parse(""))
        assertEquals(ShellTransport.Auto, ShellTransport.parse("unknown"))
        assertEquals(ShellTransport.Auto, ShellTransport.parse("auto"))
        assertEquals(ShellTransport.WirelessDebugging, ShellTransport.parse("WirelessDebugging"))
        assertEquals(ShellTransport.WirelessDebugging, ShellTransport.parse("wirelessdebugging"))
        assertEquals(ShellTransport.Shizuku, ShellTransport.parse(" shizuku "))
    }

    @Test
    fun shizukuPlatformStateMapsReadyAndFailures() {
        assertFalse(ShizukuPlatformState.Unavailable.ready)
        assertEquals(BuiltinShellFailure.ShizukuNotInstalled, ShizukuPlatformState.Unavailable.failure())
        assertEquals(
            BuiltinShellFailure.ShizukuNotRunning,
            ShizukuPlatformState(installed = true, running = false, permissionGranted = false).failure(),
        )
        assertEquals(
            BuiltinShellFailure.ShizukuPermissionNeeded,
            ShizukuPlatformState(installed = true, running = true, permissionGranted = false).failure(),
        )
        val ready = ShizukuPlatformState(installed = true, running = true, permissionGranted = true)
        assertTrue(ready.ready)
        assertEquals(BuiltinShellFailure.ShizukuBindFailed, ready.failure())
        assertTrue(BuiltinShellFailures.retryable(BuiltinShellFailure.ShizukuBindFailed))
        assertFalse(BuiltinShellFailures.retryable(BuiltinShellFailure.ShizukuNotInstalled))
        assertFalse(BuiltinShellFailures.retryable(BuiltinShellFailure.ShizukuNotRunning))
        assertFalse(BuiltinShellFailures.retryable(BuiltinShellFailure.ShizukuPermissionNeeded))
    }

    @Test
    fun autoModeConnectsViaShizukuWithoutWifiOrPairing() = runTest {
        platform.wifi = false
        platform.wireless = false
        platform.pairedFlag = false
        platform.shizuku = ShizukuPlatformState(installed = true, running = true, permissionGranted = true)
        val e = engine()
        assertEquals(ShellTransport.Auto, e.transport)
        assertTrue(e.shizukuStart)
        assertEquals(HelperRestart.Shizuku, e.restart)
        assertEquals(BuiltinShellStatus.Connecting, e.status.value)

        e.start()
        runCurrent()
        assertEquals(BuiltinShellStatus.Running, e.status.value)
        assertEquals(1, shizukuCalls())
        assertEquals(0, launches())
        assertEquals(0, suCalls())
        assertFalse(platform.usb)
        assertEquals(null, e.lastError)
    }

    @Test
    fun autoModeFallsBackToWirelessWhenShizukuNotRunningPermissionMissingOrBindFails() = runTest {
        platform.pairedFlag = true
        platform.shizuku = ShizukuPlatformState(installed = true, running = false, permissionGranted = true)
        val scope1 = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val e1 = BuiltinShellEngine(platform, helper, scope1, StandardTestDispatcher(testScheduler), Backoff(baseMs = 1_000, maxMs = 8_000, maxAttempts = 3), graceMs = 3_000, handoffTimeoutMs = 10_000)
        assertEquals(HelperRestart.Wireless, e1.restart)
        e1.start()
        advanceUntilIdle()
        assertEquals(0, shizukuCalls())
        assertEquals(1, launches())
        assertEquals(BuiltinShellStatus.Running, e1.status.value)
        scope1.coroutineContext[kotlinx.coroutines.Job]?.cancel()

        helper.value = null
        platform.calls.clear()
        platform.shizuku = ShizukuPlatformState(installed = true, running = true, permissionGranted = false)
        val scope2 = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val e2 = BuiltinShellEngine(platform, helper, scope2, StandardTestDispatcher(testScheduler), Backoff(baseMs = 1_000, maxMs = 8_000, maxAttempts = 3), graceMs = 3_000, handoffTimeoutMs = 10_000)
        e2.start()
        advanceUntilIdle()
        assertEquals(0, shizukuCalls())
        assertEquals(1, launches())
        assertEquals(BuiltinShellStatus.Running, e2.status.value)
        scope2.coroutineContext[kotlinx.coroutines.Job]?.cancel()

        helper.value = null
        platform.calls.clear()
        platform.shizuku = ShizukuPlatformState(installed = true, running = true, permissionGranted = true)
        platform.shizukuResults += BuiltinShellFailure.ShizukuBindFailed
        val e3 = engine()
        e3.start()
        advanceUntilIdle()
        assertEquals(listOf("shizuku", "launch"), platform.calls)
        assertEquals(BuiltinShellStatus.Running, e3.status.value)
        assertEquals(null, e3.lastError)
    }

    @Test
    fun autoModeStopsInFlightShizukuBeforeFallingBackToWirelessOnTimeout() = runTest {
        platform.pairedFlag = true
        platform.shizuku = ShizukuPlatformState(installed = true, running = true, permissionGranted = true)
        platform.deliverOnShizukuLaunch = false
        platform.deliverOnLaunch = true
        val e = engine()
        e.start()
        advanceUntilIdle()
        assertEquals(listOf("shizuku", "stop", "launch"), platform.calls)
        assertEquals(BuiltinShellStatus.Running, e.status.value)
        assertEquals("binder", helper.value)
        assertEquals(null, e.lastError)
    }

    @Test
    fun autoModeReportsShizukuNotRunningWhenInstalledAndUnpairedThenConnectsOnRetryAndShizukuChanged() = runTest {
        platform.pairedFlag = false
        platform.shizuku = ShizukuPlatformState(installed = true, running = false, permissionGranted = true)
        val e = engine()
        assertEquals(HelperRestart.Shizuku, e.restart)
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.ShizukuNotRunning), e.status.value)
        e.start()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.ShizukuNotRunning), e.status.value)
        assertEquals(BuiltinShellFix.Retry, (e.status.value as BuiltinShellStatus.Failed).fix)
        assertEquals(0, shizukuCalls())
        assertEquals(0, launches())

        // After Shizuku starts, tapping retry connects directly
        platform.shizuku = ShizukuPlatformState(installed = true, running = true, permissionGranted = true)
        e.retry()
        advanceUntilIdle()
        assertEquals(1, shizukuCalls())
        assertEquals(BuiltinShellStatus.Running, e.status.value)

        // Later Shizuku stops and the helper disconnects: report ShizukuNotRunning, and connect automatically after Shizuku comes back up and notifies the engine
        platform.shizuku = ShizukuPlatformState(installed = true, running = false, permissionGranted = true)
        helper.value = null
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.ShizukuNotRunning), e.status.value)
        assertFalse(platform.usb)

        platform.shizuku = ShizukuPlatformState(installed = true, running = true, permissionGranted = true)
        e.shizukuChanged()
        advanceUntilIdle()
        assertEquals(2, shizukuCalls())
        assertEquals(BuiltinShellStatus.Running, e.status.value)
    }

    @Test
    fun shizukuModeReportsAllShizukuFailuresWithoutWirelessOrRootFallback() = runTest {
        platform.transportMode = ShellTransport.Shizuku
        platform.pairedFlag = true
        platform.enableRoot()

        platform.shizuku = ShizukuPlatformState.Unavailable
        val notInstalled = engine()
        assertEquals(HelperRestart.Shizuku, notInstalled.restart)
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.ShizukuNotInstalled), notInstalled.status.value)
        notInstalled.start()
        advanceUntilIdle()
        notInstalled.retry()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.ShizukuNotInstalled), notInstalled.status.value)
        assertEquals(0, launches())
        assertEquals(0, suCalls())
        assertEquals(0, shizukuCalls())

        platform.shizuku = ShizukuPlatformState(installed = true, running = false, permissionGranted = false)
        val notRunning = engine()
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.ShizukuNotRunning), notRunning.status.value)

        platform.shizuku = ShizukuPlatformState(installed = true, running = true, permissionGranted = false)
        val noPerm = engine()
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.ShizukuPermissionNeeded), noPerm.status.value)

        platform.shizuku = ShizukuPlatformState(installed = true, running = true, permissionGranted = true)
        platform.shizukuResults += List(10) { BuiltinShellFailure.ShizukuBindFailed }
        val bindFailed = engine()
        bindFailed.start()
        advanceUntilIdle()
        assertEquals(3, shizukuCalls())
        assertEquals(0, launches())
        assertEquals(0, suCalls())
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.ShizukuBindFailed), bindFailed.status.value)
        assertEquals("shizuku: ShizukuBindFailed", bindFailed.lastError)

        // When the launch returns null but no handoff ever arrives, report ShizukuBindFailed on timeout
        platform.calls.clear()
        platform.shizukuResults.clear()
        platform.deliverOnShizukuLaunch = false
        val handoffTimeout = engine(backoff = Backoff(maxAttempts = 1))
        handoffTimeout.retry()
        assertEquals(BuiltinShellStatus.Failed(BuiltinShellFailure.ShizukuBindFailed), handoffTimeout.status.value)
        assertEquals("helper handoff timed out (shizuku)", handoffTimeout.lastError)
        assertEquals(0, launches())
        assertEquals(0, suCalls())
    }

    @Test
    fun wirelessDebuggingModeIgnoresReadyShizuku() = runTest {
        platform.transportMode = ShellTransport.WirelessDebugging
        platform.shizuku = ShizukuPlatformState(installed = true, running = true, permissionGranted = true)
        platform.pairedFlag = false
        val unpaired = engine()
        assertEquals(ShellTransport.WirelessDebugging, unpaired.transport)
        assertFalse(unpaired.shizukuStart)
        assertEquals(HelperRestart.None, unpaired.restart)
        unpaired.start()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.NotPaired, unpaired.status.value)
        unpaired.shizukuChanged()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.NotPaired, unpaired.status.value)
        assertEquals(0, shizukuCalls())

        platform.pairedFlag = true
        val paired = engine()
        assertFalse(paired.shizukuStart)
        assertEquals(HelperRestart.Wireless, paired.restart)
        paired.start()
        advanceUntilIdle()
        assertEquals(0, shizukuCalls())
        assertEquals(1, launches())
        assertEquals(BuiltinShellStatus.Running, paired.status.value)
    }

    @Test
    fun selectTransportSwitchesBetweenShizukuAndWirelessDebugging() = runTest {
        platform.pairedFlag = true
        platform.shizuku = ShizukuPlatformState(installed = true, running = true, permissionGranted = true)
        val e = engine()
        e.start()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Running, e.status.value)
        assertEquals("shizuku", helper.value)
        assertEquals(1, shizukuCalls())

        // Switching to the same transport does not restart the helper
        e.selectTransport(ShellTransport.Auto)
        advanceUntilIdle()
        assertEquals(0, platform.calls.count { it == "stop" })

        // Switching to Wireless debugging only: stop the helper started by Shizuku and restart it over Wireless debugging immediately
        e.selectTransport(ShellTransport.WirelessDebugging)
        runCurrent()
        assertEquals(1, launches())
        assertEquals("binder", helper.value)
        assertEquals(BuiltinShellStatus.Running, e.status.value)

        // Switching to Shizuku only: stop the Wireless debugging helper and restart it through Shizuku immediately
        e.selectTransport(ShellTransport.Shizuku)
        runCurrent()
        assertEquals(2, shizukuCalls())
        assertEquals("shizuku", helper.value)
        assertEquals(BuiltinShellStatus.Running, e.status.value)

        // Switching to Wireless debugging only while not paired: stop the helper and go back to NotPaired
        platform.pairedFlag = false
        e.selectTransport(ShellTransport.WirelessDebugging)
        advanceUntilIdle()
        assertEquals(null, helper.value)
        assertEquals(BuiltinShellStatus.NotPaired, e.status.value)
    }
}
