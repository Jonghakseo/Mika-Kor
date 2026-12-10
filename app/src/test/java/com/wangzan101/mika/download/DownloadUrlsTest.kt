// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.download

import com.wangzan101.mika.about.UpdateMirror
import com.wangzan101.mika.voice.ondevice.VoicePackCatalog
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class DownloadUrlsTest {
    private val mirrors = listOf(UpdateMirror("m", "GhFast", "https://ghfast.top/"))
    private val release = "https://github.com/wangzan101/Mika/releases/download/voice-models-v1/sensevoice-small-int8--tokens.txt"
    private val upstream = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/bb53ee204431c90d314c1cc08d28d23e5b7927cc/base-tokens.txt"

    /** Exactly the same as the old update rules: an official asset, or "mirror prefix + official URL", and it must be .apk. */
    @Test fun apkRulesUnchanged() {
        val official = "https://github.com/Jonghakseo/Mika-Kor/releases/download/v0.2.0/Mika.apk"
        DownloadUrls.requireTrusted(official, official, mirrors, ".apk")
        DownloadUrls.requireTrusted("https://ghfast.top/$official", official, mirrors, ".apk")
        DownloadUrls.requireTrusted(official.replace(".apk", ".APK"), official.replace(".apk", ".APK"), mirrors, ".apk")
        for ((url, allowed) in listOf(
            "https://ghfast.top/$official" to emptyList(),
            "http://ghfast.top/$official" to mirrors,
            "https://evil.test/$official" to mirrors,
            "https://ghfast.top/$official?x=1" to mirrors,
            "https://user:pass@ghfast.top/$official" to mirrors,
            "https://ghfast.top/https://github.com/Jonghakseo/Mika-Kor/releases/download/v0.2.0/other.apk" to mirrors,
            "https://ghfast.top/https://github.com/Jonghakseo/Mika-Kor/releases/tag/v0.2.0" to mirrors,
        )) rejects { DownloadUrls.requireTrusted(url, official, allowed, ".apk") }
        for (url in listOf(
            "http://github.com/Jonghakseo/Mika-Kor/releases/download/v0.2.0/Mika.apk",
            "https://github.com.evil.test/Jonghakseo/Mika-Kor/releases/download/v0.2.0/Mika.apk",
            "https://github.com/other/Mika/releases/download/v0.2.0/Mika.apk",
            "https://github.com/Jonghakseo/Mika-Kor/releases/download/%2e%2e/%2E%2e/%2e%2e/%2e%2e/other/x.apk",
            "https://github.com/Jonghakseo/Mika-Kor/releases/download/v0.2.0/Mika.zip",
            "https://user:pass@github.com/Jonghakseo/Mika-Kor/releases/download/v0.2.0/Mika.apk",
            "https://github.com:8443/Jonghakseo/Mika-Kor/releases/download/v0.2.0/Mika.apk",
            // The voice packs' upstream host cannot be used as the official URL for the update package.
            "https://huggingface.co/x/y/resolve/bb53ee204431c90d314c1cc08d28d23e5b7927cc/Mika.apk",
        )) rejects { DownloadUrls.requireTrusted(url, url, mirrors, ".apk") }
    }

    @Test fun packAcceptsReleaseAndMirrorPrefix() {
        DownloadUrls.requireTrusted(release, release, mirrors, null)
        DownloadUrls.requireTrusted("https://ghfast.top/$release", release, mirrors, null)
        DownloadUrls.requireTrusted(upstream, upstream, mirrors, null)
    }

    /** The Release, mirror and upstream URLs of every file in the manifest bundled with the APK all pass. */
    @Test fun packAcceptsEveryBundledCatalogUrl() {
        val catalog = VoicePackCatalog.parse(File("src/main/assets/voice-models/catalog.json").readText()) { _, _ -> true }
        for (entry in catalog.packs) for (f in entry.files) {
            val r = catalog.releaseUrl(entry, f)
            DownloadUrls.requireTrusted(r, r, mirrors, null)
            DownloadUrls.requireTrusted("https://ghfast.top/$r", r, mirrors, null)
            val u = catalog.upstreamUrl(entry, f)
            DownloadUrls.requireTrusted(u, u, mirrors, null)
        }
    }

    @Test fun packRejectsOtherHostsAndUserinfo() {
        for (url in listOf(
            "https://evil.test/csukuangfj/sherpa-onnx-whisper-base/resolve/bb53ee204431c90d314c1cc08d28d23e5b7927cc/base-tokens.txt",
            "http://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/bb53ee204431c90d314c1cc08d28d23e5b7927cc/base-tokens.txt",
            "https://user@huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/bb53ee204431c90d314c1cc08d28d23e5b7927cc/base-tokens.txt",
            "https://user:pass@github.com/wangzan101/Mika/releases/download/voice-models-v1/x",
            "https://huggingface.co:8443/csukuangfj/sherpa-onnx-whisper-base/resolve/bb53ee204431c90d314c1cc08d28d23e5b7927cc/base-tokens.txt",
            "https://huggingface.co.evil.test/csukuangfj/sherpa-onnx-whisper-base/resolve/bb53ee204431c90d314c1cc08d28d23e5b7927cc/base-tokens.txt",
            // For upstream sources only a fixed commit is accepted, not a branch that can change.
            "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/main/base-tokens.txt",
            "https://github.com/other/Mika/releases/download/voice-models-v1/x",
            "https://raw.githubusercontent.com/openai/whisper/main/LICENSE",
        )) rejects { DownloadUrls.requireTrusted(url, url, mirrors, null) }
        for ((url, official, allowed) in listOf(
            Triple("https://ghfast.top/$release", release, emptyList()),
            Triple("https://evil.test/$release", release, mirrors),
            Triple("https://user@ghfast.top/$release", release, mirrors),
            Triple("https://ghfast.top/$release?x=1", release, mirrors),
            Triple(release, upstream, mirrors),
            // Mirrors only mirror GitHub release assets; they are not used to proxy HuggingFace.
            Triple("https://ghfast.top/$upstream", upstream, mirrors),
        )) rejects { DownloadUrls.requireTrusted(url, official, allowed, null) }
    }

    /** 업데이트 APK는 포크 릴리스만 받는다. 원본 릴리스의 APK는 서명이 달라 설치되지 않으므로 거부한다. */
    @Test fun apkAcceptsForkReleaseOnly() {
        val fork = "https://github.com/Jonghakseo/Mika-Kor/releases/download/v0.2.0/Mika-v0.2.0.apk"
        DownloadUrls.requireTrusted(fork, fork, mirrors, ".apk")
        DownloadUrls.requireTrusted("https://ghfast.top/$fork", fork, mirrors, ".apk")
        val upstreamApk = "https://github.com/wangzan101/Mika/releases/download/v0.2.0/Mika-v0.2.0.apk"
        for (url in listOf(
            upstreamApk,
            "https://github.com/Jonghakseo/Mika-Kor-evil/releases/download/v0.2.0/Mika.apk",
            "https://github.com/Jonghakseo/Mika-Kor/releases/tag/v0.2.0/Mika.apk",
            // 저장소의 옛 이름(Mika-Kor로 바꾸기 전): GitHub는 넘겨주지만, 앱은 지금 이름의 릴리스만 받는다
            "https://github.com/Jonghakseo/" + "Mika/releases/download/v0.2.0/Mika.apk",
        )) rejects { DownloadUrls.requireTrusted(url, url, mirrors, ".apk") }
        rejects { DownloadUrls.requireTrusted("https://ghfast.top/$upstreamApk", upstreamApk, mirrors, ".apk") }
    }

    /** 음성 팩은 원본 릴리스와 포크 릴리스를 받고, 다른 저장소의 릴리스는 거부한다. */
    @Test fun packAcceptsUpstreamAndForkReleasesOnly() {
        val upstreamPack = "https://github.com/wangzan101/Mika/releases/download/voice-models-v1/sensevoice-small-int8--tokens.txt"
        val forkPack = "https://github.com/Jonghakseo/Mika-Kor/releases/download/voice-models-v1/sensevoice-small-int8--tokens.txt"
        for (r in listOf(upstreamPack, forkPack)) {
            DownloadUrls.requireTrusted(r, r, mirrors, null)
            DownloadUrls.requireTrusted("https://ghfast.top/$r", r, mirrors, null)
        }
        for (url in listOf(
            "https://github.com/someone/Mika/releases/download/voice-models-v1/sensevoice-small-int8--tokens.txt",
            "https://github.com/Jonghakseo/Mika-Kor2/releases/download/voice-models-v1/x",
            "https://github.com/wangzan101/Mika/releases/tag/voice-models-v1",
        )) {
            rejects { DownloadUrls.requireTrusted(url, url, mirrors, null) }
            rejects { DownloadUrls.requireTrusted("https://ghfast.top/$url", url, mirrors, null) }
        }
    }

    private fun rejects(block: () -> Unit) {
        try {
            block()
            fail("expected rejection")
        } catch (_: IllegalArgumentException) {
        }
    }
}
