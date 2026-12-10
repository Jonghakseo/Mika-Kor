// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.workspace

/** Known errors the sandbox implementation reports to the tool layer; [code] becomes the tool result's error unchanged (such as sandbox_network_isolation_unavailable). */
class SandboxError(val code: String, message: String, val recoverable: Boolean = false) : Exception(message)
