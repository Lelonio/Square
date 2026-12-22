package dev.lelonio.square.ui.glass.backdrop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.ColorMatrixColorFilter
import android.graphics.HardwareBufferRenderer
import android.graphics.PixelFormat
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.hardware.HardwareBuffer
import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.lelonio.square.ui.glass.backdrop.backdrops.LayerBackdrop
import java.lang.ref.WeakReference
import kotlin.math.ceil
import kotlin.math.floor

/**
 * One small, blurred picture of the page, read by every pane of glass over it.
 *
 * Each pane used to replay the page into a layer of its own and run its own
 * blur and its own glass over it: eight passes or so for each, and a dozen
 * panes on a page. Holding a pane's capture did not help. The renderer marks a
 * node it meets twice in one frame as changed all over, and the page is met
 * once for the screen and once for every pane, so each of them was made again
 * on every frame, held or not.
 *
 * Here the page is drawn once, at a quarter of its size, and blurred once. A
 * pane is then a single rectangle with the glass shader, reading that picture:
 * no layer and no pass of its own. The outline, the bend and the light are
 * still worked out for every pixel of the screen; only the blurred page behind
 * them is small, and it is blurred by more than what it loses.
 *
 * The picture is made in the frame it is for. It is asked for once the whole
 * window has been recorded (see [SharedCaptureHost]) and drawn into a buffer
 * the panes already point at; the render thread takes the two in that order.
 */
internal object SharedCaptures {

    /** Off where it failed once: the panes go back to their own layers. */
    private var broken by mutableStateOf(false)
    private var host by mutableStateOf<WeakReference<SharedCaptureHost>?>(null)

    private val captures = ArrayList<SharedCapture>()

    /** The panes of clear glass, which read nothing and only change with themselves. */
    private val clear = LinkedHashSet<SharedCaptureUser>()

    fun watch(pane: SharedCaptureUser) {
        clear.add(pane)
    }

    fun unwatch(pane: SharedCaptureUser) {
        clear.remove(pane)
    }

    /** Counts the frames something in the window was drawn on. */
    var frame = 0L
        private set

    /** Whether a pane in [view]'s window can read a shared picture. */
    fun availableTo(view: View): Boolean {
        if (Build.VERSION.SDK_INT < 34 || broken) return false
        // Dev builds, from adb: every pane from a layer of its own, as below Android 14.
        if (dev.lelonio.square.ui.perf.FrameRate.diag == "oldglass") return false
        val host = host?.get() ?: return false
        return host.rootView === view.rootView && view.isHardwareAccelerated
    }

    fun attach(to: SharedCaptureHost) {
        host = WeakReference(to)
    }

    fun detach(from: SharedCaptureHost) {
        if (host?.get() === from) host = null
    }

    /** Whether anything is waiting for a picture, or to be told that a frame was drawn. */
    val wanted: Boolean get() = captures.isNotEmpty() || clear.isNotEmpty()

    @RequiresApi(34)
    fun obtain(sources: List<LayerBackdrop>, shrink: Int): SharedCapture =
        captures.firstOrNull { it.shrink == shrink && it.reads(sources) }
            ?: SharedCapture(sources, shrink).also { captures.add(it) }

    @RequiresApi(34)
    fun drop(capture: SharedCapture) {
        if (captures.remove(capture)) capture.release()
    }

    /**
     * New buffers for all of them. In the background the renderer may have
     * been told to let go of everything it had, and what drew into the old
     * ones then draws nothing, without a word.
     */
    fun renew() {
        if (Build.VERSION.SDK_INT >= 34) for (capture in captures) capture.renew()
    }

    /** Off for good where a picture will not come, however often it is asked for. */
    fun giveUp() {
        broken = true
    }

    /** Has the pictures looked at once more [millis] from now, should nothing be drawn until then. */
    fun askAgain(millis: Long) {
        host?.get()?.askAgain(millis)
    }

    /** Makes every picture somebody reads. True if any was made. */
    fun take(): Boolean {
        if (Build.VERSION.SDK_INT < 34) return false
        frame++
        for (pane in clear) pane.unchanged()
        var any = false
        try {
            // The newest first: a page inside a page has panes of its own,
            // and they are part of what the outer picture shows.
            for (i in captures.indices.reversed()) if (captures[i].take()) any = true
        } catch (e: Exception) {
            android.util.Log.e("SharedCapture", "off for this run", e)
            broken = true
        }
        return any
    }
}

/** A pane that reads a [SharedCapture]. */
internal interface SharedCaptureUser {
    /** What it covers, in the first source's pixels; null while it is nowhere. */
    fun coveredBySource(): Rect?

