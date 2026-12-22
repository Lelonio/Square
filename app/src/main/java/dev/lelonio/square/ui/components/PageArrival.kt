@file:OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class)

package dev.lelonio.square.ui.components

import android.os.Handler
import android.os.Looper
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput

/**
 * A tab change in pieces, the way a playlist or the player opens: what is on
 * the page left travels to its place on the page arriving, and where the two
 * differ, that one piece changes over on the way.
 *
 * The pages hold different things, so pieces are paired by kind and by order
 * on screen: the first cover with the first cover, the second heading with the
 * second heading. One without a partner just fades.
 */
object TabMotion {
    /** Whether the listener has the pieces on. */
    @Volatile
    var pieces = false

    /** Whether the change on its way was made by tapping a tab while on a page that is no tab, a playlist or an artist. */
    @Volatile
    var tapped = false

    /** Whether the change on its way is the settings opening or closing. */
    @Volatile
    var settingsMove = false

    /** +1 towards a tab on the right, -1 towards the left, 0 for anything else. */
    var step = 0

    /** Where along the bar the tab being gone to sits, 0 to 1; the page rises from there. */
    @Volatile
    var origin = 0.5f

    /** The window area a tab page covers, to tell what is wholly on screen. */
    internal var screen = Rect.Zero

    /** The two tabs of the change on its way; which pieces travel depends on them. */
    internal var from by mutableStateOf<String?>(null)
    internal var to by mutableStateOf<String?>(null)

    /** How long a page without pieces waits for the next one to be built. */
    const val SETTLE_MS = 32

    const val TRAVEL_MS = 500

    /** The page being gone to, and the one it was reached from. */
    internal var current by mutableStateOf<PageSlots?>(null)
        private set
    internal var previous by mutableStateOf<PageSlots?>(null)
        private set

    internal fun arrivedAt(page: PageSlots) {
        if (current === page) return
        previous = current
        current = page
        page.arrived = change
    }

    /** Counts the changes; an element holds back for the one that brings its page. */
    var change by mutableIntStateOf(0)
        private set
    private var changedAt = 0L

    fun sinceChange() = android.os.SystemClock.uptimeMillis() - changedAt

    /**
     * Called as a tab is tapped, before the change: numbers what is on screen
     * now in the order it is seen, which after scrolling is not the order it
     * was built in.
     */
    fun leaving() {
        current?.rank()
        change++
        current?.left = change
        changedAt = android.os.SystemClock.uptimeMillis()
        moving = true
        main.removeCallbacks(settle)
        main.postDelayed(settle, TRAVEL_MS + 60L)
    }

    /** True while a tab change is on its way; the bars draw cheaper glass then. */
    var moving by mutableStateOf(false)
        private set

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val settle = Runnable {
        settingsMove = false
        tapped = false
        moving = false
    }
}

internal class Slot(val kind: String, number: Int) {
    var key by mutableStateOf("$kind-$number")
    var bounds = Rect.Zero
}

internal class PageSlots(val route: String?) {
    private val counts = HashMap<String, Int>()
    val slots = LinkedHashSet<Slot>()

    /** The change this page was brought up by. */
    var arrived = -1

    /** The change this page was left by. */
    var left = -1

    fun new(kind: String): Slot {
        val number = counts.getOrElse(kind) { 0 }
        counts[kind] = number + 1
        return Slot(kind, number)
    }

    /**
     * Numbers the pieces in the order they are seen. Only those wholly on screen
     * count, so a card cut off at the edge, or the next page of a row, never
     * takes a number a partner is waiting for; where none of a kind is whole,
     * the partly seen ones are used.
     */
    fun rank() {
        val screen = TabMotion.screen
        val placed = slots.filter { it.bounds.width > 0f && it.bounds.height > 0f }
        fun whole(slot: Slot): Boolean {
            if (screen.width <= 0f) return true
            val b = slot.bounds
            return b.left >= screen.left - 2f && b.right <= screen.right + 2f &&
                b.top >= screen.top - 2f && b.bottom <= screen.bottom + 2f
        }
        val seen = HashSet<Slot>()
        placed.groupBy { it.kind }.forEach { (kind, group) ->
            val use = group.filter(::whole).ifEmpty { group }
            seen.addAll(use)
            use.sortedWith(compareBy<Slot>({ it.bounds.top }, { it.bounds.left }))
                .forEachIndexed { index, slot -> slot.key = "$kind-$index" }
        }
        slots.filter { it !in seen }.forEachIndexed { index, slot -> slot.key = "${slot.kind}-off-$index" }
    }
}

