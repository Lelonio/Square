package dev.lelonio.square.ui.player

import android.content.Context
import android.graphics.BitmapShader
import android.graphics.ComposeShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.util.LruCache
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FloatAnimationSpec
import androidx.compose.animation.core.FloatSpringSpec
import androidx.compose.animation.core.FloatTweenSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import dev.lelonio.square.playback.OfflineMode
import dev.lelonio.square.ui.components.BlurTransformation
import dev.lelonio.square.ui.components.artSource
import dev.lelonio.square.ui.components.spotifyLargeUrl
import dev.lelonio.square.ui.glass.GlassEffectConfig
import dev.lelonio.square.ui.glass.LocalAppBackdrop
import dev.lelonio.square.ui.glass.LocalGlassFrozen
import dev.lelonio.square.ui.glass.LocalGlassHeldWhileMoving
import dev.lelonio.square.ui.glass.backdrop.Backdrop
import dev.lelonio.square.ui.glass.liquidGlass
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/**
 * How the player moves, which is not the same both ways.
 *
 * Opening, there is no spring in it: from rest it gathers speed slowly and then
 * slows a long way into place. Caught on the way up, or let go by a finger, it
 * finishes on a spring with no bounce, which carries on at the speed it had
 * where a curve from rest would stop it dead.
 *
 * Shutting is a spring as loose as the glass menus' own (see
 * LiquidMorphPhysics), running a little past and coming back, which is the pill
 * taking the player's weight. Asked for by the arrow or by Back it is a calmer
 * one than for a finger letting go: a finger has already brought the player
 * part of the way at its own pace, and the same spring over the whole way was
 * over before it could be followed.
 */
object PlayerMotion : FloatAnimationSpec {
    private val open = FloatTweenSpec(OPEN_MS, 0, CubicBezierEasing(0.6f, 0f, 0.1f, 1f))
    private val carryOn = FloatSpringSpec(Spring.DampingRatioNoBouncy, 300f, 0.0005f)
    private val shut = FloatSpringSpec(0.76f, 300f, 0.0005f)
    private val shutFromOpen = FloatSpringSpec(0.76f, 150f, 0.0005f)

    private fun pick(from: Float, to: Float, velocity: Float): FloatAnimationSpec = when {
        to < from -> if (velocity == 0f && from > 1f - FROM_REST) shutFromOpen else shut
        velocity == 0f && from < FROM_REST -> open
        else -> carryOn
    }

    override fun getValueFromNanos(
        playTimeNanos: Long,
        initialValue: Float,
        targetValue: Float,
        initialVelocity: Float,
    ): Float = pick(initialValue, targetValue, initialVelocity)
        .getValueFromNanos(playTimeNanos, initialValue, targetValue, initialVelocity)

    override fun getVelocityFromNanos(
        playTimeNanos: Long,
        initialValue: Float,
        targetValue: Float,
        initialVelocity: Float,
    ): Float = pick(initialValue, targetValue, initialVelocity)
        .getVelocityFromNanos(playTimeNanos, initialValue, targetValue, initialVelocity)

    override fun getDurationNanos(
        initialValue: Float,
        targetValue: Float,
        initialVelocity: Float,
    ): Long = pick(initialValue, targetValue, initialVelocity)
        .getDurationNanos(initialValue, targetValue, initialVelocity)
}

private const val OPEN_MS = 520

/** How far along the travel the pill's glass is last seen, and its fade. */
private const val GLASS_UNTIL = 0.375f
private const val GLASS_HANDOVER = 0.18f

/** How far the player is open when its room comes on without a picture over it. */
private const val ROOM_FROM = 0.5f

/** Below this the player counts as standing shut, not as on its way. */
private const val FROM_REST = 0.01f

/** The most of the travel the pill is carried past its place on landing. */
internal const val PLAYER_GIVE = 0.04f

/**
 * What the player needs to grow out of the now-playing pill: where the pill and
 * what is in it are, and how far the journey has got.
 *
 * Process-wide: there is one pill and one player, and they sit too far apart in
 * the tree to hand this between them. Everything here is read while drawing or
 * in an effect, never while composing.
 */
internal object PlayerMorph {
    var pill by mutableStateOf<Rect?>(null)
    var thumbnail by mutableStateOf<Rect?>(null)

    /** The pill's row, recorded as it draws, for the sheet to carry with it. */
    var words by mutableStateOf<GraphicsLayer?>(null)
    var wordsAt by mutableStateOf(Offset.Zero)

