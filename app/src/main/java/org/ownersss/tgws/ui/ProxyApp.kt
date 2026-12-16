package org.ownersss.tgws.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.ownersss.tgws.Actions
import org.ownersss.tgws.AppState

private enum class Page(val title: String, val path: String) {
    HOME("Прокси", "M3 11v2M7.5 7v10M12 3v18m4.5-14v10M21 11v2"),
    JOURNAL("Журнал", "M4 6.5h16M4 12h16M4 17.5h10"),
    SETTINGS("Настройки", "M3 6h9m5 0h4M3 12h4m5 0h9M3 18h10m5 0h3"),
    ABOUT("О проекте", "M12 11.5v5M12 7.5v.1")
}

private val expressiveEase = CubicBezierEasing(.22f, 1.42f, .34f, 1f)
internal val LocalNotice = staticCompositionLocalOf<(String) -> Unit> { {} }

@Composable
private fun BoxScope.WithNotices(content: @Composable () -> Unit) {
    var message by remember { mutableStateOf("") }
    var id by remember { mutableIntStateOf(0) }
    val notify: (String) -> Unit = remember { { text -> message = text; id++ } }
    CompositionLocalProvider(LocalNotice provides notify, content = content)
    if (message.isNotEmpty()) key(id) {
        val colors = MaterialTheme.colorScheme
        val entry = remember { Animatable(0f) }
        LaunchedEffect(Unit) {
            entry.animateTo(1f, tween(270, easing = CubicBezierEasing(.2f, .8f, .2f, 1f)))
            delay(2130)
            message = ""
        }
        Text(message, Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp, vertical = 6.dp)
            .fillMaxWidth().graphicsLayer {
                alpha = entry.value
                translationY = 7.dp.toPx() * (1f - entry.value)
            }.background(colors.onSurface, RoundedCornerShape(18.dp))
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = 18.dp, vertical = 16.dp),
            color = colors.surface, fontSize = 14.sp, lineHeight = 19.sp)
    }
}

@Composable
internal fun Modifier.pressScale(source: MutableInteractionSource): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale = animateFloatAsState(
        if (pressed) .955f else 1f,
        if (pressed) tween(90) else tween(320, easing = expressiveEase), label = "Press"
    )
    return graphicsLayer { scaleX = scale.value; scaleY = scale.value }
}

@Composable
fun ProxyApp(state: AppState, actions: Actions) {
    var page by rememberSaveable { mutableStateOf(Page.HOME) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    BackHandler(page != Page.HOME) { page = Page.HOME }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        ProxyTheme(state.palette, state.dark, maxWidth) {
            val colors = MaterialTheme.colorScheme
            Column(Modifier.fillMaxSize().background(colors.surface)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (!advanced) Header(state.dark, actions.setDark)
                Box(Modifier.weight(1f).widthIn(max = 540.dp).fillMaxWidth().imePadding()) {
                    key(page) {
                        val entry = remember { Animatable(0f) }
                        LaunchedEffect(Unit) {
                            entry.animateTo(1f, tween(340, easing = CubicBezierEasing(.2f, .8f, .2f, 1f)))
                        }
                        Box(Modifier.fillMaxSize().graphicsLayer {
                            alpha = entry.value
                            translationY = 7.dp.toPx() * (1f - entry.value)
                        }) {
                            WithNotices {
                                when (page) {
                                    Page.HOME -> Home(state, actions)
                                    Page.JOURNAL -> JournalScreen(state.logs, actions.clearLogs)
                                    Page.SETTINGS -> SettingsScreen(state, actions, advanced, { advanced = it }) { page = Page.HOME }
                                    Page.ABOUT -> AboutScreen(state, actions)
                                }
                            }
                        }
                    }
                }
                if (!advanced) Navigation(page, state.update is org.ownersss.tgws.update.UpdateState.Available) { page = it }
            }
        }
    }
}

