package org.ownersss.tgws.service

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.ownersss.tgws.core.EngineConfig
import java.io.File

class EngineSettingsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun missingOrEmptyConfigPreservesDefaults() {
        assertEquals(EngineConfig(), EngineSettings.read(folder.root))
        assertEquals(EngineConfig(), EngineSettings.parse("{}"))
        assertTrue(EngineSettings.parse("""{"dc_redirects": {}}""").dcRedirects.isEmpty())
    }

    @Test fun loadsPrivateConfigAndNormalizesDomainLists() {
        folder.newFile("engine.json").writeText("""
            {
                "dc_redirects": {"4":"149.154.167.220"},
                "pool_size": 0, "buffer_size": 32768,
                "cfproxy_user_domains": ["A.example.org", "b.example.org; a.example.org"],
                "cfproxy_worker_domains": "worker.example.net",
                "cfproxy_h2_media": false, "fallback_cfproxy": false,
                "force_test_dc": true, "proxy_protocol": true, "verbose": true,
                "fake_tls_domain": "News.Example.org",
                "log_max_mb": 2, "log_backups": 0, "disable_secure": true
            }
        """.trimIndent())
        val cfg = EngineSettings.read(folder.root)
        assertEquals(mapOf(4 to "149.154.167.220"), cfg.dcRedirects)
        assertEquals(0, cfg.poolSize)
        assertEquals(32, cfg.bufferKb)
        assertEquals("news.example.org", cfg.fakeTlsDomain)
        assertEquals(listOf("a.example.org", "b.example.org"), cfg.cfDomains)
        assertEquals(listOf("worker.example.net"), cfg.workerDomains)
        assertTrue(cfg.forceTestDc && cfg.proxyProtocol && cfg.verbose && cfg.disableSecure)
        assertFalse(cfg.fallbackCfproxy || cfg.h2Media)
        assertEquals(2, cfg.logMaxMb)
        assertEquals(0, cfg.logBackups)
    }

    @Test fun rejectsInvalidConfigWithoutExposingValues() {
        val cases = listOf(
            """{"host":"0.0.0.0"}""", """{"pool_size":17}""", """{"buffer_kb":1}""",
            """{"dc_redirects":{"2":"149.154.167.257"}}""", """{"dc_redirects":{"6":"1.1.1.1"}}""",
            """{"dc_redirects":{"2":"a.example.org"}}""", """{"verbose":"true"}""",
            """{"fake_tls_domain":"one.-two.net"}""", """{"cfproxy_user_domains":["secret://bad"]}""",
            """{"cfproxy_worker_domains":["example.org/path"]}""", """{"log_backups":9}""",
            """{"log_max_mb":-1}""", """{"buffer_size":16384,"buffer_kb":16}""",
            """{"proxy_protocol":null}""", """[]""", """{}{}""", """{"""
        )
        for (text in cases) {
            val error = assertThrows(InvalidEngineSettings::class.java) { EngineSettings.parse(text) }
            assertFalse(error.message.orEmpty().contains("secret"))
        }
        folder.newFile("engine.json").writeText(" ".repeat(65537))
        assertThrows(InvalidEngineSettings::class.java) { EngineSettings.read(folder.root) }
    }

    @Test fun rotatesAndClearsRedactedLogs() {
        val base = folder.root
        val active = File(base, "proxy.log")
        val backup = File(base, "proxy.log.1")
        val log = RotatingLog(base, 64, 1)
        val secret = "11223344556677889900aabbccddeeff"
        log.append("tg://proxy?secret=$secret")
        log.append("1".repeat(30) + " ok")
        log.append("2".repeat(30) + " ok")
        assertFalse(backup.readText().contains(secret))
        assertTrue(backup.readText().contains("[скрыто]"))
        assertTrue(active.readText().startsWith("22"))
        log.append("3".repeat(30) + " ok")
        assertTrue(backup.readText().startsWith("22"))
        assertFalse(File(base, "proxy.log.2").exists())
        RotatingLog.clear(base)
        assertFalse(backup.exists() || active.exists())
    }
}
