// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.device.shell

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecoveryPermissionsTest {
    // The package name is given by the caller, not hard-coded
    private val pkg = "org.example.app"
    private val mika = PermissionCommands.accessibilityService(pkg)
    private val other = "com.example.reader/.ReaderService"

    private class Store(initial: RecoveryConsent = RecoveryConsent()) : RecoveryConsentStore {
        override val consent = MutableStateFlow(initial)
        override fun save(consent: RecoveryConsent) { this.consent.value = consent }
    }

    /** Fake runner: records the commands run (without the exit-code wrapper); [a11y] is the system's accessibility list; [failAt] makes the Nth command (counting from 1) fail. */
    private class FakeShell(var a11y: String? = null, val failOn: String? = null, val failAt: Int? = null) : ShellCommandRunner {
        private val PUT_LIST = "settings put secure enabled_accessibility_services "
        private val DELETE_LIST = "settings delete secure enabled_accessibility_services"
        val ran = mutableListOf<String>()
        override suspend fun exec(command: String): String {
            if (command == PermissionCommands.READ_ACCESSIBILITY) return (a11y ?: "null") + "\n"
            val bare = command.substringBefore(" 2>&1;")
            ran += bare
            val code = if (failOn != null && bare.contains(failOn) || ran.size == failAt) 255 else 0
            // A successfully written list is kept as is, so later reads get the new one
            if (code == 0 && bare.startsWith(PUT_LIST)) a11y = bare.removePrefix(PUT_LIST).trim('\'')
            if (code == 0 && bare == DELETE_LIST) a11y = null
            return (if (code == 0) "" else "Exception occurred\n") + PermissionCommands.EXIT_MARK + code + "\n"
        }
    }

    @Test
    fun accessibilityComponentKeepsTheClassNamespaceWithAnApplicationIdSuffix() {
        assertEquals("com.wangzan101.mika/.a11y.MikaAccessibilityService", PermissionCommands.accessibilityService("com.wangzan101.mika"))
        assertEquals(
            "com.wangzan101.mika.compat/com.wangzan101.mika.a11y.MikaAccessibilityService",
            PermissionCommands.accessibilityService("com.wangzan101.mika.compat"),
        )
    }

    @Test
    fun commandsAreTheExpectedShellCommands() {
        assertEquals("pm grant $pkg android.permission.WRITE_SECURE_SETTINGS", PermissionCommands.grantWriteSecureSettings(pkg))
        assertEquals("pm revoke $pkg android.permission.WRITE_SECURE_SETTINGS", PermissionCommands.revokeWriteSecureSettings(pkg))
        assertEquals("cmd deviceidle whitelist +$pkg", PermissionCommands.whitelistAdd(pkg))
        assertEquals("cmd deviceidle whitelist -$pkg", PermissionCommands.whitelistRemove(pkg))
        assertEquals(
            listOf("settings put secure enabled_accessibility_services '$other:$mika'", "settings put secure accessibility_enabled 1"),
            PermissionCommands.writeAccessibility("$other:$mika"),
        )
        // The list is empty: delete the entry and turn off the master switch, leaving no empty string
        assertEquals(
            listOf("settings delete secure enabled_accessibility_services", "settings put secure accessibility_enabled 0"),
            PermissionCommands.writeAccessibility(""),
        )
    }

    @Test
    fun quotingSurvivesOddCharacters() {
        assertEquals("'a\$b'", PermissionCommands.quote("a\$b"))
        assertEquals("'it'\\''s'", PermissionCommands.quote("it's"))
    }

    @Test
    fun exitCodeParsing() {
        assertEquals(0, PermissionCommands.exitCode("Added: x\n${PermissionCommands.EXIT_MARK}0\n"))
        assertEquals(255, PermissionCommands.exitCode("boom\n${PermissionCommands.EXIT_MARK}255"))
        assertEquals(null, PermissionCommands.exitCode("no marker at all"))
        assertTrue(PermissionCommands.checked("pm grant x y").endsWith("2>&1; echo ${PermissionCommands.EXIT_MARK}\$?"))
    }

    private val all = RecoveryCapability.entries.toSet()
    private val a11y = RecoveryCapability.Accessibility
    private val battery = RecoveryCapability.BatteryWhitelist
    private val restore = RecoveryCapability.RestoreAfterReboot
    private val autoOn = RecoveryCapability.AutoWirelessDebugging

    @Test
    fun turningOnRunsItsCommandsAndRecordsIt() = runTest {
        val shell = FakeShell(a11y = other)
        val store = Store(RecoveryConsent(declined = all))
        val p = RecoveryPermissions({ shell }, store, pkg)

        assertEquals(PermissionResult.Done, p.set(a11y, true))
        assertEquals(PermissionCommands.writeAccessibility("$other:$mika"), shell.ran)
        assertEquals(PermissionResult.Done, p.set(battery, true))
        assertEquals(PermissionResult.Done, p.set(restore, true))
        assertEquals(RecoveryConsent(applied = setOf(a11y, battery, restore), declined = setOf(autoOn)), store.consent.value)
        assertTrue(PermissionCommands.whitelistAdd(pkg) in shell.ran)
        assertTrue(PermissionCommands.grantWriteSecureSettings(pkg) in shell.ran)
    }

    @Test
    fun switchOffRevertsOnlyThatOneThingAndRemembersTheChoice() = runTest {
        val shell = FakeShell(a11y = "$other:$mika")
        val store = Store(RecoveryConsent(applied = setOf(a11y, battery, restore), declined = setOf(autoOn)))
        val p = RecoveryPermissions({ shell }, store, pkg)

        assertEquals(PermissionResult.Done, p.set(battery, false))
        assertEquals(listOf(PermissionCommands.whitelistRemove(pkg)), shell.ran)
        assertEquals(RecoveryConsent(applied = setOf(a11y, restore), declined = setOf(battery, autoOn)), store.consent.value)

        shell.ran.clear()
        p.set(restore, false)
        assertEquals(listOf(PermissionCommands.revokeWriteSecureSettings(pkg)), shell.ran)

        shell.ran.clear()
        p.set(a11y, false)
        assertEquals(PermissionCommands.writeAccessibility(other), shell.ran)
        assertEquals(RecoveryConsent(declined = all), store.consent.value)
    }

    @Test
    fun withoutRunnerChoicesAreRecordedButNothingRuns() = runTest {
        val store = Store(RecoveryConsent(declined = setOf(a11y)))
        val p = RecoveryPermissions({ null }, store, pkg)
        // Turning on: first record that it is wanted, prompt to finish setup first, and apply it when the connection becomes available
        assertEquals(PermissionResult.NoRunner, p.set(a11y, true))
        assertTrue(store.consent.value.wants(a11y))
        assertEquals(listOf(a11y, battery, restore, autoOn), store.consent.value.pending)
        // Turning off one that never took effect: nothing to revoke, so recording it is enough to count as done
        assertEquals(PermissionResult.Done, p.set(battery, false))
        assertEquals(RecoveryConsent(declined = setOf(battery)), store.consent.value)
    }

    @Test
    fun withoutRunnerAnAppliedOneCannotBeTurnedOff() = runTest {
        val store = Store(RecoveryConsent(applied = setOf(battery)))
        assertEquals(PermissionResult.NoRunner, RecoveryPermissions({ null }, store, pkg).set(battery, false))
        assertEquals(RecoveryConsent(applied = setOf(battery)), store.consent.value)
    }

    @Test
    fun failedCommandKeepsTheOldState() = runTest {
        val store = Store(RecoveryConsent(declined = setOf(restore)))
        val p = RecoveryPermissions({ FakeShell(failOn = "pm grant") }, store, pkg)
        val r = p.set(restore, true)
        assertTrue(r is PermissionResult.Failed)
        assertEquals(RecoveryConsent(declined = setOf(restore)), store.consent.value)
    }

    /** A failure carries which command and what the system said (without the exit-code marker and stack trace), the same on both paths: flipping the switch and applying automatically. */
    @Test
    fun failureCarriesTheCommandAndTheSystemReason() = runTest {
        val shell = ShellCommandRunner { cmd ->
            if (cmd.startsWith("pm grant")) {
                "Exception occurred while executing 'grant':\njava.lang.SecurityException: grant blocked by permission monitor\n" +
                    "\tat com.android.server.pm.Foo.bar(Foo.java:1)\n${PermissionCommands.EXIT_MARK}255\n"
            } else "null\n${PermissionCommands.EXIT_MARK}0\n"
        }
        val expected = "${PermissionCommands.grantWriteSecureSettings(pkg)}: Exception occurred while executing 'grant': " +
            "java.lang.SecurityException: grant blocked by permission monitor"
        assertEquals(PermissionResult.Failed(expected), RecoveryPermissions({ shell }, Store(), pkg).set(restore, true))

        val p = RecoveryPermissions({ shell }, Store(), pkg)
        assertEquals(PermissionResult.Failed(expected), p.applyPending())
        assertEquals(mapOf(restore to expected, autoOn to expected), p.autoFailed.value)
        // When nothing was said, report the exit code; when the connection broke, report the exception
        assertEquals("exit 1", PermissionCommands.reason("${PermissionCommands.EXIT_MARK}1\n"))
        assertEquals(PermissionResult.Failed("connection closed"), RecoveryPermissions({ ShellCommandRunner { error("connection closed") } }, Store(), pkg).set(battery, true))
    }

    @Test
    fun runnerThatThrowsIsAFailureNotACrash() = runTest {
        val store = Store()
        val p = RecoveryPermissions({ ShellCommandRunner { error("connection closed") } }, store, pkg)
        assertTrue(p.set(battery, true) is PermissionResult.Failed)
        assertEquals(RecoveryConsent(), store.consent.value)
    }

    @Test
    fun applyPendingTurnsOnUntouchedOnesOnly() = runTest {
        val shell = FakeShell(a11y = other)
        // The user turned off the battery allowlist by hand; the two items that need the permission to modify system settings took effect long ago
        val store = Store(RecoveryConsent(applied = setOf(restore, autoOn), declined = setOf(battery)))
        val p = RecoveryPermissions({ shell }, store, pkg)

        assertEquals(PermissionResult.Done, p.applyPending())
        assertEquals(PermissionCommands.writeAccessibility("$other:$mika"), shell.ran)
        assertEquals(RecoveryConsent(applied = setOf(a11y, restore, autoOn), declined = setOf(battery)), store.consent.value)
        assertTrue(p.autoFailed.value.isEmpty())

        // All in effect: running it again runs nothing
        shell.ran.clear()
        assertEquals(PermissionResult.Done, p.applyPending())
        assertTrue(shell.ran.isEmpty())
    }

    @Test
    fun applyPendingWithoutRunnerDoesNothing() = runTest {
        val store = Store()
        val p = RecoveryPermissions({ null }, store, pkg)
        assertEquals(PermissionResult.NoRunner, p.applyPending())
        assertEquals(RecoveryConsent(), store.consent.value)
        assertTrue(p.autoFailed.value.isEmpty())
    }

    @Test
    fun applyPendingRecordsFailuresQuietlyAndClearsThemLater() = runTest {
        var shell = FakeShell(failOn = "deviceidle")
        val store = Store()
        val p = RecoveryPermissions({ shell }, store, pkg)

        assertTrue(p.applyPending() is PermissionResult.Failed)
        // One item failing does not block the others
        assertEquals(RecoveryConsent(applied = setOf(a11y, restore, autoOn)), store.consent.value)
        assertEquals(setOf(battery), p.autoFailed.value.keys)

        shell = FakeShell()
        assertEquals(PermissionResult.Done, p.applyPending())
        assertEquals(listOf(PermissionCommands.whitelistAdd(pkg)), shell.ran)
        assertTrue(p.autoFailed.value.isEmpty())
    }

    @Test
    fun appliesEachTimeTheHelperBecomesRunning() = runTest {
        val shell = FakeShell()
        val status = MutableStateFlow<BuiltinShellStatus>(BuiltinShellStatus.NotPaired)
        val store = Store(RecoveryConsent(declined = setOf(a11y, restore, autoOn)))
        val p = RecoveryPermissions({ shell }, store, pkg)
        val job = launch { p.applyWhenRunning(status) }

        runCurrent()
        assertTrue(shell.ran.isEmpty())
        status.value = BuiltinShellStatus.Connecting
        runCurrent()
        assertTrue(shell.ran.isEmpty())

        status.value = BuiltinShellStatus.Running
        runCurrent()
        assertEquals(listOf(PermissionCommands.whitelistAdd(pkg)), shell.ran)

        // Dropped and restarted: it was revoked in the meantime (e.g. unpaired and paired again), so apply once more
        status.value = BuiltinShellStatus.Connecting
        runCurrent()
        store.save(store.consent.value.copy(applied = emptySet()))
        status.value = BuiltinShellStatus.Running
        runCurrent()
        assertEquals(listOf(PermissionCommands.whitelistAdd(pkg), PermissionCommands.whitelistAdd(pkg)), shell.ran)
        job.cancel()
    }

    @Test
    fun explicitExitDefersAutomaticPermissionsUntilManualLaunch() = runTest {
        val shell = FakeShell()
        val status = MutableStateFlow(BuiltinShellStatus.Running)
        val active = MutableStateFlow(false)
        val store = Store(RecoveryConsent(declined = setOf(a11y, restore, autoOn)))
        val p = RecoveryPermissions({ shell }, store, pkg)
        val job = launch { p.applyWhenRunning(status, active) }
        runCurrent()
        assertTrue(shell.ran.isEmpty())
        active.value = true
        runCurrent()
        assertEquals(listOf(PermissionCommands.whitelistAdd(pkg)), shell.ran)
        job.cancel()
    }

    @Test
    fun unpairRevokesEverythingThatWasApplied() = runTest {
        val shell = FakeShell(a11y = "$mika:$other")
        val store = Store(RecoveryConsent(applied = all))
        val p = RecoveryPermissions({ shell }, store, pkg)

        assertEquals(PermissionResult.Done, p.revokeAll())
        assertEquals(RecoveryConsent(), store.consent.value)
        assertTrue(PermissionCommands.revokeWriteSecureSettings(pkg) in shell.ran)
        assertTrue(PermissionCommands.whitelistRemove(pkg) in shell.ran)
        assertTrue(shell.ran.containsAll(PermissionCommands.writeAccessibility(other)))
    }

    @Test
    fun theTwoSwitchesThatTurnOnWirelessDebuggingShareOnePermission() = runTest {
        val shell = FakeShell()
        val store = Store(RecoveryConsent(applied = setOf(restore, autoOn)))
        val p = RecoveryPermissions({ shell }, store, pkg)

        // Another item still needs the permission to modify system settings: turning this one off is only recorded, not revoked
        assertEquals(PermissionResult.Done, p.set(restore, false))
        assertEquals(emptyList<String>(), shell.ran)
        assertEquals(RecoveryConsent(applied = setOf(autoOn), declined = setOf(restore)), store.consent.value)
        // Revoked only when both are turned off
        assertEquals(PermissionResult.Done, p.set(autoOn, false))
        assertEquals(listOf(PermissionCommands.revokeWriteSecureSettings(pkg)), shell.ran)
        assertEquals(RecoveryConsent(declined = setOf(restore, autoOn)), store.consent.value)
        // Turning on either one needs this permission
        shell.ran.clear()
        assertEquals(PermissionResult.Done, p.set(autoOn, true))
        assertEquals(listOf(PermissionCommands.grantWriteSecureSettings(pkg)), shell.ran)
    }

    @Test
    fun unpairRevokesTheSharedPermissionOnce() = runTest {
        val shell = FakeShell()
        val p = RecoveryPermissions({ shell }, Store(RecoveryConsent(applied = setOf(restore, autoOn))), pkg)
        assertEquals(PermissionResult.Done, p.revokeAll())
        assertEquals(listOf(PermissionCommands.revokeWriteSecureSettings(pkg)), shell.ran)
    }

    @Test
    fun unpairLeavesAloneWhatMikaNeverTurnedOn() = runTest {
        // Accessibility the user turned on in the system, or a battery allowlist entry they added themselves, was not granted here, so unpairing leaves it alone
        val shell = FakeShell(a11y = "$mika:$other")
        val p = RecoveryPermissions({ shell }, Store(), pkg)
        p.revokeAll()
        assertEquals(listOf(PermissionCommands.revokeWriteSecureSettings(pkg)), shell.ran)
    }

    @Test
    fun unpairThenRePairKeepsTheUsersChoices() = runTest {
        val shell = FakeShell(a11y = other)
        val store = Store(RecoveryConsent(applied = setOf(a11y, restore), declined = setOf(battery)))
        val p = RecoveryPermissions({ shell }, store, pkg)

        p.revokeAll()
        // What is revoked is the applied state, not the user's choice: something not turned off does not become "turned off by hand" because of it
        assertEquals(RecoveryConsent(declined = setOf(battery)), store.consent.value)

        shell.ran.clear()
        shell.a11y = other
        assertEquals(PermissionResult.Done, p.applyPending())
        assertEquals(RecoveryConsent(applied = setOf(a11y, restore, autoOn), declined = setOf(battery)), store.consent.value)
        assertFalse(PermissionCommands.whitelistAdd(pkg) in shell.ran)
    }

    @Test
    fun unpairClearsAppliedEvenWithoutRunnerOrOnFailure() = runTest {
        val store = Store(RecoveryConsent(applied = setOf(a11y, restore)))
        assertEquals(PermissionResult.NoRunner, RecoveryPermissions({ null }, store, pkg).revokeAll())
        assertEquals(RecoveryConsent(), store.consent.value)

        val store2 = Store(RecoveryConsent(applied = setOf(battery, restore)))
        val shell = FakeShell(failOn = "deviceidle")
        assertTrue(RecoveryPermissions({ shell }, store2, pkg).revokeAll() is PermissionResult.Failed)
        assertEquals(RecoveryConsent(), store2.consent.value)
        // One item failing does not block the others
        assertTrue(PermissionCommands.revokeWriteSecureSettings(pkg) in shell.ran)
    }

    @Test
    fun consentHelpers() {
        // Nothing recorded: every item is wanted by default and none has taken effect yet
        val fresh = RecoveryConsent()
        assertTrue(RecoveryCapability.entries.all(fresh::wants))
        assertEquals(RecoveryCapability.entries, fresh.pending)

        val c = fresh.chose(battery, false).withApplied(a11y, true)
        assertFalse(c.wants(battery))
        assertTrue(c.isApplied(a11y))
        assertEquals(listOf(restore, autoOn), c.pending)
        assertEquals(fresh, c.chose(battery, true).withApplied(a11y, false))
    }

    @Test
    fun restartAccessibilityRemovesThenAddsBackKeepingOthers() = runTest {
        val shell = FakeShell(a11y = "$other:$mika:com.example.b/.B")
        val store = Store(RecoveryConsent(applied = setOf(a11y)))
        val p = RecoveryPermissions({ shell }, store, pkg)

        assertEquals(PermissionResult.Done, p.restartAccessibility(gapMs = 1_000))
        assertEquals(
            PermissionCommands.writeAccessibility("$other:com.example.b/.B") +
                PermissionCommands.writeAccessibility("$other:com.example.b/.B:$mika"),
            shell.ran,
        )
        // Not turning a capability on or revoking it: the record is unchanged
        assertEquals(RecoveryConsent(applied = setOf(a11y)), store.consent.value)
    }

    @Test
    fun restartAccessibilityWhenMikaIsTheOnlyService() = runTest {
        val shell = FakeShell(a11y = mika)
        assertEquals(PermissionResult.Done, RecoveryPermissions({ shell }, Store(), pkg).restartAccessibility(0))
        assertEquals(PermissionCommands.writeAccessibility("") + PermissionCommands.writeAccessibility(mika), shell.ran)
    }

    @Test
    fun restartAccessibilityAddsItBackWhenMissing() = runTest {
        val shell = FakeShell(a11y = other)
        assertEquals(PermissionResult.Done, RecoveryPermissions({ shell }, Store(), pkg).restartAccessibility(0))
        assertEquals(PermissionCommands.writeAccessibility("$other:$mika"), shell.ran)
        assertEquals(PermissionResult.NoRunner, RecoveryPermissions({ null }, Store(), pkg).restartAccessibility(0))
    }

    @Test
    fun restartAccessibilityStopsWhenRemovalFails() = runTest {
        val shell = FakeShell(a11y = "$other:$mika", failOn = "enabled_accessibility_services")
        assertTrue(RecoveryPermissions({ shell }, Store(), pkg).restartAccessibility(0) is PermissionResult.Failed)
        assertEquals(1, shell.ran.size)
    }

    @Test
    fun restartAccessibilityRestoresTheListWhenAddingBackFails() = runTest {
        // Removal succeeded (commands 1 and 2), command 3 fails when adding it back: write back the original list together with the master switch, and still report failure
        val shell = FakeShell(a11y = "$other:$mika", failAt = 3)
        assertTrue(RecoveryPermissions({ shell }, Store(), pkg).restartAccessibility(0) is PermissionResult.Failed)
        assertEquals(
            PermissionCommands.writeAccessibility(other) + PermissionCommands.writeAccessibility("$other:$mika").first() +
                PermissionCommands.writeAccessibility("$other:$mika"),
            shell.ran,
        )
        assertEquals("$other:$mika", shell.a11y)
    }

    @Test
    fun pausedMikaGetsNothingTurnedOnOrRestarted() = runTest {
        val shell = FakeShell(a11y = "$other:$mika")
        // By default every item is wanted and none is turned on yet: when not paused, applyPending would turn them on.
        val p = RecoveryPermissions({ shell }, Store(), pkg, paused = { true })
        assertTrue(p.applyPending() is PermissionResult.Failed)
        assertTrue(p.restartAccessibility(0) is PermissionResult.Failed)
        assertTrue(shell.ran.isEmpty())
    }

    @Test
    fun pausingDuringTheRestartGapLeavesAccessibilityOff() = runTest {
        // After Mika was removed (the first two commands) and before it was added back, the user paused Mika: do not add it back.
        val shell = FakeShell(a11y = "$other:$mika")
        val p = RecoveryPermissions({ shell }, Store(), pkg, paused = { shell.ran.size >= 2 })
        assertTrue(p.restartAccessibility(gapMs = 1_000) is PermissionResult.Failed)
        assertEquals(PermissionCommands.writeAccessibility(other), shell.ran)
        assertEquals(other, shell.a11y)
    }
}
