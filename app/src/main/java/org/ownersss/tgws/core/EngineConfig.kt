package org.ownersss.tgws.core

internal val DC_DEFAULT_IPS = mapOf(
    1 to "149.154.175.50", 2 to "149.154.167.51", 3 to "149.154.175.100",
    4 to "149.154.167.91", 5 to "149.154.171.5", 203 to "91.105.192.100"
)
internal val DC_TEST_IPS = mapOf(1 to "149.154.175.10", 2 to "149.154.167.40", 3 to "149.154.175.117")

data class EngineConfig(
    val dcRedirects: Map<Int, String> = mapOf(2 to "149.154.167.220", 4 to "149.154.167.220"),
    val poolSize: Int = 2,
    val fallbackCfproxy: Boolean = true,
    val cfDomains: List<String> = emptyList(),
    val workerDomains: List<String> = emptyList(),
    val h2Media: Boolean = true,
    val disableSecure: Boolean = false,
    val cfTlsOnly: Boolean = false,
    val forceTestDc: Boolean = false,
    val bufferKb: Int = 256,
    val fakeTlsDomain: String = "cloudflare.com",
    val proxyProtocol: Boolean = false,
    val verbose: Boolean = false,
    val logMaxMb: Int = 0,
    val logBackups: Int = 1,
    val cfDomainsEnabled: Boolean = true,
    val workerDomainsEnabled: Boolean = true,
    val autopilot: Boolean = false
) {
    val effectiveCfDomains get() = if (cfDomainsEnabled) cfDomains else emptyList()
    val effectiveWorkerDomains get() = if (workerDomainsEnabled) workerDomains else emptyList()

    init {
        require(!(disableSecure && cfTlsOnly))
        require(poolSize in 0..16 && bufferKb in 8..4096)
        require(logMaxMb in 0..64 && logBackups in 0..5)
    }
}
