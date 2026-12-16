package org.ownersss.tgws.core

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import okio.ByteString.Companion.decodeHex
import org.junit.Assert.*
import org.junit.Test

class RoutingTest {
    @Test fun domainSwitchesPreserveSavedListsAndRespectIndependentFallbacks() = runBlocking {
        val saved = EngineConfig(cfDomains = listOf("private.com"), workerDomains = listOf("worker.org"))
        val disabled = saved.copy(cfDomainsEnabled = false, workerDomainsEnabled = false)
        assertEquals(saved.cfDomains, disabled.cfDomains)
        assertEquals(saved.workerDomains, disabled.workerDomains)
        DomainDirectory(disabled, {}).use {
            assertTrue(it.domains().size >= 3)
            assertFalse("private.com" in it.domains())
        }
        WsRoutes(disabled, this, {}, { emptyList() }, {}).use {
            assertNull(it.worker(2, DC_DEFAULT_IPS.getValue(2), false))
        }
        val workersOnly = saved.copy(fallbackCfproxy = false)
        DomainDirectory(workersOnly, {}).use { assertTrue(it.domains().isEmpty()) }
        assertEquals(saved.workerDomains, workersOnly.effectiveWorkerDomains)
    }

    @Test fun singleCfDomainCanUseOtherPortDuringTimeoutCooldown() {
        val automatic = CfPreference(EngineConfig())
        assertFalse(automatic.initialTls(true, false, true))
        assertTrue(automatic.initialTls(false, false, true))
        automatic.success(false)
        assertTrue(automatic.initialTls(true, true, false))
        assertTrue(CfPreference(EngineConfig(cfTlsOnly = true)).initialTls(true, false, true))
        assertFalse(CfPreference(EngineConfig(disableSecure = true)).initialTls(true, true, false))
    }

    @Test fun workerOnlySwitchesPortOnTimeoutInAutomaticMode() = runBlocking {
        val timeout = WsFailure(null, java.net.SocketTimeoutException())
        val quota = WsFailure(429, java.io.IOException())
        suspend fun checkAttempts(config: EngineConfig, failure: WsFailure, expected: List<Boolean>) {
            val attempts = mutableListOf<Boolean>()
            val failures = mutableListOf<WsFailure>()
            val result = CfPreference(config).worker({ tls, report ->
                attempts.add(tls)
                report(failure)
                null
            }) { failures.add(it) }
            assertNull(result)
            assertEquals(expected, attempts)
            assertEquals(listOf(failure), failures)
        }
        checkAttempts(EngineConfig(), timeout, listOf(true, false))
        checkAttempts(EngineConfig(), quota, listOf(true))
        checkAttempts(EngineConfig(cfTlsOnly = true), timeout, listOf(true))
        checkAttempts(EngineConfig(disableSecure = true), timeout, listOf(false))
    }

    @Test fun workerSuccessIsRememberedIndependentlyAndExpires() = runBlocking {
        var now = 0L
        val preference = CfPreference(EngineConfig()) { now }
        val link = WsLink()
        val result = preference.worker({ tls, report ->
            if (tls) {
                report(WsFailure(null, java.net.SocketTimeoutException()))
                null
            } else link
        }) { fail() }
        assertSame(link, result)
        assertFalse(preference.tlsFirst())
        now = 30_000L
        assertTrue(preference.tlsFirst())
    }

    @Test fun cfPreferenceExpiresAndExplicitPolicyAlwaysWins() {
        var now = 0L
        val automatic = CfPreference(EngineConfig()) { now }
        assertTrue(automatic.tlsFirst())
        assertFalse(automatic.tls(true, 1))
        assertTrue(automatic.tls(true, 2))
        automatic.success(false)
        assertFalse(automatic.tlsFirst())
        now = 30_000L
        assertTrue(automatic.tlsFirst())
        assertTrue(CfPreference(EngineConfig(cfTlsOnly = true)).tls(true, 1))
        assertFalse(CfPreference(EngineConfig(disableSecure = true)).tls(false, 1))
    }

