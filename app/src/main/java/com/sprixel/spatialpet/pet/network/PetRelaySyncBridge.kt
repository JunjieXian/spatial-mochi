package com.sprixel.spatialpet.pet.network

import com.sprixel.spatialpet.pet.state.PetState

/**
 * Resolves the single tool bound to a pet: component override takes priority over profile default.
 * Returns `""` when neither declares a non-blank tool (meaning the pet stays local-only).
 */
fun resolveBoundTool(
    componentHarnessTool: String?,
    profileDefaultTool: String?,
): String {
    return normalizeToolId(componentHarnessTool.orEmpty()).ifEmpty {
        normalizeToolId(profileDefaultTool.orEmpty())
    }
}

/**
 * Declares a pet instance bound to a single normalized tool ID.
 */
data class RelayPetBinding<P>(
    val pet: P,
    val petId: String,
    val tool: String,
)

/**
 * Bridges relay WebSocket messages to multi-pet ECS targets with strict per-tool isolation.
 *
 * Each bound pet subscribes to at most one normalized tool ID; updates for a tool affect only
 * pets bound to that exact tool, leaving all other pets and unbound local pets untouched.
 * Binding changes run on the same main thread that processes dispatched socket events.
 */
class PetRelaySyncBridge<P>(
    private val clientId: String,
    private val sendText: (String) -> Boolean,
    private val applyRemoteState: (pet: P, state: PetState) -> Unit,
    private val dispatchToMain: (() -> Unit) -> Unit = { block -> block() },
    private val logger: (String) -> Unit = {},
    private val applyRemoteStatus: ((pet: P, status: RelayToolStatus) -> Unit)? = null,
) {
    private var bindings: List<RelayPetBinding<P>> = emptyList()
    private var connected: Boolean = false
    private val latestStatuses = mutableMapOf<String, RelayToolStatus>()

    fun updateBindings(newBindings: List<RelayPetBinding<P>>) {
        val normalized =
            newBindings.mapNotNull { entry ->
                val petId = entry.petId.trim()
                val tool = normalizeToolId(entry.tool)
                if (petId.isEmpty() || tool.isEmpty()) {
                    null
                } else {
                    RelayPetBinding(pet = entry.pet, petId = petId, tool = tool)
                }
            }
        if (normalized == bindings) return
        val previousBindings = bindings.toSet()
        bindings = normalized
        if (connected) sendRegister()
        for (binding in normalized) {
            if (binding !in previousBindings) {
                latestStatuses[binding.tool]?.let { applyStatus(binding, it) }
            }
        }
    }

    fun clearBindings() {
        updateBindings(emptyList())
    }

    fun onConnected() {
        dispatchToMain {
            connected = true
            sendRegister()
        }
    }

    fun onDisconnected() {
        dispatchToMain { connected = false }
    }

    fun onRawMessage(rawJson: String) {
        when (val message = parseIncomingMessage(rawJson)) {
            is RelayIncomingMessage.StateUpdate -> dispatchToMain {
                val status = message.status
                latestStatuses[status.tool] = status
                for (binding in bindings) {
                    if (binding.tool == status.tool) applyStatus(binding, status)
                }
            }
            is RelayIncomingMessage.Snapshot -> dispatchToMain { handleSnapshot(message.tools) }
            is RelayIncomingMessage.Pong -> Unit
            is RelayIncomingMessage.Unknown -> {
                if (message.type.isNotEmpty()) {
                    logger("Ignoring unknown relay message type '${message.type}'.")
                }
            }
        }
    }

    private fun handleSnapshot(tools: Map<String, RelayToolStatus>) {
        for (binding in bindings) {
            val latest = tools[binding.tool]
            val previous = latestStatuses[binding.tool]
            if (latest != previous) {
                if (latest == null) {
                    // A restarted relay can have an empty snapshot after a reconnect.
                    applyStatus(binding, RelayToolStatus(tool = binding.tool, state = PetState.IDLE))
                } else {
                    applyStatus(binding, latest)
                }
            }
        }
        latestStatuses.clear()
        latestStatuses.putAll(tools)
    }

    private fun applyStatus(binding: RelayPetBinding<P>, status: RelayToolStatus) {
        val statusHandler = applyRemoteStatus
        if (statusHandler != null) {
            statusHandler(binding.pet, status)
        } else {
            applyRemoteState(binding.pet, status.state)
        }
    }

    private fun sendRegister() {
        val wireBindings = bindings.map { PetToolBinding(petId = it.petId, tool = it.tool) }
        val payload = encodeRegisterMessage(clientId = clientId, bindings = wireBindings)
        sendText(payload)
    }
}
