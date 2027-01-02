// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.assist

import android.Manifest
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import io.github.ljlies.innerspeech.MainActivity
import io.github.ljlies.innerspeech.R
import io.github.ljlies.innerspeech.ai.Model
import io.github.ljlies.innerspeech.record.RecordingService
import io.github.ljlies.innerspeech.record.RecordingState
import io.github.ljlies.innerspeech.ui.InnerSpeechTheme
import io.github.ljlies.innerspeech.voice.Speaker
import kotlinx.coroutines.launch

/**
 * The assistant (docs/design.md, "The assistant"): what the system opens when the user calls
 * for the assistant (holding home or power, the corner swipe, a headset button). It listens at
 * once, and takes a note or a request ([AssistScreen]). Disabled until turned on in Settings
 * ([Assistant]).
 *
 * On the lock screen it shows over it, so notes can be taken; a request asks to unlock before
 * anything from the notes is shown or read aloud.
 */
class AssistActivity : AppCompatActivity() {
    private val micRefused = mutableStateOf(false)

    private val askMic = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.RECORD_AUDIO] == true) RecordingService.start(this, assistant = true) else micRefused.value = true
    }

    /** Android is asking whether the camera may be used: a question mustn't end meanwhile. */
    private val asking = mutableStateOf(false)
    private val looking = mutableStateOf(false)
    private val locked = mutableStateOf(false)

    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        asking.value = false
        looking.value = granted
        if (!granted) Toast.makeText(this, R.string.look_camera_refused, Toast.LENGTH_LONG).show()
    }

    private val cameraAllowed get() = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    /** Looks through the camera, or stops; the listening goes on. */
    private fun camera(on: Boolean) {
        if (!on || cameraAllowed) {
            looking.value = on
        } else {
            asking.value = true
            askCamera.launch(Manifest.permission.CAMERA)
        }
    }

    private val hasCamera by lazy { packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }

    override fun onResume() {
        super.onResume()
        locked.value = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // The models' installed state: without it, a fresh process thinks there's no writing
        // model, and a question is only searched for, not answered
        Model.refreshAll(this)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }
        setContent {
            InnerSpeechTheme {
                AssistScreen(
                    micRefused = micRefused.value,
                    unlock = ::unlock,
                    onOpenNote = ::openNote,
                    onSaved = {
                        Toast.makeText(this, R.string.assist_saved, Toast.LENGTH_SHORT).show()
                        finish()
                    },
                    onClose = ::finish,
                    // Android can't ask over the lock screen
                    onCamera = if (!hasCamera || locked.value && !cameraAllowed) null else ::camera,
                    live = looking.value,
                    away = asking.value,
                )
            }
        }
        if (savedInstanceState == null) listen()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Called again while open: listen again if it was done
        listen()
    }

    private fun listen() {
        if (RecordingService.state.value.phase != RecordingState.Phase.IDLE) return
        if (RecordingService.state.value.request != null) return
        looking.value = false
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            RecordingService.start(this, assistant = true)
        } else {
            // With the microphone, the notifications: a note's to-dos and reminders are told in one,
            // since the assistant doesn't show the note (optional, as in the app)
            val notifications = Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            askMic.launch(
                if (notifications) arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
                else arrayOf(Manifest.permission.RECORD_AUDIO),
            )
        }
    }

    /** Runs [then] once the phone is unlocked (at once if it isn't locked); [failed] if not. */
    private fun unlock(then: () -> Unit, failed: () -> Unit) {
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard == null || !keyguard.isKeyguardLocked) {
            then()
            return
        }
        keyguard.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = then()
                override fun onDismissCancelled() = failed()
                override fun onDismissError() = failed()
            },
        )
    }

    private fun openNote(id: Long) {
        unlock({
            startActivity(
                Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_NOTE)
                    .putExtra(MainActivity.EXTRA_NOTE, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            finish()
        }, {})
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) {
            Speaker.stop()
            Look.set(null)
            // A request not saved as a note: its recording goes
            RecordingService.state.value.request?.drop()
            RecordingService.clearRequest()
        }
    }
}
