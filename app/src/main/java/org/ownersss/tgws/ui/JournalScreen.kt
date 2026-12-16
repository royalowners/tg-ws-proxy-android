package org.ownersss.tgws.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

@Composable
internal fun JournalScreen(logs: List<String>, clear: () -> Unit) {
    val context = LocalContext.current
    val notify = LocalNotice.current
    val colors = MaterialTheme.colorScheme
    val events = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    // Keep the first row live. Further down, anchor the reader to the same entry
    // when an event arrives, including repeated messages within the same second.
    val keys = remember(logs) {
        val counts = mutableMapOf<String, Int>()
        logs.map { entry ->
            val n = counts.getOrDefault(entry, 0)
            counts[entry] = n + 1
            "$n:$entry"
        }
    }
    fun page(direction: Int) {
        val step = with(density) {
            maxOf(48.dp.toPx(), events.layoutInfo.viewportSize.height - 58.dp.toPx())
        }
        scope.launch { events.animateScrollBy(direction * step) }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxWidth < 346.dp
        val pad = (maxWidth * .05f).coerceIn(14.dp, 20.dp)
        Column(Modifier.fillMaxSize().padding(horizontal = pad).padding(bottom = 8.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Журнал", Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge)
                PageArrow(true, events.canScrollBackward) { page(-1) }
                PageArrow(false, events.canScrollForward) { page(1) }
            }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth().padding(bottom = 6.dp)
                    .clip(RoundedCornerShape(24.dp)).testTag("events")
                    .drawWithContent {
                        drawContent()
                        if (!events.isScrollInProgress) return@drawWithContent
                        val layout = events.layoutInfo
                        val first = layout.visibleItemsInfo.firstOrNull() ?: return@drawWithContent
                        val count = layout.totalItemsCount
                        if (count <= 1) return@drawWithContent
                        val height = size.height * layout.visibleItemsInfo.size / count
                        val index = first.index + events.firstVisibleItemScrollOffset.toFloat() / first.size
                        val top = minOf(index * size.height / count, size.height - height)
                        drawRoundRect(
                            colors.onSurfaceVariant.copy(alpha = .7f),
                            Offset(size.width - 5.dp.toPx(), top),
                            Size(3.dp.toPx(), height.coerceAtLeast(12.dp.toPx())),
                            CornerRadius(2.dp.toPx())
                        )
                    },
                state = events,
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                if (logs.isEmpty()) {
                    item {
                        Box(
                            Modifier.fillMaxWidth().heightIn(min = 60.dp)
                                .background(colors.surfaceContainer, RoundedCornerShape(5.dp))
                                .padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart
                        ) {
                            Text("Журнал пуст", fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                } else {
                    items(logs.size, key = { i -> if (i == 0) "latest" else keys[logs.lastIndex - i] }) { i ->
                        LogRow(logs[logs.lastIndex - i], compact)
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                JournalAction("Скопировать", logs.isNotEmpty()) {
                    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(
                        ClipData.newPlainText("Журнал", logs.joinToString("\n"))
                    )
                    if (Build.VERSION.SDK_INT < 33) {
                        notify("Журнал скопирован")
                    }
                }
                JournalAction("Очистить", logs.isNotEmpty(), clear)
            }
        }
    }
}

@Composable
private fun PageArrow(up: Boolean, enabled: Boolean, click: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val colors = MaterialTheme.colorScheme
    val background by animateColorAsState(
        if (enabled) colors.secondaryContainer else colors.surfaceContainer.copy(alpha = .55f),
        tween(200), label = "Journal page"
    )
    val start = if (up) 24.dp else 6.dp
    val end = if (up) 6.dp else 24.dp
    Box(
        Modifier.size(48.dp).pressScale(source)
            .clickable(source, indication = null, enabled = enabled, role = Role.Button, onClick = click)
            .padding(start = if (up) 0.dp else 2.dp, end = if (up) 2.dp else 0.dp)
            .padding(vertical = 2.dp).background(background, RoundedCornerShape(start, end, end, start)),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            if (up) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
            if (up) "К новым записям" else "К старым записям",
            tint = if (enabled) colors.onSecondaryContainer else colors.onSurfaceVariant.copy(alpha = .55f)
        )
    }
}

@Composable
private fun JournalAction(label: String, enabled: Boolean, click: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val colors = MaterialTheme.colorScheme
    TextButton(
        onClick = click, enabled = enabled, interactionSource = source,
        modifier = Modifier.pressScale(source).semantics { contentDescription = label },
        contentPadding = PaddingValues(horizontal = 14.dp),
        colors = ButtonDefaults.textButtonColors(
            contentColor = colors.onPrimaryContainer,
            disabledContentColor = colors.onSurfaceVariant.copy(alpha = .5f)
        )
    ) {
        Text(label, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, letterSpacing = 0.sp)
    }
}

private val timePrefix = Regex("""^\d\d:\d\d:\d\d\s+""")

@Composable
private fun LogRow(entry: String, compact: Boolean) {
    val colors = MaterialTheme.colorScheme
    val prefix = remember(entry) { timePrefix.find(entry)?.value.orEmpty() }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .background(colors.surfaceContainer, RoundedCornerShape(5.dp))
            .padding(if (compact) 13.dp else 16.dp, if (compact) 10.dp else 12.dp),
        horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (prefix.isNotEmpty()) {
            Text(
                prefix.trimEnd(), fontSize = 13.sp, letterSpacing = 0.sp, lineHeight = 18.sp,
                color = colors.onSurfaceVariant, style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
            )
        }
        Text(
            entry.removePrefix(prefix), fontSize = 15.sp, letterSpacing = 0.sp,
            fontWeight = FontWeight(450), lineHeight = 20.sp
        )
    }
}
