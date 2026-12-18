package org.ownersss.tgws.service

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import org.ownersss.tgws.core.EngineConfig
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Never surface the file contents, keys supplied by a user, or JSON library messages. */
internal class InvalidEngineSettings(reason: String) :
    IllegalArgumentException("engine.json — $reason")

/** No bind address, credentials or file paths can be supplied through this file. */
internal object EngineSettings {
    private const val MAX_BYTES = 65536
    private val label = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
    private val separators = Regex("[,;\\s]+")
    private val keys = setOf(
        "autopilot", "dc_redirects", "pool_size", "fallback_cfproxy", "cfproxy_user_domains",
        "cfproxy_worker_domains", "cfproxy_h2_media", "force_test_dc", "buffer_kb",
        "buffer_size", "fake_tls_domain", "proxy_protocol", "verbose", "log_max_mb", "log_backups",
        "disable_secure", "cfproxy_tls_only", "cfproxy_user_domain_enabled", "cfproxy_worker_enabled"
    )

    fun read(directory: File): EngineConfig {
        val file = File(directory, "engine.json")
        if (!file.exists()) return EngineConfig()
        try {
            if (!file.isFile || file.length() > MAX_BYTES) throw InvalidEngineSettings("ожидается файл до 64 КБ")
            return file.inputStream().use(::decode)
        } catch (_: IOException) {
            throw InvalidEngineSettings("не удалось прочитать файл")
        }
    }

    internal fun decode(stream: InputStream, allowTray: Boolean = false): EngineConfig {
        val bytes = ByteArray(MAX_BYTES + 1)
        var size = 0
        while (size < bytes.size) {
            val n = stream.read(bytes, size, bytes.size - size)
            if (n < 0) break
            size += n
        }
        if (size > MAX_BYTES) throw InvalidEngineSettings("ожидается файл до 64 КБ")
        return parse(String(bytes, 0, size, Charsets.UTF_8).removePrefix("\uFEFF"), allowTray)
    }

    fun encode(config: EngineConfig): String = with(config) {
        val redirects = JSONObject()
        dcRedirects.forEach { (dc, ip) -> redirects.put(dc.toString(), ip) }
        JSONObject()
            .put("autopilot", autopilot)
            .put("dc_redirects", redirects)
            .put("pool_size", poolSize)
            .put("fallback_cfproxy", fallbackCfproxy)
            .put("cfproxy_user_domains", JSONArray(cfDomains))
            .put("cfproxy_worker_domains", JSONArray(workerDomains))
            .put("cfproxy_user_domain_enabled", cfDomainsEnabled)
            .put("cfproxy_worker_enabled", workerDomainsEnabled)
            .put("cfproxy_h2_media", h2Media)
            .put("disable_secure", disableSecure)
            .put("cfproxy_tls_only", cfTlsOnly)
            .put("force_test_dc", forceTestDc)
            .put("buffer_kb", bufferKb)
            .put("fake_tls_domain", fakeTlsDomain)
            .put("proxy_protocol", proxyProtocol)
            .put("verbose", verbose)
            .put("log_max_mb", logMaxMb)
            .put("log_backups", logBackups)
            .toString(2)
    }

    fun validate(config: EngineConfig) = parse(encode(config))

    // Called with settingsLock held. Rename on the same filesystem leaves the
    // previous file intact if validation, writing or flushing fails.
    fun save(directory: File, config: EngineConfig): EngineConfig {
        val normalized = validate(config)
        val temp = File.createTempFile("engine", ".tmp", directory)
        try {
            temp.outputStream().use {
                it.write(encode(normalized).toByteArray())
                it.fd.sync()
            }
            if (!temp.renameTo(File(directory, "engine.json"))) throw IOException()
        } finally {
            temp.delete()
        }
        return normalized
    }