private class Page(
    val shared: SharedTransitionScope,
    val visibility: AnimatedVisibilityScope,
    val slots: PageSlots,
) {
    /**
     * What the page has to do with the change on its way. A page opening over
     * this one is not a tab change and leaves it as it is, so that nothing on
     * it is composed again just as that page sets off.
     */
    val part by derivedStateOf {
        val coming = visibility.transition.targetState == EnterExitState.Visible
        when {
            TabMotion.step == 0 -> Part.NONE
            coming -> Part.COMING
            else -> Part.GOING
        }
    }
}

private enum class Part { NONE, COMING, GOING }

private val LocalPage = compositionLocalOf<Page?> { null }

/** Whether a button on a tab page is to draw its own glass: the page is coming up, and a group's glass would not fade with it. */
@Composable
fun tabChangeApart(): Boolean = LocalPage.current != null && TabMotion.moving

/** The layer the pieces travel in; around the pages' host. */
val LocalTabShared = compositionLocalOf<SharedTransitionScope?> { null }

private val NotCovered: () -> Boolean = { false }

/** One of the tab pages. */
@Composable
fun AnimatedVisibilityScope.TabPage(
    route: String,
    back: (() -> Unit)? = null,
    /** Whether something lies over the page, which has back first then. */
    covered: () -> Boolean = NotCovered,
    /** Taps are held back while the page comes or goes, so nothing is pressed half way. */
    blocksWhileMoving: Boolean = false,
    content: @Composable () -> Unit,
) {
    val shared = LocalTabShared.current
    val slots = remember { PageSlots(route) }
    val staying = transition.targetState == EnterExitState.Visible
    SideEffect { if (staying) TabMotion.arrivedAt(slots) }
    val page = if (shared != null && TabMotion.pieces) {
        remember(shared, this) { Page(shared, this, slots) }
    } else {
        null
    }
    // Tapped on and on, the changes never finish and every page left stays
    // where it was, each one more to draw. Only the two ends of the latest
    // change are placed; the older ones stay composed, to keep their scroll,
    // but are neither drawn nor are their pieces.
    // The back gesture between tabs, answered here rather than by the
    // navigation: held, nothing moves, and only when the finger lets go the
    // change is made, as a tap on the first tab would make it. Given up, it
    // was never begun. Registered before what the page itself registers, so
    // that a sheet or a mode of the page still has back first.
    val under by remember(covered) { derivedStateOf(covered) }
    androidx.activity.compose.PredictiveBackHandler(enabled = back != null && staying && !under) { progress ->
        try {
            progress.collect { }
            // Not while a change is under way: answered in the middle of one, the
            // page stood still and the other change ran over it.
            if (!TabMotion.moving) back?.invoke()
        } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
        }
    }
    val stale = page != null && !staying && TabMotion.current !== slots && TabMotion.previous !== slots
    // The numbers are kept up to date while the page stands, so a page that
    // has only just been built has its pieces named as they are seen when the
    // next change begins, not as they were built.
    LaunchedEffect(slots, staying) {
        if (!staying || page == null) return@LaunchedEffect
        while (true) {
            delay(200)
            if (!TabMotion.moving) slots.rank()
        }
    }
    Box(
        Modifier
            .onGloballyPositioned { if (staying) TabMotion.screen = it.boundsInWindow() }
            .layout { measurable, constraints ->
            val placed = measurable.measure(constraints)
            layout(placed.width, placed.height) { if (!stale) placed.place(0, 0) }
        },
        propagateMinConstraints = true,
    ) {
        CompositionLocalProvider(LocalPage provides if (stale) null else page, content = content)
        if (blocksWhileMoving && TabMotion.moving) {
            Box(
                Modifier
                    .matchParentSize()
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                            }
                        }
                    },
            )
        }
    }
}

