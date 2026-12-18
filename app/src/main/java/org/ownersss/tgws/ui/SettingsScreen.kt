package org.ownersss.tgws.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import org.ownersss.tgws.Actions
import org.ownersss.tgws.AppState
import org.ownersss.tgws.Palette
import org.ownersss.tgws.ProxyMode
import org.ownersss.tgws.Status
import org.ownersss.tgws.service.bound
import org.ownersss.tgws.service.idle
import org.ownersss.tgws.service.normalizeSecret

private val bounce = CubicBezierEasing(.22f, 1.42f, .34f, 1f)

@Composable
internal fun SettingsScreen(state: AppState, actions: Actions, advanced: Boolean, showAdvanced: (Boolean) -> Unit, home: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val editable = state.idle && (state.secret.isNotEmpty() || state.status == Status.ERROR)
    var port by rememberSaveable(state.port, editable) { mutableStateOf(state.port.toString()) }
    // Keep unsaved secrets in memory only, outside the activity's saved state.
    var secret by remember(state.secret, editable) { mutableStateOf(state.secret) }
    var editSecret by remember(editable) { mutableStateOf(false) }
    val notify = LocalNotice.current
    val number = port.toIntOrNull() ?: 0
    val invalidPort = number !in 1024..65535 || port.startsWith("0")
    val invalidSecret = normalizeSecret(secret) == null

    val scroll = rememberScrollState()
    if (advanced) {
        AdvancedSettings(state, actions) { showAdvanced(false) }
        return
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val padding = (maxWidth * .05f).coerceIn(14.dp, 20.dp)
        Column(
            Modifier.fillMaxWidth().verticalScroll(scroll).heightIn(min = maxHeight)
                .padding(start = padding, end = padding, top = 8.dp, bottom = 16.dp)
        ) {
            Text("Настройки", style = MaterialTheme.typography.headlineLarge)
            Spacer(Modifier.height(14.dp))
            SectionLabel("Способ подключения")
            ModePicker(state.mode) {
                actions.setMode(it)
                if (state.bound) notify("Режим $it выбран. Откройте новую ссылку в Telegram.")
            }
            AutopilotToggle(state, actions)
            Spacer(Modifier.height(14.dp))
            SectionLabel("Локальный прокси")
            Column(
                Modifier.clip(RoundedCornerShape(24.dp)),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                SettingRow("Порт", "127.0.0.1") {
                    BasicTextField(
                        value = port,
                        onValueChange = { input ->
                            if (input.length <= 5 && input.all { it in '0'..'9' }) port = input
                        },
                        singleLine = true,
                        enabled = editable,
                        textStyle = TextStyle(
                            color = if (editable) colors.onSurface else colors.onSurfaceVariant,
                            textAlign = TextAlign.Center, fontSize = 16.sp, fontWeight = FontWeight.Medium
                        ),
                        cursorBrush = SolidColor(colors.primary),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(80.dp).testTag("port")
                            .semantics { contentDescription = "Порт" }
                            .background(if (editable) colors.surfaceContainerHigh else Color.Transparent,
                                RoundedCornerShape(12.dp)).padding(vertical = 10.dp)
                    )
                }
                SettingRow("Секрет", "•••• •••• •••• ••••", editable, { editSecret = true }) {
                    val source = remember { MutableInteractionSource() }
                    TextButton(
                        modifier = Modifier.pressScale(source),
                        interactionSource = source,
                        onClick = {
                            secret = actions.generateSecret()
                            notify("Новый секрет готов. Нажмите «Сохранить».")
                        },
                        enabled = editable,
                        contentPadding = PaddingValues(horizontal = 14.dp),
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = colors.onPrimaryContainer,
                            disabledContentColor = colors.onSurfaceVariant.copy(alpha = .5f)
                        )
                    ) { Text("Обновить", fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp) }
                }
            }
            val hint = when {
                !state.idle -> "Чтобы изменить порт или секрет, остановите прокси."
                invalidPort -> "Укажите порт от 1024 до 65535"
                editable && invalidSecret -> "Обновите секрет или введите его вручную."
                else -> "После изменения порта или секрета заново откройте ссылку в Telegram."
            }
            Text(hint, Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp),
                fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp,
                color = if (editable && (invalidPort || invalidSecret)) colors.error else colors.onSurfaceVariant)
            if (state.idle) {
                val source = remember { MutableInteractionSource() }
                Button(
                    onClick = { actions.save(number, secret); home() },
                    enabled = editable && !invalidPort && !invalidSecret,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.secondaryContainer,
                        contentColor = colors.onPrimaryContainer),
                    interactionSource = source,
                    modifier = Modifier.padding(top = 8.dp).fillMaxWidth().heightIn(min = 48.dp).pressScale(source)
                ) { Text("Сохранить", fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp) }
            }
            Box(Modifier.padding(top = 16.dp).clip(RoundedCornerShape(24.dp))) {
                DetailRow("Расширенные настройки", "CFProxy, HTTP/2 и конфигурация", Icons.Rounded.Tune) {
                    showAdvanced(true)
                }
            }
            SettingToggle("Анимация кнопки", state.motion, actions.setMotion)
            SettingToggle(
                "Автообновление", state.autoUpdate, actions.setAutoUpdate,
                if (state.autoUpdate) "Скачивать APK автоматически, в том числе через мобильную сеть."
                else "Только проверять. Скачать обновление можно в разделе «О проекте»."
            )
            Spacer(Modifier.weight(1f))
            SectionLabel("Палитра")
            PalettePicker(state.palette, actions.setPalette)
        }
    }
    if (editSecret) SecretEditor(secret, { editSecret = false }) {
        secret = it
        editSecret = false
    }
}

