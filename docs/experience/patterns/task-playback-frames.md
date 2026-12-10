# Task playback: from a tap to going back, the detail page in between must still be visible

Signal: a tap on a list is followed by going back, but the playback shows the list twice in a row; or the tap circle appears on the page after going back. Choosing one image per turn loses both the result frame and the source of the marker, and batched actions may also share a turn.

Handling: link the original image, the result image and errors by the actual call ID. When both images exist, show them in order; the marker belongs only to the original image. Report evidence locates the result screenshot through the observation and call ID. An element's center is an indication of position; a semantic scroll can only indicate direction. When an old record has only screenshots, no touch point is inferred. "Not captured" and "referenced file lost" are handled separately.

Verification scope: the original [PR #348](https://github.com/wangzan101/Mika/pull/348) reproduced and verified the detail page, the red circle and swiping on one phone. After the split, `PlaybackTest`, `TaskReportViewModelTest` and `TaskPlaybackActionsTest` check how events are linked to frames; unit tests cannot prove that the estimated element position on a given device matches the real touch point.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
