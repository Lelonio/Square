// The settings and the uniforms they become are ported from liquid_glass_widgets,
// MIT (lib/src/engine/liquid_glass_settings.dart,
// lib/src/engine/rendering/liquid_glass_render_object.dart,
// lib/src/engine/liquid_glass_blend_group.dart, lib/constants/glass_shadow.dart;
// https://github.com/sdegenaar/liquid_glass_widgets, commit 59118973).
// Copyright (c) 2024–2026 Sebastian Degenaar; engine derived from
// liquid_glass_renderer, Copyright 2025 Tim Lehmann for whynotmake.it.
// See LICENSE-liquid-glass.txt beside this file.

package dev.lelonio.square.ui.glass.morph

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntSize
import dev.lelonio.square.ui.glass.backdrop.Backdrop
import dev.lelonio.square.ui.glass.backdrop.drawTouch
import kotlin.math.cos
import kotlin.math.sin

/**
 * The AGSL material is an optional enhancement, not a prerequisite for the
 * interface. A few GPU drivers reject its large program at compile time (for
 * example the Adreno driver in Xiaomi M2012K11G on Android 14). Remember that
 * result for this process so a failed compile cannot take the app down again.
 */
object LiquidGlassRenderer {
    private var available by mutableStateOf(true)

    val enabled: Boolean
        get() = available && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    /**
     * The menus' blend group, on the single-input program the bars use.
     *
     * The full program reads a sharp and a blurred backdrop and re-evaluates
     * the whole scene of shapes to clip between them; inlined, that is large
     * enough that the Adreno driver took more than fifteen seconds to link it
     * the first time a menu opened after an install, with the render thread
     * and so the whole app frozen meanwhile (an ANR on the sort menus). Outside
     * its shapes the shader draws nothing, so the sharp picture only ever
     * showed in the rim's band, where the bars already read the blurred one.
     */
    fun groupShader(): android.graphics.RuntimeShader? = create("blend group") {
        android.graphics.RuntimeShader(LiquidGlassShader.SOURCE_SINGLE)
    }

    /** [groupShader] over a page the panes share their picture of. */
    fun sharedGroupShader(): android.graphics.RuntimeShader? = create("shared blend group") {
        android.graphics.RuntimeShader(LiquidGlassShader.SOURCE_SHARED)
    }

    fun unavailable(error: Throwable) {
        if (available) {
            android.util.Log.w("SquareGlass", "Liquid Glass is unavailable on this GPU; using compatible glass", error)
            available = false
        }
    }

    private inline fun create(label: String, factory: () -> android.graphics.RuntimeShader): android.graphics.RuntimeShader? {
        if (!enabled) return null
        return runCatching(factory).onFailure {
            android.util.Log.w("SquareGlass", "could not compile Liquid Glass $label", it)
            available = false
        }.getOrNull()
    }
}

/** One of upstream's BoxShadows under the glass: black at [alpha], in logical pixels. */
@Immutable
data class GlassShadowLayer(
    val alpha: Float,
    val blurRadius: Float,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
)

/** Upstream's `GlassLensModel`. */
enum class GlassLensModel { Spherical, Paraxial }

/** Upstream's `GlassBodyMode`. */
enum class GlassBodyMode { Adaptive, Clear }

/**
 * Upstream's `LiquidGlassSettings`, the fields its render pass reads, with
 * upstream's defaults and its `effective*` getters.
 */
