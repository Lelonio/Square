package dev.lelonio.square.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.request.Options
import coil.size.pxOrElse

/**
 * The covers of the shelves that have no picture anywhere, drawn by the app.
 *
 * Their address ("square:…") is answered by the image loader like any other,
 * so that everything made from a cover is made from these too: a page's
 * header, and the colour the page takes from it. They were drawn on the tile
 * in the library alone, and the page opened on black.
 */
internal object DrawnCover {

    /** The square [url] stands for, [side] across; false when it is none of these. */
    fun draw(url: String, canvas: Canvas, side: Float): Boolean {
        when (url) {
            dev.lelonio.square.data.LocalLibrary.COVER -> localFiles(canvas, side)
            DOWNLOADS_COVER -> downloads(canvas, side)
            else -> return false
        }
        return true
    }

    private fun ground(canvas: Canvas, side: Float, color: Int) =
        canvas.drawRect(0f, 0f, side, side, Paint().apply { this.color = color })

    private fun line(width: Float, side: Float, top: Float, bottom: Float, from: Int, to: Int) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = width * side
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            shader = LinearGradient(0f, top * side, 0f, bottom * side, from, to, Shader.TileMode.CLAMP)
        }

    /** An arrow up into a ring open below, violet on indigo, as Spotify's shelf of the same name. */
    private fun localFiles(canvas: Canvas, side: Float) {
        ground(canvas, side, 0xFF262555.toInt())
        val r = 0.221f * side
        val c = 0.5f * side
        val ring = line(0.043f, side, 0.28f, 0.68f, 0xFF7B74FF.toInt(), 0xFFAE5BFF.toInt())
        canvas.drawArc(c - r, c - r, c + r, c + r, 127f, 286f, false, ring)
        // Lit the other way up from the ring.
        val arrow = Path().apply {
            moveTo(c, 0.70f * side); lineTo(c, 0.425f * side)
            moveTo(0.42f * side, 0.503f * side); lineTo(c, 0.425f * side); lineTo(0.58f * side, 0.503f * side)
        }
        canvas.drawPath(arrow, line(0.043f, side, 0.42f, 0.70f, 0xFFD23FFF.toInt(), 0xFF7A78FF.toInt()))
    }

    /** An arrow down in a ring: songs kept on the phone. */
    private fun downloads(canvas: Canvas, side: Float) {
        ground(canvas, side, 0xFF20306E.toInt())
        val c = 0.5f * side
        val paint = line(0.03f, side, 0f, 1f, 0xFF35B7E8.toInt(), 0xFF35B7E8.toInt())
        canvas.drawCircle(c, c, 0.19f * side, paint)
        val arrow = Path().apply {
            moveTo(c, 0.415f * side); lineTo(c, 0.585f * side)
            moveTo(0.43f * side, 0.515f * side); lineTo(c, 0.585f * side); lineTo(0.57f * side, 0.515f * side)
        }
        canvas.drawPath(arrow, paint)
    }

    class Factory : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            if (data.scheme != "square") return null
            return Fetcher { made(data.toString(), options) }
        }

        private fun made(url: String, options: Options): FetchResult? {
            val side = minOf(options.size.width.pxOrElse { SIDE }, options.size.height.pxOrElse { SIDE }).coerceIn(1, SIDE)
            val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            if (!draw(url, Canvas(bitmap), side.toFloat())) return null
            return DrawableResult(BitmapDrawable(options.context.resources, bitmap), isSampled = false, DataSource.MEMORY)
        }
    }

    /** The most one is drawn at: across the widest phone, and the header's own enlargement. */
    private const val SIDE = 1_600
}
