// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.assist

import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.service.voice.VoiceInteractionService

/**
 * Being the phone's assistant app (docs/design.md, "The assistant"): [AssistActivity] is a
 * disabled component until the user turns the assistant on, so the app isn't offered in the
 * system's list before. Android doesn't let an app ask for the assistant role: the user picks
 * it on the system's page ([openSystemPage]).
 */
object Assistant {
    /** Android 12. Before, the assistant's speech recognition service became the phone's own (docs/research.md §9). */
    const val SEES_FROM = 31

    private fun component(context: Context) = ComponentName(context, AssistActivity::class.java)
    private fun service(context: Context) = ComponentName(context, AssistService::class.java)

    /** Turned on in the app (the activity is enabled). */
    fun isOn(context: Context): Boolean =
        context.packageManager.getComponentEnabledSetting(component(context)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    fun setOn(context: Context, on: Boolean) {
        context.packageManager.setComponentEnabledSetting(
            component(context),
            if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            PackageManager.DONT_KILL_APP,
        )
        setSeeing(context, on)
    }

    /** Turned on before the assistant could see the screen: has Android offer that too. */
    fun update(context: Context) {
        if (isOn(context)) setSeeing(context, true)
    }

    private fun setSeeing(context: Context, on: Boolean) {
        if (Build.VERSION.SDK_INT < SEES_FROM) return
        context.packageManager.setComponentEnabledSetting(
            service(context),
            if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            PackageManager.DONT_KILL_APP,
        )
    }

    /**
     * Whether Android calls it in the way that shows it the screen. Not if it was chosen as the assistant
     * before that existed: Android looks again only when it's chosen anew, or the phone restarts.
     */
    fun seesScreen(context: Context): Boolean =
        Build.VERSION.SDK_INT >= SEES_FROM && VoiceInteractionService.isActiveService(context, service(context))

    /** The app is the one the system calls as its assistant. */
    fun isDefault(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 29) {
            context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
        } else {
            // Before roles: the secure setting naming the assistant's component
            Settings.Secure.getString(context.contentResolver, "assistant")?.startsWith(context.packageName + "/") == true
        }

    /** Opens the system's page where the assistant app is chosen. */
    fun openSystemPage(context: Context) {
        for (action in listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, Settings.ACTION_SETTINGS)) {
            try {
                context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: ActivityNotFoundException) {
            }
        }
    }

    /** Opens the system's text-to-speech settings (engine, voice, speed). */
    fun openSpeechSettings(context: Context): Boolean = try {
        context.startActivity(Intent("com.android.settings.TTS_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}