@Immutable
data class LiquidGlassSettings(
    val visibility: Float = 1f,
    /** No backdrop behind it at all: its edge and its light over what is there. */
    val clear: Boolean = false,
    val glassColor: Color = Color(255, 255, 255, 0),
    val thickness: Float = 20f,
    val blur: Float = 5f,
    val chromaticAberration: Float = 0.01f,
    val lightAngle: Float = DEFAULT_LIGHT_ANGLE,
    val lightIntensity: Float = 0.5f,
    val ambientStrength: Float = 0f,
    val ambientRim: Float = 0f,
    val fresnelStrength: Float = 1f,
    val refractiveIndex: Float = 1.2f,
    val saturation: Float = 1.5f,
    val shadowElevation: Float = 1f,
    val whitenStrength: Float = 0f,
    val whitenGated: Boolean = true,
    val edgeAbsorption: Float = 0f,
    val rimShade: Float = 0f,
    val rimShadeEnds: Float = 0.2f,
    val rimLight: Float = 0f,
    val bodyShade: Float = 0f,
    val lensModel: GlassLensModel = GlassLensModel.Spherical,
    val bodyMode: GlassBodyMode = GlassBodyMode.Adaptive,
    val pinchStrength: Float = 0f,
    /**
     * iOS 27's frost: a heavy blur of the backdrop, a Gaussian sigma in
     * logical pixels, laid over a lightly blurred copy of it at
     * [frostOpacity]. 0, the default, leaves the glass as it was.
     */
    val frost: Float = 0f,
    val frostOpacity: Float = 1f,
    /** How far the copy may stray from the cloud, one side only; see upstream. */
    val frostClamp: Float = 0f,
    /** How many times a white pixel outweighs a black one in the cloud. */
    val frostWeight: Float = 1f,
    /** The same, for the copy of the content showing through the frost. */
    val blurWeight: Float = 1f,
    /**
     * Upstream's `shadow`: the glass's own shadows on a light page, in place
     * of the elevation's. Null takes [shadowElevation]'s.
     */
    val shadow: List<GlassShadowLayer>? = null,
    /**
     * Upstream's `sizeAdaptive`: the glass follows the surface's size as
     * CoreAnimation's glassFace does (see GlassFaceOptics): its luminance
     * mapping, its frost's opacity, its bevel and its shadow.
     */
    val sizeAdaptive: Boolean = false,
) {
    /**
     * Upstream's `effectiveShadow`: [shadow] where given, else the default
     * pair scaled by the elevation, either way faded with [visibility].
     */
    val effectiveShadow: List<GlassShadowLayer>
        get() {
            shadow?.let { list -> return list.map { it.copy(alpha = it.alpha * visibility) } }
            val e = effectiveShadowElevation
            if (e <= 0f) return emptyList()
            return listOf(
                GlassShadowLayer(alpha = (0.06f * e).coerceIn(0f, 1f), blurRadius = 8f * e, offsetY = 2f * e),
                GlassShadowLayer(alpha = (0.02f * e).coerceIn(0f, 1f), blurRadius = 2f * e, offsetY = 1f * e),
            )
        }

    val effectiveGlassColor: Color get() = glassColor.copy(alpha = glassColor.alpha * visibility)
    val effectiveThickness: Float get() = thickness * visibility
    val effectiveBlur: Float get() = blur * visibility
    val effectiveChromaticAberration: Float get() = chromaticAberration * visibility
    val effectiveLightIntensity: Float get() = lightIntensity * visibility
    val effectiveFresnelStrength: Float get() = fresnelStrength * visibility
    val effectiveAmbientRim: Float get() = ambientRim * visibility
    val effectiveAmbientStrength: Float get() = ambientStrength * visibility
    val effectiveShadowElevation: Float get() = shadowElevation * visibility
    val effectiveWhitenStrength: Float get() = whitenStrength * visibility
    val effectiveEdgeAbsorption: Float get() = edgeAbsorption * visibility
    val effectiveRimShade: Float get() = rimShade * visibility
    val effectiveRimLight: Float get() = rimLight * visibility
    val effectiveBodyShade: Float get() = bodyShade * visibility
    val effectiveSaturation: Float get() = 1f + (saturation - 1f) * visibility
    val effectiveRefractiveIndex: Float get() = 1f + (refractiveIndex - 1f) * visibility
    val effectiveFrost: Float get() = frost * visibility

    companion object {
        /** Upstream's `GlassDefaults.lightAngle`: 0.75π. */
        const val DEFAULT_LIGHT_ANGLE = (0.75 * 3.14159265358979).toFloat()

        /**
         * Upstream's `LiquidGlassSettings.ios27Light`: iOS 27's
         * `glassEffect(.regular)` in the light appearance, as measured
         * against the native control.
         */
        val Ios27Light = LiquidGlassSettings(
            glassColor = Color(0x87F8F8F8),
            saturation = 2.1f,
            blur = 0.6f,
            blurWeight = 0.8f,
            frost = 8f,
            frostOpacity = 0.5f,
            frostClamp = 0.4f,
            frostWeight = 2.0f,
            thickness = 32f,
            refractiveIndex = 1.24f,
            lensModel = GlassLensModel.Paraxial,
            lightAngle = (Math.PI / 2).toFloat(),
            lightIntensity = 0f,
            fresnelStrength = 0f,
            chromaticAberration = 0f,
            edgeAbsorption = 0.035f,
            rimShade = 1f,
            // Upstream #562: the light line keeps 30% at the light axis' ends.
            rimShadeEnds = 0.3f,
            rimLight = 1f,
            shadow = listOf(GlassShadowLayer(alpha = 10f / 255f, blurRadius = 10f, offsetY = 7f)),
            sizeAdaptive = true,
        )

        /** Upstream's `LiquidGlassSettings.ios27Dark`; see [Ios27Light]. */
        val Ios27Dark = LiquidGlassSettings(
            glassColor = Color(0x1FFFFFFF),
            saturation = 1.4f,
            blur = 0.6f,
            blurWeight = 2.5f,
            frost = 8f,
            frostOpacity = 0.65f,
            frostClamp = -0.45f,
            frostWeight = 0.5f,
            thickness = 32f,
            refractiveIndex = 1.24f,
            lensModel = GlassLensModel.Paraxial,
            lightAngle = (-Math.PI / 2).toFloat(),
            lightIntensity = 0f,
            fresnelStrength = 0f,
            chromaticAberration = 0f,
            edgeAbsorption = 0.035f,
            rimShade = 1f,
            rimShadeEnds = 0f,
            rimLight = 1.15f,
            bodyShade = 0.28f,
            shadowElevation = 0f,
            sizeAdaptive = true,
        )

        /** Upstream's frostGhostMaxSigma: the widest blur, in physical px, the shader draws itself under a frost. */
        const val FROST_GHOST_MAX_SIGMA = 2.4f

        /**
         * What upstream's GlassMenu falls back to with no theme above it: the
         * menu's own glass.
         */
        val Menu = LiquidGlassSettings(
            blur = 10f,
            thickness = 10f,
            glassColor = Color(255, 255, 255, (0.12f * 255).toInt()),
            lightAngle = DEFAULT_LIGHT_ANGLE,
            lightIntensity = 0.7f,
            ambientStrength = 0.4f,
            saturation = 1.2f,
            refractiveIndex = 0.7f,
            chromaticAberration = 0f,
        )
    }
}

