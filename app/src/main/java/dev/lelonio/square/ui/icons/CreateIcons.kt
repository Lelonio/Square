package dev.lelonio.square.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * The glyphs of the "Create" menu, drawn here on a 24 grid with the 1.6 line
 * of the app's other icons: what each choice makes, as Spotify's own menu
 * pictures it, in Square's hand.
 */
object CreateIcons {

    private fun icon(name: String, draw: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.6f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
                pathBuilder = draw,
            )
        }.build()

    /** A note: a playlist of songs. */
    val Playlist: ImageVector by lazy {
        icon("CreatePlaylist") {
            // The stem and its flag.
            moveTo(10f, 17f); lineTo(10f, 5f); lineTo(18f, 3.5f); lineTo(18f, 8f); lineTo(10f, 9.5f)
            // The head.
            moveTo(10f, 17f)
            arcTo(2.75f, 2.75f, 0f, true, true, 4.5f, 17f)
            arcTo(2.75f, 2.75f, 0f, true, true, 10f, 17f)
        }
    }

    /** Two people side by side: a playlist made together. */
    val Collaborative: ImageVector by lazy {
        icon("CreateCollaborative") {
            // The one in front.
            moveTo(12.5f, 8f)
            arcTo(3.5f, 3.5f, 0f, true, true, 5.5f, 8f)
            arcTo(3.5f, 3.5f, 0f, true, true, 12.5f, 8f)
            moveTo(3f, 20f)
            curveTo(3f, 16.1f, 5.7f, 14f, 9f, 14f)
            curveTo(12.3f, 14f, 15f, 16.1f, 15f, 20f)
            // The one behind, half hidden.
            moveTo(14.5f, 4.8f)
            arcTo(3.2f, 3.2f, 0f, false, true, 15.5f, 11f)
            moveTo(17.5f, 14.3f)
            curveTo(19.6f, 15f, 21f, 16.9f, 21f, 20f)
        }
    }

    /** Three faders at different heights: a mix. */
    val Mixed: ImageVector by lazy {
        icon("CreateMixed") {
            moveTo(6f, 3.5f); lineTo(6f, 20.5f)
            moveTo(12f, 3.5f); lineTo(12f, 20.5f)
            moveTo(18f, 3.5f); lineTo(18f, 20.5f)
            // The knobs.
            moveTo(4f, 14f); lineTo(8f, 14f)
            moveTo(10f, 7.5f); lineTo(14f, 7.5f)
            moveTo(16f, 16.5f); lineTo(20f, 16.5f)
        }
    }

    /** Two circles over each other: two tastes made one. */
    val Blend: ImageVector by lazy {
        icon("CreateBlend") {
            moveTo(15.5f, 12f)
            arcTo(6f, 6f, 0f, true, true, 3.5f, 12f)
            arcTo(6f, 6f, 0f, true, true, 15.5f, 12f)
            moveTo(20.5f, 12f)
            arcTo(6f, 6f, 0f, true, true, 8.5f, 12f)
            arcTo(6f, 6f, 0f, true, true, 20.5f, 12f)
        }
    }

    /** A listener in a ring of two arrows: listening together, round and round. */
    val Jam: ImageVector by lazy {
        icon("CreateJam") {
            // The ring, open at two ends, each with its arrowhead.
            moveTo(20f, 9.5f)
            arcTo(8.5f, 8.5f, 0f, false, false, 5.2f, 6.2f)
            moveTo(5.2f, 6.2f); lineTo(5.5f, 2.8f)
            moveTo(5.2f, 6.2f); lineTo(8.5f, 6.4f)
            moveTo(4f, 14.5f)
            arcTo(8.5f, 8.5f, 0f, false, false, 18.8f, 17.8f)
            moveTo(18.8f, 17.8f); lineTo(18.5f, 21.2f)
            moveTo(18.8f, 17.8f); lineTo(15.5f, 17.6f)
            // The listener inside.
            moveTo(14f, 10f)
            arcTo(2f, 2f, 0f, true, true, 10f, 10f)
            arcTo(2f, 2f, 0f, true, true, 14f, 10f)
            moveTo(8.5f, 16f)
            curveTo(8.8f, 14.2f, 10.2f, 13.2f, 12f, 13.2f)
            curveTo(13.8f, 13.2f, 15.2f, 14.2f, 15.5f, 16f)
        }
    }

    /** An arrow up into a ring open below: a file of one's own taken in. */
    val Import: ImageVector by lazy {
        icon("CreateImport") {
            moveTo(9f, 19.95f)
            arcTo(8.5f, 8.5f, 0f, true, true, 15f, 19.95f)
            moveTo(12f, 17f); lineTo(12f, 8f)
            moveTo(8.5f, 11.5f); lineTo(12f, 8f); lineTo(15.5f, 11.5f)
        }
    }
}