    /** Whether a copy of the cover is making the journey; not on its side. */
    var coverFlies by mutableStateOf(false)

    /** The [NowPlayingSheet]'s progress, 0 closed to 1 open. */
    var progress by mutableStateOf<() -> Float>({ 0f })

    /** Whether any of the player is to be seen: shut, it stays made. */
    fun open(): Boolean = progress() > 0.001f

    /** Whether it is open altogether, and not on its way. */
    fun arrivedWhole(): Boolean = progress() >= 0.999f

    /**
     * How far the copy of the cover has got to where the player shows it: as
     * far as the player itself, so that the two are one movement.
     *
     * Ahead of it, the cover reached the sides of a window still on its way and
     * looked to run into them, however gently it was slowed.
     */
    fun arrived(): Float = if (thumbnail == null) 1f else progress().coerceIn(0f, 1f)

    /** The player's own picture coming on over the copy that has arrived. */
    var landed by mutableStateOf<() -> Float>({ 1f })

    /**
     * How much of the player's own large picture to show over its copy: none
     * until both are standing in their places, where the one can fade into the
     * other unseen, and none again from the first frame of leaving them.
     */
    fun ownCover(): Float = when {
        thumbnail == null -> 1f
        progress() < AT_HOME -> 0f
        else -> landed()
    }

    /** The pill's thumbnail is away while its copy is. */
    fun ownThumbnail(): Float = if (coverFlies && progress() > PILL_UNTIL) 0f else 1f

    /** Past shut, on the way back: the pill carries on down and springs back. */
    fun landing(): Float = (-progress()).coerceIn(0f, PLAYER_GIVE)

    /** The player's controls: on once there is room, gone early on the way shut. */
    fun controls(): Float =
        if (thumbnail == null) 1f else eased((progress() - 0.25f) / 0.6f)

    /** The top bar last: until then it would lie across the cover. */
    fun topBar(): Float =
        if (thumbnail == null) 1f else eased((progress() - 0.7f) / 0.28f)

    /** The pill's words: gone before the controls come. */
    fun wordsAlpha(): Float = 1f - eased(progress() / 0.25f)

    /**
     * The player's own ground, coming over the pill's glass once that has
     * grown with the opening for about a third of the way.
     */
    fun ground(): Float = eased((progress() - GLASS_UNTIL + GLASS_HANDOVER) / GLASS_HANDOVER)

    /**
     * Whether the player's cover, and what runs on below it, hide the blurred
     * room behind it. The room is still what the glass over a panel looks at,
     * but drawing it on the screen was five full screens of it under a picture
     * that lets nothing through. On the way, the plain ground stands in for it.
     */
    var coverHides by mutableStateOf<() -> Boolean>({ false })

    /**
     * Whether a picture is on its way that will hide it: the record has one, and
     * neither a clip nor the DJ is in its place.
     */
    var coverComes by mutableStateOf<() -> Boolean>({ false })

    /** Whether a clip is all that moves in the player; see LayerBackdrop.plays. */
    var clipRuns by mutableStateOf<() -> Boolean>({ false })

    /**
     * Whether the room can stay off the screen on this frame. Under the picture
     * it can; and while the player opens, for as long as the plain ground has
     * not come, and then until half the way is done, by which time the picture
     * is there. Where it is not, the room comes on, in the thick of the travel
     * and not at its end.
     */
    fun roomHidden(): Boolean = coverHides() || thumbnail != null && pill != null &&
        (ground() <= 0f || coverComes() && progress() < ROOM_FROM)

    /**
     * The part of the window that has nothing but the player in it on this
     * frame, [size] being the window's; null where the page shows everywhere.
     * Short of the corners, which are round.
     */
    fun covered(size: Size, density: Density): Rect? {
        val pill = pill ?: return null
        val f = progress().coerceIn(0f, 1f)
        if (thumbnail == null || f >= 0.999f || ground() < 1f) return null
        val radius = lerp(pill.height / 2f, corner(density), f)
        val rect = Rect(
            kotlin.math.ceil(lerp(pill.left, 0f, f)),
            kotlin.math.ceil(lerp(pill.top, 0f, f) + radius),
            kotlin.math.floor(lerp(pill.right, size.width, f)),
            kotlin.math.floor(lerp(pill.bottom, size.height, f) - radius),
        )
        return rect.takeIf { it.width > 0f && it.height > 0f }
    }

