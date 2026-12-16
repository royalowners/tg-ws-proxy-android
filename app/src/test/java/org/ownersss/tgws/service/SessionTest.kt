package org.ownersss.tgws.service

import org.junit.Assert.*
import org.junit.Test
import org.ownersss.tgws.AppState
import org.ownersss.tgws.ProxyMode
import org.ownersss.tgws.Status

class SessionTest {
    private val secret = "0123456789abcdef".repeat(2)
    private val configured = AppState(secret = secret)

    @Test fun queuedRestartCannotUndoNotificationStop() {
        val running = configured.starting().opened(43, true)
        assertTrue(running.shouldStop(ProxyController.STOP))
        assertFalse(running.shouldStop(ProxyController.RESTART))
        assertFalse(running.network(false).shouldStop(ProxyController.RESTART))
        val stopping = running.copy(status = Status.STOPPING)
        assertTrue(stopping.shouldStop(ProxyController.RESTART))
        assertTrue(stopping.closed().shouldStop(ProxyController.RESTART))
        assertFalse(stopping.closed().shouldStop(ProxyController.START))
        assertFalse(stopping.closed().shouldStop(null)) // Android sticky recreation
    }

    @Test fun settingsCommitDoesNotCancelStickyStartup() {
        val edited = configured.starting().withSettings(2443, secret.reversed())
        assertEquals(Status.STARTING, edited.status)
        assertTrue(edited.opened(10L, true).link.endsWith("port=2443&secret=dd" + secret.reversed()))
        assertEquals(Status.STOPPED, configured.closed("Ошибка").withSettings(2443, secret).status)
    }

    @Test fun routeRemainsUsableWithoutAndroidValidation() {
        assertTrue(hasNetworkRoute(internet = true, captivePortal = false))
        assertFalse(hasNetworkRoute(internet = true, captivePortal = true))
        assertFalse(hasNetworkRoute(internet = false, captivePortal = false))
    }

    @Test fun switchingDefaultNetworkIgnoresLateCallbacksAndDuplicates() {
        val route = DefaultRoute<Int>()
        assertTrue(route.available(1))
        assertFalse(route.available(1))
        assertTrue(route.available(2))
        assertFalse(route.lost(1))
        assertFalse(route.capabilities(1, false))
        assertFalse(route.capabilities(2, true))
        assertTrue(route.online)
    }

    @Test fun reconnectAfterGapAndPortalRefreshesConnectionPools() {
        val route = DefaultRoute<Int>()
        route.available(1)
        assertTrue(route.lost(1))
        assertFalse(route.online)
        assertTrue(route.available(2))
        assertTrue(route.capabilities(2, false))
        assertFalse(route.available(2))
        assertFalse(route.online)
        assertTrue(route.capabilities(2, true))
        assertTrue(route.online)
    }

    @Test fun startWaitsForBind() {
        val starting = configured.starting()
        assertFalse(starting.bound)
        assertEquals("", starting.link)
        assertEquals(Status.STARTING, starting.network(true).status)
        val failed = starting.closed("Занят порт")
        assertEquals(Status.ERROR, failed.status)
        assertTrue(failed.idle)
        assertEquals(failed, failed.network(true))
        assertNull(failed.starting().error)
    }

    @Test fun lostNetworkDoesNotStopListenerOrRestartAfterManualStop() {
        val running = configured.starting().opened(43, true)
        val offline = running.network(false)
        assertEquals(Status.OFFLINE, offline.status)
        assertTrue(offline.bound)
        assertEquals(running, offline.network(true))
        val stopped = offline.closed()
        assertEquals(stopped, stopped.network(true))
        assertEquals(stopped, stopped.opened(45, true))
        assertEquals("", stopped.link)
    }

    @Test fun restartUsesCurrentSettingsAndResetsTraffic() {
        val first = configured.copy(mode = ProxyMode.EE).starting().opened(12, true).copy(sent = 50L, received = 25L)
        val next = first.closed().copy(port = 2443, secret = secret.reversed()).starting()
        assertEquals("", next.link)
        assertEquals(0L, next.sent)
        assertEquals(0L, next.received)
        val link = next.opened(50, true).link
        assertTrue(link.contains("port=2443&secret=ee" + secret.reversed()))
        assertFalse(link.contains(secret))
    }

    @Test fun connectionModeAppliesToLinksEvenAfterTraffic() {
        val running = configured.starting().opened(30, true).copy(received = 128L)
        val prefix = "tg://proxy?server=127.0.0.1&port=1443&secret="
        assertEquals(ProxyMode.DD, running.mode)
        assertEquals(prefix + "dd" + secret, running.link)
        val ee = running.copy(mode = ProxyMode.EE)
        assertEquals(prefix + "ee" + secret + "636c6f7564666c6172652e636f6d", ee.link)
        assertEquals(running.link, ee.copy(mode = ProxyMode.DD).link)
        assertEquals("", ee.closed().link)
    }

    @Test fun diagnosticsStayBoundedAndRedacted() {
        var state = configured
        repeat(200) { state = state.appendLog("line $it") }
        val logs = state.appendLog("secret=$secret " + configured.starting().opened(1, true).link).logs
        assertEquals(150, logs.size)
        assertEquals("line 51", logs.first())
        assertFalse(logs.last().contains(secret))
        assertFalse(logs.last().contains("tg://"))
    }

    @Test fun acceptsOnlyRawSecretOrLegacyDd() {
        assertEquals(secret, normalizeSecret("dd" + secret.uppercase()))
        assertEquals(secret, normalizeSecret("  $secret  "))
        assertNull(normalizeSecret("ee$secret"))
        assertNull(normalizeSecret(secret + "1"))
        assertNull(normalizeSecret("z".repeat(32)))
    }
}
