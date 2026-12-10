// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.phone

import com.wangzan101.mika.core.capability.Capability
import com.wangzan101.mika.core.capability.CapabilityKey
import com.wangzan101.mika.core.capability.CapabilityStatus
import com.wangzan101.mika.core.capability.Paced
import com.wangzan101.mika.core.screen.uistate.DwellStop
import com.wangzan101.mika.core.screen.uistate.IdleScroll
import com.wangzan101.mika.core.screen.uistate.PlacePace
import com.wangzan101.mika.core.screen.uistate.dwellStopped
import com.wangzan101.mika.core.capability.PromptEnv
import com.wangzan101.mika.core.screen.uistate.Surface
import com.wangzan101.mika.core.screen.observation.Look
import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.screen.uistate.ScreenPort
import com.wangzan101.mika.core.tool.AgentTool
import com.wangzan101.mika.core.tool.ArgError
import com.wangzan101.mika.core.tool.PACKAGE_NAME_RE
import com.wangzan101.mika.core.tool.ToolContext
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.screen.uistate.EffectKind
import com.wangzan101.mika.core.screen.uistate.ScreenSnapshot
import com.wangzan101.mika.core.screen.uistate.sessions
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Phone: the phone set of screen tools, opening Apps and links.
 * [pacing] is the pace of step-by-step operation in Apps (see [AppPacing]): make up the dwell before screen-changing actions, and Apps that limit browsing speed have a screen cap;
 * [appTempo] gives the actual pace of this App by package name ([AppTempo]), [appCapped] says which Apps limit browsing speed (screens counted, subject to the cap);
 * when [idle] is given, it scrolls gently a few times while dwelling on a new screen (see [IdleScroll]).
 */