    /** The player's own colour, for the plain ground it opens on. */
    var tone by mutableStateOf(Color.Black)

    /**
     * How far the flying cover gives way into what runs on beside it and into the
     * ground below it: as far as the ground is there.
     */
    fun beside(): Float = ground()

    /** The radius of this screen's own corners in pixels, 0 where unknown. */
    var screenCorner by mutableStateOf(0f)

    /** The corner the opening grows towards: the screen's, so the two agree. */
    fun corner(density: Density): Float =
        screenCorner.takeIf { it > 0f } ?: with(density) { SHEET_CORNER.toPx() }

    /** The pill's glass and what it looks through, for the sheet to grow. */
    var glass by mutableStateOf<GlassEffectConfig?>(null)
    var behind by mutableStateOf<Backdrop?>(null)

    /** The pill's own surroundings, its theme above all, for its glass to keep. */
    var locals by mutableStateOf<CompositionLocalContext?>(null)

    /** The light under a finger on the pill, to go on fading on what it turns into. */
    var light by mutableStateOf<Modifier?>(null)

    /** The pill itself stands aside once the sheet is seen to be it. */
    fun ownPill(): Float = if (glass != null && progress() > PILL_UNTIL) 0f else 1f

    /**
     * Comes on over the last part of the way: the blur an open panel puts on
     * the picture, which the travel should not carry.
     */
    fun lastStretch(): Float =
        if (thumbnail == null) 1f else ((progress() - 0.6f) / 0.35f).coerceIn(0f, 1f)
}

/**
 * The pill's own glass, growing from its place towards the whole screen, so that
 * what opens is the same pane of glass and not a picture that appears over it.
 *
 * Laid out each frame rather than clipped out of a full screen one: the glass
 * bends light at its edges, and the edges have to be where the opening is.
 */
@Composable
internal fun MorphPane() {
    val config = PlayerMorph.glass ?: return
    val behind = PlayerMorph.behind ?: return
    val corner = remember {
        object : CornerSize {
            override fun toPx(shapeSize: Size, density: Density): Float {
                val pill = PlayerMorph.pill ?: return 0f
                val end = PlayerMorph.corner(density)
                return lerp(pill.height / 2f, end, PlayerMorph.progress().coerceIn(0f, 1f))
            }
        }
    }
    val shape = remember(corner) { RoundedCornerShape(corner) }
    val locals = PlayerMorph.locals ?: return
    if (dev.lelonio.square.ui.perf.DeviceTier.midRange && dev.lelonio.square.ui.perf.FrameRate.cachedMorphPane) {
        CachedMorphPane(config, behind, locals)
        return
    }
    // As the pill is drawn, not as the player around this is: the player is
    // dark whatever the phone is set to, and a pill on a light page turned
    // dark the moment it was touched.
    CompositionLocalProvider(locals) {
    CompositionLocalProvider(
        LocalAppBackdrop provides behind,
        // Live: it is moving over the page, and a held picture would not.
        LocalGlassFrozen provides { false },
        LocalGlassHeldWhileMoving provides { false },
    ) {
        Box(
            Modifier
                .layout { measurable, constraints ->
                    val pill = PlayerMorph.pill
                    val f = PlayerMorph.progress().coerceIn(0f, 1f)
                    val left = lerp(pill?.left ?: 0f, 0f, f)
                    val top = lerp(pill?.top ?: 0f, 0f, f)
                    val right = lerp(pill?.right ?: 0f, constraints.maxWidth.toFloat(), f)
                    val bottom = lerp(pill?.bottom ?: 0f, constraints.maxHeight.toFloat(), f)
                    val pane = measurable.measure(
                        Constraints.fixed(
                            (right - left).roundToInt().coerceAtLeast(1),
                            (bottom - top).roundToInt().coerceAtLeast(1),
                        ),
                    )
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        pane.place(left.roundToInt(), top.roundToInt())
                    }
                }
                // Not drawn once the ground has covered it.
                .graphicsLayer { alpha = if (PlayerMorph.ground() < 1f) 1f else 0f }
                .liquidGlass(config = config, shape = shape, highlightAlpha = 0.3f)
                .clip(shape)
                .then(PlayerMorph.light ?: Modifier),
        )
    }
    }
}

