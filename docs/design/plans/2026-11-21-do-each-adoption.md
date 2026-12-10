# do_each adoption Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** When the model works through items one at a time (open details → act → go back, repeated ≥3 times), it receives a mechanism-level do_each suggestion; also revive the dead code of the same_state/state_cycle guards, and give the do_each description a realistic example.

**Architecture:** Add a pure state machine `EachLoopDetector` (core/agent) that recognizes repetition by the shape of the verb sequence; AgentLoop feeds it at the end of each turn, and on a hit appends a reminder with `ctx.notice` and calls `track.markRecovery()` so the next step goes back to the main model; at the same time, wire the two existing judgments `arrived()`/`cycle()` back into `OperationGuards.frame()` (the UI state dimension, complementing the shape dimension).

**Tech Stack:** Kotlin, JUnit4, Gradle (`:core` is a pure JVM module).

**Spec:** `docs/design/specs/2026-11-21-do-each-adoption-design.md`

## Global Constraints

- General AOSP behavior, looking only at the shape of the verb sequence and UI state hashes; **no app/brand special cases at all**.
- Prompt changes only add and never change messages already sent (prefix caching); the few-shot increment is <200 tokens.
- Feedback keys are unique across `feedback/loop.md` and `feedback/tools.md`, and every key must be referenced by code as a `"<key>"` literal (enforced by `PromptLayoutTest.noOrphanFeedbackKeys`).
- Test names must match the semantics of their assertions; no test whose name does not match what it does is left.
- Working branch `worktree-do-each-adoption` (worktree), do not touch main; do not change the version number (not a release).
- Full regression uses `./gradlew :app:testDebugUnitTest` (**do not use bare `:app:test`, it runs out of memory**).

## Review Focus

1. In `frame()`, `trail` must be updated before `arrived()`; if the order is reversed, the cycle suppression inside `arrived()` uses the old trail (a timing bug that tests asserting only the final conclusion cannot catch; it needs a test case covering it).
2. `EachLoopDetector` should fire as soon as the sequence reaches exactly `REPEATS*l` (with L=2 it fires at the 6th verb, and must not wait until the window of 15 is full).
3. Motifs outside the target shape, such as a pure scrolling feed `[Observe, Scroll]×N` and two-screen comparison `[Tap?, Back]`, never fire (false positive protection).
4. After the first level of `cycleLadder` goes from 2 to 3, confirm that no other code/test in the repository depends on the old threshold 2 (grep all references to `cycleLadder`).
5. When batches (do_steps) and single steps interleave, `eachLoop.reset()` is not missed: a half-formed sequence before a batch must not be joined with what comes after the batch.

---

### Task 1: Revive the same_state / state_cycle guards

**Files:**
- Modify: `core/src/main/kotlin/com/wangzan101/mika/core/safety/guard/OperationGuards.kt` (the frame() region, lines 169-189)
- Modify: `core/src/main/kotlin/com/wangzan101/mika/core/safety/guard/GuardRules.kt` (cycleLadder at line 57 + the looping row of the class comment)
- Test: `core/src/test/kotlin/com/wangzan101/mika/core/safety/guard/OperationGuardsTest.kt` (the three tests at lines 114-183)

