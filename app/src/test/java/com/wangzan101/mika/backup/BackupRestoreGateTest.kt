// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.backup

import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * The in-process restore marker: empty until an import succeeds, and kept from then on (until the process ends).
 * Asserted in order within a single test: the marker is process-wide, and another test running first would change it too.
 */
class BackupRestoreGateTest {
    private val manifest = BackupManifest(appVersionName = "0.1.55", appVersionCode = 56, exportedAtEpochMs = 0, entries = emptyList())

    @Test fun marksTheRestoredBackupFromTheMomentAnImportSucceeds() {
        assertNull(BackupRestoreGate.restored.value)
        BackupRestoreGate.markRestored(manifest)
        assertSame(manifest, BackupRestoreGate.restored.value)
    }
}