/**
 * [MorphPane] for a phone whose GPU cannot make the glass afresh on every frame.
 *
 * Laid out over the whole window, where it stays, and cut down to the opening
 * by the clip of a layer around it. The page under the player does not move
 * while the player opens, so the glass has the same size, the same place and
 * the same thing behind it on every frame: the capture is held, the effect
 * chain is set once, and the renderer keeps the finished, filtered picture and
 * draws it again through a clip that grows. What changes per frame is a clip
 * and a stroke, where the glass laid out at the size of the opening re-ran the
 * blur and the lens over a growing area on every frame, the costliest thing on
 * screen at the moment it mattered most.
 *
 * What is given up is the bending of light at the opening's own edges for the
 * first third of the way, the part of it before the ground covers the glass:
 * the inside of a pane of this glass is the page behind it, blurred where it
 * stands, which this shows as it is. The lit edge stays, drawn as a line.
 */
@Composable
private fun CachedMorphPane(config: GlassEffectConfig, behind: Backdrop, locals: CompositionLocalContext) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val rim = with(density) { 1.dp.toPx() }
    CompositionLocalProvider(locals) {
    CompositionLocalProvider(
        LocalAppBackdrop provides behind,
        // Still: nothing under the player moves while it opens.
        LocalGlassFrozen provides { true },
        LocalGlassHeldWhileMoving provides { true },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    // Not drawn once the ground has covered it.
                    alpha = if (PlayerMorph.ground() < 1f) 1f else 0f
                    val pill = PlayerMorph.pill
                    if (pill != null) {
                        val f = PlayerMorph.progress().coerceIn(0f, 1f)
                        shape = MorphShape(
                            rect = Rect(
                                lerp(pill.left, 0f, f),
                                lerp(pill.top, 0f, f),
                                lerp(pill.right, size.width, f),
                                lerp(pill.bottom, size.height, f),
                            ),
                            radius = lerp(pill.height / 2f, PlayerMorph.corner(this), f),
                        )
                        clip = true
                    }
                }
                .drawWithContent {
                    drawContent()
                    val pill = PlayerMorph.pill ?: return@drawWithContent
                    val f = PlayerMorph.progress().coerceIn(0f, 1f)
                    val radius = lerp(pill.height / 2f, PlayerMorph.corner(this), f)
                    drawRoundRect(
                        color = Color.White.copy(alpha = (0.3f * config.highlightOpacity / 0.55f).coerceIn(0f, 1f)),
                        topLeft = Offset(lerp(pill.left, 0f, f) + rim / 2f, lerp(pill.top, 0f, f) + rim / 2f),
                        size = Size(
                            lerp(pill.width, size.width, f) - rim,
                            lerp(pill.height, size.height, f) - rim,
                        ),
                        cornerRadius = CornerRadius(radius),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(rim),
                    )
                }
                .liquidGlass(config = config, applyEdgeEffects = false)
                .then(PlayerMorph.light ?: Modifier),
        )
    }
    }
}

/**
 * What runs on below the player's large picture, while the copy of that picture
 * is on the way: part of the ground, it comes on with that, stuck to the copy;
 * see [withGround]. The picture itself stays away until the two are standing on
 * each other; see [PlayerMorph.ownCover].
 */
internal fun Modifier.morphGround(flies: Boolean): Modifier = drawWithContent {
    val whole = PlayerMorph.ownCover()
    if (!flies || whole >= 1f || PlayerMorph.thumbnail == null) {
        drawContent()
        return@drawWithContent
    }
    val below = max(whole, PlayerMorph.ground())
    if (below <= 0f) return@drawWithContent
    // Where the picture will end, and from where on the copy gives way to this.
    val foot = size.width / COVER_ASPECT
    val from = foot * (1f - FOOT_FADE)
    withGround {
        // All of it masked only where it is see-through all the way down.
        val masked = if (whole > 0f) size.height else if (below < 1f) size.height else foot + 2f
        val top = if (whole > 0f) 0f else from
        apart(Rect(0f, top, size.width, masked)) {
            clipRect(top = top, bottom = masked) { this@drawWithContent.drawContent() }
            drawRect(
                brush = Brush.verticalGradient(
                    listOf(Color.Black.copy(alpha = whole), Color.Black.copy(alpha = below)),
                    startY = from,
                    endY = foot,
                ),
                topLeft = Offset(0f, top),
                size = Size(size.width, masked - top),
                blendMode = BlendMode.DstIn,
            )
        }
        if (masked < size.height) clipRect(top = foot) { this@drawWithContent.drawContent() }
    }
}

