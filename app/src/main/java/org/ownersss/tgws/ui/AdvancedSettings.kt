package org.ownersss.tgws.ui

import android.content.ActivityNotFoundException
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.ownersss.tgws.Actions
import org.ownersss.tgws.AppState
import org.ownersss.tgws.core.DC_DEFAULT_IPS
import org.ownersss.tgws.core.EngineConfig
import org.ownersss.tgws.service.EngineSettings
import org.ownersss.tgws.service.InvalidEngineSettings
import org.ownersss.tgws.service.bound
import org.ownersss.tgws.service.idle

private const val ADVANCED_TITLE = "Расширенные настройки"
@Composable
internal fun DetailRow(title: String, subtitle: String, icon: ImageVector? = null, click: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(5.dp)).background(colors.surfaceContainer)
        .clickable(role = Role.Button, onClick = click).heightIn(min = 60.dp)
        .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (icon != null) Icon(icon, null, tint = colors.onPrimaryContainer)
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium, lineHeight = 22.sp)
            Text(subtitle, color = colors.onSurfaceVariant, fontSize = 14.sp, lineHeight = 19.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = colors.onSurfaceVariant)
    }
}

@Composable
private fun Subpage(title: String, back: () -> Unit, content: @Composable () -> Unit) {
    BackHandler { back() }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Vertical))) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 4.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Назад") }
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 21.sp, lineHeight = 25.sp)
        }
        Box(Modifier.weight(1f)) { content() }
    }
}

private val configSaver = Saver<EngineConfig, String>(
    save = { EngineSettings.encode(it) }, restore = { EngineSettings.parse(it) }
)

@Composable
internal fun AdvancedSettings(state: AppState, actions: Actions, close: () -> Unit) {
    if (state.secret.isEmpty() && state.status != org.ownersss.tgws.Status.ERROR) {
        Subpage(ADVANCED_TITLE, close) { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        return
    }
    var draft by rememberSaveable(stateSaver = configSaver) { mutableStateOf(state.engine) }
    var busy by remember { mutableStateOf(false) }
    var discard by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val notify = LocalNotice.current

    fun runOperation(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                block()
            } catch (e: InvalidEngineSettings) {
                error = e.message
            } finally {
                busy = false
            }
        }
    }

    val load = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runOperation {
            draft = EngineSettings.importConfig(context, uri)
            notify("Конфигурация загружена. Проверьте её перед сохранением.")
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runOperation {
            EngineSettings.exportConfig(context, uri, draft)
            notify("Конфигурация экспортирована")
        }
    }
    fun pickDocument(action: () -> Unit) {
        try {
            action()
        } catch (_: ActivityNotFoundException) {
            error = "На устройстве нет приложения для выбора файлов."
        }
    }

    Subpage(ADVANCED_TITLE, {
        if (!busy) {
            if (draft != state.engine) discard = true else close()
        }
    }) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                EngineForm(draft, { draft = it },
                    { pickDocument { load.launch(arrayOf("*/*")) } },
                    { pickDocument { export.launch("engine.json") } })
            }
            if (!state.idle) {
                Text("Чтобы сохранить изменения, остановите прокси.", Modifier.padding(horizontal = 20.dp),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button(onClick = {
                if (state.bound) actions.stop() else runOperation {
                    error = actions.saveEngine(draft)
                    if (error == null) {
                        close()
                        notify("Расширенные настройки сохранены")
                    }
                }
            }, enabled = (state.idle || state.bound) && !busy,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 48.dp)
            ) { Text(if (state.bound) "Остановить прокси" else "Сохранить") }
        }
        if (busy) AlertDialog(onDismissRequest = {}, title = { Text("Работа с файлом…") },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth()) }, confirmButton = {})
    }
    if (discard) AlertDialog(onDismissRequest = { discard = false },
        title = { Text("Выйти без сохранения?") },
        confirmButton = { TextButton(close) { Text("Выйти") } },
        dismissButton = { TextButton({ discard = false }) { Text("Остаться") } })
    error?.let {
        AlertDialog(onDismissRequest = { error = null }, title = { Text("Ошибка конфигурации") },
            text = { Text(it) }, confirmButton = { TextButton({ error = null }) { Text("Закрыть") } })
    }
}

