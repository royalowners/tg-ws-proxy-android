package org.ownersss.tgws.service

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.ownersss.tgws.core.EngineConfig
import java.io.File

class EngineSettingsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun trayImportOnlyCopiesNetworkAndLogOptions() {
        val input = """{"dc_ip":["2:149.154.167.220"],"buf_kb":64,"secret":"keep-private",
            "host":"0.0.0.0","port":8888,"h2":false,"cfproxy_worker_enabled":false,
            "cfproxy_worker_domain":["demo.example.com"],"log_max_mb":1.5}"""
        assertThrows(InvalidEngineSettings::class.java) { EngineSettings.parse(input) }
        val config = EngineSettings.decode(input.byteInputStream(), allowTray = true)
        assertEquals(EngineConfig(dcRedirects = mapOf(2 to "149.154.167.220"), bufferKb = 64,
            h2Media = false, workerDomainsEnabled = false, workerDomains = listOf("demo.example.com"),
            logMaxMb = 2), config)
        assertTrue(config.effectiveWorkerDomains.isEmpty())
        val exported = EngineSettings.encode(config)
        assertFalse(exported.contains("keep-private"))
        assertEquals(config, EngineSettings.parse(exported))
        assertThrows(InvalidEngineSettings::class.java) {
            EngineSettings.parse(input.replace("149.154", "999.154"), allowTray = true)
        }
    }

    @Test fun missingOrEmptyConfigPreservesDefaults() {
        assertEquals(EngineConfig(), EngineSettings.read(folder.root))
        assertEquals(EngineConfig(), EngineSettings.parse("{}"))
        assertTrue(EngineSettings.parse("""{"dc_redirects": {}}""").dcRedirects.isEmpty())
    }

    @Test fun autopilotIsOptInAndPreservesManualOptions() {
        val previous = EngineSettings.parse("""{"pool_size":0,"cfproxy_tls_only":true}""")
        assertFalse(previous.autopilot)
        val enabled = previous.copy(autopilot = true)
        EngineSettings.save(folder.root, enabled)
        assertEquals(enabled, EngineSettings.read(folder.root))
        val exported = EngineSettings.encode(enabled)
        assertEquals(enabled, EngineSettings.decode(exported.byteInputStream(), allowTray = true))
        // Android overwrite is covered by ServiceTest. Windows renameTo cannot replace a file.
        val disabled = folder.newFolder("disabled")
        EngineSettings.save(disabled, enabled.copy(autopilot = false))
        assertEquals(previous, EngineSettings.read(disabled))
        assertThrows(InvalidEngineSettings::class.java) {
            EngineSettings.parse("""{"autopilot":"true"}""")
        }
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
        assertEquals(cfg, EngineSettings.parse(EngineSettings.encode(cfg)))
    }

    @Test fun writesValidatedConfigAndKeepsLastGoodFileOnError() {
        val config = EngineConfig(
            dcRedirects = emptyMap(), poolSize = 16, bufferKb = 4096,
            cfDomains = listOf("a.example.org"), workerDomains = listOf("worker.example.org"),
            cfTlsOnly = true, verbose = true, logMaxMb = 64, logBackups = 5
        )
        val saved = EngineSettings.save(folder.root, config.copy(cfDomains = listOf("A.Example.org", "a.example.org")))
        assertEquals(config, saved)
        assertEquals(saved, EngineSettings.read(folder.root))
        val encoded = EngineSettings.encode(config)
        assertFalse(encoded.contains("secret"))
        assertFalse(encoded.contains("port"))
        assertEquals(config, EngineSettings.decode(("\uFEFF" + encoded).byteInputStream()))
        assertThrows(InvalidEngineSettings::class.java) {
            EngineSettings.save(folder.root, config.copy(fakeTlsDomain = "https://invalid"))
        }
        assertEquals(config, EngineSettings.read(folder.root))
        assertEquals(listOf("engine.json"), folder.root.list()?.toList())
    }

    @Test fun boundsReadsEvenWhenContentProviderDoesNotReportLength() {
        val input = ("{}" + " ".repeat(100000)).byteInputStream()
        assertThrows(InvalidEngineSettings::class.java) { EngineSettings.decode(input) }
        assertEquals(100002 - 65537, input.available())
        assertThrows(InvalidEngineSettings::class.java) { EngineSettings.parse("{}\u0000{}") }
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