/**
 * Draws [block] into a buffer of its own, as large as [bounds] and no larger,
 * for what is masked in it to be masked by itself. A layer would have one of
 * the window's size for it.
 */
internal inline fun DrawScope.apart(bounds: Rect, block: DrawScope.() -> Unit) {
    val canvas = drawContext.canvas
    canvas.saveLayer(bounds, androidx.compose.ui.graphics.Paint())
    try {
        block()
    } finally {
        canvas.restore()
    }
}

/**
 * Draws [block], the finished player's ground, as it lies under the cover on
 * this frame: sized to the cover's copy, and its last column run on to the right
 * while the copy is narrower than the window.
 *
 * It is the ground itself and no stand-in for it, so there is nothing to change
 * over to at the end: whatever a record and a pause make of it, it is that from
 * the first frame it shows.
 */
internal inline fun DrawScope.withGround(block: DrawScope.() -> Unit) {
    val pill = PlayerMorph.pill
    val thumb = PlayerMorph.thumbnail
    val c = PlayerMorph.arrived()
    if (!PlayerMorph.coverFlies || pill == null || thumb == null || c >= 1f) {
        block()
        return
    }
    val full = size.width / COVER_ASPECT
    val edge = (thumb.right + (size.width - thumb.right) * c).roundToInt().toFloat()
    val foot = thumb.bottom - pill.top
    val sink = (foot + (full - foot) * c) / full
    clipRect(right = edge) {
        withTransform({ scale(edge / size.width, sink, pivot = Offset.Zero) }) { block() }
    }
    if (edge >= size.width) return
    // One column of it, stretched over what is left.
    val spread = size.width - edge + 1f
    clipRect(left = edge) {
        withTransform({
            translate(left = edge - (size.width - 1f) * spread)
            scale(spread, sink, pivot = Offset.Zero)
        }) { block() }
    }
}

/**
 * What runs on round the flying cover gets weaker the further it is from it, to
 * the right and downwards. Gone by the time the cover has arrived, so that the
 * finished player is as it always was.
 */
internal fun DrawScope.drawRunOut() {
    val pill = PlayerMorph.pill ?: return
    val thumb = PlayerMorph.thumbnail ?: return
    val c = PlayerMorph.arrived()
    val strength = (1f - c * c) * PlayerMorph.ground() * RUN_OUT
    if (strength <= 0f) return
    val right = thumb.right + (size.width - thumb.right) * c
    val top = thumb.bottom - pill.top
    val foot = top + (size.width / COVER_ASPECT - top) * c
    // Where the window ends on this frame, which is where it has faded furthest.
    val edge = pill.right + (size.width - pill.right) * c
    val floor = pill.height + (size.height - pill.height) * c
    val far = Color.Black.copy(alpha = strength)
    if (edge > right) {
        drawRect(
            brush = Brush.horizontalGradient(
                listOf(Color.Transparent, far),
                startX = right,
                endX = edge,
            ),
            topLeft = Offset(right, 0f),
            size = Size(size.width - right, size.height),
        )
    }
    if (floor > foot) {
        drawRect(
            brush = Brush.verticalGradient(
                listOf(Color.Transparent, far),
                startY = foot,
                endY = floor,
            ),
            topLeft = Offset(0f, foot),
            size = Size(size.width, size.height - foot),
        )
    }
}

/** A fade that starts and ends gently, over 0 to 1 and held outside it. */
internal fun eased(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}

/**
 * Draws the page only where the player lying over it leaves it to be seen, in
 * up to four pieces round it. The page is one layer by then and stands still,
 * so a piece is that layer once more, cut to where it shows.
 */
internal fun Modifier.drawUncovered(): Modifier = drawWithContent {
    val covered = PlayerMorph.covered(size, this)
    if (covered == null) {
        drawContent()
        return@drawWithContent
    }
    clipRect(bottom = covered.top) { this@drawWithContent.drawContent() }
    if (covered.left > 0f) {
        clipRect(top = covered.top, right = covered.left, bottom = covered.bottom) { this@drawWithContent.drawContent() }
    }
    if (covered.right < size.width) {
        clipRect(left = covered.right, top = covered.top, bottom = covered.bottom) { this@drawWithContent.drawContent() }
    }
    if (covered.bottom < size.height) {
        clipRect(top = covered.bottom) { this@drawWithContent.drawContent() }
    }
}

