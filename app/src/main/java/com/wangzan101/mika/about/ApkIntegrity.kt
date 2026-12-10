// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.about

import com.wangzan101.mika.download.DownloadUrls
import java.io.File
import java.security.MessageDigest

/** Why an update package is rejected when it fails verification; the UI gives a different explanation for each. */
class ApkRejected(val reason: Reason) : Exception(reason.name) {
    enum class Reason {
        /** Size or SHA-256 doesn't match, or the installer package can't be read at all. */
        Corrupt,
        /** Not Mika, or the version is not newer than the installed one. */
        NotNewer,
        /** The signing certificate differs from that of the installed Mika. */
        Signer,
    }
}

/**
 * Download URLs only accept HTTPS release assets of the official repository. Later redirects (to GitHub's asset storage) are handled by the system download service and are out of our control,
 * so the downloaded file is always verified again: size and SHA-256 (only when the release metadata gives them), package name, version code, signing certificate.
 */
internal object ApkIntegrity {
    fun requireOfficialUrl(url: String) = DownloadUrls.requireRelease(url, ".apk")

    /**
     * A download URL can only be an official release asset, or "built-in/user-added mirror prefix + official asset URL".
     * The mirror itself is still trusted by the user; size, digest and signature are verified after download just the same, so loosening the URL does not let another package get installed.
     */
    fun requireTrustedDownloadUrl(url: String, officialUrl: String, mirrors: List<UpdateMirror>) =
        DownloadUrls.requireTrusted(url, officialUrl, mirrors, ".apk")

    /** When a digest is given it must be sha256 and match; any other form also counts as a mismatch and is not let through. */
    fun verify(file: File, size: Long?, digest: String?) {
        corruptUnless(file.isFile && file.length() > 0)
        if (size != null) corruptUnless(file.length() == size)
        if (digest != null) {
            corruptUnless(digest.matches(Regex("sha256:[0-9a-fA-F]{64}")))
            corruptUnless(sha256(file).equals(digest.substringAfter(':'), ignoreCase = true))
        }
    }

    fun requireReleaseVersion(archiveVersion: String?, releaseVersion: String) {
        corruptUnless(archiveVersion != null && AppVersion.compare(archiveVersion, releaseVersion) == 0)
    }

    /**
     * The new package's signing certificates (SHA-256 of each) must match the installed ones; when the new package has rotated its signing key, the installed certificate must be in its signing history.
     * The system installer blocks this too; blocking it here earlier is to give a message that explains it clearly.
     */
    fun requireSameSigner(installed: Set<String>, archive: Set<String>, archiveHistory: Set<String>) {
        if (installed.isEmpty() || archive.isEmpty()) throw ApkRejected(ApkRejected.Reason.Signer)
        if (archive != installed && !archiveHistory.containsAll(installed)) throw ApkRejected(ApkRejected.Reason.Signer)
    }

    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).hex()

    private fun sha256(file: File): String {
        val sha = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                sha.update(buffer, 0, count)
            }
        }
        return sha.digest().hex()
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private fun corruptUnless(ok: Boolean) {
        if (!ok) throw ApkRejected(ApkRejected.Reason.Corrupt)
    }
}