**Interfaces:**
- Consumes: the existing `OperationGuards.frame(id: String, hash: Long): List<GuardVerdict>`, `GuardRules.cycle(trail: List<Long>): Cycle?`, `GuardVerdict(code, severity, evidence, nudge)`.
- Produces: `GuardRules.cycleLadder(budget: Int?): List<Int>` changed to `[3, 4, lateStop(budget, 5, 6)]` (Task 3 does not depend on this task's interface, but uses the same test file).

- [ ] **Step 1: Rewrite the failing tests**

Rewrite three tests in `OperationGuardsTest.kt` (the assertions restore the real semantics matching the test names; note that the cycle gate of `arrived()` stays as it is: while looping, same_state does not speak and state_cycle speaks on its own, so the first test must use an **irregular** revisit sequence):

```kotlin
@Test fun returningToTheSameScreenWithoutAnythingNewNudgesAtThree() {
    val g = OperationGuards()
    g.frame("s0", 1L)
    // Each time, return to the same screen through a different new page (irregular revisits, no cycle): no reminder on the second arrival at 1, a reminder on the third
    val out1 = listOf(2L, 3L, 4L, 1L).mapIndexed { i, h -> g.noteAction(); g.frame("a$i", h) }.flatten()
    assertTrue(out1.toString(), out1.none { it.code == "same_state" || it.code == "state_cycle" })
    val out2 = listOf(5L, 6L, 7L).mapIndexed { i, h -> g.noteAction(); g.frame("b$i", h) }.flatten()
    assertTrue(out2.toString(), out2.isEmpty())
    g.noteAction()
    val last = g.frame("b3", 1L)
    assertEquals(listOf("same_state"), last.map { it.code })
    assertEquals(Severity.Warn, last.single().severity)
    assertTrue(last.single().nudge!!.contains("do_each"))
}

@Test fun threeStateLoopIsCaught() {
    val g = OperationGuards()
    g.frame("s0", 1L)
    // Remind about looping once 1→2→3 has gone round three full times (trail reaches 9); throughout the cyclic loop there is no same_state (the cycle channel speaks on its own)
    val seq = listOf(2L, 3L, 1L, 2L, 3L, 1L, 2L, 3L)
    val verdicts = seq.mapIndexed { i, h -> g.noteAction(); g.frame("s${i + 1}", h) }
    assertTrue(verdicts.dropLast(1).flatten().none { it.code == "state_cycle" || it.code == "same_state" })
    assertEquals(listOf("state_cycle"), verdicts.last().map { it.code })
    assertEquals(Severity.Warn, verdicts.last().single().severity)
}

@Test fun cycleStopFollowsTheStepBudget() {
    val g = OperationGuards(stepBudget = 30)
    g.frame("s0", 1L)
    // budget 30 → ladder [3, 4, max(6, 30/5)=6]: remind at frame 5 (rounds 3) and frame 7 (rounds 4), stop at frame 11 (rounds 6)
    var stopAt = 0
    val warnAt = mutableListOf<Int>()
    for (i in 1..11) {
        g.noteAction()
        val v = g.frame("s$i", if (i % 2 == 1) 2L else 1L)
        if (v.any { it.code == "state_cycle" && it.severity == Severity.Warn }) warnAt += i
        if (g.stop != null) { stopAt = i; break }
    }
    assertEquals(listOf(5, 7), warnAt)
    assertEquals(11, stopAt)
    assertEquals("state_cycle", g.stop?.code)
}
```

And keep `backAndForthBetweenTwoStatesDoesNotStopProgress` as is (after the first level goes up to 3, 3 frames with rounds=2 do not fire, so asserting empty matches its name).

- [ ] **Step 2: Run the tests to confirm they fail**

Run: `./gradlew :core:test --tests '*OperationGuardsTest*' --console=plain -q`
Expected: FAIL: `returningToTheSameScreen…` gets no same_state (dead code), `threeStateLoopIsCaught` gets no state_cycle, and stopAt of `cycleStop…` is 0.

- [ ] **Step 3: Wire arrived()/cycle() into frame(), change the ladder**

Change the `if (!same)` block of `OperationGuards.frame()` to (the order is the semantics: update trail first, then arrived, then cycle):

```kotlin
if (!same) {
    pageChanged()
    if (trail.lastOrNull() != hash) {
        trail.addLast(hash)
        while (trail.size > TRAIL_KEEP) trail.removeFirst()
    }
    if (seenStates.add(hash)) progress() else out += arrived(hash)
    out += cycle()
}
```

The body of `arrived()` **is not touched** (the cycle gate stays: "while looping, cycle speaks; don't repeat it here").

Change `GuardRules.cycleLadder` to `listOf(3, 4, lateStop(budget, 5, 6))`; in the class comment table, change the reminder column of the row "looping between two or three states (full rounds) | 2, 4 |…" to "3, 4"; change the row "the Nth return to the same state without having reached a new state" to "returning to the same state (not repeated while looping; the looping row speaks)".

- [ ] **Step 4: grep to confirm nothing else depends on the old first level 2**

Run: `grep -rn "cycleLadder" core/src --include="*.kt"`
Expected: only two places, `GuardRules.kt` (definition) and `OperationGuards.kt` (call); no other threshold assumptions.

- [ ] **Step 5: Run the tests to confirm they pass**

Run: `./gradlew :core:test --tests '*OperationGuardsTest*' --console=plain -q`
Expected: PASS (including all existing tests such as the kept `backAndForth…` and `manyActionsWithoutANewScreen…`).

- [ ] **Step 6: Commit**

```bash
git add core/src/main/kotlin/com/wangzan101/mika/core/safety/guard/OperationGuards.kt core/src/main/kotlin/com/wangzan101/mika/core/safety/guard/GuardRules.kt core/src/test/kotlin/com/wangzan101/mika/core/safety/guard/OperationGuardsTest.kt
git commit -m "fix(guard): 接回 same_state/state_cycle 判定,兜圈提醒首级 2→3"
```

---

### Task 2: EachLoopDetector pure state machine

**Files:**
- Create: `core/src/main/kotlin/com/wangzan101/mika/core/agent/EachLoopDetector.kt`
- Test: `core/src/test/kotlin/com/wangzan101/mika/core/agent/EachLoopDetectorTest.kt`

**Interfaces:**
- Produces:
  - `internal class EachLoopDetector`, `fun feed(verb: Verb?, ok: Boolean): Boolean` (returns true when it should remind, at most once per task), `fun reset()`
  - Constants `EachLoopDetector.REPEATS = 3`, `MAX_MOTIF = 5`, `WINDOW = REPEATS * MAX_MOTIF`
- Consumes: `com.wangzan101.mika.core.tool.Verb`.

- [ ] **Step 1: Write the failing tests**

```kotlin
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.tool.Verb
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EachLoopDetectorTest {
    private fun EachLoopDetector.feedAll(varbs: List<Verb>, ok: Boolean = true): List<Boolean> =
        varbs.map { feed(it, ok) }

    @Test fun openActBackThreeTimesFiresOnceAtTheNinth() {
        val d = EachLoopDetector()
        val rounds = List(4) { listOf(Verb.Observe, Verb.Tap, Verb.Back) }.flatten()
        val fired = d.feedAll(rounds)
        assertEquals(fired.indices.filter { fired[it] }, listOf(8))
    }

    @Test fun tapBackPairFiresAtTheSixth() {
        val d = EachLoopDetector()
        val fired = d.feedAll(List(4) { listOf(Verb.Tap, Verb.Back) }.flatten())
        assertEquals(listOf(5), fired.indices.filter { fired[it] })
    }

    @Test fun feedScrollingNeverFires() {
        val d = EachLoopDetector()
        assertFalse(d.feedAll(List(6) { listOf(Verb.Observe, Verb.Scroll) }.flatten()).any { it })
    }

    @Test fun twoScreenCompareNeverFires() {
        val d = EachLoopDetector()
        // The motif must contain exactly one Back and at least one Tap: [Observe, Back] has no Tap, so it does not fire
        assertFalse(d.feedAll(List(4) { listOf(Verb.Observe, Verb.Back) }.flatten()).any { it })
    }

    @Test fun failureBreaksTheStreak() {
        val d = EachLoopDetector()
        assertFalse(d.feedAll(List(2) { listOf(Verb.Tap, Verb.Back) }.flatten()).any { it })
        assertFalse(d.feed(Verb.Tap, false))
        // After a failure it only fires once 3 full repeats build up again (proving the half before the failure was not counted)
        val fired = d.feedAll(List(3) { listOf(Verb.Tap, Verb.Back) }.flatten())
        assertEquals(listOf(5), fired.indices.filter { fired[it] })
    }

    @Test fun usedDoEachDisarms() {
        val d = EachLoopDetector()
        d.feed(Verb.DoEach, true)
        assertFalse(d.feedAll(List(3) { listOf(Verb.Tap, Verb.Back) }.flatten()).any { it })
    }

    @Test fun nonScreenVerbBreaksTheStreak() {
        val d = EachLoopDetector()
        d.feedAll(List(2) { listOf(Verb.Tap, Verb.Back) }.flatten())
        d.feed(Verb.WebSearch, true)
        val fired = d.feedAll(List(3) { listOf(Verb.Tap, Verb.Back) }.flatten())
        assertEquals(listOf(5), fired.indices.filter { fired[it] })
    }

    @Test fun resetClearsHalfFormedStreak() {
        val d = EachLoopDetector()
        d.feedAll(List(2) { listOf(Verb.Tap, Verb.Back) }.flatten())
        d.reset()
        val fired = d.feedAll(List(3) { listOf(Verb.Tap, Verb.Back) }.flatten())
        assertEquals(listOf(5), fired.indices.filter { fired[it] })
    }
}
```

(`assertEquals` needs the `org.junit.Assert.assertEquals` import.)

- [ ] **Step 2: Run to confirm it fails**

Run: `./gradlew :core:test --tests '*EachLoopDetectorTest*' --console=plain -q`
Expected: FAIL: `EachLoopDetector` does not exist (compilation error).

- [ ] **Step 3: Implement `EachLoopDetector`**

Semantics (the only reasonable implementation):

```kotlin
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.tool.Verb

/**
 * Recognizes working through items one at a time: reminds once about do_each when the "open details → act → go back" motif in the recent verb sequence repeats in full [REPEATS] times.
 * Looks only at shape, not content; failures and non-screen verbs both break the streak; if the model uses do_each itself, it disarms. A pure state machine, one instance per task.
 */
internal class EachLoopDetector {
    private val seq = ArrayDeque<Verb>()
    private var fired = false
    private var disarmed = false

    fun reset() = seq.clear()

    /** Feeds one turn's verb ([ok] means this turn succeeded); returns true when it should remind (at most once per task). */
    fun feed(verb: Verb?, ok: Boolean): Boolean {
        if (verb == Verb.DoEach) disarmed = true
        if (verb == null || !ok || verb !in COUNTED) { reset(); return false }
        seq.addLast(verb)
        while (seq.size > WINDOW) seq.removeFirst()
        if (fired || disarmed) return false
        if (!repeating()) return false
        fired = true
        return true
    }

    /** The last [REPEATS]×l verbs have period l, and the motif contains exactly one Back and at least one Tap (the signature of open details → act → go back). */
    private fun repeating(): Boolean {
        for (l in 2..MAX_MOTIF) {
            if (seq.size < REPEATS * l) continue
            val window = seq.toList().takeLast(REPEATS * l)
            val motif = window.take(l)
            if (window.chunked(l).any { it != motif }) continue
            if (motif.count { it == Verb.Back } == 1 && Verb.Tap in motif) return true
        }
        return false
    }

    companion object {
        const val REPEATS = 3
        const val MAX_MOTIF = 5
        const val WINDOW = REPEATS * MAX_MOTIF
        private val COUNTED = setOf(
            Verb.Observe, Verb.ListElements, Verb.Tap, Verb.TypeText, Verb.ClearText,
            Verb.Scroll, Verb.Swipe, Verb.Back, Verb.PressKey,
        )
    }
}
```

- [ ] **Step 4: Run to confirm it passes**

Run: `./gradlew :core:test --tests '*EachLoopDetectorTest*' --console=plain -q`
Expected: PASS (8 test cases).

- [ ] **Step 5: Commit**

```bash
git add core/src/main/kotlin/com/wangzan101/mika/core/agent/EachLoopDetector.kt core/src/test/kotlin/com/wangzan101/mika/core/agent/EachLoopDetectorTest.kt
git commit -m "feat(agent): EachLoopDetector 识别逐条干活的动词形状"
```

---

### Task 3: AgentLoop wiring + loop.repeating_items text

**Files:**
- Modify: `core/src/main/kotlin/com/wangzan101/mika/core/agent/AgentLoop.kt` (near `val track = StepTrack()` at ~line 515, the single-step path `track.after(...)` at ~line 779, the start of `batch()` at ~line 955)
- Modify: `core/src/main/resources/prompts/feedback/loop.md` (append the new key at the end)
- Modify (regenerate): `core/src/test/resources/prompt-surface/feedback-loop.txt`

**Interfaces:**
- Consumes: Task 2's `EachLoopDetector.feed/reset` and `EachLoopDetector.REPEATS`; `ctx.notice(source: String, text: String): Message` (ContextBuilder.kt:160); `Feedback.format(key, vararg vars)`; `track.markRecovery()` (StepTrack).
- Produces: the feedback key `loop.repeating_items`, with the placeholder `{{count}}`.

- [ ] **Step 1: Add the feedback text**

Append at the end of `prompts/feedback/loop.md` (self-contained, no leading or trailing whitespace, in English):

```
## loop.repeating_items
Your last steps repeat the same cycle — open an item, act on it, go back — {{count}} times in a row. If items remain, finish them in one do_each call instead of one item per turn: item says how to recognize one entry (role/text/resourceId), body is the steps for ONE item with "@item" as targetText, ending with back.
```

- [ ] **Step 2: Wiring (three small changes)**

a) After `val track = StepTrack()` add: `val eachLoop = EachLoopDetector()`
b) After the single-step path's `track.after(tools.verb(first.name), !isError, ran.verdicts.isNotEmpty() || advice != null, exec.changed, false, exec.place?.name)` (~line 779) add:

