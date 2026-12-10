// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.run

import java.util.Locale

/**
 * 渠道里主人发来的整句指令。只认整句完全一致的几种写法(去掉首尾空白、不分大小写),
 * 句子里带这些字的普通消息照常当新任务,免得「停止播放音乐」这类任务被当成指令。
 * 单独的「取消」不算:它常是在回答 Mika 的选项。
 */
object ChannelCommands {
    private val STOP = setOf("停止", "停止任务", "取消任务", "全部停止", "/停止", "stop", "/stop", "/cancel",
        // 한국어.「취소」만으로는 넣지 않는다(원본이 「取消」를 뺀 것과 같은 까닭: Mika가 내민 선택지에 답하는 말일 때가 많다)
        "중지", "정지", "멈춰", "멈춰줘", "멈춰 줘", "그만", "그만해", "작업 중지", "작업 취소", "전부 중지", "모두 중지", "/중지")

    fun isStop(text: String): Boolean = text.trim().lowercase(Locale.ROOT) in STOP
}
