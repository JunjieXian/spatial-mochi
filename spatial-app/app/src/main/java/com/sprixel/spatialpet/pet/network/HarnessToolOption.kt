package com.sprixel.spatialpet.pet.network

/**
 * Supported desktop AI Harness options selectable for an active pet in Settings.
 */
enum class HarnessToolOption(
    val toolId: String,
    val displayName: String,
) {
    CLAUDE_CODE(toolId = "claude-code", displayName = "Claude Code"),
    CODEX(toolId = "codex", displayName = "Codex"),
    DEEPSEEK_HARNESS(toolId = "dsh", displayName = "DeepSeek Harness"),
    ANTIGRAVITY(toolId = "antigravity", displayName = "Antigravity"),
    ;

    companion object {
        fun fromToolIdOrNull(rawToolId: String?): HarnessToolOption? {
            val normalized = normalizeToolId(rawToolId.orEmpty())
            if (normalized.isEmpty()) return null
            return entries.firstOrNull { it.toolId == normalized }
        }

        fun displayNameForToolId(rawToolId: String?): String {
            val normalized = normalizeToolId(rawToolId.orEmpty())
            if (normalized.isEmpty()) return ""
            return entries.firstOrNull { it.toolId == normalized }?.displayName ?: normalized
        }
    }
}
