package com.sprixel.spatialpet.pet.model

import androidx.annotation.MainThread
import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.HoverEffectComponent
import com.pico.spatial.core.ecs.InteractableComponent
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.Material
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.PhysicsMaterialResource
import com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial
import com.pico.spatial.core.ecs.resource.Resource
import com.pico.spatial.core.ecs.resource.ShapeResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import com.sprixel.spatialpet.pet.state.PetState
import java.io.Closeable

internal object WhiteBoxWhaleGeometry {
    const val SCALE = 0.42f
    const val FOOT_HEIGHT = 0.028f
    const val CREST_CENTER_Y = 0.226f
    const val CREST_WIDTH = 0.022f
    const val CREST_HEIGHT = 0.030f
    const val CREST_DEPTH = 0.020f

    // The scaled interaction box encloses the full avatar with a few millimeters of pinch tolerance.
    val metrics =
        PetModelMetrics(
            halfWidthMeters = 0.10f * SCALE,
            heightMeters = 0.245f * SCALE,
            halfDepthMeters = 0.12f * SCALE,
        )
}

/**
 * V1 Q-version chibi blue-whale whitebox avatar built from deduplicated PICO primitive resources.
 *
 * Coordinate convention: PICO right-handed meters (+X right, +Y up, +Z front toward user).
 * Root pivot is placed at the bottom-center resting plane (y = 0) to stay consistent with V2 GLB models.
 *
 * Guarantees atomic rollback: if any [Throwable] (including resource loading errors or coroutine
 * cancellation) occurs mid-construction, every allocated Entity and native Resource is destroyed/
 * closed before rethrowing.
 */
class WhiteBoxPetModelProvider : PetModelProvider {
    override val providerId: String = "whitebox_chibi_whale_v1"

