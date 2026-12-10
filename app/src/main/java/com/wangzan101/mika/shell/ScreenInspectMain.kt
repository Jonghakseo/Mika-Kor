// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.shell

import androidx.annotation.Keep
import com.wangzan101.mika.cap.phone.shell.ScreenInspect

/**
 * Entry point of read-only screen reading: the command of the computer-side CLI (`mika screen`) uses this full name, which is not renamed by internal refactors; the implementation lives in the phone capability.
 * `CLASSPATH=<base.apk> app_process /system/bin com.wangzan101.mika.shell.ScreenInspectMain`
 */
@Keep
object ScreenInspectMain {
    @JvmStatic
    fun main(args: Array<String>) = ScreenInspect.main(args)
}
