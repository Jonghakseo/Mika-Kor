// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.about

import java.net.URLEncoder

/** Mika 对外的地址都在这里:仓库、问题、检查更新用的两个来源。换地址只改这一处。 */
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
    /** 检查更新只问 GitHub 发布页(不登录,每小时有次数限制)。 */
    const val LATEST_RELEASE_API = "https://api.github.com/repos/Jonghakseo/Mika-Kor/releases/latest"

    /** 反馈时预先填进问题模板的设备与版本信息。 */
    data class Device(
        val manufacturer: String,
        val model: String,
        val androidRelease: String,
        val sdk: Int,
        val versionName: String,
        val build: String,
    )

    /** 问题模板 .github/ISSUE_TEMPLATE/bug_report.yml;仓库关了空白问题,反馈必须指向模板。 */
    const val BUG_TEMPLATE = "bug_report.yml"

    /** 预先填进问题模板的字段(键是模板里的字段 id):Mika 版本、机型、安卓版本。 */
    fun issueFields(d: Device): Map<String, String> {
        val model = if (d.model.startsWith(d.manufacturer, ignoreCase = true)) d.model else "${d.manufacturer} ${d.model}"
        return linkedMapOf(
            "mika-version" to "${d.versionName} (${d.build})",
            "model" to model.trim(),
            "system" to "${d.androidRelease} (SDK ${d.sdk})",
        )
    }

    /** 新建问题的地址:打开问题模板并预填字段;参数按 URL 编码(空格写成 %20)。 */
    fun issueUrl(d: Device): String =
        "$NEW_ISSUE?template=$BUG_TEMPLATE&" + issueFields(d).entries.joinToString("&") { (k, v) -> "$k=${encode(v)}" }

    private fun encode(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