    @MainThread
    override suspend fun createPetModel(): PetModelHandle {
        val registry = PrimitiveResourceRegistry()
        val createdEntities = mutableListOf<Entity>()

        fun createTrackedEntity(name: String): Entity =
            Entity().also { entity ->
                createdEntities.add(entity)
                entity.setName(name)
            }

        try {
            val metrics = WhiteBoxWhaleGeometry.metrics
            val centerY = metrics.heightMeters * 0.5f

            val root = createTrackedEntity("pet_root")
            val visualRoot = createTrackedEntity("pet_visual_root")
            val hitRoot = createTrackedEntity("pet_hit_body")

            val colliderShape =
                registry.track(
                    ShapeResource.createBox(
                        Vector3(
                            metrics.halfWidthMeters * 2f,
                            metrics.heightMeters,
                            metrics.halfDepthMeters * 2f,
                        )
                    )
                )
            val physicsMaterial = registry.track(PhysicsMaterialResource())

            hitRoot.apply {
                components[TransformComponent::class.java]?.setPosition(Vector3(0f, centerY, 0f))
                components.set(
                    CollisionComponent(
                        collisionShape = listOf(colliderShape),
                        physicsMaterial = physicsMaterial,
                    )
                )
                components.set(InteractableComponent())
                components.set(HoverEffectComponent())
            }

            root.addChild(visualRoot)
            visualRoot.addChild(hitRoot)

            // Reusable materials (DeepSeek blue-whale inspired soft pastel palette)
            val whaleBlueMat =
                registry.pbrMaterial(
                    key = "whale_blue",
                    hex = "#58A4FF",
                    roughness = 0.52f,
                    metallic = 0.04f,
                )
            val deepOceanMat =
                registry.pbrMaterial(
                    key = "deep_ocean_accent",
                    hex = "#3A7CE0",
                    roughness = 0.48f,
                    metallic = 0.05f,
                )
            val pearlWhiteMat =
                registry.pbrMaterial(
                    key = "pearl_white",
                    hex = "#F4F8FF",
                    roughness = 0.58f,
                    metallic = 0.02f,
                )
            val aquaCrestMat =
                registry.pbrMaterial(
                    key = "aqua_crest",
                    hex = "#7DE4FF",
                    roughness = 0.35f,
                    metallic = 0.06f,
                    emissive = Color4(0.05f, 0.16f, 0.24f, 1f),
                )
            val eyeNavyMat = registry.unlitMaterial(key = "eye_navy", hex = "#182745")
            val eyeSparkleMat = registry.unlitMaterial(key = "eye_sparkle", hex = "#FFFFFF")
            val blushPinkMat = registry.unlitMaterial(key = "blush_pink", hex = "#FF99B4")
            val mouthMat = registry.unlitMaterial(key = "mouth_soft", hex = "#39527D")

            // Reusable unit sphere mesh scaled cleanly per chibi body part (minimizes GPU mesh uploads)
            val unitSphere = registry.sphereMesh("unit_sphere", radius = 0.5f)

            fun attachPart(
                name: String,
                worldYFromFloor: Float,
                x: Float = 0f,
                z: Float = 0f,
                scale: Vector3,
                eulerDeg: EulerAngles = EulerAngles(0f, 0f, 0f),
                material: Material,
            ) {
                val modelScale = WhiteBoxWhaleGeometry.SCALE
                val part =
                    createTrackedEntity(name).apply {
                        components[TransformComponent::class.java]?.apply {
                            setPosition(
                                Vector3(x * modelScale, worldYFromFloor * modelScale - centerY, z * modelScale),
                            )
                            setEulerAngles(eulerDeg)
                            setScaleVector(Vector3(scale.x * modelScale, scale.y * modelScale, scale.z * modelScale))
                        }
                        components.set(ModelComponent(unitSphere, material))
                    }
                hitRoot.addChild(part)
            }

            // 1. Chubby pearl-white body & soft blue collar wrap
            attachPart(
                name = "pet_belly_body",
                worldYFromFloor = 0.064f,
                scale = Vector3(0.114f, 0.120f, 0.106f),
                material = pearlWhiteMat,
            )
            attachPart(
                name = "pet_cape_back",
                worldYFromFloor = 0.088f,
                z = -0.012f,
                scale = Vector3(0.118f, 0.072f, 0.098f),
                material = whaleBlueMat,
            )

            // 2. Stubby cute feet, with each ellipsoid's lowest point on local y = 0.
            val footHeight = WhiteBoxWhaleGeometry.FOOT_HEIGHT
            attachPart(
                name = "pet_foot_left",
                worldYFromFloor = footHeight * 0.5f,
                x = -0.029f,
                z = 0.014f,
                scale = Vector3(0.036f, footHeight, 0.048f),
                material = deepOceanMat,
            )
            attachPart(
                name = "pet_foot_right",
                worldYFromFloor = footHeight * 0.5f,
                x = 0.029f,
                z = 0.014f,
                scale = Vector3(0.036f, footHeight, 0.048f),
                material = deepOceanMat,
            )

            // 3. Oversized Q-version head (whale-blue hood + bright creamy front face)
            attachPart(
                name = "pet_head_hood",
                worldYFromFloor = 0.156f,
                z = -0.004f,
                scale = Vector3(0.144f, 0.130f, 0.136f),
                material = whaleBlueMat,
            )
            attachPart(
                name = "pet_face_front",
                worldYFromFloor = 0.150f,
                z = 0.024f,
                scale = Vector3(0.118f, 0.102f, 0.094f),
                material = pearlWhiteMat,
            )

            // 4. Expressive +Z front face markers (eyes, sparkles, rosy cheeks, tiny smile)
            attachPart(
                name = "pet_eye_left",
                worldYFromFloor = 0.153f,
                x = -0.026f,
                z = 0.066f,
                scale = Vector3(0.022f, 0.027f, 0.014f),
                material = eyeNavyMat,
            )
            attachPart(
                name = "pet_eye_right",
                worldYFromFloor = 0.153f,
                x = 0.026f,
                z = 0.066f,
                scale = Vector3(0.022f, 0.027f, 0.014f),
                material = eyeNavyMat,
            )
            attachPart(
                name = "pet_eye_sparkle_left",
                worldYFromFloor = 0.158f,
                x = -0.022f,
                z = 0.072f,
                scale = Vector3(0.008f, 0.009f, 0.006f),
                material = eyeSparkleMat,
            )
            attachPart(
                name = "pet_eye_sparkle_right",
                worldYFromFloor = 0.158f,
                x = 0.022f,
                z = 0.072f,
                scale = Vector3(0.008f, 0.009f, 0.006f),
                material = eyeSparkleMat,
            )
            attachPart(
                name = "pet_cheek_left",
                worldYFromFloor = 0.138f,
                x = -0.041f,
                z = 0.056f,
                scale = Vector3(0.022f, 0.013f, 0.010f),
                material = blushPinkMat,
            )
            attachPart(
                name = "pet_cheek_right",
                worldYFromFloor = 0.138f,
                x = 0.041f,
                z = 0.056f,
                scale = Vector3(0.022f, 0.013f, 0.010f),
                material = blushPinkMat,
            )
            attachPart(
                name = "pet_mouth",
                worldYFromFloor = 0.136f,
                x = 0f,
                z = 0.069f,
                scale = Vector3(0.014f, 0.008f, 0.008f),
                material = mouthMat,
            )

            // 5. Whale pectoral side fins (chibi arms)
            attachPart(
                name = "pet_fin_left",
                worldYFromFloor = 0.078f,
                x = -0.072f,
                z = 0.008f,
                scale = Vector3(0.054f, 0.026f, 0.036f),
                eulerDeg = EulerAngles(0f, 12f, 32f),
                material = deepOceanMat,
            )
            attachPart(
                name = "pet_fin_right",
                worldYFromFloor = 0.078f,
                x = 0.072f,
                z = 0.008f,
                scale = Vector3(0.054f, 0.026f, 0.036f),
                eulerDeg = EulerAngles(0f, -12f, -32f),
                material = deepOceanMat,
            )

            // 6. Whale tail & twin flukes on -Z back (makes yaw turning immediately obvious from any angle)
            attachPart(
                name = "pet_tail_stem",
                worldYFromFloor = 0.058f,
                z = -0.066f,
                scale = Vector3(0.034f, 0.030f, 0.064f),
                eulerDeg = EulerAngles(18f, 0f, 0f),
                material = deepOceanMat,
            )
            attachPart(
                name = "pet_tail_fluke_left",
                worldYFromFloor = 0.072f,
                x = -0.026f,
                z = -0.094f,
                scale = Vector3(0.052f, 0.018f, 0.034f),
                eulerDeg = EulerAngles(15f, -24f, 12f),
                material = whaleBlueMat,
            )
            attachPart(
                name = "pet_tail_fluke_right",
                worldYFromFloor = 0.072f,
                x = 0.026f,
                z = -0.094f,
                scale = Vector3(0.052f, 0.018f, 0.034f),
                eulerDeg = EulerAngles(15f, 24f, -12f),
                material = whaleBlueMat,
            )

            // 7. Cute aqua water-spout / fin crest on top of head
            val crestSize =
                Vector3(
                    WhiteBoxWhaleGeometry.CREST_WIDTH,
                    WhiteBoxWhaleGeometry.CREST_HEIGHT,
                    WhiteBoxWhaleGeometry.CREST_DEPTH,
                )
            attachPart(
                name = "pet_top_crest_left",
                worldYFromFloor = WhiteBoxWhaleGeometry.CREST_CENTER_Y,
                x = -0.014f,
                z = 0.006f,
                scale = crestSize,
                eulerDeg = EulerAngles(-12f, 0f, 26f),
                material = aquaCrestMat,
            )
            attachPart(
                name = "pet_top_crest_right",
                worldYFromFloor = WhiteBoxWhaleGeometry.CREST_CENTER_Y,
                x = 0.014f,
                z = 0.006f,
                scale = crestSize,
                eulerDeg = EulerAngles(-12f, 0f, -26f),
                material = aquaCrestMat,
            )

            return PetModelHandle(
                providerId = providerId,
                rootEntity = root,
                visualRootEntity = visualRoot,
                hitRootEntity = hitRoot,
                metrics = metrics,
                ownedResources = registry.allResources(),
                onStateChanged = { state ->
                    if (state == PetState.HELD) {
                        whaleBlueMat.setEmissiveColor(Color4(0.12f, 0.24f, 0.42f, 1f))
                        aquaCrestMat.setEmissiveColor(Color4(0.22f, 0.56f, 0.72f, 1f))
                    } else {
                        whaleBlueMat.setEmissiveColor(Color4.BLACK)
                        aquaCrestMat.setEmissiveColor(Color4(0.05f, 0.16f, 0.24f, 1f))
                    }
                },
            )
        } catch (t: Throwable) {
            createdEntities.asReversed().forEach { entity ->
                runCatching { entity.destroy(false) }
            }
            registry.closeAll()
            throw t
        }
    }
}

