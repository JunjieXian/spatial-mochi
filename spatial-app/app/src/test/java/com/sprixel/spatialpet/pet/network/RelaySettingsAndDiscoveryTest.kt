package com.sprixel.spatialpet.pet.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class RelaySettingsAndDiscoveryTest {
    @Test
    fun relayAddressParser_handlesIpv4PortsUrlsIpv6AndInvalidInputs() {
        val bareIp = RelayAddressParser.parseManualInput("192.168.1.42", "")
        assertTrue(bareIp is RelayAddressParseResult.Valid)
        assertEquals("ws://192.168.1.42:8765/ws", (bareIp as RelayAddressParseResult.Valid).endpoint.wsUrl)

        val ipAndPort = RelayAddressParser.parseManualInput("192.168.1.42", "9001")
        assertEquals("ws://192.168.1.42:9001/ws", (ipAndPort as RelayAddressParseResult.Valid).endpoint.wsUrl)

        val hostColonPort = RelayAddressParser.parseManualInput("192.168.1.42:9123", "8765")
        assertEquals("ws://192.168.1.42:9123/ws", (hostColonPort as RelayAddressParseResult.Valid).endpoint.wsUrl)

        val fullWsNoPath = RelayAddressParser.parseManualInput("ws://10.0.2.2:8765", "")
        assertEquals("ws://10.0.2.2:8765/ws", (fullWsNoPath as RelayAddressParseResult.Valid).endpoint.wsUrl)

        val fullWss = RelayAddressParser.parseManualInput("wss://relay.example.com/custom", "")
        assertEquals("wss://relay.example.com:443/custom", (fullWss as RelayAddressParseResult.Valid).endpoint.wsUrl)

        val ipv6 = RelayAddressParser.parseManualInput("::1", "8765")
        assertEquals("ws://[::1]:8765/ws", (ipv6 as RelayAddressParseResult.Valid).endpoint.wsUrl)

        assertEquals("192.168.1.42" to "9123", RelayAddressParser.extractHostAndPort("ws://192.168.1.42:9123/ws"))

        assertEquals(
            RelayAddressParseResult.Invalid(RelayAddressError.EMPTY_HOST),
            RelayAddressParser.parseManualInput("   ", "8765"),
        )
        assertEquals(
            RelayAddressParseResult.Invalid(RelayAddressError.INVALID_PORT),
            RelayAddressParser.parseManualInput("192.168.1.42", "70000"),
        )
        assertEquals(
            RelayAddressParseResult.Invalid(RelayAddressError.INVALID_PORT),
            RelayAddressParser.parseManualInput("192.168.1.42:0", ""),
        )
        assertEquals(
            RelayAddressParseResult.Invalid(RelayAddressError.UNSUPPORTED_SCHEME),
            RelayAddressParser.parseManualInput("http://192.168.1.42:8765", ""),
        )
        assertEquals(
            RelayAddressParseResult.Invalid(RelayAddressError.INVALID_HOST),
            RelayAddressParser.parseManualInput("ws://[", ""),
        )
    }

    @Test
    fun relayWebSocketClient_updateConfigReconnectsIgnoresStaleCallbacksAndTracksErrors() {
        val urls = mutableListOf<String>()
        val listeners = mutableListOf<RelayTransportListener>()
        var closedHandles = 0

        val transport =
            object : RelayTransport {
                override fun connect(
                    url: String,
                    pingIntervalMs: Long,
                    listener: RelayTransportListener,
                ): RelaySocketHandle {
                    urls.add(url)
                    listeners.add(listener)
                    return object : RelaySocketHandle {
                        override fun send(text: String) = true

                        override fun close(code: Int, reason: String) {
                            closedHandles++
                        }
                    }
                }
            }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val client =
                RelayWebSocketClient(
                    config = RelayConfig(serverUrl = "ws://10.0.2.2:8765/ws", enabled = true),
                    scope = scope,
                    transport = transport,
                )
            client.connect()
            assertEquals(listOf("ws://10.0.2.2:8765/ws"), urls)
            listeners[0].onFailure(IllegalStateException("timeout"))
            assertEquals(RelayConnectionState.DISCONNECTED, client.connectionState.value)
            assertTrue(client.lastError.value?.contains("timeout") == true)

            // Switching to a new endpoint clears old error and immediately opens new socket.
            client.updateConfig(RelayConfig(serverUrl = "ws://192.168.1.88:8765/ws", enabled = true))
            assertEquals("ws://192.168.1.88:8765/ws", client.currentServerUrl.value)
            assertEquals(RelayConnectionState.CONNECTING, client.connectionState.value)
            assertNull(client.lastError.value)
            assertEquals(listOf("ws://10.0.2.2:8765/ws", "ws://192.168.1.88:8765/ws"), urls)

            // Old socket failure must not disturb the active socket.
            listeners[0].onFailure(IllegalStateException("stale"))
            assertEquals(RelayConnectionState.CONNECTING, client.connectionState.value)

            listeners[1].onOpen()
            assertEquals(RelayConnectionState.CONNECTED, client.connectionState.value)
            assertNull(client.lastError.value)

            // Disabling closes the active socket and stops connecting.
            client.updateConfig(RelayConfig(serverUrl = "ws://192.168.1.88:8765/ws", enabled = false))
            assertEquals(RelayConnectionState.DISCONNECTED, client.connectionState.value)
            assertEquals(1, closedHandles)

            client.close()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun lanDiscovery_parsesUdpHealthAndFiltersPrivateSubnets() {
        val udpServer =
            RelayLanDiscovery.parseUdpDiscoveryResponse(
                payload = """{"type":"spatialpet_relay","version":1,"service":"spatialpet-relay","hostName":"MyPC","port":8765,"wsPath":"/ws","addresses":["192.168.1.50"]}""",
                senderIp = "192.168.1.50",
            )
        assertNotNull(udpServer)
        assertEquals("ws://192.168.1.50:8765/ws", udpServer!!.wsUrl)
        assertEquals("MyPC", udpServer.hostName)
        assertEquals(DiscoverySource.UDP_BROADCAST, udpServer.source)

        assertNull(RelayLanDiscovery.parseUdpDiscoveryResponse("""{"type":"other","port":8765}""", "192.168.1.50"))

        val modernHealth =
            RelayLanDiscovery.parseHealthResponse(
                host = "192.168.1.50",
                port = 8765,
                jsonText = """{"ok":true,"service":"spatialpet-relay","hostName":"Desk","wsPath":"/ws","uptimeMs":10,"wsClients":1}""",
                source = DiscoverySource.LAN_SUBNET_SCAN,
                latencyMs = 4L,
            )
        assertNotNull(modernHealth)
        assertEquals("Desk", modernHealth!!.hostName)

        val legacyHealth =
            RelayLanDiscovery.parseHealthResponse(
                host = "10.0.2.2",
                port = 8765,
                jsonText = """{"ok":true,"uptimeMs":10,"wsClients":0}""",
                source = DiscoverySource.LOCAL_PRIORITY,
                latencyMs = 2L,
            )
        assertNotNull(legacyHealth)
        assertEquals("ws://10.0.2.2:8765/ws", legacyHealth!!.wsUrl)

        assertNull(
            RelayLanDiscovery.parseHealthResponse(
                host = "192.168.1.1",
                port = 8765,
                jsonText = """{"ok":true,"router":true}""",
                source = DiscoverySource.LAN_SUBNET_SCAN,
                latencyMs = 2L,
            ),
        )

        assertTrue(RelayLanDiscovery.isPrivateLanIpv4("192.168.1.10"))
        assertTrue(RelayLanDiscovery.isPrivateLanIpv4("10.12.34.56"))
        assertTrue(RelayLanDiscovery.isPrivateLanIpv4("172.20.0.5"))
        assertFalse(RelayLanDiscovery.isPrivateLanIpv4("10.0.2.15"))
        assertFalse(RelayLanDiscovery.isPrivateLanIpv4("8.8.8.8"))

        val scanHosts =
            RelayLanDiscovery.buildSubnetScanHosts(
                localIpv4Addresses = listOf("10.0.2.15", "192.168.50.10"),
                excludedHosts = setOf("192.168.50.1"),
            )
        assertEquals(252, scanHosts.size)
        assertFalse("192.168.50.10" in scanHosts)
        assertFalse("192.168.50.1" in scanHosts)
        assertTrue("192.168.50.254" in scanHosts)
    }

    @Test
    fun lanDiscovery_probesRealLoopbackHealthEndpoint() {
        val serverSocket = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val port = serverSocket.localPort
        val serverThread =
            thread(isDaemon = true) {
                runCatching {
                    serverSocket.accept().use { client ->
                        val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val body = """{"ok":true,"service":"spatialpet-relay","hostName":"LoopbackHost","wsPath":"/ws","port":$port,"uptimeMs":5,"wsClients":0}"""
                        val response =
                            "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: application/json\r\n" +
                                "Content-Length: ${body.toByteArray(Charsets.UTF_8).size}\r\n" +
                                "Connection: close\r\n\r\n" +
                                body
                        client.getOutputStream().write(response.toByteArray(Charsets.UTF_8))
                        client.getOutputStream().flush()
                    }
                }
            }

        val discovery = RelayLanDiscovery(defaultPort = port)
        try {
            val result = discovery.probeHttpHealth("127.0.0.1", port, DiscoverySource.LOCAL_PRIORITY)
            assertNotNull(result)
            assertEquals("ws://127.0.0.1:$port/ws", result!!.wsUrl)
            assertEquals("LoopbackHost", result.hostName)
            assertEquals(DiscoverySource.LOCAL_PRIORITY, result.source)
        } finally {
            discovery.shutdown()
            runCatching { serverSocket.close() }
            serverThread.join(1_000L)
        }
    }
}
