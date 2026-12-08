package com.sprixel.spatialpet.ui.settings

import com.sprixel.spatialpet.pet.network.DiscoveredRelayServer
import com.sprixel.spatialpet.pet.network.DiscoverySource
import com.sprixel.spatialpet.pet.network.RelayConnectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SettingsConnectionDisplayTest {
    @Test
    fun resolveDisplayedConnectionIp_hidesIpWhenNotConnected() {
        val url = "ws://192.168.1.25:8765/ws"

        assertNull(
            resolveDisplayedConnectionIp(
                relayEnabled = true,
                connectionState = RelayConnectionState.DISCONNECTED,
                relayServerUrl = url,
            ),
        )
        assertNull(
            resolveDisplayedConnectionIp(
                relayEnabled = true,
                connectionState = RelayConnectionState.CONNECTING,
                relayServerUrl = url,
            ),
        )
        assertNull(
            resolveDisplayedConnectionIp(
                relayEnabled = false,
                connectionState = RelayConnectionState.CONNECTED,
                relayServerUrl = url,
            ),
        )
    }

    @Test
    fun resolveDisplayedConnectionIp_showsOnlyHostIpWhenConnected() {
        assertEquals(
            "192.168.1.25",
            resolveDisplayedConnectionIp(
                relayEnabled = true,
                connectionState = RelayConnectionState.CONNECTED,
                relayServerUrl = "ws://192.168.1.25:8765/ws",
            ),
        )
        assertEquals(
            "10.0.2.2",
            resolveDisplayedConnectionIp(
                relayEnabled = true,
                connectionState = RelayConnectionState.CONNECTED,
                relayServerUrl = "ws://10.0.2.2:8765/ws",
            ),
        )
        assertEquals(
            "relay.example.com",
            resolveDisplayedConnectionIp(
                relayEnabled = true,
                connectionState = RelayConnectionState.CONNECTED,
                relayServerUrl = "wss://relay.example.com:9443/custom",
            ),
        )
        assertNull(
            resolveDisplayedConnectionIp(
                relayEnabled = true,
                connectionState = RelayConnectionState.CONNECTED,
                relayServerUrl = "not-a-valid-ws-url",
            ),
        )
    }

    @Test
    fun formatDiscoveredServerTitle_omitsDefaultPortAndWsScheme() {
        val namedDefaultPort =
            DiscoveredRelayServer(
                host = "192.168.1.25",
                port = 8765,
                wsUrl = "ws://192.168.1.25:8765/ws",
                hostName = "MyPC",
                source = DiscoverySource.UDP_BROADCAST,
                latencyMs = 4L,
            )
        assertEquals("MyPC (192.168.1.25)", formatDiscoveredServerTitle(namedDefaultPort))

        val unnamedCustomPort =
            DiscoveredRelayServer(
                host = "192.168.1.30",
                port = 9001,
                wsUrl = "ws://192.168.1.30:9001/ws",
                hostName = "",
                source = DiscoverySource.LAN_SUBNET_SCAN,
                latencyMs = 12L,
            )
        assertEquals("192.168.1.30:9001", formatDiscoveredServerTitle(unnamedCustomPort))
    }

    @Test
    fun settingsTabs_includeAboutTab() {
        assertEquals(
            listOf(SettingsTab.PET, SettingsTab.CONNECTION, SettingsTab.LANGUAGE, SettingsTab.ABOUT),
            SettingsTab.entries,
        )
    }
}
