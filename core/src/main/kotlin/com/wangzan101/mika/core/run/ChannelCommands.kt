// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.run

import java.util.Locale

/**
 * Whole-sentence commands sent by the owner in a channel. Only a few exact whole-sentence forms are accepted (leading and trailing whitespace removed, case-insensitive);
 * ordinary messages that merely contain these words are treated as new tasks as usual, so that a task like "停止播放音乐" (stop playing music) is not taken as a command.
 * A lone "取消" (cancel) doesn't count: it is often an answer to one of Mika's options.
 */
object ChannelCommands {
    private val STOP = setOf("停止", "停止任务", "取消任务", "全部停止", "/停止", "stop", "/stop", "/cancel",
        // 한국어.「취소」만으로는 넣지 않는다(원본이 「取消」를 뺀 것과 같은 까닭: Mika가 내민 선택지에 답하는 말일 때가 많다)
        "중지", "정지", "멈춰", "멈춰줘", "멈춰 줘", "그만", "그만해", "작업 중지", "작업 취소", "전부 중지", "모두 중지", "/중지")

    fun isStop(text: String): Boolean = text.trim().lowercase(Locale.ROOT) in STOP
}