```kotlin
if (eachLoop.feed(verb, !isError)) {
    history += ctx.notice(EACH_LOOP_SOURCE, Feedback.format("loop.repeating_items", "count" to EachLoopDetector.REPEATS))
    track.markRecovery()
}
```

c) At the start of the `batch()` function (before `val (parsed, problem) = BatchRunner.parse(...)`) add: `eachLoop.reset()` (Review Focus #5).

In the companion object add: `private const val EACH_LOOP_SOURCE = "each loop"`. The file already imports `Feedback` (StuckAdvice uses it), and `EachLoopDetector` is in the same package, so no import is needed.

- [ ] **Step 3: Run PromptLayoutTest to confirm the key is referenced and there are no orphans**

Run: `./gradlew :core:test --tests '*PromptLayoutTest*' --console=plain -q`
Expected: PASS (`noOrphanFeedbackKeys` finds `"loop.repeating_items"` in the code).

- [ ] **Step 4: Regenerate the prompt golden files and run all prompt tests**

Run: `./gradlew :core:test --tests '*PromptSurface*' -PupdateSnapshots --console=plain -q && ./gradlew :core:test --tests '*PromptSurface*' --tests '*PromptLayoutTest*' --console=plain -q`
Expected: the first command regenerates `feedback-loop.txt`; the second PASSes.
Then run `git diff --stat core/src/test/resources/prompt-surface/` to confirm only `feedback-loop.txt` changed (if other files also changed, stop and check why).

- [ ] **Step 5: Run the AgentLoop-related tests**

Run: `./gradlew :core:test --tests '*AgentLoop*' --tests '*StuckAdvice*' --console=plain -q`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add core/src/main/kotlin/com/wangzan101/mika/core/agent/AgentLoop.kt core/src/main/resources/prompts/feedback/loop.md core/src/test/resources/prompt-surface/feedback-loop.txt
git commit -m "feat(agent): 逐条干活重复 3 次时提醒改用 do_each,提醒后回主模型"
```

---

### Task 4: do_each.md few-shot

**Files:**
- Modify: `core/src/main/resources/prompts/tools/do_each.md` (the example sentence at the end)
- Modify (regenerate): `core/src/test/resources/prompt-surface/tools.txt` (and any golden file that renders the do_each description)

**Interfaces:**
- Consumes: none (text only); the op set of the do_each body follows the enum at `DoEach.kt:50` (tap/type/clear/scroll/swipe/key/back/wait/assert/observe; the parameters of `wait` are `whenText`/`timeoutMs`).
- Produces: no interface.

- [ ] **Step 1: Replace the example**

The existing example sentence in `do_each.md`:

`Example — open each item, read its page, go back: do_each(item={"role":"Button"}, body=[{"op":"tap","targetText":"@item"},{"op":"observe"},{"op":"back"}], reveal="scroll").`

is replaced with (a realistic 4-step body, including a wait):

`Example — open each entry, tap Like on its page, go back: do_each(item={"role":"Button"}, body=[{"op":"tap","targetText":"@item"},{"op":"wait","whenText":"Like","timeoutMs":3000},{"op":"tap","targetText":"Like"},{"op":"back"}]).`

The rest of the text is not touched; the increment for the whole section is <200 tokens.

- [ ] **Step 2: Regenerate the golden files and run the prompt tests**

Run: `./gradlew :core:test --tests '*PromptSurface*' --tests '*PromptLayoutTest*' -PupdateSnapshots --console=plain -q && ./gradlew :core:test --tests '*PromptSurface*' --console=plain -q`
Note: the `sizes.txt` golden file belongs to `PromptLayoutTest.layerSizesRendered`, so regenerating must include `--tests '*PromptLayoutTest*'`; running only `*PromptSurface*` does not update it.
Expected: PASS; `git diff --stat core/src/test/resources/prompt-surface/` only touches files containing the do_each description (tools.txt; layer golden files may also change if they contain the full tool text; check each diff one by one to make sure it really is only this example sentence).

- [ ] **Step 3: Commit**

```bash
git add core/src/main/resources/prompts/tools/do_each.md core/src/test/resources/prompt-surface/
git commit -m "docs(tools): do_each 示例换成含等待的 4 步真实 body"
```

---

### Task 5: Full regression

**Files:** none (a verification task).

- [ ] **Step 1: Full core run**

Run: `./gradlew :core:test --console=plain -q`
Expected: PASS.

- [ ] **Step 2: Full app run (note: not bare :app:test)**

Run: `./gradlew :app:testDebugUnitTest --console=plain -q`
Expected: PASS.

- [ ] **Step 3: Commit (if there were fixes) and report**

If nothing needs committing, report directly: both test tasks green, and the commit list of branch `worktree-do-each-adoption` (`git log --oneline main..HEAD`). A real-device LiveRun retest (adoption rate ≥1/3) is not part of this plan and needs the user present, done separately.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
