package dev.lelonio.square.ui.player

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.toBitmap
import androidx.core.graphics.scale
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * A line of a song as a picture to send: the words large, over the cover
 * blurred, with the song's name and the cover itself above them.
 *
 * Made only when asked, by holding a line, and drawn on the CPU once: nothing
 * of it is on screen or kept past the share.
 */
object LyricCard {

    private const val WIDTH = 1080
    private const val HEIGHT = 1350
    private const val MARGIN = 96f

    suspend fun share(
        context: Context,
        line: String,
        title: String,
        artist: String,
        artworkUrl: String?,
        accent: Int,
    ) {
        val cover = artworkUrl?.let { loadCover(context, it) }
        val file = withContext(Dispatchers.Default) {
            val card = draw(context, line.trim(), title, artist, cover, accent)
            val dir = File(context.cacheDir, "shares").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            File(dir, "lyric-${System.currentTimeMillis()}.png").also { out ->
                out.outputStream().use { card.compress(Bitmap.CompressFormat.PNG, 100, it) }
                card.recycle()
            }
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.reports", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("image/png")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_TEXT, "${line.trim()}\n— $title, $artist")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(
            Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    private suspend fun loadCover(context: Context, url: String): Bitmap? {
        val request = ImageRequest.Builder(context)
            .data(url)
            .size(512)
            .allowHardware(false)
            .build()
        val result = context.imageLoader.execute(request) as? SuccessResult ?: return null
        return runCatching { result.drawable.toBitmap() }.getOrNull()
    }

    private fun draw(
        context: Context,
        line: String,
        title: String,
        artist: String,
        cover: Bitmap?,
        accent: Int,
    ): Bitmap {
        val card = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(card)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        // The ground: the cover, so small it is only its colours, stretched
        // back over the card. Without one, the song's colour fading to black.
        if (cover != null) {
            val tiny = cover.scale(12, 15)
            canvas.drawBitmap(tiny, null, RectF(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat()), paint)
            tiny.recycle()
        } else {
            paint.shader = LinearGradient(
                0f, 0f, 0f, HEIGHT.toFloat(), accent, android.graphics.Color.BLACK, Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), paint)
            paint.shader = null
        }
        paint.color = android.graphics.Color.argb(110, 0, 0, 0)
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), paint)

        // The song, at the top: its cover and its name.
        val thumb = 168f
        var textLeft = MARGIN
        if (cover != null) {
            val box = RectF(MARGIN, MARGIN, MARGIN + thumb, MARGIN + thumb)
            canvas.save()
            canvas.clipPath(android.graphics.Path().apply { addRoundRect(box, 20f, 20f, android.graphics.Path.Direction.CW) })
            canvas.drawBitmap(cover, null, box, Paint(Paint.FILTER_BITMAP_FLAG))
            canvas.restore()
            textLeft = MARGIN + thumb + 36f
        }
        val nameWidth = (WIDTH - MARGIN - textLeft).toInt()
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = 46f
            typeface = Typeface.DEFAULT_BOLD
        }
        val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.argb(190, 255, 255, 255)
            textSize = 38f
        }
        val middle = MARGIN + thumb / 2f
        canvas.drawText(
            TextUtils.ellipsize(title, titlePaint, nameWidth.toFloat(), TextUtils.TruncateAt.END).toString(),
            textLeft, middle - 8f, titlePaint,
        )
        canvas.drawText(
            TextUtils.ellipsize(artist, artistPaint, nameWidth.toFloat(), TextUtils.TruncateAt.END).toString(),
            textLeft, middle + 44f, artistPaint,
        )

        // The line, as large as fits between the song and the foot.
        val top = MARGIN + thumb + 80f
        val bottom = HEIGHT - MARGIN - 80f
        val width = (WIDTH - MARGIN * 2).toInt()
        val linePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            typeface = Typeface.DEFAULT_BOLD
        }
        var size = 104f
        var layout: StaticLayout
        do {
            linePaint.textSize = size
            layout = StaticLayout.Builder.obtain(line, 0, line.length, linePaint, width)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, 1.08f)
                .build()
            size -= 6f
        } while (layout.height > bottom - top && size > 40f)
        canvas.save()
        canvas.translate(MARGIN, top + ((bottom - top) - layout.height) / 2f)
        layout.draw(canvas)
        canvas.restore()

        // Whose card it is, small, at the foot.
        val footPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.argb(150, 255, 255, 255)
            textSize = 32f
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.12f
        }
        canvas.drawText(
            context.getString(dev.lelonio.square.R.string.app_name).uppercase(),
            MARGIN, HEIGHT - MARGIN, footPaint,
        )
        return card
    }
}
