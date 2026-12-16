package org.ownersss.tgws

import android.Manifest
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import java.io.File
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.ownersss.tgws.service.ProxyController
import org.ownersss.tgws.ui.ProxyApp
import org.ownersss.tgws.update.REPOSITORY_URL
import org.ownersss.tgws.update.UpdateViewModel

class MainActivity : ComponentActivity() {
    private val controller = ProxyController
    private val updates by viewModels<UpdateViewModel>()
    private val installPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Build.VERSION.SDK_INT >= 26 && packageManager.canRequestPackageInstalls()) {
            install(File(cacheDir, "updates/TGWS.apk"))
        }
    }

    private fun install(file: File) {
        try {
            if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
                Toast.makeText(this, "Для обновления TG WS Proxy разрешите установку из этого источника", Toast.LENGTH_LONG).show()
                installPermission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:$packageName".toUri()))
                return
            }
            val uri = FileProvider.getUriForFile(this, "$packageName.updates", file)
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        } catch (_: RuntimeException) {
            Toast.makeText(this, "Установщик недоступен. Откройте релиз в разделе «О проекте».", Toast.LENGTH_LONG).show()
        }
    }

    override fun onStart() {
        super.onStart()
        updates.check(applicationContext, automatic = true)
    }

    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) {
            Toast.makeText(this, "Уведомления отключены. Управляйте прокси из приложения.", Toast.LENGTH_LONG).show()
        }
        controller.start()
    }
    private val actions = Actions(
        start = {
            val permission = Manifest.permission.POST_NOTIFICATIONS
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED &&
                !getPreferences(MODE_PRIVATE).getBoolean("askedNotifications", false)
            ) {
                getPreferences(MODE_PRIVATE).edit().putBoolean("askedNotifications", true).apply()
                notifications.launch(permission)
            } else controller.start()
        },
        restart = controller::restart,
        stop = controller::stop,
        save = controller::save,
        setDark = controller::setDark,
        clearLogs = controller::clearLogs,
        setMode = controller::setMode,
        setPalette = controller::setPalette,
        setMotion = controller::setMotion,
        setAutoUpdate = { updates.setAutoUpdate(applicationContext, it) },
        downloadUpdate = { updates.download(applicationContext) },
        checkUpdates = { updates.check(applicationContext) },
        openProject = { openGitHub(REPOSITORY_URL.toUri()) },
        openRelease = { tag ->
            openGitHub("$REPOSITORY_URL/releases/tag".toUri().buildUpon().appendPath(tag).build())
        },
        openTelegram = {
            val link = controller.state.value.link
            if (link.isNotEmpty()) {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, link.toUri()))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(this, "Установите Telegram, чтобы открыть ссылку", Toast.LENGTH_LONG).show()
                } catch (_: SecurityException) {
                    Toast.makeText(this, "Android запретил открытие ссылки. Скопируйте её вручную.", Toast.LENGTH_LONG).show()
                }
            }
        }
    )

    private fun openGitHub(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Установите браузер, чтобы открыть GitHub", Toast.LENGTH_LONG).show()
        } catch (_: SecurityException) {
            Toast.makeText(this, "Android запретил открытие ссылки на GitHub", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        controller.init(this)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                updates.installs.collect { install(it) }
            }
        }
        setContent {
            val state by controller.state.collectAsStateWithLifecycle()
            val autoUpdate by updates.autoUpdate.collectAsStateWithLifecycle()
            val update by updates.state.collectAsStateWithLifecycle()
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !state.dark
                    isAppearanceLightNavigationBars = !state.dark
                }
            }
            ProxyApp(state.copy(update = update, autoUpdate = autoUpdate), actions)
        }
    }
}