@Composable
private fun AutopilotToggle(state: AppState, actions: Actions) {
    val active = state.engine.autopilot
    var confirm by rememberSaveable(active, state.bound) { mutableStateOf(false) }
    SettingToggle(
        "Автопилот", active,
        { if (state.bound) confirm = true else actions.setAutopilot(it) },
        "Подбирает адреса Telegram, размер пула и буфер. Управляет разрешённым CFProxy. Результаты — в журнале.",
        interactive = (state.idle || state.bound) && (state.secret.isNotEmpty() || state.status == Status.ERROR)
    )
    if (confirm && state.bound) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(if (active) "Выключить автопилот?" else "Включить автопилот?") },
        text = { Text("Прокси перезапустится. Повторно добавлять его в Telegram не нужно.") },
        confirmButton = {
            TextButton(onClick = {
                confirm = false
                actions.setAutopilot(!active)
            }) { Text("Перезапустить") }
        },
        dismissButton = { TextButton({ confirm = false }) { Text("Отмена") } }
    )
}

@Composable
internal fun SectionLabel(label: String) {
    Text(label, Modifier.padding(start = 14.dp, bottom = 9.dp), fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp, lineHeight = 19.sp, letterSpacing = 0.sp, color = MaterialTheme.colorScheme.onPrimaryContainer)
}

@Composable
private fun SettingRow(
    title: String, subtitle: String, editable: Boolean = false, onEdit: (() -> Unit)? = null,
    trailing: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).background(colors.surfaceContainer, RoundedCornerShape(5.dp))
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        val color = colors.onPrimaryContainer
        Canvas(Modifier.size(24.dp)) {
            val stroke = 1.9.dp.toPx()
            fun line(x: Int, y: Int, x2: Int, y2: Int) = drawLine(
                color, Offset(x.dp.toPx(), y.dp.toPx()), Offset(x2.dp.toPx(), y2.dp.toPx()), stroke, StrokeCap.Round
            )
            if (onEdit == null) {
                drawRoundRect(color, Offset(2.dp.toPx(), 4.dp.toPx()), Size(20.dp.toPx(), 15.dp.toPx()),
                    CornerRadius(3.dp.toPx()), style = Stroke(stroke))
                line(7, 9, 17, 9)
                line(7, 14, 11, 14)
            } else {
                drawCircle(color, 5.dp.toPx(), Offset(7.5.dp.toPx(), center.y), style = Stroke(stroke))
                line(13, 12, 22, 12)
                line(18, 12, 18, 16)
                line(21, 12, 21, 15)
            }
        }
        val edit = if (onEdit != null && editable)
            Modifier.clickable(role = Role.Button, onClickLabel = "Изменить секрет", onClick = onEdit)
                .heightIn(min = 48.dp) else Modifier
        Column(Modifier.weight(1f).then(edit), verticalArrangement = Arrangement.Center) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium, lineHeight = 22.sp, letterSpacing = 0.sp)
            Text(subtitle, Modifier.padding(top = 2.dp), color = colors.onSurfaceVariant,
                fontSize = 14.sp, lineHeight = 19.sp, letterSpacing = 0.sp, maxLines = 1)
        }
        trailing()
    }
}

@Composable
private fun SecretEditor(initial: String, close: () -> Unit, accept: (String) -> Unit) {
    var draft by remember { mutableStateOf(initial) }
    var reveal by remember { mutableStateOf(false) }
    val normalized = normalizeSecret(draft)
    AlertDialog(
        onDismissRequest = close,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("Секрет") },
        text = {
            OutlinedTextField(
                value = draft, onValueChange = { draft = it }, singleLine = true,
                isError = normalized == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { reveal = !reveal }) {
                        if (reveal) Icon(Icons.Rounded.VisibilityOff, "Скрыть секрет")
                        else Icon(Icons.Rounded.Visibility, "Показать секрет")
                    }
                },
                supportingText = { Text("32 символа от 0 до 9 и от a до f. Допустим префикс dd.") }
            )
        },
        confirmButton = {
            TextButton(onClick = { normalized?.let(accept) }, enabled = normalized != null) { Text("Готово") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Отмена") } }
    )
}

