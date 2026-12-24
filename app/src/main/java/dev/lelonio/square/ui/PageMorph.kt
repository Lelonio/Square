/*
 * A record's page growing out of what was tapped, and shrinking back into it.
 *
 * The page is composed and laid out once, at its full size. All that moves is
 * one layer, scaled, placed and clipped, and over it the few things that were
 * already on screen: the cover, and from a row the name as well, each on its
 * way to where the page has it.
 */

package dev.lelonio.square.ui

import androidx.compose.ui.unit.toSize
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.SystemClock
import android.view.RoundedCorner
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import dev.lelonio.square.ui.glass.LocalGlassFrozen
import dev.lelonio.square.ui.glass.LocalGlassHeldWhileMoving
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.collectLatest

/** Where a page is to grow from, and whether one is on its way. */
object PageMorph {
    /** What was tapped, as it was at that moment. */
    private class Origin(
        /** The picture's address, by which it is found again after a re-sort. */
        val key: String?,
        val bounds: Rect,
        val radius: Float,
        val at: Long,
        val picture: Drawable?,
        /** The cover within [bounds]: all of it, or the thumbnail of a row. */
        val cover: Rect,
        val coverRadius: Float,
        /** A row's name, where there is one to carry over. */
        val row: RowWords?,
    ) {
        fun at(bounds: Rect, cover: Rect, row: RowWords?) =
            Origin(key, bounds, radius, at, picture, cover, coverRadius, row)
    }

    /** The lists on screen that fade out at their top. */
    internal val fades = HashSet<PageFade>()

    /**
     * Where the list holding [there] starts and how deep its fade is, when
     * what is there reaches into it.
     */
    private fun fadeOver(there: Rect): Pair<Float, Float>? = fades.firstNotNullOfOrNull { fade ->
        val at = fade.at?.takeIf { it.isAttached } ?: return@firstNotNullOfOrNull null
        val list = at.boundsInRoot()
        val depth = (at.size.height * fade.depth()).coerceAtLeast(1f)
        if (there.center.x in list.left..list.right && there.top < list.top + depth) {
            list.top to depth
        } else {
            null
        }
    }

    /**
     * Whether the glass is to keep the picture it has while a page travels.
     * Only on a mid-range phone: a flagship makes it on every frame, so that
     * what it bends and takes its colour from moves with the page.
     */
    fun holdsGlass(): Boolean = dev.lelonio.square.ui.perf.DeviceTier.midRange && moving()

    /** The listener's switch: off, pages arrive as they did before. */
    var enabled = true

    private var pressed: Origin? = null
    private var held: Origin? = null
    private var heldFor by mutableStateOf<String?>(null)

    /** Where each page still open came from, for going back to it. */
    private val origins = HashMap<String, Origin?>()

    /** Whether the page's next movement is this one rather than a plain one. */
    private var active by mutableStateOf(false)
    private var leaving = false

    /** Whether that movement is still under way; a spring passes its end. */
    private var running: () -> Boolean = { false }

    /**
     * The picture of what the page is going back to, for a list to bring its
     * entry into view: sorted by what was last opened, it may have gone from
     * far down to the top.
     */
    var returningTo by mutableStateOf<String?>(null)
        private set

    fun returned() {
        returningTo = null
    }

    /** Every cover on screen, by its picture, so one that has moved is found. */
    internal val places = HashMap<String, MutableList<PageArea>>()

    /** For what should hold still while a page is under way. */
    fun moving(): Boolean = active && running()

    /** Whether that is a page on its way in. */
    fun growing(): Boolean = moving() && !leaving

    internal fun press(area: PageArea, whole: Boolean, radius: Float) {
        val cover = area.coverBounds() ?: return
        val bounds = if (whole) area.ownBounds() ?: return else cover
        pressed = Origin(
            key = area.key,
            bounds = bounds,
            radius = if (whole) radius else area.coverRadius,
            at = SystemClock.uptimeMillis(),
            picture = area.picture(),
            cover = cover,
            coverRadius = area.coverRadius,
            row = if (whole) area.words() else null,
        )
    }

    /** A page is being opened: true where it has a cover to grow from. */
    fun opening(entry: String): Boolean {
        if (heldFor != entry || leaving) {
            heldFor = entry
            held = pressed?.takeIf { enabled && SystemClock.uptimeMillis() - it.at < FRESH_MS }
            pressed = null
            origins[entry] = held
        }
        leaving = false
        active = held != null
        return active
    }