    suspend fun importConfig(context: Context, uri: Uri): EngineConfig =
        document(uri, "не удалось прочитать файл") {
            context.contentResolver.openInputStream(uri)?.use { decode(it, allowTray = true) } ?: throw IOException()
        }

    suspend fun exportConfig(context: Context, uri: Uri, config: EngineConfig) {
        document(uri, "не удалось записать файл") {
            val bytes = encode(validate(config)).toByteArray()
            context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: throw IOException()
        }
    }

    private suspend fun <T> document(uri: Uri, error: String, action: () -> T): T = withContext(Dispatchers.IO) {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw InvalidEngineSettings(error)
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: InvalidEngineSettings) {
            throw e
        } catch (_: Exception) {
            throw InvalidEngineSettings(error)
        }
    }

    // Flowseal's tray app also stores credentials, UI and startup settings.
    // Copy only supported engine options and apply the same validation as engine.json.
    private fun fromTray(source: JSONObject): JSONObject {
        val result = JSONObject()
        val aliases = mapOf(
            "cfproxy" to "fallback_cfproxy", "h2" to "cfproxy_h2_media",
            "cfproxy_user_domain" to "cfproxy_user_domains", "cfproxy_worker_domain" to "cfproxy_worker_domains",
            "buf_kb" to "buffer_kb", "no_secure" to "disable_secure"
        )
        for ((key, target) in aliases) if (source.has(key)) result.put(target, source.opt(key))
        for (key in listOf("pool_size", "force_test_dc", "verbose", "cfproxy_user_domain_enabled", "cfproxy_worker_enabled")) {
            if (source.has(key)) result.put(key, source.opt(key))
        }
        if (source.has("log_max_mb")) {
            val mb = source.opt("log_max_mb") as? Number ?: throw InvalidEngineSettings("проверьте log_max_mb")
            if (mb.toDouble() !in 0.0..64.0) throw InvalidEngineSettings("проверьте log_max_mb")
            result.put("log_max_mb", kotlin.math.ceil(mb.toDouble()).toInt())
        }
        fun invalid(): Nothing = throw InvalidEngineSettings("проверьте dc_ip")
        val entries = source.optJSONArray("dc_ip") ?: invalid()
        val redirects = JSONObject()
        for (i in 0 until entries.length()) {
            val entry = entries.opt(i) as? String ?: invalid()
            if (':' !in entry) invalid()
            redirects.put(entry.substringBefore(':'), entry.substringAfter(':'))
        }
        return result.put("dc_redirects", redirects)
    }

    internal fun parse(text: String, allowTray: Boolean = false): EngineConfig {
        if (text.toByteArray().size > MAX_BYTES) throw InvalidEngineSettings("ожидается файл до 64 КБ")
        if ('\u0000' in text) throw InvalidEngineSettings("ошибка разбора JSON")
        val json = try {
            val input = JSONTokener(text)
            val obj = input.nextValue()
            if (obj !is JSONObject || input.nextClean() != '\u0000') throw InvalidEngineSettings("ожидается объект JSON")
            if (allowTray && obj.has("dc_ip")) fromTray(obj) else obj
        } catch (_: JSONException) {
            throw InvalidEngineSettings("ошибка разбора JSON")
        } catch (_: StackOverflowError) {
            // Android's recursive JSONTokener has no nesting limit.
            throw InvalidEngineSettings("слишком глубокая вложенность JSON")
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
            autopilot = flag("autopilot", defaults.autopilot),
            dcRedirects = redirects,
            poolSize = number("pool_size", 0..16, defaults.poolSize),
            fallbackCfproxy = flag("fallback_cfproxy", defaults.fallbackCfproxy),
            cfDomains = domains("cfproxy_user_domains"),
            workerDomains = domains("cfproxy_worker_domains"),
            cfDomainsEnabled = flag("cfproxy_user_domain_enabled", defaults.cfDomainsEnabled),
            workerDomainsEnabled = flag("cfproxy_worker_enabled", defaults.workerDomainsEnabled),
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
