// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.screen.observation.Place
import com.wangzan101.mika.core.screen.observation.PlaceKind
import com.wangzan101.mika.core.prompt.Feedback
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.learn.knowledge.AppCandidates
import com.wangzan101.mika.core.learn.knowledge.ChannelAdvisor
import com.wangzan101.mika.core.learn.knowledge.KnowledgeEntry
import com.wangzan101.mika.core.learn.memory.MemoryContext
import com.wangzan101.mika.core.learn.memory.ProfileContext
import com.wangzan101.mika.core.miniapp.PageValues
import com.wangzan101.mika.core.learn.knowledge.toolsNote
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.proactive.ObservedContext
import com.wangzan101.mika.core.run.record.Redactor
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.run.RunInbox
import com.wangzan101.mika.core.learn.replay.RouteAnchors
import com.wangzan101.mika.core.screen.map.ScreenMapRender
import com.wangzan101.mika.core.screen.uistate.interfaces
import kotlinx.coroutines.CancellationException
import com.wangzan101.mika.core.general.HISTORY_READ
import com.wangzan101.mika.core.general.VIEW_USER_SCREEN
import com.wangzan101.mika.core.agent.AgentLoop.LoopHistory
import com.wangzan101.mika.core.agent.AgentLoop.LoopOpening
import com.wangzan101.mika.core.agent.AgentLoop.Companion.APP_CANDIDATES_STATE
import com.wangzan101.mika.core.agent.AgentLoop.Companion.STEER_MARKER

// Agent loop: opening and history preparation, knowledge injection, runtime state and steer appending
internal suspend fun AgentLoop.prepareOpening(raw: String, rawPrior: List<Turn>): LoopOpening {
    // Screens the user sent: this message is given in full (the words, the screenshot, the details), those in earlier turns are reduced to one line; everything below uses the converted message
    val shots = UserScreenTurns(userScreens, zone, tools.seesImages, canAskVision = !tools.seesImages && tools.vision != null && tools.definitions().any { it.name == VIEW_USER_SCREEN },
        image = { tools.modelImage(it, null) }, seen = tools::noteUserScreen).also { screens = it }
    user.answerText = shots::asText
    val opening = shots.render(raw)
    val task = opening?.said ?: raw
    taskText = task
    latestWords = ownWords(raw, opening)
    val priorTurns = shots.collapse(rawPrior)
    // A notification reminder turn has no words from the user, so it does not count toward "what the user said in earlier turns"
    earlierGoals = priorTurns.filterNot(NoticeTurn::isNotice).map { it.userText }
    val context = Conversation.context(priorTurns)
    // Only "the user's explicit confirmation in the previous turn + the assistant's suggestion/question in the turn before it" can be quoted across turns by memory_save; earlier turns and the assistant's original text are not accepted.
    val confirmation = rawPrior.lastOrNull()
    val proposal = rawPrior.dropLast(1).lastOrNull()
    // This exception does not apply when the conversation contains a notification reminder (third-party text): the reminder turn ends with a question, and the user replying "好的" (OK) cannot be grounds for quoting the notification content.
    // It looks at all stored turns: even several turns after the reminder, the assistant's answers may still be relaying the notification.
    // It also does not apply when this task carries the part "obtained from notifications": the previous turn's suggestion may have been based on that part, and the user replying "好的" (OK)
    // must not turn what is in it into a memory "said by the user". What the user said explicitly (present in this turn's own words) can be recorded as usual.
    if (confirmation != null && proposal != null && !NoticeTurn.tainted(rawPrior) && observed == null) {
        utterances?.addPreviousConfirmation(UserWords.said(confirmation.userText, tools), proposal.outcome, proposal.status)
    }
    utterances?.add(UserWords.said(opening?.words ?: raw, tools))
    // Memory block: after the conversation context and before the task text; the entries used are recorded by code
    usedMemory = emptyList()
    // If the memory file could not be read last time (keystore temporarily unavailable), read it again; if it still cannot be read, this run carries no memory
    // The product path uses Auto: if the whole memory fits, inject all of it (so search misses nothing); only when it does not fit, fall back to search
    val block = memory?.takeIf { it.reloadIfNeeded() }?.let {
        MemoryContext.build(it.items.value, PageValues.plain(task), priorTurns.lastOrNull()?.userText?.let(PageValues::plain), tools.legacy::rewrite,
            mode = MemoryContext.Mode.Auto, contextTokens = model.capabilities.contextTokens)
    }
    if (block?.message != null) {
        usedMemory = block.usedIds
        memory?.markUsed(block.usedIds)
        emit(RunEvent.MemoryUsed(now(), block.usedIds))
    }
    return LoopOpening(task, priorTurns, opening, context, block?.message)
}