@Composable
private fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    SectionLabel(title)
    Column(Modifier.padding(bottom = 20.dp).clip(RoundedCornerShape(24.dp)),
        verticalArrangement = Arrangement.spacedBy(3.dp), content = content)
}

private enum class GroupId { DOMAINS, DC, CONNECTIONS, LOG }

private class Field(
    val group: GroupId,
    val title: String,
    val value: String,
    val hint: String,
    val keyboard: KeyboardType = KeyboardType.Ascii,
    val multiline: Boolean = false,
    val summary: String = value,
    val apply: (String) -> EngineConfig
)

private fun EngineConfig.fields(): List<Field> = buildList {
    fun domains(label: String, values: List<String>, empty: String, apply: (String) -> EngineConfig) {
        add(Field(GroupId.DOMAINS, label, values.joinToString("\n"),
            "До 64 доменов без https://, по одному в строке. Пустой список — $empty.",
            multiline = true, summary = values.joinToString().ifEmpty { empty }, apply = apply))
    }
    domains("Свои домены", cfDomains, "Автовыбор") { copy(cfDomains = listOf(it)) }
    domains("Cloudflare Workers", workerDomains, "Отключены") { copy(workerDomains = listOf(it)) }
    for (dc in DC_DEFAULT_IPS.keys) {
        val ip = dcRedirects[dc].orEmpty()
        add(Field(GroupId.DC, "DC $dc", ip,
            if (autopilot) "Автопилот сравнит этот IPv4 с адресами Telegram из DNS. Можно оставить поле пустым."
            else "IPv4 для WebSocket. Очистите поле для подключения через DNS.",
            summary = ip.ifEmpty { "DNS" }) {
            copy(dcRedirects = if (it.isBlank()) dcRedirects - dc else dcRedirects + (dc to it.trim()))
        })
    }
    add(Field(GroupId.CONNECTIONS, "Пул соединений", poolSize.toString(), "От 0 до 16 на маршрут. 0 отключает пул.",
        KeyboardType.Number) { copy(poolSize = it.toInt()) })
    add(Field(GroupId.CONNECTIONS, "Буфер", bufferKb.toString(), "От 8 до 4096 КБ.", KeyboardType.Number,
        summary = "$bufferKb КБ") { copy(bufferKb = it.toInt()) })
    add(Field(GroupId.CONNECTIONS, "Домен Fake TLS", fakeTlsDomain, "Для режима EE. После изменения обновите ссылку в Telegram.") {
        copy(fakeTlsDomain = it)
    })
    add(Field(GroupId.LOG, "Размер файла", logMaxMb.toString(), "От 0 до 64 МБ. 0 отключает запись в файл.",
        KeyboardType.Number, summary = if (logMaxMb == 0) "Запись в файл отключена" else "$logMaxMb МБ") {
        copy(logMaxMb = it.toInt())
    })
    add(Field(GroupId.LOG, "Архивных файлов", logBackups.toString(), "От 0 до 5. 0 отключает архивирование.",
        KeyboardType.Number) { copy(logBackups = it.toInt()) })
}

