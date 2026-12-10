// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.phone

import com.wangzan101.mika.core.tool.ToolContext
import com.wangzan101.mika.core.tool.Verb

/** Share a workspace audio file to an App; only opens the share page, does not send. */
internal object ShareAudio : ShareFileTool("phone_share_audio", "audio", "音频", "/workspace/out/audio/line.wav") {
    override val verb = Verb.ShareAudio
    override val label = "分享音频到 App"
    override fun available(ctx: ToolContext) = ctx.phone.screen.canShareAudio
    override suspend fun share(ctx: ToolContext, packageName: String, path: String, text: String?) =
        ctx.phone.screen.shareAudio(packageName, path, text)
}