/** Makes this a piece of its tab page; [kind] is what it may be paired with. */
@Composable
fun Modifier.arrives(kind: String, color: Color? = null, emerge: Boolean = false): Modifier {
    val page = LocalPage.current ?: return this
    // Every element comes up after the one before it; see cascade.
    val cascading = this.cascade(page, emerge)
    // Only a few anchors travel; everything else goes with its page.
    if (kind !in ANCHORS) return cascading
    val slot = remember(page.slots) { page.slots.new(kind) }
    DisposableEffect(slot) {
        page.slots.slots.add(slot)
        onDispose { page.slots.slots.remove(slot) }
    }
    // Which of the pieces travel depends on the two pages; see TabLinks.
    // Where it stands is known whether or not it travels: the numbering of the
    // pieces on a page is by what is seen, and a piece with no place was numbered
    // as one that is not there, and so lost the name its partner waits for.
    val link = TabLinks.name(page.slots.route, slot.key)
        ?: return cascading.onGloballyPositioned { slot.bounds = it.boundsInWindow() }
    val moving = page.part != Part.NONE
    // Whether this one is on the page coming in; it is drawn over the old one.
    val coming = page.part == Part.COMING
    // What has no partner fades along with its page, which moves a little.
    // Where two do pair up, the new one comes up over the old within the first
    // part of the way, while both are moving, and the old is taken away after.
    val solid = kind == "cover" || kind == "card" || kind == "chip" || kind == "artist" || kind == "profile" || kind == "button"
    return with(page.shared) {
        val state = rememberSharedContentState(link)
        // A picture stays whole under the new one until that is up, so the two
        // never let the dark through; words go as the new ones come.
        val leave = when {
            !moving -> ExitTransition.None
            solid && state.isMatchFound -> fadeOut(tween(1, delayMillis = CHANGE_AT + CHANGE_MS))
            else -> fadeOut(tween(CHANGE_MS, delayMillis = LEAVE_AT))
        }
        this@arrives
            .onGloballyPositioned { slot.bounds = it.boundsInWindow() }
            .sharedBounds(
                sharedContentState = state,
                animatedVisibilityScope = page.visibility,
                enter = if (moving) fadeIn(tween(CHANGE_MS, delayMillis = CHANGE_AT)) else EnterTransition.None,
                exit = leave,
                zIndexInOverlay = if (coming) 1f else 0f,
                boundsTransform = { _, _ -> tween(TabMotion.TRAVEL_MS, easing = TravelEasing) },
                resizeMode = if (solid) {
                    SharedTransitionScope.ResizeMode.scaleToBounds()
                } else {
                    SharedTransitionScope.ResizeMode.scaleToBounds(ContentScale.Fit, Alignment.TopStart)
                },
            )
    }
}

/**
 * What a chip changes on a page comes up the way a tab's elements do, only that
 * alone: the heading and the chips stay. What was there goes up element by
 * element, then [turn] puts the new in its place and that comes up.
 *
 * One clock for the whole page, and each element only reads it. An element that
 * kept its own state of being gone could be left in it, and the page stayed
 * black; with the clock run out, everything is there.
 */
class ChipWave {
    /** Milliseconds what was there has been going, or -1 while nothing goes. */
    var going by mutableFloatStateOf(-1f)
        private set

    /** Milliseconds the new has been coming up; past [DONE] all is there. */
    var coming by mutableFloatStateOf(DONE)
        private set

    /** Sends out what is there, calls [swap] once it is all but gone, and brings up the new. */
    suspend fun turn(swap: () -> Unit) {
        if (TabMotion.pieces) {
            run(going.coerceAtLeast(0f), CHIP_SWAP_MS) { going = it }
            swap()
            going = -1f
            coming = 0f
            bringUp()
        } else {
            swap()
        }
    }

    /** Nothing is to be swapped: whatever is on its way out or in is brought up. */
    suspend fun stay() {
        if (going >= 0f) {
            going = -1f
            coming = 0f
        }
        bringUp()
    }

    private suspend fun bringUp() {
        if (coming >= DONE) return
        run(coming, DONE) { coming = it }
    }

    private suspend fun run(from: Float, to: Float, set: (Float) -> Unit) {
        var time = from
        set(time)
        var last = androidx.compose.runtime.withFrameNanos { it }
        while (time < to) {
            val now = androidx.compose.runtime.withFrameNanos { it }
            time = (time + ((now - last) / 1_000_000f).coerceIn(0f, 34f)).coerceAtMost(to)
            last = now
            set(time)
        }
    }

    /** How much of an element [down] the screen, 0 to 1, has gone. */
    fun gone(down: Float): Float =
        if (going < 0f) 0f else TravelEasing.transform(((going - down * CHIP_OUT_SPREAD) / CHIP_OUT_MS).coerceIn(0f, 1f))