/** Upstream's `LiquidRoundedRectangle`, `LiquidRoundedSuperellipse` and `LiquidOval` as shader types. */
enum class LiquidShapeType(val shaderIndex: Float) { Squircle(1f), Oval(2f), RoundedRectangle(3f) }

/** One shape of a blend group, in the surface's own logical pixels. */
@Immutable
data class LiquidShape(
    val type: LiquidShapeType,
    val bounds: Rect,
    val cornerRadius: Float,
    val bottomCornerRadius: Float = cornerRadius,
)

/** One frame of a blend group: its shapes, their blend, and the group's opacity. */
@Immutable
data class LiquidGlassFrame(
    val shapes: List<LiquidShape>,
    /** Upstream's `LiquidGlassBlendGroup.blend`, in logical pixels. */
    val blend: Float,
    /** Upstream wraps the whole layer in an `Opacity`; this is that. */
    val opacity: Float = 1f,
)

/**
 * The page under a blend group, read live, as upstream reads its backdrop
 * every frame: recorded into a layer whose effect is the blur and then the
 * glass, so the shader always refracts what is under it now.
 *
 * It used to be read once, when the group appeared, on the thought that
 * nothing under a modal menu moves while it is open. In the player it does:
 * a Canvas starting, the next song's cover, a video. The menu kept the page
 * as it was when it opened (the last song's red over a dark clip) and read
 * as a picture of glass rather than glass.
 */
