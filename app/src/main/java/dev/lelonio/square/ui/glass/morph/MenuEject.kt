/*
 * How a menu comes out of its button: the button's own shape, thrown out with a
 * short kick and grown on one quick spring into the menu. One shape from the
 * first frame to the last.
 */

package dev.lelonio.square.ui.glass.morph

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.util.lerp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** One frame of the way out, in the units of the rects it was made from. */
class MenuEjectFrame(val body: Rect, val radius: Float)

private class Motion(val at: Float, val speed: Float)

/** A damped spring, solved exactly so that any moment of it can be asked for. */
internal class EjectSpring(val dampingRatio: Float, response: Float) {
    private val omega = (2.0 * PI).toFloat() / response
    val stiffness: Float get() = omega * omega
    val damping: Float get() = 2f * dampingRatio * omega

    /** Where it is [t] seconds after leaving [from] at [speed] for [to], and how fast. */
    private fun motion(from: Float, speed: Float, to: Float, t: Float): Motion {
        val away = from - to
        val rate = dampingRatio * omega
        val decay = exp(-rate * t)
        if (dampingRatio >= 0.9999f) {
            val rise = speed + omega * away
            return Motion(to + decay * (away + rise * t), decay * (speed - omega * rise * t))
        }
        val turn = omega * sqrt(1f - dampingRatio * dampingRatio)
        val c = cos(turn * t)
        val s = sin(turn * t)
        val rise = (speed + rate * away) / turn
        return Motion(
            to + decay * (away * c + rise * s),
            decay * (-rate * (away * c + rise * s) + turn * (rise * c - away * s)),
        )
    }

    fun value(from: Float, to: Float, t: Float): Float = motion(from, 0f, to, t).at

    /** Bound for [first] until [turned] seconds, and for [then] from there, at the speed it had. */
    fun value(from: Float, first: Float, turned: Float, then: Float, t: Float): Float {
        if (t < turned) return value(from, first, t)
        val reached = motion(from, 0f, first, turned)
        return motion(reached.at, reached.speed, then, t - turned).at
    }
}

/** The one spring the menu comes out on; the morph's own runs on it too. */
internal val Eject = EjectSpring(0.75f, 0.35f)
private val Kick = EjectSpring(1f, 0.14f)

/** When the kick is taken back. */
private const val CORRECT_AT = 0.07f
private const val KICK = 80f

/** How much of the way the corners take to become the menu's own. */
private const val ROUNDED_BY = 0.8f

/**
 * The menu [t] seconds out of [source] on its way to [target], in logical
 * pixels, as is [targetRadius].
 */
fun menuEject(t: Float, source: Rect, target: Rect, targetRadius: Float): MenuEjectFrame {
    val p = Eject.value(0f, 1f, t)
    val width = lerp(source.width, target.width, p)
    val height = lerp(source.height, target.height, p)

    // The kick throws it on past the button, away from where the button sits in
    // the menu it becomes; none of it while the shape is still the button.
    val weight = ((target.height - 60f) / 140f).coerceIn(0.5f, 1f)
    val anchor = ((source.center.y - target.top) / target.height).coerceIn(0f, 1f)
    val kick = Kick.value(0f, -KICK * weight * (2f * anchor - 1f), CORRECT_AT, 0f, t)
    val center = Offset(
        lerp(source.center.x, target.center.x, p),
        lerp(source.center.y, target.center.y, p) + kick * p.coerceIn(0f, 1f),
    )

    // Round as the button at first, and rounding into the menu's own corners
    // over most of the way, so that the turn is there to be seen.
    val full = min(width, height) / 2f
    val turned = (p / ROUNDED_BY).coerceIn(0f, 1f)
    val radius = lerp(full, targetRadius, turned * turned * (3f - 2f * turned)).coerceIn(0f, full)

    return MenuEjectFrame(
        body = Rect(Offset(center.x - width / 2f, center.y - height / 2f), Size(width, height)),
        radius = radius,
    )
}
