// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.frontdesk

import com.wangzan101.mika.core.frontdesk.DeskWords

/** For tests: accepts any user's words and hands them over unchanged (used when the test is not about the check). */
object AnyWords : DeskWords {
    override fun said(fragment: String): String = fragment
    override fun saidNow(fragment: String): String = fragment
}
