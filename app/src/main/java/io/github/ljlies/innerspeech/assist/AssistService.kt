// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.assist

import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.util.Log
import androidx.annotation.RequiresApi
import io.github.ljlies.innerspeech.record.RecordingService

/**
 * The assistant as Android 12 and newer call it: the only way to be given what is on the screen
 * (docs/design.md, "Pointing at things"). It only collects that, and opens [AssistActivity] with it.
 */
class AssistService : VoiceInteractionService()

@RequiresApi(Assistant.SEES_FROM)
class AssistSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = AssistSession(this)
}

@RequiresApi(Assistant.SEES_FROM)
private class AssistSession(private val service: AssistSessionService) : VoiceInteractionSession(service) {
    private val main = Handler(Looper.getMainLooper())
    private val open = Runnable { open() }
    private var opened = true
    private var state: AssistState? = null
    private var screenshot: Bitmap? = null
    private var gotState = false
    private var gotScreenshot = false

    override fun onCreate() {
        super.onCreate()
        // No window of its own: the activity is the assistant
        setUiEnabled(false)
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        opened = false
        state = null
        screenshot = null
        // What wasn't asked for doesn't come
        gotState = showFlags and SHOW_WITH_ASSIST == 0
        gotScreenshot = showFlags and SHOW_WITH_SCREENSHOT == 0
        main.removeCallbacks(open)
        main.postDelayed(open, WAIT_MS)
        ready()
    }

    /** Once for each app on the screen; with the phone locked or not allowed, with nothing in it. */
    override fun onHandleAssist(state: AssistState) {
        if (this.state == null || state.isFocused) this.state = state
        gotState = true
        ready()
    }

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        this.screenshot = screenshot
        gotScreenshot = true
        ready()
    }

    private fun ready() {
        if (gotState && gotScreenshot) open()
    }

    /** Not before the screenshot is taken, or the assistant would be in it. */
    private fun open() {
        if (opened) return
        opened = true
        main.removeCallbacks(open)
        Look.called(runCatching { glimpse() }.onFailure { Log.w(TAG, "Couldn't read the screen", it) }.getOrNull(), RecordingService.state.value)
        service.startActivity(Intent(service, AssistActivity::class.java).setAction(Intent.ACTION_ASSIST).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        state = null
        screenshot = null
        hide()
    }

    private fun glimpse(): Glimpse? {
        // In memory the screenshot may be a hardware bitmap, which can't be cut
        val picture = screenshot?.let { if (it.config == Bitmap.Config.HARDWARE) it.copy(Bitmap.Config.ARGB_8888, false) else it }
        val structure = state?.assistStructure
        val own = structure?.activityComponent?.packageName == service.packageName
        // Over the app itself there is nothing to point at that it doesn't know already
        if (own) return null
        val metrics = service.resources.displayMetrics
        val pieces = structure?.let { ScreenReader.read(it, picture?.width ?: metrics.widthPixels, picture?.height ?: metrics.heightPixels) }.orEmpty()
        if (picture == null && pieces.isEmpty()) return null
        val app = structure?.activityComponent?.packageName?.let { name ->
            // Android may hide the app from this one: then it stays without a name
            runCatching { service.packageManager.run { getApplicationLabel(getApplicationInfo(name, 0)).toString() } }.getOrNull()
        }.orEmpty()
        val title = structure?.takeIf { it.windowNodeCount > 0 }?.getWindowNodeAt(0)?.title?.toString().orEmpty().takeIf { '/' !in it }.orEmpty()
        return Glimpse(picture, pieces, app, title, state?.assistContent?.webUri?.toString().orEmpty())
    }

    override fun onDestroy() {
        main.removeCallbacks(open)
        super.onDestroy()
    }

    private companion object {
        const val TAG = "AssistSession"

        /** An app that is slow to say what it shows doesn't hold up the listening longer than this. */
        const val WAIT_MS = 700L
    }
}

/**
 * Android wants an assistant to name a speech recognition service of its own. Inner Speech has none to
 * offer, so this one stays disabled, out of every list of them (docs/research.md §9).
 */
class NoRecognition : RecognitionService() {
    override fun onStartListening(intent: Intent?, callback: Callback?) {
        runCatching { callback?.error(android.speech.SpeechRecognizer.ERROR_CLIENT) }
    }

    override fun onCancel(callback: Callback?) = Unit
    override fun onStopListening(callback: Callback?) = Unit
}
