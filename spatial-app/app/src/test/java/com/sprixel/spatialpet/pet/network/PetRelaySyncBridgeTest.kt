package com.sprixel.spatialpet.pet.network

import com.sprixel.spatialpet.pet.state.PetAnimationStateMachine
import com.sprixel.spatialpet.pet.state.PetState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PetRelaySyncBridgeTest {
    @Test
    fun webSocketClient_retriesSynchronousFailureAndIgnoresCallbacksFromExpiredSocket() = runBlocking {
        val connected = CompletableDeferred<Boolean>()
        val listeners = mutableListOf<RelayTransportListener>()
        val frames = mutableListOf<String>()
        var closeCount = 0
        val transport = object : RelayTransport {
            override fun connect(url: String, pingIntervalMs: Long, listener: RelayTransportListener): RelaySocketHandle {
                listeners.add(listener)
                if (listeners.size == 1) error("connection unavailable")
                listener.onOpen()
                return object : RelaySocketHandle {
                    override fun send(text: String) = frames.add(text)
                    override fun close(code: Int, reason: String) {
                        closeCount++
                    }
                }
            }
        }
        lateinit var client: RelayWebSocketClient
        client = RelayWebSocketClient(
            config = RelayConfig(reconnectMinMs = 1L),
            scope = this,
            transport = transport,
            onOpen = { connected.complete(client.sendText("register")) },
            onTextMessage = { frames.add(it) },
        )
        try {
            client.connect()
            assertEquals(RelayConnectionState.DISCONNECTED, client.connectionState.value)
            assertTrue(withTimeout(3_000L) { connected.await() })
            client.connect()
            assertEquals(2, listeners.size)
            listeners.first().onFailure(null)
            listeners.first().onMessage("stale")
            client.close()
            client.close()
            listeners.last().onMessage("after-close")
            assertEquals(listOf("register"), frames)
            assertEquals(1, closeCount)
            assertEquals(RelayConnectionState.DISCONNECTED, client.connectionState.value)
        } finally {
            client.close()
        }
    }

    @Test
    fun resolveBoundTool_prioritizesComponentOverProfileAndNormalizes() {
        assertEquals("codex", resolveBoundTool("OpenAI_Codex", "dsh"))
        assertEquals("dsh", resolveBoundTool("", "DeepSeek"))
        assertEquals("dsh", resolveBoundTool("   ", "dsh"))
        assertEquals("dsh", resolveBoundTool("\uFEFF___", "dsh"))
        assertEquals("", resolveBoundTool("", ""))
        assertEquals("", resolveBoundTool(null, null))
    }

    @Test
    fun cachesEarlySnapshotAndAppliesQueuedMessagesToCurrentBindings() {
        val dispatched = ArrayDeque<() -> Unit>()
        val applied = mutableListOf<Pair<String, PetState>>()
        val sentFrames = mutableListOf<String>()
        val bridge = PetRelaySyncBridge<String>(
            clientId = "pico",
            sendText = { sentFrames.add(it) },
            applyRemoteState = { pet, state -> applied.add(pet to state) },
            dispatchToMain = { dispatched.addLast(it) },
        )
        bridge.onConnected()
        bridge.onRawMessage("""{"type":"snapshot","tools":{"codex":{"state":"working"},"dsh":{"state":"waiting"}}}""")
        while (dispatched.isNotEmpty()) dispatched.removeFirst().invoke()
        assertTrue(applied.isEmpty())
        assertEquals(0, JSONObject(sentFrames.single()).getJSONArray("pets").length())

        bridge.updateBindings(listOf(RelayPetBinding("old", "pet", "codex")))
        assertEquals(listOf("old" to PetState.WORKING), applied)
        bridge.onRawMessage("""{"type":"state_update","tool":"codex","state":"error"}""")
        bridge.clearBindings()
        assertEquals(0, JSONObject(sentFrames.last()).getJSONArray("pets").length())
        bridge.updateBindings(listOf(RelayPetBinding("new", "pet", "dsh")))
        dispatched.removeFirst().invoke()
        assertEquals(listOf("old" to PetState.WORKING, "new" to PetState.WAITING), applied)

        bridge.onDisconnected()
        bridge.onConnected()
        bridge.onRawMessage("""{"type":"snapshot","tools":{}}""")
        while (dispatched.isNotEmpty()) dispatched.removeFirst().invoke()
        assertEquals("new" to PetState.IDLE, applied.last())
    }

    @Test
    fun multiPetIsolation_routesStateUpdatesAndSnapshotsStrictlyByBoundTool() {
        val sentMessages = mutableListOf<String>()
        val machines =
            linkedMapOf(
                "petA" to PetAnimationStateMachine(),
                "petB" to PetAnimationStateMachine(),
                "petC" to PetAnimationStateMachine(),
            )

        val bridge =
            PetRelaySyncBridge<String>(
                clientId = "pico-spatialpet",
                sendText = {
                    sentMessages.add(it)
                    true
                },
                applyRemoteState = { pet, state ->
                    machines.getValue(pet).applyRemoteState(state)
                },
            )

        bridge.updateBindings(
            listOf(
                RelayPetBinding(pet = "petA", petId = "codex-pet", tool = "codex"),
                RelayPetBinding(pet = "petB", petId = "deepseek", tool = "dsh"),
                RelayPetBinding(pet = "petC", petId = "local-pet", tool = ""),
            ),
        )
        bridge.onConnected()

        assertEquals(1, sentMessages.size)
        val registerJson = JSONObject(sentMessages.single())
        assertEquals("register", registerJson.getString("type"))
        assertEquals(2, registerJson.getJSONArray("pets").length())

        // Update for codex ONLY affects petA.
        bridge.onRawMessage("""{"type":"state_update","tool":"openai_codex","state":"working"}""")
        assertEquals(PetState.WORKING, machines.getValue("petA").currentState)
        assertEquals(PetState.IDLE, machines.getValue("petB").currentState)
        assertEquals(PetState.IDLE, machines.getValue("petC").currentState)

        // Update for dsh ONLY affects petB.
        bridge.onRawMessage("""{"type":"state_update","tool":"deepseek","state":"thinking"}""")
        assertEquals(PetState.WORKING, machines.getValue("petA").currentState)
        assertEquals(PetState.THINKING, machines.getValue("petB").currentState)
        assertEquals(PetState.IDLE, machines.getValue("petC").currentState)

        // Unbound tool update affects none.
        bridge.onRawMessage("""{"type":"state_update","tool":"claude","state":"error"}""")
        assertEquals(PetState.WORKING, machines.getValue("petA").currentState)
        assertEquals(PetState.THINKING, machines.getValue("petB").currentState)
        assertEquals(PetState.IDLE, machines.getValue("petC").currentState)

        // Snapshot updates each bound pet independently and leaves local petC untouched.
        bridge.onRawMessage(
            """
            {
              "type": "snapshot",
              "tools": {
                "codex": { "tool": "codex", "state": "waiting" },
                "dsh": { "tool": "dsh", "state": "error" }
              }
            }
            """.trimIndent(),
        )
        assertEquals(PetState.WAITING, machines.getValue("petA").currentState)
        assertEquals(PetState.ERROR, machines.getValue("petB").currentState)
        assertEquals(PetState.IDLE, machines.getValue("petC").currentState)
    }

    @Test
    fun donePlaysThreeSecondsToIdleAndHeldDefersRemoteUpdatesUntilRelease() {
        val machines =
            linkedMapOf(
                "petA" to PetAnimationStateMachine(),
                "petB" to PetAnimationStateMachine(),
            )
        val bridge =
            PetRelaySyncBridge<String>(
                clientId = "pico-spatialpet",
                sendText = { true },
                applyRemoteState = { pet, state ->
                    machines.getValue(pet).applyRemoteState(state)
                },
            )
        bridge.updateBindings(
            listOf(
                RelayPetBinding(pet = "petA", petId = "codex-pet", tool = "codex"),
                RelayPetBinding(pet = "petB", petId = "deepseek", tool = "dsh"),
            ),
        )

        // Done triggers 3.0s PetState.DONE and resets remoteBaseState to IDLE.
        bridge.onRawMessage("""{"type":"state_update","tool":"codex","state":"working"}""")
        assertEquals(PetState.WORKING, machines.getValue("petA").remoteBaseState)
        bridge.onRawMessage("""{"type":"state_update","tool":"codex","state":"done"}""")
        assertEquals(PetState.DONE, machines.getValue("petA").currentState)
        assertEquals(PetState.IDLE, machines.getValue("petA").remoteBaseState)
        assertEquals(PetState.DONE, machines.getValue("petA").tick(2.9f))
        assertEquals(PetState.IDLE, machines.getValue("petA").tick(0.2f))
        assertEquals(PetState.IDLE, machines.getValue("petB").currentState)

        // Remote HAPPY plays 3.0s and restores remoteBaseState (WORKING).
        bridge.onRawMessage("""{"type":"state_update","tool":"codex","state":"working"}""")
        bridge.onRawMessage("""{"type":"state_update","tool":"codex","state":"happy"}""")
        assertEquals(PetState.HAPPY, machines.getValue("petA").currentState)
        assertEquals(PetState.WORKING, machines.getValue("petA").remoteBaseState)
        assertEquals(PetState.HAPPY, machines.getValue("petA").tick(2.9f))
        assertEquals(PetState.WORKING, machines.getValue("petA").tick(0.2f))

        // While petA is locally held, remote state updates do not interrupt HELD and apply on releaseHold().
        machines.getValue("petA").beginHold()
        bridge.onRawMessage("""{"type":"state_update","tool":"codex","state":"waiting"}""")
        assertEquals(PetState.HELD, machines.getValue("petA").currentState)
        assertEquals(PetState.WAITING, machines.getValue("petA").remoteBaseState)
        machines.getValue("petA").releaseHold()
        assertEquals(PetState.WAITING, machines.getValue("petA").currentState)

        // If done arrives while locally held, HELD stays active and releaseHold() returns to IDLE.
        machines.getValue("petA").beginHold()
        bridge.onRawMessage("""{"type":"state_update","tool":"codex","state":"done"}""")
        assertEquals(PetState.HELD, machines.getValue("petA").currentState)
        assertEquals(PetState.IDLE, machines.getValue("petA").remoteBaseState)
        machines.getValue("petA").releaseHold()
        assertEquals(PetState.IDLE, machines.getValue("petA").currentState)
    }

    @Test
    fun webSocketClient_wiresRegisterAndIncomingMessagesViaTransport() {
        val sentFrames = mutableListOf<String>()
        var capturedListener: RelayTransportListener? = null
        var transportShutdownCount = 0
        var socketClosedCount = 0

        val fakeTransport =
            object : RelayTransport {
                override fun connect(
                    url: String,
                    pingIntervalMs: Long,
                    listener: RelayTransportListener,
                ): RelaySocketHandle {
                    capturedListener = listener
                    return object : RelaySocketHandle {
                        override fun send(text: String): Boolean {
                            sentFrames.add(text)
                            return true
                        }

                        override fun close(code: Int, reason: String) {
                            socketClosedCount++
                        }
                    }
                }

                override fun shutdown() {
                    transportShutdownCount++
                }
            }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val petMachine = PetAnimationStateMachine()
            lateinit var bridge: PetRelaySyncBridge<String>
            val client =
                RelayWebSocketClient(
                    config = RelayConfig(enabled = true),
                    scope = scope,
                    transport = fakeTransport,
                    onOpen = { bridge.onConnected() },
                    onDisconnected = { bridge.onDisconnected() },
                    onTextMessage = { bridge.onRawMessage(it) },
                )
            bridge =
                PetRelaySyncBridge(
                    clientId = "pico-spatialpet",
                    sendText = client::sendText,
                    applyRemoteState = { _, state ->
                        petMachine.applyRemoteState(state)
                    },
                )
            bridge.updateBindings(listOf(RelayPetBinding("pet", "deepseek", "dsh")))

            client.connect()
            assertEquals(RelayConnectionState.CONNECTING, client.connectionState.value)

            capturedListener!!.onOpen()
            assertEquals(RelayConnectionState.CONNECTED, client.connectionState.value)
            assertEquals(1, sentFrames.size)
            assertEquals("register", JSONObject(sentFrames.single()).getString("type"))

            capturedListener!!.onMessage("""{"type":"state_update","tool":"dsh","state":"sleepy"}""")
            assertEquals(PetState.SLEEPY, petMachine.currentState)

            // Updating bindings while connected automatically re-registers.
            bridge.updateBindings(listOf(RelayPetBinding("pet", "deepseek", "codex")))
            assertEquals(2, sentFrames.size)
            assertFalse(sentFrames[1] == sentFrames[0])

            client.close()
            assertEquals(RelayConnectionState.DISCONNECTED, client.connectionState.value)
            assertEquals(1, socketClosedCount)
            assertEquals(1, transportShutdownCount)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun relaySyncBridge_forwardsToolAndDetailViaApplyRemoteStatus() {
        val statuses = mutableListOf<Pair<String, RelayToolStatus>>()
        val bridge =
            PetRelaySyncBridge<String>(
                clientId = "pico-spatialpet",
                sendText = { true },
                applyRemoteState = { _, _ -> error("Should prefer applyRemoteStatus when provided") },
                applyRemoteStatus = { pet, status -> statuses.add(pet to status) },
            )
        bridge.updateBindings(listOf(RelayPetBinding("petA", "deepseek", "dsh")))
        bridge.onRawMessage(
            """{"type":"state_update","tool":"dsh","state":"working","detail":"Running gradle","event":"tool/call"}""",
        )
        assertEquals(1, statuses.size)
        assertEquals("petA", statuses[0].first)
        assertEquals(PetState.WORKING, statuses[0].second.state)
        assertEquals("Running gradle", statuses[0].second.detail)
        assertEquals("dsh", statuses[0].second.tool)

        // Empty snapshot resets back to IDLE with blank detail
        bridge.onRawMessage("""{"type":"snapshot","tools":{}}""")
        assertEquals(2, statuses.size)
        assertEquals(PetState.IDLE, statuses[1].second.state)
        assertEquals("", statuses[1].second.detail)
    }

    @Test
    fun relayStateUpdates_wakeAutoSleepyPetImmediatelyAndResetIdleTimer() {
        val petMachine = PetAnimationStateMachine(idleToSleepySeconds = 300f)
        val bridge =
            PetRelaySyncBridge<String>(
                clientId = "pico-spatialpet",
                sendText = { true },
                applyRemoteState = { _, state -> petMachine.applyRemoteState(state) },
                applyRemoteStatus = { _, status ->
                    petMachine.applyRemoteState(status.state, detail = status.detail, tool = status.tool)
                },
            )
        bridge.updateBindings(listOf(RelayPetBinding("petA", "deepseek", "dsh")))

        // Auto-enter SLEEPY after 300s idle
        assertEquals(PetState.SLEEPY, petMachine.tick(300f))

        // Even an explicit remote "idle" state_update wakes the sleeping pet and restarts the 300s timer
        bridge.onRawMessage("""{"type":"state_update","tool":"dsh","state":"idle"}""")
        assertEquals(PetState.IDLE, petMachine.currentState)
        assertEquals(0f, petMachine.idleElapsedSeconds, 1e-6f)
        assertEquals(PetState.IDLE, petMachine.tick(299.9f))
        assertEquals(PetState.SLEEPY, petMachine.tick(0.1f))

        // Remote "working" wakes SLEEPY immediately
        bridge.onRawMessage("""{"type":"state_update","tool":"dsh","state":"working","detail":"Running build"}""")
        assertEquals(PetState.WORKING, petMachine.currentState)
        assertEquals("Running build", petMachine.currentDetail)
    }
}
