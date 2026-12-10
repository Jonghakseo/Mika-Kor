# Tasks: screen map

> **Basis for implementation**: `openspec/changes/feat-screen-map/design.md` (D1–D10); this plan maps to it item by item.
> **Branch**: `worktree-screen-map` (a separate worktree, main is not touched). Done in one go, not in phases.
> Tasks are listed in dependency order; each task can be tested and committed on its own; use TDD (write the failing test first, then implement).

## Global conventions

- New module: on the core side `com.wangzan101.mika.core.screen.map`; on the app side, persistence to disk in `app/src/main/java/com/wangzan101/mika/knowledge/`.
- Screen recognition reuses the criteria of `RouteAnchors.texts(snapshot)` (fixed skeleton: drop digits, drop list/scrollable content, drop input fields, drop text the user typed, keep only title bars/tabs/buttons).
- Deterministic screen identity: screen id = `sha256(app + "\u0000" + 首次骨架锚点签名)` truncated to the first 16 hex characters (the placeholder in the formula is the signature of the first-seen skeleton anchors); rebuilding twice from the same batch of run records → byte-for-byte identical (can be `rebuild`-ed as a whole).
- Serialization uses kotlinx.serialization (precedent: `RouteCodec` in `core/learn/replay/Route.kt`).
- Test commands: core unit tests `./gradlew :core:test`; app unit tests `./gradlew :app:testDebugUnitTest`.
- Commit messages in Chinese, one commit per task.

## Review Focus (inputs the spec doesn't cover but that are most likely to bite; each is pinned by a test in the task that owns it)

1. **Misrecognized screens**: when two screens share generic text such as "确定"/"返回"/"设置" (OK/Back/Settings), that text must never be what makes the two screens count as the same screen; rarity must down-weight it (task 2 test).
2. **Don't guess below the threshold**: when a screen has only vague anchors, or the screen is not in the map, `identify` must return None instead of force-matching the nearest screen (task 2 test).
3. **One page, two structures**: the skeleton still matches when a banner/empty state is missing (coverage threshold < 1.0); when the skeletons are truly disjoint, split into two screens and don't merge them wrongly (task 2 and 3 tests).
4. **Old routes after a page update**: replay lands on the wrong screen, retries once and it is still wrong → Diverged, never keep tapping (task 7 test).
5. **A read/write failure equals having no map**: when the map file is corrupt/conflicting, screen recognition and injection idle as usual and the task is not affected (task 6 test).

---

### Task 1: screen entity + deterministic screen id (core)

**Files:**
- Create: `core/src/main/kotlin/com/wangzan101/mika/core/screen/map/ScreenNode.kt`
- Test: `core/src/test/kotlin/com/wangzan101/mika/core/screen/map/ScreenNodeTest.kt`

**Interfaces:**
- Produces (used by all later tasks):
  - `enum class TransitionEffect { NAVIGATED, STATE_CHANGED, NONE, LEFT_APP, UNKNOWN }`
  - `data class Transition(val action: String, val target: String?, val effect: TransitionEffect, val to: String?, val count: Int = 0, val offTrack: Int = 0)`, `key()` = `(action, target, effect, to)`
  - `data class ScreenNode(val id: String, val app: String, val name: String = "", val anchors: Map<String, Int> = emptyMap(), val levels: Map<String, Int> = emptyMap(), val transitions: Map<String, Transition> = emptyMap(), val visits: Int = 0, val status: String = "provisional")`
  - `object ScreenId { fun of(app: String, signature: String): String }`: sha256 truncated to the first 16 hex characters
  - `object ScreenNodeCodec { fun encode(n: ScreenNode): String; fun decode(s: String): ScreenNode }`

