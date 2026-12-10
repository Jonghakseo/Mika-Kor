# Design: screen map: one clickable page structure map per app, given to the model along with APP.md

## Context

The current pipeline (explore findings):

```
Task start → RouteMatcher finds a route (literal template similarity + one model/decision call to choose + slot extraction)
  └─ Replayer replays step by step without calling the model: each step reads the screen → compares "package name + before-screen anchors (at most 3 stable text segments) + unique hit of the element selector"
       → ActionExecutor executes → compares "change after the action / after-screen anchors"; on a mismatch, Diverged(i) hands back to the model
Task wrap-up → RunLearning: draft skills / extract memories / draft app knowledge (trial/move to regular use/archive)
Run record → RunEvent.ActionTarget{step, tool, argsJson, target(Selector), before/after(Anchors), effective, ...}
Anchors → RouteAnchors.texts(snapshot): package name + stable text (drop digits, drop list content, drop input fields, drop text the user typed, take the first 3)
Knowledge → knowledge/apps/<x>/APP.md (text explanation) + L2 injection (given to the model on entering the app)
```

Half of it already exists (replay + anchors + self-learning + screen element model + knowledge injection). What is missing is **one clickable screen map per app**: screen entities, surviving across tasks, relative navigation, identity confidence, and **giving it to the model as the "page structure" together with APP.md**.

## Core insights (these decide the identity criterion and the storage)

1. **The page structure is fixed; what changes is the content text**: a screen's identity = its fixed skeleton (title bar, tabs, buttons, navigation), not its content (list items, input, text the user typed). Each screen on the map is a **structural page**, and it is unaffected when the content changes.
2. **The map is for the model to read**: the screen map is the app's "page structure", injected together with `APP.md`; `APP.md` is the text explanation (what this app is, pitfalls, tips), and the screen map is the page structure (which pages there are, what to tap to get where). The two complement each other.
3. **One independent map per app**, grown through self-learning, becoming more complete the more it is used.

## Goals / Non-Goals

**Goals:**

- One clickable screen map per app: node = structural page (name + anchors + level + transition edges), edge = tap navigation (tapping X on screen A → arrives at screen B, recording "which element was tapped + which screen it led to + how many times this succeeded").
- The map is rebuilt deterministically from run records; screen recognition uses zero model calls; names/levels are labeled once by the model and cached; levels are decided by votes.
- The map is injected into the model with APP.md: after recognizing which screen it is on now, give "where you are + the paths from this screen + this app's list of screens and how to get there".
- Replay is wired to the map: a known complete path uses zero model calls; each step recognizes the screen, and landing on the wrong screen is retried once; on a mismatch, hand back "landed on screen X + where you can go from here".
- Relative navigation: find the path from the current screen → the target screen in the map, trimming the common prefix, so that even targets never walked completely can be assembled from segments.
- Misrecognition (wrong merge / wrong owner) must be 0.

**Non-Goals:**

- No offline crawler that pre-crawls apps (apps are not tapped through in advance; the map grows with use).
- No device-level / home screen map (Android launches straight in by package name, so it is not needed).
- Does not replace the existing curated knowledge (APP.md) or the route system: the screen map is the "page structure" layer, complementary to APP.md (explanation), and routes keep working.

**Anti-goals (doing these counts as failure):**

- Misrecognizing a screen / attributing it to the wrong app: recognizing wrongly is worse than not recognizing; a wrong recognition points the model to the wrong place, while no recognition just fails to help.
- Identity judgment relying on the model labeling screen by screen, so cost gets out of control: screen recognition uses zero model calls; names/levels are labeled once and cached, not per screen.
- The screen map storing text the user typed / storing content / storing coordinates as identity: store only the fixed skeleton + semantic targets.

## Decisions

### D1: Screen entities and the map

Screen node (per app, one structural page):

```
Screen {
  id           // hash(app + first anchor signature), deterministic; a full rebuild is byte-for-byte identical
  app          // package name slug
  name         // semantic name (labeled once by the model and cached; by default a placeholder name can be taken from the anchors)
  anchors      // set of stable skeleton texts (merged across visits) + a landing count for each
  levels       // home/top/inner → votes (majority wins, a tie is None)
  transitions  // (action, semantic target, effect, which screen it leads to) → count + off_track
  visits, status // provisional | confirmed
}
```

Transition edge effect ∈ { navigated, state_changed, none, left_app, unknown }: a change after the action without a screen change = state_changed, a screen change = navigated, jumping to another app = left_app.

### D2: Screen recognition (identity): fixed skeleton + rarity, zero model calls

From the current `ScreenSnapshot`, extract the **set of stable skeleton texts S** (reusing `RouteAnchors.texts`: drop digits, drop list/scrollable content, drop input fields, drop text the user typed, keep only title bar/tabs/buttons), compare it with the stored screens, sort by `(overlap count, coverage, rarity)` and take the most similar; if the confidence is below the threshold, return None.

- Coverage = |S ∩ anchors| / |anchors|; rarity = Σ 1 / max(1, the number of screens this text has appeared on): "确定" (OK)/"返回" (Back) appear everywhere and are almost no evidence.
- Pure code, no model calls; below the threshold means "don't know", with no guessing.
- The skeleton criterion is the core of D: content changes, the skeleton doesn't, so both screen recognition and map building only go by the skeleton.

### D3: Semantic names / levels: not done in this version (decided)

Screen identity is **self-describing** through skeleton anchors (the anchor "关于本机" (About phone) is the name of that screen), so there is no need to have a vision model label screens with a semantic name. The `ScreenNode.name` / `ScreenNode.levels` fields are kept and left empty in this version, to be labeled later if needed. Likewise, levels (home/top/inner) are not voted on in this version.