internal fun Modifier.morphPill(): Modifier = onGloballyPositioned {
    PlayerMorph.pill = Rect(it.positionInRoot(), it.size.toSize())
}

internal fun Modifier.morphThumbnail(): Modifier =
    onGloballyPositioned { PlayerMorph.thumbnail = Rect(it.positionInRoot(), it.size.toSize()) }
        .graphicsLayer { alpha = PlayerMorph.ownThumbnail() }

/**
 * Records the pill's row so the sheet can draw it on its way up, and leaves it
 * to the sheet for as long as that is out.
 */
@Composable
internal fun Modifier.morphWords(): Modifier {
    val layer = rememberGraphicsLayer()
    DisposableEffect(layer) {
        onDispose { if (PlayerMorph.words === layer) PlayerMorph.words = null }
    }
    // Whether the row is still the pill's to draw, read as a yes or a no. Read
    // as the progress itself it drew the pill again on every frame of the
    // player's travel, and the pill is on the page: every pane of glass there,
    // the bar, its tabs, the chips, made itself again on every frame of it,
    // most of the GPU's time while the player opened.
    val own = remember { derivedStateOf { PlayerMorph.progress() <= PILL_UNTIL } }
    return onGloballyPositioned {
        PlayerMorph.words = layer
        PlayerMorph.wordsAt = it.positionInRoot()
    }.drawWithContent {
        layer.record { this@drawWithContent.drawContent() }
        if (own.value) drawLayer(layer)
    }
}

/**
 * The pill's row as it is carried by the top of the opening, which is
 * [progress] of the way from the pill's place to the top of the screen.
 */
internal fun DrawScope.drawPillWords(progress: Float) {
    val layer = PlayerMorph.words ?: return
    val pill = PlayerMorph.pill ?: return
    if (layer.isReleased) return
    val at = PlayerMorph.wordsAt
    // Taken by the cover as it widens, rather than written across it.
    val cover = PlayerMorph.thumbnail
        ?.takeIf { PlayerMorph.coverFlies }
        ?.let { it.left * (1f - progress) + it.width + (size.width - it.width) * progress }
        ?: 0f
    clipRect(left = cover) {
        translate(
            left = at.x - pill.left * progress,
            top = at.y - pill.top * progress,
        ) { drawLayer(layer) }
    }
}

/** A rounded rectangle somewhere inside a layer, which is all the clip is. */
internal class MorphShape(private val rect: Rect, private val radius: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(RoundRect(rect, CornerRadius(radius)))
}

/**
 * The cover on its way between the pill's thumbnail and the top of the player.
 *
 * A copy, drawn inside the player just *under* its own large picture: the
 * controls stay over it as they are over the picture, and it stays where it
 * landed until that picture has loaded on top of it.
 *
 * Draw only. The rectangle is worked out each frame and the bitmap cropped into
 * it, so there is no measure or layout anywhere in the travel. The sheet is
 * already carrying the player down by the pill's height from the top, so the
 * positions here are the ones relative to the pill.
 *
 * @param sleeveUrl what the pill shows.
 * @param pictureUrl what the player shows large, which may be another picture
 *   of the same record.
 * @param pictureZoom how far the player enlarges that one; see HeroBackdrop.
 */
