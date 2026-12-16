package org.ownersss.tgws.ui

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import org.ownersss.tgws.AppState
import org.ownersss.tgws.Status
import java.util.Locale

private const val POINTS = 11
private val zeroes = List(POINTS) { 0f }
private data class Rates(val down: List<Float> = zeroes, val up: List<Float> = zeroes)

// Only sample visible sessions. When returning from Telegram the new point represents
// the average over the elapsed interval, without attributing the entire gap to a second.
@Composable
private fun rememberRates(state: AppState, active: Boolean): Rates {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val current by rememberUpdatedState(state)
    var rates by remember(state.startedAt) { mutableStateOf(Rates()) }
    LaunchedEffect(lifecycle, state.startedAt, active) {
        if (!active) return@LaunchedEffect
        var lastTime = state.startedAt.takeIf { it > 0L } ?: SystemClock.elapsedRealtime()
        var received = 0L
        var sent = 0L
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val now = SystemClock.elapsedRealtime()
                val seconds = (now - lastTime).coerceAtLeast(1_000L) / 1000f
                val incoming = current.received
                val outgoing = current.sent
                rates = Rates(
                    rates.down.drop(1) + (incoming - received).coerceAtLeast(0L) / seconds,
                    rates.up.drop(1) + (outgoing - sent).coerceAtLeast(0L) / seconds
                )
                received = incoming
                sent = outgoing
                lastTime = now
                delay(1_000)
            }
        }
    }
    return rates
}

@Composable
internal fun TrafficCards(state: AppState) {
    val active = state.status == Status.RUNNING || state.status == Status.OFFLINE
    val rates = rememberRates(state, active)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // The parent has already applied the two 5% gutters, capped at 20 dp each.
        val width = minOf(maxWidth / .9f, maxWidth + 40.dp)
        Row(
            Modifier.fillMaxWidth().height((width * .29f).coerceIn(100.dp, 114.dp)),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            TrafficCard(width, true, active, if (active) state.received else 0L, rates.down)
            TrafficCard(width, false, active, if (active) state.sent else 0L, rates.up)
        }
    }
}

@Composable
private fun RowScope.TrafficCard(
    width: Dp, down: Boolean, active: Boolean, bytes: Long, samples: List<Float>
) {
    val colors = MaterialTheme.colorScheme
    val tint by animateColorAsState(
        when {
            !active -> colors.onSurfaceVariant
            down -> colors.onPrimaryContainer
            else -> colors.onTertiaryContainer
        }, tween(220), label = "Traffic label"
    )
    val background by animateColorAsState(
        when {
            !active -> colors.surfaceContainer
            down -> colors.primaryContainer
            else -> colors.tertiaryContainer
        }, tween(220), label = "Traffic surface"
    )
    val start = if (down) 28.dp else 6.dp
    val end = if (down) 6.dp else 28.dp
    val compact = width < 346.dp
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val size = (width.value * .078f).coerceIn(25f, 31f)
    val amount = remember(bytes) { formatBytes(bytes) }
    Box(
        Modifier.weight(1f).fillMaxHeight()
            .clip(RoundedCornerShape(start, end, end, start)).background(background)
    ) {
        Column(Modifier.padding(start = (width * .047f).coerceIn(12.dp, 18.dp), top = 16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Canvas(Modifier.size(18.dp)) {
                    val unit = this.size.width / 24f
                    rotate(if (down) 0f else 180f) {
                        val corner = Offset(unit * 6f, unit * 18f)
                        val stroke = unit * 2.35f
                        drawLine(tint, corner, Offset(18 * unit, 6 * unit), stroke, StrokeCap.Round)
                        drawLine(tint, corner, Offset(6 * unit, 7 * unit), stroke, StrokeCap.Round)
                        drawLine(tint, corner, Offset(17 * unit, 18 * unit), stroke, StrokeCap.Round)
                    }
                }
                Text(
                    if (down) "Получено" else "Отправлено", color = tint,
                    fontWeight = FontWeight.Medium, fontSize = ((if (compact) 13f else 14f) / scale).sp,
                    lineHeight = (20f / scale).sp, letterSpacing = 0.sp
                )
            }
            Text(
                buildAnnotatedString {
                    append(amount.first)
                    withStyle(SpanStyle(
                        fontSize = (17f / scale).sp, fontWeight = FontWeight.Medium,
                        letterSpacing = (-.3).sp
                    )) { append(" " + amount.second) }
                },
                Modifier.padding(top = 4.dp), color = colors.onSurface, fontWeight = FontWeight.SemiBold,
                fontSize = (size / scale).sp, lineHeight = (size * 1.18f / scale).sp,
                letterSpacing = (-.75).sp, maxLines = 1
            )
        }
        TrafficGraph(active, samples, tint, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun TrafficGraph(visible: Boolean, samples: List<Float>, tint: Color, modifier: Modifier) {
    val opacity = animateFloatAsState(if (visible) 1f else 0f, tween(250), label = "Graph visibility")
    val slide = animateFloatAsState(
        if (visible) 0f else 15f,
        tween(450, easing = CubicBezierEasing(.22f, 1.42f, .34f, 1f)), label = "Graph offset"
    )
    Canvas(modifier.fillMaxWidth().fillMaxHeight(.29f).graphicsLayer {
        alpha = opacity.value
        translationY = slide.value.dp.toPx()
    }) {
        val peak = samples.max().coerceAtLeast(1f)
        fun y(index: Int) = size.height * (.795f - .65f * samples[index] / peak)
        val step = size.width / samples.lastIndex
        val path = Path().apply {
            moveTo(0f, y(0))
            for (i in 1..samples.lastIndex) {
                val mid = (i - .5f) * step
                cubicTo(mid, y(i - 1), mid, y(i), i * step, y(i))
            }
        }
        drawPath(path, tint, alpha = .83f, style = Stroke(width = 2.2.dp.toPx()))
        path.lineTo(size.width, size.height)
        path.lineTo(0f, size.height)
        path.close()
        drawPath(path, tint, alpha = .13f)
    }
}

private fun formatBytes(bytes: Long): Pair<String, String> {
    if (bytes < 1024) return bytes.toString() to "Б"
    var value = bytes.toDouble()
    val units = listOf("КБ", "МБ", "ГБ", "ТБ", "ПБ", "ЭБ")
    for (unit in units) {
        value /= 1024
        if (value < 1024) return String.format(Locale.ROOT, "%.1f", value).replace('.', ',') to unit
    }
    return bytes.toString() to "Б"
}
