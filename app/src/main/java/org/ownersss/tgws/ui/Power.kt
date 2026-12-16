package org.ownersss.tgws.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.ownersss.tgws.Actions
import org.ownersss.tgws.AppState
import org.ownersss.tgws.Status
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

private const val START_SHAPE = .46f
private const val START_NANOS = 1_150_000_000L
private val Pop = CubicBezierEasing(.22f, 1.42f, .34f, 1f)
private val Ease = CubicBezierEasing(.25f, .1f, .25f, 1f)

// Frame-clock animations must also respect Android's "Remove animations".
@Composable
private fun motionScale(enabled: Boolean): Float {
    val context = rememberCoroutineScope().coroutineContext
    return if (enabled) context[MotionDurationScale]?.scaleFactor ?: 1f else 0f
}

/** Keep the three visual steps even when the service binds in a single frame.
 * The delay belongs only to the home screen and never gates a service command. */
@Composable
internal fun rememberDisplayedStatus(status: Status, motion: Boolean): Status {
    val scale = motionScale(motion)
    var ready by remember { mutableStateOf(status == Status.RUNNING || status == Status.OFFLINE) }
    var began by remember { mutableLongStateOf(0L) }
    LaunchedEffect(status, scale) {
        when {
            scale == 0f || status == Status.OFFLINE -> {
                ready = true
                began = 0L
            }
            status == Status.STARTING -> {
                ready = false
                began = withFrameNanos { it }
            }
            status == Status.RUNNING -> {
                if (!ready) {
                    if (began == 0L) began = withFrameNanos { it }
                    val duration = (START_NANOS * scale).toLong()
                    while (withFrameNanos { it } - began < duration) Unit
                    ready = true
                    began = 0L
                }
            }
            else -> {
                ready = false
                began = 0L
            }
        }
    }
    return if (scale > 0f && !ready && status == Status.RUNNING) Status.STARTING else status
}

@Composable
internal fun PowerButton(state: AppState, actions: Actions, diameter: Dp) {
    val durationScale = motionScale(state.motion)
    val motion = durationScale > 0f
    val active = state.status == Status.RUNNING || state.status == Status.OFFLINE
    val starting = state.status == Status.STARTING
    val stopping = state.status == Status.STOPPING
    val enabled = !starting && !stopping && (active || state.secret.isNotBlank())
    val text = when {
        stopping -> "Остановка…"
        starting -> "Запуск…"
        active -> "Остановить"
        else -> "Запустить"
    }
    val shape = if (active) 1f else if (starting) START_SHAPE else 0f
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val hovered by source.collectIsHoveredAsState()
    val pressScale = animateFloatAsState(
        if (motion && enabled && pressed) .955f else 1f,
        if (motion) tween(if (pressed) 90 else 320, easing = Pop) else snap(),
        label = "Power press"
    )
    val surfaceScale = animateFloatAsState(
        when {
            !enabled || !motion -> 1f
            pressed -> .95f
            hovered -> 1.022f
            else -> 1f
        },
        if (motion) tween(420, easing = Pop) else snap(),
        label = "Power surface scale"
    )
    val colors = MaterialTheme.colorScheme
    val tint = colors.onPrimary
    val fontScale = LocalDensity.current.fontScale
    val labelSize = minOf(if (diameter < 170.dp) 16f else 17f, diameter.value * .116f / fontScale)
    Box(
        Modifier.size(diameter).graphicsLayer {
            val factor = if (motion) pressScale.value else 1f
            scaleX = factor
            scaleY = factor
            alpha = if (!enabled && !starting && !stopping) .5f else 1f
        }.clickable(
            interactionSource = source, indication = null, role = Role.Button, enabled = enabled,
            onClick = if (active) actions.stop else actions.start
        ),
        contentAlignment = Alignment.Center
    ) {
        PowerSurface(shape, durationScale, colors.primary, surfaceScale)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            PowerGlyph(starting, durationScale, tint, (diameter * .306f).coerceIn(46.dp, 59.dp))
            Spacer(Modifier.height(10.dp))
            AnimatedContent(
                targetState = text, contentAlignment = Alignment.Center,
                transitionSpec = {
                    val transform = if (motion) {
                        (fadeIn(tween(200, 100, Ease)) + slideInVertically(tween(380, 100, Pop)) { it / 4 }) togetherWith
                            (fadeOut(tween(140, easing = Ease)) + slideOutVertically(tween(250, easing = Ease)) { it / 4 })
                    } else fadeIn(snap()) togetherWith fadeOut(snap())
                    transform.using(null)
                },
                label = "Power action"
            ) {
                Text(it, color = tint, maxLines = 1, fontSize = labelSize.sp, lineHeight = (labelSize * 1.35f).sp,
                    fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp)
            }
        }
    }
}