@Composable
internal fun FlyingCover(
    sleeveUrl: String?,
    pictureUrl: String?,
    pictureZoom: Float,
) {
    val sleeve = rememberPicture(sleeveUrl)
    // Blurred, for what runs on beside the copy: of the picture it ends up
    // showing, where the pill's is another one.
    val softSleeve = rememberSoft(sleeveUrl)
    val softPicture = rememberSoft(pictureUrl)
    val soft = softPicture ?: softSleeve
    // The large print, as the player itself is about to ask for it.
    val picture = rememberPicture(pictureUrl?.let(::spotifyLargeUrl), fallback = pictureUrl)

    // Once everything stands, the player's own picture over this one.
    val standing by remember { derivedStateOf { PlayerMorph.progress() >= AT_HOME } }
    val landing by animateFloatAsState(
        targetValue = if (standing) 1f else 0f,
        animationSpec = tween(if (standing) LANDING_MS else 0),
        label = "coverLanding",
    )
    SideEffect { PlayerMorph.landed = { landing } }

    // Kept at rest long enough for the real picture to have arrived over it,
    // then let go, so that nothing of it is left under the next track.
    var spent by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        snapshotFlow { PlayerMorph.progress() >= 0.999f }.collectLatest { resting ->
            if (resting) delay(REST_MS)
            spent = resting
        }
    }
    val presence by animateFloatAsState(
        targetValue = if (spent) 0f else 1f,
        animationSpec = tween(if (spent) LET_GO_MS else 0),
        label = "flyingCover",
    )
    Canvas(
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                // Asked while drawing: the first frame of the way shut has to
                // have it, before anything has had a chance to recompose.
                alpha = if (PlayerMorph.progress() >= 0.999f) presence else 1f
                // Faint only at rest, on its way out, and with nothing in it
                // that is not the same picture.
                compositingStrategy = CompositingStrategy.ModulateAlpha
            },
    ) {
        val pill = PlayerMorph.pill ?: return@Canvas
        val thumb = PlayerMorph.thumbnail ?: return@Canvas
        val front = sleeve ?: picture ?: return@Canvas

        // All but in step with the surface it is on; see arrived.
        val c = PlayerMorph.arrived()
        val left = lerp(thumb.left, 0f, c)
        val top = lerp(thumb.top - pill.top, 0f, c)
        val width = lerp(thumb.width, size.width, c)
        val height = lerp(thumb.height, size.width / COVER_ASPECT, c)
        val rect = Rect(left, top, left + width, top + height)
        val radius = lerp(THUMBNAIL_CORNER.toPx(), PlayerMorph.corner(this), c)

        // Square where the cover runs on into the ground: a rounded corner
        // there was a cover's outline drawn inside the blur. The top left one
        // is the window's.
        val round = CornerRadius(radius)
        val open = CornerRadius(radius * (1f - PlayerMorph.beside()))
        val outline = RoundRect(
            rect = rect,
            topLeft = round,
            topRight = open,
            bottomRight = open,
            bottomLeft = open,
        )
        val beside = PlayerMorph.beside()
        // What it gives way to on the right, under it and as tall as it is.
        val side = if (soft != null && beside > 0f && rect.right < size.width) {
            rect.width * SIDE_FADE
        } else {
            0f
        }
        // The foot gives way as it does where it is going, coming on with the
        // size: a small cover with a soft bottom edge only looks broken. Right
        // out where the ground lies under it: what was left of the cover stopped
        // in a line across it.
        val foot = LinearGradientShader(
            from = Offset(0f, rect.bottom - rect.height * FOOT_FADE),
            to = Offset(0f, rect.bottom),
            colors = listOf(Color.Black, Color.Black.copy(alpha = (1f - c) * (1f - beside))),
        )
        if (side > 0f) {
            drawMasked(
                image = soft!!,
                rect = rect,
                zoom = 1f,
                alpha = beside,
                mask = foot,
                topLeft = Offset(rect.right - side, rect.top),
                size = Size(size.width - rect.right + side, rect.height),
            )
        }
        val mask = if (side <= 0f) {
            foot
        } else {
            // The cover's own edge gives way into it, so there is no line between.
            val give = beside * ((size.width - rect.right) / side).coerceIn(0f, 1f)
            ComposeShader(
                foot,
                LinearGradientShader(
                    from = Offset(rect.right - side, 0f),
                    to = Offset(rect.right, 0f),
                    colors = listOf(Color.Black, Color.Black.copy(alpha = 1f - give)),
                ),
                PorterDuff.Mode.DST_IN,
            )
        }
        clipPath(Path().apply { addRoundRect(outline) }) {
            // Changed over while still small, where two pictures lying on each
            // other cannot be told apart.
            val over = if (picture != null && picture !== front) eased(c / 0.3f) else 0f
            if (over < 1f) drawMasked(front, rect, zoom = 1f, alpha = 1f, mask = mask)
            if (over > 0f) drawMasked(picture!!, rect, zoom = lerp(1f, pictureZoom, c), alpha = over, mask = mask)
        }
    }
}

/** A cover small and blurred enough to run on past the copy's edge as colour. */
@Composable
private fun rememberSoft(url: String?): ImageBitmap? {
    val context = LocalContext.current
    val soft by produceState(url?.let { pictures["soft:$it"] }, url) {
        value = url?.let { wanted ->
            pictures["soft:$wanted"] ?: runCatching {
                context.imageLoader.execute(
                    ImageRequest.Builder(context)
                        .data(artSource(wanted))
                        .size(SOFT_PX)
                        .transformations(BlurTransformation(radius = 8, passes = 3))
                        .allowHardware(false)
                        .networkCachePolicy(
                            if (OfflineMode.active.value) CachePolicy.DISABLED
                            else CachePolicy.ENABLED,
                        )
                        .build(),
                ).drawable?.toBitmap()?.asImageBitmap()
            }.getOrNull()?.also { pictures.put("soft:$wanted", it) }
        }
    }
    return soft
}