    /** Redrawn over the pane when the picture under it is new; see [touch]. */
    val damage: RenderNode

    /** The frame showed the picture of the one before, and will go on doing so. */
    fun unchanged()

    /** The picture is a new one, and the next frame's will be another. */
    fun changing()
}

/** What a pane reads its [SharedCapture] with: one to a pane. */
@RequiresApi(34)
internal class SharedCaptureReader(
    private val onUnchanged: () -> Unit = {},
    private val onChanging: () -> Unit = {},
) : SharedCaptureUser {
    private var capture: SharedCapture? = null
    private var source: LayerBackdrop? = null
    private var self: LayoutCoordinates? = null

    override val damage = RenderNode("PaneDamage")

    override fun unchanged() = onUnchanged()

    override fun changing() = onChanging()

    /**
     * Points [shader] (one of LiquidGlassShader's shared programs) at the
     * picture of [sources] for a pane at [self]; see
     * [SharedCapture.place] for the blurs. False while there is nothing to show yet.
     */
    fun read(
        shader: android.graphics.RuntimeShader,
        sources: List<LayerBackdrop>,
        self: LayoutCoordinates?,
        radius: Float,
        cloudRadius: Float,
        weight: Float,
    ): Boolean {
        if (sources.isEmpty()) return false
        val shrink = SharedCapture.shrinkFor(radius)
        var picture = capture
        if (picture == null || picture.shrink != shrink || !picture.reads(sources)) {
            picture?.leave(this)
            picture = SharedCaptures.obtain(sources, shrink)
            capture = picture
        }
        this.self = self
        source = sources.first()
        val place = picture.place(this, radius, cloudRadius, weight) ?: return false
        val page = sources.first().layerCoordinates?.takeIf { it.isAttached } ?: return false
        if (self == null || !self.isAttached || self.size.width <= 0 || self.size.height <= 0) return false
        val width = self.size.width.toFloat()
        val height = self.size.height.toFloat()
        val a = page.localPositionOf(self, Offset.Zero)
        val b = page.localPositionOf(self, Offset(width, height))
        point(shader, place, a, b, width, height)
        return true
    }

    private fun point(
        shader: android.graphics.RuntimeShader,
        place: SharedCapture.Place,
        a: Offset,
        b: Offset,
        width: Float,
        height: Float,
    ) {
        val shrink = place.shrink
        shader.setInputShader("content", place.texture)
        shader.setFloatUniform(
            "uPageMap",
            (b.x - a.x) / width / shrink,
            (b.y - a.y) / height / shrink,
            a.x / shrink,
            a.y / shrink + place.top,
        )
        shader.setFloatUniform("uPageClip", 0.5f, place.top + 0.5f, place.width - 0.5f, place.top + place.height - 0.5f)
        shader.setFloatUniform("uCloudTop", (place.cloudTop - place.top).toFloat())
    }

    fun leave() {
        capture?.leave(this)
        capture = null
    }

    override fun coveredBySource(): Rect? {
        val page = source?.layerCoordinates ?: return null
        val self = self ?: return null
        if (!page.isAttached || !self.isAttached) return null
        // Kept composed off the screen, as a shut player can be: nothing to see.
        val root = self.findRootCoordinates()
        val seen = root.localBoundingBoxOf(self, clipBounds = false)
        if (!seen.overlaps(Rect(0f, 0f, root.size.width.toFloat(), root.size.height.toFloat()))) return null
        val a = page.localPositionOf(self, Offset.Zero)
        val b = page.localPositionOf(self, Offset(self.size.width.toFloat(), self.size.height.toFloat()))
        return Rect(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y))
    }
}

/**
 * Marks what [node] covers as changed.
 *
 * A pane's own drawing is the same from one frame to the next, only the
 * picture it reads is not, and the renderer draws again only what was recorded
 * again. Recording this empty node says so without the pane going through
 * composition's drawing. The pages need it for another reason: making the
 * picture takes note of everything that changed in them, and the window, which
 * comes second, would find nothing left to draw.
 */
@RequiresApi(29)
internal fun touch(node: RenderNode) {
    if (node.width <= 0 || node.height <= 0) return
    node.beginRecording(node.width, node.height).drawColor(android.graphics.Color.TRANSPARENT)
    node.endRecording()
}

/** Puts [node] over the [width] by [height] being drawn; see [touch]. */
@RequiresApi(29)
internal fun DrawScope.drawTouch(node: RenderNode, width: Int, height: Int) {
    val canvas = drawContext.canvas.nativeCanvas
    if (!canvas.isHardwareAccelerated) return
    if (node.width != width || node.height != height || !node.hasDisplayList()) {
        node.setPosition(0, 0, width, height)
        touch(node)
    }
    canvas.drawRenderNode(node)
}

