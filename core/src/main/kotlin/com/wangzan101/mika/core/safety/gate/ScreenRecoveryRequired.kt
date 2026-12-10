// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.safety.gate

/** A screen lock cycle happened while waiting: the prepared screen-writing action was planned for the old screen, so reread the current screen before deciding what to do. */
class ScreenRecoveryRequired : Exception()