@Stable
class LiquidGlassCapture internal constructor(
    internal val layer: GraphicsLayer,
    private val view: android.view.View,
) : androidx.compose.runtime.RememberObserver {
    internal var coordinates: LayoutCoordinates? = null

    internal val shader: android.graphics.RuntimeShader? = LiquidGlassRenderer.groupShader()
    internal val shapeData = FloatArray(LiquidGlassShader.MAX_SHAPES * LiquidGlassShader.SHAPE_STRIDE)

    /** Whether the shader can draw: there is no picture to wait for. */
    val ready: Boolean
        get() = shader != null

    private var reader: dev.lelonio.square.ui.glass.backdrop.SharedCaptureReader? = null
    private var sharedShader: android.graphics.RuntimeShader? = null

    /** The program over the page's shared picture, where the menu can read one; see SharedCapture. */
    internal fun shared(backdrop: Backdrop, blurPx: Float): android.graphics.RuntimeShader? {
        if (Build.VERSION.SDK_INT < 34 || blurPx <= 0f) return null
        if (backdrop.captureSources.isNullOrEmpty()) return null
        if (!dev.lelonio.square.ui.glass.backdrop.SharedCaptures.availableTo(view)) return null
        return sharedShader ?: LiquidGlassRenderer.sharedGroupShader()?.also { sharedShader = it }
    }

    @androidx.annotation.RequiresApi(34)
    internal fun readPage(shader: android.graphics.RuntimeShader, backdrop: Backdrop, blurPx: Float): Boolean {
        val reader = reader ?: dev.lelonio.square.ui.glass.backdrop.SharedCaptureReader().also { reader = it }
        return reader.read(shader, backdrop.captureSources ?: return false, coordinates, blurPx, 0f, 1f)
    }

    @get:androidx.annotation.RequiresApi(34)
    internal val damage: android.graphics.RenderNode? get() = reader?.damage

    private fun leave() {
        if (Build.VERSION.SDK_INT >= 34) reader?.leave()
    }

    override fun onRemembered() = Unit
    override fun onForgotten() = leave()
    override fun onAbandoned() = leave()
}

@Composable
fun rememberLiquidGlassCapture(): LiquidGlassCapture {
    val layer = rememberGraphicsLayer()
    val view = androidx.compose.ui.platform.LocalView.current
    return remember(layer, view) { LiquidGlassCapture(layer, view) }
}

/**
 * A blend group of liquid glass shapes, drawn over [backdrop] with upstream's
 * render pass.
 *
 * Covers the whole surface it is put on and draws only where [frame]'s shapes
 * (and their shadows) are. Light-mode shadows follow upstream: none on a dark
 * page. Below Android 13 there is no runtime shader, and nothing is drawn.
 */
fun Modifier.liquidGlassGroup(
    backdrop: Backdrop,
    capture: LiquidGlassCapture,
    settings: LiquidGlassSettings,
    darkPage: Boolean,
    frame: () -> LiquidGlassFrame,
): Modifier = this
    .onGloballyPositioned { capture.coordinates = it }
    .drawBehind {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return@drawBehind
        val shader = capture.shader ?: return@drawBehind
        val pixels = IntSize(size.width.toInt(), size.height.toInt())
        if (pixels.width <= 0 || pixels.height <= 0) return@drawBehind
        val current = frame()
        if (current.opacity <= 0f || current.shapes.isEmpty()) return@drawBehind

        val blurPx = blurRadiusForSigma(settings.effectiveBlur * density)
        val shared = capture.shared(backdrop, blurPx)
        if (shared != null && Build.VERSION.SDK_INT >= 34) {
            val covers = writeUniforms(shared, capture, settings, darkPage, current, density, size.width, size.height)
                .intersect(Rect(0f, 0f, size.width, size.height))
            if (covers.isEmpty || !capture.readPage(shared, backdrop, blurPx)) return@drawBehind
            drawRect(androidx.compose.ui.graphics.ShaderBrush(shared), covers.topLeft, covers.size)
            capture.damage?.let { drawTouch(it, pixels.width, pixels.height) }
            return@drawBehind
        }
        writeUniforms(shader, capture, settings, darkPage, current, density, size.width, size.height)
        // The page under the group, blurred as upstream's blur pass blurs it,
        // then put through the glass. Made again each frame: the effect takes
        // the shader's uniforms as they are when it is made.
        val glass = android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "content")
        val blur = blurEffect(settings.effectiveBlur * density)?.asAndroidRenderEffect()
        capture.layer.renderEffect = (
            if (blur != null) android.graphics.RenderEffect.createChainEffect(glass, blur) else glass
            ).asComposeRenderEffect()
        capture.layer.record(pixels) {
            with(backdrop) {
                drawBackdrop(density = this@record, coordinates = capture.coordinates)
            }
        }
        drawLayer(capture.layer)
    }

