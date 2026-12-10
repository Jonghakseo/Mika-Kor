# Screen map: one clickable page-structure map per app, given to the model along with APP.md

## Why

Mika can now record an approach that got a task done as a "route" and replay it step by step at the start of a task without calling the model (`core/learn/replay`). But routes are **flat linear paths**: the "before/after screen anchors" of each step are computed on the spot and thrown away, and there is no concept of a "screen" that survives across tasks. Consequences:

- Switching to a route that has never been walked in full means replanning the whole thing from the beginning, even if most of the screens in between have been walked before.
- When replay lands on the wrong screen it only reports "step N doesn't match"; it cannot say "which screen we landed on now, and where we can still go from this screen".
- Screen identity is only a coarse fingerprint of "package name + at most 3 segments of stable text", with no confidence for "is this screen really the screen I think it is".

More fundamentally: in many apps **the page structure is fixed and only the content text changes**. This fixed structure (which pages there are, what you tap to go where) is something the model has to feel its way through from scratch every time; it should be distilled into a map and given to the model together with `APP.md`.

In one sentence: **get smarter and smarter (know where it is, get from here to there, see the structural map of the app) and work more and more reliably (known paths don't go wrong, a wrong screen is recognized and retried).**

## What Changes

- Add **one clickable screen map per app**: node = structural page (name + anchors + levels + transition edges), edge = tap navigation (tap X on screen A → arrive at screen B). The map grows through self-learning by **replaying run records**; it is deterministic and can be rebuilt as a whole.
- Screen recognition (identity): rank by "skeleton anchors + coverage + rarity" instead of the current coarse match on "the first 3 segments of stable text"; below the confidence threshold, say "don't know" and do not guess. **Only recognize the fixed skeleton, not the content text** (content changes every time, the skeleton does not).
- The screen map is injected into the model together with `APP.md`: `APP.md` is the written explanation, the screen map is the page structure; when the model enters an app it gets "explanation + map", and after recognizing which screen it is on it can also get "where to go from this screen".
- Replay uses the map: recognize the screen at each step, retry once when landing on the wrong screen; when it doesn't match, hand back "landed on screen X + the paths from this screen" instead of only saying "step N failed".
- Relative navigation: find a path in the map from the current screen → the target screen and trim the common prefix, so that even a target that has never been walked in full can be pieced together from segments.

## Capabilities

### New Capabilities

- `screen-map`: screen map: screen entity storage, deterministic rebuild from run records, screen recognition (skeleton anchors + rarity + confidence), transition bookkeeping, relative navigation, merge gate self-check.

### Modified Capabilities

- `replay`: replay changes from "follow a fixed route" to "walk the map": recognize the screen at each step, retry when landing on the wrong screen, and when it doesn't match hand back "current screen + available paths".
- Knowledge injection (the step that injects `APP.md` on entering an app): also inject the screen map (page structure), complementing `APP.md` (explanation).
- The before/after anchors that the run record `RunEvent.ActionTarget` already has continue to serve as the raw material for building the map (whether to extend the capture to more screen fingerprints is in design D4).

## Impact

- core: new `screenmap` module (screen entity, map, screen recognition, rebuild, navigation); `Replayer`/`RouteReplay` hook up screen recognition and landing-screen checks; `RunLearning` replays the run record at wrap-up to grow the map; the stable skeleton text extraction of `RouteAnchors` is reused for screen recognition; the knowledge injection path gains a screen map section.
- app: the screen map is persisted to disk (in the writable knowledge area `files/knowledge/apps/<x>/`, alongside and complementing `APP.md`), with atomic writes + revision checks.
- Behavior changes: background learning after a task ends gains one more step, "grow the map"; the context on entering an app gains a "page structure map" section; when replay doesn't match, the hand-back text changes from "step N failed" to "landed on screen X, you can go from here".

Non-goals and anti-goals are in the design.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
