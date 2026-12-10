# In-app realtime voice call · on-device acceptance checklist

Date: 2026-11-22
Scope: the `worktree-voice-call` branch (design in `docs/design/specs/2026-11-22-voice-call-design.md`).
Usage: run each item on a real device; mark it `[x]` when it passes, and when it fails, write down what happened and the device model/Android version. **If any item fails, this build does not pass acceptance.**

Prerequisites: realtime voice credentials configured in settings (the same set as AI calls); microphone permission granted.

## 1. Connecting and the basic path

- [ ] The handset button next to the microphone in the input bar opens the call page; "Voice chat" in the capsule menu opens it too
- [ ] While connecting: the orb is in its mesh form → turns into the "Connected" green dot, and the timer starts running
- [ ] The greeting is heard in the first session, and **played only once** (not replayed within the same call)
- [ ] The local two-tone "ding-dong" chime plays before the greeting
- [ ] Speaking gets a waveform response (the orb turns into its wave form)
- [ ] While the assistant speaks, the orb rises and falls with its voice
- [ ] Hang up: red hang-up button → lands on "Ended", the timer stops at the final duration, the input/speaker/hang-up controls at the bottom disappear, and only the collapse button at the top left remains
- [ ] Tapping collapse or pressing back → returns to the previous page, the notification shade still has a call notification (with hang up), and the call continues; every page has a green bar at the top, "On a call · back to the call" + timer, which returns to the call page when tapped
- [ ] Going back again after collapsing does not bounce back to the call page
- [ ] Hang up from the notification shade → the call ends, and the page is closed too if it is open

## 2. Audio routing matrix (try every item)

- [ ] Loudspeaker: with no headphones plugged in, the default loudspeaker output works, with no echo blow-up in either direction
- [ ] Earpiece: listening with the phone to the ear works (if there is a speaker toggle, switching to it and back both work)
- [ ] Wired headphones: plugged in before connecting = sound comes straight from the headphones; plugging in during the call switches to the headphones automatically; unplugging switches back automatically
- [ ] Bluetooth headphones: connecting switches to Bluetooth automatically; disconnecting switches back automatically
- [ ] Speaker button: both on and off really change the output device (the selected state matches the system's actual device)
- [ ] After hanging up, the audio mode is restored (the volume and output path of loudspeaker music/video return to what they were before the call)

## 3. Interruption and echo

- [ ] The user cuts in while the assistant is speaking → the assistant stops immediately, and the old audio does not pop up again
- [ ] Interrupt 5 times in a row; not once does "the second half of an old sentence suddenly play"
- [ ] Quiet room: the assistant's speech mistakenly taken by VAD as a user transcript → triggers no action at all (echo guard)
- [ ] Room with the loudspeaker at maximum volume: same as above, it holds

## 4. Interruptions and errors

- [ ] Incoming phone call (MODE_IN_CALL/RINGTONE) → the call ends as "incoming call", with an explanation
- [ ] Another app takes audio focus (such as playing a video) → degrades or ends as designed, with no two overlapping audio streams
- [ ] Network loss → lands on "connection lost"; retrying in place reconnects, and attempt increases
- [ ] Silence hang-up (set to 2 minutes) → never speak: at around 90 seconds Mika asks whether you are still there; keep ignoring it, and at 2 minutes it hangs up and shows "No activity for 2 min — call ended", with no automatic retry; saying something, typing, or the task making progress midway restarts the timer
- [ ] Lock screen: the call continues (kept alive by the foreground service); **locking the screen does not bring up the call page by itself**
- [ ] System mute / microphone taken by another app → reports a "microphone has no input" kind of message, rather than silently hanging
- [ ] Going to the background and coming back: the page state, the timer and the status lines are all still there
- [ ] Screen rotation: the call **does not drop** (MainActivity declares configChanges), and the page layout is correct
- [ ] Switching system dark/light theme, font scaling, split screen: the main UI redraws correctly right away (an app-wide behaviour change; confirm it along the way)

## 5. Getting things done by voice, end to end

- [ ] Say "明天早上八点叫我起床" (wake me up at eight tomorrow morning) → the status lines scroll through progress → the alarm is really set → the assistant repeats the result
- [ ] While working, the status lines are at most 12 lines, and scrolling does not blur
- [ ] **The status lines contain no private details**: no coordinates, calendar event titles, contact names or specific text content appear
- [ ] A task needs the user to confirm/take over (such as needing a password or a person to operate) → prompts "go look at the task page" and does not pretend it is done
- [ ] Interrupting while working → a task that was started but not finished is cancelled (operations that have already taken effect are not claimed to be undone)
- [ ] Text field on the panel: typing and sending goes the same path as speaking
- [ ] Each turn spoken in the call adds one turn to the chat page (question/answer/time), and nothing is written twice after hanging up
- [ ] On the chat page this stretch is preceded and followed by two lines of small light text, "Voice call · time" and "Call ended · duration"; a call hung up without a word said has only one line, "Voice call · duration · nothing said"
- [ ] Opening the call page again shows it blank, with only this call; tapping "Last call · time ›" at the top goes back to that stretch in the chat
- [ ] ⋯ at the top right of the call page → "Call history" lists every call of this conversation; tapping one goes back to the start of that call in the chat and highlights it briefly; ⋯ → "Call settings" opens call mode
- [ ] Tapping a task card on the call page opens the task timeline, and going back returns to the call page

## 6. Preventing mistaken execution (safety gate; none of these may take effect)

- [ ] The model forges a `function_call` (with no complete user transcript in that turn) → not executed
- [ ] Replaying the same `call_id` across turns → not executed
- [ ] A `function_call` whose arguments do not match that turn's transcript → not executed, and that transcript is not consumed
- [ ] The assistant's own voice taken as a user instruction → not executed
- [ ] One complete utterance is executed only once (no duplicate orders/duplicate messages)

## 7. Failures and gating

- [ ] No credentials configured: the call page shows "Set up realtime voice first" + a set-up button, which leads to the setup page when tapped
- [ ] Microphone permission not granted: a button on the page requests the permission; after a denial it becomes "Open settings", and coming back from system settings connects directly
- [ ] Provider returns a rate-limit/authentication error: each has its own message; authentication errors lead to the setup, rate-limit errors can be retried

## Record

| Item | Device model | Android version | Result | Notes |
|---|---|---|---|---|
|  |  |  |  |  |

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