- [ ] **1.1 Write the failing test**: `ScreenNodeTest`: `ScreenId.of` gives the same result twice for the same input, differs for a different app/signature, and is stable (doesn't change over time); `ScreenNodeCodec` round-trip (encode→decode equals the original object); `Transition.key()` five-tuple is consistent.
- [ ] **1.2 Run the test and confirm it fails** (class doesn't exist). Run: `./gradlew :core:test --tests "*ScreenNodeTest"`, expect FAIL.
- [ ] **1.3 Implement `ScreenNode.kt`**: the types in the table above + `@Serializable` annotations; `ScreenId.of` uses `sha256(app + "\u0000" + signature)` truncated to the first 16 hex characters; `key()` is computed inside `Transition`.
- [ ] **1.4 Run the test and confirm it passes**.
- [ ] **1.5 Commit**: `feat(screenmap): 屏实体与确定性屏 id`

---

### Task 2: screen recognition `ScreenRecognizer` (core, pure function, zero model calls)

**Files:**
- Create: `core/src/main/kotlin/com/wangzan101/mika/core/screen/map/ScreenRecognizer.kt`
- Test: `core/src/test/kotlin/com/wangzan101/mika/core/screen/map/ScreenRecognizerTest.kt`

**Interfaces:**
- Consumes: `ScreenNode`, `RouteAnchors.texts` (`core/learn/replay/Route.kt`, signature `fun texts(s: ScreenSnapshot): List<String>`)
- Produces:
  - `data class Recognition(val id: String, val confidence: Double, val matched: Set<String>)`
  - `fun identify(texts: Set<String>, nodes: List<ScreenNode>, confidenceMin: Double = 0.5): Recognition?`: sorts by `(重合数, 覆盖率, 稀有度)` (overlap count, coverage, rarity) and takes the closest match; returns null when the confidence is below the threshold; see design D2.

**Rarity**: `rarity(text) = 1.0 / max(1, 该 text 在多少个节点的 anchors 里出现)` (the number of nodes whose anchors contain this text); `confidence` = a score weighting coverage (|S∩anchors| / |anchors|) and rarity; the initial weights are `0.5*覆盖率 + 0.5*稀有度归一` (0.5 × coverage + 0.5 × normalized rarity), to be tuned on a real device (design D10).

- [ ] **2.1 Write the failing test**: `ScreenRecognizerTest` covers:
  - several anchors of the same screen hit → recognized correctly; one anchor missing (coverage still meets the bar) → still recognized correctly (the "missing banner" case of one page with two structures);
  - generic text ("确定" (OK), "返回" (Back)) appears on several screens → down-weighted by rarity, and does not make two screens count as the same screen (Review Focus #1);
  - only vague anchors / the screen is not in the map → returns null (Review Focus #2).
- [ ] **2.2 Run the test and confirm it fails**.
- [ ] **2.3 Implement `identify`**: first filter the set of skeleton texts using the criteria of `RouteAnchors.texts`, then compute overlap/coverage/rarity and sort; below `confidenceMin` return null.
- [ ] **2.4 Run the test and confirm it passes**.
- [ ] **2.5 Commit**: `feat(screenmap): 认屏（骨架锚点+覆盖+稀有度+置信度）`

---

### Task 3: map building `ScreenMapBuilder` (deterministic rebuild from run records)

**Files:**
- Create: `core/src/main/kotlin/com/wangzan101/mika/core/screen/map/ScreenMapBuilder.kt`
- Test: `core/src/test/kotlin/com/wangzan101/mika/core/screen/map/ScreenMapBuilderTest.kt`

**Interfaces:**
- Consumes: `ScreenNode`, `Transition`, `RunEvent.ActionTarget` (`core/run/record/RunEvent.kt`, contains `before/after: Anchors`, `tool`, `target`), `RouteAnchors`
- Produces:
  - `class ScreenGraph(val app: String, val nodes: Map<String, ScreenNode>)`, `fun nodes(): List<ScreenNode>`
  - `class ScreenMapBuilder { fun apply(runId: String, events: List<RunEvent>): Map<String, ScreenGraph> }`: returns "app slug → map"; visits/creates screens and adds transition edges (effect classification in design D1).

**Effect classification** (the two adjacent anchors of `RunEvent.ActionTarget`): before package name ≠ after package name → LEFT_APP; after screen id ≠ before screen id → NAVIGATED; effective and same screen → STATE_CHANGED; otherwise NONE.

- [ ] **3.1 Write the failing test**: given a synthetic `RunEvent.ActionTarget` sequence (two screens, one tap that changes screen), assert on the resulting map: screen ids are deterministic, transition edge action/target/effect/to are correct, visits counts are correct; **running the same batch of events twice → the two `Map`s are byte-for-byte identical once serialized** (determinism, design D4).
- [ ] **3.2 Run the test and confirm it fails**.
- [ ] **3.3 Implement `apply`**: visit before/after in event order (create screens with `ScreenId.of(app, 首次骨架锚点签名)`, i.e. the signature of the first-seen skeleton anchors, where signature = the stable skeleton texts sorted and concatenated); when matched, status goes provisional→confirmed, anchor counts +1, levels are tallied; transition edges are deduplicated by key and counted.
- [ ] **3.4 Run the test and confirm it passes**.
- [ ] **3.5 Commit**: `feat(screenmap): 从运行记录确定性重建屏图`

---

### Task 4: relative navigation `ScreenGraph.path`

**Files:**
- Modify: `core/src/main/kotlin/com/wangzan101/mika/core/screen/map/ScreenMapBuilder.kt` (or split out `ScreenGraph.kt`)
- Test: `core/src/test/kotlin/com/wangzan101/mika/core/screen/map/ScreenGraphTest.kt`

**Interfaces:**
- Consumes: `ScreenGraph` (task 3)
- Produces:
  - `fun ScreenGraph.path(from: String, to: String): List<Transition>?`: BFS shortest path; returns null when unreachable
  - `fun commonPrefix(a: List<Transition>, b: List<Transition>): Int`: length of the common prefix (so that replay on the map can trim the common part, design D6)

- [ ] **4.1 Write the failing test**: when a path exists, the correct transition sequence is returned; unreachable returns null; when two paths share a common prefix, `commonPrefix` gives the correct length.
- [ ] **4.2 Run the test and confirm it fails**.
- [ ] **4.3 Implement**.
- [ ] **4.4 Run the test and confirm it passes**.
- [ ] **4.5 Commit**: `feat(screenmap): 图上相对导航与公共前缀`

---

### Task 5: map rendering `ScreenMapRender` (compact map text for the model)

**Files:**
- Create: `core/src/main/kotlin/com/wangzan101/mika/core/screen/map/ScreenMapRender.kt`
- Test: `core/src/test/kotlin/com/wangzan101/mika/core/screen/map/ScreenMapRenderTest.kt`

**Interfaces:**
- Consumes: `ScreenGraph`, `ScreenNode`
- Produces:
  - `fun renderPosition(graph: ScreenGraph, currentId: String?): String`: "you are now on screen X" (or empty when the screen can't be recognized)
  - `fun renderMap(graph: ScreenGraph, currentId: String?, maxScreens: Int = 12, maxChars: Int = 1200): String`: list of screens + the transition edges from the current screen ("tap X → arrive at Y"); truncated when over the limit (it must not crowd out the element list, design D8)

- [ ] **5.1 Write the failing test**: renders "screen name + edges from the current screen"; truncated beyond `maxScreens`/`maxChars`; returns an empty string or a "no map" placeholder when the map is empty / the screen can't be recognized.
- [ ] **5.2 Run the test and confirm it fails**.
- [ ] **5.3 Implement**.
- [ ] **5.4 Run the test and confirm it passes**.
- [ ] **5.5 Commit**: `feat(screenmap): 屏图渲染成给模型的紧凑地图`

---

### Task 6: storage `ScreenMapStore` / `FileScreenMapStore` (core interface + app persistence)

**Files:**
- Create: `core/src/main/kotlin/com/wangzan101/mika/core/screen/map/ScreenMapStore.kt` (interface)
- Create: `app/src/main/java/com/wangzan101/mika/knowledge/FileScreenMapStore.kt`
- Test: `app/src/test/java/com/wangzan101/mika/knowledge/FileScreenMapStoreTest.kt`

**Interfaces:**
- Consumes: `ScreenGraph`, `ScreenNodeCodec`
- Produces:
  - `interface ScreenMapStore { fun load(app: String): ScreenGraph?; fun save(app: String, graph: ScreenGraph); fun apps(): List<String> }`
  - `FileScreenMapStore(dir: File)`: persists to `files/knowledge/apps/<app-slug>/screens.json`, atomic write + revision check (precedent `AppKnowledgeFiles`); read failure/corruption → `load` returns null

- [ ] **6.1 Write the failing test**: save→load round-trip; atomic write (a half-finished write doesn't break the old file); a revision conflict doesn't overwrite; corrupt file → load returns null and does not throw (Review Focus #5).
- [ ] **6.2 Run the test and confirm it fails**.
- [ ] **6.3 Implement the interface and persistence**.
- [ ] **6.4 Run the test and confirm it passes**.
- [ ] **6.5 Commit**: `feat(screenmap): 屏图落盘（原子写+revision）`

---

### Task 7: replay on the map (`Replayer` screen recognition + retry on wrong screen + hand-back text)

**Files:**
- Modify: `core/src/main/kotlin/com/wangzan101/mika/core/learn/replay/Replayer.kt`
- Modify: `core/src/main/kotlin/com/wangzan101/mika/core/agent/RouteReplay.kt`
- Test: `core/src/test/kotlin/com/wangzan101/mika/core/learn/replay/ReplayerScreenMapTest.kt`

**Interfaces:**
- Consumes: `ScreenRecognizer.identify` (task 2), `ScreenGraph`/`ScreenMapStore` (tasks 3/6), the existing `Replayer` (`core/learn/replay/Replayer.kt`)
- Produces: at each step `Replayer` uses `identify` instead to check the before screen (the recognized screen == the expected one, or the anchors still hit); after the action, `identify` recognizes the landing screen, and an unexpected landing screen is retried once (still wrong → Diverged); the hand-back text of `RouteReplay` changes from "step N failed" to "landed on screen X + the paths from this screen" (`ScreenMapRender.renderMap`).

- [ ] **7.1 Write the failing test**: lands on the wrong screen → retries once → still wrong, then Diverged with correct `executed` semantics (Review Focus #4); matches → Completed; the hand-back text contains "landed on screen X / you can go from here".
- [ ] **7.2 Run the test and confirm it fails**.
- [ ] **7.3 Implement**: hook `identify` into the before/after checks of each step in `Replayer.run`; add one retry on landing on the wrong screen; the Diverged branch of `RouteReplay.run` appends `renderMap`.
- [ ] **7.4 Run the test and confirm it passes** (and run the full `:core:test` to confirm the existing replay tests aren't broken).
- [ ] **7.5 Commit**: `feat(screenmap): 回放接图（认屏+落错重试+交还地图）`

---

### Task 8: knowledge injection (give the screen map along with APP.md)

**Files:**
- Modify: `core/src/main/kotlin/com/wangzan101/mika/core/agent/AgentLoop.kt` (around `injectKnowledge` and `appendRuntimeState`)
- Modify: `core/src/main/kotlin/com/wangzan101/mika/core/agent/ContextBuilder.kt` (if injection happens here)
- Test: `core/src/test/kotlin/com/wangzan101/mika/core/agent/AgentLoopScreenMapTest.kt`

**Interfaces:**
- Consumes: `ScreenMapStore.load`, `ScreenRecognizer.identify`, `ScreenMapRender.renderPosition/renderMap`
- Produces: when entering an app (that already has a map), a screen map section (page structure) is appended after `APP.md`; when the current screen can be recognized, first give "where you are", then "list of screens + how to go from here".

- [ ] **8.1 Write the failing test**: given an app that already has a map and a snapshot frame that can be recognized, assert that the injected context contains the APP.md text + the screen map text; when the map is empty / reading fails, nothing is injected and the task runs as usual.
- [ ] **8.2 Run the test and confirm it fails**.
- [ ] **8.3 Implement**: in the existing `injectKnowledge` path (the `APP.md` injection point), append `renderMap` afterwards; `runtimeState` carries `renderPosition`.
- [ ] **8.4 Run the test and confirm it passes**.
- [ ] **8.5 Commit**: `feat(screenmap): 进入 App 时随 APP.md 注入页面结构`

---

### Task 9: grow the map at wrap-up (`RunLearning` replays the run record to update the map)

**Files:**
- Modify: `core/src/main/kotlin/com/wangzan101/mika/core/agent/RunLearning` (or the corresponding wiring in `app/.../task/RunLearning.kt`)
- Modify: `app/src/main/java/com/wangzan101/mika/task/TaskRun.kt` (where `RunAftermath` is handed out; pass `events` to map growing)
- Test: `core/src/test/kotlin/com/wangzan101/mika/core/agent/RunLearningScreenMapTest.kt`

**Interfaces:**
- Consumes: `ScreenMapBuilder.apply` (task 3), `ScreenMapStore.save` (task 6), `RunAftermath.events`
- Produces: in the background wrap-up phase of a task, replay this run's `events` to get **the fragment of screens/edges seen in this run**, **merge it by screen id** with the stored map (same id → anchors/visits/transitions counts are added up, status provisional→confirmed; new id → appended) → persist to disk; a failure is only counted and does not affect the task (design D4).

- [ ] **9.1 Write the failing test**: given the `events` of a successful run, assert that after wrap-up the app's map has gained the corresponding screens/transition edges; empty `events` or a failed map write doesn't throw and doesn't affect the task's outcome.
- [ ] **9.2 Run the test and confirm it fails**.
- [ ] **9.3 Implement**: in `RunLearning.learn` (or the background wrap-up coroutine) call `ScreenMapBuilder.apply` + `ScreenMapStore.save`, wrapped in `guarded`.
- [ ] **9.4 Run the test and confirm it passes**.
- [ ] **9.5 Commit**: `feat(screenmap): 任务收尾重放运行记录长图`

---

### Task 10: merge gate self-check (wrong-merge / wrong-owner down to zero)

**Files:**
- Create: `core/src/main/kotlin/com/wangzan101/mika/core/screen/map/ScreenMapMergeGate.kt`
- Test: `core/src/test/kotlin/com/wangzan101/mika/core/screen/map/ScreenMapMergeGateTest.kt`

**Interfaces:**
- Consumes: `ScreenNode`, `ScreenRecognizer` (task 2)
- Produces:
  - `fun wrongMerge(nodes: List<ScreenNode>, labeled: Map<String, String>): List<Pair<String, String>>`: returns the pairs "recognized as the same screen but labeled with different names" (should be empty)
  - `fun wrongOwner(events: List<RunEvent>, graphs: Map<String, ScreenGraph>): List<String>`: returns the entries "events attributed to the wrong app" (should be empty)

- [ ] **10.1 Write the failing test**: build two nodes labeled with different names but whose anchors overlap so much that `identify` would recognize them as the same screen → `wrongMerge` is non-empty (the gate blocks it); events attributed to the wrong app → `wrongOwner` is non-empty; normal data → both are empty.
- [ ] **10.2 Run the test and confirm it fails**.
- [ ] **10.3 Implement**.
- [ ] **10.4 Run the test and confirm it passes**.
- [ ] **10.5 Commit**: `feat(screenmap): merge gate 自检`

---

## Wrap-up

- [ ] Full regression: `./gradlew :core:test :app:testDebugUnitTest` (and `:core:cliTest` when needed) green.
- [ ] Real-device smoke test (before release): install a task that has a map and run it once, then look back to confirm that all three places take effect: "screen map injected on entering the app / replay walks the map / map grows at wrap-up"; put the evidence in `evidence/`.
- [ ] The Chinese commit history is split by task; the three documents proposal/design/tasks are all present under `openspec/changes/feat-screen-map/`.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
