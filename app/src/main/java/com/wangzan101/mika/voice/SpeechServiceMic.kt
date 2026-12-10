// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.provider.Settings

/** Whether the app a recognition service lives in has the record audio permission. It and Mika are two apps, each with its own permissions. */
enum class ServiceMic {
    /** Requested, and granted. */
    Granted,
    /** Requested, not granted: it can't record. */
    Missing,
    /** Didn't request the record permission (may get audio some other way): no conclusion. */
    NotRequested,
    /** Can't tell (the app isn't visible, the query failed). */
    Unknown,
}

/** The recognition service missing the record permission: [packageName] is for "go to settings", [label] is its name in the system, for display. */
data class SpeechServiceTarget(val packageName: String, val label: String)

/**
 * When a recognition service says "no permission", tells who is missing it. Mika may have the record permission while the recognition service (another app) doesn't, and it still can't record;
 * sending the user to Mika's permission page then points to the wrong place.
 *
 * Says the recognition service is missing the permission only when all three are certain: Mika itself has the record permission; the service used this time is recognizable; that app requested the record permission but didn't get it.
 * If any one is uncertain, draw no such conclusion and keep the original wording. Query only; never requests or grants permissions on behalf of other apps.
 */
object SpeechServiceMic {
    /** Key of the "default recognition service" in system settings: there is no public constant, but the system lets apps read it. */
    private const val DEFAULT_SERVICE = "voice_recognition_service"
    private const val LABEL_MAX = 40

    /** Reads the state of the record permission from an app's requested permissions and their flags. */
    fun of(requested: Array<String>?, flags: IntArray?): ServiceMic {
        val i = requested?.indexOf(Manifest.permission.RECORD_AUDIO) ?: -1
        if (i < 0) return ServiceMic.NotRequested
        val flag = flags?.getOrNull(i) ?: return ServiceMic.Unknown
        return if (flag and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0) ServiceMic.Granted else ServiceMic.Missing
    }

    /**
     * Which app's service this recognition uses. If named, it's that one ([namedPackage]); if not named, it's the default recognition service set by the system ([defaultPackage],
     * null if not set or unreadable); local recognition ([onDevice]) uses a service the system designates internally, which can't be seen from outside. null if unrecognizable; don't guess with the first registered one.
     */
    fun used(namedPackage: String?, onDevice: Boolean, defaultPackage: () -> String?): String? =
        if (onDevice) null else namedPackage ?: defaultPackage()

    /** Gives the recognition service when it is established that it lacks the record permission; null if anything is uncertain (see the class comment). */
    fun missing(selfGranted: Boolean, servicePackage: String?, state: (String) -> ServiceMic, label: (String) -> String): SpeechServiceTarget? {
        if (!selfGranted || servicePackage.isNullOrBlank()) return null
        if (state(servicePackage) != ServiceMic.Missing) return null
        return SpeechServiceTarget(servicePackage, label(servicePackage))
    }

    /** Connects [missing] to the system: [namedPackage] and [onDevice] are the entry point actually used for this recognition. */
    fun missing(context: Context, namedPackage: String?, onDevice: Boolean): SpeechServiceTarget? = missing(
        selfGranted = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
        servicePackage = used(namedPackage, onDevice) { defaultService(context)?.packageName },
        state = { state(context, it) },
        label = { label(context, it) },
    )

    /** The default recognition service set by the system; null if not set or unreadable. */
    fun defaultService(context: Context): ComponentName? = try {
        Settings.Secure.getString(context.contentResolver, DEFAULT_SERVICE)?.takeIf { it.isNotBlank() }?.let(ComponentName::unflattenFromString)
            // When Mika is the default digital assistant the default is its own placeholder service: what's actually used this time is another named one, so if unrecognizable, draw no conclusion
            ?.takeIf { it.packageName != context.packageName }
    } catch (_: Exception) {
        null
    }

    fun state(context: Context, packageName: String): ServiceMic = try {
        val info = context.packageManager.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)
        of(info.requestedPermissions, info.requestedPermissionsFlags)
    } catch (_: Exception) {
        ServiceMic.Unknown
    }

    /** This app's name in the system (chosen by the other app itself, shown only as plain text, truncated); falls back to the package name. */
    fun label(context: Context, packageName: String): String = try {
        val pm = context.packageManager
        clean(pm.getApplicationInfo(packageName, 0).loadLabel(pm).toString()).ifEmpty { packageName }
    } catch (_: Exception) {
        packageName
    }

    internal fun clean(label: String): String = label.replace(Regex("\\s+"), " ").trim().take(LABEL_MAX)
}