    /** A page is being gone back from: true where it can shrink into its cover. */
    fun closing(entry: String): Boolean {
        // Nothing of this one's: whatever is under way is left alone.
        if (heldFor != entry && !origins.containsKey(entry)) return false
        leaving = true
        leftAt = SystemClock.uptimeMillis()
        // A page opened from inside another has been opened since: back from
        // the outer one goes to where that one came from.
        if (heldFor != entry && origins.containsKey(entry)) {
            heldFor = entry
            held = origins[entry]
        }
        active = held != null && heldFor == entry
        if (active) returningTo = held?.key
        return active
    }

    private var leftAt = 0L

    /**
     * Whether a page has this moment been told to shrink away. Not [moving]:
     * the page has not begun to when what is under it is being made again.
     */
    fun shrinking(): Boolean = active && leaving && SystemClock.uptimeMillis() - leftAt < JUST_MS

    /** Any other way of leaving or arriving. */
    fun plain() {
        active = false
    }

    /**
     * Where the thing is now. A list sorted by what was last opened has moved it
     * by the time the page goes back, and the page goes to where it is. Null
     * where it is no longer anywhere to be seen.
     */
    private fun now(origin: Origin): Origin? {
        if (!leaving) return origin
        val key = origin.key ?: return origin
        val area = places[key]
            ?.filter { it.coverBounds() != null && (origin.row != null) == it.hasWords }
            ?.minByOrNull { (it.coverBounds()!!.center - origin.cover.center).getDistanceSquared() }
            ?: return null
        val cover = area.coverBounds() ?: return null
        landing = area
        val row = if (origin.row != null) area.words() else null
        val bounds = if (origin.row != null) area.ownBounds() ?: return null else cover
        return origin.at(bounds, cover, row)
    }