/**
 * Scene-lifetime resource deduplication & rollback registry for programmatic primitive models.
 * Registers each allocated [Closeable] immediately upon creation before setter configuration runs,
 * guaranteeing rollback closes partially configured materials on any exception.
 */
internal class CloseableResourceRegistry {
    private val keyedResources = linkedMapOf<String, Closeable>()
    private val extraResources = mutableListOf<Closeable>()

    fun <T : Closeable> track(resource: T): T {
        extraResources.add(resource)
        return resource
    }

    inline fun <T : Closeable> getOrCreateConfigured(
        key: String,
        factory: () -> T,
        configure: (T) -> Unit = {},
    ): T {
        val existing = keyedResources[key]
        if (existing != null) {
            @Suppress("UNCHECKED_CAST")
            return existing as T
        }
        val created = factory()
        // Register ownership before running any setter so rollback closes it if configure() throws.
        keyedResources[key] = created
        configure(created)
        return created
    }

    fun allResources(): List<Closeable> =
        keyedResources.values.toList() + extraResources.toList()

    fun closeAll(): Throwable? {
        val snapshot = allResources()
        keyedResources.clear()
        extraResources.clear()
        return disposeOwnedResourcesSafely(
            destroyRoot = {},
            resources = snapshot,
        )
    }
}