internal suspend fun AgentLoop.prepareHistory(opening: LoopOpening): LoopHistory {
    val installed = try { installedApps() } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
    val labels = installed.toMap()
    openingMark("apps")
    // Finding Apps, knowledge and skills by text uses the plain text (mini app page-value markers removed, see PageValues); what goes to the model is still opening.task
    val words = PageValues.plain(opening.task)
    val matched = knowledge?.matchTask(words, Int.MAX_VALUE, installed).orEmpty()
    openingMark("knowledge")
    stages?.prepare(latestWords, installed, matched)
    openingMark("stages")
    // Installed Apps the message may refer to: those whose package name a knowledge entry already gave are not given again
    val candidates = AppCandidates.resolve(words, installed, appKinds,
        covered = matched.flatMap { it.packages }.toSet(),
        otherNames = matched.flatMap { listOf(it.display, it.name) + it.aliases }).also { c ->
        if (c.isNotEmpty()) emit(RunEvent.State(now(), APP_CANDIDATES_STATE, c.joinToString(",") { it.pkg }))
    }
    openingMark("candidates")
    val index = if (skills != null && recommendSkills) GuideRecommender.index(skills, words, model.capabilities.contextTokens) else null
    val start = ctx.start(
        opening.task, priorTurns = opening.context?.let { (it.parts.single() as Part.Text).text }?.let { prior ->
            // Mention that what was read in earlier turns can be looked up (only for turns with a recorded run and when history_read is provided)
            if (tools.definitions().any { it.name == HISTORY_READ }) Feedback.format("history_hint", "turns" to prior) else prior
        },
        memory = listOfNotNull(ProfileContext.render(profileSnapshot), opening.memoryMessage).takeIf { it.isNotEmpty() }?.joinToString("\n\n"),
        observed = observed,
        deskNote = deskNote,
        taskSource = taskSourceNote(provenance.origin),
        channel = listOfNotNull(if (knowledge != null) channelLine(matched) else null, AppCandidates.line(candidates)).joinToString("\n").ifEmpty { null },
        knowledge = matched, knowledgeNote = toolsNote(tools.scriptsOffered()), withLinks = flags.deepLinks,
        miniapps = miniapps,
        skillsIndex = index,
        taskImages = opening.screen?.images.orEmpty(), screens = opening.screen?.details.orEmpty(),
    )
    val history = start.messages.toMutableList()
    openingMark("context")
    // Carried the part "obtained from notifications": record an entry (length only). It counts once given, regardless of whether it fit in the end
    observed?.let { emit(RunEvent.State(now(), ObservedContext.RUN_STATE, it.length.toString())) }
    start.knowledge.filter { it.trial }.forEach { emit(RunEvent.State(now(), "knowledge_trial_used", it.name)) }
    // Links are given only when open_link is available, and only those in the entries actually given to the model are allowed
    if (flags.deepLinks) start.knowledge.forEach { tools.allowLinks(it) }
    return LoopHistory(history, labels)
}

/** The task was not said by the user in the conversation on the spot: if dispatched by a computer via MCP, or triggered by automation or a schedule, add a line saying so; others (sent by the user in a conversation or chat channel, subtasks) carry nothing. */
internal fun taskSourceNote(origin: RunOrigin): String? = when (origin) {
    RunOrigin.Mcp -> Feedback["task_source.mcp"]
    RunOrigin.Trigger -> Feedback["task_source.trigger"]
    RunOrigin.Ui, RunOrigin.Channel, RunOrigin.Child -> null
}