    /** The page, held in the window that grows from what was tapped. */
    @Composable
    fun AnimatedVisibilityScope.Page(
        /**
         * What this page is, as [opening] and [closing] were told: a page shown
         * inside another (one record opened from an artist's page) moves only
         * when the movement is its own, and the one around it stays put.
         */
        key: String? = null,
        content: @Composable () -> Unit,
    ) {
        val owns: () -> Boolean = remember(key) { { key == null || heldFor == key } }
        val on: () -> Boolean = remember(owns) { { active && owns() } }
        val clock = transition.animateFloat(
            transitionSpec = {
                when {
                    !on() -> snap()
                    targetState == EnterExitState.Visible -> tween(OPEN_MS, OPEN_WAIT_MS, OpenEase)
                    // Back runs evenly here and is shaped below: a finger
                    // drawing it along has to find it where the finger is.
                    else -> tween(CLOSE_WAIT_MS + CLOSE_MS, 0, LinearEasing)
                }
            },
            label = "pageMorph",
        ) { if (it == EnterExitState.Visible) 1f else 0f }
        val progress = remember(clock) { Travel(clock) { transition.targetState to BackGesture.under } }
        LaunchedEffect(progress) { progress.follow() }
        // The page has to say so too: after a gesture given up, the navigation
        // leaves its transition unfinished with the page fully there, and the
        // page went on frozen, without its title, or with its name left
        // standing on the screen.
        val mineState = remember(owns, progress) {
            derivedStateOf {
                owns() &&
                    (transition.currentState != transition.targetState || transition.isRunning) &&
                    (clock.value < THERE || progress.value < 1f - HOME * 2f)
            }
        }
        val mine: () -> Boolean = remember(mineState) { { mineState.value } }
        if (owns()) running = mine
        // A page growing is held at 60 Hz on a mid-range phone; see FrameRate.
        LaunchedEffect(progress) {
            androidx.compose.runtime.snapshotFlow { mine() }
                .collect {
                    dev.lelonio.square.ui.perf.FrameRate.hold("page", it)
                    dev.lelonio.square.ui.perf.FrameRate.pageTravel = it &&
                        dev.lelonio.square.ui.perf.DeviceTier.midRange
                    dev.lelonio.square.ui.perf.FrameRate.pagePictures = it &&
                        dev.lelonio.square.ui.perf.DeviceTier.midRange &&
                        dev.lelonio.square.ui.perf.FrameRate.pagePicturesEnabled
                }
        }
        // Gone, the page has nothing more under way, and nothing may go on
        // standing aside or holding still for it.
        DisposableEffect(Unit) {
            val counted = on()
            if (counted) BackGesture.pages++
            onDispose {
                dev.lelonio.square.ui.perf.FrameRate.hold("page", false)
                if (running === mine) {
                    dev.lelonio.square.ui.perf.FrameRate.pagePictures = false
                    dev.lelonio.square.ui.perf.FrameRate.pageTravel = false
                }
                if (counted) BackGesture.pages--
                if (running === mine) running = { false }
                landing = null
            }
        }
        // The cover tapped, already decoded, for the page to start on while its
        // own large one is still loading.
        val picture by remember {
            derivedStateOf {
                if (on() && mine()) {
                    (held?.picture as? BitmapDrawable)?.bitmap?.asImageBitmap()
                } else {
                    null
                }
            }
        }

        // The corners of this phone's own screen where it says what they are.
        val host = LocalView.current
        val fallback = with(LocalDensity.current) { SCREEN_CORNER.toPx() }
        fun screenRadius(): Float = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            host.rootWindowInsets?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)
                ?.radius?.toFloat()?.takeIf { it > 0f }
        } else {
            null
        } ?: fallback

        val measurer = rememberTextMeasurer()
        val nameCache = remember { NameLayoutCache() }
        val edgePath = remember { Path() }
        val coverPath = remember { Path() }
        val target = remember { PageTarget() }
        val at = remember { arrayOf(Offset.Zero) }
        val frozen = LocalGlassFrozen.current
        val still: () -> Boolean = remember { { holdsGlass() } }
        val heldStill: () -> Boolean = remember(frozen) { { holdsGlass() || frozen() } }

        // A page shown inside another, as every record's is inside the one the
        // navigation moves: while the movement is not its own, what the outer
        // page was given and is told goes straight through it. It put nothing
        // in place of the cover tapped, and the head of the page stood empty
        // until the large picture had arrived.
        val outerCover = LocalPageCover.current
        val outerTarget = LocalPageTarget.current

        Box(
            Modifier
                .fillMaxSize()
                .onGloballyPositioned { at[0] = it.positionInRoot() }
                // Under a list's faded head, what is nearly there fades with
                // it, or it lay bright over the header until the last frame.
                .graphicsLayer {
                    // Only where there is such a head to fade under: drawn
                    // apart, the whole screen is a layer of its own on every
                    // frame of the travel.
                    compositingStrategy = if (on() && mine() && progress.value < FADE_FROM &&
                        held?.let { now(it) }?.let { fadeOver(it.bounds) } != null
                    ) {
                        CompositingStrategy.Offscreen
                    } else {
                        CompositingStrategy.Auto
                    }
                }
                .drawWithContent {
                    drawContent()
                    val origin = held
                    val p = progress.value
                    if (!on() || origin == null || !mine() || p >= FADE_FROM) return@drawWithContent
                    val there = now(origin) ?: return@drawWithContent
                    val (top, depth) = fadeOver(there.bounds) ?: return@drawWithContent
                    val start = top - at[0].y
                    drawRect(
                        brush = Brush.verticalGradient(
                            listOf(Color.Black.copy(alpha = eased(p / FADE_FROM)), Color.Black),
                            startY = start,
                            endY = start + depth,
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                }
                .drawWithContent {
                    val origin = held
                    // Past either end with the spring.
                    val p = progress.value
                    if (!on() || origin == null || !mine()) {
                        drawContent()
                        return@drawWithContent
                    }
                    // The page behind steps back a little while one grows over it.
                    drawRect(Color.Black, alpha = SCRIM * p.coerceIn(0f, 1f))
                    val there = now(origin)
                    if (there == null) {
                        drawContent()
                        return@drawWithContent
                    }
                    drawContent()
                    drawCarried(there, at[0], p, screenRadius(), target, measurer, nameCache, edgePath, coverPath)
                },
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val origin = held
                        val p = progress.value
                        if (!on() || origin == null || !mine() || size.width <= 0f) {
                            shape = RectangleShape
                            clip = false
                            return@graphicsLayer
                        }
                        val there = now(origin)
                        val from = (there ?: origin).bounds.translate(-at[0].x, -at[0].y)
                        val width = lerp(from.width, size.width, p)
                        val height = lerp(from.height, size.height, p)
                        // Scaled by its width alone, so nothing in it is
                        // squeezed; what does not fit yet is cut off below.
                        val scale = width / size.width
                        transformOrigin = TransformOrigin(0f, 0f)
                        scaleX = scale
                        scaleY = scale
                        translationX = lerp(from.left, 0f, p)
                        translationY = lerp(from.top, 0f, p)
                        shape = Window(
                            height / scale,
                            lerp(origin.radius, screenRadius(), p) / scale,
                        )
                        clip = true
                        // Solid from the first frame: what was there is drawn
                        // over it. Gone only where there is nowhere to go back to.
                        alpha = when {
                            there == null -> p.coerceIn(0f, 1f)
                            origin.picture !is BitmapDrawable -> (p / FADE_BY).coerceIn(0f, 1f)
                            // Nearly back, what was tapped lies over all of
                            // it, and its rounded edge let the page through
                            // as a hairline.
                            leaving -> (p / UNDER_GONE_BELOW).coerceIn(0f, 1f)
                            else -> 1f
                        }
                    }
                    .onGloballyPositioned { target.page = it },
            ) {
                // Separate static hardware layer so HWUI caches the page (including
                // its glass buttons and hero) as one GPU texture while the outer
                // layer scales, translates, and clips every frame. From Android 13
                // on the glass reads one picture (see SharedCapture) and costs less
                // than a buffer the size of the screen.
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            compositingStrategy = if (
                                android.os.Build.VERSION.SDK_INT < 33 &&
                                    on() && mine() && dev.lelonio.square.ui.perf.FrameRate.cacheLayers &&
                                    dev.lelonio.square.ui.perf.DeviceTier.midRange
                            ) {
                                CompositingStrategy.Offscreen
                            } else {
                                CompositingStrategy.Auto
                            }
                        },
                ) {
                    // Glass keeps the picture it has for the length of the travel.
                    CompositionLocalProvider(
                        LocalGlassFrozen provides heldStill,
                        LocalGlassHeldWhileMoving provides still,
                        LocalPageCover provides if (owns()) picture else outerCover,
                        LocalPageTarget provides if (owns()) target else outerTarget ?: target,
                    ) { content() }
                }
            }
        }

        // The page's own title is away while the row's name is on its way to it,
        // and its picture while the row's cover is.
        target.hidden = { on() && held?.row != null && mine() }
        target.heroAlpha = {
            if (on() && held?.row != null && mine()) {
                eased((progress.value - HERO_FROM) / (1f - HERO_FROM))
            } else {
                1f
            }
        }
    }

    /**
     * What was on screen before the page was, at [p] of its way into the page:
     * the cover to the head of it, and a row's ground and name with it.
     */
    private fun DrawScope.drawCarried(
        origin: Origin,
        at: Offset,
        p: Float,
        screenRadius: Float,
        target: PageTarget,
        measurer: TextMeasurer,
        nameCache: NameLayoutCache,
        edgePath: Path,
        coverPath: Path,
    ) {
        val from = origin.bounds.translate(-at.x, -at.y)
        val window = Rect(
            Offset(lerp(from.left, 0f, p), lerp(from.top, 0f, p)),
            Size(lerp(from.width, size.width, p), lerp(from.height, size.height, p)),
        )
        edgePath.rewind()
        edgePath.addRoundRect(RoundRect(window, CornerRadius(lerp(origin.radius, screenRadius, p).coerceAtLeast(0f))))
        clipPath(edgePath) {
            val row = origin.row
            // The row's ground turning into the page's: a colour changing, not
            // the page coming up through the row.
            val bitmap = (origin.picture as? BitmapDrawable)?.bitmap?.takeUnless { it.isRecycled }
            if (row != null) {
                // A tile with no picture to carry, the phone's own files, is
                // left uncovered where it stands.
                val kept = if (bitmap == null) origin.cover.translate(-at.x, -at.y) else Rect.Zero
                clipRect(kept.left, kept.top, kept.right, kept.bottom, ClipOp.Difference) {
                    drawRect(
                        color = row.ground,
                        topLeft = window.topLeft,
                        size = window.size,
                        alpha = 1f - eased(p / GROUND_GONE_BY),
                    )
                }
            }
            // Two different changes of picture. A tile is the head of the window
            // from the start and gives way to the page early, while it is small.
            // A row's thumbnail flies there, and the page's own picture waits
            // until it has all but arrived, so there is never one of each.
            val strength = if (row == null && leaving) {
                1f - eased((p - COVER_BACK_FROM) / (COVER_BACK_UNTIL - COVER_BACK_FROM))
            } else if (row == null) {
                1f - eased(p / COVER_GONE_BY)
            } else {
                1f - eased((p - HERO_FROM) / (1f - HERO_FROM))
            }
            // Scrolled, the page's cover is out of sight above it, and comes
            // down from there, as solid as when it is in view.
            val folded = if (leaving) target.folded().coerceIn(0f, 1f) else 0f
            val shown = lerp(strength, 1f, folded)
            if (bitmap != null && shown > 0f) {
                val cover = origin.cover.translate(-at.x, -at.y)
                // To the head of the window as it is on this frame, which is
                // where the page is showing its own. From a row it is there
                // before the page's picture comes on, so the two lie on each
                // other while they change over.
                val heading = if (row != null) (p / HERO_FROM).coerceAtMost(1f) else 1f
                val q = heading
                val head = window.width * cover.height / cover.width
                // Where the page has it: at its head, or just past the top.
                // A row's cover has its own way to go from up there. A large one
                // lands where the window's head is, and has to be let down to it.
                val up = if (row != null) 1f else ((p - DOWN_BY) / (HERO_FROM - DOWN_BY)).coerceIn(0f, 1f)
                val top = window.top - head * folded * up
                drawCover(
                    image = bitmap.asImageBitmap(),
                    rect = Rect(
                        left = lerp(cover.left, window.left, q),
                        top = lerp(cover.top, top, q),
                        right = lerp(cover.right, window.right, q),
                        bottom = lerp(cover.bottom, top + head, q),
                    ),
                    round = (origin.coverRadius * (1f - q)).coerceAtLeast(0f),
                    strength = shown,
                    path = coverPath,
                )
            }
            if (row != null) drawName(row, at, from.topLeft, window, p, target, measurer, nameCache)
        }
    }

    /** A row's name on its way to being the page's title. */
    private fun DrawScope.drawName(
        row: RowWords,
        at: Offset,
        origin: Offset,
        window: Rect,
        p: Float,
        target: PageTarget,
        measurer: TextMeasurer,
        nameCache: NameLayoutCache,
    ) {
        val start = row.bounds.translate(-at.x, -at.y)
        // Scrolled, the name is read in the bar at the top, and leaves from there.
        val bar = if (leaving && target.folded() > 0.5f) target.barBounds() else null
        val end = bar ?: target.titleBounds()
        val style = (if (bar != null) target.barStyle else target.style) ?: row.style
        val width = (end?.width ?: (size.width * 0.8f)).roundToInt().coerceAtLeast(1)
        val small = row.style.fontSize.value / style.fontSize.value
        // One line while it is still a row's name, the title's two after.
        val asRow = p < ONE_LINE_TO
        val words = nameCache.measure(
            measurer = measurer,
            text = row.text,
            asRow = asRow,
            barMode = bar != null,
            maxWidth = if (asRow) start.width.roundToInt().coerceAtLeast(1) else width,
            style = if (asRow) row.style else style,
        )
        // The title as it stands in the window on this frame.
        val shrunk = window.width / size.width
        // The size it is seen at, and what that takes of the type set here.
        val seen = lerp(small, shrunk, p)
        val scale = if (asRow) seen / small else seen
        // Followed by its left edge, which is where a row's words begin and the
        // centred title's happen to.
        val inset = nameCache.inset
        val titleLeft = end?.left ?: (size.width * 0.1f)
        val endLeft = (titleLeft + if (asRow) (width - words.size.width) / 2f else inset) * shrunk
        val endMiddle = (end?.center?.y ?: (size.width + words.size.height)) * shrunk
        // Measured within the window, so that it never falls behind it and
        // across what the page has under its title.
        val left = window.left + lerp(start.left - origin.x, endLeft, p)
        // Down ahead of the cover growing over its old place.
        val down = 1f - (1f - p) * (1f - p) * (1f - p)
        val middle = window.top + lerp(start.center.y - origin.y, endMiddle, down)
        withTransform({
            translate(left - inset * scale, middle - words.size.height * scale / 2f)
            scale(scale, scale, pivot = Offset.Zero)
        }) {
            drawText(words, color = lerp(row.color, target.color ?: row.color, p))
        }
    }

    /** The row or tile the page is going back into, which stands aside for it. */
    private var landing by mutableStateOf<PageArea?>(null)

    internal fun away(area: PageArea): Boolean = active && leaving && landing === area && running()

    private const val FRESH_MS = 1500L

    /** How long after being told to, a page counts as only just leaving. */
    private const val JUST_MS = 150L
}

