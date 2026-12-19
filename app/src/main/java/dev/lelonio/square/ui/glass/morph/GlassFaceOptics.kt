// liquid_glass_widgets' lib/src/engine/glass_face_optics.dart, MIT:
//
//   https://github.com/sdegenaar/liquid_glass_widgets (commit d1b809d1)
//
//   Copyright 2026, Sebastian Degenaar for pixel-innovations.com (liquid_glass_widgets)
//
// See LICENSE-liquid-glass.txt beside this file. Only the iOS 27 half: this
// app draws no iOS 26 preset, and the iOS 26 branch never resolves here.

package dev.lelonio.square.ui.glass.morph

import kotlin.math.max
import kotlin.math.min

/**
 * CoreAnimation's glassFace for one surface of a given size: how the
 * backdrop's luminance is mapped under the glass (uFace, uFaceExtra), and
 * the size-adaptive thickness, frost opacity and shadow that go with it.
 *
 * Inactive ([isActive] false) leaves the render pass on its older body:
 * saturation, tint and body shade.
 */
internal class GlassFaceOptics(
    val faceBlack: Float,
    val faceWhite: Float,
    val faceMaxLuma: Float,
    val faceFillAlpha: Float,
    val faceChroma: Float,
    val bleedStrength: Float,
    val bleedSign: Float,
    val lumaBracketTint: Float,
    val frostOpacity: Float,
    val thickness: Float,
    val shadowOpacityScale: Float,
) {
    val isActive: Boolean get() = faceWhite > faceBlack

    companion object {
        /**
         * Upstream's `resolveGlassFaceOptics`, for [settings] on a surface whose
         * shortest side is [shortestSide] logical pixels.
         */
        fun resolve(settings: LiquidGlassSettings, shortestSide: Float): GlassFaceOptics {
            val thickness = effectiveThickness(settings, shortestSide)
            fun inactive() = GlassFaceOptics(
                faceBlack = 0f, faceWhite = 0f, faceMaxLuma = 1f, faceFillAlpha = 0f,
                faceChroma = 1f, bleedStrength = 0f, bleedSign = 0f, lumaBracketTint = 0f,
                frostOpacity = settings.frostOpacity.coerceIn(0f, 1f),
                thickness = settings.effectiveThickness,
                shadowOpacityScale = 1f,
            )
            if (!settings.sizeAdaptive || settings.bodyMode == GlassBodyMode.Clear ||
                settings.clear || settings.visibility <= 0.001f
            ) {
                return inactive()
            }
            if (settings.effectiveFrost <= 0.001f && settings.effectiveBlur <= 0.001f &&
                settings.effectiveThickness <= 0.001f && settings.glassColor.alpha <= 0.001f
            ) {
                return inactive()
            }
            val dark = settings.frostClamp < 0f
            val gc = settings.glassColor
            val rgb = gc.copy(alpha = 1f)
            val ios27 = settings.rimShade > 0f ||
                (!dark && rgb == LiquidGlassSettings.Ios27Light.glassColor.copy(alpha = 1f)) ||
                (dark && kotlin.math.abs(settings.frostClamp + 0.45f) < 0.01f)
            if (!ios27) return inactive()
            val preset = if (dark) LiquidGlassSettings.Ios27Dark else LiquidGlassSettings.Ios27Light
            val presetColor = preset.glassColor
            val chroma = max(gc.red, max(gc.green, gc.blue)) - min(gc.red, min(gc.green, gc.blue))
            val chromatic = chroma > 0.04f
            // An achromatic film the listener has changed, or thickened past
            // the preset's, is theirs: the face model would discard it.
            if (!chromatic && (rgb != presetColor.copy(alpha = 1f) || gc.alpha > presetColor.alpha + 0.005f)) {
                return inactive()
            }
            val alphaPresence = if (!chromatic && presetColor.alpha > 0.001f) {
                (gc.alpha / presetColor.alpha).coerceIn(0f, 1f)
            } else {
                1f
            }
            val presence = settings.visibility.coerceIn(0f, 1f) * alphaPresence
            if (presence <= 0.001f) return inactive()

            val h = if (shortestSide.isFinite() && shortestSide > 0f) shortestSide.coerceIn(24f, 160f) else 44f
            // 0 at 64 pt and under (pills, buttons, bars), 1 at 160 pt (cards, menus, sheets).
            val largeT = ((h - 64f) / 96f).coerceIn(0f, 1f)
            val darkCapT = ((h - 64f) / 40f).coerceIn(0f, 1f)

            var faceBlack: Float
            var faceWhite: Float
            var faceMaxLuma: Float
            var faceFillAlpha: Float
            var faceChroma: Float
            var bleedStrength: Float
            val bleedSign: Float
            if (dark) {
                faceBlack = 0.125f
                faceWhite = 1.125f
                faceMaxLuma = lerp(0.60f, 0.35f, darkCapT)
                faceFillAlpha = 0f
                faceChroma = 1.30f
                bleedStrength = 0.80f * largeT
                bleedSign = -1f
            } else {
                faceBlack = 0.40f
                faceWhite = 0.97f
                faceMaxLuma = 0.97f
                faceFillAlpha = 0.20f
                faceChroma = 1.20f
                bleedStrength = 0.50f * largeT
                bleedSign = 1f
            }
            if (presence < 1f) {
                faceBlack = lerp(0f, faceBlack, presence)
                faceWhite = lerp(1f, faceWhite, presence)
                faceMaxLuma = lerp(1f, faceMaxLuma, presence)
                faceFillAlpha *= presence
                faceChroma = lerp(1f, faceChroma, presence)
                bleedStrength *= presence
            }
            // The preset's frost opacity on controls, ramping to a full cloud
            // by 160 pt; one set by hand passes through.
            val baseFrostOpacity = settings.frostOpacity.coerceIn(0f, 1f)
            val frostOpacity = if (kotlin.math.abs(baseFrostOpacity - preset.frostOpacity) < 0.005f) {
                lerp(baseFrostOpacity, 1f, largeT)
            } else {
                baseFrostOpacity
            }
            return GlassFaceOptics(
                faceBlack = faceBlack,
                faceWhite = faceWhite,
                faceMaxLuma = faceMaxLuma,
                faceFillAlpha = faceFillAlpha,
                faceChroma = faceChroma,
                bleedStrength = bleedStrength,
                bleedSign = bleedSign,
                lumaBracketTint = 1f,
                frostOpacity = frostOpacity,
                thickness = thickness,
                shadowOpacityScale = lerp(1f, 0.55f, largeT),
            )
        }

        /**
         * Upstream's `resolveEffectiveGlassThickness`: a size-adaptive bevel is
         * held to three quarters of the shortest side, so a small chip is not
         * all rim.
         */
        fun effectiveThickness(settings: LiquidGlassSettings, shortestSide: Float): Float {
            val base = settings.effectiveThickness
            if (!settings.sizeAdaptive || base <= 0f || !shortestSide.isFinite() || shortestSide <= 0f) return base
            return min(base, max(8f, shortestSide * 0.75f))
        }
    }
}
