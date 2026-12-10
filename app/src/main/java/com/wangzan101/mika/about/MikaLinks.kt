// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.about

import java.net.URLEncoder

/** All of Mika's external addresses are here: repository, issues, and the two sources for update checks. To change an address, change only this place. */
object MikaLinks {
    // 포크(Jonghakseo/Mika-Kor) 빌드는 서명이 원본과 달라 원본 릴리스의 APK를 설치할 수 없다.
    // 그래서 저장소·피드백·업데이트 확인은 포크 저장소를 가리킨다.
    const val REPO = "https://github.com/Jonghakseo/Mika-Kor"
    const val REPO_LABEL = "github.com/Jonghakseo/Mika-Kor"
    const val README = "$REPO#readme"
    const val RELEASES = "$REPO/releases"
    const val NEW_ISSUE = "$REPO/issues/new"
    /** 원본 저장소. 음성 팩 파일은 원본 릴리스에 올라가 있어 계속 여기서 받는다. */
    const val UPSTREAM_REPO = "https://github.com/wangzan101/Mika"
    const val UPSTREAM_RELEASES = "$UPSTREAM_REPO/releases"
    const val X = "https://x.com/wangzan101"
    const val X_HANDLE = "@wangzan101"
    /** Update checks only ask GitHub Releases (no sign-in, a limited number of requests per hour). */
    const val LATEST_RELEASE_API = "https://api.github.com/repos/Jonghakseo/Mika-Kor/releases/latest"

    /** Device and version info pre-filled into the issue template for feedback. */
    data class Device(
        val manufacturer: String,
        val model: String,
        val androidRelease: String,
        val sdk: Int,
        val versionName: String,
        val build: String,
    )

    /** Issue template .github/ISSUE_TEMPLATE/bug_report.yml; the repository has blank issues disabled, so feedback must point to the template. */
    const val BUG_TEMPLATE = "bug_report.yml"

    /** Fields pre-filled into the issue template (keys are field ids in the template): Mika version, device model, Android version. */
    fun issueFields(d: Device): Map<String, String> {
        val model = if (d.model.startsWith(d.manufacturer, ignoreCase = true)) d.model else "${d.manufacturer} ${d.model}"
        return linkedMapOf(
            "mika-version" to "${d.versionName} (${d.build})",
            "model" to model.trim(),
            "system" to "${d.androidRelease} (SDK ${d.sdk})",
        )
    }

    /** New issue URL: opens the issue template with pre-filled fields; parameters are URL-encoded (spaces as %20). */
    fun issueUrl(d: Device): String =
        "$NEW_ISSUE?template=$BUG_TEMPLATE&" + issueFields(d).entries.joinToString("&") { (k, v) -> "$k=${encode(v)}" }

    private fun encode(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