    /** How much of an element [down] the screen, 0 to 1, is there. */
    fun there(down: Float): Float =
        if (coming >= DONE) 1f else TravelEasing.transform(((coming - down * CHIP_IN_SPREAD) / CHIP_IN_MS).coerceIn(0f, 1f))

    private companion object {
        const val CHIP_OUT_MS = 140f
        const val CHIP_OUT_SPREAD = 70f
        const val CHIP_SWAP_MS = 140f
        const val CHIP_IN_MS = 210f
        const val CHIP_IN_SPREAD = 120f
        const val DONE = CHIP_IN_MS + CHIP_IN_SPREAD
    }
}

/** The wave over this part of a page, or null where a chip changes nothing. */
val LocalChipWave = compositionLocalOf<ChipWave?> { null }

/**
 * An element of the page arriving fades in and rises a little. When it starts
 * depends on where it stands: the higher it is, the sooner, so the page fills
 * in from the top and what stands side by side comes together. The page
 * leaving fades as a whole.
 */
@Composable
private fun Modifier.cascade(page: Page, emerge: Boolean = false): Modifier {
    val rise = with(androidx.compose.ui.platform.LocalDensity.current) { REVEAL_RISE.dp.toPx() }
    val emergeDx = with(androidx.compose.ui.platform.LocalDensity.current) { 56.dp.toPx() }
    val progress = remember { Animatable(1f) }
    var top by remember { mutableFloatStateOf(-1f) }
    // The change this element has been brought up for. One built after its page
    // has arrived, by scrolling, is not held back. Not told by the time since
    // the change began: a page built for the first time can take half a second
    // to be composed, and its elements were then taken for late ones and shown
    // at once.
    var handled by remember {
        mutableIntStateOf(
            if (page.visibility.transition.currentState == EnterExitState.Visible) TabMotion.change else -1,
        )
    }
    val change = TabMotion.change
    val arriving = page.part != Part.GOING
    LaunchedEffect(change, arriving) {
        if (!arriving || TabMotion.step == 0 || page.slots.arrived != change || handled == change) return@LaunchedEffect
        snapshotFlow { top }.first { it >= 0f }
        val screen = TabMotion.screen
        val fraction = if (screen.height > 0f) ((top - screen.top) / screen.height).coerceIn(0f, 1f) else 0f
        progress.snapTo(0f)
        handled = change
        // Words that come out of a picture wait for it to get there.
        delay((REVEAL_AT + fraction * REVEAL_SPREAD + if (emerge) EMERGE_AFTER_MS else 0).toLong())
        progress.animateTo(1f, tween(REVEAL_MS, easing = TravelEasing))
    }
    // The page left does the same the other way: each element goes up from where
    // it stands, the higher ones first, and the page is taken away after them.
    val gone = remember { Animatable(0f) }
    LaunchedEffect(change, arriving) {
        if (arriving) {
            gone.snapTo(0f)
            return@LaunchedEffect
        }
        if (TabMotion.step == 0 || page.slots.left != change) return@LaunchedEffect
        val screen = TabMotion.screen
        val fraction = if (screen.height > 0f && top >= 0f) ((top - screen.top) / screen.height).coerceIn(0f, 1f) else 0f
        delay((fraction * LEAVE_SPREAD).toLong())
        gone.animateTo(1f, tween(LEAVE_MS, easing = TravelEasing))
    }
    // And again when a chip changes what the page shows; see ChipWave.
    val wave = LocalChipWave.current
    val bleed = with(androidx.compose.ui.platform.LocalDensity.current) { BLEED.dp.roundToPx() }
    // The fade is a layer of the part's own size, and a layer cuts off what is
    // drawn past its edge, a shadow or a glow; so the layer is made larger by
    // [BLEED] all round, and the part reports its own size all the same.
    return layout { measurable, constraints ->
        val placeable = measurable.measure(constraints.offset(2 * bleed, 2 * bleed))
        layout(placeable.width - 2 * bleed, placeable.height - 2 * bleed) { placeable.place(-bleed, -bleed) }
    }
        .graphicsLayer {
            // Held out of sight from the moment the change is made until its turn.
            val held = arriving && TabMotion.step != 0 && page.slots.arrived == TabMotion.change && handled != TabMotion.change
            val p = if (held) 0f else progress.value
            val out = if (arriving) 0f else gone.value
            var w = 1f
            var up = 0f
            if (wave != null) {
                val screen = TabMotion.screen
                val down = if (screen.height > 0f && top >= 0f) ((top - screen.top) / screen.height).coerceIn(0f, 1f) else 0f
                w = wave.there(down)
                up = wave.gone(down)
            }
            alpha = p * (1f - out) * w * (1f - up)
            if (emerge) {
                // Out of the picture beside it: from behind it, sliding along.
                translationX = -(1f - p) * emergeDx
                translationY = 0f
                scaleX = 0.85f + 0.15f * p
                scaleY = 0.85f + 0.15f * p
                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f)
            } else {
                translationY = (1f - p * w) * rise - (out + up) * rise
            }
        }
        .layout { measurable, constraints ->
            val placeable = measurable.measure(constraints.offset(-2 * bleed, -2 * bleed))
            layout(placeable.width + 2 * bleed, placeable.height + 2 * bleed) { placeable.place(bleed, bleed) }
        }
        .onGloballyPositioned { top = it.boundsInWindow().top + bleed }
}

