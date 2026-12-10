// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.skills

import com.wangzan101.mika.core.learn.skills.SkillFetch
import com.wangzan101.mika.core.net.NetProxy
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** The [SkillFetch] used for skill import downloads: goes through Settings > Network proxy (the same setup as model calls). */
object SkillSources {
    val fetch: SkillFetch by lazy {
        SkillFetch(NetProxy.shared.client(OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)))
    }
}
