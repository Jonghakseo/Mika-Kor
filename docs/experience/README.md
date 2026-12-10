# Project experience

| Mechanism | Signals it applies to | Scope of verification |
| --- | --- | --- |
| [Task goal counts and action records](patterns/task-goal-progress.md) | A cross-app task stuck at 0/N, or a whole run with actions but no score | Two runs separate a first turn that failed to create the list from later missed reports; scripts cover late creation, counting and wrap-up |
| [Linking playback frames to the actual actions](patterns/task-playback-frames.md) | Returning immediately after a tap, several actions in one turn, markers appearing on the result image | Linking events to frames has unit tests; the original #348 was once verified on one phone |
| [Compose real-device tests fail during input initialization](patterns/espresso-input-initialization.md) | Before a test case has touched the UI, Espresso reports that `InputManager.getInstance` does not exist | #644 reproduced on one SDK 37 phone; after upgrading the test dependency, both test cases passed |
| [The denominator of the cache hit rate](patterns/cache-report-coverage.md) | Mixed providers, missing cache fields, old records with only cumulative totals | Mixed reporting verified by unit tests; the scripted conversation display was additionally verified on one phone |
| [Live notifications and task progress on the chat screen](patterns/promoted-task-notifications.md) | No capsule on the home screen, "Running" shown the whole time, or the task text has moved on but the count is still 0 | System display verified on an Android 16 real device; on a real device it was seen stuck at "查址" (look up address) after switching apps; interference from same-name words and AI stage stalls reproduced by unit tests |
| [The progress checklist taken by the model as a tool call](patterns/progress-as-tool-call.md) | `task_progress · 没成功` appears in the first turn, while later phone control carries on | A real-device joint test captured 4 calls with that name and the checklist updated successfully; scripts cover invalid parameters and parallel calls |

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
