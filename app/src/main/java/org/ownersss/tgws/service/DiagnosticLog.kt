package org.ownersss.tgws.service

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException

/** One bounded writer for all sessions. Files stay in the app's private directory. */
internal class DiagnosticLog(private val dir: File, private val scope: CoroutineScope) {
    @Volatile private var sink: RotatingLog? = null
    private val pending by lazy {
        Channel<() -> Unit>(256).also { queue ->
            scope.launch(Dispatchers.IO) {
                for (operation in queue) {
                    try {
                        operation()
                    } catch (_: IOException) {
                        // Diagnostics are best effort. A full disk must not interrupt the proxy.
                    }
                }
            }
        }
    }

    fun configure(maxMb: Int, backups: Int) {
        sink = if (maxMb > 0) RotatingLog(dir, maxMb * 1024 * 1024, backups) else null
    }

    fun append(message: String) {
        val target = sink ?: return
        pending.trySend { target.append(message) }
    }

    fun clear() {
        scope.launch { pending.send { RotatingLog.clear(dir) } }
    }
}

internal class RotatingLog(private val dir: File, private val maxBytes: Int, private val backups: Int) {
    private val active = File(dir, "proxy.log")
    fun append(message: String) {
        val entry = (redact(message) + "\n").toByteArray()
        if (active.length() + entry.size > maxBytes) {
            if (backups == 0) {
                active.writeBytes(entry)
                return
            }
            for (i in backups downTo 1) {
                val from = if (i == 1) active else File(dir, "proxy.log.${i - 1}")
                val to = File(dir, "proxy.log.$i")
                if (!from.exists()) continue
                if (to.exists() && !to.delete()) return
                if (!from.renameTo(to)) return
            }
        }
        active.appendBytes(entry)
    }

    companion object {
        fun clear(dir: File) {
            File(dir, "proxy.log").delete()
            for (i in 1..5) File(dir, "proxy.log.$i").delete()
        }
    }
}
