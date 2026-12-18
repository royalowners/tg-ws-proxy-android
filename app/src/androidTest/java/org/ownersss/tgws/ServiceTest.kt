package org.ownersss.tgws

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*
import org.ownersss.tgws.service.ProxyController
import org.ownersss.tgws.service.EngineSettings
import kotlinx.coroutines.runBlocking
import java.net.ServerSocket
import java.net.InetAddress
import java.net.Socket

class ServiceTest {
    @get:Rule val activity = createAndroidComposeRule<MainActivity>()
    private val proxy = ProxyController
    private val state get() = proxy.state.value
    private fun waitFor(predicate: () -> Boolean) = activity.waitUntil(15000, predicate)
    private fun listener() = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))

    @Test fun engineEditsAreAppliedAtStartAndLockedWhileRunning() {
        waitFor { state.secret.isNotEmpty() }
        val original = state.engine
        val config = original.copy(poolSize = 0, fakeTlsDomain = "test.example.org", autopilot = !original.autopilot)
        try {
            assertNull(runBlocking { proxy.saveEngine(config) })
            assertEquals(config, EngineSettings.read(activity.activity.filesDir))
            proxy.start()
            waitFor { state.link.isNotEmpty() }
            assertEquals(config.fakeTlsDomain, state.fakeTlsDomain)
            assertEquals(config.autopilot, state.engine.autopilot)
            assertNotNull(runBlocking { proxy.saveEngine(original) })
            assertEquals(config, EngineSettings.read(activity.activity.filesDir))
            val link = state.link
            val started = state.startedAt
            proxy.setAutopilot(!config.autopilot)
            waitFor { state.status == Status.RUNNING && state.startedAt > started }
            assertEquals(link, state.link)
            assertEquals(config.copy(autopilot = !config.autopilot), EngineSettings.read(activity.activity.filesDir))
        } finally {
            proxy.stop()
            waitFor { state.status == Status.STOPPED || state.status == Status.ERROR }
            assertNull(runBlocking { proxy.saveEngine(original) })
            assertEquals(original, EngineSettings.read(activity.activity.filesDir))
        }
    }

    @Test fun liveThroughAndroidService() {
        val args = androidx.test.platform.app.InstrumentationRegistry.getArguments()
        org.junit.Assume.assumeTrue(args.getString("live") == "1")
        waitFor { state.secret.isNotEmpty() }
        val original = state.engine
        val pilot = args.getString("autopilot") == "1"
        try {
            if (pilot) assertNull(runBlocking { proxy.saveEngine(original.copy(autopilot = true)) })
            proxy.start()
            waitFor { state.status == Status.RUNNING }
            var bytes = 0
            val routes = mutableListOf(2 to true, 4 to false)
            if (args.getString("routes") == "1") routes.addAll(listOf(1 to false, 3 to true, 5 to false))
            for ((dc, framed) in routes) {
                val client = org.ownersss.tgws.core.TestClient(state.secret, dc, framed)
                bytes += Socket("127.0.0.1", state.port).use {
                    it.soTimeout = 25000
                    client.probe(it)
                }
                if (dc == 2 || dc == 4)
                    assertTrue(state.logs.toString(), state.logs.any { it.contains("DC$dc · WebSocket") })
            }
            waitFor { state.sent >= 94 && state.received >= bytes }
            if (pilot) assertTrue(state.logs.toString(), state.logs.any { "Автопилот · DC" in it })
        } finally {
            proxy.stop()
            waitFor { state.status == Status.STOPPED }
            if (pilot) assertNull(runBlocking { proxy.saveEngine(original) })
        }
    }

    // Opt in only on a disposable emulator with both Wi-Fi and cellular data.
    @Test fun handoverOnEmulator() {
        val registry = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        org.junit.Assume.assumeTrue(
            androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("handover") == "1" &&
                android.os.Build.MODEL.contains("sdk", ignoreCase = true)
        )
        val cm = registry.targetContext.getSystemService(android.net.ConnectivityManager::class.java)!!
        fun onTransport(type: Int) = cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(type) == true
        fun wifi(enabled: Boolean) {
            val command = if (enabled) "svc wifi enable" else "svc wifi disable"
            android.os.ParcelFileDescriptor.AutoCloseInputStream(
                registry.uiAutomation.executeShellCommand(command)
            ).use { it.readBytes() }
        }
        fun probe() {
            val client = org.ownersss.tgws.core.TestClient(state.secret, 2, true)
            Socket("127.0.0.1", state.port).use {
                it.soTimeout = 15000
                assertTrue(client.probe(it) > 0)
            }
        }
        val wireless = android.net.NetworkCapabilities.TRANSPORT_WIFI
        val mobile = android.net.NetworkCapabilities.TRANSPORT_CELLULAR
        waitFor { state.secret.isNotEmpty() && onTransport(wireless) }
        val original = state.engine
        try {
            assertNull(runBlocking { proxy.saveEngine(original.copy(autopilot = true)) })
            proxy.start()
            waitFor { state.status == Status.RUNNING }
            val since = state.startedAt
            probe()
            for (type in listOf(mobile, wireless)) {
                val previous = cm.activeNetwork
                val warmups = state.logs.count { it.contains("начальный буфер") }
                val count = state.logs.count { it.contains("Сеть изменилась") }
                wifi(type == wireless)
                waitFor {
                    onTransport(type) && cm.activeNetwork != previous && state.status == Status.RUNNING &&
                        state.logs.count { it.contains("Сеть изменилась") } > count
                }
                probe()
                assertTrue(state.logs.count { it.contains("начальный буфер") } > warmups)
                assertEquals(since, state.startedAt)
            }
        } finally {
            wifi(true)
            proxy.stop()
            waitFor { state.status == Status.STOPPED }
            assertNull(runBlocking { proxy.saveEngine(original) })
        }
    }

    @Test fun bindFailureRecoveryRestartAndStop() {
        waitFor { state.secret.isNotEmpty() }
        val original = state
        assertEquals(Status.STOPPED, original.status)
        try {
            val secret = freshSecret()
            listener().use { busy ->
                proxy.save(busy.localPort, secret)
                waitFor { state.secret == secret }
                proxy.start()
                waitFor { state.status == Status.ERROR }
                assertEquals("", state.link)
            }
            repeat(3) { index ->
                proxy.start()
                waitFor { state.link.isNotEmpty() }
                val since = state.startedAt
                val mode = if (index == 1) ProxyMode.EE else ProxyMode.DD
                proxy.setMode(mode)
                waitFor { state.mode == mode }
                assertEquals(since, state.startedAt)
                assertTrue(state.link.contains("port=${state.port}&secret=${mode.name.lowercase()}$secret"))
                Socket("127.0.0.1", state.port).close()
                proxy.restart()
                waitFor { state.startedAt > since && state.link.isNotEmpty() }
                assertEquals(mode, state.mode)
                proxy.stop()
                waitFor { state.status == Status.STOPPED }
                assertEquals("", state.link)
                assertFalse(state.logs.any { it.contains(secret) })
            }
        } finally {
            proxy.stop()
            waitFor { state.status == Status.STOPPED || state.status == Status.ERROR }
            proxy.save(original.port, original.secret)
            proxy.setMode(original.mode)
            waitFor { state.secret == original.secret && state.mode == original.mode }
        }
    }
}