@Composable
private fun Header(dark: Boolean, setDark: (Boolean) -> Unit) {
    BoxWithConstraints(Modifier.widthIn(max = 540.dp).fillMaxWidth()
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))) {
        Row(Modifier.fillMaxWidth().height(60.dp)
            .padding(start = (maxWidth * .05f).coerceIn(14.dp, 20.dp), end = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically
        ) {
            val colors = MaterialTheme.colorScheme
            Text("TG WS Proxy", color = colors.onSurface, fontSize = 22.sp,
                fontWeight = FontWeight(550), letterSpacing = (-.55).sp)
            val source = remember { MutableInteractionSource() }
            val pressed by source.collectIsPressedAsState()
            val angle = animateFloatAsState(if (pressed) 70f else 0f, tween(550, easing = expressiveEase), label = "Sun")
            val path = remember(dark) {
                PathParser().parsePathString(
                    if (dark) "M12 1.6V4M12 20v2.4M1.6 12H4M20 12h2.4M4.6 4.6l1.7 1.7m11.4 11.4 1.7 1.7M4.6 19.4l1.7-1.7M17.7 6.3l1.7-1.7"
                    else "M20.9 14a9.2 9.2 0 0 1-11-11 9.18 9.18 0 1 0 11 11Z"
                ).toPath()
            }
            IconButton({ setDark(!dark) }, Modifier.size(48.dp).pressScale(source), interactionSource = source) {
                Canvas(Modifier.size(24.dp).graphicsLayer { rotationZ = angle.value }.semantics {
                    contentDescription = if (dark) "Светлая тема" else "Тёмная тема"
                }) {
                    scale(size.width / 24f, pivot = Offset.Zero) {
                        val stroke = Stroke(1.9f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                        drawPath(path, colors.onSurfaceVariant, style = stroke)
                        if (dark) drawCircle(colors.onSurfaceVariant, 4.7f, Offset(12f, 12f), style = stroke)
                    }
                }
            }
        }
    }
}

@Composable
private fun Navigation(page: Page, updateAvailable: Boolean, select: (Page) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().background(colors.surfaceContainer).navigationBarsPadding(),
        contentAlignment = Alignment.Center) {
        Row(Modifier.widthIn(max = 540.dp).fillMaxWidth().padding(8.dp, 8.dp, 8.dp, 9.dp).selectableGroup()) {
            Page.entries.forEach { tab ->
                val selected = tab == page
                val source = remember { MutableInteractionSource() }
                val pill by animateDpAsState(if (selected) 64.dp else 48.dp,
                    tween(380, easing = expressiveEase), label = "Tab width")
                val tint by animateColorAsState(if (selected) colors.secondaryContainer
                    else colors.secondaryContainer.copy(alpha = 0f), tween(180), label = "Tab tint")
                val icon = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant
                val path = remember(tab) { PathParser().parsePathString(tab.path).toPath() }
                Column(Modifier.weight(1f).height(62.dp).pressScale(source)
                    .selectable(selected, source, indication = null, role = Role.Tab) { select(tab) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
                ) {
                    Box(Modifier.size(pill, 32.dp).background(tint, CircleShape), contentAlignment = Alignment.Center) {
                        Canvas(Modifier.size(24.dp)) {
                            scale(size.width / 24f, pivot = Offset.Zero) {
                                val stroke = Stroke(if (selected) 2.4f else 1.9f, cap = StrokeCap.Round)
                                drawPath(path, icon, style = stroke)
                                if (tab == Page.ABOUT) drawCircle(icon, 9.25f, Offset(12f, 12f), style = stroke)
                                if (tab == Page.ABOUT && updateAvailable) {
                                    drawCircle(colors.error, 3.5f, Offset(20f, 4f))
                                }
                                if (tab == Page.SETTINGS) {
                                    drawCircle(icon, 2.2f, Offset(14.5f, 6f), style = stroke)
                                    drawCircle(icon, 2.2f, Offset(9.5f, 12f), style = stroke)
                                    drawCircle(icon, 2.2f, Offset(15.5f, 18f), style = stroke)
                                }
                            }
                        }
                    }
                    Text(tab.title, color = if (selected) colors.onSurface else colors.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = .1.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
    }
}