private class PrimitiveResourceRegistry {
    private val backing = CloseableResourceRegistry()

    fun <T : Resource> track(resource: T): T = backing.track(resource)

    fun sphereMesh(
        key: String,
        radius: Float,
    ): MeshResource =
        backing.getOrCreateConfigured(
            key = "mesh:$key",
            factory = { MeshResource.createSphere(radius) },
        )

    fun pbrMaterial(
        key: String,
        hex: String,
        roughness: Float,
        metallic: Float,
        emissive: Color4 = Color4.BLACK,
    ): PhysicallyBasedMaterial =
        backing.getOrCreateConfigured(
            key = "mat:$key",
            factory = { PhysicallyBasedMaterial.create(BlendingMode.OPAQUE) },
            configure = { material ->
                material.setBaseColor(Color4.fromSRGBHex(hex))
                material.setRoughness(roughness)
                material.setMetallic(metallic)
                material.setEmissiveColor(emissive)
            },
        )

    fun unlitMaterial(
        key: String,
        hex: String,
    ): UnlitMaterial =
        backing.getOrCreateConfigured(
            key = "mat:$key",
            factory = { UnlitMaterial.create(BlendingMode.OPAQUE) },
            configure = { material ->
                material.setBaseColor(Color4.fromSRGBHex(hex))
            },
        )

    fun allResources(): List<Closeable> = backing.allResources()

    fun closeAll() {
        backing.closeAll()
    }
}
