package dev.lelonio.square.ui.glass.morph

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidGlassShaderTest {

    private val requiredUniforms = listOf(
        "uniform shader content;",
        "uniform float2 uSize;",
        "uniform float2 uGeometryOffset;",
        "uniform float2 uGeometrySize;",
        "uniform float4 uGlassColor;",
        "uniform float4 uOpticalProps;",
        "uniform float3 uLightConfig;",
        "uniform float2 uLightDirection;",
        "uniform float uWhiten;",
        "uniform float uWhitenGated;",
        "uniform float uPinchStrength;",
        "uniform float4 uEdgeConfig;",
        "uniform float uBodyMode;",
        "uniform float2 uTouchPosition;",
        "uniform float uTouchIntensity;",
        "uniform float3 uRimConfig;",
        "uniform float uLensModel;",
        "uniform float uBodyShade;",
        "uniform float uClear;",
        "uniform float4 uFrost;",
        "uniform float4 uFace;",
        "uniform float4 uFaceExtra;",
        "uniform float uNumShapes;",
        "uniform float uDpr;",
        "uniform float uBlend;",
        "uniform float uNativeEdge;",
        "uniform float uShapeData[28];",
        "uniform float uOpacity;",
        "uniform float4 uShadowA;",
        "uniform float4 uShadowB;",
    )

    private fun assertBalancedBraces(name: String, source: String) {
        var depth = 0
        for (ch in source) {
            if (ch == '{') depth++
            if (ch == '}') depth--
            assertTrue("$name has negative brace depth", depth >= 0)
        }
        assertEquals("$name has unbalanced braces", 0, depth)
    }

    @Test
    fun allShaderVariantsInitializeAndHaveBalancedBraces() {
        val fixedOne = LiquidGlassShader.fixed(
            "one",
            LiquidGlassShader.SOURCE_SHARED_ONE,
            LiquidGlassSettings.Ios27Dark.copy(frost = 0f),
        )
        val variants = mapOf(
            "SOURCE_SINGLE" to LiquidGlassShader.SOURCE_SINGLE,
            "SOURCE_SINGLE_ONE" to LiquidGlassShader.SOURCE_SINGLE_ONE,
            "SOURCE_SHARED" to LiquidGlassShader.SOURCE_SHARED,
            "SOURCE_SHARED_ONE" to LiquidGlassShader.SOURCE_SHARED_ONE,
            "SOURCE_SHARED_PLAIN" to LiquidGlassShader.SOURCE_SHARED_PLAIN,
            "FIXED_SHARED_ONE" to fixedOne,
        )
        for ((name, src) in variants) {
            assertTrue("$name should be non-empty", src.isNotBlank())
            assertBalancedBraces(name, src)
        }
    }

    @Test
    fun fallbackSingleShadersUseSingleTapLookup() {
        for (src in listOf(
            LiquidGlassShader.SOURCE_SINGLE,
            LiquidGlassShader.SOURCE_SINGLE_ONE,
        )) {
            assertFalse("4-tap bilinear should be removed", src.contains("p0 + float2(1.5, 0.5)"))
            assertTrue("single hardware-filtered eval should be present", src.contains("return float4(content.eval(uv * size));"))
        }
    }

    @Test
    fun sharedOneUsesAnalyticGradientFp16AndRequiredUniforms() {
        val sharedOne = LiquidGlassShader.SOURCE_SHARED_ONE
        assertTrue("SOURCE_SHARED_ONE should use analytic grad0", sharedOne.contains("float3 outline = grad0(fragCoord);"))
        assertFalse("SOURCE_SHARED_ONE should not use 4-tap finite diff", sharedOne.contains("sceneSDF(fragCoord + float2(stepDist, 0.0)"))
        assertTrue("SOURCE_SHARED_ONE should expose uPageMap", sharedOne.contains("uniform float4 uPageMap;"))

        val fixedOne = LiquidGlassShader.fixed(
            "one",
            sharedOne,
            LiquidGlassSettings.Ios27Dark.copy(frost = 0f),
        )
        assertTrue("fixed shared shader should use half precision colors", fixedOne.contains("const half3 LUMA_WEIGHTS = half3("))
        for (uniform in requiredUniforms) {
            assertTrue("Missing required uniform in fixed shared shader: $uniform", fixedOne.contains(uniform))
        }
    }
}
