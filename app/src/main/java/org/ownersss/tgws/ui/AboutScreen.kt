package org.ownersss.tgws.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowOutward
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.ownersss.tgws.Actions
import org.ownersss.tgws.AppState
import org.ownersss.tgws.BuildConfig
import org.ownersss.tgws.update.REPOSITORY_URL
import org.ownersss.tgws.update.UpdateState
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
internal fun AboutScreen(state: AppState, actions: Actions) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val padding = (maxWidth * .05f).coerceIn(14.dp, 20.dp)
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight)
                .padding(start = padding, end = padding, top = 8.dp, bottom = 16.dp)
        ) {
            Text("О проекте", style = MaterialTheme.typography.headlineLarge)
            Spacer(Modifier.height(18.dp))
            VersionCard()
            Spacer(Modifier.height(4.dp))
            UpdateCard(state.update, actions)
            Spacer(Modifier.height(18.dp))
            ProjectLink(actions.openProject)
        }
    }
}

@Composable
private fun VersionCard() {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth()
            .background(colors.primaryContainer, RoundedCornerShape(28.dp, 28.dp, 7.dp, 7.dp))
            .padding(20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f)) {
            Text("Установленная версия", color = colors.onPrimaryContainer, fontSize = 14.sp,
                lineHeight = 19.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Medium)
            Text(BuildConfig.VERSION_NAME, fontSize = 42.sp, lineHeight = 50.sp,
                letterSpacing = (-1.2).sp, fontWeight = FontWeight(650), color = colors.onPrimaryContainer)
        }
        // The contour echoes the power button, with the proxy tab's waveform inside.
        val badge = remember {
            Path().apply {
                repeat(240) { i ->
                    val a = i * PI / 120
                    val radius = 47 + 2.4 * cos(12 * a)
                    val x = (50 + radius * cos(a)).toFloat()
                    val y = (50 + radius * sin(a)).toFloat()
                    if (i == 0) moveTo(x, y) else lineTo(x, y)
                }
                close()
            }
        }
        Canvas(Modifier.size(80.dp)) {
            scale(size.width / 100f, pivot = Offset.Zero) {
                drawPath(badge, colors.primary)
                repeat(5) { i ->
                    val x = 26f + 12 * i
                    val h = when (i) { 2 -> 23f; 1, 3 -> 13f; else -> 3f }
                    drawLine(colors.onPrimary, Offset(x, 50 - h), Offset(x, 50 + h), 6f, StrokeCap.Round)
                }
            }
        }
    }
}

@Composable
private fun UpdateCard(update: UpdateState, actions: Actions) {
    val colors = MaterialTheme.colorScheme
    val checking = update == UpdateState.Checking || update is UpdateState.Downloading
    val check = remember { MutableInteractionSource() }
    Column(
        Modifier.fillMaxWidth().background(colors.surfaceContainer, RoundedCornerShape(7.dp, 7.dp, 28.dp, 28.dp))
            .animateContentSize(tween(260)).padding(14.dp)
    ) {
        AnimatedContent(
            update,
            Modifier.fillMaxWidth().padding(6.dp).semantics { liveRegion = LiveRegionMode.Polite },
            transitionSpec = {
                (fadeIn(tween(220)) + slideInVertically(tween(260)) { it / 7 }) togetherWith fadeOut(tween(110))
            },
            label = "Release status"
        ) { result ->
            val (title, detail) = when (result) {
                UpdateState.Idle -> "Обновления" to "При открытии приложение автоматически проверяет обновления на GitHub."
                UpdateState.Checking -> "Проверяем обновления…" to "Запрашиваем последний релиз на GitHub."
                UpdateState.Unavailable -> "Релиз недоступен" to
                    "На GitHub ещё нет стабильного релиза или доступ к проекту ограничен."
                UpdateState.RateLimited -> "Слишком много запросов" to
                    "GitHub временно ограничил проверку. Попробуйте позже."
                UpdateState.Invalid -> "Версия не распознана" to
                    "Не удалось определить версию релиза. Проверьте её на странице проекта."
                UpdateState.Error -> "Ошибка проверки" to
                    "Не удалось получить данные с GitHub. Проверьте подключение и повторите попытку."
                is UpdateState.Current -> "Обновлений нет" to "Последний стабильный релиз на GitHub — ${result.tag}."
                is UpdateState.Downloading -> "Скачиваем ${result.tag}" to "После проверки APK откроется установщик Android."
                is UpdateState.Available -> "Доступно обновление" to if (result.failed)
                    "Не удалось подготовить ${result.tag}. Повторите проверку или откройте релиз."
                else "На GitHub вышла версия ${result.tag}."
            }
            Column {
                Text(title, fontSize = 20.sp, lineHeight = 25.sp, letterSpacing = (-.3).sp,
                    fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(5.dp))
                Text(detail, color = colors.onSurfaceVariant, fontSize = 15.sp, lineHeight = 21.sp,
                    letterSpacing = 0.sp)
            }
        }
        Spacer(Modifier.height(12.dp))
        if (update is UpdateState.Available) {
            if (update.digest != null) {
                Button(
                    onClick = actions.downloadUpdate,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).testTag("downloadUpdate")
                ) {
                    Text("Скачать и установить", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(6.dp))
            }
            val release = remember { MutableInteractionSource() }
            Button(
                colors = ButtonDefaults.filledTonalButtonColors(),
                onClick = { actions.openRelease(update.tag) }, interactionSource = release,
                modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).testTag("openRelease").pressScale(release)
            ) {
                Text("Открыть релиз", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(8.dp))
                Icon(Icons.Rounded.ArrowOutward, null, Modifier.size(20.dp))
            }
            Spacer(Modifier.height(6.dp))
        }
        Button(
            onClick = actions.checkUpdates, enabled = !checking, interactionSource = check,
            modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).testTag("checkUpdates").pressScale(check),
            contentPadding = PaddingValues(12.dp),
            colors = if (update is UpdateState.Available) ButtonDefaults.filledTonalButtonColors()
                else ButtonDefaults.buttonColors()
        ) {
            if (checking) {
                CircularProgressIndicator(Modifier.size(20.dp), color = colors.primary, strokeWidth = 2.dp)
            } else {
                Icon(Icons.Rounded.Refresh, null, Modifier.size(22.dp))
            }
            Spacer(Modifier.width(8.dp))
            val label = when (update) {
                UpdateState.Idle -> "Проверить обновления"
                UpdateState.Checking -> "Проверка…"
                is UpdateState.Downloading -> "Загрузка…"
                else -> "Проверить снова"
            }
            Text(label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp,
                textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun ProjectLink(open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    Surface(
        onClick = open, interactionSource = source, shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth().testTag("openProject").pressScale(source),
        color = colors.surfaceContainer, contentColor = colors.onSurface
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Rounded.Code, null, Modifier.size(44.dp).background(colors.tertiaryContainer, CircleShape)
                .padding(10.dp), tint = colors.onTertiaryContainer)
            Column(Modifier.weight(1f)) {
                Text("Проект на GitHub", fontSize = 16.sp, lineHeight = 22.sp,
                    letterSpacing = 0.sp, fontWeight = FontWeight.SemiBold)
                Text(REPOSITORY_URL.removePrefix("https://github.com/"), color = colors.onSurfaceVariant,
                    fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp)
            }
            Icon(Icons.Rounded.ArrowOutward, null, tint = colors.onSurfaceVariant)
        }
    }
}