### D4: Map building: replay run records, deterministic, read-only in real time

- At wrap-up (in the same background phase as `RunLearning`), replay this run's `RunEvent` stream: for the before/after of each `ActionTarget`, visit / create a screen and add transition edges. The real-time side runs the same logic in memory (not writing to disk), and only persists to disk at wrap-up: both sides reach the same conclusions because "there is only one replay logic".
- Screen ids use `hash(app + first anchor signature)`, and the replay order is fixed → a full rebuild is byte-for-byte identical (verifiable, and can be redone in full with `rebuild`).
- The raw material for map building is the skeleton anchors of `ActionTarget.before/after`; if rarity needs "the complete set of skeleton texts per screen", extend what the run record captures (adding fields compatibly with the existing record format).

### D5: Replay wired to the map

- At each replay step: read the screen → `identify(snapshot)` recognizes the current screen and checks it against the route step's `before` anchors (the recognized screen == the expected screen, or the anchors still hit); after executing the action, `identify` recognizes the landing screen, and an unexpected landing screen is retried once (if it is still wrong, Diverged).
- The hand-back message on a mismatch is upgraded: from "step N doesn't match" to "landed on screen X (or not recognized); starting from this screen, these paths have been walked in the map / these target screens are reachable".

### D6: Relative navigation

Given the current screen `a` and the target screen `b` (from a route's target, or a target screen the task points to), find the shortest `a→b` path in the map:

- If two routes share a common prefix, trim the common part (continuing from the current screen): switching routes does not require starting over from the beginning.
- This is the core of "getting smarter and smarter": a route is one way of writing down a complete path, while the map is the intermediate state that can be assembled.

### D7: merge gate / confidence

Two gates that must be 0 (as `screen-map` self-checks / tests, not runtime metrics):

- **wrong-merge**: two screens labeled with different semantic names are recognized as the same screen.
- **wrong-owner**: an event is attributed to the wrong app (attributing it to system / unknown is allowed; it is just not recorded).

Screen recognition below the confidence threshold returning None is the runtime embodiment of this gate as well.

### D8: Storage and injection: given to the model along with APP.md

- **Storage**: one structure file per app, kept together with `APP.md` (`knowledge/apps/<x>/`). The map is grown by the machine and writable (stored separately from the read-only curated `APP.md`, see below).
- **Injection**: when the model enters the app (the step that currently injects `APP.md`), **inject together**:
  - `APP.md`: the text explanation (what it is, pitfalls, tips).
  - Screen map: the page structure (which pages there are, what to tap to get where), rendered as a compact "map" text section, truncated when too long (it must not crowd out the element list).
- **Writing**: atomic write + revision check (following the precedent of `AppKnowledgeFiles` / `FileRouteStore`); a read/write failure equals "no screen map", and the task goes on as before: all failures are only counted and do not affect the task.
- Concrete persistence: curated in `resources/knowledge/apps/<x>/` (read-only), screen maps grown by self-learning written to the writable area `files/knowledge/apps/<x>/` (at the same level as AppKnowledgeFiles' `files/knowledge/app-drafts/`), and the two are merged at injection.

### D9: Page updates and "one page, several structures"

**Pages change (updates/iterations): this is handled not with version numbers but with "fall back safely when not recognized + self-heal":**

- Screen recognition at each replay step + unique hit of the element selector + landing screen check: an old route meeting a new page does not tap the wrong thing, it only "can't get through → hands back to the model"; consecutive misses disable the route, with LRU eviction (already exists today).
- Screen recognition doesn't match → return "don't know" and fall back to normal screen exploration; the new structure is learned again as a new screen in later normal tasks (self-healing).
- Screen identity works by vote counting (anchor landing counts, level votes): old evidence is naturally pushed out by new evidence, with no explicit "version/expiry" field.
- When needed, rebuild in full from a window of "the last N runs" (deterministic), and old screens that haven't appeared for a long time are naturally evicted.

**Two structures for one page: handled in three tiers by how much they differ:**

1. What changes is content (empty list vs. with content): the skeleton is the same, only the skeleton is recognized, unaffected.
2. What changes is structure but the skeleton is shared (with/without banner, sign-in state, folded/expanded, A/B variants): a coverage threshold < 1.0 tolerates part being missing; anchors = union + counts, stable parts weigh more, occasional parts are down-weighted by rarity → recognized as the same screen.
3. The structures are truly disjoint (even the skeletons differ, such as two sets of navigation before/after sign-in): split into two screens (better to keep them apart than merge them wrongly), and the map records "this page has two looks, A/B"; whichever is recognized is followed.

**Why it is better to keep them apart than merge them wrongly**: splitting too much only produces redundant nodes (harmless, later converging by anchor counts); merging wrongly = two different pages treated as one, and navigation goes wrong (dangerous). The merge gate (wrong-merge must be 0) only blocks the "wrong merge" direction; no gate is set for the splitting direction.

### D10: Decisions left to the builder (can be decided independently, do not affect the direction)

- The concrete format of the screen map structure file (JSON, serialized into compact text at injection) and its file name.
- How the "anchor signature" of a screen id is taken (hash of the first few segments concatenated / hash of the complete skeleton set).
- The confidence threshold for screen recognition and the initial weights of "overlap / coverage / rarity" (give defaults first, tune on a real device).
- The truncation/folding strategy for the screen map at injection (complete skeleton vs. only the few currently reachable screens).

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