/** Adds the reference material of the foreground App/site to history (deterministic, not guessed by keywords); skills are all listed at the start and not added again here. For an App with a screen map, a page structure section follows APP.md. */
internal suspend fun AgentLoop.injectKnowledge(history: MutableList<Message>, e: KnowledgeEntry?, pkg: String?) {
    ctx.knowledge(e, toolsNote(tools.scriptsOffered()), flags.deepLinks)?.let { m ->
        if (flags.deepLinks) tools.allowLinks(e!!)
        history += m
        if (e?.trial == true) emit(RunEvent.State(now(), "knowledge_trial_used", e.name))
    }
    // A screen map is tried only once: dedup comes first; when not wired up, already tried or no map, it reads neither the screen nor the disk again
    if (pkg == null || screenMaps == null || !ctx.firstScreenMapAttempt(pkg)) return
    val graph = screenMaps.load(pkg)
    if (graph == null || graph.nodes.isEmpty()) return
    val skeleton = tools.interfaces.peek()?.let { s -> RouteAnchors.texts(s).toSet() }
    ScreenMapRender.renderMapFor(graph, skeleton)?.let { map ->
        history += ctx.screenMap(pkg, map)
    }
}

/**
 * This step's runtime state is appended to the end of the step's last message (the one not yet sent), and is trimmed and folded together with the step;
 * sent messages are never changed, so the request prefix only grows step by step. When the last message is an assistant message (which does not happen in the normal flow), a separate one is appended.
 * On the web, the version is read from what the browser's current tab actually uses.
 */
internal suspend fun AgentLoop.appendRuntimeState(history: MutableList<Message>, place: Place?, labels: Map<String, String>, step: Int, pending: String?) {
    val mode = if (place?.kind == PlaceKind.Site) tools.placeMode() else null
    val state = ctx.runtimeState(place, place?.name?.let(labels::get), mode, step, maxSteps, now(), latestWords,
        listOfNotNull(pending, stages?.hint()).takeIf { it.isNotEmpty() }?.joinToString("\n"))
    val last = history.lastOrNull()
    if (last == null || last.role == Role.Assistant) history += Message(Role.User, listOf(state), Author.Mika)
    else history[history.lastIndex] = last.copy(parts = last.parts + state)
}

/**
 * What the user typed this time in this message: the screen note, the browser page note, the quoted part and attachment lines are removed in turn (see [UserWords.typed]; all removed when several are present);
 * if none are present it is the original message; empty when only a screen, only a quote, only selected text or only attachments were sent.
 * The message given to the model carries a fixed English note and steer markers, possibly followed by runtime state, so it cannot be used to tell the user's language.
 */
internal fun AgentLoop.ownWords(raw: String, shown: UserScreenTurns.Rendered?): String = UserWords.typed(shown?.words ?: raw, tools)

internal suspend fun AgentLoop.channelLine(matched: List<KnowledgeEntry>): String? {
    val facts = channelFacts ?: return null
    val f = try { facts() } catch (e: CancellationException) { throw e } catch (e: Exception) { return null }
    return ChannelAdvisor.line(matched, tools.skillCatalog, f)
}

/**
 * A steer is a separate real user line; it is only appended between two steps and never rewrites messages already sent to the model.
 * When a steer carries the user's current screen it is converted the same way as the opening words: the words together with the screenshot, followed by the screen details.
 */
internal suspend fun AgentLoop.appendSteers(history: MutableList<Message>, inbox: RunInbox?): Boolean =
    appendSteers(history, inbox?.takeSteers().orEmpty())

internal suspend fun AgentLoop.appendSteers(history: MutableList<Message>, updates: List<RunInbox.UserSteer>): Boolean {
    updates.forEach { update ->
        val shown = screens?.render(update.text)
        val words = ownWords(update.text, shown)
        if (words.isNotBlank()) latestWords = words
        history += Message(Role.User, listOf(Part.Text("$STEER_MARKER\n${shown?.said ?: update.text}")) + shown?.images.orEmpty(), Author.User)
        shown?.details?.forEach { (source, body) -> history += ctx.userScreen(source, body) }
        utterances?.add(UserWords.said(shown?.words ?: update.text, tools))
        emit(RunEvent.State(now(), "steer_received", RunEvent.clip(Redactor.text(update.messageId))))
    }
    return updates.isNotEmpty()
}
