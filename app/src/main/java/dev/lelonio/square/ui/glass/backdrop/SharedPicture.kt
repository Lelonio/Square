package dev.lelonio.square.ui.glass.backdrop

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.HardwareBufferRenderer
import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.graphics.Shader
import android.hardware.HardwareBuffer
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import java.time.Duration

/** What a [SharedCapture] is drawn into, and what the panes read it from. */
internal interface SharedPicture {
    /** What a pane reads; null before there is anything to be read. */
    val texture: BitmapShader?

    /**
     * Whether what is drawn is in [texture] by the time the frame it was drawn
     * for is. Where it is not, it comes with a texture of its own, a frame
     * later; see [update].
     */
    val immediate: Boolean

    /** Whether one has been finished that [update] has not taken in. */
    val waits: Boolean

    /** Has the renderer draw it. False if this one will not come. */
    fun draw(): Boolean

    /** Takes in what has been finished meanwhile. True if [texture] is another one now. */
    fun update(): Boolean

    fun close()

    companion object {
        /**
         * [made] hears of every picture whether it could be drawn, [arrived]
         * of each that waits to be taken in.
         */
        @RequiresApi(33)
        fun of(
            root: RenderNode,
            width: Int,
            height: Int,
            made: (Boolean) -> Unit,
            arrived: () -> Unit,
        ): SharedPicture = if (Build.VERSION.SDK_INT >= 34) {
            BufferPicture(root, width, height, made)
        } else {
            QueuePicture(root, width, height, made, arrived)
        }

        /** Kept linear: it is stretched over a page several times its size. */
        fun shaderOf(buffer: HardwareBuffer): BitmapShader? = Bitmap.wrapHardwareBuffer(buffer, null)?.let { bitmap ->
            BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                filterMode = BitmapShader.FILTER_MODE_LINEAR
            }
        }

        const val USAGE = HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE
    }
}

/** One buffer, drawn into and read in the same frame. */
@RequiresApi(34)
private class BufferPicture(
    root: RenderNode,
    width: Int,
    height: Int,
    /** Called on the render thread. */
    private val made: (Boolean) -> Unit,
) : SharedPicture {
    private val buffer = HardwareBuffer.create(width, height, PixelFormat.RGBA_8888, 1, SharedPicture.USAGE)
    private val renderer = HardwareBufferRenderer(buffer).also { it.setContentRoot(root) }

    override val texture = SharedPicture.shaderOf(buffer)
    override val immediate get() = true
    override val waits get() = false

    override fun draw(): Boolean {
        renderer.obtainRenderRequest().draw(Runnable::run) {
            made(it.status == HardwareBufferRenderer.RenderResult.SUCCESS)
            it.fence.close()
        }
        return true
    }

    override fun update() = false

    override fun close() {
        renderer.close()
        // The bitmap keeps the memory for as long as a pane still draws it.
        buffer.close()
    }
}

/**
 * The same for Android 13, which can only draw to a surface: into the buffers
 * of an [ImageReader], one after another. Which of them it will be is known
 * when it is done, and the frame it was for has been recorded by then. Nothing
 * waits for it: the panes are given it on the next one, and what they show of
 * the page is a frame behind it, out of focus.
 */
@RequiresApi(33)
private class QueuePicture(
    root: RenderNode,
    width: Int,
    height: Int,
    private val made: (Boolean) -> Unit,
    arrived: () -> Unit,
) : SharedPicture {
    private val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, MOST_IMAGES, SharedPicture.USAGE)
    private val renderer = HardwareRenderer().apply {
        setName("SharedPicture")
        isOpaque = false
        setSurface(reader.surface)
        setContentRoot(root)
    }

    /** The one being read, and the one before it, which the last frame may still be drawn with. */
    private var current: Image? = null
    private var before: Image? = null

    override var texture: BitmapShader? = null
        private set
    override val immediate get() = false
    override var waits = false
        private set

    init {
        reader.setOnImageAvailableListener({
            waits = true
            arrived()
        }, Handler(Looper.getMainLooper()))
    }

    override fun draw(): Boolean {
        val request = renderer.createRenderRequest()
        // The first one is waited for: a pane has nothing else to show.
        if (texture == null) request.setWaitForPresent(true)
        val status = request.syncAndDraw()
        val lost = HardwareRenderer.SYNC_LOST_SURFACE_REWARD_IF_FOUND or HardwareRenderer.SYNC_CONTEXT_IS_STOPPED
        made(status and lost == 0)
        return status and (lost or HardwareRenderer.SYNC_FRAME_DROPPED) == 0
    }

    override fun update(): Boolean {
        waits = false
        val image = reader.acquireLatestImage() ?: return false
        val buffer = image.hardwareBuffer
        if (buffer == null) {
            image.close()
            return false
        }
        // Long done as a rule, being the last frame's.
        image.fence.use { it.await(Duration.ofMillis(FENCE_MS)) }
        // One for each picture, though the buffers take turns: which of them
        // it is, a buffer tells only from Android 14 on.
        val shown = SharedPicture.shaderOf(buffer)
        buffer.close()
        before?.close()
        before = current
        current = image
        texture = shown ?: return false
        return true
    }

    override fun close() {
        reader.setOnImageAvailableListener(null, null)
        renderer.stop()
        renderer.destroy()
        // What a pane still draws is kept by its bitmap.
        before?.close()
        current?.close()
        before = null
        current = null
        reader.close()
    }

    private companion object {
        /** The two that are held, one on its way, and one to spare: taking the latest asks for that. */
        const val MOST_IMAGES = 4

        const val FENCE_MS = 8L
    }
}