/**
 * Upstream's blur pass: `ImageFilter.blur(sigma, mirror)`, where [sigmaPx] is
 * the blur in physical pixels. Android's blur takes a radius and turns it into
 * a sigma as `0.57735 * radius + 0.5`; this undoes that, so the sigma is the
 * same.
 */
private fun blurEffect(sigmaPx: Float): androidx.compose.ui.graphics.RenderEffect? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || sigmaPx <= 0.5f) return null
    val radius = (sigmaPx - 0.5f) / 0.57735f
    return android.graphics.RenderEffect
        .createBlurEffect(radius, radius, android.graphics.Shader.TileMode.MIRROR)
        .asComposeRenderEffect()
}

/** Upstream's uniforms, from `LiquidGlassRenderObject` and `LiquidGlassBlendGroup`. */
private fun writeUniforms(
    shader: android.graphics.RuntimeShader,
    capture: LiquidGlassCapture,
    settings: LiquidGlassSettings,
    darkPage: Boolean,
    frame: LiquidGlassFrame,
    dpr: Float,
    width: Float,
    height: Float,
): Rect {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return Rect.Zero
    // The visual thickness was tuned at 3x; scale keeps it the same logical width.
    val scale = dpr / 3f
    val lightDirX = cos(settings.lightAngle)
    val lightDirY = -sin(settings.lightAngle)

    shader.setFloatUniform("uSize", width, height)

    // Upstream's matte: the shapes' union, inflated for the anti-aliasing band.
    var left = Float.POSITIVE_INFINITY
    var top = Float.POSITIVE_INFINITY
    var right = Float.NEGATIVE_INFINITY
    var bottom = Float.NEGATIVE_INFINITY
    val shapes = frame.shapes.take(LiquidGlassShader.MAX_SHAPES)
    shapes.forEachIndexed { index, shape ->
        left = minOf(left, shape.bounds.left)
        top = minOf(top, shape.bounds.top)
        right = maxOf(right, shape.bounds.right)
        bottom = maxOf(bottom, shape.bounds.bottom)
        val base = index * LiquidGlassShader.SHAPE_STRIDE
        capture.shapeData[base] = shape.type.shaderIndex
        capture.shapeData[base + 1] = shape.bounds.center.x * dpr
        capture.shapeData[base + 2] = shape.bounds.center.y * dpr
        capture.shapeData[base + 3] = shape.bounds.width * dpr
        capture.shapeData[base + 4] = shape.bounds.height * dpr
        capture.shapeData[base + 5] = shape.cornerRadius * dpr
        capture.shapeData[base + 6] = shape.bottomCornerRadius * dpr
    }
    val inflate = frame.blend * 0.25f + 3f / dpr
    shader.setFloatUniform("uGeometryOffset", (left - inflate) * dpr, (top - inflate) * dpr)
    shader.setFloatUniform(
        "uGeometrySize",
        (right - left + 2 * inflate) * dpr,
        (bottom - top + 2 * inflate) * dpr,
    )

    val face = GlassFaceOptics.resolve(
        settings,
        shapes.maxOfOrNull { minOf(it.bounds.width, it.bounds.height) } ?: 0f,
    )
    shader.setFloatUniform("uFace", face.faceBlack, face.faceWhite, face.faceMaxLuma, face.faceFillAlpha)
    shader.setFloatUniform("uFaceExtra", face.faceChroma, face.bleedStrength, face.bleedSign, face.lumaBracketTint)
    val glass = settings.effectiveGlassColor
    shader.setFloatUniform("uGlassColor", glass.red, glass.green, glass.blue, glass.alpha)
    shader.setFloatUniform(
        "uOpticalProps",
        settings.effectiveRefractiveIndex,
        settings.effectiveChromaticAberration,
        face.thickness * scale,
        1f,
    )
    shader.setFloatUniform(
        "uLightConfig",
        settings.effectiveLightIntensity,
        settings.effectiveAmbientStrength,
        settings.effectiveSaturation,
    )
    shader.setFloatUniform("uLightDirection", lightDirX, lightDirY)
    shader.setFloatUniform("uWhiten", settings.effectiveWhitenStrength)
    shader.setFloatUniform("uWhitenGated", if (settings.whitenGated) 1f else 0f)
    shader.setFloatUniform("uPinchStrength", settings.pinchStrength)
    shader.setFloatUniform(
        "uEdgeConfig",
        settings.effectiveAmbientRim * scale,
        settings.effectiveFresnelStrength,
        scale,
        settings.effectiveEdgeAbsorption,
    )
    shader.setFloatUniform("uBodyMode", if (settings.bodyMode == GlassBodyMode.Clear) 1f else 0f)
    shader.setFloatUniform("uTouchPosition", 0f, 0f)
    shader.setFloatUniform("uTouchIntensity", 0f)
    shader.setFloatUniform(
        "uRimConfig",
        settings.effectiveRimShade,
        settings.effectiveRimLight,
        settings.rimShadeEnds,
    )
    shader.setFloatUniform("uLensModel", if (settings.lensModel == GlassLensModel.Paraxial) 1f else 0f)
    shader.setFloatUniform("uBodyShade", settings.effectiveBodyShade.coerceIn(0f, 1f))

    shader.setFloatUniform("uNumShapes", shapes.size.toFloat())
    shader.setFloatUniform("uDpr", dpr)
    shader.setFloatUniform("uBlend", frame.blend * dpr)
    shader.setFloatUniform("uNativeEdge", settings.nativeEdge(frosted = false))
    shader.setFloatUniform("uShapeData", capture.shapeData)

    shader.setFloatUniform("uOpacity", frame.opacity.coerceIn(0f, 1f))

    // GlassShadow.scaled(elevation): an elevation and a contact shadow, light
    // pages only. A BoxShadow's sigma is 0.57735 × its blur radius + 0.5.
    val elevation = settings.effectiveShadowElevation
    if (darkPage || elevation <= 0f) {
        shader.setFloatUniform("uShadowA", 0f, 0f, 0f, 0f)
        shader.setFloatUniform("uShadowB", 0f, 0f, 0f, 0f)
    } else {
        fun sigma(blurRadius: Float) = (blurRadius * 0.57735f + 0.5f) * dpr
        // At 1, GlassShadow.defaults itself: 0x0F and 0x05 black.
        val elevationAlpha = if (elevation == 1f) 15f / 255f else (0.06f * elevation).coerceIn(0f, 1f)
        val contactAlpha = if (elevation == 1f) 5f / 255f else (0.02f * elevation).coerceIn(0f, 1f)
        shader.setFloatUniform(
            "uShadowA",
            elevationAlpha, sigma(8f * elevation), 0f, 2f * elevation * dpr,
        )
        shader.setFloatUniform(
            "uShadowB",
            contactAlpha, sigma(2f * elevation), 0f, 1f * elevation * dpr,
        )
    }

    // What the draw has to cover: the matte, and the elevation shadow's reach
    // (two sigmas past its offset; see the shader's shadowEnd).
    val shadowReach = if (darkPage || elevation <= 0f) 0f else
        ((8f * elevation * 0.57735f + 0.5f) * 2f + 2f * elevation)
    return Rect(
        (left - inflate - shadowReach) * dpr,
        (top - inflate - shadowReach) * dpr,
        (right + inflate + shadowReach) * dpr,
        (bottom + inflate + shadowReach) * dpr,
    )
}

/** Upstream's `lerpDouble`. */
internal fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

