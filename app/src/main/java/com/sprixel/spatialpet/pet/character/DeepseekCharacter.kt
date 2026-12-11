package com.sprixel.spatialpet.pet.character

import com.sprixel.spatialpet.pet.config.PetProfileConfig
import com.sprixel.spatialpet.pet.state.PetState
import com.sprixel.spatialpet.settings.CharacterSlot
import org.json.JSONObject

internal const val DEEPSEEK_IDLE_TO_SLEEPY_SECONDS = 300f

internal data class DeepseekAnimations(val happy: String?, val sleepy: String?) {
    fun clipFor(state: PetState): String? = when (state) {
        PetState.HAPPY -> happy
        PetState.SLEEPY -> sleepy
        else -> null
    }

    companion object {
        fun from(customConfig: JSONObject?): DeepseekAnimations {
            val clips = customConfig?.optJSONObject("extendAnimations")
            fun clip(key: String): String? = (clips?.opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }
            return DeepseekAnimations(happy = clip("happy"), sleepy = clip("sleepy"))
        }
    }
}

internal class DeepseekCharacter(slot: CharacterSlot, profile: PetProfileConfig, scene: CharacterScene) :
    CharacterBase(slot, profile, scene, idleToSleepySeconds = DEEPSEEK_IDLE_TO_SLEEPY_SECONDS) {
    private val animations = DeepseekAnimations.from(profile.customConfig)

    override fun animationClip(state: PetState): String = animations.clipFor(state) ?: super.animationClip(state)

    override fun onTouch(rapidTapCount: Int) {
        requestState(PetState.HAPPY)
    }
}
