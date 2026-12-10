// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.takeWhole
import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.screen.observation.ObsKind
import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.tool.PACKAGE_NAME_RE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * After the user stops midway, write a few lines of wrap-up note from what this run has already done (what was done, what was seen, how many items of a batch job were done, what was left unfinished),
 * shown to the user as this turn's answer and recorded in the conversation (so a following "continue" has context). It only reads this run's record and operates nothing further:
 * ask a model once ([writer] first, [fallback] on error), with no tools; wait at most [timeoutMs] in total, and with no model, an error or a timeout, assemble a passage directly from the record ([plain]).
 * The outcome is still cancelled as before; there is just this extra passage.
 */
class StopSummary(
    private val writer: ChatModel?,
    private val fallback: ChatModel? = null,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val language: String? = null,
) {
    /**
     * [events] are the events recorded in this run (at least the activities when there is no record); [draft] is the text being written when it stopped (may be empty).
     * [label] turns tool names into the UI wording, [appLabel] turns package names into app names ("网站 " followed by a domain keeps only the domain).
     */
    suspend fun summarize(
        goal: String, events: List<RunEvent>, draft: String?,
        label: (String) -> String = { it }, appLabel: (String) -> String = { it },
    ): String {
        val input = facts(goal, events, draft, label, appLabel, language)
        val messages = listOf(Message(Role.User, listOf(Part.Text(input)), Author.User))
        val rolePrompt = Prompts.role("stop_summary")
        val phrase = StopPhrases.forLanguage(language)
        val basePrompt = if (phrase.isChinese) {
            rolePrompt
        } else {
            rolePrompt.replace(
                "例:\n已经停下。停止前:\n- 打开了设置,看完了「网络和互联网」「蓝牙」两页:网络页有 WLAN、移动网络、热点,蓝牙页有配对新设备、已连接的设备。\n- 「显示」「声音」两页还没看。",
                phrase.example,
            )
        }
        val systemPrompt = SystemPrompt.languageDirective(language)?.let {
            "$it\n\n$basePrompt"
        } ?: basePrompt
        val written = withTimeoutOrNull(timeoutMs) {
            for (candidate in listOfNotNull(writer, fallback?.takeUnless { it === writer })) {
                val text = try {
                    candidate.complete(systemPrompt, messages, emptyList())
                        .parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.trim()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (!text.isNullOrBlank()) return@withTimeoutOrNull text.clip(MAX_REPLY)
            }
            null
        }
        return written ?: plain(goal, events, draft, label, appLabel, language)
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 12_000L
        private const val MAX_REPLY = 1200
        private const val MAX_LINES = 60
        private const val MAX_READS = 2
        private const val READ_CHARS = 800
        private const val NOTE_CHARS = 120
        private const val DRAFT_CHARS = 1200

        private val CANCELLED_HEADER = Regex(
            "^(?:已经|已經)停下[。．，,]?[\\s\\p{Zs}]*停止前(?:做了这些|做了這些)?[：:]?[\\t \\p{Zs}]*(?:\\r?\\n)?",
            RegexOption.MULTILINE,
        )
        private val EMPTY_CANCELLED_HEADER = Regex(
            "^(?:已经|已經)停下[，,][\\s\\p{Zs}]*(?:还没|還沒)(?:开始|開始)操作[。．.]?",
            RegexOption.MULTILINE,
        )

        /** Replace the Chinese stop header in old records with the app language; existing translations and Chinese records are kept as is. */
        fun localizeCancelledHeader(raw: String, language: String?): String {
            val phrase = StopPhrases.forLanguage(language)
            if (phrase.isChinese) return raw
            return raw
                .replace(CANCELLED_HEADER, phrase.headWithActs + "\n")
                .replace(EMPTY_CANCELLED_HEADER, phrase.headEmpty)
        }

        /** Whether there is anything to report: at least one thing was done, progress was already confirmed, or text had been written when it stopped. If none, just say "Stopped". */
        fun worthSaying(events: List<RunEvent>, draft: String?): Boolean =
            events.any { it is RunEvent.Activity || it is RunEvent.Criteria && (it.criteria.isNotEmpty() || it.progress != null) } || !draft.isNullOrBlank()

        /**
         * Material handed to the model (capped, no frames): the user's request, what was done (one item per line, with the intent the model wrote for that step), the content read most recently,
         * and the half-written text when it stopped. All wrapped in tags; what they say is material, not instructions for the writer.
         */
        fun facts(
            goal: String, events: List<RunEvent>, draft: String?,
            label: (String) -> String = { it }, appLabel: (String) -> String = { it },
            language: String? = null,
        ): String {
            val isZh = StopPhrases.forLanguage(language).isChinese
            val notes = notes(events)
            val lines = mutableListOf<String>()
            val said = mutableSetOf<Int>()
            var lastObserve: String? = null
            for (a in events.filterIsInstance<RunEvent.Activity>()) {
                val where = a.target?.let { where(it, appLabel) }
                val what = listOfNotNull(label(a.label), where, a.title?.takeIf(String::isNotBlank)).joinToString(" · ")
                val tags = if (isZh) {
                    listOfNotNull("对外发出".takeIf { a.outward && !a.failed }, "没成功".takeIf { a.failed })
                } else {
                    listOfNotNull("sent externally".takeIf { a.outward && !a.failed }, "failed".takeIf { a.failed })
                }
                val line = if (isZh) {
                    "第 ${a.step} 步 $what" + if (tags.isEmpty()) "" else "(${tags.joinToString("、")})"
                } else {
                    "Step ${a.step} $what" + if (tags.isEmpty()) "" else " (${tags.joinToString(", ")})"
                }
                // Consecutive reads of the same place are recorded as one line
                if (a.kind == "observe" && line == lastObserve) continue
                lastObserve = if (a.kind == "observe") line else null
                val note = notes[a.step]?.takeIf { said.add(a.step) }
                lines += if (note == null) line else if (isZh) "$line —— 用意:$note" else "$line — Intent: $note"
            }
            val shown = if (lines.size <= MAX_LINES) lines
                else lines.take(20) + (if (isZh) "…(中间省略 ${lines.size - MAX_LINES} 件)…" else "…(${lines.size - MAX_LINES} omitted)…") +
                    lines.takeLast(MAX_LINES - 20)
            val reads = events.filterIsInstance<RunEvent.Observed>().filter { it.kind == ObsKind.Read.wire && it.text.isNotBlank() }
                .takeLast(MAX_READS).map { it.text.clip(READ_CHARS) }
            val checkpoint = events.filterIsInstance<RunEvent.Criteria>().lastOrNull { it.criteria.isNotEmpty() || it.progress != null }
            val emptyActions = if (isZh) "(还没做任何操作)" else "(No actions taken yet)"
            return buildString {
                append("<request>\n").append(untag(goal)).append("\n</request>\n\n")
                append("<actions>\n").append(untag(shown.joinToString("\n").ifEmpty { emptyActions })).append("\n</actions>")
                checkpoint?.let { c ->
                    if (c.criteria.isNotEmpty()) append("\n\n<acceptance>\n").append(untag(c.criteria.joinToString("\n"))).append("\n</acceptance>")
                    progress(c, isZh)?.let { p -> append("\n\n<progress>\n").append(untag(p)).append("\n</progress>") }
                }
                if (reads.isNotEmpty()) append("\n\n<last_read>\n").append(untag(reads.joinToString("\n----\n"))).append("\n</last_read>")
                draft?.trim()?.takeIf(String::isNotEmpty)?.let { append("\n\n<draft>\n").append(untag(it.clip(DRAFT_CHARS))).append("\n</draft>") }
            }
        }

        /**
         * A wrap-up note without a model, assembled only from the record: which apps and websites were visited, how many times each kind of operation was done, how many times something was sent outward (and which, by that step's intent),
         * how many steps failed, the half-written text when it stopped; finally it says the unfinished part was not continued.
         */
        fun plain(
            goal: String, events: List<RunEvent>, draft: String?,
            label: (String) -> String = { it }, appLabel: (String) -> String = { it },
            language: String? = null,
        ): String {
            val acts = events.filterIsInstance<RunEvent.Activity>()
            val notes = notes(events)
            val lines = mutableListOf<String>()
            val phrase = StopPhrases.forLanguage(language)
            val isZh = phrase.isChinese
            val places = acts.mapNotNull { a -> a.target?.let { placeOf(it, appLabel) } }.distinct()
            val seen = acts.filter { it.kind == "observe" && !it.failed && !it.title.isNullOrBlank() }
                .map {
                    if (isZh) listOfNotNull(it.target?.let { t -> where(t, appLabel) }, it.title).joinToString("的")
                    else listOfNotNull(it.target?.let { t -> where(t, appLabel) }, it.title).joinToString(" · ")
                }.distinct()
            val done = acts.filter { it.kind != "observe" && !it.failed && !it.outward }
                .groupingBy { label(it.label) }.eachCount()
            val outward = acts.filter { it.outward && !it.failed }
            val failed = acts.count { it.failed }
            val checkpoint = events.filterIsInstance<RunEvent.Criteria>().lastOrNull { it.criteria.isNotEmpty() || it.progress != null }
            if (isZh) {
                if (places.isNotEmpty()) lines += phrase.visited + list(places, 4, phrase.places)
                if (seen.isNotEmpty()) lines += phrase.observed + list(seen, 4, phrase.places)
                if (done.isNotEmpty()) lines += phrase.actions + done.entries.joinToString("、") { (what, n) -> if (n > 1) "$what $n 次" else what }
                checkpoint?.let { c ->
                    if (c.criteria.isNotEmpty()) lines += phrase.acceptance + c.criteria.joinToString("；")
                    progress(c, isZh, phrase.goal)?.let { lines += phrase.confirmedProgress + it }
                }
                if (outward.isNotEmpty()) {
                    val where = outward.mapNotNull { a -> a.target?.let { placeOf(it, appLabel) } }.distinct()
                    val which = outward.map { it.step }.distinct().mapNotNull(notes::get).distinct()
                    lines += "${phrase.externalSent} ${outward.size} 次" + (if (where.isEmpty()) "" else "(${where.joinToString("、")})") +
                        (if (which.isEmpty()) "" else ":" + list(which, 5, phrase.places))
                }
                if (failed > 0) lines += "有 $failed ${phrase.stepsFailed}"
                draft?.trim()?.takeIf(String::isNotEmpty)?.let { lines += phrase.drafting + it.clip(200) }
                val head = if (acts.isEmpty()) phrase.headEmpty else phrase.headWithActs
                val body = lines.joinToString("\n") { "- $it" }
                val tail = if (checkpoint?.complete == true) phrase.tailComplete(goal.trim().clip(40))
                    else phrase.tailIncomplete(goal.trim().clip(40))
                return listOf(head, body, tail).filter(String::isNotEmpty).joinToString("\n")
            } else {
                val sep = ", "
                if (places.isNotEmpty()) lines += phrase.visited + listOverflow(places, 4)
                if (seen.isNotEmpty()) lines += phrase.observed + listOverflow(seen, 4)
                if (done.isNotEmpty()) lines += phrase.actions + done.entries.joinToString(sep) { (what, n) -> if (n > 1) "$what ($n)" else what }
                checkpoint?.let { c ->
                    if (c.criteria.isNotEmpty()) lines += "Criteria: " + c.criteria.joinToString("; ")
                    progress(c, isZh)?.let { lines += phrase.confirmedProgress + it }
                }
                if (outward.isNotEmpty()) {
                    val where = outward.mapNotNull { a -> a.target?.let { placeOf(it, appLabel) } }.distinct()
                    val which = outward.map { it.step }.distinct().mapNotNull(notes::get).distinct()
                    lines += "${phrase.externalSent}${outward.size}" + (if (where.isEmpty()) "" else " (${where.joinToString(sep)})") +
                        (if (which.isEmpty()) "" else ": " + listOverflow(which, 5))
                }
                if (failed > 0) lines += "$failed ${phrase.stepsFailed}"
                draft?.trim()?.takeIf(String::isNotEmpty)?.let { lines += phrase.drafting + it.clip(200) }
                val head = if (acts.isEmpty()) phrase.headEmpty else phrase.headWithActs
                val body = lines.joinToString("\n") { "- $it" }
                val tail = if (checkpoint?.complete == true) phrase.tailComplete(goal.trim().clip(40))
                    else phrase.tailIncomplete(goal.trim().clip(40))
                return listOf(head, body, tail).filter(String::isNotEmpty).joinToString("\n")
            }
        }

        /** The human-facing wording of an activity target: "网站 " followed by a domain keeps only the domain, package names become app names, anything else (URLs, search queries) as is; null when empty. */
        private fun where(target: String, appLabel: (String) -> String): String? = when {
            target.isBlank() -> null
            target.startsWith(SITE_PREFIX) -> target.removePrefix(SITE_PREFIX).trim()
            PACKAGE_NAME_RE.matches(target) -> appLabel(target)
            else -> target
        }.takeUnless { it.isNullOrBlank() }

        /** The name of the activity target when it is an app or website; null for anything else (URLs, search queries, files). */
        private fun placeOf(target: String, appLabel: (String) -> String): String? =
            if (target.startsWith(SITE_PREFIX) || PACKAGE_NAME_RE.matches(target)) where(target, appLabel) else null

        /** In the run record, the target of a web page screen is written as `网站 <domain>` (site <domain>). */
        private const val SITE_PREFIX = "网站 "

        private fun list(items: List<String>, max: Int, unit: String) =
            items.take(max).joinToString("、") + if (items.size > max) " 等 ${items.size} $unit" else ""

        /** In non-Chinese text, add a count after truncation instead of silently dropping items. */
        private fun listOverflow(items: List<String>, max: Int) =
            items.take(max).joinToString(", ") + if (items.size > max) " (+${items.size - max})" else ""

        /** What the model wrote at each step: the progress note in the reply first, otherwise the intent (reason) in the call arguments. */
        private fun notes(events: List<RunEvent>): Map<Int, String> {
            val out = mutableMapOf<Int, String>()
            for (r in events.filterIsInstance<RunEvent.ModelReply>()) {
                if (!r.acted || r.tool == null) continue
                val said = r.text.trim().ifEmpty { null } ?: reason(r.argsJson)
                said?.takeIf(String::isNotBlank)?.let { out[r.step] = it.replace('\n', ' ').clip(NOTE_CHARS) }
            }
            return out
        }

        private fun reason(argsJson: String?): String? = argsJson?.let {
            runCatching { (Json.parseToJsonElement(it) as? JsonObject)?.get("reason") as? JsonPrimitive }.getOrNull()?.contentOrNull?.trim()
        }

        private fun progress(c: RunEvent.Criteria, isZh: Boolean, goal: String = "目标"): String? {
            c.confirmedIds?.let { return if (isZh) "$goal ${it.size}/${c.criteria.size}" else "goal ${it.size}/${c.criteria.size}" }
            val p = c.progress ?: return null
            val count = when {
                p.done != null && p.total != null -> "${p.done}/${p.total}"
                p.done != null -> if (isZh) "${p.done} 件" else "${p.done} item(s)"
                else -> null
            }
            return listOfNotNull(p.name.takeIf(String::isNotBlank), count, p.boundary?.takeIf(String::isNotBlank)).joinToString(" · ")
        }

        private val TAG = Regex("</?\\s*(request|actions|acceptance|progress|last_read|draft)\\s*>", RegexOption.IGNORE_CASE)

        /** Remove tags already in the material, so that they don't close early and pass off the text after them as the writer's input. */
        private fun untag(s: String) = s.replace(TAG, "")

        private fun String.clip(max: Int) = if (length <= max) this else takeWhole(max) + "…"
    }
}

internal data class StopPhrase(
    val isChinese: Boolean,
    val headEmpty: String,
    val headWithActs: String,
    val visited: String,
    val observed: String,
    val actions: String,
    val confirmedProgress: String,
    val externalSent: String,
    val stepsFailed: String,
    val drafting: String,
    // The three below are used only by the Chinese body text (one each for Simplified and Traditional)
    val acceptance: String = "",
    val places: String = "",
    val goal: String = "",
    val tailComplete: (String) -> String,
    val tailIncomplete: (String) -> String,
    val example: String,
)

internal object StopPhrases {
    fun forLanguage(tag: String?): StopPhrase {
        val t = tag?.trim()?.lowercase().orEmpty()
        return when {
            t.startsWith("zh-hant") || t.startsWith("zh-tw") || t.startsWith("zh-hk") -> StopPhrase(
                isChinese = true,
                headEmpty = "已經停下，還沒開始操作。",
                headWithActs = "已經停下。停止前：",
                visited = "去過：",
                observed = "看過：",
                actions = "做過：",
                confirmedProgress = "已確認進度：",
                externalSent = "對外發出了",
                stepsFailed = "步沒成功",
                drafting = "停下時正在寫：",
                acceptance = "驗收：",
                places = "處",
                goal = "目標",
                tailComplete = { "「$it」已確認達到驗收條件，但任務沒有正常收尾。" },
                tailIncomplete = { "「$it」還沒做完的部分沒有接著做。" },
                example = "例:\n已經停下。停止前:\n- 打開了設定，看完了「網路和網際網路」「藍牙」兩頁:網路頁有 WLAN、行動網路、熱點，藍牙頁有配對新設備、已連線的設備。\n- 「顯示」「聲音」兩頁還沒看。",
            )
            t.startsWith("zh") || t.isEmpty() || t == "system" -> StopPhrase(
                isChinese = true,
                headEmpty = "已经停下,还没开始操作。",
                headWithActs = "已经停下,停止前做了这些:",
                visited = "去过:",
                observed = "看过:",
                actions = "做过:",
                confirmedProgress = "已确认进度:",
                externalSent = "对外发出了",
                stepsFailed = "步没成功",
                drafting = "停下时正在写:",
                acceptance = "验收:",
                places = "处",
                goal = "目标",
                tailComplete = { "「$it」已确认达到验收条件,但任务没有正常收尾。" },
                tailIncomplete = { "「$it」还没做完的部分没有接着做。" },
                example = "例:\n已经停下。停止前:\n- 打开了设置,看完了「网络和互联网」「蓝牙」两页:网络页有 WLAN、移动网络、热点,蓝牙页有配对新设备、已连接的设备。\n- 「显示」「声音」两页还没看。",
            )
            t.startsWith("ja") -> StopPhrase(
                isChinese = false,
                headEmpty = "停止しました。操作はまだ開始されていません。",
                headWithActs = "停止しました。停止前:",
                visited = "アクセス先: ",
                observed = "確認内容: ",
                actions = "実行操作: ",
                confirmedProgress = "確認済み進捗: ",
                externalSent = "外部送信回数: ",
                stepsFailed = "件のステップが失敗",
                drafting = "停止時の入力内容: ",
                tailComplete = { "「$it」は完了条件を満たしましたが、正常終了前に停止されました。" },
                tailIncomplete = { "「$it」の残りの操作は継続されませんでした。" },
                example = "例:\n停止しました。停止前:\n- 設定を開き、「ネットワークとインターネット」「Bluetooth」を確認しました。\n- 「ディスプレイ」「音」はまだ確認していません。",
            )
            t.startsWith("ko") -> StopPhrase(
                isChinese = false,
                headEmpty = "중지됨. 아직 작업을 시작하지 않았습니다.",
                headWithActs = "중지됨. 중지 전:",
                visited = "방문함: ",
                observed = "확인함: ",
                actions = "수행 작업: ",
                confirmedProgress = "확인된 진행 상황: ",
                externalSent = "외부 전송: ",
                stepsFailed = "개 단계 실패",
                drafting = "중지 시 작성 중: ",
                tailComplete = { "“$it” 기준을 충족했으나 정상 종료 전 중지되었습니다." },
                tailIncomplete = { "“$it” 미완료 부분은 계속 진행되지 않았습니다." },
                example = "예:\n중지됨. 중지 전:\n- 설정을 열고 '네트워크 및 인터넷', '블루투스'를 확인했습니다.\n- '디스플레이'와 '소리'는 아직 확인하지 않았습니다.",
            )
            t.startsWith("es") -> StopPhrase(
                isChinese = false,
                headEmpty = "Detenida antes de iniciar acciones.",
                headWithActs = "Detenida. Antes de detener:",
                visited = "Visitado: ",
                observed = "Observado: ",
                actions = "Acciones: ",
                confirmedProgress = "Progreso confirmado: ",
                externalSent = "Enviado externamente: ",
                stepsFailed = "paso(s) fallidos",
                drafting = "Escribiendo al detener: ",
                tailComplete = { "“$it” cumplió los criterios de aceptación, pero se detuvo antes de finalizar." },
                tailIncomplete = { "Las partes pendientes de “$it” no se continuaron." },
                example = "Ejemplo:\nDetenida. Antes de detener:\n- Se abrió Ajustes y se revisó Redes e Internet y Bluetooth.\n- Pantalla y Sonido aún no se han revisado.",
            )
            t.startsWith("pt") -> StopPhrase(
                isChinese = false,
                headEmpty = "Parado antes de iniciar ações.",
                headWithActs = "Parado. Antes de parar:",
                visited = "Visitado: ",
                observed = "Observado: ",
                actions = "Ações: ",
                confirmedProgress = "Progresso confirmado: ",
                externalSent = "Enviado externamente: ",
                stepsFailed = "etapa(s) com falha",
                drafting = "Digitando ao parar: ",
                tailComplete = { "“$it” atingiu os critérios de aceitação, mas foi interrompido antes do término normal." },
                tailIncomplete = { "As partes pendentes de “$it” não foram continuadas." },
                example = "Exemplo:\nParado. Antes de parar:\n- Abriu Configurações e verificou Rede e internet e Bluetooth.\n- Tela e Som ainda não foram verificados.",
            )
            t.startsWith("ru") -> StopPhrase(
                isChinese = false,
                headEmpty = "Остановлено до начала действий.",
                headWithActs = "Остановлено. До остановки:",
                visited = "Посещено: ",
                observed = "Просмотрено: ",
                actions = "Действия: ",
                confirmedProgress = "Подтвержденный прогресс: ",
                externalSent = "Отправлено наружу: ",
                stepsFailed = "шагов не удалось",
                drafting = "В процессе ввода при остановке: ",
                tailComplete = { "«$it» соответствует критериям приемки, но было остановлено до штатного завершения." },
                tailIncomplete = { "Незавершенные части «$it» не продолжались." },
                example = "Пример:\nОстановлено. До остановки:\n- Открыты настройки, проверены разделы «Сеть и интернет» и «Bluetooth».\n- Разделы «Экран» и «Звук» еще не проверялись.",
            )
            t.startsWith("ar") -> StopPhrase(
                isChinese = false,
                headEmpty = "تم الإيقاف قبل بدء أي إجراء.",
                headWithActs = "تم الإيقاف. قبل التوقف:",
                visited = "تمت زيارة: ",
                observed = "تمت مشاهدة: ",
                actions = "الإجراءات: ",
                confirmedProgress = "التقدم المؤكد: ",
                externalSent = "تم الإرسال خارجياً: ",
                stepsFailed = "خطوة لم تنجح",
                drafting = "كانت قيد الكتابة عند التوقف: ",
                tailComplete = { "استوفت \"$it\" معايير القبول ولكن تم الإيقاف قبل الإنهاء الطبيعي." },
                tailIncomplete = { "الأجزاء غير المكتملة من \"$it\" لم تتم متابعتها." },
                example = "مثال:\nتم الإيقاف. قبل التوقف:\n- تم فتح الإعدادات والتحقق من الشبكة والإنترنت والبلوتوث.\n- لم يتم التحقق من الشاشة والصوت بعد.",
            )
            t.startsWith("fa") -> StopPhrase(
                isChinese = false,
                headEmpty = "قبل از شروع هر اقدامی متوقف شد.",
                headWithActs = "متوقف شد. قبل از توقف:",
                visited = "بازدید شد: ",
                observed = "مشاهده شد: ",
                actions = "اقدامات: ",
                confirmedProgress = "پیشرفت تأییدشده: ",
                externalSent = "ارسال به بیرون: ",
                stepsFailed = "مرحله ناموفق بود",
                drafting = "در حال نوشتن هنگام توقف: ",
                tailComplete = { "«$it» معیارهای پذیرش را برآورده کرد اما پیش از پایان عادی متوقف شد." },
                tailIncomplete = { "بخش‌های ناتمام «$it» ادامه نیافت." },
                example = "مثال:\nمتوقف شد. قبل از توقف:\n- تنظیمات باز شد و «شبکه و اینترنت» و «بلوتوث» بررسی شد.\n- «نمایشگر» و «صدا» هنوز بررسی نشده‌اند.",
            )
            t.startsWith("tr") -> StopPhrase(
                isChinese = false,
                headEmpty = "İşlemlere başlamadan önce durduruldu.",
                headWithActs = "Durduruldu. Durdurulmadan önce:",
                visited = "Ziyaret edildi: ",
                observed = "Gözlemlendi: ",
                actions = "İşlemler: ",
                confirmedProgress = "Onaylanan ilerleme: ",
                externalSent = "Dışarıya gönderildi: ",
                stepsFailed = "adım başarısız oldu",
                drafting = "Durdurulduğunda yazılıyordu: ",
                tailComplete = { "“$it” kabul kriterlerini karşıladı ancak normal bitişten önce durduruldu." },
                tailIncomplete = { "“$it” için tamamlanmayan kısımlar devam ettirilmedi." },
                example = "Örnek:\nDurduruldu. Durdurulmadan önce:\n- Ayarlar açıldı, Ağ ve internet ile Bluetooth kontrol edildi.\n- Ekran ve Ses henüz kontrol edilmedi.",
            )
            t.startsWith("id") || t.startsWith("in") -> StopPhrase(
                isChinese = false,
                headEmpty = "Dihentikan sebelum memulai tindakan apa pun.",
                headWithActs = "Dihentikan. Sebelum berhenti:",
                visited = "Dikunjungi: ",
                observed = "Dilihat: ",
                actions = "Tindakan: ",
                confirmedProgress = "Kemajuan terkonfirmasi: ",
                externalSent = "Terkirim ke luar: ",
                stepsFailed = "langkah gagal",
                drafting = "Sedang diketik saat berhenti: ",
                tailComplete = { "“$it” telah memenuhi kriteria penerimaan, tetapi dihentikan sebelum selesai normal." },
                tailIncomplete = { "Bagian dari “$it” yang belum selesai tidak dilanjutkan." },
                example = "Contoh:\nDihentikan. Sebelum berhenti:\n- Membuka Setelan dan memeriksa Jaringan & internet serta Bluetooth.\n- Tampilan dan Suara belum diperiksa.",
            )
            else -> StopPhrase(
                isChinese = false,
                headEmpty = "Stopped before starting any actions.",
                headWithActs = "Stopped. Actions before stop:",
                visited = "Visited: ",
                observed = "Observed: ",
                actions = "Actions: ",
                confirmedProgress = "Confirmed progress: ",
                externalSent = "Sent externally: ",
                stepsFailed = "step(s) failed",
                drafting = "Drafting when stopped: ",
                tailComplete = { "“$it” reached acceptance criteria, but was stopped before normal finish." },
                tailIncomplete = { "“$it” incomplete parts were not continued." },
                example = "Example:\nStopped. Before stopping:\n- Opened Settings and checked Network & internet and Bluetooth.\n- Display and Sound have not been checked yet.",
            )
        }
    }
}
