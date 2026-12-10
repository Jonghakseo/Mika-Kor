# Floating capsule: tap it to open an arc of shortcuts; when something is urgent it becomes a notice

Date: 2026-11-29 · Prototype: `docs/design/prototypes/2026-11-29-capsule-launcher.html` (see A, the arc)

## Why

Today, tapping the capsule expands a chat card: one line at the top, a composer below, and to do anything else you first have to spot the small text links in the card. Users find this style dated. In other apps the capsule should be Mika's **shortcut**: one tap and the few things you do often are right at hand, one more tap away; when something is urgent it stops being a shortcut and becomes a notice, and tapping it takes you straight to handling it.

We looked at the quarter-circle menu in a fork (yangzhanyu1994/Mika): the direction is right, but over there buttons overlapped and a crash led to a rollback, and each button is its own overlay window, which is risky on accessibility service overlays. We borrow only the "arc" shape; the shortcuts and the implementation are our own.

## How it works today (confirmed by reading the code)

- The capsule and the card are both overlay windows added through the accessibility service (`cap/phone/a11y/OverlayHost`), so they do not need the "Display over other apps" permission; `CapsuleController` manages two windows: the capsule itself and `panelWindow` (the card).
- Gestures (`CapsuleGestures.kt`, DoubleTap.kt; the latter has been removed along with this design):
  - Single tap: it counts as a single tap only after the double-tap timeout has passed, then `expand()` expands the card. When idle, this is the idle card; when there is a notice badge, the notice is first written into today's notice conversation and then the card expands.
  - Double tap: `previewScreen()` captures the current screen into the card preview, to ask about this screen.
  - Long press: hold to talk (`CapsuleTalkOps.beginTalk`), sent on release.
- Urgent things: on `CapsuleKind.needsYou` (take over, confirm, answer, or you need to do something by hand) the capsule turns orange and expands into a line of text (the capsule); tapping it expands the card, and the card shows that thing.
- Actions the card already has: voice call (`voiceChat`), hide the capsule (`hideCapsule`, which equals setting the capsule mode to off, with a one-line hint on how to get it back).
- "Saved tasks" live in `settings/RecommendedTasks.kt` (`RecommendedTaskStore`): each has a title and a prompt, and may carry fields to fill in (`fillIn`).

## Goals / non-goals / anti-goals

Goals
- Tap the capsule once and an arc of shortcuts fans out; one more tap gets you to what you want to do.
- When something is urgent, the capsule is the notice itself; tapping it takes you to handle that thing, without going through the arc.
- When a task is running or has just finished, the arc has an extra "See progress / See result" shortcut, so you do not have to look for it elsewhere.
- Shortcuts can be swapped and reordered in settings.

Non-goals
- B (vertical column along the edge) and C (small panel): the user already chose A; we neither build them nor keep a switch for them.
- The cards themselves (chat card, progress card, result card, takeover bar) keep their look and logic; the arc only changes the way in.
- The fork's animated orb (CapsuleOrb) and task edge light (TaskEdgeLight) are not ported.
- No new permissions, and no "Display over other apps".

Anti-goals (count as failure even if technically working)
- Arc buttons covering each other, taps going through to the app below, or buttons cut off at the screen edge.
- When something is urgent, the urgent thing being covered by the arc or needing an extra tap to be seen.
- Tapping the capsule being noticeably slower than today.
- The user being unable to get the capsule back after hiding it.
- Existing capabilities disappearing: ask about this screen, hold to talk, voice call, hide; everything that worked before still works after the upgrade.

## Options compared

A. **Arc (adopted, chosen by the user)**: shortcuts are laid out along an arc on the side where the capsule sits, icons on the arc and text labels on the screen-inward side of the icons. It looks most like "growing out of the capsule" and is easy to reach with one thumb; the cost is that with more shortcuts the arc gets longer and temporarily covers a patch of content in the middle of the screen.

B. Vertical column along the edge: shortcuts in a vertical column next to the capsule. More compact and tidy, but it looks like an ordinary menu, and the user felt it was not right. Not adopted.

C. Small panel: tapping opens a small card with a grid. Much like today's card, which is exactly what the user called "dated". Not adopted.

