package org.ownersss.tgws.service

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import org.ownersss.tgws.core.EngineConfig
import java.io.File
import java.io.IOException

/** Never surface the file contents, keys supplied by a user, or JSON library messages. */
internal class InvalidEngineSettings(reason: String) :
    IllegalArgumentException("engine.json — $reason")

/** No bind address, credentials or file paths can be supplied through this file. */
internal object EngineSettings {
    private const val MAX_BYTES = 65536
    private val label = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
    private val separators = Regex("[,;\\s]+")
    private val keys = setOf(
        "dc_redirects", "pool_size", "fallback_cfproxy", "cfproxy_user_domains",
        "cfproxy_worker_domains", "cfproxy_h2_media", "force_test_dc", "buffer_kb",
        "buffer_size", "fake_tls_domain", "proxy_protocol", "verbose", "log_max_mb", "log_backups",
        "disable_secure", "cfproxy_tls_only"
    )

    fun read(directory: File): EngineConfig {
        val file = File(directory, "engine.json")
        if (!file.exists()) return EngineConfig()
        try {
            if (!file.isFile || file.length() > MAX_BYTES) throw InvalidEngineSettings("ожидается файл до 64 КБ")
            return parse(file.readText())
        } catch (_: IOException) {
            throw InvalidEngineSettings("не удалось прочитать файл")
        }
    }

    internal fun parse(text: String): EngineConfig {
        val json = try {
            val input = JSONTokener(text)
            val obj = input.nextValue()
            if (obj !is JSONObject || input.nextClean() != '\u0000') throw InvalidEngineSettings("ожидается объект JSON")
            obj
        } catch (_: JSONException) {
            throw InvalidEngineSettings("ошибка разбора JSON")
        }
        if (json.keys().asSequence().any { it !in keys }) throw InvalidEngineSettings("неизвестный параметр")
        val defaults = EngineConfig()
        fun invalid(key: String): Nothing = throw InvalidEngineSettings("проверьте параметр $key")
        fun flag(key: String, default: Boolean) = when (val value = json.opt(key)) {
            null -> default
            is Boolean -> value
            else -> invalid(key)
        }
        fun number(key: String, range: IntRange, default: Int): Int {
            val value = json.opt(key) ?: return default
            return if (value is Int && value in range) value else invalid(key)
        }
        fun domain(key: String, input: String): String {
            val name = input.trim().lowercase()
            val parts = name.split('.')
            val maxLength = if (key == "cfproxy_user_domains") 246 else 253
            if (name.length > maxLength || parts.size < 2 || parts.last().all(Char::isDigit) ||
                parts.any { !label.matches(it) }) invalid(key)
            return name
        }
        fun domains(key: String): List<String> {
            val entries = when (val value = json.opt(key)) {
                null -> return emptyList()
                is String -> listOf(value)
                is JSONArray -> List(value.length()) { value.opt(it) as? String ?: invalid(key) }
                else -> invalid(key)
            }
            val names = entries.flatMap { it.split(separators) }.filter { it.isNotBlank() }
                .map { domain(key, it) }.distinct()
            if (names.size > 64) invalid(key)
            return names
        }

        val redirects = when (val value = json.opt("dc_redirects")) {
            null -> defaults.dcRedirects
            is JSONObject -> value.keys().asSequence().associate { dc ->
                val ip = value.opt(dc) as? String ?: invalid("dc_redirects")
                val octets = ip.split('.')
                if (dc !in setOf("1", "2", "3", "4", "5", "203") || octets.size != 4 ||
                    octets.any { part ->
                        val n = part.toIntOrNull()
                        n == null || n !in 0..255 || n.toString() != part
                    }) invalid("dc_redirects")
                dc.toInt() to ip
            }
            else -> invalid("dc_redirects")
        }
        val bufferKb = if (json.has("buffer_size")) {
            val bytes = number("buffer_size", 8192..4194304, 0)
            if (json.has("buffer_kb") || bytes % 1024 != 0) invalid("buffer_size")
            bytes / 1024
        } else number("buffer_kb", 8..4096, defaults.bufferKb)
        val tlsDomain = when (val input = json.opt("fake_tls_domain")) {
            null -> defaults.fakeTlsDomain
            is String -> domain("fake_tls_domain", input)
            else -> invalid("fake_tls_domain")
        }
        val disableSecure = flag("disable_secure", defaults.disableSecure)
        val tlsOnly = flag("cfproxy_tls_only", defaults.cfTlsOnly)
        if (disableSecure && tlsOnly) invalid("cfproxy_tls_only")
        return defaults.copy(
            dcRedirects = redirects,
            poolSize = number("pool_size", 0..16, defaults.poolSize),
            fallbackCfproxy = flag("fallback_cfproxy", defaults.fallbackCfproxy),
            cfDomains = domains("cfproxy_user_domains"),
            workerDomains = domains("cfproxy_worker_domains"),
            h2Media = flag("cfproxy_h2_media", defaults.h2Media),
            disableSecure = disableSecure,
            cfTlsOnly = tlsOnly,
            forceTestDc = flag("force_test_dc", defaults.forceTestDc),
            bufferKb = bufferKb,
            fakeTlsDomain = tlsDomain,
            proxyProtocol = flag("proxy_protocol", defaults.proxyProtocol),
            verbose = flag("verbose", defaults.verbose),
            logMaxMb = number("log_max_mb", 0..64, defaults.logMaxMb),
            logBackups = number("log_backups", 0..5, defaults.logBackups)
        )
    }
}