internal class PhoneCapability(
    val screen: ScreenPort,
    /** Speed switch deepLinks: provides the tool for opening links. */
    val deepLinks: Boolean,
    pacing: AppPacing = AppPacing.Off,
    appTempo: (String) -> AppTempo = { AppTempo.NORMAL },
    appCapped: (String) -> Boolean = { false },
    idle: IdleScroll? = null,
    val smsLogin: com.wangzan101.mika.core.cap.phone.sms.SmsLoginPort? = null,
) : Capability {
    val dwell = AppDwell(pacing, appTempo, appCapped, idle)

    override val id = PHONE
    private val tools = PhoneGroup.tools

    override val folds = true

    override fun status(): CapabilityStatus = CapabilityStatus.Available

    override fun tools(): List<AgentTool> = tools

    override val family = PHONE_FAMILY

    override val surface = Surface(PHONE_FAMILY, screen, declaredTarget = { app ->
        if (!PACKAGE_NAME_RE.matches(app)) throw ArgError("app", "must be an Android package name")
        app
    }, targetNote = "the exact package name of the app")

    /**
     * The phone section goes along with the tools that open and list Apps; it is not given when the phone group is folded.
     * The app access rules are appended only when the user has blocked Apps (or the setting cannot be read): when the list is empty phone tools are never refused because of it, so the model does not need this section.
     */
    override fun sections(env: PromptEnv): List<String> {
        if (!env.isOpen(id) || tools.none { it.verb in SECTION_VERBS && it.name in env.offered }) return emptyList()
        val access = screen.appAccess.current()
        return listOfNotNull(
            env.gate(Prompts.capability(PHONE)),
            Prompts.capability(APP_ACCESS).takeIf { !access.available || access.blocked.isNotEmpty() },
        )
    }

    override fun onTaskStart(ctx: ToolContext) {
        ctx[KEY] = this
        dwell.onIdleScroll = { ctx.sessions[id]?.movedByMika() }
    }

    /** The user answered: the screen counts of Apps that limit browsing speed start over (the user agreed to keep looking). */
    override fun onUserAnswered(ctx: ToolContext) = dwell.userAnswered()

    /** After an outward action in an App succeeds, this App no longer has a screen cap (batch contacting and posting run until the App's own limit). */
    override fun onOutwardEnd(ctx: ToolContext, site: String, done: Boolean) = dwell.outwardEnd(site, done)

    /**
     * Before a screen-changing action, dwell at the pace for the App: which App it is in right now and how many characters this screen has are taken from the screen the model read most recently.
     * Actions that change screens within an App (tap, swipe, back, key press, gesture) are not done in an App that limits browsing speed once the screen cap is reached, and page_limit is reported; typing, clearing, scrolling,
     * setting a wheel picker, opening another App and the outward action itself are not blocked. When the next action does not act on a position on the screen (back, key press, scroll by direction), it may scroll gently a few times during the dwell.
     */
    override suspend fun beforeWrite(ctx: ToolContext, verb: Verb?, outward: Boolean): Paced {
        if (!dwell.paced) return Paced.NONE
        val shown = ctx.sessions[id]?.lastSnapshot
        return try {
            val d = dwell.before(shown?.packageName, shown?.let(::textChars) ?: 0, gate = !outward && verb in BROWSES,
                port = screen.takeIf { verb in IDLE_BEFORE })
            Paced(d.waitMs, d.idleScrolls)
        } catch (e: DwellStop) {
            Paced(stop = dwellStopped(e))
        }
    }

    /** The action is done: a big UI change or a switch of App counts as moving to a new screen (scrolling down to read the rest of the same page does not count toward the screen count). */
    override fun afterWrite(ctx: ToolContext, verb: Verb?, result: JsonObject) {
        if (!dwell.paced) return
        val effect = result["effect"] as? JsonObject
        val kind = EffectKind.of((effect?.get("kind") as? JsonPrimitive)?.contentOrNull)
        val newScreen = kind == EffectKind.Done || kind == EffectKind.PlaceChanged
        val app = (effect?.get("to") as? JsonPrimitive)?.contentOrNull ?: ctx.sessions[id]?.lastSnapshot?.packageName
        dwell.after(app, newScreen, counts = verb != Verb.Scroll)
    }

    /** Take another look: the current UI state of the App on the phone right now. */
    override suspend fun freshLook(ctx: ToolContext, withImage: Boolean): Look? = ctx.sessions[id]?.freshLook(withImage)

    /** After opening an App, watch in the background for late splash ads (see [SplashAdSkipper.watch]); replaced when an App is opened again. */
    var splashWatch: kotlinx.coroutines.Job? = null

    /** How many times in a row system commands have failed; reset to zero on one success. */
    var commandFailures = 0

    /** This task has already reminded that system commands should switch back to dedicated tools: commands doing those kinds of things are not executed afterwards. */
    var commandSteered = false

    companion object {
        val KEY = CapabilityKey<PhoneCapability>(PHONE)
        private val SECTION_VERBS = setOf(Verb.LaunchApp, Verb.ListApps)

        /** The app access rules section (capabilities/app-access.md). */
        private const val APP_ACCESS = "app-access"

        /** Actions that change screens within an App: blocked by the screen cap of Apps that limit browsing speed. */
        private val BROWSES = setOf(Verb.Tap, Verb.Swipe, Verb.Back, Verb.PressKey, Verb.PhoneGesture)

        /** Actions that do not act on a position on the screen: a few gentle scrolls during the preceding dwell will not make them miss. */
        private val IDLE_BEFORE = setOf(Verb.Back, Verb.PressKey, Verb.Scroll)

        /** Number of characters on a screen meant for a person to read (text in input fields and hints does not count). */
        internal fun textChars(s: ScreenSnapshot): Int =
            s.elements.filter { !it.editable && !it.hint }.sumOf { it.name.codePointCount(0, it.name.length) }

        /** All tools the phone group may offer. */
        fun tools(): List<AgentTool> = PhoneGroup.tools
    }
}

/** This task's phone capability. */
internal val ToolContext.phone: PhoneCapability get() = this[PhoneCapability.KEY]!!