@Composable
private fun EngineForm(config: EngineConfig, update: (EngineConfig) -> Unit, load: () -> Unit, export: () -> Unit) {
    val fields = remember(config) { config.fields() }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var reset by rememberSaveable { mutableStateOf(false) }
    @Composable fun FieldRow(field: Field) {
        DetailRow(field.title, field.summary) { editing = field.title }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Group("Маршрутизация") {
            if (config.autopilot) Text(
                "Автопилот временно подбирает буфер и размер включённого пула. После отключения вернутся указанные здесь значения.",
                modifier = Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            SettingToggle("CFProxy", config.fallbackCfproxy, { update(config.copy(fallbackCfproxy = it)) },
                if (config.autopilot) "Разрешить автопилоту использовать CFProxy и временно отключать его при сбоях"
                else "Резервное подключение через Cloudflare")
            fields.filter { it.group == GroupId.DOMAINS }.forEach { FieldRow(it) }
            if (config.cfDomains.isNotEmpty()) SettingToggle("Использовать свои домены", config.cfDomainsEnabled,
                { update(config.copy(cfDomainsEnabled = it)) }, "При отключении домены выбираются автоматически")
            if (config.workerDomains.isNotEmpty()) SettingToggle("Использовать Workers", config.workerDomainsEnabled,
                { update(config.copy(workerDomainsEnabled = it)) }, "Работают независимо от CFProxy")
            SettingToggle("HTTP/2 для медиа", config.h2Media, { update(config.copy(h2Media = it)) },
                if (config.autopilot) "Разрешить автопилоту сравнивать HTTP/2 и WebSocket через CFProxy"
                else "Для передачи файлов через CFProxy с TLS")
            SettingToggle("Только TLS", config.cfTlsOnly, {
                update(config.copy(cfTlsOnly = it, disableSecure = false))
            }, "Запретить CFProxy и Workers переходить на соединение без TLS")
            SettingToggle("Отключить TLS", config.disableSecure, {
                update(config.copy(disableSecure = it, cfTlsOnly = false))
            }, "Снижает защиту соединений с CFProxy и Workers")
        }
        Group("Адреса дата-центров") {
            fields.filter { it.group == GroupId.DC }.forEach { FieldRow(it) }
            SettingToggle("Тестовые DC", config.forceTestDc, { update(config.copy(forceTestDc = it)) },
                "Для тестовой сети Telegram. CFProxy будет недоступен.")
        }
        Group("Соединения") {
            fields.filter { it.group == GroupId.CONNECTIONS }.forEach { FieldRow(it) }
            SettingToggle("PROXY protocol", config.proxyProtocol, { update(config.copy(proxyProtocol = it)) },
                "Только для клиентов с заголовком PROXY")
        }
        Group("Журнал") {
            SettingToggle("Подробный журнал", config.verbose, { update(config.copy(verbose = it)) })
            fields.filter { it.group == GroupId.LOG }.forEach { FieldRow(it) }
        }
        Group("Конфигурация") {
            DetailRow("Импорт", "Загрузить настройки из JSON", Icons.Rounded.FileOpen, load)
            DetailRow("Экспорт", "Параметры на экране без порта и секрета", Icons.Rounded.SaveAlt, export)
            DetailRow("Сбросить", "Вернуть стандартные параметры", Icons.Rounded.Restore) { reset = true }
        }
    }
    fields.firstOrNull { it.title == editing }?.let { field ->
        EditField(field, { editing = null }) {
            update(it)
            editing = null
        }
    }
    if (reset) AlertDialog(onDismissRequest = { reset = false },
        title = { Text("Сбросить расширенные настройки?") },
        text = { Text("Изменения вступят в силу после сохранения.") },
        confirmButton = { TextButton({ update(EngineConfig()); reset = false }) { Text("Сбросить") } },
        dismissButton = { TextButton({ reset = false }) { Text("Отмена") } })
}

@Composable
private fun EditField(field: Field, close: () -> Unit, accept: (EngineConfig) -> Unit) {
    var value by rememberSaveable { mutableStateOf(field.value) }
    var invalid by rememberSaveable { mutableStateOf(false) }
    AlertDialog(onDismissRequest = close, title = { Text(field.title) }, text = {
        OutlinedTextField(value, {
            if (it.length <= 32768) {
                value = it
                invalid = false
            }
        }, modifier = Modifier.fillMaxWidth(), singleLine = !field.multiline,
            minLines = if (field.multiline) 3 else 1, maxLines = if (field.multiline) 6 else 1,
            keyboardOptions = KeyboardOptions(keyboardType = field.keyboard),
            isError = invalid,
            supportingText = { Text((if (invalid) "Проверьте значение. " else "") + field.hint) })
    }, confirmButton = {
        TextButton({
            try {
                accept(EngineSettings.validate(field.apply(value)))
            } catch (_: IllegalArgumentException) {
                invalid = true
            }
        }) { Text("Готово") }
    }, dismissButton = { TextButton(close) { Text("Отмена") } })
}
