// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.backup

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Test

class StorageUsageTest {
    @Test
    fun sumsEachItemAcrossItsDirsLargestFirstAndSkipsLinks() {
        val root = Files.createTempDirectory("storage").toFile()
        try {
            val runs = File(root, "runs/r1/screens").apply { mkdirs() }
            File(runs, "a.png").writeBytes(ByteArray(300))
            val externalRuns = File(root, "ext/runs").apply { mkdirs() }
            File(externalRuns, "b.png").writeBytes(ByteArray(200))
            val conv = File(root, "conversations").apply { mkdirs() }
            File(conv, "c.json").writeBytes(ByteArray(100))
            // Links pointing elsewhere are not counted
            Files.createSymbolicLink(File(conv, "link").toPath(), runs.toPath())

            val out = StorageUsage.measure(
                mapOf(
                    StorageItem.CONVERSATIONS to listOf(conv),
                    StorageItem.RUNS to listOf(File(root, "runs"), externalRuns),
                    StorageItem.CACHE to listOf(File(root, "missing")),
                ),
            )

            assertEquals(
                listOf(
                    StorageEntry(StorageItem.RUNS, 500),
                    StorageEntry(StorageItem.CONVERSATIONS, 100),
                    StorageEntry(StorageItem.CACHE, 0),
                ),
                out,
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun anythingNotListedLandsInOtherSoTheTotalIsTheRealUsage() {
        val root = Files.createTempDirectory("storage").toFile()
        try {
            val conv = File(root, "files/conversations").apply { mkdirs() }
            File(conv, "c.json").writeBytes(ByteArray(100))
            // A directory not listed separately (e.g. a newly added feature): not in any item, so it should go into "Other"
            File(root, "files/new-feature").apply { mkdirs() }.let { File(it, "big.bin").writeBytes(ByteArray(700)) }

            val out = StorageUsage.measure(mapOf(StorageItem.CONVERSATIONS to listOf(conv)), roots = listOf(root))

            assertEquals(listOf(StorageEntry(StorageItem.OTHER, 700), StorageEntry(StorageItem.CONVERSATIONS, 100)), out)
            assertEquals(800L, out.sumOf { it.bytes })
        } finally {
            root.deleteRecursively()
        }
    }
}
