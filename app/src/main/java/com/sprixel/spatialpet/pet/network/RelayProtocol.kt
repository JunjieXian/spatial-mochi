package com.sprixel.spatialpet.pet.network

import com.sprixel.spatialpet.pet.state.PetState
import org.json.JSONArray
import org.json.JSONObject

// ECMAScript whitespace and line terminators, matching JavaScript trim() and \s.
private const val WIRE_WHITESPACE = "\\u0009-\\u000D\\u0020\\u00A0\\u1680\\u2000-\\u200A" +
    "\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF"
private val WIRE_WHITESPACE_AT_EDGES = Regex("^[$WIRE_WHITESPACE]+|[$WIRE_WHITESPACE]+\\z")
private val WHITESPACE_OR_UNDERSCORE_REGEX = Regex("[${WIRE_WHITESPACE}_]+")
private val MULTI_HYPHEN_REGEX = Regex("-+")

/**
 * Normalizes a harness tool identifier:
 * - trims and lowercases
 * - converts consecutive whitespace or `_` to `-`
 * - maps known aliases (`dsh`, `codex`, `claude-code`, `antigravity`)
 * - returns `""` when blank (meaning unbound / local-only pet)
 */
fun normalizeToolId(raw: String): String {
    val collapsed =
        raw.replace(WIRE_WHITESPACE_AT_EDGES, "")
            .lowercase()
            .replace(WHITESPACE_OR_UNDERSCORE_REGEX, "-")
            .replace(MULTI_HYPHEN_REGEX, "-")
            .trim('-')
    if (collapsed.isEmpty()) return ""
    return when (collapsed) {
        "dsh", "deepseek", "deepseek-harness", "deepseekharness" -> "dsh"
        "codex", "openai-codex", "codex-cli" -> "codex"
        "claude-code", "claude", "claudecode" -> "claude-code"
        "antigravity", "google-antigravity", "agy" -> "antigravity"
        else -> collapsed
    }
}

/**
 * Parses a remote state wire key from `relay-server` into SpatialPet's [PetState] machine
 * (trimmed, case-insensitive). Unknown or deprecated states return `null`.
 */
fun mapRemoteState(raw: String?): PetState? {
    val id = raw?.replace(WIRE_WHITESPACE_AT_EDGES, "")?.lowercase() ?: return null
    return PetState.entries.firstOrNull { it.id == id }
}

data class RelayToolStatus(
    val tool: String,
    val state: PetState,
    val detail: String = "",
    val event: String = "",
    val sessionId: String = "",
    val updatedAt: Long = 0L,
)

data class PetToolBinding(
    val petId: String,
    val tool: String,
)

sealed interface RelayIncomingMessage {
    data class Snapshot(val tools: Map<String, RelayToolStatus>) : RelayIncomingMessage

    data class StateUpdate(val status: RelayToolStatus) : RelayIncomingMessage

    data class Pong(val timestampMs: Long? = null) : RelayIncomingMessage

    data class Unknown(val type: String = "", val rawJson: String = "") : RelayIncomingMessage
}

/**
 * Parses a JSON text frame received from `relay-server` into a [RelayIncomingMessage].
 * Unknown fields are ignored. Invalid envelopes resolve to [RelayIncomingMessage.Unknown].
 */
fun parseIncomingMessage(rawJson: String): RelayIncomingMessage {
    val root = runCatching { JSONObject(rawJson) }.getOrNull()
        ?: return RelayIncomingMessage.Unknown(rawJson = rawJson)
    val type = root.optStringNonNull("type").trim().lowercase()
    return when (type) {
        "snapshot" -> root.optJSONObject("tools")?.let(::parseSnapshot)
            ?: RelayIncomingMessage.Unknown(type = type, rawJson = rawJson)
        "state_update" -> parseStateUpdate(root, rawJson)
        "pong" -> RelayIncomingMessage.Pong(
            timestampMs = root.optLongOrNull("timestamp") ?: root.optLongOrNull("ts"),
        )
        else -> RelayIncomingMessage.Unknown(type = type, rawJson = rawJson)
    }
}

/**
 * Encodes a `register` client message declaring active pet-to-tool bindings.
 */
fun encodeRegisterMessage(
    clientId: String,
    bindings: List<PetToolBinding>,
): String {
    val petsArray = JSONArray()
    for (binding in bindings) {
        val petId = binding.petId.trim()
        val tool = normalizeToolId(binding.tool)
        if (petId.isEmpty() || tool.isEmpty()) continue
        petsArray.put(
            JSONObject()
                .put("petId", petId)
                .put("tool", tool),
        )
    }
    return JSONObject()
        .put("type", "register")
        .put("clientId", clientId.trim())
        .put("pets", petsArray)
        .toString()
}

/**
 * Encodes an application-level JSON `ping` heartbeat message.
 */
fun encodePingMessage(timestampMs: Long): String =
    JSONObject()
        .put("type", "ping")
        .put("timestamp", timestampMs)
        .toString()

private fun parseSnapshot(toolsObj: JSONObject): RelayIncomingMessage.Snapshot {
    val parsed = linkedMapOf<String, RelayToolStatus>()
    val keys = toolsObj.keys()
    while (keys.hasNext()) {
        val rawKey = keys.next()
        val entry = toolsObj.optJSONObject(rawKey) ?: continue
        val status = parseToolStatus(entry, fallbackTool = rawKey) ?: continue
        if (status.tool == normalizeToolId(rawKey)) parsed[status.tool] = status
    }
    return RelayIncomingMessage.Snapshot(parsed)
}

private fun parseStateUpdate(
    root: JSONObject,
    rawJson: String,
): RelayIncomingMessage {
    val status = parseToolStatus(root, fallbackTool = "")
        ?: return RelayIncomingMessage.Unknown(type = "state_update", rawJson = rawJson)
    return RelayIncomingMessage.StateUpdate(status)
}

private fun parseToolStatus(
    obj: JSONObject,
    fallbackTool: String,
): RelayToolStatus? {
    val tool = normalizeToolId(obj.optStringNonNull("tool")).ifEmpty { normalizeToolId(fallbackTool) }
    if (tool.isEmpty()) return null
    val state = mapRemoteState(obj.optStringNonNull("state")) ?: return null
    return RelayToolStatus(
        tool = tool,
        state = state,
        detail = obj.optStringNonNull("detail"),
        event = obj.optStringNonNull("event"),
        sessionId = obj.optStringNonNull("sessionId"),
        updatedAt = obj.optLongOrNull("updatedAt") ?: 0L,
    )
}

private fun JSONObject.optStringNonNull(key: String): String {
    if (!has(key) || isNull(key)) return ""
    return opt(key) as? String ?: ""
}

private fun JSONObject.optLongOrNull(key: String): Long? {
    if (!has(key) || isNull(key)) return null
    return when (val raw = opt(key)) {
        is Number -> raw.toLong()
        is String -> raw.trim().toLongOrNull()
        else -> null
    }
}
