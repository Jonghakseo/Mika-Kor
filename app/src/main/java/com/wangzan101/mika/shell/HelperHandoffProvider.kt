// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.shell

import com.wangzan101.mika.cap.phone.shell.HandoffProvider

/** Entry point of the built-in helper handoff Binder: the manifest registers this full name; the implementation lives in the phone capability. */
class HelperHandoffProvider : HandoffProvider()