/**
 * How far the page is, from how far the transition's clock is.
 *
 * Under a finger the clock runs with the drag, and the page follows it only a
 * little way, stiffer the further it is drawn: it shows what letting go will do
 * without doing it. Let go, or sent back by the arrow, it rolls out on
 * [CloseEase] from wherever it was, the arrow's after a moment for the first
 * frame where nothing had moved yet.
 */
private class Travel(
    private val clock: State<Float>,
    private val transition: () -> Pair<EnterExitState, Boolean>,
) {
    /** The page as it glides after the finger, and how fast. */
    private var glide by mutableFloatStateOf(1f)
    private var speed = 0f

    /** Where the clock and the page were when the finger last had them. */
    private var clockAt = 1f
    private var pageAt = 1f

    /** Where the drag would have the page now; null with no drag to follow. */
    private fun wanted(): Float? {
        val p = clock.value
        val (target, dragged) = transition()
        return when {
            dragged && target != EnterExitState.Visible -> drawn(p)
            // Still on its way back from a drag that was given up.
            target == EnterExitState.Visible && clockAt < 1f && p < 1f -> drawn(p)
            else -> null
        }
    }

    /**
     * Follows the drag on a soft spring, so that the page takes the finger's
     * starts and stops as a weight would, rounded, and never stuck to it.
     *
     * Stepped here frame by frame: the drag moves on every one of them, and an
     * animation started again for each never left its first.
     */
    suspend fun follow() {
        snapshotFlow { wanted() != null }.collectLatest { following ->
            if (!following) {
                BackGesture.pageOut = false
                return@collectLatest
            }
            glide = 1f
            speed = 0f
            var last = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                val step = ((now - last) / 1_000_000_000f).coerceIn(0f, 0.05f)
                last = now
                val to = wanted() ?: break
                // A critically damped spring, solved for the step.
                val away = glide - to
                val rise = speed + GLIDE * away
                val decay = exp(-GLIDE * step)
                glide = to + (away + rise * step) * decay
                speed = (speed - GLIDE * rise * step) * decay
                BackGesture.pageOut = 1f - glide > HOME
            }
        }
    }

    val value: Float
        get() {
            val p = clock.value
            val (target, dragged) = transition()
            if (dragged && target != EnterExitState.Visible) {
                clockAt = p
                pageAt = glide
                return pageAt
            }
            if (target == EnterExitState.Visible) {
                // Still on its way back from a drag that was given up.
                if (clockAt < 1f && p < 1f) return glide
                clockAt = 1f
                return p
            }
            if (clockAt >= 1f) {
                val time = (1f - p) * (CLOSE_WAIT_MS + CLOSE_MS)
                return 1f - CloseEase.transform(((time - CLOSE_WAIT_MS) / CLOSE_MS).coerceIn(0f, 1f))
            }
            if (clockAt <= 0f) return 0f
            return pageAt * (1f - CloseEase.transform((1f - p / clockAt).coerceIn(0f, 1f)))
        }

    /** The page under a drag that has brought the clock to [p]. */
    private fun drawn(p: Float): Float {
        // The gesture only ever draws the clock part of the way; see BackGesture.
        val left = (1f - (1f - p) / BackGesture.CLOCK_SHARE).coerceIn(0f, 1f)
        return 1f - DRAG_REACH * (1f - left * left)
    }
}

