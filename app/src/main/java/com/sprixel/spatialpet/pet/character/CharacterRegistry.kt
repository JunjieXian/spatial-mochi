package com.sprixel.spatialpet.pet.character

import com.sprixel.spatialpet.pet.config.PetProfileConfig
import com.sprixel.spatialpet.settings.CharacterSlot

internal object CharacterRegistry {
    private val factories: Map<String, (CharacterSlot, PetProfileConfig, CharacterScene) -> CharacterBase> =
        mapOf(
            "deepseek" to ::DeepseekCharacter,
            "codex" to ::GptCharacter,
            "claude-code" to ::ClaudeCharacter,
            "gemini" to ::GeminiCharacter,
        )

    fun factoryFor(profileId: String) = factories[profileId]

    fun supports(profileId: String): Boolean = factoryFor(profileId) != null

    fun create(slot: CharacterSlot, profile: PetProfileConfig, scene: CharacterScene): CharacterBase? =
        factoryFor(profile.id)?.invoke(slot, profile, scene)
}