// Same polar contours as the approved mockup. Cache both ends so the transition
// only interpolates points. Steady rotation is applied to the cached layer.
private object Contours {
    const val count = 240
    val x = FloatArray(count)
    val y = FloatArray(count)
    val square = FloatArray(count)
    val toothX = FloatArray(count)
    val toothY = FloatArray(count)
    init {
        repeat(count) { i ->
            val angle = 2 * PI * i / count
            val c = cos(angle)
            val s = sin(angle)
            x[i] = c.toFloat()
            y[i] = s.toFloat()
            square[i] = (86 / sqrt(sqrt(c*c*c*c + s*s*s*s))).toFloat()
            toothX[i] = (4.8 * cos(12 * angle)).toFloat()
            toothY[i] = (4.8 * sin(12 * angle)).toFloat()
        }
    }
}

private val Morph = Easing { progress ->
    val t = .68 * progress
    (1 - exp(-10*t) * (cos(12*t) + 10.0/12 * sin(12*t))).toFloat()
}

// Keep the last angle for the return transition. Using the infinite-animation
// clock also lets Compose tests advance finite transitions to idle.
@Composable
private fun rotationAngle(running: Boolean, durationScale: Float, periodMs: Int): State<Float> {
    val angle = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(running, durationScale) {
        if (durationScale == 0f) angle.floatValue = 0f
        if (!running || durationScale == 0f) return@LaunchedEffect
        val period = (periodMs * 1_000_000.0 * durationScale).toLong().coerceAtLeast(1)
        angle.floatValue = 0f
        val start = withInfiniteAnimationFrameNanos { it }
        while (true) {
            val elapsed = withInfiniteAnimationFrameNanos { it } - start
            angle.floatValue = (elapsed % period) * 360f / period
        }
    }
    return angle
}

@Composable
private fun PowerSurface(target: Float, durationScale: Float, color: Color, surfaceScale: State<Float>) {
    val phase by animateFloatAsState(target, if (durationScale > 0f) tween(680, easing = Morph) else snap(),
        visibilityThreshold = .00001f, label = "Power contour")
    val spinning = target == 1f
    val rotation by rotationAngle(spinning, durationScale, 36_000)
    val path = remember { Path() }
    Canvas(Modifier.fillMaxSize().graphicsLayer {
        rotationZ = if (spinning) rotation else 0f
        scaleX = surfaceScale.value
        scaleY = surfaceScale.value
    }) {
        val p = phase
        val unit = size.minDimension / 200f
        // On stop the teeth keep their angle while the square remains upright.
        val offset = if (target == 0f) rotation * PI / 15 else 0.0
        val c = cos(offset).toFloat()
        val s = sin(offset).toFloat()
        path.reset()
        with(Contours) {
            repeat(count) { i ->
                val gear = 94f + toothX[i] * c + toothY[i] * s
                val r = (square[i] + (gear - square[i]) * p) * unit
                val px = center.x + x[i] * r
                val py = center.y + y[i] * r
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
        }
        path.close()
        drawPath(path, color)
    }
}

@Composable
private fun PowerGlyph(busy: Boolean, durationScale: Float, color: Color, diameter: Dp) {
    val target = if (busy) 1f else 0f
    val mix by animateFloatAsState(target, if (durationScale > 0f) tween(200, easing = Ease) else snap(),
        label = "Power icon opacity")
    val zoom by animateFloatAsState(target, if (durationScale > 0f) tween(400, easing = Pop) else snap(),
        label = "Power icon zoom")
    val angle by rotationAngle(busy, durationScale, 880)
    Canvas(Modifier.size(diameter)) {
        val unit = size.minDimension / 24f
        val f = mix
        val stroke = Stroke(width = 2.3f * unit, cap = StrokeCap.Round)
        if (f < 1f) scale(1f - .52f*zoom) {
            drawLine(color, Offset(12f*unit, 2.4f*unit), Offset(12f*unit, 11.6f*unit),
                strokeWidth = stroke.width, cap = StrokeCap.Round, alpha = 1f-f)
            drawArc(color, 229.37f, -278.74f, false, Offset(3.4f*unit, 3.63f*unit),
                Size(17.2f*unit, 17.2f*unit), alpha = 1f-f, style = stroke)
        }
        if (f > 0f) rotate(angle) {
            scale(.45f + .55f*zoom) {
                drawArc(color, -90f, 250.5f, false, Offset(3f*unit, 3f*unit),
                    Size(18f*unit, 18f*unit), alpha = f, style = stroke)
            }
        }
    }
}
