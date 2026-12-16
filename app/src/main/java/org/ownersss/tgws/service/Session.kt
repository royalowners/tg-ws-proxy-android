package org.ownersss.tgws.service

import org.ownersss.tgws.AppState
import org.ownersss.tgws.Status

private val hexSecret = Regex("(?i)(?:dd)?([0-9a-f]{32})")
private val sensitive = Regex("(?i)(?:tg://|https?://)\\S+|(?:secret\\s*=\\s*)\\S+|[a-f0-9]{32,}")

internal fun normalizeSecret(value: String): String? =
    hexSecret.matchEntire(value.trim())?.groupValues?.get(1)?.lowercase()

internal fun redact(message: String) = sensitive.replace(message, "[скрыто]").take(256)
    .replace('\n', ' ').replace('\r', ' ')

internal fun AppState.appendLog(message: String): AppState =
    copy(logs = logs.takeLast(149) + redact(message))

internal val AppState.idle get() = status == Status.STOPPED || status == Status.ERROR
internal val AppState.bound get() = status == Status.RUNNING || status == Status.OFFLINE

// A queued notification action must not revive a service the user just stopped.
internal fun AppState.shouldStop(action: String?) =
    action == ProxyController.STOP ||
        (action == ProxyController.RESTART && (idle || status == Status.STOPPING))

internal fun AppState.withSettings(port: Int, secret: String): AppState {
    val updated = copy(port = port, secret = secret)
    // A sticky service can begin starting while DataStore is committing an edit.
    return if (idle) updated.closed() else updated
}

internal fun hasNetworkRoute(internet: Boolean, captivePortal: Boolean): Boolean =
    internet && !captivePortal

/** Only transitions of the usable default route require a new set of connections. */
internal class DefaultRoute<T : Any> {
    private var current: T? = null
    var online = false
        private set

    fun available(network: T): Boolean {
        if (network == current) return false
        current = network
        online = true
        return true
    }

    fun capabilities(network: T, usable: Boolean): Boolean {
        if (network != current || usable == online) return false
        online = usable
        return true
    }

    fun lost(network: T): Boolean {
        if (network != current) return false
        current = null
        val changed = online
        online = false
        return changed
    }
}

internal fun AppState.starting() = copy(
    status = Status.STARTING, startedAt = 0L, sent = 0L, received = 0L, error = null
)

internal fun AppState.opened(now: Long, online: Boolean): AppState =
    if (status != Status.STARTING) this
    else copy(startedAt = now, status = if (online) Status.RUNNING else Status.OFFLINE)

internal fun AppState.network(online: Boolean): AppState {
    if (!bound || online == (status == Status.RUNNING)) return this
    return copy(status = if (online) Status.RUNNING else Status.OFFLINE)
}

internal fun AppState.closed(failure: String? = null) = copy(
    startedAt = 0L, error = failure, status = if (failure == null) Status.STOPPED else Status.ERROR
)
