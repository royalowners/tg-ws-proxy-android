package org.ownersss.tgws.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.ownersss.tgws.MainActivity
import org.ownersss.tgws.R
import org.ownersss.tgws.Status
import org.ownersss.tgws.core.ProxyEngine
import org.ownersss.tgws.service.ProxyController.RESTART
import org.ownersss.tgws.service.ProxyController.STOP
import org.ownersss.tgws.service.ProxyController.log
import org.ownersss.tgws.service.ProxyController.mutable
import java.net.BindException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class ProxyService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val commands = Mutex()
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java)!! }
    private val notifications by lazy { getSystemService(NotificationManager::class.java)!! }
    private var engine: ProxyEngine? = null
    private var watchdog: Job? = null
    private var currentId = 0
    private var online = false
    private var lastNetwork: Network? = null
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { scope.launch { refreshNetwork() } }
        override fun onLost(network: Network) { scope.launch { refreshNetwork() } }
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            scope.launch { refreshNetwork() }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ProxyController.init(this)
        if (Build.VERSION.SDK_INT >= 26) {
            notifications.createNotificationChannel(
                NotificationChannel(CHANNEL, "Работа прокси", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        currentId = startId
        val action = intent?.action
        val stopping = mutable.value.shouldStop(action)
        // Publish this before waiting for a previous bind/close on the command mutex.
        if (stopping) mutable.update { it.copy(status = Status.STOPPING) }
        try {
            val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
            ServiceCompat.startForeground(this, ID, notification(), type)
        } catch (_: RuntimeException) {
            finishService(startId, "Android запретил запуск фоновой службы")
            return START_NOT_STICKY
        }
        scope.launch {
            commands.withLock {
                if (startId != currentId) return@withLock
                if (stopping) {
                    closeEngine()
                    finishService(startId)
                } else if (action == RESTART || engine == null || !mutable.value.bound) {
                    launchEngine(startId)
                }
            }
        }
        return if (stopping) START_NOT_STICKY else START_STICKY
    }

    private suspend fun launchEngine(id: Int) {
        mutable.update { it.starting() }
        try {
            closeEngine()
            val settings = ProxyController.configuration()
            check(settings.secret.isNotEmpty())
            if (id != currentId) return
            val config = withContext(Dispatchers.IO) { EngineSettings.read(filesDir) }
            if (id != currentId) return
            ProxyController.configureLog(config.logMaxMb, config.logBackups)
            mutable.update { it.copy(fakeTlsDomain = config.fakeTlsDomain) }
            if (!registered) {
                connectivity.registerDefaultNetworkCallback(callback)
                registered = true
            }
            refreshNetwork()
            val traffic = Traffic()
            val proxy = ProxyEngine(settings.port, settings.secret, ::log, traffic::record, config)
            engine = proxy
            traffic.owner = proxy
            val failure = CompletableDeferred<Unit>()
            proxy.onFailure = { failure.complete(Unit) }
            withContext(Dispatchers.IO) { proxy.start() }
            if (id != currentId) return
            refreshNetwork()
            mutable.update { it.opened(SystemClock.elapsedRealtime(), online) }
            log("Прокси запущен на 127.0.0.1:${settings.port}")
            updateNotification()
            monitor(proxy, failure)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            closeEngine()
            val message = when (e) {
                is BindException -> "Порт ${mutable.value.port} занят или недоступен"
                is InvalidEngineSettings -> e.message ?: "Проверьте engine.json"
                else -> "Не удалось запустить прокси"
            }
            finishService(id, message)
        }
    }

    private fun monitor(owner: ProxyEngine, failure: Deferred<Unit>) {
        watchdog = scope.launch {
            var recoveryId = 0
            watchListener(failure, owner::isListening, beginRecovery = {
                if (owner !== engine || !mutable.value.bound) return@watchListener false
                recoveryId = currentId
                mutable.update { it.starting() }
                log("Прокси прекратил принимать подключения. Повторный запуск через секунду")
                updateNotification()
                true
            }) {
                // During the delay, a stop or explicit restart must always take precedence.
                commands.withLock {
                    if (owner !== engine || currentId != recoveryId || mutable.value.status != Status.STARTING) {
                        return@withLock
                    }
                    watchdog = null // avoid cancelling this rebind in closeEngine()
                    launchEngine(recoveryId)
                }
            }
        }
    }

    private var registered = false

    private fun refreshNetwork() {
        val network = connectivity.activeNetwork
        val capabilities = connectivity.getNetworkCapabilities(network)
        // Android's validation endpoint may be blocked while Telegram is reachable.
        online = hasNetworkRoute(
            internet = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true,
            captivePortal = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) == true
        )
        val resetConnections = lostRoute(lastNetwork, network)
        lastNetwork = network
        val before = mutable.value
        if (!before.bound) return
        if (resetConnections || (before.status == Status.RUNNING) != online) {
            // Never drop fresh Telegram connections when Android reports network recovery.
            if (resetConnections) {
                val owner = engine
                scope.launch {
                    commands.withLock {
                        if (owner != null && owner === engine && network == lastNetwork && mutable.value.bound) {
                            withContext(Dispatchers.IO) { owner.networkChanged() }
                        }
                    }
                }
            }
            mutable.update { it.network(online) }
            log(if (online) "Сеть доступна" else "Ожидание сети")
            updateNotification()
        }
    }

    // At most one UI update per second, with no polling while the proxy is idle.
    private inner class Traffic {
        lateinit var owner: ProxyEngine
        private val queued = AtomicBoolean()
        private val sent = AtomicLong()
        private val received = AtomicLong()
        fun record(up: Long, down: Long) {
            sent.addAndGet(up)
            received.addAndGet(down)
            if (queued.compareAndSet(false, true)) scope.launch {
                delay(1000)
                queued.set(false)
                if (owner === engine) {
                    val bytes = received.get()
                    val firstReply = bytes > 0 && mutable.value.received == 0L
                    mutable.update { it.copy(sent = sent.get(), received = bytes) }
                    if (firstReply) log("Получены первые данные от Telegram")
                }
            }
        }
    }

    private suspend fun closeEngine() {
        watchdog?.cancel()
        watchdog = null
        val previous = engine ?: return
        engine = null
        previous.onFailure = null
        withContext(NonCancellable + Dispatchers.IO) { previous.stop() }
    }

    private fun finishService(id: Int, failure: String? = null) {
        if (id != currentId) return
        mutable.update { it.closed(failure) }
        log(failure ?: "Прокси остановлен")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(id)
    }

    override fun onDestroy() {
        scope.cancel()
        if (registered) runCatching { connectivity.unregisterNetworkCallback(callback) }
        engine?.stop()
        engine = null
        mutable.update { if (it.idle) it else it.closed() }
        super.onDestroy()
    }

    private fun updateNotification() {
        if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
            == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            try {
                notifications.notify(ID, notification())
            } catch (_: SecurityException) {
                // POST_NOTIFICATIONS can be revoked between the permission check and notify().
                log("Android запретил обновить уведомление")
            }
        }
    }

    private fun notification(): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)
        fun command(action: String) = PendingIntent.getService(
            this, 0, Intent(this, ProxyService::class.java).setAction(action), flags
        )
        val state = mutable.value
        val label = when (state.status) {
            Status.RUNNING -> "Прокси работает · порт ${state.port}"
            Status.OFFLINE -> "Ожидание сети"
            Status.STOPPING -> "Остановка прокси"
            else -> "Запуск прокси"
        }
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_proxy)
            .setContentTitle("TG WS Proxy")
            .setContentText(label)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setOngoing(true)
        if (state.bound) {
            builder.setWhen(System.currentTimeMillis() - SystemClock.elapsedRealtime() + state.startedAt)
                .setUsesChronometer(true)
                .addAction(android.R.drawable.ic_popup_sync, "Перезапустить", command(RESTART))
        }
        return builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Остановить", command(STOP)).build()
    }

    private companion object {
        const val CHANNEL = "proxy"
        const val ID = 143
    }
}
