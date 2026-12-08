package com.sprixel.spatialpet.pet.network

import com.sprixel.spatialpet.pet.state.PetState
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RelayProtocolTest {
    @Test
    fun normalizeToolId_mapsAliasesCollapsesSeparatorsAndPreservesEmpty() {
        assertEquals("", normalizeToolId(""))
        assertEquals("", normalizeToolId("   "))
        assertEquals("", normalizeToolId("___"))
        assertEquals("", normalizeToolId("---"))

        assertEquals("dsh", normalizeToolId("dsh"))
        assertEquals("dsh", normalizeToolId("  DeepSeek  "))
        assertEquals("dsh", normalizeToolId("deepseek_harness"))
        assertEquals("dsh", normalizeToolId("DeepSeek   Harness"))
        assertEquals("dsh", normalizeToolId("deepseekharness"))
        assertEquals("dsh", normalizeToolId("DeepSeekHarness"))
        assertEquals("dsh", normalizeToolId("\uFEFFDeepSeek\u2003Harness\u00A0"))

        assertEquals("codex", normalizeToolId("codex"))
        assertEquals("codex", normalizeToolId("OpenAI_Codex"))
        assertEquals("codex", normalizeToolId("codex  cli"))
        assertEquals("codex", normalizeToolId("--OpenAI_- Codex__"))

        assertEquals("claude-code", normalizeToolId("claude-code"))
        assertEquals("claude-code", normalizeToolId("Claude"))
        assertEquals("claude-code", normalizeToolId("ClaudeCode"))
        assertEquals("claude-code", normalizeToolId("claude_code"))
        assertEquals("claude-code", normalizeToolId("claude\u2028code"))

        assertEquals("antigravity", normalizeToolId("antigravity"))
        assertEquals("antigravity", normalizeToolId("Antigravity"))
        assertEquals("antigravity", normalizeToolId("Google Antigravity"))
        assertEquals("antigravity", normalizeToolId("agy"))

        assertEquals("my-custom-tool", normalizeToolId("  My_Custom  Tool "))
    }

    @Test
    fun harnessToolOption_exposesSupportedOptionsAndResolvesAliases() {
        assertEquals(
            listOf("claude-code", "codex", "dsh", "antigravity"),
            HarnessToolOption.entries.map { it.toolId },
        )
        assertEquals(
            listOf("Claude Code", "Codex", "DeepSeek Harness", "Antigravity"),
            HarnessToolOption.entries.map { it.displayName },
        )

        assertEquals(HarnessToolOption.CLAUDE_CODE, HarnessToolOption.fromToolIdOrNull("Claude"))
        assertEquals(HarnessToolOption.CODEX, HarnessToolOption.fromToolIdOrNull("openai_codex"))
        assertEquals(HarnessToolOption.DEEPSEEK_HARNESS, HarnessToolOption.fromToolIdOrNull("deepseekharness"))
        assertEquals(HarnessToolOption.ANTIGRAVITY, HarnessToolOption.fromToolIdOrNull("Antigravity"))
        assertNull(HarnessToolOption.fromToolIdOrNull("unknown-tool"))
        assertNull(HarnessToolOption.fromToolIdOrNull("   "))

        assertEquals("DeepSeek Harness", HarnessToolOption.displayNameForToolId("deepseek"))
        assertEquals("Claude Code", HarnessToolOption.displayNameForToolId("claudecode"))
        assertEquals("Antigravity", HarnessToolOption.displayNameForToolId("agy"))
        assertEquals("cursor", HarnessToolOption.displayNameForToolId("Cursor"))
        assertEquals("", HarnessToolOption.displayNameForToolId("  "))
    }

    @Test
    fun mapRemoteState_parsesAllNineStandardStatesCaseInsensitivelyAndIgnoresUnknown() {
        assertEquals(PetState.IDLE, mapRemoteState("idle"))
        assertEquals(PetState.THINKING, mapRemoteState("THINKING"))
        assertEquals(PetState.WORKING, mapRemoteState(" Working "))
        assertEquals(PetState.WAITING, mapRemoteState("waiting"))
        assertEquals(PetState.DONE, mapRemoteState("Done"))
        assertEquals(PetState.ERROR, mapRemoteState("error"))
        assertEquals(PetState.HELD, mapRemoteState("HELD"))
        assertEquals(PetState.HAPPY, mapRemoteState("happy"))
        assertEquals(PetState.SLEEPY, mapRemoteState("Sleepy"))

        assertEquals(PetState.DONE, mapRemoteState("\uFEFF DoNe \u00A0"))
        assertNull(mapRemoteState("th\u0131nking"))
        assertNull(mapRemoteState("idle\u0085"))
        assertNull(mapRemoteState("unknown_state"))
        assertNull(mapRemoteState(""))
        assertNull(mapRemoteState(null))
    }

    @Test
    fun parseIncomingMessage_parsesSnapshotStateUpdateAndPong() {
        val snapshotJson =
            """
            {
              "type": "snapshot",
              "tools": {
                "openai_codex": {
                  "tool": "openai_codex",
                  "state": "working",
                  "detail": " Editing PetSceneGlue.kt ",
                  "event": "tool_use",
                  "sessionId": "sess-1",
                  "updatedAt": 1700000100
                },
                "deepseek": {
                  "state": "thinking",
                  "updatedAt": 1700000200
                },
                "broken_entry": {
                  "tool": "claude",
                  "state": "not_a_state"
                },
                  "invalid_entry": {
                    "state": "custom_state"
                }
              }
            }
            """.trimIndent()

        val snapshot = parseIncomingMessage(snapshotJson) as RelayIncomingMessage.Snapshot
        assertEquals(2, snapshot.tools.size)
        val codex = snapshot.tools.getValue("codex")
        assertEquals(PetState.WORKING, codex.state)
        assertEquals(" Editing PetSceneGlue.kt ", codex.detail)
        assertEquals("tool_use", codex.event)
        assertEquals("sess-1", codex.sessionId)
        assertEquals(1700000100L, codex.updatedAt)

        val dsh = snapshot.tools.getValue("dsh")
        assertEquals(PetState.THINKING, dsh.state)
        assertEquals(1700000200L, dsh.updatedAt)

        val updateJson =
            """
            {
              "type": "state_update",
              "tool": "ClaudeCode",
              "state": "done",
              "detail": "Finished",
              "event": "stop",
              "sessionId": "sess-2",
              "updatedAt": 123456
            }
            """.trimIndent()
        val update = parseIncomingMessage(updateJson) as RelayIncomingMessage.StateUpdate
        assertEquals("claude-code", update.status.tool)
        assertEquals(PetState.DONE, update.status.state)
        assertEquals("Finished", update.status.detail)
        assertEquals("stop", update.status.event)
        assertEquals("sess-2", update.status.sessionId)
        assertEquals(123456L, update.status.updatedAt)

        val heldUpdate =
            parseIncomingMessage("""{"type":"state_update","tool":"dsh","state":"HELD"}""")
                as RelayIncomingMessage.StateUpdate
        assertEquals(PetState.HELD, heldUpdate.status.state)

        val happyUpdate =
            parseIncomingMessage("""{"type":"state_update","tool":"dsh","state":"happy"}""")
                as RelayIncomingMessage.StateUpdate
        assertEquals(PetState.HAPPY, happyUpdate.status.state)

        for (key in listOf("timestamp", "ts")) {
            val pong = parseIncomingMessage("""{"type":"pong","$key":999}""") as RelayIncomingMessage.Pong
            assertEquals(999L, pong.timestampMs)
        }
    }

    @Test
    fun parseIncomingMessage_handlesMalformedAndUnknownPayloadsSafely() {
        assertTrue(parseIncomingMessage("{not-json") is RelayIncomingMessage.Unknown)
        assertTrue(parseIncomingMessage("{}") is RelayIncomingMessage.Unknown)
        assertTrue(parseIncomingMessage("""{"type":"custom_event"}""") is RelayIncomingMessage.Unknown)
        assertTrue(parseIncomingMessage("""{"type":"snapshot","tools":[]}""") is RelayIncomingMessage.Unknown)
        assertTrue(
            parseIncomingMessage("""{"type":"state_update","tool":"","state":"idle"}""")
                is RelayIncomingMessage.Unknown,
        )
        assertTrue(
            parseIncomingMessage("""{"type":"state_update","tool":"codex","state":"bogus"}""")
                is RelayIncomingMessage.Unknown,
        )
        assertTrue(
            parseIncomingMessage("""{"type":"state_update","tool":"codex","state":42}""")
                is RelayIncomingMessage.Unknown,
        )
        assertTrue(
            parseIncomingMessage("""{"type":"state_update","tool":null,"state":null}""")
                is RelayIncomingMessage.Unknown,
        )
    }

    @Test
    fun encodeRegisterAndPingMessages_produceExpectedContractJson() {
        val registerJson =
            encodeRegisterMessage(
                clientId = "pico-spatialpet",
                bindings =
                    listOf(
                        PetToolBinding(petId = "deepseek", tool = "DeepSeek"),
                        PetToolBinding(petId = "codex-pet", tool = "openai_codex"),
                        PetToolBinding(petId = "local-pet", tool = "   "),
                    ),
            )
        val root = JSONObject(registerJson)
        assertEquals("register", root.getString("type"))
        assertEquals("pico-spatialpet", root.getString("clientId"))
        val pets = root.getJSONArray("pets")
        assertEquals(2, pets.length())
        assertEquals("deepseek", pets.getJSONObject(0).getString("petId"))
        assertEquals("dsh", pets.getJSONObject(0).getString("tool"))
        assertEquals("codex-pet", pets.getJSONObject(1).getString("petId"))
        assertEquals("codex", pets.getJSONObject(1).getString("tool"))

        val pingObj = JSONObject(encodePingMessage(4242L))
        assertEquals("ping", pingObj.getString("type"))
        assertEquals(4242L, pingObj.getLong("timestamp"))
    }

    @Test
    fun relayConfig_parsesAssetFileAndFallsBackOnInvalidInput() {
        val candidatePaths =
            listOf(
                File("src/main/assets/relay_config.json"),
                File("app/src/main/assets/relay_config.json"),
            )
        val assetFile = candidatePaths.firstOrNull { it.isFile }
        assertTrue("Expected relay_config.json under assets/", assetFile != null)

        val assetConfig = RelayConfig.parse(assetFile!!.readText(Charsets.UTF_8))
        assertEquals("ws://10.0.2.2:8765/ws", assetConfig.serverUrl)
        assertTrue(assetConfig.enabled)
        assertEquals("pico-spatialpet", assetConfig.clientId)
        assertEquals(1_000L, assetConfig.reconnectMinMs)
        assertEquals(15_000L, assetConfig.reconnectMaxMs)
        assertEquals(15_000L, assetConfig.pingIntervalMs)

        assertEquals(RelayConfig(), RelayConfig.parse("{invalid"))
        assertEquals(RelayConfig.DEFAULT_SERVER_URL, RelayConfig.parse("""{"serverUrl":"ws://["}""").serverUrl)
        val remoteUrl = "wss://relay.example.test/ws?tools=codex,dsh"
        assertEquals(remoteUrl, RelayConfig.parse("""{"serverUrl":"$remoteUrl"}""").serverUrl)
        val clamped =
            RelayConfig.parse(
                """{"serverUrl":null,"enabled":false,"reconnectMinMs":5000,"reconnectMaxMs":1000}""",
            )
        assertEquals(RelayConfig.DEFAULT_SERVER_URL, clamped.serverUrl)
        assertEquals(false, clamped.enabled)
        assertEquals(5_000L, clamped.reconnectMinMs)
        assertEquals(5_000L, clamped.reconnectMaxMs)
    }
}
