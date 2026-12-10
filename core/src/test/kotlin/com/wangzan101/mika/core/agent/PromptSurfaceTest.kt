// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.TokenEstimate
import com.wangzan101.mika.core.cap.root.RootPort
import com.wangzan101.mika.core.cap.root.RootRun
import com.wangzan101.mika.core.learn.knowledge.GuideCatalog
import com.wangzan101.mika.core.learn.memory.MemoryItem
import com.wangzan101.mika.core.learn.memory.MemoryPersistence
import com.wangzan101.mika.core.learn.memory.MemoryStore
import com.wangzan101.mika.core.learn.memory.UserUtterances
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.cap.sandbox.FakeSandbox
import com.wangzan101.mika.core.cap.sandbox.SandboxStatus
import com.wangzan101.mika.core.testing.PromptSurface
import com.wangzan101.mika.core.tool.FakeScreen
import com.wangzan101.mika.core.tool.ToolDispatcher
import com.wangzan101.mika.core.screen.vision.JvmTestImageOps
import com.wangzan101.mika.core.screen.vision.VisionService
import com.wangzan101.mika.core.screen.vision.says
import com.wangzan101.mika.core.cap.web.FakeWebPort
import kotlinx.coroutines.runBlocking
import org.junit.Test
import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.learn.knowledge.KnowledgeStore

/**
 * Every prompt surface the model can see: the full system prompt for each capability combination, each tool's definition (name, description, parameter schema),
 * and the prompts of internal roles. Golden files are in core/src/test/resources/prompt-surface/; they must be identical before and after a refactor.
 * Regenerate: ./gradlew :core:test --tests '*PromptSurface*' -PupdateSnapshots
 */
class PromptSurfaceTest {
    private class Mem : MemoryPersistence {
        override fun load(): List<MemoryItem> = emptyList()
        override fun save(items: List<MemoryItem>) {}
    }

    /** Has the mini app capability but no mini apps at all: the only addition at the start is the miniapp_open entry. */
    private object NoMiniApps : com.wangzan101.mika.core.miniapp.MiniAppPort {
        override fun list() = emptyList<com.wangzan101.mika.core.miniapp.IndexApp>()
        override fun card(id: String): String? = null
        override fun file(id: String, path: String): String? = null
        override fun query(id: String, action: String?, sql: String?, params: kotlinx.serialization.json.JsonObject, forModel: Boolean) =
            com.wangzan101.mika.core.miniapp.ActionResult.Rejected("no_app", id)
        override suspend fun run(id: String, action: String, params: kotlinx.serialization.json.JsonObject, source: String, allowAsk: Boolean, page: com.wangzan101.mika.core.miniapp.PageCaller?) =
            com.wangzan101.mika.core.miniapp.ActionResult.Rejected("no_app", id)
        override fun undo(id: String, batch: Long, source: String) = com.wangzan101.mika.core.miniapp.ActionResult.Rejected("no_app", id)
        override fun batchOf(id: String, table: String, row: Long): Long? = null
        override suspend fun save(req: com.wangzan101.mika.core.miniapp.SaveRequest) = com.wangzan101.mika.core.miniapp.SaveOutcome.Invalid(listOf("not here"))
        override fun boundTo(conversationId: String): String? = null
        override fun signals(id: String, signals: Set<String>) {}
    }

    private class Combo(val tools: () -> ToolDispatcher, val flags: SpeedFlags = SpeedFlags.OFF, val memory: MemoryStore? = null)

