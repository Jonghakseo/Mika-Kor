// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.download

import com.wangzan101.mika.about.MikaLinks
import com.wangzan101.mika.about.UpdateMirror
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * Allowlist of download URLs, shared by app updates and voice packs. A URL may only be the "official URL" itself, or "a built-in/user-added mirror prefix + the official URL".
 * The mirror itself is still trusted by the user; after downloading, size and digest are still checked (update packages also have their signature verified), so the looser URL rule does not let other files get installed.
 *
 * - Update packages ([suffix] is `.apk`): the official URL may only be an HTTPS release asset of the Mika repository.
 * - Voice packs ([suffix] is empty): the official URL is the Release URL or upstream URL given by the manifest; the caller passes the exact URL of this file.
 *   Release URLs are likewise release assets of the Mika repository; upstream URLs are only accepted as HuggingFace pinned commits (`/resolve/<commit>/`),
 *   and GitHub raw files (license texts) listed separately in the manifest, likewise at a pinned commit. Mirrors only mirror GitHub release assets.
 *
 * 포크 규칙: 업데이트 APK는 포크 저장소([MikaLinks.RELEASES])의 릴리스만 받는다(원본 APK는 서명이 달라 설치되지 않는다).
 * 음성 팩의 릴리스 주소는 원본 저장소([MikaLinks.UPSTREAM_RELEASES])와 포크 저장소의 릴리스를 받는다.
 */
object DownloadUrls {
    /** 업데이트 APK의 릴리스 주소: 포크 저장소만. */
    private val apkRelease = "${MikaLinks.RELEASES}/download/".toHttpUrl()
    /** 음성 팩의 릴리스 주소: 원본 저장소와 포크 저장소. 둘 다 github.com이다. */
    private val packReleases = listOf(MikaLinks.UPSTREAM_RELEASES, MikaLinks.RELEASES).map { "$it/download/".toHttpUrl() }
    private val commit = "[0-9a-f]{40}"
    /** Upstream hosts and their pinned-commit path forms: `/<author>/<repo>/resolve/<commit>/…`, `/<author>/<repo>/<commit>/…`. */
    private val upstream = mapOf(
        "huggingface.co" to Regex("/[^/]+/[^/]+/resolve/$commit/.+"),
        "raw.githubusercontent.com" to Regex("/[^/]+/[^/]+/$commit/.+"),
    )

    /**
     * [url] is an HTTPS release asset of the Mika repository and ends with [suffix] (case-insensitive; no restriction when empty).
     * [suffix]가 있으면(업데이트 APK) 포크 릴리스만, 없으면(음성 팩) 원본·포크 릴리스를 받는다.
     */
    fun requireRelease(url: String, suffix: String?) {
        val parsed = url.toHttpUrl()
        requireHttps(parsed)
        val bases = if (suffix != null) listOf(apkRelease) else packReleases
        require(bases.any { parsed.host == it.host && parsed.encodedPath.startsWith(it.encodedPath) })
        requireSuffix(parsed, suffix)
    }

    /**
     * [url] may only be [official] itself, or a prefix from [mirrors] + [official].
     * With [suffix] `.apk` the update package rules apply; when empty the voice pack rules apply, and [official] can be a Release or upstream URL.
     * Throws [IllegalArgumentException] when it does not qualify.
     */
    fun requireTrusted(url: String, official: String, mirrors: List<UpdateMirror>, suffix: String?) {
        if (url == official) {
            if (suffix != null) requireRelease(url, suffix) else requireOfficialPackUrl(url)
            return
        }
        require(mirrors.any { url == it.prefix + official }) { "not an official or configured mirror URL" }
        // The caller has already verified the official URL of an update package; voice packs have two kinds of official URL, and mirrors may only wrap the Release URL.
        // 포크: 업데이트 APK도 여기서 다시 확인해, 미러가 원본 릴리스의 APK를 감싸지 못하게 한다.
        requireRelease(official, suffix)
        val parsed = url.toHttpUrl()
        require(parsed.isHttps)
        require(parsed.username.isEmpty() && parsed.password.isEmpty())
        requireSuffix(parsed, suffix)
    }

    private fun requireOfficialPackUrl(url: String) {
        val parsed = url.toHttpUrl()
        if (packReleases.any { parsed.host == it.host }) return requireRelease(url, null)
        requireHttps(parsed)
        val path = requireNotNull(upstream[parsed.host]) { "not a trusted voice-pack host" }
        require(parsed.query == null && parsed.fragment == null)
        require(path.matches(parsed.encodedPath))
    }

    private fun requireHttps(parsed: HttpUrl) {
        require(parsed.isHttps && parsed.port == 443)
        require(parsed.username.isEmpty() && parsed.password.isEmpty())
    }

    private fun requireSuffix(parsed: HttpUrl, suffix: String?) {
        if (suffix != null) require(parsed.encodedPath.endsWith(suffix, ignoreCase = true))
    }
}
