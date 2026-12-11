package com.sprixel.spatialpet.pet.character

import com.sprixel.spatialpet.pet.config.PetProfileConfig
import com.sprixel.spatialpet.settings.CharacterSlot

internal object CharacterRegistry {
    private val factories: Map<String, (CharacterSlot, PetProfileConfig, CharacterScene) -> CharacterBase> =
        mapOf("deepseek" to ::DeepseekCharacter)

    fun supports(profileId: String): Boolean = profileId in factories

    fun create(slot: CharacterSlot, profile: PetProfileConfig, scene: CharacterScene): CharacterBase? =
        factories[profile.id]?.invoke(slot, profile, scene)
}
