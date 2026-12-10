# Teach Mika

A human demonstration is the input, and the product is a **knowledge-type skill pending review**: when it applies, entry-point clues and preconditions, the strategy, the reasons the user explained, and what can be seen on success. No coordinate macro is recorded, and a single demonstration is not replayed as step-by-step taps.

This is separate from "learning from tasks that got done". `RunLearning` / `LearnGate` / learned routes only digest runs that Mika did itself. Demonstration capture does not write into that path, and does not change route replay.

## Entry points

The name is "Teach Mika".

- "Teach Mika" in the row of three tiles "Browser, Teach Mika, AI calls" at the top of the sidebar.
- In the panel opened by "+" in the chat composer bar.
- On the idle card after the floating capsule is expanded. The entry point is tucked into the arrow above the composer bar and is collapsed by default; "Teach Mika" appears only after tapping the arrow, and tapping again collapses it. The "Learning" overlay shown while learning is not here, and pause and end are not collapsed either.
- The capsule's arc shortcuts: in Settings > Floating capsule > Capsule shortcuts, replace one of the four fixed slots with "Teach Mika".

An entry point for when a task is stuck is not in this version. A demonstration cannot start while a task is running; while a demonstration is in progress (capturing or paused), no new task starts, and the next one already queued stays in the queue and is not taken out to run.

## Capture

Before starting, the user first writes or confirms a one-sentence goal. Text in the composer that has not been sent yet can be used to prefill it, but Mika must not guess a sentence and start on its own. The first screen explains: the steps stay only on this phone; when the draft is generated, if a model is configured, a **redacted summary** is sent to the current model. Without a model, it is organized only on this phone. Do not describe "stored on this phone" as "does not go online".

Capture starts only after the user taps "Start demonstration". During capture Mika does not operate the phone. At the top of the screen there is an accessibility overlay bar that says "Learning" or "Paused", from which the user can pause, continue and end. It uses the same kind of window as the floating capsule, and requests neither the notification permission nor "Display over other apps". There may be a notification, but it is not the only way out; it can be stopped without the notification permission. If this overlay bar cannot be added, recording does not start. If the overlay disappears midway, or the accessibility service is turned off, the demonstration changes to stopped, stops recording, and explains why. Nothing is captured while paused, before starting, or when the app restarts. After a restart, if it last stopped while capturing or paused, it is recorded as stopped, and the user must tap "Resume" again before capture resumes; when continuing, this overlay bar must likewise be added first. When switching to another app or returning to Mika, the overlay bar stays, and it does not rely on the UI staying on a particular page.

Events come from the taps, long presses, text changes, scrolls and window changes already available through the accessibility service. Apps disabled in app access are not recorded. Consecutive scrolls, consecutive text changes in the same input field, and repeated taps within a short time are merged. It does not assume that one event is one action. No full-screen images, video recordings or full screen text are saved.

Passwords, verification codes, card numbers and the like are not written into steps, logs or skills; goals or corrections that hit the sensitive-content filter are not persisted to disk either. Steps without a reliable node are marked as insufficient information, and no coordinates are made up. Events from Mika's own UI are dropped, so that the overlay does not pollute the trace. An entry point that was not reached in one run cannot be written as "does not exist".

## Review and draft

After finishing the demonstration, the user can edit key steps and delete accidental taps. A one-sentence addition is requested only when information is insufficient, it cannot be told what was tapped, and the window cannot be recognized either. Sources are divided into what was observed, what the user wrote explicitly, and guesses marked as such by the model.

The draft goes through the existing five sections and `SkillDrafter.validate`, with `source: demonstrated`, and its status is pending review. `skill_save` is not called; before it is accepted, it is not in the directory and the model cannot read it. After acceptance it is still on trial: the body states that it has not yet had a successful probe run; when the entry point or preconditions cannot be seen on the current UI, Mika stops applying it and falls back to ordinary looking and asking.

After discarding, rejecting the draft, deleting the skill, or accepting it, the trace on this phone is deleted. The trace keeps only the merged steps, not the raw events.

## Not in this version

There is no automatic replay before saving, so it will not pay, send or place an order again just to verify. Unverified is not written as a successful probe run.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
