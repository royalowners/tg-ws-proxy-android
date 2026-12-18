package org.ownersss.tgws.service

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.ownersss.tgws.AppState
import org.ownersss.tgws.Palette
import org.ownersss.tgws.ProxyMode
import org.ownersss.tgws.Status
import org.ownersss.tgws.core.EngineConfig
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ProxyController {
    internal const val START = "proxy.START"
    internal const val RESTART = "proxy.RESTART"
    internal const val STOP = "proxy.STOP"
    private lateinit var app: Context
    private lateinit var settings: Settings
    private lateinit var diagnostics: DiagnosticLog
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settingsLock = Mutex()
    internal val mutable = MutableStateFlow(AppState())
    val state: StateFlow<AppState> = mutable.asStateFlow()

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        settings = Settings(app)
        diagnostics = DiagnosticLog(app.filesDir, scope)
        configure {
            val saved = settings.load()
            val config = try {
                withContext(Dispatchers.IO) { EngineSettings.read(app.filesDir) }
            } catch (e: InvalidEngineSettings) {
                log(e.message ?: "Проверьте engine.json")
                EngineConfig()
            }
            mutable.update {
                it.copy(
                    port = saved.port, secret = saved.secret, dark = saved.dark, mode = saved.mode,
                    palette = saved.palette, motion = saved.motion, engine = config,
                    fakeTlsDomain = config.fakeTlsDomain
                )
            }
        }
    }

    // Both an explicit launch and a sticky service recreation must see committed settings.
    internal suspend fun configuration() = settingsLock.withLock { state.value }

    suspend fun saveEngine(config: EngineConfig): String? = settingsLock.withLock {
        if (!state.value.idle) return@withLock "Сначала остановите прокси"
        persistEngine(config)
    }

    fun setAutopilot(enabled: Boolean) = configure {
        val before = state.value
        if ((!before.idle && !before.bound) || before.engine.autopilot == enabled) return@configure
        // Commit first so a failed write leaves the running proxy untouched.
        val error = persistEngine(before.engine.copy(autopilot = enabled))
        if (error != null) {
            log(error)
            android.widget.Toast.makeText(app, error, android.widget.Toast.LENGTH_LONG).show()
        } else if (before.bound) restart()
    }

    private suspend fun persistEngine(config: EngineConfig): String? =
        // A rotation must not leave the UI and the committed file out of sync.
        withContext(NonCancellable + Dispatchers.Main.immediate) {
            try {
                val applied = withContext(Dispatchers.IO) { EngineSettings.save(app.filesDir, config) }
                configureLog(applied.logMaxMb, applied.logBackups)
                mutable.update {
                    val updated = it.copy(engine = applied, fakeTlsDomain = applied.fakeTlsDomain)
                    if (updated.idle) updated.closed() else updated
                }
                log("Расширенные настройки сохранены")
                null
            } catch (e: InvalidEngineSettings) {
                e.message ?: "Проверьте настройки"
            } catch (_: Exception) {
                "Не удалось сохранить engine.json"
            }
        }

    private fun configure(action: suspend () -> Unit) {
        scope.launch {
            settingsLock.withLock {
                try {
                    action()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    val message = "Ошибка доступа к настройкам"
                    log(message)
                    mutable.update { if (it.idle) it.closed(message) else it }
                }
            }
        }
    }

    fun save(port: Int, secret: String) = configure {
        if (!state.value.idle) return@configure
        val normalized = normalizeSecret(secret)
        if (port !in 1024..65535 || normalized == null) {
            mutable.update { it.closed("Проверьте порт и секрет") }
            return@configure
        }
        settings.save(port, normalized)
        mutable.update { it.withSettings(port, normalized) }
        log("Настройки сохранены")
    }

    fun setDark(dark: Boolean) = configure {
        settings.setDark(dark)
        mutable.update { it.copy(dark = dark) }
    }

    fun setMode(mode: ProxyMode) = configure {
        if (state.value.mode == mode) return@configure
        settings.setMode(mode)
        mutable.update { it.copy(mode = mode) }
    }

    fun setPalette(palette: Palette) = configure {
        settings.setPalette(palette)
        mutable.update { it.copy(palette = palette) }
    }

    fun setMotion(enabled: Boolean) = configure {
        settings.setMotion(enabled)
        mutable.update { it.copy(motion = enabled) }
    }

    fun start() = configure {
        val current = state.value
        if (!current.idle || current.secret.isEmpty()) return@configure
        mutable.update { it.starting() }
        send(START)
    }

    fun restart() {
        if (state.value.bound) send(RESTART)
    }

    fun stop() {
        if (state.value.bound || state.value.status == Status.STARTING) send(STOP)
    }

    private fun send(action: String) {
        try {
            val intent = Intent(app, ProxyService::class.java).setAction(action)
            checkNotNull(ContextCompat.startForegroundService(app, intent))
        } catch (_: RuntimeException) {
            val message = "Android отклонил команду службы"
            log(message)
            if (action == START) mutable.update { it.closed(message) }
        }
    }

    internal fun configureLog(maxMb: Int, backups: Int) = diagnostics.configure(maxMb, backups)

    internal fun log(message: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date())
        val entry = "$time  $message"
        mutable.update { it.appendLog(entry) }
        diagnostics.append(entry)
    }

    fun clearLogs() {
        mutable.update { it.copy(logs = emptyList()) }
        diagnostics.clear()
    }
}