@RequiresApi(34)
internal class SharedCapture(
    private val sources: List<LayerBackdrop>,
    /** The page's pixels to one of the picture's, along each side. */
    val shrink: Int,
) {
    /** One blur of the page, in a picture of its own below the others in the buffer. */
    private class Level(val radius: Float, val weight: Float) {
        val users = LinkedHashSet<SharedCaptureUser>()
        val bands = ArrayList<RenderNode>()
        var effect: RenderEffect? = null
    }

    private val levels = ArrayList<Level>()

    private var width = 0
    private var height = 0
    private var capacity = 0
    private var buffer: HardwareBuffer? = null
    private var renderer: HardwareBufferRenderer? = null
    private val root = RenderNode("SharedCapture")
    private val scope = CanvasDrawScope()

    /** How many pictures in a row have failed; counted on the render thread. */
    @Volatile
    private var failures = 0

    /** Whether the picture is one of the whole page, made as it came to a stand. */
    private var whole = false

    /** What the sources had recorded then, where they are flat. */
    private var wholeOf = 0

    /** When it was made. */
    private var madeAt = 0L

    /** The buffer, as the panes read it. State: a new one has them draw again. */
    private var texture by mutableStateOf<BitmapShader?>(null, referentialEqualityPolicy())
    private var layout by mutableIntStateOf(0)

    fun reads(other: List<LayerBackdrop>): Boolean =
        sources.size == other.size && sources.indices.all { sources[it] === other[it] }

    /** Where a pane finds its blurs. */
    class Place(val texture: BitmapShader, val shrink: Int, val width: Int, val height: Int, val top: Int, val cloudTop: Int)

    /**
     * The picture for [user], blurred by [radius] (in the page's pixels) and,
     * where it is above nothing, by [cloudRadius] too. Null before the page
     * has been laid out.
     */
    fun place(user: SharedCaptureUser, radius: Float, cloudRadius: Float, weight: Float): Place? {
        val page = sources.first().layerCoordinates?.takeIf { it.isAttached }?.size ?: return null
        val w = ceil(page.width / shrink.toFloat()).toInt()
        val h = ceil(page.height / shrink.toFloat()).toInt()
        if (w <= 0 || h <= 0) return null
        val level = level(radius, weight)
        val cloud = if (cloudRadius > 0f) level(cloudRadius, weight) else null
        for (l in levels) if (l !== level && l !== cloud) l.users.remove(user)
        // Nobody read it so far, so the last picture was made without it.
        if (level.users.isEmpty() || cloud?.users?.isEmpty() == true) whole = false
        level.users.add(user)
        cloud?.users?.add(user)
        if (w != width || h != height || levels.size > capacity) allocate(w, h)
        layout
        val texture = texture ?: return null
        val top = levels.indexOf(level) * h
        return Place(texture, shrink, w, h, top, if (cloud != null) levels.indexOf(cloud) * h else top)
    }

    private fun level(radius: Float, weight: Float): Level {
        // A setting being dragged asks for a new blur at every step; to the
        // half pixel they are the same one.
        val r = (radius * 2f).toInt() / 2f
        levels.firstOrNull { it.radius == r && it.weight == weight }?.let { return it }
        val unused = levels.indexOfFirst { it.users.isEmpty() }
        val made = Level(r, weight)
        if (unused >= 0) levels[unused] = made else levels.add(made)
        whole = false
        return made
    }

    fun leave(user: SharedCaptureUser) {
        for (l in levels) l.users.remove(user)
        if (levels.all { it.users.isEmpty() }) SharedCaptures.drop(this)
    }

    private fun allocate(w: Int, h: Int) {
        close()
        width = w
        height = h
        capacity = levels.size
        whole = false
        val made = HardwareBuffer.create(
            w, h * capacity, PixelFormat.RGBA_8888, 1,
            HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE,
        )
        buffer = made
        root.setPosition(0, 0, w, h * capacity)
        renderer = HardwareBufferRenderer(made).also { it.setContentRoot(root) }
        texture = Bitmap.wrapHardwareBuffer(made, null)?.let { bitmap ->
            BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                filterMode = BitmapShader.FILTER_MODE_LINEAR
            }
        }
        layout++
    }

    private fun close() {
        renderer?.close()
        renderer = null
        // The bitmap keeps the memory for as long as a pane still draws it.
        buffer?.close()
        buffer = null
    }

    fun renew() {
        if (width > 0 && height > 0) allocate(width, height)
    }

    fun release() {
        close()
        texture = null
        root.discardDisplayList()
    }

    fun take(): Boolean {
        if (failures > 0) {
            if (failures > MOST_FAILURES) SharedCaptures.giveUp() else renew()
        }
        val renderer = renderer ?: return false
        if (sources.first().unseen()) {
            whole = false
            return false
        }
        val first = sources.first().layerCoordinates?.takeIf { it.isAttached } ?: return false
        val shown = sources.filter {
            !it.graphicsLayer.isReleased && it.hasRecording && it.layerCoordinates?.isAttached == true
        }
        if (shown.isEmpty()) return false
        // Nothing moves in the page while something opens over it: one picture
        // of all of it, wherever the panes get to on the way.
        val flat = sources.all { it.flat }
        // Nothing moves in it while something else on the screen does, words
        // running over a cover: the picture made last is the one it would be.
        val rests = !flat && sources.all { it.flat || it.rests() }
        val still = flat || rests || sources.all { it.standsStill() }
        if (flat) {
            val now = sources.sumOf { it.contentVersion }
            if (now != wholeOf) whole = false
            wholeOf = now
        }
        if (still && whole) {
            if (flat || rests) for (level in levels) for (user in level.users) user.unchanged()
            if (!rests) return false
            val age = android.os.SystemClock.uptimeMillis() - madeAt
            if (age < RENEW_AFTER_MS) {
                SharedCaptures.askAgain(RENEW_AFTER_MS - age)
                return false
            }
        }

        val canvas = root.beginRecording(width, height * capacity)
        var drawn = false
        try {
            levels.forEachIndexed { index, level ->
                val bands = if (still && level.users.isNotEmpty()) {
                    listOf(Rect(0f, 0f, width.toFloat(), height.toFloat()))
                } else {
                    bandsOf(level)
                }
                bands.forEachIndexed { i, band ->
                    val node = level.bands.getOrNull(i) ?: RenderNode("SharedCaptureBand").also {
                        it.setRenderEffect(level.effect ?: blurOf(level.radius, level.weight).also { e -> level.effect = e })
                        level.bands.add(it)
                    }
                    val left = band.left.toInt()
                    val top = band.top.toInt()
                    node.setPosition(left, top + index * height, band.right.toInt(), band.bottom.toInt() + index * height)
                    val into = node.beginRecording(node.width, node.height)
                    try {
                        scope.draw(Density(1f), LayoutDirection.Ltr, Canvas(into), Size(node.width.toFloat(), node.height.toFloat())) {
                            withTransform({
                                translate(-left.toFloat(), -top.toFloat())
                                scale(1f / shrink, 1f / shrink, Offset.Zero)
                            }) {
                                for (source in shown) {
                                    val at = source.layerCoordinates ?: continue
                                    val offset = if (at === first) Offset.Zero else first.localPositionOf(at, Offset.Zero)
                                    translate(offset.x, offset.y) {
                                        val still = source.snapshot
                                        if (still != null) drawImage(still) else drawLayer(source.graphicsLayer)
                                    }
                                }
                            }
                        }
                    } finally {
                        node.endRecording()
                    }
                    canvas.drawRenderNode(node)
                    drawn = true
                }
            }
        } finally {
            root.endRecording()
        }
        if (!drawn) return false
        whole = still
        madeAt = android.os.SystemClock.uptimeMillis()
        renderer.obtainRenderRequest().draw(Runnable::run) {
            failures = if (it.status == HardwareBufferRenderer.RenderResult.SUCCESS) 0 else failures + 1
            it.fence.close()
        }
        for (source in sources) source.touch()
        for (level in levels) for (user in level.users) {
            if (!still) user.changing()
            touch(user.damage)
        }
        return true
    }

    /**
     * What of the page [level]'s panes can show, in the picture's pixels:
     * stripes across it, so a button at the top and the bar at the bottom do
     * not have the page between them blurred too.
     */
    private fun bandsOf(level: Level): List<Rect> {
        val grow = level.radius * 0.57735f * 2.5f + REACH_PX
        val rects = level.users.mapNotNull { user ->
            val r = user.coveredBySource() ?: return@mapNotNull null
            val l = floor((r.left - grow) / shrink).coerceIn(0f, width.toFloat())
            val t = floor((r.top - grow) / shrink).coerceIn(0f, height.toFloat())
            val e = ceil((r.right + grow) / shrink).coerceIn(0f, width.toFloat())
            val b = ceil((r.bottom + grow) / shrink).coerceIn(0f, height.toFloat())
            if (e > l && b > t) Rect(l, t, e, b) else null
        }.sortedBy { it.top }
        val bands = ArrayList<Rect>()
        for (r in rects) {
            val last = bands.lastOrNull()
            if (last != null && r.top <= last.bottom + JOIN_PX) {
                bands[bands.lastIndex] = Rect(
                    minOf(last.left, r.left), last.top, maxOf(last.right, r.right), maxOf(last.bottom, r.bottom),
                )
            } else {
                bands.add(r)
            }
        }
        return bands
    }

    private fun blurOf(radius: Float, weight: Float): RenderEffect {
        // The radius the platform turns into a sigma of 0.57735 r + 0.5, for
        // the same blur on a page this much smaller.
        val sigma = (radius * 0.57735f + 0.5f) / shrink
        val small = ((sigma - 0.5f) / 0.57735f).coerceAtLeast(0.01f)
        if (weight == 1f || weight <= 0f) {
            return RenderEffect.createBlurEffect(small, small, Shader.TileMode.CLAMP)
        }
        // Upstream's frostWeight; see frostRows in LiquidGlassEffect.
        val base = if (weight > 1f) 1f / weight else 1f
        val slope = if (weight > 1f) 1f - 1f / weight else weight - 1f
        val weighted = RenderEffect.createColorFilterEffect(
            ColorMatrixColorFilter(
                floatArrayOf(
                    1f, 0f, 0f, 0f, 0f,
                    0f, 1f, 0f, 0f, 0f,
                    0f, 0f, 1f, 0f, 0f,
                    slope * 0.2126f, slope * 0.7152f, slope * 0.0722f, base, 0f,
                ),
            ),
        )
        return RenderEffect.createBlurEffect(small, small, weighted, Shader.TileMode.CLAMP)
    }

    companion object {
        /** How old a picture of something at rest may get; see [LayerBackdrop.rests]. */
        private const val RENEW_AFTER_MS = 1000L

        /** Pictures that may fail one after the other before it is taken as never working. */
        private const val MOST_FAILURES = 8

        /** How far beyond its own edge a pane may look, besides the blur. */
        private const val REACH_PX = 24f

        /** Stripes closer than this, in the picture's pixels, are made as one. */
        private const val JOIN_PX = 24f

        /** The least a picture is blurred by, in its own pixels, to be stretched back unseen. */
        private const val LEAST_SIGMA = 1.25f

        /** How far the page can be shrunk for a blur of [radius]. */
        fun shrinkFor(radius: Float): Int =
            ((radius * 0.57735f + 0.5f) / LEAST_SIGMA).toInt().coerceIn(1, 4)
    }
}