/** How quickly the page catches up with the finger: soft, and without a swing. */
private const val GLIDE = 28f

/** From where on the way back the page under what lands is taken away. */
private const val UNDER_GONE_BELOW = 0.2f

/** From where on the way down a list's faded head applies to what lands in it. */
private const val FADE_FROM = 0.45f

/** By where on the way back a scrolled page's large cover is down in place. */
private const val DOWN_BY = 0.35f

/** Where the clock counts as arrived. */
private const val THERE = 0.999f

/** Near enough to home to be there. */
private const val HOME = 0.006f

/** The most of the way back a finger draws the page before it is let go. */
private const val DRAG_REACH = 0.55f

/** A row's name: where it stands and how it is written. */
internal class RowWords(
    val text: String,
    val bounds: Rect,
    val style: TextStyle,
    val color: Color,
    /** What the row lies on. */
    val ground: Color,
)

/** Where the page has the things that are carried to it. */
internal class PageTarget {
    var page: LayoutCoordinates? = null
    var title: LayoutCoordinates? = null
    var style: TextStyle? = null
    var color: Color? = null
    var hidden: () -> Boolean = { false }
    var heroAlpha: () -> Float = { 1f }

    /** How far the head of the page is scrolled away, from 0 to 1. */
    var folded: () -> Float = { 0f }