@Composable
private fun ModePicker(current: ProxyMode, select: (ProxyMode) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        ProxyMode.entries.forEach { mode ->
            val selected = current == mode
            val progress by animateFloatAsState(if (selected) 1f else 0f, tween(350, easing = bounce), label = "Mode")
            val background by animateColorAsState(if (selected) colors.primary else colors.surfaceContainerHigh,
                tween(200), label = "Mode fill")
            val color by animateColorAsState(if (selected) colors.onPrimary else colors.onSurface,
                tween(200), label = "Mode text")
            val inner = (8 + 18 * progress).dp
            val outer = 26.dp
            val shape = if (mode == ProxyMode.DD) RoundedCornerShape(outer, inner, inner, outer)
                else RoundedCornerShape(inner, outer, outer, inner)
            val source = remember { MutableInteractionSource() }
            Row(
                Modifier.weight(1f + .16f * progress).heightIn(min = 52.dp)
                    .pressScale(source).clip(shape).background(background)
                    .selectable(selected, source, ripple(), role = Role.RadioButton,
                        onClick = { if (!selected) select(mode) }),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center
            ) {
                AnimatedVisibility(selected, enter = expandHorizontally() + fadeIn(), exit = shrinkHorizontally() + fadeOut()) {
                    Icon(Icons.Rounded.Check, null, Modifier.padding(end = 8.dp).size(20.dp), tint = color)
                }
                Text(mode.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp, color = color)
            }
        }
    }
}

@Composable
internal fun SettingToggle(
    title: String, enabled: Boolean, change: (Boolean) -> Unit, detail: String? = null, interactive: Boolean = true
) {
    val colors = MaterialTheme.colorScheme
    val position by animateFloatAsState(if (enabled) 1f else 0f, tween(280, easing = bounce), label = "Thumb offset")
    val track by animateColorAsState(if (enabled) colors.primary else colors.surfaceContainerHigh,
        tween(220), label = "Switch track")
    val thumb by animateColorAsState(if (enabled) colors.onPrimary else colors.onSurfaceVariant,
        tween(220), label = "Switch thumb")
    Row(
        Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 12.dp).heightIn(min = 48.dp)
            .alpha(if (interactive) 1f else .5f)
            .clip(RoundedCornerShape(24.dp)).toggleable(enabled, enabled = interactive, role = Role.Switch, onValueChange = change)
            .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.sp)
            if (detail != null) {
                Text(detail, color = colors.onSurfaceVariant, fontSize = 13.sp, lineHeight = 18.sp)
            }
        }
        Box(Modifier.size(48.dp, 28.dp).background(track, CircleShape).padding(4.dp)) {
            Box(Modifier.offset { IntOffset((20 * position).dp.roundToPx(), 0) }.size(20.dp).scale(.8f + position * .2f)
                .background(thumb, CircleShape))
        }
    }
}

private data class Swatch(val title: String, val left: Color, val top: Color, val bottom: Color)

private val swatches = mapOf(
    Palette.MINT to Swatch("Мята", Color(0xFF60E5B6), Color(0xFFBFB0FB), Color(0xFF128464)),
    Palette.IRIS to Swatch("Ирис", Color(0xFFBDA8FF), Color(0xFFFFAED0), Color(0xFF7656DE)),
    Palette.SKY to Swatch("Небо", Color(0xFF97C3FF), Color(0xFFF6CB74), Color(0xFF3877DB))
)

@Composable
private fun PalettePicker(current: Palette, select: (Palette) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        swatches.forEach { (palette, swatch) ->
            val selected = current == palette
            val progress by animateFloatAsState(if (selected) 1f else 0f, tween(350, easing = bounce), label = "Swatch shape")
            val alpha by animateFloatAsState(if (selected) 1f else 0f, tween(200), label = "Swatch check")
            val fill by animateColorAsState(if (selected) colors.secondaryContainer else colors.surfaceContainer,
                tween(200), label = "Swatch fill")
            val inner = (8 + 14 * progress).dp
            val outer = (24 - 2 * progress).dp
            val left = if (palette == Palette.MINT) outer else inner
            val right = if (palette == Palette.SKY) outer else inner
            val source = remember { MutableInteractionSource() }
            Column(
                Modifier.weight(1f).heightIn(min = 76.dp).pressScale(source)
                    .clip(RoundedCornerShape(left, right, right, left)).background(fill)
                    .selectable(selected, source, ripple(), role = Role.RadioButton,
                        onClick = { if (!selected) select(palette) }),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically)
            ) {
                Box(Modifier.size(34.dp).scale(1 + .06f * progress)
                    .clip(RoundedCornerShape((17 - 5 * progress).dp)).background(swatch.left),
                    contentAlignment = Alignment.Center) {
                    Canvas(Modifier.fillMaxSize()) {
                        val quarter = Size(center.x, center.y)
                        drawRect(swatch.top, Offset(center.x, 0f), quarter)
                        drawRect(swatch.bottom, center, quarter)
                    }
                    Icon(Icons.Rounded.Check, null,
                        Modifier.alpha(alpha).size(20.dp).background(colors.primary, CircleShape).padding(2.dp),
                        tint = colors.onPrimary)
                }
                Text(swatch.title, fontSize = 14.sp, lineHeight = 19.sp, letterSpacing = 0.sp,
                    color = if (selected) colors.onSecondaryContainer else colors.onSurface,
                    fontWeight = if (selected) FontWeight(650) else FontWeight.Medium)
            }
        }
    }
}
