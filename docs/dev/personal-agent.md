# Personal Assistant mode (first version)

Opens a long-lived personal main conversation. After "Open Personal Assistant on launch" is turned on in Settings > Preferences, Mika goes straight into the Personal Assistant when it starts, and Settings > Capabilities also gains a "Personal Assistant" row; the sidebar has no entry point for it. Chat uses the main model from the model settings, and running tasks uses Mika's existing approval, takeover, resource queueing and run recovery. The Personal Assistant never messages you on its own initiative; reading notifications and giving reminders is a separate feature, "Proactive" (Settings > Capabilities), and its reminders appear on the floating capsule, not in the personal main conversation.

## Messages and execution

- `core/personal/PersonalAgent.kt` is a testable coordinator that uses the existing ChatModel protocol. Model calls come from the host's model source and are recorded in usage as usual.
- The main chat uses its own inbox queue and does not take a TaskCenter execution slot. New text is recorded in the main conversation immediately, and the next batch is consumed after the current reply has been handled; consecutive inputs do not automatically turn into steer messages for a background task.
- The model is offered delegate_task, revise_task, cancel_task, remember and recall_history. It delegates only on an explicit request for action; it revises the corresponding task only on an explicit addition; ordinary discussion stays as chat.
- Before delegating, the task and its own conversationId are saved, and then TaskService is called. Background tasks can queue because of resource limits, while the main chat can still reply.
- Revise and stop only accept a taskId registered by the Personal Assistant. The main chat does not get device tools directly. Takeover, confirmation and answering are handled by opening the original task page from the task card.
- Repeated delegation within the same turn is deduplicated, and a failure to start is shown explicitly as a failure; after a process restart, actions that may already have been executed are not replayed automatically.
- PersonalRuntime collects progress and results from the task state and the result in the original conversation. The terminal state and the delivered flag are persisted to disk in the same write, so repeated refreshes do not send the result twice. A stop wrap-up note generated later updates the same message.

## Continuity and storage

`files/personal/main-v1.json` is written atomically with Android AtomicFile and stores the original messages, the task mapping, the summary and the boundary it covers. After reopening or restarting, this same main conversation is still used, and the summary never deletes the original text. When reading it fails, a backup of the original file is kept and a notice is shown.

Longer history is condensed into a rolling summary, a recent range is kept so the conversation can carry on, and history is limited by the model's context budget. recall_history searches the full original text by keyword. Opening the chat jumps straight to the latest message, and older messages are rendered on demand. The first read still parses the whole local record file.

Long-term facts and preferences use the existing encrypted memory store and respect its master switch. Writing is allowed only when the user explicitly asks for something to be remembered; it carries the user's actual words as its source and still goes through the sensitive-information filter. Model settings and memory management reuse the existing pages.

After the process is killed, an unfinished main-chat reply is marked as interrupted the next time it is opened, and turns that involved actions are not retried automatically. Running tasks use the existing recovery mechanism; there is no promise of staying online all the time or of resuming midway through a device operation.

## Native UI

- PersonalAgentScreen uses a floating avatar and the existing chat composer, and supports hold to talk and sending from the keyboard. Assistant replies use the existing Markdown rendering, including tables.
- Tapping the avatar opens the tasks, memory and skills popup. Execution progress is gathered below the avatar; tapping the progress opens the task details.
- While a phone task is running, the phone's screen image is shown to the right of the avatar. Tapping it enlarges it, and the progress bar at the bottom sits at the far right by default. Dragging left goes back through earlier frames; dragging back to the far right or tapping "Return to live" follows the task again. A finished task's playback can be opened from the task details.
- Playback uses a low-frame-rate JPEG sequence with a sampling interval of at least 500 milliseconds. Files are stored in the app's private directory, and all playbacks together are capped at 100 MB. The oldest playbacks that are not currently recording are cleaned up first.
- Route.Personal: entered from launch or from the "Personal Assistant" row in settings; the original standalone conversations are kept.
- Task details go to the original task page, where you can see the full process, approve or take over; going back returns to the same main conversation of the Personal Assistant.
- Stop targets the selected task; other execution controls follow the states the task page actually supports.
- The new UI text is mainly in Chinese; multilingual text and streaming display can be polished later.

## Verification

Core tests cover: ordinary chat and history continuation, chatting still possible after delegation, ownership of revisions, deduplication of repeated delegation, rejection of an unknown taskId, consecutive inputs, no replay after restart, an honest error when there is no model, stop not falsely reported as success, the summary not deleting the original text, and the stop wrap-up note not being delivered twice.

There are also regression tests for ChatViewModel, playback storage, the preview and dragging the timeline. Scripted model tests, emulator interaction and the hands-on experience with a real model on a real device go through acceptance separately.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
