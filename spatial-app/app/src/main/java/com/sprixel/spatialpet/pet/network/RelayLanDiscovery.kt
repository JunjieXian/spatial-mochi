package com.sprixel.spatialpet.pet.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

enum class DiscoverySource(val rank: Int) {
    UDP_BROADCAST(0),
    LOCAL_PRIORITY(1),
    LAN_SUBNET_SCAN(2),
}

data class DiscoveredRelayServer(
    val host: String,
    val port: Int,
    val wsUrl: String,
    val hostName: String = "",
    val source: DiscoverySource,
    val latencyMs: Long = 0L,
    val advertisedAddresses: List<String> = emptyList(),
)

/**
 * Discovers running `relay-server` instances via a hybrid strategy:
 * 1. UDP broadcast probes (`spatialpet_discover` -> `spatialpet_relay`)
 * 2. Priority probes (`10.0.2.2`, `127.0.0.1`, plus caller-provided hosts)
 * 3. Parallel `/24` LAN HTTP `/api/health` sweep as fallback when UDP broadcast is filtered
 */
class RelayLanDiscovery(
    private val httpClient: OkHttpClient = defaultDiscoveryClient(),
    private val ownsHttpClient: Boolean = true,
    private val defaultPort: Int = RelayAddressParser.DEFAULT_RELAY_PORT,
    private val udpDiscoveryPort: Int = DEFAULT_UDP_DISCOVERY_PORT,
) {
    fun discover(
        priorityHosts: List<String> = emptyList(),
        port: Int = defaultPort,
    ): Flow<List<DiscoveredRelayServer>> =
        channelFlow {
            val discoveredByUrl = ConcurrentHashMap<String, DiscoveredRelayServer>()
            val lock = Any()

            suspend fun publish(server: DiscoveredRelayServer) {
                val snapshot =
                    synchronized(lock) {
                        val existing = discoveredByUrl[server.wsUrl]
                        val merged =
                            if (existing == null) {
                                server
                            } else {
                                DiscoveredRelayServer(
                                    host = server.host,
                                    port = server.port,
                                    wsUrl = server.wsUrl,
                                    hostName = server.hostName.ifBlank { existing.hostName },
                                    source =
                                        if (server.source.rank <= existing.source.rank) {
                                            server.source
                                        } else {
                                            existing.source
                                        },
                                    latencyMs =
                                        if (existing.latencyMs > 0L && server.latencyMs > 0L) {
                                            minOf(existing.latencyMs, server.latencyMs)
                                        } else {
                                            maxOf(existing.latencyMs, server.latencyMs)
                                        },
                                )
                            }
                        discoveredByUrl[server.wsUrl] = merged
                        discoveredByUrl.values.sortedWith(
                            compareBy<DiscoveredRelayServer>(
                                { it.source.rank },
                                { it.latencyMs },
                                { it.host },
                            ),
                        )
                    }
                send(snapshot)
            }

            val (localIps, broadcastIps) = getLocalNetworkInfo()
            val priorityList =
                (listOf("10.0.2.2", "127.0.0.1") + priorityHosts)
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()

            coroutineScope {
                launch {
                    runUdpBroadcastDiscovery(
                        broadcastIps = broadcastIps,
                        onDiscovered = { udpCandidate ->
                            val verified =
                                probeHttpHealth(
                                    host = udpCandidate.host,
                                    port = udpCandidate.port,
                                    source = DiscoverySource.UDP_BROADCAST,
                                ) ?: udpCandidate.advertisedAddresses
                                    .asSequence()
                                    .filter { it.isNotBlank() && it != udpCandidate.host }
                                    .mapNotNull { altHost ->
                                        probeHttpHealth(
                                            host = altHost,
                                            port = udpCandidate.port,
                                            source = DiscoverySource.UDP_BROADCAST,
                                        )
                                    }.firstOrNull()
                            if (verified != null) {
                                publish(
                                    verified.copy(
                                        hostName = verified.hostName.ifBlank { udpCandidate.hostName },
                                        source = DiscoverySource.UDP_BROADCAST,
                                    ),
                                )
                            }
                        },
                    )
                }

                launch {
                    coroutineScope {
                        for (host in priorityList) {
                            launch {
                                val hit = probeHttpHealth(host, port, DiscoverySource.LOCAL_PRIORITY)
                                if (hit != null) publish(hit)
                            }
                        }
                    }
                }

                launch {
                    val excluded = (priorityList + localIps).toSet()
                    val scanHosts = buildSubnetScanHosts(localIps, excludedHosts = excluded)
                    val semaphore = Semaphore(SCAN_CONCURRENCY)
                    coroutineScope {
                        for (candidateHost in scanHosts) {
                            launch {
                                semaphore.withPermit {
                                    if (!isActive) return@withPermit
                                    val candidateWs = "ws://$candidateHost:$port${RelayAddressParser.DEFAULT_WS_PATH}"
                                    if (discoveredByUrl.containsKey(candidateWs)) return@withPermit
                                    val hit = probeHttpHealth(candidateHost, port, DiscoverySource.LAN_SUBNET_SCAN)
                                    if (hit != null) publish(hit)
                                }
                            }
                        }
                    }
                }
            }

            send(
                synchronized(lock) {
                    discoveredByUrl.values.sortedWith(
                        compareBy<DiscoveredRelayServer>(
                            { it.source.rank },
                            { it.latencyMs },
                            { it.host },
                        ),
                    )
                },
            )
        }.flowOn(Dispatchers.IO)

    private suspend fun runUdpBroadcastDiscovery(
        broadcastIps: List<String>,
        onDiscovered: suspend (DiscoveredRelayServer) -> Unit,
    ) = coroutineScope {
        val socket =
            runCatching {
                DatagramSocket().apply {
                    broadcast = true
                    soTimeout = UDP_SOCKET_TIMEOUT_MS
                }
            }.getOrNull() ?: return@coroutineScope

        try {
            val probeBytes = UDP_DISCOVERY_REQUEST.toByteArray(Charsets.UTF_8)
            val targets = (listOf("255.255.255.255") + broadcastIps).distinct()
            for (targetIp in targets) {
                runCatching {
                    val address = InetAddress.getByName(targetIp)
                    socket.send(DatagramPacket(probeBytes, probeBytes.size, address, udpDiscoveryPort))
                }
            }

            val deadlineMs = System.currentTimeMillis() + UDP_LISTEN_WINDOW_MS
            val buffer = ByteArray(UDP_MAX_PACKET_BYTES)
            val seenEndpoints = HashSet<String>()
            while (isActive && System.currentTimeMillis() < deadlineMs) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: Throwable) {
                    break
                }
                val senderIp = packet.address?.hostAddress.orEmpty()
                val payload = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                val parsed = parseUdpDiscoveryResponse(payload, senderIp) ?: continue
                if (seenEndpoints.add("${parsed.host}:${parsed.port}")) {
                    launch { onDiscovered(parsed) }
                }
            }
        } finally {
            runCatching { socket.close() }
        }
    }

    internal fun probeHttpHealth(
        host: String,
        port: Int,
        source: DiscoverySource,
    ): DiscoveredRelayServer? {
        if (port !in 1..65535 || host.isBlank()) return null
        val formattedHost = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
        val healthUrl = "http://$formattedHost:$port/api/health"
        val request = Request.Builder().url(healthUrl).get().build()
        val startedNs = System.nanoTime()
        return runCatching {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val bodyText = response.body?.string() ?: return@use null
                val latencyMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1L)
                parseHealthResponse(
                    host = host,
                    port = port,
                    jsonText = bodyText,
                    source = source,
                    latencyMs = latencyMs,
                )
            }
        }.getOrNull()
    }

    fun shutdown() {
        if (!ownsHttpClient) return
        runCatching { httpClient.dispatcher.cancelAll() }
        runCatching { httpClient.dispatcher.executorService.shutdown() }
        runCatching { httpClient.connectionPool.evictAll() }
    }

    companion object {
        const val DEFAULT_UDP_DISCOVERY_PORT: Int = 8766
        const val UDP_DISCOVERY_REQUEST: String = """{"type":"spatialpet_discover","version":1}"""
        const val UDP_LISTEN_WINDOW_MS: Long = 900L
        private const val UDP_SOCKET_TIMEOUT_MS: Int = 250
        private const val UDP_MAX_PACKET_BYTES: Int = 2048
        private const val SCAN_CONCURRENCY: Int = 48

        fun defaultDiscoveryClient(): OkHttpClient =
            OkHttpClient.Builder()
                .connectTimeout(350L, TimeUnit.MILLISECONDS)
                .readTimeout(500L, TimeUnit.MILLISECONDS)
                .writeTimeout(500L, TimeUnit.MILLISECONDS)
                .retryOnConnectionFailure(false)
                .build()

        fun parseUdpDiscoveryResponse(
            payload: String,
            senderIp: String,
        ): DiscoveredRelayServer? {
            val root = runCatching { JSONObject(payload) }.getOrNull() ?: return null
            if (root.optString("type") != "spatialpet_relay") return null
            val port = root.optInt("port", -1)
            if (port !in 1..65535) return null

            val advertisedAddresses = mutableListOf<String>()
            val addressesArr = root.optJSONArray("addresses")
            if (addressesArr != null) {
                for (i in 0 until addressesArr.length()) {
                    val addr = addressesArr.optString(i, "").trim()
                    if (addr.isNotEmpty()) advertisedAddresses.add(addr)
                }
            }

            val host = senderIp.trim().ifEmpty { advertisedAddresses.firstOrNull().orEmpty() }
            if (host.isEmpty()) return null
            val wsPath = normalizeWsPath(root.optString("wsPath", RelayAddressParser.DEFAULT_WS_PATH))
            val hostName = root.optString("hostName", "").trim()
            val formattedHost = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host

            return DiscoveredRelayServer(
                host = host,
                port = port,
                wsUrl = "ws://$formattedHost:$port$wsPath",
                hostName = hostName,
                source = DiscoverySource.UDP_BROADCAST,
                latencyMs = 1L,
                advertisedAddresses = advertisedAddresses,
            )
        }

        fun parseHealthResponse(
            host: String,
            port: Int,
            jsonText: String,
            source: DiscoverySource,
            latencyMs: Long,
        ): DiscoveredRelayServer? {
            val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
            if (!root.optBoolean("ok", false)) return null
            val isRelayService = root.optString("service") == "spatialpet-relay"
            val isLegacyRelayHealth = root.has("uptimeMs") && root.has("wsClients")
            if (!isRelayService && !isLegacyRelayHealth) return null

            val wsPath = normalizeWsPath(root.optString("wsPath", RelayAddressParser.DEFAULT_WS_PATH))
            val hostName = root.optString("hostName", "").trim()
            val formattedHost = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host

            return DiscoveredRelayServer(
                host = host,
                port = port,
                wsUrl = "ws://$formattedHost:$port$wsPath",
                hostName = hostName,
                source = source,
                latencyMs = latencyMs.coerceAtLeast(1L),
            )
        }

        fun isPrivateLanIpv4(ip: String): Boolean {
            val parts = ip.trim().split('.')
            if (parts.size != 4) return false
            val octets = parts.map { it.toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 }) return false
            val (a, b, c, _) = octets
            if (a == 10 && b == 0 && c == 2) return false
            return when {
                a == 192 && b == 168 -> true
                a == 10 -> true
                a == 172 && b in 16..31 -> true
                else -> false
            }
        }

        fun buildSubnetScanHosts(
            localIpv4Addresses: Collection<String>,
            excludedHosts: Set<String> = emptySet(),
            maxSubnets: Int = 2,
        ): List<String> {
            val prefixes =
                localIpv4Addresses
                    .asSequence()
                    .map { it.trim() }
                    .filter { isPrivateLanIpv4(it) }
                    .map { it.substringBeforeLast('.') }
                    .distinct()
                    .take(maxSubnets.coerceAtLeast(0))
                    .toList()

            val skip = (excludedHosts + localIpv4Addresses).map { it.trim() }.toSet()
            val hosts = ArrayList<String>(prefixes.size * 254)
            for (prefix in prefixes) {
                for (lastOctet in 1..254) {
                    val candidate = "$prefix.$lastOctet"
                    if (candidate !in skip) {
                        hosts.add(candidate)
                    }
                }
            }
            return hosts
        }

        fun getLocalNetworkInfo(): Pair<List<String>, List<String>> {
            val localIps = linkedSetOf<String>()
            val broadcastIps = linkedSetOf<String>()
            runCatching {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
                while (interfaces.hasMoreElements()) {
                    val iface = interfaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    for (interfaceAddr in iface.interfaceAddresses) {
                        val addr = interfaceAddr.address
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            addr.hostAddress?.let { localIps.add(it) }
                            interfaceAddr.broadcast?.hostAddress?.let { broadcastIps.add(it) }
                        }
                    }
                }
            }
            return localIps.toList() to broadcastIps.toList()
        }

        private fun normalizeWsPath(rawPath: String?): String {
            val trimmed = rawPath?.trim().orEmpty()
            if (trimmed.isEmpty() || trimmed == "/") return RelayAddressParser.DEFAULT_WS_PATH
            return if (trimmed.startsWith("/")) trimmed else "/$trimmed"
        }
    }
}
