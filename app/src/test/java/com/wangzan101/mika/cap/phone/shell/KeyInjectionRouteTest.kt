// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.shell

import java.lang.reflect.InvocationTargetException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Key injection routing: when the uid of the top task on the virtual display resolves, use targeted injection (delivered straight to that window, unaffected by global input focus;
 * otherwise the back key goes to the main screen's focus and the app on the virtual display never gets it); when it does not resolve, fall back to untargeted injection.
 *
 * This fixes "back does not work on the virtual display": injectKey never resolved the target uid before and always used untargeted injection.
 */
class KeyInjectionRouteTest {
    @Test fun resolvesUidOnAndroid13Plus() {
        assertEquals(10086, ShellService.resolveTargetUid(sdkInt = 33, packageName = "com.foo", userId = 0) { _, _ -> 10086 })
    }

    @Test fun belowAndroid13HasNoTargetedRoute() {
        assertNull(ShellService.resolveTargetUid(sdkInt = 32, packageName = "com.foo", userId = 0) { _, _ -> 10086 })
    }

    @Test fun nullPackageHasNoTargetedRoute() {
        assertNull(ShellService.resolveTargetUid(sdkInt = 33, packageName = null, userId = 0) { _, _ -> 10086 })
    }

    @Test fun missingPackageHasNoTargetedRoute() {
        assertNull(ShellService.resolveTargetUid(sdkInt = 33, packageName = "com.foo", userId = 0) { _, _ -> -1 })
    }

    /** Without INJECT_EVENTS the system throws SecurityException, which the reflective call wraps (#1107); other failures do not count as a denial. */
    @Test fun permissionDenialIsRecognisedThroughReflectionWrapping() {
        val denied = SecurityException("Injecting input events requires the caller to have the INJECT_EVENTS permission.")
        assertTrue(ShellService.deniedByPermission(InvocationTargetException(denied)))
        assertTrue(ShellService.deniedByPermission(denied))
        assertFalse(ShellService.deniedByPermission(InvocationTargetException(IllegalArgumentException())))
        assertFalse(ShellService.deniedByPermission(NoSuchMethodException("injectInputEvent")))
    }
}