On the implementation side we also compared: one overlay window per button (the fork's approach): many windows, with layering and touch hard to manage, and the fork ran into problems with it. Not adopted; see "Window" below.

## Design (decided parts)

**Shortcuts (after opening the capsule, top to bottom)**

| Position | Shortcut | When it appears | Where tapping goes |
|---|---|---|---|
| 1 | Status: See progress · <task name> · 3/7 / See result · <task name> · Done | A task is running, or has just finished and its result is still within the dwell period | The card that tapping the capsule expands today (progress / result) |
| 2 | Ask about this screen (most prominent) | Always | What double tap does today: capture the screen into the card preview and wait for you to say what to ask |
| 3 | Talk | Always (not shown when voice input is set to not used) | Tap once to start listening; sent automatically when you finish speaking (same as today's screen-reader `toggleTalk`) |
| 4 | Type | Always | The card that a single tap expands today, with the composer focused right away |
| 5 | Saved tasks | Always | A small list of saved tasks; tapping one without fields to fill in sends it right away, one with fields to fill in is filled in on the card first |
| 6 | Hide (faintest color) | Always | Today's `hideCapsule`: set the capsule mode to off, with a hint to get it back from the Quick Settings tile or settings |

- 2–5 are "your four shortcuts" and can be swapped in settings (see below); 1 and 6 cannot be swapped.
- **Where your four shortcuts send to (decided by the user)**: when no task is in progress, same as today: into the conversation the idle card is attached to. When a task is in progress (running, waiting for a condition, waiting for you), **a new conversation is opened**, running alongside that task, without being inserted into or interrupting it; that task is reached only from the status shortcut. Whether the new conversation can operate the phone right away follows the phone seat rules (`docs/design/specs/2026-11-28-phone-seats-design.md`). The same holds for "a particular saved task" swapped in through settings.
- "Type" opens the chat card, never the background web page card (that one has no composer).
- When the status shortcut has several things at once, it shows only the one the capsule is showing at this moment (the one `CapsuleModel` picks), consistent with what you see today when tapping the capsule.
- The status shortcut changes its wording with the capsule's current state (my judgment: raised in review; every existing state needs a way in, without letting the arc exceed 6 shortcuts):
  - Running or waiting for a condition (`Running`, `Held`): See progress · <task name>.
  - Done, didn't work out, stopped (`Done`, `Failed`, `Cancelled`): See result · <task name> · <Done / Didn't work out / Stopped>.
  - A background web page is running (`KeptPage`): See background page.
  - There are notifications worth reminding you about (`Notice`): See reminders · N. Tapping takes today's path: write them into today's notice conversation, then open it.
  - None of these: not shown.
- Text follows the app language and goes through the existing translation process.

**Urgent things**
- On `needsYou` the capsule turns into a notice as it does today (orange, one line of text). Tapping it then expands that thing's card **directly**, without showing the arc.
- An urgent thing arrives while the arc is open: the arc collapses and the capsule turns into the notice.

**Gestures**
- Single tap: the arc expands immediately, no longer waiting for the double-tap timeout; with the arc open, tapping the capsule again or tapping outside collapses it.
- **Double tap removed (decided by the user)**: ask about this screen becomes a tap in the arc after a single tap. DoubleTap goes, together with its wait.
- Long press: hold to talk, same as today (can be turned off in settings; when off, a long press does nothing).
- Dragging, the edge half-circle, hiding in fullscreen, the Quick Settings tile: behavior unchanged. In the edge half-circle state, the first tap still only restores the full capsule, as before.

**How the arc looks**
- It follows the side where the capsule rests: on the right it fans out to the left, on the left it is mirrored.
- When the capsule is near the top or bottom of the screen, the whole arc moves inward so every button stays on screen and does not cover the status bar or navigation bar.
- The arc length differs for 5 and 6 shortcuts (in the prototype, 5 use radius 124 spanning 150°, 6 use radius 165 spanning 160°, converted to dp); buttons do not overlap each other, and labels do not overlap neighboring buttons.
- While the arc is open the capsule itself gets out of the way (fades out); likewise when a shortcut opens a card, and the capsule comes back after the card collapses.
- No scrim behind it; the app below stays visible as usual; opening / collapsing has a short animation, and with reduce motion turned on it simply appears.
- Readable in both dark and light (buttons have their own background color and do not rely on the content below).

**Window**
- The arc is drawn in **one** overlay window, not one per button. The window covers only the area where the arc is; tapping inside that area but outside a button collapses the arc just like tapping outside, and the tap is not passed to the app below.
- Under the screen reader (TalkBack), the arc is a group of buttons read from top to bottom, and each button reads out its full label (including the status shortcut's task name and progress).

**Settings > Floating capsule > Capsule shortcuts** (a new page)
- Your four shortcuts can be dragged to reorder, and each can be swapped for one of the candidates: New chat, Voice call, Teach Mika, Open Mika, a particular saved task (sends that one directly).
- The status shortcut and Hide are marked "Shows up on its own" and can be neither swapped nor removed.
- Switch "Hold capsule to talk", on by default.

## Left to the implementer

- The arc's animation curve and duration, and the exact sizes of buttons and labels, follow Mika's existing design.
- Whether the arc window reuses the existing `panelWindow` or is a separate window is decided after reading the code, as long as it meets the two "Window" points above.
- Whether the small saved-task list is a card or a small popup next to the arc is decided by implementation cost; use the prototype for the look.
- The progress number in the status shortcut (3/7) shows whatever the existing `CapsuleRun` can provide; if it cannot, write only "See progress · <task name>".

## Acceptance

- Unit tests: how the shortcut list is assembled (with or without a task, running / finished, voice off, shortcuts swapped), no arc when something is urgent, the arc collapses when something urgent arrives while it is open.
- On a real device: left and right sides, top / middle / bottom of the screen, 5 and 6 shortcuts, dark and light, TalkBack, reduce motion; every shortcut goes to the right place; tapping blank space in the arc collapses it without tapping the app below; after hiding, the capsule can be brought back from the tile and from settings.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
