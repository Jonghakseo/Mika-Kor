// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.about

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ApkIntegrityTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun acceptsOfficialApk() {
        ApkIntegrity.requireOfficialUrl("https://github.com/Jonghakseo/Mika-Kor/releases/download/v0.2.0/Mika.apk")
    }

    @Test fun rejectsUntrustedDownloads() {
        for (url in listOf(
            "http://github.com/Jonghakseo/Mika-Kor/releases/download/v0.2.0/Mika.apk",
            "https://github.com.evil.test/Jonghakseo/Mika-Kor/releases/download/v0.2.0/Mika.apk",
            "https://github.com/other/Mika/releases/download/v0.2.0/Mika.apk",
            "https://github.com/Jonghakseo/Mika-Kor/releases/download/../../other.apk",
            "https://github.com/Jonghakseo/Mika-Kor/releases/download/%2e%2e/%2E%2e/%2e%2e/%2e%2e/other/x.apk",
            "https://objects.githubusercontent.com/Jonghakseo/Mika-Kor/releases/download/v0.2.0/Mika.apk",
            "https://github.com/Jonghakseo/Mika-Kor/releases/download/v0.2.0/Mika.zip",
            "https://github.com/Jonghakseo/Mika-Kor/releases/tag/v0.2.0",
            "https://user:pass@github.com/Jonghakseo/Mika-Kor/releases/download/v0.2.0/Mika.apk",
            "https://github.com:8443/Jonghakseo/Mika-Kor/releases/download/v0.2.0/Mika.apk",
            // 원본 저장소의 APK는 서명이 달라 설치되지 않으므로 받지 않는다.
            "https://github.com/wangzan101/Mika/releases/download/v0.2.0/Mika.apk",
        )) rejects { ApkIntegrity.requireOfficialUrl(url) }
    }

    /** Download URLs are trusted only from the official GitHub, or in the exact form "mirror prefix + official URL"; any other host, path or parameters are rejected. */
    @Test fun acceptsOnlyOfficialOrConfiguredMirrorUrls() {
        val official = "https://github.com/Jonghakseo/Mika-Kor/releases/download/v0.2.0/Mika.apk"
        val mirrors = listOf(UpdateMirror("m", "GhFast", "https://ghfast.top/"))
        ApkIntegrity.requireTrustedDownloadUrl(official, official, mirrors)
        ApkIntegrity.requireTrustedDownloadUrl("https://ghfast.top/$official", official, mirrors)
        for ((url, allowed) in listOf(
            "https://ghfast.top/$official" to emptyList(),
            "http://ghfast.top/$official" to mirrors,
            "https://evil.test/$official" to mirrors,
            "https://ghfast.top/$official?x=1" to mirrors,
            "https://user:pass@ghfast.top/$official" to mirrors,
            "https://ghfast.top/https://github.com/Jonghakseo/Mika-Kor/releases/download/v0.2.0/other.apk" to mirrors,
            "https://ghfast.top/https://github.com/Jonghakseo/Mika-Kor/releases/tag/v0.2.0" to mirrors,
        )) {
            rejects { ApkIntegrity.requireTrustedDownloadUrl(url, official, allowed) }
        }
    }

    @Test fun verifiesSizeAndDigestAndRejectsPartialOrModifiedFiles() {
        val file = temp.newFile().apply { writeText("abc") }
        val digest = "sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        ApkIntegrity.verify(file, 3, digest)
        ApkIntegrity.verify(file, null, null) // Compatible with older release metadata that has no asset digest.
        rejects { ApkIntegrity.verify(file, 4, digest) }
        rejects { ApkIntegrity.verify(file, 3, "sha256:bad") }
        rejects { ApkIntegrity.verify(file, 3, "md5:" + "0".repeat(64)) }
        file.writeText("abd")
        rejects { ApkIntegrity.verify(file, 3, digest) }
        file.writeText("")
        rejects { ApkIntegrity.verify(file, null, null) }
    }

    @Test fun archiveVersionMustMatchRelease() {
        ApkIntegrity.requireReleaseVersion("0.3.0", "v0.3.0")
        rejects { ApkIntegrity.requireReleaseVersion("0.2.0", "v0.3.0") }
        rejects { ApkIntegrity.requireReleaseVersion(null, "v0.3.0") }
    }

    @Test fun signerMustMatchInstalledOrCarryItInHistory() {
        ApkIntegrity.requireSameSigner(setOf("a"), setOf("a"), setOf("a"))
        // The new package rotated to a new certificate, and the old certificate is in the signing history
        ApkIntegrity.requireSameSigner(setOf("a"), setOf("b"), setOf("a", "b"))
        for ((installed, archive, history) in listOf(
            Triple(setOf("a"), setOf("b"), setOf("b")),
            Triple(setOf("a"), emptySet(), emptySet()),
            Triple(emptySet(), setOf("a"), setOf("a")),
            Triple(setOf("a", "b"), setOf("a"), emptySet()),
        )) {
            try {
                ApkIntegrity.requireSameSigner(installed, archive, history)
                throw AssertionError("签名不同应拒绝: $installed / $archive")
            } catch (e: ApkRejected) {
                assertEquals(ApkRejected.Reason.Signer, e.reason)
            }
        }
    }

    @Test fun progressHandlesUnknownSizeAndLargeApks() {
        assertNull(ApkDownloadState(bytes = 10).percent)
        assertEquals(50, ApkDownloadState(bytes = 3_000_000_000, total = 6_000_000_000).percent)
        assertEquals(100, ApkDownloadState(bytes = 101, total = 100).percent)
    }

    private fun rejects(block: () -> Unit) {
        try {
            block()
        } catch (_: IllegalArgumentException) {
            return
        } catch (e: ApkRejected) {
            assertEquals(ApkRejected.Reason.Corrupt, e.reason)
            return
        }
        throw AssertionError("应拒绝不可信或不完整的 APK")
    }
}
