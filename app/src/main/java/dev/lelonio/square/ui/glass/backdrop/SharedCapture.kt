package dev.lelonio.square.ui.glass.backdrop

import android.content.Context
import android.graphics.BitmapShader
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.annotation.ChecksSdkIntAtLeast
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
import androidx.compose.ui.graphics.ShaderBrush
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
 * There is one render thread, and handing it a picture right before the window
 * has the window wait until the picture is drawn. A phone with little time to
 * spare lost frames to that wherever a page scrolled. So while a page moves, its
 * picture is made once the window's frame is done and the render thread has
 * nothing to do, and the panes show it on the next one: a frame behind, out of
 * focus as it is. Where there is no such moment the panes keep the picture they
 * have a little longer. Only one that cannot wait, the first or one of a page
 * that has come to a stand, is made in the frame it is for, into a buffer the
 * panes already point at. See [SharedCaptureHost] and, for Android 13,
 * [SharedPicture].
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

    /** Whether there can be a shared picture at all: it takes a runtime shader to read one. */
    @get:ChecksSdkIntAtLeast(api = 33)
    val possible: Boolean get() = Build.VERSION.SDK_INT >= 33

    /** Whether a pane in [view]'s window can read a shared picture. */
    fun availableTo(view: View): Boolean {
        if (!possible || broken) return false
        // Dev builds, from adb: every pane from a layer of its own, as below Android 13.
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

    @RequiresApi(33)
    fun obtain(sources: List<LayerBackdrop>, shrink: Int): SharedCapture =
        captures.firstOrNull { it.shrink == shrink && it.reads(sources) }
            ?: SharedCapture(sources, shrink).also { captures.add(it) }

    @RequiresApi(33)
    fun drop(capture: SharedCapture) {
        if (captures.remove(capture)) capture.release()
    }

    /**
     * New buffers for all of them. In the background the renderer may have
     * been told to let go of everything it had, and what drew into the old
     * ones then draws nothing, without a word.
     */
    fun renew() {
        if (possible) for (capture in captures) capture.renew()
    }

    /** Off for good where a picture will not come, however often it is asked for. */
    fun giveUp() {
        broken = true
    }

    /** Has the pictures looked at once more [millis] from now, should nothing be drawn until then. */
    fun askAgain(millis: Long) {
        host?.get()?.askAgain(millis)
    }

    /** Whether a picture has been finished that no pane shows yet. */
    val waits: Boolean get() = possible && captures.any { it.waits }

    /** Has the panes show it [millis] from now, should no frame come along until then. */
    fun showAgain(millis: Long) {
        host?.get()?.showAgain(millis)
    }

    /**
     * Makes every picture somebody reads. True if any was made. Not [changed],
     * the frame is only there for the panes to show the last one.
     */
    fun take(changed: Boolean): Boolean {
        if (!possible) return false
        frame++
        for (pane in clear) pane.unchanged()
        var any = false
        try {
            // The newest first: a page inside a page has panes of its own,
            // and they are part of what the outer picture shows.
            for (i in captures.indices.reversed()) if (captures[i].take(changed)) any = true
        } catch (e: Exception) {
            android.util.Log.e("SharedCapture", "off for this run", e)
            broken = true
        }
        return any
    }

    /** Whether a picture may be put off in a frame that is [changed], or has been already. */
    fun mayBeLate(changed: Boolean): Boolean =
        possible && if (changed) captures.isNotEmpty() else captures.any { it.isPutOff }

    /**
     * Makes the pictures that were put off, the frame they were put off in
     * having been drawn. True if the next frame has to be asked for to show one.
     */
    fun takeLate(): Boolean {
        if (!possible) return false
        var any = false
        try {
            for (i in captures.indices.reversed()) if (captures[i].takeLate()) any = true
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

    /** What it covered as the last picture was made. */
    var coveredThen: Rect?

    /** Redrawn over the pane when the picture under it is new; see [touch]. */
    val damage: RenderNode

    /** Drawn over again with [texture], its picture having come in another one. */
    fun show(texture: BitmapShader)

    /** The frame showed the picture of the one before, and will go on doing so. */
    fun unchanged()

    /** The picture is a new one, and the next frame's will be another. */
    fun changing()
}

/** What a pane reads its [SharedCapture] with: one to a pane. */
@RequiresApi(33)
internal class SharedCaptureReader(
    private val onUnchanged: () -> Unit = {},
    private val onChanging: () -> Unit = {},
) : SharedCaptureUser {
    private var capture: SharedCapture? = null
    private var source: LayerBackdrop? = null
    private var self: LayoutCoordinates? = null

    override val damage = RenderNode("PaneDamage")
    override var coveredThen: Rect? = null

    /** The glass itself, where it is drawn over again for each picture; see [draw]. */
    private var glass: android.graphics.RuntimeShader? = null
    private var glassArea = Rect.Zero
    private val glassPaint by lazy(LazyThreadSafetyMode.NONE) { android.graphics.Paint() }

    /**
     * Draws [shader], which has been through [read], over [area]. Where a
     * picture comes in a texture of its own, into the pane's empty node: that
     * one can be recorded again with the next, and nothing else is.
     */
    fun draw(scope: DrawScope, shader: android.graphics.RuntimeShader, area: Rect) {
        if (capture?.immediate != false) {
            glass = null
            scope.drawRect(ShaderBrush(shader), area.topLeft, area.size)
            scope.drawTouch(damage, scope.size.width.toInt(), scope.size.height.toInt())
            return
        }
        val canvas = scope.drawContext.canvas.nativeCanvas
        if (!canvas.isHardwareAccelerated) return
        glass = shader
        glassArea = area
        damage.setPosition(0, 0, ceil(scope.size.width).toInt(), ceil(scope.size.height).toInt())
        record(capture?.texture != null)
        canvas.drawRenderNode(damage)
    }

    private fun record(filled: Boolean) {
        val canvas = damage.beginRecording()
        try {
            if (!filled) return
            glassPaint.shader = glass
            canvas.drawRect(glassArea.left, glassArea.top, glassArea.right, glassArea.bottom, glassPaint)
        } finally {
            damage.endRecording()
        }
    }

    override fun show(texture: BitmapShader) {
        val glass = glass ?: return
        glass.setInputShader("content", texture)
        record(true)
    }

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
        place.texture?.let { shader.setInputShader("content", it) }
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
        glass = null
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

@RequiresApi(33)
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

        /** What of the page the picture has of it. */
        var has: List<Rect> = emptyList()
    }

    private val levels = ArrayList<Level>()

    private var width = 0
    private var height = 0
    private var capacity = 0
    private var picture: SharedPicture? = null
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

    /** Whether it is one a clip plays on, with another to come soon. */
    private var playing = false

    /** For how many frames the next one has been put off; see [takeLate]. */
    private var putOff = 0

    /** Whether the last one was made after its frame, and only has to be shown. */
    private var late = false

    /** Counts the buffers it has had. State: over a new one, the panes draw again. */
    private var layout by mutableIntStateOf(0)

    fun reads(other: List<LayerBackdrop>): Boolean =
        sources.size == other.size && sources.indices.all { sources[it] === other[it] }

    /** Where a pane finds its blurs. */
    class Place(val texture: BitmapShader?, val shrink: Int, val width: Int, val height: Int, val top: Int, val cloudTop: Int)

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
        val picture = picture ?: return null
        val texture = picture.texture
        // The next one is waited for where there has been none; see SharedPicture.
        if (texture == null && picture.immediate) return null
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
        for (level in levels) level.has = emptyList()
        root.setPosition(0, 0, w, h * capacity)
        picture = SharedPicture.of(
            root, w, h * capacity,
            made = { failures = if (it) 0 else failures + 1 },
            arrived = { SharedCaptures.showAgain(if (playing) PLAYS_AFTER_MS else 0L) },
        )
        layout++
    }

    private fun close() {
        picture?.close()
        picture = null
    }

    fun renew() {
        if (width > 0 && height > 0) allocate(width, height)
    }

    fun release() {
        close()
        root.discardDisplayList()
    }

    /** Whether the panes show a picture in the frame it is made; see [SharedPicture.immediate]. */
    val immediate: Boolean get() = picture?.immediate != false

    /** What they read it from. */
    val texture: BitmapShader? get() = picture?.texture

    val waits: Boolean get() = picture?.waits == true

    private fun show() {
        val texture = texture ?: return
        for (level in levels) for (user in level.users) user.show(texture)
    }

    fun take(changed: Boolean): Boolean {
        if (failures > 0) {
            if (failures > MOST_FAILURES) SharedCaptures.giveUp() else renew()
        }
        val picture = picture ?: return false
        if (picture.update()) show()
        // Only there to show it: a picture of this frame would ask for another.
        val showing = !changed && (late || !picture.immediate) && picture.texture != null
        late = false
        if (showing) return false
        if (sources.first().unseen()) {
            whole = false
            putOff = 0
            return false
        }
        if (shownSources().isEmpty()) return false
        // Nothing moves in the page while something opens over it: one picture
        // of all of it, wherever the panes get to on the way.
        val flat = sources.all { it.flat }
        // Nothing moves in it while something else on the screen does, words
        // running over a cover: the picture made last is the one it would be.
        val rests = !flat && sources.all { it.flat || it.rests() }
        // Only a clip moves in it: what the panes show of it may be a little
        // behind, out of focus as it is, and they stay as they are in between.
        val plays = !flat && !rests && sources.all { it.flat || it.rests() || it.plays() }
        val still = flat || rests || plays || sources.all { it.standsStill() }
        playing = plays
        if (flat) {
            val now = sources.sumOf { it.contentVersion }
            if (now != wholeOf) whole = false
            wholeOf = now
        }
        if (still && whole) {
            if (flat || rests || plays) for (level in levels) for (user in level.users) user.unchanged()
            if (!rests && !plays) return false
            val age = android.os.SystemClock.uptimeMillis() - madeAt
            // The clip's next frames come by themselves.
            if (plays && age < PLAYS_AFTER_MS) return false
            if (rests && age < RENEW_AFTER_MS) {
                SharedCaptures.askAgain(RENEW_AFTER_MS - age)
                return false
            }
        }

        if (!still && canWait()) {
            putOff++
            return false
        }
        return make(still)
    }

    /**
     * Whether the panes can do with the picture they have for this frame, and
     * the next be made after it: they are still over what it shows, and it is
     * not too old.
     */
    private fun canWait(): Boolean = putOff < MOST_PUT_OFF && levels.all { level ->
        level.users.all { user ->
            val r = user.coveredBySource() ?: return@all true
            val left = ((r.left - REACH_PX) / shrink).coerceIn(0f, width.toFloat())
            val top = ((r.top - REACH_PX) / shrink).coerceIn(0f, height.toFloat())
            val right = ((r.right + REACH_PX) / shrink).coerceIn(0f, width.toFloat())
            val bottom = ((r.bottom + REACH_PX) / shrink).coerceIn(0f, height.toFloat())
            right <= left || bottom <= top ||
                level.has.any { it.left <= left && it.top <= top && it.right >= right && it.bottom >= bottom }
        }
    }

    val isPutOff: Boolean get() = putOff > 0

    /** Makes the picture [take] put off. True if it can be shown now; the others say so when they come. */
    fun takeLate(): Boolean {
        if (!isPutOff || sources.first().unseen()) return false
        late = make(still = false, after = true)
        return late && picture?.immediate == true
    }

    private fun shownSources(): List<LayerBackdrop> {
        if (sources.first().layerCoordinates?.isAttached != true) return emptyList()
        return sources.filter {
            !it.graphicsLayer.isReleased && it.hasRecording && it.layerCoordinates?.isAttached == true
        }
    }

    /** Has the page drawn as it is recorded, all of it or what the panes see: now, or [after] the frame. */
    private fun make(still: Boolean, after: Boolean = false): Boolean {
        val picture = picture ?: return false
        val shown = shownSources()
        if (shown.isEmpty()) return false
        val first = sources.first().layerCoordinates ?: return false
        putOff = 0
        val canvas = root.beginRecording(width, height * capacity)
        var drawn = false
        try {
            levels.forEachIndexed { index, level ->
                val bands = if (still && level.users.isNotEmpty()) {
                    listOf(Rect(0f, 0f, width.toFloat(), height.toFloat()))
                } else {
                    // A frame from now, when it is shown, they may be elsewhere.
                    bandsOf(level, after).let { if (picture.immediate || it.isEmpty()) it else listOf(Rect(0f, 0f, width.toFloat(), height.toFloat())) }
                }
                level.has = bands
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
        if (!picture.draw()) {
            whole = false
            SharedCaptures.askAgain(TRY_AGAIN_MS)
        }
        for (source in sources) source.touch()
        for (level in levels) for (user in level.users) {
            if (!still) user.changing()
            // The others are drawn over again when it comes.
            if (picture.immediate) touch(user.damage)
        }
        // The first one has been waited for.
        if (picture.texture == null && picture.update()) show()
        return true
    }

    /**
     * What of the page [level]'s panes can show, in the picture's pixels:
     * stripes across it, so a button at the top and the bar at the bottom do
     * not have the page between them blurred too. For a picture shown on the
     * [next] frame, with where a pane that is on its way will be by then.
     */
    private fun bandsOf(level: Level, next: Boolean): List<Rect> {
        val grow = level.radius * 0.57735f * 2.5f + REACH_PX
        val rects = level.users.mapNotNull { user ->
            val at = user.coveredBySource() ?: return@mapNotNull null
            val then = user.coveredThen
            user.coveredThen = at
            val r = if (!next || then == null || then == at || then.size != at.size) at else {
                val on = at.translate(at.topLeft - then.topLeft)
                Rect(minOf(at.left, on.left), minOf(at.top, on.top), maxOf(at.right, on.right), maxOf(at.bottom, on.bottom))
            }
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

        /** The same for one a clip is playing on; see [LayerBackdrop.plays]. */
        private const val PLAYS_AFTER_MS = 55L

        /** How soon one the renderer had no time for is asked for again. */
        private const val TRY_AGAIN_MS = 20L

        /** For how many frames running a picture is put off, should the render thread never be done in time. */
        private const val MOST_PUT_OFF = 3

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
 * is made. One that can wait is made when the renderer is through with that
 * frame, unless the next has been handed to it by then.
 */
class SharedCaptureHost(context: Context) : FrameLayout(context) {

    private var drawing = false

    /** Whether the frame has anything new in it, and whether the next one will. */
    private var changed = false
    private var changesNext = false

    private val afterContent = object : View(context) {
        override fun onDraw(canvas: android.graphics.Canvas) {
            drawing = false
            if (!canvas.isHardwareAccelerated) return
            val new = changed
            changed = changesNext
            changesNext = false
            SharedCaptures.take(new)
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
        changed = true
        afterContent.invalidate()
    }

    private val shows = Runnable { if (SharedCaptures.waits) afterContent.invalidate() }

    /** For the panes alone; see [SharedCaptures.take]. */
    internal fun showAgain(millis: Long) {
        removeCallbacks(shows)
        postDelayed(shows, millis)
    }

    internal fun askAgain(millis: Long) {
        if (asked) return
        asked = true
        postDelayed(again, millis)
    }

    private val main = Handler(Looper.getMainLooper())

    /** Counts the window's frames. */
    private var frames = 0L

    /** Asked for before the frame is drawn, as after that it would be told of the next. */
    private val beforeDraw = ViewTreeObserver.OnPreDrawListener {
        val frame = ++frames
        if (Build.VERSION.SDK_INT >= 33 && SharedCaptures.mayBeLate(changed)) {
            viewTreeObserver.registerFrameCommitCallback {
                main.sendMessageAtFrontOfQueue(
                    Message.obtain(main) {
                        if (frames == frame && isAttachedToWindow && SharedCaptures.takeLate()) afterContent.invalidate()
                    }.apply { isAsynchronous = true },
                )
            }
        }
        true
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
        if (drawing) {
            changesNext = true
            afterContent.post { afterContent.invalidate() }
        } else {
            changed = true
            afterContent.invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnDrawListener(onDraw)
        viewTreeObserver.addOnPreDrawListener(beforeDraw)
        SharedCaptures.attach(this)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) SharedCaptures.renew()
    }

    override fun onDetachedFromWindow() {
        SharedCaptures.detach(this)
        viewTreeObserver.removeOnDrawListener(onDraw)
        viewTreeObserver.removeOnPreDrawListener(beforeDraw)
        super.onDetachedFromWindow()
    }
}
