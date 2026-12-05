package dev.player.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL

/** A server found on the local network. [address] is what goes in the settings field. */
data class DiscoveredServer(val kind: Kind, val host: String, val port: Int, val detail: String) {
    /** What a server is found for: TorrServer, or one of player-sync's two features. */
    enum class Kind { TorrServer, Sync, Catalog }
    val address: String get() = "$host:$port"
}

/**
 * Finds TorrServer, player-sync and Lampac on the TV's own network. Neither server announces itself, so
 * this asks every address in the subnet (at most a /24) on the default ports. Same rules as the
 * Apple apps' ServerDiscovery (which doesn't look for Lampac: only the TV watches online).
 */
object ServerDiscovery {
    const val TORRSERVER_PORT = 8090
    const val SYNC_PORT = 8095
    const val LAMPAC_PORT = 9118
    private const val CONNECT_TIMEOUT_MS = 1_200
    private const val READ_TIMEOUT_MS = 1_500

    /** Emits servers as they answer; completes when every address has been tried. */
    fun scan(
        hosts: List<String> = candidateHosts(),
        maxConcurrent: Int = 64,
        fetch: (String) -> String? = ::get,
    ): Flow<DiscoveredServer> = channelFlow {
        val permits = Semaphore(maxConcurrent)
        for (host in hosts) {
            launch {
                permits.withPermit {
                    coroutineScope {
                        val torr = async { probeTorrServer(host, fetch) }
                        val sync = async { probeSync(host, fetch) }
                        val lampac = async { probeLampac(host, fetch) }
                        torr.await()?.let { send(it) }
                        sync.await().forEach { send(it) }
                        lampac.await()?.let { send(it) }
                    }
                }
            }
        }
    }.flowOn(probeDispatcher)

    /** Probes block a thread each (three per host); give them their own pool rather than
     *  crowding the shared IO threads that sync and playback use. */
    private val probeDispatcher = Dispatchers.IO.limitedParallelism(128)

    private fun probeTorrServer(host: String, fetch: (String) -> String?): DiscoveredServer? =
        fetch("http://$host:$TORRSERVER_PORT/echo")?.let(::parseEcho)
            ?.let { DiscoveredServer(DiscoveredServer.Kind.TorrServer, host, TORRSERVER_PORT, it) }

    /** player-sync answers once for each feature it runs: progress sync, the online catalog, or both. */
    private fun probeSync(host: String, fetch: (String) -> String?): List<DiscoveredServer> {
        val body = fetch("http://$host:$SYNC_PORT/v1/health") ?: return emptyList()
        val detail = parseHealth(body) ?: return emptyList()
        return features(body).map { DiscoveredServer(it, host, SYNC_PORT, detail) }
    }

    /** Lampac lists its online providers for a title; that's the catalog too, asked directly. */
    private fun probeLampac(host: String, fetch: (String) -> String?): DiscoveredServer? =
        fetch("http://$host:$LAMPAC_PORT/lite/events?title=test")?.takeIf(::isLampacEvents)
            ?.let { DiscoveredServer(DiscoveredServer.Kind.Catalog, host, LAMPAC_PORT, "Lampac") }

    /** The start of Lampac's provider list (the answer is cut at 4 KB, so not parsed whole). */
    fun isLampacEvents(body: String): Boolean = body.trimStart().startsWith("[") && "\"balanser\"" in body

    /** Body of a 200 response, or null for anything else (refused, timeout, other status). */
    private fun get(url: String): String? = runCatching {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            if (conn.responseCode != 200) return null
            // Read at most 4 KB: a misbehaving server on these ports mustn't stall the scan.
            conn.inputStream.use { input ->
                val buf = ByteArray(4096)
                var n = 0
                while (n < buf.size) {
                    val r = input.read(buf, n, buf.size - n)
                    if (r < 0) break
                    n += r
                }
                buf.decodeToString(0, n)
            }
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    /** TorrServer's /echo answers with its bare version ("MatriX.152"); HTML or JSON is something else. */
    fun parseEcho(body: String): String? {
        val text = body.take(256).trim()
        return text.takeIf { it.isNotEmpty() && it.length <= 48 && '<' !in it && '{' !in it }
    }

    /** player-sync's /v1/health: {"ok": true, "version": 1, "seq": N}. */
    fun parseHealth(body: String): String? = runCatching {
        val obj = JSONObject(body)
        if (!obj.optBoolean("ok") || obj.opt("seq") !is Int && obj.opt("seq") !is Long) return null
        "player-sync v${obj.optInt("version", 1)}"
    }.getOrNull()

    /**
     * The features a player-sync server runs, from its /v1/health. One from before the two were
     * told apart says nothing: it always syncs, and may have the catalog (only trying it tells).
     */
    fun features(body: String): Set<DiscoveredServer.Kind> = runCatching {
        val obj = JSONObject(body)
        buildSet {
            if (obj.optBoolean("sync", true)) add(DiscoveredServer.Kind.Sync)
            if (obj.optBoolean("catalog", false)) add(DiscoveredServer.Kind.Catalog)
        }
    }.getOrDefault(emptySet())

    // Addresses to try

    /** Hosts on every active private IPv4 interface, this device first. */
    fun candidateHosts(): List<String> {
        val result = LinkedHashSet<String>()
        runCatching {
            for (nif in NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()) {
                if (!nif.isUp || nif.isLoopback) continue
                for (ia in nif.interfaceAddresses) {
                    val addr = ia.address as? Inet4Address ?: continue
                    val ip = addr.address.fold(0L) { acc, b -> acc shl 8 or (b.toLong() and 0xFF) }
                    result += hostsNear(ip, ia.networkPrefixLength.toInt())
                }
            }
        }
        return result.toList()
    }

    /** Empty for public addresses and point-to-point links; subnets wider than /24 are narrowed. */
    fun hostsNear(ip: Long, prefixLength: Int): List<String> {
        if (!isPrivate(ip) || prefixLength !in 0..30) return emptyList()
        val prefix = maxOf(prefixLength, 24)
        val mask = (0xFFFF_FFFFL shl (32 - prefix)) and 0xFFFF_FFFFL
        val network = ip and mask
        val broadcast = network or (mask.inv() and 0xFFFF_FFFFL)
        return ((network + 1) until broadcast)
            .sortedBy { kotlin.math.abs(it - ip) } // nearby first
            .map(::format)
    }

    fun isPrivate(ip: Long): Boolean =
        ip and 0xFF00_0000L == 0x0A00_0000L ||   // 10.0.0.0/8
            ip and 0xFFF0_0000L == 0xAC10_0000L || // 172.16.0.0/12
            ip and 0xFFFF_0000L == 0xC0A8_0000L    // 192.168.0.0/16

    fun format(ip: Long): String = "${ip shr 24 and 0xFF}.${ip shr 16 and 0xFF}.${ip shr 8 and 0xFF}.${ip and 0xFF}"
}