/**
 * [image] centre-cropped into [rect], then enlarged from its top, as the player
 * does, and as far as [mask] has any left of it. Both in the one paint: masked
 * afterwards, the picture needed a buffer of its own first.
 */
private fun DrawScope.drawMasked(
    image: ImageBitmap,
    rect: Rect,
    zoom: Float,
    alpha: Float,
    mask: android.graphics.Shader,
    topLeft: Offset = rect.topLeft,
    size: Size = rect.size,
) {
    val scale = max(rect.width / image.width, rect.height / image.height) * zoom
    val left = rect.center.x - image.width * scale / 2f
    val top = if (zoom > 1f) rect.top else rect.center.y - image.height * scale / 2f
    val picture = BitmapShader(
        image.asAndroidBitmap(),
        android.graphics.Shader.TileMode.CLAMP,
        android.graphics.Shader.TileMode.CLAMP,
    )
    picture.setLocalMatrix(
        Matrix().apply {
            setScale(scale, scale)
            postTranslate(left, top)
        },
    )
    val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    paint.shader = ComposeShader(picture, mask, PorterDuff.Mode.DST_IN)
    paint.alpha = (alpha * 255f).roundToInt()
    drawIntoCanvas {
        it.nativeCanvas.drawRect(topLeft.x, topLeft.y, topLeft.x + size.width, topLeft.y + size.height, paint)
    }
}

/**
 * Has the pill's cover ready: the travel is over sooner than a picture asked
 * for at its start would arrive. The print the queue carries, not the large
 * one, since this is asked for on every track whether the player is opened or
 * not.
 */
@Composable
internal fun PreloadFlyingCover(url: String?) {
    rememberPicture(url)
    rememberSoft(url)
}

/** The last few pictures flown, so that one is there on the first frame. */
private val pictures = LruCache<String, ImageBitmap>(PICTURES_KEPT)

@Composable
private fun rememberPicture(url: String?, fallback: String? = null): ImageBitmap? {
    val context = LocalContext.current
    val picture by produceState(url?.let { pictures[it] }, url) {
        value = url?.let { wanted ->
            pictures[wanted]
                ?: (loadPicture(context, wanted) ?: fallback?.let { loadPicture(context, it) })
                    ?.also { pictures.put(wanted, it) }
        }
    }
    return picture
}

private suspend fun loadPicture(context: Context, url: String): ImageBitmap? = runCatching {
    context.imageLoader.execute(
        ImageRequest.Builder(context)
            .data(artSource(url))
            .size(PICTURE_PX)
            // Offline nothing is fetched, as for every other cover; see Artwork.
            .networkCachePolicy(
                if (OfflineMode.active.value) CachePolicy.DISABLED else CachePolicy.ENABLED,
            )
            .build(),
    ).drawable?.toBitmap()?.asImageBitmap()
}.getOrNull()

private fun lerp(from: Float, to: Float, fraction: Float) = from + (to - from) * fraction

/**
 * How far the player may be ajar with the pill still the one that is seen: past
 * where it is put to compose ahead of a tap, so that the pill and its light are
 * left alone until something moves.
 */
internal const val PILL_UNTIL = 0.002f

/** The player all but open: from here its own picture may come on. */
private const val AT_HOME = 0.999f

private const val LANDING_MS = 200

/** The shape the player shows its picture at; see PlayerScreen's DETAIL_ASPECT. */
internal const val COVER_ASPECT = 3f / 4f

private const val FOOT_FADE = dev.lelonio.square.ui.components.SLOT_FADE

private const val PICTURE_PX = 1080
private const val PICTURES_KEPT = 4

private const val SOFT_PX = 64
private const val SIDE_FADE = 0.08f

/** How much of the light is gone at the window's edge, early on the way. */
private const val RUN_OUT = 0.85f

/** How long the copy waits under the real picture, and how it leaves. */
private const val REST_MS = 900L
private const val LET_GO_MS = 300

private val THUMBNAIL_CORNER = 9.dp

/** The corner where the screen does not say what its own are. */
internal val SHEET_CORNER = 22.dp
