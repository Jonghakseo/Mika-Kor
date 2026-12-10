// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.sandbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentsNamingTest {
    @Test fun stripsSeparatorsKeepsChinese() {
        assertEquals("报表 (1).csv", Attachments.safeName("报表 (1).csv"))
        assertEquals("etcpasswd", Attachments.safeName("../etc/passwd"))
        assertEquals("ab.txt", Attachments.safeName("a\\b.txt"))
        assertEquals("ab.txt", Attachments.safeName("a\u0000\u0007\nb.txt"))
        // Direction overrides and zero-width characters: the displayed name would not match the real one
        assertEquals("invoicefdp.exe", Attachments.safeName("invoice‮fdp.exe"))
        assertEquals("ab", Attachments.safeName("a​ b"))
        assertEquals("attachment", Attachments.safeName("/../\u0001"))
        assertEquals("hidden", Attachments.safeName(".hidden"))
        // At most 120 characters and at most 240 bytes in UTF-8 (leaving room for a number the system appends); the extension is kept
        val long = Attachments.safeName("长".repeat(300) + ".txt")
        assertTrue(long.toByteArray().size <= 240)
        assertTrue(long.endsWith(".txt"))
        assertEquals(120, Attachments.safeName("a".repeat(300)).length)
        val emoji = Attachments.safeName("😀".repeat(200))
        assertFalse(emoji.last().isHighSurrogate())
    }

    @Test fun numberedKeepsExtension() {
        assertEquals("a.csv", Attachments.numbered("a.csv", 1))
        assertEquals("a (2).csv", Attachments.numbered("a.csv", 2))
        assertEquals("README (3)", Attachments.numbered("README", 3))
        assertTrue(Attachments.numbered("x.tar.gz", 2).endsWith(".gz"))
    }

    @Test fun nameWithoutExtensionGetsOneFromItsType() {
        // When the name from the provider has no extension ("IMG_1234"), add one by type, so photos are recognized and the viewer can open it
        assertEquals("IMG_1234.jpg", Attachments.withExtension("IMG_1234", "jpg"))
        assertEquals("attachment.pdf", Attachments.withExtension(Attachments.safeName(""), "pdf"))
        // Leave it alone when it already has an extension or the type gives no extension
        assertEquals("a.png", Attachments.withExtension("a.png", "jpg"))
        assertEquals("README", Attachments.withExtension("README", null))
        assertEquals("README", Attachments.withExtension("README", ""))
    }

    @Test fun onlyASpecificTypeGivesAnExtension() {
        // A generic type says nothing about what the file is: do not add an extension from it
        assertEquals(null, Attachments.specificType("application/octet-stream"))
        assertEquals(null, Attachments.specificType("*/*"))
        assertEquals(null, Attachments.specificType("image/*"))
        assertEquals(null, Attachments.specificType("jpeg"))
        assertEquals(null, Attachments.specificType(null))
        assertEquals("image/jpeg", Attachments.specificType("image/jpeg"))
        assertEquals("text/plain", Attachments.specificType("Text/Plain; charset=utf-8"))
    }

    @Test fun shareQuotaPerTask() {
        val q = ShareQuota(maxFiles = 2, maxBytes = 100)
        q.reserve(10); q.reserve(20)
        val third = runCatching { q.reserve(1) }.exceptionOrNull() as com.wangzan101.mika.core.workspace.SandboxError
        assertEquals("share_limit", third.code)
        // A failed export does not use quota
        q.release(20)
        q.reserve(60)
        // Settle by the bytes actually copied: less than reserved, and the saving can still be used
        q.settle(60, 10)
        val bytes = ShareQuota(maxBytes = 100)
        bytes.reserve(90); bytes.settle(90, 50)
        bytes.reserve(50)
        assertEquals("share_limit", (runCatching { bytes.reserve(1) }.exceptionOrNull() as com.wangzan101.mika.core.workspace.SandboxError).code)
    }
}
