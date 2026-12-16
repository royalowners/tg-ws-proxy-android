package org.ownersss.tgws.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.ownersss.tgws.Actions
import org.ownersss.tgws.AppState
import org.ownersss.tgws.Status
import java.util.Locale

@Composable
internal fun Home(state: AppState, actions: Actions) {
    val shown = rememberDisplayedStatus(state.status, state.motion)
    val visible = if (shown == state.status) state else state.copy(status = shown)
    val title = when (shown) {
        Status.STOPPED -> "Прокси выключен"
        Status.STARTING -> "Запуск прокси…"
        Status.RUNNING -> "Прокси включён"
        Status.OFFLINE -> "Ожидание сети"
        Status.STOPPING -> "Остановка прокси…"
        Status.ERROR -> "Ошибка запуска"
    }
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxHeight < 515.dp
        val pad = (maxWidth * .05f).coerceIn(14.dp, 20.dp)
        val gap = if (compact) 12.dp else (maxWidth * .07f).coerceIn(22.dp, 30.dp)
        val fullSize = (maxWidth * .49f).coerceIn(157.dp, 194.dp)
        val diameter = if (compact) (maxHeight - 292.dp).coerceIn(142.dp, fullSize) else fullSize
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = maxHeight)
            .padding(start = pad, end = pad, bottom = if (compact) 12.dp else 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.weight(1f))
            Spacer(Modifier.height(if (compact) 6.dp else 17.dp))
            Text(title, style = MaterialTheme.typography.headlineLarge, textAlign = TextAlign.Center,
                color = if (shown == Status.ERROR) colors.error else colors.onSurface)
            Spacer(Modifier.height(7.dp))
            Endpoint(visible, actions.restart)
            if (shown == Status.ERROR && !state.error.isNullOrBlank()) {
                Text(state.error, color = colors.error, textAlign = TextAlign.Center)
            }
            Spacer(Modifier.height(gap))
            PowerButton(visible, actions, diameter)
            Spacer(Modifier.height(if (compact) 15.dp else 30.dp))
            Spacer(Modifier.weight(1f))
            TrafficCards(visible)
            Spacer(Modifier.height(if (compact) 10.dp else 14.dp))
            TelegramActions(visible, actions.openTelegram)
        }
    }
}

@Composable
private fun Endpoint(state: AppState, restart: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val address = "127.0.0.1:${state.port}"
    val active = state.status == Status.RUNNING || state.status == Status.OFFLINE
    var details by remember(active) { mutableStateOf(false) }
    val modifier = if (active) Modifier.clickable(role = Role.Button, onClickLabel = "Сведения о подключении") {
        details = true
    } else Modifier
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(address, fontSize = 15.sp, lineHeight = 22.sp, letterSpacing = 0.sp, color = colors.onSurfaceVariant)
        if (active) {
            Spacer(Modifier.size(4.dp).background(colors.onSurfaceVariant, CircleShape))
            Uptime(state.startedAt)
        }
    }
    if (details) {
        val message = when {
            state.status == Status.OFFLINE -> "Ожидание сети"
            state.received > 0L -> "Ответ от Telegram получен"
            state.sent > 0L -> "Ждём ответа от Telegram"
            else -> "Откройте Telegram и подтвердите подключение"
        }
        AlertDialog(onDismissRequest = { details = false }, title = { Text("Подключение") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("$address · ${state.mode}")
                    Text(message)
                }
            },
            confirmButton = { TextButton({ details = false; restart() }) { Text("Перезапустить") } },
            dismissButton = { TextButton({ details = false }) { Text("Закрыть") } })
    }
}

@Composable
private fun Uptime(started: Long) {
    var seconds by remember(started) { mutableLongStateOf(0) }
    LaunchedEffect(started) {
        while (started > 0) {
            val elapsed = (SystemClock.elapsedRealtime() - started).coerceAtLeast(0)
            seconds = elapsed / 1000
            delay(1000 - elapsed % 1000)
        }
    }
    Text(String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60),
        fontSize = 15.sp, lineHeight = 22.sp, letterSpacing = 0.sp, fontWeight = FontWeight(550),
        color = MaterialTheme.colorScheme.onPrimaryContainer)
}

@Composable
private fun TelegramActions(state: AppState, open: () -> Unit) {
    val context = LocalContext.current
    val notify = LocalNotice.current
    val link = state.link
    val enabled = state.status == Status.RUNNING && link.isNotBlank()
    val colors = MaterialTheme.colorScheme
    val background by animateColorAsState(if (enabled) colors.secondaryContainer else colors.surfaceContainerHigh,
        tween(200), label = "Action background")
    val tint by animateColorAsState(if (enabled) colors.onSecondaryContainer
        else lerp(colors.surfaceContainerHigh, colors.onSurfaceVariant, .6f), tween(200), label = "Action label")
    val buttonColors = ButtonDefaults.buttonColors(background, tint, background, tint)
    val plane = remember { PathParser().parsePathString(
        "M21.98 3.65c-.46-.41-1.17-.33-2.2.07L2.41 10.46c-1.33.54-1.32 1.26-.16 1.63l4.48 1.4 10.43-6.57c.47-.28.92-.12.56.21l-8.45 7.72-.33 4.49c.46 0 .66-.2.91-.44l2.2-2.12 4.56 3.36c.84.47 1.45.23 1.66-.77l3.72-14.28c.13-.6.19-1.11-.01-1.44Z"
    ).toPath() }
    val copy = remember { PathParser().parsePathString(
        "M10.2 3h7.6Q20 3 20 5.2v9.6Q20 17 17.8 17h-7.6Q8 17 8 14.8V5.2Q8 3 10.2 3ZM4 7v12c0 1.2.8 2 2 2h10"
    ).toPath() }
    val openSource = remember { MutableInteractionSource() }
    val copySource = remember { MutableInteractionSource() }
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Button(open, Modifier.weight(1f).heightIn(min = 56.dp).pressScale(openSource),
            enabled = enabled, interactionSource = openSource, colors = buttonColors,
            shape = RoundedCornerShape(30.dp, 7.dp, 7.dp, 30.dp), contentPadding = PaddingValues(8.dp)) {
            Canvas(Modifier.size(21.dp)) {
                scale(size.width / 24f, pivot = Offset.Zero) { drawPath(plane, tint) }
            }
            Spacer(Modifier.width(8.dp))
            Text("Открыть Telegram", fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                lineHeight = 21.sp, letterSpacing = 0.sp, textAlign = TextAlign.Center)
        }
        Button({
            val clip = ClipData.newPlainText("TG WS Proxy", link)
            clip.description.extras = PersistableBundle().apply {
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
            if (Build.VERSION.SDK_INT < 33)
                notify("Ссылка скопирована")
        }, Modifier.width(62.dp).fillMaxHeight().pressScale(copySource),
            enabled = enabled, interactionSource = copySource, colors = buttonColors,
            shape = RoundedCornerShape(7.dp, 30.dp, 30.dp, 7.dp), contentPadding = PaddingValues(end = 3.dp)) {
            Canvas(Modifier.size(21.dp).semantics { contentDescription = "Скопировать ссылку" }) {
                scale(size.width / 24f, pivot = Offset.Zero) {
                    drawPath(copy, tint, style = Stroke(1.9f, cap = StrokeCap.Round))
                }
            }
        }
    }
}
