// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phonedata

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.cap.phone.a11y.DeviceSupport
import com.wangzan101.mika.core.screen.uistate.ActionResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.long
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Direct reads and writes of phone data, recording system audio, picking up an app on the user's screen: run through once on a real device (needs the built-in helper).
 * Each kind of read either reads something or reports truthfully what is missing; writes only do restorable ones such as the clipboard.
 */
@RunWith(AndroidJUnit4::class)
class PhoneDataDeviceTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as MikaApp
    private fun args(vararg p: Pair<String, Any>) = JsonObject(p.associate { (k, v) -> k to if (v is Number) JsonPrimitive(v) else JsonPrimitive(v.toString()) })
    private fun JsonObject.ok() = this["ok"]?.jsonPrimitive?.content == "true"

    @Test fun grantsAndReadsEveryKind() = runBlocking<Unit> {
        DeviceSupport.shell()
        val missing = app.phoneData.grantAll()
        Log.i(TAG, "grant missing=$missing status=${app.phoneData.status()}")
        val kinds = listOf(
            "sms" to args("limit" to 3), "call_log" to args("limit" to 3), "contacts" to args("limit" to 3),
            "calendar" to args("limit" to 3), "health" to args("type" to "steps"), "media" to args("limit" to 3),
            "clipboard" to args(), "device_status" to args(), "location" to args(), "app_usage" to args("limit" to 3),
            "app_storage" to args("limit" to 3),
            "apps" to args("query" to "settings"), "system_setting" to args("target" to "screen_brightness"),
            "notifications" to args("limit" to 3),
        )
        val failed = mutableListOf<String>()
        for ((kind, a) in kinds) {
            val r = app.phoneData.read(kind, a)
            Log.i(TAG, "read $kind -> ${r.toString().take(600)}")
            if (!r.ok()) failed += "$kind:${r["error"]}"
        }
        Log.i(TAG, "read failures=$failed")
        // These kinds must be readable once permissions are granted
        for (k in listOf("device_status", "apps", "system_setting", "clipboard")) assertTrue("$k failed: $failed", failed.none { it.startsWith("$k:") })
    }

    @Test fun appStorageReadsAndRanksInstalledPackages() = runBlocking<Unit> {
        DeviceSupport.shell()

        val result = app.phoneData.read("app_storage", args("limit" to 500))
        Log.i(TAG, "app_storage -> ${result.toString().take(2000)}")
        assertTrue(result.toString(), result.ok())

        val rows = result["apps"]?.jsonArray.orEmpty().map { it.jsonObject }
        assertTrue("expected installed package storage rows", rows.isNotEmpty())
        assertTrue("expected Mika in the current-user package scan", rows.any {
            it["package"]?.jsonPrimitive?.content == app.packageName
        })
        assertTrue("results must be ranked by total bytes", rows.zipWithNext().all { (a, b) ->
            a["total_bytes"]!!.jsonPrimitive.long >= b["total_bytes"]!!.jsonPrimitive.long
        })
    }

    @Test fun clipboardRoundTrip() = runBlocking<Unit> {
        DeviceSupport.shell()
        val before = app.phoneData.read("clipboard", args())
        val w = app.phoneData.write("clipboard", args("value" to "mika-device-test"))
        Log.i(TAG, "clipboard write -> $w")
        assertTrue(w.toString(), w.ok())
        val r = app.phoneData.read("clipboard", args())
        assertTrue(r.toString(), r.toString().contains("mika-device-test"))
        Log.i(TAG, "clipboard before=$before")
    }

    @Test fun recordsSystemAudio() = runBlocking<Unit> {
        DeviceSupport.shell()
        val r = app.phoneData.read("system_audio", args("seconds" to 3))
        Log.i(TAG, "system_audio -> $r")
        assertTrue(r.toString(), r.ok())
    }

    @Test fun takesAndReturnsUserApp() = runBlocking<Unit> {
        val shell = DeviceSupport.shell()
        DeviceSupport.resetScreens()
        DeviceSupport.sh("am start -W --display 0 -a android.settings.SETTINGS")
        Thread.sleep(1500)
        val agent = DeviceSupport.newAgent()
        try {
            val took = agent.screen.takeUserApp()
            Log.i(TAG, "take -> $took")
            assertTrue(took.toString(), took is ActionResult.Ok)
            val snap = agent.screen.snapshot()
            Log.i(TAG, "adopted package=${snap.packageName}")
            assertEquals("com.android.settings", snap.packageName)
            val back = agent.screen.presentToUser()
            Log.i(TAG, "present -> $back main=${DeviceSupport.mainScreenState(shell)}")
            assertTrue(back.toString(), back is ActionResult.Ok)
        } finally {
            agent.release()
            // If Settings stays on the user's screen, later tests that open Settings on a virtual display get refused as "the user is using it"
            DeviceSupport.resetScreens()
        }
    }

    private companion object { const val TAG = "PhoneDataDeviceTest" }
}