/**
 * Holds the app's content, and has the pictures made when it has been drawn.
 *
 * Only here is the moment known: the page has to be recorded first, down to
 * its last layer, and the window must not have been handed to the renderer
 * yet. A view drawn after the content is asked at exactly that point, whenever
 * anything in the content was drawn again; at rest nothing is, and no picture
 * is made.
 */
class SharedCaptureHost(context: Context) : FrameLayout(context) {

    private var drawing = false

    private val afterContent = object : View(context) {
        override fun onDraw(canvas: android.graphics.Canvas) {
            drawing = false
            if (!canvas.isHardwareAccelerated) return
            SharedCaptures.take()
        }
    }.apply {
        // Drawn again on every frame, it counted as changed each time, up in
        // its corner of the window, and everything between there and what did
        // change was drawn again too. Of no size on the screen, it is neither.
        scaleX = 0f
        scaleY = 0f
    }

    private var asked = false
    private val again = Runnable {
        asked = false
        afterContent.invalidate()
    }

    internal fun askAgain(millis: Long) {
        if (asked) return
        asked = true
        postDelayed(again, millis)
    }

    private val onDraw = ViewTreeObserver.OnDrawListener {
        drawing = true
        handler?.postAtFrontOfQueue { drawing = false }
    }

    fun show(content: View) {
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(afterContent, LayoutParams(1, 1))
    }

    override fun onDescendantInvalidated(child: View, target: View) {
        super.onDescendantInvalidated(child, target)
        if (child === afterContent || !SharedCaptures.wanted) return
        // Asked for while the frame is being drawn, it is the next one's.
        if (drawing) afterContent.post { afterContent.invalidate() } else afterContent.invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnDrawListener(onDraw)
        SharedCaptures.attach(this)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) SharedCaptures.renew()
    }

    override fun onDetachedFromWindow() {
        SharedCaptures.detach(this)
        viewTreeObserver.removeOnDrawListener(onDraw)
        super.onDetachedFromWindow()
    }
}
