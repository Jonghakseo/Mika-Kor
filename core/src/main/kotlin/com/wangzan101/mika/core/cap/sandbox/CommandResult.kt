// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.sandbox

/**
 * Result of a sandbox command. [output] is merged stdout and stderr (at most 1 MB);
 * the rest is dropped and counted in [droppedBytes]; [killedBySystem]: killed by the system (most likely out of memory); [network]: whether network was on while running.
 */
data class CommandResult(
    val exitCode: Int, val timedOut: Boolean, val killedBySystem: Boolean, val durationMs: Long,
    val output: String, val droppedBytes: Long, val network: Boolean,
)