    /** The name as the bar at the top says it, once the head is scrolled away. */
    var bar: LayoutCoordinates? = null
    var barStyle: TextStyle? = null

    fun barBounds(): Rect? {
        val page = page?.takeIf { it.isAttached } ?: return null
        val bar = bar?.takeIf { it.isAttached } ?: return null
        return page.localBoundingBoxOf(bar, clipBounds = false)
    }

    /** The title within the page, at the page's own size. */
    fun titleBounds(): Rect? {
        val page = page?.takeIf { it.isAttached } ?: return null
        val title = title?.takeIf { it.isAttached } ?: return null
        return page.localBoundingBoxOf(title, clipBounds = false)
    }
}

internal val LocalPageTarget = compositionLocalOf<PageTarget?> { null }

/** Put on the name in a page's top bar, for the way back from a scrolled page. */
fun Modifier.pageBarTitle(style: TextStyle): Modifier = composed {
    val target = LocalPageTarget.current ?: return@composed this
    target.barStyle = style
    onPlaced { target.bar = it }
        .graphicsLayer { alpha = if (target.hidden()) 0f else 1f }
}

/** Put on a page's title, so a row's name knows where to go. */
fun Modifier.pageTitle(style: TextStyle, color: Color): Modifier = composed {
    val target = LocalPageTarget.current ?: return@composed this
    target.style = style
    target.color = color
    onPlaced { target.title = it }
        .graphicsLayer { alpha = if (target.hidden()) 0f else 1f }
}

