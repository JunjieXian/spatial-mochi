package com.sprixel.spatialpet.pet.network

import com.sprixel.spatialpet.pet.state.PetState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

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
    private val onReminder: (pet: P, status: RelayToolStatus?) -> Unit = { _, _ -> },
) {
    private var bindings: List<RelayPetBinding<P>> = emptyList()
    private var connected: Boolean = false
    private val liveTools = mutableMapOf<String, RelayToolStatus>()
    private data class Episode(val state: PetState, val session: String)
    private val episodes = mutableMapOf<String, Episode>()
    private val notified = mutableMapOf<String, MutableSet<String>>()
    private val activeReminders = mutableSetOf<String>()
    private val states = MutableStateFlow<Map<String, PetState>>(emptyMap())
    val workerStates: StateFlow<Map<String, PetState>> get() = states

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
        for (binding in previousBindings - normalized.toSet()) {
            cancelReminder(binding)
        }
        bindings = normalized
        if (connected) sendRegister()
        for (binding in normalized) {
            if (binding !in previousBindings && binding.tool in liveTools) {
                deliver(binding)
            }
        }
        publish()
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
        dispatchToMain {
            connected = false
            clearLiveTasks()
        }
    }

    /** Call on the main thread when changing servers or disabling relay sync. */
    fun resetTasks() {
        clearLiveTasks()
        episodes.clear()
        notified.clear()
    }

    private fun clearLiveTasks() {
        for (binding in bindings) {
            if (binding.tool in liveTools) clearStatus(binding)
        }
        liveTools.clear()
        states.value = emptyMap()
    }

    fun onRawMessage(rawJson: String) {
        when (val message = parseIncomingMessage(rawJson)) {
            is RelayIncomingMessage.StateUpdate -> dispatchToMain {
                val status = message.status
                record(status)
                for (binding in bindings) {
                    if (binding.tool == status.tool) deliver(binding)
                }
                publish()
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
        val changed = tools.filter { (tool, status) -> liveTools[tool] != status }
        changed.values.forEach(::record)
        for (binding in bindings) {
            when {
                binding.tool in changed -> deliver(binding)
                binding.tool in liveTools && binding.tool !in tools -> clearStatus(binding)
            }
        }
        episodes.keys.retainAll(tools.keys)
        notified.keys.retainAll(tools.keys)
        liveTools.keys.retainAll(tools.keys)
        publish()
    }

    private fun record(status: RelayToolStatus) {
        liveTools[status.tool] = status
        // Keep only the reminder identity through reconnects, never the previous task text.
        val episode = Episode(status.state, status.sessionId)
        if (episodes.put(status.tool, episode) != episode) notified.remove(status.tool)
    }

    private fun publish() {
        states.value = bindings.mapNotNull { binding ->
            liveTools[binding.tool]?.let { binding.petId to it.state }
        }.toMap()
    }

    private fun clearStatus(binding: RelayPetBinding<P>) {
        cancelReminder(binding)
        applyStatus(binding, RelayToolStatus(tool = binding.tool, state = PetState.IDLE))
    }

    private fun cancelReminder(binding: RelayPetBinding<P>) {
        if (activeReminders.remove(binding.petId)) onReminder(binding.pet, null)
    }

    private fun deliver(binding: RelayPetBinding<P>) {
        val status = liveTools.getValue(binding.tool)
        applyStatus(binding, status)
        if (status.state != PetState.WAITING && status.state != PetState.ERROR) {
            cancelReminder(binding)
        } else if (notified.getOrPut(binding.tool) { mutableSetOf() }.add(binding.petId)) {
            activeReminders.add(binding.petId)
            onReminder(binding.pet, status)
        }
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
