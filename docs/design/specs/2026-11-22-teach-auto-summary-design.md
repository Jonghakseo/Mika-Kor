# Teach Mika: automatically sum up into a skill when the demonstration ends

Date: 2026-11-22
Status: awaiting approval

## Intent and why

When users teach Mika something, what they expect is "I do it once, and it learns by itself and sums up the skill properly". The actual experience today is: demonstration ends → the page lists the recorded raw steps one by one, each step with two input fields, "Change to what" and "Needs explanation" → the user taps "Generate" themselves → then goes looking for it in the memory drafts. The page is bare TextFields plus buttons and looks like a debugging tool.

More fundamentally, the basis of the summary is wrong. What gets recorded is "how a person does it": go back to the home screen, find the icon and tap to open the app, open the browser, tap the address bar, type, tap search. These are only mechanical actions a person has no choice but to do, not knowledge; Mika can launch the app directly, or open the link or search results directly. What is really worth keeping is: which entry point to go in through, which button to tap, what to fill in, what counts as done, and when to stop and ask. The current model draft is not told about this distinction, and the local last-resort draft even copies step by step, so what gets summed up is still a "video of a person's operations".

## Goals

1. Writing it up starts automatically when the demonstration ends; the user no longer taps "Generate".
2. The result is presented directly as a finished skill: structured, readable, ready to accept; manual mechanical steps are omitted and written as Mika's direct way of doing it.
3. The whole Teach Mika flow is redone to product quality: intro, demonstrating, writing up, summary, learned.
4. Without a model it can still produce a structured skill (local write-up + a clear note), and no longer falls back to the raw step list.

## Non-goals

- Do not save the specific text typed during the demonstration (passwords, verification codes and search terms are never written to disk); the skill is written as parameterized steps, and the specific content is supplied by the request at execution time.
- No screenshots/screen recording; the summary is based only on the step text, package names and screen names.
- Do not change the "learn from tasks that got done" pipeline, and do not change the skill execution and adoption mechanism.
- No automatic acceptance: the summary is shown to the user first, and only enabled after they tap accept.
- Do not rename the `TeachPhase` enum values (compatibility with old sessions); only change the semantics and the UI.

## Anti-goals

- Writing manual mechanical actions into the skill ("back to the home screen → tap the icon → tap the address bar → type → tap search").
- Making up entry points, links or content for "direct access" that the demonstration never went through.
- The summary page showing a step-by-step editor or a "Generate" button again.
- Silent failure: no model, write-up failed, zero steps, process killed must all be explained clearly and allow starting over.
- Brand special cases: the home screen and the browser are both identified by system intents, with no hard-coded package names.

## Constraints

- Generic Android: look up launcher packages with `ACTION_MAIN + CATEGORY_HOME`; use the default handler of `ACTION_VIEW` as a hint for the browser; if identification fails, fail open (no folding, no wrongful deletion).
- The existing privacy rules are unchanged: password fields are not recorded, sensitive content is not written to disk, and the original input text is not saved.
- Additions/removals are synced across the 12 language files; `StringResourcesTest` must be green.
- Develop on a worktree branch, do not touch main; do not change the version number outside a release.

## Approach

### 1. New flow

```
Idle/Ready (intro) → Recording ⇄ Paused → [End] → Drafting (writing up automatically)
  → Reviewing (summary ready) → [Accept] → Saved (learned)
                          ├─ [Demonstrate again] → back to intro (goal carried over)
                          └─ [Reject]       → discard
```

- Ending no longer stops at "check step by step"; it goes straight into writing up.
- Write-up complete: the draft is stored as pending, and the summary page renders the skill body directly.
- Accept → goes through the existing `PersonalSkills.approve` and becomes a trial skill; the Saved page says clearly "Learned".
- Write-up failed, zero steps, model unavailable: show the reason and "Try again / Start over" where the summary page would be, without going back to the raw step list.
- Process killed: on recovery, `Drafting` writes it up again; for `Reviewing`, if a draft already exists it is shown directly. If a draft was already saved last time but the session was not persisted to disk in time, the existing pending draft is found again by `learned_from=<traceId>` instead of generating a duplicate.

### 2. Step normalization (two layers)

**a) Machine folding (deterministic, core, unit-testable)**

- Steps on the launcher package (home screen Window, tapping an icon Click, etc.) do not go into the route.
- The mechanical segment of entering/switching apps via the home screen is folded into one synthetic step: `启动 <App>` (launch) / `改用 <App>` (switch to) / `回到 <App>` (back to).
- A separate plain-language list of the folded raw steps is kept (such as: tapped "小红书" (Xiaohongshu) on the home screen); it is only used on the summary page to show "N manual steps folded away" and is not written into the skill.
- The set of launcher packages comes from `PackageManager`; when it cannot be identified, fail open, keep the whole segment as is, and delete nothing wrongly.
- The browser role (the default `ACTION_VIEW` handler) is passed to the model as a hint, to help identify address bar/search flows.

