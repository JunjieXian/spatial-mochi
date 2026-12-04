package com.sprixel.spatialpet.pet.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.Closeable

class ResourceLifecycleTest {
    private class FakeCloseable(
        val id: String,
        private val onCloseFailure: Throwable? = null,
    ) : Closeable {
        var closeCount: Int = 0
            private set

        override fun close() {
            closeCount++
            if (onCloseFailure != null) {
                throw onCloseFailure
            }
        }
    }

    @Test
    fun materialConfigurationFailure_closesAlreadyCreatedMaterialOnRollback() {
        val registry = CloseableResourceRegistry()
        val healthyMaterial =
            registry.getOrCreateConfigured(
                key = "mat:healthy",
                factory = { FakeCloseable("healthy") },
                configure = { /* succeeds */ },
            )
        val trackedExtra = registry.track(FakeCloseable("shape"))

        var createdFailingMaterial: FakeCloseable? = null
        try {
            registry.getOrCreateConfigured(
                key = "mat:failing",
                factory = { FakeCloseable("failing").also { createdFailingMaterial = it } },
                configure = { throw IllegalArgumentException("simulated setter failure") },
            )
            fail("Expected setter failure to propagate")
        } catch (expected: IllegalArgumentException) {
            assertEquals("simulated setter failure", expected.message)
        }

        // Rollback must close not only previously created resources, but also the newly
        // allocated material whose setter threw during configuration.
        registry.closeAll()

        assertEquals(1, healthyMaterial.closeCount)
        assertEquals(1, trackedExtra.closeCount)
        assertNotNull(createdFailingMaterial)
        assertEquals(1, createdFailingMaterial!!.closeCount)
    }

    @Test
    fun disposeOwnedResourcesSafely_whenDestroyAndCloseThrow_stillClosesAllRemainingResources() {
        val firstRes = FakeCloseable("r1", onCloseFailure = IllegalStateException("close r1 failed"))
        val secondRes = FakeCloseable("r2")
        val thirdRes = FakeCloseable("r3", onCloseFailure = IllegalArgumentException("close r3 failed"))

        val failure =
            disposeOwnedResourcesSafely(
                destroyRoot = { throw RuntimeException("entity destroy failed") },
                resources = listOf(firstRes, secondRes, thirdRes),
            )

        assertEquals(1, firstRes.closeCount)
        assertEquals(1, secondRes.closeCount)
        assertEquals(1, thirdRes.closeCount)

        assertNotNull(failure)
        assertEquals("entity destroy failed", failure!!.message)
        assertEquals(2, failure.suppressed.size)
        assertEquals("close r1 failed", failure.suppressed[0].message)
        assertEquals("close r3 failed", failure.suppressed[1].message)
    }

    @Test
    fun closeableResourceRegistry_closeAll_whenOneCloseThrows_closesOthersAndClearsRegistry() {
        val registry = CloseableResourceRegistry()
        val first = registry.getOrCreateConfigured("mat:a", { FakeCloseable("a", RuntimeException("boom")) })
        val second = registry.getOrCreateConfigured("mat:b", { FakeCloseable("b") })
        val third = registry.track(FakeCloseable("c"))

        val failure = registry.closeAll()

        assertNotNull(failure)
        assertTrue(failure is RuntimeException)
        assertEquals(1, first.closeCount)
        assertEquals(1, second.closeCount)
        assertEquals(1, third.closeCount)
        assertTrue(registry.allResources().isEmpty())

        // Subsequent closeAll() is a clean no-op without double-closing.
        registry.closeAll()
        assertEquals(1, first.closeCount)
        assertEquals(1, second.closeCount)
        assertEquals(1, third.closeCount)
    }
}
