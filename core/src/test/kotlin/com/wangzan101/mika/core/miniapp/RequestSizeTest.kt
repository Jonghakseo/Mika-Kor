// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

import com.wangzan101.mika.core.agent.AgentLoop
import com.wangzan101.mika.core.agent.ContextBuilder
import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.TokenEstimate
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.run.RunId
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.core.run.RunProvenance
import com.wangzan101.mika.core.run.RunSpec
import com.wangzan101.mika.core.screen.vision.LocScreen
import com.wangzan101.mika.core.testing.answerReply
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneOffset

/**
 * Design doc §17: with no mini apps and with 30 mini apps, the request size for the same task unrelated to mini apps differs by no more than the entry note plus 600 tokens.
 * Goes through the real request assembly (the system prompt, messages and tool definitions AgentLoop gives the model at the start); only the model is swapped for a fake that records requests.
 */
class RequestSizeTest {
    @get:Rule val tmp = TemporaryFolder()

    private val store by lazy { MiniAppStore(tmp.root.resolve("miniapps"), JdbcOpener, { 1_800_000_000_000L }) }
    private val port by lazy { LocalMiniAppPort(store, MiniAppSaver(store, { _, _ -> emptyList() }, ZoneOffset.UTC), NoHost, ZoneOffset.UTC) }

    @After fun closeAll() = store.list().forEach { store.delete(it.id) }

    private object NoHost : MiniAppHost {
        override fun paused() = false
        override fun scriptsAvailable() = false
        override suspend fun askMika(appId: String, goal: String) = error("not used")
        override suspend fun ai(appId: String, prompt: String) = error("not used")
        override suspend fun script(appId: String, file: File, input: String) = error("not used")
    }

    /** Fake model that records the request at the start. */
    private class Recorder : ChatModel {
        override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false)
        var tokens = 0
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            if (tokens == 0) tokens = TokenEstimate.of(system) + TokenEstimate.of(messages) +
                tools.sumOf { TokenEstimate.of(it.name) + TokenEstimate.of(it.description) + TokenEstimate.of(it.parametersJsonSchema) }
            return answerReply("好了")
        }
    }

    private val task = "定个 9 点的闹钟"

    /** Size of the one request at the start of a task with the user present; with [withMiniApps], the mini app tools are installed and the start-of-run index is given (the same ContextBuilder.miniAppIndex as MiniApps.index in the App). */
    private fun requestTokens(withMiniApps: Boolean): Int = runBlocking {
        val spec = RunSpec(RunId("r1"), task, "conv-1", provenance = RunProvenance(RunOrigin.Ui))
        val d = if (withMiniApps) toolDispatcher(LocScreen(), runSpec = spec, miniapps = port) else toolDispatcher(LocScreen(), runSpec = spec)
        val index = if (withMiniApps) ContextBuilder.miniAppIndex(port.list(), task, store.clock()) else null
        val model = Recorder()
        AgentLoop(model, d, "B", miniapps = index).run(task)
        model.tokens
    }

    private val samples = listOf(
        MiniAppSamples.LEDGER_JSON to MiniAppSamples.LEDGER_HTML,
        MiniAppSamples.PRICE_WATCH_JSON to MiniAppSamples.PRICE_WATCH_HTML,
        MiniAppSamples.PARCEL_JSON to MiniAppSamples.PARCEL_HTML,
    )

    /** Installs [n] apps, rotating through the three samples, each with a distinct name. */
    private fun install(n: Int) = repeat(n) { i ->
        val (json, html) = samples[i % samples.size]
        val m = parseManifest(json).getOrThrow().let { it.copy(name = "${it.name} ${i + 1}") }
        store.create(m, mapOf(m.ui to html.toByteArray()), AppOrigin.Own, null)
    }

    @Test fun thirtyAppsCostAtMostTheEntryNotePlus600() {
        val off = requestTokens(withMiniApps = false)
        val none = requestTokens(withMiniApps = true)
        install(30)
        assertEquals(30, store.list().size)
        val thirty = requestTokens(withMiniApps = true)
        // Entry tool: how much more there is with mini apps on but none installed than with them off. Measured at about 210 =
        // name miniapp_open 3 + short note prompts/entries/miniapp_open.md 60 + parameters (id, file and the shared reason) 107 + the capability group line 40;
        // the parameters and the group line are structural overhead every entry tool pays; "a few dozen tokens" refers to the short note
        val entry = none - off
        println("request tokens: off=$off, 0 apps=$none (entry $entry), 30 apps=$thirty (index ${thirty - none})")
        assertTrue("entry $entry", entry in 1..ENTRY_CEILING)
        assertTrue("30 apps add ${thirty - none} over 0 apps", thirty - none <= MiniAppIndex.BUDGET_TOKENS)
        assertTrue("30 apps vs off: ${thirty - off}", thirty - off <= ENTRY_CEILING + MiniAppIndex.BUDGET_TOKENS)
    }

    /** The entry tool's short note is the "entry note (a few dozen tokens)" of design doc §10.1, the same order of magnitude as the phone, web and sandbox entry tools. */
    @Test fun entryNoteStaysInTheTensOfTokens() {
        val note = TokenEstimate.of(Prompts.entry("miniapp_open"))
        assertTrue("entry note $note", note in 1..ENTRY_NOTE_CEILING)
    }

    private companion object {
        /** Ceiling for the entry tool as a whole (name, short note, parameters, group line): measured at about 210, plus a little headroom; falling back to the full text for the short note (about 180 more) would exceed it. */
        const val ENTRY_CEILING = 250
        const val ENTRY_NOTE_CEILING = 100
    }
}
