package com.sprixel.spatialpet.pet.model

import androidx.annotation.MainThread
import com.pico.spatial.core.ecs.Entity
import com.sprixel.spatialpet.pet.state.PetState
import java.io.Closeable

/**
 * Physical dimensions (meters) of a built pet model relative to its bottom-center [rootEntity].
 */
data class PetModelMetrics(
    val halfWidthMeters: Float,
    val heightMeters: Float,
    val halfDepthMeters: Float,
)

/**
 * Owns the spawned Entity hierarchy and scene-lifetime resources for a SpatialPet avatar.
 *
 * Hierarchy contract (shared by V1 whitebox and future V2 GLB providers):
 *   [rootEntity] (bottom-center floor pivot, driven by drag, gravity, wandering, and yaw)
 *     └── [visualRootEntity] (procedural breathing and yaw sway)
 *           └── [hitRootEntity] (geometric center collider + InteractableComponent + HoverEffectComponent)
 *                 └── visual meshes / loaded model hierarchy
 *
 * [onStateChanged] receives discrete [PetState] transitions so V1 can toggle held visual highlights
 * and V2 can dispatch full 7-state skeletal/procedural animations and head look-at behavior.
 */
class PetModelHandle(
    val providerId: String,
    val rootEntity: Entity,
    val visualRootEntity: Entity,
    val hitRootEntity: Entity,
    val metrics: PetModelMetrics,
    val usesSkeletalIdleAnimation: Boolean = false,
    private val preDestroyResources: List<Closeable> = emptyList(),
    private val ownedResources: List<Closeable> = emptyList(),
    private val onStateChanged: (PetState) -> Unit = {},
) {
    private var disposed: Boolean = false
    private var lastAppliedState: PetState? = null

    @MainThread
    fun applyState(state: PetState) {
        if (disposed || lastAppliedState == state) return
        lastAppliedState = state
        onStateChanged(state)
    }

    fun ownsHitEntity(candidate: Entity?): Boolean {
        if (disposed || candidate == null) return false
        var current: Entity? = candidate
        while (current != null) {
            if (current.id == rootEntity.id) return true
            current = current.getParent()
        }
        return false
    }

    @MainThread
    fun dispose() {
        if (disposed) return
        disposed = true
        disposeOwnedResourcesSafely(
            destroyRoot = { rootEntity.destroy(true) },
            resources = ownedResources,
            preDestroyResources = preDestroyResources,
        )
    }
}

/**
 * Runs [preDestroyResources] close, then [destroyRoot], then closes every [Closeable] in [resources],
 * each inside an independent `runCatching` block so a failure in any step never skips subsequent
 * cleanup. Subsequent exceptions are attached to the first failure via [Throwable.addSuppressed].
 */
internal fun disposeOwnedResourcesSafely(
    destroyRoot: () -> Unit,
    resources: Iterable<Closeable>,
    preDestroyResources: Iterable<Closeable> = emptyList(),
): Throwable? {
    var firstFailure: Throwable? = null

    fun recordFailure(throwable: Throwable) {
        val current = firstFailure
        if (current == null) {
            firstFailure = throwable
        } else {
            current.addSuppressed(throwable)
        }
    }

    for (resource in preDestroyResources) {
        runCatching { resource.close() }.onFailure(::recordFailure)
    }
    runCatching(destroyRoot).onFailure(::recordFailure)
    for (resource in resources) {
        runCatching { resource.close() }.onFailure(::recordFailure)
    }
    return firstFailure
}

/**
 * Strategy / Factory abstraction for building a SpatialPet's 3D appearance.
 *
 * V1 provides [WhiteBoxPetModelProvider] using reusable PICO primitive geometries.
 * V2 can add a `GlbPetModelProvider("asset://whale_maid_toon.glb")` implementing this
 * interface without modifying state machine, locomotion, drag, or UI code.
 */
interface PetModelProvider {
    val providerId: String

    @MainThread
    suspend fun createPetModel(): PetModelHandle
}