**b) Semantic rewrite (model)**

The model's input becomes: goal + apps and their roles + the folded route + the manual steps that were omitted. The rules are written into the `teach_skill` prompt:

- Opening an app: write "launch/open <App>", not going back to the home screen, finding the icon, tapping.
- Web pages: write "open <link>" or "search <site> for <keyword>", not tapping the address bar, typing, tapping search; the link/keyword was not saved from the demonstration, so it is written as content supplied by the request.
- Only write "tap "<control>"" when a specific control inside the app must be tapped.
- Search/forms: tapping the input field + typing + submitting are merged into one step, "enter <content> and submit".
- Keep decision points: entry points, specific buttons, options, criteria, conditions for stopping; drop waiting, repeated scrolling and pointless back navigation.
- Carried over: do not make up entry points that were never reached, and do not claim a probe run succeeded.

**c) No model**

The local write-up uses the folded route and writes it as plain sentences under the existing five sections; the summary page notes "No model was set up, so this was written by local rules", and the raw step list is not dumped on the user.

### 3. Summary page

- Top: skill name (display) and when to use it (description), with a line "Written the way Mika would do it, not a replay of your taps."
- Folding hint card (only when folding happened): "N manual steps folded away", expandable to see the details.
- Body: reuse `SkillReadingView` to render the five sections (entry point / steps / easy places to go wrong / what counts as done / when to stop and hand over to the user), without showing the frontmatter.
- Without a model, add a one-line note above the body.
- Actions: Accept (primary) / Demonstrate again / Reject (secondary, needs confirmation).
- Saved page after accepting: "Learned "<skill name>"" + Back to chat / Teach another.

### 4. Other pages

- Intro page: a one-sentence explanation + goal input + Start demonstration; the privacy note is folded into a small light card (expandable) instead of a whole paragraph of text.
- Demonstrating and interrupted: **keep the existing implementation** (a hint at the top of the screen, pause/end/discard); layout and text are not redone.
- Writing up: progress note + discard.
- Interrupted: explanation + continue / end / discard, keeping the existing semantics.
- Floating capsule and notification: the text changes to "When you're done, tap End and I'll write it up automatically"; behavior is unchanged.

### 5. Data and compatibility

- `Drafting` = writing up, `Reviewing` = summary ready (draft exists); the enum values are not renamed.
- `TeachUi` adds `draft: PersonalSkill?`, `folded: List<String>`, `basic: Boolean`, `acceptedName: String?`.
- `TeachSession` adds `acceptedName: String? = null` (compatible with old JSON where it is missing).
- Remove the public runtime entry points for step-by-step editing/generation (`generate`/`annotate`/`remove`) and the corresponding UI; data model fields are kept for compatibility.

### 6. Acceptance

- Demonstrate on a real device: open Xiaohongshu → search "装修" (home renovation) → open the first result → save to favorites; then the first step of the summary is "启动 小红书" (Launch Xiaohongshu), with no "home screen/icon"; search is one direct step; saving to favorites is kept; it can be seen and accepted in the skill list.
- Demonstrate one web operation on a real device (with a model): the summary is written as "open/search", with no address bar steps.
- No model: a structured skill is still produced, and the page carries the "written by local rules" note.
- Zero steps, write-up failed, process killed while writing up: each has a clear state and can be retried/started over.
- `:app:testDebugUnitTest` and related androidTest are all green; i18n all green.

## Tests

- core unit tests: `TeachRouteTest` (home screen folding, switching midway, fail-open when identification fails, empty trace, browser role), `TeachDraftTest` (request contains the direct-access rules and the folded list, assemble contains no home screen steps and keeps caveats).
- UI tests: summary page renders the five sections and the folding hint, accept/demonstrate again/reject callbacks, the no-model note, the learned page, the intro page start callback.
- Real-device E2E: the acceptance above; regression with `:app:testDebugUnitTest` + related androidTest; no full connectedAndroidTest run.

## Decisions (confirmed 2026-11-22)

1. **Typed text is not written to disk**: confirmed. What is typed in a demonstration is usually just an example; the skill is summed up as a general route (enter what the user wants to look up / open the link the user gives); if some kind of skill really needs to reproduce fixed content in the future, that will be discussed separately.
2. **Accepting stays manual**: confirmed. The summary is shown to the user first, and only enabled after they tap "Keep this skill".
3. **No change while demonstrating**: confirmed (2026-11-22). During a demonstration there is now a hint at the top of the screen; this mechanism and the page are good enough and stay as they are; only the intro, writing up, summary and learned pages are redone.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
