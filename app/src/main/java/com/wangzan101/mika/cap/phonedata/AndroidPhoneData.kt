// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phonedata

import android.content.Context
import com.wangzan101.mika.core.cap.phonedata.PhoneDataPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/**
 * App-side implementation of the phone data tools. Each kind of data first fills in missing permissions through [ShellBroker.ensure] (granted once while the built-in helper is there, after which it no longer goes through it),
 * then uses Android's standard APIs; what the standard APIs can't write (SMS without being the default SMS app, system settings, toggles, app management) is done by the helper as shell.
 * When the permissions can't be granted it calls anyway; what can't be read throws SecurityException and the tool reports permission_missing: the existing path through the UI is unaffected.
 */
class AndroidPhoneData(
    context: Context,
    runner: () -> com.wangzan101.mika.core.device.shell.ShellCommandRunner?,
    helper: () -> com.wangzan101.mika.shell.IMikaShell?,
) : PhoneDataPort {
    private val app = context.applicationContext
    private val shell = ShellBroker(app, runner, helper)
    private val comms = CommsData(app, shell)
    private val calendar = CalendarData(app)
    private val health = HealthData(app)
    private val device = DeviceData(app, shell)
    private val notices = NotificationData(app, shell)
    private val audio = SystemAudioData(app, shell)

    private fun accessFor(kind: String): Access = when {
        kind.startsWith("sms") -> Access.Sms
        kind.startsWith("call_log") -> Access.CallLog
        kind.startsWith("contact") -> Access.Contacts
        kind.startsWith("calendar") -> Access.Calendar
        kind.startsWith("health") -> Access.Health
        kind == "media" -> Access.Media
        kind == "location" -> Access.Location
        kind == "app_usage" || kind == "app_storage" -> Access.Usage
        kind == "device_status" -> Access.Phone
        kind == "system_setting" -> Access.Settings
        else -> Access.None
    }

    private suspend fun run(kind: String, block: suspend () -> JsonObject): JsonObject = withContext(Dispatchers.IO) {
        val access = accessFor(kind)
        shell.ensure(access)
        ensureActive()
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            // The grant may have just been revoked by the system: fill it in again and retry once; if it still fails, report it truthfully
            if (access == Access.None || !shell.ensure(access)) throw e
            ensureActive()
            block()
        }
    }

    override suspend fun read(kind: String, args: JsonObject): JsonObject = run(kind) {
        when (kind) {
            "sms" -> comms.sms(args)
            "sms_thread" -> comms.thread(args)
            "call_log" -> comms.calls(args)
            "contacts" -> comms.contacts(args)
            "contact" -> comms.contact(args)
            "calendar" -> calendar.search(args)
            "health" -> health.read(args)
            "media" -> device.media(args)
            "clipboard" -> device.clipboard()
            "device_status" -> device.status()
            "location" -> device.location()
            "app_usage" -> device.usage(args)
            "app_storage" -> device.storage(args)
            "apps" -> device.apps(args)
            "system_setting" -> device.settingRead(args)
            "notifications" -> notices.read(args)
            "system_audio" -> audio.record(args)
            else -> failResult("bad_kind", "Unknown kind $kind.")
        }
    }

    override suspend fun write(kind: String, args: JsonObject): JsonObject = run(kind) {
        when (kind) {
            "sms_insert" -> comms.smsInsert(args)
            "sms_mark_read" -> comms.smsMarkRead(args)
            "sms_delete" -> comms.smsDelete(args)
            "call_log_delete" -> comms.callDelete(args)
            "contact_save" -> comms.contactSave(args)
            "contact_delete" -> comms.contactDelete(args)
            "calendar_save" -> calendar.save(args)
            "calendar_delete" -> calendar.delete(args)
            "health_write" -> health.write(args)
            "clipboard" -> device.clipboardWrite(args)
            "system_setting" -> device.settingWrite(args)
            "toggle" -> device.toggle(args)
            "app" -> device.app(args)
            "screen" -> device.screen(args)
            else -> failResult("bad_kind", "Unknown kind $kind.")
        }
    }

    override suspend fun sendSms(to: String, text: String, sim: String?): JsonObject = run("sms_send") { comms.send(to, text, sim) }

    /** uri and display name of an item in the gallery, under the same permission as reading media; throws when not found. */
    suspend fun mediaSource(id: String): Pair<android.net.Uri, String> = withContext(Dispatchers.IO) {
        shell.ensure(Access.Media)
        device.mediaSource(id) ?: throw IllegalArgumentException("No media item $id; use an id from phone_data_read kind=media.")
    }

    /** Settings page "Grant all at once": returns the permissions that were not granted. */
    suspend fun grantAll(): List<String> = withContext(Dispatchers.IO) { shell.ensureAll() }

    /** Shown on the settings page: whether each group already has all of its permissions. */
    fun status(): Map<String, Boolean> = Access.entries.filter { it != Access.None }.associate { a -> a.name to a.permissions.all(shell::has) }
}
