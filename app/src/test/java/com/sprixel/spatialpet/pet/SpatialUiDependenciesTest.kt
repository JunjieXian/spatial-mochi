package com.sprixel.spatialpet.pet

import org.junit.Assert.assertThrows
import org.junit.Test

class SpatialUiDependenciesTest {
    @Test
    fun composeMaterialAndMaterial3AreAbsentFromTheAppClasspath() {
        assertThrows(ClassNotFoundException::class.java) {
            Class.forName("androidx.compose.material.MaterialThemeKt", false, javaClass.classLoader)
        }
        assertThrows(ClassNotFoundException::class.java) {
            Class.forName("androidx.compose.material3.MaterialThemeKt", false, javaClass.classLoader)
        }
    }
}