    private val bundled = KnowledgeStore(KnowledgeStore.loadBundled())
    private val LAYERS = linkedMapOf("chat" to emptyList(), "phone" to listOf("phone"), "web" to listOf("web"), "all" to listOf("phone", "web", "sandbox"))
    private val combos: Map<String, Combo> = linkedMapOf(
        "phone" to Combo({ toolDispatcher(FakeScreen()) }),
        "phone-inline-batch" to Combo({ toolDispatcher(FakeScreen(), inlineScreen = true) }, SpeedFlags(inlineScreen = true, batchSteps = true)),
        "phone-web" to Combo({ toolDispatcher(FakeScreen(), web = FakeWebPort()) }),
        "phone-sandbox-offline" to Combo({ toolDispatcher(FakeScreen(), sandbox = FakeSandbox(), workspace = { "w" }) }),
        "phone-web-sandbox-online" to Combo({
            toolDispatcher(FakeScreen(), web = FakeWebPort(), sandbox = FakeSandbox(SandboxStatus.Ready(network = true)), workspace = { "w" })
        }),
        "phone-sandbox-preparing" to Combo({ toolDispatcher(FakeScreen(), sandbox = FakeSandbox(SandboxStatus.NotInstalled), workspace = { "w" }) }),
        // On a rooted phone, the user turned on root commands
        "phone-root" to Combo({ toolDispatcher(FakeScreen(), root = object : RootPort {
            override suspend fun run(command: String, timeoutMs: Long): RootRun = RootRun.Unavailable
        }) }),
        "everything" to MemoryStore(Mem(), clock = { 1L }, ids = { "m" }).let { mem ->
            Combo({
                toolDispatcher(
                    FakeScreen(), visionEnabled = true, skills = GuideCatalog.loadBundled(), vision = VisionService(says(), JvmTestImageOps),
                    web = FakeWebPort(), inlineScreen = true, deepLinks = true,
                    memory = mem, utterances = UserUtterances(), sandbox = FakeSandbox(SandboxStatus.Ready(network = false)), workspace = { "w" },
                    personalSkills = com.wangzan101.mika.core.learn.skills.InMemoryPersonalSkills(),
                    // Subtask and records of earlier turns: history_read appears only when an earlier turn has a recorded run
                    runSpec = com.wangzan101.mika.core.run.RunSpec(com.wangzan101.mika.core.run.RunId("t"), "t", "thread",
                        priorTurns = listOf(Turn("之前", "好", "succeeded", runId = "r1"))),
                    childHost = com.wangzan101.mika.core.run.ChildRunHost { spec, _ ->
                        com.wangzan101.mika.core.run.ChildResult(spec.id, com.wangzan101.mika.core.run.ChildPhase.Completed, "") },
                    runRecords = NoRecords,
                    miniapps = NoMiniApps,
                )
            }, SpeedFlags(inlineScreen = true, batchSteps = true, deepLinks = true), mem)
        },
    )

    /** With [open], the previous turn used three groups: all opened at the start (those this task provides); otherwise all folded, entry tools only. */
    private fun offered(c: Combo, open: Boolean = true): FakeRequestCapture = runBlocking {
        val m = FakeRequestCapture()
        AgentLoop(m, c.tools(), SystemPrompt.identity(), flags = c.flags, memory = c.memory)
            .run("t", if (open) listOf(Turn("之前", "好", "succeeded", groups = listOf("phone", "web", "sandbox"))) else emptyList())
        m
    }

    /** System prompt for each combination with every group opened (for the folded form see layeredSurfaces). */
    @Test fun systemPromptPerCombination() {
        for ((name, c) in combos) {
            val m = offered(c)
            PromptSurface.check("system/$name", PromptSurface.system(m.system!!, m.tools))
        }
    }

    @Test fun toolDefinitions() {
        // A tool with the same name can have several definitions depending on how many screens this task has (one extra surface parameter), and entry tools have a short description when folded: list every one
        val all = combos.values.flatMap { offered(it).tools + offered(it, open = false).tools }
            .distinctBy { it.name + it.description + it.parametersJsonSchema }.sortedBy { it.name }
        PromptSurface.check("tools", PromptSurface.tools(all))
    }