/**
 * Gives a row [vertical] more room above and below to draw in, and keeps its
 * place on the page: the height it reports is that without the room. A row that
 * scrolls cuts off what is drawn past its edge, a chip as it swells or stretches.
 */
fun Modifier.room(vertical: androidx.compose.ui.unit.Dp): Modifier = layout { measurable, constraints ->
    val pad = vertical.roundToPx()
    val placeable = measurable.measure(constraints)
    layout(placeable.width, (placeable.height - 2 * pad).coerceAtLeast(0)) { placeable.place(0, -pad) }
}

/**
 * Something as one piece of its kind: what is inside it does not come up or go
 * by itself, or it would fade out of the piece while the piece travels.
 */
@Composable
fun PieceOf(kind: String, content: @Composable () -> Unit) {
    Box(Modifier.arrives(kind)) {
        CompositionLocalProvider(LocalPage provides null, content = content)
    }
}

/** A whole card as one piece: what is inside it does not travel on its own. */
@Composable
fun Piece(content: @Composable () -> Unit) {
    Box(Modifier.arrives("card")) {
        CompositionLocalProvider(LocalPage provides null, content = content)
    }
}

/** When a paired piece starts to change over, and how long that takes. */
private val ANCHORS = setOf("cover", "card", "artist", "profile", "button", "overline", "title", "heading", "caption")

/** Each element of a page arriving comes up after the one before it. */
private const val REVEAL_AT = 60
private const val REVEAL_SPREAD = 190
private const val REVEAL_MS = 260
private const val REVEAL_RISE = 12

/** How long words coming out of a picture wait for it. */
private const val EMERGE_AFTER_MS = 140

/** The page left: how long each element takes to go, and how far apart the first and last start. */
private const val LEAVE_MS = 200
private const val LEAVE_SPREAD = 120

/** How long the page left is kept, for its elements to have gone. */
const val LEAVE_KEEP_MS = 340
private const val BLEED = 12

private const val CHANGE_AT = 0
private const val CHANGE_MS = 200
private const val LEAVE_AT = 100

internal val TravelEasing = CubicBezierEasing(0.35f, 0f, 0.15f, 1f)

/**
 * Which pieces travel between two tabs. A page with many covers moves a few
 * of them, so it is calm; two pages built alike move more. A piece belongs to
 * a pair by the name given here: the same name on both pages is one piece.
 */
internal object TabLinks {
    private const val HOME = "home"
    private const val NEW = "new"
    private const val RADIO = "radio"
    private const val LIBRARY = "library"
    private const val SEARCH = "search"

    private fun header(key: String) =
        if (key == "overline-0" || key == "title-0") "h-$key" else null

    private fun same(key: String, caps: Map<String, Int>): String? {
        val kind = key.substringBeforeLast('-')
        val index = key.substringAfterLast('-').toIntOrNull() ?: return null
        val cap = caps[kind] ?: return null
        return if (index < cap) "s-$key" else null
    }

    fun name(route: String?, key: String): String? {
        val a = TabMotion.from ?: return null
        val b = TabMotion.to ?: return null
        if (route != a && route != b) return null
        // Between tabs nothing travels: each element comes up by itself. Only the
        // profile picture goes between a page and the settings.
        val settings = dev.lelonio.square.ui.Routes.SETTINGS
        return if (key == "profile-0" && (a == settings || b == settings)) "m-profile" else null
    }
}