/** Put on a page's large picture, which waits for a row's cover to arrive. */
fun Modifier.pageHero(): Modifier = composed {
    val target = LocalPageTarget.current ?: return@composed this
    graphicsLayer { alpha = target.heroAlpha() }
}

/** A row or tile with a cover in it, any part of which opens the page. */
class PageArea {
    internal var key: String? = null
    internal var own: LayoutCoordinates? = null
    internal var cover: LayoutCoordinates? = null
    internal var coverRadius = 0f
    internal var picture: () -> Drawable? = { null }

    internal var name: String? = null
    internal var nameAt: LayoutCoordinates? = null
    internal var nameStyle: TextStyle? = null
    internal var nameColor = Color.Unspecified
    internal var ground = Color.Unspecified

    internal val hasWords: Boolean get() = name != null

    private fun seen(at: LayoutCoordinates?): Rect? =
        at?.takeIf { it.isAttached }
            ?.takeIf { it.boundsInRoot().let { seen -> seen.width > 1f && seen.height > 1f } }
            ?.let { Rect(it.positionInRoot(), it.size.toSize()) }

    internal fun ownBounds(): Rect? = seen(own)
    internal fun coverBounds(): Rect? = seen(cover)

    internal fun words(): RowWords? {
        val text = name ?: return null
        val style = nameStyle ?: return null
        val bounds = seen(nameAt) ?: return null
        return RowWords(text, bounds, style, nameColor, ground)
    }

    /** Where a row's name stands, and how it is written and on what. */
    fun name(text: String, style: TextStyle, color: Color, ground: Color): Modifier {
        name = text
        nameStyle = style
        nameColor = color
        this.ground = ground
        return Modifier.onPlaced { nameAt = it }
    }
}

/** The cover a page is growing from, for as long as it is on the way. */
val LocalPageCover = compositionLocalOf<ImageBitmap?> { null }

/** The [PageArea] a cover is drawn in, where there is one. */
val LocalPageArea = compositionLocalOf<PageArea?> { null }

/**
 * Notes where a cover is and what it shows. In a row or tile that is all it
 * does, and [pageArea] takes the touch; alone it takes its own.
 */
fun Modifier.pageOrigin(corner: Dp, key: String?, picture: () -> Drawable?): Modifier = composed {
    val shows = rememberUpdatedState(picture)
    val radius = with(LocalDensity.current) { corner.toPx() }
    val around = LocalPageArea.current
    val area = around ?: remember { PageArea() }
    DisposableEffect(area, key) {
        if (key != null) PageMorph.places.getOrPut(key) { mutableListOf() }.add(area)
        onDispose {
            if (key != null) {
                PageMorph.places[key]?.let {
                    it.remove(area)
                    if (it.isEmpty()) PageMorph.places.remove(key)
                }
            }
        }
    }
    val placed = graphicsLayer { alpha = if (PageMorph.away(area)) 0f else 1f }.onPlaced {
        area.key = key
        area.cover = it
        area.coverRadius = radius
        area.picture = { shows.value() }
    }
    if (around != null) {
        placed
    } else {
        placed.pointerInput(area) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                PageMorph.press(area, whole = false, radius = area.coverRadius)
            }
        }
    }
}

/**
 * Notes a touch anywhere on a row or tile. With [whole] the page grows out of
 * all of it, rounded by [corner]; without, out of the cover alone.
 */
fun Modifier.pageArea(area: PageArea, corner: Dp, whole: Boolean): Modifier = composed {
    val radius = with(LocalDensity.current) { corner.toPx() }
    graphicsLayer { alpha = if (whole && PageMorph.away(area)) 0f else 1f }
        .onPlaced { area.own = it }
        .pointerInput(area, whole, radius) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                PageMorph.press(area, whole, radius)
            }
        }
}

/**
 * A card that opens a page: a tap anywhere on it, its words as much as its
 * picture, sets the page out from that picture.
 */
@Composable
fun PageCard(content: @Composable (Modifier) -> Unit) {
    val area = remember { PageArea() }
    CompositionLocalProvider(LocalPageArea provides area) {
        content(Modifier.pageArea(area, corner = 0.dp, whole = false))
    }
}

/** A list whose head dissolves into what is above it; see [pageFade]. */
internal class PageFade {
    var at: LayoutCoordinates? = null
    var depth: () -> Float = { 0f }
}

/**
 * Put on a list that fades out at its top, with the share of its height the
 * fade takes, so that what lands there fades as the list does.
 */
