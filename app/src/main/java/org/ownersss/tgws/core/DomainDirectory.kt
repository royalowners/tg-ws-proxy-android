package org.ownersss.tgws.core

import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.TimeUnit

/** The bundled list is a snapshot from Flowseal. User lists always take precedence. */
internal class DomainDirectory(
    private val config: EngineConfig,
    private val log: (String) -> Unit,
    private val url: String = SOURCE
) : Closeable {
    private val auto = config.fallbackCfproxy && !config.forceTestDc && config.effectiveCfDomains.isEmpty()
    @Volatile private var current = when {
        !config.fallbackCfproxy || config.forceTestDc -> emptyList()
        !auto -> config.effectiveCfDomains.toList()
        else -> javaClass.getResourceAsStream("/flowseal-domains.txt")
            ?.bufferedReader()?.use { parse(it.readText()) }.orEmpty()
    }
    private val client = OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS)
        .followRedirects(false).build()

    fun domains(): List<String> = current

    fun start(scope: CoroutineScope) {
        if (!auto) return
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                try {
                    refresh()
                } catch (_: IOException) {
                    if (isActive && config.verbose) log("CF · Обновление недоступно, оставлен прежний список")
                }
                delay(3600_000)
            }
        }
    }

    internal fun refresh() {
        if (!auto) return
        val request = Request.Builder().url(url).header("User-Agent", "tg-ws-proxy-android").build()
        client.newCall(request).execute().use {
            if (!it.isSuccessful) throw IOException("Domain list unavailable")
            val source = it.body?.source() ?: throw IOException("Empty response")
            if (source.request(64 * 1024L + 1)) throw IOException("Domain list too large")
            val update = parse(source.readUtf8())
            if (update.size in 3..128) {
                current = update
                if (config.verbose) log("CF · Список обновлён, доменов: ${update.size}")
            } else if (config.verbose) log("CF · Некорректный список, оставлен предыдущий")
        }
    }

    override fun close() {
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
    }

    companion object {
        const val SOURCE = "https://raw.githubusercontent.com/Flowseal/tg-ws-proxy/main/.github/cfproxy-domains.txt"
        private val label = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
        private fun valid(name: String): Boolean {
            val parts = name.split('.')
            return name.length <= 245 && parts.size >= 2 && parts.all(label::matches) &&
                parts.last().matches(Regex("[a-z]{2,63}")) &&
                parts.last() !in setOf("local", "internal", "localhost", "invalid", "test")
        }

        // Match upstream's legacy .com list encoding. Only applies to upstream data.
        internal fun parse(text: String): List<String> = text.lineSequence()
            .map { it.trim().lowercase() }.filter(::valid).map { domain ->
                if (!domain.endsWith(".com")) domain else {
                    val stem = domain.dropLast(4)
                    val shift = stem.count(Char::isLetter) % 26
                    stem.map { if (it in 'a'..'z') 'a' + ((it - 'a' + 26 - shift) % 26) else it }
                        .joinToString("") + ".co.uk"
                }
            }.filter(::valid).distinct().toList()
    }
}