    @Test fun domainRefreshRejectsBrokenListsAndRespectsExplicitDomains() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("A.org\nb.org\nb.org\nc.org\nnot a name\n127.0.0.1"))
            server.enqueue(MockResponse().setBody("oops\nd.org"))
            val url = server.url("/list").toString()
            DomainDirectory(EngineConfig(), {}, url).use { directory ->
                assertTrue(directory.domains().size >= 3)
                assertTrue(directory.domains().all { it.endsWith(".co.uk") })
                repeat(2) {
                    directory.refresh()
                    assertEquals(listOf("a.org", "b.org", "c.org"), directory.domains())
                }
            }
            val manual = listOf("private.com")
            DomainDirectory(EngineConfig(cfDomains = manual), {}, url).use {
                it.refresh()
                assertEquals(manual, it.domains())
            }
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun timeoutsAllowOneProbeAndWorkerQuotaSurvivesNetworkChanges() {
        var now = 0L
        val balancer = Balancer { now }
        val hosts = listOf("a.org", "b.org")
        balancer.remember(2, "b.org")
        assertEquals("b.org", balancer.candidates(2, hosts).first())
        balancer.finish("b.org", true)
        assertEquals(listOf("a.org"), balancer.candidates(2, hosts))
        now = 30_000
        assertTrue(balancer.acquire("b.org"))
        assertFalse(balancer.acquire("b.org"))
        balancer.finish("b.org", false)
        assertTrue(balancer.acquire("b.org"))
        val limits = WorkerLimits({ now }, { now })
        limits.failed("a.org", 429)
        limits.failed("b.org", 503)
        assertTrue(limits.available(hosts).isEmpty())
        limits.networkChanged()
        assertEquals(listOf("b.org"), limits.available(hosts))
        now = 86_400_000
        assertEquals(2, limits.available(hosts).size)
    }

    @Test fun tcpTimeoutGrowsAndResetsAfterSuccess() {
        var now = 0L
        val gate = TcpBackoff { now }
        for (seconds in listOf(30, 60, 120, 240, 480, 960, 1920, 3600, 3600)) {
            assertTrue(gate.begin("dc"))
            assertFalse(gate.begin("dc"))
            assertEquals(seconds, gate.failure("dc"))
            assertFalse(gate.begin("dc"))
            now += seconds * 1000
        }
        gate.success("dc")
        assertTrue(gate.begin("dc"))
        assertEquals(30, gate.failure("dc"))
        assertEquals(3600000L, WsPool.backoff(100))
    }

    @Test fun poolTransfersEachLinkOnlyOnceAndClosesExpiredSockets() = runBlocking {
        MockWebServer().use { server ->
            repeat(2) { server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {})) }
            val request = Request.Builder().url(server.url("/apiws")).build()
            val client = OkHttpClient()
            val prepared = Channel<WsLink>(2)
            var now = 0L
            var count = 0
            val pool = WsPool(this, 1, 120000, { now }) {
                if (++count > 2) return@WsPool null
                val link = WsLink()
                link.open(client, request, 3000)
                prepared.trySend(link)
                link
            }
            try {
                withTimeout(7000) {
                    pool.warmup()
                    val first = prepared.receive()
                    assertSame(first, pool.take())
                    first.use {
                        assertTrue(it.attach({}, {}))
                        assertFalse(it.attach({}, {}))
                        assertNull(pool.take())
                        val second = prepared.receive()
                        now = 120000
                        assertNull(pool.take())
                        assertFalse(second.ready)
                    }
                }
            } finally {
                pool.close()
                client.connectionPool.evictAll()
            }
        }
    }

    @Test fun authenticatedReplayIsRejectedBeforeReply() {
        val secret = "aa".repeat(16)
        val key = secret.decodeHex().toByteArray()
        val cache = ReplayCache()
        val bytes = TestClient(secret).hello(System.currentTimeMillis() / 1000)
        val output = Buffer()
        assertThrows(SecretMismatch::class.java) { LocalStream(Buffer().write(bytes), output, ByteArray(16), cache) }
        LocalStream(Buffer().write(bytes), output, key, cache)
        val size = output.size
        assertTrue(size > 0)
        assertThrows(ReplayedHello::class.java) { LocalStream(Buffer().write(bytes), output, key, cache) }
        assertEquals(size, output.size)
    }

    @Test fun proxyHeaderIsBoundedAndPreservesFollowingBytes() {
        val source = Buffer().writeUtf8("PROXY TCP4 127.0.0.1 127.0.0.1 123 1443\r\nnext")
        readProxyHeader(source)
        assertEquals("next", source.readUtf8())
        for (bad in listOf("PROXY UNKNOWN " + "x".repeat(100), "PROXY TCP4 x y -1 1443", "GET /")) {
            assertThrows(IllegalArgumentException::class.java) { readProxyHeader(Buffer().writeUtf8(bad + "\r\n")) }
        }
    }

    @Test fun testDcRetainsMediaSignAndRejectsUnsupportedDc() {
        fun transport(dc: Int): Transport {
            val key = ByteArray(16)
            val header = randomInit()
            Buffer().writeInt(0xdddddddd.toInt()).writeShortLe(dc).readByteArray().copyInto(header, 56)
            ctr(header, key).update(header).copyInto(header, 56, 56)
            return Transport(header, key)
        }
        assertTrue(transport(10001).test)
        assertEquals(-3, transport(-10003).dc)
        assertThrows(IllegalArgumentException::class.java) { transport(10004) }
    }
}
