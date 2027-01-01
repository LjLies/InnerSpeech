// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.assist

import android.graphics.Rect as AndroidRect
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.ljlies.innerspeech.R

/**
 * The screen as it was when the assistant was called, or a photo, stepping back a little to be
 * touched while speaking: a tap points at a text, a finger drawn round something at all that is in
 * it. What is pointed at stays bright and the rest dims.
 */
@Composable
internal fun LookStage(glimpse: Glimpse, pointed: Glimpse.Pointed, onPoint: (Glimpse.Pointed) -> Unit, modifier: Modifier = Modifier) {
    val picture = glimpse.picture ?: return
    val image = remember(picture) { picture.asImageBitmap() }
    val now by rememberUpdatedState(pointed)
    val point by rememberUpdatedState(onPoint)
    val line = remember(glimpse) { mutableStateListOf<Offset>() }
    // At first as large as it was, then back into its place; and the texts that can be touched show
    // themselves for a moment
    val back = remember(glimpse) { Animatable(0f) }
    val hint = remember(glimpse) { Animatable(0f) }
    LaunchedEffect(glimpse) {
        back.animateTo(1f, tween(320))
        hint.animateTo(1f, tween(250))
        hint.animateTo(0f, tween(900))
    }
    val color = MaterialTheme.colorScheme.primary
    val description = stringResource(if (glimpse.camera) R.string.look_photo else R.string.look_screen)
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val scale = minOf(w / picture.width, h / picture.height)
        val shown = IntSize((picture.width * scale).toInt().coerceAtLeast(1), (picture.height * scale).toInt().coerceAtLeast(1))
        val dp = LocalDensity.current
        val shape = RoundedCornerShape(20.dp)
        Box(
            Modifier.size(with(dp) { shown.width.toDp() }, with(dp) { shown.height.toDp() })
                .graphicsLayer { (1f + (1f - back.value) * (if (glimpse.camera) 0f else 0.35f)).let { scaleX = it; scaleY = it } }
                .clip(shape).background(Color.Black)
                .semantics {
                    contentDescription = description
                    // A screen reader can't touch a place in a picture: it offers the texts by name
                    customActions = glimpse.pieces.take(MAX_ACTIONS).mapIndexed { i, piece ->
                        CustomAccessibilityAction(piece.text.take(80)) {
                            point(Glimpse.Pointed(if (i in now.pieces) now.pieces - i else now.pieces + i))
                            true
                        }
                    }
                }
                .pointerInput(glimpse, scale) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        line.clear()
                        line += down.position
                        var drawn = false
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (!drawn && (change.position - down.position).getDistance() > viewConfiguration.touchSlop) drawn = true
                            line += change.position
                            change.consume()
                            if (!change.pressed) break
                        }
                        if (drawn) {
                            val r = AndroidRect(
                                (line.minOf { it.x } / scale).toInt(), (line.minOf { it.y } / scale).toInt(),
                                (line.maxOf { it.x } / scale).toInt(), (line.maxOf { it.y } / scale).toInt(),
                            )
                            // A stroke along a line of text marks it, as a circle does
                            val pad = (MIN_STROKE.toPx() / scale).toInt()
                            if (r.height() < pad * 2) r.inset(0, -pad / 2)
                            if (r.width() < pad * 2) r.inset(-pad / 2, 0)
                            point(glimpse.circled(r).takeIf { it.any } ?: now)
                        } else point(glimpse.tapped(now, (down.position.x / scale).toInt(), (down.position.y / scale).toInt()))
                        line.clear()
                    }
                },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                drawImage(image, dstSize = shown)
                fun rect(r: AndroidRect, grow: Float = 0f) = Rect(r.left * scale - grow, r.top * scale - grow, r.right * scale + grow, r.bottom * scale + grow)
                val round = CornerRadius(6.dp.toPx())
                if (hint.value > 0f) for (p in glimpse.pieces) {
                    val r = rect(p.at, 1.dp.toPx())
                    drawRoundRect(color.copy(alpha = 0.22f * hint.value), r.topLeft, r.size, round)
                }
                val marks = now.pieces.mapNotNull { glimpse.pieces.getOrNull(it)?.at } + listOfNotNull(now.area)
                if (marks.isNotEmpty() || now.whole) {
                    val path = Path()
                    if (now.whole) path.addRect(Rect(Offset.Zero, size))
                    // Lines close together become one shape
                    for (m in marks) path.op(path, Path().apply { addRoundRect(RoundRect(rect(m, 4.dp.toPx()), round)) }, PathOperation.Union)
                    clipPath(path, ClipOp.Difference) { drawRect(Color.Black.copy(alpha = 0.55f)) }
                    drawPath(path, color, style = Stroke(3.dp.toPx(), join = StrokeJoin.Round))
                }
                if (line.size > 1) {
                    val path = Path().apply { moveTo(line[0].x, line[0].y); line.forEach { lineTo(it.x, it.y) } }
                    drawPath(path, color, style = Stroke(5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
        }
    }
}

private val MIN_STROKE = 12.dp
private const val MAX_ACTIONS = 60
