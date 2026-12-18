package org.ownersss.tgws.core

import kotlinx.coroutines.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.ownersss.tgws.freshSecret
import java.net.ServerSocket
import java.net.Socket

/** Explicit opt-in. Sends only the initial unencrypted MTProto nonce, without an account. */
class RouteTest {
    @Test fun liveRoutes() = runBlocking {
        assumeTrue(System.getenv("TGWS_ROUTES") == "1")
        val port = ServerSocket(0).use { it.localPort }
        val key = freshSecret()
        val defaults = EngineConfig()
        val config = defaults.copy(
            autopilot = System.getenv("TGWS_AUTOPILOT") == "1",
            dcRedirects = if (System.getenv("TGWS_REDIRECT_ALL") == "1")
                (1..5).associateWith { defaults.dcRedirects.getValue(2) } else defaults.dcRedirects,
            disableSecure = System.getenv("TGWS_PLAIN_CF") == "1"
        )
        val proxy = ProxyEngine(port, key, ::println, { _, _ -> }, config)
        try {
            proxy.start()
            val failed = (1..5).map { dc ->
                async(Dispatchers.IO) {
                    val result = runCatching {
                        Socket("127.0.0.1", port).use {
                            it.soTimeout = 30000
                            TestClient(key, dc).probe(it)
                        }
                    }
                    println("DC$dc: $result")
                    if (result.isFailure) dc else null
                }
            }.awaitAll().filterNotNull()
            check(failed.isEmpty()) { "No valid response from DCs $failed" }
        } finally {
            proxy.stop()
        }
    }
}
