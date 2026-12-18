package org.ownersss.tgws

import java.security.SecureRandom
import org.ownersss.tgws.core.EngineConfig
import org.ownersss.tgws.update.UpdateState

enum class Status { STOPPED, STARTING, RUNNING, OFFLINE, STOPPING, ERROR }
enum class ProxyMode { DD, EE }
enum class Palette { MINT, IRIS, SKY }

data class AppState(
    val port: Int = 1443,
    val secret: String = "",
    val dark: Boolean = true,
    val mode: ProxyMode = ProxyMode.DD,
    val fakeTlsDomain: String = "cloudflare.com",
    val status: Status = Status.STOPPED,
    val startedAt: Long = 0L,
    val error: String? = null,
    val logs: List<String> = emptyList(),
    val sent: Long = 0L,
    val received: Long = 0L,
    val palette: Palette = Palette.MINT,
    val motion: Boolean = true,
    val autoUpdate: Boolean = false,
    val update: UpdateState = UpdateState.Idle,
    val engine: EngineConfig = EngineConfig()
) {
    val link: String
        get() {
            if (status != Status.RUNNING && status != Status.OFFLINE) return ""
            if (!secret.matches(HEX) || port !in 1024..65535) return ""
            val token = when (mode) {
                ProxyMode.DD -> "dd$secret"
                ProxyMode.EE -> "ee$secret" + fakeTlsDomain.toByteArray(Charsets.US_ASCII)
                    .joinToString("") { "%02x".format(it) }
            }
            return "tg://proxy?server=127.0.0.1&port=$port&secret=$token"
        }

    override fun toString() = "AppState(status=$status, port=$port)"
    private companion object { val HEX = Regex("[0-9a-fA-F]{32}") }
}

fun freshSecret(): String = ByteArray(16).apply { SecureRandom().nextBytes(this) }
    .joinToString("") { "%02x".format(it) }

data class Actions(
    val start: () -> Unit = {},
    val restart: () -> Unit = {},
    val stop: () -> Unit = {},
    val save: (Int, String) -> Unit = { _, _ -> },
    val setDark: (Boolean) -> Unit = {},
    val clearLogs: () -> Unit = {},
    val setMode: (ProxyMode) -> Unit = {},
    val openTelegram: () -> Unit = {},
    val generateSecret: () -> String = ::freshSecret,
    val setPalette: (Palette) -> Unit = {},
    val setMotion: (Boolean) -> Unit = {},
    val setAutoUpdate: (Boolean) -> Unit = {},
    val downloadUpdate: () -> Unit = {},
    val checkUpdates: () -> Unit = {},
    val openProject: () -> Unit = {},
    val saveEngine: suspend (EngineConfig) -> String? = { null },
    val setAutopilot: (Boolean) -> Unit = {}
)
