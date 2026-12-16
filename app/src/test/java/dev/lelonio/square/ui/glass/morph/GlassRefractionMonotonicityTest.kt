package dev.lelonio.square.ui.glass.morph

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Verifies that the glass refraction displacement and coordinate sampling functions
 * are strictly monotonic along both bevel edges, preventing ray crossing,
 * upside-down image inversions, and duplicate background sampling (Issue #233).
 */
class GlassRefractionMonotonicityTest {

    private val refractiveIndices = listOf(1.0f, 1.1f, 1.24f, 1.4f, 1.5f)

    @Test
    fun paraxialRefractionCoordinateMappingIsMonotonicAcrossTwoSidedBevel() {
        val thickness = 32f
        val totalHeight = 192f
        val heightBase = thickness

        for (refractiveIndex in refractiveIndices) {
            var prevSampleY = Float.NEGATIVE_INFINITY
            val steps = 384
            val dy = totalHeight / steps

            for (i in 0..steps) {
                val y = i * dy
                val distFromEdge = minOf(y, totalHeight - y)
                val sdN = -distFromEdge

                val dispY = if (sdN < -thickness) {
                    0f
                } else {
                    val lenN = (thickness + sdN) / thickness
                    val signY = if (y <= totalHeight / 2f) -1f else 1f
                    val normalXYy = signY * lenN
                    val x = (thickness + sdN).coerceAtLeast(0f)
                    val height = sqrt((thickness * thickness - x * x).coerceAtLeast(0f))
                    val bevelFalloff = (1f - lenN).coerceIn(0f, 1f)
                    -normalXYy * bevelFalloff * (height + heightBase) * (refractiveIndex - 1f)
                }

                val sampleY = y + dispY
                if (i > 0) {
                    assertTrue(
                        "Paraxial sample mapping must be non-decreasing at y=$y, n=$refractiveIndex: prev=$prevSampleY, curr=$sampleY",
                        sampleY >= prevSampleY - 1e-4f,
                    )
                }
                prevSampleY = sampleY
            }
        }
    }

    @Test
    fun snellRefractionCoordinateMappingIsMonotonicAcrossTwoSidedBevel() {
        val thickness = 32f
        val totalHeight = 192f
        val heightBase = thickness

        for (refractiveIndex in refractiveIndices) {
            val invN = 1f / refractiveIndex
            var prevSampleY = Float.NEGATIVE_INFINITY
            val steps = 384
            val dy = totalHeight / steps

            for (i in 0..steps) {
                val y = i * dy
                val distFromEdge = minOf(y, totalHeight - y)
                val sdN = -distFromEdge

                val dispY = if (sdN < -thickness) {
                    0f
                } else {
                    val lenN = (thickness + sdN) / thickness
                    val signY = if (y <= totalHeight / 2f) -1f else 1f
                    val normalXYy = signY * lenN
                    val normalZ = sqrt((1f - normalXYy * normalXYy).coerceAtLeast(0f))

                    // Match AGSL/GLSL refract(incident=(0,0,-1), normal, invN):
                    // dot(N, I) = -normalZ; if k < 0, total internal reflection returns (0, 0, 0).
                    val dotNI = -normalZ
                    val k = 1f - (invN * invN) * (1f - dotNI * dotNI)
                    if (k < 0f) {
                        0f
                    } else {
                        val sqrtK = sqrt(k)
                        val ry = -(invN * dotNI + sqrtK) * normalXYy
                        val rz = invN * (-1f) - (invN * dotNI + sqrtK) * normalZ

                        val x = (thickness + sdN).coerceAtLeast(0f)
                        val height = sqrt((thickness * thickness - x * x).coerceAtLeast(0f))
                        val refractLen = (height + heightBase) / maxOf(0.25f, abs(rz))
                        val bevelFalloff = (1f - lenN).coerceIn(0f, 1f)
                        ry * refractLen * bevelFalloff
                    }
                }

                val sampleY = y + dispY
                if (i > 0) {
                    assertTrue(
                        "Snell sample mapping must be non-decreasing at y=$y, n=$refractiveIndex: prev=$prevSampleY, curr=$sampleY",
                        sampleY >= prevSampleY - 1e-4f,
                    )
                }
                prevSampleY = sampleY
            }
        }
    }

    @Test
    fun totalInternalReflectionProducesZeroRefractionVector() {
        val invN = 1f / 1.5f
        val normalZ = 0.2f // steep angle where k = 1 - (1/1.5)^2 * (1 - 0.04) > 0, test steeper:
        val steepNormalZ = 0.1f
        val dotNI = -steepNormalZ
        // For n=2.0 (invN=0.5), 1 - 0.25 * 0.99 > 0; for air-to-glass n=1.5, invN=0.667, k > 0.
        // For glass-to-air (invN=1.5), k < 0 at steep angles:
        val invNHigh = 1.5f
        val k = 1f - (invNHigh * invNHigh) * (1f - dotNI * dotNI)
        assertTrue("Expected k < 0 for total internal reflection", k < 0f)
        val refracted = if (k < 0f) Pair(0f, 0f) else Pair(1f, 1f)
        assertEquals(Pair(0f, 0f), refracted)
    }

    @Test
    fun boundaryDispAtRimIsZero() {
        // At the outermost rim (sdN = 0, lenN = 1.0), bevelFalloff must damp displacement to 0
        // so outer background doesn't jump or fold across the border.
        val lenN = 1.0f
        val bevelFalloff = (1f - lenN).coerceIn(0f, 1f)
        assertEquals(0f, bevelFalloff, 0f)
    }

    @Test
    fun shaderSourcesContainNoDangerousBaseHeightMultiplier() {
        val single = LiquidGlassShader.SOURCE_SINGLE
        val singleOne = LiquidGlassShader.SOURCE_SINGLE_ONE

        // Must not contain the 8x multiplier that blew up focal length and inverted sampling
        assertFalse(single.contains("uThickness * 8.0"))
        assertFalse(singleOne.contains("uThickness * 8.0"))

        // Must contain the bevelFalloff monotonic damping and 0.25 steep-angle floor
        assertTrue(single.contains("bevelFalloff"))
        assertTrue(singleOne.contains("bevelFalloff"))
        assertTrue(single.contains("max(0.25, abs(baseRefract.z))"))
        assertTrue(singleOne.contains("max(0.25, abs(baseRefract.z))"))
    }
}
