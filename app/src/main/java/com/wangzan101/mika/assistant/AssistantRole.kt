// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.assistant

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.wangzan101.mika.cap.phone.PhoneServices
import com.wangzan101.mika.core.device.shell.BuiltinShellStatus

/**
 * Whether Mika is Android's default digital assistant (the system's "assistant" role), and where to set it. Regular apps can't request this role themselves;
 * only the user can choose it in system settings. When the built-in helper (shell identity) is connected it can set it in one step for the user, with the same system command as the user choosing in settings.
 */
object AssistantRole {
    fun held(context: Context): Boolean = runCatching {
        context.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT)
    }.getOrDefault(false)

    /**
     * The system page for choosing the default digital assistant: first "Assist & voice input", otherwise "Default apps", and the settings home when neither exists.
     * Vendors put this item in different places; open whichever page can be opened.
     */
    fun settingsIntent(context: Context): Intent = listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, Settings.ACTION_SETTINGS)
        .map { Intent(it).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        .first { it.resolveActivity(context.packageManager) != null || it.action == Settings.ACTION_SETTINGS }

    /** The built-in helper is connected right now and can set it for the user. */
    fun shellReady(context: Context): Boolean = PhoneServices.of(context).shellControl.status.value == BuiltinShellStatus.Running

    fun command(packageName: String) = "cmd role add-role-holder ${RoleManager.ROLE_ASSISTANT} $packageName"

    /** Sets Mika as the default digital assistant through the built-in helper; returns whether it was set. */
    suspend fun setByShell(context: Context): Boolean {
        runCatching { PhoneServices.of(context).shellManager.commandRunner.exec(command(context.packageName)) }
        return held(context)
    }
}
