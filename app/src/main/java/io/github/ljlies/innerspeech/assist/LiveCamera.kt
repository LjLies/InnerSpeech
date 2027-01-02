// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.assist

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Size
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.LifecycleOwner
import io.github.ljlies.innerspeech.R
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.Executors

/** The camera while the assistant looks through it: what it shows, and the pictures to choose from. */
class LiveCamera {
    internal val view = MutableStateFlow<SurfaceRequest?>(null)
    private val frames = Frames<Bitmap>()
    private var lastAt = 0L

    /** Runs the camera until cancelled. Throws if the phone has none, or it can't be had. */
    suspend fun run(context: Context, owner: LifecycleOwner) {
        val provider = ProcessCameraProvider.awaitInstance(context)
        val work = Executors.newSingleThreadExecutor()
        // The view and the pictures are of the same shape: what is seen is what is taken
        fun sized(size: Size) = ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(ResolutionStrategy(size, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()
        val preview = Preview.Builder().setResolutionSelector(sized(Size(1280, 960))).build()
        preview.setSurfaceProvider { view.value = it }
        val analysis = ImageAnalysis.Builder().setResolutionSelector(sized(Size(1280, 960)))
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        analysis.setAnalyzer(work) { it.use(::look) }
        try {
            val camera = if (provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
            provider.bindToLifecycle(owner, camera, preview, analysis)
            awaitCancellation()
        } finally {
            provider.unbind(preview, analysis)
            analysis.clearAnalyzer()
            work.shutdown()
            view.value = null
            frames.clear()
        }
    }

    private fun look(image: ImageProxy) {
        val now = SystemClock.elapsedRealtime()
        // More wouldn't be any sharper, only warmer
        if (now - lastAt < EVERY_MS) return
        lastAt = now
        val y = image.planes[0]
        frames.add(now, Frames.sharpness(y.buffer, image.width, image.height, y.rowStride)) {
            val b = image.toBitmap()
            val turn = image.imageInfo.rotationDegrees
            if (turn == 0) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { setRotate(turn.toFloat()) }, true)
        }
    }

    /** The picture to use, the last words having been heard at [wordsAt]; null if the camera hasn't given any yet. */
    fun picture(wordsAt: Long): Bitmap? = frames.pick(SystemClock.elapsedRealtime(), wordsAt)

    fun latest(): Bitmap? = frames.latest()

    private companion object {
        const val EVERY_MS = 170L
    }
}

/** What the camera sees now; a touch keeps it as it is, to point at something in it. */
@Composable
internal fun LiveStage(camera: LiveCamera, onFreeze: () -> Unit, modifier: Modifier = Modifier) {
    val request by camera.view.collectAsState()
    val description = stringResource(R.string.look_live)
    Box(modifier, contentAlignment = Alignment.Center) {
        Box(
            Modifier.aspectRatio(3f / 4f, matchHeightConstraintsFirst = true).clip(RoundedCornerShape(20.dp)).background(Color.Black)
                .semantics { contentDescription = description }.clickable(onClickLabel = stringResource(R.string.look_freeze), onClick = onFreeze),
        ) {
            request?.let { CameraXViewfinder(it, Modifier.fillMaxSize()) }
        }
    }
}