    /**
     * After layering, the full first request in each case (system prompt + full definition of every tool), same combination as everything, no confirmation tool per the product path:
     * chat only chats (all folded), phone / web used that group in the previous turn (opened at the start), all has all three groups opened. Sizes are written separately to layers/sizes.
     */
    @Test fun layeredSurfaces() {
        val c = combos.getValue("everything")
        val sizes = StringBuilder()
        for ((name, groups) in LAYERS) {
            val m = FakeRequestCapture()
            val prior = if (groups.isEmpty()) emptyList() else listOf(Turn("之前", "好", "succeeded", groups = groups))
            runBlocking { AgentLoop(m, c.tools(), SystemPrompt.identity(), flags = c.flags, memory = c.memory, confirmations = null).run("t", prior) }
            PromptSurface.check("layers/$name", PromptSurface.layer(m.system!!, m.tools))
            val system = m.system!!.toByteArray().size
            val tools = m.tools.sumOf { (it.name + it.description + it.parametersJsonSchema).toByteArray().size }
            val tokens = TokenEstimate.of(listOf(com.wangzan101.mika.core.model.Message(com.wangzan101.mika.core.model.Role.User,
                listOf(Part.Text(m.system!! + m.tools.joinToString("") { it.name + it.description + it.parametersJsonSchema })), com.wangzan101.mika.core.model.Author.Mika)))
            sizes.appendLine("$name: system $system bytes, ${m.tools.size} tools $tools bytes, total ${system + tools} bytes, ~$tokens tokens")
        }
        print(sizes)
        PromptSurface.check("layers/sizes", sizes.toString())
    }

    @Test fun rolePrompts() {
        PromptSurface.check("roles", PromptSurface.roles())
    }

    /** Persona layer: the full text of the fixed header, footer and body, so a change under review shows the diff directly. Without a persona the other golden files are unaffected. */
    @Test fun personaLayer() {
        PromptSurface.check("persona/layer", com.wangzan101.mika.core.prompt.PersonaPrompt.layer("测试人格", "先给结论,再展开;少用感叹号。")!!)
    }

    /** What the model sees in addition or differently after the name is changed: the identity paragraph, the note that "Mika is the name of the app", and the persona layer's fixed header. */
    @Test fun personaRenamed() {
        val identity = SystemPrompt.identity("辉夜").substringBefore("\n\nPrinciples:")
        val layer = com.wangzan101.mika.core.prompt.PersonaPrompt.layer("测试人格", "先给结论。", assistant = "辉夜")!!.substringBefore("\n\nWhat the persona may change")
        PromptSurface.check("persona/renamed", identity + "\n\n---\n\n" + layer)
    }

    /** Persona layer with options: fixed header and footer + the sentences of the options + what the user wrote. */
    @Test fun personaLayerWithOptions() {
        val style = com.wangzan101.mika.core.prompt.PersonaStyle(
            base = com.wangzan101.mika.core.prompt.PersonaStyle.Base.Crisp,
            emoji = com.wangzan101.mika.core.prompt.PersonaStyle.Level.Less,
            length = com.wangzan101.mika.core.prompt.PersonaStyle.Level.Less,
            progress = com.wangzan101.mika.core.prompt.PersonaStyle.Level.Less,
        )
        PromptSurface.check("persona/layer-options", com.wangzan101.mika.core.prompt.PersonaPrompt.layer("测试人格", "先给结论,再展开;少用感叹号。", style)!!)
    }

    @Test fun feedbackFromTools() {
        PromptSurface.check("feedback-tools", runBlocking { PromptSurfaceFeedback.tools() })
    }

    @Test fun feedbackFromLoop() {
        PromptSurface.check("feedback-loop", PromptSurfaceFeedback.loop())
    }

    private object NoRecords : com.wangzan101.mika.core.run.record.RunRecords {
        override suspend fun summary(runId: String): com.wangzan101.mika.core.run.record.RunSummary? = null
        override suspend fun events(runId: String) = emptyList<com.wangzan101.mika.core.run.record.RunEvent>()
    }

    /** Only replies with finish: records the system prompt and tools of the opening request. */
    private class FakeRequestCapture : com.wangzan101.mika.core.model.ChatModel {
        override val capabilities = com.wangzan101.mika.core.model.Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false)
        var system: String? = null
        var tools: List<com.wangzan101.mika.core.model.ToolSpec> = emptyList()
        override suspend fun complete(system: String, messages: List<com.wangzan101.mika.core.model.Message>, tools: List<com.wangzan101.mika.core.model.ToolSpec>): ModelReply {
            if (this.system == null) { this.system = system; this.tools = tools }
            return com.wangzan101.mika.core.testing.answerReply("ok")
        }
    }
}