fun Modifier.pageFade(depth: () -> Float): Modifier = composed {
    val fade = remember { PageFade() }
    fade.depth = depth
    DisposableEffect(fade) {
        PageMorph.fades.add(fade)
        onDispose { PageMorph.fades.remove(fade) }
    }
    onPlaced { fade.at = it }
}

/** Caches the measured row/title text across frames of [PageMorph]. */
private class NameLayoutCache {
    private var text: String? = null
    private var asRow: Boolean = false
    private var barMode: Boolean = false
    private var maxWidth: Int = -1
    private var style: TextStyle? = null
    private var result: androidx.compose.ui.text.TextLayoutResult? = null
    var inset: Float = 0f
        private set

    fun measure(
        measurer: TextMeasurer,
        text: String,
        asRow: Boolean,
        barMode: Boolean,
        maxWidth: Int,
        style: TextStyle,
    ): androidx.compose.ui.text.TextLayoutResult {
        val cached = result
        if (cached != null && this.text == text && this.asRow == asRow &&
            this.barMode == barMode && this.maxWidth == maxWidth && this.style == style
        ) {
            return cached
        }
        val measured = measurer.measure(
            text = text,
            style = if (asRow) style.copy(textAlign = TextAlign.Start) else style.copy(textAlign = TextAlign.Center),
            overflow = TextOverflow.Ellipsis,
            maxLines = if (asRow || barMode) 1 else 2,
            constraints = if (asRow) {
                Constraints(maxWidth = maxWidth)
            } else {
                Constraints(minWidth = maxWidth, maxWidth = maxWidth)
            },
        )
        var leftInset = measured.getLineLeft(0)
        for (line in 1 until measured.lineCount) {
            leftInset = minOf(leftInset, measured.getLineLeft(line))
        }
        this.text = text
        this.asRow = asRow
        this.barMode = barMode
        this.maxWidth = maxWidth
        this.style = style
        this.result = measured
        this.inset = leftInset
        return measured
    }
}

/** [image] in [rect], cropped to fill it as the tile was. */
private fun DrawScope.drawCover(
    image: ImageBitmap,
    rect: Rect,
    round: Float,
    strength: Float,
    path: Path,
) {
    if (rect.width < 1f || rect.height < 1f) return
    val scale = maxOf(rect.width / image.width, rect.height / image.height)
    val across = (rect.width / scale).toInt().coerceIn(1, image.width)
    val down = (rect.height / scale).toInt().coerceIn(1, image.height)
    path.rewind()
    path.addRoundRect(RoundRect(rect, CornerRadius(round)))
    clipPath(path) {
        drawImage(
            image = image,
            srcOffset = IntOffset((image.width - across) / 2, (image.height - down) / 2),
            srcSize = IntSize(across, down),
            dstOffset = IntOffset(rect.left.roundToInt(), rect.top.roundToInt()),
            dstSize = IntSize(rect.width.roundToInt(), rect.height.roundToInt()),
            alpha = strength,
        )
    }
}

private fun eased(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}

/** The top [height] of a layer, rounded by [radius]. */
private class Window(private val height: Float, private val radius: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(RoundRect(Rect(0f, 0f, size.width, height), CornerRadius(radius)))
}

// Responsive away from rest and a smooth settle into place.
private val OpenEase = CubicBezierEasing(0.2f, 0f, 0f, 1f)
private const val OPEN_MS = 420

// Back without a spring: off at once and a slowing settle into place.
private val CloseEase = CubicBezierEasing(0.25f, 0.5f, 0.15f, 1f)
private const val CLOSE_MS = 380

// One frame of grace for initial composition so movement begins immediately.
private const val OPEN_WAIT_MS = 16
private const val CLOSE_WAIT_MS = 16

private const val FADE_BY = 0.55f

/**
 * Going back, the tile's cover comes on over the page between these two, and
 * is whole again from [COVER_BACK_FROM] on.
 *
 * It came on from the first moment of the gesture, at 0.85: a page held at the
 * edge, barely smaller, had the square sleeve laid whole over its picture's
 * fade and its title. Now the page goes back as itself while it is still
 * large, and the sleeve takes over once it is near the tile's size.
 */
private const val COVER_BACK_FROM = 0.35f
private const val COVER_BACK_UNTIL = 0.65f

/** How far along the way a tapped tile has given way to the page. */
private const val COVER_GONE_BY = 0.6f

/** From here the page's picture comes on under the cover from a row. */
private const val HERO_FROM = 0.8f

/** Up to here a row's name is still set as the row had it. */
private const val ONE_LINE_TO = 0.3f

/** How far along a row's ground has become the page's. */
private const val GROUND_GONE_BY = 0.45f

private const val SCRIM = 0.4f

/** The corner where the screen does not say what its own are. */
private val SCREEN_CORNER = 22.dp
